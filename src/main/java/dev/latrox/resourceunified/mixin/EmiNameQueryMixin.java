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

/** Allows EMI item-name searches to match canonical materials by the localized names of replaced supplier items. */
@Pseudo
@Mixin(targets = "dev.emi.emi.search.NameQuery", remap = false)
abstract class EmiNameQueryMixin {
    @Shadow @Final private String name;

    @Inject(method = {"matches", "matchesUnbaked"}, at = @At("RETURN"), cancellable = true, require = 0)
    private void resourceunified$includeReplacedNameAlias(EmiStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && MaterialSlotProjection.matchesName(stack, this.name)) {
            cir.setReturnValue(true);
        }
    }
}
