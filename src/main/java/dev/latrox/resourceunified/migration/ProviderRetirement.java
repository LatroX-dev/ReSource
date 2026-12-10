package dev.latrox.resourceunified.migration;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.pack.ComponentGuard;
import dev.latrox.resourceunified.pack.SelectionResolver;
import dev.latrox.resourceunified.migration.retire.RetiredMaterials;
import dev.latrox.resourceunified.migration.retire.RetiredMining;
import dev.latrox.resourceunified.migration.retire.RetiredRecipes;
import dev.latrox.resourceunified.migration.retire.RetiredWorldgen;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.AddPackFindersEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModInfo;

/** Freezes the departing suppliers' active data in the same transaction as the world conversion. */
public final class ProviderRetirement {
    private static final String ZIP = "resourceunified-retained.zip";
    private static final String MARKER = "resourceunified-retained.json";
    private static final String FORMS = "data/resourceunified/tags/item/retained_forms.json";
    private static final String PACK = "file/" + ZIP;
    private static final String PRESET = "resourceunified:provider_preset";
    private static final String PREFIX = "Remove material providers: ";
    static final ProviderRetirement NONE = new ProviderRetirement(Set.of(), Map.of());
    private final Set<String> providers;
    private final Map<String, JsonElement> resources;

    private ProviderRetirement(Set<String> providers, Map<String, JsonElement> resources) {
        this.providers = Set.copyOf(providers);
        this.resources = Map.copyOf(resources);
    }

    /** A pack author can install one saved provider snapshot as the default for this profile. */
    public static void addProfilePack(AddPackFindersEvent event) {
        if (event.getPackType() != PackType.SERVER_DATA) return;
        var path = FMLPaths.CONFIGDIR.get().resolve("resourceunified/provider-preset.zip");
        if (Files.notExists(path) || RetirementPolicy.SUPPORTED.stream().anyMatch(ModList.get()::isLoaded)) return;
        event.addRepositorySource(consumer -> {
            var info = new PackLocationInfo(PRESET, Component.literal("ReSource provider preset"), PackSource.BUILT_IN,
                java.util.Optional.empty());
            var pack = Pack.readMetaAndCreate(info, new FilePackResources.FileResourcesSupplier(path), PackType.SERVER_DATA,
                new PackSelectionConfig(true, Pack.Position.TOP, false));
            if (pack == null) throw new IllegalStateException("Unreadable ReSource provider preset: " + path);
            consumer.accept(pack);
        });
    }

    /** A migrated world's settings take precedence over a profile template, including absent features. */
    public static java.util.List<Pack> selectWorldPack(java.util.List<Pack> packs) {
        Pack preset = packs.stream().filter(p -> p.getId().equals(PRESET)).findFirst().orElse(null);
        if (preset == null) return packs;
        if (packs.stream().anyMatch(p -> p.getId().equals(PACK)))
            return packs.stream().filter(p -> p != preset).toList();

        // Existing worlds may have saved the optional pack above the author's recipe overrides.
        // Shift only the template and preserve the relative order of every other pack.
        for (int i = 0; i < packs.size(); i++) {
            Pack current = packs.get(i);
            if (current == preset) break;
            if (PresetOrder.BEFORE.contains(current.getId())) {
                var ordered = new java.util.ArrayList<>(packs);
                ordered.remove(preset);
                ordered.add(i, preset);
                return java.util.List.copyOf(ordered);
            }
        }
        return packs;
    }

    private static final class PresetOrder {
        private static final Set<String> BEFORE = read();

        private static Set<String> read() {
            Path path = FMLPaths.CONFIGDIR.get().resolve("resourceunified/provider-preset-before.txt");
            if (Files.notExists(path)) return Set.of();
            try (var lines = Files.lines(path)) {
                return lines.map(String::strip).filter(s -> !s.isEmpty() && !s.startsWith("#"))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read material provider pack order: " + path, e);
            }
        }
    }

