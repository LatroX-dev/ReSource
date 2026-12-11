package dev.latrox.resourceunified.pack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.conditions.ICondition;
import org.jspecify.annotations.Nullable;

/**
 * Deterministically resolves pack-author supplier preferences against loaded mods,
 * registered items, live item tags, and prototype component compatibility.
 */
public final class SelectionResolver {
    public enum Status {
        RESOLVED_PREFERRED("resolved_preferred"),
        RESOLVED_FALLBACK("resolved_fallback"),
        RESOLVED_FALLBACK_WARN("resolved_fallback_warn"),
        RESOLVED_EXPLICIT_FALLBACK("resolved_explicit_fallback"),
        RESOLVED_DEFAULT_FALLBACK("resolved_default_fallback"),
        KEPT_ORIGINAL_MISSING_PREFERRED("kept_original_missing_preferred"),
        UNRESOLVED_WARN("unresolved_warn"),
        UNRESOLVED_NO_CANDIDATE("unresolved_no_candidate"),
        FAILED_MISSING_PROVIDER("failed_missing_provider");

        private final String key;

        Status(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }
    }

    public record ReplacementTarget(
        String ruleKey,
        Identifier targetId,
        int maxStackSize,
        Set<Identifier> excludeRecipes,
        Set<Identifier> allowedStackComponents,
        Set<Identifier> ignoredPrototypeComponents
    ) {}

    public record RuleOutcome(
        String ruleKey,
        String material,
        String formKey,
        Identifier tag,
        Status status,
        @Nullable Identifier resolvedTarget,
        @Nullable String winningSupplier,
        PackConfig.MissingProviderPolicy missingProviderPolicy,
        Set<PackConfig.GameplayUse> uses,
        List<String> missingPreferredSuppliers,
        List<String> ambiguousSuppliers,
        List<Identifier> sourceItems,
        List<Identifier> activeMappedSources,
        Map<Identifier, String> skippedPrototypeMismatches,
        List<String> warnings,
        List<String> errors
    ) {}

