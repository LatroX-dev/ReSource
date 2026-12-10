package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.latrox.resourceunified.migration.retire.RetiredMining;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Block.class)
abstract class RetainedResistanceMixin {
    @ModifyReturnValue(method = "getExplosionResistance()F", at = @At("RETURN"))
    private float resourceunified$useRetainedBlastResistance(float original) {
        var properties = RetiredMining.properties(((Block)(Object)this).builtInRegistryHolder());
        return properties == null ? original : properties.explosionResistance();
    }
}
