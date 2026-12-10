package dev.latrox.resourceunified.migration;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectImportProfileTest {

    private static final int DATA_VERSION = 4790;
    private static final String DUMMY_HASH = "a".repeat(64);

    @Test
    void rejectsInvalidAutoMatchMode(@TempDir Path tempDir) throws IOException {
        Path dir = createMinimalProfileArtifacts(tempDir.resolve("profile-bad-str"));
        writeProfile(dir, "unsupported", true, true, List.of());
        IOException badValue = assertThrows(IOException.class, () -> DirectImportProfile.read(dir));
        assertTrue(badValue.getMessage().contains("Unsupported auto_match_mode"), badValue.getMessage());

        Path dir2 = createMinimalProfileArtifacts(tempDir.resolve("profile-bad-type"));
        JsonObject json = baseProfileJson(dir2, null, true, true, List.of());
        json.addProperty("auto_match_mode", true);
        Files.writeString(dir2.resolve("profile.json"), json.toString());
        IOException badType = assertThrows(IOException.class, () -> DirectImportProfile.read(dir2));
        assertTrue(badType.getMessage().contains("auto_match_mode"), badType.getMessage());
    }

    @Test
    void strictModeRemainsDefaultAndRejectsMismatchedModsPacksOrWorldTrees(@TempDir Path tempDir) throws IOException {
        Path profileDir = createMinimalProfileArtifacts(tempDir.resolve("strict-profile"));
        writeProfile(profileDir, null, true, true, List.of("custom_pack_core"));
        DirectImportProfile profile = DirectImportProfile.read(profileDir);
        assertEquals(DirectImportProfile.AutoMatchMode.STRICT, profile.autoMatchMode());

        Path world = tempDir.resolve("world-strict");
        Files.createDirectories(world);
        writeLevelDat(world.resolve("level.dat"), DATA_VERSION,
            Map.of("alltheores", "4.0.4", "jaopca", "6.0.2.2", "custom_pack_core", "1.0.0", "extra_client_zoom", "2.1.0"),
            List.of("vanilla", "mod/alltheores", "mod/jaopca", "custom-pack"),
            List.of());

        IOException error = assertThrows(IOException.class, () -> profile.automaticLevel(world));
        assertTrue(error.getMessage().contains("Unrecognized saved mod versions"), error.getMessage());
    }

    @Test
    void providersModeMatchesAnyPriorVersionSingleProviderExtraModsAndCustomWorldSettings(@TempDir Path tempDir) throws IOException {
        Path profileDir = createMinimalProfileArtifacts(tempDir.resolve("providers-profile"));
        writeProfile(profileDir, "providers", true, false, List.of());
        DirectImportProfile profile = DirectImportProfile.read(profileDir);
        assertEquals(DirectImportProfile.AutoMatchMode.PROVIDERS, profile.autoMatchMode());
        assertTrue(profile.variants().isEmpty());

        // 1. Older pack version with extra client mods, grown datapacks, edited serverconfig, and user datapack.
        Path olderWorld = tempDir.resolve("older-world");
        Files.createDirectories(olderWorld.resolve("serverconfig"));
        Files.createDirectories(olderWorld.resolve("datapacks"));
        Files.writeString(olderWorld.resolve("serverconfig/custom-admin.toml"), "enabled = true\n");
        Files.writeString(olderWorld.resolve("datapacks/user-pack.zip"), "placeholder");
        writeLevelDat(olderWorld.resolve("level.dat"), DATA_VERSION,
            Map.of("alltheores", "4.0.4", "jaopca", "6.0.2.2", "voicechat", "2.5.0", "zoomify", "1.0.0"),
            List.of("vanilla", "mod/alltheores", "mod/jaopca", "file/user-pack.zip", "old-removed-pack"),
            List.of("disabled-a", "disabled-b"));

        DirectImportProfile.SourceLevel level = profile.automaticLevel(olderWorld);
        assertNotNull(level);
        assertEquals("level.dat", level.file());
        assertFalse(level.usesPackDefaults());

        // 2. Very early world with only ONE retired provider (alltheores) and missing DataPacks compound.
        Path earlyAtoOnly = tempDir.resolve("early-ato-only");
        Files.createDirectories(earlyAtoOnly);
        writeLevelDat(earlyAtoOnly.resolve("level.dat"), DATA_VERSION,
            Map.of("alltheores", "4.0.0"), null, null);
        assertNotNull(profile.automaticLevel(earlyAtoOnly));

        // 3. World with only jaopca (no alltheores).
        Path jaopcaOnly = tempDir.resolve("jaopca-only");
        Files.createDirectories(jaopcaOnly);
        writeLevelDat(jaopcaOnly.resolve("level.dat"), DATA_VERSION,
            Map.of("jaopca", "6.0.1.0"), List.of("vanilla", "mod/jaopca"), List.of());
        assertNotNull(profile.automaticLevel(jaopcaOnly));

        // 4. Corrupt primary level.dat falls back to valid level.dat_old.
        Path fallbackWorld = tempDir.resolve("fallback-world");
        Files.createDirectories(fallbackWorld);
        Files.writeString(fallbackWorld.resolve("level.dat"), "corrupt-bytes");
        writeLevelDat(fallbackWorld.resolve("level.dat_old"), DATA_VERSION,
            Map.of("alltheores", "4.0.4", "jaopca", "6.0.3.4"),
            List.of("vanilla"), List.of());
        DirectImportProfile.SourceLevel fallback = profile.automaticLevel(fallbackWorld);
        assertNotNull(fallback);
        assertEquals("level.dat_old", fallback.file());

        // 5. Manual verify() still requires source_variants when omitted.
        IOException manualError = assertThrows(IOException.class, () -> profile.verify(tempDir, olderWorld));
        assertTrue(manualError.getMessage().contains("source_variants"), manualError.getMessage());
    }

    @Test
    void providersModePreservesSafetyGuardsForVanillaForeignMigratedAndWrongDataVersion(@TempDir Path tempDir) throws IOException {
        Path profileDir = createMinimalProfileArtifacts(tempDir.resolve("guards-profile"));
        writeProfile(profileDir, "providers", true, false, List.of());
        DirectImportProfile profile = DirectImportProfile.read(profileDir);

        // 1. Pure Vanilla world (no fml.LoadingModList) -> untouched (null).
        Path vanillaWorld = tempDir.resolve("vanilla-world");
        Files.createDirectories(vanillaWorld);
        CompoundTag vanillaRoot = new CompoundTag();
        CompoundTag vanillaData = new CompoundTag();
        vanillaData.putInt("DataVersion", DATA_VERSION);
        vanillaRoot.put("Data", vanillaData);
        NbtIo.writeCompressed(vanillaRoot, vanillaWorld.resolve("level.dat"));
        assertNull(profile.automaticLevel(vanillaWorld));

        // 2. Foreign modded world without any retired provider -> untouched (null).
        Path foreignWorld = tempDir.resolve("foreign-world");
        Files.createDirectories(foreignWorld);
        writeLevelDat(foreignWorld.resolve("level.dat"), DATA_VERSION,
            Map.of("mekanism", "10.7.0", "ae2", "26.1.15"),
            List.of("vanilla"), List.of());
        assertNull(profile.automaticLevel(foreignWorld));

        // 3. Already-migrated world with resourceunified -> untouched (null).
        Path migratedWorld = tempDir.resolve("migrated-world");
        Files.createDirectories(migratedWorld);
        writeLevelDat(migratedWorld.resolve("level.dat"), DATA_VERSION,
            Map.of("resourceunified", "0.9.1", "mekanism", "10.7.0"),
            List.of("vanilla"), List.of());
        assertNull(profile.automaticLevel(migratedWorld));

        // 4. Incompatible Minecraft DataVersion with retired provider -> refused loudly.
        Path wrongVersion = tempDir.resolve("wrong-version");
        Files.createDirectories(wrongVersion);
        writeLevelDat(wrongVersion.resolve("level.dat"), 3955,
            Map.of("alltheores", "3.0.0", "jaopca", "5.0.0"),
            List.of("vanilla"), List.of());
        IOException dvError = assertThrows(IOException.class, () -> profile.automaticLevel(wrongVersion));
        assertTrue(dvError.getMessage().contains("Unsupported world data version"), dvError.getMessage());
    }

    @Test
    void providersModeFullOnWorldOpenMigratesBacksUpPreservesCustomFilesAndIsIdempotent(@TempDir Path tempDir) throws IOException {
        Path profileDir = createMinimalProfileArtifacts(tempDir.resolve("e2e-profile"));
        writeProfile(profileDir, "providers", true, false, List.of());

        Path saves = tempDir.resolve("saves");
        Path world = saves.resolve("SurvivalWorld");
        Files.createDirectories(world.resolve("serverconfig"));
        Files.createDirectories(world.resolve("datapacks"));
        Files.writeString(world.resolve("serverconfig/my-server.toml"), "maxChunkLoad = 42\n");
        Files.writeString(world.resolve("datapacks/my-custom.zip"), "custom-datapack-bytes");

        // Build a level.dat with an older mod set, grown DataPacks, and Player inventory containing:
        // - retired alltheores + jaopca items
        // - an AE2 encoded crafting pattern with a retired recipeId (non-item reference!)
        // - a Silk-Touched/Cardboard-Boxed furnace with RecipesUsed referencing a retired recipe ID
        CompoundTag root = buildLevelTag(DATA_VERSION,
            Map.of("alltheores", "4.0.4", "jaopca", "6.0.3.4", "mekanism", "10.7.0", "zoomify", "1.0.0"),
            List.of("vanilla", "mod/alltheores", "mod/jaopca", "file/my-custom.zip", "pack-worldgen"),
            List.of("some-disabled-pack"));
        CompoundTag player = new CompoundTag();
        ListTag inventory = new ListTag();

        CompoundTag atoIngot = new CompoundTag();
        atoIngot.putString("id", "alltheores:tin_ingot");
        atoIngot.putInt("count", 16);
        inventory.add(atoIngot);

        CompoundTag jaopcaDust = new CompoundTag();
        jaopcaDust.putString("id", "jaopca:dusts.zinc");
        jaopcaDust.putInt("count", 8);
        inventory.add(jaopcaDust);

        CompoundTag aePattern = new CompoundTag();
        aePattern.putString("id", "ae2:crafting_pattern");
        aePattern.putInt("count", 1);
        CompoundTag patternComponents = new CompoundTag();
        CompoundTag encodedCrafting = new CompoundTag();
        encodedCrafting.putString("recipeId", "alltheores:crafting/tin/ingot_from_nugget");
        CompoundTag patternOut = new CompoundTag();
        patternOut.putString("id", "alltheores:tin_ingot");
        patternOut.putInt("count", 1);
        encodedCrafting.put("output", patternOut);
        patternComponents.put("ae2:encoded_crafting_pattern", encodedCrafting);
        aePattern.put("components", patternComponents);
        inventory.add(aePattern);

        CompoundTag packedFurnace = new CompoundTag();
        packedFurnace.putString("id", "minecraft:furnace");
        packedFurnace.putInt("count", 1);
        CompoundTag furnaceComponents = new CompoundTag();
        CompoundTag beData = new CompoundTag();
        beData.putString("id", "minecraft:furnace");
        CompoundTag recipesUsed = new CompoundTag();
        recipesUsed.putInt("alltheores:smelting/tin_ingot", 12);
        beData.put("RecipesUsed", recipesUsed);
        furnaceComponents.put("minecraft:block_entity_data", beData);
        packedFurnace.put("components", furnaceComponents);
        inventory.add(packedFurnace);

        player.put("Inventory", inventory);
        root.getCompound("Data").orElseThrow().put("Player", player);
        NbtIo.writeCompressed(root, world.resolve("level.dat"));
        String originalLevelHash = WorldTransaction.hash(world.resolve("level.dat"));

        // First open: migrates cleanly!
        DirectWorldImport.onWorldOpen(profileDir, world, (mappings, providers) -> {});

        // Verify receipt, retained pack, backup, preserved custom files, rewritten items, and DataPacks.
        assertTrue(Files.isRegularFile(world.resolve(DirectWorldImport.MARKER)));
        assertTrue(Files.isRegularFile(world.resolve("resourceunified-retained.json")));
        assertTrue(Files.isRegularFile(world.resolve("datapacks/resourceunified-retained.zip")));
        assertEquals("maxChunkLoad = 42\n", Files.readString(world.resolve("serverconfig/my-server.toml")));
        assertEquals("custom-datapack-bytes", Files.readString(world.resolve("datapacks/my-custom.zip")));

        Path historyDir = saves.resolve(".resourceunified-migrations").resolve("SurvivalWorld");
        List<Path> runDirs;
        try (var stream = Files.list(historyDir)) {
            runDirs = stream.filter(Files::isDirectory).toList();
        }
        assertEquals(1, runDirs.size());
        assertEquals(originalLevelHash, WorldTransaction.hash(runDirs.getFirst().resolve("backup/level.dat")));

        CompoundTag after = NbtIo.readCompressed(world.resolve("level.dat"), NbtAccounter.create(64L << 20));
        ListTag afterInv = after.getCompound("Data").orElseThrow()
            .getCompound("Player").orElseThrow()
            .getListOrEmpty("Inventory");
        assertEquals("resourceunified:tin_ingot", afterInv.getCompound(0).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:zinc_dust", afterInv.getCompound(1).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", afterInv.getCompound(2).orElseThrow()
            .getCompound("components").orElseThrow()
            .getCompound("ae2:encoded_crafting_pattern").orElseThrow()
            .getCompound("output").orElseThrow()
            .getStringOr("id", ""));

        ListTag enabledPacks = after.getCompound("Data").orElseThrow()
            .getCompound("DataPacks").orElseThrow()
            .getListOrEmpty("Enabled");
        List<String> enabledList = enabledPacks.stream().map(t -> t.asString().orElse("")).toList();
        assertTrue(enabledList.contains("file/resourceunified-retained.zip"));
        assertTrue(enabledList.contains("file/my-custom.zip"));
        assertFalse(enabledList.contains("mod/alltheores"));
        assertFalse(enabledList.contains("mod/jaopca"));

        // Second open: 100% idempotent, no second backup!
        String receiptHashBefore = WorldTransaction.hash(world.resolve(DirectWorldImport.MARKER));
        DirectWorldImport.onWorldOpen(profileDir, world, (mappings, providers) -> {});
        try (var stream = Files.list(historyDir)) {
            assertEquals(1, stream.filter(Files::isDirectory).count());
        }
        assertEquals(receiptHashBefore, WorldTransaction.hash(world.resolve(DirectWorldImport.MARKER)));
    }

    @Test
    void providersModeStillRefusesUnmappedRetiredItemAndOrphanedRetainedZip(@TempDir Path tempDir) throws IOException {
        Path profileDir = createMinimalProfileArtifacts(tempDir.resolve("fail-profile"));
        writeProfile(profileDir, "providers", true, false, List.of());

        // 1. Unmapped retired item in Inventory triggers rollback and leaves original world unchanged.
        Path unmappedWorld = tempDir.resolve("saves-unmapped").resolve("WorldA");
        Files.createDirectories(unmappedWorld);
        CompoundTag root = buildLevelTag(DATA_VERSION,
            Map.of("alltheores", "4.0.4", "jaopca", "6.0.3.4"),
            List.of("vanilla"), List.of());
        CompoundTag player = new CompoundTag();
        ListTag inv = new ListTag();
        CompoundTag unknownItem = new CompoundTag();
        unknownItem.putString("id", "alltheores:unmapped_relic");
        unknownItem.putInt("count", 1);
        inv.add(unknownItem);
        player.put("Inventory", inv);
        root.getCompound("Data").orElseThrow().put("Player", player);
        NbtIo.writeCompressed(root, unmappedWorld.resolve("level.dat"));
        String beforeHash = WorldTransaction.hash(unmappedWorld.resolve("level.dat"));

        IOException unmappedError = assertThrows(IOException.class,
            () -> DirectWorldImport.onWorldOpen(profileDir, unmappedWorld, (m, p) -> {}));
        assertTrue(unmappedError.getMessage().contains("unhandled material reference"), unmappedError.getMessage());
        assertEquals(beforeHash, WorldTransaction.hash(unmappedWorld.resolve("level.dat")));
        assertFalse(Files.exists(unmappedWorld.resolve(DirectWorldImport.MARKER)));

        // 2. Orphaned datapacks/resourceunified-retained.zip without receipt is refused before touching anything.
        Path orphanWorld = tempDir.resolve("saves-orphan").resolve("WorldB");
        Files.createDirectories(orphanWorld.resolve("datapacks"));
        writeLevelDat(orphanWorld.resolve("level.dat"), DATA_VERSION,
            Map.of("alltheores", "4.0.4"), List.of("vanilla"), List.of());
        Files.writeString(orphanWorld.resolve("datapacks/resourceunified-retained.zip"), "orphan");
        IOException orphanError = assertThrows(IOException.class,
            () -> DirectWorldImport.onWorldOpen(profileDir, orphanWorld, (m, p) -> {}));
        assertTrue(orphanError.getMessage().contains("Missing retained material pack record"), orphanError.getMessage());
    }

    @Test
    void profileAliasesKeepPreviouslyMigratedVersionedReceiptsCompatibleAndUpgradable(@TempDir Path tempDir) throws IOException {
        // 1. Migrate a world under an older versioned profile ID ("my-pack-0.80.0").
        Path oldProfileDir = createMinimalProfileArtifacts(tempDir.resolve("profile-v1"));
        JsonObject v1Json = baseProfileJson(oldProfileDir, "providers", true, false, List.of());
        v1Json.addProperty("profile", "my-pack-0.80.0");
        Files.writeString(oldProfileDir.resolve("profile.json"), v1Json.toString());
        DirectImportProfile v1Profile = DirectImportProfile.read(oldProfileDir);

        Path world = tempDir.resolve("saves").resolve("AliasWorld");
        Files.createDirectories(world);
        writeLevelDat(world.resolve("level.dat"), DATA_VERSION,
            Map.of("alltheores", "4.0.4", "jaopca", "6.0.3.4"), List.of("vanilla"), List.of());

        List<MigrationProgress.Snapshot> firstProgress = new ArrayList<>();
        DirectWorldImport.onWorldOpen(oldProfileDir, world, (m, p) -> {}, firstProgress::add);
        assertFalse(firstProgress.isEmpty(), "Expected live progress updates during actual migration");
        assertTrue(Files.readString(world.resolve(DirectWorldImport.MARKER)).contains("\"profile\":\"my-pack-0.80.0\""));

        // 2. Switch profile.json to timeless "my-pack" with profile_aliases: ["my-pack-0.80.0"] (no upgrade needed).
        Path newProfileDir = createMinimalProfileArtifacts(tempDir.resolve("profile-v2"));
        JsonObject v2Json = baseProfileJson(newProfileDir, "providers", true, false, List.of());
        v2Json.addProperty("profile", "my-pack");
        JsonArray aliases = new JsonArray();
        aliases.add("my-pack-0.80.0");
        v2Json.add("profile_aliases", aliases);
        Files.writeString(newProfileDir.resolve("profile.json"), v2Json.toString());
        DirectImportProfile v2Profile = DirectImportProfile.read(newProfileDir);
        assertTrue(v2Profile.matchesProfileId("my-pack"));
        assertTrue(v2Profile.matchesProfileId("my-pack-0.80.0"));
        assertFalse(v2Profile.matchesProfileId("other-pack"));

        // Re-opening emits ZERO progress snapshots (no client flicker!) and leaves receipt intact.
        List<MigrationProgress.Snapshot> reopenProgress = new ArrayList<>();
        DirectWorldImport.onWorldOpen(newProfileDir, world, (m, p) -> {}, reopenProgress::add);
        assertTrue(reopenProgress.isEmpty(), "Already-migrated world must not trigger progress UI");

        // 3. Future previous_material_profiles upgrade matches the legacy "my-pack-0.80.0" receipt via profile_aliases!
        JsonObject prevEntry = new JsonObject();
        prevEntry.addProperty("profile_sha256", v1Profile.hash());
        prevEntry.addProperty("mapping_sha256", v1Profile.mappingHash());
        prevEntry.addProperty("retained_sha256", v1Profile.retainedHash());
        prevEntry.addProperty("core_version", "0.9.2");
        JsonArray prevList = new JsonArray();
        prevList.add(prevEntry);
        v2Json.add("previous_material_profiles", prevList);
        Files.writeString(newProfileDir.resolve("profile.json"), v2Json.toString());

        List<MigrationProgress.Snapshot> upgradeProgress = new ArrayList<>();
        DirectWorldImport.onWorldOpen(newProfileDir, world, (m, p) -> {}, upgradeProgress::add);
        assertFalse(upgradeProgress.isEmpty(), "Expected previous_material_profiles upgrade to run via profile_aliases");
        assertTrue(Files.readString(world.resolve(DirectWorldImport.MARKER)).contains("\"profile\":\"my-pack\""),
            "Upgraded receipt should adopt the canonical timeless profile ID");
    }

    private static Path createMinimalProfileArtifacts(Path dir) throws IOException {
        Files.createDirectories(dir);
        WorldMappings mappings = new WorldMappings(
            Map.of("alltheores:tin_ingot", "resourceunified:tin_ingot", "jaopca:dusts.zinc", "resourceunified:zinc_dust"),
            Map.of("alltheores:tin_ore", "resourceunified:tin_ore"),
            Map.of("resourceunified:tin_ingot", "alltheores:tin_ingot", "resourceunified:zinc_dust", "jaopca:dusts.zinc"),
            Map.of("resourceunified:tin_ore", "alltheores:tin_ore"),
            Map.of(), Map.of(), Map.of());
        mappings.write(dir);

        Path archive = dir.resolve("resourceunified-retained.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(archive))) {
            out.putNextEntry(new ZipEntry("pack.mcmeta"));
            out.write("{\"pack\":{\"description\":\"test\",\"min_format\":[94,1],\"max_format\":[94,1]}}".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("data/resourceunified/tags/item/retained_forms.json"));
            out.write("{\"values\":[\"resourceunified:tin_ingot\"]}".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return dir;
    }

    private static JsonObject baseProfileJson(Path dir, String autoMatchMode, boolean autoOnOpen,
                                              boolean includeVariant, List<String> identityMods) throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("schema", 1);
        root.addProperty("profile", "test-pack-1.0");
        root.addProperty("data_version", DATA_VERSION);
        JsonArray providers = new JsonArray();
        providers.add("alltheores");
        providers.add("jaopca");
        root.add("providers", providers);
        root.addProperty("mapping_sha256", WorldTransaction.hash(dir.resolve(WorldMappings.FILE_NAME)));
        root.addProperty("retained_sha256", WorldTransaction.hash(dir.resolve("resourceunified-retained.zip")));
        root.addProperty("auto_on_open", autoOnOpen);
        if (autoMatchMode != null) {
            root.addProperty("auto_match_mode", autoMatchMode);
        }
        if (!identityMods.isEmpty()) {
            JsonArray idMods = new JsonArray();
            identityMods.forEach(idMods::add);
            root.add("source_identity_mods", idMods);
        }
        if (includeVariant) {
            JsonArray variants = new JsonArray();
            JsonObject v = new JsonObject();
            JsonObject files = new JsonObject();
            files.addProperty("config/sample.toml", DUMMY_HASH);
            v.add("files", files);
            JsonObject trees = new JsonObject();
            trees.addProperty("config/paxi/datapacks", DUMMY_HASH);
            v.add("trees", trees);
            JsonObject worldTrees = new JsonObject();
            worldTrees.addProperty("serverconfig", DUMMY_HASH);
            worldTrees.addProperty("datapacks", DUMMY_HASH);
            v.add("world_trees", worldTrees);
            JsonArray req = new JsonArray();
            req.add("custom-pack");
            v.add("required_world_packs", req);
            v.addProperty("world_packs_sha256", DUMMY_HASH);
            v.addProperty("mods_sha256", DUMMY_HASH);
            v.addProperty("world_mods_sha256", DUMMY_HASH);
            variants.add(v);
            root.add("source_variants", variants);
        }
        return root;
    }

    private static void writeProfile(Path dir, String autoMatchMode, boolean autoOnOpen,
                                     boolean includeVariant, List<String> identityMods) throws IOException {
        JsonObject json = baseProfileJson(dir, autoMatchMode, autoOnOpen, includeVariant, identityMods);
        Files.writeString(dir.resolve("profile.json"), json.toString());
    }

    private static void writeLevelDat(Path path, int dataVersion, Map<String, String> mods,
                                      List<String> enabledPacks, List<String> disabledPacks) throws IOException {
        NbtIo.writeCompressed(buildLevelTag(dataVersion, mods, enabledPacks, disabledPacks), path);
    }

    private static CompoundTag buildLevelTag(int dataVersion, Map<String, String> mods,
                                             List<String> enabledPacks, List<String> disabledPacks) {
        CompoundTag root = new CompoundTag();
        CompoundTag data = new CompoundTag();
        data.putInt("DataVersion", dataVersion);
        if (enabledPacks != null && disabledPacks != null) {
            CompoundTag packs = new CompoundTag();
            ListTag en = new ListTag();
            enabledPacks.forEach(p -> en.add(StringTag.valueOf(p)));
            ListTag dis = new ListTag();
            disabledPacks.forEach(p -> dis.add(StringTag.valueOf(p)));
            packs.put("Enabled", en);
            packs.put("Disabled", dis);
            data.put("DataPacks", packs);
        }
        root.put("Data", data);

        CompoundTag fml = new CompoundTag();
        ListTag modList = new ListTag();
        mods.forEach((id, version) -> {
            CompoundTag entry = new CompoundTag();
            entry.putString("ModId", id);
            entry.putString("ModVersion", version);
            modList.add(entry);
        });
        fml.put("LoadingModList", modList);
        root.put("fml", fml);
        return root;
    }
}
