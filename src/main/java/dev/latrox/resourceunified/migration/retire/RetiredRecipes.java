package dev.latrox.resourceunified.migration.retire;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ConditionContext;

/** Captures the active machine definitions, including recipes injected after data-pack loading. */
public final class RetiredRecipes {
    private static final String CONDITIONS = "neoforge:conditions";
    private static final String PROBE_ITEM = "resourceunified:missing_retirement_probe_item";

    private RetiredRecipes() {}

    public static void capture(MinecraftServer server, Set<String> retiring, Map<String, String> items,
                               Map<String, JsonElement> resources) throws IOException {
        if (retiring.isEmpty()) return;
        if (BuiltInRegistries.ITEM.containsKey(Identifier.parse(PROBE_ITEM))) {
            throw new IOException("Reserved migration probe ID is already registered: " + PROBE_ITEM);
        }
        // Surviving machines can directly encode another provider's variant of the very
        // same form. Include those recipes even if the departing namespace never appears.
        var adoptedForms = new HashSet<String>();
        items.forEach((source, target) -> { if (fromRetired(source, retiring)) adoptedForms.add(target); });
        var affected = new HashSet<>(retiring);
        items.forEach((source, target) -> { if (!source.equals(target) && adoptedForms.contains(target)) affected.add(source); });
        var referencedTags = new HashSet<String>();
        var ops = server.reloadableRegistries().lookup().createSerializationContext(JsonOps.INSTANCE);
        var manager = server.getResourceManager();
        boolean preserveOverrides = retiring.contains("almostunified");
        var liveIds = new HashSet<Identifier>();
        var errors = new TreeMap<String, String>();
        for (var holder : server.getRecipeManager().getRecipes()) {
            var id = holder.id().identifier();
            liveIds.add(id);
            try {
                captureRecipe(server, holder, manager, ops, retiring, affected, items, referencedTags, preserveOverrides, resources);
            } catch (IOException | RuntimeException e) {
                errors.put(id.toString(), String.valueOf(e.getMessage()));
            }
        }
        if (!errors.isEmpty()) {
            var examples = errors.entrySet().stream().limit(20).map(e -> e.getKey() + " (" + e.getValue() + ")").toList();
            throw new IOException("Cannot retain " + errors.size() + " active recipes: " + String.join("; ", examples));
        }
        captureItemTags(server, retiring, items, referencedTags, resources);
        if (preserveOverrides) {
            var conditions = new ConditionContext(List.of(), server.registryAccess(), server.reloadableRegistries().lookup(),
                server.overworld().enabledFeatures());
            captureSuppressed(manager, liveIds, retiring, new ConditionalOps<>(ops, conditions), resources);
        }
    }

    private static void captureRecipe(MinecraftServer server, RecipeHolder<?> holder, ResourceManager manager, DynamicOps<JsonElement> ops,
                                      Set<String> retiring, Set<String> affected, Map<String, String> items,
                                      Set<String> referencedTags, boolean preserveOverrides,
                                      Map<String, JsonElement> resources) throws IOException {
        var id = holder.id().identifier();
        var file = id.withPath(path -> "recipe/" + path + ".json");
        var source = manager.getResource(file).orElse(null);
        boolean owned = retiring.contains(id.getNamespace()) || suppliedBy(source, retiring);
        var raw = read(source);
        var rawConditions = raw == null ? null : raw.get(CONDITIONS);
        boolean conditional = mentions(rawConditions, retiring);
        var encoded = checked(() -> Recipe.CODEC.encodeStart(ops, holder.value()));
        if (encoded.error().isPresent()) {
            // Some third-party runtime recipe types cannot encode. A source file that
            // establishes independence lets those recipes remain with their active provider.
            if (owned || conditional || mentions(raw, affected) || raw == null || preserveOverrides) {
                throw new IOException("Cannot capture active recipe " + id + ": " + encoded.error().get().message());
            }
            return;
        }
        JsonObject recipe = encoded.getOrThrow().getAsJsonObject();
        String serializer = recipe.get("type").getAsString();
        if (retiring.contains(Identifier.parse(serializer).getNamespace())) {
            throw new IOException("Recipe " + id + " still needs retiring serializer " + serializer);
        }
        boolean references = mentions(recipe, affected);
        // A surviving provider's recipe can be conditional or already rewritten by a
        // recipe event. Pin its live definition if the original needs the retiring provider.
        if (!owned && !conditional && !references && !mentions(raw, affected)
                && !(preserveOverrides && differsFromResource(ops, raw, recipe))) return;
        if (RetiredRecipesDerived.regenerated(server, holder, recipe, ops)) return;
        var dependencies = new TreeSet<String>();
        addDependency(serializer, retiring, dependencies);
        addDependency(id.toString(), retiring, dependencies);
        var rewrite = new Rewrite(id, recipe, ops, retiring, items, referencedTags, dependencies);
        rewrite.visit(recipe, "");
        var validated = checked(() -> Recipe.CODEC.parse(ops, recipe));
        if (validated.error().isPresent()) {
            throw new IOException("Invalid migrated recipe " + id + ": " + validated.error().get().message());
        }
        addConditions(recipe, rawConditions, retiring, items, dependencies, id);
        collectConditionTags(rawConditions, referencedTags);
        put(resources, "data/" + id.getNamespace() + "/" + file.getPath(), recipe);
    }

