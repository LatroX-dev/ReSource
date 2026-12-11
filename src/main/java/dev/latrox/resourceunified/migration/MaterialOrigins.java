package dev.latrox.resourceunified.migration;

import dev.latrox.resourceunified.pack.PackConfig;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.SimpleBitStorage;

/**
 * Conservative, portable per-document origin ledger for multi-supplier material migrations.
 * Records only ambiguous source identities outside item stacks and restores an origin only
 * when the current canonical form and exact NBT identity still match a registered supplier.
 */
public final class MaterialOrigins {
    private static final int SCHEMA = 1;
    private static final int HASH_LEN = 16;
    private static final int SECTION_BLOCKS = 4096;
    private static final String OWN = "resourceunified:";
    private static final Set<String> VANILLA_CONTAINERS = Set.of(
        "minecraft:chest", "minecraft:trapped_chest", "minecraft:barrel", "minecraft:shulker_box",
        "minecraft:dispenser", "minecraft:dropper", "minecraft:crafter", "minecraft:chiseled_bookshelf",
        "minecraft:brewing_stand", "minecraft:hopper", "minecraft:furnace", "minecraft:blast_furnace",
        "minecraft:smoker", "minecraft:campfire");
    private static final Set<String> EQUIPMENT = Set.of(
        "mainhand", "offhand", "head", "chest", "legs", "feet", "body", "saddle");
    private static final List<String> AE_PARTS = List.of(
        "up", "down", "north", "south", "west", "east", "cable");
    private static final List<String> SLOT_CONTAINER_COMPONENTS = List.of(
        "minecraft:container", "ae2:upgrades", "ae2:exported_patterns", "ae2:crafting_inv",
        "modularrouters:filter", "laserio:itemstack_handler",
        "travelersbackpack:backpack_container", "travelersbackpack:upgrades",
        "travelersbackpack:tools_container", "travelersbackpack:starter_upgrades");

    private MaterialOrigins() {}

    interface RegistryAccess {
        boolean hasItem(Identifier id);
        boolean hasBlock(Identifier id);
        boolean blockRetainsProperties(Identifier id, CompoundTag properties);
    }

    static final RegistryAccess BUILT_IN = new RegistryAccess() {
        @Override
        public boolean hasItem(Identifier id) {
            return BuiltInRegistries.ITEM.containsKey(id);
        }

        @Override
        public boolean hasBlock(Identifier id) {
            return BuiltInRegistries.BLOCK.containsKey(id);
        }

        @Override
        public boolean blockRetainsProperties(Identifier id, CompoundTag properties) {
            var block = BuiltInRegistries.BLOCK.getOptional(id);
            if (block.isEmpty()) return false;
            var definition = block.get().getStateDefinition();
            for (String key : properties.keySet()) {
                var property = definition.getProperty(key);
                if (property == null || property.getValue(properties.getStringOr(key, "")).isEmpty()) {
                    return false;
                }
            }
            return true;
        }
    };

    /** Precomputed immutable lookup tables reused across all documents in one migration run. */
    static final class CapturePlan {
        final Map<String, String> items;
        final Map<String, String> blocks;
        final Map<String, String> returnItems;
        final Map<String, String> returnBlocks;
        final Map<String, Integer> itemSourceCounts;
        final Map<String, Integer> blockSourceCounts;

        CapturePlan(Map<String, String> items, Map<String, String> blocks,
                    Map<String, String> returnItems, Map<String, String> returnBlocks) {
            this.items = safeMap(items);
            this.blocks = safeMap(blocks);
            this.returnItems = safeMap(returnItems);
            this.returnBlocks = safeMap(returnBlocks);
            this.itemSourceCounts = countSources(this.items);
            this.blockSourceCounts = countSources(this.blocks);
        }
    }

    static CapturePlan planCapture(
        Map<String, String> items,
        Map<String, String> blocks,
        Map<String, String> returnItems,
        Map<String, String> returnBlocks
    ) {
        return new CapturePlan(items, blocks, returnItems, returnBlocks);
    }

    /**
     * Captures ambiguous material origins from one NBT document before forward {@link MaterialNbt#rewrite}.
     * Preserves valid prior ledger entries across re-installs and leaves {@code ledger} empty when unneeded.
     */
    public static void capture(
        CompoundTag original,
        CompoundTag ledger,
        Map<String, String> items,
        Map<String, String> blocks,
        Map<String, String> returnItems,
        Map<String, String> returnBlocks
    ) {
        capture(original, ledger, planCapture(items, blocks, returnItems, returnBlocks));
    }

    static void capture(CompoundTag original, CompoundTag ledger, CapturePlan plan) {
        if (original == null || ledger == null || plan == null) return;
        if (!ledger.isEmpty() && ledger.getIntOr("v", 0) != SCHEMA) return;
        var prior = LedgerData.read(ledger);
        var next = new LedgerData();
        new Capturer(plan, prior, next).document(original);
        next.writeInto(ledger);
    }

    /**
     * Restores verified original supplier IDs in one NBT document before reverse {@link MaterialNbt#rewrite}.
     * Only restores entries whose recorded source exists in {@link BuiltInRegistries} and matches current mappings.
     */
    public static boolean restore(
        CompoundTag current,
        CompoundTag ledger,
        Map<String, String> forwardItems,
        Map<String, String> forwardBlocks,
        Map<String, String> returnItems,
        Map<String, String> returnBlocks
    ) {
        return restore(current, ledger, forwardItems, forwardBlocks, returnItems, returnBlocks, BUILT_IN);
    }

    /** Intermediate identities never reach disk. All of these pairs come from the verified old mapping
     * and will immediately be forwarded to the final owner's registered item/block. */
    static boolean restoreForProjection(CompoundTag root, CompoundTag ledger, Map<String,String> items,
                                        Map<String,String> blocks) {
        return restore(root, ledger, items, blocks, Map.of(), Map.of(), new RegistryAccess() {
            @Override public boolean hasItem(Identifier id) { return items.containsKey(id.toString()); }
            @Override public boolean hasBlock(Identifier id) { return blocks.containsKey(id.toString()); }
            @Override public boolean blockRetainsProperties(Identifier id, CompoundTag state) {
                return blocks.containsKey(id.toString());
            }
        });
    }

    static boolean restore(
        CompoundTag current,
        CompoundTag ledger,
        Map<String, String> forwardItems,
        Map<String, String> forwardBlocks,
        Map<String, String> returnItems,
        Map<String, String> returnBlocks,
        RegistryAccess registry
    ) {
        if (current == null || ledger == null || ledger.isEmpty()) return false;
        if (ledger.getIntOr("v", 0) != SCHEMA) return false;
        var data = LedgerData.read(ledger);
        if (data.isEmpty()) return false;
        var restorer = new Restorer(
            safeMap(forwardItems), safeMap(forwardBlocks),
            safeMap(returnItems), safeMap(returnBlocks),
            data, registry);
        restorer.document(current);
        return restorer.changed;
    }

    // ==================== Compact Deterministic Ledger Model ====================

    private record OriginPair(String source, String canonical) {}

    private record SectionKey(String scope, int y) implements Comparable<SectionKey> {
        @Override
        public int compareTo(SectionKey o) {
            int cmp = scope.compareTo(o.scope);
            return cmp != 0 ? cmp : Integer.compare(y, o.y);
        }
    }

    private record StackOrigin(String source, String canonical, byte[] hash) {}

    private record DigitalKey(String path, String hexHash) implements Comparable<DigitalKey> {
        @Override
        public int compareTo(DigitalKey o) {
            int cmp = path.compareTo(o.path);
            return cmp != 0 ? cmp : hexHash.compareTo(o.hexHash);
        }
    }

    private record DigitalOrigin(String path, String source, String canonical, long amount, byte[] hash) {}

    private static final class LedgerData {
        final TreeMap<SectionKey, TreeMap<Integer, OriginPair>> blocks = new TreeMap<>();
        final TreeMap<String, OriginPair> blockStates = new TreeMap<>();
        final TreeMap<String, StackOrigin> stacks = new TreeMap<>();
        final TreeMap<DigitalKey, DigitalOrigin> digital = new TreeMap<>();

        boolean isEmpty() {
            return blocks.isEmpty() && blockStates.isEmpty() && stacks.isEmpty() && digital.isEmpty();
        }

        void putBlock(SectionKey key, int pos, OriginPair pair) {
            blocks.computeIfAbsent(key, k -> new TreeMap<>()).put(pos, pair);
        }

        static LedgerData read(CompoundTag root) {
            var data = new LedgerData();
            if (root.isEmpty() || root.getIntOr("v", 0) != SCHEMA) return data;
            var idsList = root.getListOrEmpty("ids");
            var ids = new ArrayList<String>(idsList.size());
            for (Tag t : idsList) {
                if (t instanceof StringTag st) ids.add(st.value());
                else return new LedgerData();
            }

            for (Tag secTag : root.getListOrEmpty("b")) {
                if (!(secTag instanceof CompoundTag sec)) continue;
                var yOpt = sec.getInt("y");
                if (yOpt.isEmpty()) continue;
                var key = new SectionKey(sec.getStringOr("t", ""), yOpt.get());
                for (Tag runTag : sec.getListOrEmpty("r")) {
                    if (!(runTag instanceof CompoundTag run)) continue;
                    String src = idAt(ids, run.getIntOr("s", -1));
                    String can = idAt(ids, run.getIntOr("c", -1));
                    if (src == null || can == null) continue;
                    var pair = new OriginPair(src, can);
                    if (run.getBooleanOr("a", false)) {
                        var map = data.blocks.computeIfAbsent(key, k -> new TreeMap<>());
                        for (int pos = 0; pos < SECTION_BLOCKS; pos++) map.put(pos, pair);
                    } else {
                        var positions = run.getIntArray("p");
                        if (positions.isEmpty()) continue;
                        var map = data.blocks.computeIfAbsent(key, k -> new TreeMap<>());
                        for (int pos : positions.get()) {
                            if (pos >= 0 && pos < SECTION_BLOCKS) map.put(pos, pair);
                        }
                    }
                }
            }

            for (Tag bsTag : root.getListOrEmpty("bs")) {
                if (!(bsTag instanceof CompoundTag bs)) continue;
                String path = bs.getStringOr("k", "");
                String src = idAt(ids, bs.getIntOr("s", -1));
                String can = idAt(ids, bs.getIntOr("c", -1));
                if (!path.isEmpty() && src != null && can != null) {
                    data.blockStates.put(path, new OriginPair(src, can));
                }
            }

            for (Tag stTag : root.getListOrEmpty("s")) {
                if (!(stTag instanceof CompoundTag st)) continue;
                String path = st.getStringOr("k", "");
                String src = idAt(ids, st.getIntOr("s", -1));
                String can = idAt(ids, st.getIntOr("c", -1));
                var hashOpt = st.getByteArray("h");
                if (!path.isEmpty() && src != null && can != null
                        && hashOpt.isPresent() && hashOpt.get().length == HASH_LEN) {
                    data.stacks.put(path, new StackOrigin(src, can, hashOpt.get().clone()));
                }
            }

            for (Tag digTag : root.getListOrEmpty("d")) {
                if (!(digTag instanceof CompoundTag dig)) continue;
                String path = dig.getStringOr("k", "");
                String src = idAt(ids, dig.getIntOr("s", -1));
                String can = idAt(ids, dig.getIntOr("c", -1));
                long amount = dig.getLongOr("q", 0L);
                var hashOpt = dig.getByteArray("h");
                if (!path.isEmpty() && src != null && can != null && amount > 0L
                        && hashOpt.isPresent() && hashOpt.get().length == HASH_LEN) {
                    byte[] h = hashOpt.get().clone();
                    data.digital.put(new DigitalKey(path, HexFormat.of().formatHex(h)),
                        new DigitalOrigin(path, src, can, amount, h));
                }
            }
            return data;
        }

