package dev.latrox.resourceunified.pack;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PackGameplayHooksTest {
    private static Identifier id(String raw) {
        return Identifier.parse(raw);
    }

    private static JsonObject obj(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static SelectionResolver.ReplacementTarget target(String ruleKey, String to) {
        return new SelectionResolver.ReplacementTarget(ruleKey, id(to), 64, Set.of(), Set.of(), Set.of());
    }

    @Test
    void builtInAdaptersRemainAvailableEvenWhenExplicitSelectionsExist() {
        String configJson = """
            {
              "schema_version": 1,
              "selections": [
                {
                  "material": "tin",
                  "form": "ingot",
                  "supplier_preference": ["resourceunified"]
                }
              ]
            }
            """;
        PackConfig cfg = PackConfig.parse(configJson, "test", Set.of());
        Map<Identifier, List<String>> adapters = PackGameplayHooks.effectiveRecipeAdapters(cfg);
        assertTrue(adapters.containsKey(id("mekanism:enriching")));
        assertTrue(adapters.containsKey(id("enderio:sag_milling")));
        assertTrue(adapters.containsKey(id("oritech:pulverizer")));
        assertTrue(adapters.containsKey(id("ftbic:macerating")));
        assertTrue(adapters.containsKey(id("occultism:crushing")));
        assertTrue(adapters.containsKey(id("occultism:miner")));
        assertTrue(adapters.containsKey(id("mekmm:stamper")));
        assertTrue(adapters.containsKey(id("infinity_nexus_mod:pressing")));
        assertTrue(adapters.containsKey(id("integrateddynamics:squeezer")));
        assertTrue(adapters.containsKey(id("create:crushing")));
        assertTrue(adapters.containsKey(id("ae2:inscriber")));
        assertTrue(adapters.containsKey(id("immersiveengineering:crusher")));
        assertTrue(adapters.containsKey(id("modern_industrialization:macerator")));
        assertTrue(adapters.containsKey(id("thermal:pulverizer")));
        assertTrue(adapters.containsKey(id("industrialforegoing:crusher")));
        assertTrue(adapters.containsKey(id("pneumaticcraft:pressure_chamber")));
    }

    @Test
    void rewritesOutputsAcrossSupportedMachineSerializers() {
        Map<Identifier, List<String>> adapters = PackGameplayHooks.effectiveRecipeAdapters(PackConfig.DEFAULT);
        Map<Identifier, SelectionResolver.ReplacementTarget> replacements = Map.of(
            id("oritech:nickel_dust"), target("automatic", "resourceunified:nickel_dust"),
            id("enderio:copper_alloy_ingot"), target("automatic", "resourceunified:bronze_ingot"),
            id("ftbic:tin_plate"), target("automatic", "resourceunified:tin_plate"),
            id("occultism:silver_dust"), target("automatic", "resourceunified:silver_dust"),
            id("mekanism:tin_ore"), target("automatic", "resourceunified:tin_ore"),
            id("infinity_nexus_mod:tin_ingot"), target("automatic", "resourceunified:tin_ingot")
        );

        JsonObject oritech = obj("""
            {"type": "oritech:pulverizer", "itemInputs": ["#c:ingots/nickel"], "itemResults": [{"id": "oritech:nickel_dust", "count": 1}]}
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("oritech:pulv/nickel"), oritech, adapters, replacements).changed());
        assertEquals("resourceunified:nickel_dust", oritech.getAsJsonArray("itemResults").get(0).getAsJsonObject().get("id").getAsString());

        JsonObject sagMill = obj("""
            {"type": "enderio:sag_milling", "input": "#c:ingots/nickel", "outputs": [{"item": {"id": "oritech:nickel_dust"}}]}
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("enderio:sag/nickel"), sagMill, adapters, replacements).changed());
        assertEquals("resourceunified:nickel_dust", sagMill.getAsJsonArray("outputs").get(0).getAsJsonObject().getAsJsonObject("item").get("id").getAsString());

        JsonObject ftbic = obj("""
            {"type": "ftbic:rolling", "inputs": [{"ingredient": "#c:ingots/tin"}], "outputs": [{"item": {"id": "ftbic:tin_plate"}}]}
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("ftbic:roll/tin"), ftbic, adapters, replacements).changed());
        assertEquals("resourceunified:tin_plate", ftbic.getAsJsonArray("outputs").get(0).getAsJsonObject().getAsJsonObject("item").get("id").getAsString());

        JsonObject occultismCrushing = obj("""
            {"type": "occultism:crushing", "ingredient": "#c:ingots/silver", "result": {"id": "occultism:silver_dust", "count": 1, "type": "occultism:item"}}
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("occultism:crush/silver"), occultismCrushing, adapters, replacements).changed());
        assertEquals("resourceunified:silver_dust", occultismCrushing.getAsJsonObject("result").get("id").getAsString());

        JsonObject occultismMiner = obj("""
            {"type": "occultism:miner", "ingredient": "#occultism:miners/basic", "result": {"stack": {"id": "mekanism:tin_ore"}, "weight": 400, "type": "occultism:weighted_item"}}
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("occultism:miner/tin"), occultismMiner, adapters, replacements).changed());
        assertEquals("resourceunified:tin_ore", occultismMiner.getAsJsonObject("result").getAsJsonObject("stack").get("id").getAsString());

        JsonObject squeezer = obj("""
            {"type": "integrateddynamics:squeezer", "input_item": "minecraft:raw_iron", "output_items": [{"item": {"id": "infinity_nexus_mod:tin_ingot"}}]}
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("integrateddynamics:sq/tin"), squeezer, adapters, replacements).changed());
        assertEquals("resourceunified:tin_ingot", squeezer.getAsJsonArray("output_items").get(0).getAsJsonObject().getAsJsonObject("item").get("id").getAsString());
    }

    @Test
    void guardsPreserveFluidsComponentsAndStackLimits() {
        Map<Identifier, List<String>> adapters = PackGameplayHooks.effectiveRecipeAdapters(PackConfig.DEFAULT);
        Map<Identifier, SelectionResolver.ReplacementTarget> replacements = Map.of(
            id("mod:tin_ingot"), new SelectionResolver.ReplacementTarget("automatic", id("resourceunified:tin_ingot"), 16, Set.of(id("mod:excluded")), Set.of(), Set.of())
        );

        JsonObject fluidOutput = obj("""
            {"type": "oritech:refinery", "itemResults": [{"id": "mod:tin_ingot", "amount": 250}]}
            """);
        var fluidOutcome = PackGameplayHooks.rewriteRecipeJson(id("oritech:ref"), fluidOutput, adapters, replacements);
        assertFalse(fluidOutcome.changed());
        assertEquals(1, fluidOutcome.skippedNonItem());

        JsonObject componentOutput = obj("""
            {"type": "minecraft:smelting", "result": {"id": "mod:tin_ingot", "components": {"minecraft:custom_name": "Special"}}}
            """);
        var compOutcome = PackGameplayHooks.rewriteRecipeJson(id("mod:special"), componentOutput, adapters, replacements);
        assertFalse(compOutcome.changed());
        assertEquals(1, compOutcome.preservedComponents());

        JsonObject oversized = obj("""
            {"type": "minecraft:crafting_shapeless", "result": {"id": "mod:tin_ingot", "count": 32}}
            """);
        var sizeOutcome = PackGameplayHooks.rewriteRecipeJson(id("mod:big"), oversized, adapters, replacements);
        assertFalse(sizeOutcome.changed());
        assertEquals(1, sizeOutcome.preservedComponents());

        JsonObject excluded = obj("""
            {"type": "minecraft:smelting", "result": {"id": "mod:tin_ingot"}}
            """);
        var exclOutcome = PackGameplayHooks.rewriteRecipeJson(id("mod:excluded"), excluded, adapters, replacements);
        assertFalse(exclOutcome.changed());
        assertEquals(1, exclOutcome.excluded());
    }

    @Test
    void ingredientExpansionCoversExplicitSelectionsAndModdedMachines() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) { return List.of(); }
            @Override public int maxStackSize(Identifier id) { return 64; }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };
        Map<Identifier, SelectionResolver.ReplacementTarget> targets = Map.of(
            id("mekanism:ingot_tin"), target("tin/ingot", "resourceunified:tin_ingot")
        );
        MaterialRecipeIngredients ingredients = new MaterialRecipeIngredients(targets, view);

        JsonObject oritech = obj("""
            {"type": "oritech:assembler", "itemInputs": ["mekanism:ingot_tin", "minecraft:redstone"], "itemResults": [{"id": "oritech:widget"}]}
            """);
        assertTrue(ingredients.expand(oritech));
        assertEquals(2, oritech.getAsJsonArray("itemInputs").get(0).getAsJsonArray().size());

        JsonObject enderio = obj("""
            {"type": "enderio:alloy_smelting", "inputs": [{"ingredient": "mekanism:ingot_tin", "count": 2}], "output": {"id": "enderio:alloy"}}
            """);
        assertTrue(ingredients.expand(enderio));
        assertEquals(2, enderio.getAsJsonArray("inputs").get(0).getAsJsonObject().getAsJsonArray("ingredient").size());
    }

    @Test
    void customRecipeAdaptersExpandCustomIngredientAndCountedPaths() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) { return List.of(); }
            @Override public int maxStackSize(Identifier id) { return 64; }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };
        PackConfig cfg = PackConfig.parse("""
            {
              "schema_version": 1,
              "recipe_adapters": [
                {
                  "recipe_type": "custommod:alloy_kiln",
                  "item_result_paths": ["outputs[].stack"],
                  "ingredient_paths": ["catalyst", "extras[].item"],
                  "counted_ingredient_paths": ["charges[]"]
                }
              ]
            }
            """, "custom-adapter", Set.of());
        Map<Identifier, SelectionResolver.ReplacementTarget> targets = Map.of(
            id("mekanism:ingot_tin"), target("tin/ingot", "resourceunified:tin_ingot")
        );
        MaterialRecipeIngredients ingredients = new MaterialRecipeIngredients(targets, view, cfg.recipeAdapters());

        JsonObject recipe = obj("""
            {
              "type": "custommod:alloy_kiln",
              "catalyst": "mekanism:ingot_tin",
              "extras": [{"item": "mekanism:ingot_tin"}],
              "charges": [{"ingredient": "mekanism:ingot_tin", "count": 3}],
              "outputs": [{"stack": {"id": "mekanism:ingot_tin", "count": 2}}]
            }
            """);
        assertTrue(ingredients.expand(recipe));
        assertEquals(2, recipe.getAsJsonArray("catalyst").size());
        assertEquals(2, recipe.getAsJsonArray("extras").get(0).getAsJsonObject().getAsJsonArray("item").size());
        assertEquals(2, recipe.getAsJsonArray("charges").get(0).getAsJsonObject().getAsJsonArray("ingredient").size());

        var adapters = PackGameplayHooks.effectiveRecipeAdapters(cfg);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("custommod:kiln_tin"), recipe, adapters, targets).changed());
        assertEquals("resourceunified:tin_ingot",
            recipe.getAsJsonArray("outputs").get(0).getAsJsonObject().getAsJsonObject("stack").get("id").getAsString());
    }

    @Test
    void rewritesCreateAe2AndModernIndustrializationOutputsAndMergesDatapackPriority() {
        Map<Identifier, List<String>> adapters = PackGameplayHooks.effectiveRecipeAdapters(PackConfig.DEFAULT);
        Map<Identifier, SelectionResolver.ReplacementTarget> replacements = Map.of(
            id("create:crushed_raw_tin"), target("automatic", "resourceunified:tin_dust"),
            id("ae2:tin_plate"), target("automatic", "resourceunified:tin_plate"),
            id("modern_industrialization:tin_dust"), target("automatic", "resourceunified:tin_dust")
        );

        JsonObject createCrushing = obj("""
            {"type": "create:crushing", "ingredients": ["#c:ingots/tin"], "results": [{"id": "create:crushed_raw_tin", "count": 1}]}
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("create:crush_tin"), createCrushing, adapters, replacements).changed());
        assertEquals("resourceunified:tin_dust",
            createCrushing.getAsJsonArray("results").get(0).getAsJsonObject().get("id").getAsString());

        JsonObject aeInscriber = obj("""
            {"type": "ae2:inscriber", "ingredients": {"middle": "#c:ingots/tin"}, "result": {"id": "ae2:tin_plate", "count": 1}}
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("ae2:inscribe_tin"), aeInscriber, adapters, replacements).changed());
        assertEquals("resourceunified:tin_plate", aeInscriber.getAsJsonObject("result").get("id").getAsString());

        JsonObject miMacerator = obj("""
            {"type": "modern_industrialization:macerator", "item_outputs": [{"item": "modern_industrialization:tin_dust", "amount": 2}]}
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("mi:mac_tin"), miMacerator, adapters, replacements).changed());
        assertEquals("resourceunified:tin_dust",
            miMacerator.getAsJsonArray("item_outputs").get(0).getAsJsonObject().get("item").getAsString());

        // Datapack adapter is active, and pack.json overrides datapack for same recipe_type
        var dp = List.of(
            new PackConfig.RecipeAdapterDeclaration(id("example:press"), List.of("dp_out")),
            new PackConfig.RecipeAdapterDeclaration(id("example:override"), List.of("dp_path"))
        );
        PackConfig packCfg = PackConfig.parse("""
            {
              "schema_version": 1,
              "recipe_adapters": [
                {"recipe_type": "example:override", "item_result_paths": ["pack_path"]}
              ]
            }
            """, "prio", Set.of());
        var merged = PackGameplayHooks.effectiveRecipeAdapters(packCfg, dp);
        assertEquals(List.of("dp_out"), merged.get(id("example:press")));
        assertEquals(List.of("pack_path"), merged.get(id("example:override")));
    }

    @Test
    void ingredientExpansionSupportsDirectCompoundIngredientsWithoutDuplicates() {
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) { return List.of(); }
            @Override public int maxStackSize(Identifier id) { return 64; }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };
        Map<Identifier, SelectionResolver.ReplacementTarget> targets = Map.of(
            id("mekanism:ingot_tin"), target("tin/ingot", "resourceunified:tin_ingot")
        );
        MaterialRecipeIngredients ingredients = new MaterialRecipeIngredients(targets, view);

        // Direct neoforge:compound inside machine input object
        JsonObject ieCrusher = obj("""
            {
              "type": "immersiveengineering:crusher",
              "input": {"neoforge:ingredient_type": "neoforge:compound", "ingredients": ["mekanism:ingot_tin", "minecraft:iron_ingot"]},
              "result": {"id": "resourceunified:tin_dust"}
            }
            """);
        assertTrue(ingredients.expand(ieCrusher));
        assertEquals(3, ieCrusher.getAsJsonObject("input").getAsJsonArray("ingredients").size());

        // Compound already containing canonical target MUST NOT duplicate it
        JsonObject alreadyPresent = obj("""
            {
              "type": "immersiveengineering:crusher",
              "input": {"neoforge:ingredient_type": "neoforge:compound", "ingredients": ["mekanism:ingot_tin", "resourceunified:tin_ingot"]},
              "result": {"id": "resourceunified:tin_dust"}
            }
            """);
        assertFalse(ingredients.expand(alreadyPresent));
        assertEquals(2, alreadyPresent.getAsJsonObject("input").getAsJsonArray("ingredients").size());
    }

    @Test
    void builtInRematterPreparationAdapterRewritesInPlaceWithoutViolatingSingleOrArrayInvariant() {
        Map<Identifier, List<String>> adapters = PackGameplayHooks.effectiveRecipeAdapters(PackConfig.DEFAULT);
        assertTrue(adapters.containsKey(id("rematter:preparation")));
        assertTrue(adapters.containsKey(id("rematter:energy_upgrade_shaped")));

        Map<Identifier, SelectionResolver.ReplacementTarget> replacements = Map.of(
            id("rematter:amethyst_dust"), target("automatic", "resourceunified:amethyst_dust"),
            id("rematter:gold_dust"), target("automatic", "resourceunified:gold_dust"),
            id("rematter:diamond_powder"), target("automatic", "resourceunified:diamond_dust")
        );

        // Single-result preparation recipe must rewrite "result" without creating "results".
        JsonObject singleResult = obj("""
            {
              "type": "rematter:preparation",
              "primary": "minecraft:amethyst_shard",
              "energy": 4000,
              "ticks": 200,
              "minimum_tier": 1,
              "result": {"id": "rematter:amethyst_dust", "count": 1}
            }
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("rematter:amethyst_dust"), singleResult, adapters, replacements).changed());
        assertEquals("resourceunified:amethyst_dust", singleResult.getAsJsonObject("result").get("id").getAsString());
        assertFalse(singleResult.has("results"), "Adapter must never synthesize 'results' when only 'result' is present");
        assertFalse(singleResult.getAsJsonObject("result").has("components"));

        // Multi-result reclaim recipe must rewrite "results[]" without creating "result".
        JsonObject multiResult = obj("""
            {
              "type": "rematter:preparation",
              "primary": "rematter:amber_matrix_crystal",
              "energy": 2000,
              "ticks": 180,
              "minimum_tier": 2,
              "results": [
                {"id": "rematter:matrix_crystal", "count": 1},
                {"id": "rematter:gold_dust", "count": 1}
              ]
            }
            """);
        assertTrue(PackGameplayHooks.rewriteRecipeJson(id("rematter:amber_reclaim"), multiResult, adapters, replacements).changed());
        assertFalse(multiResult.has("result"), "Adapter must never synthesize 'result' when only 'results' is present");
        assertEquals("rematter:matrix_crystal",
            multiResult.getAsJsonArray("results").get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("resourceunified:gold_dust",
            multiResult.getAsJsonArray("results").get(1).getAsJsonObject().get("id").getAsString());

        // Input expansion covers primary / secondary / tertiary on rematter:preparation.
        SelectionResolver.RegistryView view = new SelectionResolver.RegistryView() {
            @Override public boolean isModLoaded(String modId) { return true; }
            @Override public boolean itemExists(Identifier id) { return true; }
            @Override public List<Identifier> tagItems(Identifier tagId) { return List.of(); }
            @Override public int maxStackSize(Identifier id) { return 64; }
            @Override public ComponentGuard.CheckResult checkPrototype(Identifier s, Identifier t, Set<Identifier> ig) {
                return ComponentGuard.CheckResult.OK;
            }
        };
        MaterialRecipeIngredients ingredients = new MaterialRecipeIngredients(replacements, view);
        JsonObject blend = obj("""
            {
              "type": "rematter:preparation",
              "primary": "rematter:diamond_powder",
              "secondary": "rematter:matrix_blend",
              "tertiary": "rematter:gold_dust",
              "result": {"id": "rematter:diamond_matrix_blend", "count": 1}
            }
            """);
        assertTrue(ingredients.expand(blend));
        assertEquals(2, blend.getAsJsonArray("primary").size());
        assertEquals(2, blend.getAsJsonArray("tertiary").size());
        assertTrue(blend.get("secondary").isJsonPrimitive());
    }
}
