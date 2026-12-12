package dev.latrox.resourceunified.migration.ui;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.migration.WorldMappings;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Per-world prompt state and read-only inspection of backend migration receipts.
 *
 * <p>The UI marker is stored as a regular JSON file under {@code <world>/data/} so it travels with
 * the world, never collides with opaque binary storage checks, and stays independent per world.
 */
final class MigrationUiState {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String MARKER_FILENAME = "resourceunified_migration_ui.json";
    private static final String HISTORY_DIR_NAME = ".resourceunified-migrations";
    private static final String RECEIPT_FILENAME = "last-result.txt";
    private static final String PENDING_FILENAME = "pending.json";
    private static final String COMMITTED_FILENAME = "committed.json";
    private static final long MAX_RECEIPT_BYTES = 8192L;
    private static final long MAX_MARKER_BYTES = 4096L;

    private MigrationUiState() {}

    record ReceiptSnapshot(
        MigrationUiPayloads.LastResultStatus status,
        String text,
        boolean pendingTransaction
    ) {
        static final ReceiptSnapshot EMPTY = new ReceiptSnapshot(MigrationUiPayloads.LastResultStatus.NONE, "", false);
    }

    static Path markerPath(Path worldRoot) {
        return worldRoot.resolve("data").resolve(MARKER_FILENAME);
    }

