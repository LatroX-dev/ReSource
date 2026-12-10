package dev.latrox.resourceunified.migration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldFilesOptimizationTest {

    @Test
    void parallelSnapshotManifestAndTransactionPreserveIntegrityAndReportProgress(@TempDir Path tempDir) throws IOException {
        Path world = tempDir.resolve("MultiFileWorld");
        Files.createDirectories(world.resolve("players/data"));
        Files.createDirectories(world.resolve("serverconfig"));
        Files.createDirectories(world.resolve("data/custom"));

        // Populate 24 distinct files across subdirectories to exercise parallel worker pools and batched dir syncs.
        for (int i = 0; i < 16; i++) {
            Files.writeString(world.resolve("serverconfig/mod_" + i + ".toml"), "entry = " + i + "\n".repeat(64));
        }
        for (int i = 0; i < 8; i++) {
            CompoundTag player = new CompoundTag();
            ListTag inv = new ListTag();
            CompoundTag stack = new CompoundTag();
            stack.putString("id", i % 2 == 0 ? "provider_a:tin_ingot" : "provider_b:tin_ingot");
            stack.putInt("count", 4 + i);
            stack.putByte("Slot", (byte) 0);
            inv.add(stack);
            player.put("Inventory", inv);
            NbtIo.writeCompressed(player, world.resolve("players/data/player_" + i + ".dat"));
        }

        WorldMappings forward = new WorldMappings(
            Map.of("provider_a:tin_ingot", "resourceunified:tin_ingot", "provider_b:tin_ingot", "resourceunified:tin_ingot"),
            Map.of(),
            Map.of("resourceunified:tin_ingot", "provider_a:tin_ingot"),
            Map.of(),
            Map.of(), Map.of(), Map.of());

        List<MigrationProgress.Snapshot> snapshots = new ArrayList<>();
        MigrationProgress recorder = s -> { synchronized (snapshots) { snapshots.add(s); } };

        String result = WorldTransaction.execute(world, forward, false, 0L, recorder,
            staged -> new WorldFiles(staged, forward, false, Set.of(), recorder).convert());
        assertTrue(result.startsWith("READY install\n"), result);

        // Verify all 8 players were rewritten and all 16 config files stayed byte-identical.
        for (int i = 0; i < 8; i++) {
            CompoundTag after = NbtIo.readCompressed(world.resolve("players/data/player_" + i + ".dat"), NbtAccounter.create(16L << 20));
            assertEquals("resourceunified:tin_ingot",
                after.getListOrEmpty("Inventory").getCompound(0).orElseThrow().getStringOr("id", ""));
        }
        for (int i = 0; i < 16; i++) {
            assertEquals("entry = " + i + "\n".repeat(64),
                Files.readString(world.resolve("serverconfig/mod_" + i + ".toml")));
        }

        // Verify progress snapshots hit key stages and end at 100%.
        assertTrue(snapshots.stream().anyMatch(s -> s.stage() == MigrationProgress.Stage.BACKING_UP));
        assertTrue(snapshots.stream().anyMatch(s -> s.stage() == MigrationProgress.Stage.VERIFYING_BACKUP));
        assertTrue(snapshots.stream().anyMatch(s -> s.stage() == MigrationProgress.Stage.STAGING));
        assertTrue(snapshots.stream().anyMatch(s -> s.stage() == MigrationProgress.Stage.FINALIZING));
        assertTrue(snapshots.stream().anyMatch(s -> s.stage() == MigrationProgress.Stage.INSTALLING));
        assertEquals(100, snapshots.getLast().overallPercent());
    }

    @Test
    void reusableCapturePlanMatchesSingleShotCaptureAndSupportsProjectionRestore() {
        Map<String, String> blocks = Map.of(
            "provider_a:tin_ore", "resourceunified:tin_ore",
            "provider_b:tin_ore", "resourceunified:tin_ore");
        Map<String, String> returnBlocks = Map.of("resourceunified:tin_ore", "provider_a:tin_ore");

        CompoundTag chunkA = chunkWithSingleBlock(0, 0, "provider_a:tin_ore");
        CompoundTag chunkB = chunkWithSingleBlock(1, 0, "provider_b:tin_ore");

        var plan = MaterialOrigins.planCapture(Map.of(), blocks, Map.of(), returnBlocks);
        CompoundTag plannedA = new CompoundTag();
        CompoundTag singleA = new CompoundTag();
        MaterialOrigins.capture(chunkA, plannedA, plan);
        MaterialOrigins.capture(chunkA, singleA, Map.of(), blocks, Map.of(), returnBlocks);
        assertEquals(singleA, plannedA);
        assertFalse(plannedA.isEmpty());

        CompoundTag plannedB = new CompoundTag();
        MaterialOrigins.capture(chunkB, plannedB, plan);
        assertFalse(plannedB.isEmpty());

        // Project canonical chunk back to its original provider_b via the captured ledger!
        CompoundTag canonicalChunkB = chunkWithSingleBlock(1, 0, "resourceunified:tin_ore");
        boolean restored = MaterialOrigins.restoreForProjection(canonicalChunkB, plannedB, Map.of(), blocks);
        assertTrue(restored);
        assertEquals("provider_b:tin_ore", canonicalChunkB.getListOrEmpty("sections").getCompound(0).orElseThrow()
            .getCompoundOrEmpty("block_states").getListOrEmpty("palette").getCompound(0).orElseThrow()
            .getStringOr("Name", ""));
    }

    @Test
    void regionOriginsBundlePathIsSiblingOfLegacyPerChunkDirectory(@TempDir Path tempDir) {
        Path bundle = WorldFiles.regionOriginsBundlePath(tempDir, Path.of("region/r.0.0.mca"));
        Path legacyDir = tempDir.resolve(WorldFiles.ORIGINS).resolve("region/r.0.0.mca");
        assertEquals(tempDir.resolve(WorldFiles.ORIGINS).resolve("region/r.0.0.mca.nbt"), bundle);
        assertFalse(bundle.equals(legacyDir));
        assertFalse(bundle.startsWith(legacyDir));
    }

    @Test
    void progressSnapshotsAreMonotonicAcrossStagesAndFormatCleanly() {
        float prev = -1.0f;
        for (MigrationProgress.Stage stage : MigrationProgress.Stage.values()) {
            var start = new MigrationProgress.Snapshot(stage, 0, 10, 0, 1000, 0, 0);
            var mid = new MigrationProgress.Snapshot(stage, 5, 10, 500, 1000, 20, 5);
            var end = new MigrationProgress.Snapshot(stage, 10, 10, 1000, 1000, 40, 10);
            assertTrue(start.overallFraction() >= prev);
            assertTrue(mid.overallFraction() >= start.overallFraction());
            assertTrue(end.overallFraction() >= mid.overallFraction());
            prev = end.overallFraction();
        }
        assertEquals(1.0f, prev, 1e-5f);
        assertEquals("5 / 10 files  •  1.0 / 2.0 MB",
            new MigrationProgress.Snapshot(MigrationProgress.Stage.BACKING_UP, 5, 10, 1024L * 1024L, 2L * 1024L * 1024L, 0, 0)
                .formattedCounters());
        assertEquals("4 / 8 regions  •  500 chunks inspected (120 updated)",
            new MigrationProgress.Snapshot(MigrationProgress.Stage.CONVERTING, 4, 8, 0, 0, 500, 120)
                .formattedCounters());
    }

    private static CompoundTag chunkWithSingleBlock(int cx, int cz, String blockId) {
        CompoundTag chunk = new CompoundTag();
        chunk.putInt("xPos", cx);
        chunk.putInt("zPos", cz);
        chunk.putInt("yPos", 0);
        chunk.putByte("isLightOn", (byte) 1);
        ListTag sections = new ListTag();
        CompoundTag sec = new CompoundTag();
        sec.putInt("Y", 0);
        CompoundTag blockStates = new CompoundTag();
        ListTag palette = new ListTag();
        CompoundTag entry = new CompoundTag();
        entry.putString("Name", blockId);
        palette.add(entry);
        blockStates.put("palette", palette);
        sec.put("block_states", blockStates);
        sections.add(sec);
        chunk.put("sections", sections);
        return chunk;
    }
}
