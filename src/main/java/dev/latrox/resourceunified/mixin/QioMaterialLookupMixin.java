package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.serialization.Codec;
import dev.latrox.resourceunified.migration.SavedQioMaterials;
import net.neoforged.neoforge.transfer.item.ItemResource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "mekanism.common.content.qio.QIOGlobalItemLookup", remap = false)
abstract class QioMaterialLookupMixin {
    @ModifyExpressionValue(method = "lambda$static$0", at = @At(value = "FIELD",
        target = "Lnet/neoforged/neoforge/transfer/item/ItemResource;CODEC:Lcom/mojang/serialization/Codec;"),
        require = 0)
    private static Codec<ItemResource> resourceunified$lookupItems(Codec<ItemResource> codec) {
        return SavedQioMaterials.lookupCodec(codec);
    }
}
