package dev.latrox.resourceunified.mixin;

import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.recipe.EmiTagRecipe;
import dev.latrox.resourceunified.compat.emi.MaterialSlotProjection;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Deduplicates unified equivalents on EMI tag viewer pages while preserving real tag members for resolution. */
@Pseudo
@Mixin(targets = "dev.emi.emi.api.recipe.EmiIngredientRecipe", remap = false)
abstract class EmiTagPagesMixin {
    @ModifyVariable(method = "addWidgets", at = @At("STORE"), ordinal = 0, require = 0)
    private List<EmiStack> resourceunified$deduplicateTagMembers(List<EmiStack> members) {
        return ((Object) this).getClass() == EmiTagRecipe.class ? MaterialSlotProjection.tagPageMembers(members) : members;
    }
}
