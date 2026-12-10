package dev.latrox.resourceunified.mixin;

import dev.latrox.resourceunified.migration.WorldMigration;
import java.io.IOException;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelStorageSource.class)
abstract class WorldMigrationOpenMixin {
    @Inject(method = {"createAccess", "validateAndCreateAccess"}, at = @At("RETURN"))
    private void resourceunified$checkJournalBeforeDecoding(String levelId,
            CallbackInfoReturnable<LevelStorageSource.LevelStorageAccess> ci) throws IOException {
        var access = ci.getReturnValue();
        try {
            WorldMigration.recoverBeforeOpening(access.getLevelDirectory().path());
        } catch (Throwable failure) {
            try { access.close(); }
            catch (IOException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }
}
