package dev.latrox.resourceunified.pack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.NativeOrePlacements;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

/**
 * Live chunk ore-distribution scanner invoked via {@code /resourceunified scan-ores [radius_chunks]}.
 * Uses section-palette pre-filtering ({@link LevelChunkSection#maybeHas}) to measure real ore counts,
 * blocks/chunk, Y-range, peak Y, and per-mod totals, writing structured JSON and CSV reports to {@code logs/}.
 */
public final class OreDistributionScanner {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static final int DEFAULT_RADIUS = 3;
    public static final int MIN_RADIUS = 1;
    public static final int MAX_RADIUS = 6;

    private static final TagKey<Block> COMMON_ORES = TagKey.create(
        Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "ores"));
    private static final class Catalogue {
        static final Set<String> ORE_PATHS = NativeOrePlacements.oreBlockPaths();
    }

    private OreDistributionScanner() {}

    public record OreStats(
        Identifier blockId,
        long totalBlocks,
        double blocksPerChunk,
        int chunksWithOre,
        int minY,
        int maxY,
        int peakY,
        Map<Integer, Long> yHistogram
    ) {}

    public record ScanReport(
        Identifier dimension,
        int centerChunkX,
        int centerChunkZ,
        int radiusChunks,
        int totalChunksScanned,
        long totalOreBlocks,
        long elapsedMs,
        List<OreStats> ores,
        Map<String, Long> totalsByMod,
        Path jsonPath,
        Path csvPath
    ) {}

    private record Job(CommandSourceStack source, Scan scan) {}
    private static final Map<MinecraftServer, Job> JOBS = new ConcurrentHashMap<>();

    public static void register() {
        NeoForge.EVENT_BUS.addListener(OreDistributionScanner::tick);
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> JOBS.remove(event.getServer()));
    }

    public static int runCommand(CommandSourceStack source, int requestedRadius) {
        BlockPos origin = BlockPos.containing(source.getPosition());
        Scan scan = new Scan(source.getLevel(), origin.getX() >> 4, origin.getZ() >> 4, requestedRadius);
        if (JOBS.putIfAbsent(source.getServer(), new Job(source, scan)) != null) {
            source.sendFailure(Component.literal("ReSource: an ore scan is already running."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("ReSource: scanning loaded chunks only."), false);
        return 1;
    }

    private static void tick(ServerTickEvent.Post event) {
        Job job = JOBS.get(event.getServer());
        if (job == null) return;
        try {
            // Access live palettes only on the server thread. Yield between chunks.
            long start = System.nanoTime();
            while (job.scan().step()) {
                if (System.nanoTime() - start >= 3_000_000L) return;
            }
            JOBS.remove(event.getServer());
            publish(job.source(), job.scan().finish(FMLPaths.GAMEDIR.get().resolve("logs")));
        } catch (RuntimeException error) {
            JOBS.remove(event.getServer());
            LOGGER.warn("Could not complete ore scan", error);
            job.source().sendFailure(Component.literal("ReSource: ore scan or report export failed. Check the server log."));
        }
    }

    private static void publish(CommandSourceStack source, ScanReport report) {
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
            "ReSource ore scan [%s]: %d loaded chunks (radius %d around %d,%d) in %dms -> %d total ore blocks across %d ore types.",
            report.dimension(), report.totalChunksScanned(), report.radiusChunks(),
            report.centerChunkX(), report.centerChunkZ(), report.elapsedMs(),
            report.totalOreBlocks(), report.ores().size())), false);

        if (!report.totalsByMod().isEmpty()) {
            StringBuilder byMod = new StringBuilder("By mod: ");
            boolean first = true;
            for (var entry : report.totalsByMod().entrySet()) {
                if (!first) byMod.append(", ");
                first = false;
                byMod.append(entry.getKey()).append('=').append(entry.getValue());
            }
            source.sendSuccess(() -> Component.literal(byMod.toString()), false);
        }

        int shown = Math.min(15, report.ores().size());
        for (int i = 0; i < shown; i++) {
            OreStats stat = report.ores().get(i);
            source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                "  %s: %d (%.2f/chunk, Y %d..%d, peak Y %d)",
                stat.blockId(), stat.totalBlocks(), stat.blocksPerChunk(),
                stat.minY(), stat.maxY(), stat.peakY())), false);
        }
        if (report.ores().size() > shown) {
            int remaining = report.ores().size() - shown;
            source.sendSuccess(() -> Component.literal("  ... (+" + remaining + " more in report files)"), false);
        }
        source.sendSuccess(() -> Component.literal(
            "Saved reports: " + report.jsonPath().getFileName() + " and " + report.csvPath().getFileName()), false);
    }

    /** Synchronous server-thread API. Never loads or generates a chunk. */
    public static ScanReport scan(ServerLevel level, int centerChunkX, int centerChunkZ, int radius, Path logsDir) {
        Scan scan = new Scan(level, centerChunkX, centerChunkZ, radius);
        while (scan.step()) { /* drain immediately for callers on the server thread */ }
        return scan.finish(logsDir);
    }

    private static final class Scan {
        private final long startNanos = System.nanoTime();
        private final ServerLevel level;
        private final int centerChunkX, centerChunkZ, radius;
        private int cursor, totalChunks;
        private long totalOreBlocks;

        Scan(ServerLevel level, int centerChunkX, int centerChunkZ, int radius) {
            this.level = level;
            this.centerChunkX = centerChunkX;
            this.centerChunkZ = centerChunkZ;
            this.radius = Math.clamp(radius, 0, MAX_RADIUS);
        }

        final class Acc {
            long total;
            int chunks;
            int minY = Integer.MAX_VALUE;
            int maxY = Integer.MIN_VALUE;
            final Map<Integer, Long> byY = new HashMap<>();
        }
        private final Map<Identifier, Acc> statsByBlock = new HashMap<>();
        private final Map<String, Long> totalsByMod = new TreeMap<>();

        boolean step() {
            int side = 2 * radius + 1;
            if (cursor >= side * side) return false;
            int cx = centerChunkX + cursor / side - radius;
            int cz = centerChunkZ + cursor % side - radius;
            cursor++;
            LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) return true;
            totalChunks++;
            Set<Identifier> seenInChunk = new HashSet<>();
            LevelChunkSection[] sections = chunk.getSections();
            for (int sIdx = 0; sIdx < sections.length; sIdx++) {
                LevelChunkSection section = sections[sIdx];
                if (section == null || section.hasOnlyAir() || !section.maybeHas(OreDistributionScanner::isOreState)) {
                    continue;
                }
                int baseY = level.getMinY() + (sIdx << 4);
                for (int y = 0; y < 16; y++) {
                    int worldY = baseY + y;
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            BlockState state = section.getBlockState(x, y, z);
                            if (!isOreState(state)) {
                                continue;
                            }
                            Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
                            Acc acc = statsByBlock.computeIfAbsent(blockId, ignored -> new Acc());
                            acc.total++;
                            if (worldY < acc.minY) acc.minY = worldY;
                            if (worldY > acc.maxY) acc.maxY = worldY;
                            acc.byY.merge(worldY, 1L, Long::sum);
                            if (seenInChunk.add(blockId)) {
                                acc.chunks++;
                            }
                            totalsByMod.merge(blockId.getNamespace(), 1L, Long::sum);
                            totalOreBlocks++;
                        }
                    }
                }
            }
            return true;
        }

        ScanReport finish(Path logsDir) {
            List<OreStats> ores = new ArrayList<>(statsByBlock.size());
            for (var entry : statsByBlock.entrySet()) {
                Acc acc = entry.getValue();
                int peakY = acc.minY;
                long peakCount = -1L;
                TreeMap<Integer, Long> sortedY = new TreeMap<>(acc.byY);
                for (var yEntry : sortedY.entrySet()) {
                    if (yEntry.getValue() > peakCount) {
                        peakCount = yEntry.getValue();
                        peakY = yEntry.getKey();
                    }
                }
                ores.add(new OreStats(
                    entry.getKey(),
                    acc.total,
                    acc.total / (double) totalChunks,
                    acc.chunks,
                    acc.minY,
                    acc.maxY,
                    peakY,
                    Map.copyOf(sortedY)));
            }
            ores.sort(Comparator.comparingLong(OreStats::totalBlocks).reversed()
                .thenComparing(s -> s.blockId().toString()));

            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            Identifier dimId = level.dimension().identifier();
            String safeDim = dimId.toString().replace(':', '_').replace('/', '_');
            Path jsonPath = logsDir.resolve("resourceunified-ore-scan-" + safeDim + ".json");
            Path csvPath = logsDir.resolve("resourceunified-ore-scan-" + safeDim + ".csv");

            ScanReport report = new ScanReport(
                dimId, centerChunkX, centerChunkZ, radius, totalChunks, totalOreBlocks, elapsedMs,
                List.copyOf(ores), Map.copyOf(totalsByMod), jsonPath, csvPath);
            writeReports(report);
            return report;
        }
    }

    static boolean isOreState(BlockState state) {
        if (state.isAir()) {
            return false;
        }
        if (state.is(COMMON_ORES)
                || state.is(BlockTags.COAL_ORES)
                || state.is(BlockTags.IRON_ORES)
                || state.is(BlockTags.COPPER_ORES)
                || state.is(BlockTags.GOLD_ORES)
                || state.is(BlockTags.REDSTONE_ORES)
                || state.is(BlockTags.EMERALD_ORES)
                || state.is(BlockTags.LAPIS_ORES)
                || state.is(BlockTags.DIAMOND_ORES)
                || state.is(Blocks.NETHER_QUARTZ_ORE)
                || state.is(Blocks.ANCIENT_DEBRIS)) {
            return true;
        }
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String path = id.getPath();
        return Catalogue.ORE_PATHS.contains(path) || path.endsWith("_ore") || path.startsWith("ore_");
    }

    static void writeReports(ScanReport report) {
        try {
            Path parent = report.jsonPath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("dimension", report.dimension().toString());
            root.put("center_chunk", List.of(report.centerChunkX(), report.centerChunkZ()));
            root.put("radius_chunks", report.radiusChunks());
            root.put("chunks_scanned", report.totalChunksScanned());
            int side = 2 * report.radiusChunks() + 1;
            root.put("unloaded_chunks_skipped", side * side - report.totalChunksScanned());
            root.put("total_ore_blocks", report.totalOreBlocks());
            root.put("elapsed_ms", report.elapsedMs());
            root.put("totals_by_mod", report.totalsByMod());
            List<Map<String, Object>> oreRows = new ArrayList<>(report.ores().size());
            for (OreStats s : report.ores()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("block_id", s.blockId().toString());
                row.put("mod", s.blockId().getNamespace());
                row.put("total_blocks", s.totalBlocks());
                row.put("blocks_per_chunk", Math.round(s.blocksPerChunk() * 1000.0) / 1000.0);
                row.put("chunks_with_ore", s.chunksWithOre());
                row.put("min_y", s.minY());
                row.put("max_y", s.maxY());
                row.put("peak_y", s.peakY());
                Map<String, Long> hist = new LinkedHashMap<>();
                s.yHistogram().forEach((y, c) -> hist.put(String.valueOf(y), c));
                row.put("y_histogram", hist);
                oreRows.add(row);
            }
            root.put("ores", oreRows);
            Files.writeString(report.jsonPath(), PRETTY_GSON.toJson(root) + "\n", StandardCharsets.UTF_8);

            StringBuilder csv = new StringBuilder();
            csv.append("block_id,mod,total_blocks,blocks_per_chunk,chunks_with_ore,min_y,max_y,peak_y\n");
            for (OreStats s : report.ores()) {
                csv.append(String.format(Locale.ROOT, "%s,%s,%d,%.3f,%d,%d,%d,%d%n",
                    s.blockId(), s.blockId().getNamespace(), s.totalBlocks(), s.blocksPerChunk(),
                    s.chunksWithOre(), s.minY(), s.maxY(), s.peakY()));
            }
            Files.writeString(report.csvPath(), csv.toString(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Unable to write ReSource ore scan reports", ex);
        }
    }
}
