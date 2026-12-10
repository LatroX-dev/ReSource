package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.emi.emi.input.EmiBind;
import dev.latrox.resourceunified.compat.emi.MaterialSlotProjection;
import java.util.function.Function;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "dev.emi.emi.api.widget.SlotWidget", remap = false)
abstract class EmiResolutionSourceMixin {
    @WrapMethod(method = "slotInteraction", require = 0)
    private boolean resourceunified$wrapInteraction(Function<EmiBind, Boolean> function, Operation<Boolean> original) {
        MaterialSlotProjection.enterOriginal();
        try {
            return original.call(function);
        } finally {
            MaterialSlotProjection.exitOriginal();
        }
    }
}
