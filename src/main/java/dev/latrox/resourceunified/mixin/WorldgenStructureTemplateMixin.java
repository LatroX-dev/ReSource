package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.latrox.resourceunified.DeferredOreWrites;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(StructureTemplate.class)
abstract class WorldgenStructureTemplateMixin {
    /** Structure palettes remain authored decoration when a custom feature calls a template. */
    @WrapMethod(method = "placeInWorld")
    private boolean resourceunified$keepTemplate(ServerLevelAccessor level, BlockPos pos, BlockPos pivot,
            StructurePlaceSettings settings, RandomSource random, int flags, Operation<Boolean> place) {
        return DeferredOreWrites.placeWith(null, () -> place.call(level, pos, pivot, settings, random, flags));
    }
}
