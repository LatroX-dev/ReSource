package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.logging.LogUtils;
import dev.latrox.resourceunified.migration.DirectWorldImport;
import dev.latrox.resourceunified.migration.ui.MigrationUiText;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Reached by Play and quick play after locking the selected level, before its first data decode. */
@Mixin(WorldOpenFlows.class)
abstract class SingleplayerWorldOpenMixin {
    @Shadow @Final private Minecraft minecraft;

    @WrapOperation(method = "openWorld", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/client/gui/screens/worldselection/WorldOpenFlows;openWorldLoadLevelData(Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Ljava/lang/Runnable;)V"))
    private void resourceunified$prepareSelectedWorld(WorldOpenFlows flows, LevelStorageAccess access,
            Runnable onCancel, Operation<Void> load) {
        if (!DirectWorldImport.automaticEnabled()) {
            if (resourceunified$prepareWorld(access, onCancel)) load.call(flows, access, onCancel);
            return;
        }
        // Keep the native loading screen responsive while the stopped level is backed up and rewritten.
        Util.backgroundExecutor().execute(() -> {
            if (resourceunified$prepareWorld(access, onCancel)) {
                this.minecraft.execute(() -> load.call(flows, access, onCancel));
            }
        });
    }

    @Unique
    private boolean resourceunified$prepareWorld(LevelStorageAccess access, Runnable onCancel) {
        try {
            DirectWorldImport.onWorldOpen(access.getLevelDirectory().path());
            return true;
        } catch (IOException | RuntimeException failure) {
            access.safeClose();
            LogUtils.getLogger().error("Could not prepare world {}", access.getLevelId(), failure);
            String reason = failure.getMessage() == null ? failure.toString() : failure.getMessage();
            this.minecraft.execute(() -> this.minecraft.setScreen(new AlertScreen(onCancel,
                MigrationUiText.AUTO_UPDATE_FAILED_TITLE.text(), Component.literal(reason))));
            return false;
        } catch (Error failure) {
            access.safeClose();
            throw failure;
        }
    }
}
