package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.latrox.resourceunified.migration.PortableMaterialStacks;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.PlayerDataStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(PlayerDataStorage.class)
abstract class PlayerMaterialStorageMixin {
    // Both the dedicated server and the singleplayer host obtain their .dat or .dat_old
    // here, after the data fixer and before ServerPlayer decodes the inventory codecs.
    @ModifyReturnValue(method = "load(Lnet/minecraft/server/players/NameAndId;)Ljava/util/Optional;", at = @At("RETURN"))
    private Optional<CompoundTag> resourceunified$readPlayerMaterials(Optional<CompoundTag> loaded) {
        loaded.ifPresent(PortableMaterialStacks::readPlayer);
        return loaded;
    }

    @ModifyArg(method = "save", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/nbt/NbtIo;writeCompressed(Lnet/minecraft/nbt/CompoundTag;Ljava/nio/file/Path;)V"), index = 0)
    private CompoundTag resourceunified$writePlayerMaterials(CompoundTag player) {
        // A mod's ValueOutput can share sub-tags with live state. Encode only on the disk copy.
        var stored = player.copy();
        PortableMaterialStacks.writePlayer(stored);
        return stored;
    }
}
