package dev.latrox.resourceunified.compat.emi;

import com.mojang.logging.LogUtils;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.registry.EmiStackList;
import dev.emi.emi.runtime.EmiReloadManager;
import dev.latrox.resourceunified.OreAvailability;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.mixin.EmiStackIndexAccess;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;
import net.neoforged.fml.ModList;

public final class MaterialVisibility {
    private static final TagKey<Item> ALWAYS_VISIBLE = TagKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath(ReSource.ID, "emi/always_visible"));
    private static final TagKey<Item> PRESERVE_NATIVE_MATERIALS = TagKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath(ReSource.ID, "preserve_native_materials"));

    private static boolean hooksRegistered;

    static {
        registerClientHooks();
    }

    public static synchronized void registerClientHooks() {
        if (hooksRegistered) return;
        hooksRegistered = true;
        OreAvailability.onClientUpdate(() -> {
            if (Minecraft.getInstance().level != null && EmiReloadManager.getStatus() != 0) {
                EmiReloadManager.reload();
            }
        });
        OreAvailability.onClientLogout(MaterialSlotProjection::clear);
    }

    public static List<EmiRecipe> apply(List<EmiRecipe> recipes) {
        var active = OreAvailability.clientActiveForms();
        var serverReplacements = OreAvailability.clientReplacements();
        var syncedNatural = OreAvailability.clientNaturalItems();
        if (!OreAvailability.isClientSynced() && active.isEmpty() && syncedNatural.isEmpty() && serverReplacements.isEmpty()) {
            MaterialSlotProjection.clear();
            return recipes;
        }
        var own = new HashSet<Item>();
        BuiltInRegistries.ITEM.entrySet().forEach(entry -> {
            if (entry.getKey().identifier().getNamespace().equals(ReSource.ID)) own.add(entry.getValue());
        });
        var natural = new HashSet<Item>();
        for (var id : syncedNatural) {
            if (!id.getNamespace().equals(ReSource.ID)) continue;
            BuiltInRegistries.ITEM.get(id).ifPresent(holder -> natural.add(holder.value()));
        }
        var obtainable = new HashSet<>(natural);
        var useful = new HashSet<>(natural);
        var preserved = new HashSet<Item>();
        var alwaysVisibleOwn = new HashSet<Item>();
        BuiltInRegistries.ITEM.get(ALWAYS_VISIBLE).stream().flatMap(HolderSet::stream).map(Holder::value)
            .forEach(item -> {
                preserved.add(item);
                if (own.contains(item)) {
                    alwaysVisibleOwn.add(item);
                    obtainable.add(item);
                    useful.add(item);
                }
            });
        BuiltInRegistries.ITEM.get(PRESERVE_NATIVE_MATERIALS).stream().flatMap(HolderSet::stream).map(Holder::value)
            .forEach(preserved::add);

        var routes = new ArrayList<Route>();
        int unreadable = 0;
        Throwable firstError = null;
        for (var recipe : recipes) {
            try {
                if (isDisplayOnly(recipe)) continue;
                var route = Route.read(recipe, own);
                if (route.inputs.isEmpty() && route.outputs.isEmpty()) continue;
                routes.add(route);
                // A consumer with an actual foreign result (or a real sink such as fuel) anchors a chain.
                // Circles that only turn our own materials into other forms cannot anchor themselves.
                if (!route.core && route.foreignOutcome) useful.addAll(route.inputs);
                if (route.smelting && !Collections.disjoint(route.inputs, natural)) useful.addAll(route.outputs);
            } catch (RuntimeException | LinkageError error) {
                // Keep this display and any of its independently readable material slots.
                var participants = readableParticipants(recipe, own);
                obtainable.addAll(participants);
                useful.addAll(participants);
                if (unreadable++ == 0) firstError = error;
            }
        }
        if (unreadable > 0) LogUtils.getLogger().warn(
            "Kept {} partially unreadable EMI displays during material filtering. First error:", unreadable, firstError);
        boolean changed;
        do {
            changed = false;
            for (var route : routes) {
                if (route.obtainableFrom(obtainable)) changed |= obtainable.addAll(route.outputs);
            }
        } while (changed);
        do {
            changed = false;
            for (var route : routes) {
                if (!Collections.disjoint(useful, route.outputs) && route.obtainableFrom(obtainable)) {
                    for (var input : route.inputs) {
                        if (obtainable.contains(input)) changed |= useful.add(input);
                    }
                }
            }
        } while (changed);
        useful.retainAll(obtainable);
        // Item registration, a shared material tag or an integration display cannot establish an extra supplier,
        // unless explicitly pinned visible via #resourceunified:emi/always_visible.
        useful.removeIf(item -> !alwaysVisibleOwn.contains(item) && !active.contains(BuiltInRegistries.ITEM.getKey(item)));

        var hidden = new HashSet<>(own);
        hidden.removeAll(useful);

        var emiOptions = ReSource.packConfig().emi();
        Map<Item, Item> liveAliases = new HashMap<>();
        Map<Item, Set<String>> originNames = new HashMap<>();
        Map<Item, Set<String>> itemNameAliases = new HashMap<>();
        if (!serverReplacements.isEmpty()) {
            serverReplacements.forEach((sourceId, targetId) -> {
                if (sourceId.equals(targetId)) return;
                var src = BuiltInRegistries.ITEM.get(sourceId).map(Holder.Reference::value).orElse(null);
                var dst = BuiltInRegistries.ITEM.get(targetId).map(Holder.Reference::value).orElse(null);
                if (src != null && dst != null && src != dst && !preserved.contains(src)) {
                    liveAliases.put(src, dst);
                    String ns = sourceId.getNamespace();
                    if (!ns.equals(ReSource.ID)) {
                        var names = originNames.computeIfAbsent(dst, ignored -> new LinkedHashSet<>());
                        names.add(ns);
                        names.add(modDisplayName(ns));
                        String srcDisplay = src.getName(src.getDefaultInstance()).getString();
                        String dstDisplay = dst.getName(dst.getDefaultInstance()).getString();
                        if (!srcDisplay.isBlank() && !srcDisplay.equalsIgnoreCase(dstDisplay)) {
                            itemNameAliases.computeIfAbsent(dst, ignored -> new LinkedHashSet<>()).add(srcDisplay);
                        }
                    }
                }
            });
        }
        Map<Item, List<String>> modOrigins = new HashMap<>();
        originNames.forEach((item, names) -> modOrigins.put(item, List.copyOf(names)));
        Map<Item, List<String>> searchNames = new HashMap<>();
        itemNameAliases.forEach((item, names) -> searchNames.put(item, List.copyOf(names)));
        Map<Item, Item> slotMapping = emiOptions.canonicalizeSlots() ? liveAliases : Map.of();
        Map<Item, List<String>> searchOrigins = emiOptions.hideReplacedItems() ? modOrigins : Map.of();
        Map<Item, List<String>> aliasNames = (emiOptions.hideReplacedItems() && emiOptions.searchAliases())
            ? searchNames : Map.of();
        if (!slotMapping.isEmpty() || !searchOrigins.isEmpty() || !aliasNames.isEmpty()) {
            MaterialSlotProjection.install(slotMapping, searchOrigins, aliasNames);
        } else {
            MaterialSlotProjection.clear();
        }
        if (emiOptions.hideReplacedItems() && !liveAliases.isEmpty()) {
            hidden.addAll(liveAliases.keySet());
        }
        if (hidden.isEmpty()) return recipes;
        var hideRecipes = Collections.newSetFromMap(new IdentityHashMap<EmiRecipe, Boolean>());
        for (var route : routes) {
            if (route.core && route.hasOnlyHiddenOutputOrMissingIngredient(hidden)) hideRecipes.add(route.recipe);
        }
        // Retain order, component-bearing stacks and all exclusions already applied by EMI and other plugins.
        var index = EmiStackList.stacks.stream().filter(stack -> !hiddenStack(stack, hidden)).toList();
        if (index.size() != EmiStackList.stacks.size()) {
            EmiStackList.stacks = index;
            var stackIndices = EmiStackIndexAccess.resourceunified$stackIndices();
            var keyIndices = EmiStackIndexAccess.resourceunified$keyIndices();
            stackIndices.clear();
            keyIndices.clear();
            for (int i = 0; i < index.size(); i++) {
                var stack = index.get(i);
                stackIndices.put(stack, i);
                keyIndices.put(stack.getKey(), i);
            }
            EmiStackList.bakeFiltered();
        }
        return recipes.stream().filter(recipe -> !hideRecipes.contains(recipe)).toList();
    }

    private static boolean isDisplayOnly(EmiRecipe recipe) {
        var category = recipe.getCategory().getId();
        if (category.equals(ReSourceEmiPlugin.ORE_GEN_CATEGORY_ID)) return true;
        if (category.getNamespace().equals("emi")) {
            return switch (category.getPath()) {
                case "tag", "ingredient", "resolution", "info", "enchantments", "status_effects" -> true;
                default -> false;
            };
        }
        if (category.getNamespace().equals("minecraft")) {
            if (category.getPath().startsWith("tag_recipes/")) return true;
            if (category.getPath().equals("smithing")) {
                var backing = recipe.getBackingRecipe();
                if (backing != null && backing.value() instanceof SmithingTrimRecipe) return true;
            }
        }
        return category.toString().equals("jei:information");
    }

    private static boolean hiddenStack(EmiStack stack, Set<Item> hidden) {
        return stack.getKey() instanceof Item item && hidden.contains(item) && stack.getComponentChanges().isEmpty();
    }

    private static Set<Item> readableParticipants(EmiRecipe recipe, Set<Item> own) {
        var result = new HashSet<Item>();
        for (var get : List.<Supplier<List<? extends EmiIngredient>>>of(
                recipe::getInputs, recipe::getCatalysts, recipe::getOutputs)) {
            try {
                for (var slot : get.get()) {
                    try {
                        for (var stack : slot.getEmiStacks()) {
                            if (stack.getKey() instanceof Item item && own.contains(item)) result.add(item);
                        }
                    } catch (RuntimeException | LinkageError ignored) { /* Another slot can still be valid. */ }
                }
            } catch (RuntimeException | LinkageError ignored) { /* Try the other two slot lists. */ }
        }
        return result;
    }

    private record Route(EmiRecipe recipe, Set<Item> inputs, List<Set<Item>> required, Set<Item> outputs,
                         boolean foreignOutcome, boolean core, boolean smelting) {
        static Route read(EmiRecipe recipe, Set<Item> own) {
            var inputs = new HashSet<Item>();
            var required = new ArrayList<Set<Item>>();
            collectInputs(recipe.getInputs(), own, inputs, required);
            collectInputs(recipe.getCatalysts(), own, inputs, required);
            var outputs = new HashSet<Item>();
            var results = recipe.getOutputs();
            boolean foreign = results.isEmpty();
            for (var stack : results) {
                if (stack.getKey() instanceof Item item && own.contains(item)) outputs.add(item);
                else if (!stack.isEmpty()) foreign = true;
            }
            var id = recipe.getId();
            boolean core = id != null && id.getNamespace().equals(ReSource.ID);
            var category = recipe.getCategory().getId();
            boolean smelting = category.equals(Identifier.withDefaultNamespace("smelting"))
                || category.equals(Identifier.withDefaultNamespace("blasting"));
            return new Route(recipe, inputs, required, outputs, foreign, core, smelting);
        }

        private static void collectInputs(List<EmiIngredient> slots, Set<Item> own,
                                          Set<Item> inputs, List<Set<Item>> required) {
            for (var slot : slots) {
                var alternatives = new HashSet<Item>();
                boolean foreign = false;
                for (var stack : slot.getEmiStacks()) {
                    if (stack.isEmpty()) continue;
                    if (stack.getKey() instanceof Item item && own.contains(item)) alternatives.add(item);
                    else foreign = true;
                }
                inputs.addAll(alternatives);
                if (!foreign && !alternatives.isEmpty()) required.add(alternatives);
            }
        }

        boolean obtainableFrom(Set<Item> available) {
            for (var slot : required) {
                if (Collections.disjoint(slot, available)) return false;
            }
            return true;
        }

        boolean hasOnlyHiddenOutputOrMissingIngredient(Set<Item> hidden) {
            var results = recipe.getOutputs();
            if (!results.isEmpty() && results.stream().allMatch(stack -> hiddenStack(stack, hidden))) return true;
            for (var input : recipe.getInputs()) {
                var alternatives = input.getEmiStacks();
                if (!alternatives.isEmpty() && alternatives.stream().allMatch(stack -> hiddenStack(stack, hidden))) return true;
            }
            return false;
        }
    }

    private static String modDisplayName(String namespace) {
        if ("minecraft".equals(namespace)) return "Minecraft";
        return ModList.get().getModContainerById(namespace)
            .map(container -> container.getModInfo().getDisplayName())
            .orElse(namespace);
    }

    private MaterialVisibility() {}
}
