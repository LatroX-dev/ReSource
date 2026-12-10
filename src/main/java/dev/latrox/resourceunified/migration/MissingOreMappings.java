package dev.latrox.resourceunified.migration;

import dev.latrox.resourceunified.NativeOrePlacements;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.pack.MaterialFamilies;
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
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.jspecify.annotations.Nullable;

/** Recovery for recognized saved ore IDs only. Live registry entries always have priority. */
@EventBusSubscriber(modid = ReSource.ID)
public final class MissingOreMappings {
    public static final String PRESERVED_ORE = "resourceunified:preserved_ore";
    static final String HISTORY = "resourceunified-ore-history.tsv";
    private static final Set<String> VANILLA_ORE_TAGS = Set.of("coal_ores", "copper_ores", "diamond_ores",
        "emerald_ores", "gold_ores", "iron_ores", "lapis_ores", "redstone_ores");
    private static final Map<String,String> LEGACY = loadCatalogue();
    private static volatile Map<String,String> missing = Map.of();
    private static MinecraftServer active;

    private MissingOreMappings() {}

    public static @Nullable String replacement(String original) {
        return missing.get(original);
    }

    /** Overlays the selected world's historical block choices before Minecraft loads chunks for spawn. */
    @SubscribeEvent
    public static void onStart(ServerAboutToStartEvent event) {
        missing = Map.of();
        active = event.getServer();
        refresh(active);
    }

    @SubscribeEvent
    public static void onReload(OnDatapackSyncEvent event) {
        if (event.getPlayer() == null && active == event.getPlayerList().getServer()) refresh(active);
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent event) {
        if (active == event.getServer()) {
            active = null;
            missing = Map.of();
        }
    }

