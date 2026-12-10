package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.serialization.Decoder;
import dev.latrox.resourceunified.NativeOrePlacements;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(targets = "net.minecraft.resources.RegistryLoadTask$PendingRegistration")
abstract class ConfiguredOreOutputMixin {
    @ModifyArg(method = "loadFromResource", at = @At(value = "INVOKE",
        target = "Lnet/neoforged/neoforge/common/util/NeoForgeExtraCodecs;decodeOnly(Lcom/mojang/serialization/Decoder;)Lcom/mojang/serialization/Codec;"), index = 0)
    private static <T> Decoder<T> resourceunified$resolveOreOutputs(Decoder<T> decoder,
            @Local(argsOnly = true) ResourceKey<?> key) {
        return key.isFor(Registries.CONFIGURED_FEATURE) ? NativeOrePlacements.withNativePlacement(decoder) : decoder;
    }
}
