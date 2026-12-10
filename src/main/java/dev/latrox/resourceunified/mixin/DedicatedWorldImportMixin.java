package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.latrox.resourceunified.migration.DirectWorldImport;
import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.server.Main;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The server has selected its level here, before reading level.dat or constructing a pack repository. */
@Mixin(Main.class)
abstract class DedicatedWorldImportMixin {
    @WrapOperation(method = "main", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/world/level/storage/LevelStorageSource;validateAndCreateAccess(Ljava/lang/String;)Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;"))
    private static LevelStorageSource.LevelStorageAccess resourceunified$importSelectedWorld(
            LevelStorageSource storage, String name, Operation<LevelStorageSource.LevelStorageAccess> open) throws IOException {
        String selection = System.getProperty("resourceunified.importWorld");
        if (selection != null) {
            if (selection.isBlank() || !DirectWorldImport.enabled()) {
                throw new IOException("Set resourceunified.importWorld to a source world and install the pack's direct import profile.");
            }
            Path root = storage.getBaseDir().toAbsolutePath().normalize();
            Path target = storage.getLevelPath(name).toAbsolutePath().normalize();
            if (!root.equals(target.getParent())) {
                throw new IOException("The import destination must be a named world directly inside the server's world directory.");
            }
            Path source = Path.of(selection).toAbsolutePath().normalize();
            DirectWorldImport.importWorld(DirectWorldImport.sourceInstance(source), source, target);
        }
        var access = open.call(storage, name);
        try {
            DirectWorldImport.onWorldOpen(access.getLevelDirectory().path());
            return access;
        } catch (IOException | RuntimeException | Error failure) {
            access.safeClose();
            throw failure;
        }
    }
}