    static boolean shouldPrepareRemoval(Path worldRoot, ReceiptSnapshot receipt) {
        // The ledger travels with the world and exists only after a committed installation.
        // A preview writes a similarly named report outside the world.
        if (dev.latrox.resourceunified.migration.ProviderRetirement.awaitingInstall(worldRoot)) return false;
        if (wasCreatedWithReSource(worldRoot)
                || Files.isRegularFile(worldRoot.resolve(WorldMappings.FILE_NAME), LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        return receipt.status() == MigrationUiPayloads.LastResultStatus.REOPENED
            || (receipt.status() == MigrationUiPayloads.LastResultStatus.REFUSED
                && receipt.text().lines().findFirst().orElse("").equals("REFUSED remove"));
    }

    static boolean isPromptHandled(Path worldRoot) {
        JsonObject marker = readMarker(worldRoot);
        return isTrue(marker, "handled");
    }

    private static boolean wasCreatedWithReSource(Path worldRoot) {
        return isTrue(readMarker(worldRoot), "created_with_resource");
    }

    private static boolean isTrue(@Nullable JsonObject marker, String field) {
        JsonElement value = marker == null ? null : marker.get(field);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }

    private static @Nullable JsonObject readMarker(Path worldRoot) {
        Path dataDir = worldRoot.resolve("data");
        if (Files.isSymbolicLink(dataDir)) {
            LOGGER.warn("Ignoring symlinked world data directory at {}", dataDir);
            return null;
        }
        Path marker = markerPath(worldRoot);
        if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
            LOGGER.warn("Ignoring non-regular migration UI marker at {}", marker);
            return null;
        }
        try {
            if (Files.size(marker) > MAX_MARKER_BYTES) {
                LOGGER.warn("Ignoring oversized migration UI marker at {}", marker);
                return null;
            }
            JsonElement parsed = JsonParser.parseString(Files.readString(marker, StandardCharsets.UTF_8));
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (IOException | RuntimeException ex) {
            LOGGER.warn("Failed to read migration UI marker at {}: {}", marker, ex.getMessage());
            return null;
        }
    }

    static void markNewWorld(Path worldRoot) {
        JsonObject state = new JsonObject();
        state.addProperty("created_with_resource", true);
        writeMarker(worldRoot, state);
    }

    static void markHandled(Path worldRoot, ServerPlayer player, String reason) {
        if (wasCreatedWithReSource(worldRoot)) return;
        JsonObject state = new JsonObject();
        state.addProperty("reason", reason);
        state.addProperty("player_uuid", player.getStringUUID());
        state.addProperty("player_name", player.getGameProfile().name());
        writeMarker(worldRoot, state);
    }

    private static void writeMarker(Path worldRoot, JsonObject root) {
        Path dataDir = worldRoot.resolve("data");
        if (Files.isSymbolicLink(dataDir)) {
            LOGGER.warn("Refusing to write migration UI marker into symlinked directory {}", dataDir);
            return;
        }
        Path marker = markerPath(worldRoot);
        if (Files.isSymbolicLink(marker)) {
            LOGGER.warn("Refusing to overwrite symlinked migration UI marker {}", marker);
            return;
        }
        try {
            Files.createDirectories(dataDir);
            root.addProperty("schema", 1);
            root.addProperty("handled", true);
            root.addProperty("updated_at", Instant.now().toString());
            ByteBuffer bytes = StandardCharsets.UTF_8.encode(GSON.toJson(root) + "\n");
            Path tmp = Files.createTempFile(dataDir, ".resourceunified-ui-", ".tmp");
            try {
                try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                    while (bytes.hasRemaining()) {
                        channel.write(bytes);
                    }
                    channel.force(true);
                }
                try {
                    Files.move(tmp, marker, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                    Files.move(tmp, marker, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException ex) {
            LOGGER.warn("Failed to persist migration UI marker at {}: {}", marker, ex.getMessage());
        }
    }

    static ReceiptSnapshot readLastResult(Path worldRoot) {
        Path parent = worldRoot.getParent();
        Path folderName = worldRoot.getFileName();
        if (parent == null || folderName == null) {
            return ReceiptSnapshot.EMPTY;
        }
        Path historyRoot = parent.resolve(HISTORY_DIR_NAME);
        Path worldHistory = historyRoot.resolve(folderName);
        if (Files.isSymbolicLink(historyRoot) || Files.isSymbolicLink(worldHistory)) {
            return ReceiptSnapshot.EMPTY;
        }
        boolean unresolved = Files.exists(worldHistory.resolve(PENDING_FILENAME), LinkOption.NOFOLLOW_LINKS)
            || Files.exists(worldHistory.resolve(COMMITTED_FILENAME), LinkOption.NOFOLLOW_LINKS);
        if (unresolved) {
            // An active pending.json or committed.json means finalization was interrupted.
            // Conservatively never surface a stale READY approval until recovery clears both markers.
            return new ReceiptSnapshot(MigrationUiPayloads.LastResultStatus.PENDING, "", true);
        }
        Path receipt = worldHistory.resolve(RECEIPT_FILENAME);
        if (!Files.isRegularFile(receipt, LinkOption.NOFOLLOW_LINKS)) {
            return new ReceiptSnapshot(MigrationUiPayloads.LastResultStatus.NONE, "", false);
        }
        try {
            if (Files.size(receipt) > MAX_RECEIPT_BYTES) {
                return new ReceiptSnapshot(MigrationUiPayloads.LastResultStatus.OTHER,
                    "Receipt file exceeds display limit: " + receipt, false);
            }
            String text = Files.readString(receipt, StandardCharsets.UTF_8).strip();
            return new ReceiptSnapshot(classifyReceipt(text), text, false);
        } catch (IOException ex) {
            LOGGER.warn("Unable to read migration receipt at {}: {}", receipt, ex.getMessage());
            return new ReceiptSnapshot(MigrationUiPayloads.LastResultStatus.NONE, "", false);
        }
    }

    // A successful receipt contains the unique run directory of its backup. A failure
    // opening the history directory itself can leave the previous receipt untouched.
    static ReceiptSnapshot resultForAttempt(ReceiptSnapshot previous, ReceiptSnapshot result, boolean remove) {
        var expected = remove ? MigrationUiPayloads.LastResultStatus.READY_REMOVE
                              : MigrationUiPayloads.LastResultStatus.READY_INSTALL;
        if (result.status() == MigrationUiPayloads.LastResultStatus.READY_INSTALL
                || result.status() == MigrationUiPayloads.LastResultStatus.READY_REMOVE) {
            if (result.status() != expected || previous.equals(result)) return ReceiptSnapshot.EMPTY;
        }
        return result;
    }

    static MigrationUiPayloads.LastResultStatus classifyReceipt(String text) {
        if (text == null || text.isBlank()) {
            return MigrationUiPayloads.LastResultStatus.NONE;
        }
        int nl = text.indexOf('\n');
        String firstLine = (nl >= 0 ? text.substring(0, nl) : text).trim();
        if (firstLine.equals("READY install")) {
            return MigrationUiPayloads.LastResultStatus.READY_INSTALL;
        }
        if (firstLine.equals("READY remove")) {
            return MigrationUiPayloads.LastResultStatus.READY_REMOVE;
        }
        if (firstLine.startsWith("REFUSED")) {
            return MigrationUiPayloads.LastResultStatus.REFUSED;
        }
        if (firstLine.startsWith("RESTORED")) {
            return MigrationUiPayloads.LastResultStatus.RESTORED;
        }
        if (firstLine.startsWith("REOPENED")) {
            return MigrationUiPayloads.LastResultStatus.REOPENED;
        }
        if (firstLine.startsWith("WORKING")) {
            return MigrationUiPayloads.LastResultStatus.WORKING;
        }
        return MigrationUiPayloads.LastResultStatus.OTHER;
    }
}
