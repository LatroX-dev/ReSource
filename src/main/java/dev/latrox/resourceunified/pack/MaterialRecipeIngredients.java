package dev.latrox.resourceunified.pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.resources.Identifier;

/** Adds the equivalent canonical item to standard item ingredients without touching custom predicates or fluids. */
final class MaterialRecipeIngredients {
    private static final Set<String> BUILT_IN_INPUT_TYPES = Set.of(
        "minecraft:crafting_shaped", "mekanism:mek_data", "enderio:shaped_entity_storage", "create:mechanical_crafting",
        "minecraft:crafting_shapeless",
        "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking",
        "minecraft:stonecutting", "energizedpower:pulverizer", "energizedpower:crusher", "energizedpower:sawmill",
        "energizedpower:charger", "energizedpower:energizer", "energizedpower:fluid_transposer",
        "occultism:crushing", "occultism:crystallize", "occultism:miner", "occultism:spirit_fire",
        "ae2:charger", "industrialforegoing:crusher",
        "pneumaticcraft:assembly_drill", "pneumaticcraft:assembly_laser", "pneumaticcraft:explosion_crafting",
        "occultism:ritual", "minecraft:crafting_transmute", "minecraft:smithing_transform",
        "energizedpower:metal_press", "energizedpower:compressor", "energizedpower:crystal_growth_chamber",
        "energizedpower:alloy_furnace", "energizedpower:assembling_machine",
        "infinity_nexus_mod:condensing", "infinity_nexus_mod:crushing", "infinity_nexus_mod:fermentation",
        "infinity_nexus_mod:infuser", "infinity_nexus_mod:melting", "infinity_nexus_mod:pressing",
        "infinity_nexus_mod:squeezing",
        "enderio:alloy_smelting",
        "ftbic:alloy_smelting", "ftbic:canning", "ftbic:compressing", "ftbic:extruding",
        "ftbic:macerating", "ftbic:reprocessing", "ftbic:rolling", "ftbic:separating", "ftbic:washing",
        "enderio:sag_milling", "enderio:painting", "enderio:soul_binding", "enderio:tank", "enderio:slicing",
        "oritech:assembler", "oritech:atomic_forge", "oritech:bedrock_extractor",
        "oritech:centrifuge", "oritech:centrifuge_fluid", "oritech:foundry",
        "oritech:fragment_forge", "oritech:industrial_chiller", "oritech:laser",
        "oritech:particle_collision", "oritech:pulverizer", "oritech:refinery",
        "integrateddynamics:squeezer", "integrateddynamics:mechanical_squeezer",
        "integrateddynamics:drying_basin", "integrateddynamics:mechanical_drying_basin",
        "mekanism:sawing", "mekanism:crushing", "mekanism:enriching", "mekmm:recycler",
        "mekmm:stamper", "mekmm:pressing", "mekanism:combining",
        "mekanism:reaction", "mekanism:painting", "mekanism:nucleosynthesizing", "mekanism:purifying",
        "mekanism:compressing", "mekanism:injecting", "mekanism:metallurgic_infusing", "mekmm:planting",
        "create:crushing", "create:milling", "create:pressing", "create:mixing", "create:compacting",
        "create:splashing", "create:haunting", "create:cutting", "create:sandpaper_polishing",
        "create:deploying", "create:filling", "create:emptying",
        "ae2:inscriber", "ae2:transform",
        "immersiveengineering:crusher", "immersiveengineering:metal_press", "immersiveengineering:blast_furnace",
        "immersiveengineering:sawmill", "immersiveengineering:squeezer", "immersiveengineering:alloy", "immersiveengineering:arc_furnace",
        "thermal:pulverizer", "thermal:press", "thermal:smelter", "thermal:sawmill", "thermal:centrifuge",
        "thermal:crystallizer", "thermal:chiller", "thermal:crucible", "thermal:pyrolyzer",
        "industrialforegoing:dissolution_chamber", "pneumaticcraft:pressure_chamber",
        "rematter:preparation", "rematter:energy_upgrade_shaped"
    );

