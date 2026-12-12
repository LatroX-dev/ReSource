package dev.latrox.resourceunified.migration;

import dev.latrox.resourceunified.pack.PackConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class MaterialCandidatesFormSharingTest {
    private static Identifier id(String raw) {
        return Identifier.parse(raw);
    }

    @Test
    void explicitOnlyKeepsAutomaticCandidatesOutOfTheInstallMap() {
        var cfg = PackConfig.parse("""
            {"schema_version":1,"unification_mode":"explicit_only","unify_single_provider_ores":true}
            """, "explicit-only", Set.of());
        assertNull(MaterialCandidates.automaticChoice(id("resourceunified:tin_ingot"),
            List.of(id("a:tin_ingot"), id("b:tin_ingot")), Set.of("a", "b"), Set.of(), false, cfg));
        assertNull(MaterialCandidates.automaticChoice(id("resourceunified:tin_ore"),
            List.of(id("a:tin_ore")), Set.of("a"), Set.of("tin_ore"), false, cfg));
    }

    @Test
    void singleProviderOverrideOnlyAffectsOre() {
        var cfg = PackConfig.parse("""
            {"schema_version":1,"unify_single_provider_ores":true}
            """, "single", Set.of());
        var ore = id("resourceunified:tin_ore");
        var nativeOre = id("a:tin_ore");
        var nativeIngot = id("a:tin_ingot");
        assertEquals(new MaterialCandidates.Ownership(ore, true), MaterialCandidates.automaticChoice(
            ore, List.of(nativeOre), Set.of("a"), Set.of("tin_ore"), false, cfg));
        assertEquals(new MaterialCandidates.Ownership(nativeOre, false), MaterialCandidates.automaticChoice(
            ore, List.of(nativeOre), Set.of("a"), Set.of(), false, PackConfig.DEFAULT));
        assertEquals(new MaterialCandidates.Ownership(nativeIngot, false), MaterialCandidates.automaticChoice(
            id("resourceunified:tin_ingot"), List.of(nativeIngot), Set.of("a"), Set.of("tin_ore"), false, cfg));
    }

    @Test
    void sharedDerivedFormUnifiesMultiModVanillaAndSingleOwnerDerivedForms() {
        PackConfig defaultCfg = PackConfig.DEFAULT;
        assertTrue(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:copper_dust"),
            List.of(id("mekanism:dust_copper"), id("ftbic:copper_dust"), id("enderio:powdered_copper")),
            defaultCfg));
        assertTrue(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:copper_plate"),
            List.of(id("energizedpower:copper_plate"), id("ftbic:copper_plate"), id("infinity_nexus_mod:copper_sheet")),
            defaultCfg));
        assertTrue(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:coal_dust"),
            List.of(id("enderio:powdered_coal"), id("ftbic:coal_dust"), id("mekanism:dust_coal")),
            defaultCfg));
        assertTrue(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:charcoal_block"),
            List.of(id("justdirethings:charcoal"), id("mekanism:block_charcoal")),
            defaultCfg));
        assertTrue(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:silicon_block"),
            List.of(id("energizedpower:silicon_block"), id("extendedae:silicon_block"), id("oritech:silicon_block")),
            defaultCfg));
        assertTrue(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:wood_dust"),
            List.of(id("energizedpower:sawdust"), id("mekanism:sawdust"), id("productivetrees:sawdust")),
            defaultCfg));
        assertTrue(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:salt_dust"),
            List.of(id("mekanism:salt"), id("nautec:salt")),
            defaultCfg));

        // Single provider is never shared.
        assertFalse(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:sulfur_dust"),
            List.of(id("mekanism:dust_sulfur")),
            defaultCfg));

        // Ore blocks and deposits are never governed by derived-form sharing.
        assertFalse(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:tin_ore"),
            List.of(id("mekanism:tin_ore"), id("ftbic:tin_ore")),
            defaultCfg));
        assertFalse(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:salt_deposit"),
            List.of(id("mekanism:block_salt"), id("nautec:salt_block")),
            defaultCfg));
    }

    @Test
    void sharedDerivedFormNeverReplacesVanillaAndHandlesProtectedOrRetiringProviders() {
        // Any vanilla candidate in the form immediately disables derived-form unification.
        assertFalse(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:obsidian_block"),
            List.of(id("minecraft:obsidian"), id("moda:obsidian_block"), id("modb:obsidian_block")),
            PackConfig.DEFAULT));

        PackConfig rematterProtected = PackConfig.parse("""
            {"schema_version": 1, "protected_mods": ["rematter"]}
            """, "rematter-protected", Set.of());

        // When one mod is protected and >= 2 unprotected mods still exist, the unprotected mods still unify.
        assertTrue(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:copper_dust"),
            List.of(id("rematter:copper_dust"), id("mekanism:dust_copper"), id("ftbic:copper_dust")),
            rematterProtected));

        // When only 1 unprotected mod remains alongside 1 protected mod, do not unify (avoids needless churn).
        assertFalse(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:amethyst_dust"),
            List.of(id("rematter:amethyst_dust"), id("occultism:amethyst_dust")),
            rematterProtected));

        // Once rematter is no longer protected, both unify cleanly.
        assertTrue(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:amethyst_dust"),
            List.of(id("rematter:amethyst_dust"), id("occultism:amethyst_dust")),
            PackConfig.DEFAULT));

        // JAOPCA / AlmostUnified / retiring providers do not count as independent surviving providers.
        assertFalse(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:copper_dust"),
            List.of(id("mekanism:dust_copper"), id("jaopca:dusts.copper")),
            PackConfig.DEFAULT));
        assertFalse(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:copper_dust"),
            List.of(id("mekanism:dust_copper"), id("alltheores:copper_dust")),
            PackConfig.DEFAULT,
            Set.of("alltheores")));
    }

    @Test
    void stoichiometryGuardBlocksEnderIoPowderedEnderPearlAndMatchesFormCoversAliases() {
        // Ender IO powdered_ender_pearl (1/9 pearl) must never trigger unification with 1:1 ender dusts.
        assertFalse(MaterialCandidates.isSharedDerivedForm(
            id("resourceunified:ender_pearl_dust"),
            List.of(id("enderio:powdered_ender_pearl"), id("rematter:ender_pearl_powder")),
            PackConfig.DEFAULT));
        assertFalse(MaterialCandidates.matchesForm("ender_dust", "ender_pearl", "dust"));

        // Common NeoForge tag name variants inside #c:dusts/*
        assertTrue(MaterialCandidates.matchesForm("lapis_lazuli_dust", "lapis", "dust"));
        assertTrue(MaterialCandidates.matchesForm("dust_lapis_lazuli", "lapis", "dust"));
        assertTrue(MaterialCandidates.matchesForm("powdered_lapis_lazuli", "lapis", "dust"));
        assertTrue(MaterialCandidates.matchesForm("diamond_powder", "diamond", "dust"));
        assertTrue(MaterialCandidates.matchesForm("netherite_powder", "netherite", "dust"));
        assertTrue(MaterialCandidates.matchesForm("sawdust", "wood", "dust"));
        assertTrue(MaterialCandidates.matchesForm("copper_sheet", "copper", "plate"));
        assertTrue(MaterialCandidates.matchesForm("charcoal", "charcoal", "block"));
        assertTrue(MaterialCandidates.matchesForm("salt", "salt", "dust"));
    }

    @Test
    void incrementalUpgradeConvertsNewlyUnifiedDerivedFormsInPreMigratedAndAlreadyMigratedWorlds(@TempDir Path tempDir)
            throws IOException {
        // Forward mappings representing newly unified multi-mod derived forms alongside retired providers.
        Map<String, String> forwardItems = Map.ofEntries(
            Map.entry("alltheores:copper_dust", "resourceunified:copper_dust"),
            Map.entry("mekanism:dust_copper", "resourceunified:copper_dust"),
            Map.entry("ftbic:copper_dust", "resourceunified:copper_dust"),
            Map.entry("rematter:copper_dust", "resourceunified:copper_dust"),
            Map.entry("ftbic:copper_plate", "resourceunified:copper_plate"),
            Map.entry("oritech:coal_dust", "resourceunified:coal_dust"),
            Map.entry("mekanism:dust_diamond", "resourceunified:diamond_dust"),
            Map.entry("rematter:diamond_powder", "resourceunified:diamond_dust"),
            Map.entry("mekanism:sawdust", "resourceunified:wood_dust"),
            Map.entry("justdirethings:charcoal", "resourceunified:charcoal_block"),
            Map.entry("mekanism:block_charcoal", "resourceunified:charcoal_block")
        );
        Map<String, String> forwardBlocks = Map.of(
            "justdirethings:charcoal", "resourceunified:charcoal_block",
            "mekanism:block_charcoal", "resourceunified:charcoal_block"
        );
        Set<String> retiring = Set.of("alltheores", "jaopca");

        // 1. Pre-ReSource player & chest data containing both retired ATO items and surviving mod derived dusts.
        CompoundTag prePlayer = new CompoundTag();
        ListTag preInv = new ListTag();
        preInv.add(itemStack("alltheores:copper_dust", 16));
        preInv.add(itemStack("mekanism:dust_copper", 8));
        preInv.add(itemStack("ftbic:copper_plate", 4));
        preInv.add(itemStack("oritech:coal_dust", 12));
        preInv.add(itemStack("mekanism:dust_diamond", 3));
        preInv.add(itemStack("mekanism:sawdust", 20));
        preInv.add(itemStack("enderio:powdered_ender_pearl", 9)); // Must remain untouched!
        prePlayer.put("Inventory", preInv);

        assertTrue(MaterialNbt.rewrite(prePlayer, forwardItems, forwardBlocks, false, retiring));
        assertEquals("resourceunified:copper_dust", preInv.getCompound(0).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:copper_dust", preInv.getCompound(1).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:copper_plate", preInv.getCompound(2).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:coal_dust", preInv.getCompound(3).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:diamond_dust", preInv.getCompound(4).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:wood_dust", preInv.getCompound(5).orElseThrow().getStringOr("id", ""));
        assertEquals("enderio:powdered_ender_pearl", preInv.getCompound(6).orElseThrow().getStringOr("id", ""));

        // 2. Already-migrated world (0.80.x -> 0.80.4) with an existing direct-import receipt:
        //    DirectImportProfile must NOT re-trigger full retirement import (idempotent), while
        //    SavedMaterialStacks / live inventory & container conversion converts newly unified mod dusts cleanly.
        Path migratedWorld = tempDir.resolve("already-migrated");
        Files.createDirectories(migratedWorld);
        Files.writeString(migratedWorld.resolve("resourceunified-direct-import.json"), """
            {"profile": "example-pack", "status": "completed"}
            """);
        CompoundTag existingChest = new CompoundTag();
        existingChest.putString("id", "minecraft:chest");
        ListTag chestItems = new ListTag();
        chestItems.add(itemStack("rematter:copper_dust", 32));
        chestItems.add(itemStack("rematter:diamond_powder", 5));
        chestItems.add(itemStack("ftbic:copper_dust", 14));
        chestItems.add(itemStack("justdirethings:charcoal", 2));
        existingChest.put("Items", chestItems);
        ListTag blockEntities = new ListTag();
        blockEntities.add(existingChest);
        CompoundTag chunk = new CompoundTag();
        chunk.put("block_entities", blockEntities);

        assertTrue(MaterialNbt.rewrite(chunk, forwardItems, forwardBlocks, false, Set.of()));
        assertEquals("resourceunified:copper_dust", chestItems.getCompound(0).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:diamond_dust", chestItems.getCompound(1).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:copper_dust", chestItems.getCompound(2).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:charcoal_block", chestItems.getCompound(3).orElseThrow().getStringOr("id", ""));

        // Idempotent second pass makes zero further changes.
        assertFalse(MaterialNbt.rewrite(chunk, forwardItems, forwardBlocks, false, Set.of()));
    }

    private static CompoundTag itemStack(String id, int count) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", id);
        tag.putInt("count", count);
        return tag;
    }
}
