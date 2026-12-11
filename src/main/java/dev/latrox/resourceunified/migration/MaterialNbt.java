package dev.latrox.resourceunified.migration;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.latrox.resourceunified.pack.PackConfig;
import java.math.BigInteger;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.SimpleBitStorage;

/** Translates typed material identities in one saved NBT document. Call only on a staging copy. */
public final class MaterialNbt {
    private static final String OWN = "resourceunified:";
    private static final Set<String> TEXT = Set.of("minecraft:custom_name", "minecraft:item_name",
        "minecraft:lore", "minecraft:custom_data", "minecraft:written_book_content",
        "minecraft:writable_book_content", "CustomName", "custom_name", "front_text", "back_text",
        "LastOutput", "Command", "messages", "filtered_messages", "pages", "display", "text", "label", "title",
        "note", "name", "Name", "description", "author", "comment", "caption", "translation_key");
    private static final Set<String> ID_FIELDS = Set.of("id", "item", "Item", "item_id", "block", "block_id",
        "resource", "target_stack", "tag", "blockState", "BlockState");
    private static final Set<String> VANILLA_CONTAINERS = Set.of("minecraft:chest", "minecraft:trapped_chest",
        "minecraft:barrel", "minecraft:shulker_box", "minecraft:dispenser", "minecraft:dropper", "minecraft:crafter",
        "minecraft:chiseled_bookshelf", "minecraft:brewing_stand", "minecraft:hopper", "minecraft:furnace",
        "minecraft:blast_furnace", "minecraft:smoker", "minecraft:campfire");
    private static final Set<String> MEKANISM_ITEM_FILTERS = Set.of("sorter_itemstack_filter", "miner_itemstack_filter", "qio_itemstack_filter");
    private static final Set<String> MATERIAL_PAYLOADS = Set.of("neoforge:attachments", "attachments", "Items", "Inventory",
        "EnderItems", "equipment", "inventory", "buffer", "contents", "stacks", "storage", "items", "slots",
        "blocks", "block_states", "item_types", "block_types", "filter", "filters");
    private static final Set<String> EQUIPMENT = Set.of("mainhand", "offhand", "head", "chest", "legs",
        "feet", "body", "saddle");
    private static final Set<String> VANILLA_SLOT_KEYS = Set.of("Slot", "id", "count", "components", "tag", "Count");
    private static final List<String> PARTS = List.of("up", "down", "north", "south", "west", "east", "cable");
    private final Map<String, String> items;
    private final Map<String, String> blocks;
    private final boolean remove;
    private final Set<String> retiring;
    private final Map<String,Map<String,String>> itemComponents;

    record ItemRules(Map<String,String> ids, Map<String,Map<String,String>> components) {}
    private final Set<Tag> deferred = Collections.newSetFromMap(new IdentityHashMap<>());
    private int changes;

    private MaterialNbt(ItemRules itemRules, Map<String, String> blocks, boolean remove, Set<String> retiring) {
        this.retiring = retiring;
        this.items = itemRules.ids();
        this.itemComponents = itemRules.components();
        this.blocks = blocks;
        this.remove = remove;
    }

    /** Throws if an unresolved material in a storage record could be lost by its next decoder. */
    public static boolean rewrite(CompoundTag root, Map<String, String> items, Map<String, String> blocks, boolean remove) {
        return rewrite(root, items, blocks, remove, Set.of());
    }

    static boolean rewrite(CompoundTag root, Map<String, String> items, Map<String, String> blocks, boolean remove, Set<String> retiring) {
        return rewrite(root, new ItemRules(items, Map.of()), blocks, remove, retiring);
    }

    static boolean rewrite(CompoundTag root, ItemRules items, Map<String,String> blocks, boolean remove, Set<String> retiring) {
        var visitor = new MaterialNbt(items, blocks, remove, retiring);
        visitor.document(root);
        return visitor.changes != 0;
    }

    static boolean rewriteQioLookup(CompoundTag root, ItemRules items, Map<String,String> blocks, boolean remove, Set<String> retiring) {
        var visitor = new MaterialNbt(items, blocks, remove, retiring);
        return SavedQioMaterials.visit(root, visitor::stack);
    }

    private void document(CompoundTag root) {
        chunk(root);
        child(root, "Level", this::chunk);
        child(root, "Data", data -> child(data, "Player", this::entity));
        if (root.contains("Inventory") || root.contains("EnderItems") || root.contains("Pos") || root.contains("equipment")) {
            entity(root);
        }
        if (SavedMaterialStacks.isCorpseDeath(root)) {
            corpseDeath(root);
        }
        // Lootr section files store a top-level ListTag under "data" with per-player inventories.
        if (root.get("data") instanceof ListTag dataList) {
            for (int i = 0; i < dataList.size(); i++) {
                if (dataList.get(i) instanceof CompoundTag store
                        && store.contains("info") && store.contains("inventories")) {
                    child(store, "inventories", inventories -> {
                        for (String playerUuid : inventories.keySet()) {
                            stacks(inventories, playerUuid);
                        }
                    });
                }
            }
        }
        // Saved structure templates use palette indices in blocks[].state, including multi-palette templates.
        if (root.contains("size") && root.contains("blocks")) {
            each(root, "palette", this::state);
            for (Tag palette : root.getListOrEmpty("palettes")) {
                if (palette instanceof ListTag states) for (Tag state : states) {
                    if (state instanceof CompoundTag value) state(value);
                }
            }
            each(root, "blocks", entry -> child(entry, "nbt", this::blockEntity));
            each(root, "entities", entry -> child(entry, "nbt", this::entity));
        }
        child(root, "data", data -> {
            for (String storage : data.keySet()) {
                if (isUuid(storage)) {
                    Tag entry = data.get(storage);
                    if (entry instanceof CompoundTag disk && disk.getStringOr("type", "").equals("refinedstorage:item")) {
                        disk(disk);
                    } else if (entry instanceof ListTag slots) {
                        for (Tag slotTag : slots) {
                            if (slotTag instanceof CompoundTag slot) {
                                SavedMachineMaterials.visitMekanismStored(slot, this::stack);
                            }
                        }
                    }
                }
            }
            if (data.contains("Ender")) SavedDrawerAndBackpackMaterials.visitEnderData(data, this::stack);
            if (data.contains("backpackContents")) SavedDrawerAndBackpackMaterials.visitBackpackData(data, this::stack, this::typedEntity);
            if (data.contains("storageContents") || data.contains("additionalBeData")) {
                SavedDrawerAndBackpackMaterials.visitSophisticatedStorageContents(data, this::stack, this::typedEntity);
                child(data, "additionalBeData", extra -> {
                    for (String uuid : extra.keySet()) {
                        child(extra, uuid, beData -> {
                            child(beData, "materials", this::rewriteBlockValueMap);
                            child(beData, "remainingParts", this::rewriteBlockCountMap);
                        });
                    }
                });
            }
            if (data.contains("groups")) SavedDrawerAndBackpackMaterials.visitSophisticatedLinkedGroups(data, this::stack, this::typedEntity);
            if (data.contains("playerTemplates") || data.contains("playerNamedTemplates")) {
                SavedDrawerAndBackpackMaterials.visitSophisticatedSettingsTemplates(data, this::stack, this::typedEntity);
            }
            if (data.contains("backpackTemplates")) {
                SavedDrawerAndBackpackMaterials.visitBackpackTemplates(data, this::stack, this::typedEntity);
            }
            if (data.contains("freq_list")) SavedDrawerAndBackpackMaterials.visitMekanismInventoryFrequencyData(data, this::stack);
            if (data.contains("datas")
                    || (data.get("contents") instanceof CompoundTag dankContents
                        && (dankContents.contains("Items") || dankContents.contains("GhostItems")))) {
                SavedDrawerAndBackpackMaterials.visitDankData(data, this::stack);
            }
            if (data.contains("EntityDrops")) bestiaryObservedDrops(data);
            if (data.contains("Entities")) bestiaryLootCache(data);
            if (data.contains("Entries")) bestiaryMonsterEntries(data);
            if (data.get("inventory") instanceof CompoundTag omniInv
                    && (omniInv.contains("entries") || omniInv.contains("error_entries"))) {
                aeOmniCellList(omniInv, "entries");
                aeOmniCellList(omniInv, "error_entries");
            }
            child(data, "unified_storage", this::beyondDimensionsStorage);
            child(data, "undolist", map -> {
                for (String uuid : map.keySet()) {
                    each(map, uuid, statePos -> child(statePos, "blockstate", this::state));
                }
            });
            child(data, "copypaste", map -> {
                for (String uuid : map.keySet()) {
                    child(map, uuid, packed -> each(packed, "blockstatemap", this::state));
                }
            });
            child(data, "temaptag", map -> {
                for (String uuid : map.keySet()) {
                    each(map, uuid, tagPos -> {
                        child(tagPos, "tedata", this::blockEntity);
                        child(tagPos, "blocktag", this::blockEntity);
                    });
                }
            });
            each(data, "Mailboxes", mailbox -> stacks(mailbox, "Queue"));
        });
        remaining(root, "$", "", false);
    }

