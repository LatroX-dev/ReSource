package dev.latrox.resourceunified.mixin;

import dev.emi.emi.api.stack.EmiStack;
import dev.latrox.resourceunified.compat.emi.MaterialSlotProjection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Allows EMI {@code @mod} searches to find canonical materials under their replaced provider mods. */
@Pseudo
@Mixin(targets = "dev.emi.emi.search.ModQuery", remap = false)
abstract class EmiModQueryMixin {
    @Shadow @Final private String name;

    @Inject(method = {"matches", "matchesUnbaked"}, at = @At("RETURN"), cancellable = true, require = 0)
    private void resourceunified$includeReplacedModOrigin(EmiStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && MaterialSlotProjection.matchesMod(stack, this.name)) {
            cir.setReturnValue(true);
        }
    }
}
