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

/** Allows EMI {@code @/regex/} searches to find canonical materials under their replaced provider mods. */
@Pseudo
@Mixin(targets = "dev.emi.emi.search.RegexModQuery", remap = false)
abstract class EmiRegexModQueryMixin {
    @Shadow @Final private Pattern pattern;

    @Inject(method = "matches", at = @At("RETURN"), cancellable = true, require = 0)
    private void resourceunified$includeReplacedModRegex(EmiStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && MaterialSlotProjection.matchesModRegex(stack, this.pattern)) {
            cir.setReturnValue(true);
        }
    }
}
