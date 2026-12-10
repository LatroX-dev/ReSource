package dev.latrox.resourceunified.migration;

import com.google.gson.Gson;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/** Converts a verified snapshot and installs only files whose bytes actually changed. */
final class WorldTransaction {
    private static final Gson JSON = new Gson();
    private static final String PENDING = "pending.json";
    private static final String COMMITTED = "committed.json";
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final int IO_BUFFER_BYTES = 256 * 1024;
    private record Entry(String path, String before, String after) {}
    private record Plan(String run, List<Entry> files, String receipt) {}
    private record FileItem(Path path, Path rel, String relStr, long size) {}

    static Path history(Path world) throws IOException {
        var path = world.getParent().resolve(".resourceunified-migrations").resolve(world.getFileName());
        if (Files.isSymbolicLink(path.getParent()) || Files.isSymbolicLink(path))
            throw new IOException("Migration history is a symbolic link");
        return path;
    }

    static String execute(Path world, WorldMappings mapping, boolean remove) throws IOException {
        return execute(world, mapping, remove, ProviderRetirement.NONE);
    }

    static String execute(Path world, WorldMappings mapping, boolean remove, ProviderRetirement retirement) throws IOException {
        var progress = MigrationProgress.logging(world.getFileName().toString(), null);
        return execute(world, mapping, remove, 0, progress, staged -> {
            Path importReceipt = staged.resolve(DirectWorldImport.MARKER);
            boolean imported = Files.exists(importReceipt, LinkOption.NOFOLLOW_LINKS);
            if (imported) DirectWorldImport.verifyWorldReceipt(staged, importReceipt);
            String summary = new WorldFiles(staged, mapping, remove, retirement.providers(), progress).convert()
                + retirement.apply(staged, remove);
            if (imported && !remove) DirectWorldImport.updateWorldReceipt(staged);
            return summary;
        });
    }

    @FunctionalInterface
    interface Prepare { String convert(Path staged) throws IOException; }

    static String execute(Path world, WorldMappings mapping, boolean remove, long additionalBytes, Prepare converter) throws IOException {
        return execute(world, mapping, remove, additionalBytes, MigrationProgress.NOOP, converter);
    }