    /** Third-party recipe codecs can throw during encode, decode or a negative field probe.
     * Treat throws as codec errors so inspection is scoped to the individual recipe. */
    private static <T> DataResult<T> checked(Supplier<DataResult<T>> action) {
        try {
            return action.get();
        } catch (RuntimeException e) {
            return DataResult.error(() -> e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static JsonObject read(Resource resource) throws IOException {
        if (resource == null) return null;
        try (var reader = resource.openAsReader()) {
            var element = JsonParser.parseReader(reader);
            return element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            throw new IOException("Unreadable recipe in " + resource.sourcePackId(), e);
        }
    }

    private static boolean suppliedBy(Resource resource, Set<String> retiring) {
        if (resource == null) return false;
        String pack = resource.sourcePackId();
        return retiring.stream().anyMatch(mod -> pack.equals("mod/" + mod) || pack.equals(mod));
    }

    private static boolean differsFromResource(DynamicOps<JsonElement> ops, JsonObject raw, JsonObject live) {
        if (raw == null) return true;
        var original = checked(() -> Recipe.CODEC.parse(ops, raw)).result();
        return original.isEmpty() || checked(() -> Recipe.CODEC.encodeStart(ops, original.get())).result().filter(live::equals).isEmpty();
    }

    private static void captureSuppressed(ResourceManager manager, Set<Identifier> live, Set<String> retiring,
                                          DynamicOps<JsonElement> ops, Map<String, JsonElement> resources) throws IOException {
        // Only pin a missing definition if its unmodified serializer and current conditions
        // would actually load it. An inactive optional machine remains free to activate later.
        var conditional = ConditionalOps.createConditionalCodec(Recipe.CODEC);
        for (var entry : manager.listResources("recipe", file -> file.getPath().endsWith(".json")).entrySet()) {
            var file = entry.getKey();
            var id = file.withPath(path -> path.substring("recipe/".length(), path.length() - ".json".length()));
            if (live.contains(id) || retiring.contains(id.getNamespace()) || suppliedBy(entry.getValue(), retiring)) continue;
            var raw = read(entry.getValue());
            if (raw == null || checked(() -> conditional.parse(ops, raw)).result().flatMap(v -> v).isEmpty()) continue;
            var disabled = new JsonObject();
            var conditions = new JsonArray();
            conditions.add(never());
            disabled.add(CONDITIONS, conditions);
            put(resources, "data/" + file.getNamespace() + "/" + file.getPath(), disabled);
        }
    }

    // A surviving mod can contribute a tag only while a retiring provider is present.
    // Such a tag can determine whether a recipe loads without appearing in any ingredient.
    private static void collectConditionTags(JsonElement node, Set<String> tags) {
        if (node == null) return;
        if (node.isJsonArray()) {
            for (var child : node.getAsJsonArray()) collectConditionTags(child, tags);
        } else if (node.isJsonObject()) {
            var object = node.getAsJsonObject();
            if (new JsonPrimitive("neoforge:tag_empty").equals(object.get("type"))
                    && (!object.has("registry") || new JsonPrimitive("minecraft:item").equals(object.get("registry")))
                    && object.has("tag") && object.get("tag").isJsonPrimitive()) {
                var tag = Identifier.tryParse(object.get("tag").getAsString());
                if (tag != null && BuiltInRegistries.ITEM.get(net.minecraft.tags.TagKey.create(Registries.ITEM, tag)).isPresent()) {
                    tags.add(tag.toString());
                }
            } else {
                for (var child : object.asMap().values()) collectConditionTags(child, tags);
            }
        }
    }

    private static void addConditions(JsonObject recipe, JsonElement original, Set<String> retiring,
                                      Map<String, String> items, Set<String> dependencies, Identifier id) throws IOException {
        var conditions = new JsonArray();
        if (original != null) {
            if (!original.isJsonArray()) throw new IOException("Invalid recipe conditions: " + id);
            for (var value : original.getAsJsonArray()) {
                conditions.add(rewriteCondition(value, retiring, items, id));
            }
        }
        for (String mod : dependencies) {
            var loaded = condition("neoforge:mod_loaded");
            loaded.addProperty("modid", mod);
            if (!conditions.contains(loaded)) conditions.add(loaded);
        }
        if (!conditions.isEmpty()) recipe.add(CONDITIONS, conditions);
    }

    private static JsonObject never() {
        var never = condition("neoforge:not");
        never.add("value", gameLoaded());
        return never;
    }

    private static JsonObject gameLoaded() {
        var always = condition("neoforge:mod_loaded");
        always.addProperty("modid", "minecraft");
        return always;
    }

    private static JsonObject condition(String type) {
        var result = new JsonObject();
        result.addProperty("type", type);
        return result;
    }

    private static JsonElement rewriteCondition(JsonElement value, Set<String> retiring,
                                                Map<String, String> items, Identifier recipe) throws IOException {
        if (!mentions(value, retiring)) return value.deepCopy();
        if (value.isJsonObject()) {
            var c = value.getAsJsonObject().deepCopy();
            String type = c.has("type") ? c.get("type").getAsString() : "";
            if (type.equals("neoforge:mod_loaded") && retiring.contains(c.get("modid").getAsString())) {
                return gameLoaded();
            }
            if (type.equals("neoforge:registered") && c.has("registry") && c.has("value")) {
                var registry = switch (c.get("registry").getAsString()) {
                    case "minecraft:item" -> BuiltInRegistries.ITEM;
                    case "minecraft:block" -> BuiltInRegistries.BLOCK;
                    default -> null;
                };
                String key = c.get("value").getAsString();
                if (registry != null && fromRetired(key, retiring)) {
                    String target = items.get(key);
                    if (!registry.containsKey(Identifier.parse(key))) return never();
                    if (target != null && registry.containsKey(Identifier.parse(target))) {
                        c.addProperty("value", target);
                        return c;
                    }
                }
            }
            if (type.equals("neoforge:item_exists") && c.has("item")) {
                String original = c.get("item").getAsString();
                if (items.containsKey(original)) {
                    c.addProperty("item", items.get(original));
                    return c;
                }
            }
            if (type.equals("neoforge:tag_empty")) return c;
            if (type.equals("neoforge:not") && c.has("value")) {
                c.add("value", rewriteCondition(c.get("value"), retiring, items, recipe));
                return c;
            }
            if ((type.equals("neoforge:and") || type.equals("neoforge:or")) && c.has("values")) {
                var out = new JsonArray();
                for (var member : c.getAsJsonArray("values")) out.add(rewriteCondition(member, retiring, items, recipe));
                c.add("values", out);
                return c;
            }
        }
        throw new IOException("Recipe " + recipe + " has an unsupported provider-specific load condition " + value);
    }

    private static void addDependency(String value, Set<String> retiring, Set<String> dependencies) {
        var id = Identifier.tryParse(value);
        if (id == null) return;
        String mod = id.getNamespace();
        if (!Set.of("minecraft", "neoforge", "resourceunified").contains(mod) && !retiring.contains(mod)
                && ModList.get().isLoaded(mod)) dependencies.add(mod);
    }

    private static boolean mentions(JsonElement json, Set<String> retiring) {
        if (json == null) return false;
        if (json.isJsonArray()) {
            for (var member : json.getAsJsonArray()) if (mentions(member, retiring)) return true;
        } else if (json.isJsonObject()) {
            for (var member : json.getAsJsonObject().entrySet()) {
                if (fromRetired(member.getKey(), retiring) || mentions(member.getValue(), retiring)) return true;
            }
        } else if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
            String name = json.getAsString();
            return retiring.contains(name) || fromRetired(name, retiring);
        }
        return false;
    }

    private static boolean fromRetired(String id, Set<String> retiring) {
        String name = id.startsWith("#") ? id.substring(1) : id;
        int split = name.indexOf(':');
        return split > 0 && retiring.contains(name.substring(0, split));
    }

    private static void captureItemTags(MinecraftServer server, Set<String> retiring, Map<String, String> items,
                                        Set<String> referenced, Map<String, JsonElement> resources) throws IOException {
        var registry = server.registryAccess().lookupOrThrow(Registries.ITEM);
        for (var tag : registry.getTags().toList()) {
            var id = tag.key().location();
            var path = id.withPath(name -> "tags/item/" + name + ".json");
            boolean owned = referenced.contains(id.toString()) || retiring.contains(id.getNamespace()) || server.getResourceManager().getResourceStack(path)
                .stream().anyMatch(source -> suppliedBy(source, retiring));
            var additions = new TreeSet<String>();
            for (Holder<?> holder : tag) {
                String source = holder.unwrapKey().orElseThrow().identifier().toString();
                String target = items.getOrDefault(source, source);
                if (fromRetired(target, retiring)) throw new IOException("Item tag #" + id + " lacks a target for " + source);
                if (owned || !target.equals(source)) additions.add(target);
            }
            if (!owned && additions.isEmpty()) continue;
            var values = new JsonArray();
            for (var target : additions) {
                var optional = new JsonObject();
                optional.addProperty("id", target);
                optional.addProperty("required", false);
                values.add(optional);
            }
            var json = new JsonObject();
            json.add("values", values);
            put(resources, "data/" + id.getNamespace() + "/" + path.getPath(), json);
        }
        for (String id : referenced) {
            if (fromRetired(id, retiring) && !resources.containsKey("data/" + Identifier.parse(id).getNamespace()
                    + "/tags/item/" + Identifier.parse(id).getPath() + ".json")) {
                throw new IOException("Unknown retiring ingredient tag #" + id);
            }
        }
    }

    private static void put(Map<String, JsonElement> data, String path, JsonObject value) throws IOException {
        var existing = data.putIfAbsent(path, value);
        if (existing != null && !existing.equals(value)) throw new IOException("Conflicting captured resource " + path);
    }

    /** The loaded serializer itself checks that the individual JSON leaf is an item reference.
     * This also handles third-party, nested machine result codecs without mistaking chemical
     * names, arbitrary ingredient predicates, display data or fluid IDs for item stacks. */
    private record Rewrite(Identifier id, JsonObject root, DynamicOps<JsonElement> ops, Set<String> retiring,
                           Map<String, String> items, Set<String> tags, Set<String> dependencies) {
        void visit(JsonElement node, String path) throws IOException {
            if (node.isJsonObject()) {
                var object = node.getAsJsonObject();
                for (var key : List.copyOf(object.keySet())) {
                    if (fromRetired(key, retiring)) throw problem("unsupported provider-specific field " + key);
                    if (path.isEmpty() && key.equals("group")) continue; // Free-text recipe-book group
                    visitValue(object.get(key), v -> object.add(key, v), path + "/" + key);
                }
            } else if (node.isJsonArray()) {
                var array = node.getAsJsonArray();
                for (int i = 0; i < array.size(); i++) {
                    int slot = i;
                    visitValue(array.get(i), v -> array.set(slot, v), path + "/[]");
                }
            }
        }

        private void visitValue(JsonElement value, Consumer<JsonElement> set, String path) throws IOException {
            // JAOPCA's WrappedIngredient delegates test/items/isSimple to the nested ingredient.
            // Validate that the enclosing serializer actually decodes this location as an ingredient.
            if (retiring.contains("jaopca") && value.isJsonObject()) {
                var object = value.getAsJsonObject();
                var type = object.get("neoforge:ingredient_type");
                if (type != null && type.isJsonPrimitive() && type.getAsString().equals("jaopca:wrapped")
                        && object.size() == 2 && object.has("wrapped")) {
                    var wrapped = object.get("wrapped");
                    var invalid = object.deepCopy();
                    invalid.addProperty("neoforge:ingredient_type", PROBE_ITEM);
                    set.accept(invalid);
                    var failed = checked(() -> Recipe.CODEC.parse(ops, root)).error();
                    set.accept(value);
                    if (failed.isEmpty() || !(isVanillaIngredient(path)
                            || (failed.get().message().contains(PROBE_ITEM) && failed.get().message().contains("ingredient")))) {
                        throw problem("unverified wrapped ingredient at " + path);
                    }
                    set.accept(wrapped);
                    visitValue(wrapped, set, path);
                    return;
                }
            }
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                visit(value, path);
                return;
            }
            String name = value.getAsString();
            if (name.startsWith("#")) {
                tags.add(name.substring(1));
                return;
            }
            String target = items.get(name);
            if (target == null || target.equals(name)) {
                addDependency(name, retiring, dependencies);
                if (fromRetired(name, retiring)) throw problem("unresolved provider reference " + name);
                return;
            }
            if (fromRetired(target, retiring) || !BuiltInRegistries.ITEM.containsKey(Identifier.parse(target)))
                throw problem("unavailable target " + target + " for " + name);
            set.accept(new JsonPrimitive(PROBE_ITEM));
            var error = checked(() -> Recipe.CODEC.parse(ops, root)).error();
            set.accept(value);
            String reason = error.isPresent() ? error.get().message() : "";
            if (!reason.contains(Registries.ITEM.toString() + ": " + PROBE_ITEM)
                    && !reason.contains("ResourceKey[minecraft:item / " + PROBE_ITEM + "]")
                    && !isVanillaIngredient(path) && !isKnownItemField(path)) {
                throw problem("field " + path + " containing " + name + " is not a verified item reference (" + reason + ")");
            }
            set.accept(new JsonPrimitive(target));
            addDependency(target, retiring, dependencies);
        }

        // These machine codecs accept free-form identifiers. Their consumers explicitly
        // look them up as items: FiltrationPlantScreen.getRecipeIcon and the FTB Industrial
        // RefiningRecipeGenerator's select/choose methods. Material IDs, names and costs are distinct.
        private boolean isKnownItemField(String path) {
            return switch (root.get("type").getAsString()) {
                case "energizedpower:filtration_plant" -> path.equals("/icon");
                case "ftbic:refining_material" -> Set.of("/definition/ore_input", "/definition/raw_input",
                    "/definition/raw_block_input", "/definition/raw_output", "/definition/ingot").contains(path);
                // Integrated Dynamics swallows the individual invalid output then throws from
                // its constructor when no output remains. CyclopsCore decodes exactly these
                // paths as an ItemStackTemplate, independently of the adjacent fluid outputs.
                case "integrateddynamics:squeezer", "integrateddynamics:mechanical_squeezer" ->
                    path.equals("/output_items/[]/item/id");
                case "integrateddynamics:drying_basin", "integrateddynamics:mechanical_drying_basin" ->
                    path.equals("/output_item/id");
                default -> false;
            };
        }

        // Vanilla compound/list codecs sometimes discard their element error and report only
        // an empty ingredient list. Their precise input slots are nevertheless typed by the game.
        private boolean isVanillaIngredient(String path) {
            String type = root.get("type").getAsString();
            if (type.equals("minecraft:crafting_shapeless")) return path.matches("/ingredients/\\[\\](?:/\\[\\])?");
            if (type.equals("minecraft:crafting_shaped")) return path.matches("/key/.(?:/\\[\\])?");
            return Set.of("minecraft:smelting", "minecraft:blasting", "minecraft:smoking", "minecraft:campfire_cooking",
                "minecraft:stonecutting").contains(type) && (path.equals("/ingredient") || path.equals("/ingredient/[]"));
        }

        private IOException problem(String message) { return new IOException("Recipe " + id + ": " + message); }
    }
}
