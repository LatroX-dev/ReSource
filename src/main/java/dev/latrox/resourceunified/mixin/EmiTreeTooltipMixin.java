package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.runtime.EmiDrawContext;
import dev.latrox.resourceunified.compat.emi.MaterialSlotProjection;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Projects hovered BoM tree tooltips to their canonical material without altering shift auto-resolution lookup. */
@Pseudo
@Mixin(targets = "dev.emi.emi.screen.BoMScreen$Hover", remap = false)
abstract class EmiTreeTooltipMixin {
    @Shadow public EmiIngredient stack;
    @Unique private EmiIngredient resourceunified$savedStack;

    @WrapMethod(method = "drawTooltip", require = 0)
    private boolean resourceunified$wrapHoverTooltip(Screen screen, EmiDrawContext context, int mouseX, int mouseY,
                                                     Operation<Boolean> original) {
        EmiIngredient prevSaved = this.resourceunified$savedStack;
        if (this.stack != null && MaterialSlotProjection.isActive()) {
            EmiIngredient shown = MaterialSlotProjection.display(this.stack);
            if (shown != this.stack) {
                this.resourceunified$savedStack = this.stack;
                this.stack = shown;
            }
        }
        try {
            return original.call(screen, context, mouseX, mouseY);
        } finally {
            if (this.resourceunified$savedStack != null) {
                this.stack = this.resourceunified$savedStack;
            }
            this.resourceunified$savedStack = prevSaved;
        }
    }

    @Inject(
        method = "drawTooltip",
        at = @At(value = "INVOKE", target = "Ldev/emi/emi/input/EmiInput;isShiftDown()Z"),
        require = 0)
    private void resourceunified$restoreHoverBeforeShiftLookup(CallbackInfoReturnable<Boolean> cir) {
        if (this.resourceunified$savedStack != null) {
            this.stack = this.resourceunified$savedStack;
            this.resourceunified$savedStack = null;
        }
    }
}
