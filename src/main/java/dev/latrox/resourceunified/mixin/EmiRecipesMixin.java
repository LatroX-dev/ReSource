package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.latrox.resourceunified.compat.emi.MaterialVisibility;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

@Pseudo
@Mixin(targets = "dev.emi.emi.registry.EmiRecipes", remap = false)
abstract class EmiRecipesMixin {
    // At this point every plugin and deferred recipe has run, and EMI has applied all recipe filters.
    // Both the immediate manager and the background index receive the same filtered list.
    @ModifyExpressionValue(method = "bake", require = 0,
        slice = @Slice(from = @At(value = "FIELD", target = "Ldev/emi/emi/data/EmiData;recipeFilters:Ljava/util/List;")),
        at = @At(value = "INVOKE", target = "Ljava/util/stream/Stream;toList()Ljava/util/List;", ordinal = 0))
    private static List<EmiRecipe> resourceunified$filter(List<EmiRecipe> recipes) {
        return MaterialVisibility.apply(recipes);
    }
}
