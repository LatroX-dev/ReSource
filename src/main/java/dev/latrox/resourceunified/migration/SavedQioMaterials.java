package dev.latrox.resourceunified.migration;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import java.util.function.Consumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.neoforged.neoforge.transfer.item.ItemResource;

/** QIO disks keep counts by UUID. Only the matching item in the global UUID lookup is a stack. */
public final class SavedQioMaterials {
    private SavedQioMaterials() {}

    public static Codec<ItemResource> lookupCodec(Codec<ItemResource> delegate) {
        return new Codec<>() {
            @Override
            public <T> DataResult<Pair<ItemResource, T>> decode(DynamicOps<T> ops, T input) {
                return delegate.decode(ops, transformed(ops, input, PortableMaterialStacks::readUnit));
            }

            @Override
            public <T> DataResult<T> encode(ItemResource value, DynamicOps<T> ops, T prefix) {
                return delegate.encode(value, ops, prefix).map(tag -> transformed(ops, tag, PortableMaterialStacks::writeUnit));
            }
        };
    }

    private static <T> T transformed(DynamicOps<T> ops, T input, Consumer<CompoundTag> visitor) {
        Tag raw = ops.convertTo(NbtOps.INSTANCE, input);
        Tag projected = apply(raw, visitor);
        return projected == raw ? input : NbtOps.INSTANCE.convertTo(ops, projected);
    }

    static boolean visit(CompoundTag root, Consumer<CompoundTag> visitor) {
        var items = root.getCompoundOrEmpty("data").getCompoundOrEmpty("items");
        boolean changed = false;
        for (String uuid : items.keySet()) {
            Tag raw = items.get(uuid);
            Tag result = apply(raw, visitor);
            if (raw != result) {
                items.put(uuid, result);
                changed = true;
            }
        }
        return changed;
    }

    private static Tag apply(Tag raw, Consumer<CompoundTag> visitor) {
        CompoundTag unit;
        if (raw instanceof StringTag id) {
            unit = new CompoundTag();
            unit.put("id", id);
        } else if (raw instanceof CompoundTag value && value.contains("id")) {
            unit = value.copy();
        } else return raw;
        // QIO drive counts live in separate chunk/player NBT from qio_type_cache.dat, so a
        // sealed multi-item parcel cannot scale external drive quantities without losing items.
        if (SavedMaterialStacks.isSealedParcel(unit)) return raw;
        visitor.accept(unit);
        // ItemResource has no physical stack count. A recovery parcel represents a single key.
        unit.remove("count");
        if (raw instanceof StringTag && unit.size() == 1) return raw.equals(unit.get("id")) ? raw : unit.get("id");
        return unit.equals(raw) ? raw : unit;
    }
}