    static Set<String> active() {
        var active = new TreeSet<String>();
        for (String id : RetirementPolicy.providers()) if (ModList.get().isLoaded(id)) active.add(id);
        return active;
    }

    public static boolean awaitingInstall(Path world) {
        var providers = active();
        if (providers.isEmpty()) return false;
        try {
            return !recorded(world).containsAll(providers);
        } catch (IOException e) {
            // The chosen action will report the damaged world pack before stopping the server.
            return true;
        }
    }

    static WorldMappings includeMaterials(MinecraftServer server, WorldMappings base, Set<String> providers) throws IOException {
        if (providers.isEmpty()) return base;
        var materials = RetiredMaterials.resolve(server, providers);
        var items = new TreeMap<>(base.items());
        var blocks = new TreeMap<>(base.blocks());
        var backItems = new TreeMap<>(base.returnItems());
        var backBlocks = new TreeMap<>(base.returnBlocks());
        merge(items, backItems, materials.items());
        merge(blocks, backBlocks, materials.blocks());
        return new WorldMappings(items, blocks, backItems, backBlocks,
            base.ownerItems(), base.ownerBlocks(), base.ownerItemComponents());
    }

    private static void merge(Map<String, String> forward, Map<String, String> reverse,
                              Map<String, String> retired) {
        forward.putAll(retired);
        reverse.entrySet().removeIf(e -> retired.containsKey(e.getValue()) && !e.getKey().equals(retired.get(e.getValue())));
        new TreeMap<>(retired).forEach((source, target) -> reverse.putIfAbsent(target, source));
    }

    static void checkDependencies(Set<String> providers) throws IOException {
        if (providers.isEmpty()) return;
        for (var mod : ModList.get().getMods()) {
            if (providers.contains(mod.getModId())) continue;
            for (var dependency : mod.getDependencies()) {
                if (dependency.getType() == IModInfo.DependencyType.REQUIRED && providers.contains(dependency.getModId())) {
                    throw new IOException(mod.getModId() + " requires " + dependency.getModId()
                        + ". Install a compatible version of the dependent mod before retiring its provider.");
                }
            }
        }
    }

    private static void checkRemainingSelections(Set<String> providers, Map<String, String> materials) throws IOException {
        var config = ReSource.packConfig();
        if (config.selections().isEmpty()) return;
        var live = SelectionResolver.liveView(null);
        var afterRemoval = new SelectionResolver.RegistryView() {
            public boolean isModLoaded(String id) { return !providers.contains(id) && live.isModLoaded(id); }
            public boolean itemExists(Identifier id) { return !providers.contains(id.getNamespace()) && live.itemExists(id); }
            public java.util.List<Identifier> tagItems(Identifier tag) {
                return live.tagItems(tag).stream().map(id -> providers.contains(id.getNamespace())
                    ? Identifier.parse(materials.getOrDefault(id.toString(), id.toString())) : id)
                    .filter(this::itemExists).distinct().toList();
            }
            public ComponentGuard.CheckResult checkPrototype(Identifier from, Identifier to, Set<Identifier> ignored) {
                return live.checkPrototype(from, to, ignored);
            }
            public int maxStackSize(Identifier id) { return live.maxStackSize(id); }
        };
        var errors = SelectionResolver.resolve(config, afterRemoval).fatalErrors();
        if (!errors.isEmpty()) throw new IOException("Pack material selections would fail after provider removal: " + String.join(", ", errors));
    }

