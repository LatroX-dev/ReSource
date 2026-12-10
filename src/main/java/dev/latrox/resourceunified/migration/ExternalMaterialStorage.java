package dev.latrox.resourceunified.migration;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UTFDataFormatException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;

/**
 * Native offline handler for EnderDrives binary snapshot/WAL storage pairs.
 * Call only on a stopped world's staging copy.
 */
public final class ExternalMaterialStorage {
    private static final String OWN_PREFIX = "resourceunified:";
    private static final String ITEM_BIN = "data/enderdrives/enderdrives.bin";
    private static final String ITEM_WAL = "data/enderdrives/enderdrives.wal";
    private static final String FLUID_BIN = "data/enderdrives/enderdrives_fluids.bin";
    private static final String FLUID_WAL = "data/enderdrives/enderdrives_fluids.wal";

    private static final String ITEM_SNAPSHOT_MAGIC = "EDB2";
    private static final String FLUID_SNAPSHOT_MAGIC = "EFDB2";
    private static final int SNAPSHOT_FORMAT = 2;
    private static final int ITEM_WAL_TX_MAGIC = 0x45445732; // "EDW2"
    private static final int FLUID_WAL_TX_MAGIC = 0x45465732; // "EFW2"
    private static final int FLUID_WAL_GEN_MAGIC = 0x45464732; // "EFG2"

    private static final int MAX_WAL_MARKERS = 10_000;
    private static final int MAX_SNAPSHOT_ENTRIES = 10_000_000;
    private static final int MAX_ITEM_KEY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_FLUID_KEY_BYTES = 32 * 1024 * 1024;
    private static final int MAX_WAL_RECORD_BYTES = 64 * 1024 * 1024;
    private static final int MAX_ITEM_WAL_TX_OPS = 100_000;
    private static final int MAX_FLUID_WAL_TX_OPS = 1_000_000;
    private static final int MAX_FLUID_SCOPE_UTF8 = 32_767;
    private static final long MAX_CRC32 = 0xFFFFFFFFL;

    private static final Pattern ROTATED_ITEM_WAL = Pattern.compile("^enderdrives\\.wal\\.\\d+$");
    private static final Pattern ROTATED_FLUID_WAL = Pattern.compile("^enderdrives_fluids\\.wal\\.\\d+$");

    private ExternalMaterialStorage() {}

    public static boolean isSupported(Path relative) {
        String key = normalizeRelative(relative);
        return key != null && (key.equals(ITEM_BIN) || key.equals(ITEM_WAL)
            || key.equals(FLUID_BIN) || key.equals(FLUID_WAL));
    }

    /**
     * Verifies and, when required, rewrites the owning EnderDrives snapshot/WAL pair in {@code stagedWorld}.
     * Idempotent across calls on either member of the pair: returns {@code true} only when files are updated.
     */
    public static boolean rewrite(Path stagedWorld, Path relative, Map<String, String> items, boolean remove)
            throws IOException {
        return rewrite(stagedWorld, relative, items, remove, Set.of());
    }

    static boolean rewrite(Path stagedWorld, Path relative, Map<String, String> items, boolean remove, Set<String> retiring) throws IOException {
        return rewrite(stagedWorld, relative, new MaterialNbt.ItemRules(items, Map.of()), remove, retiring);
    }

    static boolean rewrite(Path stagedWorld, Path relative, MaterialNbt.ItemRules items, boolean remove, Set<String> retiring)
            throws IOException {
        return rewrite(stagedWorld, relative, items, Map.of(), remove, retiring);
    }

    static boolean rewrite(Path stagedWorld, Path relative, MaterialNbt.ItemRules items, Map<String, String> blocks,
                           boolean remove, Set<String> retiring) throws IOException {
        Objects.requireNonNull(stagedWorld, "stagedWorld");
        Objects.requireNonNull(relative, "relative");
        Objects.requireNonNull(items, "items");
        Objects.requireNonNull(blocks, "blocks");
        String key = normalizeRelative(relative);
        if (key == null) throw new IOException("Unsupported external storage path: " + relative);

        Path root = stagedWorld.toAbsolutePath().normalize();
        Path dir = root.resolve("data").resolve("enderdrives").normalize();
        if (!dir.startsWith(root)) throw new IOException("External storage path escapes staging root");
        if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected regular directory at " + dir);
        }