    private final Map<Identifier, Identifier> replacements = new HashMap<>();
    private final Map<Identifier, List<String>> tagAdditions = new HashMap<>();
    private final Map<String, PackConfig.RecipeAdapterDeclaration> customAdapters = new HashMap<>();
    private final SelectionResolver.RegistryView view;

    MaterialRecipeIngredients(Map<Identifier, SelectionResolver.ReplacementTarget> targets, SelectionResolver.RegistryView view) {
        this(targets, view, List.of());
    }

    MaterialRecipeIngredients(Map<Identifier, SelectionResolver.ReplacementTarget> targets,
                              SelectionResolver.RegistryView view,
                              List<PackConfig.RecipeAdapterDeclaration> adapters) {
        this.view = view;
        targets.forEach((source, target) -> replacements.put(source, target.targetId()));
        for (PackConfig.RecipeAdapterDeclaration adapter : adapters) {
            if (!adapter.ingredientPaths().isEmpty() || !adapter.countedIngredientPaths().isEmpty()) {
                customAdapters.put(adapter.recipeType().toString(), adapter);
            }
        }
    }

    boolean supportsType(String type) {
        String normalized = normalizeType(type);
        return BUILT_IN_INPUT_TYPES.contains(normalized) || customAdapters.containsKey(normalized);
    }

    private static String normalizeType(String raw) {
        Identifier parsed = Identifier.tryParse(raw);
        return parsed != null ? parsed.toString() : raw;
    }

    boolean tagNeedsExpansion(Identifier tagId) {
        return !tagAdditions.computeIfAbsent(tagId, this::missingTagTargets).isEmpty();
    }

