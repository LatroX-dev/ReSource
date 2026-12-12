package dev.latrox.resourceunified;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.jspecify.annotations.Nullable;

/** Keeps native block states readable by later worldgen features until all adjacent decoration is complete. */
public final class DeferredOreWrites {
    private static final Set<BlockState> TRACKED_SOURCES = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<NativeOrePlacements.OreOutputs> ACTIVE = new ThreadLocal<>();
    private static final DeferredRegister<AttachmentType<?>> ATTACHMENTS =
        DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, ReSource.ID);
    private static final DeferredHolder<AttachmentType<?>, AttachmentType<Pending>> PENDING =
        ATTACHMENTS.register("pending_ore_writes", () -> AttachmentType.builder(() -> new Pending(List.of()))
            .serialize(Pending.CODEC).build());

    private DeferredOreWrites() {}

    public static void register(IEventBus bus) {
        ATTACHMENTS.register(bus);
    }

    public static void trackSource(BlockState source) {
        TRACKED_SOURCES.add(source);
    }

    public static boolean tracks(BlockState state) {
        return TRACKED_SOURCES.contains(state);
    }

    public static void clearTrackedSources() {
        TRACKED_SOURCES.clear();
    }

    public static boolean placeWith(NativeOrePlacements.@Nullable OreOutputs outputs, BooleanSupplier placement) {
        var previous = ACTIVE.get();
        if (previous == outputs) return placement.getAsBoolean();
        ACTIVE.set(outputs);
        try {
            return placement.getAsBoolean();
        } finally {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }

    public static NativeOrePlacements.@Nullable OreOutputs filter() {
        var current = ACTIVE.get();
        return current != null && current.filtered() ? current : null;
    }

    public interface BoundSection {
        void resourceunified$bind(@Nullable WeakReference<ProtoChunk> owner, int relativeY);
    }

    public static void bind(ProtoChunk chunk) {
        if (chunk instanceof ImposterProtoChunk) return;
        // LevelChunks can share the section objects of their ProtoChunks after promotion.
        var owner = new WeakReference<>(chunk);
        var sections = chunk.getSections();
        for (int i = 0; i < sections.length; i++) {
            ((BoundSection) sections[i]).resourceunified$bind(owner, i << 4);
        }
    }

    /** Called under the destination chunk lock immediately after the section write. */
    public static void recorded(ProtoChunk chunk, int offset, BlockState previous, BlockState written) {
        var mapping = ACTIVE.get();
        var target = mapping == null ? null : mapping.target(written, previous);
        if (target != null && target != written) {
            var pending = chunk.getData(PENDING.get());
            pending.put(new Mark(offset, written, target));
            chunk.markUnsaved();
        } else {
            discard(chunk, offset);
        }
    }

    public static void discard(ProtoChunk chunk, int offset) {
        var pending = chunk.getExistingDataOrNull(PENDING.get());
        if (pending != null && pending.remove(offset)) {
            if (pending.empty()) chunk.removeData(PENDING.get());
            chunk.markUnsaved();
        }
    }

    public static void finish(ProtoChunk chunk) {
        if (chunk instanceof ImposterProtoChunk) return;
        synchronized (chunk) {
            for (var section : chunk.getSections()) ((BoundSection) section).resourceunified$bind(null, 0);
            var pending = chunk.getExistingDataOrNull(PENDING.get());
            if (pending == null) return;
            for (Mark mark : pending.snapshot()) {
                int offset = mark.offset();
                if (offset < 0 || (offset >>> 8) >= chunk.getHeight()) continue;
                var pos = new BlockPos(chunk.getPos().getMinBlockX() + (offset & 15),
                    chunk.getMinY() + (offset >>> 8), chunk.getPos().getMinBlockZ() + ((offset >>> 4) & 15));
                if (chunk.getBlockState(pos) == mark.source()) {
                    // ProtoChunk maintains heightmaps and updates light sources before lightChunk starts.
                    chunk.setBlockState(pos, mark.target(), 0);
                }
            }
            chunk.removeData(PENDING.get());
        }
    }

    private record Mark(int offset, BlockState source, BlockState target) {
        private static final Codec<Mark> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("offset").forGetter(Mark::offset),
            BlockState.CODEC.fieldOf("source").forGetter(Mark::source),
            BlockState.CODEC.fieldOf("target").forGetter(Mark::target)
        ).apply(instance, Mark::new));
    }

    private static final class Pending {
        private static final MapCodec<Pending> CODEC = Mark.CODEC.listOf()
            .promotePartial(message -> LogUtils.getLogger().warn("Skipping unreadable pending ore writes: {}", message))
            .fieldOf("writes").xmap(Pending::new, Pending::snapshot);
        private final Int2ObjectOpenHashMap<Mark> marks = new Int2ObjectOpenHashMap<>();

        private Pending(Collection<Mark> existing) {
            for (Mark mark : existing) {
                trackSource(mark.source());
                marks.put(mark.offset(), mark);
            }
        }

        private synchronized void put(Mark mark) {
            marks.put(mark.offset(), mark);
        }

        private synchronized boolean remove(int offset) {
            return marks.remove(offset) != null;
        }

        private synchronized boolean empty() {
            return marks.isEmpty();
        }

        private synchronized List<Mark> snapshot() {
            return List.copyOf(marks.values());
        }
    }
}
