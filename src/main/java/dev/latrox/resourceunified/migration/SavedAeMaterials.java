package dev.latrox.resourceunified.migration;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/** AE2 GenericStacks store the item key independently of its long quantity. */
final class SavedAeMaterials {
    private static final String STOCK = "ae2:storage_cell_inv";
    private static final String FILTER = "ae2:storage_cell_config_inv";
    private static final String ARCHIVE = "resourceunified:preserved_ae_cell_v1";
    private static final String MARKER = PortableMaterialStacks.KEY;
    private static final Map<String, Integer> TIERS = Map.of("1k", 1024, "4k", 4096,
        "16k", 16384, "64k", 65536, "256k", 262144);

    private static final Set<String> AE_CELL_HOLDERS = Set.of(
        "ae2:drive", "ae2:chest", "ae2:io_port", "ae2:cell_workbench", "extendedae:ex_drive");

    private SavedAeMaterials() {}

    static boolean supportsDrive(CompoundTag entity) {
        return AE_CELL_HOLDERS.contains(entity.getStringOr("id", ""));
    }

    static boolean visitDrive(CompoundTag entity, Consumer<CompoundTag> visitStack) {
        if (!supportsDrive(entity)) return false;
        if ("ae2:cell_workbench".equals(entity.getStringOr("id", ""))) {
            for (Tag entry : entity.getListOrEmpty("cell")) {
                if (entry instanceof CompoundTag stack && stack.contains("id")) {
                    visitStack.accept(stack);
                }
            }
            return true;
        }
        var inventory = entity.getCompoundOrEmpty("inv");
        for (String key : inventory.keySet()) {
            if (key.startsWith("item") && inventory.get(key) instanceof CompoundTag stack) {
                visitStack.accept(stack);
            }
        }
        return true;
    }

    static void visitCell(CompoundTag stack, Consumer<CompoundTag> visitUnit) {
        var components = stack.getCompoundOrEmpty("components");
        if (!components.contains(STOCK) && !components.contains(FILTER)) return;
        try {
            rewriteCell(components, stack.getStringOr("id", ""), visitUnit);
        } catch (InvalidCell problem) {
            // The native fault-tolerant list codec can silently omit invalid keys. Leave
            // malformed affected data recoverable, including in an installation without ReSource.
            var original = stack.copy();
            original.remove("Slot");
            original.remove("slot");
            var data = new CompoundTag();
            var archive = new CompoundTag();
            archive.putInt("schema", 1);
            archive.put("cell", original);
            data.put(ARCHIVE, archive);
            var label = new CompoundTag();
            label.putString("text", "Preserved AE2 cell (" + problem.getMessage() + ")");
            var outer = new CompoundTag();
            outer.put("minecraft:custom_data", data);
            outer.put("minecraft:item_name", label);
            outer.putInt("minecraft:max_stack_size", 1);
            var slot = stack.get("Slot");
            var lowerSlot = stack.get("slot");
            stack.keySet().clear();
            if (slot != null) stack.put("Slot", slot);
            if (lowerSlot != null) stack.put("slot", lowerSlot);
            stack.putString("id", "minecraft:paper");
            stack.putInt("count", 1);
            stack.put("components", outer);
        }
    }

    /** Stage both lists before committing. Partition slots have positions and must never be merged. */
    static boolean rewriteCell(CompoundTag components, String cellId, Consumer<CompoundTag> visitUnit) {
        if ("minecraft:paper".equals(cellId)) {
            var archive = components.getCompoundOrEmpty("minecraft:custom_data").getCompoundOrEmpty(ARCHIVE);
            var archivedComponents = archive.getCompoundOrEmpty("cell").getCompoundOrEmpty("components");
            if (archive.getIntOr("schema", 0) == 1
                    && (archivedComponents.contains(STOCK) || archivedComponents.contains(FILTER))) {
                throw new IllegalStateException("Stored AE2 cell has invalid quantities or keys. Repair its preserved contents before migration.");
            }
        }
        if (!components.contains(STOCK) && !components.contains(FILTER)) return false;
        var stock = components.getListOrEmpty(STOCK);
        var filters = components.getListOrEmpty(FILTER);
        var proposed = project(stock, visitUnit);
        var config = project(filters, visitUnit);
        if (proposed.equals(stock) && config.equals(filters)) return false;
        Set<Tag> ambiguous = conflictingMarkers(proposed);
        if (!ambiguous.isEmpty()) {
            separatePortableAliases(proposed, ambiguous);
            separatePortableAliases(config, ambiguous);
        }
        ListTag merged = coalesce(proposed, cellId);
        if (!merged.equals(stock)) components.put(STOCK, merged);
        if (!config.equals(filters)) components.put(FILTER, config);
        return true;
    }

    private static ListTag project(ListTag entries, Consumer<CompoundTag> visitor) {
        var result = new ListTag();
        for (Tag input : entries) {
            if (input instanceof CompoundTag entry && isItem(entry)) {
                CompoundTag unit = unit(entry);
                var previous = unit.copy();
                visitor.accept(unit);
                if (!unit.equals(previous)) {
                    // Unknown sibling metadata stays on the native record, outside the unit.
                    var output = entry.copy();
                    output.put("id", unit.get("id"));
                    for (String field : List.of("components", MARKER)) {
                        if (unit.contains(field)) output.put(field, unit.get(field));
                        else output.remove(field);
                    }
                    int factor = unit.getIntOr("count", 1);
                    if (factor < 1) {
                        throw new InvalidCell("invalid unwrapped parcel quantity");
                    }
                    if (factor != 1 && output.contains("#")) {
                        try {
                            output.putLong("#", Math.multiplyExact(amount(output), (long)factor));
                        } catch (ArithmeticException overflow) {
                            throw new InvalidCell("quantity overflow");
                        }
                    }
                    result.add(output);
                    continue;
                }
            }
            result.add(input);
        }
        return result;
    }