        void writeInto(CompoundTag target) {
            for (String k : List.copyOf(target.keySet())) target.remove(k);
            if (isEmpty()) return;

            var uniqueIds = new TreeSet<String>();
            blocks.values().forEach(m -> m.values().forEach(p -> {
                uniqueIds.add(p.source());
                uniqueIds.add(p.canonical());
            }));
            blockStates.values().forEach(p -> {
                uniqueIds.add(p.source());
                uniqueIds.add(p.canonical());
            });
            stacks.values().forEach(s -> {
                uniqueIds.add(s.source());
                uniqueIds.add(s.canonical());
            });
            digital.values().forEach(d -> {
                uniqueIds.add(d.source());
                uniqueIds.add(d.canonical());
            });

            var idIndex = new HashMap<String, Integer>();
            var idsTag = new ListTag();
            int idx = 0;
            for (String id : uniqueIds) {
                idIndex.put(id, idx++);
                idsTag.add(StringTag.valueOf(id));
            }

            target.putInt("v", SCHEMA);
            target.put("ids", idsTag);

            if (!blocks.isEmpty()) {
                var sectionsTag = new ListTag();
                for (var entry : blocks.entrySet()) {
                    var posMap = entry.getValue();
                    if (posMap.isEmpty()) continue;
                    var secTag = new CompoundTag();
                    secTag.putInt("y", entry.getKey().y());
                    if (!entry.getKey().scope().isEmpty()) secTag.putString("t", entry.getKey().scope());

                    var grouped = new TreeMap<OriginPair, List<Integer>>(
                        Comparator.comparing(OriginPair::source).thenComparing(OriginPair::canonical));
                    for (var posEntry : posMap.entrySet()) {
                        grouped.computeIfAbsent(posEntry.getValue(), k -> new ArrayList<>()).add(posEntry.getKey());
                    }
                    var runsTag = new ListTag();
                    for (var group : grouped.entrySet()) {
                        var runTag = new CompoundTag();
                        runTag.putInt("s", idIndex.get(group.getKey().source()));
                        runTag.putInt("c", idIndex.get(group.getKey().canonical()));
                        List<Integer> positions = group.getValue();
                        if (positions.size() == SECTION_BLOCKS) {
                            runTag.putBoolean("a", true);
                        } else {
                            int[] arr = new int[positions.size()];
                            for (int i = 0; i < arr.length; i++) arr[i] = positions.get(i);
                            runTag.putIntArray("p", arr);
                        }
                        runsTag.add(runTag);
                    }
                    secTag.put("r", runsTag);
                    sectionsTag.add(secTag);
                }
                if (!sectionsTag.isEmpty()) target.put("b", sectionsTag);
            }

            if (!blockStates.isEmpty()) {
                var bsList = new ListTag();
                for (var entry : blockStates.entrySet()) {
                    var tag = new CompoundTag();
                    tag.putString("k", entry.getKey());
                    tag.putInt("s", idIndex.get(entry.getValue().source()));
                    tag.putInt("c", idIndex.get(entry.getValue().canonical()));
                    bsList.add(tag);
                }
                target.put("bs", bsList);
            }

            if (!stacks.isEmpty()) {
                var sList = new ListTag();
                for (var entry : stacks.entrySet()) {
                    var st = entry.getValue();
                    var tag = new CompoundTag();
                    tag.putString("k", entry.getKey());
                    tag.putInt("s", idIndex.get(st.source()));
                    tag.putInt("c", idIndex.get(st.canonical()));
                    tag.putByteArray("h", st.hash().clone());
                    sList.add(tag);
                }
                target.put("s", sList);
            }

            if (!digital.isEmpty()) {
                var dList = new ListTag();
                for (var entry : digital.values()) {
                    var tag = new CompoundTag();
                    tag.putString("k", entry.path());
                    tag.putInt("s", idIndex.get(entry.source()));
                    tag.putInt("c", idIndex.get(entry.canonical()));
                    tag.putLong("q", entry.amount());
                    tag.putByteArray("h", entry.hash().clone());
                    dList.add(tag);
                }
                target.put("d", dList);
            }
        }

        private static String idAt(List<String> ids, int index) {
            return index >= 0 && index < ids.size() ? ids.get(index) : null;
        }
    }

    // ==================== Shared Deterministic NBT Walker ====================

    private abstract static class DocumentWalker {
        boolean visitSections() { return true; }
        boolean visitContainers() { return true; }
        boolean visitDigital() { return true; }

        abstract void onSection(CompoundTag storage, String paletteKey, String bitsKey, boolean legacy, SectionKey key);
        abstract void onSingleBlockState(CompoundTag state, String path);
        /** Processes one stack and returns the canonical owner ID to use for nested component paths. */
        abstract String onStack(CompoundTag stack, String path, byte[] contextDigest);
        /** Processes a bare StringTag stack and returns a replacement ID if mutated, else null. */
        abstract String onStringStack(String id, String path, byte[] contextDigest);
        /** Processes a Mekanism stored item record and returns the canonical owner ID for nested components. */
        abstract String onMekanismStored(CompoundTag stored, String path);
        abstract byte[] digestOrderedList(ListTag list);
        abstract void onAeCell(CompoundTag components, String key, String path);
        abstract void onRsDisk(CompoundTag disk, String path);

        final void document(CompoundTag root) {
            chunk(root, "");
            root.getCompound("Level").ifPresent(level -> chunk(level, "Level/"));
            if (visitContainers() || visitDigital()) {
                root.getCompound("Data").flatMap(d -> d.getCompound("Player"))
                    .ifPresent(player -> entity(player, "Data.Player"));
                if (root.contains("Inventory") || root.contains("EnderItems")
                        || root.contains("Pos") || root.contains("equipment")) {
                    entity(root, "root");
                }
                if (SavedMaterialStacks.isCorpseDeath(root)) {
                    corpseDeath(root, "death");
                }
                if (root.get("data") instanceof ListTag dataList) {
                    for (int i = 0; i < dataList.size(); i++) {
                        if (dataList.get(i) instanceof CompoundTag store
                                && store.contains("info")
                                && store.get("inventories") instanceof CompoundTag inventories) {
                            String storeKey = lootrStoreKey(store, i);
                            for (String playerUuid : new TreeSet<>(inventories.keySet())) {
                                fixedIndexStackList(inventories, playerUuid, "lootr:" + storeKey + "/" + playerUuid);
                            }
                        }
                    }
                }
            }
            if (visitDigital()) {
                root.getCompound("data").ifPresent(data -> {
                    for (String key : data.keySet()) {
                        if (isUuid(key)) {
                            data.getCompound(key).ifPresent(disk -> {
                                if (disk.getStringOr("type", "").equals("refinedstorage:item")) {
                                    onRsDisk(disk, "rs:" + key);
                                }
                            });
                        }
                    }
                });
            }
        }

        private void chunk(CompoundTag chunk, String prefix) {
            if (visitSections()) {
                for (Tag secTag : chunk.getListOrEmpty("sections")) {
                    if (secTag instanceof CompoundTag sec) {
                        var yOpt = sec.getInt("Y");
                        var statesOpt = sec.getCompound("block_states");
                        if (yOpt.isPresent() && statesOpt.isPresent()) {
                            onSection(statesOpt.get(), "palette", "data", false, new SectionKey(prefix, yOpt.get()));
                        }
                    }
                }
                for (Tag secTag : chunk.getListOrEmpty("Sections")) {
                    if (secTag instanceof CompoundTag sec) {
                        var yOpt = sec.getInt("Y");
                        if (yOpt.isPresent() && sec.contains("Palette")) {
                            onSection(sec, "Palette", "BlockStates", true, new SectionKey(prefix + "S", yOpt.get()));
                        }
                    }
                }
            }
            if (visitContainers() || visitDigital()) {
                blockEntityList(chunk, "block_entities", prefix);
                blockEntityList(chunk, "TileEntities", prefix + "T/");
                entityList(chunk, "Entities", prefix + "E/");
                entityList(chunk, "entities", prefix + "e/");
            }
        }

        private void blockEntityList(CompoundTag parent, String key, String prefix) {
            var list = parent.getListOrEmpty(key);
            if (list.isEmpty()) return;
            var counts = new HashMap<String, Integer>();
            var paths = new ArrayList<String>(list.size());
            for (Tag t : list) {
                String p = (t instanceof CompoundTag be) ? topBlockEntityPath(be, prefix) : null;
                paths.add(p);
                if (p != null) counts.merge(p, 1, Integer::sum);
            }
            for (int i = 0; i < list.size(); i++) {
                String p = paths.get(i);
                if (p != null && counts.getOrDefault(p, 0) == 1 && list.get(i) instanceof CompoundTag be) {
                    blockEntity(be, p);
                }
            }
        }

