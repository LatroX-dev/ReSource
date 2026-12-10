package dev.latrox.resourceunified.migration.retire;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import dev.latrox.resourceunified.ReSource;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.neoforged.neoforge.common.world.BiomeModifier;
import net.neoforged.neoforge.common.world.BiomeModifiers;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/** Materializes the active provider's terrain policy in the staged world's pack. */
public final class RetiredWorldgen {
    private final RegistryAccess registries;
    private final ResourceManager resources;
    private final Set<String> retiring;
    private final Map<String, String> replacements;
    private final Registry<Block> blocks;
    private final Map<String, JsonElement> files = new TreeMap<>();
    private final Set<Identifier> configuredIds;
    private final Set<Identifier> placedIds;

    private RetiredWorldgen(MinecraftServer server, Set<String> retiring, Map<String, String> replacements) {
        this.registries = server.registryAccess();
        this.resources = server.getResourceManager();
        this.retiring = retiring;
        this.replacements = replacements;
        this.blocks = registries.lookupOrThrow(Registries.BLOCK);
        this.configuredIds = registries.lookupOrThrow(Registries.CONFIGURED_FEATURE).keySet();
        this.placedIds = registries.lookupOrThrow(Registries.PLACED_FEATURE).keySet();
    }

    public static Map<String, JsonElement> capture(MinecraftServer server, Set<String> retiring,
            Map<String, String> blockReplacements) throws IOException {
        if (retiring.isEmpty()) return Map.of();
        var snapshot = new RetiredWorldgen(server, Set.copyOf(retiring), blockReplacements);
        snapshot.read(Registries.CONFIGURED_FEATURE, ConfiguredFeature.DIRECT_CODEC, "worldgen/configured_feature");
        snapshot.read(Registries.PLACED_FEATURE, PlacedFeature.DIRECT_CODEC, "worldgen/placed_feature");
        snapshot.read(NeoForgeRegistries.Keys.BIOME_MODIFIERS, BiomeModifier.DIRECT_CODEC, "neoforge/biome_modifier");
        return Map.copyOf(snapshot.files);
    }

    private <T> void read(ResourceKey<? extends Registry<T>> key, Codec<T> codec, String directory) throws IOException {
        var registry = registries.lookupOrThrow(key);
        var selected = new HashSet<Identifier>();
        for (var id : registry.keySet()) if (retiring.contains(id.getNamespace())) selected.add(id);
        // Catch pack-owned overrides and third-party data guarded on a provider's presence.
        for (var file : resources.listResources(directory, id -> id.getPath().endsWith(".json")).entrySet()) {
            var path = file.getKey().getPath();
            var id = Identifier.fromNamespaceAndPath(file.getKey().getNamespace(), path.substring(directory.length() + 1, path.length() - 5));
            if (selected.contains(id)) continue;
            if (retiring.contains(id.getNamespace()) || retiring.contains(file.getValue().sourcePackId().replaceFirst("^mod/", ""))) {
                selected.add(id);
                continue;
            }
            try (var reader = file.getValue().openAsReader()) {
                if (mentionsProvider(JsonParser.parseReader(reader))) selected.add(id);
            } catch (RuntimeException ex) {
                throw new IOException("Cannot inspect world generation resource " + file.getKey(), ex);
            }
        }
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        for (var id : selected) {
            var holder = registry.get(id);
            if (holder.isEmpty()) {
                // A lower-priority pack (or a not-mod-loaded condition) could enable it on the next boot.
                var disabled = new JsonObject();
                var minecraft = new JsonObject();
                minecraft.addProperty("type", "neoforge:mod_loaded");
                minecraft.addProperty("modid", "minecraft");
                var never = new JsonObject();
                never.addProperty("type", "neoforge:not");
                never.add("value", minecraft);
                var conditions = new JsonArray();
                conditions.add(never);
                disabled.add("neoforge:conditions", conditions);
                files.put(path(directory, id), disabled);
                continue;
            }
            T value = holder.get().value();
            // The bound feature already carries ReSource outputs where its decoder could prove equivalence.
            var encoded = codec.encodeStart(ops, value);
            if (encoded.error().isPresent()) throw new IOException("Cannot capture " + directory + "/" + id + ": " + encoded.error().get().message());
            var json = encoded.getOrThrow().getAsJsonObject();
            if (value instanceof BiomeModifiers.AddFeaturesBiomeModifier add) {
                json.add("biomes", holders(add.biomes(), id, false));
                json.add("features", holders(add.features(), id, true));
            } else if (value instanceof BiomeModifiers.RemoveFeaturesBiomeModifier remove) {
                json.add("biomes", holders(remove.biomes(), id, false));
                json.add("features", holders(remove.features(), id, true));
            }
            rewrite(json, id, null);
            files.put(path(directory, id), json);
        }
    }

