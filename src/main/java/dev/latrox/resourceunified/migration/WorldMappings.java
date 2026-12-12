package dev.latrox.resourceunified.migration;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.pack.PackConfig;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

/** Current migration targets. The world file records prior choices, never registry authority. */
public record WorldMappings(Map<String, String> items, Map<String, String> blocks,
                            Map<String, String> returnItems, Map<String, String> returnBlocks,
                            Map<String, String> ownerItems, Map<String, String> ownerBlocks,
                            Map<String,Map<String,String>> ownerItemComponents) {
    static final String NATIVE_SALT = "mekanism:block_salt";
    static final String SALT_STORAGE = "resourceunified:salt_block";
    static final String SALT_DEPOSIT = "resourceunified:salt_deposit";
    public static final String FILE_NAME = "resourceunified-materials.json";
    private static final TagKey<Item> EXPLICIT_SOURCES = TagKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath(ReSource.ID, "migration/explicit_sources"));
    private static final WorldMappings EMPTY = new WorldMappings(Map.of(), Map.of(), Map.of(), Map.of());

    public WorldMappings(Map<String,String> items, Map<String,String> blocks,
                         Map<String,String> returnItems, Map<String,String> returnBlocks) {
        this(items, blocks, returnItems, returnBlocks, Map.of(), Map.of());
    }

    public WorldMappings(Map<String,String> items, Map<String,String> blocks, Map<String,String> returnItems,
                         Map<String,String> returnBlocks, Map<String,String> ownerItems, Map<String,String> ownerBlocks) {
        this(items, blocks, returnItems, returnBlocks, ownerItems, ownerBlocks, Map.of());
    }

    public WorldMappings {
        items = immutable(items);
        blocks = immutable(blocks);
        returnItems = immutable(returnItems);
        returnBlocks = immutable(returnBlocks);
        ownerItems = immutable(ownerItems);
        ownerBlocks = immutable(ownerBlocks);
        var components = new TreeMap<String,Map<String,String>>();
        for (var entry : ownerItemComponents.entrySet()) {
            String id = entry.getKey();
            var value = entry.getValue();
            String material = value.get("ftbic:refining_material");
            String suffix = switch (ownerItems.getOrDefault(id, "")) {
                case "ftbic:crushed_ore" -> "_crushed_ore";
                case "ftbic:washed_ore" -> "_washed_ore";
                case "ftbic:refined_concentrate" -> "_concentrate";
                default -> "";
            };
            if (value.size() != 1 || material == null || !material.matches("c:[a-z0-9_]+")
                    || suffix.isEmpty() || !id.equals(ReSource.ID + ":" + material.substring(2) + suffix))
                throw new IllegalArgumentException("Invalid material components for " + id);
            components.put(id, Map.copyOf(value));
        }
        ownerItemComponents = Collections.unmodifiableSortedMap(components);
    }

    private static Map<String, String> immutable(Map<String, String> values) {
        return Collections.unmodifiableSortedMap(new TreeMap<>(values));
    }

    /** Pairs to rewrite in the current world, resolved directly to their final registry IDs. */
    public Map<String,String> installItems() { return install(items, ownerItems); }
    public Map<String,String> installBlocks() { return install(blocks, ownerBlocks); }

    static Map<String,String> install(Map<String,String> historical, Map<String,String> owners) {
        if (owners.isEmpty()) return historical;
        var result = new TreeMap<>(owners);
        historical.forEach((source, canonical) -> {
            String destination = owners.getOrDefault(canonical, canonical);
            if (!source.equals(destination)) result.put(source, destination);
        });
        return Collections.unmodifiableSortedMap(result);
    }

    /** Component patch of the destination stack for each effective input ID. */
    Map<String,Map<String,String>> installItemComponents() {
        if (ownerItemComponents.isEmpty()) return Map.of();
        var components = new TreeMap<>(ownerItemComponents);
        items.forEach((source, canonical) -> {
            var patch = ownerItemComponents.get(canonical);
            if (patch != null && !source.equals(ownerItems.get(canonical))) components.put(source, patch);
        });
        return Map.copyOf(components);
    }

    public static WorldMappings resolve(MinecraftServer server, Path world) throws IOException {
        return resolve(server, world, false);
    }

    public static WorldMappings resolve(MinecraftServer server, Path world, boolean remove) throws IOException {
        var providers = remove ? ProviderRetirement.restoredProviders(world) : ProviderRetirement.active();
        var history = read(world);
        var discovered = MaterialCandidates.discover(server, history, providers, remove);
        var live = ProviderRetirement.includeMaterials(server, discovered, providers);
        if (remove && providers.contains("jaopca") && !RetirementPolicy.providers().contains("jaopca")) {
            // JAOPCA can suppress its former IDs when it discovers ReSource's storage blocks.
            // Report the changed registry before any world data is touched.
            var missing = history.returnBlocks().entrySet().stream()
                .filter(entry -> entry.getValue().startsWith("jaopca:") && !live.returnBlocks().containsKey(entry.getKey()))
                .map(Map.Entry::getValue).sorted().findFirst();
            if (missing.isPresent()) throw new IOException("JAOPCA no longer supplies the recorded return block "
                + missing.get() + ". Restore jaopca in config/resourceunified/retirement.json and restart before removing ReSource.");
        }
        var registry = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ITEM);
        // A managed pack declares exact owners even for forms without a distinguishing item tag.
        // Use the same verified choices as automatic upgrades on a manually requested conversion.
        if (registry.get(MaterialCandidates.EXTERNALLY_MANAGED).isPresent() && DirectWorldImport.enabled()) {
            var profile = DirectWorldImport.configuredMappings();
            var blocks = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
            Predicate<String> hasItem = id -> registry.containsKey(Identifier.parse(id));
            Predicate<String> hasBlock = id -> blocks.containsKey(Identifier.parse(id));
            var selected = live.withRegisteredOwners(profile, hasItem, hasBlock);
            var declared = registry.get(EXPLICIT_SOURCES);
            if (declared.isEmpty()) return selected;
            var sources = declared.get().stream().map(holder -> registry.getKey(holder.value()).toString()).sorted().toList();
            return selected.withExplicitSources(profile, sources, hasItem, hasBlock);
        }
        // Without pack declarations only the typed history needs supplementing.
        if (history.ownerItemComponents().isEmpty()) return live;
        var owners = new TreeMap<>(live.ownerItems());
        var patches = new TreeMap<>(live.ownerItemComponents());
        for (var entry : history.ownerItemComponents().entrySet()) {
            String canonical = entry.getKey();
            String target = history.ownerItems().get(canonical);
            if (registry.containsKey(Identifier.parse(target)) && registry.containsKey(Identifier.parse(canonical))) {
                owners.put(canonical, target);
                patches.put(canonical, entry.getValue());
            }
        }
        return new WorldMappings(live.items(), live.blocks(), live.returnItems(), live.returnBlocks(),
            owners, live.ownerBlocks(), patches);
    }

    WorldMappings withRegisteredOwners(WorldMappings profile, java.util.function.Predicate<String> hasItem,
            java.util.function.Predicate<String> hasBlock) {
        var selectedItems = new TreeMap<>(ownerItems);
        var selectedBlocks = new TreeMap<>(ownerBlocks);
        var components = new TreeMap<>(ownerItemComponents);
        profile.ownerItems.forEach((mirror, original) -> {
            if (hasItem.test(mirror) && hasItem.test(original)) {
                selectedItems.put(mirror, original);
                var patch = profile.ownerItemComponents.get(mirror);
                if (patch == null) components.remove(mirror);
                else components.put(mirror, patch);
            }
        });
        profile.ownerBlocks.forEach((mirror, original) -> {
            if (hasBlock.test(mirror) && hasBlock.test(original)) selectedBlocks.put(mirror, original);
        });
        return new WorldMappings(items, blocks, returnItems, returnBlocks, selectedItems, selectedBlocks, components);
    }

    /** A managed pack can opt a reviewed source into manual migration using the same pair as its verified import ledger. */
    WorldMappings withExplicitSources(WorldMappings profile, Iterable<String> sources,
            Predicate<String> hasItem, Predicate<String> hasBlock) {
        var forwardItems = new TreeMap<>(items);
        var forwardBlocks = new TreeMap<>(blocks);
        var backItems = new TreeMap<>(returnItems);
        var backBlocks = new TreeMap<>(returnBlocks);
        var selectedItems = new TreeMap<>(ownerItems);
        var selectedBlocks = new TreeMap<>(ownerBlocks);
        var components = new TreeMap<>(ownerItemComponents);
        for (String source : sources) {
            if (PackConfig.isProtectedId(source)) continue;
            String target = profile.items.get(source);
            if (target == null || !hasItem.test(source) || !hasItem.test(target)) continue;
            forwardItems.put(source, target);
            backItems.putIfAbsent(target, availableReturn(profile.returnItems, target, source, hasItem));
            if (!profile.ownerItems.containsKey(target)) {
                selectedItems.remove(target);
                components.remove(target);
            }
            if (target.equals(profile.blocks.get(source)) && hasBlock.test(source) && hasBlock.test(target)) {
                forwardBlocks.put(source, target);
                backBlocks.putIfAbsent(target, availableReturn(profile.returnBlocks, target, source, hasBlock));
                if (!profile.ownerBlocks.containsKey(target)) selectedBlocks.remove(target);
            }
        }
        return new WorldMappings(forwardItems, forwardBlocks, backItems, backBlocks, selectedItems, selectedBlocks, components);
    }

    private static String availableReturn(Map<String,String> defaults, String target, String source, Predicate<String> registered) {
        String preferred = defaults.get(target);
        return preferred != null && registered.test(preferred) ? preferred : source;
    }

    static WorldMappings read(Path world) throws IOException {
        Path path = world.resolve(FILE_NAME);
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return EMPTY;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a regular migration history file at " + path);
        }
        try (JsonReader reader = new JsonReader(Files.newBufferedReader(path, StandardCharsets.UTF_8))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            int schema = 0;
            Map<String,Map<String,String>> components = null;
            Map<String, Map<String, String>> tables = new TreeMap<>();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (name.equals("schema")) {
                    if (schema != 0 || reader.peek() != JsonToken.NUMBER) {
                        throw new IOException("Unsupported or duplicate migration history schema at " + path);
                    }
                    String version = reader.nextString();
                    if (!Set.of("1", "2").contains(version)) throw new IOException("Unsupported migration history schema at " + path);
                    schema = Integer.parseInt(version);
                } else if (name.equals("owner_item_components") && components == null) {
                    components = new TreeMap<>();
                    reader.beginObject();
                    while (reader.hasNext()) {
                        String id = reader.nextName();
                        reader.beginObject();
                        if (!reader.hasNext() || !reader.nextName().equals("ftbic:refining_material") || reader.peek() != JsonToken.STRING)
                            throw new IOException("Unknown owner item component at " + id);
                        if (components.put(id, Map.of("ftbic:refining_material", reader.nextString())) != null || reader.hasNext())
                            throw new IOException("Duplicate or unknown owner item component at " + id);
                        reader.endObject();
                    }
                    reader.endObject();
                } else {
                    if (!Set.of("items", "blocks", "return_items", "return_blocks", "owner_items", "owner_blocks").contains(name)
                            || tables.containsKey(name)) throw new IOException("Unexpected migration table " + name);
                    tables.put(name, readTable(reader, name.startsWith("return_") || name.startsWith("owner_")));
                }
            }
            reader.endObject();
            var required = Set.of("items", "blocks", "return_items", "return_blocks");
            if (schema == 0 || (schema == 1 && components != null) || !tables.keySet().containsAll(required) || tables.size() != (schema == 1 ? 4 : 6)
                    || reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IOException("Incomplete or trailing migration history at " + path);
            }
            checkHistory(tables.get("items"), tables.get("return_items"));
            checkHistory(tables.get("blocks"), tables.get("return_blocks"));
            return new WorldMappings(tables.get("items"), tables.get("blocks"),
                tables.get("return_items"), tables.get("return_blocks"),
                tables.getOrDefault("owner_items", Map.of()), tables.getOrDefault("owner_blocks", Map.of()),
                components == null ? Map.of() : components);
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new IOException("Invalid migration history at " + path, e);
        }
    }

    private static void checkHistory(Map<String, String> installed, Map<String, String> removed) throws IOException {
        var assigned = new TreeMap<>(installed);
        for (var entry : removed.entrySet()) {
            if (entry.getKey().equals(SALT_DEPOSIT) && entry.getValue().equals(NATIVE_SALT)
                    && SALT_STORAGE.equals(installed.get(NATIVE_SALT))) continue;
            String canonical = assigned.putIfAbsent(entry.getValue(), entry.getKey());
            if (canonical != null && !canonical.equals(entry.getKey())) {
                throw new IOException("Conflicting migration history for " + entry.getValue());
            }
        }
    }

    private static Map<String, String> readTable(JsonReader reader, boolean reverse) throws IOException {
        Map<String, String> values = new TreeMap<>();
        reader.beginObject();
        while (reader.hasNext()) {
            String from = reader.nextName();
            if (reader.peek() != JsonToken.STRING) throw new IOException("Expected item or block ID for " + from);
            String to = reader.nextString();
            Identifier source = Identifier.tryParse(reverse ? to : from);
            Identifier target = Identifier.tryParse(reverse ? from : to);
            if (from.indexOf(':') < 1 || to.indexOf(':') < 1 || source == null || target == null
                    || !target.getNamespace().equals(ReSource.ID) || source.getNamespace().equals(ReSource.ID)
                    || values.putIfAbsent(from, to) != null) {
                throw new IOException("Invalid or duplicate migration association " + from + " -> " + to);
            }
        }
        reader.endObject();
        return values;
    }

    /** Writes only into the caller's prepared copy. Failure leaves the previous file intact. */
    public void write(Path outputWorld) throws IOException {
        var json = new JsonObject();
        var gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        boolean explicitOwners = !ownerItems.isEmpty() || !ownerBlocks.isEmpty();
        json.addProperty("schema", explicitOwners ? 2 : 1);
        if (explicitOwners) {
            json.add("owner_items", gson.toJsonTree(ownerItems));
            if (!ownerItemComponents.isEmpty()) json.add("owner_item_components", gson.toJsonTree(ownerItemComponents));
            json.add("owner_blocks", gson.toJsonTree(ownerBlocks));
        }
        json.add("items", gson.toJsonTree(items));
        json.add("blocks", gson.toJsonTree(blocks));
        json.add("return_items", gson.toJsonTree(returnItems));
        json.add("return_blocks", gson.toJsonTree(returnBlocks));
        ByteBuffer bytes = StandardCharsets.UTF_8.encode(gson.toJson(json) + "\n");
        Path path = outputWorld.resolve(FILE_NAME);
        Path temp = Files.createTempFile(outputWorld, ".resourceunified-materials-", ".tmp");
        try {
            try (var file = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                while (bytes.hasRemaining()) file.write(bytes);
                file.force(true);
            }
            try {
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
