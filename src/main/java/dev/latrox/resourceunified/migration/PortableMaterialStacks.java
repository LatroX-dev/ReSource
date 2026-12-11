package dev.latrox.resourceunified.migration;

import dev.latrox.resourceunified.ReSource;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;

/** Keeps saved material stacks readable across supplier and ReSource changes. */
public final class PortableMaterialStacks {
    static final String KEY = ReSource.ID + ":stored_material_v1";
    private static final String TOKEN = "minecraft:debug_stick";
    private static final Set<String> PORTABLE_PATCHES = Set.of("minecraft:custom_name", "minecraft:custom_data",
        "minecraft:lore", "minecraft:rarity", "minecraft:enchantment_glint_override", "minecraft:max_stack_size");

    private PortableMaterialStacks() {}

    public static void write(CompoundTag chunk) {
        if (!(chunk.get("block_entities") instanceof ListTag entities)) return;
        for (int i = 0; i < entities.size(); i++) {
            if (!(entities.get(i) instanceof CompoundTag entity) || !SavedMaterialStacks.supportsBlockInventory(entity)) continue;
            // SerializableChunkData.write can reuse a live protochunk's block entity tags.
            var copy = entity.copy();
            SavedMaterialStacks.visitBlockInventory(copy, PortableMaterialStacks::encode);
            entities.set(i, copy);
        }
    }

    public static boolean read(CompoundTag chunk) {
        boolean[] changed = {false};
        SavedMaterialStacks.visitContainerItems(chunk, stack -> changed[0] |= decode(stack));
        return changed[0];
    }

    public static void writePlayer(CompoundTag player) {
        SavedMaterialStacks.visitPlayerInventory(player, PortableMaterialStacks::encode);
    }

    /** Restore before the player's inventory and equipment codecs resolve item and component IDs. */
    public static void readPlayer(CompoundTag player) {
        decodePlayer(player);
        SavedMaterialStacks.visitPlayerInventory(player, SavedMaterialStacks::recoverStack);
    }

    static boolean decodePlayer(CompoundTag player) {
        boolean[] changed = {false};
        SavedMaterialStacks.visitPlayerInventory(player, stack -> changed[0] |= decode(stack));
        return changed[0];
    }

    static boolean decodeCorpseDeath(CompoundTag death) {
        boolean[] changed = {false};
        SavedMaterialStacks.visitCorpseDeath(death, stack -> changed[0] |= decode(stack));
        return changed[0];
    }

    static boolean decodeLootrData(CompoundTag root) {
        boolean[] changed = {false};
        SavedMaterialStacks.visitLootrData(root, stack -> changed[0] |= decode(stack));
        return changed[0];
    }

    public static boolean prepareForPlay(CompoundTag chunk) {
        boolean[] needsSave = {false};
        SavedMaterialStacks.visitContainerItems(chunk, stack -> {
            if (!decode(stack) && material(stack.getStringOr("id", ""))) needsSave[0] = true;
        });
        return SavedMaterialStacks.restore(chunk) || needsSave[0];
    }

    /** Apply the same rules to a storage key whose quantity is kept separately. */
    public static void readUnit(CompoundTag unit) {
        SavedMaterialStacks.visitStack(unit, stack -> {
            decode(stack);
            SavedMaterialStacks.recoverStack(stack);
        });
    }

    /**
     * Reads a unit key for external-count storage (such as EnderDrives) without unwrapping
     * sealed multi-count parcels whose quantity cannot be multiplied into the storage backend here.
     */
    public static void readUnitPreservingSealed(CompoundTag unit) {
        SavedMaterialStacks.visitStack(unit, stack -> {
            if (!hasOuterSealedCount(stack)) {
                decode(stack);
            }
            if (!SavedMaterialStacks.isSealedParcel(stack)) {
                SavedMaterialStacks.recoverStack(stack);
            }
        });
    }

    private static boolean hasOuterSealedCount(CompoundTag stack) {
        if (!TOKEN.equals(stack.getStringOr("id", ""))) return false;
        return stack.getCompoundOrEmpty("components")
            .getCompoundOrEmpty("minecraft:custom_data")
            .getCompoundOrEmpty(KEY)
            .contains("sealed_count");
    }

    public static void writeUnit(CompoundTag unit) {
        SavedMaterialStacks.visitStack(unit, PortableMaterialStacks::encode);
    }