        private void entityList(CompoundTag parent, String key, String prefix) {
            var list = parent.getListOrEmpty(key);
            if (list.isEmpty()) return;
            var counts = new HashMap<String, Integer>();
            var paths = new ArrayList<String>(list.size());
            for (Tag t : list) {
                String p = (t instanceof CompoundTag ent) ? entityListPath(ent, prefix) : null;
                paths.add(p);
                if (p != null) counts.merge(p, 1, Integer::sum);
            }
            for (int i = 0; i < list.size(); i++) {
                String p = paths.get(i);
                if (p != null && counts.getOrDefault(p, 0) == 1 && list.get(i) instanceof CompoundTag ent) {
                    entity(ent, p);
                }
            }
        }

        private void entity(CompoundTag node, String prefix) {
            String id = node.getStringOr("id", "");
            slotTagList(node, "Inventory", prefix + "/Inventory");
            slotTagList(node, "EnderItems", prefix + "/EnderItems");
            fixedIndexStackList(node, "ArmorItems", prefix + "/ArmorItems");
            fixedIndexStackList(node, "HandItems", prefix + "/HandItems");
            node.getCompound("equipment").ifPresent(eq -> {
                for (String slot : EQUIPMENT) stackField(eq, slot, prefix + "/eq/" + slot);
            });
            node.getCompound("RootVehicle").flatMap(rv -> rv.getCompound("Entity"))
                .ifPresent(rv -> entity(rv, prefix + "/RootVehicle:" + rv.getStringOr("id", "")));
            entityList(node, "Passengers", prefix + "/pass/");
            node.getCompound("ShoulderEntityLeft")
                .ifPresent(s -> entity(s, prefix + "/ShoulderL:" + s.getStringOr("id", "")));
            node.getCompound("ShoulderEntityRight")
                .ifPresent(s -> entity(s, prefix + "/ShoulderR:" + s.getStringOr("id", "")));
            node.getCompound("neoforge:attachments").ifPresent(attachments -> {
                attachments.getCompound("sophisticatedstorageinmotion:storage_item")
                    .ifPresent(att -> stackField(att, "storage_item", prefix + "/att:ssim/storage_item"));
                attachments.getCompound("travelersbackpack:travelers_backpack")
                    .ifPresent(att -> stackField(att, "Backpack", prefix + "/att:travelersbackpack/Backpack"));
                attachments.getCompound("curios:inventory")
                    .ifPresent(curios -> curiosInventory(curios, prefix + "/att:curios:inventory"));
            });
            if ("corpse:corpse".equals(id)
                    || (node.get("Death") instanceof CompoundTag d && SavedMaterialStacks.isCorpseDeath(d))) {
                node.getCompound("Death").ifPresent(death -> corpseDeath(death, prefix + "/Death"));
                return;
            }
            if (!id.startsWith("minecraft:")) return;
            slotTagList(node, "Items", prefix + "/Items");
            for (String key : List.of("SaddleItem", "ArmorItem", "DecorItem", "body_armor_item", "saddle")) {
                stackField(node, key, prefix + "/" + key);
            }
            switch (id) {
                case "minecraft:item", "minecraft:item_frame", "minecraft:glow_item_frame" ->
                    stackField(node, "Item", prefix + "/Item");
                case "minecraft:item_display", "minecraft:arrow", "minecraft:spectral_arrow", "minecraft:trident",
                    "minecraft:potion", "minecraft:splash_potion", "minecraft:lingering_potion",
                    "minecraft:egg", "minecraft:snowball", "minecraft:ender_pearl", "minecraft:eye_of_ender",
                    "minecraft:experience_bottle", "minecraft:wind_charge" ->
                    stackField(node, "item", prefix + "/item");
                case "minecraft:block_display" ->
                    node.getCompound("block_state").ifPresent(bs -> onSingleBlockState(bs, prefix + "/block_state"));
                case "minecraft:falling_block" -> {
                    node.getCompound("BlockState").ifPresent(bs -> onSingleBlockState(bs, prefix + "/BlockState"));
                    node.getCompound("TileEntityData").ifPresent(te ->
                        blockEntity(te, prefix + "/TileEntityData:" + te.getStringOr("id", "")));
                }
                case "minecraft:enderman" ->
                    node.getCompound("carriedBlockState").ifPresent(bs -> onSingleBlockState(bs, prefix + "/carriedBlockState"));
                case "minecraft:villager", "minecraft:wandering_trader" ->
                    node.getCompound("Offers").flatMap(o -> o.getList("Recipes")).ifPresent(recipes -> {
                        for (int i = 0; i < recipes.size(); i++) {
                            if (recipes.get(i) instanceof CompoundTag trade) {
                                for (String f : List.of("buy", "buyB", "sell")) {
                                    stackField(trade, f, prefix + "/Offers[" + i + "]/" + f);
                                }
                            }
                        }
                    });
                default -> {}
            }
        }

        private void blockEntity(CompoundTag node, String prefix) {
            String id = node.getStringOr("id", "");
            if (id.startsWith("minecraft:")) {
                if (VANILLA_CONTAINERS.contains(id)) slotTagList(node, "Items", prefix + "/Items");
                switch (id) {
                    case "minecraft:decorated_pot", "minecraft:brushable_block" -> stackField(node, "item", prefix + "/item");
                    case "minecraft:jukebox" -> stackField(node, "RecordItem", prefix + "/RecordItem");
                    case "minecraft:lectern" -> stackField(node, "Book", prefix + "/Book");
                    case "minecraft:piston" -> node.getCompound("blockState")
                        .ifPresent(bs -> onSingleBlockState(bs, prefix + "/blockState"));
                    default -> {}
                }
            } else if (id.startsWith("ae2:") || id.startsWith("extendedae:")) {
                aeNode(node, prefix);
                if (id.equals("ae2:cable_bus")) {
                    for (String side : AE_PARTS) {
                        node.getCompound(side).ifPresent(part -> aeNode(part, prefix + "/part/" + side));
                    }
                }
            } else if (id.startsWith("refinedstorage:") || id.startsWith("extrastorage:")) {
                for (String field : List.of("inv", "upgr", "patterns")) {
                    itemContainerContents(node, field, prefix + "/" + field);
                }
            } else if (id.equals("pipez:item_pipe") || id.equals("pipez:universal_pipe")) {
                slotOrGuardedList(node, "Upgrades", prefix + "/Upgrades");
            } else if (MaterialNbt.isMekanismNamespace(id)) {
                mekanismBeItems(node, prefix + "/items");
            } else if (id.equals("modularrouters:modular_router")) {
                for (String key : List.of("Buffer", "Modules", "Upgrades")) {
                    node.getCompound(key).ifPresent(handler -> slotTagList(handler, "Items", prefix + "/" + key + "/Items"));
                    modularOrLaserList(node, key, prefix + "/" + key);
                }
            } else if (id.equals("laserio:lasernode")) {
                for (String key : new TreeSet<>(node.keySet())) {
                    if (key.startsWith("inv") || key.equals("Inventory")) {
                        modularOrLaserList(node, key, prefix + "/" + key);
                    }
                }
            } else if (id.equals("dankstorage:dock")) {
                stackField(node, "dank", prefix + "/dank");
            } else if (id.equals("travelersbackpack:travelers_backpack")) {
                stackField(node, "Backpack", prefix + "/Backpack");
            } else if (id.startsWith("framedblocks:")) {
                for (String camoKey : List.of("camo", "camo_two")) {
                    node.getCompound(camoKey).flatMap(c -> c.getCompound("state"))
                        .ifPresent(bs -> onSingleBlockState(bs, prefix + "/" + camoKey + "/state"));
                }
            } else if (MaterialNbt.isStandardSlottedItems(node.get("Items"))) {
                slotTagList(node, "Items", prefix + "/Items");
            } else if (node.get("Inventory") instanceof CompoundTag inv
                    && MaterialNbt.isStandardSlottedItems(inv.get("Items"))) {
                slotTagList(inv, "Items", prefix + "/Inventory/Items");
            }
            node.getCompound("components").ifPresent(c -> components(c, id, prefix));
        }

        private void corpseDeath(CompoundTag death, String prefix) {
            for (String field : List.of("MainInventory", "ArmorInventory", "OffHandInventory", "Items")) {
                slotOrGuardedList(death, field, prefix + "/" + field);
            }
            var eqOpt = death.getList("Equipment");
            if (eqOpt.isEmpty()) return;
            ListTag list = eqOpt.get();
            var slotCounts = new HashMap<String, Integer>();
            for (Tag el : list) {
                if (el instanceof CompoundTag entry) {
                    String s = entry.getStringOr("slot", "");
                    if (!s.isEmpty()) slotCounts.merge(s, 1, Integer::sum);
                }
            }
            for (int i = 0; i < list.size(); i++) {
                if (!(list.get(i) instanceof CompoundTag entry)) continue;
                String s = entry.getStringOr("slot", "");
                String p = (!s.isEmpty() && slotCounts.getOrDefault(s, 0) == 1)
                    ? prefix + "/Equipment#" + s
                    : prefix + "/Equipment[" + i + "]";
                if (entry.contains("item")) stackField(entry, "item", p);
                else if (entry.contains("id")) visitStack(entry, p, null);
            }
        }

        private void curiosInventory(CompoundTag curiosInv, String prefix) {
            var listOpt = curiosInv.getList("Curios");
            if (listOpt.isPresent()) {
                ListTag list = listOpt.get();
                for (int i = 0; i < list.size(); i++) {
                    if (!(list.get(i) instanceof CompoundTag record)) continue;
                    if (record.get("StacksHandler") instanceof CompoundTag handler) {
                        String slotType = record.getStringOr("Identifier", String.valueOf(i));
                        curiosStacksHandler(handler, prefix + "/" + slotType);
                    } else if (record.contains("Stacks") || record.contains("Cosmetics") || record.contains("invalidStacks")) {
                        String slotType = record.getStringOr("Identifier", String.valueOf(i));
                        curiosStacksHandler(record, prefix + "/" + slotType);
                    } else {
                        for (String slotType : new TreeSet<>(record.keySet())) {
                            record.getCompound(slotType).ifPresent(handler ->
                                curiosStacksHandler(handler, prefix + "/" + slotType));
                        }
                    }
                }
            }
            slotOrGuardedList(curiosInv, "invalidStacks", prefix + "/invalidStacks");
        }