    /** All writes by the converter are restricted to the verified temporary copy. */
    static String execute(Path world, WorldMappings mapping, boolean remove, long additionalBytes,
                          MigrationProgress progressListener, Prepare converter) throws IOException {
        var progress = MigrationProgress.safe(progressListener);
        if (Files.isSymbolicLink(world)) {
            throw new IOException("World directory is a symbolic link: " + world);
        }
        var base = history(world);
        createDirectories(base);
        if (recoverCommitted(world) || recover(world)) {
            throw new IOException("Recovered an earlier transaction. Review last-result.txt before trying again.");
        }
        progress.update(MigrationProgress.Snapshot.of(MigrationProgress.Stage.PREPARING));
        long bytes = sizeOf(world);
        long headroom = Math.max(bytes / 10L, 16L * 1024L * 1024L);
        long required = Math.addExact(Math.addExact(Math.multiplyExact(2L, bytes), additionalBytes), headroom);
        var baseStore = Files.getFileStore(base);
        if (baseStore.getUsableSpace() < required)
            throw new IOException("Not enough disk space for the backup and prepared world (" + bytes + " bytes each)");
        var worldStore = Files.getFileStore(world);
        if (!worldStore.equals(baseStore) && worldStore.getUsableSpace() < Math.addExact(bytes, headroom))
            throw new IOException("Not enough disk space on the world filesystem (" + bytes + " bytes required)");
        String run = UUID.randomUUID().toString();
        Path work = base.resolve(run);
        Path backup = work.resolve("backup");
        Path staged = work.resolve("prepared");
        boolean keepBackup = false;
        boolean committed = false;
        try {
            Files.createDirectory(work);
            writeText(base.resolve("last-result.txt"), "WORKING " + run + "\n");
            var original = snapshot(world, backup, progress, MigrationProgress.Stage.BACKING_UP);
            if (!original.equals(manifest(backup, progress, MigrationProgress.Stage.VERIFYING_BACKUP)))
                throw new IOException("Backup verification failed");
            keepBackup = true;
            mapping.write(work);
            var stagedFromBackup = snapshot(backup, staged, progress, MigrationProgress.Stage.STAGING);
            if (!original.equals(stagedFromBackup)) throw new IOException("Prepared world verification failed");
            String summary = converter.convert(staged);
            var converted = manifest(staged, progress, MigrationProgress.Stage.FINALIZING);
            var changes = new ArrayList<Entry>();
            var paths = new TreeSet<>(original.keySet());
            paths.addAll(converted.keySet());
            for (String p : paths) {
                if (!java.util.Objects.equals(original.get(p), converted.get(p)))
                    changes.add(new Entry(p, original.get(p), converted.get(p)));
            }
            if (!manifest(world).equals(original)) throw new IOException("Source world changed during preparation");
            String result = "READY " + (remove ? "remove" : "install") + "\n" + summary
                + "\nBackup: " + backup + "\n";
            Plan plan = new Plan(run, changes, result);
            // The rollback bytes and all directory links must precede the write-ahead journal.
            syncTree(backup);
            syncDirectory(work);
            syncDirectory(base);
            syncDirectory(base.getParent());
            syncDirectory(world.getParent());
            writeText(base.resolve(PENDING), JSON.toJson(plan));

            long totalChanges = changes.size();
            progress.update(new MigrationProgress.Snapshot(
                MigrationProgress.Stage.INSTALLING, 0L, totalChanges, 0L, 0L, 0L, 0L));
            Set<Path> dirsToSync = new LinkedHashSet<>();
            long installedCount = 0L;
            for (var entry : changes) {
                install(staged, world, entry.path(), entry.after(), dirsToSync);
                installedCount++;
                progress.update(new MigrationProgress.Snapshot(
                    MigrationProgress.Stage.INSTALLING, installedCount, totalChanges, 0L, 0L, 0L, 0L));
            }
            for (Path dir : dirsToSync) {
                if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                    syncDirectory(dir);
                }
            }
            if (!converted.equals(manifest(world))) throw new IOException("Final world verification failed");

            // One same-directory rename is the decision point. Recovery on either side has a single outcome.
            moveAtomic(base.resolve(PENDING), base.resolve(COMMITTED));
            committed = true;
            syncDirectory(base);
            publishReceipt(base, result);
            return result;
        } catch (Exception failure) {
            if (committed || Files.exists(base.resolve(COMMITTED), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("World already committed. Keep ReSource installed and restart to recover the result receipt.", failure);
            }
            if (Files.exists(base.resolve(PENDING), LinkOption.NOFOLLOW_LINKS)) {
                try { recover(world); }
                catch (Exception rollback) {
                    failure.addSuppressed(rollback);
                    throw new IOException("Unfinished world transaction. Keep ReSource installed for recovery.", failure);
                }
            }
            String problem = failure.getMessage();
            try {
                writeText(base.resolve("last-result.txt"), "REFUSED " + (remove ? "remove" : "install")
                    + "\n" + problem + "\nBackup: " + backup + "\n");
            } catch (IOException suppressed) {
                failure.addSuppressed(suppressed);
            }
            throw new IOException(problem, failure);
        } finally {
            // Cleanup is optional once the commit decision is durable. A cleanup error cannot turn success into refusal.
            if (!Files.exists(base.resolve(PENDING), LinkOption.NOFOLLOW_LINKS)) {
                try {
                    deleteTree(staged);
                    if (!keepBackup) {
                        deleteTree(backup);
                        deleteTree(work);
                    }
                } catch (IOException cleanup) {
                    LogUtils.getLogger().warn("Could not clean migration workspace {}", work, cleanup);
                }
            }
        }
    }

    private static void publishReceipt(Path base, String receipt) throws IOException {
        writeText(base.resolve("last-result.txt"), receipt);
        deleteDurably(base.resolve(COMMITTED));
    }