    boolean expand(JsonObject recipe) {
        if (replacements.isEmpty()) return false;
        var typeEl = recipe.get("type");
        if (typeEl == null || !typeEl.isJsonPrimitive() || !typeEl.getAsJsonPrimitive().isString()) return false;
        String type = normalizeType(typeEl.getAsString());
        boolean changed = false;
        PackConfig.RecipeAdapterDeclaration custom = customAdapters.get(type);
        if (custom != null) {
            for (String path : custom.ingredientPaths()) {
                changed |= expandPath(recipe, path.split("\\."), 0, false);
            }
            for (String path : custom.countedIngredientPaths()) {
                changed |= expandPath(recipe, path.split("\\."), 0, true);
            }
        }
        changed |= switch (type) {
            case "minecraft:crafting_shaped", "mekanism:mek_data", "enderio:shaped_entity_storage",
                 "create:mechanical_crafting", "rematter:energy_upgrade_shaped" -> {
                boolean keysChanged = false;
                if (recipe.get("key") instanceof JsonObject keys) {
                    for (String key : List.copyOf(keys.keySet())) keysChanged |= expandField(keys, key);
                }
                yield keysChanged;
            }
            case "minecraft:crafting_shapeless",
                 "create:crushing", "create:milling", "create:pressing", "create:mixing", "create:compacting",
                 "create:splashing", "create:haunting", "create:cutting", "create:sandpaper_polishing",
                 "create:deploying", "create:filling", "create:emptying",
                 "ae2:transform" -> expandArray(recipe.get("ingredients"));
            case "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking",
                 "minecraft:stonecutting", "energizedpower:pulverizer", "energizedpower:crusher", "energizedpower:sawmill",
                 "energizedpower:charger", "energizedpower:energizer", "energizedpower:fluid_transposer",
                 "occultism:crushing", "occultism:crystallize", "occultism:miner", "occultism:spirit_fire",
                 "ae2:charger" ->
                expandField(recipe, "ingredient");
            case "ae2:inscriber" -> {
                boolean inscriberChanged = false;
                if (recipe.get("ingredients") instanceof JsonObject ing) {
                    inscriberChanged |= expandField(ing, "middle");
                    inscriberChanged |= expandField(ing, "top");
                    inscriberChanged |= expandField(ing, "bottom");
                }
                yield inscriberChanged;
            }
            case "immersiveengineering:crusher", "immersiveengineering:metal_press",
                 "immersiveengineering:blast_furnace", "immersiveengineering:sawmill", "immersiveengineering:squeezer" ->
                expandDirectOrWrapped(recipe, "input");
            case "immersiveengineering:alloy" ->
                expandDirectOrWrapped(recipe, "input0") | expandDirectOrWrapped(recipe, "input1");
            case "immersiveengineering:arc_furnace" ->
                expandDirectOrWrapped(recipe, "input") | expandDirectOrWrappedArray(recipe.get("additives"));
            case "thermal:pulverizer", "thermal:press", "thermal:smelter", "thermal:sawmill",
                 "thermal:centrifuge", "thermal:crystallizer", "thermal:chiller",
                 "thermal:crucible", "thermal:pyrolyzer" ->
                expandField(recipe, "ingredient") | expandArray(recipe.get("ingredients"));
            case "industrialforegoing:crusher",
                 "pneumaticcraft:assembly_drill", "pneumaticcraft:assembly_laser", "pneumaticcraft:explosion_crafting" ->
                expandDirectOrWrapped(recipe, "input");
            case "industrialforegoing:dissolution_chamber" -> expandArray(recipe.get("input"));
            case "pneumaticcraft:pressure_chamber" -> expandDirectOrWrappedArray(recipe.get("inputs"));
            case "occultism:ritual" -> expandArray(recipe.get("ingredients")) | expandField(recipe, "activation_item");
            case "minecraft:crafting_transmute" -> expandField(recipe, "input") | expandField(recipe, "material");
            case "minecraft:smithing_transform" -> expandField(recipe, "base") | expandField(recipe, "addition")
                | expandField(recipe, "template");
            case "energizedpower:metal_press", "energizedpower:compressor", "energizedpower:crystal_growth_chamber" ->
                expandCounted(recipe.get("ingredient"));
            case "energizedpower:alloy_furnace", "energizedpower:assembling_machine",
                 "infinity_nexus_mod:condensing", "infinity_nexus_mod:crushing", "infinity_nexus_mod:fermentation",
                 "infinity_nexus_mod:infuser", "infinity_nexus_mod:melting", "infinity_nexus_mod:pressing",
                 "infinity_nexus_mod:squeezing" ->
                expandCountedArray(recipe.get("ingredients"));
            case "enderio:alloy_smelting",
                 "ftbic:alloy_smelting", "ftbic:canning", "ftbic:compressing", "ftbic:extruding",
                 "ftbic:macerating", "ftbic:reprocessing", "ftbic:rolling", "ftbic:separating", "ftbic:washing" ->
                expandCountedArray(recipe.get("inputs"));
            case "enderio:sag_milling", "enderio:painting", "enderio:soul_binding", "enderio:tank" ->
                expandField(recipe, "input");
            case "enderio:slicing" -> expandArray(recipe.get("inputs"));
            case "oritech:assembler", "oritech:atomic_forge", "oritech:bedrock_extractor",
                 "oritech:centrifuge", "oritech:centrifuge_fluid", "oritech:foundry",
                 "oritech:fragment_forge", "oritech:industrial_chiller", "oritech:laser",
                 "oritech:particle_collision", "oritech:pulverizer", "oritech:refinery" ->
                expandArray(recipe.get("itemInputs"));
            case "integrateddynamics:squeezer", "integrateddynamics:mechanical_squeezer",
                 "integrateddynamics:drying_basin", "integrateddynamics:mechanical_drying_basin" ->
                expandField(recipe, "input_item");
            case "mekanism:sawing", "mekanism:crushing", "mekanism:enriching", "mekmm:recycler" ->
                expandCounted(recipe.get("input"));
            case "mekmm:stamper" -> expandCounted(recipe.get("input")) | expandCounted(recipe.get("mold"));
            case "mekmm:pressing" -> expandCounted(recipe.get("primary_input"))
                | expandCounted(recipe.get("secondary_input")) | expandCounted(recipe.get("tertiary_input"));
            case "mekanism:combining" -> expandCounted(recipe.get("main_input")) | expandCounted(recipe.get("extra_input"));
            case "mekanism:reaction", "mekanism:painting", "mekanism:nucleosynthesizing", "mekanism:purifying",
                 "mekanism:compressing", "mekanism:injecting", "mekanism:metallurgic_infusing", "mekmm:planting" ->
                expandCounted(recipe.get("item_input"));
            case "rematter:preparation" -> expandField(recipe, "primary")
                | expandField(recipe, "secondary") | expandField(recipe, "tertiary");
            default -> false;
        };
        return changed;
    }

