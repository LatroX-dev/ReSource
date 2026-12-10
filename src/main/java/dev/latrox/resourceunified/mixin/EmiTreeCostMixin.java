package dev.latrox.resourceunified.mixin;

import dev.emi.emi.api.stack.EmiIngredient;
import dev.latrox.resourceunified.compat.emi.MaterialSlotProjection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Projects replaced items to their canonical material inside EMI BoM tree total-cost rows. */
@Pseudo
@Mixin(targets = "dev.emi.emi.screen.BoMScreen$Cost", remap = false)
abstract class EmiTreeCostMixin {
    @ModifyArg(
        method = "render",
        at = @At(value = "INVOKE",
            target = "Ldev/emi/emi/screen/StackBatcher;render(Ldev/emi/emi/api/stack/EmiIngredient;Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIFI)V"),
        index = 0,
        require = 0)
    private EmiIngredient resourceunified$projectTreeCost(EmiIngredient ingredient) {
        return MaterialSlotProjection.display(ingredient);
    }
}
