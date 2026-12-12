package dev.latrox.resourceunified.pack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.latrox.resourceunified.ReSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Deduplicates functionally identical vanilla crafting, cooking, stonecutting, and deterministic
 * machine recipes whose outputs or inputs belong to unified materials.
 *
 * <p>Only standard vanilla recipe serializers with known top-level fields and explicitly adapted
 * deterministic machine serializers are eligible. Weighted/random-pool miner and quarry serializers,
 * recipes with custom extension fields, protected-mod recipes, differing outputs/counts/components,
 * or differing experience/cooking time are always preserved.
 */
public final class RecipeDeduplicator {
    private static final Set<String> SHAPED_KEYS = Set.of(
        "type", "category", "group", "neoforge:conditions", "pattern", "key", "result", "show_notification");
    private static final Set<String> SHAPELESS_KEYS = Set.of(
        "type", "category", "group", "neoforge:conditions", "ingredients", "result", "show_notification");
    private static final Set<String> COOKING_KEYS = Set.of(
        "type", "category", "group", "neoforge:conditions", "ingredient", "result", "experience", "cookingtime", "show_notification");
    private static final Set<String> STONECUTTING_KEYS = Set.of(
        "type", "category", "group", "neoforge:conditions", "ingredient", "result", "show_notification");

    /**
     * Weighted or random-pool drop serializers where multiple identical-looking recipes contribute
     * probability weight rather than representing redundant crafting paths.
     */
    private static final Set<Identifier> NON_DEDUPLICABLE_MACHINE_TYPES = Set.of(
        Identifier.fromNamespaceAndPath("occultism", "miner"),
        Identifier.fromNamespaceAndPath("infinity_nexus_miner", "mining"),
        Identifier.fromNamespaceAndPath("modern_industrialization", "quarry"),
        Identifier.fromNamespaceAndPath("modern_industrialization", "oil_drilling_rig"));

    private static final Set<String> MACHINE_INGREDIENT_FIELDS = Set.of(
        "ingredient", "ingredients", "input", "inputs", "itemInputs", "input_item",
        "item_input", "item_inputs", "main_input", "extra_input", "base", "addition",
        "primary", "secondary", "tertiary");

    private static final Set<String> MACHINE_RESULT_FIELDS = Set.of(
        "result", "results", "output", "outputs", "itemResults", "output_items",
        "output_item", "main_output", "secondary_output", "secondaryOutput", "secondaryResult",
        "item_output", "item_outputs", "item");

    private static final Comparator<Identifier> BASE_SURVIVOR_ORDER = Comparator
        .comparingInt(RecipeDeduplicator::namespacePriority)
        .thenComparing(Identifier::toString);

    private RecipeDeduplicator() {}

    /**
     * Removes functionally identical duplicate recipes in-place from {@code recipes} and returns
     * a deterministic map of {@code removedRecipeId -> survivingRecipeId}.
     */
    public static Map<Identifier, Identifier> deduplicate(Map<Identifier, JsonElement> recipes,
                                                          Set<Identifier> affectedOutputs,
                                                          Set<Identifier> rewrittenRecipes) {
        return deduplicate(recipes, affectedOutputs, rewrittenRecipes, null, null);
    }

    public static Map<Identifier, Identifier> deduplicate(Map<Identifier, JsonElement> recipes,
                                                          Set<Identifier> affectedOutputs,
                                                          Set<Identifier> rewrittenRecipes,
                                                          SelectionResolver.@Nullable RegistryView view) {
        return deduplicate(recipes, affectedOutputs, rewrittenRecipes, view, null);
    }

    public static Map<Identifier, Identifier> deduplicate(Map<Identifier, JsonElement> recipes,
                                                          Set<Identifier> affectedOutputs,
                                                          Set<Identifier> rewrittenRecipes,
                                                          SelectionResolver.@Nullable RegistryView view,
                                                          @Nullable Map<Identifier, List<String>> machineAdapters) {
        return deduplicate(recipes, affectedOutputs, rewrittenRecipes, view, machineAdapters, null);
    }

    /**
     * Removes functionally identical duplicate vanilla and supported deterministic machine recipes
     * in-place from {@code recipes}, plus narrower vanilla recipes strictly covered by a broader
     * surviving recipe with identical type, normalized conditions, output, experience, and cooking
     * time. Protected recipes (explicitly configured or referenced by questbooks/guidebooks) are
     * preferred as survivors and never removed. Returns a deterministic map of
     * {@code removedRecipeId -> survivingRecipeId}.
     */
    public static Map<Identifier, Identifier> deduplicate(Map<Identifier, JsonElement> recipes,
                                                          Set<Identifier> affectedOutputs,
                                                          Set<Identifier> rewrittenRecipes,
                                                          SelectionResolver.@Nullable RegistryView view,
                                                          @Nullable Map<Identifier, List<String>> machineAdapters,
                                                          @Nullable Set<Identifier> referencedRecipes) {
        return deduplicate(recipes, affectedOutputs, rewrittenRecipes, view, machineAdapters, referencedRecipes, PackConfig.active());
    }

    public static Map<Identifier, Identifier> deduplicate(Map<Identifier, JsonElement> recipes,
                                                          Set<Identifier> affectedOutputs,
                                                          Set<Identifier> rewrittenRecipes,
                                                          SelectionResolver.@Nullable RegistryView view,
                                                          @Nullable Map<Identifier, List<String>> machineAdapters,
                                                          @Nullable Set<Identifier> referencedRecipes,
                                                          PackConfig config) {
        if (recipes.isEmpty() || (affectedOutputs.isEmpty() && rewrittenRecipes.isEmpty())) {
            return Map.of();
        }
        PackConfig activeConfig = config != null ? config : PackConfig.active();
        Set<Identifier> protectedRecipes = referencedRecipes != null
            ? referencedRecipes
            : RecipeReferenceScanner.referencedRecipes();
        Map<Identifier, Set<Identifier>> tagCache = new HashMap<>();
        Map<String, List<Candidate>> groups = new LinkedHashMap<>();

        for (var entry : recipes.entrySet()) {
            Identifier id = entry.getKey();
            JsonElement element = entry.getValue();
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject obj = element.getAsJsonObject();
            ConditionEval condEval = evaluateConditions(obj.get("neoforge:conditions"), view, tagCache);
            if (condEval.inactive()) {
                continue;
            }
            String key = null;
            Identifier outputId = extractResultId(obj);
            if (outputId != null && (affectedOutputs.contains(outputId) || rewrittenRecipes.contains(id))) {
                key = functionalKey(obj, condEval.key(), view, tagCache);
            }
            if (key == null && machineAdapters != null && !machineAdapters.isEmpty()) {
                key = machineFunctionalKey(id, obj, condEval.key(), affectedOutputs, rewrittenRecipes,
                    machineAdapters, view, tagCache);
            }
            if (key != null) {
                groups.computeIfAbsent(key, ignored -> new ArrayList<>())
                    .add(new Candidate(id, condEval.rawUnconditional(), isProtected(id, outputId, protectedRecipes, activeConfig)));
            }
        }

        Comparator<Candidate> candidateOrder = Comparator
            .comparing((Candidate c) -> !c.protectedEntry())
            .thenComparing(c -> !c.rawUnconditional())
            .thenComparing(Candidate::id, BASE_SURVIVOR_ORDER);

        Map<Identifier, Identifier> removed = new TreeMap<>();
        for (List<Candidate> group : groups.values()) {
            if (group.size() < 2) {
                continue;
            }
            group.sort(candidateOrder);
            Candidate survivor = group.getFirst();
            for (int i = 1; i < group.size(); i++) {
                Candidate duplicate = group.get(i);
                if (duplicate.protectedEntry()) {
                    continue;
                }
                recipes.remove(duplicate.id());
                removed.put(duplicate.id(), survivor.id());
            }
        }

        deduplicateCoveredRecipes(recipes, affectedOutputs, rewrittenRecipes, view, tagCache, protectedRecipes, activeConfig, removed);
        if (!removed.isEmpty()) {
            for (var entry : removed.entrySet()) {
                Identifier target = entry.getValue();
                int guard = 0;
                while (removed.containsKey(target) && guard++ < 16) {
                    target = removed.get(target);
                }
                entry.setValue(target);
            }
        }
        return removed;
    }

