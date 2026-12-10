package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.latrox.resourceunified.migration.SavedDrawerAndBackpackMaterials;
import dev.latrox.resourceunified.migration.SavedRsMaterials;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SavedDataStorage.class)
abstract class RsMaterialStorageMixin {
    @Shadow @Final private HolderLookup.Provider registries;
    @Shadow @Final private @Nullable ServerLevel level;
    @Shadow private Path getDataFile(Identifier id) { throw new AssertionError(); }
    @Shadow public abstract CompoundTag readTagFromDisk(Path file, @Nullable DataFixTypes fixer, int version) throws IOException;

    // Run outside readSavedData's catch-and-return-null path: a failed disk must never become an empty repository.
    @WrapOperation(method = "get", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/storage/SavedDataStorage;readSavedData(Lnet/minecraft/world/level/saveddata/SavedDataType;)Lnet/minecraft/world/level/saveddata/SavedData;"))
    private <T extends SavedData> @Nullable T resourceunified$readDisk(SavedDataStorage storage, SavedDataType<T> type,
                                                                        Operation<T> original) {
        if (SavedDrawerAndBackpackMaterials.isSupportedSavedData(type.id())) {
            Path file = getDataFile(type.id());
            if (Files.notExists(file)) return null;
            try {
                var root = readTagFromDisk(file, type.dataFixType(), SharedConstants.getCurrentVersion().dataVersion().version());
                if (!SavedDrawerAndBackpackMaterials.applies(type.id(), root)) return original.call(storage, type);
                var onDisk = root.copy();
                SavedDrawerAndBackpackMaterials.readSavedData(type.id(), root);
                var ops = registries.createSerializationContext(NbtOps.INSTANCE);
                var codec = type.codecFactory().create(level);
                var result = codec.parse(ops, root.get("data")).getOrThrow();
                var portable = root.copy();
                SavedDrawerAndBackpackMaterials.writeSavedData(type.id(), portable);
                if (!portable.equals(onDisk)) result.setDirty();
                return result;
            } catch (IOException error) {
                throw new UncheckedIOException("Cannot read saved material storage " + file, error);
            }
        }
        if (!type.id().equals(SavedRsMaterials.STORAGE)) return original.call(storage, type);
        Path file = getDataFile(type.id());
        if (Files.notExists(file)) return null;
        try {
            var root = readTagFromDisk(file, type.dataFixType(), SharedConstants.getCurrentVersion().dataVersion().version());
            if (!SavedRsMaterials.applies(root)) return original.call(storage, type);
            var ops = registries.createSerializationContext(NbtOps.INSTANCE);
            var onDisk = root.copy();
            SavedRsMaterials.read(root);
            var expected = SavedRsMaterials.balances(root.getCompoundOrEmpty("data"), ops);
            var codec = type.codecFactory().create(level);
            var result = codec.parse(ops, root.get("data")).getOrThrow();
            var roundtrip = codec.encodeStart(ops, result).getOrThrow().asCompound().orElseThrow();
            if (!expected.equals(SavedRsMaterials.balances(roundtrip, ops))) throw new IllegalStateException("Refined Storage decoded different item balances in " + file);
            SavedRsMaterials.write(root, ops);
            if (!root.equals(onDisk)) result.setDirty();
            return result;
        } catch (IOException error) {
            throw new UncheckedIOException("Cannot read Refined Storage repository " + file, error);
        }
    }

    @ModifyReturnValue(method = "encodeUnchecked", at = @At("RETURN"))
    private <T extends SavedData> CompoundTag resourceunified$saveDisk(CompoundTag encoded, SavedDataType<T> type,
                                                                      SavedData data, RegistryOps<Tag> ops) {
        if (type.id().equals(SavedRsMaterials.STORAGE) && SavedRsMaterials.applies(encoded)) SavedRsMaterials.write(encoded, ops);
        else if (SavedDrawerAndBackpackMaterials.isSupportedSavedData(type.id())
                && SavedDrawerAndBackpackMaterials.applies(type.id(), encoded)) {
            SavedDrawerAndBackpackMaterials.writeSavedData(type.id(), encoded);
        }
        return encoded;
    }
}