    public record ResolutionSnapshot(
        PackConfig config,
        Map<String, RuleOutcome> outcomes,
        Map<Identifier, ReplacementTarget> recipeReplacements,
        Map<Identifier, ReplacementTarget> lootReplacements,
        Map<Identifier, ReplacementTarget> pickupReplacements,
        Map<Identifier, ReplacementTarget> inventoryReplacements,
        List<String> warnings,
        List<String> fatalErrors
    ) {
        public static final ResolutionSnapshot EMPTY = new ResolutionSnapshot(
            PackConfig.DEFAULT, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), List.of(), List.of());
    }

    /**
     * Abstraction over registries, loaded mods, tag contents, and prototype component checks
     * so resolution runs identically during reload events, live gameplay, and unit tests.
     */
    public interface RegistryView {
        boolean isModLoaded(String namespace);

        boolean itemExists(Identifier itemId);

        List<Identifier> tagItems(Identifier tagId);

        ComponentGuard.CheckResult checkPrototype(Identifier sourceId, Identifier targetId,
                                                  Set<Identifier> ignoredPrototypeComponents);

        default int maxStackSize(Identifier itemId) {
            return Item.DEFAULT_MAX_STACK_SIZE;
        }

        default @Nullable Boolean isRegistered(Identifier registryId, Identifier valueId) {
            if ("minecraft".equals(registryId.getNamespace()) && "item".equals(registryId.getPath())) {
                return itemExists(valueId);
            }
            return null;
        }
    }

    private SelectionResolver() {}

    public static RegistryView liveView(ICondition.@Nullable IContext conditionContext) {
        Map<Identifier, DataComponentMap> pendingItemComponents = buildPendingItemComponents(conditionContext);
        return new RegistryView() {
            @Override
            public boolean isModLoaded(String namespace) {
                return namespace.equals("minecraft") || ModList.get().isLoaded(namespace);
            }

            @Override
            public boolean itemExists(Identifier itemId) {
                return BuiltInRegistries.ITEM.containsKey(itemId);
            }

            @Override
            public @Nullable Boolean isRegistered(Identifier registryId, Identifier valueId) {
                if ("minecraft".equals(registryId.getNamespace()) && "item".equals(registryId.getPath())) {
                    return itemExists(valueId);
                }
                var reg = BuiltInRegistries.REGISTRY.getValue(registryId);
                return reg != null ? reg.containsKey(valueId) : null;
            }

            @Override
            public List<Identifier> tagItems(Identifier tagId) {
                TagKey<Item> key = TagKey.create(Registries.ITEM, tagId);
                Set<Identifier> members = new TreeSet<>(Comparator.comparing(Identifier::toString));
                if (conditionContext != null) {
                    if (conditionContext.isTagLoaded(key)) {
                        for (Holder<Item> holder : conditionContext.getTag(key)) {
                            holder.unwrapKey().ifPresent(rk -> members.add(rk.identifier()));
                        }
                    }
                } else {
                    BuiltInRegistries.ITEM.get(key).ifPresent(named -> {
                        if (named.isBound()) {
                            for (Holder<Item> holder : named) {
                                holder.unwrapKey().ifPresent(rk -> members.add(rk.identifier()));
                            }
                        }
                    });
                }
                return List.copyOf(members);
            }

            @Override
            public ComponentGuard.CheckResult checkPrototype(Identifier sourceId, Identifier targetId,
                                                             Set<Identifier> ignoredPrototypeComponents) {
                if (sourceId.equals(targetId)) {
                    return ComponentGuard.CheckResult.OK;
                }
                if (pendingItemComponents != null) {
                    DataComponentMap srcMap = pendingItemComponents.get(sourceId);
                    DataComponentMap dstMap = pendingItemComponents.get(targetId);
                    if (srcMap == null || dstMap == null) {
                        return ComponentGuard.CheckResult.refused("unregistered_item");
                    }
                    return ComponentGuard.checkPrototypeCompatibility(srcMap, dstMap, ignoredPrototypeComponents);
                }
                Optional<Holder.Reference<Item>> src = BuiltInRegistries.ITEM.get(sourceId);
                Optional<Holder.Reference<Item>> dst = BuiltInRegistries.ITEM.get(targetId);
                if (src.isEmpty() || dst.isEmpty()) {
                    return ComponentGuard.CheckResult.refused("unregistered_item");
                }
                return ComponentGuard.checkPrototypeCompatibility(
                    src.get().value(), dst.get().value(), ignoredPrototypeComponents);
            }

            @Override
            public int maxStackSize(Identifier itemId) {
                if (pendingItemComponents != null) {
                    DataComponentMap comps = pendingItemComponents.get(itemId);
                    if (comps != null) {
                        return comps.getOrDefault(DataComponents.MAX_STACK_SIZE, Item.DEFAULT_MAX_STACK_SIZE);
                    }
                }
                return BuiltInRegistries.ITEM.get(itemId)
                    .map(h -> h.value().getDefaultMaxStackSize())
                    .orElse(Item.DEFAULT_MAX_STACK_SIZE);
            }
        };
    }

    private static @Nullable Map<Identifier, DataComponentMap> buildPendingItemComponents(
            ICondition.@Nullable IContext conditionContext) {
        if (conditionContext == null || !(conditionContext.registries() instanceof HolderLookup.Provider provider)) {
            return null;
        }
        Map<Identifier, DataComponentMap> map = new HashMap<>();
        for (var pending : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(provider)) {
            if (pending.key().equals(Registries.ITEM)) {
                pending.forEach((holder, components) ->
                    holder.unwrapKey().ifPresent(rk -> map.put(rk.identifier(), components)));
            }
        }
        return map;
    }

    public static ResolutionSnapshot resolve(PackConfig config, RegistryView view) {
        if (config.selections().isEmpty()) {
            return new ResolutionSnapshot(config, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), List.of(), List.of());
        }
        Map<String, RuleOutcome> outcomes = new LinkedHashMap<>();
        Map<Identifier, ReplacementTarget> recipeMap = new TreeMap<>(Comparator.comparing(Identifier::toString));
        Map<Identifier, ReplacementTarget> lootMap = new TreeMap<>(Comparator.comparing(Identifier::toString));
        Map<Identifier, ReplacementTarget> pickupMap = new TreeMap<>(Comparator.comparing(Identifier::toString));
        Map<Identifier, ReplacementTarget> inventoryMap = new TreeMap<>(Comparator.comparing(Identifier::toString));
        List<String> allWarnings = new ArrayList<>();
        List<String> fatalErrors = new ArrayList<>();

        for (PackConfig.SelectionRule rule : config.selections()) {
            List<String> ruleWarnings = new ArrayList<>();
            List<String> ruleErrors = new ArrayList<>();
            List<String> missingSuppliers = new ArrayList<>();
            List<String> ambiguousSuppliers = new ArrayList<>();

            // Validate explicit registry references for loaded mods.
            validateExplicitIds(rule, view, ruleWarnings, ruleErrors);

            // Gather live candidate sources from tag + explicit aliases + ReSource default, minus exclusions.
            List<Identifier> tagMembers = view.tagItems(rule.tag());
            Set<Identifier> sources = new TreeSet<>(Comparator.comparing(Identifier::toString));
            for (Identifier id : tagMembers) {
                if (view.itemExists(id) && !rule.excludeItems().contains(id)) {
                    sources.add(id);
                }
            }
            for (Identifier extra : rule.extraItems()) {
                if (view.itemExists(extra) && !rule.excludeItems().contains(extra)) {
                    sources.add(extra);
                }
            }
            for (Identifier cand : rule.candidates().values()) {
                if (view.itemExists(cand) && !rule.excludeItems().contains(cand)) {
                    sources.add(cand);
                }
            }
            for (PackConfig.SupplierSpec spec : rule.supplierPreference()) {
                if (spec.isExplicitItem() && view.itemExists(spec.explicitItemId())
                        && !rule.excludeItems().contains(spec.explicitItemId())) {
                    sources.add(spec.explicitItemId());
                }
            }
            Identifier defaultRu = rule.defaultResourceUnifiedId();
            if (defaultRu != null && view.itemExists(defaultRu) && !rule.excludeItems().contains(defaultRu)) {
                sources.add(defaultRu);
            }

            // Walk supplier_preference deterministically.
            Identifier chosenTarget = null;
            String winningSpec = null;
            int winningIndex = -1;

            for (int i = 0; i < rule.supplierPreference().size(); i++) {
                PackConfig.SupplierSpec spec = rule.supplierPreference().get(i);
                CandidateLookup lookup = resolveSpec(spec, rule, tagMembers, view);
                if (lookup.foundId() != null) {
                    chosenTarget = lookup.foundId();
                    winningSpec = spec.raw();
                    winningIndex = i;
                    break;
                }
                if (lookup.ambiguousMessage() != null) {
                    ambiguousSuppliers.add(lookup.ambiguousMessage());
                    ruleWarnings.add(rule.ruleKey() + ": " + lookup.ambiguousMessage());
                }
                if (lookup.missingMessage() != null) {
                    missingSuppliers.add(lookup.missingMessage());
                }
            }

            Status status = Status.UNRESOLVED_NO_CANDIDATE;
            if (chosenTarget != null && winningIndex == 0) {
                status = Status.RESOLVED_PREFERRED;
            } else if (chosenTarget != null) {
                if (rule.missingProvider() == PackConfig.MissingProviderPolicy.KEEP_ORIGINAL) {
                    chosenTarget = null;
                    winningSpec = null;
                    status = Status.KEPT_ORIGINAL_MISSING_PREFERRED;
                    ruleWarnings.add(rule.ruleKey() + ": top preferred supplier unavailable ("
                        + String.join("; ", missingSuppliers) + "); keeping original items per missing_provider=keep_original");
                } else if (rule.missingProvider() == PackConfig.MissingProviderPolicy.WARN) {
                    status = Status.RESOLVED_FALLBACK_WARN;
                    ruleWarnings.add(rule.ruleKey() + ": preferred supplier(s) unavailable ("
                        + String.join("; ", missingSuppliers) + "); resolved fallback supplier '"
                        + winningSpec + "' -> " + chosenTarget);
                } else {
                    status = Status.RESOLVED_FALLBACK;
                }
            } else {
                // None of supplier_preference entries resolved.
                switch (rule.missingProvider()) {
                    case FAIL -> {
                        status = Status.FAILED_MISSING_PROVIDER;
                        String msg = rule.ruleKey() + ": no preferred supplier available ("
                            + String.join("; ", missingSuppliers)
                            + (ambiguousSuppliers.isEmpty() ? "" : "; ambiguous: " + String.join("; ", ambiguousSuppliers))
                            + ") under missing_provider=fail";
                        ruleErrors.add(msg);
                    }
                    case KEEP_ORIGINAL -> {
                        status = Status.KEPT_ORIGINAL_MISSING_PREFERRED;
                        ruleWarnings.add(rule.ruleKey() + ": preferred supplier(s) unavailable ("
                            + String.join("; ", missingSuppliers) + "); keeping original items");
                    }
                    case WARN -> {
                        status = Status.UNRESOLVED_WARN;
                        ruleWarnings.add(rule.ruleKey() + ": no supplier in supplier_preference available ("
                            + String.join("; ", missingSuppliers) + "); leaving outputs unchanged");
                    }
                    case FALLBACK -> {
                        if (rule.fallback() != null && view.itemExists(rule.fallback())
                                && !rule.excludeItems().contains(rule.fallback())) {
                            chosenTarget = rule.fallback();
                            winningSpec = "fallback:" + chosenTarget;
                            status = Status.RESOLVED_EXPLICIT_FALLBACK;
                            sources.add(chosenTarget);
                        } else if (defaultRu != null && view.itemExists(defaultRu)
                                && !rule.excludeItems().contains(defaultRu)) {
                            chosenTarget = defaultRu;
                            winningSpec = "default:" + chosenTarget;
                            status = Status.RESOLVED_DEFAULT_FALLBACK;
                        } else {
                            status = Status.UNRESOLVED_NO_CANDIDATE;
                            ruleWarnings.add(rule.ruleKey() + ": no preferred supplier or fallback item registered ("
                                + String.join("; ", missingSuppliers) + ")");
                        }
                    }
                }
            }

            List<Identifier> activeMapped = new ArrayList<>();
            Map<Identifier, String> skippedProto = new TreeMap<>(Comparator.comparing(Identifier::toString));

            if (chosenTarget != null && !rule.uses().isEmpty()) {
                int targetMaxStack = view.maxStackSize(chosenTarget);
                ReplacementTarget target = new ReplacementTarget(
                    rule.ruleKey(), chosenTarget, targetMaxStack, rule.excludeRecipes(),
                    rule.allowedStackComponents(), rule.ignoredPrototypeComponents());
                for (Identifier sourceId : sources) {
                    if (sourceId.equals(chosenTarget)) {
                        continue;
                    }
                    if (config.isProtectedMod(sourceId.getNamespace())) {
                        skippedProto.put(sourceId, "protected_mod:" + sourceId.getNamespace());
                        continue;
                    }
                    ComponentGuard.CheckResult proto = view.checkPrototype(
                        sourceId, chosenTarget, rule.ignoredPrototypeComponents());
                    if (!proto.allowed()) {
                        skippedProto.put(sourceId, proto.reason());
                        ruleWarnings.add(rule.ruleKey() + ": preserved " + sourceId + " instead of mapping to "
                            + chosenTarget + " (" + proto.reason() + ")");
                        continue;
                    }
                    activeMapped.add(sourceId);
                    if (rule.uses().contains(PackConfig.GameplayUse.RECIPES)) {
                        registerReplacement(recipeMap, sourceId, target, "recipes", fatalErrors);
                    }
                    if (rule.uses().contains(PackConfig.GameplayUse.LOOT)) {
                        registerReplacement(lootMap, sourceId, target, "loot", fatalErrors);
                    }
                    if (rule.uses().contains(PackConfig.GameplayUse.PICKUP)) {
                        registerReplacement(pickupMap, sourceId, target, "pickup", fatalErrors);
                    }
                    if (rule.uses().contains(PackConfig.GameplayUse.INVENTORY)) {
                        registerReplacement(inventoryMap, sourceId, target, "inventory", fatalErrors);
                    }
                }
            }

            allWarnings.addAll(ruleWarnings);
            fatalErrors.addAll(ruleErrors);
            outcomes.put(rule.ruleKey(), new RuleOutcome(
                rule.ruleKey(), rule.material(), rule.formKey(), rule.tag(), status, chosenTarget,
                winningSpec, rule.missingProvider(), rule.uses(), List.copyOf(missingSuppliers),
                List.copyOf(ambiguousSuppliers), List.copyOf(sources), List.copyOf(activeMapped),
                Map.copyOf(skippedProto), List.copyOf(ruleWarnings), List.copyOf(ruleErrors)));
        }

        return new ResolutionSnapshot(
            config, Map.copyOf(outcomes), Map.copyOf(recipeMap), Map.copyOf(lootMap),
            Map.copyOf(pickupMap), Map.copyOf(inventoryMap), List.copyOf(allWarnings), List.copyOf(fatalErrors));
    }

    private record CandidateLookup(@Nullable Identifier foundId, @Nullable String missingMessage,
                                   @Nullable String ambiguousMessage) {}

    private static CandidateLookup resolveSpec(PackConfig.SupplierSpec spec, PackConfig.SelectionRule rule,
                                               List<Identifier> tagMembers, RegistryView view) {
        if (spec.isExplicitItem()) {
            Identifier itemId = spec.explicitItemId();
            if (rule.excludeItems().contains(itemId)) {
                return new CandidateLookup(null, itemId + " (excluded by exclude_items)", null);
            }
            if (!view.isModLoaded(itemId.getNamespace())) {
                return new CandidateLookup(null, itemId + " (mod '" + itemId.getNamespace() + "' not loaded)", null);
            }
            if (!view.itemExists(itemId)) {
                return new CandidateLookup(null, itemId + " (item not registered)", null);
            }
            return new CandidateLookup(itemId, null, null);
        }

        String ns = spec.namespace();
        if (!view.isModLoaded(ns)) {
            return new CandidateLookup(null, "mod '" + ns + "' not loaded", null);
        }

        Identifier pinned = rule.candidates().get(ns);
        if (pinned != null) {
            if (rule.excludeItems().contains(pinned)) {
                return new CandidateLookup(null, "pinned candidate " + pinned + " excluded", null);
            }
            if (view.itemExists(pinned)) {
                return new CandidateLookup(pinned, null, null);
            }
            return new CandidateLookup(null, "pinned candidate " + pinned + " not registered", null);
        }

        List<Identifier> matches = new ArrayList<>();
        for (Identifier id : tagMembers) {
            if (id.getNamespace().equals(ns) && view.itemExists(id) && !rule.excludeItems().contains(id)) {
                matches.add(id);
            }
        }
        if (matches.size() == 1) {
            return new CandidateLookup(matches.getFirst(), null, null);
        }
        if (matches.size() > 1) {
            return new CandidateLookup(null,
                "mod '" + ns + "' has ambiguous candidates in #" + rule.tag(),
                "ambiguous candidates from '" + ns + "' in #" + rule.tag() + ": " + matches
                    + " (pin one via 'candidates." + ns + "' or exclude extras via 'exclude_items')");
        }

        if (ns.equals("resourceunified")) {
            Identifier defaultRu = rule.defaultResourceUnifiedId();
            if (defaultRu != null && view.itemExists(defaultRu) && !rule.excludeItems().contains(defaultRu)) {
                return new CandidateLookup(defaultRu, null, null);
            }
        }
        return new CandidateLookup(null, "mod '" + ns + "' loaded but has no candidate in #" + rule.tag(), null);
    }

    private static void validateExplicitIds(PackConfig.SelectionRule rule, RegistryView view,
                                            List<String> warnings, List<String> errors) {
        for (var entry : rule.candidates().entrySet()) {
            Identifier id = entry.getValue();
            if (view.isModLoaded(id.getNamespace()) && !view.itemExists(id)) {
                String msg = rule.ruleKey() + ": candidate item '" + id
                    + "' does not exist in registry even though mod '" + id.getNamespace() + "' is loaded";
                if (rule.missingProvider() == PackConfig.MissingProviderPolicy.FAIL) {
                    errors.add(msg);
                } else {
                    warnings.add(msg);
                }
            }
        }
        if (rule.fallback() != null && view.isModLoaded(rule.fallback().getNamespace()) && !view.itemExists(rule.fallback())) {
            warnings.add(rule.ruleKey() + ": fallback item '" + rule.fallback() + "' is not registered");
        }
        for (Identifier extra : rule.extraItems()) {
            if (view.isModLoaded(extra.getNamespace()) && !view.itemExists(extra)) {
                warnings.add(rule.ruleKey() + ": extra_items entry '" + extra + "' is not registered");
            }
        }
    }

    private static void registerReplacement(Map<Identifier, ReplacementTarget> map, Identifier sourceId,
                                            ReplacementTarget target, String useName, List<String> fatalErrors) {
        ReplacementTarget existing = map.putIfAbsent(sourceId, target);
        if (existing != null && !existing.targetId().equals(target.targetId())) {
            fatalErrors.add("Conflicting " + useName + " replacement for source item '" + sourceId + "': rule '"
                + existing.ruleKey() + "' selects '" + existing.targetId() + "' while rule '"
                + target.ruleKey() + "' selects '" + target.targetId() + "'");
        }
    }
}