    private record Candidate(Identifier id, boolean rawUnconditional, boolean protectedEntry) {}

    private record ConditionEval(boolean inactive, String key, boolean rawUnconditional) {
        static final ConditionEval INACTIVE = new ConditionEval(true, "", false);
    }

    private enum TriState { TRUE, FALSE, UNKNOWN }

    private static ConditionEval evaluateConditions(@Nullable JsonElement conditions,
                                                    SelectionResolver.@Nullable RegistryView view,
                                                    Map<Identifier, Set<Identifier>> tagCache) {
        boolean rawUnconditional = conditions == null || conditions.isJsonNull()
            || (conditions.isJsonArray() && conditions.getAsJsonArray().isEmpty());
        if (rawUnconditional) {
            return new ConditionEval(false, "[]", true);
        }
        if (view == null) {
            return new ConditionEval(false, canonicalConditions(conditions), false);
        }
        if (conditions.isJsonArray()) {
            List<String> remaining = new ArrayList<>();
            for (JsonElement el : conditions.getAsJsonArray()) {
                TriState state = evalConditionNode(el, view, tagCache);
                if (state == TriState.FALSE) {
                    return ConditionEval.INACTIVE;
                }
                if (state == TriState.UNKNOWN) {
                    remaining.add(canonicalJson(el));
                }
            }
            if (remaining.isEmpty()) {
                return new ConditionEval(false, "[]", false);
            }
            remaining.sort(Comparator.naturalOrder());
            return new ConditionEval(false, "[" + String.join(",", remaining) + "]", false);
        }
        TriState state = evalConditionNode(conditions, view, tagCache);
        if (state == TriState.FALSE) {
            return ConditionEval.INACTIVE;
        }
        if (state == TriState.TRUE) {
            return new ConditionEval(false, "[]", false);
        }
        return new ConditionEval(false, canonicalJson(conditions), false);
    }

    private static TriState evalConditionNode(@Nullable JsonElement element,
                                              SelectionResolver.RegistryView view,
                                              Map<Identifier, Set<Identifier>> tagCache) {
        if (element == null || !element.isJsonObject()) {
            return TriState.UNKNOWN;
        }
        JsonObject cond = element.getAsJsonObject();
        String type = stringField(cond, "type");
        if (type == null) {
            return TriState.UNKNOWN;
        }
        return switch (type) {
            case "neoforge:always", "neoforge:true" -> TriState.TRUE;
            case "neoforge:never", "neoforge:false" -> TriState.FALSE;
            case "neoforge:mod_loaded" -> {
                String modId = stringField(cond, "modid");
                if (modId == null) yield TriState.UNKNOWN;
                yield view.isModLoaded(modId) ? TriState.TRUE : TriState.FALSE;
            }
            case "neoforge:tag_empty" -> {
                String registry = stringField(cond, "registry");
                if (registry != null && !"minecraft:item".equals(registry) && !"item".equals(registry)) {
                    yield TriState.UNKNOWN;
                }
                String tagStr = stringField(cond, "tag");
                Identifier tagId = tagStr == null ? null : Identifier.tryParse(tagStr);
                if (tagId == null) yield TriState.UNKNOWN;
                Set<Identifier> members = cachedTagMembers(tagId, view, tagCache);
                yield members.isEmpty() ? TriState.TRUE : TriState.FALSE;
            }
            case "neoforge:registered" -> {
                String regStr = stringField(cond, "registry");
                String valStr = stringField(cond, "value");
                Identifier regId = regStr == null ? null : Identifier.tryParse(regStr);
                Identifier valId = valStr == null ? null : Identifier.tryParse(valStr);
                if (regId == null || valId == null) yield TriState.UNKNOWN;
                Boolean present = view.isRegistered(regId, valId);
                yield present == null ? TriState.UNKNOWN : (present ? TriState.TRUE : TriState.FALSE);
            }
            case "neoforge:not" -> {
                TriState inner = evalConditionNode(cond.get("value"), view, tagCache);
                yield switch (inner) {
                    case TRUE -> TriState.FALSE;
                    case FALSE -> TriState.TRUE;
                    case UNKNOWN -> TriState.UNKNOWN;
                };
            }
            case "neoforge:and" -> {
                if (!(cond.get("values") instanceof JsonArray arr)) yield TriState.UNKNOWN;
                boolean sawUnknown = false;
                for (JsonElement child : arr) {
                    TriState s = evalConditionNode(child, view, tagCache);
                    if (s == TriState.FALSE) yield TriState.FALSE;
                    if (s == TriState.UNKNOWN) sawUnknown = true;
                }
                yield sawUnknown ? TriState.UNKNOWN : TriState.TRUE;
            }
            case "neoforge:or" -> {
                if (!(cond.get("values") instanceof JsonArray arr)) yield TriState.UNKNOWN;
                boolean sawUnknown = false;
                for (JsonElement child : arr) {
                    TriState s = evalConditionNode(child, view, tagCache);
                    if (s == TriState.TRUE) yield TriState.TRUE;
                    if (s == TriState.UNKNOWN) sawUnknown = true;
                }
                yield sawUnknown ? TriState.UNKNOWN : TriState.FALSE;
            }
            default -> TriState.UNKNOWN;
        };
    }

