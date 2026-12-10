package dev.latrox.resourceunified.pack;

import dev.latrox.resourceunified.mixin.MerchantOfferAccess;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/**
 * Normalizes plain replaced material items in Villager and Wandering Trader offers
 * ({@code baseCostA}, {@code costB}, and {@code result}) so modded villager professions work
 * seamlessly with unified ingots, gems, and dusts while strictly preserving custom components,
 * prices, uses, demand, and XP flags.
 */
public final class VillagerMaterialTrades {
    private VillagerMaterialTrades() {}

    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        if (!(event.getTarget() instanceof AbstractVillager trader)) {
            return;
        }
        if (PackGameplayHooks.currentResolution().recipeReplacements().isEmpty()) {
            return;
        }
        normalizeOffers(trader.getOffers());
    }

    /**
     * Normalizes all eligible offers in {@code offers} in place.
     * Returns {@code true} if at least one offer was updated.
     */
    public static boolean normalizeOffers(MerchantOffers offers) {
        if (offers == null || offers.isEmpty()) {
            return false;
        }
        Map<Identifier, SelectionResolver.ReplacementTarget> replacements =
            PackGameplayHooks.currentResolution().recipeReplacements();
        if (replacements.isEmpty()) {
            return false;
        }
        boolean changed = false;
        for (int i = 0; i < offers.size(); i++) {
            MerchantOffer oldOffer = offers.get(i);
            MerchantOffer updated = normalizeOffer(oldOffer, replacements);
            if (updated != oldOffer) {
                offers.set(i, updated);
                changed = true;
            }
        }
        return changed;
    }

    static MerchantOffer normalizeOffer(MerchantOffer offer,
                                        Map<Identifier, SelectionResolver.ReplacementTarget> replacements) {
        ItemCost oldCostA = offer.getItemCostA();
        ItemCost newCostA = normalizeCost(oldCostA, replacements);

        Optional<ItemCost> oldCostB = offer.getItemCostB();
        Optional<ItemCost> newCostB = oldCostB;
        boolean costBChanged = false;
        if (oldCostB.isPresent()) {
            ItemCost mappedB = normalizeCost(oldCostB.get(), replacements);
            if (mappedB != oldCostB.get()) {
                newCostB = Optional.of(mappedB);
                costBChanged = true;
            }
        }

        ItemStack oldResult = offer.getResult();
        ItemStack newResult = normalizeResult(oldResult, replacements);

        if (newCostA == oldCostA && !costBChanged && newResult == oldResult) {
            return offer;
        }
        return MerchantOfferAccess.resourceunified$create(
            newCostA,
            newCostB,
            newResult,
            offer.getUses(),
            offer.getMaxUses(),
            offer.shouldRewardExp(),
            offer.getSpecialPriceDiff(),
            offer.getDemand(),
            offer.getPriceMultiplier(),
            offer.getXp());
    }

    private static ItemCost normalizeCost(ItemCost cost,
                                          Map<Identifier, SelectionResolver.ReplacementTarget> replacements) {
        if (!cost.components().isEmpty()) {
            return cost;
        }
        Item srcItem = cost.item().value();
        Identifier srcId = BuiltInRegistries.ITEM.getKey(srcItem);
        SelectionResolver.ReplacementTarget target = replacements.get(srcId);
        if (target == null || target.targetId().equals(srcId)) {
            return cost;
        }
        Holder.Reference<Item> dstHolder = BuiltInRegistries.ITEM.get(target.targetId()).orElse(null);
        if (dstHolder == null) {
            return cost;
        }
        Item dstItem = dstHolder.value();
        if (dstItem == srcItem || cost.count() < 1 || cost.count() > dstItem.getDefaultMaxStackSize()) {
            return cost;
        }
        if (!ComponentGuard.checkPrototypeCompatibility(srcItem, dstItem, target.ignoredPrototypeComponents()).allowed()) {
            return cost;
        }
        return new ItemCost(dstHolder, cost.count(), cost.components());
    }

    private static ItemStack normalizeResult(ItemStack result,
                                             Map<Identifier, SelectionResolver.ReplacementTarget> replacements) {
        if (result.isEmpty()) {
            return result;
        }
        Identifier srcId = BuiltInRegistries.ITEM.getKey(result.getItem());
        SelectionResolver.ReplacementTarget target = replacements.get(srcId);
        if (target == null || target.targetId().equals(srcId)) {
            return result;
        }
        Item dstItem = BuiltInRegistries.ITEM.get(target.targetId()).map(Holder.Reference::value).orElse(null);
        if (dstItem == null || dstItem == result.getItem()) {
            return result;
        }
        if (!ComponentGuard.checkStackCompatibility(
                result, dstItem, target.allowedStackComponents(), target.ignoredPrototypeComponents()).allowed()) {
            return result;
        }
        return ComponentGuard.convertStack(result, dstItem);
    }
}
