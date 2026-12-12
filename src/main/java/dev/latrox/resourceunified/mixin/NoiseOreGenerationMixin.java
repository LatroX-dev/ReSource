package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.latrox.resourceunified.pack.WorldgenConfig;
import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Vanilla's giant veins come from OreVeinifier during terrain fill, before any features run. */
@Mixin(NoiseBasedChunkGenerator.class)
abstract class NoiseOreGenerationMixin {
    @ModifyExpressionValue(method = "doFill", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/NoiseChunk;getInterpolatedState()Lnet/minecraft/world/level/block/state/BlockState;"))
    private @Nullable BlockState resourceunified$filterVeins(@Nullable BlockState state,
            @Local(argsOnly = true) StructureManager structures, @Local NoiseChunk noise) {
        if (state == null) return null;
        var rules = WorldgenConfig.active();
        if (rules.isEmpty()) return state;
        boolean copper = state.is(Blocks.COPPER_ORE) || state.is(Blocks.RAW_COPPER_BLOCK);
        if (!copper && !state.is(Blocks.DEEPSLATE_IRON_ORE) && !state.is(Blocks.RAW_IRON_BLOCK)) return state;
        var level = ((StructureManagerAccess) structures).resourceunified$level();
        if (!(level instanceof WorldGenLevel region)) return state;
        ServerLevel server = region.getLevel();
        var setting = rules.noiseSetting(server.dimension().identifier(), copper);
        if (!setting.modified()) return state;
        // A noise field has no repeatable feature attempts. Thin existing ore deterministically,
        // keeping the source's native filler rather than replacing an entire granite/tuff body.
        int y = noise.blockY();
        if (!setting.enabled() || (setting.minY() != null && y < setting.minY())
                || (setting.maxY() != null && y > setting.maxY())
                || (setting.countMultiplier() < 1.0 && (HashCommon.mix(server.getSeed() ^ BlockPos.asLong(noise.blockX(), y, noise.blockZ())) & 0xFFFFFFL)
                    >= setting.countMultiplier() * 0x1000000L)) {
            return (copper ? Blocks.GRANITE : Blocks.TUFF).defaultBlockState();
        }
        return state;
    }
}
