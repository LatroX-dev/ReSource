package dev.latrox.resourceunified.migration;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.SimpleBitStorage;

/** Carries an unrepresentable saved state and its original block entity at the same voxel. */
final class PreservedOreTerrain {
    private static final String CARRIER = "resourceunified:preserved_ore";
    private static final CompoundTag CARRIER_STATE = new CompoundTag();
    private static final CompoundTag WATERLOGGED = new CompoundTag();
    static {
        CARRIER_STATE.putString("Name", CARRIER);
        WATERLOGGED.putString("Name", CARRIER);
        var properties = new CompoundTag();
        properties.putString("waterlogged", "true");
        WATERLOGGED.put("Properties", properties);
    }

    private final Map<Long, CompoundTag> entities = new HashMap<>();
    private final Map<Tag, Boolean> removed = new IdentityHashMap<>();
    private final List<CompoundTag> added = new ArrayList<>();

    private PreservedOreTerrain(ListTag saved) {
        for (Tag entry : saved) {
            if (entry instanceof CompoundTag entity && entity.contains("x") && entity.contains("y") && entity.contains("z")) {
                entities.put(BlockPos.asLong(entity.getIntOr("x", 0), entity.getIntOr("y", 0), entity.getIntOr("z", 0)), entity);
            }
        }
    }

    static boolean prepare(CompoundTag chunk) {
        return prepare(chunk, false);
    }

    /** Restore even distant carriers in the staged world before ReSource itself is removed. */
    static boolean restoreForRemoval(CompoundTag chunk) {
        if (!prepare(chunk, true)) return false;
        chunk.remove("Heightmaps");
        MaterialNbt.invalidateLighting(chunk);
        return true;
    }

    private static boolean prepare(CompoundTag chunk, boolean removing) {
        if (!(chunk.get("sections") instanceof ListTag sections)) return false;
        var saved = chunk.getListOrEmpty("block_entities");
        PreservedOreTerrain edit = null;
        for (Tag entry : sections) {
            if (!(entry instanceof CompoundTag section) || !(section.get("block_states") instanceof CompoundTag states)) continue;
            ListTag palette = states.getListOrEmpty("palette");
            if (palette.isEmpty()) continue;
            // Ordinary sections need no voxel iteration. A representable ore with an original
            // block entity also uses the carrier so that its provider-specific data survives.
            boolean hasEntities = !saved.isEmpty();
            boolean[] keep = null, withEntity = null, restore = null;
            for (int i = 0; i < palette.size(); i++) {
                if (!(palette.get(i) instanceof CompoundTag state)) continue;
                String name = state.getStringOr("Name", "");
                if (name.equals(CARRIER)) {
                    if (restore == null) restore = new boolean[palette.size()];
                    restore[i] = true;
                } else if (!removing) {
                    String target = MissingOreMappings.replacement(name);
                    if (target == null) continue;
                    if (target.equals(CARRIER) || !SavedOreStates.compatible(state, target)) {
                        if (keep == null) keep = new boolean[palette.size()];
                        keep[i] = true;
                    } else if (hasEntities) {
                        if (withEntity == null) withEntity = new boolean[palette.size()];
                        withEntity[i] = true;
                    }
                }
            }
            if (keep == null && withEntity == null && restore == null) continue;
            if (edit == null) edit = new PreservedOreTerrain(saved);
            edit.section(states, palette, chunk.getIntOr("xPos", 0) << 4, section.getIntOr("Y", 0) << 4,
                chunk.getIntOr("zPos", 0) << 4, keep, withEntity, restore);
        }
        if (edit != null && (!edit.added.isEmpty() || !edit.removed.isEmpty())) {
            saved.removeIf(edit.removed::containsKey);
            saved.addAll(edit.added);
            chunk.put("block_entities", saved);
            return true;
        }
        return false;
    }

