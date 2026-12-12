package dev.latrox.resourceunified.pack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.DeferredOreWrites;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.migration.MaterialCandidates;
import dev.latrox.resourceunified.migration.WorldMigration;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.commands.Commands;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.event.DefaultDataComponentsBoundEvent;
import net.neoforged.neoforge.event.ModifyRecipeJsonsEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Executes active pack-author selections across declared gameplay uses (recipes, loot,
 * item pickup), maintains live diagnostics, and exposes inspection commands.
 *
 * <p>Recipe output rewriting is strictly scoped to verified item-output recipe serializers
 * and explicit pack-declared {@code recipe_adapters}. Unknown serializers and non-item
 * (fluid, chemical, gas, slurry) output payloads are left untouched.
 */
public final class PackGameplayHooks {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static final String AUDIT_FILENAME = "resourceunified-audit.json";

    private static final Set<String> NON_ITEM_OUTPUT_KEYS = Set.of(
        "fluid", "chemical", "gas", "slurry", "infuse_type", "pigment", "mb");
    private static final Set<String> MATERIAL_RECIPE_TYPES = Set.of("minecraft:crafting_shaped",
        "minecraft:crafting_shapeless", "minecraft:smelting", "minecraft:blasting");

    private static final Map<Identifier, List<String>> BUILT_IN_RECIPE_ADAPTERS = buildBuiltInAdapters();

    private static volatile List<PackConfig.RecipeAdapterDeclaration> datapackRecipeAdapters = List.of();
    private static final AtomicReference<SelectionResolver.ResolutionSnapshot> LIVE_RESOLUTION =
        new AtomicReference<>(SelectionResolver.ResolutionSnapshot.EMPTY);
    private static volatile Map<Item, List<Item>> canonicalToReplacedSources = Map.of();
    private static volatile Map<Identifier, Identifier> cachedClientReplacements = Map.of();
    private static volatile Map<Item, SelectionResolver.ReplacementTarget> cachedInventoryItems = Map.of();

    private static volatile Set<Identifier> activeForms = Set.of();

    public static Set<Identifier> activeForms() {
        return activeForms;
    }

    /** Returns whether {@code recipeId} was intentionally removed by ReSource's deduplicator in the last reload. */
    public static boolean wasDeduplicated(Identifier recipeId) {
        return recipeId != null && DEDUPLICATED_RECIPE_IDS.contains(recipeId);
    }

    public static List<Item> replacedSourcesForCanonical(Item canonical) {
        return canonicalToReplacedSources.getOrDefault(canonical, List.of());
    }

