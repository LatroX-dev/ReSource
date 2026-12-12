package dev.latrox.resourceunified.pack;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class OreDistributionScannerTest {
    @Test
    void reportsMissingChunksAndPropagatesWriteFailures(@TempDir Path dir) throws IOException {
        var report = new OreDistributionScanner.ScanReport(Identifier.parse("minecraft:overworld"), 0, 0,
            6, 9, 0, 0, List.of(), Map.of(), dir.resolve("scan.json"), dir.resolve("scan.csv"));
        OreDistributionScanner.writeReports(report);
        assertTrue(Files.readString(report.jsonPath()).contains("\"unloaded_chunks_skipped\": 160"));
        Files.delete(report.csvPath());
        Files.createDirectory(report.csvPath());
        assertThrows(UncheckedIOException.class, () -> OreDistributionScanner.writeReports(report));
    }
}
