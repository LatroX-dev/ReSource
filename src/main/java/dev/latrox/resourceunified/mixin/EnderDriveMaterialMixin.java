package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.latrox.resourceunified.migration.PortableMaterialStacks;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** EnderDrives keeps item identities as NBT bytes and quantities in its own snapshot and journal. */
@Pseudo
@Mixin(targets = "com.sts15.enderdrives.inventory.EnderDiskInventory", remap = false)
abstract class EnderDriveMaterialMixin {
    @ModifyExpressionValue(method = "serializeItemStackToBytes", at = @At(value = "INVOKE",
        target = "Lcom/sts15/enderdrives/util/StackCodecHelper;encodeItemStack(Lnet/minecraft/core/HolderLookup$Provider;Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/nbt/CompoundTag;"),
        require = 0)
    private static CompoundTag resourceunified$writeKey(CompoundTag key) {
        if (key != null) {
            PortableMaterialStacks.writeUnit(key);
        }
        return key;
    }

    @ModifyExpressionValue(method = "deserializeItemStackFromBytes", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/nbt/NbtIo;read(Ljava/io/DataInput;)Lnet/minecraft/nbt/CompoundTag;"),
        require = 0)
    private static CompoundTag resourceunified$readKey(CompoundTag key) {
        if (key != null) {
            PortableMaterialStacks.readUnitPreservingSealed(key);
        }
        return key;
    }
}