    private static boolean isItem(CompoundTag entry) { return "ae2:i".equals(entry.getStringOr("#t", "")); }

    private static CompoundTag unit(CompoundTag entry) {
        var unit = new CompoundTag();
        for (String name : List.of("id", "components", MARKER)) {
            if (entry.contains(name)) unit.put(name, entry.get(name).copy());
        }
        return unit;
    }

    // AE2 ignores sibling data when decoding an AEItemKey. A native stack and the
    // portable on-disk representation of a ReSource stack must remain independently extractable.
    private static Set<Tag> conflictingMarkers(ListTag entries) {
        if (entries.stream().noneMatch(entry -> entry instanceof CompoundTag row && isItem(row) && row.contains(MARKER))) return Set.of();
        var firstMarkers = new HashMap<Object, Tag>();
        var conflicts = new HashSet<Tag>();
        for (Tag value : entries) {
            if (!(value instanceof CompoundTag entry) || !isItem(entry)) continue;
            Object key = identity(entry);
            Tag marker = entry.get(MARKER);
            if (firstMarkers.containsKey(key)) {
                Tag previous = firstMarkers.get(key);
                if (!java.util.Objects.equals(previous, marker)) {
                    if (previous != null) conflicts.add(previous);
                    if (marker != null) conflicts.add(marker);
                }
            } else firstMarkers.put(key, marker);
        }
        return conflicts;
    }

    private static void separatePortableAliases(ListTag entries, Set<Tag> ambiguous) {
        for (int i = 0; i < entries.size(); i++) {
            if (!(entries.get(i) instanceof CompoundTag entry) || !isItem(entry) || !ambiguous.contains(entry.get(MARKER))) continue;
            var unit = unit(entry);
            if (!PortableMaterialStacks.decode(unit)) continue;
            PortableMaterialStacks.encodeAsToken(unit);
            var out = entry.copy();
            out.remove(MARKER);
            out.put("id", unit.get("id"));
            out.put("components", unit.get("components"));
            entries.set(i, out);
        }
    }

    private static ListTag coalesce(ListTag entries, String cellId) {
        var positions = new HashMap<Object, Integer>();
        var merged = new ListTag();
        long total = 0;
        for (Tag value : entries) {
            if (!(value instanceof CompoundTag entry) || !isItem(entry)) {
                merged.add(value);
                continue;
            }
            Object key = identity(entry);
            long count = amount(entry);
            Integer index = positions.putIfAbsent(key, merged.size());
            try {
                total = Math.addExact(total, count);
                if (index == null) merged.add(entry);
                else {
                    var first = ((CompoundTag) merged.get(index)).copy();
                    if (!metadata(first).equals(metadata(entry))) throw new InvalidCell("conflicting key metadata");
                    first.putLong("#", Math.addExact(amount(first), count));
                    merged.set(index, first);
                }
            } catch (ArithmeticException overflow) {
                throw new InvalidCell("quantity overflow");
            }
        }
        for (String prefix : List.of("ae2:item_storage_cell_", "ae2:portable_item_cell_")) {
            if (!cellId.startsWith(prefix)) continue;
            Integer bytes = TIERS.get(cellId.substring(prefix.length()));
            if (bytes != null && (positions.size() > 63 ||
                    Math.ceilDiv(total, 8L) > bytes - (long)positions.size() * (bytes / 128))) {
                throw new InvalidCell("contents exceed capacity of " + cellId);
            }
        }
        return merged;
    }

    private static CompoundTag metadata(CompoundTag row) {
        var metadata = new CompoundTag();
        for (String key : row.keySet()) {
            if (!key.equals("#") && !key.equals("#t") && !key.equals("id") && !key.equals("components") && !key.equals(MARKER))
                metadata.put(key, row.get(key));
        }
        return metadata;
    }

    // Match AEItemKey's effective item and component identity, including defaults elided by its codec.
    private static Object identity(CompoundTag entry) {
        var raw = unit(entry);
        raw.remove(MARKER);
        var server = ServerLifecycleHooks.getCurrentServer();
        var registries = server == null ? RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY) : server.registryAccess();
        try {
            var key = ItemStack.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), raw).result();
            if (key.isPresent()) return ItemStackTemplate.fromNonEmptyStack(key.get());
        } catch (RuntimeException unrecognized) {
            // A different missing provider may own an untouched key. Use its exact raw identity.
        }
        if (raw.get("components") instanceof CompoundTag patch && patch.isEmpty()) raw.remove("components");
        return raw;
    }

    private static long amount(CompoundTag entry) {
        if (entry.get("#") instanceof NumericTag n && n.getId() != Tag.TAG_FLOAT && n.getId() != Tag.TAG_DOUBLE && n.longValue() > 0) return n.longValue();
        throw new InvalidCell("invalid stored item amount");
    }

    private static final class InvalidCell extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        InvalidCell(String reason) { super(reason); }
    }
}