        private void curiosStacksHandler(CompoundTag handler, String prefix) {
            for (String section : List.of("Stacks", "Cosmetics")) {
                handler.getCompound(section).ifPresent(inv -> {
                    var listOpt = inv.getList("Items");
                    if (listOpt.isEmpty()) return;
                    ListTag list = listOpt.get();
                    var counts = new HashMap<Integer, Integer>();
                    for (Tag el : list) {
                        if (el instanceof CompoundTag entry) {
                            entry.getInt("Slot").ifPresent(slot -> counts.merge(slot, 1, Integer::sum));
                        }
                    }
                    for (Tag el : list) {
                        if (!(el instanceof CompoundTag entry)) continue;
                        var slotOpt = entry.getInt("Slot");
                        if (slotOpt.isEmpty() || counts.getOrDefault(slotOpt.get(), 0) != 1) continue;
                        String p = prefix + "/" + section + "#" + slotOpt.get();
                        if (entry.contains("Stack")) stackField(entry, "Stack", p);
                        else if (entry.contains("item")) stackField(entry, "item", p);
                        else if (entry.contains("id")) visitStack(entry, p, null);
                    }
                });
            }
            slotOrGuardedList(handler, "invalidStacks", prefix + "/invalidStacks");
        }

        private static String lootrStoreKey(CompoundTag store, int fallbackIndex) {
            var infoOpt = store.getCompound("info");
            if (infoOpt.isPresent()) {
                var uuidOpt = infoOpt.get().getIntArray("uuid");
                if (uuidOpt.isPresent() && uuidOpt.get().length == 4) {
                    int[] a = uuidOpt.get();
                    return Integer.toHexString(a[0]) + "-" + Integer.toHexString(a[1])
                        + "-" + Integer.toHexString(a[2]) + "-" + Integer.toHexString(a[3]);
                }
            }
            return String.valueOf(fallbackIndex);
        }

        private void aeNode(CompoundTag node, String prefix) {
            node.getCompound("inv").ifPresent(inv -> {
                for (String key : new TreeSet<>(inv.keySet())) {
                    if (key.matches("item[0-9]+")) stackField(inv, key, prefix + "/inv/" + key);
                }
            });
            for (String field : List.of("cell", "patterns", "upgrades")) {
                slotOrGuardedList(node, field, prefix + "/" + field);
            }
        }

        private void stackField(CompoundTag parent, String key, String path) {
            Tag raw = parent.get(key);
            if (raw instanceof StringTag st) {
                String replacement = onStringStack(st.value(), path, null);
                if (replacement != null) parent.putString(key, replacement);
            } else if (raw instanceof CompoundTag stack) {
                visitStack(stack, path, null);
            }
        }

        private void visitStack(CompoundTag stack, String path, byte[] contextDigest) {
            String ownerId = onStack(stack, path, contextDigest);
            if (ownerId == null) return;
            stack.getCompound("components").ifPresent(c -> components(c, ownerId, path));
            stack.getCompound("tag").ifPresent(tag -> {
                tag.getCompound("BlockEntityTag").ifPresent(be ->
                    blockEntity(be, path + "/tag/BE:" + be.getStringOr("id", "")));
                tag.getCompound("EntityTag").ifPresent(ent ->
                    entity(ent, path + "/tag/E:" + ent.getStringOr("id", "")));
            });
        }

        private void slotTagList(CompoundTag parent, String key, String pathPrefix) {
            var listOpt = parent.getList(key);
            if (listOpt.isEmpty()) return;
            ListTag list = listOpt.get();
            var counts = new HashMap<Integer, Integer>();
            for (Tag el : list) {
                if (el instanceof CompoundTag st) st.getInt("Slot").ifPresent(slot -> counts.merge(slot, 1, Integer::sum));
            }
            for (Tag el : list) {
                if (!(el instanceof CompoundTag st)) continue;
                var slotOpt = st.getInt("Slot");
                if (slotOpt.isPresent() && counts.getOrDefault(slotOpt.get(), 0) == 1) {
                    visitStack(st, pathPrefix + "#" + slotOpt.get(), null);
                }
            }
        }

        private void fixedIndexStackList(CompoundTag parent, String key, String pathPrefix) {
            var listOpt = parent.getList(key);
            if (listOpt.isEmpty()) return;
            ListTag list = listOpt.get();
            for (int i = 0; i < list.size(); i++) {
                Tag el = list.get(i);
                String p = pathPrefix + "[" + i + "]";
                if (el instanceof CompoundTag st) {
                    visitStack(st, p, null);
                } else if (el instanceof StringTag str) {
                    String replacement = onStringStack(str.value(), p, null);
                    if (replacement != null) list.set(i, StringTag.valueOf(replacement));
                }
            }
        }

        private void slotOrGuardedList(CompoundTag parent, String key, String pathPrefix) {
            var listOpt = parent.getList(key);
            if (listOpt.isEmpty()) return;
            ListTag list = listOpt.get();
            boolean anySlot = false;
            for (Tag el : list) {
                if (el instanceof CompoundTag st && st.contains("Slot")) {
                    anySlot = true;
                    break;
                }
            }
            if (anySlot) slotTagList(parent, key, pathPrefix);
            else guardedOrderedStackList(list, pathPrefix);
        }

        private void modularOrLaserList(CompoundTag parent, String key, String pathPrefix) {
            var listOpt = parent.getList(key);
            if (listOpt.isEmpty()) return;
            ListTag list = listOpt.get();
            var slotCounts = new HashMap<Integer, Integer>();
            boolean allSlot = !list.isEmpty();
            for (Tag el : list) {
                if (el instanceof CompoundTag entry) {
                    var s = entry.contains("slot") ? entry.getInt("slot") : entry.getInt("Slot");
                    if (s.isPresent()) slotCounts.merge(s.get(), 1, Integer::sum);
                    else allSlot = false;
                } else {
                    allSlot = false;
                }
            }
            if (!allSlot) return;
            for (Tag el : list) {
                if (!(el instanceof CompoundTag entry)) continue;
                var s = entry.contains("slot") ? entry.getInt("slot") : entry.getInt("Slot");
                if (s.isEmpty() || slotCounts.getOrDefault(s.get(), 0) != 1) continue;
                String p = pathPrefix + "#" + s.get();
                if (entry.contains("id")) visitStack(entry, p, null);
                else stackField(entry, "item", p);
            }
        }

        private void itemContainerContents(CompoundTag parent, String key, String pathPrefix) {
            var listOpt = parent.getList(key);
            if (listOpt.isEmpty()) return;
            ListTag list = listOpt.get();
            var counts = new HashMap<Integer, Integer>();
            for (Tag el : list) {
                if (el instanceof CompoundTag entry) {
                    entry.getInt("slot").ifPresent(slot -> counts.merge(slot, 1, Integer::sum));
                }
            }
            for (Tag el : list) {
                if (!(el instanceof CompoundTag entry)) continue;
                var slotOpt = entry.getInt("slot");
                if (slotOpt.isPresent() && counts.getOrDefault(slotOpt.get(), 0) == 1) {
                    stackField(entry, "item", pathPrefix + "#" + slotOpt.get());
                }
            }
        }

        private void guardedOrderedStackList(ListTag list, String pathPrefix) {
            if (list.isEmpty()) return;
            byte[] listDigest = digestOrderedList(list);
            if (listDigest == null) return;
            for (int i = 0; i < list.size(); i++) {
                Tag el = list.get(i);
                String p = pathPrefix + "[" + i + "]";
                if (el instanceof CompoundTag st) {
                    visitStack(st, p, listDigest);
                } else if (el instanceof StringTag str) {
                    String replacement = onStringStack(str.value(), p, listDigest);
                    if (replacement != null) list.set(i, StringTag.valueOf(replacement));
                }
            }
        }

        private void mekanismBeItems(CompoundTag parent, String pathPrefix) {
            var listOpt = parent.getList("items");
            if (listOpt.isEmpty()) return;
            ListTag list = listOpt.get();
            var counts = new HashMap<Integer, Integer>();
            for (Tag el : list) {
                if (el instanceof CompoundTag entry) {
                    var idx = entry.getInt("container").or(() -> entry.getInt("slot"));
                    idx.ifPresent(s -> counts.merge(s, 1, Integer::sum));
                }
            }
            for (Tag el : list) {
                if (!(el instanceof CompoundTag entry)) continue;
                var slotOpt = entry.getInt("container").or(() -> entry.getInt("slot"));
                if (slotOpt.isEmpty() || counts.getOrDefault(slotOpt.get(), 0) != 1) continue;
                entry.getCompound("stored").ifPresent(stored -> visitMekanismStored(stored, pathPrefix + "#" + slotOpt.get()));
                if (entry.contains("lock_type")) {
                    stackField(entry, "lock_type", pathPrefix + "#" + slotOpt.get() + "/lock_type");
                }
            }
        }

        private void visitMekanismStored(CompoundTag stored, String path) {
            String ownerId = onMekanismStored(stored, path);
            if (ownerId == null) return;
            stored.getCompound("type").flatMap(t -> t.getCompound("components"))
                .ifPresent(c -> components(c, ownerId, path + "/type"));
        }