        return switch (key) {
            case ITEM_BIN, ITEM_WAL -> rewriteItemPair(dir, items, blocks, remove, retiring);
            case FLUID_BIN, FLUID_WAL -> verifyFluidPair(dir, items, blocks, remove, retiring);
            default -> throw new IOException("Unsupported external storage path: " + relative);
        };
    }

    private static boolean rewriteItemPair(Path dir, MaterialNbt.ItemRules items, Map<String, String> blocks,
                                           boolean remove, Set<String> retiring) throws IOException {
        rejectRotatedWals(dir, ROTATED_ITEM_WAL, "item");
        Path binPath = dir.resolve("enderdrives.bin");
        Path walPath = dir.resolve("enderdrives.wal");
        requireRegularIfPresent(binPath);
        requireRegularIfPresent(walPath);

        ItemPairState loaded = loadItemPair(binPath, walPath, items, blocks, remove, retiring);
        Map<BucketKey, BigInteger> bucketTotalsBefore = bucketTotals(loaded.entries());
        BigInteger totalBefore = sumTotals(bucketTotalsBefore);

        boolean needsWrite = loaded.historicalReferenceFound();
        Map<SemanticItemKey, RewrittenItem> merged = new LinkedHashMap<>();
        for (var entry : loaded.entries().entrySet()) {
            RawKey rawKey = entry.getKey();
            long count = entry.getValue();
            CompoundTag decoded = decodeItemStackTag(rawKey.payload());
            boolean wasSealed = SavedMaterialStacks.isSealedParcel(decoded);
            CompoundTag working = decoded.copy();
            boolean changed = rewriteItemStackTag(working, items, blocks, remove, retiring);
            if (changed) needsWrite = true;
            if (wasSealed && !SavedMaterialStacks.isSealedParcel(working)) {
                int factor = working.getIntOr("count", 1);
                if (factor > 1) {
                    count = Math.multiplyExact(count, factor);
                    working.putInt("count", 1);
                    BigInteger delta = BigInteger.valueOf(entry.getValue()).multiply(BigInteger.valueOf(factor - 1));
                    BucketKey bucket = new BucketKey(rawKey.scope(), rawKey.freq());
                    bucketTotalsBefore.merge(bucket, delta, BigInteger::add);
                    totalBefore = totalBefore.add(delta);
                    needsWrite = true;
                }
            }

            CompoundTag identity = semanticItemIdentity(working);
            SemanticItemKey semanticKey = new SemanticItemKey(rawKey.scope(), rawKey.freq(), identity);
            RewrittenItem existing = merged.get(semanticKey);
            if (existing == null) {
                byte[] bytes = changed ? encodeTag(working) : rawKey.payload();
                merged.put(semanticKey, new RewrittenItem(rawKey.scope(), rawKey.freq(), bytes, count, !changed));
            } else {
                long combined = addExactCount(existing.count(), count);
                if (existing.untouched()) {
                    merged.put(semanticKey, new RewrittenItem(
                        existing.scope(), existing.freq(), existing.itemBytes(), combined, true));
                } else if (!changed) {
                    merged.put(semanticKey, new RewrittenItem(
                        existing.scope(), existing.freq(), rawKey.payload(), combined, true));
                } else {
                    merged.put(semanticKey, new RewrittenItem(
                        existing.scope(), existing.freq(), existing.itemBytes(), combined, false));
                }
            }
        }

        if (!needsWrite) return false;

        TreeMap<RawKey, Long> output = new TreeMap<>();
        for (RewrittenItem item : merged.values()) {
            RawKey outKey = new RawKey(item.scope(), item.freq(), item.itemBytes());
            Long prev = output.get(outKey);
            output.put(outKey, prev == null ? item.count() : addExactCount(prev, item.count()));
        }

        verifyTotalsMatch(bucketTotalsBefore, totalBefore, output);

        if (loaded.hasSnapshot()) {
            byte[] snapshotBytes = encodeItemSnapshot(loaded.modVersion(), loaded.timestamp(), output);
            writeAndVerifyItemSnapshot(binPath, snapshotBytes, items, blocks, remove, retiring, bucketTotalsBefore, totalBefore);
            if (Files.exists(walPath, LinkOption.NOFOLLOW_LINKS) && Files.size(walPath) > 0) {
                atomicWrite(walPath, new byte[0]);
            }
        } else {
            byte[] walBytes = encodeItemWal(output);
            writeAndVerifyItemWalOnly(walPath, walBytes, items, blocks, remove, retiring, bucketTotalsBefore, totalBefore);
        }

        ItemPairState finalState = loadItemPair(binPath, walPath, items, blocks, remove, retiring);
        if (finalState.historicalReferenceFound()) {
            throw new IOException("Post-write verification detected remaining unrewritten item WAL references");
        }
        verifyCleanItemEntries(finalState.entries(), items, blocks, remove, retiring);
        verifyTotalsMatch(bucketTotalsBefore, totalBefore, finalState.entries());
        return true;
    }

    private static boolean verifyFluidPair(Path dir, MaterialNbt.ItemRules items, Map<String, String> blocks,
                                           boolean remove, Set<String> retiring) throws IOException {
        rejectRotatedWals(dir, ROTATED_FLUID_WAL, "fluid");
        Path binPath = dir.resolve("enderdrives_fluids.bin");
        Path walPath = dir.resolve("enderdrives_fluids.wal");
        requireRegularIfPresent(binPath);
        requireRegularIfPresent(walPath);

        Map<RawKey, Long> state = new TreeMap<>();
        Map<String, WalCheckpoint> checkpoints = Map.of();

        if (Files.exists(binPath, LinkOption.NOFOLLOW_LINKS) && Files.size(binPath) > 0) {
            SnapshotData snap = readSnapshot(binPath, FLUID_SNAPSHOT_MAGIC, false);
            checkpoints = snap.checkpoints();
            for (var entry : snap.entries().entrySet()) {
                verifyFluidStackBytes(entry.getKey().payload(), items, blocks, remove, retiring);
                state.put(entry.getKey(), entry.getValue());
            }
        }

        validateCheckpointsOnlyCurrent(checkpoints, "enderdrives_fluids.wal");
        WalCheckpoint currentCp = checkpoints.get("enderdrives_fluids.wal");
        verifyFluidWal(walPath, currentCp, state, items, blocks, remove, retiring);
        return false;
    }

    private static ItemPairState loadItemPair(Path binPath, Path walPath, MaterialNbt.ItemRules items,
                                              Map<String, String> blocks, boolean remove, Set<String> retiring)
            throws IOException {
        TreeMap<RawKey, Long> state = new TreeMap<>();
        Map<String, WalCheckpoint> checkpoints = Map.of();
        boolean hasSnapshot = false;
        String modVersion = null;
        long timestamp = 0L;

        if (Files.exists(binPath, LinkOption.NOFOLLOW_LINKS) && Files.size(binPath) > 0) {
            SnapshotData snap = readSnapshot(binPath, ITEM_SNAPSHOT_MAGIC, true);
            hasSnapshot = true;
            modVersion = snap.modVersion();
            timestamp = snap.timestamp();
            checkpoints = snap.checkpoints();
            for (var entry : snap.entries().entrySet()) {
                decodeItemStackTag(entry.getKey().payload());
                state.put(entry.getKey(), entry.getValue());
            }
        }

        validateCheckpointsOnlyCurrent(checkpoints, "enderdrives.wal");
        WalCheckpoint currentCp = checkpoints.get("enderdrives.wal");
        boolean historicalRef = replayItemWal(walPath, currentCp, state, items, blocks, remove, retiring);
        return new ItemPairState(hasSnapshot, modVersion, timestamp, state, historicalRef);
    }

    private static SnapshotData readSnapshot(Path path, String expectedMagic, boolean itemDb) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            String magic;
            try {
                magic = in.readUTF();
            } catch (UTFDataFormatException | EOFException e) {
                throw new IOException("Unsupported or corrupt snapshot header", e);
            }
            if (!expectedMagic.equals(magic)) {
                throw new IOException("Unsupported snapshot format header: " + magic);
            }
            String modVersion = in.readUTF();
            if (modVersion.isEmpty()) throw new IOException("Empty snapshot mod version");
            int format = in.readInt();
            if (format != SNAPSHOT_FORMAT) {
                throw new IOException("Unsupported snapshot format version: " + format);
            }
            long timestamp = in.readLong();
            int markerCount = in.readInt();
            if (markerCount < 0 || markerCount > MAX_WAL_MARKERS) {
                throw new IOException("Invalid snapshot WAL marker count: " + markerCount);
            }
            Map<String, WalCheckpoint> checkpoints = new LinkedHashMap<>();
            for (int i = 0; i < markerCount; i++) {
                String fileName = in.readUTF();
                long length = in.readLong();
                long checksum = in.readLong();
                if (!isSafeWalMarker(fileName, length, itemDb) || checksum < 0 || checksum > MAX_CRC32) {
                    throw new IOException("Invalid snapshot WAL checkpoint marker: " + fileName);
                }
                if (checkpoints.put(fileName, new WalCheckpoint(fileName, length, checksum)) != null) {
                    throw new IOException("Duplicate snapshot WAL checkpoint marker: " + fileName);
                }
            }
            int entryCount = in.readInt();
            if (entryCount < 0 || entryCount > MAX_SNAPSHOT_ENTRIES) {
                throw new IOException("Invalid snapshot entry count: " + entryCount);
            }
            int maxKeyBytes = itemDb ? MAX_ITEM_KEY_BYTES : MAX_FLUID_KEY_BYTES;
            TreeMap<RawKey, Long> entries = new TreeMap<>();
            for (int i = 0; i < entryCount; i++) {
                String scope = in.readUTF();
                validateScope(scope, itemDb);
                int freq = in.readInt();
                int keyLen = in.readInt();
                if (keyLen <= 0 || keyLen > maxKeyBytes) {
                    throw new IOException("Invalid snapshot key length: " + keyLen);
                }
                byte[] keyBytes = readExact(in, keyLen);
                long count = in.readLong();
                if (count <= 0) {
                    throw new IOException("Invalid non-positive snapshot entry count: " + count);
                }
                RawKey key = new RawKey(scope, freq, keyBytes);
                Long prev = entries.get(key);
                entries.put(key, prev == null ? count : addExactCount(prev, count));
            }
            if (in.read() != -1) {
                throw new IOException("Trailing bytes after snapshot payload");
            }
            return new SnapshotData(modVersion, timestamp, checkpoints, entries);
        } catch (EOFException e) {
            throw new IOException("Truncated snapshot file", e);
        }
    }

    private static boolean replayItemWal(Path walPath, WalCheckpoint checkpoint, TreeMap<RawKey, Long> state,
                                         MaterialNbt.ItemRules items, Map<String, String> blocks,
                                         boolean remove, Set<String> retiring) throws IOException {
        boolean walExists = Files.exists(walPath, LinkOption.NOFOLLOW_LINKS);
        long walSize = walExists ? Files.size(walPath) : 0L;
        long skipOffset = resolveCheckpointOffset(walPath, walExists, walSize, checkpoint, "item");
        if (walSize == 0L) return false;

        boolean historicalReferenceFound = false;
        boolean reachedCheckpointBoundary = (skipOffset == 0L);

        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(walPath)))) {
            long pos = 0L;
            while (pos < walSize) {
                long recordStart = pos;
                if (recordStart == skipOffset) reachedCheckpointBoundary = true;
                long remaining = walSize - pos;
                if (remaining < 4L) throw new IOException("Truncated item WAL record length at offset " + recordStart);
                int recordLen = in.readInt();
                if (recordLen <= 0 || recordLen > MAX_WAL_RECORD_BYTES) {
                    throw new IOException("Invalid item WAL record length " + recordLen + " at offset " + recordStart);
                }
                if (remaining - 4L < (long) recordLen + 8L) {
                    throw new IOException("Truncated item WAL record at offset " + recordStart);
                }
                byte[] payload = readExact(in, recordLen);
                long expectedCrc = in.readLong();
                if (crc32(payload) != expectedCrc) {
                    throw new IOException("Item WAL checksum mismatch at offset " + recordStart);
                }
                pos += 4L + recordLen + 8L;
                if (pos == skipOffset) reachedCheckpointBoundary = true;

                List<WalOp> ops = parseItemWalPayload(payload);
                boolean uncheckpointed = recordStart >= skipOffset;
                for (WalOp op : ops) {
                    CompoundTag tag = decodeItemStackTag(op.keyBytes());
                    if (needsMaterialCleanup(tag, items, blocks, remove, retiring)) {
                        historicalReferenceFound = true;
                    }
                    if (uncheckpointed) {
                        applyDelta(state, new RawKey(op.scope(), op.freq(), op.keyBytes()), op.delta(), "item");
                    }
                }
            }
        } catch (EOFException e) {
            throw new IOException("Unexpected end of item WAL", e);
        }

        if (!reachedCheckpointBoundary) {
            throw new IOException("Item WAL checkpoint offset " + skipOffset + " is not aligned to a record boundary");
        }
        return historicalReferenceFound;
    }

    private static void verifyFluidWal(Path walPath, WalCheckpoint checkpoint, Map<RawKey, Long> state,
                                       MaterialNbt.ItemRules items, Map<String, String> blocks,
                                       boolean remove, Set<String> retiring) throws IOException {
        boolean walExists = Files.exists(walPath, LinkOption.NOFOLLOW_LINKS);
        long walSize = walExists ? Files.size(walPath) : 0L;
        long skipOffset = resolveCheckpointOffset(walPath, walExists, walSize, checkpoint, "fluid");
        if (walSize == 0L) return;

        boolean reachedCheckpointBoundary = (skipOffset == 0L);

        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(walPath)))) {
            long pos = 0L;
            while (pos < walSize) {
                long recordStart = pos;
                if (recordStart == skipOffset) reachedCheckpointBoundary = true;
                long remaining = walSize - pos;
                if (remaining < 4L) throw new IOException("Truncated fluid WAL record length at offset " + recordStart);
                int recordLen = in.readInt();
                if (recordLen <= 0 || recordLen > MAX_WAL_RECORD_BYTES) {
                    throw new IOException("Invalid fluid WAL record length " + recordLen + " at offset " + recordStart);
                }
                if (remaining - 4L < (long) recordLen + 8L) {
                    throw new IOException("Truncated fluid WAL record at offset " + recordStart);
                }
                byte[] payload = readExact(in, recordLen);
                long expectedCrc = in.readLong();
                if (crc32(payload) != expectedCrc) {
                    throw new IOException("Fluid WAL checksum mismatch at offset " + recordStart);
                }
                pos += 4L + recordLen + 8L;
                if (pos == skipOffset) reachedCheckpointBoundary = true;

                List<WalOp> ops = parseFluidWalPayload(payload);
                boolean uncheckpointed = recordStart >= skipOffset;
                for (WalOp op : ops) {
                    verifyFluidStackBytes(op.keyBytes(), items, blocks, remove, retiring);
                    if (uncheckpointed) {
                        applyDelta(state, new RawKey(op.scope(), op.freq(), op.keyBytes()), op.delta(), "fluid");
                    }
                }
            }
        } catch (EOFException e) {
            throw new IOException("Unexpected end of fluid WAL", e);
        }

        if (!reachedCheckpointBoundary) {
            throw new IOException("Fluid WAL checkpoint offset " + skipOffset + " is not aligned to a record boundary");
        }
    }

    private static List<WalOp> parseItemWalPayload(byte[] payload) throws IOException {
        if (payload.length >= 8 && readBigEndianInt(payload, 0) == ITEM_WAL_TX_MAGIC) {
            try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
                in.readInt(); // magic
                int opCount = in.readInt();
                if (opCount <= 0 || opCount > MAX_ITEM_WAL_TX_OPS || (long) opCount * 16L > in.available()) {
                    throw new IOException("Invalid item WAL transaction operation count: " + opCount);
                }
                List<WalOp> ops = new ArrayList<>(opCount);
                for (int i = 0; i < opCount; i++) {
                    int opLen = in.readInt();
                    if (opLen <= 0 || opLen > MAX_WAL_RECORD_BYTES || opLen > in.available()) {
                        throw new IOException("Invalid item WAL operation length: " + opLen);
                    }
                    ops.add(parseSingleWalOp(readExact(in, opLen), true));
                }
                if (in.read() != -1) throw new IOException("Trailing bytes in item WAL transaction");
                return ops;
            }
        }
        return List.of(parseSingleWalOp(payload, true));
    }

    private static List<WalOp> parseFluidWalPayload(byte[] payload) throws IOException {
        if (payload.length >= 4) {
            int first = readBigEndianInt(payload, 0);
            if (first == FLUID_WAL_GEN_MAGIC) {
                if (payload.length != 20) {
                    throw new IOException("Invalid fluid WAL generation marker length: " + payload.length);
                }
                return List.of();
            }
            if (first == FLUID_WAL_TX_MAGIC) {
                if (payload.length < 8) throw new IOException("Truncated fluid WAL transaction header");
                try (var in = new DataInputStream(new ByteArrayInputStream(payload))) {
                    in.readInt(); // magic
                    int opCount = in.readInt();
                    if (opCount <= 0 || opCount > MAX_FLUID_WAL_TX_OPS || (long) opCount * 16L > in.available()) {
                        throw new IOException("Invalid fluid WAL transaction operation count: " + opCount);
                    }
                    List<WalOp> ops = new ArrayList<>(opCount);
                    for (int i = 0; i < opCount; i++) {
                        int opLen = in.readInt();
                        if (opLen <= 0 || opLen > MAX_WAL_RECORD_BYTES || opLen > in.available()) {
                            throw new IOException("Invalid fluid WAL operation length: " + opLen);
                        }
                        ops.add(parseSingleWalOp(readExact(in, opLen), false));
                    }
                    if (in.read() != -1) throw new IOException("Trailing bytes in fluid WAL transaction");
                    return ops;
                }
            }
        }
        return List.of(parseSingleWalOp(payload, false));
    }

    private static WalOp parseSingleWalOp(byte[] opBytes, boolean itemDb) throws IOException {
        int maxKeyBytes = itemDb ? MAX_ITEM_KEY_BYTES : MAX_FLUID_KEY_BYTES;
        try (var in = new DataInputStream(new ByteArrayInputStream(opBytes))) {
            String scope = in.readUTF();
            validateScope(scope, itemDb);
            int freq = in.readInt();
            int keyLen = in.readInt();
            if (keyLen <= 0 || keyLen > maxKeyBytes || keyLen > in.available() - 8) {
                throw new IOException("Invalid WAL key length: " + keyLen);
            }
            byte[] keyBytes = readExact(in, keyLen);
            long delta = in.readLong();
            if (!itemDb && delta == 0L) {
                throw new IOException("Invalid zero delta in fluid WAL operation");
            }
            if (in.read() != -1) {
                throw new IOException("Trailing bytes in WAL operation");
            }
            return new WalOp(scope, freq, keyBytes, delta);
        } catch (EOFException e) {
            throw new IOException("Truncated WAL operation", e);
        }
    }

    private static CompoundTag decodeItemStackTag(byte[] itemBytes) throws IOException {
        CompoundTag tag = decodeTag(itemBytes, MAX_ITEM_KEY_BYTES, "item");
        String id = requireValidId(tag, "item");
        if (tag.contains("count")) {
            Tag count = tag.get("count");
            if (!(count instanceof NumericTag num) || num.longValue() <= 0
                    || count.getId() == Tag.TAG_FLOAT || count.getId() == Tag.TAG_DOUBLE) {
                throw new IOException("Malformed item stack count for " + id);
            }
        }
        if (tag.contains("components") && !(tag.get("components") instanceof CompoundTag)) {
            throw new IOException("Malformed item stack components for " + id);
        }
        return tag;
    }

    private static void verifyFluidStackBytes(byte[] fluidBytes, MaterialNbt.ItemRules items, Map<String, String> blocks,
                                              boolean remove, Set<String> retiring)
            throws IOException {
        CompoundTag tag = decodeTag(fluidBytes, MAX_FLUID_KEY_BYTES, "fluid");
        String id = requireValidId(tag, "fluid");
        if (tag.contains("amount")) {
            Tag amount = tag.get("amount");
            if (!(amount instanceof NumericTag num) || num.longValue() <= 0
                    || amount.getId() == Tag.TAG_FLOAT || amount.getId() == Tag.TAG_DOUBLE) {
                throw new IOException("Malformed fluid stack amount for " + id);
            }
        }
        if ((remove && id.startsWith(OWN_PREFIX)) || ProviderRetirement.belongs(id, retiring)) {
            throw new IOException("Unavailable fluid supplier for " + id);
        }
        if (tag.contains("components")) {
            Tag raw = tag.get("components");
            if (!(raw instanceof CompoundTag components)) {
                throw new IOException("Malformed fluid stack components for " + id);
            }
            if (!components.isEmpty()) {
                CompoundTag probe = new CompoundTag();
                probe.putString("id", "minecraft:air");
                probe.putInt("count", 1);
                probe.put("components", components.copy());
                boolean materialChanged;
                try {
                    materialChanged = rewriteItemStackTag(probe, items, blocks, remove, retiring);
                } catch (IOException e) {
                    throw new IOException("Unsupported material-bearing fluid components on " + id + ": "
                        + e.getMessage(), e);
                }
                if (materialChanged) {
                    throw new IOException("Unsupported material-bearing fluid components on " + id);
                }
            }
        }
    }

    private static CompoundTag decodeTag(byte[] bytes, int limit, String kind) throws IOException {
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            CompoundTag tag = NbtIo.read(in, NbtAccounter.create(limit));
            if (in.read() != -1) {
                throw new IOException("Trailing bytes in serialized " + kind + " NBT key");
            }
            return tag;
        } catch (IOException | RuntimeException e) {
            if (e instanceof IOException io) throw io;
            throw new IOException("Malformed serialized " + kind + " NBT key: " + e.getMessage(), e);
        }
    }

    private static byte[] encodeTag(CompoundTag tag) throws IOException {
        var bytes = new ByteArrayOutputStream(256);
        try (var out = new DataOutputStream(bytes)) {
            NbtIo.write(tag, out);
        }
        byte[] encoded = bytes.toByteArray();
        if (encoded.length == 0 || encoded.length > MAX_ITEM_KEY_BYTES) {
            throw new IOException("Serialized item key exceeds allowed size: " + encoded.length);
        }
        return encoded;
    }

    private static String requireValidId(CompoundTag tag, String kind) throws IOException {
        Tag raw = tag.get("id");
        if (!(raw instanceof StringTag str)) {
            throw new IOException("Missing or non-string id in serialized " + kind + " NBT");
        }
        String id = str.value();
        if (id.indexOf(':') < 1 || Identifier.tryParse(id) == null) {
            throw new IOException("Invalid " + kind + " identifier: " + id);
        }
        return id;
    }

    private static boolean rewriteItemStackTag(CompoundTag stackTag, MaterialNbt.ItemRules items, Map<String, String> blocks,
                                               boolean remove, Set<String> retiring)
            throws IOException {
        CompoundTag wrapper = new CompoundTag();
        ListTag inventory = new ListTag();
        inventory.add(stackTag);
        wrapper.put("Inventory", inventory);
        try {
            return MaterialNbt.rewrite(wrapper, items, blocks, remove, retiring);
        } catch (IllegalStateException e) {
            String id = stackTag.getStringOr("id", "<unknown>");
            throw new IOException("Unsupported or unmapped item record (" + id + "): " + e.getMessage(), e);
        }
    }

    private static boolean needsMaterialCleanup(CompoundTag stackTag, MaterialNbt.ItemRules items, Map<String, String> blocks,
                                                boolean remove, Set<String> retiring) {
        CompoundTag wrapper = new CompoundTag();
        ListTag inventory = new ListTag();
        inventory.add(stackTag.copy());
        wrapper.put("Inventory", inventory);
        try {
            return MaterialNbt.rewrite(wrapper, items, blocks, remove, retiring);
        } catch (IllegalStateException e) {
            return true;
        }
    }

    private static CompoundTag semanticItemIdentity(CompoundTag stackTag) {
        CompoundTag identity = stackTag.copy();
        identity.remove("count");
        if (identity.getCompound("components").map(CompoundTag::isEmpty).orElse(false)) {
            identity.remove("components");
        }
        return identity;
    }

    private static byte[] encodeItemSnapshot(String modVersion, long timestamp, TreeMap<RawKey, Long> entries)
            throws IOException {
        if (entries.size() > MAX_SNAPSHOT_ENTRIES) {
            throw new IOException("Refusing oversized item snapshot with " + entries.size() + " entries");
        }
        var bytes = new ByteArrayOutputStream(Math.max(256, entries.size() * 64));
        try (var out = new DataOutputStream(bytes)) {
            out.writeUTF(ITEM_SNAPSHOT_MAGIC);
            out.writeUTF(modVersion);
            out.writeInt(SNAPSHOT_FORMAT);
            out.writeLong(timestamp);
            out.writeInt(0); // 0 WAL checkpoint markers
            out.writeInt(entries.size());
            for (var entry : entries.entrySet()) {
                RawKey key = entry.getKey();
                out.writeUTF(key.scope());
                out.writeInt(key.freq());
                out.writeInt(key.payload().length);
                out.write(key.payload());
                out.writeLong(entry.getValue());
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] encodeItemWal(TreeMap<RawKey, Long> entries) throws IOException {
        if (entries.isEmpty()) return new byte[0];
        var walBytes = new ByteArrayOutputStream(Math.max(256, entries.size() * 64));
        try (var walOut = new DataOutputStream(walBytes)) {
            List<byte[]> batch = new ArrayList<>();
            long batchPayloadBytes = 8L;
            for (var entry : entries.entrySet()) {
                byte[] opBytes = encodeSingleItemWalOp(entry.getKey(), entry.getValue());
                long nextSize = batchPayloadBytes + 4L + opBytes.length;
                if (!batch.isEmpty() && (batch.size() >= MAX_ITEM_WAL_TX_OPS || nextSize > MAX_WAL_RECORD_BYTES)) {
                    writeFramedItemWalTx(walOut, batch);
                    batch.clear();
                    batchPayloadBytes = 8L;
                }
                batch.add(opBytes);
                batchPayloadBytes += 4L + opBytes.length;
            }
            if (!batch.isEmpty()) writeFramedItemWalTx(walOut, batch);
        }
        return walBytes.toByteArray();
    }

    private static byte[] encodeSingleItemWalOp(RawKey key, long delta) throws IOException {
        var bytes = new ByteArrayOutputStream(key.payload().length + 32);
        try (var out = new DataOutputStream(bytes)) {
            out.writeUTF(key.scope());
            out.writeInt(key.freq());
            out.writeInt(key.payload().length);
            out.write(key.payload());
            out.writeLong(delta);
        }
        byte[] op = bytes.toByteArray();
        if (op.length > MAX_WAL_RECORD_BYTES) {
            throw new IOException("Serialized item WAL operation exceeds size limit: " + op.length);
        }
        return op;
    }

    private static void writeFramedItemWalTx(DataOutputStream walOut, List<byte[]> ops) throws IOException {
        var txBytes = new ByteArrayOutputStream();
        try (var txOut = new DataOutputStream(txBytes)) {
            txOut.writeInt(ITEM_WAL_TX_MAGIC);
            txOut.writeInt(ops.size());
            for (byte[] op : ops) {
                txOut.writeInt(op.length);
                txOut.write(op);
            }
        }
        byte[] payload = txBytes.toByteArray();
        if (payload.length <= 0 || payload.length > MAX_WAL_RECORD_BYTES) {
            throw new IOException("Serialized item WAL transaction exceeds size limit: " + payload.length);
        }
        walOut.writeInt(payload.length);
        walOut.write(payload);
        walOut.writeLong(crc32(payload));
    }

    private static void writeAndVerifyItemSnapshot(Path target, byte[] data, MaterialNbt.ItemRules items, Map<String, String> blocks,
                                                   boolean remove, Set<String> retiring,
                                                   Map<BucketKey, BigInteger> expectedBuckets, BigInteger expectedTotal)
            throws IOException {
        Path temp = Files.createTempFile(target.getParent(), "." + target.getFileName() + ".", ".tmp");
        try {
            writeAndForce(temp, data);
            SnapshotData readback = readSnapshot(temp, ITEM_SNAPSHOT_MAGIC, true);
            if (!readback.checkpoints().isEmpty()) {
                throw new IOException("Rewritten item snapshot unexpectedly contains WAL markers");
            }
            verifyCleanItemEntries(readback.entries(), items, blocks, remove, retiring);
            verifyTotalsMatch(expectedBuckets, expectedTotal, readback.entries());
            atomicMove(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void writeAndVerifyItemWalOnly(Path target, byte[] data, MaterialNbt.ItemRules items, Map<String, String> blocks,
                                                  boolean remove, Set<String> retiring,
                                                  Map<BucketKey, BigInteger> expectedBuckets, BigInteger expectedTotal)
            throws IOException {
        Path temp = Files.createTempFile(target.getParent(), "." + target.getFileName() + ".", ".tmp");
        try {
            writeAndForce(temp, data);
            TreeMap<RawKey, Long> readback = new TreeMap<>();
            if (replayItemWal(temp, null, readback, items, blocks, remove, retiring)) {
                throw new IOException("Rewritten item WAL readback still contains unrewritten references");
            }
            verifyCleanItemEntries(readback, items, blocks, remove, retiring);
            verifyTotalsMatch(expectedBuckets, expectedTotal, readback);
            atomicMove(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void verifyCleanItemEntries(Map<RawKey, Long> entries, MaterialNbt.ItemRules items, Map<String, String> blocks,
                                               boolean remove, Set<String> retiring)
            throws IOException {
        for (RawKey key : entries.keySet()) {
            CompoundTag tag = decodeItemStackTag(key.payload());
            if (rewriteItemStackTag(tag.copy(), items, blocks, remove, retiring)) {
                throw new IOException("Verification failed: item record still requires rewriting ("
                    + tag.getStringOr("id", "<unknown>") + ")");
            }
        }
    }

    private static void applyDelta(Map<RawKey, Long> state, RawKey key, long delta, String kind) throws IOException {
        if (delta == 0L) return;
        long current = state.getOrDefault(key, 0L);
        long next;
        if (delta > 0L) {
            next = addExactCount(current, delta);
        } else {
            if (delta == Long.MIN_VALUE || current < -delta) {
                throw new IOException("Negative " + kind + " count during WAL replay (" + current + " + " + delta + ")");
            }
            next = current + delta;
        }
        if (next == 0L) state.remove(key);
        else state.put(key, next);
    }

    private static long resolveCheckpointOffset(Path walPath, boolean walExists, long walSize, WalCheckpoint checkpoint,
                                                String kind) throws IOException {
        if (checkpoint == null) return 0L;
        if (checkpoint.length() == 0L) {
            if (checkpoint.checksum() != 0L) {
                throw new IOException("Invalid non-zero checksum for zero-length " + kind + " WAL checkpoint");
            }
            return 0L;
        }
        if (!walExists || walSize < checkpoint.length()) {
            throw new IOException("Interrupted " + kind + " WAL checkpoint: WAL is shorter than snapshot marker ("
                + walSize + " < " + checkpoint.length() + ")");
        }
        long actualCrc = crc32Prefix(walPath, checkpoint.length());
        if (actualCrc != checkpoint.checksum()) {
            throw new IOException("Corrupt " + kind + " WAL checkpoint checksum mismatch");
        }
        return checkpoint.length();
    }

    private static void validateCheckpointsOnlyCurrent(Map<String, WalCheckpoint> checkpoints, String currentWalName)
            throws IOException {
        for (WalCheckpoint cp : checkpoints.values()) {
            if (!cp.fileName().equals(currentWalName) && (cp.length() > 0L || cp.checksum() != 0L)) {
                throw new IOException("Snapshot references uncompacted rotated WAL checkpoint: " + cp.fileName());
            }
        }
    }

    private static void rejectRotatedWals(Path dir, Pattern rotatedPattern, String kind) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return;
        try (var stream = Files.list(dir)) {
            for (Path child : stream.toList()) {
                String name = child.getFileName().toString();
                if (rotatedPattern.matcher(name).matches()) {
                    throw new IOException("Rotated " + kind + " WAL present (" + name
                        + "); checkpoint storage before migrating");
                }
            }
        }
    }

    private static void requireRegularIfPresent(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected regular file at " + path);
        }
    }

    private static void validateScope(String scope, boolean itemDb) throws IOException {
        if (scope == null || scope.isEmpty()) {
            throw new IOException("Invalid empty storage scope");
        }
        if (!itemDb && scope.getBytes(StandardCharsets.UTF_8).length > MAX_FLUID_SCOPE_UTF8) {
            throw new IOException("Oversized fluid storage scope");
        }
    }

    private static boolean isSafeWalMarker(String fileName, long length, boolean itemDb) {
        if (fileName == null || length < 0L) return false;
        if (itemDb) return fileName.equals("enderdrives.wal") || ROTATED_ITEM_WAL.matcher(fileName).matches();
        return fileName.equals("enderdrives_fluids.wal") || ROTATED_FLUID_WAL.matcher(fileName).matches();
    }

    private static Map<BucketKey, BigInteger> bucketTotals(Map<RawKey, Long> entries) {
        Map<BucketKey, BigInteger> totals = new TreeMap<>();
        for (var entry : entries.entrySet()) {
            BucketKey bucket = new BucketKey(entry.getKey().scope(), entry.getKey().freq());
            totals.merge(bucket, BigInteger.valueOf(entry.getValue()), BigInteger::add);
        }
        return totals;
    }

    private static BigInteger sumTotals(Map<BucketKey, BigInteger> buckets) {
        BigInteger total = BigInteger.ZERO;
        for (BigInteger value : buckets.values()) total = total.add(value);
        return total;
    }

    private static void verifyTotalsMatch(Map<BucketKey, BigInteger> expectedBuckets, BigInteger expectedTotal,
                                          Map<RawKey, Long> actualEntries) throws IOException {
        Map<BucketKey, BigInteger> actualBuckets = bucketTotals(actualEntries);
        BigInteger actualTotal = sumTotals(actualBuckets);
        if (!actualTotal.equals(expectedTotal) || !actualBuckets.equals(expectedBuckets)) {
            throw new IOException("Storage total verification failed (expected " + expectedTotal
                + ", got " + actualTotal + ")");
        }
    }

    private static long addExactCount(long a, long b) throws IOException {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException e) {
            throw new IOException("Stored count exceeds signed 64-bit limit", e);
        }
    }

    private static byte[] readExact(InputStream in, int length) throws IOException {
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) throw new EOFException("Unexpected end of stream (expected " + length + " bytes)");
        return bytes;
    }

    private static int readBigEndianInt(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24)
            | ((data[offset + 1] & 0xFF) << 16)
            | ((data[offset + 2] & 0xFF) << 8)
            | (data[offset + 3] & 0xFF);
    }

    private static long crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    private static long crc32Prefix(Path path, long length) throws IOException {
        CRC32 crc = new CRC32();
        byte[] buffer = new byte[65536];
        long remaining = length;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(path))) {
            while (remaining > 0L) {
                int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) throw new EOFException("WAL ended while computing checkpoint checksum");
                crc.update(buffer, 0, read);
                remaining -= read;
            }
        }
        return crc.getValue();
    }

    private static void atomicWrite(Path target, byte[] data) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), "." + target.getFileName() + ".", ".tmp");
        try {
            writeAndForce(temp, data);
            atomicMove(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void writeAndForce(Path file, byte[] data) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(data);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            while (buf.hasRemaining()) channel.write(buf);
            channel.force(true);
        }
    }

    private static void atomicMove(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String normalizeRelative(Path relative) {
        if (relative == null || relative.isAbsolute()) return null;
        Path normalized = relative.normalize();
        int count = normalized.getNameCount();
        if (count == 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            String part = normalized.getName(i).toString();
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return null;
            if (i > 0) sb.append('/');
            sb.append(part);
        }
        return sb.toString();
    }

    private record WalCheckpoint(String fileName, long length, long checksum) {}

    private record WalOp(String scope, int freq, byte[] keyBytes, long delta) {}

    private record SnapshotData(String modVersion, long timestamp, Map<String, WalCheckpoint> checkpoints,
                                TreeMap<RawKey, Long> entries) {}

    private record ItemPairState(boolean hasSnapshot, String modVersion, long timestamp, TreeMap<RawKey, Long> entries,
                                 boolean historicalReferenceFound) {}

    private record SemanticItemKey(String scope, int freq, CompoundTag identity) {}

    private record RewrittenItem(String scope, int freq, byte[] itemBytes, long count, boolean untouched) {}

    private record BucketKey(String scope, int freq) implements Comparable<BucketKey> {
        @Override
        public int compareTo(BucketKey other) {
            int cmp = scope.compareTo(other.scope);
            return cmp != 0 ? cmp : Integer.compare(freq, other.freq);
        }
    }

    private record RawKey(String scope, int freq, byte[] payload) implements Comparable<RawKey> {
        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof RawKey other)) return false;
            return freq == other.freq && scope.equals(other.scope) && Arrays.equals(payload, other.payload);
        }

        @Override
        public int hashCode() {
            int h = scope.hashCode();
            h = 31 * h + Integer.hashCode(freq);
            h = 31 * h + Arrays.hashCode(payload);
            return h;
        }

        @Override
        public int compareTo(RawKey other) {
            int cmp = scope.compareTo(other.scope);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(freq, other.freq);
            if (cmp != 0) return cmp;
            return Arrays.compare(payload, other.payload);
        }
    }
}
