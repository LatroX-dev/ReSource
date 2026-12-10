package dev.latrox.resourceunified.mixin;

import dev.latrox.resourceunified.migration.SavedOreStates;
import dev.latrox.resourceunified.migration.PortableMaterialStacks;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SerializableChunkData.class)
abstract class SavedOreStatesMixin {
    @Unique private boolean resourceunified$chestNeedsSave;

    @Inject(method = "parse", at = @At("HEAD"))
    private static void resourceunified$resolveSavedOreStates(LevelHeightAccessor height,
            PalettedContainerFactory containers, CompoundTag chunk, CallbackInfoReturnable<SerializableChunkData> ci) {
        SavedOreStates.restore(chunk);
    }

    @Inject(method = "parse", at = @At("RETURN"))
    private static void resourceunified$prepareStoredItems(LevelHeightAccessor height,
            PalettedContainerFactory containers, CompoundTag chunk, CallbackInfoReturnable<SerializableChunkData> ci) {
        // parse retains the raw block entity tags. The first ItemStack decoder runs in the
        // later post-load callback. Record the need to rewrite an old, otherwise clean chest.
        if (ci.getReturnValue() != null && PortableMaterialStacks.prepareForPlay(chunk)) {
            ((SavedOreStatesMixin)(Object)ci.getReturnValue()).resourceunified$chestNeedsSave = true;
        }
    }

    @Inject(method = "read", at = @At("RETURN"))
    private void resourceunified$markOldChestForSave(CallbackInfoReturnable<ProtoChunk> ci) {
        if (resourceunified$chestNeedsSave) ci.getReturnValue().markUnsaved();
    }

    @Inject(method = "write", at = @At("RETURN"))
    private void resourceunified$writePortableChestItems(CallbackInfoReturnable<CompoundTag> ci) {
        PortableMaterialStacks.write(ci.getReturnValue());
    }
}
