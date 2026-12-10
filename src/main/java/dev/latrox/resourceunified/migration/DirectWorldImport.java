package dev.latrox.resourceunified.migration;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipFile;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;

/** Install verified pack-author data into a stopped world before Minecraft decodes its contents. */
public final class DirectWorldImport {
    static final String MARKER = "resourceunified-direct-import.json";
    private static final String ARCHIVE = "resourceunified-retained.zip";

    private DirectWorldImport() {}

    private static Path directory() { return FMLPaths.CONFIGDIR.get().resolve("resourceunified/direct-import"); }

    public static boolean enabled() { return DirectImportProfile.regular(directory().resolve("profile.json")); }

    public static boolean automaticEnabled() {
        if (!enabled()) return false;
        try { return DirectImportProfile.read(directory()).automatic(); }
        catch (IOException invalid) { return false; } // The real open path reports the error before the save can load.
    }

    /** Called with Minecraft's exclusive session lock, only for actual play/server startup. */
    public static void onWorldOpen(Path world) throws IOException {
        onWorldOpen(world, MigrationProgress.NOOP);
    }

    public static void onWorldOpen(Path world, MigrationProgress progress) throws IOException {
        onWorldOpen(directory(), world, DirectWorldImport::checkTargets, progress);
    }

    static void onWorldOpen(Path directory, Path world, TargetCheck check) throws IOException {
        onWorldOpen(directory, world, check, MigrationProgress.NOOP);
    }