    private static @Nullable String machineFunctionalKey(Identifier recipeId, JsonObject obj,
                                                         String conditionsKey,
                                                         Set<Identifier> affectedOutputs,
                                                         Set<Identifier> rewrittenRecipes,
                                                         Map<Identifier, List<String>> machineAdapters,
                                                         SelectionResolver.@Nullable RegistryView view,
                                                         Map<Identifier, Set<Identifier>> tagCache) {
        String typeStr = stringField(obj, "type");
        if (typeStr == null) return null;
        Identifier typeId = Identifier.tryParse(typeStr);
        if (typeId == null || "minecraft".equals(typeId.getNamespace())) return null;
        if (NON_DEDUPLICABLE_MACHINE_TYPES.contains(typeId)) return null;
        List<String> paths = machineAdapters.get(typeId);
        if (paths == null || paths.isEmpty()) return null;
        boolean relevant = rewrittenRecipes.contains(recipeId);
        if (!relevant) {
            for (String path : paths) {
                if (pathContainsAffectedOutput(obj, path.split("\\."), 0, affectedOutputs)) {
                    relevant = true;
                    break;
                }
            }
        }
        if (!relevant) return null;
        TreeMap<String, JsonElement> sorted = new TreeMap<>();
        for (var e : obj.entrySet()) {
            String k = e.getKey();
            if ("group".equals(k) || "category".equals(k) || "neoforge:conditions".equals(k)) continue;
            sorted.put(k, e.getValue());
        }
        StringBuilder out = new StringBuilder("machine|cond=");
        out.append(conditionsKey).append(';');
        for (var e : sorted.entrySet()) {
            String k = e.getKey();
            if (MACHINE_INGREDIENT_FIELDS.contains(k)) {
                out.append(k).append('=').append(canonicalMachineIngredientField(e.getValue(), view, tagCache)).append(';');
            } else if (MACHINE_RESULT_FIELDS.contains(k)) {
                out.append(k).append('=').append(canonicalMachineResultField(e.getValue())).append(';');
            } else {
                out.append(k).append('=').append(canonicalJson(e.getValue())).append(';');
            }
        }
        return out.toString();
    }

