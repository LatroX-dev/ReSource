package dev.latrox.resourceunified.mixin;

import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Rebuild the creative tabs when a server sends a new material selection. */
@Mixin(CreativeModeTabs.class)
public interface CreativeTabCacheAccess {
    @Accessor("CACHED_PARAMETERS")
    static void resourceunified$invalidate(CreativeModeTab.@Nullable ItemDisplayParameters parameters) {
        throw new AssertionError();
    }
}
