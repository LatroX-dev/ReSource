package dev.latrox.resourceunified.mixin;

import dev.emi.emi.api.stack.EmiStack;
import dev.latrox.resourceunified.compat.emi.MaterialSlotProjection;
import java.util.regex.Pattern;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Allows EMI regex item-name searches to match canonical materials by replaced supplier item names. */
@Pseudo
@Mixin(targets = "dev.emi.emi.search.RegexNameQuery", remap = false)
abstract class EmiRegexNameQueryMixin {
    @Shadow @Final private Pattern pattern;

    @Inject(method = "matches", at = @At("RETURN"), cancellable = true, require = 0)
    private void resourceunified$includeReplacedNameRegex(EmiStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && MaterialSlotProjection.matchesNameRegex(stack, this.pattern)) {
            cir.setReturnValue(true);
        }
    }
}
