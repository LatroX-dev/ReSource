package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.latrox.resourceunified.migration.ui.MigrationUi;
import java.util.UUID;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.WorldData;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(LevelStorageSource.LevelStorageAccess.class)
abstract class NewWorldMigrationStateMixin {
    // Both the dedicated and integrated server first save their new world here, before spawning.
    @WrapMethod(method = "saveDataTag(Lnet/minecraft/world/level/storage/WorldData;Ljava/util/UUID;)V")
    private void resourceunified$firstWorldSave(WorldData data, @Nullable UUID player, Operation<Void> original) {
        var access = (LevelStorageSource.LevelStorageAccess) (Object) this;
        var worldRoot = access.getLevelDirectory().path();
        boolean firstSave = !data.overworldData().isInitialized() && !access.hasWorldData()
            && MigrationUi.isFreshSaveDirectory(worldRoot);
        original.call(data, player);
        if (firstSave && access.hasWorldData()) {
            MigrationUi.markNewWorld(worldRoot);
        }
    }
}