    private static boolean material(String id) {
        return id.startsWith(ReSource.ID + ":")
            && (MissingMaterialItems.PRESERVED_ITEM.equals(id) || MissingMaterialItems.isMaterialForm(id));
    }

    static void encodeStack(CompoundTag stack) {
        encode(stack);
    }

    private static void encode(CompoundTag stack) {
        String id = stack.getStringOr("id", "");
        if (!material(id)) return;
        var patch = stack.getCompoundOrEmpty("components");
        int count = stack.getIntOr("count", 1);
        String nativeItem = MissingMaterialItems.portableTarget(id);
        var record = new CompoundTag();
        record.putString("id", id);
        if (nativeItem != null && count > 0 && count <= 99 && PORTABLE_PATCHES.containsAll(patch.keySet())) {
            // A native reader ignores this sibling field. The usable stack, its count and
            // its component patch remain ordinary native data after uninstalling ReSource.
            record.putString("as", nativeItem);
            stack.put(KEY, record);
            stack.putString("id", nativeItem);
            return;
        }

        encodeAsToken(stack);
    }

    static void encodeAsToken(CompoundTag stack) {
        String id = stack.getStringOr("id", "");
        int count = stack.getIntOr("count", 1);
        var patch = stack.getCompoundOrEmpty("components");
        var record = new CompoundTag();
        record.putString("id", id);
        // The token is inert in survival and carries its contents even if vanilla moves
        // or resaves it. Excluding the slot and normal count allows splitting and merging.
        if (!patch.isEmpty()) record.put("components", patch);
        boolean hasDamage = patch.contains("minecraft:damage");
        int defaultLimit = (count == 1 && (hasDamage || !MissingMaterialItems.isMaterialForm(id))) ? 1 : 64;
        int limit = Math.clamp(patch.getIntOr("minecraft:max_stack_size", defaultLimit), 1, 99);
        boolean sealed = count < 1 || count > limit || (count > 1 && hasDamage);
        if (sealed) {
            record.putInt("sealed_count", count);
            stack.putInt("count", 1);
        }
        var data = new CompoundTag();
        data.put(KEY, record);
        var outer = new CompoundTag();
        outer.put("minecraft:custom_data", data);
        outer.putInt("minecraft:max_stack_size", sealed ? 1 : limit);
        outer.put("!minecraft:debug_stick_state", new CompoundTag());
        outer.putString("minecraft:item_model", "minecraft:name_tag");
        String label = id.equals(MissingMaterialItems.PRESERVED_ITEM) ? SavedMaterialStacks.originalIdForDisplay(stack) : id;
        var name = new CompoundTag();
        name.putString("translate", "item.resourceunified.stored_material");
        name.putString("fallback", "Stored material: %s");
        var args = new ListTag();
        args.add(StringTag.valueOf(label == null || label.isEmpty() ? id : label));
        name.put("with", args);
        outer.put("minecraft:item_name", name);
        stack.putString("id", TOKEN);
        stack.put("components", outer);
    }

    static boolean decode(CompoundTag stack) {
        String outerId = stack.getStringOr("id", "");
        if (stack.get(KEY) instanceof CompoundTag record && outerId.equals(record.getStringOr("as", ""))
                && MissingMaterialItems.isMaterialForm(record.getStringOr("id", ""))) {
            stack.putString("id", record.getStringOr("id", ""));
            stack.remove(KEY);
            return true;
        }
        if (!TOKEN.equals(outerId)) return false;
        var patch = stack.getCompoundOrEmpty("components");
        var custom = patch.getCompoundOrEmpty("minecraft:custom_data");
        if (!(custom.get(KEY) instanceof CompoundTag record)) return false;
        String id = record.getStringOr("id", "");
        if (!material(id)) return false;
        if (record.contains("sealed_count")) {
            int sealedCount = record.getIntOr("sealed_count", 0);
            if (stack.getIntOr("count", 1) != 1 || sealedCount < 1) return false;
            stack.putInt("count", sealedCount);
        }
        stack.putString("id", id);
        var restored = record.getCompoundOrEmpty("components").copy();
        // A token may have been renamed at an anvil while ReSource was absent.
        if (patch.contains("minecraft:custom_name")) restored.put("minecraft:custom_name", patch.get("minecraft:custom_name").copy());
        if (restored.isEmpty()) stack.remove("components");
        else stack.put("components", restored);
        return true;
    }
}
