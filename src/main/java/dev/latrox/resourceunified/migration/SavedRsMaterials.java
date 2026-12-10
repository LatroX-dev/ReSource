package dev.latrox.resourceunified.migration;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import org.jspecify.annotations.Nullable;

/** Refined Storage item disks and storage blocks share one UUID-indexed saved-data repository. */
public final class SavedRsMaterials {
    public static final Identifier STORAGE = Identifier.fromNamespaceAndPath("refinedstorage", "storages");
    private static final String ITEM = "refinedstorage:item";
    private static final String PORTABLE = PortableMaterialStacks.KEY;
    private static final Set<String> ENTRY_FIELDS = Set.of("resource", "amount", "changed");
    private enum Mode { READ, WRITE, DECODE, REMOVE, TOKEN }
    private SavedRsMaterials() {}

    public static boolean decodeForMigration(CompoundTag root) { return rewrite(root, Mode.DECODE, null); }
    public static boolean recoverForRemoval(CompoundTag root) { return rewrite(root, Mode.REMOVE, null); }
    public static void read(CompoundTag root) { rewrite(root, Mode.READ, null); }
    public static boolean write(CompoundTag root, RegistryOps<Tag> ops) { return rewrite(root, Mode.WRITE, ops); }

    public static boolean applies(CompoundTag root) {
        var data = root.getCompoundOrEmpty("data");
        for (String id : data.keySet()) {
            var disk = data.getCompoundOrEmpty(id);
            if (!ITEM.equals(disk.getStringOr("type", ""))) continue;
            for (Tag row : disk.getListOrEmpty("resources")) {
                if (!(row instanceof CompoundTag entry)) continue;
                var key = entry.getCompoundOrEmpty("resource");
                if (key.getString("item").isEmpty()) continue;
                var stack = unit(key);
                boolean[] tracked = {false};
                SavedMaterialStacks.visitStack(stack, nested -> {
                    String item = nested.getStringOr("id", "");
                    tracked[0] |= nested.contains(PORTABLE) || MissingMaterialItems.isTrackedItem(item)
                        || MissingMaterialItems.replacement(item) != null || MissingMaterialItems.isMaterialForm(item)
                        || MissingMaterialItems.PRESERVED_ITEM.equals(item)
                        || nested.getCompoundOrEmpty("components").getCompoundOrEmpty("minecraft:custom_data").contains(PORTABLE);
                });
                if (tracked[0]) return true;
            }
        }
        return false;
    }

    private static boolean rewrite(CompoundTag root, Mode mode, @Nullable RegistryOps<Tag> ops) {
        var data = root.getCompound("data").orElseThrow(() -> new IllegalStateException("Missing Refined Storage repository data"));
        boolean changed = false;
        for (String id : data.keySet()) {
            var disk = data.getCompoundOrEmpty(id);
            if (!ITEM.equals(disk.getStringOr("type", ""))) continue;
            try {
                changed |= disk(disk, mode, ops);
            } catch (RuntimeException error) {
                throw new IllegalStateException("Cannot preserve Refined Storage item disk " + id + ": " + error.getMessage(), error);
            }
        }
        return changed;
    }

    private static boolean disk(CompoundTag disk, Mode mode, @Nullable RegistryOps<Tag> ops) {
        var rows = disk.getList("resources").orElseThrow(() -> new IllegalStateException("missing resources list"));
        var seen = new LinkedHashMap<CompoundTag, CompoundTag>();
        var merged = new ListTag();
        boolean changed = false;
        var portableClaims = new HashMap<Resource, Integer>();
        var nativeKeys = new IdentityHashMap<CompoundTag, Resource>();
        // Native item and contained-stack codecs ignore the portable sibling marker.
        // Detect collisions using those codecs before writing a separately identifiable token.
        if (mode == Mode.WRITE) {
            for (Tag row : rows) {
                var resource = ((CompoundTag) row).getCompound("resource").orElseThrow();
                changed |= key(resource, mode).changed();
                var nativeKey = tryNativeKey(resource, Objects.requireNonNull(ops));
                if (nativeKey != null) {
                    nativeKeys.put(resource, nativeKey);
                    portableClaims.merge(nativeKey, 1, Math::addExact);
                }
            }
        }
        long total = 0;
        for (Tag row : rows) {
            if (!(row instanceof CompoundTag entry)) throw new IllegalStateException("invalid entry");
            var resource = entry.getCompound("resource").orElseThrow(() -> new IllegalStateException("missing item key"));
            long amount = number(entry.get("amount"));
            if (amount <= 0) throw new IllegalStateException("invalid item quantity " + amount);
            if (mode != Mode.WRITE) {
                var outcome = key(resource, mode);
                changed |= outcome.changed();
                if (outcome.scaleFactor() > 1) {
                    amount = Math.multiplyExact(amount, outcome.scaleFactor());
                    entry.putLong("amount", amount);
                    changed = true;
                }
            } else {
                var nk = nativeKeys.get(resource);
                if (nk != null && portableClaims.getOrDefault(nk, 0) > 1) {
                    changed |= key(resource, Mode.TOKEN).changed();
                }
            }
            total = Math.addExact(total, amount);
            var identity = identity(resource);
            var first = seen.putIfAbsent(identity, entry);
            if (first == null) merged.add(entry);
            else {
                if (!ENTRY_FIELDS.containsAll(first.keySet()) || !ENTRY_FIELDS.containsAll(entry.keySet()))
                    throw new IllegalStateException("unknown metadata on colliding item keys");
                first.putLong("amount", Math.addExact(number(first.get("amount")), amount));
                entry.getCompound("changed").ifPresent(next -> {
                    if (next.getLongOr("at", 0) >= first.getCompoundOrEmpty("changed").getLongOr("at", 0)) first.put("changed", next);
                });
                changed = true;
            }
        }
        if (disk.contains("capacity") && total > number(disk.get("capacity")))
            throw new IllegalStateException("quantity " + total + " exceeds disk capacity");
        if (merged.size() != rows.size()) disk.put("resources", merged);
        return changed;
    }

