package dev.latrox.resourceunified.mixin;

import dev.latrox.resourceunified.migration.WorldMigration;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
abstract class WorldMigrationShutdownMixin {
    @Inject(method = "stopServer", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;close()V"))
    private void resourceunified$finishRequestedMigration(CallbackInfo ci) {
        WorldMigration.onWorldClosed((MinecraftServer)(Object)this);
    }
}
