package dev.latrox.resourceunified.migration;

import dev.latrox.resourceunified.migration.retire.RetiredMaterials;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** Reads only the stopped world's staging copy. RegionFile may repair malformed headers on open. */
final class WorldFiles {
    private static final Pattern REGION = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    static final String ORIGINS = ".resourceunified-origins";
    static final int REGION_ORIGINS_SCHEMA = 2;
    private static final long NBT_LIMIT = 128L << 20;
    private static final ResourceKey<Level> OVERWORLD_KEY =
        ResourceKey.create(Registries.DIMENSION, Identifier.withDefaultNamespace("overworld"));

    private final Path world;
    private final WorldMappings mappings;
    private final boolean remove;
    private final Set<String> retiring;
    private final Map<String, String> items;
    private final MaterialNbt.ItemRules itemRules;
    private final Map<String, String> blocks;
    private final Map<String, String> forwardItems, forwardBlocks;
    private final Map<String, String> priorItemIds, priorBlockIds;
    private final MaterialOrigins.CapturePlan capturePlan;
    private final MigrationProgress progress;
    private final AtomicLong documents = new AtomicLong();
    private final AtomicLong changed = new AtomicLong();
    private final Map<Path, BitSet> relight = new TreeMap<>();

    WorldFiles(Path world, WorldMappings mappings, boolean remove) {
        this(world, mappings, remove, Set.of(), MigrationProgress.NOOP);
    }

    WorldFiles(Path world, WorldMappings mappings, boolean remove, Set<String> retiring) {
        this(world, mappings, remove, retiring, MigrationProgress.NOOP);
    }

    WorldFiles(Path world, WorldMappings mappings, boolean remove, Set<String> retiring, MigrationProgress progress) {
        this.retiring = retiring;
        this.world = world;
        this.mappings = mappings;
        this.remove = remove;
        this.progress = MigrationProgress.safe(progress);
        forwardItems = WorldMappings.install(RetiredMaterials.withHistoricalStorage(mappings.items(), retiring), mappings.ownerItems());
        forwardBlocks = WorldMappings.install(RetiredMaterials.withHistoricalStorage(mappings.blocks(), retiring), mappings.ownerBlocks());
        this.items = remove ? returns(mappings.returnItems(), mappings.ownerItems()) : forwardItems;
        this.blocks = remove ? returns(mappings.returnBlocks(), mappings.ownerBlocks()) : forwardBlocks;
        var patches = new HashMap<>(mappings.installItemComponents());
        if (remove) patches.entrySet().removeIf(entry ->
            !java.util.Objects.equals(items.get(entry.getKey()), forwardItems.get(entry.getKey())));
        this.itemRules = new MaterialNbt.ItemRules(items, patches);
        priorItemIds = priorMappings(mappings.items(), mappings.ownerItems());
        priorBlockIds = priorMappings(mappings.blocks(), mappings.ownerBlocks());
        this.capturePlan = MaterialOrigins.planCapture(this.items, this.blocks, mappings.returnItems(), mappings.returnBlocks());
    }

    private static Map<String, String> returns(Map<String, String> original, Map<String, String> owner) {
        if (owner.isEmpty()) return original;
        var result = new HashMap<>(owner);
        result.putAll(original);
        return Map.copyOf(result);
    }

    private static Map<String, String> priorMappings(Map<String, String> previous, Map<String, String> owners) {
        if (owners.isEmpty()) return Map.of();
        var result = new HashMap<String, String>();
        previous.forEach((source, canonical) -> {
            if (owners.containsKey(canonical)) result.put(source, canonical);
        });
        return Map.copyOf(result);
    }

    static int workerCount() {
        return Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
    }