    static ProviderRetirement capture(MinecraftServer server, Path world, WorldMappings mapping, boolean remove) throws IOException {
        var providers = active();
        if (remove) {
            restoredProviders(world);
            return NONE;
        }
        recorded(world);
        if (providers.isEmpty()) return NONE;
        var items = mapping.installItems();
        var blocks = mapping.installBlocks();
        checkRemainingSelections(providers, items);
        var resources = new TreeMap<>(RetiredWorldgen.capture(server, providers, blocks));
        RetiredRecipes.capture(server, providers, items, resources);
        RetiredMining.capture(server, providers, new RetiredMaterials(items, blocks), resources);
        var forms = new TreeSet<String>();
        items.forEach((source, target) -> { if (belongs(source, providers) && target.startsWith("resourceunified:")) forms.add(target); });
        resources.put(FORMS, formTag(forms));
        return new ProviderRetirement(providers, resources);
    }

    /** A committed world's own receipt governs its return even when the profile opt-in has since been removed. */
    static Set<String> restoredProviders(Path world) throws IOException {
        var providers = recorded(world);
        var missing = providers.stream().filter(id -> !ModList.get().isLoaded(id)).toList();
        if (!missing.isEmpty())
            throw new IOException("Restore these material providers before removing ReSource: " + String.join(", ", missing));
        return providers;
    }

    static boolean belongs(String id, Set<String> providers) {
        int split = id.indexOf(':');
        return split > 0 && providers.contains(id.substring(0, split));
    }

    Set<String> providers() { return providers; }

    private static JsonObject formTag(Set<String> ids) {
        var tag = new JsonObject();
        var values = new JsonArray();
        ids.forEach(values::add);
        tag.add("values", values);
        return tag;
    }

    static boolean matchesSnapshot(Path world, Set<String> providers, String hash) throws IOException {
        return recorded(world, hash).equals(providers);
    }

    static Set<String> recorded(Path world) throws IOException {
        return recorded(world, null);
    }

