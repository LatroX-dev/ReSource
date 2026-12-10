package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.latrox.resourceunified.migration.ui.DirectWorldImportClient;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.world.level.storage.LevelSummary;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Keeps the empty singleplayer {@link SelectWorldScreen} open instead of jumping straight to
 * {@code CreateWorldScreen.openFresh} when the profile offers manual import from another folder.
 */
@Mixin(WorldSelectionList.class)
abstract class EmptyWorldSelectionMixin {
    @Shadow
    @Final
    private Screen screen;

    @Shadow
    @Final
    private WorldSelectionList.EntryType entryType;

    @Shadow
    private @Nullable List<LevelSummary> currentlyDisplayedLevels;

    @Shadow
    private String filter;

    @Shadow
    private void fillLevels(String filter, List<LevelSummary> levels) {
        throw new AssertionError();
    }

    @WrapOperation(
        method = "handleNewLevels",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;openFresh(Lnet/minecraft/client/Minecraft;Ljava/lang/Runnable;)V"
        )
    )
    private void resourceunified$keepEmptySingleplayerScreen(
        Minecraft minecraft,
        Runnable onCancel,
        Operation<Void> openFresh,
        @Local(argsOnly = true) List<LevelSummary> levels
    ) {
        if (this.entryType == WorldSelectionList.EntryType.SINGLEPLAYER
                && this.screen instanceof SelectWorldScreen
                && DirectWorldImportClient.manualImportEnabled()) {
            this.fillLevels(this.filter, levels);
            this.currentlyDisplayedLevels = levels;
            return;
        }
        openFresh.call(minecraft, onCancel);
    }
}
