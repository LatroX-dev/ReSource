package dev.latrox.resourceunified.mixin;

import dev.emi.emi.api.stack.EmiStack;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

@Pseudo
@Mixin(targets = "dev.emi.emi.registry.EmiStackList", remap = false)
public interface EmiStackIndexAccess {
    @Accessor("strictIndices")
    static Object2IntMap<EmiStack> resourceunified$stackIndices() { throw new AssertionError(); }

    @Accessor("keyIndices")
    static Object2IntMap<Object> resourceunified$keyIndices() { throw new AssertionError(); }
}