    private static Set<String> recorded(Path world, String expectedHash) throws IOException {
        var path = world.resolve(MARKER);
        var zip = world.resolve("datapacks").resolve(ZIP);
        var result = new TreeSet<String>();
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS) && Files.notExists(zip, LinkOption.NOFOLLOW_LINKS)) return result;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 4096
                || !Files.isRegularFile(zip, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Incomplete retained material pack");
        try (var reader = Files.newBufferedReader(path)) {
            var record = JsonParser.parseReader(reader).getAsJsonObject();
            String hash = record.get("sha256").getAsString();
            if (record.get("schema").getAsInt() != 1 || (expectedHash != null && !expectedHash.equals(hash))
                    || !WorldTransaction.hash(zip).equals(hash))
                throw new IOException("Retained material pack was modified. Restore the matching pack and migration record.");
            for (var id : record.getAsJsonArray("providers")) {
                if (!RetirementPolicy.SUPPORTED.contains(id.getAsString()) || !result.add(id.getAsString()))
                    throw new IOException("Unexpected retained provider " + id);
            }
            if (result.isEmpty()) throw new IOException("Empty retained provider record");
        } catch (RuntimeException e) { throw new IOException("Invalid retained material pack record", e); }
        return result;
    }

    /** Called only on the prepared world. The caller commits both the archive and activation journalled. */
    String apply(Path world, boolean remove) throws IOException {
        var previous = recorded(world);
        if (providers.isEmpty() && (!remove || previous.isEmpty())) return "";
        Path zip = world.resolve("datapacks").resolve(ZIP);
        Path marker = world.resolve(MARKER);
        if (remove) {
            Files.delete(zip);
            Files.delete(marker);
        } else {
            var merged = new TreeMap<String, JsonElement>();
            if (!previous.isEmpty()) {
                try (var existing = new ZipFile(zip.toFile())) {
                    for (var entry : java.util.Collections.list(existing.entries())) {
                        try (var reader = new java.io.InputStreamReader(existing.getInputStream(entry), StandardCharsets.UTF_8)) {
                            merged.put(entry.getName(), JsonParser.parseReader(reader));
                        }
                    }
                }
            }
            var forms = new TreeSet<String>();
            for (var source : java.util.List.of(merged, resources)) {
                var tag = source.get(FORMS);
                if (tag != null) tag.getAsJsonObject().getAsJsonArray("values").forEach(e -> forms.add(e.getAsString()));
            }
            boolean additionalProviders = !providers.containsAll(previous);
            resources.forEach((name, value) -> {
                var old = merged.get(name);
                if (additionalProviders && old != null && name.contains("/tags/") && !name.equals(FORMS)) {
                    merged.put(name, mergeTag(old.getAsJsonObject(), value.getAsJsonObject(), providers));
                } else {
                    merged.put(name, value);
                }
            });
            merged.put(FORMS, formTag(forms));
            var format = SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA);
            var version = new JsonArray();
            version.add(format.major());
            version.add(format.minor());
            var pack = new JsonObject();
            pack.addProperty("description", "ReSource material providers retained for this world");
            pack.add("min_format", version);
            pack.add("max_format", version);
            var meta = new JsonObject();
            meta.add("pack", pack);
            merged.put("pack.mcmeta", meta);
            Files.createDirectories(zip.getParent());
            try (var out = new ZipOutputStream(Files.newOutputStream(zip))) {
                for (var file : merged.entrySet()) {
                    String name = file.getKey();
                    if (!name.equals("pack.mcmeta") && (!name.matches("data/[a-z0-9._/-]+\\.json")
                            || name.contains("..") || name.contains("//"))) throw new IOException("Invalid retained pack entry " + name);
                    var entry = new ZipEntry(name);
                    entry.setTimeLocal(java.time.LocalDateTime.of(2000, 1, 1, 0, 0));
                    out.putNextEntry(entry);
                    out.write(file.getValue().toString().getBytes(StandardCharsets.UTF_8));
                    out.closeEntry();
                }
            }
            previous.addAll(providers);
            var manifest = new JsonObject();
            manifest.addProperty("schema", 1);
            manifest.addProperty("sha256", WorldTransaction.hash(zip));
            var mods = new JsonArray();
            previous.forEach(mods::add);
            manifest.add("providers", mods);
            Files.writeString(marker, manifest.toString());
        }
        configure(world.resolve("level.dat"), remove, previous);
        if (Files.exists(world.resolve("level.dat_old"))) configure(world.resolve("level.dat_old"), remove, previous);
        return remove ? "" : "\n" + PREFIX + String.join(", ", new TreeSet<>(providers));
    }

    /** Install a pack-author snapshot only into a staged copy, before Minecraft reads the world pack list. */
    static void installSnapshot(Path world, Set<String> providers, Path archive, String expectedHash) throws IOException {
        installSnapshot(world, providers, archive, expectedHash, false);
    }

    static void installSnapshot(Path world, Set<String> providers, Path archive, String expectedHash, boolean automatic) throws IOException {
        if (!recorded(world).isEmpty()) throw new IOException("This world already has a retained provider pack");
        Path zip = world.resolve("datapacks").resolve(ZIP);
        Files.createDirectories(zip.getParent());
        Files.copy(archive, zip);
        if (!expectedHash.equals(WorldTransaction.hash(zip))) throw new IOException("Retained archive changed during import");
        var marker = new JsonObject();
        marker.addProperty("schema", 1);
        if (automatic) marker.addProperty("automatic_import", true);
        marker.addProperty("sha256", expectedHash);
        var mods = new JsonArray();
        new TreeSet<>(providers).forEach(mods::add);
        marker.add("providers", mods);
        Files.writeString(world.resolve(MARKER), marker.toString(), java.nio.file.StandardOpenOption.CREATE_NEW);
        configure(world.resolve("level.dat"), false, providers, true);
        if (Files.exists(world.resolve("level.dat_old"))) configure(world.resolve("level.dat_old"), false, providers, true);
    }

    /** Replace a pinned earlier snapshot only in the transaction's already backed-up working copy. */
    static void replaceSnapshot(Path staged, Set<String> providers, Path archive, String hash, String previousHash) throws IOException {
        if (!matchesSnapshot(staged, providers, previousHash)) throw new IOException("Unsupported world material snapshot");
        // The pack keeps its ID. Re-enabling it would move it above the world's recipe overrides.
        Path zip = staged.resolve("datapacks").resolve(ZIP);
        Files.copy(archive, zip, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        if (!hash.equals(WorldTransaction.hash(zip))) throw new IOException("Retained archive changed during upgrade");
        Path marker = staged.resolve(MARKER);
        var record = JsonParser.parseString(Files.readString(marker)).getAsJsonObject();
        record.addProperty("sha256", hash);
        Files.writeString(marker, record.toString());
    }

    /** Compose two additive snapshots when another supplier is retired in a later migration. */
    static JsonObject mergeTag(JsonObject previous, JsonObject next, Set<String> retiring) {
        if (next.has("replace") && next.get("replace").getAsBoolean()) return next;
        var values = new TreeMap<String, JsonElement>();
        var removed = new TreeMap<String, JsonElement>();
        for (var layer : java.util.List.of(previous, next)) {
            for (String action : java.util.List.of("values", "remove")) {
                var entries = layer.getAsJsonArray(action);
                if (entries == null) continue;
                for (var entry : entries) {
                    var id = entry.isJsonPrimitive() ? entry.getAsString() : entry.getAsJsonObject().get("id").getAsString();
                    if (layer == previous && belongs(id.startsWith("#") ? id.substring(1) : id, retiring)) continue;
                    if (action.equals("values")) {
                        removed.remove(id);
                        values.put(id, entry);
                    } else {
                        values.remove(id);
                        removed.put(id, entry);
                    }
                }
            }
        }
        var result = next.deepCopy();
        if (previous.has("replace")) result.add("replace", previous.get("replace"));
        var added = new JsonArray();
        values.values().forEach(added::add);
        result.add("values", added);
        var subtracted = new JsonArray();
        removed.values().forEach(subtracted::add);
        if (!subtracted.isEmpty()) result.add("remove", subtracted);
        return result;
    }

    private static void configure(Path path, boolean remove, Set<String> providers) throws IOException {
        configure(path, remove, providers, false);
    }

    private static void configure(Path path, boolean remove, Set<String> providers, boolean allowDefault) throws IOException {
        var root = NbtIo.readCompressed(path, NbtAccounter.create(256L << 20));
        var data = root.getCompound("Data").orElseThrow(() -> new IOException("Missing world data in " + path.getFileName()));
        if (allowDefault && !data.contains("DataPacks")) {
            // The Minecraft codec decodes an absent field as vanilla enabled, no disabled packs.
            var defaults = new net.minecraft.nbt.CompoundTag();
            var enabled = new net.minecraft.nbt.ListTag();
            enabled.add(StringTag.valueOf("vanilla"));
            defaults.put("Enabled", enabled);
            defaults.put("Disabled", new net.minecraft.nbt.ListTag());
            data.put("DataPacks", defaults);
        }
        var packs = data.getCompound("DataPacks").orElseThrow(() -> new IOException("Missing datapack settings in " + path.getFileName()));
        for (String key : java.util.List.of("Enabled", "Disabled")) {
            var list = packs.getList(key).orElseThrow(() -> new IOException("Invalid datapack list " + key));
            for (var value : list) if (!(value instanceof StringTag)) throw new IOException("Invalid datapack ID in " + key);
            list.removeIf(value -> PACK.equals(value.asString().orElse("")) || (!remove
                && providers.stream().anyMatch(id -> ("mod/" + id).equals(value.asString().orElse("")))));
            if (!remove && key.equals("Enabled")) list.add(StringTag.valueOf(PACK));
        }
        NbtIo.writeCompressed(root, path);
    }

    public static String receiptProviders(String receipt) {
        return receipt.lines().filter(line -> line.startsWith(PREFIX)).map(line -> line.substring(PREFIX.length()))
            .findFirst().orElse("");
    }
}
