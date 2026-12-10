package dev.latrox.resourceunified.compat.emi;

import com.google.common.collect.MapMaker;
import dev.emi.emi.api.stack.Comparison;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.stack.ItemEmiStack;
import dev.emi.emi.api.stack.ListEmiIngredient;
import dev.emi.emi.api.stack.TagEmiIngredient;
import dev.latrox.resourceunified.OreAvailability;
import dev.latrox.resourceunified.mixin.EmiStackComparisonAccess;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import org.jspecify.annotations.Nullable;

/**
 * Projects replaced plain duplicate items to their canonical material across EMI recipe slots,
 * tag pages, recipe-tree displays, {@code @mod} search queries, and loot/worldgen output indices
 * for standalone modpacks. Underlying recipe ingredients remain intact for crafting transfer
 * and missing-item checks.
 */
public final class MaterialSlotProjection {
    private static final Set<String> LOOT_OUTPUT_CATEGORIES = Set.of(
        "ali:block_loot",
        "ali:chest_loot",
        "ali:entity_loot",
        "ali:fishing_loot",
        "ali:gameplay_loot",
        "ali:hero_loot",
        "jeresources:mob",
        "jeiworldgen:world_generation"
    );

    private static volatile Map<Item, Item> aliases = Map.of();
    private static volatile Map<Item, List<String>> modOrigins = Map.of();
    private static volatile Map<Item, List<String>> nameAliases = Map.of();
    private static final ConcurrentMap<EmiIngredient, CachedGroup> GROUPS = new MapMaker().weakKeys().makeMap();
    private static final ThreadLocal<Integer> ORIGINAL_DEPTH = new ThreadLocal<>();

    private MaterialSlotProjection() {}

    static void install(Map<Item, Item> mapping, Map<Item, List<String>> origins, Map<Item, List<String>> names) {
        aliases = Map.copyOf(mapping);
        modOrigins = Map.copyOf(origins);
        nameAliases = Map.copyOf(names);
        GROUPS.clear();
    }

    static void clear() {
        if (!aliases.isEmpty() || !modOrigins.isEmpty() || !nameAliases.isEmpty()) {
            aliases = Map.of();
            modOrigins = Map.of();
            nameAliases = Map.of();
            GROUPS.clear();
        }
    }

    public static boolean isActive() {
        return !aliases.isEmpty() && !OreAvailability.clientReplacements().isEmpty();
    }

    public static boolean matchesMod(EmiStack stack, @Nullable String query) {
        if (query == null || stack == null || !stack.getComponentChanges().isEmpty()
                || OreAvailability.clientReplacements().isEmpty()) {
            return false;
        }
        if (!(stack.getKey() instanceof Item item)) return false;
        List<String> names = modOrigins.get(item);
        if (names == null) return false;
        String needle = query.toLowerCase(Locale.ROOT);
        for (String name : names) {
            if (name.toLowerCase(Locale.ROOT).contains(needle)) return true;
        }
        return false;
    }

    public static boolean matchesModRegex(EmiStack stack, @Nullable Pattern pattern) {
        if (pattern == null || stack == null || !stack.getComponentChanges().isEmpty()
                || OreAvailability.clientReplacements().isEmpty()) {
            return false;
        }
        if (!(stack.getKey() instanceof Item item)) return false;
        List<String> names = modOrigins.get(item);
        if (names == null) return false;
        for (String name : names) {
            if (pattern.matcher(name).find()) return true;
        }
        return false;
    }

    public static boolean matchesName(EmiStack stack, @Nullable String query) {
        if (query == null || query.isEmpty() || stack == null || !stack.getComponentChanges().isEmpty()
                || OreAvailability.clientReplacements().isEmpty()) {
            return false;
        }
        if (!(stack.getKey() instanceof Item item)) return false;
        List<String> names = nameAliases.get(item);
        if (names == null) return false;
        String needle = query.toLowerCase(Locale.ROOT);
        for (String name : names) {
            if (name.toLowerCase(Locale.ROOT).contains(needle)) return true;
        }
        return false;
    }