    private static void refresh(MinecraftServer server) {
        try {
            Path world = server.getWorldPath(LevelResource.ROOT);
            Path history = world.resolve(HISTORY);
            var prior = new TreeMap<String,String>();
            if (!Files.notExists(history, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(history, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Expected a regular ore history file at " + history);
                try (var reader = Files.newBufferedReader(history, StandardCharsets.UTF_8)) { read(reader, prior); }
            }
            var known = new HashMap<>(LEGACY);
            Set<String> targets = NativeOrePlacements.oreBlockPaths();
            var profile = DirectWorldImport.enabled() ? DirectWorldImport.configuredMappings() : null;
            if (profile != null) include(known, profile, targets);
            var historyMappings = WorldMappings.read(world);
            include(known, historyMappings, targets);
            var observed = new TreeMap<>(prior);
            discover(server, targets, known, observed);
            if (!prior.equals(observed)) save(history, observed);
            known.putAll(observed);
            var absent = new HashMap<String,String>();
            known.forEach((source, target) -> {
                if (BuiltInRegistries.BLOCK.get(Identifier.parse(source)).isPresent()) return;
                boolean registered = BuiltInRegistries.BLOCK.get(Identifier.parse(target)).isPresent();
                boolean safeTarget = target.equals(WorldMappings.SALT_STORAGE) && source.equals(WorldMappings.NATIVE_SALT)
                    || targets.contains(Identifier.parse(target).getPath());
                absent.put(source, registered && safeTarget ? target : PRESERVED_ORE);
            });
            boolean managed = server.registryAccess().lookupOrThrow(Registries.ITEM)
                .get(MaterialCandidates.EXTERNALLY_MANAGED).isPresent();
            var owners = managed && profile != null ? profile.ownerBlocks() : historyMappings.ownerBlocks();
            if (!owners.isEmpty()) {
                var returned = returnedOwners(server, owners, known, targets, managed);
                absent.replaceAll((old, fallback) -> returned.getOrDefault(fallback, fallback));
                absent.putAll(returned);
            }
            missing = Map.copyOf(absent);
        } catch (IOException error) {
            throw new UncheckedIOException("Cannot read or preserve this world's ore identities", error);
        }
    }

    private static Map<String,String> returnedOwners(MinecraftServer server, Map<String,String> owners,
            Map<String,String> known, Set<String> targets, boolean managed) {
        var result = new HashMap<String,String>();
        var items = server.registryAccess().lookupOrThrow(Registries.ITEM);
        var active = items.get(TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(ReSource.ID, "active_material_forms")));
        var shared = managed && active.isPresent() ? Set.<String>of() : MaterialFamilies.shared(server.registryAccess(), null);
        owners.forEach((canonical, original) -> {
            Identifier id = Identifier.parse(canonical);
            if (!targets.contains(id.getPath()) || !canonical.equals(known.get(original))) return;
            // A common ReSource form still in use must never follow an old choice of supplier.
            if (active.isPresent() && items.get(id).filter(active.get()::contains).isPresent()) return;
            String family = MaterialFamilies.family(id);
            if (family != null && shared.contains(family)) return;
            var source = BuiltInRegistries.BLOCK.get(id);
            var destination = BuiltInRegistries.BLOCK.get(Identifier.parse(original));
            if (source.isEmpty() || destination.isEmpty()) return;
            var nativeBlock = destination.get().value();
            if (nativeBlock instanceof EntityBlock || nativeBlock.defaultBlockState().hasBlockEntity()
                    || !nativeBlock.defaultBlockState().getProperties().isEmpty()
                    || !source.get().value().defaultBlockState().getProperties().isEmpty()) return;
            result.put(canonical, original);
        });
        return result;
    }

    private static void include(Map<String,String> known, WorldMappings history, Set<String> targets) {
        history.returnBlocks().forEach((target,source) -> include(known, source, target, targets));
        history.blocks().forEach((source,target) -> include(known, source, target, targets));
        history.ownerBlocks().forEach((target,source) -> include(known, source, target, targets));
    }

    private static void include(Map<String,String> known, String source, String target, Set<String> targets) {
        Identifier id = Identifier.parse(target);
        if (id.getNamespace().equals(ReSource.ID) && targets.contains(id.getPath()) && external(source))
            known.put(source,target);
    }

    private static final class Evidence {
        final Set<String> materials = new HashSet<>();
        final Set<String> hosts = new HashSet<>();
        final Set<String> explicit = new HashSet<>();
        boolean taggedOre;
    }

    private static void discover(MinecraftServer server, Set<String> targets, Map<String,String> known,
                                 Map<String,String> observed) {
        var evidence = new HashMap<String,Evidence>();
        // The ore placer is also used to scatter ordinary stone. Require the actual output
        // block to be identified as ore by its provider as well. A name alone never qualifies.
        server.registryAccess().lookupOrThrow(Registries.CONFIGURED_FEATURE).listElements().forEach(holder -> {
            var feature = holder.value();
            if ((feature.feature() == Feature.ORE || feature.feature() == Feature.SCATTERED_ORE)
                    && feature.config() instanceof OreConfiguration ore) {
                for (var output : ore.targetStates) {
                    Identifier id = BuiltInRegistries.BLOCK.getKey(output.state.getBlock());
                    String name = id.getPath();
                    if (external(id.toString()) && (name.endsWith("_ore") || name.startsWith("ore/") || name.startsWith("ores/")))
                        evidence.computeIfAbsent(id.toString(), k -> new Evidence()).taggedOre = true;
                }
            }
        });
        for (var tag : server.registryAccess().lookupOrThrow(Registries.BLOCK).listTags().toList()) {
            var key = tag.key().location();
            if (!relevant(key)) continue;
            tag.stream().map(Holder::value).map(BuiltInRegistries.BLOCK::getKey)
                .forEach(id -> record(evidence, id.toString(), key, targets));
        }
        for (var tag : server.registryAccess().lookupOrThrow(Registries.ITEM).listTags().toList()) {
            var key = tag.key().location();
            if (key.getNamespace().equals(ReSource.ID) || !relevant(key)) continue;
            tag.stream().map(Holder::value).filter(BlockItem.class::isInstance).map(BlockItem.class::cast)
                .map(BlockItem::getBlock).map(BuiltInRegistries.BLOCK::getKey)
                .forEach(id -> record(evidence, id.toString(), key, targets));
        }
        evidence.forEach((source,value) -> {
            if (!value.taggedOre && value.explicit.isEmpty()) return;
            String fallback = known.getOrDefault(source, PRESERVED_ORE);
            String candidate = choose(source, value, targets, fallback);
            if (known.containsKey(source) && candidate.equals(fallback) && !observed.containsKey(source)) return;
            // Keep historical ambiguity even if a future datapack reuses the same ID in a different family.
            observed.merge(source,candidate,(a,b) -> a.equals(b) ? a : PRESERVED_ORE);
        });
    }

    private static boolean relevant(Identifier tag) {
        String path = tag.getPath();
        return switch (tag.getNamespace()) {
            case "c", "forge" -> path.equals("ores") || path.startsWith("ores/") || path.startsWith("ores_in_ground/");
            case "minecraft" -> VANILLA_ORE_TAGS.contains(path);
            case ReSource.ID -> path.startsWith("ore_replacements/");
            default -> false;
        };
    }

    private static void record(Map<String,Evidence> facts, String id, Identifier tag, Set<String> targets) {
        if (!external(id)) return;
        var evidence = facts.computeIfAbsent(id,k -> new Evidence());
        String path = tag.getPath();
        if (path.startsWith("ore_replacements/")) {
            String target = path.substring("ore_replacements/".length());
            if (targets.contains(target)) evidence.explicit.add(ReSource.ID + ":" + target);
        } else if (path.startsWith("ores_in_ground/")) {
            evidence.hosts.add(path.substring("ores_in_ground/".length()));
        } else {
            evidence.taggedOre = true;
            if (path.startsWith("ores/")) evidence.materials.add(path.substring(5));
        }
    }

    private static String choose(String source, Evidence evidence, Set<String> targets, String fallback) {
        var id = Identifier.parse(source);
        var block = BuiltInRegistries.BLOCK.get(id).orElseThrow().value();
        if (PackConfig.isProtectedNamespace(id.getNamespace()) || block instanceof EntityBlock
                || !block.defaultBlockState().getProperties().isEmpty()) return PRESERVED_ORE;
        if (!evidence.explicit.isEmpty())
            return evidence.explicit.size() == 1 ? evidence.explicit.iterator().next() : PRESERVED_ORE;
        if (evidence.materials.size() > 1 || evidence.hosts.size() > 1) return PRESERVED_ORE;
        // A curated or previously profiled mapping can distinguish grades that a common tag cannot.
        if (!fallback.equals(PRESERVED_ORE)) return fallback;
        if (evidence.materials.isEmpty()) return PRESERVED_ORE;
        String material = evidence.materials.iterator().next();
        // Family tags also include poor/dense variants. Require an unambiguous exact form and host.
        String host = MaterialCandidates.oreHost(id.getPath(), material);
        if (host == null || !evidence.hosts.isEmpty() && !evidence.hosts.contains(host)) return PRESERVED_ORE;
        String prefix = switch (host) {
            case "stone" -> "";
            case "netherrack" -> "nether_";
            case "end_stone" -> "end_";
            default -> host + "_";
        };
        String target = prefix + material + "_ore";
        return targets.contains(target) ? ReSource.ID + ":" + target : PRESERVED_ORE;
    }

    private static boolean external(String source) {
        return !source.startsWith("minecraft:") && !source.startsWith(ReSource.ID + ":");
    }

    private static Map<String,String> loadCatalogue() {
        var result = new HashMap<String,String>();
        try (var reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                MissingOreMappings.class.getResourceAsStream("/resourceunified/legacy_ore_blocks.tsv")), StandardCharsets.UTF_8))) {
            read(reader, result);
        } catch (IOException error) { throw new UncheckedIOException(error); }
        return Map.copyOf(result);
    }

    private static void read(BufferedReader reader, Map<String,String> entries) throws IOException {
        for (String line; (line=reader.readLine())!=null;) {
            String[] fields = line.split("\t",-1);
            if (fields.length!=2 || !validId(fields[0]) || !external(fields[0])
                    || !(fields[1].equals("-") || validId(fields[1]) && fields[1].startsWith(ReSource.ID + ":")))
                throw new IOException("Invalid ore identity in the recovery catalogue");
            String target = fields[1].equals("-") ? PRESERVED_ORE : fields[1];
            if (entries.putIfAbsent(fields[0],target) != null)
                throw new IOException("Duplicate ore identity " + fields[0]);
        }
    }

    private static boolean validId(String id) { return id.indexOf(':')>0 && Identifier.tryParse(id)!=null; }

    private static void save(Path path, Map<String,String> entries) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        var sb = new StringBuilder();
        for (var entry : entries.entrySet()) {
            sb.append(entry.getKey()).append('\t').append(entry.getValue()).append('\n');
        }
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.createTempFile(parent != null ? parent : Path.of("."), ".resourceunified-ore-", ".tmp");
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
