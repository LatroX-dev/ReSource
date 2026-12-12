package dev.latrox.resourceunified.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.latrox.resourceunified.DeferredOreWrites;
import dev.latrox.resourceunified.pack.WorldgenConfig;
import java.lang.ref.WeakReference;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(LevelChunkSection.class)
abstract class OreSectionWritesMixin implements DeferredOreWrites.BoundSection {
    @Unique private volatile @Nullable WeakReference<ProtoChunk> resourceunified$owner;
    @Unique private int resourceunified$relativeY;

    @Override
    public void resourceunified$bind(@Nullable WeakReference<ProtoChunk> owner, int relativeY) {
        if (owner == null) {
            resourceunified$owner = null;
        } else {
            resourceunified$relativeY = relativeY;
            resourceunified$owner = owner;
        }
    }

    @WrapMethod(method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;")
    private BlockState resourceunified$recordWrite(int x, int y, int z, BlockState next, boolean check, Operation<BlockState> write) {
        var owner = resourceunified$owner;
        var chunk = owner == null ? null : owner.get();
        if (chunk == null || chunk.getPersistedStatus().isBefore(ChunkStatus.CARVERS)
                || chunk.getPersistedStatus().isOrAfter(ChunkStatus.LIGHT)) {
            return write.call(x, y, z, next, check);
        }
        if (!WorldgenConfig.active().isEmpty()) {
            var filter = DeferredOreWrites.filter();
            if (filter != null) {
                BlockState previous = ((LevelChunkSection) (Object) this).getBlockState(x, y, z);
                if (!filter.accepts(next, previous)) return previous;
            }
        }
        int offset = ((resourceunified$relativeY + y) << 8) | (z << 4) | x;
        if (!DeferredOreWrites.tracks(next)) {
            BlockState previous = write.call(x, y, z, next, check);
            if (DeferredOreWrites.tracks(previous)) {
                synchronized (chunk) {
                    // A concurrent write may already have reclaimed this position for another source.
                    if (((LevelChunkSection) (Object) this).getBlockState(x, y, z) == next) {
                        DeferredOreWrites.discard(chunk, offset);
                    }
                }
            }
            return previous;
        }
        synchronized (chunk) {
            BlockState previous = write.call(x, y, z, next, check);
            DeferredOreWrites.recorded(chunk, offset, previous, next);
            return previous;
        }
    }
}