    public static boolean matchesNameRegex(EmiStack stack, @Nullable Pattern pattern) {
        if (pattern == null || stack == null || !stack.getComponentChanges().isEmpty()
                || OreAvailability.clientReplacements().isEmpty()) {
            return false;
        }
        if (!(stack.getKey() instanceof Item item)) return false;
        List<String> names = nameAliases.get(item);
        if (names == null) return false;
        for (String name : names) {
            if (pattern.matcher(name).find()) return true;
        }
        return false;
    }

    public static boolean isLootOutputCategory(@Nullable Identifier categoryId) {
        return categoryId != null && LOOT_OUTPUT_CATEGORIES.contains(categoryId.toString());
    }

    public static @Nullable Item canonicalLootOutputItem(@Nullable EmiStack stack) {
        if (!isActive() || stack == null || stack.getClass() != ItemEmiStack.class
                || !stack.getComponentChanges().isEmpty() || !(stack.getKey() instanceof Item item)) {
            return null;
        }
        Item target = aliases.get(item);
        return target != null && target != item ? target : null;
    }

    /** Retains actual tag members for EMI tag resolution while presenting each unified equivalent once. */
    public static List<EmiStack> tagPageMembers(List<EmiStack> originals) {
        if (!isActive() || originals == null || originals.size() <= 1) return originals;
        Map<Item, Item> mapping = aliases;
        var representatives = new HashMap<Choice, EmiStack>();
        for (EmiStack original : originals) {
            if (!affected(original, mapping)) continue;
            EmiStack mapped = displayStack(original, mapping);
            if (mapped == original) continue;
            Choice key = Choice.of(mapped);
            if (key != null) representatives.putIfAbsent(key, original);
        }
        if (representatives.isEmpty()) return originals;
        for (EmiStack original : originals) {
            Choice key = Choice.of(original);
            if (key != null && representatives.containsKey(key)) {
                representatives.put(key, original);
            }
        }
        var result = new ArrayList<EmiStack>(originals.size());
        var seen = new HashSet<Choice>();
        for (EmiStack original : originals) {
            Choice key = Choice.of(displayStack(original, mapping));
            EmiStack representative = key == null ? null : representatives.get(key);
            if (representative == null) result.add(original);
            else if (seen.add(key)) result.add(representative);
        }
        return result.size() == originals.size() ? originals : List.copyOf(result);
    }

    public static void enterOriginal() {
        Integer depth = ORIGINAL_DEPTH.get();
        ORIGINAL_DEPTH.set(depth == null ? 1 : depth + 1);
    }

    public static void exitOriginal() {
        Integer depth = ORIGINAL_DEPTH.get();
        if (depth == null) return;
        if (depth <= 1) ORIGINAL_DEPTH.remove();
        else ORIGINAL_DEPTH.set(depth - 1);
    }

    private static boolean useOriginal() {
        Integer depth = ORIGINAL_DEPTH.get();
        return depth != null && depth > 0;
    }

    private static boolean empty(EmiStack stack) {
        return stack == null || stack.isEmpty();
    }

    private static boolean ordinary(EmiStack stack) {
        return stack.getClass() == ItemEmiStack.class && stack.getComponentChanges().isEmpty()
            && ((EmiStackComparisonAccess) stack).resourceunified$comparison() == Comparison.DEFAULT_COMPARISON;
    }

    private static boolean simple(EmiStack stack) {
        if (empty(stack) || !ordinary(stack)) return false;
        EmiStack remainder = stack.getRemainder();
        return empty(remainder) || (ordinary(remainder) && empty(remainder.getRemainder()));
    }

    private static boolean affected(EmiStack stack, Map<Item, Item> mapping) {
        if (!simple(stack)) return false;
        return mapping.containsKey(stack.getKey())
            || (!empty(stack.getRemainder()) && mapping.containsKey(stack.getRemainder().getKey()));
    }

    private static EmiStack displayStack(EmiStack original, Map<Item, Item> mapping) {
        if (!simple(original)) return original;
        Item target = mapping.get(original.getKey());
        EmiStack remainder = original.getRemainder();
        Item remainderTarget = empty(remainder) ? null : mapping.get(remainder.getKey());
        if (target == null && remainderTarget == null) return original;
        EmiStack shown = target == null ? original.copy() : replacement(original, target);
        return shown.setRemainder(remainderTarget == null ? remainder : replacement(remainder, remainderTarget));
    }

