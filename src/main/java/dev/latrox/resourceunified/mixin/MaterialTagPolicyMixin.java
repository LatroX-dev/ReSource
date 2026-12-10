package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.latrox.resourceunified.pack.MaterialTagPolicy;
import java.util.List;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(TagLoader.class)
abstract class MaterialTagPolicyMixin {
    @ModifyReturnValue(method = "loadTagsForExistingRegistries", at = @At("RETURN"))
    private static List<Registry.PendingTags<?>> resourceunified$publishActiveMaterialTags(
            List<Registry.PendingTags<?>> pending, ResourceManager resources, RegistryAccess layer) {
        return MaterialTagPolicy.project(pending, layer);
    }
}