    String convert() throws IOException {
        List<Path> paths;
        try (var tree = Files.walk(world)) {
            paths = tree.filter(Files::isRegularFile).map(world::relativize)
                .filter(p -> !p.startsWith(ORIGINS)).sorted().toList();
        }
        var regionFiles = new ArrayList<Path>();
        var regionSizes = new HashMap<Path, Long>();
        var otherFiles = new ArrayList<Path>();
        long totalRegionBytes = 0L;
        for (var rel : paths) {
            if (rel.getFileName().toString().endsWith(".mca")) {
                long size = Files.size(world.resolve(rel));
                regionFiles.add(rel);
                regionSizes.put(rel, size);
                totalRegionBytes += size;
            } else {
                otherFiles.add(rel);
            }
        }

        // Convert non-region files sequentially (small count; includes paired EnderDrives .bin/.wal).
        for (var rel : otherFiles) {
            convertOtherFile(rel);
        }

        // Convert .mca region files in parallel (largest-first LPT scheduling eliminates stragglers).
        if (!regionFiles.isEmpty()) {
            regionFiles.sort(Comparator.<Path>comparingLong(p -> regionSizes.getOrDefault(p, 0L)).reversed()
                .thenComparing(Path::toString));
            long totalRegions = regionFiles.size();
            long finalTotalBytes = totalRegionBytes;
            AtomicLong regionsDone = new AtomicLong();
            AtomicLong bytesDone = new AtomicLong();
            progress.update(new MigrationProgress.Snapshot(
                MigrationProgress.Stage.CONVERTING, 0L, totalRegions, 0L, finalTotalBytes,
                documents.get(), changed.get()));

            int threads = Math.min(workerCount(), regionFiles.size());
            if (threads <= 1) {
                for (var rel : regionFiles) {
                    Map<Path, BitSet> localRelight = convertRegionChecked(rel);
                    mergeRelight(localRelight);
                    long done = regionsDone.incrementAndGet();
                    long bDone = bytesDone.addAndGet(regionSizes.getOrDefault(rel, 0L));
                    progress.update(new MigrationProgress.Snapshot(
                        MigrationProgress.Stage.CONVERTING, done, totalRegions, bDone, finalTotalBytes,
                        documents.get(), changed.get()));
                }
            } else {
                ExecutorService pool = newWorkerPool("ReSource-Region-Worker", threads);
                try {
                    var futures = new ArrayList<Future<Map<Path, BitSet>>>(regionFiles.size());
                    for (var rel : regionFiles) {
                        long fileSize = regionSizes.getOrDefault(rel, 0L);
                        futures.add(pool.submit(() -> {
                            Map<Path, BitSet> localRelight = convertRegionChecked(rel);
                            long done = regionsDone.incrementAndGet();
                            long bDone = bytesDone.addAndGet(fileSize);
                            progress.update(new MigrationProgress.Snapshot(
                                MigrationProgress.Stage.CONVERTING, done, totalRegions, bDone, finalTotalBytes,
                                documents.get(), changed.get()));
                            return localRelight;
                        }));
                    }
                    IOException firstError = null;
                    for (var future : futures) {
                        try {
                            mergeRelight(future.get());
                        } catch (ExecutionException ex) {
                            if (firstError == null) {
                                Throwable cause = ex.getCause();
                                firstError = cause instanceof IOException io ? io : new IOException(cause.getMessage(), cause);
                            }
                            futures.forEach(f -> f.cancel(true));
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            futures.forEach(f -> f.cancel(true));
                            throw new IOException("World conversion interrupted", ex);
                        }
                    }
                    if (firstError != null) throw firstError;
                } finally {
                    pool.shutdownNow();
                }
            }
        }

        invalidateNeighbours();
        if (remove) {
            WorldTransaction.deleteTree(world.resolve(ORIGINS));
            Files.deleteIfExists(world.resolve(WorldMappings.FILE_NAME));
            Files.deleteIfExists(world.resolve(MissingOreMappings.HISTORY));
            Files.deleteIfExists(world.resolve(MissingMaterialItems.HISTORY));
            Files.deleteIfExists(world.resolve(DirectWorldImport.MARKER));
            Files.deleteIfExists(world.resolve("data/resourceunified_migration_ui.json"));
        } else {
            mappings.write(world);
        }
        return changed.get() + " changed / " + documents.get() + " inspected NBT or storage records";
    }

    private void convertOtherFile(Path rel) throws IOException {
        var name = rel.getFileName().toString();
        try {
            if (ExternalMaterialStorage.isSupported(rel)) {
                documents.incrementAndGet();
                if (ExternalMaterialStorage.rewrite(world, rel, itemRules, blocks, remove, retiring)) {
                    changed.incrementAndGet();
                }
            } else if ((name.endsWith(".dat") || name.endsWith(".dat_old") || name.endsWith(".nbt"))
                    && !rel.startsWith("datapacks")) {
                var path = world.resolve(rel);
                var root = readNbt(path);
                if (transformStandalone(root, rel.toString(), "root")) writeNbt(path, root);
            } else if (name.endsWith(".mcc")) {
                checkExternalChunk(rel);
            } else if (name.endsWith(".json") && (Path.of("players", "stats").equals(rel.getParent())
                    || Path.of("stats").equals(rel.getParent()))) {
                documents.incrementAndGet();
                if (MaterialStatistics.rewrite(world.resolve(rel), items, blocks, remove)) {
                    changed.incrementAndGet();
                }
            } else if (name.endsWith(".json") && isSavedData(rel) && !name.equals("resourceunified_migration_ui.json")) {
                try (var reader = Files.newBufferedReader(world.resolve(rel))) {
                    checkExternalJson(com.google.gson.JsonParser.parseReader(reader), false);
                }
            } else if (isOpaqueStorage(rel) && Files.size(world.resolve(rel)) != 0) {
                throw new IOException("Unknown external storage format");
            }
        } catch (IOException | RuntimeException e) {
            throw new IOException(rel + ": " + e.getMessage(), e);
        }
    }