    private static String path(String directory, Identifier id) {
        return "data/" + id.getNamespace() + "/" + directory + "/" + id.getPath() + ".json";
    }

    private boolean mentionsProvider(JsonElement element) {
        if (element.isJsonObject()) return element.getAsJsonObject().entrySet().stream().anyMatch(e -> mentionsProvider(e.getValue()));
        if (element.isJsonArray()) {
            for (var child : element.getAsJsonArray()) if (mentionsProvider(child)) return true;
        } else if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            String value = element.getAsString();
            var id = Identifier.tryParse(value.startsWith("#") ? value.substring(1) : value);
            return retiring.contains(value) || (id != null && retiring.contains(id.getNamespace()));
        }
        return false;
    }

    private JsonElement holders(HolderSet<?> set, Identifier modifier, boolean placement) throws IOException {
        String directory = placement ? "tags/worldgen/placed_feature" : "tags/worldgen/biome";
        var members = new JsonArray();
        boolean optional = false;
        for (var holder : set) {
            var id = holder.unwrapKey().orElseThrow(() -> new IOException("Unregistered biome or placement in a provider modifier")).identifier();
            if (retiring.contains(id.getNamespace()) && !(placement && placedIds.contains(id))) {
                throw new IOException("An active ore biome will disappear with its mod: " + id);
            }
            if (!id.getNamespace().equals("minecraft") && !retiring.contains(id.getNamespace())) optional = true;
            members.add(id.toString());
        }
        var named = set.unwrapKey();
        if (named.isPresent()) {
            var tag = named.get().location();
            // Keep selection dynamic for biomes from other mods installed or removed later.
            // Retain the current membership if the departing mod supplies all or part of the tag.
            boolean owned = retiring.contains(tag.getNamespace());
            if (owned || suppliedTag(directory, tag)) writeTag(directory, tag, members, owned);
            return new JsonPrimitive("#" + tag);
        }
        if (!optional) return members;
        // A direct list would hard-reference every optional registry entry on the next boot.
        var generated = Identifier.fromNamespaceAndPath(ReSource.ID, "retained/" + modifier.getNamespace() + "/" + modifier.getPath());
        writeTag(directory, generated, members, true);
        return new JsonPrimitive("#" + generated);
    }

    private boolean suppliedTag(String directory, Identifier tag) throws IOException {
        var path = tag.withPath(p -> directory + "/" + p + ".json");
        for (var resource : resources.getResourceStack(path)) {
            if (retiring.contains(resource.sourcePackId().replaceFirst("^mod/", ""))) return true;
            try (var reader = resource.openAsReader()) {
                if (mentionsProvider(JsonParser.parseReader(reader))) return true;
            }
        }
        return false;
    }

    private void writeTag(String directory, Identifier tag, JsonArray members, boolean replace) {
        var json = new JsonObject();
        json.addProperty("replace", replace);
        var values = new JsonArray();
        for (var member : members) {
            var id = Identifier.parse(member.getAsString());
            if (id.getNamespace().equals("minecraft") || id.getNamespace().equals(ReSource.ID)) {
                values.add(member);
            } else {
                var optional = new JsonObject();
                optional.add("id", member);
                optional.addProperty("required", false);
                values.add(optional);
            }
        }
        json.add("values", values);
        files.put(path(directory, tag), json);
    }

    private void rewrite(JsonElement node, Identifier resource, String field) throws IOException {
        if (node.isJsonArray()) {
            for (var entry : node.getAsJsonArray()) rewrite(entry, resource, field);
            return;
        }
        if (node.isJsonPrimitive() && node.getAsJsonPrimitive().isString()) {
            var text = node.getAsString();
            if (!mentionsProvider(node)) return;
            if (text.startsWith("#")) {
                var tag = Identifier.tryParse(text.substring(1));
                if (tag != null && (("biomes".equals(field) && files.containsKey(path("tags/worldgen/biome", tag)))
                        || ("features".equals(field) && files.containsKey(path("tags/worldgen/placed_feature", tag))))) return;
            }
            var id = Identifier.tryParse(text);
            if (id != null && (("features".equals(field) && placedIds.contains(id))
                    || ("feature".equals(field) && (configuredIds.contains(id) || placedIds.contains(id))))) return;
            throw new IOException("World generation " + resource + " needs unsupported provider reference " + field + "=" + text);
        }
        if (!node.isJsonObject()) return;
        var obj = node.getAsJsonObject();
        for (String name : List.copyOf(obj.keySet())) {
            var value = obj.get(name);
            if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                var id = Identifier.tryParse(value.getAsString());
                if (id != null && name.equals("tag") && obj.has("predicate_type")
                        && "minecraft:tag_match".equals(obj.get("predicate_type").getAsString())) {
                    captureHostTag(id);
                    continue;
                }
                if (id != null && retiring.contains(id.getNamespace()) && Set.of("Name", "block", "blockId", "crystalId").contains(name)) {
                    var target = replacement(id);
                    if (name.equals("Name") && obj.has("Properties") && !obj.getAsJsonObject("Properties").isEmpty()) {
                        throw new IOException("Provider block state needs a property mapping: " + resource + " -> " + id);
                    }
                    obj.addProperty(name, target.toString());
                    continue;
                }
            }
            rewrite(value, resource, name);
        }
    }

    private Identifier replacement(Identifier source) throws IOException {
        String target = replacements.get(source.toString());
        // ATO's ordinary cinnabar drops a gem; the separately registered raw-ore grade is different.
        if (target == null && source.getNamespace().equals("alltheores") && Set.of("cinnabar_ore", "deepslate_cinnabar_ore",
                "nether_cinnabar_ore", "end_cinnabar_ore", "other_cinnabar_ore").contains(source.getPath())) {
            target = Identifier.fromNamespaceAndPath(ReSource.ID, source.getPath()).toString();
        }
        var id = target == null ? null : Identifier.tryParse(target);
        if (id == null || retiring.contains(id.getNamespace()) || blocks.get(id).isEmpty()) {
            throw new IOException("No surviving terrain block for " + source);
        }
        return id;
    }

    private void captureHostTag(Identifier id) throws IOException {
        var members = blocks.get(TagKey.create(Registries.BLOCK, id));
        var output = new TreeSet<String>();
        boolean owned = retiring.contains(id.getNamespace());
        boolean retainMembers = owned || suppliedTag("tags/block", id);
        if (members.isPresent()) {
            for (var holder : members.get()) {
                var block = holder.unwrapKey().orElseThrow(() -> new IOException("Unregistered block in host tag " + id)).identifier();
                if (retiring.contains(block.getNamespace())) output.add(replacement(block).toString());
                else if (retainMembers) output.add(block.toString());
            }
        }
        if (retainMembers || !output.isEmpty()) {
            var values = new JsonArray();
            for (String block : output) values.add(block);
            writeTag("tags/block", id, values, owned);
        }
    }
}
