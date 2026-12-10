package dev.latrox.resourceunified.migration.retire;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.neoforged.neoforge.registries.datamaps.DataMapType;
import net.neoforged.neoforge.registries.datamaps.RegisterDataMapTypesEvent;
import net.minecraft.world.level.block.Block;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.LootTable;

/** Retains loaded block drops and tool tags, including active pack overrides and nested tables. */
public final class RetiredMining {
    public record Properties(float hardness, float explosionResistance, boolean requiresTool) {
        private static final Codec<Properties> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.floatRange(-1, Float.MAX_VALUE).fieldOf("hardness").forGetter(Properties::hardness),
            Codec.floatRange(0, Float.MAX_VALUE).fieldOf("explosion_resistance").forGetter(Properties::explosionResistance),
            Codec.BOOL.fieldOf("requires_tool").forGetter(Properties::requiresTool)
        ).apply(instance, Properties::new));
    }

    private static final DataMapType<Block, Properties> PROPERTIES = DataMapType.builder(
        Identifier.parse("resourceunified:retained_mining"), Registries.BLOCK, Properties.CODEC)
        .synced(Properties.CODEC, false).build();

    public static void registerDataMap(RegisterDataMapTypesEvent event) {
        event.register(PROPERTIES);
    }

    public static Properties properties(Holder<Block> block) {
        return block.isBound() ? block.getData(PROPERTIES) : null;
    }

    private final MinecraftServer server;
    private final Set<String> retiring;
    private final RetiredMaterials materials;
    private final Map<String, JsonElement> files;
    private final Set<String> readBridges = new HashSet<>();
    private final Set<Identifier> nested = new HashSet<>();
    private final DynamicOps<JsonElement> ops;

    private RetiredMining(MinecraftServer server, Set<String> retiring, RetiredMaterials materials, Map<String, JsonElement> files) {
        this.server = server;
        this.retiring = retiring;
        this.materials = materials;
        this.files = files;
        ops = server.reloadableRegistries().lookup().createSerializationContext(JsonOps.INSTANCE);
    }

    public static void capture(MinecraftServer server, Set<String> retiring, RetiredMaterials materials,
                               Map<String, JsonElement> resources) throws IOException {
        if (retiring.isEmpty()) return;
        var snapshot = new RetiredMining(server, retiring, materials, resources);
        var registry = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        var physical = new TreeMap<String,Properties>();
        var active = new TreeMap<String,Properties>();
        registry.getDataMap(PROPERTIES).forEach((key, value) -> physical.put(key.identifier().toString(), value));
        for (var entry : materials.blocks().entrySet()) {
            var id = Identifier.parse(entry.getKey());
            if (!retiring.contains(id.getNamespace()) || !entry.getValue().startsWith("resourceunified:")) continue;
            var old = registry.get(id).orElseThrow(() -> new IOException("Missing source block " + id)).value();
            var target = registry.get(Identifier.parse(entry.getValue())).orElseThrow().value();
            if (snapshot.isReadBridge(id, old, entry.getValue())) {
                snapshot.readBridges.add(entry.getKey());
                continue;
            }
            var state = old.defaultBlockState();
            var properties = new Properties(state.getDestroySpeed(server.overworld(), BlockPos.ZERO), old.getExplosionResistance(),
                state.requiresCorrectToolForDrops());
            var previous = active.putIfAbsent(entry.getValue(), properties);
            if (previous != null && !previous.equals(properties)) throw new IOException("Conflicting mining properties for " + entry.getValue());
            var targetLoot = target.getLootTable().orElseThrow(() -> new IOException("Missing target loot table for " + entry.getValue()));
            var source = old.getLootTable();
            snapshot.table(source.map(server.reloadableRegistries()::getLootTable).orElse(LootTable.EMPTY), targetLoot.identifier());
        }
        if (!active.isEmpty()) {
            physical.putAll(active);
            var values = new JsonObject();
            for (var entry : physical.entrySet()) {
                var encoded = Properties.CODEC.encodeStart(JsonOps.INSTANCE, entry.getValue());
                if (encoded.error().isPresent()) throw new IOException("Unsupported mining properties for " + entry.getKey());
                values.add(entry.getKey(), encoded.getOrThrow());
            }
            var json = new JsonObject();
            json.add("values", values);
            snapshot.put(PROPERTIES.id(), "data_maps/block", json);
        }
        snapshot.captureBlockTags();
        snapshot.checkGlobalModifiers();
    }

    // Some saves register these otherwise missing JAOPCA IDs as script blocks
    // whose only loot is the corresponding AllTheOres block. Preserve that block's
    // real tool requirement when both IDs collapse onto the same retained block.
    private boolean isReadBridge(Identifier id, Block bridge, String target) throws IOException {
        String canonical = switch (id.toString()) {
            case "jaopca:storage_blocks.salt" -> "alltheores:salt_block";
            case "jaopca:storage_blocks.sulfur" -> "alltheores:sulfur_block";
            default -> null;
        };
        if (canonical == null || !bridge.getClass().getName().equals("dev.latvian.mods.kubejs.block.custom.BasicKubeBlock")) return false;
        var canonicalId = Identifier.parse(canonical);
        var registry = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        var owner = registry.get(canonicalId).filter(b -> b.key().identifier().equals(canonicalId))
            .orElseThrow(() -> new IOException("Missing canonical storage block " + canonical + " for " + id)).value();
        var state = bridge.defaultBlockState();
        if (!retiring.contains(canonicalId.getNamespace()) || !target.equals(materials.blocks().get(canonical))
                || !target.equals(materials.items().get(canonical)) || !target.equals(materials.items().get(id.toString()))
                || owner.getClass() != Block.class || state.hasBlockEntity() || !state.getProperties().isEmpty()
                || state.requiresCorrectToolForDrops() || state.getDestroySpeed(server.overworld(), BlockPos.ZERO)
                    != owner.defaultBlockState().getDestroySpeed(server.overworld(), BlockPos.ZERO)
                || bridge.getExplosionResistance() != owner.getExplosionResistance()
                || !dropsCanonicalBlock(bridge, canonical) || !dropsCanonicalBlock(owner, canonical)) {
            throw new IOException("Cannot verify storage read bridge " + id + " to " + canonical);
        }
        return true;
    }

    private boolean dropsCanonicalBlock(Block block, String canonical) {
        var key = block.getLootTable();
        if (key.isEmpty()) return false;
        var table = server.reloadableRegistries().getLootTable(key.get());
        var encoded = LootTable.DIRECT_CODEC.encodeStart(ops, table).result();
        if (encoded.isEmpty() || !encoded.get().isJsonObject()) return false;
        var json = encoded.get().getAsJsonObject().deepCopy();
        // These metadata fields do not change a deterministic, one-roll self drop.
        if (json.has("type") && !string(json, "type").equals("minecraft:block")) return false;
        json.remove("type");
        if (json.has("random_sequence") && !string(json, "random_sequence").equals(key.get().identifier().toString())) return false;
        json.remove("random_sequence");
        var expected = JsonParser.parseString("""
            {"pools":[{"entries":[{"type":"minecraft:item","name":"%s"}],
            "conditions":[{"condition":"minecraft:survives_explosion"}],"rolls":1}]}
            """.formatted(canonical));
        var pools = json.getAsJsonArray("pools");
        if (pools == null || pools.size() != 1) return false;
        var pool = pools.get(0).getAsJsonObject();
        if ("main".equals(string(pool, "name"))) pool.remove("name");
        if (new com.google.gson.JsonPrimitive(0).equals(pool.get("bonus_rolls"))) pool.remove("bonus_rolls");
        return json.equals(expected);
    }

    private void table(LootTable table, Identifier target) throws IOException {
        var encoded = LootTable.DIRECT_CODEC.encodeStart(ops, table);
        if (encoded.error().isPresent()) throw new IOException("Cannot encode native block loot " + target + ": " + encoded.error().get().message());
        var json = encoded.getOrThrow().getAsJsonObject();
        // Sequence names identify independent random streams, not registry objects. Bind a
        // departing stream to the retained table so future saves do not need supplier names.
        if (json.has("random_sequence") && retired(json.get("random_sequence").getAsString())) {
            json.addProperty("random_sequence", target.toString());
        }
        visit(json, target);
        var checked = LootTable.DIRECT_CODEC.parse(ops, json);
        if (checked.error().isPresent()) throw new IOException("Cannot decode retained loot " + target + ": " + checked.error().get().message());
        put(target, "loot_table", json);
    }

    private void visit(JsonElement node, Identifier table) throws IOException {
        if (node.isJsonArray()) {
            for (var value : node.getAsJsonArray()) visit(value, table);
        } else if (node.isJsonObject()) {
            var object = node.getAsJsonObject();
            String type = string(object, "type");
            for (var key : List.copyOf(object.keySet())) {
                if (retired(key)) throw new IOException("Unsupported supplier loot field " + key + " in " + table);
                var value = object.get(key);
                if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                    String text = value.getAsString();
                    if (type.equals("minecraft:loot_table") && key.equals("value")) {
                        Identifier child = Identifier.parse(text);
                        Identifier dest = Identifier.fromNamespaceAndPath("resourceunified", "retained_loot/" + child.getNamespace() + "/" + child.getPath());
                        if (nested.add(child)) {
                            var loot = server.reloadableRegistries().lookup().lookupOrThrow(Registries.LOOT_TABLE).get(ResourceKey.create(Registries.LOOT_TABLE, child));
                            if (loot.isEmpty()) throw new IOException("Missing nested loot table " + child + " in " + table);
                            table(loot.get().value(), dest);
                        }
                        object.addProperty(key, dest.toString());
                    } else if (retired(text)) {
                        String replacement = null;
                        if (type.equals("minecraft:item") && key.equals("name")) replacement = materials.items().get(text);
                        if (string(object, "condition").equals("minecraft:block_state_property") && key.equals("block")) replacement = materials.blocks().get(text);
                        if (type.equals("minecraft:tag") && key.equals("name")) {
                            Identifier tag = Identifier.parse(text);
                            if (files.containsKey(path(tag, "tags/item"))) replacement = text;
                        }
                        if (replacement == null) throw new IOException("Unsupported supplier loot reference " + key + "=" + text + " in " + table);
                        object.addProperty(key, replacement);
                    }
                } else {
                    visit(value, table);
                }
            }
        } else if (node.isJsonPrimitive() && node.getAsJsonPrimitive().isString() && retired(node.getAsString())) {
            throw new IOException("Unsupported supplier loot value " + node + " in " + table);
        }
    }

    private static String string(JsonObject object, String field) {
        return object.has(field) && object.get(field).isJsonPrimitive() ? object.get(field).getAsString() : "";
    }

    private boolean retired(String text) {
        var id = Identifier.tryParse(text.startsWith("#") ? text.substring(1) : text);
        return id != null && retiring.contains(id.getNamespace());
    }

    private void captureBlockTags() throws IOException {
        var registry = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        for (var tag : registry.getTags().toList()) {
            var id = tag.key().location();
            var resource = id.withPath(name -> "tags/block/" + name + ".json");
            boolean owned = retiring.contains(id.getNamespace()) || server.getResourceManager().getResourceStack(resource)
                .stream().anyMatch(r -> retiring.stream().anyMatch(mod -> r.sourcePackId().equals("mod/" + mod) || r.sourcePackId().equals(mod)));
            boolean tool = id.getNamespace().equals("minecraft") && (id.getPath().startsWith("mineable/")
                || id.getPath().startsWith("incorrect_for_") || id.getPath().startsWith("needs_"));
            var originals = new HashSet<String>();
            var additions = new TreeSet<String>();
            var removals = new TreeSet<String>();
            for (var element : tag) {
                String original = element.unwrapKey().orElseThrow().identifier().toString();
                originals.add(original);
                if (tool && readBridges.contains(original)) continue;
                String target = retired(original) ? materials.blocks().get(original) : original;
                if (target == null) throw new IOException("No replacement for " + original + " in block tag #" + id);
                if (owned || !target.equals(original)) additions.add(target);
            }
            if (tool) {
                var membership = new TreeMap<String, Boolean>();
                for (var entry : materials.blocks().entrySet()) {
                    if (!retired(entry.getKey()) || readBridges.contains(entry.getKey())) continue;
                    boolean member = originals.contains(entry.getKey());
                    Boolean previous = membership.putIfAbsent(entry.getValue(), member);
                    if (previous != null && previous != member) throw new IOException("Incompatible mining requirements for "
                        + entry.getValue() + " in #" + id);
                }
                membership.forEach((target, member) -> {
                    if (!member && originals.contains(target)) {
                        additions.remove(target);
                        removals.add(target);
                    }
                });
            }
            if (!owned && additions.isEmpty() && removals.isEmpty()) continue;
            var json = new JsonObject();
            json.add("values", optionalIds(additions));
            if (!removals.isEmpty()) json.add("remove", optionalIds(removals));
            mergeBlockTag(id, json, owned);
        }
    }

    private static Map<String,JsonElement> entries(JsonArray entries) {
        var result = new TreeMap<String,JsonElement>();
        if (entries != null) for (var entry : entries) {
            String id = entry.isJsonPrimitive() ? entry.getAsString() : entry.getAsJsonObject().get("id").getAsString();
            result.put(id, entry);
        }
        return result;
    }

    private void mergeBlockTag(Identifier id, JsonObject mining, boolean complete) throws IOException {
        String path = path(id, "tags/block");
        var existing = files.get(path);
        if (existing == null) {
            put(id, "tags/block", mining);
            return;
        }
        var previous = existing.getAsJsonObject();
        var values = entries(previous.getAsJsonArray("values"));
        var incoming = entries(mining.getAsJsonArray("values"));
        if (previous.has("replace") && previous.get("replace").getAsBoolean()) {
            if (complete ? !values.keySet().equals(incoming.keySet()) : !values.keySet().containsAll(incoming.keySet())) {
                throw new IOException("Inconsistent loaded membership for block tag #" + id);
            }
        }
        incoming.forEach(values::putIfAbsent); // Keep the host capture's required/optional flags.
        var removals = entries(previous.getAsJsonArray("remove"));
        removals.putAll(entries(mining.getAsJsonArray("remove")));
        removals.keySet().forEach(values::remove);
        var merged = previous.deepCopy();
        var members = new JsonArray();
        values.values().forEach(members::add);
        merged.add("values", members);
        if (!removals.isEmpty()) {
            var removed = new JsonArray();
            removals.values().forEach(removed::add);
            merged.add("remove", removed);
        }
        files.put(path, merged);
    }

    private void checkGlobalModifiers() throws IOException {
        for (var resource : server.getResourceManager().getResourceStack(Identifier.parse("neoforge:loot_modifiers/global_loot_modifiers.json"))) {
            if (retiring.stream().noneMatch(mod -> resource.sourcePackId().equals(mod) || resource.sourcePackId().equals("mod/" + mod))) continue;
            try (var reader = resource.openAsReader()) {
                var policy = JsonParser.parseReader(reader).getAsJsonObject();
                if (policy.has("replace") && policy.get("replace").getAsBoolean() || policy.has("entries") && !policy.getAsJsonArray("entries").isEmpty()) {
                    throw new IOException("Active global loot modifiers require an adapter for " + resource.sourcePackId());
                }
            }
        }
    }

    private static JsonArray optionalIds(Set<String> ids) {
        var result = new JsonArray();
        for (var id : ids) {
            var optional = new JsonObject(); optional.addProperty("id", id); optional.addProperty("required", false);
            result.add(optional);
        }
        return result;
    }

    private static String path(Identifier id, String type) {
        return "data/" + id.getNamespace() + "/" + type + "/" + id.getPath() + ".json";
    }

    private void put(Identifier id, String type, JsonObject json) throws IOException {
        String path = path(id, type);
        var previous = files.putIfAbsent(path, json);
        if (previous != null && !previous.equals(json)) throw new IOException("Incompatible providers for " + path);
    }
}