    static void onWorldOpen(Path directory, Path world, TargetCheck check, MigrationProgress uiProgress) throws IOException {
        if (Files.notExists(directory.resolve("profile.json"), LinkOption.NOFOLLOW_LINKS)) return;
        var profile = DirectImportProfile.read(directory);
        if (!profile.automatic()) return;
        Path root = world.toAbsolutePath().normalize();
        Path marker = DirectImportProfile.resolve(root, MARKER);
        if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
            var receipt = verifyWorldReceipt(root, marker);
            if (profile.matchesProfileId(receipt.get("profile").getAsString())) {
                var previous = profile.previousProfiles().get(receipt.get("profile_sha256").getAsString());
                if (previous != null) upgradeMaterials(directory, root, profile, previous, check, uiProgress);
            }
            return;
        }
        // A user could previously have migrated this world through the normal live command instead.
        // Its own records are authoritative. Never replay the old snapshot on such a save.
        Path retained = DirectImportProfile.resolve(root, "resourceunified-retained.json");
        if (Files.exists(retained, LinkOption.NOFOLLOW_LINKS)) {
            if (!DirectImportProfile.regular(retained) || Files.size(retained) > 4096)
                throw new IOException("Invalid retained material pack record");
            try (var reader = Files.newBufferedReader(retained)) {
                if (JsonParser.parseReader(reader).getAsJsonObject().has("automatic_import"))
                    throw new IOException("Missing automatic world migration receipt");
            } catch (RuntimeException e) { throw new IOException("Invalid retained material pack record", e); }
            ProviderRetirement.recorded(root);
            if (WorldMappings.read(root).items().isEmpty()) throw new IOException("Missing retained world material ledger");
            if (!profile.previousProfiles().isEmpty() && profile.automaticLevel(root) != null) {
                String ledger = WorldTransaction.hash(root.resolve(WorldMappings.FILE_NAME));
                for (var previous : profile.previousProfiles().values()) {
                    if (ledger.equals(previous.mappingHash()) && ProviderRetirement.matchesSnapshot(root, profile.providers(), previous.retainedHash())) {
                        upgradeMaterials(directory, root, profile, previous, check, uiProgress);
                        break;
                    }
                }
            }
            return;
        }
        if (Files.exists(DirectImportProfile.resolve(root, "datapacks/" + ARCHIVE), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Missing retained material pack record");
        var level = profile.automaticLevel(root);
        if (level == null) return;
        if (Files.exists(root.resolve(WorldMappings.FILE_NAME), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(root.resolve(WorldFiles.ORIGINS), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("The legacy world already contains material migration data; restore its matching records");
        var snapshot = readSnapshot(directory, profile, check);
        String worldName = root.getFileName() != null ? root.getFileName().toString() : root.toString();
        var progress = MigrationProgress.logging(worldName, uiProgress);
        com.mojang.logging.LogUtils.getLogger().info("Backing up and updating world {}", worldName);
        String result = WorldTransaction.execute(root, snapshot.mapping(), false, Files.size(snapshot.archive()), progress, staged -> {
            if (!level.equals(profile.automaticLevel(staged))) throw new IOException("Legacy world settings changed before backup");
            if (level.file().equals("level.dat_old")) {
                // Both original files (including a damaged primary, if present) remain byte-exact in the backup.
                Files.copy(staged.resolve(level.file()), staged.resolve("level.dat"), StandardCopyOption.REPLACE_EXISTING);
            }
            String summary = new WorldFiles(staged, snapshot.mapping(), false, profile.providers(), progress).convert();
            if (!level.usesPackDefaults())
                ProviderRetirement.installSnapshot(staged, profile.providers(), snapshot.archive(), profile.retainedHash(), true);
            writeAutomaticReceipt(staged, profile, level.usesPackDefaults());
            var ui = staged.resolve("data/resourceunified_migration_ui.json");
            Files.createDirectories(ui.getParent());
            Files.writeString(ui, "{\"schema\":1,\"handled\":true}");
            verifyWorldReceipt(staged, staged.resolve(MARKER));
            return summary;
        });
        com.mojang.logging.LogUtils.getLogger().info("World update complete: {}", result.strip());
    }

    private static void upgradeMaterials(Path directory, Path root, DirectImportProfile profile,
            DirectImportProfile.PreviousProfile previous, TargetCheck check, MigrationProgress uiProgress) throws IOException {
        verifyArtifact(root.resolve(WorldMappings.FILE_NAME), previous.mappingHash());
        var snapshot = readSnapshot(directory, profile, check);
        String worldName = root.getFileName() != null ? root.getFileName().toString() : root.toString();
        var progress = MigrationProgress.logging(worldName, uiProgress);
        String result = WorldTransaction.execute(root, snapshot.mapping(), false, Files.size(snapshot.archive()), progress, staged -> {
            verifyArtifact(staged.resolve(WorldMappings.FILE_NAME), previous.mappingHash());
            Path marker = staged.resolve(MARKER);
            JsonObject priorReceipt = Files.exists(marker) ? verifyWorldReceipt(staged, marker) : null;
            boolean usesDefaults = priorReceipt != null && usesPackDefaults(priorReceipt);
            if (!usesDefaults && !ProviderRetirement.matchesSnapshot(staged, profile.providers(), previous.retainedHash()))
                throw new IOException("The previous material rules do not match the pack update");
            String summary = new WorldFiles(staged, snapshot.mapping(), false, profile.providers(), progress).convert();
            if (!usesDefaults)
                ProviderRetirement.replaceSnapshot(staged, profile.providers(), snapshot.archive(), profile.retainedHash(), previous.retainedHash());
            if (priorReceipt != null && priorReceipt.get("schema").getAsInt() == 1) {
                // Preserve the original folder selection and the first backup recorded by a manual import.
                priorReceipt.addProperty("profile", profile.id());
                priorReceipt.addProperty("profile_sha256", profile.hash());
                Files.writeString(marker, priorReceipt.toString());
                updateWorldReceipt(staged);
            } else {
                writeAutomaticReceipt(staged, profile, usesDefaults);
            }
            return summary;
        });
        com.mojang.logging.LogUtils.getLogger().info("Material ownership update complete: {}", result.strip());
    }

    private static boolean usesPackDefaults(JsonObject receipt) {
        return receipt.has("uses_pack_defaults") && receipt.get("uses_pack_defaults").getAsBoolean();
    }

    private static void writeAutomaticReceipt(Path world, DirectImportProfile profile, boolean usesDefaults) throws IOException {
        var receipt = new JsonObject();
        receipt.addProperty("schema", 2);
        receipt.addProperty("profile", profile.id());
        receipt.addProperty("profile_sha256", profile.hash());
        receipt.addProperty("ledger_sha256", WorldTransaction.hash(world.resolve(WorldMappings.FILE_NAME)));
        if (usesDefaults) receipt.addProperty("uses_pack_defaults", true);
        else receipt.addProperty("retained_record_sha256", WorldTransaction.hash(world.resolve("resourceunified-retained.json")));
        Files.writeString(world.resolve(MARKER), receipt.toString());
        verifyWorldReceipt(world, world.resolve(MARKER));
    }

    static JsonObject verifyWorldReceipt(Path world, Path path) throws IOException {
        if (!DirectImportProfile.regular(path) || Files.size(path) > 8192) throw new IOException("Invalid world import receipt");
        try (var reader = Files.newBufferedReader(path)) {
            var receipt = JsonParser.parseReader(reader).getAsJsonObject();
            int schema = receipt.get("schema").getAsInt();
            if ((schema != 1 && schema != 2) || !receipt.get("profile").getAsString().matches("[A-Za-z0-9._-]{1,128}")
                    || !receipt.get("profile_sha256").getAsString().matches("[0-9a-f]{64}"))
                throw new IOException("Invalid world import receipt");
            // Schema 1 also covers a world previously imported using the explicit folder picker.
            if (schema == 1) {
                for (String key : new String[]{"source_path_sha256", "destination_path_sha256", "source_files_sha256"})
                    if (!receipt.get(key).getAsString().matches("[0-9a-f]{64}")) throw new IOException("Invalid world import receipt");
                UUID.fromString(receipt.get("backup_id").getAsString());
            }
            Path ledger = DirectImportProfile.resolve(world, WorldMappings.FILE_NAME);
            Path retained = DirectImportProfile.resolve(world, "resourceunified-retained.json");
            boolean hasWorldPack = !ProviderRetirement.recorded(world).isEmpty();
            if (usesPackDefaults(receipt)) {
                if (schema != 2 || hasWorldPack || receipt.has("retained_record_sha256"))
                    throw new IOException("Unexpected retained data for a world using pack defaults");
            } else if (!hasWorldPack || (schema == 2 && !WorldTransaction.hash(retained).equals(receipt.get("retained_record_sha256").getAsString()))) {
                throw new IOException("Missing or modified world material rules");
            }
            if (!DirectImportProfile.regular(ledger) || !WorldTransaction.hash(ledger).equals(receipt.get("ledger_sha256").getAsString()))
                throw new IOException("Missing or modified world migration records");
            return receipt;
        } catch (RuntimeException malformed) { throw new IOException("Invalid world import receipt", malformed); }
    }

    /** After a later explicit install, keep the already verified import receipt in sync with the new ledger. */
    static void updateWorldReceipt(Path staged) throws IOException {
        var path = staged.resolve(MARKER);
        var receipt = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        receipt.addProperty("ledger_sha256", WorldTransaction.hash(staged.resolve(WorldMappings.FILE_NAME)));
        if (receipt.get("schema").getAsInt() == 2 && (!usesPackDefaults(receipt) || !ProviderRetirement.recorded(staged).isEmpty())) {
            receipt.remove("uses_pack_defaults");
            var retained = staged.resolve("resourceunified-retained.json");
            var record = JsonParser.parseString(Files.readString(retained)).getAsJsonObject();
            if (!record.has("automatic_import")) {
                record.addProperty("automatic_import", true);
                Files.writeString(retained, record.toString());
            }
            receipt.addProperty("retained_record_sha256", WorldTransaction.hash(retained));
        }
        Files.writeString(path, receipt.toString());
        verifyWorldReceipt(staged, path);
    }

    /** Identifies an existing imported save without opening it or requiring the old instance to still exist. */
    public static boolean matchesImport(Path source, Path target) {
        try {
            if (!DirectImportProfile.regular(target.resolve(MARKER))) return false;
            Path destination = target.toAbsolutePath().normalize();
            String origin = DirectImportProfile.textHash(source.toAbsolutePath().normalize().toString());
            return existing(destination, origin, DirectImportProfile.read(directory())).equals(destination);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    public static Path sourceInstance(Path world) {
        Path parent = world.toAbsolutePath().normalize().getParent();
        if (parent == null || parent.getFileName() == null) throw new IllegalArgumentException("Expected a world inside an instance");
        return parent.getFileName().toString().equals("saves") ? parent.getParent() : parent;
    }

    public static Path importWorld(Path instance, Path sourceWorld, Path destinationWorld) throws IOException {
        return importWorld(instance, sourceWorld, destinationWorld, MigrationProgress.NOOP);
    }

    public static Path importWorld(Path instance, Path sourceWorld, Path destinationWorld, MigrationProgress progress) throws IOException {
        return importWorld(directory(), instance, sourceWorld, destinationWorld, DirectWorldImport::checkTargets, progress);
    }

    private static void checkTargets(WorldMappings mappings, Set<String> providers) throws IOException {
        for (String id : providers) if (ModList.get().isLoaded(id)) throw new IOException("Remove " + id + " from the destination instance first");
        var targets = new java.util.HashSet<>(mappings.items().values());
        targets.addAll(mappings.ownerItems().values());
        for (String value : targets)
            if (!BuiltInRegistries.ITEM.containsKey(Identifier.parse(value))) throw new IOException("Missing target item: " + value);
        targets = new java.util.HashSet<>(mappings.blocks().values());
        targets.addAll(mappings.ownerBlocks().values());
        for (String value : targets)
            if (!BuiltInRegistries.BLOCK.containsKey(Identifier.parse(value))) throw new IOException("Missing target block: " + value);
    }

    @FunctionalInterface
    interface TargetCheck { void verify(WorldMappings mappings, Set<String> providers) throws IOException; }

    static Path importWorld(Path directory, Path instance, Path sourceWorld, Path destinationWorld, TargetCheck check) throws IOException {
        return importWorld(directory, instance, sourceWorld, destinationWorld, check, MigrationProgress.NOOP);
    }

    static Path importWorld(Path directory, Path instance, Path sourceWorld, Path destinationWorld,
                            TargetCheck check, MigrationProgress uiProgress) throws IOException {
        Path source = sourceWorld.toAbsolutePath().normalize();
        Path instancePath = instance.toAbsolutePath().normalize();
        Path target = destinationWorld.toAbsolutePath().normalize();
        if (!sourceInstance(source).equals(instancePath) || target.getParent() == null || target.getFileName().toString().startsWith(".")
                || target.startsWith(source) || source.startsWith(target))
            throw new IOException("Select a separate source world and an unused destination");
        var profile = DirectImportProfile.read(directory);
        String origin = DirectImportProfile.textHash(source.toString());
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return existing(target, origin, profile);
        if (!Files.isDirectory(instancePath, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing original instance");
        source = DirectImportProfile.resolve(instancePath, instancePath.relativize(source).toString().replace(java.io.File.separatorChar, '/'));
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing original world");
        Path parent = target.getParent();
        if (!Files.isDirectory(parent)) throw new IOException("Missing target world directory");
        Path realParent = parent.toRealPath();
        Path physicalTarget = realParent.resolve(target.getFileName());
        if (physicalTarget.startsWith(source.toRealPath()) || source.toRealPath().startsWith(physicalTarget))
            throw new IOException("The source and destination overlap");

        Path lockPath = DirectImportProfile.resolve(source, "session.lock");
        boolean withLock = Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS);
        if (withLock && !DirectImportProfile.regular(lockPath)) throw new IOException("Invalid world session lock");
        // A shared read lock excludes Minecraft's exclusive session lock without writing any bytes to the old instance.
        try (var channel = withLock ? FileChannel.open(lockPath, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS) : null;
             var lock = channel == null ? null : channel.tryLock(0, Long.MAX_VALUE, true)) {
            if (withLock && lock == null) throw new IOException("Close the source world before importing it");
            for (String prior : new String[]{MARKER, WorldMappings.FILE_NAME, "resourceunified-retained.json", WorldFiles.ORIGINS}) {
                if (Files.exists(source.resolve(prior), LinkOption.NOFOLLOW_LINKS)) throw new IOException("The source already has a material migration record");
            }
            profile.verify(instancePath, source);
            var snapshot = readSnapshot(directory, profile, check);
            String worldName = source.getFileName() != null ? source.getFileName().toString() : source.toString();
            var progress = MigrationProgress.logging(worldName, uiProgress);
            return prepare(profile, instancePath, source, target, origin, snapshot.archive(), snapshot.mapping(), withLock, progress);
        } catch (OverlappingFileLockException e) {
            throw new IOException("The source world is currently open", e);
        }
    }

    private record Snapshot(WorldMappings mapping, Path archive) {}

    static WorldMappings configuredMappings() throws IOException {
        Path directory = directory();
        return readMappings(directory, DirectImportProfile.read(directory));
    }

    private static WorldMappings readMappings(Path directory, DirectImportProfile profile) throws IOException {
        Path ledger = DirectImportProfile.resolve(directory, WorldMappings.FILE_NAME);
        verifyArtifact(ledger, profile.mappingHash());
        WorldMappings mappings = WorldMappings.read(directory);
        verifyArtifact(ledger, profile.mappingHash());
        if (mappings.items().isEmpty() || mappings.blocks().isEmpty()) throw new IOException("Empty material import table");
        return mappings;
    }

    private static Snapshot readSnapshot(Path directory, DirectImportProfile profile, TargetCheck check) throws IOException {
        WorldMappings mappings = readMappings(directory, profile);
        check.verify(mappings, profile.providers());
        Path archive = DirectImportProfile.resolve(directory, ARCHIVE);
        verifyArtifact(archive, profile.retainedHash());
        validateArchive(archive);
        return new Snapshot(mappings, archive);
    }

    private static Path prepare(DirectImportProfile profile, Path instance, Path source, Path target, String origin,
                                Path archive, WorldMappings mappings, boolean hadLock, MigrationProgress progress) throws IOException {
        Path realParent = target.getParent().toRealPath();
        Path physicalTarget = realParent.resolve(target.getFileName());
        progress.update(MigrationProgress.Snapshot.of(MigrationProgress.Stage.PREPARING));
        long bytes = WorldTransaction.sizeOf(source);
        long headroom = Math.max(bytes / 10L, 16L * 1024L * 1024L);
        long required = Math.addExact(Math.addExact(Math.multiplyExact(bytes, 2L), Files.size(archive)), headroom);
        if (Files.getFileStore(realParent).getUsableSpace() < required)
            throw new IOException("Not enough space for the backup and the imported world");
        Path base = DirectImportProfile.resolve(realParent, ".resourceunified-imports");
        Files.createDirectories(base);
        String run = UUID.randomUUID().toString();
        Path work = Files.createDirectory(base.resolve(run));
        Path backup = work.resolve("backup");
        Path stage = work.resolve("prepared");
        boolean published = false;
        try {
            var original = WorldTransaction.snapshot(source, backup, progress, MigrationProgress.Stage.BACKING_UP);
            if (!original.equals(WorldTransaction.manifest(backup, progress, MigrationProgress.Stage.VERIFYING_BACKUP)))
                throw new IOException("Source backup verification failed");
            var stagedFromBackup = WorldTransaction.snapshot(backup, stage, progress, MigrationProgress.Stage.STAGING);
            if (!original.equals(stagedFromBackup)) throw new IOException("Working copy verification failed");
            String summary = new WorldFiles(stage, mappings, false, profile.providers(), progress).convert();
            ProviderRetirement.installSnapshot(stage, profile.providers(), archive, profile.retainedHash());
            // Only a fully prepared world can carry this receipt; the original and unrelated world folders never receive it.
            var result = new JsonObject();
            result.addProperty("schema", 1);
            result.addProperty("profile", profile.id());
            result.addProperty("profile_sha256", profile.hash());
            result.addProperty("source_path_sha256", origin);
            result.addProperty("destination_path_sha256", DirectImportProfile.textHash(target.toString()));
            result.addProperty("ledger_sha256", WorldTransaction.hash(stage.resolve(WorldMappings.FILE_NAME)));
            result.addProperty("source_files_sha256", DirectImportProfile.digestMap(original));
            result.addProperty("backup_id", run);
            Files.writeString(stage.resolve(MARKER), result.toString(), StandardOpenOption.CREATE_NEW);
            var ui = stage.resolve("data/resourceunified_migration_ui.json");
            Files.createDirectories(ui.getParent());
            Files.writeString(ui, "{\"schema\":1,\"handled\":true}", StandardOpenOption.CREATE_NEW);
            Files.writeString(work.resolve("result.txt"), "READY install\n" + summary + "\nBackup: " + backup.getFileName() + "\n");
            progress.update(MigrationProgress.Snapshot.of(MigrationProgress.Stage.FINALIZING));
            if (!original.equals(WorldTransaction.manifest(source))
                    || hadLock != Files.exists(source.resolve("session.lock"), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("The source world changed during import");
            profile.verify(instance, source);
            progress.update(new MigrationProgress.Snapshot(MigrationProgress.Stage.INSTALLING, 0L, 1L, 0L, 0L, 0L, 0L));
            WorldTransaction.syncTree(work);
            WorldTransaction.syncDirectory(base);
            WorldTransaction.syncDirectory(realParent);
            WorldTransaction.publishNewWorld(stage, physicalTarget);
            published = true;
            WorldTransaction.syncDirectory(realParent);
            progress.update(new MigrationProgress.Snapshot(MigrationProgress.Stage.INSTALLING, 1L, 1L, 0L, 0L, 0L, 0L));
            return target;
        } finally {
            if (!published) WorldTransaction.deleteTree(work);
        }
    }

    private static Path existing(Path target, String origin, DirectImportProfile profile) throws IOException {
        Path marker = target.resolve(MARKER);
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && DirectImportProfile.regular(target.resolve("level.dat"))
                && DirectImportProfile.regular(marker) && Files.size(marker) <= 8192) {
            try (var reader = Files.newBufferedReader(marker)) {
                var old = JsonParser.parseReader(reader).getAsJsonObject();
                if (old.get("schema").getAsInt() == 1 && old.get("source_path_sha256").getAsString().equals(origin)
                        && old.get("destination_path_sha256").getAsString().equals(DirectImportProfile.textHash(target.toString()))
                        && old.get("profile_sha256").getAsString().equals(profile.hash())
                        && profile.matchesProfileId(old.get("profile").getAsString())) {
                    Path ledger = DirectImportProfile.resolve(target, WorldMappings.FILE_NAME);
                    if (DirectImportProfile.regular(ledger) && old.get("ledger_sha256").getAsString().equals(WorldTransaction.hash(ledger))
                            && ProviderRetirement.matchesSnapshot(target, profile.providers(), profile.retainedHash()))
                        return target;
                    throw new IOException("The imported world has missing or changed migration data");
                }
            } catch (RuntimeException e) { throw new IOException("Invalid import receipt in existing destination", e); }
        }
        throw new IOException("The destination already exists. Select a new world name.");
    }

    private static void verifyArtifact(Path file, String hash) throws IOException {
        if (!DirectImportProfile.regular(file) || !WorldTransaction.hash(file).equals(hash))
            throw new IOException("Missing or modified direct import resource: " + file.getFileName());
    }

    private static void validateArchive(Path archive) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) {
            if (zip.getEntry("pack.mcmeta") == null || zip.getEntry("data/resourceunified/tags/item/retained_forms.json") == null)
                throw new IOException("Incomplete retained data archive");
            var names = new java.util.HashSet<String>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (!names.add(name) || entry.isDirectory() || (!name.equals("pack.mcmeta")
                        && (!name.matches("data/[a-z0-9._/-]+\\.json") || name.contains("..") || name.contains("//"))))
                    throw new IOException("Invalid retained archive member: " + name);
            }
        }
    }
}
