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
        if (level instanceof WorldGenRegion) {
            var self = (ConfiguredFeature<?, ?>) (Object) this;
            WorldgenConfig wgConfig = WorldgenConfig.active();
            if (!wgConfig.isEmpty()) {
                var declared = NativeOrePlacements.declaredOres(self);
                if (!declared.isEmpty()) {
                    var setting = wgConfig.resolveLive(declared, level.getLevel().dimension().identifier());
                    if (setting.modified()) {
                        if (!setting.enabled() || setting.countMultiplier() <= 0.0) {
                            return false;
                        }
                        int runs = (int) Math.floor(setting.countMultiplier());
                        if (random.nextDouble() < setting.countMultiplier() - runs) {
                            runs++;
                        }
                        if (runs <= 0) {
                            return false;
                        }
                        int worldMin = level.getMinY();
                        int worldMax = level.getMaxY();
                        boolean resampleBand = setting.minY() != null && setting.maxY() != null;
                        int bandMin = resampleBand ? Math.max(worldMin, setting.minY()) : worldMin;
                        int bandMax = resampleBand ? Math.min(worldMax, setting.maxY()) : worldMax;
                        if (resampleBand && bandMin > bandMax) {
                            return false;
                        }
                        if (!resampleBand) {
                            if (setting.minY() != null && origin.getY() < setting.minY()) {
                                return false;
                            }
                            if (setting.maxY() != null && origin.getY() > setting.maxY()) {
                                return false;
                            }
                        }
                        int chunkMinX = (origin.getX() >> 4) << 4;
                        int chunkMinZ = (origin.getZ() >> 4) << 4;
                        boolean anyPlaced = false;
                        for (int i = 0; i < runs; i++) {
                            int targetY = resampleBand
                                ? bandMin + random.nextInt(bandMax - bandMin + 1)
                                : origin.getY();
                            BlockPos pos = i == 0
                                ? (targetY == origin.getY() ? origin : new BlockPos(origin.getX(), targetY, origin.getZ()))
                                : new BlockPos(chunkMinX + random.nextInt(16), targetY, chunkMinZ + random.nextInt(16));
                            anyPlaced |= resourceunified$placeOnce(self, feature, config, level, generator, random, pos, place);
                        }
                        return anyPlaced;
                    }
                }
            }
            return resourceunified$placeOnce(self, feature, config, level, generator, random, origin, place);
        }
        return place.call(feature, config, level, generator, random, origin);
    }

    private static boolean resourceunified$placeOnce(ConfiguredFeature<?, ?> self, Feature<?> feature,
            FeatureConfiguration config, WorldGenLevel level, ChunkGenerator generator,
            RandomSource random, BlockPos origin, Operation<Boolean> place) {
        var nativePlacement = NativeOrePlacements.naturalPlacement(self);
        if (nativePlacement != null) {
            return DeferredOreWrites.placeWith(nativePlacement.outputs(),
                () -> place.call(feature, nativePlacement.source().config(), level, generator, random, origin));
        }
        return DeferredOreWrites.placeWith(NativeOrePlacements.genericOutputs(),
            () -> place.call(feature, config, level, generator, random, origin));
    }
}
