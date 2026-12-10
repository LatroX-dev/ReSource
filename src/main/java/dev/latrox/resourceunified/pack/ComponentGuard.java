package dev.latrox.resourceunified.pack;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Enforces explicit compatibility rules for default prototype components, runtime stack
 * DataComponentPatches, and recipe JSON result components. Unknown, mismatched, or
 * mod-specific components prevent automatic substitution so special mod mechanics are preserved.
 */
public final class ComponentGuard {
    private static final Set<Identifier> IDENTITY_PROTOTYPE_COMPONENTS = Set.of(
        Identifier.fromNamespaceAndPath("minecraft", "item_model"),
        Identifier.fromNamespaceAndPath("minecraft", "item_name"));
    private static final Set<Identifier> NON_IGNORABLE_PROTOTYPE_COMPONENTS = Set.of(
        PackConfig.MAX_STACK_SIZE_COMPONENT);

    public record CheckResult(boolean allowed, @Nullable String reason) {
        public static final CheckResult OK = new CheckResult(true, null);

        public static CheckResult refused(String reason) {
            return new CheckResult(false, reason);
        }
    }

    private ComponentGuard() {}

    /**
     * Checks whether replacing {@code source} with {@code target} preserves all functional
     * default prototype components (including trim materials, food, durability, stack size,
     * and any mod-specific default components).
     */
    public static CheckResult checkPrototypeCompatibility(Item source, Item target,
                                                          Set<Identifier> ignoredPrototypeComponents) {
        if (source == target) {
            return CheckResult.OK;
        }
        return checkPrototypeCompatibility(source.components(), target.components(), ignoredPrototypeComponents);
    }

    /**
     * Compares two item prototype {@link DataComponentMap}s directly (works both with bound
     * holders and with pending component maps built during early reload events).
     */
    public static CheckResult checkPrototypeCompatibility(DataComponentMap sourceProto, DataComponentMap targetProto,
                                                          Set<Identifier> ignoredPrototypeComponents) {
        Set<DataComponentType<?>> allTypes = new LinkedHashSet<>(sourceProto.keySet());
        allTypes.addAll(targetProto.keySet());

        for (DataComponentType<?> type : allTypes) {
            Identifier key = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type);
            if (key == null) {
                return CheckResult.refused("unknown_prototype_component");
            }
            if (IDENTITY_PROTOTYPE_COMPONENTS.contains(key)
                    || (!NON_IGNORABLE_PROTOTYPE_COMPONENTS.contains(key) && ignoredPrototypeComponents.contains(key))) {
                continue;
            }
            Object sourceVal = sourceProto.get(type);
            Object targetVal = targetProto.get(type);
            if (!Objects.equals(sourceVal, targetVal)) {
                String prefix = key.getNamespace().equals("minecraft")
                    ? "mismatched_prototype_component:"
                    : "mod_specific_prototype_component:";
                return CheckResult.refused(prefix + key);
            }
        }
        return CheckResult.OK;
    }

    /**
     * Checks whether a live {@link ItemStack} can be converted to {@code target} without
     * losing or misinterpreting custom, unknown, removed, or mod-specific components.
     */
    public static CheckResult checkStackCompatibility(ItemStack stack, Item target,
                                                      Set<Identifier> allowedStackComponents,
                                                      Set<Identifier> ignoredPrototypeComponents) {
        if (stack.isEmpty() || stack.getItem() == target) {
            return CheckResult.OK;
        }
        CheckResult protoCheck = checkPrototypeCompatibility(stack.getItem(), target, ignoredPrototypeComponents);
        if (!protoCheck.allowed()) {
            return protoCheck;
        }
        int targetMax = target.getDefaultMaxStackSize();
        if (stack.getCount() > targetMax) {
            return CheckResult.refused("stack_count_exceeds_target_max_stack_size:" + stack.getCount() + ">" + targetMax);
        }
        DataComponentPatch patch = stack.getComponentsPatch();
        if (patch.isEmpty()) {
            return CheckResult.OK;
        }
        for (Map.Entry<DataComponentType<?>, Optional<?>> entry : patch.entrySet()) {
            Identifier key = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(entry.getKey());
            if (key == null) {
                return CheckResult.refused("unknown_stack_component");
            }
            if (entry.getValue().isEmpty()) {
                return CheckResult.refused("removed_default_component:" + key);
            }
            if (NON_IGNORABLE_PROTOTYPE_COMPONENTS.contains(key) || !allowedStackComponents.contains(key)) {
                String prefix = key.getNamespace().equals("minecraft")
                    ? "disallowed_stack_component:"
                    : "mod_specific_stack_component:";
                return CheckResult.refused(prefix + key);
            }
        }
        return CheckResult.OK;
    }

    /**
     * Returns a converted copy of {@code stack} using {@code target}, preserving count and
     * all allowed stack components. Caller must verify {@link #checkStackCompatibility} first.
     */
    public static ItemStack convertStack(ItemStack stack, Item target) {
        return new ItemStack(BuiltInRegistries.ITEM.wrapAsHolder(target), stack.getCount(), stack.getComponentsPatch());
    }

    /**
     * Returns {@code true} if a JSON recipe result object carries explicit non-empty
     * component data that must not be blindly rewritten onto a different item ID.
     */
    public static boolean hasRecipeResultComponents(JsonObject resultObject) {
        return hasNonEmptyMember(resultObject, "components")
            || hasNonEmptyMember(resultObject, "components_patch")
            || hasNonEmptyMember(resultObject, "nbt");
    }

    private static boolean hasNonEmptyMember(JsonObject object, String key) {
        if (!object.has(key)) {
            return false;
        }
        JsonElement el = object.get(key);
        if (el.isJsonNull()) {
            return false;
        }
        if (el.isJsonObject()) {
            return !el.getAsJsonObject().isEmpty();
        }
        if (el.isJsonArray()) {
            return !el.getAsJsonArray().isEmpty();
        }
        return true;
    }
}