    public static void loadDatapackRecipeAdapters(ResourceManager resourceManager) {
        List<PackConfig.RecipeAdapterDeclaration> loaded = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        var resources = new TreeMap<Identifier, net.minecraft.server.packs.resources.Resource>(
            Comparator.comparing(Identifier::toString));
        resources.putAll(resourceManager.listResources(
            "resourceunified/recipe_adapters", id -> id.getPath().endsWith(".json")));
        for (var entry : resources.entrySet()) {
            try (var reader = entry.getValue().openAsReader()) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[2048];
                int read;
                while ((read = reader.read(buf)) >= 0) {
                    sb.append(buf, 0, read);
                }
                loaded.addAll(PackConfig.parseDatapackRecipeAdapters(sb.toString(), entry.getKey().toString(), warnings));
            } catch (IOException ex) {
                warnings.add(entry.getKey() + ": failed to read (" + ex.getMessage() + ")");
            }
        }
        for (String w : warnings) {
            LOGGER.warn("ReSource datapack recipe_adapter: {}", w);
        }
        datapackRecipeAdapters = List.copyOf(loaded);
        if (!loaded.isEmpty()) {
            LOGGER.info("ReSource loaded {} datapack recipe adapter(s) from {} file(s)", loaded.size(), resources.size());
        }
        RecipeReferenceScanner.refresh(resourceManager, FMLPaths.GAMEDIR.get());
    }

    private static void rebuildCanonicalReverseIndex(SelectionResolver.ResolutionSnapshot snapshot) {
        Map<Identifier, Identifier> combined = new TreeMap<>();
        snapshot.inventoryReplacements().forEach((src, tgt) -> {
            if (!src.equals(tgt.targetId())) combined.put(src, tgt.targetId());
        });
        snapshot.pickupReplacements().forEach((src, tgt) -> {
            if (!src.equals(tgt.targetId())) combined.put(src, tgt.targetId());
        });
        snapshot.lootReplacements().forEach((src, tgt) -> {
            if (!src.equals(tgt.targetId())) combined.put(src, tgt.targetId());
        });
        snapshot.recipeReplacements().forEach((src, tgt) -> {
            if (!src.equals(tgt.targetId())) combined.put(src, tgt.targetId());
        });
        cachedClientReplacements = combined.isEmpty() ? Map.of() : Map.copyOf(combined);
        if (snapshot.inventoryReplacements().isEmpty()) {
            cachedInventoryItems = Map.of();
        } else {
            Map<Item, SelectionResolver.ReplacementTarget> byItem = new IdentityHashMap<>();
            snapshot.inventoryReplacements().forEach((srcId, tgt) -> {
                if (srcId.equals(tgt.targetId())) return;
                Item src = BuiltInRegistries.ITEM.get(srcId).map(Holder.Reference::value).orElse(null);
                if (src != null) byItem.put(src, tgt);
            });
            cachedInventoryItems = byItem;
        }
        if (combined.isEmpty()) {
            canonicalToReplacedSources = Map.of();
            return;
        }
        Map<Item, List<Item>> reverse = new HashMap<>();
        combined.forEach((srcId, dstId) -> {
            if (srcId.equals(dstId)) return;
            Item src = BuiltInRegistries.ITEM.get(srcId).map(Holder.Reference::value).orElse(null);
            Item dst = BuiltInRegistries.ITEM.get(dstId).map(Holder.Reference::value).orElse(null);
            if (src != null && dst != null && src != dst) {
                reverse.computeIfAbsent(dst, ignored -> new ArrayList<>()).add(src);
            }
        });
        Map<Item, List<Item>> immutable = new HashMap<>(reverse.size());
        reverse.forEach((k, v) -> immutable.put(k, List.copyOf(v)));
        canonicalToReplacedSources = Collections.unmodifiableMap(immutable);
    }

    /** Server-side canonical item replacements exposed for client-side viewer visibility and slot projection. */
    public static Map<Identifier, Identifier> clientReplacements() {
        return cachedClientReplacements;
    }

    private static final Map<ServerPlayer, Integer> OBSERVED_INVENTORY =
        Collections.synchronizedMap(new WeakHashMap<>());

    private static final AtomicInteger RECIPES_SCANNED = new AtomicInteger();
    private static final AtomicInteger RECIPES_REWRITTEN = new AtomicInteger();
    private static final AtomicInteger RECIPES_DEDUPLICATED = new AtomicInteger();
    private static final AtomicInteger RECIPES_UNHANDLED_TYPE = new AtomicInteger();
    private static final AtomicInteger RECIPES_SKIPPED_NON_ITEM = new AtomicInteger();
    private static final AtomicInteger RECIPES_PRESERVED_COMPONENTS = new AtomicInteger();
    private static final AtomicInteger RECIPES_EXCLUDED = new AtomicInteger();
    private static final AtomicInteger LOOT_REWRITTEN = new AtomicInteger();
    private static final AtomicInteger LOOT_PRESERVED_COMPONENTS = new AtomicInteger();
    private static final AtomicInteger PICKUP_REWRITTEN = new AtomicInteger();
    private static final AtomicInteger PICKUP_PRESERVED_COMPONENTS = new AtomicInteger();
    private static final AtomicInteger INVENTORY_REWRITTEN = new AtomicInteger();
    private static final AtomicInteger INVENTORY_PRESERVED_COMPONENTS = new AtomicInteger();
    private static final Map<String, String> REWRITTEN_RECIPE_SAMPLES = new ConcurrentHashMap<>();
    private static final Map<String, String> DEDUPLICATED_RECIPE_SAMPLES = new ConcurrentHashMap<>();
    private static final Set<Identifier> DEDUPLICATED_RECIPE_IDS = ConcurrentHashMap.newKeySet();
    private static final Map<String, Integer> PRESERVED_COMPONENT_REASONS = new ConcurrentHashMap<>();
    private static final Map<String, UnhandledSerializerStats> UNHANDLED_MATERIAL_SERIALIZERS = new ConcurrentHashMap<>();

    private static final class UnhandledSerializerStats {
        int count;
        final List<String> samples = new ArrayList<>();
    }

    private PackGameplayHooks() {}

    private static Map<Identifier, List<String>> buildBuiltInAdapters() {
        Map<Identifier, List<String>> map = new LinkedHashMap<>();
        for (String vanilla : List.of(
                "crafting_shaped", "crafting_shapeless", "crafting_transmute",
                "smelting", "blasting", "smoking", "campfire_cooking",
                "stonecutting", "smithing_transform")) {
            map.put(Identifier.fromNamespaceAndPath("minecraft", vanilla), List.of("result"));
        }
        for (String type : List.of(
                "compressor", "metal_press", "alloy_furnace", "crusher",
                "assembling_machine", "charger", "energizer", "fluid_freezer", "fluid_transposer")) {
            map.put(Identifier.fromNamespaceAndPath("energizedpower", type), List.of("result"));
        }
        map.put(Identifier.fromNamespaceAndPath("energizedpower", "sawmill"),
            List.of("result", "secondaryOutput", "secondaryResult"));
        for (String type : List.of("pulverizer", "filtration_plant", "crystal_growth_chamber")) {
            map.put(Identifier.fromNamespaceAndPath("energizedpower", type),
                List.of("result.result", "secondaryOutput.result", "secondaryResult.result"));
        }
        for (String type : List.of(
                "combining", "crushing", "enriching", "purifying", "injecting", "compressing",
                "metallurgic_infusing", "nucleosynthesizing", "painting", "crystallizing")) {
            map.put(Identifier.fromNamespaceAndPath("mekanism", type), List.of("output"));
        }
        map.put(Identifier.fromNamespaceAndPath("mekanism", "sawing"), List.of("main_output", "secondary_output"));
        map.put(Identifier.fromNamespaceAndPath("mekanism", "reaction"), List.of("item_output"));
        map.put(Identifier.fromNamespaceAndPath("mekanism", "mek_data"), List.of("result"));
        for (String type : List.of("pressing", "recycler", "stamper")) {
            map.put(Identifier.fromNamespaceAndPath("mekmm", type), List.of("output"));
        }
        map.put(Identifier.fromNamespaceAndPath("mekmm", "planting"), List.of("main_output", "secondary_output"));
        for (String type : List.of("alloy_smelting", "painting", "slicing", "soul_binding", "tank")) {
            map.put(Identifier.fromNamespaceAndPath("enderio", type), List.of("output"));
        }
        map.put(Identifier.fromNamespaceAndPath("enderio", "sag_milling"), List.of("outputs[].item"));
        map.put(Identifier.fromNamespaceAndPath("enderio", "fire_crafting"), List.of("results[].result"));
        map.put(Identifier.fromNamespaceAndPath("enderio", "shaped_entity_storage"), List.of("result"));
        for (String type : List.of(
                "assembler", "atomic_forge", "bedrock_extractor", "centrifuge", "centrifuge_fluid",
                "foundry", "fragment_forge", "industrial_chiller", "laser", "particle_collision",
                "pulverizer", "refinery")) {
            map.put(Identifier.fromNamespaceAndPath("oritech", type), List.of("itemResults[]"));
        }
        for (String type : List.of(
                "alloy_smelting", "canning", "compressing", "extruding", "macerating",
                "reprocessing", "rolling", "separating", "washing")) {
            map.put(Identifier.fromNamespaceAndPath("ftbic", type), List.of("outputs[].item"));
        }
        for (String type : List.of("crushing", "crystallize", "spirit_fire", "ritual")) {
            map.put(Identifier.fromNamespaceAndPath("occultism", type), List.of("result"));
        }
        map.put(Identifier.fromNamespaceAndPath("occultism", "miner"), List.of("result.stack"));
        for (String type : List.of(
                "condensing", "crushing", "fermentation", "infuser", "melting", "pressing", "squeezing")) {
            map.put(Identifier.fromNamespaceAndPath("infinity_nexus_mod", type), List.of("output"));
        }
        for (String type : List.of("squeezer", "mechanical_squeezer")) {
            map.put(Identifier.fromNamespaceAndPath("integrateddynamics", type), List.of("output_items[].item"));
        }
        for (String type : List.of("drying_basin", "mechanical_drying_basin")) {
            map.put(Identifier.fromNamespaceAndPath("integrateddynamics", type), List.of("output_item"));
        }
        for (String type : List.of(
                "crushing", "milling", "pressing", "mixing", "compacting", "splashing", "haunting",
                "cutting", "sandpaper_polishing", "deploying", "filling", "emptying")) {
            map.put(Identifier.fromNamespaceAndPath("create", type), List.of("results[]", "results[].item"));
        }
        map.put(Identifier.fromNamespaceAndPath("create", "mechanical_crafting"), List.of("result"));
        for (String type : List.of("inscriber", "charger", "transform")) {
            map.put(Identifier.fromNamespaceAndPath("ae2", type), List.of("result"));
        }
        for (String type : List.of("crusher", "arc_furnace", "sawmill")) {
            map.put(Identifier.fromNamespaceAndPath("immersiveengineering", type), List.of("result", "secondaries[].output"));
        }
        for (String type : List.of("metal_press", "alloy", "blast_furnace", "squeezer")) {
            map.put(Identifier.fromNamespaceAndPath("immersiveengineering", type), List.of("result"));
        }
        for (String type : List.of(
                "macerator", "compressor", "cutting_machine", "wiremill", "packer", "unpacker",
                "blast_furnace", "mixer", "assembler", "implosion_compressor", "vacuum_freezer",
                "centrifuge", "electrolyzer", "chemical_reactor", "furnace", "polarizer",
                "coke_oven", "distillation_tower", "quarry", "oil_drilling_rig")) {
            map.put(Identifier.fromNamespaceAndPath("modern_industrialization", type), List.of("item_outputs[]"));
        }
        for (String type : List.of(
                "pulverizer", "press", "smelter", "sawmill", "centrifuge", "crystallizer",
                "chiller", "crucible", "pyrolyzer")) {
            map.put(Identifier.fromNamespaceAndPath("thermal", type), List.of("result[]"));
        }
        for (String type : List.of("crusher", "dissolution_chamber")) {
            map.put(Identifier.fromNamespaceAndPath("industrialforegoing", type), List.of("output"));
        }
        map.put(Identifier.fromNamespaceAndPath("pneumaticcraft", "pressure_chamber"), List.of("results[]"));
        for (String type : List.of("assembly_drill", "assembly_laser", "explosion_crafting")) {
            map.put(Identifier.fromNamespaceAndPath("pneumaticcraft", type), List.of("result"));
        }
        map.put(Identifier.fromNamespaceAndPath("rematter", "preparation"), List.of("result", "results[]"));
        map.put(Identifier.fromNamespaceAndPath("rematter", "energy_upgrade_shaped"), List.of("result"));
        return Collections.unmodifiableMap(map);
    }

    public static Map<Identifier, List<String>> effectiveRecipeAdapters(PackConfig config) {
        return effectiveRecipeAdapters(config, datapackRecipeAdapters);
    }

    public static Map<Identifier, List<String>> effectiveRecipeAdapters(PackConfig config,
                                                                        List<PackConfig.RecipeAdapterDeclaration> datapackAdapters) {
        if (config.recipeAdapters().isEmpty() && datapackAdapters.isEmpty()) return BUILT_IN_RECIPE_ADAPTERS;
        Map<Identifier, List<String>> combined = new LinkedHashMap<>(BUILT_IN_RECIPE_ADAPTERS);
        for (PackConfig.RecipeAdapterDeclaration decl : datapackAdapters) {
            if (!decl.itemResultPaths().isEmpty()) {
                combined.put(decl.recipeType(), decl.itemResultPaths());
            }
        }
        for (PackConfig.RecipeAdapterDeclaration decl : config.recipeAdapters()) {
            if (!decl.itemResultPaths().isEmpty()) {
                combined.put(decl.recipeType(), decl.itemResultPaths());
            }
        }
        return Collections.unmodifiableMap(combined);
    }

    private static List<PackConfig.RecipeAdapterDeclaration> effectiveCustomInputAdapters(PackConfig config) {
        if (datapackRecipeAdapters.isEmpty()) return config.recipeAdapters();
        if (config.recipeAdapters().isEmpty()) return datapackRecipeAdapters;
        Map<Identifier, PackConfig.RecipeAdapterDeclaration> merged = new LinkedHashMap<>();
        for (var decl : datapackRecipeAdapters) merged.put(decl.recipeType(), decl);
        for (var decl : config.recipeAdapters()) {
            merged.merge(decl.recipeType(), decl, (dp, pack) -> new PackConfig.RecipeAdapterDeclaration(
                pack.recipeType(),
                pack.itemResultPaths().isEmpty() ? dp.itemResultPaths() : pack.itemResultPaths(),
                pack.ingredientPaths().isEmpty() ? dp.ingredientPaths() : pack.ingredientPaths(),
                pack.countedIngredientPaths().isEmpty() ? dp.countedIngredientPaths() : pack.countedIngredientPaths()));
        }
        return List.copyOf(merged.values());
    }

    public static void register(PackConfig config) {
        NeoForge.EVENT_BUS.addListener(PackGameplayHooks::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOW, PackGameplayHooks::onModifyRecipeJsons);
        NeoForge.EVENT_BUS.addListener(PackGameplayHooks::onDefaultComponentsBound);
        NeoForge.EVENT_BUS.addListener(PackGameplayHooks::onPlayerTick);
        NeoForge.EVENT_BUS.addListener(PackGameplayHooks::onServerStopped);
        NeoForge.EVENT_BUS.addListener(AnvilMaterialRepairs::onAnvilUpdate);
        NeoForge.EVENT_BUS.addListener(VillagerMaterialTrades::onEntityInteract);
    }

    /** Resets server-side live unification state, caches and runtime counters. */
    public static void clearServerState() {
        LIVE_RESOLUTION.set(SelectionResolver.ResolutionSnapshot.EMPTY);
        activeForms = Set.of();
        canonicalToReplacedSources = Map.of();
        cachedClientReplacements = Map.of();
        cachedInventoryItems = Map.of();
        datapackRecipeAdapters = List.of();
        DEDUPLICATED_RECIPE_IDS.clear();
        OBSERVED_INVENTORY.clear();
        UNHANDLED_MATERIAL_SERIALIZERS.clear();
        REWRITTEN_RECIPE_SAMPLES.clear();
        DEDUPLICATED_RECIPE_SAMPLES.clear();
        PRESERVED_COMPONENT_REASONS.clear();
        RECIPES_SCANNED.set(0);
        RECIPES_REWRITTEN.set(0);
        RECIPES_DEDUPLICATED.set(0);
        RECIPES_UNHANDLED_TYPE.set(0);
        RECIPES_SKIPPED_NON_ITEM.set(0);
        RECIPES_PRESERVED_COMPONENTS.set(0);
        RECIPES_EXCLUDED.set(0);
        LOOT_REWRITTEN.set(0);
        LOOT_PRESERVED_COMPONENTS.set(0);
        PICKUP_REWRITTEN.set(0);
        PICKUP_PRESERVED_COMPONENTS.set(0);
        INVENTORY_REWRITTEN.set(0);
        INVENTORY_PRESERVED_COMPONENTS.set(0);
        DeferredOreWrites.clearTrackedSources();
    }

    private static void onServerStopped(ServerStoppedEvent event) {
        clearServerState();
    }

    public static SelectionResolver.ResolutionSnapshot currentResolution() {
        return LIVE_RESOLUTION.get();
    }

    /**
     * Runs during common setup (after registries freeze, before world/datapack load) to fail
     * early with a clear diagnostic when a rule requires an explicit unloaded provider or a
     * missing item in an already-loaded mod.
     */
    public static void validateEarlyRegistryAndProviders(PackConfig config) {
        if (config.selections().isEmpty()) {
            return;
        }
        List<String> earlyErrors = new ArrayList<>();
        List<String> earlyWarnings = new ArrayList<>();

        for (PackConfig.SelectionRule rule : config.selections()) {
            for (var entry : rule.candidates().entrySet()) {
                Identifier id = entry.getValue();
                if (isModLoaded(id.getNamespace()) && !BuiltInRegistries.ITEM.containsKey(id)) {
                    String msg = rule.ruleKey() + ": candidate item '" + id
                        + "' does not exist in registry even though mod '" + id.getNamespace() + "' is loaded";
                    if (rule.missingProvider() == PackConfig.MissingProviderPolicy.FAIL) {
                        earlyErrors.add(msg);
                    } else {
                        earlyWarnings.add(msg);
                    }
                }
            }
            if (rule.missingProvider() == PackConfig.MissingProviderPolicy.FAIL) {
                boolean anyPotentiallyAvailable = false;
                List<String> missingReasons = new ArrayList<>();
                for (PackConfig.SupplierSpec spec : rule.supplierPreference()) {
                    String ns = spec.targetNamespace();
                    if (!isModLoaded(ns)) {
                        missingReasons.add("mod '" + ns + "' not loaded");
                        continue;
                    }
                    if (spec.isExplicitItem()) {
                        if (!BuiltInRegistries.ITEM.containsKey(spec.explicitItemId())) {
                            missingReasons.add(spec.explicitItemId() + " not registered");
                            continue;
                        }
                        if (rule.excludeItems().contains(spec.explicitItemId())) {
                            missingReasons.add(spec.explicitItemId() + " excluded");
                            continue;
                        }
                    } else {
                        Identifier pinned = rule.candidates().get(ns);
                        if (pinned != null && (!BuiltInRegistries.ITEM.containsKey(pinned) || rule.excludeItems().contains(pinned))) {
                            missingReasons.add("pinned candidate " + pinned + " unavailable");
                            continue;
                        }
                    }
                    anyPotentiallyAvailable = true;
                    break;
                }
                if (!anyPotentiallyAvailable) {
                    earlyErrors.add(rule.ruleKey() + ": no preferred supplier available ("
                        + String.join("; ", missingReasons) + ") under missing_provider=fail");
                }
            }
        }

        for (String warning : earlyWarnings) {
            LOGGER.warn("ReSource pack [common_setup]: {}", warning);
        }
        if (!earlyErrors.isEmpty()) {
            for (String error : earlyErrors) {
                LOGGER.error("ReSource pack [common_setup]: {}", error);
            }
            Path logsDir = FMLPaths.GAMEDIR.get().resolve("logs");
            PackConfig.writeDiagnostics(
                logsDir.resolve(PackConfig.DIAGNOSTICS_FILENAME),
                config.sourceLabel() == null ? "default" : config.sourceLabel(),
                earlyErrors);
            throw new PackValidationException(
                "ReSource pack provider validation failed during common setup (profile '"
                    + config.profileId() + "'):",
                earlyErrors);
        }
    }

    private static boolean isModLoaded(String namespace) {
        return namespace.equals("minecraft") || ModList.get().isLoaded(namespace);
    }

    private static void onModifyRecipeJsons(ModifyRecipeJsonsEvent event) {
        PackConfig config = ReSource.packConfig();
        ICondition.IContext conditionContext = ConditionalOps.retrieveContext()
            .codec()
            .parse(event.getOps(), new JsonObject())
            .result()
            .orElse(null);
        var view = SelectionResolver.liveView(conditionContext);
        ResolvedState resolved = resolveGameplayState(config, view, conditionContext);
        SelectionResolver.ResolutionSnapshot snapshot = resolved.snapshot();
        logAndCheckFatal(snapshot, "recipe_load");
        activeForms = resolved.activeForms();
        LIVE_RESOLUTION.set(snapshot);
        rebuildCanonicalReverseIndex(snapshot);
        OBSERVED_INVENTORY.clear();

        RECIPES_SCANNED.set(0);
        RECIPES_REWRITTEN.set(0);
        RECIPES_DEDUPLICATED.set(0);
        RECIPES_UNHANDLED_TYPE.set(0);
        RECIPES_SKIPPED_NON_ITEM.set(0);
        RECIPES_PRESERVED_COMPONENTS.set(0);
        RECIPES_EXCLUDED.set(0);
        REWRITTEN_RECIPE_SAMPLES.clear();
        DEDUPLICATED_RECIPE_SAMPLES.clear();
        DEDUPLICATED_RECIPE_IDS.clear();
        UNHANDLED_MATERIAL_SERIALIZERS.clear();

        Map<Identifier, SelectionResolver.ReplacementTarget> replacements = snapshot.recipeReplacements();
        Map<Identifier, List<String>> adapters = effectiveRecipeAdapters(config);
        Map<Identifier, JsonElement> jsons = event.getRecipeJsons();
        Set<Identifier> protectedRecipes = config.protectedRecipes();
        var catalogue = jsons.entrySet().iterator();
        while (catalogue.hasNext()) {
            var entry = catalogue.next();
            if (protectedRecipes.contains(entry.getKey())) continue;
            var recipe = projectMaterialRecipe(entry.getKey(), entry.getValue(), adapters, replacements);
            if (recipe == null) catalogue.remove();
            else if (recipe != entry.getValue()) entry.setValue(recipe);
        }
        Set<Identifier> excludedRecipes = new HashSet<>(protectedRecipes);
        for (PackConfig.SelectionRule rule : config.selections()) {
            excludedRecipes.addAll(rule.excludeRecipes());
        }
        var rewrittenIds = new java.util.HashSet<Identifier>();
        if (!replacements.isEmpty()) {
            var inputs = new MaterialRecipeIngredients(replacements, view, effectiveCustomInputAdapters(config));
            Set<String> replacementStrings = new HashSet<>(replacements.size() * 2);
            replacements.keySet().forEach(id -> replacementStrings.add(id.toString()));
            for (var entry : jsons.entrySet()) {
                Identifier recipeId = entry.getKey();
                if (protectedRecipes.contains(recipeId)) {
                    RECIPES_EXCLUDED.incrementAndGet();
                    continue;
                }
                JsonElement element = entry.getValue();
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject original = element.getAsJsonObject();
                if (!conditionsPotentiallyActive(original)) {
                    continue;
                }
                RECIPES_SCANNED.incrementAndGet();
                String rawType = original.has("type") && original.get("type").isJsonPrimitive()
                        && original.get("type").getAsJsonPrimitive().isString()
                    ? original.get("type").getAsString() : null;
                Identifier recipeType = rawType == null ? null : Identifier.tryParse(rawType);
                String normalizedType = recipeType != null ? recipeType.toString() : rawType;
                boolean hasOutputAdapter = recipeType != null && adapters.containsKey(recipeType);
                boolean hasInputAdapter = normalizedType != null && inputs.supportsType(normalizedType);
                if (!hasOutputAdapter) {
                    RECIPES_UNHANDLED_TYPE.incrementAndGet();
                    if (!hasInputAdapter) {
                        if (normalizedType != null && containsAnyReplacementOrTag(original, replacementStrings, null)) {
                            recordUnhandledMaterialSerializer(normalizedType, recipeId);
                        }
                        continue;
                    }
                }
                if (!containsAnyReplacementOrTag(original, replacementStrings, hasInputAdapter ? inputs : null)) {
                    continue;
                }
                boolean skipInputExpansion = excludedRecipes.contains(recipeId);
                JsonObject working = original.deepCopy();
                if (!hasOutputAdapter) {
                    if (!skipInputExpansion && inputs.expand(working)) {
                        entry.setValue(working);
                        rewrittenIds.add(recipeId);
                        RECIPES_REWRITTEN.incrementAndGet();
                        if (REWRITTEN_RECIPE_SAMPLES.size() < 200) {
                            REWRITTEN_RECIPE_SAMPLES.put(recipeId.toString(), "inputs expanded");
                        }
                    }
                    continue;
                }
                RewriteOutcome outcome = rewriteRecipeJson(recipeId, working, adapters, replacements);
                if (outcome.skippedNonItem() > 0) {
                    RECIPES_SKIPPED_NON_ITEM.addAndGet(outcome.skippedNonItem());
                }
                if (outcome.preservedComponents() > 0) {
                    RECIPES_PRESERVED_COMPONENTS.addAndGet(outcome.preservedComponents());
                }
                if (outcome.excluded() > 0) {
                    RECIPES_EXCLUDED.addAndGet(outcome.excluded());
                }
                for (String reason : outcome.preservedReasons()) {
                    recordPreservedReason(reason);
                }
                boolean inputsChanged = !skipInputExpansion && inputs.expand(working);
                if (inputsChanged || outcome.changed()) {
                    entry.setValue(working);
                    rewrittenIds.add(recipeId);
                    RECIPES_REWRITTEN.incrementAndGet();
                    if (REWRITTEN_RECIPE_SAMPLES.size() < 200) {
                        String summary = outcome.changed() ? String.join(", ", outcome.changes()) : "inputs expanded";
                        REWRITTEN_RECIPE_SAMPLES.put(recipeId.toString(), summary);
                    }
                }
            }
        }
        RecipeDeduplicator.alignPackingRatios(jsons, view, excludedRecipes, config).forEach((id, units) -> {
            if (rewrittenIds.add(id)) RECIPES_REWRITTEN.incrementAndGet();
            if (REWRITTEN_RECIPE_SAMPLES.size() < 200) {
                REWRITTEN_RECIPE_SAMPLES.put(id.toString(), "storage conversion: " + units + " units per packed item");
            }
        });
        if (config.defaults().deduplicateRecipes()) {
            var affectedOutputs = new java.util.HashSet<Identifier>(activeForms);
            replacements.values().forEach(t -> affectedOutputs.add(t.targetId()));
            if (config.unificationMode() != PackConfig.UnificationMode.EXPLICIT_ONLY) {
                affectedOutputs.addAll(MaterialFamilies.standardMaterialTagOutputs(conditionContext));
            }
            Set<Identifier> protectedForDedup = new HashSet<>(RecipeReferenceScanner.referencedRecipes());
            protectedForDedup.addAll(excludedRecipes);
            var deduplicated = RecipeDeduplicator.deduplicate(
                jsons, affectedOutputs, rewrittenIds, view, adapters, protectedForDedup, config);
            RECIPES_DEDUPLICATED.set(deduplicated.size());
            DEDUPLICATED_RECIPE_IDS.addAll(deduplicated.keySet());
            deduplicated.forEach((removed, survivor) -> {
                if (DEDUPLICATED_RECIPE_SAMPLES.size() < 200) {
                    DEDUPLICATED_RECIPE_SAMPLES.put(removed.toString(), survivor.toString());
                }
            });
        }
        if (!config.isDefault() || !snapshot.recipeReplacements().isEmpty()
                || !snapshot.lootReplacements().isEmpty() || !snapshot.pickupReplacements().isEmpty()
                || !snapshot.inventoryReplacements().isEmpty() || RECIPES_DEDUPLICATED.get() > 0) {
            writeReport(snapshot);
        }
    }

    private static boolean containsAnyReplacementOrTag(JsonElement element, Set<String> replacementStrings,
                                                       @Nullable MaterialRecipeIngredients inputs) {
        if (element == null || element.isJsonNull()) return false;
        if (element.isJsonPrimitive()) {
            JsonPrimitive prim = element.getAsJsonPrimitive();
            if (!prim.isString()) return false;
            String value = prim.getAsString();
            if (replacementStrings.contains(value)) return true;
            if (inputs != null && value.startsWith("#")) {
                Identifier tag = Identifier.tryParse(value.substring(1));
                return tag != null && inputs.tagNeedsExpansion(tag);
            }
            return false;
        }
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                if (containsAnyReplacementOrTag(child, replacementStrings, inputs)) return true;
            }
            return false;
        }
        if (element.isJsonObject()) {
            for (var entry : element.getAsJsonObject().entrySet()) {
                if ("type".equals(entry.getKey())) continue;
                if (containsAnyReplacementOrTag(entry.getValue(), replacementStrings, inputs)) return true;
            }
        }
        return false;
    }

    private static void recordUnhandledMaterialSerializer(String recipeType, Identifier recipeId) {
        UNHANDLED_MATERIAL_SERIALIZERS.compute(recipeType, (k, existing) -> {
            UnhandledSerializerStats stats = existing == null ? new UnhandledSerializerStats() : existing;
            synchronized (stats) {
                stats.count++;
                if (stats.samples.size() < 5) {
                    stats.samples.add(recipeId.toString());
                }
            }
            return stats;
        });
    }

    /** Preserve catalogue processing that bridges an active ReSource form and a selected native form. */
    private static @Nullable JsonElement projectMaterialRecipe(Identifier id, JsonElement recipe,
            Map<Identifier, List<String>> adapters, Map<Identifier, SelectionResolver.ReplacementTarget> owners) {
        if (!id.getNamespace().equals(ReSource.ID) || !(recipe instanceof JsonObject json)) return recipe;
        var type = json.get("type");
        if (type == null || !type.isJsonPrimitive()) return recipe;
        Identifier parsedType = Identifier.tryParse(type.getAsString());
        if (parsedType == null || !MATERIAL_RECIPE_TYPES.contains(parsedType.toString())
                || !(json.get("result") instanceof JsonObject result) || !result.has("id")) return recipe;

        var endpoints = new ArrayList<JsonElement>();
        endpoints.add(result.get("id"));
        endpoints.add(json.get("ingredient"));
        if (json.get("key") instanceof JsonObject key) key.entrySet().forEach(e -> endpoints.add(e.getValue()));
        if (json.get("ingredients") instanceof JsonArray inputs) endpoints.addAll(inputs.asList());
        var local = endpoints.stream().map(PackGameplayHooks::localForm).filter(Objects::nonNull).toList();
        if (activeForms.containsAll(local)) return recipe;
        // An exclusively native family must not gain duplicate copies of its original processing recipes.
        if (owners.isEmpty() || local.stream().noneMatch(activeForms::contains)) return null;
        for (var form : local) {
            if (activeForms.contains(form)) continue;
            var owner = owners.get(form);
            if (owner == null || owner.targetId().getNamespace().equals(ReSource.ID) || owner.excludeRecipes().contains(id))
                return null;
        }

        var projected = json.deepCopy();
        var output = localForm(result.get("id"));
        if (output != null && !activeForms.contains(output)) {
            // Use the ordinary item-output adapter with its component, exclusion and stack-size guards.
            if (!rewriteRecipeJson(id, projected, adapters, owners).changed()) return null;
            if (!owners.get(output).targetId().toString().equals(projected.getAsJsonObject("result").get("id").getAsString()))
                return null;
        }
        if (projected.has("ingredient")) projected.add("ingredient", materialInput(projected.get("ingredient"), owners));
        if (projected.get("key") instanceof JsonObject key)
            key.entrySet().forEach(e -> e.setValue(materialInput(e.getValue(), owners)));
        if (projected.get("ingredients") instanceof JsonArray ingredients)
            for (int i = 0; i < ingredients.size(); i++) ingredients.set(i, materialInput(ingredients.get(i), owners));
        return projected;
    }

    private static JsonElement materialInput(JsonElement input, Map<Identifier, SelectionResolver.ReplacementTarget> owners) {
        var local = localForm(input);
        return local == null || activeForms.contains(local) ? input
            : new JsonPrimitive(owners.get(local).targetId().toString());
    }

    private static @Nullable Identifier localForm(@Nullable JsonElement node) {
        if (node == null || !node.isJsonPrimitive() || !node.getAsJsonPrimitive().isString()) return null;
        var id = Identifier.tryParse(node.getAsString());
        return id != null && id.getNamespace().equals(ReSource.ID) ? id : null;
    }

    private record ResolvedState(SelectionResolver.ResolutionSnapshot snapshot, Set<Identifier> activeForms) {}

    static SelectionResolver.ResolutionSnapshot resolveGameplay(PackConfig config,
                                                                SelectionResolver.RegistryView view,
                                                                ICondition.@Nullable IContext context) {
        ResolvedState resolved = resolveGameplayState(config, view, context);
        activeForms = resolved.activeForms();
        return resolved.snapshot();
    }

    private static ResolvedState resolveGameplayState(PackConfig config,
                                                      SelectionResolver.RegistryView view,
                                                      ICondition.@Nullable IContext context) {
        var explicit = SelectionResolver.resolve(config, view);
        var forms = MaterialCandidates.automaticForms(explicit, view, context);
        if (config.unificationMode() == PackConfig.UnificationMode.EXPLICIT_ONLY || config.defaults().uses().isEmpty()) {
            return new ResolvedState(explicit, forms.active());
        }
        var automatic = forms.replacements();
        if (automatic.isEmpty()) return new ResolvedState(explicit, forms.active());
        Set<Identifier> explicitlyControlled = collectExplicitlyControlledItems(config, explicit);
        var recipes = new LinkedHashMap<>(explicit.recipeReplacements());
        var loot = new LinkedHashMap<>(explicit.lootReplacements());
        var pickup = new LinkedHashMap<>(explicit.pickupReplacements());
        var inventory = new LinkedHashMap<>(explicit.inventoryReplacements());
        automatic.forEach((source, dest) -> {
            if (explicitlyControlled.contains(source) || explicitlyControlled.contains(dest)) {
                return;
            }
            var target = new SelectionResolver.ReplacementTarget("automatic", dest,
                view.maxStackSize(dest), Set.of(),
                config.defaults().allowedStackComponents(), config.defaults().ignoredPrototypeComponents());
            if (config.defaults().uses().contains(PackConfig.GameplayUse.RECIPES)) recipes.putIfAbsent(source, target);
            if (config.defaults().uses().contains(PackConfig.GameplayUse.LOOT)) loot.putIfAbsent(source, target);
            if (config.defaults().uses().contains(PackConfig.GameplayUse.PICKUP)) pickup.putIfAbsent(source, target);
            if (config.defaults().uses().contains(PackConfig.GameplayUse.INVENTORY)) inventory.putIfAbsent(source, target);
        });
        return new ResolvedState(
            new SelectionResolver.ResolutionSnapshot(config, explicit.outcomes(), Map.copyOf(recipes),
                Map.copyOf(loot), Map.copyOf(pickup), Map.copyOf(inventory), explicit.warnings(), explicit.fatalErrors()),
            forms.active());
    }

    static Set<Identifier> collectExplicitlyControlledItems(PackConfig config,
                                                            SelectionResolver.ResolutionSnapshot explicit) {
        if (config.selections().isEmpty()) return Set.of();
        Set<Identifier> controlled = new HashSet<>();
        for (PackConfig.SelectionRule rule : config.selections()) {
            if (rule.defaultResourceUnifiedId() != null) controlled.add(rule.defaultResourceUnifiedId());
            controlled.addAll(rule.excludeItems());
            controlled.addAll(rule.extraItems());
            controlled.addAll(rule.candidates().values());
            if (rule.fallback() != null) controlled.add(rule.fallback());
            SelectionResolver.RuleOutcome outcome = explicit.outcomes().get(rule.ruleKey());
            if (outcome != null) {
                controlled.addAll(outcome.sourceItems());
                if (outcome.resolvedTarget() != null) controlled.add(outcome.resolvedTarget());
            }
        }
        return controlled;
    }

    private static void onDefaultComponentsBound(DefaultDataComponentsBoundEvent event) {
        if (event.getUpdateCause() == DefaultDataComponentsBoundEvent.UpdateCause.SERVER_DATA_LOAD
                && LIVE_RESOLUTION.get() == SelectionResolver.ResolutionSnapshot.EMPTY) {
            refreshLiveResolution("default_components_bound");
        }
    }

    private static void refreshLiveResolution(String phase) {
        PackConfig config = ReSource.packConfig();
        if (config.unificationMode() == PackConfig.UnificationMode.EXPLICIT_ONLY
                && config.selections().isEmpty() && !config.hasCustomMaterials()) {
            return;
        }
        ResolvedState resolved = resolveGameplayState(config, SelectionResolver.liveView(null), null);
        SelectionResolver.ResolutionSnapshot snapshot = resolved.snapshot();
        logAndCheckFatal(snapshot, phase);
        activeForms = resolved.activeForms();
        LIVE_RESOLUTION.set(snapshot);
        rebuildCanonicalReverseIndex(snapshot);
        OBSERVED_INVENTORY.clear();
        writeReport(snapshot);
    }

    private static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (player.isCreative() || player.isSpectator()) {
            return;
        }
        Map<Item, SelectionResolver.ReplacementTarget> replacements = cachedInventoryItems;
        if (replacements.isEmpty()) {
            return;
        }
        Inventory inventory = player.getInventory();
        int observed = inventory.getTimesChanged();
        Integer previous = OBSERVED_INVENTORY.get(player);
        boolean inventoryChanged = previous == null || previous != observed;
        // Inventory.add / setItem / /give / quest rewards do not always increment timesChanged,
        // so also run an O(1)-lookup periodic sweep every 5 ticks alongside immediate GUI-change sweeps.
        if (!inventoryChanged && (player.tickCount % 5 != 0)) {
            return;
        }
        boolean modified = false;
        int slots = inventory.getNonEquipmentItems().size();
        for (int i = 0; i < slots; i++) {
            ItemStack current = inventory.getItem(i);
            ItemStack converted = tryConvertInventoryStack(current, replacements, inventoryChanged);
            if (converted != current) {
                inventory.setItem(i, converted);
                modified = true;
            }
        }
        ItemStack offhand = player.getOffhandItem();
        ItemStack convertedOffhand = tryConvertInventoryStack(offhand, replacements, inventoryChanged);
        if (convertedOffhand != offhand) {
            player.setItemInHand(net.minecraft.world.InteractionHand.OFF_HAND, convertedOffhand);
            modified = true;
        }
        if (modified) {
            inventory.setChanged();
        }
        OBSERVED_INVENTORY.put(player, inventory.getTimesChanged());
    }

    private static ItemStack tryConvertInventoryStack(ItemStack stack,
                                                      Map<Item, SelectionResolver.ReplacementTarget> replacements,
                                                      boolean recordPreservedMetrics) {
        if (stack.isEmpty()) {
            return stack;
        }
        SelectionResolver.ReplacementTarget target = replacements.get(stack.getItem());
        if (target == null) {
            return stack;
        }
        Identifier currentId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (target.targetId().equals(currentId)) {
            return stack;
        }
        Item targetItem = BuiltInRegistries.ITEM.get(target.targetId()).map(Holder.Reference::value).orElse(null);
        if (targetItem == null) {
            return stack;
        }
        ComponentGuard.CheckResult check = ComponentGuard.checkStackCompatibility(
            stack, targetItem, target.allowedStackComponents(), target.ignoredPrototypeComponents());
        if (!check.allowed()) {
            if (recordPreservedMetrics) {
                INVENTORY_PRESERVED_COMPONENTS.incrementAndGet();
                recordPreservedReason("inventory:" + check.reason());
            }
            return stack;
        }
        INVENTORY_REWRITTEN.incrementAndGet();
        return ComponentGuard.convertStack(stack, targetItem);
    }

    static ObjectArrayList<ItemStack> applyLootSelections(ObjectArrayList<ItemStack> generatedLoot) {
        SelectionResolver.ResolutionSnapshot snapshot = LIVE_RESOLUTION.get();
        if (snapshot.lootReplacements().isEmpty() || generatedLoot.isEmpty()) {
            return generatedLoot;
        }
        for (int i = 0; i < generatedLoot.size(); i++) {
            ItemStack stack = generatedLoot.get(i);
            ItemStack converted = tryConvertLootStack(stack, snapshot.lootReplacements());
            if (converted != stack) {
                generatedLoot.set(i, converted);
            }
        }
        return generatedLoot;
    }

    private static ItemStack tryConvertLootStack(ItemStack stack,
                                                 Map<Identifier, SelectionResolver.ReplacementTarget> replacements) {
        if (stack.isEmpty()) {
            return stack;
        }
        Identifier currentId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        SelectionResolver.ReplacementTarget target = replacements.get(currentId);
        if (target == null || target.targetId().equals(currentId)) {
            return stack;
        }
        Item targetItem = BuiltInRegistries.ITEM.get(target.targetId()).map(Holder.Reference::value).orElse(null);
        if (targetItem == null) {
            return stack;
        }
        ComponentGuard.CheckResult check = ComponentGuard.checkStackCompatibility(
            stack, targetItem, target.allowedStackComponents(), target.ignoredPrototypeComponents());
        if (!check.allowed()) {
            LOOT_PRESERVED_COMPONENTS.incrementAndGet();
            recordPreservedReason("loot:" + check.reason());
            return stack;
        }
        LOOT_REWRITTEN.incrementAndGet();
        return ComponentGuard.convertStack(stack, targetItem);
    }

    /**
     * Prepares a canonical replacement stack for an active {@code pickup} selection right at
     * inventory insertion inside {@code ItemEntity.playerTouch}. Returns {@code null} when no
     * pickup selection applies or when component/stack-size guards preserve the original stack.
     * Does not increment {@code pickup_rewritten} until actual items are transferred.
     */
    public static @Nullable ItemStack preparePickupStack(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        SelectionResolver.ResolutionSnapshot snapshot = LIVE_RESOLUTION.get();
        if (snapshot.pickupReplacements().isEmpty()) {
            return null;
        }
        Identifier currentId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        SelectionResolver.ReplacementTarget target = snapshot.pickupReplacements().get(currentId);
        if (target == null || target.targetId().equals(currentId)) {
            return null;
        }
        Item targetItem = BuiltInRegistries.ITEM.get(target.targetId()).map(Holder.Reference::value).orElse(null);
        if (targetItem == null) {
            return null;
        }
        ComponentGuard.CheckResult check = ComponentGuard.checkStackCompatibility(
            stack, targetItem, target.allowedStackComponents(), target.ignoredPrototypeComponents());
        if (!check.allowed()) {
            PICKUP_PRESERVED_COMPONENTS.incrementAndGet();
            recordPreservedReason("pickup:" + check.reason());
            return null;
        }
        return ComponentGuard.convertStack(stack, targetItem);
    }

    public static void recordPickupConverted() {
        PICKUP_REWRITTEN.incrementAndGet();
    }

    public record RewriteOutcome(
        boolean changed,
        boolean unhandledType,
        int skippedNonItem,
        int preservedComponents,
        int excluded,
        List<String> changes,
        List<String> preservedReasons
    ) {}

    /**
     * Rewrites item outputs in {@code recipe} strictly along verified/declared item-result paths
     * for {@code recipe.type}. Undeclared recipe serializers, non-item payloads (fluid/chemical/amount),
     * component-bearing results, and counts exceeding the target item's max stack size are preserved.
     */
    public static RewriteOutcome rewriteRecipeJson(Identifier recipeId, JsonObject recipe,
                                                   Map<Identifier, List<String>> adapters,
                                                   Map<Identifier, SelectionResolver.ReplacementTarget> replacements) {
        if (!recipe.has("type") || !recipe.get("type").isJsonPrimitive() || !recipe.get("type").getAsJsonPrimitive().isString()) {
            return new RewriteOutcome(false, true, 0, 0, 0, List.of(), List.of());
        }
        Identifier recipeType = Identifier.tryParse(recipe.get("type").getAsString());
        if (recipeType == null) {
            return new RewriteOutcome(false, true, 0, 0, 0, List.of(), List.of());
        }
        List<String> paths = adapters.get(recipeType);
        if (paths == null || paths.isEmpty()) {
            return new RewriteOutcome(false, true, 0, 0, 0, List.of(), List.of());
        }

        RewriteAccumulator acc = new RewriteAccumulator();
        for (String path : paths) {
            String[] segments = path.split("\\.");
            applyAdapterPath(recipeId, recipe, segments, 0, replacements, acc);
        }
        return new RewriteOutcome(
            acc.changed, false, acc.skippedNonItem, acc.preservedComponents, acc.excluded,
            List.copyOf(acc.changes), List.copyOf(acc.preservedReasons));
    }

    private static void applyAdapterPath(Identifier recipeId, JsonElement current, String[] segments, int index,
                                         Map<Identifier, SelectionResolver.ReplacementTarget> replacements,
                                         RewriteAccumulator acc) {
        if (current == null || current.isJsonNull()) {
            return;
        }
        if (index == segments.length) {
            if (current.isJsonObject()) {
                rewriteVerifiedItemResultObject(recipeId, current.getAsJsonObject(), replacements, acc);
            }
            return;
        }
        if (!current.isJsonObject()) {
            return;
        }
        JsonObject obj = current.getAsJsonObject();
        String segment = segments[index];
        boolean isArray = segment.endsWith("[]");
        String key = isArray ? segment.substring(0, segment.length() - 2) : segment;
        if (!obj.has(key)) {
            return;
        }
        JsonElement next = obj.get(key);
        if (isArray) {
            if (!next.isJsonArray()) {
                return;
            }
            JsonArray arr = next.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                applyAdapterPath(recipeId, arr.get(i), segments, index + 1, replacements, acc);
            }
        } else {
            applyAdapterPath(recipeId, next, segments, index + 1, replacements, acc);
        }
    }

    private static void rewriteVerifiedItemResultObject(Identifier recipeId, JsonObject obj,
                                                        Map<Identifier, SelectionResolver.ReplacementTarget> replacements,
                                                        RewriteAccumulator acc) {
        String idField = obj.has("id") && obj.get("id").isJsonPrimitive() && obj.get("id").getAsJsonPrimitive().isString()
            ? "id"
            : (obj.has("item") && obj.get("item").isJsonPrimitive() && obj.get("item").getAsJsonPrimitive().isString()
                ? "item" : null);
        if (idField == null) {
            return;
        }
        Identifier sourceId = Identifier.tryParse(obj.get(idField).getAsString());
        if (sourceId == null) {
            return;
        }
        SelectionResolver.ReplacementTarget target = replacements.get(sourceId);
        if (target == null || target.targetId().equals(sourceId)) {
            return;
        }
        if (isNonItemOutputObject(obj, idField)) {
            acc.skippedNonItem++;
            acc.preservedReasons.add("recipe:non_item_output_object:" + recipeId);
            return;
        }
        if (target.excludeRecipes().contains(recipeId)) {
            acc.excluded++;
            return;
        }
        if (ComponentGuard.hasRecipeResultComponents(obj)) {
            acc.preservedComponents++;
            acc.preservedReasons.add("recipe:result_components:" + sourceId);
            return;
        }
        int outputCount = readRecipeCount(obj, idField);
        if (outputCount < 1 || outputCount > target.maxStackSize()) {
            acc.preservedComponents++;
            acc.preservedReasons.add("recipe:count_exceeds_target_max_stack_size:" + sourceId
                + ":" + outputCount + ">" + target.maxStackSize());
            return;
        }
        obj.addProperty(idField, target.targetId().toString());
        acc.changed = true;
        acc.changes.add(sourceId + " -> " + target.targetId());
    }

    private static boolean isNonItemOutputObject(JsonObject obj, String idField) {
        for (String key : NON_ITEM_OUTPUT_KEYS) {
            if (obj.has(key)) {
                return true;
            }
        }
        // Fluids/gases use {"id": "...", "amount": N}. Only allow "amount" when keyed explicitly as "item".
        return "id".equals(idField) && obj.has("amount");
    }

    private static int readRecipeCount(JsonObject obj, String idField) {
        String countField = obj.has("count") ? "count" : ("item".equals(idField) && obj.has("amount") ? "amount" : null);
        if (countField == null) {
            return 1;
        }
        JsonElement el = obj.get(countField);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return -1;
        }
        double d = el.getAsDouble();
        int value = el.getAsInt();
        return d == value ? value : -1;
    }

    private static boolean conditionsPotentiallyActive(JsonObject recipe) {
        if (!recipe.has("neoforge:conditions") || !recipe.get("neoforge:conditions").isJsonArray()) {
            return true;
        }
        for (JsonElement element : recipe.getAsJsonArray("neoforge:conditions")) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject cond = element.getAsJsonObject();
            if (cond.has("type") && cond.get("type").isJsonPrimitive()) {
                String type = cond.get("type").getAsString();
                if ("neoforge:never".equals(type) || "neoforge:false".equals(type)) {
                    return false;
                }
                if ("neoforge:mod_loaded".equals(type)
                        && cond.has("modid") && cond.get("modid").isJsonPrimitive()) {
                    String modId = cond.get("modid").getAsString();
                    if (!ModList.get().isLoaded(modId)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static void logAndCheckFatal(SelectionResolver.ResolutionSnapshot snapshot, String phase) {
        for (String warning : snapshot.warnings()) {
            LOGGER.warn("ReSource pack [{}]: {}", phase, warning);
        }
        if (!snapshot.fatalErrors().isEmpty()) {
            for (String error : snapshot.fatalErrors()) {
                LOGGER.error("ReSource pack [{}]: {}", phase, error);
            }
            Path logsDir = FMLPaths.GAMEDIR.get().resolve("logs");
            PackConfig.writeDiagnostics(
                logsDir.resolve(PackConfig.DIAGNOSTICS_FILENAME),
                snapshot.config().sourceLabel() == null ? "default" : snapshot.config().sourceLabel(),
                snapshot.fatalErrors());
            writeReport(snapshot);
            throw new PackValidationException(
                "ReSource pack selection validation failed during " + phase + " (profile '"
                    + snapshot.config().profileId() + "'):",
                snapshot.fatalErrors());
        }
    }

    private static void recordPreservedReason(String reason) {
        PRESERVED_COMPONENT_REASONS.merge(reason, 1, Integer::sum);
    }

    public static void writeReport(SelectionResolver.ResolutionSnapshot snapshot) {
        Path reportPath = FMLPaths.GAMEDIR.get().resolve("logs").resolve(PackConfig.REPORT_FILENAME);
        try {
            Files.createDirectories(reportPath.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            PackConfig cfg = snapshot.config();
            root.put("schema_version", cfg.schemaVersion());
            root.put("profile_id", cfg.profileId());
            root.put("default_profile", cfg.isDefault());
            root.put("registry_fingerprint", cfg.identity().registryFingerprint());
            root.put("config_fingerprint", cfg.identity().configFingerprint());
            root.put("declared_summary", cfg.identity().declaredSummary());

            Map<String, List<String>> custom = new TreeMap<>();
            for (var mat : cfg.materials()) {
                custom.put(mat.id(), mat.forms().stream().map(f -> ReSource.ID + ":" + f.registryPath(mat.id())).toList());
            }
            root.put("custom_materials", custom);

            Map<String, Object> outcomes = new LinkedHashMap<>();
            for (var entry : snapshot.outcomes().entrySet()) {
                SelectionResolver.RuleOutcome o = entry.getValue();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("status", o.status().key());
                row.put("tag", o.tag().toString());
                row.put("resolved_target", o.resolvedTarget() == null ? null : o.resolvedTarget().toString());
                row.put("winning_supplier", o.winningSupplier());
                row.put("missing_provider_policy", o.missingProviderPolicy().key());
                row.put("uses", o.uses().stream().map(PackConfig.GameplayUse::key).sorted().toList());
                row.put("missing_preferred_suppliers", o.missingPreferredSuppliers());
                row.put("ambiguous_suppliers", o.ambiguousSuppliers());
                row.put("source_items", o.sourceItems().stream().map(Identifier::toString).toList());
                row.put("active_mapped_sources", o.activeMappedSources().stream().map(Identifier::toString).toList());
                Map<String, String> skipped = new TreeMap<>();
                o.skippedPrototypeMismatches().forEach((k, v) -> skipped.put(k.toString(), v));
                row.put("skipped_prototype_mismatches", skipped);
                row.put("warnings", o.warnings());
                row.put("errors", o.errors());
                outcomes.put(entry.getKey(), row);
            }
            root.put("selections", outcomes);

            Map<String, Object> counters = new LinkedHashMap<>();
            counters.put("recipes_scanned", RECIPES_SCANNED.get());
            counters.put("recipes_rewritten", RECIPES_REWRITTEN.get());
            counters.put("recipes_deduplicated", RECIPES_DEDUPLICATED.get());
            counters.put("recipes_unhandled_type", RECIPES_UNHANDLED_TYPE.get());
            counters.put("recipes_skipped_non_item", RECIPES_SKIPPED_NON_ITEM.get());
            counters.put("recipes_preserved_components", RECIPES_PRESERVED_COMPONENTS.get());
            counters.put("recipes_excluded", RECIPES_EXCLUDED.get());
            counters.put("loot_rewritten", LOOT_REWRITTEN.get());
            counters.put("loot_preserved_components", LOOT_PRESERVED_COMPONENTS.get());
            counters.put("pickup_rewritten", PICKUP_REWRITTEN.get());
            counters.put("pickup_preserved_components", PICKUP_PRESERVED_COMPONENTS.get());
            counters.put("inventory_rewritten", INVENTORY_REWRITTEN.get());
            counters.put("inventory_preserved_components", INVENTORY_PRESERVED_COMPONENTS.get());
            root.put("runtime_counters", counters);
            root.put("rewritten_recipe_samples", new TreeMap<>(REWRITTEN_RECIPE_SAMPLES));
            root.put("deduplicated_recipe_samples", new TreeMap<>(DEDUPLICATED_RECIPE_SAMPLES));
            root.put("preserved_component_reasons", new TreeMap<>(PRESERVED_COMPONENT_REASONS));
            root.put("protected_recipe_references_detected", RecipeReferenceScanner.referencedRecipes().size());
            root.put("warnings", snapshot.warnings());
            root.put("fatal_errors", snapshot.fatalErrors());

            Files.writeString(reportPath, PRETTY_GSON.toJson(root) + "\n", StandardCharsets.UTF_8);
        } catch (IOException ex) {
            LOGGER.warn("Unable to write ReSource pack report to {}", reportPath, ex);
        }
    }

    private static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
            Commands.literal(ReSource.ID)
                .then(Commands.literal("status").executes(ctx -> {
                    PackConfig cfg = ReSource.packConfig();
                    SelectionResolver.ResolutionSnapshot snap = LIVE_RESOLUTION.get();
                    ctx.getSource().sendSuccess(() -> Component.literal(
                        "ReSource profile='" + cfg.profileId() + "' schema=v" + cfg.schemaVersion()
                            + " custom_materials=" + cfg.materials().size()
                            + " selections=" + cfg.selections().size()
                            + " worldgen_rules=" + WorldgenConfig.active().rules().size()
                            + " recipes_rewritten=" + RECIPES_REWRITTEN.get()
                            + " recipes_deduplicated=" + RECIPES_DEDUPLICATED.get()
                            + " loot_rewritten=" + LOOT_REWRITTEN.get()
                            + " pickup_rewritten=" + PICKUP_REWRITTEN.get()
                            + " inventory_rewritten=" + INVENTORY_REWRITTEN.get()
                            + " warnings=" + snap.warnings().size()
                            + " registry_fp=" + cfg.identity().shortRegistryFingerprint()),
                        false);
                    return 1;
                }))
                .then(Commands.literal("scan-ores").requires(WorldMigration::canManage)
                    .executes(ctx -> OreDistributionScanner.runCommand(ctx.getSource(), OreDistributionScanner.DEFAULT_RADIUS))
                    .then(Commands.argument("radius", IntegerArgumentType.integer(
                            OreDistributionScanner.MIN_RADIUS, OreDistributionScanner.MAX_RADIUS))
                        .executes(ctx -> OreDistributionScanner.runCommand(
                            ctx.getSource(), IntegerArgumentType.getInteger(ctx, "radius")))))
                .then(Commands.literal("audit").requires(WorldMigration::canManage).executes(ctx -> {
                    PackConfig cfg = ReSource.packConfig();
                    Path auditPath = writeAuditReport();
                    var sorted = new TreeMap<>(UNHANDLED_MATERIAL_SERIALIZERS);
                    int unhandledCount = sorted.size();
                    int replCount = clientReplacements().size();
                    ctx.getSource().sendSuccess(() -> Component.literal(
                        "ReSource audit: profile='" + cfg.profileId()
                            + "' mode=" + cfg.unificationMode().key()
                            + " active_replacements=" + replCount
                            + " datapack_adapters=" + datapackRecipeAdapters.size()
                            + " pack_adapters=" + cfg.recipeAdapters().size()
                            + " unhandled_material_serializers=" + unhandledCount
                            + " -> wrote " + auditPath.getFileName()),
                        false);
                    if (unhandledCount > 0) {
                        sorted.forEach((type, stats) -> {
                            int count;
                            List<String> samples;
                            synchronized (stats) {
                                count = stats.count;
                                samples = List.copyOf(stats.samples);
                            }
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                "  unhandled serializer: " + type + " (" + count + " recipe(s), e.g. "
                                    + String.join(", ", samples) + ")"), false);
                        });
                    }
                    return 1;
                }))
                .then(Commands.literal("inspect")
                    .then(Commands.argument("material", StringArgumentType.word()).executes(ctx -> {
                        String mat = StringArgumentType.getString(ctx, "material");
                        PackConfig cfg = ReSource.packConfig();
                        SelectionResolver.ResolutionSnapshot snap = LIVE_RESOLUTION.get();
                        List<String> lines = new ArrayList<>();
                        for (var decl : cfg.materials()) {
                            if (decl.id().equals(mat)) {
                                lines.add("Declared custom material '" + mat + "': forms="
                                    + decl.forms().stream().map(MaterialForm::key).toList());
                            }
                        }
                        for (var outcome : snap.outcomes().values()) {
                            if (outcome.material().equals(mat)) {
                                lines.add("Selection " + outcome.ruleKey() + ": status=" + outcome.status().key()
                                    + " target=" + outcome.resolvedTarget()
                                    + " uses=" + outcome.uses().stream().map(PackConfig.GameplayUse::key).sorted().toList()
                                    + (outcome.missingPreferredSuppliers().isEmpty() ? ""
                                        : " missing=" + outcome.missingPreferredSuppliers()));
                            }
                        }
                        Map<Identifier, Set<Identifier>> autoTargets = new TreeMap<>();
                        clientReplacements().forEach((src, dst) -> {
                            if (matchesMaterialInspect(dst, mat) || matchesMaterialInspect(src, mat)) {
                                autoTargets.computeIfAbsent(dst, ignored -> new TreeSet<>()).add(src);
                            }
                        });
                        autoTargets.forEach((dst, sources) ->
                            lines.add("Active unification -> " + dst + " (replaces " + sources + ")"));
                        if (lines.isEmpty()) {
                            List<Identifier> forms = activeForms.stream()
                                .filter(id -> matchesMaterialInspect(id, mat))
                                .sorted()
                                .toList();
                            if (!forms.isEmpty()) {
                                lines.add("Active ReSource forms for '" + mat + "': " + forms);
                            }
                        }
                        if (lines.isEmpty()) {
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                "No active unification, custom declaration, or pack selection rule for material '" + mat + "'."), false);
                        } else {
                            for (String line : lines) {
                                ctx.getSource().sendSuccess(() -> Component.literal(line), false);
                            }
                        }
                        return lines.size();
                    }))));
    }

    static boolean matchesMaterialInspect(Identifier id, String mat) {
        String path = id.getPath();
        if (MaterialCandidates.oreHost(path, mat) != null) {
            return true;
        }
        String fam = MaterialFamilies.family(id);
        if (fam != null) {
            return mat.equals(fam);
        }
        if (path.equals(mat) || path.equals("raw_" + mat) || path.equals("raw_" + mat + "_block")
                || path.endsWith("/" + mat)) {
            return true;
        }
        for (String form : List.of("ingot", "nugget", "dust", "gem", "block", "raw", "raw_block",
                "plate", "gear", "rod", "wire", "sheet", "crystal", "shard", "clump", "dirty_dust")) {
            if (MaterialCandidates.matchesForm(path, mat, form)
                    || path.equals(mat + "_" + form) || path.equals(form + "_" + mat)) {
                return true;
            }
        }
        return false;
    }

    private static final class RewriteAccumulator {
        boolean changed;
        int skippedNonItem;
        int preservedComponents;
        int excluded;
        final List<String> changes = new ArrayList<>();
        final List<String> preservedReasons = new ArrayList<>();
    }

    public static Map<String, Integer> runtimeCountersSnapshot() {
        Map<String, Integer> out = new LinkedHashMap<>();
        out.put("recipes_scanned", RECIPES_SCANNED.get());
        out.put("recipes_rewritten", RECIPES_REWRITTEN.get());
        out.put("recipes_deduplicated", RECIPES_DEDUPLICATED.get());
        out.put("recipes_unhandled_type", RECIPES_UNHANDLED_TYPE.get());
        out.put("recipes_skipped_non_item", RECIPES_SKIPPED_NON_ITEM.get());
        out.put("recipes_preserved_components", RECIPES_PRESERVED_COMPONENTS.get());
        out.put("recipes_excluded", RECIPES_EXCLUDED.get());
        out.put("loot_rewritten", LOOT_REWRITTEN.get());
        out.put("loot_preserved_components", LOOT_PRESERVED_COMPONENTS.get());
        out.put("pickup_rewritten", PICKUP_REWRITTEN.get());
        out.put("pickup_preserved_components", PICKUP_PRESERVED_COMPONENTS.get());
        out.put("inventory_rewritten", INVENTORY_REWRITTEN.get());
        out.put("inventory_preserved_components", INVENTORY_PRESERVED_COMPONENTS.get());
        return Collections.unmodifiableMap(out);
    }

    public static Path writeAuditReport() {
        PackConfig cfg = ReSource.packConfig();
        Path auditPath = FMLPaths.GAMEDIR.get().resolve("logs").resolve(AUDIT_FILENAME);
        try {
            Files.createDirectories(auditPath.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("profile_id", cfg.profileId());
            root.put("unification_mode", cfg.unificationMode().key());
            root.put("unify_single_provider_ores", cfg.unifySingleProviderOres());
            root.put("worldgen_rules_loaded", WorldgenConfig.active().rules().size());
            root.put("datapack_adapters_loaded", datapackRecipeAdapters.stream()
                .map(a -> a.recipeType().toString()).sorted().toList());
            root.put("pack_adapters_loaded", cfg.recipeAdapters().stream()
                .map(a -> a.recipeType().toString()).sorted().toList());
            root.put("active_replacements", clientReplacements().entrySet().stream()
                .collect(TreeMap::new, (m, e) -> m.put(e.getKey().toString(), e.getValue().toString()), Map::putAll));

            var primary = MaterialFamilies.primaryOwners(null, null);
            Map<String, List<String>> shared = new TreeMap<>();
            Map<String, List<String>> singleNative = new TreeMap<>();
            primary.forEach((family, owners) -> {
                List<String> sortedOwners = new ArrayList<>(new TreeSet<>(owners));
                if (MaterialFamilies.isShared(owners, cfg)) shared.put(family, sortedOwners);
                else singleNative.put(family, sortedOwners);
            });
            root.put("shared_material_families", shared);
            root.put("native_single_provider_families", singleNative);

            Map<String, Object> unhandled = new TreeMap<>();
            new TreeMap<>(UNHANDLED_MATERIAL_SERIALIZERS).forEach((type, stats) -> {
                Map<String, Object> row = new LinkedHashMap<>();
                synchronized (stats) {
                    row.put("recipe_count", stats.count);
                    row.put("sample_recipes", List.copyOf(stats.samples));
                }
                Map<String, Object> stub = new LinkedHashMap<>();
                stub.put("recipe_type", type);
                stub.put("item_result_paths", List.of("result"));
                stub.put("ingredient_paths", List.of("ingredient"));
                row.put("suggested_adapter_stub", stub);
                unhandled.put(type, row);
            });
            root.put("unhandled_material_serializers", unhandled);
            Files.writeString(auditPath, PRETTY_GSON.toJson(root) + "\n", StandardCharsets.UTF_8);
        } catch (IOException ex) {
            LOGGER.warn("Unable to write ReSource audit report to {}", auditPath, ex);
        }
        return auditPath;
    }
}
