package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.emi.emi.api.recipe.EmiPlayerInventory;
import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.widget.Widget;
import dev.latrox.resourceunified.compat.emi.MaterialSlotProjection;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "dev.emi.emi.api.recipe.handler.StandardRecipeHandler", remap = false)
public interface EmiRecipeAvailabilityMixin {
    @WrapMethod(method = "renderMissing", require = 0)
    private static void resourceunified$wrapAvailability(EmiRecipe recipe, EmiPlayerInventory inv,
                                                         List<Widget> widgets, GuiGraphicsExtractor draw,
                                                         Operation<Void> original) {
        MaterialSlotProjection.enterOriginal();
        try {
            original.call(recipe, inv, widgets, draw);
        } finally {
            MaterialSlotProjection.exitOriginal();
        }
    }
}
