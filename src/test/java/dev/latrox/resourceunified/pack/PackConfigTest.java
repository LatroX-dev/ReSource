package dev.latrox.resourceunified.pack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class PackConfigTest {
    @Test
    void defaultConfigProtectsOnlyVanillaAndEnablesStandardUsesAndEmiDefaults() {
        assertTrue(PackConfig.DEFAULT.isDefault());
        assertTrue(PackConfig.DEFAULT.isProtectedMod("minecraft"));
        assertFalse(PackConfig.DEFAULT.isProtectedMod("rematter"));
        assertFalse(PackConfig.DEFAULT.isProtectedMod("mekanism"));
        assertEquals(Set.of(
            PackConfig.GameplayUse.RECIPES,
            PackConfig.GameplayUse.LOOT,
            PackConfig.GameplayUse.PICKUP,
            PackConfig.GameplayUse.INVENTORY
        ), PackConfig.DEFAULT.defaults().uses());
        assertEquals(PackConfig.UnificationMode.AUTO_WITH_OVERRIDES, PackConfig.DEFAULT.unificationMode());
        assertTrue(PackConfig.DEFAULT.defaults().deduplicateRecipes());
        assertTrue(PackConfig.DEFAULT.emi().hideReplacedItems());
        assertTrue(PackConfig.DEFAULT.emi().canonicalizeSlots());
        assertTrue(PackConfig.DEFAULT.emi().searchAliases());
        assertTrue(PackConfig.DEFAULT.emi().worldgenPages());
    }

    @Test
    void customProtectedModsAndEmptyListOverrideDefaults() {
        String custom = """
            {
              "schema_version": 1,
              "profile_id": "custom-pack",
              "protected_mods": ["create", "thermal"]
            }
            """;
        PackConfig cfg = PackConfig.parse(custom, "test-custom", Set.of());
        assertTrue(cfg.isProtectedMod("minecraft"));
        assertTrue(cfg.isProtectedMod("create"));
        assertTrue(cfg.isProtectedMod("thermal"));
        assertFalse(cfg.isProtectedMod("rematter"));

        String empty = """
            {
              "schema_version": 1,
              "protected_mods": []
            }
            """;
        PackConfig emptyCfg = PackConfig.parse(empty, "test-empty", Set.of());
        assertTrue(emptyCfg.isProtectedMod("minecraft"));
        assertFalse(emptyCfg.isProtectedMod("rematter"));
    }

    @Test
    void rejectingSelfInProtectedMods() {
        String invalid = """
            {
              "schema_version": 1,
              "protected_mods": ["resourceunified"]
            }
            """;
        PackValidationException ex = assertThrows(PackValidationException.class,
            () -> PackConfig.parse(invalid, "test-invalid", Set.of()));
        assertTrue(ex.diagnostics().stream().anyMatch(msg -> msg.contains("resourceunified")));
    }

    @Test
    void deduplicateAffectsFingerprintWhileEmiOptionsRemainClientOnly() {
        String minimal = """
            {
              "schema_version": 1,
              "profile_id": "fp-check"
            }
            """;
        String explicitDefaults = """
            {
              "schema_version": 1,
              "profile_id": "fp-check",
              "protected_mods": [],
              "emi": {
                "hide_replaced_items": true,
                "canonicalize_slots": true
              },
              "defaults": {
                "deduplicate_recipes": true
              }
            }
            """;
        String nonDefault = """
            {
              "schema_version": 1,
              "profile_id": "fp-check",
              "emi": {
                "hide_replaced_items": true,
                "canonicalize_slots": false
              },
              "defaults": {
                "deduplicate_recipes": false
              }
            }
            """;
        PackConfig a = PackConfig.parse(minimal, "minimal", Set.of());
        PackConfig b = PackConfig.parse(explicitDefaults, "explicit-defaults", Set.of());
        PackConfig c = PackConfig.parse(nonDefault, "non-default", Set.of());

        assertEquals(a.identity().configFingerprint(), b.identity().configFingerprint());
        assertNotEquals(a.identity().configFingerprint(), c.identity().configFingerprint());
        assertEquals(a.identity().registryFingerprint(), c.identity().registryFingerprint());
        assertFalse(c.defaults().deduplicateRecipes());
        assertTrue(c.emi().hideReplacedItems());
        assertFalse(c.emi().canonicalizeSlots());
    }

    @Test
    void cobaltExamplePackParsesCleanly() throws Exception {
        Path cobalt = Path.of("examples/independent-cobalt-pack/config/resourceunified/pack.json");
        String json = Files.readString(cobalt);
        PackConfig cfg = PackConfig.parse(json, cobalt.toString(), Set.of("tin_ingot", "tin_ore"));
        assertEquals("independent-cobalt-example", cfg.profileId());
        assertEquals(1, cfg.materials().size());
        assertEquals("cobalt", cfg.materials().getFirst().id());
        assertEquals(5, cfg.selections().size());
        assertTrue(cfg.defaults().deduplicateRecipes());
        assertTrue(cfg.emi().hideReplacedItems());
    }

    @Test
    void customRecipeAdaptersSupportInputAndOutputPathsAndRejectEmptyAdapters() {
        String valid = """
            {
              "schema_version": 1,
              "profile_id": "adapter-check",
              "recipe_adapters": [
                {
                  "recipe_type": "custommod:foundry",
                  "item_result_paths": ["outputs[].item"],
                  "ingredient_paths": ["catalysts[]"],
                  "counted_ingredient_paths": ["inputs[]"]
                },
                {
                  "recipe_type": "custommod:generator",
                  "ingredient_paths": ["fuel"]
                }
              ]
            }
            """;
        PackConfig cfg = PackConfig.parse(valid, "adapter-valid", Set.of());
        assertEquals(2, cfg.recipeAdapters().size());
        var foundry = cfg.recipeAdapters().get(0);
        assertEquals("custommod:foundry", foundry.recipeType().toString());
        assertEquals(java.util.List.of("outputs[].item"), foundry.itemResultPaths());
        assertEquals(java.util.List.of("catalysts[]"), foundry.ingredientPaths());
        assertEquals(java.util.List.of("inputs[]"), foundry.countedIngredientPaths());
        var gen = cfg.recipeAdapters().get(1);
        assertTrue(gen.itemResultPaths().isEmpty());
        assertEquals(java.util.List.of("fuel"), gen.ingredientPaths());

        String invalid = """
            {
              "schema_version": 1,
              "recipe_adapters": [
                {"recipe_type": "custommod:empty"}
              ]
            }
            """;
        assertThrows(PackValidationException.class, () -> PackConfig.parse(invalid, "adapter-empty", Set.of()));
    }

    @Test
    void unificationModeEmiTogglesAndDatapackAdaptersParseCleanly() {
        PackConfig explicit = PackConfig.parse("""
            {
              "schema_version": 1,
              "profile_id": "mode-test",
              "unification_mode": "explicit_only",
              "emi": {
                "hide_replaced_items": true,
                "canonicalize_slots": true,
                "search_aliases": false,
                "worldgen_pages": false
              }
            }
            """, "mode-test", Set.of());
        assertEquals(PackConfig.UnificationMode.EXPLICIT_ONLY, explicit.unificationMode());
        assertFalse(explicit.emi().searchAliases());
        assertFalse(explicit.emi().worldgenPages());

        var warnings = new java.util.ArrayList<String>();
        var single = PackConfig.parseDatapackRecipeAdapters("""
            {
              "recipe_type": "modpack:smelter",
              "item_result_paths": ["output"],
              "ingredient_paths": ["inputs[]"]
            }
            """, "test:single.json", warnings);
        assertTrue(warnings.isEmpty(), warnings.toString());
        assertEquals(1, single.size());
        assertEquals("modpack:smelter", single.getFirst().recipeType().toString());

        var batch = PackConfig.parseDatapackRecipeAdapters("""
            {
              "adapters": [
                {"recipe_type": "modpack:press", "item_result_paths": ["result"]},
                {"recipe_type": "modpack:mill", "counted_ingredient_paths": ["inputs[]"]}
              ]
            }
            """, "test:batch.json", warnings);
        assertTrue(warnings.isEmpty(), warnings.toString());
        assertEquals(2, batch.size());
    }

    @Test
    void unifySingleProviderOresAndNonDestructiveUiSavePreservePackFields(@TempDir Path tempDir) throws Exception {
        assertFalse(PackConfig.DEFAULT.unifySingleProviderOres());
        PackConfig withSingle = PackConfig.parse("""
            {"schema_version": 1, "unify_single_provider_ores": true}
            """, "single-ores", Set.of());
        assertTrue(withSingle.unifySingleProviderOres());

        Path configFile = tempDir.resolve("pack.json");
        Files.writeString(configFile, """
            {
              "schema_version": 1,
              "profile_id": "my-modpack",
              "protected_mods": ["create"],
              "materials": [
                {"id": "mythril", "forms": ["ingot", "ore"]}
              ],
              "selections": [
                {"material": "tin", "form": "ingot", "supplier_preference": ["mekanism", "resourceunified"]}
              ],
              "recipe_adapters": [
                {"recipe_type": "custommod:mill", "item_result_paths": ["result"]}
              ]
            }
            """);

        PackConfig.saveUiOptions(
            configFile,
            PackConfig.UnificationMode.EXPLICIT_ONLY,
            true,
            false,
            new PackConfig.EmiOptions(true, false, false, true));

        PackConfig reloaded = PackConfig.load(configFile, true, Set.of(), null);
        assertEquals("my-modpack", reloaded.profileId());
        assertEquals(Set.of("create"), reloaded.protectedMods());
        assertEquals(1, reloaded.materials().size());
        assertEquals("mythril", reloaded.materials().getFirst().id());
        assertEquals(1, reloaded.selections().size());
        assertEquals(1, reloaded.recipeAdapters().size());
        assertEquals(PackConfig.UnificationMode.EXPLICIT_ONLY, reloaded.unificationMode());
        assertTrue(reloaded.unifySingleProviderOres());
        assertFalse(reloaded.defaults().deduplicateRecipes());
        assertTrue(reloaded.emi().hideReplacedItems());
        assertFalse(reloaded.emi().canonicalizeSlots());
        assertFalse(reloaded.emi().searchAliases());
        assertTrue(reloaded.emi().worldgenPages());
    }

    @Test
    void clientOnlyEmiTogglesAndFreshUiSaveNeverBreakMultiplayerIdentitySync(@TempDir Path tempDir) throws Exception {
        PackConfig strictServer = PackConfig.parse("""
            {
              "schema_version": 1,
              "profile_id": "strict-pack",
              "require_client_config_match": true
            }
            """, "server", Set.of());
        PackConfig clientWithLocalEmiToggles = PackConfig.parse("""
            {
              "schema_version": 1,
              "profile_id": "strict-pack",
              "require_client_config_match": true,
              "emi": {
                "hide_replaced_items": false,
                "canonicalize_slots": false,
                "search_aliases": false,
                "worldgen_pages": false
              }
            }
            """, "client", Set.of());
        assertEquals(strictServer.identity().configFingerprint(), clientWithLocalEmiToggles.identity().configFingerprint());
        assertTrue(PackIdentitySync.compare(
            PackIdentitySync.PackIdentityOfferPayload.fromSnapshot(strictServer.identity()),
            clientWithLocalEmiToggles.identity()).matched());

        // Saving UI options on a fresh default client must still connect cleanly to a default server.
        Path freshPack = tempDir.resolve("pack.json");
        PackConfig.saveUiOptions(
            freshPack,
            PackConfig.UnificationMode.AUTO_WITH_OVERRIDES,
            false,
            true,
            new PackConfig.EmiOptions(false, false, false, false));
        PackConfig freshClient = PackConfig.load(freshPack, true, Set.of(), null);
        assertEquals("default", freshClient.profileId());
        assertFalse(freshClient.requireClientConfigMatch());
        assertTrue(PackIdentitySync.compare(
            PackIdentitySync.PackIdentityOfferPayload.fromSnapshot(PackConfig.DEFAULT.identity()),
            freshClient.identity()).matched());
    }

    @Test
    void selectionResolverNeverRewritesProtectedModsOrVanillaItems() {
        PackConfig cfg = PackConfig.parse("""
            {
              "schema_version": 1,
              "protected_mods": ["protectedmod"],
              "selections": [
                {
                  "material": "quartz",
                  "form": "gem",
                  "supplier_preference": ["resourceunified"]
                }
              ]
            }
            """, "prot-sel", Set.of());
        var idVanilla = net.minecraft.resources.Identifier.parse("minecraft:quartz");
        var idProt = net.minecraft.resources.Identifier.parse("protectedmod:quartz");
        var idOther = net.minecraft.resources.Identifier.parse("othermod:quartz");
        var idRu = net.minecraft.resources.Identifier.parse("resourceunified:quartz_gem");
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(net.minecraft.resources.Identifier id) { return true; }
            @Override public java.util.List<net.minecraft.resources.Identifier> tagItems(net.minecraft.resources.Identifier tagId) {
                return java.util.List.of(idVanilla, idProt, idOther, idRu);
            }
            @Override public ComponentGuard.CheckResult checkPrototype(net.minecraft.resources.Identifier s, net.minecraft.resources.Identifier t, Set<net.minecraft.resources.Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };

        var snap = SelectionResolver.resolve(cfg, view);
        assertFalse(snap.recipeReplacements().containsKey(idVanilla));
        assertFalse(snap.recipeReplacements().containsKey(idProt));
        assertEquals(idRu, snap.recipeReplacements().get(idOther).targetId());
    }

    @Test
    void saveEmiOptionsPreservesServerConfigAndIdentitySyncMatrixRejectsMismatches(@TempDir Path tempDir) throws Exception {
        Path cfgFile = tempDir.resolve("pack.json");
        Files.writeString(cfgFile, """
            {
              "schema_version": 1,
              "profile_id": "mp-pack",
              "require_client_config_match": true,
              "unification_mode": "explicit_only",
              "unify_single_provider_ores": true,
              "defaults": {
                "deduplicate_recipes": false
              }
            }
            """);
        PackConfig before = PackConfig.load(cfgFile, true, Set.of(), null);
        PackConfig.saveEmiOptions(cfgFile, new PackConfig.EmiOptions(false, false, false, false));
        PackConfig after = PackConfig.load(cfgFile, true, Set.of(), null);

        assertEquals(before.identity().configFingerprint(), after.identity().configFingerprint());
        assertEquals(PackConfig.UnificationMode.EXPLICIT_ONLY, after.unificationMode());
        assertTrue(after.unifySingleProviderOres());
        assertFalse(after.defaults().deduplicateRecipes());
        assertFalse(after.emi().hideReplacedItems());

        // Strict server rejects different configFingerprint; non-strict allows config diff if registry matches.
        PackConfig differentServer = PackConfig.parse("""
            {"schema_version": 1, "profile_id": "mp-pack", "require_client_config_match": true, "unify_single_provider_ores": false}
            """, "srv", Set.of());
        assertFalse(PackIdentitySync.compare(
            PackIdentitySync.PackIdentityOfferPayload.fromSnapshot(differentServer.identity()),
            after.identity()).matched());

        PackConfig nonStrictServer = PackConfig.parse("""
            {"schema_version": 1, "profile_id": "mp-pack", "require_client_config_match": false, "unify_single_provider_ores": false}
            """, "srv-lax", Set.of());
        assertTrue(PackIdentitySync.compare(
            PackIdentitySync.PackIdentityOfferPayload.fromSnapshot(nonStrictServer.identity()),
            PackConfig.DEFAULT.identity()).matched());

        PackConfig differentRegistry = PackConfig.parse("""
            {"schema_version": 1, "profile_id": "mp-pack", "require_client_config_match": false, "materials": [{"id": "cobalt", "forms": ["ingot"]}]}
            """, "srv-reg", Set.of());
        assertFalse(PackIdentitySync.compare(
            PackIdentitySync.PackIdentityOfferPayload.fromSnapshot(differentRegistry.identity()),
            after.identity()).matched());
    }
}
