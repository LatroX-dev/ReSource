package dev.latrox.resourceunified.mixin;

import java.util.Optional;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(MerchantOffer.class)
public interface MerchantOfferAccess {
    @Invoker("<init>")
    static MerchantOffer resourceunified$create(ItemCost baseCostA, Optional<ItemCost> costB, ItemStack result,
                                                int uses, int maxUses, boolean rewardExp, int specialPriceDiff,
                                                int demand, float priceMultiplier, int xp) {
        throw new AssertionError();
    }
}