    private void section(CompoundTag states, ListTag palette, int x0, int y0, int z0,
                         boolean[] keep, boolean[] withEntity, boolean[] restore) {
        int bits = bits(palette.size());
        long[] data = states.getLongArray("data").orElse(null);
        if (bits > 0 && (data == null || data.length != Math.ceilDiv(4096, 64 / bits))) return;
        var indices = bits == 0 ? null : new SimpleBitStorage(bits, 4096, data);
        CompoundTag[] result = new CompoundTag[4096];
        for (int i = 0; i < 4096; i++) {
            int index = indices == null ? 0 : indices.get(i);
            if (index >= palette.size() || !(palette.get(index) instanceof CompoundTag state)) return;
            result[i] = state;
        }
        boolean changed = false;
        for (int i = 0; i < result.length; i++) {
            int index = indices == null ? 0 : indices.get(i);
            if (!at(keep,index) && !at(withEntity,index) && !at(restore,index)) continue;
            int x = x0 + (i & 15), y = y0 + (i >>> 8), z = z0 + ((i >>> 4) & 15);
            var old = entities.get(BlockPos.asLong(x,y,z));
            if (at(restore,index)) {
                if (old == null || !CARRIER.equals(old.getStringOr("id", ""))) continue;
                var original = old.getCompound(PreservedOreBlock.Original.STATE).orElse(null);
                var blockEntity = old.getCompound(PreservedOreBlock.Original.ENTITY).orElse(null);
                if (!canRestore(original, blockEntity)) continue;
                result[i] = original;
                if (blockEntity != null) {
                    var restored = blockEntity.copy();
                    restored.putInt("x", x);
                    restored.putInt("y", y);
                    restored.putInt("z", z);
                    added.add(restored);
                }
            } else {
                if (!at(keep,index) && old == null) continue;
                var holder = new CompoundTag();
                holder.putString("id", CARRIER);
                holder.putInt("x", x);
                holder.putInt("y", y);
                holder.putInt("z", z);
                holder.put(PreservedOreBlock.Original.STATE, result[i]);
                if (old != null) holder.put(PreservedOreBlock.Original.ENTITY, old);
                added.add(holder);
                var properties = result[i].getCompoundOrEmpty("Properties");
                result[i] = "true".equals(properties.getStringOr("waterlogged", "")) ? WATERLOGGED : CARRIER_STATE;
            }
            changed = true;
            if (old != null) removed.put(old, true);
        }
        if (changed) repack(states, result);
    }

    private static boolean canRestore(CompoundTag original, CompoundTag entity) {
        if (original == null) return false;
        String name = original.getStringOr("Name", "");
        Identifier id = Identifier.tryParse(name);
        if (id == null || CARRIER.equals(name) || !BuiltInRegistries.BLOCK.containsKey(id)
                || !SavedOreStates.compatible(original, name)) return false;
        if (entity == null || "DUMMY".equals(entity.getStringOr("id", ""))) return true;
        var type = Identifier.tryParse(entity.getStringOr("id", ""));
        return type != null && BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(type)
            .filter(value -> value.isValid(BuiltInRegistries.BLOCK.getValue(id).defaultBlockState())).isPresent();
    }

    private static boolean at(boolean[] values, int index) { return values != null && values[index]; }

    private static int bits(int size) { return size == 1 ? 0 : Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(size - 1)); }

    private static void repack(CompoundTag storage, CompoundTag[] result) {
        var unique = new ListTag();
        var indices = new HashMap<CompoundTag,Integer>();
        for (var state : result) {
            if (indices.putIfAbsent(state, unique.size()) == null) unique.add(state.copy());
        }
        storage.put("palette", unique);
        if (unique.size() == 1) {
            storage.remove("data");
        } else {
            var packed = new SimpleBitStorage(bits(unique.size()), result.length);
            for (int i = 0; i < result.length; i++) packed.set(i, indices.get(result[i]));
            storage.putLongArray("data", packed.getRaw());
        }
    }
}
