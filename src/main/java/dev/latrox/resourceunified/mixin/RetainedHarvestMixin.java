package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.latrox.resourceunified.migration.retire.RetiredMining;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(BlockBehaviour.BlockStateBase.class)
abstract class RetainedHarvestMixin {
    @Shadow protected abstract BlockState asState();

    @ModifyReturnValue(method = "requiresCorrectToolForDrops", at = @At("RETURN"))
    private boolean resourceunified$useRetainedHarvestRule(boolean original) {
        var properties = RetiredMining.properties(asState().typeHolder());
        return properties == null ? original : properties.requiresTool();
    }
    @ModifyReturnValue(method = "getDestroySpeed", at = @At("RETURN"))
    private float resourceunified$useRetainedHardness(float original) {
        var properties = RetiredMining.properties(asState().typeHolder());
        return properties == null ? original : properties.hardness();
    }
}