    private void chunk(CompoundTag root) {
        var marks = pendingWrites(root);
        int before = changes;
        each(root, "sections", section -> child(section, "block_states", states ->
            section(states, "palette", "data", false, marks.getOrDefault(section.getIntOr("Y", 0), Map.of()))));
        each(root, "Sections", section -> section(section, "Palette", "BlockStates", true, Map.of()));
        if (changes != before) invalidateLighting(root);
        each(root, "block_entities", this::blockEntity);
        each(root, "TileEntities", this::blockEntity);
        each(root, "Entities", this::entity);
        each(root, "entities", this::entity);
        each(root, "block_ticks", tick -> replace(tick, "i", blocks));
        each(root, "TileTicks", tick -> replace(tick, "i", blocks));
    }

    /** Light is derived from the surrounding terrain. Preserve other section data and auxiliary light sources. */
    public static boolean invalidateLighting(CompoundTag root) {
        boolean present = invalidateLightingOn(root);
        if (root.get("Level") instanceof CompoundTag level) {
            present |= invalidateLightingOn(level);
        }
        return present;
    }

    private static boolean invalidateLightingOn(CompoundTag container) {
        boolean present = container.contains("isLightOn");
        container.remove("isLightOn");
        for (String sections : List.of("sections", "Sections")) {
            for (Tag entry : container.getListOrEmpty(sections)) {
                if (entry instanceof CompoundTag section) {
                    present |= section.contains("BlockLight") || section.contains("SkyLight");
                    section.remove("BlockLight");
                    section.remove("SkyLight");
                }
            }
        }
        return present;
    }

    private Map<Integer, Map<Integer, CompoundTag>> pendingWrites(CompoundTag root) {
        String key = "resourceunified:pending_ore_writes";
        var attachments = root.getCompoundOrEmpty("neoforge:attachments");
        if (!attachments.contains(key)) return Map.of();
        var pending = attachments.getCompound(key).orElseThrow(() -> bad("malformed pending ore attachment"));
        var writes = pending.getList("writes").orElseThrow(() -> bad("missing pending ore writes"));
        if (!pending.keySet().equals(Set.of("writes"))) throw bad("unknown pending ore attachment format");
        Map<Integer, Map<Integer, CompoundTag>> sections = new HashMap<>();
        var iterator = writes.iterator();
        while (iterator.hasNext()) {
            Tag entry = iterator.next();
            if (!(entry instanceof CompoundTag mark) || !mark.keySet().equals(Set.of("offset", "source", "target"))) {
                throw bad("invalid pending ore mark");
            }
            int offset = mark.getIntOr("offset", -1);
            var source = mark.getCompoundOrEmpty("source");
            var target = mark.getCompoundOrEmpty("target");
            if (offset < 0 || source.getStringOr("Name", "").isEmpty() || !owned(target.getStringOr("Name", ""))
                    || !Set.of("Name", "Properties").containsAll(source.keySet())
                    || !Set.of("Name", "Properties").containsAll(target.keySet())) throw bad("unrecognized pending ore states");
            // Older versions queued canonical ores even for a material specific to one mod.
            // Dropping that deferred write lets the ordinary section mapping keep the native block.
            String priorTarget = target.getStringOr("Name", "");
            if (!remove && blocks.containsKey(priorTarget) && !owned(blocks.get(priorTarget))) {
                iterator.remove();
                changes++;
                continue;
            }
            if (ProviderRetirement.belongs(source.getStringOr("Name", ""), retiring)) {
                if (!target.getStringOr("Name", "").equals(blocks.get(source.getStringOr("Name", ""))))
                    throw bad("pending terrain target conflicts with retired material mapping");
                iterator.remove();
                changes++;
                continue;
            }
            if (!remove) {
                int bottomSection = root.getInt("yPos").orElseThrow(() -> bad("pending ore coordinates require yPos"));
                int sectionY = Math.addExact(bottomSection, offset >>> 12);
                if (sections.computeIfAbsent(sectionY, ignored -> new HashMap<>()).put(offset & 4095, source) != null) {
                    throw bad("duplicate pending ore offset " + offset);
                }
            }
        }
        if (remove || writes.isEmpty()) {
            attachments.remove(key);
            if (attachments.isEmpty()) root.remove("neoforge:attachments");
            changes++;
        } else {
            // The core compares these original states at the LIGHT generation step.
            deferred.add(pending);
        }
        return sections;
    }

    private void section(CompoundTag storage, String paletteKey, String bitsKey, boolean legacy,
                         Map<Integer, CompoundTag> marks) {
        ListTag original = storage.getListOrEmpty(paletteKey);
        boolean anyChange = false;
        for (Tag value : original) {
            if (!(value instanceof CompoundTag state)) throw bad("invalid section palette");
            if (target(state.getStringOr("Name", ""), blocks) != null) {
                anyChange = true;
            }
        }
        if (!anyChange) return;
        int before = changes;
        var translated = new ListTag();
        for (Tag value : original) {
            var copy = ((CompoundTag) value).copy();
            state(copy);
            translated.add(copy);
        }
        if (changes == before) return;

        int oldBits = sectionBits(original.size());
        long[] source = storage.getLongArray(bitsKey).orElseGet(() -> new long[0]);
        // 1.16 changed BlockStates packing. The lengths distinguish old dense and current padded entries.
        // Pre-1.18 1-entry sections could serialize 256 zero longs at 4 bits instead of omitting BlockStates.
        boolean dense = legacy && oldBits != 0 && 64 % oldBits != 0 && source.length == 64 * oldBits;
        boolean legacySingleEntryArray = legacy && oldBits == 0 && source.length == 256;
        int expected = oldBits == 0 ? (legacySingleEntryArray ? 256 : 0)
            : dense ? 64 * oldBits : Math.ceilDiv(4096, 64 / oldBits);
        if (source.length != expected) throw bad("incorrect block state array length");
        var old = dense || oldBits == 0 ? null : new SimpleBitStorage(oldBits, 4096, source);
        int[] positions = new int[4096];
        boolean[] useTarget = new boolean[original.size()];
        boolean[] keepSource = new boolean[original.size()];
        for (int position = 0; position < positions.length; position++) {
            int index = dense ? readDense(source, oldBits, position) : old == null ? 0 : old.get(position);
            if (index >= original.size()) throw bad("out-of-range palette index at section offset " + position);
            var mark = marks.get(position);
            if (mark != null && mark.equals(original.get(index))) {
                positions[position] = ~index;
                keepSource[index] = true;
            } else {
                positions[position] = index;
                useTarget[index] = true;
            }
        }

        // Stable first occurrence keeps the original order wherever possible. Distinct states include their properties.
        var palette = new ListTag();
        var indices = new LinkedHashMap<Tag, Integer>();
        int[] targetIndex = new int[original.size()];
        int[] sourceIndex = new int[original.size()];
        for (int i = 0; i < original.size(); i++) {
            if (useTarget[i] || marks.isEmpty()) targetIndex[i] = indexOf(translated.get(i), indices, palette);
            if (keepSource[i]) {
                sourceIndex[i] = indexOf(original.get(i), indices, palette);
                deferred.add(palette.get(sourceIndex[i]));
            }
        }
        // If every changed cell is deferred, even the old light cache is still valid.
        boolean samePositions = true;
        for (int position = 0; position < positions.length; position++) {
            int index = positions[position];
            int oldIndex = index < 0 ? ~index : index;
            positions[position] = index < 0 ? sourceIndex[oldIndex] : targetIndex[oldIndex];
            samePositions &= oldIndex == positions[position];
        }
        if (samePositions && original.equals(palette)) {
            for (int i = 0; i < original.size(); i++) if (keepSource[i]) deferred.add(original.get(i));
            changes = before;
            return;
        }
        int newBits = sectionBits(palette.size());
        if (legacy && oldBits != 0 && 64 % oldBits == 0 && newBits > 0 && 64 % newBits != 0) {
            throw bad("ambiguous legacy section packing; upgrade the source world first");
        }
        storage.put(paletteKey, palette);
        if (newBits == 0) {
            if (legacy) {
                storage.putLongArray(bitsKey, new long[256]);
            } else {
                storage.remove(bitsKey);
            }
            return;
        }
        var packed = dense ? null : new SimpleBitStorage(newBits, 4096);
        long[] compact = dense ? new long[64 * newBits] : null;
        for (int position = 0; position < positions.length; position++) {
            if (dense) writeDense(compact, newBits, position, positions[position]);
            else packed.set(position, positions[position]);
        }
        storage.putLongArray(bitsKey, dense ? compact : packed.getRaw());
    }