        private void components(CompoundTag components, String ownerId, String prefix) {
            String tag = "(" + ownerId + ")";
            for (String key : SLOT_CONTAINER_COMPONENTS) {
                if (components.contains(key)) itemContainerContents(components, key, prefix + "/c:" + key + tag);
            }
            if (components.contains("minecraft:bundle_contents")) {
                components.getList("minecraft:bundle_contents")
                    .ifPresent(l -> guardedOrderedStackList(l, prefix + "/c:minecraft:bundle_contents" + tag));
            }
            if (components.contains("minecraft:charged_projectiles")) {
                components.getList("minecraft:charged_projectiles")
                    .ifPresent(l -> guardedOrderedStackList(l, prefix + "/c:minecraft:charged_projectiles" + tag));
            }
            if (components.contains("minecraft:use_remainder")) {
                stackField(components, "minecraft:use_remainder", prefix + "/c:minecraft:use_remainder" + tag);
            }
            components.getCompound("minecraft:block_entity_data").ifPresent(be ->
                blockEntity(be, prefix + "/c:bed" + tag + ":" + be.getStringOr("id", "")));
            components.getCompound("minecraft:entity_data").ifPresent(ent ->
                entity(ent, prefix + "/c:ed" + tag + ":" + ent.getStringOr("id", "")));
            components.getCompound("minecraft:bucket_entity_data").ifPresent(ent ->
                entity(ent, prefix + "/c:bkt" + tag + ":" + ent.getStringOr("id", "")));
            if (visitDigital() && components.contains("ae2:storage_cell_inv")) {
                onAeCell(components, "ae2:storage_cell_inv", prefix + "/c:ae2:storage_cell_inv" + tag);
            }
            components.getCompound("mekanism:items").ifPresent(attached -> {
                var listOpt = attached.getList("containers");
                if (listOpt.isEmpty()) return;
                ListTag list = listOpt.get();
                for (int i = 0; i < list.size(); i++) {
                    if (!(list.get(i) instanceof CompoundTag entry)) continue;
                    int slot = entry.getInt("container").or(() -> entry.getInt("slot")).orElse(i);
                    visitMekanismStored(entry, prefix + "/c:mekanism:items" + tag + "#" + slot);
                }
            });
            components.getCompound("mekanism:lock").ifPresent(lock -> {
                if (lock.contains("output")) {
                    stackField(lock, "output", prefix + "/c:mekanism:lock" + tag + "/output");
                }
            });
            components.getCompound("travelersbackpack:slots").ifPresent(tbSlots -> {
                var memOpt = tbSlots.getList("memory");
                if (memOpt.isEmpty()) return;
                ListTag mem = memOpt.get();
                var counts = new HashMap<Integer, Integer>();
                for (Tag el : mem) {
                    if (el instanceof CompoundTag entry) {
                        entry.getInt("index").ifPresent(idx -> counts.merge(idx, 1, Integer::sum));
                    }
                }
                for (Tag el : mem) {
                    if (!(el instanceof CompoundTag entry)) continue;
                    var idxOpt = entry.getInt("index");
                    if (idxOpt.isPresent() && counts.getOrDefault(idxOpt.get(), 0) == 1) {
                        stackField(entry, "item", prefix + "/c:travelersbackpack:slots" + tag + "#" + idxOpt.get());
                    }
                }
            });
            components.getCompound("buildinggadgets2:gadget_blockstate")
                .ifPresent(bs -> onSingleBlockState(bs, prefix + "/c:bg2_bs" + tag));
            components.getList("framedblocks:camo_list").ifPresent(list -> {
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i) instanceof CompoundTag camo) {
                        final int idx = i;
                        camo.getCompound("state").ifPresent(bs ->
                            onSingleBlockState(bs, prefix + "/c:fb_camo" + tag + "[" + idx + "]"));
                    }
                }
            });
        }
    }

    // ==================== Forward Capture ====================

    private static final class Capturer extends DocumentWalker {
        private final Map<String, String> items;
        private final Map<String, String> blocks;
        private final Map<String, String> returnItems;
        private final Map<String, String> returnBlocks;
        private final Map<String, Integer> itemSourceCounts;
        private final Map<String, Integer> blockSourceCounts;
        private final LedgerData prior;
        private final LedgerData next;

        Capturer(CapturePlan plan, LedgerData prior, LedgerData next) {
            this.items = plan.items;
            this.blocks = plan.blocks;
            this.returnItems = plan.returnItems;
            this.returnBlocks = plan.returnBlocks;
            this.itemSourceCounts = plan.itemSourceCounts;
            this.blockSourceCounts = plan.blockSourceCounts;
            this.prior = prior;
            this.next = next;
        }

        @Override
        void onSection(CompoundTag storage, String paletteKey, String bitsKey, boolean legacy, SectionKey key) {
            var paletteOpt = storage.getList(paletteKey);
            if (paletteOpt.isEmpty() || paletteOpt.get().isEmpty()) return;
            ListTag palette = paletteOpt.get();

            var priorSec = prior.blocks.get(key);
            boolean hasPrior = priorSec != null && !priorSec.isEmpty();
            boolean anyAmbiguous = false;
            String[] names = new String[palette.size()];
            String[] mapped = new String[palette.size()];
            boolean[] ambiguous = new boolean[palette.size()];
            for (int i = 0; i < palette.size(); i++) {
                var stOpt = palette.getCompound(i);
                if (stOpt.isEmpty()) return;
                String name = stOpt.get().getStringOr("Name", "");
                names[i] = name;
                String target = forwardTarget(name, blocks);
                if (target != null) {
                    mapped[i] = target;
                    ambiguous[i] = isAmbiguous(name, target, blockSourceCounts, returnBlocks);
                    if (ambiguous[i]) anyAmbiguous = true;
                }
            }
            if (!anyAmbiguous && !hasPrior) return;

            int[] indices = unpackSection(storage, palette.size(), bitsKey, legacy);
            if (indices == null) return;

            for (int pos = 0; pos < SECTION_BLOCKS; pos++) {
                int idx = indices[pos];
                if (idx < 0 || idx >= palette.size()) return;
                String name = names[idx];
                String target = mapped[idx];
                if (target != null) {
                    if (ambiguous[idx]) next.putBlock(key, pos, new OriginPair(name, target));
                } else if (hasPrior) {
                    var prev = priorSec.get(pos);
                    if (prev != null && prev.canonical().equals(name)) next.putBlock(key, pos, prev);
                }
            }
        }

        @Override
        void onSingleBlockState(CompoundTag state, String path) {
            String name = state.getStringOr("Name", "");
            if (name.isEmpty()) return;
            String target = forwardTarget(name, blocks);
            if (target != null) {
                if (isAmbiguous(name, target, blockSourceCounts, returnBlocks)) {
                    next.blockStates.put(path, new OriginPair(name, target));
                }
            } else {
                var prev = prior.blockStates.get(path);
                if (prev != null && prev.canonical().equals(name)) next.blockStates.put(path, prev);
            }
        }

        @Override
        String onStack(CompoundTag stack, String path, byte[] contextDigest) {
            String id = stack.getStringOr("id", "");
            if (id.isEmpty() || id.equals("minecraft:air")) return null;
            String target = forwardTarget(id, items);
            if (target != null) {
                if (isAmbiguous(id, target, itemSourceCounts, returnItems)) {
                    byte[] hash = stackFingerprint(stack, target, items, blocks, contextDigest);
                    if (hash != null) next.stacks.put(path, new StackOrigin(id, target, hash));
                }
            } else {
                var prev = prior.stacks.get(path);
                if (prev != null && prev.canonical().equals(id)) {
                    byte[] hash = stackFingerprint(stack, id, items, blocks, contextDigest);
                    if (hash != null && Arrays.equals(hash, prev.hash())) next.stacks.put(path, prev);
                }
            }
            return target != null ? target : id;
        }

        @Override
        String onStringStack(String id, String path, byte[] contextDigest) {
            if (id.isEmpty() || id.equals("minecraft:air")) return null;
            String target = forwardTarget(id, items);
            if (target != null) {
                if (isAmbiguous(id, target, itemSourceCounts, returnItems)) {
                    next.stacks.put(path, new StackOrigin(id, target, bareStringStackFingerprint(target, contextDigest)));
                }
            } else {
                var prev = prior.stacks.get(path);
                if (prev != null && prev.canonical().equals(id)
                        && Arrays.equals(bareStringStackFingerprint(id, contextDigest), prev.hash())) {
                    next.stacks.put(path, prev);
                }
            }
            return null;
        }

        @Override
        String onMekanismStored(CompoundTag stored, String path) {
            Tag typeTag = stored.get("type");
            String id;
            if (typeTag instanceof StringTag st) id = st.value();
            else if (typeTag instanceof CompoundTag c) id = c.getStringOr("id", "");
            else return null;
            if (id.isEmpty()) return null;

            String target = forwardTarget(id, items);
            if (target != null) {
                if (isAmbiguous(id, target, itemSourceCounts, returnItems)) {
                    byte[] hash = mekanismStoredFingerprint(stored, target, items, blocks);
                    if (hash != null) next.stacks.put(path, new StackOrigin(id, target, hash));
                }
            } else {
                var prev = prior.stacks.get(path);
                if (prev != null && prev.canonical().equals(id)) {
                    byte[] hash = mekanismStoredFingerprint(stored, id, items, blocks);
                    if (hash != null && Arrays.equals(hash, prev.hash())) next.stacks.put(path, prev);
                }
            }
            return target != null ? target : id;
        }

        @Override
        byte[] digestOrderedList(ListTag list) {
            return orderedListDigest(list, items, blocks);
        }

        @Override
        void onAeCell(CompoundTag components, String key, String path) {
            var listOpt = components.getList(key);
            if (listOpt.isEmpty()) return;
            record Candidate(String id, String target, long amount, byte[] hash, String hex) {}
            var grouped = new LinkedHashMap<String, List<Candidate>>();
            for (Tag el : listOpt.get()) {
                if (!(el instanceof CompoundTag entry) || !entry.getStringOr("#t", "").equals("ae2:i")) continue;
                String id = entry.getStringOr("id", "");
                long amount = positiveIntegerAmount(entry, "#");
                if (id.isEmpty() || amount <= 0L) continue;
                String target = forwardTarget(id, items);
                byte[] hash = aeEntryIdentityHash(entry, target != null ? target : id, items, blocks);
                String hex = HexFormat.of().formatHex(hash);
                grouped.computeIfAbsent(hex, k -> new ArrayList<>())
                    .add(new Candidate(id, target, amount, hash, hex));
            }
            for (var list : grouped.values()) {
                if (list.size() != 1) continue; // Colliding/merging stock is mixed; do not record origin.
                var c = list.getFirst();
                var dKey = new DigitalKey(path, c.hex());
                if (c.target() != null) {
                    if (isAmbiguous(c.id(), c.target(), itemSourceCounts, returnItems)) {
                        next.digital.put(dKey, new DigitalOrigin(path, c.id(), c.target(), c.amount(), c.hash()));
                    }
                } else {
                    var prev = prior.digital.get(dKey);
                    if (prev != null && prev.canonical().equals(c.id()) && prev.amount() == c.amount()) {
                        next.digital.put(dKey, prev);
                    }
                }
            }
        }

        @Override
        void onRsDisk(CompoundTag disk, String path) {
            var listOpt = disk.getList("resources");
            if (listOpt.isEmpty()) return;
            record Candidate(String id, String target, long amount, byte[] hash, String hex) {}
            var grouped = new LinkedHashMap<String, List<Candidate>>();
            for (Tag el : listOpt.get()) {
                if (!(el instanceof CompoundTag entry)) continue;
                var resOpt = entry.getCompound("resource");
                if (resOpt.isEmpty()) continue;
                var res = resOpt.get();
                if (!res.getStringOr("type", "").equals("refinedstorage:item")) continue;
                String id = res.getStringOr("item", "");
                long amount = positiveIntegerAmount(entry, "amount");
                if (id.isEmpty() || amount <= 0L) continue;
                String target = forwardTarget(id, items);
                byte[] hash = rsResourceIdentityHash(res, target != null ? target : id, items, blocks);
                String hex = HexFormat.of().formatHex(hash);
                grouped.computeIfAbsent(hex, k -> new ArrayList<>())
                    .add(new Candidate(id, target, amount, hash, hex));
            }
            for (var list : grouped.values()) {
                if (list.size() != 1) continue;
                var c = list.getFirst();
                var dKey = new DigitalKey(path, c.hex());
                if (c.target() != null) {
                    if (isAmbiguous(c.id(), c.target(), itemSourceCounts, returnItems)) {
                        next.digital.put(dKey, new DigitalOrigin(path, c.id(), c.target(), c.amount(), c.hash()));
                    }
                } else {
                    var prev = prior.digital.get(dKey);
                    if (prev != null && prev.canonical().equals(c.id()) && prev.amount() == c.amount()) {
                        next.digital.put(dKey, prev);
                    }
                }
            }
        }
    }

    // ==================== Reverse Restore ====================

    private static final class Restorer extends DocumentWalker {
        private final Map<String, String> forwardItems;
        private final Map<String, String> forwardBlocks;
        private final Map<String, String> returnItems;
        private final Map<String, String> returnBlocks;
        private final LedgerData ledger;
        private final RegistryAccess registry;
        boolean changed;

        Restorer(
            Map<String, String> forwardItems, Map<String, String> forwardBlocks,
            Map<String, String> returnItems, Map<String, String> returnBlocks,
            LedgerData ledger, RegistryAccess registry
        ) {
            this.forwardItems = forwardItems;
            this.forwardBlocks = forwardBlocks;
            this.returnItems = returnItems;
            this.returnBlocks = returnBlocks;
            this.ledger = ledger;
            this.registry = registry;
        }

        @Override boolean visitSections() { return !ledger.blocks.isEmpty(); }
        @Override boolean visitContainers() { return !ledger.stacks.isEmpty() || !ledger.blockStates.isEmpty(); }
        @Override boolean visitDigital() { return !ledger.digital.isEmpty(); }

        @Override
        void onSection(CompoundTag storage, String paletteKey, String bitsKey, boolean legacy, SectionKey key) {
            var sectionOrigins = ledger.blocks.get(key);
            if (sectionOrigins == null || sectionOrigins.isEmpty()) return;
            var paletteOpt = storage.getList(paletteKey);
            if (paletteOpt.isEmpty() || paletteOpt.get().isEmpty()) return;
            ListTag palette = paletteOpt.get();

            var presentNames = new HashSet<String>();
            var paletteStates = new CompoundTag[palette.size()];
            for (int i = 0; i < palette.size(); i++) {
                var stOpt = palette.getCompound(i);
                if (stOpt.isEmpty()) return;
                paletteStates[i] = stOpt.get();
                presentNames.add(paletteStates[i].getStringOr("Name", ""));
            }

            boolean anyCanonicalPresent = false;
            for (OriginPair pair : sectionOrigins.values()) {
                if (presentNames.contains(pair.canonical())) {
                    anyCanonicalPresent = true;
                    break;
                }
            }
            if (!anyCanonicalPresent) return;

            boolean wasCompact = isCompactLegacy(storage, palette.size(), bitsKey, legacy);
            int[] indices = unpackSection(storage, palette.size(), bitsKey, legacy);
            if (indices == null) return;

            var candidates = new String[SECTION_BLOCKS];
            var unrecordedStates = new HashSet<CompoundTag>();
            boolean anyCandidate = false;
            for (int pos = 0; pos < SECTION_BLOCKS; pos++) {
                int idx = indices[pos];
                if (idx < 0 || idx >= paletteStates.length) return;
                CompoundTag currentState = paletteStates[idx];
                String currentName = currentState.getStringOr("Name", "");
                OriginPair origin = sectionOrigins.get(pos);
                if (origin != null
                        && origin.canonical().equals(currentName)
                        && isValidSourceBlock(origin.source(), origin.canonical(), currentState)) {
                    candidates[pos] = origin.source();
                    anyCandidate = true;
                } else if (currentName.startsWith(OWN) || returnBlocks.containsKey(currentName)) {
                    unrecordedStates.add(currentState);
                }
            }
            if (!anyCandidate) return;

            // On legacy pre-1.18 sections, avoid splitting a palette entry into returnBlocks[canonical] while
            // unrecorded canonical blocks remain in the same section. Modern sections are deduplicated by MaterialNbt.
            var desiredStates = new CompoundTag[SECTION_BLOCKS];
            boolean sectionChanged = false;
            for (int pos = 0; pos < SECTION_BLOCKS; pos++) {
                CompoundTag currentState = paletteStates[indices[pos]];
                String restoredSource = candidates[pos];
                if (restoredSource != null) {
                    String canonical = currentState.getStringOr("Name", "");
                    if (legacy && unrecordedStates.contains(currentState)
                            && restoredSource.equals(returnBlocks.get(canonical))) {
                        desiredStates[pos] = currentState;
                    } else {
                        CompoundTag nextState = currentState.copy();
                        nextState.putString("Name", restoredSource);
                        desiredStates[pos] = nextState;
                        sectionChanged = true;
                    }
                } else {
                    desiredStates[pos] = currentState;
                }
            }
            if (!sectionChanged) return;

            var newPalette = new ListTag();
            var stateToIndex = new LinkedHashMap<CompoundTag, Integer>();
            int[] newIndices = new int[SECTION_BLOCKS];
            for (int pos = 0; pos < SECTION_BLOCKS; pos++) {
                CompoundTag st = desiredStates[pos];
                Integer mappedIdx = stateToIndex.get(st);
                if (mappedIdx == null) {
                    mappedIdx = newPalette.size();
                    stateToIndex.put(st, mappedIdx);
                    newPalette.add(st.copy());
                }
                newIndices[pos] = mappedIdx;
            }

            int oldBits = sectionBits(paletteStates.length);
            int newBits = sectionBits(newPalette.size());
            if (legacy && !wasCompact && oldBits != 0 && 64 % oldBits == 0 && newBits > 0 && 64 % newBits != 0) {
                throw new IllegalStateException("ambiguous legacy section packing during origin restore; upgrade the source world first");
            }
            if (legacy && wasCompact && newBits > 0 && 64 % newBits != 0) {
                long[] dense = new long[64 * newBits];
                for (int pos = 0; pos < SECTION_BLOCKS; pos++) writeDense(dense, newBits, pos, newIndices[pos]);
                storage.put(paletteKey, newPalette);
                storage.putLongArray(bitsKey, dense);
            } else {
                storage.put(paletteKey, newPalette);
                if (newBits == 0) {
                    if (legacy) {
                        storage.putLongArray(bitsKey, new long[256]);
                    } else {
                        storage.remove(bitsKey);
                    }
                } else {
                    storage.putLongArray(bitsKey, new SimpleBitStorage(newBits, SECTION_BLOCKS, newIndices).getRaw());
                }
            }
            changed = true;
        }

        @Override
        void onSingleBlockState(CompoundTag state, String path) {
            var origin = ledger.blockStates.get(path);
            if (origin == null) return;
            String currentName = state.getStringOr("Name", "");
            if (origin.canonical().equals(currentName)
                    && isValidSourceBlock(origin.source(), origin.canonical(), state)) {
                state.putString("Name", origin.source());
                changed = true;
            }
        }

        @Override
        String onStack(CompoundTag stack, String path, byte[] contextDigest) {
            String currentId = stack.getStringOr("id", "");
            if (currentId.isEmpty() || currentId.equals("minecraft:air")) return null;
            var origin = ledger.stacks.get(path);
            if (origin != null && origin.canonical().equals(currentId)
                    && isValidSourceItem(origin.source(), origin.canonical())) {
                byte[] hash = stackFingerprint(stack, currentId, Map.of(), Map.of(), contextDigest);
                if (hash != null && Arrays.equals(hash, origin.hash())) {
                    stack.putString("id", origin.source());
                    changed = true;
                }
            }
            return currentId;
        }

        @Override
        String onStringStack(String currentId, String path, byte[] contextDigest) {
            if (currentId.isEmpty() || currentId.equals("minecraft:air")) return null;
            var origin = ledger.stacks.get(path);
            if (origin == null || !origin.canonical().equals(currentId)) return null;
            if (!isValidSourceItem(origin.source(), origin.canonical())) return null;
            if (Arrays.equals(bareStringStackFingerprint(currentId, contextDigest), origin.hash())) {
                changed = true;
                return origin.source();
            }
            return null;
        }

        @Override
        String onMekanismStored(CompoundTag stored, String path) {
            Tag typeTag = stored.get("type");
            String id;
            if (typeTag instanceof StringTag st) id = st.value();
            else if (typeTag instanceof CompoundTag c) id = c.getStringOr("id", "");
            else return null;
            if (id.isEmpty()) return null;

            var origin = ledger.stacks.get(path);
            if (origin != null && origin.canonical().equals(id)
                    && isValidSourceItem(origin.source(), origin.canonical())) {
                byte[] hash = mekanismStoredFingerprint(stored, id, Map.of(), Map.of());
                if (hash != null && Arrays.equals(hash, origin.hash())) {
                    if (typeTag instanceof StringTag) stored.putString("type", origin.source());
                    else if (typeTag instanceof CompoundTag c) c.putString("id", origin.source());
                    changed = true;
                }
            }
            return id;
        }

        @Override
        byte[] digestOrderedList(ListTag list) {
            return orderedListDigest(list, Map.of(), Map.of());
        }

        @Override
        void onAeCell(CompoundTag components, String key, String path) {
            var listOpt = components.getList(key);
            if (listOpt.isEmpty()) return;
            ListTag entries = listOpt.get();
            var existingKeys = new HashSet<String>();
            for (Tag el : entries) {
                if (el instanceof CompoundTag entry && entry.getStringOr("#t", "").equals("ae2:i")) {
                    String id = entry.getStringOr("id", "");
                    if (!id.isEmpty()) {
                        existingKeys.add(HexFormat.of().formatHex(aeEntryIdentityHash(entry, id, Map.of(), Map.of())));
                    }
                }
            }
            for (Tag el : entries) {
                if (!(el instanceof CompoundTag entry) || !entry.getStringOr("#t", "").equals("ae2:i")) continue;
                String id = entry.getStringOr("id", "");
                long amount = positiveIntegerAmount(entry, "#");
                if (id.isEmpty() || amount <= 0L) continue;
                String hex = HexFormat.of().formatHex(aeEntryIdentityHash(entry, id, Map.of(), Map.of()));
                var origin = ledger.digital.get(new DigitalKey(path, hex));
                if (origin == null || !origin.canonical().equals(id) || origin.amount() != amount) continue;
                if (!isValidSourceItem(origin.source(), origin.canonical())) continue;
                String restoredHex = HexFormat.of().formatHex(aeEntryIdentityHash(entry, origin.source(), Map.of(), Map.of()));
                if (existingKeys.contains(restoredHex)) continue;
                entry.putString("id", origin.source());
                existingKeys.add(restoredHex);
                changed = true;
            }
        }

        @Override
        void onRsDisk(CompoundTag disk, String path) {
            var listOpt = disk.getList("resources");
            if (listOpt.isEmpty()) return;
            ListTag entries = listOpt.get();
            var existingKeys = new HashSet<String>();
            for (Tag el : entries) {
                if (el instanceof CompoundTag entry) {
                    entry.getCompound("resource").ifPresent(res -> {
                        if (res.getStringOr("type", "").equals("refinedstorage:item")) {
                            String id = res.getStringOr("item", "");
                            if (!id.isEmpty()) {
                                existingKeys.add(HexFormat.of().formatHex(rsResourceIdentityHash(res, id, Map.of(), Map.of())));
                            }
                        }
                    });
                }
            }
            for (Tag el : entries) {
                if (!(el instanceof CompoundTag entry)) continue;
                var resOpt = entry.getCompound("resource");
                if (resOpt.isEmpty()) continue;
                var res = resOpt.get();
                if (!res.getStringOr("type", "").equals("refinedstorage:item")) continue;
                String id = res.getStringOr("item", "");
                long amount = positiveIntegerAmount(entry, "amount");
                if (id.isEmpty() || amount <= 0L) continue;
                String hex = HexFormat.of().formatHex(rsResourceIdentityHash(res, id, Map.of(), Map.of()));
                var origin = ledger.digital.get(new DigitalKey(path, hex));
                if (origin == null || !origin.canonical().equals(id) || origin.amount() != amount) continue;
                if (!isValidSourceItem(origin.source(), origin.canonical())) continue;
                String restoredHex = HexFormat.of().formatHex(rsResourceIdentityHash(res, origin.source(), Map.of(), Map.of()));
                if (existingKeys.contains(restoredHex)) continue;
                res.putString("item", origin.source());
                existingKeys.add(restoredHex);
                changed = true;
            }
        }

        private boolean isValidSourceItem(String source, String canonical) {
            if (source == null || canonical == null || source.isEmpty() || canonical.isEmpty()) return false;
            if (source.equals(canonical) || source.startsWith(OWN)
                    || PackConfig.isProtectedId(source)) return false;
            if (!canonical.equals(forwardItems.get(source)) && !source.equals(returnItems.get(canonical))) return false;
            Identifier id = Identifier.tryParse(source);
            return id != null && registry.hasItem(id);
        }

        private boolean isValidSourceBlock(String source, String canonical, CompoundTag state) {
            if (source == null || canonical == null || source.isEmpty() || canonical.isEmpty()) return false;
            if (source.equals(canonical) || source.startsWith(OWN)
                    || PackConfig.isProtectedId(source)) return false;
            if (!canonical.equals(forwardBlocks.get(source)) && !source.equals(returnBlocks.get(canonical))) return false;
            Identifier id = Identifier.tryParse(source);
            if (id == null || !registry.hasBlock(id)) return false;
            if (state.contains("Properties")) {
                var props = state.getCompound("Properties");
                if (props.isEmpty()) return false;
                if (!props.get().isEmpty() && !registry.blockRetainsProperties(id, props.get())) return false;
            }
            return true;
        }
    }

    // ==================== Helpers: Mapping, Paths, Sections & Canonical Fingerprints ====================

    private static Map<String, String> safeMap(Map<String, String> map) {
        return map == null ? Map.of() : map;
    }

    private static String forwardTarget(String id, Map<String, String> forward) {
        if (id == null || id.isEmpty() || PackConfig.isProtectedId(id)) return null;
        String target = forward.get(id);
        return (target == null || target.isEmpty() || target.equals(id)) ? null : target;
    }

    private static Map<String, Integer> countSources(Map<String, String> forward) {
        var counts = new HashMap<String, Integer>();
        for (var entry : forward.entrySet()) {
            String src = entry.getKey();
            String dst = entry.getValue();
            if (src == null || dst == null || src.isEmpty() || dst.isEmpty() || src.equals(dst)) continue;
            if (PackConfig.isProtectedId(src)) continue;
            counts.merge(dst, 1, Integer::sum);
        }
        return counts;
    }

    private static boolean isAmbiguous(
        String source, String canonical, Map<String, Integer> sourceCounts, Map<String, String> returnMap
    ) {
        return !source.startsWith(OWN) && (sourceCounts.getOrDefault(canonical, 0) > 1 || !source.equals(returnMap.get(canonical)));
    }

    private static String topBlockEntityPath(CompoundTag be, String prefix) {
        String id = be.getStringOr("id", "");
        var x = be.getInt("x");
        var y = be.getInt("y");
        var z = be.getInt("z");
        if (id.isEmpty() || x.isEmpty() || y.isEmpty() || z.isEmpty()) return null;
        return prefix + "be:" + x.get() + "," + y.get() + "," + z.get() + ":" + id;
    }

    private static String entityListPath(CompoundTag entity, String prefix) {
        String id = entity.getStringOr("id", "");
        if (id.isEmpty()) return null;
        String uuid = extractUuid(entity);
        if (uuid != null) return prefix + "u=" + uuid + ":" + id;
        if (id.equals("minecraft:item_frame") || id.equals("minecraft:glow_item_frame")) {
            var bp = entity.getIntArray("block_pos");
            if (bp.isPresent() && bp.get().length == 3) {
                int[] p = bp.get();
                return prefix + "bp=" + p[0] + "," + p[1] + "," + p[2] + ":" + id;
            }
            var tx = entity.getInt("TileX");
            var ty = entity.getInt("TileY");
            var tz = entity.getInt("TileZ");
            if (tx.isPresent() && ty.isPresent() && tz.isPresent()) {
                return prefix + "bp=" + tx.get() + "," + ty.get() + "," + tz.get() + ":" + id;
            }
        }
        return null;
    }

    private static String extractUuid(CompoundTag tag) {
        Tag raw = tag.get("UUID");
        if (raw instanceof IntArrayTag ia) {
            int[] a = ia.getAsIntArray();
            if (a.length == 4) {
                long msb = ((long) a[0] << 32) | (a[1] & 0xFFFFFFFFL);
                long lsb = ((long) a[2] << 32) | (a[3] & 0xFFFFFFFFL);
                return new UUID(msb, lsb).toString();
            }
        } else if (raw instanceof StringTag st && isUuid(st.value())) {
            return UUID.fromString(st.value()).toString();
        }
        var most = tag.getLong("UUIDMost");
        var least = tag.getLong("UUIDLeast");
        if (most.isPresent() && least.isPresent()) {
            return new UUID(most.get(), least.get()).toString();
        }
        return null;
    }

    private static boolean isUuid(String text) {
        if (text == null || text.length() != 36) return false;
        try {
            UUID.fromString(text);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static int sectionBits(int entries) {
        return entries <= 1 ? 0 : Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(entries - 1));
    }

    private static boolean isCompactLegacy(CompoundTag storage, int paletteSize, String bitsKey, boolean legacy) {
        if (!legacy || paletteSize <= 1) return false;
        int bits = sectionBits(paletteSize);
        if (64 % bits == 0) return false;
        var arr = storage.getLongArray(bitsKey);
        return arr.isPresent() && arr.get().length == 64 * bits;
    }

    private static int[] unpackSection(CompoundTag storage, int paletteSize, String bitsKey, boolean legacy) {
        int[] indices = new int[SECTION_BLOCKS];
        if (paletteSize == 1) {
            var dataOpt = storage.getLongArray(bitsKey);
            if (dataOpt.isPresent()) {
                int len = dataOpt.get().length;
                if (len != 0 && !(legacy && len == 256)) return null;
            }
            return indices;
        }
        int bits = sectionBits(paletteSize);
        var dataOpt = storage.getLongArray(bitsKey);
        if (dataOpt.isEmpty()) return null;
        long[] data = dataOpt.get();
        boolean compact = legacy && 64 % bits != 0 && data.length == 64 * bits;
        if (compact) {
            for (int pos = 0; pos < SECTION_BLOCKS; pos++) {
                int idx = readDense(data, bits, pos);
                if (idx >= paletteSize) return null;
                indices[pos] = idx;
            }
            return indices;
        }
        int entriesPerLong = 64 / bits;
        if (data.length != Math.ceilDiv(SECTION_BLOCKS, entriesPerLong)) return null;
        long mask = (1L << bits) - 1L;
        for (int pos = 0; pos < SECTION_BLOCKS; pos++) {
            int idx = (int) ((data[pos / entriesPerLong] >>> (bits * (pos % entriesPerLong))) & mask);
            if (idx >= paletteSize) return null;
            indices[pos] = idx;
        }
        return indices;
    }

    private static int readDense(long[] data, int bits, int position) {
        int start = position * bits;
        int offset = start & 63;
        long value = data[start >>> 6] >>> offset;
        if (offset + bits > 64) value |= data[(start >>> 6) + 1] << (64 - offset);
        return (int) (value & ((1L << bits) - 1L));
    }

    private static void writeDense(long[] data, int bits, int position, int index) {
        int start = position * bits;
        int offset = start & 63;
        data[start >>> 6] |= (long) index << offset;
        if (offset + bits > 64) data[(start >>> 6) + 1] |= (long) index >>> (64 - offset);
    }

    private static long positiveIntegerAmount(CompoundTag entry, String key) {
        Tag raw = entry.get(key);
        if (!(raw instanceof NumericTag num)) return -1L;
        if (raw.getId() == Tag.TAG_FLOAT || raw.getId() == Tag.TAG_DOUBLE) return -1L;
        long val = num.longValue();
        return val > 0L ? val : -1L;
    }

    private static int extractStackCount(CompoundTag stack) {
        Tag raw = stack.get("count");
        if (raw == null) raw = stack.get("Count");
        if (raw == null) return 1;
        if (!(raw instanceof NumericTag num) || raw.getId() == Tag.TAG_FLOAT || raw.getId() == Tag.TAG_DOUBLE) return -1;
        int val = num.intValue();
        return val > 0 ? val : -1;
    }

    private static byte[] stackFingerprint(
        CompoundTag stack, String canonicalId,
        Map<String, String> forwardItems, Map<String, String> forwardBlocks,
        byte[] contextDigest
    ) {
        int count = extractStackCount(stack);
        if (count <= 0) return null;
        CompoundTag normalized = new CompoundTag();
        normalized.putString("id", canonicalId);
        normalized.putInt("count", count);
        for (String key : stack.keySet()) {
            if (key.equals("id") || key.equals("count") || key.equals("Count") || key.equals("Slot")) continue;
            if (key.equals("components")) {
                var compOpt = stack.getCompound("components");
                if (compOpt.isPresent() && !compOpt.get().isEmpty()) {
                    normalized.put("components", canonicalizeComponents(compOpt.get(), forwardItems, forwardBlocks));
                }
            } else {
                Tag value = stack.get(key);
                if (value != null) normalized.put(key, value);
            }
        }
        return hashTag(normalized, contextDigest);
    }

    private static byte[] bareStringStackFingerprint(String canonicalId, byte[] contextDigest) {
        CompoundTag normalized = new CompoundTag();
        normalized.putString("id", canonicalId);
        normalized.putInt("count", 1);
        return hashTag(normalized, contextDigest);
    }

    private static byte[] orderedListDigest(
        ListTag list, Map<String, String> forwardItems, Map<String, String> forwardBlocks
    ) {
        var normalized = new ListTag();
        for (Tag el : list) {
            if (el instanceof CompoundTag st) {
                String id = st.getStringOr("id", "");
                int count = extractStackCount(st);
                if (id.isEmpty() || count <= 0) return null;
                String mapped = forwardTarget(id, forwardItems);
                CompoundTag norm = new CompoundTag();
                norm.putString("id", mapped != null ? mapped : id);
                norm.putInt("count", count);
                for (String key : st.keySet()) {
                    if (key.equals("id") || key.equals("count") || key.equals("Count") || key.equals("Slot")) continue;
                    if (key.equals("components")) {
                        var compOpt = st.getCompound("components");
                        if (compOpt.isPresent() && !compOpt.get().isEmpty()) {
                            norm.put("components", canonicalizeComponents(compOpt.get(), forwardItems, forwardBlocks));
                        }
                    } else {
                        Tag value = st.get(key);
                        if (value != null) norm.put(key, value);
                    }
                }
                normalized.add(norm);
            } else if (el instanceof StringTag str) {
                String mapped = forwardTarget(str.value(), forwardItems);
                CompoundTag norm = new CompoundTag();
                norm.putString("id", mapped != null ? mapped : str.value());
                norm.putInt("count", 1);
                normalized.add(norm);
            } else {
                normalized.add(el.copy());
            }
        }
        return hashTag(normalized, null);
    }

    private static byte[] mekanismStoredFingerprint(
        CompoundTag stored, String canonicalId,
        Map<String, String> forwardItems, Map<String, String> forwardBlocks
    ) {
        long amount = positiveIntegerAmount(stored, "amount");
        if (amount <= 0L) return null;
        CompoundTag normalized = new CompoundTag();
        normalized.putLong("amount", amount);
        Tag typeTag = stored.get("type");
        CompoundTag normType = new CompoundTag();
        normType.putString("id", canonicalId);
        if (typeTag instanceof CompoundTag c) {
            for (String key : c.keySet()) {
                if (key.equals("id")) continue;
                if (key.equals("components")) {
                    var compOpt = c.getCompound("components");
                    if (compOpt.isPresent() && !compOpt.get().isEmpty()) {
                        normType.put("components", canonicalizeComponents(compOpt.get(), forwardItems, forwardBlocks));
                    }
                } else {
                    Tag v = c.get(key);
                    if (v != null) normType.put(key, v);
                }
            }
        }
        normalized.put("type", normType);
        for (String key : stored.keySet()) {
            if (key.equals("amount") || key.equals("type") || key.equals("slot")) continue;
            Tag v = stored.get(key);
            if (v != null) normalized.put(key, v);
        }
        return hashTag(normalized, null);
    }

    private static byte[] aeEntryIdentityHash(
        CompoundTag entry, String itemId,
        Map<String, String> forwardItems, Map<String, String> forwardBlocks
    ) {
        CompoundTag normalized = new CompoundTag();
        normalized.putString("id", itemId);
        for (String key : entry.keySet()) {
            if (key.equals("#") || key.equals("id")) continue;
            if (key.equals("components")) {
                var compOpt = entry.getCompound("components");
                if (compOpt.isPresent() && !compOpt.get().isEmpty()) {
                    normalized.put("components", canonicalizeComponents(compOpt.get(), forwardItems, forwardBlocks));
                }
            } else {
                Tag v = entry.get(key);
                if (v != null) normalized.put(key, v);
            }
        }
        return hashTag(normalized, null);
    }

    private static byte[] rsResourceIdentityHash(
        CompoundTag resource, String itemId,
        Map<String, String> forwardItems, Map<String, String> forwardBlocks
    ) {
        CompoundTag normalized = new CompoundTag();
        normalized.putString("item", itemId);
        for (String key : resource.keySet()) {
            if (key.equals("item")) continue;
            if (key.equals("components")) {
                var compOpt = resource.getCompound("components");
                if (compOpt.isPresent() && !compOpt.get().isEmpty()) {
                    normalized.put("components", canonicalizeComponents(compOpt.get(), forwardItems, forwardBlocks));
                }
            } else {
                Tag v = resource.get(key);
                if (v != null) normalized.put(key, v);
            }
        }
        return hashTag(normalized, null);
    }

    private static CompoundTag canonicalizeComponents(
        CompoundTag components, Map<String, String> forwardItems, Map<String, String> forwardBlocks
    ) {
        if (forwardItems.isEmpty() && forwardBlocks.isEmpty()) return components;
        CompoundTag copy = components.copy();
        for (String key : SLOT_CONTAINER_COMPONENTS) {
            copy.getList(key).ifPresent(list -> {
                for (Tag el : list) {
                    if (el instanceof CompoundTag entry) {
                        canonicalizeStackField(entry, "item", forwardItems, forwardBlocks);
                    }
                }
            });
        }
        for (String key : List.of("minecraft:bundle_contents", "minecraft:charged_projectiles")) {
            copy.getList(key).ifPresent(list -> {
                for (int i = 0; i < list.size(); i++) {
                    Tag el = list.get(i);
                    if (el instanceof CompoundTag st) canonicalizeStackTag(st, forwardItems, forwardBlocks);
                    else if (el instanceof StringTag s) {
                        String mapped = forwardTarget(s.value(), forwardItems);
                        if (mapped != null) list.set(i, StringTag.valueOf(mapped));
                    }
                }
            });
        }
        if (copy.contains("minecraft:use_remainder")) {
            canonicalizeStackField(copy, "minecraft:use_remainder", forwardItems, forwardBlocks);
        }
        copy.getCompound("mekanism:lock").ifPresent(lock -> {
            if (lock.contains("output")) {
                canonicalizeStackField(lock, "output", forwardItems, forwardBlocks);
            }
        });
        return copy;
    }

    private static void canonicalizeStackField(
        CompoundTag parent, String key, Map<String, String> forwardItems, Map<String, String> forwardBlocks
    ) {
        Tag raw = parent.get(key);
        if (raw instanceof StringTag s) {
            String mapped = forwardTarget(s.value(), forwardItems);
            if (mapped != null) parent.putString(key, mapped);
        } else if (raw instanceof CompoundTag st) {
            canonicalizeStackTag(st, forwardItems, forwardBlocks);
        }
    }

    private static void canonicalizeStackTag(
        CompoundTag st, Map<String, String> forwardItems, Map<String, String> forwardBlocks
    ) {
        String mapped = forwardTarget(st.getStringOr("id", ""), forwardItems);
        if (mapped != null) st.putString("id", mapped);
        st.getCompound("components").ifPresent(c -> {
            if (!c.isEmpty()) st.put("components", canonicalizeComponents(c, forwardItems, forwardBlocks));
        });
    }

    private static byte[] hashTag(Tag tag, byte[] contextDigest) {
        try {
            var baos = new ByteArrayOutputStream(128);
            var out = new DataOutputStream(baos);
            if (contextDigest != null) {
                out.writeByte(1);
                out.write(contextDigest);
            } else {
                out.writeByte(0);
            }
            writeCanonical(out, tag);
            out.flush();
            var md = MessageDigest.getInstance("SHA-256");
            return Arrays.copyOf(md.digest(baos.toByteArray()), HASH_LEN);
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static void writeCanonical(DataOutputStream out, Tag tag) throws IOException {
        out.writeByte(tag.getId());
        if (tag instanceof CompoundTag c) {
            var keys = new TreeSet<>(c.keySet());
            out.writeInt(keys.size());
            for (String k : keys) {
                out.writeUTF(k);
                Tag child = c.get(k);
                if (child != null) writeCanonical(out, child);
            }
        } else if (tag instanceof ListTag l) {
            out.writeInt(l.size());
            for (Tag el : l) writeCanonical(out, el);
        } else if (tag instanceof StringTag s) {
            out.writeUTF(s.value());
        } else if (tag instanceof ByteTag b) {
            out.writeByte(b.byteValue());
        } else if (tag instanceof ShortTag s) {
            out.writeShort(s.shortValue());
        } else if (tag instanceof IntTag i) {
            out.writeInt(i.intValue());
        } else if (tag instanceof LongTag l) {
            out.writeLong(l.longValue());
        } else if (tag instanceof FloatTag f) {
            out.writeInt(Float.floatToIntBits(f.floatValue()));
        } else if (tag instanceof DoubleTag d) {
            out.writeLong(Double.doubleToLongBits(d.doubleValue()));
        } else if (tag instanceof ByteArrayTag ba) {
            byte[] arr = ba.getAsByteArray();
            out.writeInt(arr.length);
            out.write(arr);
        } else if (tag instanceof IntArrayTag ia) {
            int[] arr = ia.getAsIntArray();
            out.writeInt(arr.length);
            for (int v : arr) out.writeInt(v);
        } else if (tag instanceof LongArrayTag la) {
            long[] arr = la.getAsLongArray();
            out.writeInt(arr.length);
            for (long v : arr) out.writeLong(v);
        } else {
            out.writeUTF(tag.toString());
        }
    }
}