    private Map<Path, BitSet> convertRegionChecked(Path rel) throws IOException {
        try {
            return region(rel);
        } catch (IOException | RuntimeException e) {
            throw new IOException(rel + ": " + e.getMessage(), e);
        }
    }

    private void mergeRelight(Map<Path, BitSet> local) {
        for (var entry : local.entrySet()) {
            relight.computeIfAbsent(entry.getKey(), ignored -> new BitSet()).or(entry.getValue());
        }
    }

    private boolean transformStandalone(CompoundTag root, String file, String key) throws IOException {
        Path ledgerPath = world.resolve(ORIGINS).resolve(file).resolve(key + ".nbt");
        CompoundTag ledger = Files.exists(ledgerPath) ? readNbt(ledgerPath) : new CompoundTag();
        CompoundTag prior = !remove ? ledger.copy() : null;
        boolean modified = transformWithLedger(root, file, key, ledger);
        if (!remove && !prior.equals(ledger)) {
            Files.createDirectories(ledgerPath.getParent());
            writeNbt(ledgerPath, ledger);
        }
        return modified;
    }

    private boolean transformWithLedger(CompoundTag root, String file, String key, CompoundTag ledger) throws IOException {
        documents.incrementAndGet();
        boolean restored = PortableMaterialStacks.read(root);
        Path path = Path.of(file);
        boolean diskStorage = "root".equals(key) && path.endsWith(Path.of("data", "refinedstorage", "storages.dat"));
        boolean qio = "root".equals(key) && path.endsWith(Path.of("data", "mekanism", "qio_type_cache.dat"));
        boolean functionalEnder = "root".equals(key) && path.endsWith(Path.of("data", "functionalstorage", "ender.dat"));
        boolean sophisticatedBackpacks = "root".equals(key)
            && (path.endsWith(Path.of("data", "sophisticatedbackpacks", "backpack_storage.dat"))
                || path.endsWith(Path.of("data", "sophisticatedbackpacks.dat")));
        boolean sophisticatedStorage = "root".equals(key)
            && path.endsWith(Path.of("data", "sophisticatedstorage", "item_contents_storage.dat"));
        boolean sophisticatedLinkedGroups = "root".equals(key)
            && (path.endsWith(Path.of("data", "sophisticatedcore", "linked_storage_groups.dat"))
                || path.endsWith(Path.of("data", "sophisticatedcore", "sophisticatedcore_linked_storage_groups.dat"))
                || path.endsWith(Path.of("data", "sophisticatedcore_linked_storage_groups.dat")));
        boolean sophisticatedMovingStorage = "root".equals(key)
            && path.endsWith(Path.of("data", "sophisticatedstorageinmotion", "moving_storage_data.dat"));
        boolean sophisticatedSettingsTemplates = "root".equals(key)
            && path.endsWith(Path.of("data", "sophisticatedcore", "settings_templates.dat"));
        boolean sophisticatedBackpackTemplates = "root".equals(key)
            && path.endsWith(Path.of("data", "sophisticatedbackpacks", "backpack_templates.dat"));
        boolean sophisticatedMountedStorage = "root".equals(key)
            && path.endsWith(Path.of("data", "sophisticatedcore", "mounted_storage.dat"));
        boolean mekanismPersonalStorage = "root".equals(key)
            && path.getParent() != null
            && path.getParent().endsWith(Path.of("data", "mekanism", "personal_storage"))
            && path.getFileName().toString().endsWith(".dat");
        boolean mekanismInventoryFrequency = "root".equals(key) && isMekanismInventoryFrequencyFile(path);
        boolean dankStorage = "root".equals(key)
            && path.endsWith(Path.of("data", "dankstorage", "datas.dat"));
        boolean corpseDeath = "root".equals(key) && SavedMaterialStacks.isCorpseDeath(root);
        boolean lootrData = "root".equals(key) && root.get("data") instanceof net.minecraft.nbt.ListTag;
        if (qio) restored |= SavedQioMaterials.visit(root, PortableMaterialStacks::decode);
        if (diskStorage) restored |= SavedRsMaterials.decodeForMigration(root);
        if (functionalEnder) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.FUNCTIONAL_ENDER_STORAGE, root);
        if (sophisticatedBackpacks) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_BACKPACK_STORAGE, root);
        if (sophisticatedStorage) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_STORAGE_CONTENTS, root);
        if (sophisticatedLinkedGroups) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_LINKED_STORAGE_GROUPS, root);
        if (sophisticatedMovingStorage) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_MOVING_STORAGE, root);
        if (sophisticatedSettingsTemplates) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_SETTINGS_TEMPLATES, root);
        if (sophisticatedBackpackTemplates) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_BACKPACK_TEMPLATES, root);
        if (sophisticatedMountedStorage) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_MOUNTED_STORAGE, root);
        if (mekanismPersonalStorage) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.MEKANISM_PERSONAL_STORAGE_MIGRATION, root);
        if (mekanismInventoryFrequency) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.MEKANISM_INVENTORY_FREQUENCY_MIGRATION, root);
        if (dankStorage) restored |= SavedDrawerAndBackpackMaterials.decodeForMigration(
            SavedDrawerAndBackpackMaterials.DANK_STORAGE_DATAS, root);
        if (corpseDeath) restored |= PortableMaterialStacks.decodeCorpseDeath(root);
        if (lootrData) restored |= PortableMaterialStacks.decodeLootrData(root);
        // The provenance ledger compares the live item identity, not its portable disk ID.
        // Both the primary player file and vanilla's fallback can later be used at login.
        CompoundTag player = storedPlayer(root, file, key);
        if (player != null) restored |= PortableMaterialStacks.decodePlayer(player);
        if (remove) {
            restored |= PreservedOreTerrain.restoreForRemoval(root);
            restored |= SavedMaterialStacks.unwrapForRemoval(root);
        }
        if (remove && !ledger.isEmpty()) {
            restored |= MaterialOrigins.restore(root, ledger, forwardItems, forwardBlocks,
                mappings.returnItems(), mappings.returnBlocks());
        } else if (!remove) {
            if (!ledger.isEmpty() && (!priorItemIds.isEmpty() || !priorBlockIds.isEmpty())) {
                // In the prepared copy, recover an identifiable old provider before projecting it onto its
                // new owner. This preserves the provenance of surviving, unedited stacks and blocks.
                restored |= MaterialOrigins.restoreForProjection(root, ledger, priorItemIds, priorBlockIds);
            }
            MaterialOrigins.capture(root, ledger, capturePlan);
        }
        if (remove && player != null) restored |= SavedMaterialStacks.recoverUnreadablePlayerStacks(player);
        if (remove && corpseDeath) restored |= SavedMaterialStacks.recoverUnreadableCorpseDeath(root);
        if (remove && diskStorage) restored |= SavedRsMaterials.recoverForRemoval(root);
        if (remove && functionalEnder) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.FUNCTIONAL_ENDER_STORAGE, root);
        if (remove && sophisticatedBackpacks) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_BACKPACK_STORAGE, root);
        if (remove && sophisticatedStorage) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_STORAGE_CONTENTS, root);
        if (remove && sophisticatedLinkedGroups) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_LINKED_STORAGE_GROUPS, root);
        if (remove && sophisticatedMovingStorage) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_MOVING_STORAGE, root);
        if (remove && sophisticatedSettingsTemplates) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_SETTINGS_TEMPLATES, root);
        if (remove && sophisticatedBackpackTemplates) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_BACKPACK_TEMPLATES, root);
        if (remove && sophisticatedMountedStorage) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_MOUNTED_STORAGE, root);
        if (remove && mekanismPersonalStorage) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.MEKANISM_PERSONAL_STORAGE_MIGRATION, root);
        if (remove && mekanismInventoryFrequency) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.MEKANISM_INVENTORY_FREQUENCY_MIGRATION, root);
        if (remove && dankStorage) restored |= SavedDrawerAndBackpackMaterials.recoverForRemoval(
            SavedDrawerAndBackpackMaterials.DANK_STORAGE_DATAS, root);
        if (qio) restored |= MaterialNbt.rewriteQioLookup(root, itemRules, blocks, remove, retiring);
        boolean rewritten = MaterialNbt.rewrite(root, itemRules, blocks, remove, retiring);
        if (restored || rewritten) changed.incrementAndGet();
        return restored || rewritten;
    }

    private static boolean isMekanismInventoryFrequencyFile(Path path) {
        String norm = path.toString().replace('\\', '/');
        return norm.endsWith(".dat") && (norm.startsWith("data/mekanism/frequency/inventory/")
            || norm.contains("/data/mekanism/frequency/inventory/"));
    }

    private static CompoundTag storedPlayer(CompoundTag root, String file, String key) {
        if (!"root".equals(key)) return null;
        if (file.equals("level.dat") || file.equals("level.dat_old"))
            return root.getCompoundOrEmpty("Data").getCompound("Player").orElse(null);
        Path parent = Path.of(file).getParent();
        return (Path.of("players", "data").equals(parent) || Path.of("playerdata").equals(parent))
            && (file.endsWith(".dat") || file.endsWith(".dat_old")) ? root : null;
    }

    private static boolean isOpaqueStorage(Path rel) {
        if (!isSavedData(rel)) return false;
        var s = rel.getFileName().toString();
        return s.endsWith(".bin") || s.endsWith(".wal") || s.endsWith(".db")
            || s.endsWith(".sqlite") || s.endsWith(".ldb") || s.endsWith(".sst");
    }

    private static boolean isSavedData(Path rel) {
        for (var part : rel) {
            if (part.toString().equals("datapacks")) return false;
            if (part.toString().equals("data")) return true;
        }
        return false;
    }

    private static final Set<String> STOCK_FIELDS = Set.of("id", "item", "block", "item_id",
        "block_id", "inventory", "items", "slots", "storage", "contents", "stacks");

    private void checkExternalJson(com.google.gson.JsonElement node, boolean stock) throws IOException {
        if (node.isJsonObject()) {
            for (var e : node.getAsJsonObject().entrySet()) {
                String key = e.getKey();
                if (stock && needsMapping(key)) throw new IOException("Unsupported JSON storage key " + key);
                if (key.equals("minecraft:custom_data") || key.equals("minecraft:lore")
                    || key.equals("minecraft:custom_name") || key.equals("text")) continue;
                checkExternalJson(e.getValue(), stock || STOCK_FIELDS.contains(key));
            }
        } else if (node.isJsonArray()) {
            for (var value : node.getAsJsonArray()) checkExternalJson(value, stock);
        } else if (stock && node.isJsonPrimitive() && node.getAsJsonPrimitive().isString()
                && needsMapping(node.getAsString())) {
            throw new IOException("Unsupported external JSON material " + node.getAsString());
        }
    }

    private boolean needsMapping(String value) {
        return ProviderRetirement.belongs(value, retiring) || items.containsKey(value) || blocks.containsKey(value) || (remove && value.startsWith("resourceunified:"));
    }

    private static CompoundTag readNbt(Path path) throws IOException {
        if (compressed(path)) return NbtIo.readCompressed(path, NbtAccounter.create(NBT_LIMIT));
        try (var in = new DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(path)))) {
            return NbtIo.read(in, NbtAccounter.create(NBT_LIMIT));
        }
    }

    private static void writeNbt(Path path, CompoundTag root) throws IOException {
        if (!Files.exists(path) || compressed(path)) {
            NbtIo.writeCompressed(root, path);
        } else {
            try (var out = new DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(path)))) {
                NbtIo.write(root, out);
            }
        }
        if (!readNbt(path).equals(root)) throw new IOException("NBT readback mismatch: " + path);
    }

    private static boolean compressed(Path path) throws IOException {
        try (var in = Files.newInputStream(path)) {
            int first = in.read();
            if (first == 10) return false;
            if (first == 0x1f && in.read() == 0x8b) return true;
            throw new IOException("Unknown NBT encoding: " + path.getFileName());
        }
    }

    static Path regionOriginsBundlePath(Path world, Path rel) {
        return world.resolve(ORIGINS).resolve(rel.toString() + ".nbt");
    }

    private Map<Path, BitSet> region(Path rel) throws IOException {
        var matcher = REGION.matcher(rel.getFileName().toString());
        if (!matcher.matches()) throw new IOException("Unrecognized region filename");
        int x = Math.multiplyExact(Integer.parseInt(matcher.group(1)), 32);
        int z = Math.multiplyExact(Integer.parseInt(matcher.group(2)), 32);
        Path path = world.resolve(rel);
        BitSet present = header(path);
        if (present.isEmpty()) return Map.of();
        String kind = path.getParent().getFileName().toString();
        boolean isTerrainRegion = kind.equals("region");

        // Region-bundled provenance avoids creating up to 1,024 tiny .nbt files per region.
        // Legacy per-chunk directories (.resourceunified-origins/<rel>/<cx>_<cz>.nbt) are still read seamlessly.
        Path bundlePath = regionOriginsBundlePath(world, rel);
        Path legacyDir = world.resolve(ORIGINS).resolve(rel);
        boolean hasLegacyDir = Files.isDirectory(legacyDir);
        CompoundTag bundleChunks = new CompoundTag();
        if (Files.isRegularFile(bundlePath)) {
            CompoundTag loaded = readNbt(bundlePath);
            if (loaded.getIntOr("v", 0) == REGION_ORIGINS_SCHEMA) {
                bundleChunks = loaded.getCompoundOrEmpty("chunks").copy();
            }
        }
        boolean bundleDirty = false;
        var localRelight = new HashMap<Path, BitSet>();

        var info = new RegionStorageInfo("ReSource migration", OVERWORLD_KEY, kind);
        // Writing to the temporary staging copy uses dsync = false; durability is enforced atomically on install.
        try (var region = new RegionFile(info, path, path.getParent(), false)) {
            for (int i = present.nextSetBit(0); i >= 0; i = present.nextSetBit(i + 1)) {
                var pos = new ChunkPos(x + (i & 31), z + (i >> 5));
                var chunk = readChunk(region, pos);
                if (isTerrainRegion) {
                    int cx = chunk.getInt("xPos").orElseGet(() -> chunk.getCompoundOrEmpty("Level").getInt("xPos").orElseThrow());
                    int cz = chunk.getInt("zPos").orElseGet(() -> chunk.getCompoundOrEmpty("Level").getInt("zPos").orElseThrow());
                    if (cx != pos.x() || cz != pos.z()) throw new IOException("Wrong chunk position " + pos);
                }
                String chunkKey = pos.x() + "_" + pos.z();
                CompoundTag ledger = bundleChunks.getCompound(chunkKey).map(CompoundTag::copy).orElse(null);
                boolean fromLegacy = false;
                if (ledger == null && hasLegacyDir) {
                    Path legacyChunkPath = legacyDir.resolve(chunkKey + ".nbt");
                    if (Files.isRegularFile(legacyChunkPath)) {
                        ledger = readNbt(legacyChunkPath);
                        fromLegacy = true;
                    }
                }
                if (ledger == null) ledger = new CompoundTag();
                CompoundTag priorLedger = !remove ? ledger.copy() : null;

                boolean checkBlocks = isTerrainRegion && chunkMayChangeBlocks(chunk, !ledger.isEmpty());
                List<CompoundTag> previous = checkBlocks ? blockStates(chunk) : List.of();
                boolean chunkModified;
                try {
                    chunkModified = transformWithLedger(chunk, rel.toString(), chunkKey, ledger);
                } catch (RuntimeException e) {
                    throw new IOException("chunk " + pos + ": " + e.getMessage(), e);
                }
                if (!remove) {
                    if (!ledger.isEmpty()) {
                        if (fromLegacy || !priorLedger.equals(ledger)) {
                            bundleChunks.put(chunkKey, ledger);
                            bundleDirty = true;
                        }
                    } else if (bundleChunks.contains(chunkKey)) {
                        bundleChunks.remove(chunkKey);
                        bundleDirty = true;
                    }
                }
                if (!chunkModified) continue;
                if (checkBlocks && !previous.equals(blockStates(chunk))) {
                    MaterialNbt.invalidateLighting(chunk);
                    for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                        int cx = pos.x() + dx, cz = pos.z() + dz;
                        var neighbour = rel.resolveSibling("r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
                        localRelight.computeIfAbsent(neighbour, ignored -> new BitSet()).set((cx & 31) + 32 * (cz & 31));
                    }
                }
                try (var out = region.getChunkDataOutputStream(pos)) { NbtIo.write(chunk, out); }
                if (!readChunk(region, pos).equals(chunk)) throw new IOException("Chunk readback mismatch " + pos);
            }
        }
        if (!present.equals(header(path))) throw new IOException("Region changed its allocated chunk set");

        if (!remove && (bundleDirty || hasLegacyDir)) {
            if (!bundleChunks.isEmpty()) {
                var bundleRoot = new CompoundTag();
                bundleRoot.putInt("v", REGION_ORIGINS_SCHEMA);
                bundleRoot.put("chunks", bundleChunks);
                Files.createDirectories(bundlePath.getParent());
                writeNbt(bundlePath, bundleRoot);
            } else {
                Files.deleteIfExists(bundlePath);
            }
            if (hasLegacyDir) {
                WorldTransaction.deleteTree(legacyDir);
            }
        }
        return localRelight;
    }

    private boolean chunkMayChangeBlocks(CompoundTag root, boolean hasLedger) {
        if (hasLedger && (remove || !priorBlockIds.isEmpty())) return true;
        if (root.getCompoundOrEmpty("neoforge:attachments").contains("resourceunified:pending_ore_writes")) return true;
        if (remove && root.getCompoundOrEmpty("neoforge:attachments").contains("resourceunified:preserved_ore_terrain")) return true;
        for (var t : root.getListOrEmpty("sections")) {
            if (t instanceof CompoundTag s && s.get("block_states") instanceof CompoundTag bs
                    && paletteMayChange(bs.getListOrEmpty("palette"))) {
                return true;
            }
        }
        CompoundTag legacyContainer = root.get("Level") instanceof CompoundTag level ? level : root;
        for (var t : legacyContainer.getListOrEmpty("Sections")) {
            if (t instanceof CompoundTag s && paletteMayChange(s.getListOrEmpty("Palette"))) {
                return true;
            }
        }
        return false;
    }

    private boolean paletteMayChange(net.minecraft.nbt.ListTag palette) {
        for (var entry : palette) {
            if (!(entry instanceof CompoundTag state)) continue;
            String name = state.getStringOr("Name", "");
            if (name.isEmpty()) continue;
            if (remove && name.startsWith("resourceunified:")) return true;
            String to = blocks.get(name);
            if (to != null && !to.equals(name)) return true;
        }
        return false;
    }

    private static List<CompoundTag> blockStates(CompoundTag root) {
        var states = new ArrayList<CompoundTag>();
        for (var t : root.getListOrEmpty("sections")) {
            if (t instanceof CompoundTag s && s.get("block_states") instanceof CompoundTag bs) states.add(bs.copy());
        }
        CompoundTag legacyContainer = root.get("Level") instanceof CompoundTag level ? level : root;
        for (var t : legacyContainer.getListOrEmpty("Sections")) {
            if (t instanceof CompoundTag s && (s.contains("Palette") || s.contains("BlockStates"))) {
                var snap = new CompoundTag();
                if (s.contains("Palette")) snap.put("Palette", s.get("Palette").copy());
                if (s.contains("BlockStates")) snap.put("BlockStates", s.get("BlockStates").copy());
                states.add(snap);
            }
        }
        return states;
    }

    private void invalidateNeighbours() throws IOException {
        if (relight.isEmpty()) return;
        var entries = new ArrayList<Map.Entry<Path, BitSet>>();
        for (var entry : relight.entrySet()) {
            Path file = world.resolve(entry.getKey());
            if (!Files.isRegularFile(file)) continue;
            var slots = entry.getValue();
            slots.and(header(file));
            if (!slots.isEmpty()) entries.add(entry);
        }
        if (entries.isEmpty()) return;

        long total = entries.size();
        AtomicLong done = new AtomicLong();
        progress.update(new MigrationProgress.Snapshot(MigrationProgress.Stage.RELIGHTING, 0L, total, 0L, 0L, 0L, 0L));

        int threads = Math.min(workerCount(), entries.size());
        if (threads <= 1) {
            for (var entry : entries) {
                relightRegion(entry.getKey(), entry.getValue());
                progress.update(new MigrationProgress.Snapshot(
                    MigrationProgress.Stage.RELIGHTING, done.incrementAndGet(), total, 0L, 0L, 0L, 0L));
            }
            return;
        }
        ExecutorService pool = newWorkerPool("ReSource-Relight-Worker", threads);
        try {
            var futures = new ArrayList<Future<Void>>(entries.size());
            for (var entry : entries) {
                futures.add(pool.submit(() -> {
                    relightRegion(entry.getKey(), entry.getValue());
                    progress.update(new MigrationProgress.Snapshot(
                        MigrationProgress.Stage.RELIGHTING, done.incrementAndGet(), total, 0L, 0L, 0L, 0L));
                    return null;
                }));
            }
            IOException firstError = null;
            for (var future : futures) {
                try {
                    future.get();
                } catch (ExecutionException ex) {
                    if (firstError == null) {
                        Throwable cause = ex.getCause();
                        firstError = cause instanceof IOException io ? io : new IOException(cause.getMessage(), cause);
                    }
                    futures.forEach(f -> f.cancel(true));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    futures.forEach(f -> f.cancel(true));
                    throw new IOException("Neighbour relighting interrupted", ex);
                }
            }
            if (firstError != null) throw firstError;
        } finally {
            pool.shutdownNow();
        }
    }

    private void relightRegion(Path rel, BitSet slots) throws IOException {
        Path file = world.resolve(rel);
        var name = REGION.matcher(file.getFileName().toString());
        if (!name.matches()) throw new IOException("Unknown region " + file);
        int x = Math.multiplyExact(Integer.parseInt(name.group(1)), 32);
        int z = Math.multiplyExact(Integer.parseInt(name.group(2)), 32);
        var info = new RegionStorageInfo("ReSource relighting", OVERWORLD_KEY, "chunk");
        try (var region = new RegionFile(info, file, file.getParent(), false)) {
            for (int i = slots.nextSetBit(0); i >= 0; i = slots.nextSetBit(i + 1)) {
                var pos = new ChunkPos(x + (i & 31), z + (i >> 5));
                var chunk = readChunk(region, pos);
                if (!MaterialNbt.invalidateLighting(chunk)) continue;
                try (var out = region.getChunkDataOutputStream(pos)) { NbtIo.write(chunk, out); }
                if (!readChunk(region, pos).equals(chunk)) throw new IOException("Light readback failed at " + pos);
            }
        }
    }

    static ExecutorService newWorkerPool(String prefix, int threads) {
        AtomicInteger counter = new AtomicInteger(1);
        return Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, prefix + "-" + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    private static CompoundTag readChunk(RegionFile region, ChunkPos pos) throws IOException {
        try (DataInputStream input = region.getChunkDataInputStream(pos)) {
            if (input == null) throw new IOException("Unreadable allocated chunk " + pos);
            return NbtIo.read(input, NbtAccounter.create(NBT_LIMIT));
        }
    }

    private void checkExternalChunk(Path rel) throws IOException {
        // An external payload is visited through its owning .mca. Refuse orphaned files.
        var match = Pattern.compile("c\\.(-?\\d+)\\.(-?\\d+)\\.mcc").matcher(rel.getFileName().toString());
        if (!match.matches()) throw new IOException("Unknown external chunk name");
        int x = Integer.parseInt(match.group(1));
        int z = Integer.parseInt(match.group(2));
        Path region = world.resolve(rel).resolveSibling("r." + (x >> 5) + "." + (z >> 5) + ".mca");
        if (!Files.isRegularFile(region)) throw new IOException("Missing parent region for external chunk");
        try (var file = new java.io.RandomAccessFile(region.toFile(), "r")) {
            file.seek(4L * ((x & 31) + 32 * (z & 31)));
            int sector = file.readInt() >>> 8;
            if (sector < 2) throw new IOException("Orphan external chunk");
            file.seek(sector * 4096L + 4);
            if ((file.readUnsignedByte() & 128) == 0) throw new IOException("External chunk has no external header");
        }
    }

    private static BitSet header(Path path) throws IOException {
        var used = new BitSet();
        used.set(0, 2);
        var present = new BitSet();
        try (var file = FileChannel.open(path)) {
            long length = file.size();
            if (length == 0) return present;
            if (length < 8192) throw new IOException("Malformed region header length");
            // RegionFile pads the final sector only when it closes. A flushed live preview can
            // legitimately end at the last compressed byte of a complete chunk.
            long sectors = (length + 4095) / 4096;
            var buffer = ByteBuffer.allocate(4096);
            while (buffer.hasRemaining()) if (file.read(buffer) <= 0) throw new IOException("Short region header");
            buffer.flip();
            for (int i = 0; i < 1024; i++) {
                int location = buffer.getInt();
                if (location == 0) continue;
                int start = location >>> 8;
                int count = location & 255;
                int overlap = used.nextSetBit(start);
                if (start < 2 || count == 0 || start + (long)count > sectors
                    || (overlap >= 0 && overlap < start + count)) throw new IOException("Invalid region sector " + i);
                long offset = start * 4096L;
                var prefix = ByteBuffer.allocate(5);
                while (prefix.hasRemaining()) {
                    if (file.read(prefix, offset + prefix.position()) <= 0) throw new IOException("Truncated chunk header " + i);
                }
                prefix.flip();
                int bytes = prefix.getInt();
                if (bytes <= 0 || (long)bytes + 4 > Math.min(count * 4096L, length - offset))
                    throw new IOException("Truncated chunk payload " + i);
                used.set(start, start + count);
                present.set(i);
            }
        }
        return present;
    }
}