    private static CompoundTag identity(CompoundTag resource) {
        var key = resource.copy();
        if (key.getCompound("components").map(CompoundTag::isEmpty).orElse(false)) key.remove("components");
        return key;
    }

    private static long number(Tag value) {
        if (!(value instanceof NumericTag n) || value.getId() == Tag.TAG_DOUBLE || value.getId() == Tag.TAG_FLOAT)
            throw new IllegalStateException("expected an integral storage quantity");
        return n.longValue();
    }

    private static CompoundTag unit(CompoundTag resource) {
        String item = resource.getString("item").orElseThrow(() -> new IllegalStateException("missing item id"));
        var stack = new CompoundTag();
        stack.putString("id", item);
        if (resource.contains("components")) stack.put("components", resource.get("components").copy());
        if (resource.contains(PORTABLE)) stack.put(PORTABLE, resource.get(PORTABLE).copy());
        return stack;
    }

    private record KeyResult(boolean changed, int scaleFactor) {}

    private static KeyResult key(CompoundTag resource, Mode mode) {
        var stack = unit(resource);
        var before = stack.copy();
        boolean wasSealed = SavedMaterialStacks.isSealedParcel(stack);
        switch (mode) {
            case READ -> PortableMaterialStacks.readUnit(stack);
            case WRITE -> PortableMaterialStacks.writeUnit(stack);
            case DECODE -> SavedMaterialStacks.visitStack(stack, PortableMaterialStacks::decode);
            case REMOVE -> SavedMaterialStacks.visitStack(stack, nested -> {
                SavedMaterialStacks.recoverUnreadableStack(nested);
                SavedMaterialStacks.unwrapStackForRemoval(nested);
            });
            case TOKEN -> SavedMaterialStacks.visitStack(stack, nested -> {
                if (nested.contains(PORTABLE) && PortableMaterialStacks.decode(nested)) PortableMaterialStacks.encodeAsToken(nested);
            });
        }
        if (before.equals(stack)) return new KeyResult(false, 1);
        int count = stack.getIntOr("count", 1);
        int scaleFactor = 1;
        if (count != 1) {
            if (wasSealed && count > 1) {
                scaleFactor = count;
            } else {
                throw new IllegalStateException("non-unit material in a digital storage key");
            }
        }
        resource.putString("item", stack.getStringOr("id", ""));
        for (String field : Set.of("components", PORTABLE)) {
            if (stack.contains(field)) resource.put(field, stack.get(field));
            else resource.remove(field);
        }
        // The native RS key codec requires this field even when the Minecraft stack has no patch.
        if (!resource.contains("components")) resource.put("components", new CompoundTag());
        return new KeyResult(true, scaleFactor);
    }

    /** RS's tolerant codec can silently omit invalid entries. Verify tracked and registered item balances before accepting its result. */
    public record Resource(String item, DataComponentPatch components) {}
    private static @Nullable Resource tryNativeKey(CompoundTag resource, RegistryOps<Tag> ops) {
        String item = resource.getStringOr("item", "");
        Identifier id = Identifier.tryParse(item);
        if (id == null || !net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(id)) {
            return null;
        }
        var raw = resource.get("components");
        if (raw == null) {
            return new Resource(item, DataComponentPatch.EMPTY);
        }
        var parsed = DataComponentPatch.CODEC.parse(ops, raw).result();
        return parsed.map(patch -> new Resource(item, patch)).orElse(null);
    }

    private static boolean isTrackedResource(CompoundTag resource) {
        String item = resource.getStringOr("item", "");
        return resource.contains(PORTABLE)
            || MissingMaterialItems.isTrackedItem(item)
            || MissingMaterialItems.replacement(item) != null
            || MissingMaterialItems.isMaterialForm(item)
            || MissingMaterialItems.PRESERVED_ITEM.equals(item)
            || resource.getCompoundOrEmpty("components").getCompoundOrEmpty("minecraft:custom_data").contains(PORTABLE);
    }

    public static Map<String, Map<Resource, Long>> balances(CompoundTag repository, RegistryOps<Tag> ops) {
        var all = new LinkedHashMap<String, Map<Resource, Long>>();
        for (String id : repository.keySet()) {
            var disk = repository.getCompoundOrEmpty(id);
            if (!ITEM.equals(disk.getStringOr("type", ""))) continue;
            var entries = new LinkedHashMap<Resource, Long>();
            for (Tag row : disk.getListOrEmpty("resources")) {
                var entry = (CompoundTag) row;
                var resource = entry.getCompoundOrEmpty("resource");
                Resource key = tryNativeKey(resource, ops);
                if (key == null) {
                    if (isTrackedResource(resource)) {
                        throw new IllegalStateException("Tracked Refined Storage item failed codec validation: "
                            + resource.getStringOr("item", "<unknown>"));
                    }
                    // Allow RS's tolerant codec to skip unrelated items from uninstalled third-party mods.
                    continue;
                }
                entries.merge(key, number(entry.get("amount")), Math::addExact);
            }
            all.put(id, entries);
        }
        return all;
    }
}
