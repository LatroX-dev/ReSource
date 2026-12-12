package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.latrox.resourceunified.DeferredOreWrites;
import dev.latrox.resourceunified.NativeOrePlacements;
import dev.latrox.resourceunified.pack.WorldgenConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ConfiguredFeature.class)
abstract class NaturalOreGenerationMixin {
    @WrapOperation(method = "place", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/feature/Feature;place(Lnet/minecraft/world/level/levelgen/feature/configurations/FeatureConfiguration;Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean resourceunified$placeNativeOre(Feature<?> feature, FeatureConfiguration config,
            WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin, Operation<Boolean> place) {
        if (!(level instanceof WorldGenRegion)) return place.call(feature, config, level, generator, random, origin);
        var self = (ConfiguredFeature<?, ?>) (Object) this;
        var nativePlacement = NativeOrePlacements.naturalPlacement(self);
        var source = nativePlacement == null ? config : nativePlacement.source().config();
        var rules = WorldgenConfig.active();
        if (rules.isEmpty()) {
            var outputs = nativePlacement == null ? NativeOrePlacements.genericOutputs() : nativePlacement.outputs();
            return DeferredOreWrites.placeWith(outputs, () -> place.call(feature, source, level, generator, random, origin));
        }
        boolean placed = false;
        for (var pass : NativeOrePlacements.passes(self, rules, level.getLevel().dimension().identifier())) {
            placed |= DeferredOreWrites.placeWith(pass.outputs(), () -> {
                var setting = pass.setting();
                if (!setting.modified()) return place.call(feature, source, level, generator, random, origin);
                boolean resample = setting.minY() != null && setting.maxY() != null;
                int min = setting.minY() == null ? level.getMinY() : Math.max(level.getMinY(), setting.minY());
                int max = setting.maxY() == null ? level.getMaxY() : Math.min(level.getMaxY(), setting.maxY());
                if (min > max || (!resample && (origin.getY() < min || origin.getY() > max))) return false;
                int runs = (int) Math.floor(setting.countMultiplier());
                double fraction = setting.countMultiplier() - runs;
                if (fraction > 0 && random.nextDouble() < fraction) runs++;
                boolean any = false;
                for (int i = 0; i < runs; i++) {
                    int y = resample ? min + random.nextInt(max - min + 1) : origin.getY();
                    BlockPos pos = i == 0 ? origin.atY(y)
                        : new BlockPos((origin.getX() & ~15) + random.nextInt(16), y,
                            (origin.getZ() & ~15) + random.nextInt(16));
                    any |= place.call(feature, source, level, generator, random, pos);
                }
                return any;
            });
        }
        return placed;
    }
}