    private boolean expandPath(JsonElement current, String[] segments, int index, boolean counted) {
        if (!(current instanceof JsonObject obj) || index >= segments.length) return false;
        String segment = segments[index];
        boolean isArray = segment.endsWith("[]");
        String key = isArray ? segment.substring(0, segment.length() - 2) : segment;
        if (!obj.has(key)) return false;
        JsonElement next = obj.get(key);
        if (index == segments.length - 1) {
            if (isArray) {
                return counted ? expandCountedArray(next) : expandArray(next);
            }
            return counted ? expandCounted(next) : expandField(obj, key);
        }
        if (isArray) {
            if (!(next instanceof JsonArray arr)) return false;
            boolean changed = false;
            for (JsonElement item : arr) {
                changed |= expandPath(item, segments, index + 1, counted);
            }
            return changed;
        }
        return expandPath(next, segments, index + 1, counted);
    }

    private boolean expandArray(JsonElement array) {
        if (!(array instanceof JsonArray values)) return false;
        boolean changed = false;
        for (int i = 0; i < values.size(); i++) {
            var before = values.get(i);
            var after = expandIngredient(before);
            if (before != after) {
                values.set(i, after);
                changed = true;
            }
        }
        return changed;
    }

    private boolean expandCountedArray(JsonElement array) {
        if (!(array instanceof JsonArray inputs)) return false;
        boolean changed = false;
        for (var input : inputs) changed |= expandCounted(input);
        return changed;
    }

    private boolean expandCounted(JsonElement input) {
        return input instanceof JsonObject wrapper && expandField(wrapper, "ingredient");
    }

    private boolean expandDirectOrWrapped(JsonObject object, String field) {
        JsonElement before = object.get(field);
        if (before == null) return false;
        if (before instanceof JsonObject wrapper && !wrapper.has("neoforge:ingredient_type")) {
            boolean changed = expandField(wrapper, "ingredient");
            changed |= expandField(wrapper, "basePredicate");
            return changed;
        }
        return expandField(object, field);
    }

