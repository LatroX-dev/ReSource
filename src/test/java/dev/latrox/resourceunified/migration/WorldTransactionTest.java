package dev.latrox.resourceunified.migration;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class WorldTransactionTest {
    private static final WorldMappings EMPTY = new WorldMappings(Map.of(), Map.of(), Map.of(), Map.of());

    @Test
    void preflightFailureReplacesOldApprovalWithoutClaimingAnotherBackup(@TempDir Path temp) throws IOException {
        var world = Files.createDirectory(temp.resolve("world"));
        WorldTransaction.execute(world, EMPTY, false, 0, staged -> "first run");
        WorldTransaction.invalidateRemovalAfterReopen(world);
        var failure = assertThrows(IOException.class, () -> WorldTransaction.execute(
            world, EMPTY, true, Long.MAX_VALUE / 2, staged -> fail("Must not run conversion")));
        assertTrue(failure.getMessage().contains("Not enough disk space"));
        String receipt = Files.readString(WorldTransaction.history(world).resolve("last-result.txt"));
        assertTrue(receipt.startsWith("REFUSED remove\n"));
        assertFalse(receipt.contains("Backup:"));
    }

    @Test
    void interruptedTransactionRestoresOriginalAndReclaimsOnlyStagingCopy(@TempDir Path temp) throws IOException {
        var world = Files.createDirectory(temp.resolve("world"));
        var base = WorldTransaction.history(world);
        var run = UUID.randomUUID().toString();
        var work = base.resolve(run);
        var backup = Files.createDirectories(work.resolve("backup"));
        var staged = Files.createDirectories(work.resolve("prepared"));
        Files.writeString(backup.resolve("record"), "before");
        Files.writeString(staged.resolve("record"), "after");
        Files.writeString(world.resolve("record"), "after");
        var before = WorldTransaction.manifest(backup).get("record");
        var after = WorldTransaction.manifest(world).get("record");
        Files.writeString(base.resolve("pending.json"), """
            {"run":"%s","files":[{"path":"record","before":"%s","after":"%s"}]}
            """.formatted(run, before, after));
        assertTrue(WorldTransaction.recover(world));
        assertEquals("before", Files.readString(world.resolve("record")));
        assertEquals("before", Files.readString(backup.resolve("record")));
        assertFalse(Files.exists(staged));
        assertFalse(WorldTransaction.recover(world));
    }

    @Test
    void previewCountsQuantitiesAndPlacedBlocksWithoutChangingWorld(@TempDir Path temp) throws Exception {
        var world = Files.createDirectory(temp.resolve("world"));
        var root = TagParser.parseCompoundFully("""
            {Inventory:[{Slot:0b,id:"example:tin",count:37}],
             sections:[{Y:0b,block_states:{palette:[{Name:"example:ore"}]}}]}
            """);
        NbtIo.writeCompressed(root, world.resolve("test.dat"));
        var original = WorldTransaction.manifest(world);
        var mapping = new WorldMappings(Map.of("example:tin", "resourceunified:tin_ingot"),
            Map.of("example:ore", "resourceunified:tin_ore"), Map.of(), Map.of());
        WorldTransaction.preview(world, mapping, false);
        assertEquals(original, WorldTransaction.manifest(world));
        var json = JsonParser.parseString(Files.readString(WorldTransaction.history(world).resolve("preview.json")))
            .getAsJsonObject();
        var before = json.getAsJsonObject("before");
        var after = json.getAsJsonObject("after");
        assertEquals(37, before.getAsJsonObject("stack_units").get("example:tin").getAsInt());
        assertEquals(37, after.getAsJsonObject("stack_units").get("resourceunified:tin_ingot").getAsInt());
        assertEquals(4096, before.getAsJsonObject("placed_blocks").get("example:ore").getAsInt());
        assertEquals(4096, after.getAsJsonObject("placed_blocks").get("resourceunified:tin_ore").getAsInt());
    }
}
