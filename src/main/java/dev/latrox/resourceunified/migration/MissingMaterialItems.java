package dev.latrox.resourceunified.migration;

import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.pack.ComponentGuard;
import dev.latrox.resourceunified.pack.MaterialFamilies;
import dev.latrox.resourceunified.pack.MaterialForm;
import dev.latrox.resourceunified.pack.PackConfig;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.jspecify.annotations.Nullable;

/** Saved item IDs need to be resolved before Minecraft decodes container contents. */
@EventBusSubscriber(modid = ReSource.ID)
public final class MissingMaterialItems {
    public static final String PRESERVED_ITEM = "resourceunified:preserved_material";
    static final String HISTORY = "resourceunified-item-history.tsv";
    private static final Set<String> BUILTIN_FORMS = builtInForms();
    private static final Map<String,String> LEGACY = catalogue();
    private static final TagKey<Item> ACTIVE = TagKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath(ReSource.ID, "active_material_forms"));
    private record Snapshot(Set<String> forms, Set<String> sources, Map<String,String> replacements,
                            Map<String,String> portable) {}
    private static final Snapshot EMPTY = new Snapshot(Set.of(), Set.of(), Map.of(), Map.of());
    private static volatile Snapshot current = EMPTY;
    private static MinecraftServer running;

    private MissingMaterialItems() {}

    public static @Nullable String replacement(String item) {
        Snapshot view = current;
        String target = view.replacements.get(item);
        if (target != null || view == EMPTY || !external(item)) return target;
        // An unfamiliar material-shaped ID on the very first load has no provenance or
        // prototype yet. Protect it verbatim, but never infer a playable equivalent.
        Identifier id = Identifier.tryParse(item);
        if (id == null || !unclassifiedMaterial(id, view.forms) || BuiltInRegistries.ITEM.containsKey(id)) return null;
        return PRESERVED_ITEM;
    }
    public static @Nullable String portableTarget(String canonical) { return current.portable.get(canonical); }
    public static boolean isMaterialForm(String item) {
        Snapshot view = current;
        if (view != EMPTY) return view.forms.contains(item);
        // Pre-open imports and post-shutdown staged conversions run outside the server lifecycle.
        Identifier id = Identifier.tryParse(item);
        return id != null && declared(id) && BuiltInRegistries.ITEM.containsKey(id);
    }
    public static boolean isTrackedItem(String item) {
        Snapshot view = current;
        return view.forms.contains(item) || view.sources.contains(item);
    }

    @SubscribeEvent
    public static void onStart(ServerAboutToStartEvent event) {
        current = EMPTY;
        running = event.getServer();
        refresh(running);
    }

    @SubscribeEvent
    public static void onReload(OnDatapackSyncEvent event) {
        if (event.getPlayer() == null && event.getPlayerList().getServer() == running) refresh(running);
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent event) {
        if (event.getServer() == running) {
            running = null;
            current = EMPTY;
        }
    }

    private static void refresh(MinecraftServer server) {
        try {
            Path world = server.getWorldPath(LevelResource.ROOT);
            Path file = world.resolve(HISTORY);
            var prior = new TreeMap<String,String>();
            if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Expected an ordinary file for saved material identities: " + file);
                try (var reader = Files.newBufferedReader(file)) { read(reader, prior); }
            }

            var registry = server.registryAccess().lookupOrThrow(Registries.ITEM);
            var forms = new HashSet<String>();
            for (var id : registry.keySet()) {
                if (declared(id)) forms.add(id.toString());
            }
            var history = WorldMappings.read(world);
            var profile = DirectWorldImport.enabled() ? DirectWorldImport.configuredMappings() : null;
            var declared = new HashMap<String,String>();
            collectMappings(declared, history, forms);
            if (profile != null) collectMappings(declared, profile, forms);

            var candidates = new HashMap<>(LEGACY);
            // Old mappings prove that the item was a material. If the original is already
            // gone its prototype cannot be inspected. Keep the entire item in that case.
            declared.forEach((source, target) -> candidates.compute(source, (id, verified) ->
                target.equals(verified) ? verified : PRESERVED_ITEM));
            var observed = new TreeMap<>(prior);
            var tags = new HashMap<String,Set<String>>();
            for (var tag : registry.listTags().toList()) {
                var id = tag.key().location();
                if (!Set.of("c", "forge").contains(id.getNamespace())) continue;
                String[] parts = id.getPath().split("/", 2);
                MaterialForm form = switch (parts[0]) {
                    case "ingots" -> MaterialForm.INGOT;
                    case "raw_materials" -> MaterialForm.RAW;
                    case "nuggets" -> MaterialForm.NUGGET;
                    case "dusts" -> MaterialForm.DUST;
                    case "gems" -> MaterialForm.GEM;
                    case "storage_blocks" -> parts.length == 2 && parts[1].startsWith("raw_")
                        ? MaterialForm.RAW_BLOCK : MaterialForm.BLOCK;
                    default -> null;
                };
                if (form == null) continue;
                boolean blockForm = form == MaterialForm.BLOCK || form == MaterialForm.RAW_BLOCK;
                String matKey = tagMaterialKey(parts, form);
                String target = matKey != null ? form.defaultId(matKey).toString() : null;
                for (var holder : tag.contents()) {
                    String source = registry.getKey(holder.value()).toString();
                    if (!external(source) || (holder.value() instanceof BlockItem) != blockForm) continue;
                    Set<String> identities = tags.computeIfAbsent(source, ignored -> new HashSet<>());
                    if (target != null) identities.add(target);
                }
            }

            var sources = new HashSet<>(candidates.keySet());
            sources.addAll(tags.keySet());
            sources.addAll(prior.keySet());
            var usable = new TreeMap<String,String>();
            for (String source : sources) {
                Item item = item(registry, source);
                if (item == null) continue;
                String candidate = declared.get(source);
                if (candidate == null) candidate = LEGACY.get(source);
                Set<String> tagged = tags.getOrDefault(source, Set.of());
                if (candidate == null && tagged.size() == 1) {
                    String taggedTarget = tagged.iterator().next();
                    String material = material(taggedTarget);
                    String formKey = formKey(taggedTarget);
                    if (material != null && formKey != null) {
                        String path = Identifier.parse(source).getPath();
                        if (MaterialCandidates.matchesForm(path, material, formKey) || path.equals(material)
                            || path.equals(formKey + "/" + material) || path.equals(formKey + "s/" + material))
                            candidate = taggedTarget;
                    }
                }
                // Independent explicit aliases can identify otherwise irregular source names.
                // Conflicting common tags or a functional subclass are evidence against merging.
                Item targetItem = candidate == null ? null : item(registry, candidate);
                String choice = candidate != null && forms.contains(candidate) && !PackConfig.isProtectedId(source)
                    && (tagged.isEmpty() || tagged.size() == 1 && tagged.contains(candidate))
                    && sameKind(item, targetItem) && plain(item) && plain(targetItem) ? candidate : PRESERVED_ITEM;
                if (LEGACY.getOrDefault(source, "").equals(PRESERVED_ITEM)) choice = PRESERVED_ITEM;
                if (!choice.equals(LEGACY.get(source)) || prior.containsKey(source))
                    observed.merge(source, choice, MissingMaterialItems::agree);
                if (choice.equals(observed.getOrDefault(source,choice)) && !choice.equals(PRESERVED_ITEM))
                    usable.put(source,choice);
            }
            if (!prior.equals(observed)) save(file, observed);
            candidates.putAll(observed);

            var replacements = new HashMap<String,String>();
            for (var entry : candidates.entrySet()) {
                if (item(registry,entry.getKey()) != null) continue;
                String fallback = entry.getValue();
                replacements.put(entry.getKey(), forms.contains(fallback) && plain(item(registry, fallback))
                    ? fallback : PRESERVED_ITEM);
            }
            boolean managed = registry.get(MaterialCandidates.EXTERNALLY_MANAGED).isPresent();
            Map<String,String> owners = managed && profile != null ? profile.ownerItems() : history.ownerItems();
            var active = registry.get(ACTIVE);
            var shared = managed && active.isPresent() ? Set.<String>of() : MaterialFamilies.shared(server.registryAccess(), null);
            var exclusive = new HashMap<String,String>();
            owners.forEach((canonical, source) -> {
                if (!canonical.equals(usable.get(source)) || shared.contains(material(canonical))) return;
                if (active.isPresent() && registry.get(Identifier.parse(canonical)).filter(active.get()::contains).isPresent()) return;
                exclusive.put(canonical,source);
            });
            replacements.replaceAll((id,canonical) -> exclusive.getOrDefault(canonical,canonical));
            replacements.putAll(exclusive);

            var portable = new HashMap<String,String>();
            Set<String> retiring = ProviderRetirement.active();
            usable.forEach((source, canonical) -> {
                if (!retiring.contains(Identifier.parse(source).getNamespace())) portable.putIfAbsent(canonical, source);
            });
            // Apply choices in ascending priority. Never return an absent or unverified original.
            prefer(portable, usable, owners, retiring);
            if (profile != null) prefer(portable, usable, profile.returnItems(), retiring);
            prefer(portable, usable, history.returnItems(), retiring);
            current = new Snapshot(Set.copyOf(forms), Set.copyOf(sources), Map.copyOf(replacements), Map.copyOf(portable));
        } catch (IOException error) {
            throw new UncheckedIOException("Cannot read or preserve this world's material item identities", error);
        }
    }

    private static void prefer(Map<String,String> result, Map<String,String> usable,
                               Map<String,String> choices, Set<String> retiring) {
        choices.forEach((canonical,source) -> {
            if (canonical.equals(usable.get(source)) && !retiring.contains(Identifier.parse(source).getNamespace()))
                result.put(canonical,source);
        });
    }

    private static void collectMappings(Map<String,String> choices, WorldMappings mapping, Set<String> forms) {
        mapping.items().forEach((source,target) -> add(choices, source, target, forms));
        mapping.returnItems().forEach((target,source) -> add(choices, source, target, forms));
        mapping.ownerItems().forEach((target,source) -> add(choices, source, target, forms));
    }

    private static void add(Map<String,String> choices, String source, String target, Set<String> forms) {
        if (external(source) && forms.contains(target)) choices.merge(source,target,MissingMaterialItems::agree);
    }

    private static boolean sameKind(@Nullable Item a, @Nullable Item b) {
        return a != null && b != null && (a instanceof BlockItem) == (b instanceof BlockItem);
    }

    private static boolean plain(@Nullable Item item) {
        if (item == null) return false;
        if (item.getClass() == Item.class) {
            return ComponentGuard.checkPrototypeCompatibility(item, Items.BRICK, Set.of()).allowed();
        }
        if (item instanceof BlockItem bi) {
            var block = bi.getBlock();
            return !(block instanceof EntityBlock)
                && block.defaultBlockState().getProperties().isEmpty()
                && ComponentGuard.checkPrototypeCompatibility(item, Items.IRON_BLOCK, Set.of()).allowed();
        }
        return false;
    }

    private static @Nullable Item item(Registry<Item> registry, String id) {
        return registry.getOptional(Identifier.parse(id)).orElse(null);
    }

    private static String agree(String a, String b) { return a.equals(b) ? a : PRESERVED_ITEM; }

    private static boolean unclassifiedMaterial(Identifier id, Set<String> forms) {
        String path = id.getPath();
        if (path.endsWith("_ingot") || path.startsWith("ingot_") || path.startsWith("ingots/")
                || path.startsWith("ingot/") || path.endsWith("_raw_ore") || path.startsWith("raw_materials/")) return true;
        // raw_* is also used for food, blocks and hundreds of unrelated items.
        return path.startsWith("raw_") && forms.contains(ReSource.ID + ":" + path);
    }

    private static boolean declared(Identifier id) {
        if (!id.getNamespace().equals(ReSource.ID) || PRESERVED_ITEM.equals(id.toString())) return false;
        if (BUILTIN_FORMS.contains(id.toString())) return true;
        var custom = ReSource.customMaterials().byPath().get(id.getPath());
        return custom != null && Set.of(
            MaterialForm.INGOT, MaterialForm.RAW, MaterialForm.NUGGET, MaterialForm.DUST,
            MaterialForm.GEM, MaterialForm.BLOCK, MaterialForm.RAW_BLOCK).contains(custom.form());
    }

    private static Set<String> builtInForms() {
        var ids = new HashSet<String>();
        var itemCategories = Set.of("ingots", "raw_materials", "nuggets", "dusts", "gems");
        try (var reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
            MissingMaterialItems.class.getResourceAsStream("/resourceunified/material_tags.tsv")), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                String[] row = line.split("\t");
                if ((row[0].equals("item") && itemCategories.contains(row[1]))
                        || (row[0].equals("block") && row[1].equals("storage_blocks"))) {
                    ids.add(row[3]);
                }
            }
        } catch (IOException error) { throw new ExceptionInInitializerError(error); }
        return Set.copyOf(ids);
    }

    static @Nullable String tagMaterialKey(String[] parts, MaterialForm form) {
        if (parts.length != 2 || parts[1].contains("/")) return null;
        if (parts[0].equals("storage_blocks") && parts[1].equals("raw")) return null;
        String matKey = form == MaterialForm.RAW_BLOCK ? parts[1].substring(4) : parts[1];
        return matKey.isEmpty() ? null : matKey;
    }

    static @Nullable String materialFromPath(String path) {
        if (path.startsWith("raw_") && path.endsWith("_block")) {
            return path.length() > 10 ? path.substring(4, path.length() - 6) : null;
        }
        if (path.endsWith("_block")) return path.length() > 6 ? path.substring(0, path.length() - 6) : null;
        if (path.endsWith("_ingot")) return path.length() > 6 ? path.substring(0, path.length() - 6) : null;
        if (path.endsWith("_nugget")) return path.length() > 7 ? path.substring(0, path.length() - 7) : null;
        if (path.endsWith("_dust")) return path.length() > 5 ? path.substring(0, path.length() - 5) : null;
        if (path.endsWith("_gem")) return path.length() > 4 ? path.substring(0, path.length() - 4) : null;
        if (path.startsWith("raw_")) return path.length() > 4 ? path.substring(4) : null;
        return null;
    }

    static @Nullable String formKeyFromPath(String path) {
        if (path.startsWith("raw_") && path.endsWith("_block")) {
            return path.length() > 10 ? "raw_block" : null;
        }
        if (path.endsWith("_block")) return path.length() > 6 ? "block" : null;
        if (path.endsWith("_ingot")) return path.length() > 6 ? "ingot" : null;
        if (path.endsWith("_nugget")) return path.length() > 7 ? "nugget" : null;
        if (path.endsWith("_dust")) return path.length() > 5 ? "dust" : null;
        if (path.endsWith("_gem")) return path.length() > 4 ? "gem" : null;
        if (path.startsWith("raw_")) return path.length() > 4 ? "raw" : null;
        return null;
    }

    private static @Nullable String material(String canonical) {
        String path = Identifier.parse(canonical).getPath();
        var custom = ReSource.customMaterials().byPath().get(path);
        if (custom != null) return custom.material().id();
        return materialFromPath(path);
    }

    private static @Nullable String formKey(String canonical) {
        String path = Identifier.parse(canonical).getPath();
        var custom = ReSource.customMaterials().byPath().get(path);
        if (custom != null) return custom.form().key();
        return formKeyFromPath(path);
    }

    private static boolean external(String id) { return id.indexOf(':') > 0 && !id.startsWith("minecraft:") && !id.startsWith(ReSource.ID + ":"); }

    private static Map<String,String> catalogue() {
        var entries = new TreeMap<String,String>();
        try (var reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
            MissingMaterialItems.class.getResourceAsStream("/resourceunified/legacy_material_items.tsv")), StandardCharsets.UTF_8))) {
            read(reader,entries);
        } catch (IOException error) { throw new ExceptionInInitializerError(error); }
        return Map.copyOf(entries);
    }

    private static void read(BufferedReader reader, Map<String,String> entries) throws IOException {
        for (String line; (line = reader.readLine()) != null;) {
            String[] fields = line.split("\t",-1);
            if (fields.length != 2 || !valid(fields[0]) || !external(fields[0]))
                throw new IOException("Invalid material item identity");
            String target = fields[1];
            if (target.equals("-")) target = PRESERVED_ITEM;
            else if (!valid(target) || !target.startsWith(ReSource.ID + ":"))
                throw new IOException("Invalid material item fallback for " + fields[0]);
            if (entries.putIfAbsent(fields[0],target) != null) throw new IOException("Duplicate material item " + fields[0]);
        }
    }

    private static boolean valid(String id) { return id.indexOf(':') > 0 && Identifier.tryParse(id) != null; }

    private static void save(Path path, Map<String,String> entries) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        var sb = new StringBuilder();
        for (var entry : entries.entrySet()) {
            sb.append(entry.getKey()).append('\t')
                .append(entry.getValue().equals(PRESERVED_ITEM) ? "-" : entry.getValue())
                .append('\n');
        }
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.createTempFile(parent != null ? parent : Path.of("."), ".resourceunified-items-", ".tmp");
        try {
            try (var ch = java.nio.channels.FileChannel.open(tmp, java.nio.file.StandardOpenOption.WRITE,
                    java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
                var buf = java.nio.ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) ch.write(buf);
                ch.force(true);
            }
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(tmp); }
    }
}