    private static String canonicalMachineIngredientField(JsonElement element,
                                                          SelectionResolver.@Nullable RegistryView view,
                                                          Map<Identifier, Set<Identifier>> tagCache) {
        if (element == null || element.isJsonNull()) return "null";
        if (element.isJsonPrimitive()) {
            if (view != null && element.getAsJsonPrimitive().isString()) {
                return canonicalIngredient(element, view, tagCache);
            }
            return canonicalJson(element);
        }
        if (element.isJsonArray()) {
            // Preserve element order and multiplicity for multi-slot machine ingredient arrays
            // (e.g. mixing ratios or ordered deploying/slicing slots); only resolve each element individually.
            JsonArray arr = element.getAsJsonArray();
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < arr.size(); i++) {
                if (i > 0) out.append(',');
                out.append(canonicalMachineIngredientField(arr.get(i), view, tagCache));
            }
            return out.append(']').toString();
        }
        JsonObject obj = element.getAsJsonObject();
        if (view != null && obj.has("neoforge:ingredient_type")) {
            TreeSet<String> resolved = resolvePlainItemSet(obj, view, tagCache);
            if (resolved != null && !resolved.isEmpty()) {
                return "items[" + String.join(",", resolved) + "]";
            }
        }
        TreeMap<String, JsonElement> sorted = new TreeMap<>();
        for (var entry : obj.entrySet()) {
            String k = entry.getKey();
            // Normalize implicit count: 1 on sized ingredient wrappers (e.g. {"ingredient": ..., "count": 1}).
            if ("count".equals(k) && isJsonNumberOne(entry.getValue()) && containsAnyIngredientKey(obj)) {
                continue;
            }
            sorted.put(k, entry.getValue());
        }
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (var entry : sorted.entrySet()) {
            if (!first) out.append(',');
            first = false;
            String k = entry.getKey();
            String val = MACHINE_INGREDIENT_FIELDS.contains(k) || "tag".equals(k) || "item".equals(k)
                ? canonicalMachineSubIngredient(k, entry.getValue(), view, tagCache)
                : canonicalMachineIngredientField(entry.getValue(), view, tagCache);
            out.append(quote(k)).append(':').append(val);
        }
        return out.append('}').toString();
    }

    private static String canonicalMachineSubIngredient(String key, JsonElement value,
                                                        SelectionResolver.@Nullable RegistryView view,
                                                        Map<Identifier, Set<Identifier>> tagCache) {
        if ("tag".equals(key) && view != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            String raw = value.getAsString();
            String tagStr = raw.startsWith("#") ? raw : "#" + raw;
            return canonicalIngredient(new JsonPrimitive(tagStr), view, tagCache);
        }
        return canonicalMachineIngredientField(value, view, tagCache);
    }

    private static boolean containsAnyIngredientKey(JsonObject obj) {
        return obj.has("ingredient") || obj.has("input") || obj.has("item") || obj.has("tag");
    }

    private static String canonicalMachineResultField(JsonElement element) {
        if (element == null || element.isJsonNull()) return "null";
        if (element.isJsonPrimitive()) return canonicalJson(element);
        if (element.isJsonArray()) {
            JsonArray arr = element.getAsJsonArray();
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < arr.size(); i++) {
                if (i > 0) out.append(',');
                out.append(canonicalMachineResultField(arr.get(i)));
            }
            return out.append(']').toString();
        }
        JsonObject obj = element.getAsJsonObject();
        boolean stackLike = obj.has("id") || obj.has("item");
        TreeMap<String, JsonElement> sorted = new TreeMap<>();
        for (var entry : obj.entrySet()) {
            String k = entry.getKey();
            if (stackLike && "count".equals(k) && isJsonNumberOne(entry.getValue())) {
                continue;
            }
            sorted.put(k, entry.getValue());
        }
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (var entry : sorted.entrySet()) {
            if (!first) out.append(',');
            first = false;
            out.append(quote(entry.getKey())).append(':').append(canonicalMachineResultField(entry.getValue()));
        }
        return out.append('}').toString();
    }

    private static boolean isJsonNumberOne(JsonElement el) {
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return false;
        double d = el.getAsDouble();
        return d == 1.0;
    }

    private static boolean pathContainsAffectedOutput(@Nullable JsonElement current, String[] segments, int index,
                                                      Set<Identifier> affectedOutputs) {
        if (current == null || current.isJsonNull()) return false;
        if (index == segments.length) {
            if (!current.isJsonObject()) return false;
            JsonObject obj = current.getAsJsonObject();
            String idStr = stringField(obj, "id");
            if (idStr == null) idStr = stringField(obj, "item");
            Identifier id = idStr == null ? null : Identifier.tryParse(idStr);
            return id != null && affectedOutputs.contains(id);
        }
        if (!current.isJsonObject()) return false;
        JsonObject obj = current.getAsJsonObject();
        String segment = segments[index];
        boolean isArray = segment.endsWith("[]");
        String key = isArray ? segment.substring(0, segment.length() - 2) : segment;
        if (!obj.has(key)) return false;
        JsonElement next = obj.get(key);
        if (isArray) {
            if (!next.isJsonArray()) return false;
            for (JsonElement el : next.getAsJsonArray()) {
                if (pathContainsAffectedOutput(el, segments, index + 1, affectedOutputs)) return true;
            }
            return false;
        }
        return pathContainsAffectedOutput(next, segments, index + 1, affectedOutputs);
    }

    private record RecipeSignature(
        Identifier id,
        String type,
        String resultKey,
        String headerKey,
        String conditionsKey,
        boolean rawUnconditional,
        boolean protectedEntry,
        boolean ordered,
        List<JsonElement> slots
    ) {}

    private record StoragePair(Identifier unit, Identifier packed) {}
    private record Conversion(RecipeSignature recipe, boolean packing, int inputCount, int outputCount) {
        int units() { return packing ? inputCount : outputCount; }
        int blocks() { return packing ? outputCount : inputCount; }
    }

    /**
     * Reconcile plain crafting conversions after projecting catalogue endpoints. A native
     * four-unit packing recipe must not feed a nine-unit unpacking recipe. Only consider
     * pairs declared by catalogue unpacking recipes, never infer them from item names.
     * This balance check also runs when duplicate removal is disabled.
     */
    static Map<Identifier, Integer> alignPackingRatios(Map<Identifier, JsonElement> recipes,
            SelectionResolver.RegistryView view, Set<Identifier> excluded, PackConfig config) {
        var tags = new HashMap<Identifier, Set<Identifier>>();
        var byOutput = catalogueStoragePairs(recipes, view, tags);
        if (byOutput.isEmpty()) return Map.of();

        Map<StoragePair, List<Conversion>> groups = new HashMap<>();
        for (var entry : recipes.entrySet()) {
            if (!(entry.getValue() instanceof JsonObject obj)) continue;
            Identifier output = extractResultId(obj);
            var pairs = byOutput.get(output);
            if (pairs == null || !knownKeysOnly(obj.getAsJsonObject("result"), Set.of("id", "count"))) continue;
            var conditions = evaluateConditions(obj.get("neoforge:conditions"), view, tags);
            if (conditions.inactive()) continue;
            var sig = extractSignature(entry.getKey(), obj, conditions, excluded, config);
            if (sig == null || !(sig.type().equals("minecraft:crafting_shaped")
                    || sig.type().equals("minecraft:crafting_shapeless"))) continue;
            // Only resize grids with interchangeable slots. Preserve predicates, components,
            // multi-ingredient recipes and independent machine yields.
            var first = sig.slots().getFirst();
            if (!sig.slots().stream().allMatch(first::equals)) continue;
            var inputs = resolvePlainItemSet(first, view, tags);
            if (inputs == null) continue;
            var result = obj.getAsJsonObject("result");
            int amount = result.has("count") ? result.get("count").getAsInt() : 1;
            for (var pair : pairs) {
                boolean packing = output.equals(pair.packed());
                if (inputs.contains((packing ? pair.unit() : pair.packed()).toString())) {
                    groups.computeIfAbsent(pair, ignored -> new ArrayList<>())
                        .add(new Conversion(sig, packing, sig.slots().size(), amount));
                }
            }
        }

        Map<Identifier, Integer> changed = new TreeMap<>();
        for (var entry : groups.entrySet()) {
            int units = storageValue(entry.getValue());
            if (units <= 0) continue;
            for (var c : entry.getValue()) {
                if (c.recipe().protectedEntry() || c.units() == (long) units * c.blocks()) continue;
                if (!c.packing() && units * c.blocks() > view.maxStackSize(entry.getKey().unit())) continue;
                var id = c.recipe().id();
                var recipe = recipes.get(id).getAsJsonObject().deepCopy();
                if (c.packing()) resizeGrid(recipe, c.recipe(), units);
                else recipe.getAsJsonObject("result").addProperty("count", units * c.blocks());
                recipes.put(id, recipe);
                changed.put(id, units);
            }
        }
        return changed;
    }

    private static Map<Identifier, Set<StoragePair>> catalogueStoragePairs(Map<Identifier, JsonElement> recipes,
            SelectionResolver.RegistryView view, Map<Identifier, Set<Identifier>> tags) {
        Map<Identifier, Set<StoragePair>> byOutput = new HashMap<>();
        for (var entry : recipes.entrySet()) {
            Identifier id = entry.getKey();
            if (!id.getNamespace().equals(ReSource.ID)
                    || !(id.getPath().startsWith("materials/packing/") || id.getPath().startsWith("unpacking/"))
                    || !(entry.getValue() instanceof JsonObject obj)
                    || !"minecraft:crafting_shapeless".equals(stringField(obj, "type"))
                    || !(obj.get("ingredients") instanceof JsonArray inputs) || inputs.size() != 1
                    || !(inputs.get(0) instanceof JsonPrimitive input) || !input.isString()
                    || !(obj.get("result") instanceof JsonObject result) || result.size() != 2
                    || !(result.get("count") instanceof JsonPrimitive count) || !count.isNumber()
                    || (count.getAsDouble() != 4 && count.getAsDouble() != 9)
                    || evaluateConditions(obj.get("neoforge:conditions"), view, tags).inactive()) continue;
            Identifier packed = Identifier.tryParse(input.getAsString());
            Identifier unit = extractResultId(obj);
            if (unit == null || packed == null || packed.equals(unit)) continue;
            var pair = new StoragePair(unit, packed);
            byOutput.computeIfAbsent(unit, ignored -> new HashSet<>()).add(pair);
            byOutput.computeIfAbsent(packed, ignored -> new HashSet<>()).add(pair);
        }
        return byOutput;
    }

    /** Prefer the higher four- or nine-unit value per item, accounting for batch outputs.
     * A cheaper protected route bounds the return to prevent a repeatable gain. */
    private static int storageValue(List<Conversion> conversions) {
        int units = 0;
        int limit = 9;
        for (var c : conversions) {
            if (c.units() == 9L * c.blocks()) units = 9;
            else if (c.units() == 4L * c.blocks()) units = Math.max(units, 4);
            if (c.recipe().protectedEntry() && c.packing()) limit = Math.min(limit, c.units() / c.blocks());
        }
        return Math.min(units, limit);
    }

    private static void resizeGrid(JsonObject recipe, RecipeSignature sig, int units) {
        var ingredient = sig.slots().getFirst();
        if (sig.ordered()) {
            var keys = new JsonObject();
            keys.add("#", ingredient);
            recipe.add("key", keys);
            var pattern = new JsonArray();
            int width = units <= 4 ? Math.min(units, 2) : 3;
            for (int left = units; left > 0; left -= width) {
                int filled = Math.min(width, left);
                pattern.add("#".repeat(filled) + " ".repeat(width - filled));
            }
            recipe.add("pattern", pattern);
        } else {
            var slots = new JsonArray();
            for (int i = 0; i < units; i++) slots.add(ingredient);
            recipe.add("ingredients", slots);
        }
        recipe.getAsJsonObject("result").remove("count");
    }

    private static void deduplicateCoveredRecipes(Map<Identifier, JsonElement> recipes,
                                                  Set<Identifier> affectedOutputs,
                                                  Set<Identifier> rewrittenRecipes,
                                                  SelectionResolver.@Nullable RegistryView view,
                                                  Map<Identifier, Set<Identifier>> tagCache,
                                                  Set<Identifier> protectedRecipes,
                                                  PackConfig config,
                                                  Map<Identifier, Identifier> removed) {
        Map<String, List<RecipeSignature>> byHeader = new LinkedHashMap<>();
        List<RecipeSignature> allSignatures = new ArrayList<>();
        for (var entry : recipes.entrySet()) {
            Identifier id = entry.getKey();
            if (!(entry.getValue() instanceof JsonObject obj)) {
                continue;
            }
            ConditionEval condEval = evaluateConditions(obj.get("neoforge:conditions"), view, tagCache);
            if (condEval.inactive()) {
                continue;
            }
            Identifier outputId = extractResultId(obj);
            if (outputId == null || (!affectedOutputs.contains(outputId) && !rewrittenRecipes.contains(id))) {
                continue;
            }
            RecipeSignature sig = extractSignature(id, obj, condEval, protectedRecipes, config);
            if (sig != null) {
                allSignatures.add(sig);
                byHeader.computeIfAbsent(sig.headerKey(), ignored -> new ArrayList<>()).add(sig);
            }
        }

        Comparator<RecipeSignature> sigOrder = Comparator
            .comparing((RecipeSignature s) -> !s.protectedEntry())
            .thenComparing(s -> !s.rawUnconditional())
            .thenComparing(RecipeSignature::id, BASE_SURVIVOR_ORDER);

        Map<Identifier, @Nullable List<TreeSet<String>>> resolvedCache = new HashMap<>(allSignatures.size() * 2);

        for (List<RecipeSignature> bucket : byHeader.values()) {
            if (bucket.size() < 2) {
                continue;
            }
            bucket.sort(sigOrder);
            for (RecipeSignature sig : bucket) {
                resolvedCache.computeIfAbsent(sig.id(), ignored -> resolveAllSlots(sig.slots(), view, tagCache));
            }
            for (RecipeSignature candidate : bucket) {
                if (candidate.protectedEntry() || !recipes.containsKey(candidate.id())) {
                    continue;
                }
                List<TreeSet<String>> candSets = resolvedCache.get(candidate.id());
                if (candSets == null) {
                    continue;
                }
                for (RecipeSignature broader : bucket) {
                    if (broader.id().equals(candidate.id()) || !recipes.containsKey(broader.id())) {
                        continue;
                    }
                    // Never allow a recipe with unverified runtime conditions to eliminate another recipe.
                    if (!"[]".equals(broader.conditionsKey())) {
                        continue;
                    }
                    List<TreeSet<String>> broaderSets = resolvedCache.get(broader.id());
                    if (broaderSets == null) {
                        continue;
                    }
                    SubsetMatch match = matchSubsets(candidate.ordered(), candSets, broaderSets);
                    if (match == SubsetMatch.STRICT_SUBSET
                            || (match == SubsetMatch.EQUAL && sigOrder.compare(broader, candidate) < 0)) {
                        recipes.remove(candidate.id());
                        removed.put(candidate.id(), broader.id());
                        break;
                    }
                }
            }
        }

        // Cross-type coverage: an unconditional crafting_shapeless recipe accepts any grid arrangement,
        // so it strictly subsumes any unprotected crafting_shaped recipe with the exact same output
        // and an equal or narrower unordered ingredient multiset.
        Map<String, List<RecipeSignature>> shapelessByOutput = new LinkedHashMap<>();
        List<RecipeSignature> shapedCandidates = new ArrayList<>();
        for (RecipeSignature sig : allSignatures) {
            if (!recipes.containsKey(sig.id())) {
                continue;
            }
            if ("minecraft:crafting_shapeless".equals(sig.type()) && "[]".equals(sig.conditionsKey())) {
                shapelessByOutput
                    .computeIfAbsent(sig.resultKey() + "|n=" + sig.slots().size(), ignored -> new ArrayList<>())
                    .add(sig);
            } else if ("minecraft:crafting_shaped".equals(sig.type()) && !sig.protectedEntry()) {
                shapedCandidates.add(sig);
            }
        }
        if (!shapelessByOutput.isEmpty() && !shapedCandidates.isEmpty()) {
            shapelessByOutput.values().forEach(list -> list.sort(sigOrder));
            for (RecipeSignature shaped : shapedCandidates) {
                if (!recipes.containsKey(shaped.id())) {
                    continue;
                }
                List<RecipeSignature> coverers = shapelessByOutput.get(shaped.resultKey() + "|n=" + shaped.slots().size());
                if (coverers == null || coverers.isEmpty()) {
                    continue;
                }
                List<TreeSet<String>> shapedSets = resolvedCache.computeIfAbsent(
                    shaped.id(), ignored -> resolveAllSlots(shaped.slots(), view, tagCache));
                if (shapedSets == null) {
                    continue;
                }
                for (RecipeSignature shapeless : coverers) {
                    if (!recipes.containsKey(shapeless.id())) {
                        continue;
                    }
                    List<TreeSet<String>> shapelessSets = resolvedCache.computeIfAbsent(
                        shapeless.id(), ignored -> resolveAllSlots(shapeless.slots(), view, tagCache));
                    if (shapelessSets == null) {
                        continue;
                    }
                    if (matchSubsets(false, shapedSets, shapelessSets) != SubsetMatch.NONE) {
                        recipes.remove(shaped.id());
                        removed.put(shaped.id(), shapeless.id());
                        break;
                    }
                }
            }
        }
    }

    private enum SubsetMatch { NONE, EQUAL, STRICT_SUBSET }

    private static @Nullable List<TreeSet<String>> resolveAllSlots(List<JsonElement> slots,
                                                                   SelectionResolver.@Nullable RegistryView view,
                                                                   Map<Identifier, Set<Identifier>> tagCache) {
        if (slots.size() > 9) {
            return null;
        }
        List<TreeSet<String>> out = new ArrayList<>(slots.size());
        for (JsonElement slot : slots) {
            TreeSet<String> set = resolvePlainItemSet(slot, view, tagCache);
            if (set == null || set.isEmpty()) {
                return null;
            }
            out.add(set);
        }
        return out;
    }

    private static SubsetMatch matchSubsets(boolean ordered,
                                            List<TreeSet<String>> narrow,
                                            List<TreeSet<String>> broad) {
        if (narrow.size() != broad.size()) return SubsetMatch.NONE;
        if (ordered) {
            boolean strictlyNarrower = false;
            for (int i = 0; i < narrow.size(); i++) {
                TreeSet<String> n = narrow.get(i);
                TreeSet<String> b = broad.get(i);
                if (!b.containsAll(n)) return SubsetMatch.NONE;
                if (b.size() > n.size()) strictlyNarrower = true;
            }
            return strictlyNarrower ? SubsetMatch.STRICT_SUBSET : SubsetMatch.EQUAL;
        }
        boolean[] used = new boolean[broad.size()];
        int[] assigned = new int[narrow.size()];
        if (!matchUnorderedSets(narrow, broad, 0, used, assigned)) {
            return SubsetMatch.NONE;
        }
        boolean strictlyNarrower = false;
        for (int i = 0; i < narrow.size(); i++) {
            if (broad.get(assigned[i]).size() > narrow.get(i).size()) {
                strictlyNarrower = true;
                break;
            }
        }
        return strictlyNarrower ? SubsetMatch.STRICT_SUBSET : SubsetMatch.EQUAL;
    }

    private static boolean matchUnorderedSets(List<TreeSet<String>> narrow,
                                              List<TreeSet<String>> broad,
                                              int idx,
                                              boolean[] used,
                                              int[] assigned) {
        if (idx == narrow.size()) return true;
        TreeSet<String> needed = narrow.get(idx);
        for (int j = 0; j < broad.size(); j++) {
            if (!used[j] && broad.get(j).containsAll(needed)) {
                used[j] = true;
                assigned[idx] = j;
                if (matchUnorderedSets(narrow, broad, idx + 1, used, assigned)) return true;
                used[j] = false;
            }
        }
        return false;
    }

    private static @Nullable RecipeSignature extractSignature(Identifier id, JsonObject recipe,
                                                            ConditionEval condEval, Set<Identifier> protectedRecipes,
                                                            PackConfig config) {
        String rawType = stringField(recipe, "type");
        Identifier parsedType = rawType == null ? null : Identifier.tryParse(rawType);
        String type = parsedType == null ? null : parsedType.toString();
        if (type == null || !(recipe.get("result") instanceof JsonObject resultObj)) {
            return null;
        }
        String resultKey = canonicalResult(resultObj);
        if (resultKey == null) {
            return null;
        }
        boolean prot = isProtected(id, extractResultId(recipe), protectedRecipes, config);
        return switch (type) {
            case "minecraft:crafting_shaped" -> {
                if (!knownKeysOnly(recipe, SHAPED_KEYS)
                        || !(recipe.get("pattern") instanceof JsonArray patternArr) || patternArr.isEmpty()
                        || !(recipe.get("key") instanceof JsonObject keyObj)) yield null;
                List<String> maskRows = new ArrayList<>(patternArr.size());
                List<JsonElement> cellSlots = new ArrayList<>();
                for (JsonElement rowEl : patternArr) {
                    if (!rowEl.isJsonPrimitive() || !rowEl.getAsJsonPrimitive().isString()) yield null;
                    String row = rowEl.getAsString();
                    StringBuilder mask = new StringBuilder(row.length());
                    for (int i = 0; i < row.length(); i++) {
                        char c = row.charAt(i);
                        if (c == ' ') {
                            mask.append(' ');
                            continue;
                        }
                        if (!keyObj.has(String.valueOf(c))) yield null;
                        mask.append('x');
                        cellSlots.add(keyObj.get(String.valueOf(c)));
                    }
                    maskRows.add(mask.toString());
                }
                if (cellSlots.isEmpty()) yield null;
                yield new RecipeSignature(
                    id, type, resultKey,
                    type + "|" + condEval.key() + "|" + resultKey + "|mask=" + String.join("/", maskRows),
                    condEval.key(), condEval.rawUnconditional(), prot, true, cellSlots);
            }
            case "minecraft:crafting_shapeless" -> {
                if (!knownKeysOnly(recipe, SHAPELESS_KEYS)
                        || !(recipe.get("ingredients") instanceof JsonArray arr) || arr.isEmpty()) yield null;
                List<JsonElement> slots = new ArrayList<>(arr.size());
                arr.forEach(slots::add);
                yield new RecipeSignature(
                    id, type, resultKey,
                    type + "|" + condEval.key() + "|" + resultKey + "|n=" + slots.size(),
                    condEval.key(), condEval.rawUnconditional(), prot, false, slots);
            }
            case "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking" -> {
                if (!knownKeysOnly(recipe, COOKING_KEYS)) yield null;
                JsonElement ingredient = recipe.get("ingredient");
                if (ingredient == null) yield null;
                String meta = cookingMeta(type, recipe);
                yield meta == null ? null : new RecipeSignature(
                    id, type, resultKey,
                    type + "|" + condEval.key() + "|" + resultKey + "|" + meta,
                    condEval.key(), condEval.rawUnconditional(), prot, true, List.of(ingredient));
            }
            case "minecraft:stonecutting" -> {
                if (!knownKeysOnly(recipe, STONECUTTING_KEYS)) yield null;
                JsonElement ingredient = recipe.get("ingredient");
                yield ingredient == null ? null : new RecipeSignature(
                    id, type, resultKey,
                    type + "|" + condEval.key() + "|" + resultKey,
                    condEval.key(), condEval.rawUnconditional(), prot, true, List.of(ingredient));
            }
            default -> null;
        };
    }

    private static @Nullable String cookingMeta(String type, JsonObject recipe) {
        double experience = 0.0;
        if (recipe.has("experience")) {
            JsonElement expEl = recipe.get("experience");
            if (!expEl.isJsonPrimitive() || !expEl.getAsJsonPrimitive().isNumber()) return null;
            experience = expEl.getAsDouble();
        }
        int defaultTime = switch (type) {
            case "minecraft:blasting", "minecraft:smoking" -> 100;
            case "minecraft:campfire_cooking" -> 600;
            default -> 200;
        };
        int cookingTime = defaultTime;
        if (recipe.has("cookingtime")) {
            JsonElement timeEl = recipe.get("cookingtime");
            if (!timeEl.isJsonPrimitive() || !timeEl.getAsJsonPrimitive().isNumber()) return null;
            double d = timeEl.getAsDouble();
            int v = timeEl.getAsInt();
            if (d != v) return null;
            cookingTime = v;
        }
        long expBits = Double.doubleToLongBits(experience == 0.0 ? 0.0 : experience);
        return "xp=" + expBits + ";t=" + cookingTime;
    }

    private static Set<Identifier> cachedTagMembers(Identifier tagId,
                                                    SelectionResolver.RegistryView view,
                                                    Map<Identifier, Set<Identifier>> tagCache) {
        return tagCache.computeIfAbsent(tagId, key -> new HashSet<>(view.tagItems(key)));
    }

    /**
     * Resolves a plain item, tag, item array, or {@code neoforge:compound} ingredient into its
     * sorted live item ID set. Returns {@code null} for custom/component ingredients or unresolved
     * tags (or when a tag is encountered with {@code view == null}).
     */
    private static @Nullable TreeSet<String> resolvePlainItemSet(JsonElement element,
                                                                 SelectionResolver.@Nullable RegistryView view,
                                                                 Map<Identifier, Set<Identifier>> tagCache) {
        TreeSet<String> out = new TreeSet<>();
        if (!collectPlainItems(element, view, tagCache, out)) {
            return null;
        }
        return out.isEmpty() ? null : out;
    }

    private static boolean collectPlainItems(JsonElement element,
                                             SelectionResolver.@Nullable RegistryView view,
                                             Map<Identifier, Set<Identifier>> tagCache,
                                             TreeSet<String> out) {
        if (element == null || element.isJsonNull()) {
            return false;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            String raw = element.getAsString();
            if (raw.startsWith("#")) {
                if (view == null) return false;
                Identifier tagId = Identifier.tryParse(raw.substring(1));
                if (tagId == null) return false;
                Set<Identifier> members = cachedTagMembers(tagId, view, tagCache);
                if (members.isEmpty()) return false;
                for (Identifier m : members) {
                    out.add(m.toString());
                }
                return true;
            }
            Identifier itemId = Identifier.tryParse(raw);
            if (itemId == null) return false;
            out.add(itemId.toString());
            return true;
        }
        if (element.isJsonArray()) {
            JsonArray arr = element.getAsJsonArray();
            if (arr.isEmpty()) return false;
            for (JsonElement child : arr) {
                if (!collectPlainItems(child, view, tagCache, out)) return false;
            }
            return true;
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            String type = stringField(obj, "neoforge:ingredient_type");
            JsonArray children = compoundChildren(obj);
            if ("neoforge:compound".equals(type) && obj.size() == 2
                    && children != null && !children.isEmpty()) {
                for (JsonElement child : children) {
                    if (!collectPlainItems(child, view, tagCache, out)) return false;
                }
                return true;
            }
        }
        return false;
    }

    private static @Nullable JsonArray compoundChildren(JsonObject obj) {
        if (obj.get("children") instanceof JsonArray arr) return arr;
        if (obj.get("ingredients") instanceof JsonArray arr) return arr;
        return null;
    }

    static @Nullable String functionalKey(JsonObject recipe) {
        return functionalKey(recipe, canonicalConditions(recipe.get("neoforge:conditions")), null, null);
    }

    private static @Nullable String functionalKey(JsonObject recipe,
                                                  String conditionsKey,
                                                  SelectionResolver.@Nullable RegistryView view,
                                                  @Nullable Map<Identifier, Set<Identifier>> tagCache) {
        String rawType = stringField(recipe, "type");
        Identifier parsedType = rawType == null ? null : Identifier.tryParse(rawType);
        String type = parsedType == null ? null : parsedType.toString();
        if (type == null) {
            return null;
        }
        JsonElement resultEl = recipe.get("result");
        if (!(resultEl instanceof JsonObject resultObj)) {
            return null;
        }
        String resultKey = canonicalResult(resultObj);
        if (resultKey == null) {
            return null;
        }
        return switch (type) {
            case "minecraft:crafting_shaped" -> {
                if (!knownKeysOnly(recipe, SHAPED_KEYS)) yield null;
                String shaped = canonicalShaped(recipe, view, tagCache);
                yield shaped == null ? null : type + "|" + conditionsKey + "|" + resultKey + "|" + shaped;
            }
            case "minecraft:crafting_shapeless" -> {
                if (!knownKeysOnly(recipe, SHAPELESS_KEYS)) yield null;
                String shapeless = canonicalShapeless(recipe, view, tagCache);
                yield shapeless == null ? null : type + "|" + conditionsKey + "|" + resultKey + "|" + shapeless;
            }
            case "minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking" -> {
                if (!knownKeysOnly(recipe, COOKING_KEYS)) yield null;
                String cooking = canonicalCooking(type, recipe, view, tagCache);
                yield cooking == null ? null : type + "|" + conditionsKey + "|" + resultKey + "|" + cooking;
            }
            case "minecraft:stonecutting" -> {
                if (!knownKeysOnly(recipe, STONECUTTING_KEYS)) yield null;
                JsonElement ingredient = recipe.get("ingredient");
                yield ingredient == null ? null
                    : type + "|" + conditionsKey + "|" + resultKey + "|" + canonicalIngredient(ingredient, view, tagCache);
            }
            default -> null;
        };
    }

    private static boolean isProtected(Identifier id, @Nullable Identifier outputId,
                                       Set<Identifier> protectedRecipes, PackConfig config) {
        if (config.protectedMods().contains(id.getNamespace())
                || config.protectedRecipes().contains(id)
                || protectedRecipes.contains(id)) {
            return true;
        }
        // Protect genuine vanilla recipes (vanilla namespace AND vanilla output) while still allowing
        // mod-injected duplicates placed in the minecraft namespace for modded/unified outputs.
        return "minecraft".equals(id.getNamespace())
            && outputId != null && "minecraft".equals(outputId.getNamespace());
    }

    private static int namespacePriority(Identifier id) {
        if ("minecraft".equals(id.getNamespace())) {
            return 0;
        }
        if (ReSource.ID.equals(id.getNamespace())) {
            return 1;
        }
        return 2;
    }

    private static boolean knownKeysOnly(JsonObject obj, Set<String> allowed) {
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) {
                return false;
            }
        }
        return true;
    }

    private static @Nullable Identifier extractResultId(JsonObject recipe) {
        if (!(recipe.get("result") instanceof JsonObject result)) {
            return null;
        }
        String id = stringField(result, "id");
        return id == null ? null : Identifier.tryParse(id);
    }

    private static @Nullable String canonicalResult(JsonObject result) {
        String id = stringField(result, "id");
        Identifier parsed = id == null ? null : Identifier.tryParse(id);
        if (parsed == null) {
            return null;
        }
        int count = 1;
        if (result.has("count")) {
            JsonElement countEl = result.get("count");
            if (!countEl.isJsonPrimitive() || !countEl.getAsJsonPrimitive().isNumber()) {
                return null;
            }
            double d = countEl.getAsDouble();
            int v = countEl.getAsInt();
            if (d != v || v < 1) {
                return null;
            }
            count = v;
        }
        StringBuilder out = new StringBuilder();
        out.append(parsed).append('*').append(count);
        TreeMap<String, JsonElement> extra = new TreeMap<>();
        for (var entry : result.entrySet()) {
            String k = entry.getKey();
            if (!"id".equals(k) && !"count".equals(k)) {
                extra.put(k, entry.getValue());
            }
        }
        if (!extra.isEmpty()) {
            out.append('{');
            for (var entry : extra.entrySet()) {
                out.append(entry.getKey()).append('=').append(canonicalJson(entry.getValue())).append(',');
            }
            out.append('}');
        }
        return out.toString();
    }

    private static String canonicalConditions(@Nullable JsonElement conditions) {
        if (conditions == null || conditions.isJsonNull()) {
            return "[]";
        }
        if (conditions.isJsonArray()) {
            JsonArray arr = conditions.getAsJsonArray();
            if (arr.isEmpty()) {
                return "[]";
            }
            List<String> items = new ArrayList<>(arr.size());
            for (JsonElement el : arr) {
                items.add(canonicalJson(el));
            }
            items.sort(Comparator.naturalOrder());
            return "[" + String.join(",", items) + "]";
        }
        return canonicalJson(conditions);
    }

    private static @Nullable String canonicalShaped(JsonObject recipe,
                                                    SelectionResolver.@Nullable RegistryView view,
                                                    @Nullable Map<Identifier, Set<Identifier>> tagCache) {
        if (!(recipe.get("pattern") instanceof JsonArray patternArr) || patternArr.isEmpty()) {
            return null;
        }
        if (!(recipe.get("key") instanceof JsonObject keyObj)) {
            return null;
        }
        // Normalize by exact cell grid using canonical ingredient keys so different symbol aliasing
        // (e.g. "aba" where a == b vs "aaa") produces identical functional keys.
        Map<String, Character> byIng = new LinkedHashMap<>();
        char nextSymbol = 'a';
        List<String> rows = new ArrayList<>(patternArr.size());
        for (JsonElement rowEl : patternArr) {
            if (!rowEl.isJsonPrimitive() || !rowEl.getAsJsonPrimitive().isString()) {
                return null;
            }
            String row = rowEl.getAsString();
            StringBuilder normalized = new StringBuilder(row.length());
            for (int i = 0; i < row.length(); i++) {
                char c = row.charAt(i);
                if (c == ' ') {
                    normalized.append(' ');
                    continue;
                }
                if (!keyObj.has(String.valueOf(c))) {
                    return null;
                }
                String ingKey = canonicalIngredient(keyObj.get(String.valueOf(c)), view, tagCache);
                Character mapped = byIng.get(ingKey);
                if (mapped == null) {
                    mapped = nextSymbol++;
                    byIng.put(ingKey, mapped);
                }
                normalized.append(mapped);
            }
            rows.add(normalized.toString());
        }
        StringBuilder out = new StringBuilder();
        out.append("pat=").append(String.join("/", rows)).append(";key=");
        for (var entry : byIng.entrySet()) {
            out.append(entry.getValue()).append(':').append(entry.getKey()).append(';');
        }
        return out.toString();
    }

    private static @Nullable String canonicalShapeless(JsonObject recipe,
                                                       SelectionResolver.@Nullable RegistryView view,
                                                       @Nullable Map<Identifier, Set<Identifier>> tagCache) {
        if (!(recipe.get("ingredients") instanceof JsonArray arr) || arr.isEmpty()) {
            return null;
        }
        List<String> items = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            items.add(canonicalIngredient(el, view, tagCache));
        }
        items.sort(Comparator.naturalOrder());
        return "ing=[" + String.join(",", items) + "]";
    }

    private static @Nullable String canonicalCooking(String type, JsonObject recipe,
                                                     SelectionResolver.@Nullable RegistryView view,
                                                     @Nullable Map<Identifier, Set<Identifier>> tagCache) {
        JsonElement ingredient = recipe.get("ingredient");
        if (ingredient == null) {
            return null;
        }
        String meta = cookingMeta(type, recipe);
        if (meta == null) {
            return null;
        }
        return "ing=" + canonicalIngredient(ingredient, view, tagCache) + ";" + meta;
    }

    static String canonicalIngredient(JsonElement element) {
        return canonicalIngredient(element, null, null);
    }

    private static String canonicalIngredient(JsonElement element,
                                              SelectionResolver.@Nullable RegistryView view,
                                              @Nullable Map<Identifier, Set<Identifier>> tagCache) {
        if (view != null && tagCache != null) {
            TreeSet<String> resolved = resolvePlainItemSet(element, view, tagCache);
            if (resolved != null && !resolved.isEmpty()) {
                return "items[" + String.join(",", resolved) + "]";
            }
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            return quote(element.getAsString());
        }
        if (element.isJsonArray()) {
            JsonArray arr = element.getAsJsonArray();
            TreeSet<String> choices = new TreeSet<>();
            boolean allStrings = !arr.isEmpty();
            for (JsonElement item : arr) {
                if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                    choices.add(item.getAsString());
                } else {
                    allStrings = false;
                    break;
                }
            }
            if (allStrings) {
                if (choices.size() == 1) {
                    return quote(choices.first());
                }
                List<String> quoted = new ArrayList<>(choices.size());
                for (String choice : choices) {
                    quoted.add(quote(choice));
                }
                return "[" + String.join(",", quoted) + "]";
            }
            return canonicalJson(element);
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            String ingredientType = stringField(obj, "neoforge:ingredient_type");
            JsonArray children = compoundChildren(obj);
            if ("neoforge:compound".equals(ingredientType) && obj.size() == 2 && children != null) {
                TreeSet<String> normalized = new TreeSet<>();
                for (JsonElement child : children) {
                    normalized.add(canonicalIngredient(child, view, tagCache));
                }
                return "compound[" + String.join(",", normalized) + "]";
            }
        }
        return canonicalJson(element);
    }

    private static String canonicalJson(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return "null";
        }
        if (element.isJsonPrimitive()) {
            JsonPrimitive prim = element.getAsJsonPrimitive();
            if (prim.isString()) {
                return quote(prim.getAsString());
            }
            if (prim.isBoolean()) {
                return prim.getAsBoolean() ? "true" : "false";
            }
            double d = prim.getAsDouble();
            long l = (long) d;
            if (d == l) {
                return Long.toString(l);
            }
            return Double.toString(d);
        }
        if (element.isJsonArray()) {
            JsonArray arr = element.getAsJsonArray();
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < arr.size(); i++) {
                if (i > 0) out.append(',');
                out.append(canonicalJson(arr.get(i)));
            }
            return out.append(']').toString();
        }
        JsonObject obj = element.getAsJsonObject();
        TreeMap<String, JsonElement> sorted = new TreeMap<>();
        for (var entry : obj.entrySet()) {
            sorted.put(entry.getKey(), entry.getValue());
        }
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (var entry : sorted.entrySet()) {
            if (!first) out.append(',');
            first = false;
            out.append(quote(entry.getKey())).append(':').append(canonicalJson(entry.getValue()));
        }
        return out.append('}').toString();
    }

    private static String quote(String s) {
        StringBuilder out = new StringBuilder(s.length() + 2);
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') out.append('\\');
            out.append(c);
        }
        return out.append('"').toString();
    }

    private static @Nullable String stringField(JsonObject obj, String field) {
        JsonElement el = obj.get(field);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? el.getAsString() : null;
    }
}