    /** Finish a committed transaction whose process stopped before the receipt was published. Never roll it back. */
    static boolean recoverCommitted(Path world) throws IOException {
        Path base = history(world);
        Path marker = base.resolve(COMMITTED);
        if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) return false;
        if (Files.exists(base.resolve(PENDING), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Conflicting migration journals");
        Plan plan = readPlan(marker);
        if (plan.receipt() == null || !(plan.receipt().startsWith("READY install\n") ||
                plan.receipt().startsWith("READY remove\n"))) throw new IOException("Invalid committed migration receipt");
        for (var entry : plan.files()) {
            Path dst = safe(world, entry.path());
            String actual = Files.exists(dst, LinkOption.NOFOLLOW_LINKS) ? hash(dst) : null;
            if (!java.util.Objects.equals(actual, entry.after())) {
                throw new IOException("Committed world differs from journal: " + entry.path());
            }
        }
        // A prior failure may have happened immediately after the decision rename, before its directory barrier.
        syncDirectory(base);
        publishReceipt(base, plan.receipt());
        try {
            deleteTree(base.resolve(plan.run()).resolve("prepared"));
        } catch (IOException cleanup) {
            LogUtils.getLogger().warn("Could not clean prepared migration copy for {}", plan.run(), cleanup);
        }
        return true;
    }

    private static Plan readPlan(Path marker) throws IOException {
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid migration journal " + marker);
        try {
            Plan plan = JSON.fromJson(Files.readString(marker), Plan.class);
            if (plan == null || plan.run() == null || !UUID.fromString(plan.run()).toString().equals(plan.run()) || plan.files() == null)
                throw new IOException("Invalid migration journal " + marker);
            return plan;
        } catch (RuntimeException invalid) {
            throw new IOException("Unreadable migration journal " + marker, invalid);
        }
    }

    static String preview(Path world, WorldMappings mapping, boolean remove) throws IOException {
        return preview(world, mapping, remove, ProviderRetirement.NONE);
    }

    static String preview(Path world, WorldMappings mapping, boolean remove, ProviderRetirement retirement) throws IOException {
        if (Files.isSymbolicLink(world)) {
            throw new IOException("World directory is a symbolic link: " + world);
        }
        var base = history(world);
        Files.createDirectories(base);
        long bytes = sizeOf(world);
        long headroom = Math.max(bytes / 10L, 16L * 1024L * 1024L);
        if (Files.getFileStore(base).getUsableSpace() < Math.addExact(bytes, headroom)) {
            throw new IOException("Not enough disk space for the preview copy (" + bytes + " bytes required)");
        }
        Path temp = Files.createTempDirectory(base, "preview-");
        try {
            Path copy = temp.resolve("world");
            var before = snapshot(world, copy);
            if (!before.equals(manifest(copy)) || !before.equals(manifest(world)))
                throw new IOException("The world changed while copying the preview. Retry after activity settles.");
            mapping.write(base);
            return new WorldFiles(copy, mapping, remove, retirement.providers()).convert() + retirement.apply(copy, remove);
        } finally { deleteTree(temp); }
    }

    /** Called with an exclusive world lock, before levels open or while shutting down. */
    static boolean recover(Path world) throws IOException {
        Path base = history(world);
        Path marker = base.resolve(PENDING);
        if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
            clearStaleWorking(base);
            return false;
        }
        if (Files.exists(base.resolve(COMMITTED), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Conflicting migration journals");
        Plan plan = readPlan(marker);
        Path backup = base.resolve(plan.run()).resolve("backup");
        // Verify all original bytes before applying even the first recovery entry.
        var restore = new ArrayList<Entry>();
        for (var e : plan.files()) {
            Path src = safe(backup, e.path());
            if (e.before() == null ? Files.exists(src) : !e.before().equals(hash(src)))
                throw new IOException("Backup disagrees with journal: " + e.path());
            Path dst = safe(world, e.path());
            String actual = Files.exists(dst) ? hash(dst) : null;
            if (java.util.Objects.equals(actual, e.before())) continue;
            if (!java.util.Objects.equals(actual, e.after()))
                throw new IOException("World changed since interrupted migration: " + e.path());
            restore.add(e);
        }
        Set<Path> dirsToSync = new LinkedHashSet<>();
        for (var e : restore) install(backup, world, e.path(), e.before(), dirsToSync);
        for (Path dir : dirsToSync) {
            if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                syncDirectory(dir);
            }
        }
        writeText(base.resolve("last-result.txt"), "RESTORED interrupted migration\nBackup: " + backup + "\n");
        deleteDurably(marker);
        return true;
    }

    private static void clearStaleWorking(Path base) throws IOException {
        Path result = base.resolve("last-result.txt");
        if (!Files.isRegularFile(result, LinkOption.NOFOLLOW_LINKS) || Files.size(result) > 8192) {
            return;
        }
        String text = Files.readString(result);
        if (text.startsWith("WORKING ")) {
            String run = text.substring("WORKING ".length()).trim();
            try {
                if (UUID.fromString(run).toString().equals(run)) {
                    deleteTree(base.resolve(run));
                }
            } catch (IllegalArgumentException | IOException cleanup) {
                LogUtils.getLogger().warn("Could not clean interrupted migration run {}", run, cleanup);
            }
            writeText(result, "INTERRUPTED before modifying world files (world unchanged)\n");
        }
    }

    static void invalidateRemovalAfterReopen(Path world) throws IOException {
        var result = history(world).resolve("last-result.txt");
        if (Files.isRegularFile(result, LinkOption.NOFOLLOW_LINKS) && Files.size(result) <= 8192
                && Files.readString(result).startsWith("READY remove\n"))
            writeText(result, "REOPENED with ReSource installed. Run the removal command again before uninstalling.\n");
    }

    static Map<String,String> snapshot(Path source, Path target) throws IOException {
        return snapshot(source, target, MigrationProgress.NOOP, null);
    }

    static Map<String,String> snapshot(Path source, Path target, MigrationProgress progress,
                                       MigrationProgress.Stage stage) throws IOException {
        Files.createDirectory(target);
        return walk(source, target, progress, stage);
    }

    static Map<String,String> manifest(Path dir) throws IOException {
        return manifest(dir, MigrationProgress.NOOP, null);
    }

    static Map<String,String> manifest(Path dir, MigrationProgress progress,
                                       MigrationProgress.Stage stage) throws IOException {
        return walk(dir, null, progress, stage);
    }

    static long sizeOf(Path world) throws IOException {
        long bytes = 0;
        try (var tree = Files.walk(world)) {
            for (var p : (Iterable<Path>)tree::iterator)
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) bytes = Math.addExact(bytes, Files.size(p));
        }
        return bytes;
    }