    private boolean expandDirectOrWrappedArray(JsonElement array) {
        if (!(array instanceof JsonArray values)) return false;
        boolean changed = false;
        for (int i = 0; i < values.size(); i++) {
            JsonElement before = values.get(i);
            if (before instanceof JsonObject wrapper && !wrapper.has("neoforge:ingredient_type")) {
                changed |= expandField(wrapper, "ingredient");
                changed |= expandField(wrapper, "basePredicate");
            } else {
                JsonElement after = expandIngredient(before);
                if (before != after) {
                    values.set(i, after);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private boolean expandField(JsonObject object, String field) {
        JsonElement before = object.get(field);
        if (before == null) return false;
        JsonElement after = expandIngredient(before);
        if (before == after) return false;
        object.add(field, after);
        return true;
    }

    private JsonElement expandIngredient(JsonElement input) {
        if (input.isJsonArray()) {
            var values = input.getAsJsonArray();
            Set<String> existing = new HashSet<>();
            Set<String> additions = new TreeSet<>();
            for (var element : values) {
                if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) return input;
                var value = element.getAsString();
                if (value.startsWith("#")) return input;
                existing.add(value);
                var target = replacements.get(Identifier.tryParse(value));
                if (target != null) additions.add(target.toString());
            }
            additions.removeAll(existing);
            if (additions.isEmpty()) return input;
            var expanded = values.deepCopy();
            additions.forEach(expanded::add);
            return expanded;
        }
        if (input instanceof JsonObject obj) {
            String ingType = obj.has("neoforge:ingredient_type") && obj.get("neoforge:ingredient_type").isJsonPrimitive()
                ? obj.get("neoforge:ingredient_type").getAsString() : null;
            if ("neoforge:compound".equals(ingType)) {
                String listKey = obj.get("children") instanceof JsonArray ? "children"
                    : obj.get("ingredients") instanceof JsonArray ? "ingredients" : null;
                if (listKey != null) {
                    JsonArray children = obj.getAsJsonArray(listKey);
                    Set<String> presentItems = new HashSet<>();
                    for (JsonElement child : children) {
                        if (child.isJsonPrimitive() && child.getAsJsonPrimitive().isString()) {
                            String s = child.getAsString();
                            if (!s.startsWith("#")) presentItems.add(s);
                        }
                    }
                    Set<String> additions = new TreeSet<>();
                    JsonObject copy = null;
                    for (int i = 0; i < children.size(); i++) {
                        JsonElement child = children.get(i);
                        if (child.isJsonPrimitive() && child.getAsJsonPrimitive().isString()) {
                            String s = child.getAsString();
                            if (s.startsWith("#")) {
                                Identifier tagKey = Identifier.tryParse(s.substring(1));
                                if (tagKey != null) {
                                    for (String add : tagAdditions.computeIfAbsent(tagKey, this::missingTagTargets)) {
                                        if (!presentItems.contains(add)) additions.add(add);
                                    }
                                }
                            } else {
                                var target = replacements.get(Identifier.tryParse(s));
                                if (target != null && !presentItems.contains(target.toString())) {
                                    additions.add(target.toString());
                                }
                            }
                        } else {
                            JsonElement expanded = expandIngredient(child);
                            if (expanded != child) {
                                if (copy == null) copy = obj.deepCopy();
                                copy.getAsJsonArray(listKey).set(i, expanded);
                            }
                        }
                    }
                    if (!additions.isEmpty()) {
                        if (copy == null) copy = obj.deepCopy();
                        JsonArray targetArr = copy.getAsJsonArray(listKey);
                        additions.forEach(targetArr::add);
                    }
                    if (copy != null) {
                        return copy;
                    }
                }
            }
            return input;
        }
        if (!input.isJsonPrimitive() || !input.getAsJsonPrimitive().isString()) return input;
        String value = input.getAsString();
        if (value.startsWith("#")) {
            Identifier key = Identifier.tryParse(value.substring(1));
            if (key == null) return input;
            var additions = tagAdditions.computeIfAbsent(key, this::missingTagTargets);
            if (additions.isEmpty()) return input;
            var children = new JsonArray();
            children.add(input);
            additions.forEach(children::add);
            var alternatives = new JsonObject();
            alternatives.addProperty("neoforge:ingredient_type", "neoforge:compound");
            alternatives.add("children", children);
            return alternatives;
        }
        var target = replacements.get(Identifier.tryParse(value));
        if (target == null) return input;
        var choices = new JsonArray();
        choices.add(input);
        choices.add(target.toString());
        return choices;
    }

    private List<String> missingTagTargets(Identifier tag) {
        Set<Identifier> members = new HashSet<>(view.tagItems(tag));
        var additions = new TreeSet<String>();
        for (var member : members) {
            var target = replacements.get(member);
            if (target != null && !members.contains(target)) additions.add(target.toString());
        }
        return List.copyOf(additions);
    }
}
