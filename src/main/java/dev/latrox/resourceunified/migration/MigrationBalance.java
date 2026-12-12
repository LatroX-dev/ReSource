package dev.latrox.resourceunified.migration;

import java.math.BigInteger;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentSkipListMap;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;

/** Preview-only counts from the same typed records used for source restoration. */
final class MigrationBalance {
    private final Set<String> tracked = new HashSet<>();
    private final Map<String, Map<String, BigInteger>> before = new ConcurrentSkipListMap<>();
    private final Map<String, Map<String, BigInteger>> after = new ConcurrentSkipListMap<>();

    MigrationBalance(WorldMappings mapping) {
        for (var ids : java.util.List.of(mapping.items(), mapping.blocks(), mapping.returnItems(),
                mapping.returnBlocks(), mapping.ownerItems(), mapping.ownerBlocks())) {
            tracked.addAll(ids.keySet());
            tracked.addAll(ids.values());
        }
    }

    void count(CompoundTag root, boolean original, String file) {
        if (!tracked.isEmpty()) new Counter(original ? before : after, file.endsWith(".dat_old")).document(root);
    }

    Map<String, Object> report(boolean remove, String summary) {
        var report = new TreeMap<String, Object>();
        report.put("operation", remove ? "remove" : "install");
        report.put("summary", summary);
        report.put("scope", "Mapped IDs in typed NBT records covered by origin tracking. "
            + "References and fallback files are separate. Binary stores and statistics are not stock totals.");
        report.put("before", before);
        report.put("after", after);
        return report;
    }

    private final class Counter extends MaterialOrigins.DocumentWalker {
        private final Map<String, Map<String, BigInteger>> totals;
        private final String prefix;

        Counter(Map<String, Map<String, BigInteger>> totals, boolean fallback) {
            this.totals = totals;
            this.prefix = fallback ? "fallback_" : "";
        }

        private void add(String kind, String id, BigInteger amount) {
            if (tracked.contains(id) && amount.signum() > 0) {
                totals.computeIfAbsent(prefix + kind, ignored -> new ConcurrentSkipListMap<>())
                    .merge(id, amount, BigInteger::add);
            }
        }

        @Override
        void onSection(CompoundTag storage, String paletteKey, String bitsKey, boolean legacy,
                       MaterialOrigins.SectionKey key) {
            var palette = storage.getListOrEmpty(paletteKey);
            boolean relevant = false;
            for (var entry : palette) {
                if (entry instanceof CompoundTag state && tracked.contains(state.getStringOr("Name", ""))) {
                    relevant = true;
                    break;
                }
            }
            if (!relevant) return;
            int[] indices = MaterialOrigins.unpackSection(storage, palette.size(), bitsKey, legacy);
            if (indices == null) throw new IllegalStateException("Cannot count malformed section " + key);
            int[] counts = new int[palette.size()];
            for (int index : indices) counts[index]++;
            for (int i = 0; i < counts.length; i++) {
                add("placed_blocks", palette.getCompoundOrEmpty(i).getStringOr("Name", ""), BigInteger.valueOf(counts[i]));
            }
        }

        @Override
        void onSingleBlockState(CompoundTag state, String path) {
            add("block_references", state.getStringOr("Name", ""), BigInteger.ONE);
        }

        @Override
        String onStack(CompoundTag stack, String path, byte[] digest) {
            String id = stack.getStringOr("id", "");
            String kind = path.contains("/GhostItems") || path.contains("dankstorage:top_stack")
                || path.contains("dankstorage:total_selected") || path.contains("lock")
                ? "item_references" : "stack_units";
            add(kind, id, BigInteger.valueOf(stack.getLongOr("count", stack.getLongOr("Count", 1))));
            return id;
        }

        @Override
        String onStringStack(String id, String path, byte[] digest) {
            add("item_references", id, BigInteger.ONE);
            return null;
        }

        @Override
        String onMekanismStored(CompoundTag stored, String path) {
            String id = stored.get("type") instanceof StringTag tag ? tag.value()
                : stored.getCompoundOrEmpty("type").getStringOr("id", "");
            add("mekanism_units", id, BigInteger.valueOf(stored.getLongOr("count", 1)));
            return id;
        }

        @Override
        byte[] digestOrderedList(ListTag list) {
            // Ordered entries are counted, never restored or rewritten by this visitor.
            return new byte[0];
        }

        @Override
        void onDigital(ListTag entries, String path, MaterialOrigins.DigitalFormat format) {
            for (var raw : entries) {
                var key = format.itemKey(raw);
                if (key == null || !(raw instanceof CompoundTag record)) continue;
                String id = key.getStringOr(format.idField, "");
                if (!tracked.contains(id)) continue;
                if (record.get(format.amountField) instanceof ByteArrayTag bytes) {
                    byte[] value = bytes.getAsByteArray();
                    if (value.length > 0) add(format.name(), id, new BigInteger(value));
                } else {
                    add(format.name(), id, BigInteger.valueOf(format.quantity(record)));
                }
            }
        }
    }
}
