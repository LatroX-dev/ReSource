package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.latrox.resourceunified.pack.PackGameplayHooks;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Intercepts actual inventory insertion inside {@link ItemEntity#playerTouch} using a
 * chainable MixinExtras {@link WrapOperation}. This runs strictly after pickup-delay,
 * owner-target, and {@code ItemEntityPickupEvent.Pre} cancellation checks, mirrors only
 * the real transferred count back onto the ground stack, and preserves remainders and
 * protected components without item duplication.
 */
@Mixin(ItemEntity.class)
public abstract class ItemEntityPickupMixin {
    @Shadow
    @Final
    private static EntityDataAccessor<ItemStack> DATA_ITEM;

    @WrapOperation(
        method = "playerTouch",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Inventory;add(Lnet/minecraft/world/item/ItemStack;)Z"
        )
    )
    private boolean resourceunified$canonicalizePickup(Inventory inventory, ItemStack stack,
                                                       Operation<Boolean> original) {
        ItemStack canonical = PackGameplayHooks.preparePickupStack(stack);
        if (canonical == null) {
            return original.call(inventory, stack);
        }
        int before = canonical.getCount();
        boolean added = original.call(inventory, canonical);
        int taken = before - canonical.getCount();
        if (taken > 0) {
            int shrinkBy = Math.min(taken, stack.getCount());
            stack.shrink(shrinkBy);
            if (!stack.isEmpty()) {
                ((ItemEntity) (Object) this).getEntityData().set(DATA_ITEM, stack, true);
            }
            PackGameplayHooks.recordPickupConverted();
        }
        return added;
    }
}
