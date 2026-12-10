package dev.latrox.resourceunified.mixin;

import dev.emi.emi.api.stack.Comparison;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

@Pseudo
@Mixin(targets = "dev.emi.emi.api.stack.EmiStack", remap = false)
public interface EmiStackComparisonAccess {
    @Accessor("comparison")
    Comparison resourceunified$comparison();
}
