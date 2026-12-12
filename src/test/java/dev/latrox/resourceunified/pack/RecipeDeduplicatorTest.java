package dev.latrox.resourceunified.pack;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RecipeDeduplicatorTest {
    private static Identifier id(String raw) {
        return Identifier.parse(raw);
    }

    private static JsonElement json(String text) {
        return JsonParser.parseString(text);
    }

    private static final SelectionResolver.RegistryView STORAGE_VIEW = new SelectionResolver.RegistryView() {
        @Override public boolean isModLoaded(String modId) { return !modId.equals("absent"); }
        @Override public boolean itemExists(Identifier id) { return true; }
        @Override public List<Identifier> tagItems(Identifier tag) {
            return switch (tag.toString()) {
                case "c:dusts/salt" -> List.of(id("resourceunified:salt_dust"), id("mekanism:salt"));
                case "c:storage_blocks/salt" -> List.of(id("mekanism:block_salt"));
                default -> List.of();
            };
        }
        @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
            return ComponentGuard.CheckResult.OK;
        }
    };

    private static Map<Identifier, JsonElement> saltRecipes() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("resourceunified:materials/packing/salt_block_to_salt_dust"), json("""
            {"type":"minecraft:crafting_shapeless","ingredients":["mekanism:block_salt"],
             "result":{"id":"resourceunified:salt_dust","count":9}}
            """));
        recipes.put(id("mekanism:storage_blocks/salt"), json("""
            {"type":"minecraft:crafting_shaped","pattern":["##","##"],"key":{"#":"#c:dusts/salt"},
             "result":{"id":"mekanism:block_salt"}}
            """));
        recipes.put(id("resourceunified:retired_ato/crafting/salt/block_to_dust"), json("""
            {"type":"minecraft:crafting_shapeless","ingredients":["#c:storage_blocks/salt"],
             "result":{"id":"resourceunified:salt_dust","count":9}}
            """));
        return recipes;
    }

    @Test
    void reconcilesNativeAndCatalogueStorageWithoutRequiringDeduplication() {
        var recipes = saltRecipes();
        recipes.put(id("other:batch"), json("""
            {"type":"minecraft:crafting_shaped","pattern":["###","###","## "],"key":{"#":"#c:dusts/salt"},
             "result":{"id":"mekanism:block_salt","count":2}}
            """));
        recipes.put(id("other:unpack"), json("""
            {"type":"minecraft:crafting_shapeless","ingredients":["mekanism:block_salt"],
             "result":{"id":"resourceunified:salt_dust","count":4}}
            """));
        recipes.put(id("mekanism:enriching/salt"), json("""
            {"type":"mekanism:enriching","input":{"ingredient":"mekanism:block_salt","count":1},
             "output":{"id":"resourceunified:salt_dust","count":4}}
            """));
        recipes.put(id("other:inactive"), json("""
            {"type":"minecraft:crafting_shaped","pattern":["##","##"],"key":{"#":"#c:dusts/salt"},
             "neoforge:conditions":[{"type":"neoforge:mod_loaded","modid":"absent"}],
             "result":{"id":"mekanism:block_salt"}}
            """));
        var changed = RecipeDeduplicator.alignPackingRatios(recipes, STORAGE_VIEW, Set.of(), PackConfig.DEFAULT);
        assertEquals(Map.of(id("mekanism:storage_blocks/salt"), 9, id("other:batch"), 9, id("other:unpack"), 9), changed);
        for (String name : List.of("mekanism:storage_blocks/salt", "other:batch")) {
            var packed = recipes.get(id(name)).getAsJsonObject();
            assertEquals(json("[\"###\",\"###\",\"###\"]"), packed.get("pattern"));
            assertEquals("#c:dusts/salt", packed.getAsJsonObject("key").get("#").getAsString());
            assertFalse(packed.getAsJsonObject("result").has("count"));
        }
        assertEquals(9, recipes.get(id("other:unpack")).getAsJsonObject().getAsJsonObject("result").get("count").getAsInt());
        assertTrue(RecipeDeduplicator.alignPackingRatios(recipes, STORAGE_VIEW, Set.of(), PackConfig.DEFAULT).isEmpty());
    }

    @Test
    void protectedPackingCostLimitsBothUnpackingRoutes() {
        var recipes = saltRecipes();
        var changed = RecipeDeduplicator.alignPackingRatios(recipes, STORAGE_VIEW,
            Set.of(id("mekanism:storage_blocks/salt")), PackConfig.DEFAULT);
        assertEquals(Map.of(id("resourceunified:materials/packing/salt_block_to_salt_dust"), 4,
            id("resourceunified:retired_ato/crafting/salt/block_to_dust"), 4), changed);
        assertEquals(json("[\"##\",\"##\"]"), recipes.get(id("mekanism:storage_blocks/salt")).getAsJsonObject().get("pattern"));
    }

    @Test
    void prefersHigherNativeValueWithoutTouchingOtherMaterialsOrComponentOutputs() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("resourceunified:materials/packing/amber_block_to_amber_gem"), json("""
            {"type":"minecraft:crafting_shapeless","ingredients":["example:amber_block"],
             "result":{"id":"resourceunified:amber_gem","count":4}}
            """));
        recipes.put(id("example:packed_amber"), json("""
            {"type":"minecraft:crafting_shaped","pattern":["mmm","mmm","mmm"],
             "key":{"m":"resourceunified:amber_gem"},"result":{"id":"example:amber_block"}}
            """));
        recipes.put(id("example:custom_amber"), json("""
            {"type":"minecraft:crafting_shapeless","ingredients":["example:amber_block"],
             "result":{"id":"resourceunified:amber_gem","count":2,"components":{"example:special":true}}}
            """));
        recipes.put(id("example:other"), json("""
            {"type":"minecraft:crafting_shapeless","ingredients":["example:other_block"],
             "result":{"id":"resourceunified:amber_gem","count":5}}
            """));
        var changed = RecipeDeduplicator.alignPackingRatios(recipes, STORAGE_VIEW, Set.of(), PackConfig.DEFAULT);
        assertEquals(Map.of(id("resourceunified:materials/packing/amber_block_to_amber_gem"), 9), changed);
    }

    @Test
    void deduplicatesIdenticalShapedRecipesWithDifferentKeySymbolsAndPrefersResourceUnified() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("mekanism:storage_blocks/tin"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "category": "building",
              "pattern": ["###", "###", "###"],
              "key": {"#": "#c:ingots/tin"},
              "result": {"id": "resourceunified:tin_block", "count": 1}
            }
            """));
        recipes.put(id("energizedpower:crafting/tin_block"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "category": "misc",
              "group": "tin_blocks",
              "pattern": ["XXX", "XXX", "XXX"],
              "key": {"X": "#c:ingots/tin"},
              "result": {"id": "resourceunified:tin_block"}
            }
            """));
        recipes.put(id("resourceunified:packing/tin_ingot"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["AAA", "AAA", "AAA"],
              "key": {"A": "#c:ingots/tin"},
              "result": {"id": "resourceunified:tin_block"}
            }
            """));

        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("resourceunified:tin_block")), Set.of());

        assertEquals(1, recipes.size());
        assertTrue(recipes.containsKey(id("resourceunified:packing/tin_ingot")));
        assertEquals(Map.of(
            id("energizedpower:crafting/tin_block"), id("resourceunified:packing/tin_ingot"),
            id("mekanism:storage_blocks/tin"), id("resourceunified:packing/tin_ingot")
        ), removed);
    }

    @Test
    void deduplicatesShapelessRegardlessOfIngredientOrder() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("modb:bronze_blend"), json("""
            {
              "type": "minecraft:crafting_shapeless",
              "show_notification": false,
              "ingredients": ["#c:dusts/tin", "#c:dusts/copper", "#c:dusts/copper", "#c:dusts/copper"],
              "result": {"id": "resourceunified:bronze_dust", "count": 4}
            }
            """));
        recipes.put(id("moda:bronze_dust"), json("""
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["#c:dusts/copper", "#c:dusts/copper", "#c:dusts/tin", "#c:dusts/copper"],
              "result": {"id": "resourceunified:bronze_dust", "count": 4}
            }
            """));

        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("resourceunified:bronze_dust")), Set.of());

        assertEquals(Set.of(id("moda:bronze_dust")), recipes.keySet());
        assertEquals(Map.of(id("modb:bronze_blend"), id("moda:bronze_dust")), removed);
    }

    @Test
    void preservesCookingRecipesWithDifferentExperienceOrTimeAndDeduplicatesDefaults() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("moda:smelt_tin"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 0.7,
              "cookingtime": 200
            }
            """));
        recipes.put(id("modb:smelt_tin"), json("""
            {
              "type": "minecraft:smelting",
              "show_notification": false,
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 0.70
            }
            """));
        recipes.put(id("modc:fast_smelt_tin"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 0.7,
              "cookingtime": 100
            }
            """));
        recipes.put(id("modd:xp_smelt_tin"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 1.0,
              "cookingtime": 200
            }
            """));

        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("resourceunified:tin_ingot")), Set.of());

        assertEquals(Map.of(id("modb:smelt_tin"), id("moda:smelt_tin")), removed);
        assertEquals(Set.of(id("moda:smelt_tin"), id("modc:fast_smelt_tin"), id("modd:xp_smelt_tin")), recipes.keySet());
    }

    @Test
    void neverTouchesUnaffectedRecipesOrRecipesWithCustomFieldsOrDifferentConditions() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        // Unrelated vanilla-style duplicates must remain untouched.
        recipes.put(id("moda:unrelated"), json("""
            {"type": "minecraft:crafting_shapeless", "ingredients": ["minecraft:dirt"], "result": {"id": "minecraft:cobblestone"}}
            """));
        recipes.put(id("modb:unrelated"), json("""
            {"type": "minecraft:crafting_shapeless", "ingredients": ["minecraft:dirt"], "result": {"id": "minecraft:cobblestone"}}
            """));
        // Differing conditions must remain distinct.
        recipes.put(id("moda:cond_tin"), json("""
            {
              "type": "minecraft:blasting",
              "neoforge:conditions": [{"type": "neoforge:mod_loaded", "modid": "moda"}],
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"}
            }
            """));
        recipes.put(id("modb:cond_tin"), json("""
            {
              "type": "minecraft:blasting",
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"}
            }
            """));
        // Custom unknown top-level key must be preserved.
        recipes.put(id("moda:ext_tin"), json("""
            {
              "type": "minecraft:blasting",
              "custom_extension": true,
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"}
            }
            """));

        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("resourceunified:tin_ingot")), Set.of());

        assertTrue(removed.isEmpty());
        assertEquals(5, recipes.size());
    }

    @Test
    void preservesVanillaRecipesAsHighestPrioritySurvivor() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("resourceunified:iron_ingot"), json("""
            {"type": "minecraft:blasting", "ingredient": "#c:raw_materials/iron", "result": {"id": "minecraft:iron_ingot"}}
            """));
        recipes.put(id("minecraft:iron_ingot_from_blasting_raw_iron"), json("""
            {"type": "minecraft:blasting", "ingredient": "#c:raw_materials/iron", "result": {"id": "minecraft:iron_ingot"}}
            """));

        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("minecraft:iron_ingot")), Set.of());

        assertEquals(Set.of(id("minecraft:iron_ingot_from_blasting_raw_iron")), recipes.keySet());
        assertEquals(Map.of(id("resourceunified:iron_ingot"), id("minecraft:iron_ingot_from_blasting_raw_iron")), removed);
    }

    @Test
    void removesNarrowResourceUnifiedRecipesCoveredByBroaderArrayOrTagRecipes() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) {
                if (tagId.equals(id("c:storage_blocks/tin"))) {
                    return List.of(id("mekanism:block_tin"), id("resourceunified:tin_block"));
                }
                return List.of();
            }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };

        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("mekanism:processing/tin/ingot/from_raw_smelting"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": ["mekanism:raw_tin", "resourceunified:raw_tin"],
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 0.7,
              "cookingtime": 200
            }
            """));
        recipes.put(id("resourceunified:smelting/raw_tin"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "resourceunified:raw_tin",
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 0.7,
              "cookingtime": 200
            }
            """));
        recipes.put(id("resourceunified:smelting/raw_tin_high_xp"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "resourceunified:raw_tin",
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 1.2,
              "cookingtime": 200
            }
            """));
        recipes.put(id("mekanism:processing/tin/ingot/from_block"), json("""
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["#c:storage_blocks/tin"],
              "result": {"id": "resourceunified:tin_ingot", "count": 9}
            }
            """));
        recipes.put(id("resourceunified:unpacking/tin_block"), json("""
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["resourceunified:tin_block"],
              "result": {"id": "resourceunified:tin_ingot", "count": 9}
            }
            """));

        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("resourceunified:tin_ingot")), Set.of(), view);

        assertEquals(Map.of(
            id("resourceunified:smelting/raw_tin"), id("mekanism:processing/tin/ingot/from_raw_smelting"),
            id("resourceunified:unpacking/tin_block"), id("mekanism:processing/tin/ingot/from_block")
        ), removed);
        assertEquals(Set.of(
            id("mekanism:processing/tin/ingot/from_raw_smelting"),
            id("mekanism:processing/tin/ingot/from_block"),
            id("resourceunified:smelting/raw_tin_high_xp")
        ), recipes.keySet());
    }

    @Test
    void deduplicatesIdenticalMachineRecipesWhilePreservingDifferentEnergyOrByproducts() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("modb:crush_tin"), json("""
            {
              "type": "oritech:pulverizer",
              "time": 120,
              "itemInputs": ["#c:ingots/tin"],
              "itemResults": [{"id": "resourceunified:tin_dust", "count": 1}]
            }
            """));
        recipes.put(id("moda:crush_tin"), json("""
            {
              "type": "oritech:pulverizer",
              "time": 120,
              "itemInputs": ["#c:ingots/tin"],
              "itemResults": [{"id": "resourceunified:tin_dust", "count": 1}]
            }
            """));
        recipes.put(id("modc:fast_crush_tin"), json("""
            {
              "type": "oritech:pulverizer",
              "time": 60,
              "itemInputs": ["#c:ingots/tin"],
              "itemResults": [{"id": "resourceunified:tin_dust", "count": 1}]
            }
            """));

        var adapters = PackGameplayHooks.effectiveRecipeAdapters(PackConfig.DEFAULT);
        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("resourceunified:tin_dust")), Set.of(), null, adapters);

        assertEquals(Map.of(id("modb:crush_tin"), id("moda:crush_tin")), removed);
        assertEquals(Set.of(id("moda:crush_tin"), id("modc:fast_crush_tin")), recipes.keySet());
    }

    @Test
    void deduplicatesEquivalentTagRecipesLoadedConditionsAndCoveredSingleItemPacking() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) {
                return modId.equals("infinity_nexus_mod") || modId.equals("ftbic");
            }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) {
                if (tagId.equals(id("c:ingots/aluminum")) || tagId.equals(id("pack:interchangeable/ingots/aluminum"))) {
                    return List.of(
                        id("ftbic:aluminum_ingot"),
                        id("infinity_nexus_mod:aluminum_ingot"),
                        id("resourceunified:aluminum_ingot"));
                }
                return List.of();
            }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };

        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("alltheores:crafting/aluminum/ingot_to_block"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["aaa", "aaa", "aaa"],
              "key": {"a": "#c:ingots/aluminum"},
              "result": {"id": "resourceunified:aluminum_block"}
            }
            """));
        recipes.put(id("infinity_nexus_mod:aluminum_block_from_ingot"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "neoforge:conditions": [{"type": "neoforge:mod_loaded", "modid": "infinity_nexus_mod"}],
              "pattern": ["###", "###", "###"],
              "key": {"#": "#pack:interchangeable/ingots/aluminum"},
              "result": {"id": "resourceunified:aluminum_block"}
            }
            """));
        recipes.put(id("resourceunified:materials/packing/aluminum_ingot_to_aluminum_block"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["mmm", "mmm", "mmm"],
              "key": {"m": "resourceunified:aluminum_ingot"},
              "result": {"id": "resourceunified:aluminum_block"}
            }
            """));
        // Inactive mod_loaded recipe must be ignored and never delete live ones.
        recipes.put(id("minecraft:inactive_aluminum_block"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "neoforge:conditions": [{"type": "neoforge:mod_loaded", "modid": "unloaded_mod"}],
              "pattern": ["###", "###", "###"],
              "key": {"#": "#c:ingots/aluminum"},
              "result": {"id": "resourceunified:aluminum_block"}
            }
            """));

        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("resourceunified:aluminum_block")), Set.of(), view);

        assertEquals(Map.of(
            id("infinity_nexus_mod:aluminum_block_from_ingot"), id("alltheores:crafting/aluminum/ingot_to_block"),
            id("resourceunified:materials/packing/aluminum_ingot_to_aluminum_block"), id("alltheores:crafting/aluminum/ingot_to_block")
        ), removed);
        assertEquals(Set.of(
            id("alltheores:crafting/aluminum/ingot_to_block"),
            id("minecraft:inactive_aluminum_block")
        ), recipes.keySet());
    }

    @Test
    void preservesWeightedMinerRecipesAndCustomUnverifiedConditionsAndProtectedMods() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return modId.equals("enderio") || modId.equals("occultism"); }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) {
                if (tagId.equals(id("c:ingots/aluminum"))) {
                    return List.of(id("resourceunified:aluminum_ingot"));
                }
                return List.of();
            }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };

        PackConfig cfg = PackConfig.parse("""
            {"schema_version": 1, "protected_mods": ["protectedmod"]}
            """, "test", Set.of());

        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
            // Weighted miners must never be deduplicated.
            recipes.put(id("occultism:miners/iron/cinnabar_a"), json("""
                {
                  "type": "occultism:miner",
                  "ingredient": "#occultism:miners/iron",
                  "result": {"type": "occultism:weighted_item", "stack": {"id": "resourceunified:cinnabar_ore"}, "weight": 230}
                }
                """));
            recipes.put(id("occultism:miners/iron/cinnabar_b"), json("""
                {
                  "type": "occultism:miner",
                  "ingredient": "#occultism:miners/iron",
                  "result": {"type": "occultism:weighted_item", "stack": {"id": "resourceunified:cinnabar_ore"}, "weight": 230}
                }
                """));
            // Machine recipes with implicit count:1 and loaded mod_loaded deduplicate cleanly.
            recipes.put(id("alltheores:sag_milling/aluminum/ingot"), json("""
                {
                  "type": "enderio:sag_milling",
                  "neoforge:conditions": [{"type": "neoforge:mod_loaded", "modid": "enderio"}],
                  "bonus": "none",
                  "energy": 2400,
                  "input": "#c:ingots/aluminum",
                  "outputs": [{"item": {"id": "resourceunified:aluminum_dust"}}]
                }
                """));
            recipes.put(id("jaopca:enderio.material_to_dust.aluminum"), json("""
                {
                  "type": "enderio:sag_milling",
                  "neoforge:conditions": [{"type": "neoforge:mod_loaded", "modid": "enderio"}],
                  "bonus": "none",
                  "energy": 2400,
                  "input": "#c:ingots/aluminum",
                  "outputs": [{"item": {"id": "resourceunified:aluminum_dust", "count": 1}}]
                }
                """));
            // Custom unverified condition stays distinct and cannot delete unconditional recipes.
            recipes.put(id("ftbic:custom_toggled"), json("""
                {
                  "type": "enderio:sag_milling",
                  "neoforge:conditions": [{"type": "ftbic:recipe_toggle", "option": "test"}],
                  "bonus": "none",
                  "energy": 2400,
                  "input": "#c:ingots/aluminum",
                  "outputs": [{"item": {"id": "resourceunified:aluminum_dust"}}]
                }
                """));
            // Protected mod recipe is never removed.
            recipes.put(id("protectedmod:sag_milling/aluminum"), json("""
                {
                  "type": "enderio:sag_milling",
                  "bonus": "none",
                  "energy": 2400,
                  "input": "#c:ingots/aluminum",
                  "outputs": [{"item": {"id": "resourceunified:aluminum_dust"}}]
                }
                """));

            var adapters = PackGameplayHooks.effectiveRecipeAdapters(PackConfig.DEFAULT);
            Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
                recipes,
                Set.of(id("resourceunified:cinnabar_ore"), id("resourceunified:aluminum_dust")),
                Set.of(),
                view,
                adapters,
                Set.of(),
                cfg);

            assertTrue(recipes.containsKey(id("occultism:miners/iron/cinnabar_a")));
            assertTrue(recipes.containsKey(id("occultism:miners/iron/cinnabar_b")));
            assertTrue(recipes.containsKey(id("protectedmod:sag_milling/aluminum")));
            assertTrue(recipes.containsKey(id("ftbic:custom_toggled")));
            assertEquals(Set.of(
                id("alltheores:sag_milling/aluminum/ingot"),
                id("jaopca:enderio.material_to_dust.aluminum")
            ), removed.keySet());
    }

    @Test
    void prefersReferencedOrConfiguredProtectedRecipesAsSurvivorsAndPreservesCoveredReferences() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) {
                if (tagId.equals(id("c:storage_blocks/steel"))) {
                    return List.of(id("mekanism:block_steel"), id("resourceunified:steel_block"));
                }
                if (tagId.equals(id("c:ores/zinc"))) {
                    return List.of(id("hextale:sphalerite_ore"), id("resourceunified:zinc_ore"));
                }
                return List.of();
            }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };

        PackConfig cfg = PackConfig.parse("""
            {"schema_version": 1, "protected_recipes": ["botania:blaze_block"]}
            """, "test", Set.of());

        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
            // Exact duplicate where Mekanism recipe is referenced by a questbook: Mekanism wins, AllTheOres removed.
            recipes.put(id("alltheores:crafting/steel/block_to_ingot"), json("""
                {
                  "type": "minecraft:crafting_shapeless",
                  "ingredients": ["#c:storage_blocks/steel"],
                  "result": {"id": "resourceunified:steel_ingot", "count": 9}
                }
                """));
            recipes.put(id("mekanism:processing/steel/ingot/from_block"), json("""
                {
                  "type": "minecraft:crafting_shapeless",
                  "ingredients": ["#c:storage_blocks/steel"],
                  "result": {"id": "resourceunified:steel_ingot", "count": 9}
                }
                """));
            // Exact duplicate where Botania recipe is protected via pack.json: Botania beats resourceunified.
            recipes.put(id("resourceunified:materials/packing/blaze_rod_to_blaze_rod_block"), json("""
                {
                  "type": "minecraft:crafting_shaped",
                  "pattern": ["###", "###", "###"],
                  "key": {"#": "minecraft:blaze_rod"},
                  "result": {"id": "botania:blaze_block"}
                }
                """));
            recipes.put(id("botania:blaze_block"), json("""
                {
                  "type": "minecraft:crafting_shaped",
                  "pattern": ["RRR", "RRR", "RRR"],
                  "key": {"R": "minecraft:blaze_rod"},
                  "result": {"id": "botania:blaze_block"}
                }
                """));
            // Narrow single-ore smelting recipe referenced by a Patchouli guidebook must not be eliminated by tag recipe.
            recipes.put(id("alltheores:smelting/zinc/ore_from_smelting"), json("""
                {
                  "type": "minecraft:smelting",
                  "ingredient": "#c:ores/zinc",
                  "result": {"id": "resourceunified:zinc_ingot"},
                  "experience": 0.7,
                  "cookingtime": 200
                }
                """));
            recipes.put(id("hextale:zinc_ingot_from_smelting_sphalerite_ore"), json("""
                {
                  "type": "minecraft:smelting",
                  "ingredient": "hextale:sphalerite_ore",
                  "result": {"id": "resourceunified:zinc_ingot"},
                  "experience": 0.7,
                  "cookingtime": 200
                }
                """));

            Set<Identifier> referenced = Set.of(
                id("mekanism:processing/steel/ingot/from_block"),
                id("hextale:zinc_ingot_from_smelting_sphalerite_ore"));

            Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
                recipes,
                Set.of(id("resourceunified:steel_ingot"), id("botania:blaze_block"), id("resourceunified:zinc_ingot")),
                Set.of(),
                view,
                null,
                referenced,
                cfg);

            assertEquals(Map.of(
                id("alltheores:crafting/steel/block_to_ingot"), id("mekanism:processing/steel/ingot/from_block"),
                id("resourceunified:materials/packing/blaze_rod_to_blaze_rod_block"), id("botania:blaze_block")
            ), removed);
            assertEquals(Set.of(
                id("mekanism:processing/steel/ingot/from_block"),
                id("botania:blaze_block"),
                id("alltheores:smelting/zinc/ore_from_smelting"),
                id("hextale:zinc_ingot_from_smelting_sphalerite_ore")
            ), recipes.keySet());
    }

    @Test
    void preservesDistinctMultiInputRatiosOrderedSlotsFluidConditionsAndGenuineVanillaRecipes() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) {
                if (tagId.equals(id("c:ingots/copper"))) return List.of(id("minecraft:copper_ingot"));
                if (tagId.equals(id("c:ingots/tin"))) return List.of(id("resourceunified:tin_ingot"));
                if (tagId.equals(id("c:ores/quartz"))) return List.of(id("minecraft:nether_quartz_ore"), id("resourceunified:quartz_ore"));
                if (tagId.equals(id("c:ingots/aluminum"))) return List.of(id("ftbic:aluminum_ingot"), id("resourceunified:aluminum_ingot"));
                return List.of();
            }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };

        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        // Distinct mixing ratios (3:1 vs 1:2) must NEVER collapse into one recipe.
        recipes.put(id("create:mixing/bronze_3_to_1"), json("""
            {
              "type": "create:mixing",
              "ingredients": ["#c:ingots/copper", "#c:ingots/copper", "#c:ingots/copper", "#c:ingots/tin"],
              "results": [{"id": "resourceunified:bronze_ingot", "count": 4}]
            }
            """));
        recipes.put(id("create:mixing/bronze_1_to_2"), json("""
            {
              "type": "create:mixing",
              "ingredients": ["#c:ingots/copper", "#c:ingots/tin", "#c:ingots/tin"],
              "results": [{"id": "resourceunified:bronze_ingot", "count": 4}]
            }
            """));
        // Ordered deploying slots [A, B] vs [B, A] must stay distinct.
        recipes.put(id("create:deploying/order_ab"), json("""
            {
              "type": "create:deploying",
              "ingredients": ["#c:ingots/copper", "#c:ingots/tin"],
              "results": [{"id": "resourceunified:bronze_ingot"}]
            }
            """));
        recipes.put(id("create:deploying/order_ba"), json("""
            {
              "type": "create:deploying",
              "ingredients": ["#c:ingots/tin", "#c:ingots/copper"],
              "results": [{"id": "resourceunified:bronze_ingot"}]
            }
            """));
        // Non-item registry neoforge:tag_empty must be treated as UNKNOWN, never falsely TRUE/FALSE.
        recipes.put(id("moda:fluid_gated_smelt"), json("""
            {
              "type": "minecraft:smelting",
              "neoforge:conditions": [{"type": "neoforge:tag_empty", "registry": "minecraft:fluid", "tag": "c:molten_tin"}],
              "ingredient": "#c:ingots/tin",
              "result": {"id": "resourceunified:tin_ingot"}
            }
            """));
        recipes.put(id("modb:unconditional_smelt"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "#c:ingots/tin",
              "result": {"id": "resourceunified:tin_ingot"}
            }
            """));
        // Genuine vanilla recipe (minecraft:* id AND minecraft:* output) stays protected in covered pass.
        recipes.put(id("minecraft:quartz"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "minecraft:nether_quartz_ore",
              "result": {"id": "minecraft:quartz"},
              "experience": 0.2,
              "cookingtime": 200
            }
            """));
        recipes.put(id("thaumaturge:quartz_from_ore"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "#c:ores/quartz",
              "result": {"id": "minecraft:quartz"},
              "experience": 0.2,
              "cookingtime": 200
            }
            """));
        // Mod-injected minecraft:* recipe with non-vanilla output (e.g. aluminum) still deduplicates cleanly.
        recipes.put(id("minecraft:aluminum_block"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["###", "###", "###"],
              "key": {"#": "ftbic:aluminum_ingot"},
              "result": {"id": "resourceunified:aluminum_block"}
            }
            """));
        recipes.put(id("alltheores:crafting/aluminum/ingot_to_block"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["###", "###", "###"],
              "key": {"#": "#c:ingots/aluminum"},
              "result": {"id": "resourceunified:aluminum_block"}
            }
            """));

        var adapters = PackGameplayHooks.effectiveRecipeAdapters(PackConfig.DEFAULT);
        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes,
            Set.of(
                id("resourceunified:bronze_ingot"),
                id("resourceunified:tin_ingot"),
                id("minecraft:quartz"),
                id("resourceunified:aluminum_block")),
            Set.of(),
            view,
            adapters,
            Set.of());

        assertTrue(recipes.containsKey(id("create:mixing/bronze_3_to_1")));
        assertTrue(recipes.containsKey(id("create:mixing/bronze_1_to_2")));
        assertTrue(recipes.containsKey(id("create:deploying/order_ab")));
        assertTrue(recipes.containsKey(id("create:deploying/order_ba")));
        assertTrue(recipes.containsKey(id("moda:fluid_gated_smelt")));
        assertTrue(recipes.containsKey(id("modb:unconditional_smelt")));
        assertTrue(recipes.containsKey(id("minecraft:quartz")));
        assertTrue(recipes.containsKey(id("thaumaturge:quartz_from_ore")));
        assertEquals(Map.of(id("minecraft:aluminum_block"), id("alltheores:crafting/aluminum/ingot_to_block")), removed);
    }

    @Test
    void normalizesImplicitMinecraftNamespaceInResultId() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("moda:ingot_a"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "othermod:raw_iron_chunk",
              "result": {"id": "iron_ingot"},
              "experience": 0.7,
              "cookingtime": 200
            }
            """));
        recipes.put(id("modb:ingot_b"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "othermod:raw_iron_chunk",
              "result": {"id": "minecraft:iron_ingot"},
              "experience": 0.7,
              "cookingtime": 200
            }
            """));
        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes,
            Set.of(id("minecraft:iron_ingot")),
            Set.of(),
            null,
            null,
            Set.of(),
            PackConfig.DEFAULT);
        assertEquals(Map.of(id("modb:ingot_b"), id("moda:ingot_a")), removed);
    }

    @Test
    void evaluatesNeoForgeAlwaysAndNeverConditionsCorrectly() {
        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("moda:smelt_tin_always"), json("""
            {
              "neoforge:conditions": [{"type": "neoforge:always"}],
              "type": "minecraft:smelting",
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 0.7,
              "cookingtime": 200
            }
            """));
        recipes.put(id("modb:smelt_tin_plain"), json("""
            {
              "type": "minecraft:smelting",
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 0.7,
              "cookingtime": 200
            }
            """));
        recipes.put(id("resourceunified:disabled_smelt"), json("""
            {
              "neoforge:conditions": [{"type": "neoforge:never"}],
              "type": "minecraft:smelting",
              "ingredient": "#c:raw_materials/tin",
              "result": {"id": "resourceunified:tin_ingot"},
              "experience": 0.7,
              "cookingtime": 200
            }
            """));

        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) { return List.of(); }
            @Override public int maxStackSize(Identifier id) { return 64; }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };

        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("resourceunified:tin_ingot")), Set.of(), view, Map.of(), Set.of());

        // "neoforge:always" matches unconditional and deduplicates (keeping the raw unconditional recipe);
        // "neoforge:never" stays inactive and never eats live recipes.
        assertEquals(Map.of(id("moda:smelt_tin_always"), id("modb:smelt_tin_plain")), removed);
        assertTrue(recipes.containsKey(id("modb:smelt_tin_plain")));
        assertTrue(recipes.containsKey(id("resourceunified:disabled_smelt")));
    }

    @Test
    void deduplicatesShapedRecipeCoveredByUnconditionalShapelessWithEqualOrBroaderIngredients() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) {
                if (tagId.equals(id("c:dusts/copper"))) {
                    return List.of(id("resourceunified:copper_dust"), id("mekanism:dust_copper"));
                }
                if (tagId.equals(id("pack:interchangeable/dusts/copper"))) {
                    return List.of(id("resourceunified:copper_dust"), id("mekanism:dust_copper"), id("ftbic:copper_dust"));
                }
                if (tagId.equals(id("c:dusts/tin"))) {
                    return List.of(id("resourceunified:tin_dust"), id("mekanism:dust_tin"));
                }
                return List.of();
            }
            @Override public int maxStackSize(Identifier id) { return 64; }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };

        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        recipes.put(id("pack:alloy_blending/bronze"), json("""
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": [
                "#pack:interchangeable/dusts/copper",
                "#pack:interchangeable/dusts/copper",
                "#pack:interchangeable/dusts/copper",
                "#c:dusts/tin"
              ],
              "result": {"id": "resourceunified:bronze_dust", "count": 4}
            }
            """));
        recipes.put(id("ftbic:shaped/bronze_dust"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["CC", "CT"],
              "key": {"C": "#c:dusts/copper", "T": "#c:dusts/tin"},
              "result": {"id": "resourceunified:bronze_dust", "count": 4}
            }
            """));
        // Protected shaped recipe (distinct pattern so pass-1 does not collapse ftbic into it) must survive.
        recipes.put(id("protectedmod:shaped/bronze_dust"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["TC", "CC"],
              "key": {"C": "#c:dusts/copper", "T": "#c:dusts/tin"},
              "result": {"id": "resourceunified:bronze_dust", "count": 4}
            }
            """));
        // Different output count must never be removed.
        recipes.put(id("other:shaped/bronze_dust_two"), json("""
            {
              "type": "minecraft:crafting_shaped",
              "pattern": ["CC", "CT"],
              "key": {"C": "#c:dusts/copper", "T": "#c:dusts/tin"},
              "result": {"id": "resourceunified:bronze_dust", "count": 2}
            }
            """));

        PackConfig cfg = PackConfig.parse("""
            {"schema_version": 1, "protected_mods": ["protectedmod"]}
            """, "shaped-vs-shapeless", Set.of());

        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes, Set.of(id("resourceunified:bronze_dust")), Set.of(), view, Map.of(), Set.of(), cfg);

        assertEquals(Map.of(id("ftbic:shaped/bronze_dust"), id("pack:alloy_blending/bronze")), removed);
        assertTrue(recipes.containsKey(id("pack:alloy_blending/bronze")));
        assertTrue(recipes.containsKey(id("protectedmod:shaped/bronze_dust")));
        assertTrue(recipes.containsKey(id("other:shaped/bronze_dust_two")));
    }

    @Test
    void evaluatesNeoForgeRegisteredConditionForMachineDeduplicationAndInactiveCompatRecipes() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) {
                return id.equals(id("resourceunified:diamond_dust")) || id.equals(id("resourceunified:emerald_dust"));
            }
            @Override public Boolean isRegistered(Identifier registryId, Identifier valueId) {
                if (registryId.equals(id("minecraft:item"))) {
                    return itemExists(valueId);
                }
                if (registryId.equals(id("minecraft:recipe_serializer"))) {
                    return valueId.equals(id("ftbic:macerating")) || valueId.equals(id("oritech:pulverizer"));
                }
                return null;
            }
            @Override public List<Identifier> tagItems(Identifier tagId) {
                if (tagId.equals(id("c:gems/emerald"))) {
                    return List.of(id("minecraft:emerald"));
                }
                return List.of();
            }
            @Override public int maxStackSize(Identifier id) { return 64; }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };

        Map<Identifier, JsonElement> recipes = new LinkedHashMap<>();
        // Native unconditional machine recipe
        recipes.put(id("ftbic:macerating/emerald_to_dust"), json("""
            {
              "type": "ftbic:macerating",
              "inputs": [{"ingredient": "#c:gems/emerald"}],
              "outputs": [{"item": {"id": "resourceunified:emerald_dust", "count": 1}}]
            }
            """));
        // Compat machine recipe guarded by mod_loaded + neoforge:registered(recipe_serializer)
        recipes.put(id("rematter:compat/ftbic/macerating/emerald"), json("""
            {
              "neoforge:conditions": [
                {"type": "neoforge:mod_loaded", "modid": "ftbic"},
                {"type": "neoforge:registered", "registry": "minecraft:recipe_serializer", "value": "ftbic:macerating"}
              ],
              "type": "ftbic:macerating",
              "inputs": [{"ingredient": "minecraft:emerald"}],
              "outputs": [{"item": {"id": "resourceunified:emerald_dust", "count": 1}}]
            }
            """));
        // Inactive compat recipe guarded by not(registered(resourceunified:diamond_dust))
        recipes.put(id("rematter:compat/oritech/pulverizer/diamond"), json("""
            {
              "neoforge:conditions": [
                {"type": "neoforge:mod_loaded", "modid": "oritech"},
                {"type": "neoforge:not", "value": {"type": "neoforge:registered", "registry": "minecraft:item", "value": "resourceunified:diamond_dust"}}
              ],
              "type": "oritech:pulverizer",
              "itemInputs": ["minecraft:diamond"],
              "itemResults": [{"id": "resourceunified:diamond_dust", "count": 1}],
              "time": 100
            }
            """));
        recipes.put(id("oritech:pulverizer/diamond_dust"), json("""
            {
              "type": "oritech:pulverizer",
              "itemInputs": ["minecraft:diamond"],
              "itemResults": [{"id": "resourceunified:diamond_dust", "count": 1}],
              "time": 100
            }
            """));

        var adapters = PackGameplayHooks.effectiveRecipeAdapters(PackConfig.DEFAULT);
        Map<Identifier, Identifier> removed = RecipeDeduplicator.deduplicate(
            recipes,
            Set.of(id("resourceunified:emerald_dust"), id("resourceunified:diamond_dust")),
            Set.of(), view, adapters, Set.of(), PackConfig.DEFAULT);

        assertEquals(Map.of(id("rematter:compat/ftbic/macerating/emerald"), id("ftbic:macerating/emerald_to_dust")), removed);
        assertTrue(recipes.containsKey(id("ftbic:macerating/emerald_to_dust")));
        // Inactive compat recipe never removes the live oritech recipe
        assertTrue(recipes.containsKey(id("oritech:pulverizer/diamond_dust")));
    }
}
