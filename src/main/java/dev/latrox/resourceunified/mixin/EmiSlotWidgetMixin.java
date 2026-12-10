package dev.latrox.resourceunified.mixin;

import dev.emi.emi.api.stack.EmiIngredient;
import dev.latrox.resourceunified.compat.emi.MaterialSlotProjection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = {
    "dev.emi.emi.api.widget.SlotWidget",
    "dev.emi.emi.api.widget.GeneratedSlotWidget",
    "dev.emi.emi.api.recipe.EmiIngredientRecipe$PageSlotWidget"
}, remap = false)
abstract class EmiSlotWidgetMixin {
    @Inject(method = "getStack", at = @At("RETURN"), cancellable = true, require = 0)
    private void resourceunified$projectSlot(CallbackInfoReturnable<EmiIngredient> result) {
        EmiIngredient current = result.getReturnValue();
        EmiIngredient shown = MaterialSlotProjection.display(current);
        if (shown != current) result.setReturnValue(shown);
    }
}
