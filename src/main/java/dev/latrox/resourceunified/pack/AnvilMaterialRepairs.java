package dev.latrox.resourceunified.pack;

import dev.latrox.resourceunified.OreAvailability;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.StringUtil;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.event.AnvilUpdateEvent;

/**
 * Allows canonical replacement materials to repair damaged tools and armor in an anvil when
 * the item's native repair ingredient only lists a replaced supplier item instead of a tag.
 */
public final class AnvilMaterialRepairs {
    private AnvilMaterialRepairs() {}

    public static void onAnvilUpdate(AnvilUpdateEvent event) {
        if (!event.getOutput().isEmpty()) {
            return;
        }
        ItemStack left = event.getLeft();
        ItemStack right = event.getRight();
        if (left.isEmpty() || right.isEmpty() || left.getCount() != 1
                || !left.isDamageableItem() || !left.isDamaged()
                || left.isValidRepairItem(right)) {
            return;
        }
        List<Item> replacedSources = event.getPlayer().level().isClientSide()
            ? clientReplacedSourcesFor(right.getItem())
            : PackGameplayHooks.replacedSourcesForCanonical(right.getItem());
        if (replacedSources.isEmpty()) {
            return;
        }
        boolean matchesReplaced = false;
        for (Item original : replacedSources) {
            if (left.isValidRepairItem(new ItemStack(original))) {
                matchesReplaced = true;
                break;
            }
        }
        if (!matchesReplaced) {
            return;
        }

        int maxDamage = left.getMaxDamage();
        int damage = left.getDamageValue();
        int perUnit = Math.max(1, maxDamage / 4);
        int units = 0;
        while (damage > 0 && units < right.getCount()) {
            damage = Math.max(0, damage - perUnit);
            units++;
        }
        if (units <= 0) {
            return;
        }

        ItemStack repaired = left.copy();
        repaired.setDamageValue(damage);

        int renameCost = 0;
        String name = event.getName();
        if (name != null && !StringUtil.isBlank(name)) {
            if (!name.equals(left.getHoverName().getString())) {
                repaired.set(DataComponents.CUSTOM_NAME, Component.literal(name));
                renameCost = 1;
            }
        } else if (left.has(DataComponents.CUSTOM_NAME)) {
            repaired.remove(DataComponents.CUSTOM_NAME);
            renameCost = 1;
        }

        int priorLeft = Math.max(0, left.getOrDefault(DataComponents.REPAIR_COST, 0));
        int priorRight = Math.max(0, right.getOrDefault(DataComponents.REPAIR_COST, 0));
        long totalCost = (long) priorLeft + priorRight + units + renameCost;
        if (totalCost >= 40L && !event.getPlayer().hasInfiniteMaterials()) {
            return;
        }
        int xpCost = (int) Math.max(1L, Math.min(totalCost, Integer.MAX_VALUE));
        long nextPrior = Math.max(priorLeft, priorRight) * 2L + 1L;
        repaired.set(DataComponents.REPAIR_COST, (int) Math.min(nextPrior, Integer.MAX_VALUE));

        event.setOutput(repaired);
        event.setXpCost(xpCost);
        event.setMaterialCost(units);
    }

    private static List<Item> clientReplacedSourcesFor(Item canonical) {
        var replacements = OreAvailability.clientReplacements();
        if (replacements.isEmpty()) {
            return List.of();
        }
        Identifier canonicalId = BuiltInRegistries.ITEM.getKey(canonical);
        List<Item> out = new ArrayList<>();
        replacements.forEach((srcId, dstId) -> {
            if (dstId.equals(canonicalId) && !srcId.equals(canonicalId)) {
                BuiltInRegistries.ITEM.get(srcId).map(Holder.Reference::value).ifPresent(out::add);
            }
        });
        return out;
    }
}
