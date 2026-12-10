package dev.latrox.resourceunified.mixin;

import dev.latrox.resourceunified.pack.PackGameplayHooks;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.crafting.RecipeManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Loads datapack recipe_adapter JSON files before recipes are scanned and rewritten. */
@Mixin(RecipeManager.class)
abstract class RecipeAdaptersReloadMixin {
    @Inject(
        method = "prepare(Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)Lnet/minecraft/world/item/crafting/RecipeMap;",
        at = @At("HEAD"))
    private void resourceunified$loadDatapackAdapters(ResourceManager resourceManager, ProfilerFiller profiler,
                                                      CallbackInfoReturnable<?> cir) {
        PackGameplayHooks.loadDatapackRecipeAdapters(resourceManager);
    }
}