    private static int indexOf(Tag state, Map<Tag, Integer> indices, ListTag palette) {
        Integer existing = indices.putIfAbsent(state, palette.size());
        if (existing != null) return existing;
        palette.add(state);
        return palette.size() - 1;
    }

    private static int sectionBits(int entries) {
        return entries == 1 ? 0 : Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(entries - 1));
    }

    private static int readDense(long[] data, int bits, int position) {
        int start = position * bits;
        int offset = start & 63;
        long value = data[start >>> 6] >>> offset;
        if (offset + bits > 64) value |= data[(start >>> 6) + 1] << (64 - offset);
        return (int) (value & ((1L << bits) - 1));
    }

    private static void writeDense(long[] data, int bits, int position, int index) {
        int start = position * bits;
        int offset = start & 63;
        data[start >>> 6] |= (long) index << offset;
        if (offset + bits > 64) data[(start >>> 6) + 1] |= (long) index >>> (64 - offset);
    }

    private void state(CompoundTag state) {
        String target = replace(state, "Name", blocks);
        if (target == null || !state.contains("Properties")) return;
        var definition = BuiltInRegistries.BLOCK.getOptional(Identifier.parse(target)).orElseThrow(
            () -> bad("unavailable block state " + target)).getStateDefinition();
        var properties = state.getCompound("Properties").orElseThrow(() -> bad("malformed Properties for " + target));
        for (String key : properties.keySet()) {
            var property = definition.getProperty(key);
            if (property == null || property.getValue(properties.getStringOr(key, "")).isEmpty()) {
                throw bad("target " + target + " cannot retain block property " + key + "=" + properties.get(key));
            }
        }
    }

    private void entity(CompoundTag node) {
        typedEntity("", node);
    }

    private void typedEntity(String fallbackType, CompoundTag node) {
        String id = node.getStringOr("id", "");
        if (id.isEmpty() && fallbackType != null) id = fallbackType;
        for (String field : List.of("Inventory", "EnderItems", "ArmorItems", "HandItems")) stacks(node, field);
        child(node, "equipment", this::equipment);
        child(node, "RootVehicle", root -> child(root, "Entity", this::entity));
        each(node, "Passengers", this::entity);
        child(node, "ShoulderEntityLeft", this::entity);
        child(node, "ShoulderEntityRight", this::entity);
        child(node, "storageHolder", holder -> stackField(holder, "storageItem"));
        child(node, "neoforge:attachments", attachments -> {
            child(attachments, "sophisticatedstorageinmotion:storage_item", att -> stackField(att, "storage_item"));
            child(attachments, "curios:inventory", this::curiosInventory);
            child(attachments, "travelersbackpack:travelers_backpack", att -> stackField(att, "Backpack"));
        });
        if ("corpse:corpse".equals(id)
                || (node.get("Death") instanceof CompoundTag death && SavedMaterialStacks.isCorpseDeath(death))) {
            child(node, "Death", this::corpseDeath);
            return;
        }
        if ("mekanism:robit".equals(id)) {
            each(node, "items", slot ->
                child(slot, "stored", stored -> SavedMachineMaterials.visitMekanismStored(stored, this::stack)));
            return;
        }
        if (!id.startsWith("minecraft:")) return;
        stacks(node, "Items");
        for (String key : List.of("SaddleItem", "ArmorItem", "DecorItem", "body_armor_item", "saddle")) stackField(node, key);
        switch (id) {
            case "minecraft:item", "minecraft:item_frame", "minecraft:glow_item_frame" -> stackField(node, "Item");
            case "minecraft:item_display", "minecraft:arrow", "minecraft:spectral_arrow", "minecraft:trident",
                "minecraft:potion", "minecraft:splash_potion", "minecraft:lingering_potion",
                "minecraft:egg", "minecraft:snowball", "minecraft:ender_pearl", "minecraft:eye_of_ender",
                "minecraft:experience_bottle", "minecraft:wind_charge" -> stackField(node, "item");
            case "minecraft:block_display" -> child(node, "block_state", this::state);
            case "minecraft:minecart", "minecraft:chest_minecart", "minecraft:hopper_minecart",
                "minecraft:furnace_minecart", "minecraft:tnt_minecart", "minecraft:spawner_minecart",
                "minecraft:command_block_minecart" -> child(node, "DisplayState", this::state);
            case "minecraft:falling_block" -> {
                child(node, "BlockState", this::state);
                child(node, "TileEntityData", this::blockEntity);
            }
            case "minecraft:enderman" -> child(node, "carriedBlockState", this::state);
            case "minecraft:villager", "minecraft:wandering_trader" -> child(node, "Offers", offers ->
                each(offers, "Recipes", trade -> {
                    for (String field : List.of("buy", "buyB", "sell")) stackField(trade, field);
                }));
            default -> { }
        }
    }

    private void equipment(CompoundTag equipment) {
        for (String key : EQUIPMENT) stackField(equipment, key);
    }

    private void blockEntity(CompoundTag node) {
        String id = node.getStringOr("id", "");
        if (SavedMaterialStacks.visitModChestSlots(node, this::stack, this::typedEntity)) {
            if (id.startsWith("sophisticatedstorage:")) {
                child(node, "materials", this::rewriteBlockValueMap);
                child(node, "remainingParts", this::rewriteBlockCountMap);
            }
            child(node, "components", c -> components(c, id));
            return;
        }
        boolean machine = SavedMachineMaterials.supports(node);
        if (machine) SavedMachineMaterials.visit(node, this::stack);
        if (id.startsWith("minecraft:")) {
            if (!machine && VANILLA_CONTAINERS.contains(id)) stacks(node, "Items");
            switch (id) {
                case "minecraft:decorated_pot", "minecraft:brushable_block" -> stackField(node, "item");
                case "minecraft:jukebox" -> stackField(node, "RecordItem");
                case "minecraft:lectern" -> stackField(node, "Book");
                case "minecraft:piston" -> child(node, "blockState", this::state);
                case "minecraft:jigsaw" -> jigsawFinalState(node);
                case "minecraft:mob_spawner" -> {
                    child(node, "SpawnData", spawn -> child(spawn, "entity", this::entity));
                    each(node, "SpawnPotentials", entry -> child(entry, "data", spawn -> child(spawn, "entity", this::entity)));
                }
                default -> { }
            }
        } else if (id.startsWith("ae2:") || id.startsWith("extendedae:")) {
            aeNode(node);
            if (id.equals("ae2:cable_bus")) {
                for (String side : PARTS) child(node, side, this::aeNode);
                for (String facade : List.of("facadeUp", "facadeDown", "facadeNorth", "facadeSouth", "facadeWest", "facadeEast")) {
                    child(node, facade, this::state);
                }
            }
        } else if (id.startsWith("refinedstorage:") || id.startsWith("extrastorage:")) {
            for (String field : List.of(
                    "inv", "upgr", "patterns", "matrix",
                    "pattern_input", "pattern_output", "stonecutter_input", "smithing_input", "crafting_input",
                    "nc", "sc", "fsc")) {
                slots(node, field);
            }
            for (String field : List.of("rf", "ei", "processing_input", "processing_output")) {
                each(node, field, entry -> child(entry, "resource", this::rsAmount));
            }
            rsTrackedResources(node);
            each(node, "tasks", this::rsTask);
        } else if (id.equals("pipez:item_pipe") || id.equals("pipez:universal_pipe")) {
            stacks(node, "Upgrades");
        } else if (isMekanismNamespace(id)) {
            mekanismFilters(node, "filters");
            child(node, "single_item", res -> SavedMachineMaterials.visitMekanismResource(res, this::stack));
            if (node.contains("replace_target")) {
                mekanismBareItemField(node, "replace_target", "Mekanism Digital Miner replace_target");
            }
            // Mekanism's typed item container slots store LargeResourceStack<ItemResource>, optional lock_type,
            // in-transit transporter items, and optional Digital Miner overflow lists.
            if (!machine) {
                each(node, "items", slot -> {
                    child(slot, "stored", stored -> SavedMachineMaterials.visitMekanismStored(stored, this::stack));
                    child(slot, "lock_type", lockType -> SavedMachineMaterials.visitMekanismResource(lockType, this::stack));
                    child(slot, "item", transit -> SavedMachineMaterials.visitMekanismStored(transit, this::stack));
                });
                if (node.get("overflow") instanceof ListTag overflow) {
                    SavedMachineMaterials.visitMekanismOverflowComponent(overflow, this::stack);
                }
            }
        } else if (id.equals("modularrouters:modular_router")) {
            for (String key : List.of("Buffer", "Modules", "Upgrades")) {
                child(node, key, handler -> stacks(handler, "Items"));
                each(node, key, entry -> {
                    if (entry.contains("id")) stack(entry);
                    else stackField(entry, "item");
                });
            }
        } else if (id.equals("laserio:lasernode")) {
            for (String key : node.keySet()) if (key.startsWith("inv") || key.equals("Inventory")) {
                each(node, key, entry -> {
                    if (entry.contains("id")) stack(entry);
                    else stackField(entry, "item");
                });
            }
        } else if (id.startsWith("trashcans:")) {
            for (String key : node.keySet()) {
                if (key.matches("itemFilter[0-9]+")) {
                    oversizedStackField(node, key);
                }
            }
            each(node, "deletedItems", stack -> SavedDrawerAndBackpackMaterials.visitOversizedStack(stack, this::stack));
            for (String key : List.of("liquidItem", "energyItem")) {
                oversizedStackField(node, key);
            }
        } else if (id.startsWith("framedblocks:")) {
            for (String camoKey : List.of("camo", "camo_two")) {
                child(node, camoKey, camo -> child(camo, "state", this::state));
            }
        } else if (!machine) {
            if (isStandardSlottedItems(node.get("Items"))) {
                stacks(node, "Items");
            }
            if (node.get("Inventory") instanceof CompoundTag inv && isStandardSlottedItems(inv.get("Items"))) {
                stacks(inv, "Items");
            }
        }
        child(node, "components", c -> components(c, id));
    }

    private void jigsawFinalState(CompoundTag node) {
        String expression = node.getStringOr("final_state", "");
        int end = 0;
        while (end < expression.length() && Identifier.isAllowedInIdentifier(expression.charAt(end))) end++;
        String to = target(expression.substring(0, end), blocks);
        if (to == null) return;
        String replacement = to + expression.substring(end);
        var reader = new StringReader(replacement);
        try {
            BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, reader, true);
        } catch (CommandSyntaxException ex) {
            throw bad("cannot retain jigsaw final_state " + expression + " on " + to + ": " + ex.getMessage());
        }
        if (reader.canRead()) throw bad("unexpected trailing data in jigsaw final_state " + expression);
        node.putString("final_state", replacement);
        changes++;
    }

    private void aeNode(CompoundTag node) {
        child(node, "inv", inv -> {
            for (String key : inv.keySet()) if (key.matches("item[0-9]+")) stackField(inv, key);
        });
        for (String field : List.of("cell", "patterns", "pattern", "upgrades")) stacks(node, field);
        for (String field : List.of("returnInv", "sendList", "config", "storage", "buffer", "stuff", "tank_in")) {
            each(node, field, this::aeKey);
        }
        for (String field : List.of("myPlan", "target")) stackField(node, field);
        child(node, "unlockStack", this::aeKey);
        child(node, "emptyKey", entry -> {
            if (entry.contains("#t")) aeKey(entry);
            else if (entry.contains("id")) {
                // ExtendedAE TileCaner writes emptyKey via AEKey.toTag (omitting #t).
                rewriteStackId(entry, "id");
                child(entry, "components", c -> components(c, entry.getStringOr("id", "")));
            }
        });
        for (String key : node.keySet()) {
            if (key.matches("#ct[0-9]+")) child(node, key, ct -> stackField(ct, "myPlan"));
        }
    }

    private void stack(CompoundTag stack) {
        if (PortableMaterialStacks.decode(stack)) changes++;
        if (remove) {
            if (!stack.contains("tag") && !stack.contains("Count")
                    && SavedMaterialStacks.recoverUnreadableStack(stack)) changes++;
            if (SavedMaterialStacks.unwrapStackForRemoval(stack)) changes++;
        }
        rewriteStackId(stack, "id");
        child(stack, "components", c -> components(c, stack.getStringOr("id", "")));
        // ItemStack data written before components were introduced.
        child(stack, "tag", tag -> {
            child(tag, "BlockEntityTag", this::blockEntity);
            child(tag, "EntityTag", this::entity);
            stacks(tag, "Items");
            stacks(tag, "ChargedProjectiles");
        });
    }

    private void rewriteStackId(CompoundTag stack, String key) {
        String source = stack.getStringOr(key, "");
        var patch = dev.latrox.resourceunified.pack.PackConfig.isProtectedId(source) ? null : itemComponents.get(source);
        if (patch != null) {
            if (stack.contains("tag") || stack.contains("Count")) {
                throw bad("cannot attach modern components to pre-1.20.5 legacy stack " + source);
            }
            var components = stack.getCompoundOrEmpty("components");
            if (stack.contains("components") && !(stack.get("components") instanceof CompoundTag))
                throw bad("malformed components on " + source);
            // These native ingredient stacks default to 64. Digital keys encode quantities
            // separately; only a physical stack with an explicit count has a slot limit.
            if (stack.contains("count")) {
                int count = stack.getIntOr("count", -1);
                int limit = components.getIntOr("minecraft:max_stack_size", 64);
                if (components.contains("!minecraft:max_stack_size")
                        || count < 1 || limit < 1 || limit > 99 || count > limit)
                    throw bad("invalid stack capacity on " + source);
            }
            patch.forEach((type, value) -> {
                if (components.contains("!" + type) || components.contains(type)
                        && !value.equals(components.getStringOr(type, ""))) throw bad("conflicting " + type + " on " + source);
                components.putString(type, value);
            });
            stack.put("components", components);
        }
        replace(stack, key, items);
    }

    private CompoundTag typedStack(String source) {
        var stack = new CompoundTag();
        stack.putString("id", source);
        stack.putInt("count", 1);
        rewriteStackId(stack, "id");
        return stack;
    }

    private void stackField(CompoundTag parent, String key) {
        if (parent.get(key) instanceof StringTag string) {
            if (itemComponents.containsKey(string.value())) parent.put(key, typedStack(string.value()));
            else replace(parent, key, items);
        }
        else child(parent, key, this::stack);
    }

    private void stacks(CompoundTag parent, String key) {
        var list = parent.getListOrEmpty(key);
        for (int i = 0; i < list.size(); i++) {
            Tag value = list.get(i);
            if (value instanceof CompoundTag stack) {
                try { stack(stack); } catch (IllegalStateException error) { throw at(key + "[" + i + "]", error); }
            } else if (value instanceof StringTag string) {
                String target = target(string.value(), items);
                if (target != null) {
                    if (itemComponents.containsKey(string.value())) list.set(i, typedStack(string.value()));
                    else {
                        list.set(i, StringTag.valueOf(target));
                        changes++;
                    }
                }
            }
        }
    }

    private void slots(CompoundTag parent, String key) {
        each(parent, key, entry -> stackField(entry, "item"));
    }

    private void components(CompoundTag components, String itemId) {
        if (SavedAeMaterials.rewriteCell(components, itemId, this::stack)) changes++;
        for (String key : components.keySet()) {
            switch (key) {
                case "minecraft:item_model" -> {
                    String model = components.getStringOr(key, "");
                    if (ProviderRetirement.belongs(model, retiring)) replace(components, key, items);
                }
                case "minecraft:container", "ae2:upgrades", "ae2:exported_patterns", "ae2:crafting_inv",
                    "modularrouters:filter", "laserio:itemstack_handler",
                    "travelersbackpack:backpack_container", "travelersbackpack:upgrades",
                    "travelersbackpack:tools_container", "travelersbackpack:starter_upgrades" -> slots(components, key);
                case "travelersbackpack:slots" -> child(components, key,
                    tbSlots -> each(tbSlots, "memory", entry -> stackField(entry, "item")));
                case "dankstorage:total_selected" -> child(components, key, c -> oversizedStackField(c, "selected"));
                case "dankstorage:top_stack" -> child(components, key, c -> oversizedStackField(c, "stack"));
                case "buildinggadgets2:gadget_blockstate" -> child(components, key, this::state);
                case "framedblocks:camo_list" -> each(components, key, camo -> child(camo, "state", this::state));
                case "minecraft:bundle_contents", "minecraft:charged_projectiles" -> stacks(components, key);
                case "minecraft:use_remainder" -> stackField(components, key);
                case "minecraft:block_entity_data" -> child(components, key, this::blockEntity);
                case "minecraft:entity_data", "minecraft:bucket_entity_data" -> child(components, key, this::entity);
                case "ae2:exported_config_inv" -> each(components, key, this::aeKey);
                case "ae2:wrapped_stack" -> child(components, key, this::aeKey);
                case "ae2:encoded_processing_pattern" -> child(components, key, pattern -> {
                    each(pattern, "sparseInputs", this::aeKey);
                    each(pattern, "sparseOutputs", this::aeKey);
                });
                case "ae2:encoded_crafting_pattern", "ae2:encoded_stonecutting_pattern",
                    "ae2:encoded_smithing_table_pattern" -> child(components, key, pattern -> {
                        stacks(pattern, "inputs");
                        for (String field : List.of("input", "output", "result", "template", "base", "addition", "resultItem")) {
                            stackField(pattern, field);
                        }
                        if (remove && owned(pattern.getStringOr("recipeId", ""))) {
                            throw bad("encoded pattern references removed recipe " + pattern.getStringOr("recipeId", ""));
                        }
                    });
                case "refinedstorage:crafting_pattern_state" -> child(components, key, state -> child(state, "input",
                    outer -> child(outer, "input", input -> stacks(input, "items"))));
                case "refinedstorage:processing_pattern_state" -> child(components, key, state -> {
                    each(state, "ingredients", opt -> child(opt, "input", ingredient -> child(ingredient, "input", this::rsAmount)));
                    each(state, "outputs", opt -> child(opt, "resource", this::rsAmount));
                });
                case "refinedstorage:smithing_table_pattern_state", "refinedstorage:stonecutter_pattern_state" ->
                    child(components, key, state -> {
                        for (String field : List.of("template", "base", "addition", "input", "selectedOutput")) {
                            child(state, field, this::rsItem);
                        }
                    });
                case "refinedstorage:regulator_upgrade_state" -> child(components, key, this::rsAmount);
                case "refinedstorage:configuration_card_state" -> child(components, key, state -> {
                    stacks(state, "upgrades");
                    child(state, "config", cfg -> {
                        for (String field : List.of("rf", "ei", "processing_input", "processing_output")) {
                            each(cfg, field, entry -> child(entry, "resource", this::rsAmount));
                        }
                    });
                });
                case "ae2:exported_upgrades" -> child(components, key, eu -> stacks(eu, "upgrades"));
                case "ae2importexportcard:filter_config" -> child(components, key, cfg -> each(cfg, "", this::aeKey));
                case "extendedae:tape_part_data" -> child(components, key, data -> child(data, "ctx", this::aeNode));
                case "extendedae:tape_tile_data" -> child(components, key, data -> {
                    replace(data, "block_id", blocks);
                    child(data, "state", this::state);
                    child(data, "ctx", ctx -> {
                        if (!ctx.contains("id")) {
                            String bid = data.getStringOr("id", "");
                            if (bid.startsWith("ae2:") || bid.startsWith("extendedae:")) {
                                aeNode(ctx);
                                if ("ae2:cable_bus".equals(bid)) {
                                    for (String side : PARTS) child(ctx, side, this::aeNode);
                                    for (String facade : List.of("facadeUp", "facadeDown", "facadeNorth", "facadeSouth", "facadeWest", "facadeEast")) {
                                        child(ctx, facade, this::state);
                                    }
                                }
                                child(ctx, "components", c -> components(c, bid));
                                return;
                            }
                        }
                        blockEntity(ctx);
                    });
                });
                case "ae2:facade_item" -> {
                    String val = components.getStringOr(key, "");
                    if (!val.isEmpty() && !"minecraft:air".equals(val) && itemComponents.containsKey(val)) {
                        throw bad("AE2 facade_item cannot represent required material component for " + val);
                    }
                    replace(components, key, items);
                }
                case "pipez:item" -> child(components, key, pipe -> each(pipe, "Filters", filter ->
                    child(filter, "Tag", selector -> {
                        if (selector.getStringOr("type", "").equals("SINGLE")) {
                            if (itemComponents.containsKey(selector.getStringOr("tag", "")))
                                throw bad("Pipez item ID selector cannot represent the required material component");
                            replace(selector, "tag", items);
                        }
                    })));
                case "enderio:item_filter", "enderio:limited_item_filter" -> child(components, key, filter -> stacks(filter, "items"));
                case "mekanism:filters" -> {
                    if (components.get(key) instanceof CompoundTag filterAware) {
                        mekanismFilters(filterAware, "filters");
                    } else {
                        mekanismFilters(components, key);
                    }
                }
                case "mekanism:items" -> child(components, key,
                    attached -> SavedMachineMaterials.visitMekanismItemsComponent(attached, this::stack));
                case "mekanism:lock" -> child(components, key,
                    lock -> SavedMachineMaterials.visitMekanismLockComponent(lock, this::stack));
                case "mekanism:qio_dashboard" -> child(components, key,
                    dashboard -> SavedMachineMaterials.visitMekanismDashboardComponent(dashboard, this::stack));
                case "mekanism:overflow" -> {
                    if (components.get(key) instanceof ListTag overflow) {
                        SavedMachineMaterials.visitMekanismOverflowComponent(overflow, this::stack);
                    }
                }
                case "mekanism:block_data" -> child(components, key, bd -> {
                    child(bd, "state", this::state);
                    child(bd, "block_entity_tag", this::blockEntity);
                });
                case "mekanism:formula" -> child(components, key, formula ->
                    each(formula, "items", res -> SavedMachineMaterials.visitMekanismResource(res, this::stack)));
                case "mekanism:item_target" -> child(components, key,
                    res -> SavedMachineMaterials.visitMekanismResource(res, this::stack));
                case "mekanism:replace_stack" ->
                    mekanismBareItemField(components, key, "Mekanism replace_stack component");
                case "mekanism:configuration_data" -> child(components, key, cfgCard -> child(cfgCard, "config", cfg -> {
                    mekanismFilters(cfg, "filters");
                    child(cfg, "single_item", res -> SavedMachineMaterials.visitMekanismResource(res, this::stack));
                    if (cfg.contains("replace_target")) {
                        mekanismBareItemField(cfg, "replace_target", "Mekanism configuration_data replace_target");
                    }
                }));
                case "functionalstorage:tile" -> child(components, key,
                    tile -> SavedDrawerAndBackpackMaterials.visitFunctionalStorageTile(tile, this::stack));
                case "storagedrawers:detached_drawer_content" -> child(components, key,
                    detached -> SavedDrawerAndBackpackMaterials.visitDetachedDrawer(detached, this::stack));
                case "storagedrawers:frame_data" -> child(components, key,
                    frameData -> SavedDrawerAndBackpackMaterials.visitStorageDrawersFrameData(frameData, this::stack));
                case "sophisticatedcore:cooking_inventory",
                     "sophisticatedcore:lenient_container",
                     "sophisticatedstorage:tank_upgrades",
                     "sophisticatedstorage:tank_containers" ->
                    each(components, key, slot -> stackField(slot, "item"));
                case "sophisticatedcore:filter_attributes",
                     "sophisticatedcore:input_filter_attributes",
                     "sophisticatedcore:fuel_filter_attributes",
                     "sophisticatedstorage:output_filter_attributes" ->
                    child(components, key, attr -> each(attr, "filter_items", slot -> stackField(slot, "item")));
                case "sophisticatedcore:alchemy_filter_attributes" ->
                    each(components, key, entry -> stackField(entry, "filter"));
                case "sophisticatedcore:render_data" -> child(components, key,
                    renderData -> SavedDrawerAndBackpackMaterials.visitSophisticatedRenderData(renderData, this::stack));
                case "sophisticatedcore:input_item",
                     "sophisticatedcore:result_item",
                     "sophisticatedstorageinmotion:storage_item" ->
                    stackField(components, key);
                case "sophisticatedstorage:barrel_materials" -> child(components, key, this::rewriteBlockValueMap);
                case "sophisticatedstorage:simple_material" -> replace(components, key, blocks);
                case "sophisticatedstorage:remaining_parts" -> child(components, key, this::rewriteBlockCountMap);
                default -> { }
            }
        }
    }

    private void corpseDeath(CompoundTag death) {
        for (String field : List.of("MainInventory", "ArmorInventory", "OffHandInventory", "Items")) {
            stacks(death, field);
        }
        each(death, "Equipment", entry -> {
            if (entry.contains("item")) stackField(entry, "item");
            else if (entry.contains("id")) stack(entry);
        });
    }

    private void curiosInventory(CompoundTag curiosInv) {
        each(curiosInv, "Curios", entry -> {
            if (entry.contains("StacksHandler")) {
                child(entry, "StacksHandler", this::curiosStacksHandler);
            } else if (entry.contains("Stacks") || entry.contains("Cosmetics") || entry.contains("invalidStacks")) {
                curiosStacksHandler(entry);
            } else {
                for (String slotType : entry.keySet()) {
                    child(entry, slotType, this::curiosStacksHandler);
                }
            }
        });
        stacks(curiosInv, "invalidStacks");
    }

    private void curiosStacksHandler(CompoundTag handler) {
        for (String section : List.of("Stacks", "Cosmetics")) {
            child(handler, section, inv -> each(inv, "Items", slot -> {
                if (slot.contains("Stack")) stackField(slot, "Stack");
                else if (slot.contains("item")) stackField(slot, "item");
                else if (slot.contains("id")) stack(slot);
            }));
        }
        stacks(handler, "invalidStacks");
    }

    private void oversizedStackField(CompoundTag parent, String key) {
        child(parent, key, stack -> SavedDrawerAndBackpackMaterials.visitOversizedStack(stack, this::stack));
    }

    static boolean isMekanismNamespace(String id) {
        return id.startsWith("mekanism:") || id.startsWith("mekanismgenerators:")
            || id.startsWith("mekanism_extras:") || id.startsWith("mekmm:");
    }

    static boolean isStandardSlottedItems(Tag value) {
        if (!(value instanceof ListTag list) || list.isEmpty()) return false;
        boolean anyStack = false;
        for (Tag element : list) {
            if (!(element instanceof CompoundTag entry)) return false;
            if (entry.isEmpty()) continue;
            if (!(entry.get("Slot") instanceof NumericTag) || !(entry.get("id") instanceof StringTag)) return false;
            if (!VANILLA_SLOT_KEYS.containsAll(entry.keySet())) return false;
            anyStack = true;
        }
        return anyStack;
    }

    private String bestiaryTarget(String id) {
        if (id.isEmpty() || PackConfig.isProtectedId(id)) return id;
        String to = items.get(id);
        if (to != null && (!remove || !owned(to))) return to;
        return unresolved(id) ? null : id;
    }

    private void bestiaryObservedDrops(CompoundTag data) {
        each(data, "EntityDrops", entityDrop -> {
            if (entityDrop.get("ItemDrops") instanceof ListTag drops) {
                var merged = new LinkedHashMap<String, CompoundTag>();
                var next = new ListTag();
                boolean changed = false;
                for (Tag value : drops) {
                    if (!(value instanceof CompoundTag entry) || !entry.contains("ItemId")) {
                        next.add(value);
                        continue;
                    }
                    String from = entry.getStringOr("ItemId", "");
                    String to = bestiaryTarget(from);
                    if (to == null) {
                        changed = true;
                        continue;
                    }
                    if (!to.equals(from)) {
                        entry.putString("ItemId", to);
                        changed = true;
                    }
                    var existing = merged.putIfAbsent(to, entry);
                    if (existing == null) {
                        next.add(entry);
                    } else {
                        long combined = (long) existing.getIntOr("Frequency", 0) + (long) entry.getIntOr("Frequency", 0);
                        existing.putInt("Frequency", combined > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) combined);
                        changed = true;
                    }
                }
                if (changed) {
                    entityDrop.put("ItemDrops", next);
                    changes++;
                }
            }
            child(entityDrop, "LastComputed", computed -> {
                if (!(computed.get("Items") instanceof ListTag computedItems)) return;
                var merged = new LinkedHashMap<String, CompoundTag>();
                var next = new ListTag();
                boolean changed = false;
                for (Tag value : computedItems) {
                    if (!(value instanceof CompoundTag entry) || !entry.contains("ItemId")) {
                        next.add(value);
                        continue;
                    }
                    String from = entry.getStringOr("ItemId", "");
                    String to = bestiaryTarget(from);
                    if (to == null) {
                        changed = true;
                        continue;
                    }
                    if (!to.equals(from)) {
                        entry.putString("ItemId", to);
                        changed = true;
                    }
                    var existing = merged.putIfAbsent(to, entry);
                    if (existing == null) {
                        next.add(entry);
                    } else {
                        float combined = Math.min(1.0f, existing.getFloatOr("Chance", 0f) + entry.getFloatOr("Chance", 0f));
                        existing.putFloat("Chance", combined);
                        changed = true;
                    }
                }
                if (changed) {
                    computed.put("Items", next);
                    changes++;
                }
            });
        });
    }

    private void bestiaryLootCache(CompoundTag data) {
        each(data, "Entities", entityEntry -> {
            if (!entityEntry.contains("EntityId") || !(entityEntry.get("Loot") instanceof ListTag loot)) return;
            var next = new ListTag();
            boolean changed = false;
            for (Tag value : loot) {
                if (!(value instanceof CompoundTag entry) || !entry.contains("ItemId")) {
                    next.add(value);
                    continue;
                }
                String from = entry.getStringOr("ItemId", "");
                String to = bestiaryTarget(from);
                if (to == null) {
                    changed = true;
                    continue;
                }
                if (!to.equals(from)) {
                    entry.putString("ItemId", to);
                    changed = true;
                }
                next.add(entry);
            }
            if (changed) {
                entityEntry.put("Loot", next);
                changes++;
            }
        });
    }

    private void bestiaryMonsterEntries(CompoundTag data) {
        each(data, "Entries", monster -> {
            if (!monster.contains("EntityId")) return;
            for (String listKey : List.of("TamingItems", "BreedingItems", "TradingItems")) {
                if (!(monster.get(listKey) instanceof ListTag list)) continue;
                var seen = new java.util.HashSet<String>();
                var next = new ListTag();
                boolean changed = false;
                for (Tag value : list) {
                    if (!(value instanceof CompoundTag entry) || !entry.contains("Item")) {
                        next.add(value);
                        continue;
                    }
                    String from = entry.getStringOr("Item", "");
                    String to = bestiaryTarget(from);
                    if (to == null) {
                        changed = true;
                        continue;
                    }
                    if (!to.equals(from)) {
                        entry.putString("Item", to);
                        changed = true;
                    }
                    if (seen.add(to)) next.add(entry);
                    else changed = true;
                }
                if (changed) {
                    monster.put(listKey, next);
                    changes++;
                }
            }
        });
    }

    private void aeOmniCellList(CompoundTag inv, String key) {
        int before = changes;
        each(inv, key, entry -> child(entry, "key", this::aeKey));
        if (before == changes) return;
        var entries = inv.getListOrEmpty(key);
        var seen = new LinkedHashMap<CompoundTag, CompoundTag>();
        var merged = new ListTag();
        for (Tag value : entries) {
            if (!(value instanceof CompoundTag entry)) continue;
            var keyTag = entry.getCompound("key").orElse(null);
            if (keyTag == null || !keyTag.getStringOr("#t", "").equals("ae2:i")) {
                merged.add(entry);
                continue;
            }
            var identity = keyTag.copy();
            if (!identity.contains("components")) identity.put("components", new CompoundTag());
            var first = seen.putIfAbsent(identity, entry);
            if (first == null) {
                merged.add(entry);
            } else {
                addOmniAmount(first, entry);
            }
        }
        if (merged.size() != entries.size()) inv.put(key, merged);
    }

    private static void addOmniAmount(CompoundTag first, CompoundTag second) {
        Tag left = first.get("amount");
        Tag right = second.get("amount");
        if (left instanceof ByteArrayTag leftBytes && right instanceof ByteArrayTag rightBytes) {
            BigInteger sum = new BigInteger(leftBytes.getAsByteArray()).add(new BigInteger(rightBytes.getAsByteArray()));
            first.putByteArray("amount", sum.toByteArray());
        } else {
            addAmount(first, "amount", amount(second, "amount"));
        }
    }

    private void beyondDimensionsStorage(CompoundTag storage) {
        int before = changes;
        each(storage, "stacks", entry -> child(entry, "key", key -> {
            if ("beyonddimensions:stack_type/item".equals(key.getStringOr("type", ""))) {
                rsItem(key);
            }
        }));
        if (before == changes) return;
        var entries = storage.getListOrEmpty("stacks");
        var seen = new LinkedHashMap<CompoundTag, CompoundTag>();
        var merged = new ListTag();
        for (Tag value : entries) {
            if (!(value instanceof CompoundTag entry)) continue;
            var keyTag = entry.getCompound("key").orElse(null);
            if (keyTag == null || !"beyonddimensions:stack_type/item".equals(keyTag.getStringOr("type", ""))) {
                merged.add(entry);
                continue;
            }
            var identity = keyTag.copy();
            if (!identity.contains("components")) identity.put("components", new CompoundTag());
            var first = seen.putIfAbsent(identity, entry);
            if (first == null) {
                merged.add(entry);
            } else {
                addAmount(first, "amount", amount(entry, "amount"));
            }
        }
        if (merged.size() != entries.size()) storage.put("stacks", merged);
    }

    private void mekanismFilters(CompoundTag parent, String key) {
        each(parent, key, filter -> {
            String type = filter.getStringOr("type", "");
            if (MEKANISM_ITEM_FILTERS.contains(type)) {
                stackField(filter, "target_stack");
            } else if ("oredictionificator_item_filter".equals(type)) {
                mekanismBareItemField(filter, "selected", "Mekanism Oredictionificator filter");
            }
            if (filter.contains("replace_target")) {
                mekanismBareItemField(filter, "replace_target", "Mekanism Digital Miner filter replace_target");
            }
        });
    }

    private void mekanismBareItemField(CompoundTag parent, String key, String context) {
        String value = parent.getStringOr(key, "");
        if (!value.isEmpty() && !"minecraft:air".equals(value) && itemComponents.containsKey(value)) {
            throw bad(context + " cannot represent required material component for " + value);
        }
        replace(parent, key, items);
    }

    private void aeKey(CompoundTag entry) {
        if (!entry.getStringOr("#t", "").equals("ae2:i")) return;
        rewriteStackId(entry, "id");
        child(entry, "components", c -> components(c, entry.getStringOr("id", "")));
    }

    private void rsAmount(CompoundTag amount) {
        child(amount, "resource", this::rsTypedResource);
    }

    private void rsTypedResource(CompoundTag resource) {
        if (resource.getStringOr("type", "").equals("refinedstorage:item")) rsItem(resource);
    }

    private void rsTrackedResources(CompoundTag node) {
        int before = changes;
        each(node, "tr", entry -> child(entry, "resource", this::rsTypedResource));
        if (before == changes) return;
        var list = node.getListOrEmpty("tr");
        var seen = new LinkedHashMap<CompoundTag, CompoundTag>();
        var merged = new ListTag();
        for (Tag value : list) {
            if (!(value instanceof CompoundTag entry)) continue;
            var key = entry.getCompoundOrEmpty("resource").copy();
            if (!key.contains("components")) key.put("components", new CompoundTag());
            var first = seen.putIfAbsent(key, entry);
            if (first == null) merged.add(entry);
            else if (entry.getLongOr("at", 0L) >= first.getLongOr("at", 0L)) {
                first.putString("by", entry.getStringOr("by", ""));
                first.putLong("at", entry.getLongOr("at", 0L));
            }
        }
        if (merged.size() != list.size()) node.put("tr", merged);
    }

    private void rsTask(CompoundTag task) {
        child(task, "resource", this::rsTypedResource);
        for (String field : List.of("initialRequirements", "internalStorage")) {
            each(task, field, this::rsAmount);
        }
        each(task, "patterns", entry -> {
            child(entry, "pattern", this::rsTaskPattern);
            child(entry, "snapshot", this::rsPatternSnapshot);
        });
        each(task, "completedPatterns", this::rsPatternSnapshot);
    }

    private void rsTaskPattern(CompoundTag pattern) {
        each(pattern, "ingredients", ing -> each(ing, "inputs", this::rsTypedResource));
        for (String field : List.of("outputs", "byproducts")) {
            each(pattern, field, this::rsAmount);
        }
    }

    private void rsPatternSnapshot(CompoundTag snap) {
        child(snap, "pattern", this::rsTaskPattern);
        each(snap, "ingredients", ing -> {
            int before = changes;
            each(ing, "possibilities", poss -> child(poss, "resource", this::rsTypedResource));
            if (before == changes) return;
            var list = ing.getListOrEmpty("possibilities");
            var seen = new LinkedHashMap<CompoundTag, CompoundTag>();
            var merged = new ListTag();
            for (Tag value : list) {
                if (!(value instanceof CompoundTag entry)) continue;
                var key = entry.getCompoundOrEmpty("resource").copy();
                if (!key.contains("components")) key.put("components", new CompoundTag());
                var first = seen.putIfAbsent(key, entry);
                if (first == null) merged.add(entry);
                else addAmount(first, "available", amount(entry, "available"));
            }
            if (merged.size() != list.size()) ing.put("possibilities", merged);
        });
        child(snap, "externalPattern", ext -> {
            for (String field : List.of("expectedOutputs", "simulatedIterationInputs")) {
                each(ext, field, this::rsAmount);
            }
            child(ext, "lastSinkDetails", details -> stackField(details, "stack"));
        });
    }

    private void rewriteBlockValueMap(CompoundTag map) {
        for (String partKey : List.copyOf(map.keySet())) {
            replace(map, partKey, blocks);
        }
    }

    private void rewriteBlockCountMap(CompoundTag map) {
        for (String blockId : List.copyOf(map.keySet())) {
            String to = target(blockId, blocks);
            if (to == null) continue;
            Tag raw = map.get(blockId);
            if (!(raw instanceof NumericTag num)) {
                throw bad("malformed block part count for " + blockId);
            }
            int count = num.intValue();
            map.remove(blockId);
            if (map.get(to) instanceof NumericTag existing) {
                long combined = (long) existing.intValue() + (long) count;
                map.putInt(to, combined > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) combined);
            } else {
                map.putInt(to, count);
            }
            changes++;
        }
    }

    private void rsItem(CompoundTag resource) {
        rewriteStackId(resource, "item");
        child(resource, "components", c -> components(c, resource.getStringOr("item", "")));
    }

    private void disk(CompoundTag disk) {
        int before = changes;
        each(disk, "resources", entry -> child(entry, "resource", this::rsItem));
        if (before == changes) return;
        var entries = disk.getListOrEmpty("resources");
        var seen = new LinkedHashMap<CompoundTag, CompoundTag>();
        var merged = new ListTag();
        long total = 0;
        for (Tag value : entries) {
            if (!(value instanceof CompoundTag entry)) throw bad("malformed disk entry");
            var identity = entry.getCompound("resource").orElseThrow(() -> bad("missing disk resource")).copy();
            if (!identity.contains("components")) identity.put("components", new CompoundTag());
            long count = amount(entry, "amount");
            total = sum(total, count);
            var first = seen.putIfAbsent(identity, entry);
            if (first == null) merged.add(entry);
            else {
                if (!Set.of("resource", "amount", "changed").containsAll(entry.keySet())
                        || !Set.of("resource", "amount", "changed").containsAll(first.keySet())) {
                    throw bad("unrecognized metadata on colliding disk entries " + identity);
                }
                addAmount(first, "amount", count);
                var latest = entry.getCompound("changed");
                if (latest.isPresent() && latest.get().getLongOr("at", 0) >= first.getCompoundOrEmpty("changed").getLongOr("at", 0)) {
                    first.put("changed", latest.get());
                }
            }
        }
        if (disk.contains("capacity") && total > disk.getLongOr("capacity", -1L)) {
            throw bad("Refined Storage disk capacity is below the stored quantity " + total);
        }
        if (entries.size() != merged.size()) disk.put("resources", merged);
    }

    private static long amount(CompoundTag entry, String key) {
        Tag raw = entry.get(key);
        if (!(raw instanceof NumericTag number) || number.longValue() <= 0 ||
            raw.getId() == Tag.TAG_DOUBLE || raw.getId() == Tag.TAG_FLOAT) throw bad("invalid stored item amount at " + key);
        return number.longValue();
    }

    private static void addAmount(CompoundTag entry, String key, long count) {
        entry.put(key, LongTag.valueOf(sum(amount(entry, key), count)));
    }

    private static long sum(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException error) {
            throw bad("stored item amount exceeds the signed 64-bit limit");
        }
    }

    private String replace(CompoundTag parent, String key, Map<String, String> table) {
        String from = parent.getStringOr(key, "");
        String to = target(from, table);
        if (to != null) {
            parent.putString(key, to);
            changes++;
        }
        return to;
    }

    private String target(String id, Map<String, String> table) {
        if (id.isEmpty() || PackConfig.isProtectedId(id)) return null;
        String to = table.get(id);
        if (remove && owned(id) && (to == null || owned(to))) throw bad("no surviving target for " + id);
        return to == null || id.equals(to) ? null : to;
    }

    // Only diagnose ID-shaped references in unrecognized payloads. Never reinterpret arbitrary NBT as an item stack.
    private void remaining(Tag value, String path, String key, boolean structural) {
        if (value instanceof CompoundTag compound) {
            if (deferred.contains(compound)) return;
            if (!retiring.isEmpty() && compound.contains("components")) {
                var components = compound.getCompoundOrEmpty("components");
                for (String component : components.keySet()) {
                    if (ProviderRetirement.belongs(component.replaceFirst("^!", ""), retiring))
                        throw bad("unavailable item component " + component + " at " + path);
                }
                if (ProviderRetirement.belongs(components.getStringOr("minecraft:item_model", ""), retiring))
                    throw bad("explicit retired item model at " + path);
            }
            if ((compound.contains("Properties") || key.equals("palette") || key.equals("Palette"))
                    && unresolved(compound.getStringOr("Name", ""))) {
                throw bad("unhandled block state at " + path + ".Name: " + compound.getStringOr("Name", ""));
            }
            if (compound.contains("#t") && !compound.getStringOr("#t", "").equals("ae2:i")
                    || compound.getStringOr("type", "").equals("refinedstorage:fluid")
                    || compound.getStringOr("type", "").equals("TAG")
                    || (compound.getStringOr("type", "").startsWith("beyonddimensions:stack_type/")
                        && !compound.getStringOr("type", "").equals("beyonddimensions:stack_type/item"))) return;
            for (String field : compound.keySet()) {
                if (field.equals("minecraft:custom_data")) {
                    if (remove && compound.get(field) instanceof CompoundTag custom) {
                        for (String envelope : List.of(PortableMaterialStacks.KEY,
                                "resourceunified:preserved_material", "resourceunified:preserved_ae_cell_v1")) {
                            if (custom.contains(envelope)) {
                                throw bad("unrestored ReSource envelope " + envelope + " at " + path);
                            }
                        }
                    }
                    continue;
                }
                if (TEXT.contains(field) || field.equals("pipez:gas") || field.equals("pipez:fluid")
                        || field.equals("mekanism:chemicals") || field.equals("mekanism:fluids")
                        || (!remove && field.equals("recipeId"))
                        || field.equals("RecipesUsed") || field.equals("recipes_used")
                        || field.equals("recipeBook") || field.equals("minecraft:recipes")) continue;
                if (structural && unresolved(field)) throw bad("unhandled material key " + field + " at " + path);
                Tag child = compound.get(field);
                boolean payload = structural || MATERIAL_PAYLOADS.contains(field);
                if (child instanceof CompoundTag || child instanceof ListTag || ID_FIELDS.contains(field) || payload) {
                    remaining(child, path + "." + field, field, payload);
                }
            }
        } else if (value instanceof ListTag list) {
            int index = 0;
            for (var entry : list) {
                remaining(entry, path + "[" + index + "]", key, structural);
                index++;
            }
        } else if ((structural || ID_FIELDS.contains(key)) && value instanceof StringTag text) {
            String id = text.value();
            if (unresolved(id)) {
                throw bad("unhandled material reference " + id + " at " + path);
            }
        }
    }

    private boolean unresolved(String id) {
        return ProviderRetirement.belongs(id, retiring) || (remove ? owned(id) : mapsElsewhere(items, id) || mapsElsewhere(blocks, id));
    }

    private static boolean mapsElsewhere(Map<String, String> table, String id) {
        String to = table.get(id);
        return to != null && !to.equals(id) && !PackConfig.isProtectedId(id);
    }

    private static boolean owned(String id) { return id.startsWith(OWN); }

    private static boolean isUuid(String text) {
        if (text.length() != 36) return false;
        try { UUID.fromString(text); return true; } catch (IllegalArgumentException ignored) { return false; }
    }

    private static IllegalStateException bad(String message) { return new IllegalStateException(message); }

    private static IllegalStateException at(String path, IllegalStateException error) {
        return new IllegalStateException(path + ": " + error.getMessage(), error);
    }

    private static void child(CompoundTag parent, String key, Consumer<CompoundTag> visitor) {
        parent.getCompound(key).ifPresent(child -> {
            try { visitor.accept(child); } catch (IllegalStateException error) { throw at(key, error); }
        });
    }

    private static void each(CompoundTag parent, String key, Consumer<CompoundTag> visitor) {
        int index = 0;
        for (Tag tag : parent.getListOrEmpty(key)) {
            if (tag instanceof CompoundTag child) {
                try { visitor.accept(child); } catch (IllegalStateException error) { throw at(key + "[" + index + "]", error); }
            }
            index++;
        }
    }
}