    private static Map<String,String> walk(Path root, Path copy, MigrationProgress progressListener,
                                           MigrationProgress.Stage stage) throws IOException {
        var progress = MigrationProgress.safe(progressListener);
        var files = new ArrayList<FileItem>();
        long totalBytes = 0L;
        try (var tree = Files.walk(root)) {
            for (Path path : (Iterable<Path>)tree::iterator) {
                if (path.equals(root)) continue;
                Path rel = root.relativize(path);
                String relStr = rel.toString().replace(java.io.File.separatorChar, '/');
                if (relStr.equalsIgnoreCase("session.lock")) continue;
                if (relStr.indexOf('\\') >= 0 || relStr.indexOf(':') >= 0) {
                    throw new IOException("Unsupported filename characters in world path: " + rel);
                }
                if (Files.isSymbolicLink(path)) throw new IOException("Symbolic link in world: " + rel);
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    if (copy != null) Files.createDirectory(copy.resolve(rel));
                } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    long size = Files.size(path);
                    files.add(new FileItem(path, rel, relStr, size));
                    totalBytes = Math.addExact(totalBytes, size);
                } else throw new IOException("Unsupported world file " + rel);
            }
        }
        if (files.isEmpty()) return new TreeMap<>();

        long totalFiles = files.size();
        long finalTotalBytes = totalBytes;
        AtomicLong filesDone = new AtomicLong();
        AtomicLong bytesDone = new AtomicLong();
        if (stage != null) {
            progress.update(new MigrationProgress.Snapshot(stage, 0L, totalFiles, 0L, finalTotalBytes, 0L, 0L));
        }

        // Largest-first scheduling keeps all workers evenly loaded on big region files.
        files.sort(Comparator.comparingLong(FileItem::size).reversed().thenComparing(FileItem::relStr));
        int threads = Math.min(WorldFiles.workerCount(), files.size());
        if (threads <= 1) {
            var result = new TreeMap<String, String>();
            byte[] buffer = new byte[IO_BUFFER_BYTES];
            for (FileItem item : files) {
                String digest = copy != null
                    ? copyAndHash(item.path(), copy.resolve(item.rel()), buffer)
                    : hash(item.path(), buffer);
                result.put(item.relStr(), digest);
                long done = filesDone.incrementAndGet();
                long bDone = bytesDone.addAndGet(item.size());
                if (stage != null) {
                    progress.update(new MigrationProgress.Snapshot(stage, done, totalFiles, bDone, finalTotalBytes, 0L, 0L));
                }
            }
            return result;
        }

        var hashes = new ConcurrentHashMap<String, String>(files.size());
        ExecutorService pool = WorldFiles.newWorkerPool("ReSource-IO-Worker", threads);
        try {
            var futures = new ArrayList<Future<Void>>(files.size());
            for (FileItem item : files) {
                futures.add(pool.submit(() -> {
                    byte[] buffer = new byte[IO_BUFFER_BYTES];
                    String digest = copy != null
                        ? copyAndHash(item.path(), copy.resolve(item.rel()), buffer)
                        : hash(item.path(), buffer);
                    hashes.put(item.relStr(), digest);
                    long done = filesDone.incrementAndGet();
                    long bDone = bytesDone.addAndGet(item.size());
                    if (stage != null) {
                        progress.update(new MigrationProgress.Snapshot(stage, done, totalFiles, bDone, finalTotalBytes, 0L, 0L));
                    }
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
                    throw new IOException("World snapshot interrupted", ex);
                }
            }
            if (firstError != null) throw firstError;
        } finally {
            pool.shutdownNow();
        }
        return new TreeMap<>(hashes);
    }

    /** Copies source to target in a single streaming read while computing SHA-256 of the copied bytes. */
    private static String copyAndHash(Path source, Path target, byte[] buffer) throws IOException {
        MessageDigest sha = newSha256();
        try (InputStream in = Files.newInputStream(source);
             OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                sha.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        }
        try {
            Files.setLastModifiedTime(target, Files.getLastModifiedTime(source, LinkOption.NOFOLLOW_LINKS));
        } catch (IOException ignored) {
            // Preserving mtime is best-effort and not required for integrity.
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    static String hash(Path path) throws IOException {
        return hash(path, new byte[IO_BUFFER_BYTES]);
    }

    private static String hash(Path path, byte[] buffer) throws IOException {
        MessageDigest sha = newSha256();
        try (var in = new DigestInputStream(Files.newInputStream(path), sha)) {
            while (in.read(buffer) != -1) { /* digest updated in streaming chunks */ }
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static MessageDigest newSha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private static Path safe(Path root, String rel) throws IOException {
        if (rel == null || rel.isEmpty() || rel.indexOf('\\') >= 0 || rel.indexOf(':') >= 0
                || rel.equalsIgnoreCase("session.lock")) {
            throw new IOException("Invalid journal path " + rel);
        }
        Path path = Path.of(rel);
        if (path.isAbsolute() || path.getNameCount() == 0 || !path.equals(path.normalize())
                || path.startsWith("..")) {
            throw new IOException("Invalid journal path " + rel);
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path full = normalizedRoot.resolve(path).normalize();
        if (!full.startsWith(normalizedRoot)) {
            throw new IOException("Journal path escapes world root: " + rel);
        }
        Path stop = normalizedRoot.getParent();
        for (Path p = full; p != null && !p.equals(stop); p = p.getParent()) {
            if (Files.isSymbolicLink(p)) {
                throw new IOException("Symbolic link " + p);
            }
        }
        return full;
    }

    private static void pruneEmptyParents(Path dir, Path stopRoot, Set<Path> dirsToSync) {
        Path cur = dir;
        while (cur != null && !cur.equals(stopRoot) && cur.startsWith(stopRoot)) {
            try {
                if (!Files.isDirectory(cur, LinkOption.NOFOLLOW_LINKS)) break;
                try (var stream = Files.list(cur)) {
                    if (stream.findAny().isPresent()) break;
                }
                Path parent = cur.getParent();
                Files.deleteIfExists(cur);
                if (parent != null) dirsToSync.add(parent);
                cur = parent;
            } catch (IOException ignored) {
                break;
            }
        }
    }

    private static void install(Path from, Path into, String rel, String digest, Set<Path> dirsToSync) throws IOException {
        Path dest = safe(into, rel);
        if (digest == null) {
            if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) {
                Path scratch = sameFileStore(from.getParent(), dest.getParent()) ? from.getParent() : dest.getParent();
                deleteDurablyDeferredDirSync(dest, scratch, dirsToSync);
            }
            pruneEmptyParents(dest.getParent(), into.toAbsolutePath().normalize(), dirsToSync);
            return;
        }
        createDirectories(dest.getParent());
        // Stage on the same filesystem as dest so moveAtomic is always strictly atomic and fsynced on dest's mount.
        // When both share a mount (normal case), keep the scratch file outside the live world under from.getParent().
        Path scratchDir = sameFileStore(from.getParent(), dest.getParent()) ? from.getParent() : dest.getParent();
        Path tmp = Files.createTempFile(scratchDir, ".resourceunified-", ".tmp");
        try {
            String copiedDigest = copyAndHashOverwrite(safe(from, rel), tmp);
            if (!digest.equals(copiedDigest)) throw new IOException("Changed migration input " + rel);
            forceBackupFile(tmp);
            clearWindowsReadOnly(dest);
            moveAtomic(tmp, dest);
            dirsToSync.add(dest.getParent());
        } finally {
            clearWindowsReadOnly(tmp);
            Files.deleteIfExists(tmp);
        }
    }

    private static String copyAndHashOverwrite(Path source, Path target) throws IOException {
        MessageDigest sha = newSha256();
        byte[] buffer = new byte[IO_BUFFER_BYTES];
        try (InputStream in = Files.newInputStream(source);
             OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                sha.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        }
        try {
            Files.setLastModifiedTime(target, Files.getLastModifiedTime(source, LinkOption.NOFOLLOW_LINKS));
        } catch (IOException ignored) {
            // Best-effort mtime preservation.
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static boolean sameFileStore(Path a, Path b) throws IOException {
        return Files.getFileStore(a).equals(Files.getFileStore(b));
    }

    private static void writeText(Path path, String text) throws IOException {
        Path tmp = Files.createTempFile(path.getParent(), ".resourceunified-", ".tmp");
        try {
            Files.writeString(tmp, text);
            commit(tmp, path);
        } finally {
            clearWindowsReadOnly(tmp);
            Files.deleteIfExists(tmp);
        }
    }

    private static void commit(Path tmp, Path dest) throws IOException {
        forceBackupFile(tmp);
        clearWindowsReadOnly(dest);
        moveAtomic(tmp, dest);
        syncDirectory(dest.getParent());
    }

    private static void clearWindowsReadOnly(Path path) throws IOException {
        if (!WINDOWS || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        var view = Files.getFileAttributeView(path, java.nio.file.attribute.DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view != null && view.readAttributes().isReadOnly()) {
            view.setReadOnly(false);
        }
    }

    private static void moveAtomic(Path from, Path to) throws IOException {
        if (WINDOWS) {
            WindowsMoves.replace(from, to);
        } else {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Publish a complete new world without replacing even an empty directory created by another process. */
    static void publishNewWorld(Path from, Path to) throws IOException {
        if (WINDOWS) {
            WindowsMoves.move(from, to, 0);
            return;
        }
        try {
            var libc = com.sun.jna.NativeLibrary.getInstance(com.sun.jna.Platform.C_LIBRARY_NAME);
            int result;
            if (com.sun.jna.Platform.isMac()) {
                result = libc.getFunction("renamex_np").invokeInt(new Object[]{from.toString(), to.toString(), 4}); // RENAME_EXCL
            } else if (com.sun.jna.Platform.isLinux()) {
                result = libc.getFunction("renameat2").invokeInt(new Object[]{-100, from.toString(), -100, to.toString(), 1}); // RENAME_NOREPLACE
            } else throw new IOException("Atomic creation of an imported world is unavailable on this operating system");
            if (result != 0) throw new IOException("Could not publish new world " + to.getFileName() + " (errno " + com.sun.jna.Native.getLastError() + ")");
        } catch (UnsatisfiedLinkError e) {
            throw new IOException("The filesystem or operating system cannot safely publish a new world", e);
        }
    }

    private static void createDirectories(Path directory) throws IOException {
        if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        Path parent = directory.getParent();
        createDirectories(parent);
        Files.createDirectories(directory);
        syncDirectory(parent);
    }

    static void syncTree(Path tree) throws IOException {
        var files = new ArrayList<Path>();
        var dirs = new ArrayList<Path>();
        try (var paths = Files.walk(tree)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) dirs.add(path);
                else files.add(path);
            }
        }
        int threads = Math.min(WorldFiles.workerCount(), files.size());
        if (threads <= 1) {
            for (Path file : files) forceBackupFile(file);
        } else {
            ExecutorService pool = WorldFiles.newWorkerPool("ReSource-Sync-Worker", threads);
            try {
                var futures = new ArrayList<Future<Void>>(files.size());
                for (Path file : files) {
                    futures.add(pool.submit(() -> {
                        forceBackupFile(file);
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
                        throw new IOException("Backup sync interrupted", ex);
                    }
                }
                if (firstError != null) throw firstError;
            } finally {
                pool.shutdownNow();
            }
        }
        for (Path dir : dirs) syncDirectory(dir);
    }

    private static void forceBackupFile(Path path) throws IOException {
        // Windows FlushFileBuffers needs a writable handle. Only our private, verified backup is touched here.
        var view = WINDOWS ? Files.getFileAttributeView(path, java.nio.file.attribute.DosFileAttributeView.class) : null;
        boolean readOnly = view != null && view.readAttributes().isReadOnly();
        if (readOnly) view.setReadOnly(false);
        try (var channel = FileChannel.open(path, WINDOWS ? StandardOpenOption.WRITE : StandardOpenOption.READ)) {
            channel.force(true);
        } finally {
            if (readOnly) view.setReadOnly(true);
        }
    }

    static void syncDirectory(Path directory) throws IOException {
        // Java cannot open Windows directory channels. Windows renames use the separate write-through API.
        if (WINDOWS) return;
        try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) { channel.force(true); }
    }

    private static void deleteDurably(Path file) throws IOException {
        Set<Path> dirs = new LinkedHashSet<>();
        deleteDurablyDeferredDirSync(file, file.getParent(), dirs);
        for (Path dir : dirs) syncDirectory(dir);
    }

    private static void deleteDurablyDeferredDirSync(Path file, Path scratchDirectory, Set<Path> dirsToSync) throws IOException {
        if (WINDOWS) {
            // Flush the removal of its live name before deleting the now-unreferenced file.
            clearWindowsReadOnly(file);
            Path discarded = scratchDirectory.resolve(".resourceunified-" + UUID.randomUUID() + ".tmp");
            WindowsMoves.replace(file, discarded);
            clearWindowsReadOnly(discarded);
            Files.delete(discarded);
        } else {
            Files.delete(file);
            dirsToSync.add(file.getParent());
        }
    }

    /** JNA is bundled with Minecraft. Loading the Windows native library stays inside the Windows-only branch. */
    private static final class WindowsMoves {
        static void replace(Path from, Path to) throws IOException {
            move(from, to, com.sun.jna.platform.win32.WinBase.MOVEFILE_REPLACE_EXISTING);
        }
        static void move(Path from, Path to, int options) throws IOException {
            var flags = new com.sun.jna.platform.win32.WinDef.DWORD(options | com.sun.jna.platform.win32.WinBase.MOVEFILE_WRITE_THROUGH);
            var kernel = com.sun.jna.platform.win32.Kernel32.INSTANCE;
            if (!kernel.MoveFileEx(nativePath(from), nativePath(to), flags)) {
                throw new IOException("Could not atomically move " + from + " to " + to + " (Windows " + kernel.GetLastError() + ")");
            }
        }

        private static String nativePath(Path path) {
            String name = path.toAbsolutePath().normalize().toString();
            if (name.startsWith("\\\\?\\")) return name;
            return name.startsWith("\\\\") ? "\\\\?\\UNC\\" + name.substring(2) : "\\\\?\\" + name;
        }
    }

    static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        try (var tree = Files.walk(path)) {
            for (var p : tree.sorted(Comparator.reverseOrder()).toList()) {
                clearWindowsReadOnly(p);
                Files.delete(p);
            }
        }
    }
}