    private static EmiStack replacement(EmiStack source, Item target) {
        return EmiStack.of(target, source.getAmount()).setChance(source.getChance());
    }

    private record Choice(Object item, long amount, float chance, Object remainder, long remainderAmount, float remainderChance) {
        static Choice of(EmiIngredient member) {
            if (!(member instanceof EmiStack stack) || !simple(stack)) return null;
            var rest = stack.getRemainder();
            return empty(rest)
                ? new Choice(stack.getKey(), stack.getAmount(), stack.getChance(), null, 0, 0)
                : new Choice(stack.getKey(), stack.getAmount(), stack.getChance(), rest.getKey(), rest.getAmount(), rest.getChance());
        }
    }

    private static boolean plainUnit(EmiStack member) {
        return !empty(member) && ordinary(member) && empty(member.getRemainder())
            && member.getAmount() == 1 && member.getChance() == 1;
    }

    private record CachedGroup(EmiStack[] members, long amount, float chance, Map<Item, Item> mapping, EmiIngredient shown) {
        boolean matches(EmiIngredient source, List<? extends EmiIngredient> current, Map<Item, Item> live) {
            if (mapping != live || current.size() != members.length || source.getAmount() != amount || source.getChance() != chance) {
                return false;
            }
            for (int i = 0; i < members.length; i++) {
                if (current.get(i) != members[i] || !plainUnit(members[i])) return false;
            }
            return true;
        }
    }

    public static EmiIngredient display(EmiIngredient original) {
        if (original == null || useOriginal() || OreAvailability.clientReplacements().isEmpty()) return original;
        Map<Item, Item> mapping = aliases;
        if (mapping.isEmpty()) return original;
        if (original instanceof EmiStack one) return displayStack(one, mapping);
        if (original.getClass() != ListEmiIngredient.class && original.getClass() != TagEmiIngredient.class) {
            return original;
        }
        List<? extends EmiIngredient> members = original instanceof ListEmiIngredient list
            ? list.getIngredients() : original.getEmiStacks();
        CachedGroup cached = GROUPS.get(original);
        if (cached != null && cached.matches(original, members, mapping)) return cached.shown();

        boolean needsProjection = false;
        for (EmiStack member : original.getEmiStacks()) {
            if (affected(member, mapping)) {
                needsProjection = true;
                break;
            }
        }
        if (!needsProjection) return original;

        var options = new ArrayList<EmiIngredient>(members.size());
        var changedKeys = new HashSet<Choice>();
        boolean changed = false;
        boolean cacheable = true;
        for (EmiIngredient member : members) {
            EmiIngredient mapped = member instanceof EmiStack stack ? displayStack(stack, mapping) : display(member);
            options.add(mapped);
            if (mapped != member) {
                changed = true;
                Choice key = Choice.of(mapped);
                if (key != null) changedKeys.add(key);
            }
            cacheable &= member instanceof EmiStack stack && plainUnit(stack);
        }
        if (!changed) return original;

        var seen = new HashSet<Choice>();
        for (EmiIngredient option : options) {
            if (!(option instanceof EmiStack)) {
                for (EmiStack nested : option.getEmiStacks()) {
                    Choice key = Choice.of(nested);
                    if (key != null && changedKeys.contains(key)) seen.add(key);
                }
            }
        }
        options.removeIf(option -> {
            Choice key = Choice.of(option);
            return changedKeys.contains(key) && !seen.add(key);
        });

        EmiIngredient result;
        if (options.size() == 1 && options.getFirst() instanceof EmiStack single
                && (single.getAmount() == 1 || single.getAmount() == original.getAmount())
                && (single.getChance() == 1 || single.getChance() == original.getChance())) {
            result = single.copy().setAmount(original.getAmount()).setChance(original.getChance());
        } else if (original instanceof TagEmiIngredient tag && tag.key != null) {
            result = new TagEmiIngredient(tag.key, options.stream().map(EmiStack.class::cast).toList(), original.getAmount())
                .setChance(original.getChance());
        } else {
            result = new ListEmiIngredient(options, original.getAmount()).setChance(original.getChance());
        }
        if (cacheable) {
            GROUPS.put(original, new CachedGroup(members.toArray(EmiStack[]::new),
                original.getAmount(), original.getChance(), mapping, result));
        }
        return result;
    }
}
