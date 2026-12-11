package dev.latrox.resourceunified.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for survival mod containers, entity attachments, death records, and saved-data migration. */
class SurvivalContainerMigrationTest {
    private static final Map<String, String> FORWARD_ITEMS = Map.of(
        "alltheores:osmium_ingot", "resourceunified:osmium_ingot",
        "mekanism:ingot_osmium", "resourceunified:osmium_ingot",
        "jaopca:dusts.osmium", "resourceunified:osmium_dust",
        "alltheores:osmium_dust", "resourceunified:osmium_dust",
        "alltheores:silver_ingot", "resourceunified:silver_ingot",
        "alltheores:osmium_block", "resourceunified:osmium_block"
    );
    private static final Map<String, String> RETURN_ITEMS = Map.of(
        "resourceunified:osmium_ingot", "mekanism:ingot_osmium",
        "resourceunified:osmium_dust", "alltheores:osmium_dust",
        "resourceunified:silver_ingot", "alltheores:silver_ingot",
        "resourceunified:osmium_block", "alltheores:osmium_block"
    );
    private static final Map<String, String> FORWARD_BLOCKS = Map.of(
        "alltheores:osmium_block", "resourceunified:osmium_block",
        "alltheores:osmium_ore", "resourceunified:osmium_ore"
    );
    private static final Set<String> RETIRING = Set.of("alltheores", "jaopca");

    private static final MaterialOrigins.RegistryAccess ALL_PRESENT = new MaterialOrigins.RegistryAccess() {
        @Override public boolean hasItem(Identifier id) { return true; }
        @Override public boolean hasBlock(Identifier id) { return true; }
        @Override public boolean blockRetainsProperties(Identifier id, CompoundTag properties) { return true; }
    };

    private static CompoundTag stack(String id, int count) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", id);
        tag.putInt("count", count);
        return tag;
    }

    private static CompoundTag slottedStack(int slot, String id, int count) {
        CompoundTag tag = stack(id, count);
        tag.putByte("Slot", (byte) slot);
        return tag;
    }

    private static CompoundTag containerSlot(int slot, CompoundTag item) {
        CompoundTag entry = new CompoundTag();
        entry.putInt("slot", slot);
        entry.put("item", item);
        return entry;
    }

    private static CompoundTag blockState(String name) {
        CompoundTag state = new CompoundTag();
        state.putString("Name", name);
        return state;
    }

    private static CompoundTag chunkWithBlockEntity(CompoundTag be) {
        be.putInt("x", 0);
        be.putInt("y", 64);
        be.putInt("z", 0);
        ListTag bes = new ListTag();
        bes.add(be);
        CompoundTag chunk = new CompoundTag();
        chunk.put("block_entities", bes);
        return chunk;
    }

    @Test
    void migratesAndRestoresCorpseDeathFileAndCorpseEntity() {
        // 1. Standalone deaths/<player-uuid>/<death-uuid>.dat matching Corpse 1.1.22 schema
        CompoundTag death = new CompoundTag();
        death.putString("PlayerName", "TestPlayer");
        death.putLong("Timestamp", 1700000000L);
        death.putString("Dimension", "minecraft:overworld");

        ListTag mainInv = new ListTag();
        for (int i = 0; i < 21; i++) mainInv.add(stack("minecraft:cobblestone", 1));
        mainInv.add(stack("alltheores:osmium_ingot", 12)); // exact $.MainInventory[21].id repro
        death.put("MainInventory", mainInv);

        ListTag armorInv = new ListTag();
        armorInv.add(stack("minecraft:iron_helmet", 1));
        death.put("ArmorInventory", armorInv);

        ListTag offHand = new ListTag();
        offHand.add(stack("jaopca:dusts.osmium", 4));
        death.put("OffHandInventory", offHand);

        // Additional items (e.g. Curios drops containing a shulker with retired ingots)
        CompoundTag shulker = stack("minecraft:shulker_box", 1);
        ListTag shulkerContents = new ListTag();
        shulkerContents.add(containerSlot(0, stack("alltheores:silver_ingot", 9)));
        CompoundTag shulkerComps = new CompoundTag();
        shulkerComps.put("minecraft:container", shulkerContents);
        shulker.put("components", shulkerComps);
        ListTag additionalItems = new ListTag();
        additionalItems.add(shulker);
        death.put("Items", additionalItems);

        // Equipment list of EquipmentItem records ({slot, item})
        CompoundTag eqEntry = new CompoundTag();
        eqEntry.putString("slot", "mainhand");
        eqEntry.put("item", stack("alltheores:osmium_ingot", 3));
        ListTag equipment = new ListTag();
        equipment.add(eqEntry);
        death.put("Equipment", equipment);

        CompoundTag ledger = new CompoundTag();
        MaterialOrigins.capture(death, ledger, FORWARD_ITEMS, Map.of(), RETURN_ITEMS, Map.of());
        assertTrue(MaterialNbt.rewrite(death, FORWARD_ITEMS, Map.of(), false, RETIRING));

        assertEquals("resourceunified:osmium_ingot", mainInv.getCompound(21).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:osmium_dust", offHand.getCompound(0).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:silver_ingot",
            shulkerContents.getCompound(0).orElseThrow().getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:osmium_ingot", eqEntry.getCompoundOrEmpty("item").getStringOr("id", ""));

        // Provenance restore returns ambiguous multi-provider items back to their original provider IDs
        assertTrue(MaterialOrigins.restore(death, ledger, FORWARD_ITEMS, Map.of(), RETURN_ITEMS, Map.of(), ALL_PRESENT));
        assertEquals("alltheores:osmium_ingot", mainInv.getCompound(21).orElseThrow().getStringOr("id", ""));
        assertEquals("jaopca:dusts.osmium", offHand.getCompound(0).orElseThrow().getStringOr("id", ""));
        assertEquals("alltheores:osmium_ingot", eqEntry.getCompoundOrEmpty("item").getStringOr("id", ""));

        // Portable token encode/decode roundtrip on Corpse death file
        assertTrue(MaterialNbt.rewrite(death, FORWARD_ITEMS, Map.of(), false, RETIRING));
        CompoundTag deathSample = stack("othermod:custom_ingot", 4);
        SavedMaterialStacks.preserve(deathSample);
        PortableMaterialStacks.encodeAsToken(deathSample);
        mainInv.set(21, deathSample);
        assertEquals("minecraft:debug_stick", deathSample.getStringOr("id", ""));
        assertTrue(PortableMaterialStacks.decodeCorpseDeath(death));
        assertEquals("resourceunified:preserved_material", mainInv.getCompound(21).orElseThrow().getStringOr("id", ""));

        // 2. CorpseEntity ("corpse:corpse") inside chunk entities list
        CompoundTag entityDeath = new CompoundTag();
        ListTag entityMain = new ListTag();
        entityMain.add(stack("alltheores:osmium_ingot", 7));
        entityDeath.put("MainInventory", entityMain);
        CompoundTag eq2 = new CompoundTag();
        eq2.putString("slot", "offhand");
        eq2.put("item", stack("jaopca:dusts.osmium", 2));
        ListTag eq2List = new ListTag();
        eq2List.add(eq2);
        entityDeath.put("Equipment", eq2List);

        CompoundTag corpseEntity = new CompoundTag();
        corpseEntity.putString("id", "corpse:corpse");
        corpseEntity.put("Death", entityDeath);
        ListTag entities = new ListTag();
        entities.add(corpseEntity);
        CompoundTag chunk = new CompoundTag();
        chunk.put("entities", entities);

        assertTrue(MaterialNbt.rewrite(chunk, FORWARD_ITEMS, Map.of(), false, RETIRING));
        assertEquals("resourceunified:osmium_ingot", entityMain.getCompound(0).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:osmium_dust", eq2.getCompoundOrEmpty("item").getStringOr("id", ""));
    }

    @Test
    void migratesCurios15AndLegacyAttachmentsIncludingWornTravelersBackpack() {
        // Traveler's Backpack worn inside a Curios 15.0.0 "back" slot
        CompoundTag wornBackpack = stack("travelersbackpack:standard", 1);
        CompoundTag bpComps = new CompoundTag();
        ListTag bpContainer = new ListTag();
        bpContainer.add(containerSlot(0, stack("alltheores:osmium_ingot", 16)));
        bpComps.put("travelersbackpack:backpack_container", bpContainer);
        ListTag bpUpgrades = new ListTag();
        bpUpgrades.add(containerSlot(0, stack("jaopca:dusts.osmium", 1)));
        bpComps.put("travelersbackpack:upgrades", bpUpgrades);
        CompoundTag memEntry = new CompoundTag();
        memEntry.putInt("index", 2);
        memEntry.put("item", stack("alltheores:silver_ingot", 1));
        memEntry.putBoolean("matchComponents", false);
        ListTag memList = new ListTag();
        memList.add(memEntry);
        CompoundTag tbSlots = new CompoundTag();
        tbSlots.put("memory", memList);
        bpComps.put("travelersbackpack:slots", tbSlots);
        wornBackpack.put("components", bpComps);

        // Curios 15.0.0 format: Curios: [ { "back": { Stacks: { Items: [ { Slot: 0, Stack: <ItemStack> } ] }, Cosmetics: ... } } ]
        CompoundTag stackSlot = new CompoundTag();
        stackSlot.putInt("Slot", 0);
        stackSlot.put("Stack", wornBackpack);
        ListTag stacksItems = new ListTag();
        stacksItems.add(stackSlot);
        CompoundTag stacksHandler = new CompoundTag();
        stacksHandler.putInt("Size", 1);
        stacksHandler.put("Items", stacksItems);

        CompoundTag cosmeticSlot = new CompoundTag();
        cosmeticSlot.putInt("Slot", 0);
        cosmeticSlot.put("Stack", stack("alltheores:osmium_ingot", 1));
        ListTag cosmeticsItems = new ListTag();
        cosmeticsItems.add(cosmeticSlot);
        CompoundTag cosmeticsHandler = new CompoundTag();
        cosmeticsHandler.putInt("Size", 1);
        cosmeticsHandler.put("Items", cosmeticsItems);

        CompoundTag backHandler = new CompoundTag();
        backHandler.putString("Identifier", "back");
        backHandler.put("Stacks", stacksHandler);
        backHandler.put("Cosmetics", cosmeticsHandler);
        CompoundTag backWrapper = new CompoundTag();
        backWrapper.put("back", backHandler);

        // Legacy Curios format in a second entry: { Identifier, StacksHandler: { Stacks: { Items: [ { Slot, id, count } ] } } }
        ListTag legacyItems = new ListTag();
        legacyItems.add(slottedStack(0, "jaopca:dusts.osmium", 5));
        CompoundTag legacyStacks = new CompoundTag();
        legacyStacks.put("Items", legacyItems);
        CompoundTag legacyInner = new CompoundTag();
        legacyInner.put("Stacks", legacyStacks);
        CompoundTag legacyRecord = new CompoundTag();
        legacyRecord.putString("Identifier", "ring");
        legacyRecord.put("StacksHandler", legacyInner);

        ListTag curiosList = new ListTag();
        curiosList.add(backWrapper);
        curiosList.add(legacyRecord);
        CompoundTag curiosInv = new CompoundTag();
        curiosInv.put("Curios", curiosList);

        // Direct Traveler's Backpack attachment too
        CompoundTag directTb = new CompoundTag();
        directTb.put("Backpack", stack("alltheores:silver_ingot", 1));

        CompoundTag attachments = new CompoundTag();
        attachments.put("curios:inventory", curiosInv);
        attachments.put("travelersbackpack:travelers_backpack", directTb);

        CompoundTag player = new CompoundTag();
        player.put("Inventory", new ListTag());
        player.put("neoforge:attachments", attachments);

        CompoundTag ledger = new CompoundTag();
        MaterialOrigins.capture(player, ledger, FORWARD_ITEMS, Map.of(), RETURN_ITEMS, Map.of());
        assertTrue(MaterialNbt.rewrite(player, FORWARD_ITEMS, Map.of(), false, RETIRING));

        assertEquals("resourceunified:osmium_ingot",
            bpContainer.getCompound(0).orElseThrow().getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:osmium_dust",
            bpUpgrades.getCompound(0).orElseThrow().getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:silver_ingot", memEntry.getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:osmium_ingot", cosmeticSlot.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals("resourceunified:osmium_dust", legacyItems.getCompound(0).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:silver_ingot", directTb.getCompoundOrEmpty("Backpack").getStringOr("id", ""));

        // Provenance restore works through Curios 15.0.0 and Traveler's Backpack components
        assertTrue(MaterialOrigins.restore(player, ledger, FORWARD_ITEMS, Map.of(), RETURN_ITEMS, Map.of(), ALL_PRESENT));
        assertEquals("alltheores:osmium_ingot",
            bpContainer.getCompound(0).orElseThrow().getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("alltheores:osmium_ingot", cosmeticSlot.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals("jaopca:dusts.osmium", legacyItems.getCompound(0).orElseThrow().getStringOr("id", ""));

        // Portable token encode/decode roundtrip on player covers Curios 15.0.0 slots & worn backpacks
        CompoundTag preservedCurio = stack("othermod:curio_ingot", 1);
        SavedMaterialStacks.preserve(preservedCurio);
        PortableMaterialStacks.encodeAsToken(preservedCurio);
        cosmeticSlot.put("Stack", preservedCurio);
        CompoundTag preservedBpItem = stack("othermod:bp_ingot", 16);
        SavedMaterialStacks.preserve(preservedBpItem);
        PortableMaterialStacks.encodeAsToken(preservedBpItem);
        bpContainer.getCompound(0).orElseThrow().put("item", preservedBpItem);
        assertEquals("minecraft:debug_stick", cosmeticSlot.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals("minecraft:debug_stick",
            bpContainer.getCompound(0).orElseThrow().getCompoundOrEmpty("item").getStringOr("id", ""));
        assertTrue(PortableMaterialStacks.decodePlayer(player));
        assertEquals("resourceunified:preserved_material", cosmeticSlot.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals("resourceunified:preserved_material",
            bpContainer.getCompound(0).orElseThrow().getCompoundOrEmpty("item").getStringOr("id", ""));
    }

    @Test
    void migratesDankStorageOversizedStacksDockAndItemComponents() {
        // 1. SavedData data/dankstorage/datas.dat with oversized stacks (> 64, > 99) and itemComponents patch
        CompoundTag dankEntry = new CompoundTag();
        dankEntry.putInt("id", 1);
        CompoundTag contents = new CompoundTag();
        ListTag items = new ListTag();
        items.add(slottedStack(0, "alltheores:osmium_ingot", 500_000));
        ListTag ghosts = new ListTag();
        ghosts.add(slottedStack(0, "jaopca:dusts.osmium", 1));
        contents.put("Items", items);
        contents.put("GhostItems", ghosts);
        dankEntry.put("contents", contents);

        ListTag datas = new ListTag();
        datas.add(dankEntry);
        CompoundTag data = new CompoundTag();
        data.put("datas", datas);
        data.putInt("next_id", 2);
        CompoundTag root = new CompoundTag();
        root.put("data", data);

        var rulesWithPatch = new MaterialNbt.ItemRules(
            FORWARD_ITEMS,
            Map.of("alltheores:osmium_ingot", Map.of("test:origin", "ato"))
        );
        assertTrue(MaterialNbt.rewrite(root, rulesWithPatch, Map.of(), false, RETIRING));
        CompoundTag migrated = items.getCompound(0).orElseThrow();
        assertEquals("resourceunified:osmium_ingot", migrated.getStringOr("id", ""));
        assertEquals(500_000, migrated.getIntOr("count", -1));
        assertEquals("ato", migrated.getCompoundOrEmpty("components").getStringOr("test:origin", ""));
        assertEquals("resourceunified:osmium_dust", ghosts.getCompound(0).orElseThrow().getStringOr("id", ""));

        // SavedDrawerAndBackpackMaterials runtime hooks recognize dankstorage:datas and keep oversized count intact
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(SavedDrawerAndBackpackMaterials.DANK_STORAGE_DATAS));
        CompoundTag oversizedOther = slottedStack(0, "othermod:bulk_ingot", 500_000);
        items.set(0, oversizedOther);
        SavedDrawerAndBackpackMaterials.visitSavedData(SavedDrawerAndBackpackMaterials.DANK_STORAGE_DATAS, root, s -> {
            if ("othermod:bulk_ingot".equals(s.getStringOr("id", ""))) {
                SavedMaterialStacks.preserve(s);
                PortableMaterialStacks.encodeAsToken(s);
            }
        });
        assertEquals("minecraft:debug_stick", oversizedOther.getStringOr("id", ""));
        assertEquals(500_000, oversizedOther.getIntOr("count", -1));
        assertTrue(SavedDrawerAndBackpackMaterials.decodeForMigration(SavedDrawerAndBackpackMaterials.DANK_STORAGE_DATAS, root));
        assertEquals("resourceunified:preserved_material", oversizedOther.getStringOr("id", ""));
        assertEquals(500_000, oversizedOther.getIntOr("count", -1));

        // 2. Placed DockBlockEntity + Dank item components (total_selected & top_stack) with oversized counts
        CompoundTag dankItem = stack("dankstorage:dank_7", 1);
        CompoundTag totalSel = new CompoundTag();
        totalSel.put("selected", stack("alltheores:osmium_ingot", 250_000));
        CompoundTag topStack = new CompoundTag();
        topStack.putInt("slot", 0);
        topStack.put("stack", stack("jaopca:dusts.osmium", 120_000));
        CompoundTag dankComps = new CompoundTag();
        dankComps.put("dankstorage:total_selected", totalSel);
        dankComps.put("dankstorage:top_stack", topStack);
        dankItem.put("components", dankComps);

        CompoundTag dockBe = new CompoundTag();
        dockBe.putString("id", "dankstorage:dock");
        dockBe.put("dank", dankItem);

        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(dockBe), rulesWithPatch, Map.of(), false, RETIRING));
        assertEquals("resourceunified:osmium_ingot", totalSel.getCompoundOrEmpty("selected").getStringOr("id", ""));
        assertEquals(250_000, totalSel.getCompoundOrEmpty("selected").getIntOr("count", -1));
        assertEquals("resourceunified:osmium_dust", topStack.getCompoundOrEmpty("stack").getStringOr("id", ""));
        assertEquals(120_000, topStack.getCompoundOrEmpty("stack").getIntOr("count", -1));
    }

    @Test
    void migratesAraxersBestiaryCachesMergesDuplicatesAndDropsUnmappedRetiredEntries() {
        // 1. ObservedDropsData
        CompoundTag d1 = new CompoundTag();
        d1.putString("ItemId", "alltheores:osmium_ingot");
        d1.putInt("Frequency", 3);
        CompoundTag d2 = new CompoundTag();
        d2.putString("ItemId", "mekanism:ingot_osmium");
        d2.putInt("Frequency", 4);
        CompoundTag d3 = new CompoundTag();
        d3.putString("ItemId", "alltheores:copper_ore_hammer"); // unmapped retired tool
        d3.putInt("Frequency", 1);
        ListTag itemDrops = new ListTag();
        itemDrops.add(d1);
        itemDrops.add(d2);
        itemDrops.add(d3);

        CompoundTag c1 = new CompoundTag();
        c1.putString("ItemId", "alltheores:osmium_ingot");
        c1.putFloat("Chance", 0.6f);
        CompoundTag c2 = new CompoundTag();
        c2.putString("ItemId", "mekanism:ingot_osmium");
        c2.putFloat("Chance", 0.5f);
        CompoundTag c3 = new CompoundTag();
        c3.putString("ItemId", "alltheores:copper_ore_hammer");
        c3.putFloat("Chance", 0.1f);
        ListTag compItems = new ListTag();
        compItems.add(c1);
        compItems.add(c2);
        compItems.add(c3);
        CompoundTag lastComputed = new CompoundTag();
        lastComputed.putInt("EventCount", 10);
        lastComputed.put("Items", compItems);

        CompoundTag entityDrop = new CompoundTag();
        entityDrop.putString("EntityId", "minecraft:zombie");
        entityDrop.putInt("EventCount", 10);
        entityDrop.put("ItemDrops", itemDrops);
        entityDrop.put("LastComputed", lastComputed);
        ListTag entityDrops = new ListTag();
        entityDrops.add(entityDrop);
        CompoundTag obsData = new CompoundTag();
        obsData.put("EntityDrops", entityDrops);
        CompoundTag obsRoot = new CompoundTag();
        obsRoot.put("data", obsData);

        assertTrue(MaterialNbt.rewrite(obsRoot, FORWARD_ITEMS, Map.of(), false, RETIRING));
        ListTag mergedDrops = entityDrop.getListOrEmpty("ItemDrops");
        assertEquals(1, mergedDrops.size());
        assertEquals("resourceunified:osmium_ingot", mergedDrops.getCompound(0).orElseThrow().getStringOr("ItemId", ""));
        assertEquals(7, mergedDrops.getCompound(0).orElseThrow().getIntOr("Frequency", 0));

        ListTag mergedComputed = lastComputed.getListOrEmpty("Items");
        assertEquals(1, mergedComputed.size());
        assertEquals("resourceunified:osmium_ingot", mergedComputed.getCompound(0).orElseThrow().getStringOr("ItemId", ""));
        assertEquals(1.0f, mergedComputed.getCompound(0).orElseThrow().getFloatOr("Chance", 0f), 0.0001f);

        // 2. EntityLootPersistData
        CompoundTag loot1 = new CompoundTag();
        loot1.putString("ItemId", "jaopca:dusts.osmium");
        loot1.putString("Count", "1");
        CompoundTag loot2 = new CompoundTag();
        loot2.putString("ItemId", "alltheores:copper_ore_hammer");
        ListTag lootList = new ListTag();
        lootList.add(loot1);
        lootList.add(loot2);
        CompoundTag entityLoot = new CompoundTag();
        entityLoot.putString("EntityId", "minecraft:skeleton");
        entityLoot.put("Loot", lootList);
        ListTag entities = new ListTag();
        entities.add(entityLoot);
        CompoundTag lootData = new CompoundTag();
        lootData.put("Entities", entities);
        CompoundTag lootRoot = new CompoundTag();
        lootRoot.put("data", lootData);

        assertTrue(MaterialNbt.rewrite(lootRoot, FORWARD_ITEMS, Map.of(), false, RETIRING));
        ListTag updatedLoot = entityLoot.getListOrEmpty("Loot");
        assertEquals(1, updatedLoot.size());
        assertEquals("resourceunified:osmium_dust", updatedLoot.getCompound(0).orElseThrow().getStringOr("ItemId", ""));

        // 3. MonsterEntryPersistData
        CompoundTag t1 = new CompoundTag();
        t1.putString("Item", "alltheores:osmium_ingot");
        CompoundTag t2 = new CompoundTag();
        t2.putString("Item", "mekanism:ingot_osmium");
        CompoundTag t3 = new CompoundTag();
        t3.putString("Item", "alltheores:copper_ore_hammer");
        ListTag taming = new ListTag();
        taming.add(t1);
        taming.add(t2);
        taming.add(t3);
        CompoundTag monster = new CompoundTag();
        monster.putString("EntityId", "minecraft:wolf");
        monster.put("TamingItems", taming);
        ListTag entries = new ListTag();
        entries.add(monster);
        CompoundTag monsterData = new CompoundTag();
        monsterData.put("Entries", entries);
        CompoundTag monsterRoot = new CompoundTag();
        monsterRoot.put("data", monsterData);

        assertTrue(MaterialNbt.rewrite(monsterRoot, FORWARD_ITEMS, Map.of(), false, RETIRING));
        ListTag updatedTaming = monster.getListOrEmpty("TamingItems");
        assertEquals(1, updatedTaming.size());
        assertEquals("resourceunified:osmium_ingot", updatedTaming.getCompound(0).orElseThrow().getStringOr("Item", ""));
    }

    @Test
    void migratesLootrSectionDataListTagAndRestoresProvenance() {
        ListTag playerInv = new ListTag();
        playerInv.add(new CompoundTag()); // empty slot
        playerInv.add(stack("alltheores:osmium_ingot", 6));

        CompoundTag inventories = new CompoundTag();
        inventories.put("fd5e2939-7c91-4c0f-9398-a01fd08cabe3", playerInv);

        CompoundTag info = new CompoundTag();
        info.putString("type", "lootr:chest");
        info.putIntArray("uuid", new int[] {1, 2, 3, 4});

        CompoundTag store = new CompoundTag();
        store.putBoolean("hasInventories", true);
        store.put("info", info);
        store.put("inventories", inventories);

        ListTag dataList = new ListTag();
        dataList.add(store);
        CompoundTag root = new CompoundTag();
        root.putInt("DataVersion", 4790);
        root.put("data", dataList);

        CompoundTag ledger = new CompoundTag();
        MaterialOrigins.capture(root, ledger, FORWARD_ITEMS, Map.of(), RETURN_ITEMS, Map.of());
        assertTrue(MaterialNbt.rewrite(root, FORWARD_ITEMS, Map.of(), false, RETIRING));
        assertEquals("resourceunified:osmium_ingot", playerInv.getCompound(1).orElseThrow().getStringOr("id", ""));

        assertTrue(MaterialOrigins.restore(root, ledger, FORWARD_ITEMS, Map.of(), RETURN_ITEMS, Map.of(), ALL_PRESENT));
        assertEquals("alltheores:osmium_ingot", playerInv.getCompound(1).orElseThrow().getStringOr("id", ""));

        // Portable token decode roundtrip on Lootr section data
        CompoundTag lootSample = stack("othermod:loot_ingot", 6);
        SavedMaterialStacks.preserve(lootSample);
        PortableMaterialStacks.encodeAsToken(lootSample);
        playerInv.set(1, lootSample);
        assertEquals("minecraft:debug_stick", lootSample.getStringOr("id", ""));
        assertTrue(PortableMaterialStacks.decodeLootrData(root));
        assertEquals("resourceunified:preserved_material", playerInv.getCompound(1).orElseThrow().getStringOr("id", ""));
    }

    @Test
    void migratesAe2OmniCellsLongAndBigIntegerAndBeyondDimensions() {
        // 1. AE2 OmniCells (long amounts + colliding keys + fluid skipped)
        CompoundTag longK1 = new CompoundTag();
        longK1.putString("#t", "ae2:i");
        longK1.putString("id", "alltheores:osmium_ingot");
        CompoundTag longE1 = new CompoundTag();
        longE1.put("key", longK1);
        longE1.putLong("amount", 100L);

        CompoundTag longK2 = new CompoundTag();
        longK2.putString("#t", "ae2:i");
        longK2.putString("id", "mekanism:ingot_osmium");
        CompoundTag longE2 = new CompoundTag();
        longE2.put("key", longK2);
        longE2.putLong("amount", 250L);

        CompoundTag fluidK = new CompoundTag();
        fluidK.putString("#t", "ae2:f");
        fluidK.putString("id", "alltheores:molten_osmium");
        CompoundTag fluidE = new CompoundTag();
        fluidE.put("key", fluidK);
        fluidE.putLong("amount", 1000L);

        ListTag longEntries = new ListTag();
        longEntries.add(longE1);
        longEntries.add(longE2);
        longEntries.add(fluidE);
        CompoundTag omniInv = new CompoundTag();
        omniInv.put("entries", longEntries);
        CompoundTag omniData = new CompoundTag();
        omniData.put("inventory", omniInv);
        CompoundTag omniRoot = new CompoundTag();
        omniRoot.put("data", omniData);

        assertTrue(MaterialNbt.rewrite(omniRoot, FORWARD_ITEMS, Map.of(), false, RETIRING));
        ListTag mergedLong = omniInv.getListOrEmpty("entries");
        assertEquals(2, mergedLong.size());
        assertEquals("resourceunified:osmium_ingot", mergedLong.getCompound(0).orElseThrow().getCompoundOrEmpty("key").getStringOr("id", ""));
        assertEquals(350L, mergedLong.getCompound(0).orElseThrow().getLongOr("amount", 0L));

        // 2. AE2 OmniCells BigInteger amounts (ByteArrayTag)
        BigInteger big1 = new BigInteger("10000000000000000000000000");
        BigInteger big2 = new BigInteger("25000000000000000000000000");
        CompoundTag bigK1 = new CompoundTag();
        bigK1.putString("#t", "ae2:i");
        bigK1.putString("id", "alltheores:osmium_ingot");
        CompoundTag bigK2 = new CompoundTag();
        bigK2.putString("#t", "ae2:i");
        bigK2.putString("id", "mekanism:ingot_osmium");
        CompoundTag bigE1 = new CompoundTag();
        bigE1.put("key", bigK1);
        bigE1.putByteArray("amount", big1.toByteArray());
        CompoundTag bigE2 = new CompoundTag();
        bigE2.put("key", bigK2);
        bigE2.putByteArray("amount", big2.toByteArray());
        ListTag bigEntries = new ListTag();
        bigEntries.add(bigE1);
        bigEntries.add(bigE2);
        CompoundTag bigInv = new CompoundTag();
        bigInv.put("entries", bigEntries);
        CompoundTag bigData = new CompoundTag();
        bigData.put("inventory", bigInv);
        CompoundTag bigRoot = new CompoundTag();
        bigRoot.put("data", bigData);

        assertTrue(MaterialNbt.rewrite(bigRoot, FORWARD_ITEMS, Map.of(), false, RETIRING));
        ListTag mergedBig = bigInv.getListOrEmpty("entries");
        assertEquals(1, mergedBig.size());
        ByteArrayTag amountBytes = (ByteArrayTag) mergedBig.getCompound(0).orElseThrow().get("amount");
        assertEquals(big1.add(big2), new BigInteger(amountBytes.getAsByteArray()));

        // 3. Beyond Dimensions DimensionsNet unified_storage
        CompoundTag bdKey1 = new CompoundTag();
        bdKey1.putString("type", "beyonddimensions:stack_type/item");
        bdKey1.putString("item", "alltheores:osmium_ingot");
        CompoundTag bdEntry1 = new CompoundTag();
        bdEntry1.put("key", bdKey1);
        bdEntry1.putLong("amount", 40L);

        CompoundTag bdKey2 = new CompoundTag();
        bdKey2.putString("type", "beyonddimensions:stack_type/item");
        bdKey2.putString("item", "mekanism:ingot_osmium");
        CompoundTag bdEntry2 = new CompoundTag();
        bdEntry2.put("key", bdKey2);
        bdEntry2.putLong("amount", 60L);

        CompoundTag bdFluidKey = new CompoundTag();
        bdFluidKey.putString("type", "beyonddimensions:stack_type/fluid");
        bdFluidKey.putString("fluid", "alltheores:molten_osmium");
        CompoundTag bdFluidEntry = new CompoundTag();
        bdFluidEntry.put("key", bdFluidKey);
        bdFluidEntry.putLong("amount", 5000L);

        ListTag bdStacks = new ListTag();
        bdStacks.add(bdEntry1);
        bdStacks.add(bdEntry2);
        bdStacks.add(bdFluidEntry);
        CompoundTag unifiedStorage = new CompoundTag();
        unifiedStorage.put("stacks", bdStacks);
        CompoundTag bdData = new CompoundTag();
        bdData.put("unified_storage", unifiedStorage);
        CompoundTag bdRoot = new CompoundTag();
        bdRoot.put("data", bdData);

        assertTrue(MaterialNbt.rewrite(bdRoot, FORWARD_ITEMS, Map.of(), false, RETIRING));
        ListTag mergedBd = unifiedStorage.getListOrEmpty("stacks");
        assertEquals(2, mergedBd.size());
        assertEquals("resourceunified:osmium_ingot", mergedBd.getCompound(0).orElseThrow().getCompoundOrEmpty("key").getStringOr("item", ""));
        assertEquals(100L, mergedBd.getCompound(0).orElseThrow().getLongOr("amount", 0L));
    }

    @Test
    void migratesTrashCansBuildingGadgets2FramedBlocksMailMekanismAddonsAndStandardModContainers() {
        // 1. TrashCans (itemFilter0, deletedItems with oversized count, liquidItem)
        CompoundTag trashBe = new CompoundTag();
        trashBe.putString("id", "trashcans:ultimate_trash_can_tile");
        trashBe.put("itemFilter0", stack("alltheores:osmium_ingot", 1));
        ListTag deleted = new ListTag();
        deleted.add(stack("jaopca:dusts.osmium", 200));
        trashBe.put("deletedItems", deleted);
        trashBe.put("liquidItem", stack("alltheores:silver_ingot", 1));
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(trashBe), FORWARD_ITEMS, Map.of(), false, RETIRING));
        assertEquals("resourceunified:osmium_ingot", trashBe.getCompoundOrEmpty("itemFilter0").getStringOr("id", ""));
        assertEquals("resourceunified:osmium_dust", deleted.getCompound(0).orElseThrow().getStringOr("id", ""));
        assertEquals(200, deleted.getCompound(0).orElseThrow().getIntOr("count", 0));

        // 2. FramedBlocks BE (camo + camo_two) & framedblocks:camo_list component
        CompoundTag camo1 = new CompoundTag();
        camo1.putString("type", "framedblocks:simple_block");
        camo1.put("state", blockState("alltheores:osmium_block"));
        CompoundTag camo2 = new CompoundTag();
        camo2.putString("type", "framedblocks:simple_block");
        camo2.put("state", blockState("alltheores:osmium_ore"));
        CompoundTag framedBe = new CompoundTag();
        framedBe.putString("id", "framedblocks:framed_double_tile");
        framedBe.put("camo", camo1);
        framedBe.put("camo_two", camo2);
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(framedBe), FORWARD_ITEMS, FORWARD_BLOCKS, false, RETIRING));
        assertEquals("resourceunified:osmium_block", camo1.getCompoundOrEmpty("state").getStringOr("Name", ""));
        assertEquals("resourceunified:osmium_ore", camo2.getCompoundOrEmpty("state").getStringOr("Name", ""));

        // 3. Building Gadgets 2 SavedData (undolist + copypaste + temaptag) & gadget_blockstate component
        CompoundTag sp = new CompoundTag();
        sp.put("blockstate", blockState("alltheores:osmium_block"));
        ListTag undoEntry = new ListTag();
        undoEntry.add(sp);
        CompoundTag undoMap = new CompoundTag();
        undoMap.put("11111111-1111-1111-1111-111111111111", undoEntry);

        ListTag bsMap = new ListTag();
        bsMap.add(blockState("alltheores:osmium_ore"));
        CompoundTag packedCopy = new CompoundTag();
        packedCopy.put("blockstatemap", bsMap);
        CompoundTag copyMap = new CompoundTag();
        copyMap.put("22222222-2222-2222-2222-222222222222", packedCopy);

        CompoundTag bg2Data = new CompoundTag();
        bg2Data.put("undolist", undoMap);
        bg2Data.put("copypaste", copyMap);
        CompoundTag bg2Root = new CompoundTag();
        bg2Root.put("data", bg2Data);
        assertTrue(MaterialNbt.rewrite(bg2Root, FORWARD_ITEMS, FORWARD_BLOCKS, false, RETIRING));
        assertEquals("resourceunified:osmium_block", sp.getCompoundOrEmpty("blockstate").getStringOr("Name", ""));
        assertEquals("resourceunified:osmium_ore", bsMap.getCompound(0).orElseThrow().getStringOr("Name", ""));

        // 4. Refurbished Furniture Mail DeliveryService
        ListTag queue = new ListTag();
        queue.add(stack("alltheores:silver_ingot", 4));
        CompoundTag mailbox = new CompoundTag();
        mailbox.put("Queue", queue);
        ListTag mailboxes = new ListTag();
        mailboxes.add(mailbox);
        CompoundTag mailData = new CompoundTag();
        mailData.put("Mailboxes", mailboxes);
        CompoundTag mailRoot = new CompoundTag();
        mailRoot.put("data", mailData);
        assertTrue(MaterialNbt.rewrite(mailRoot, FORWARD_ITEMS, Map.of(), false, RETIRING));
        assertEquals("resourceunified:silver_ingot", queue.getCompound(0).orElseThrow().getStringOr("id", ""));

        // 5. Mekanism addon machine (mekmm:)
        CompoundTag storedType = new CompoundTag();
        storedType.putString("id", "alltheores:osmium_ingot");
        CompoundTag stored = new CompoundTag();
        stored.put("type", storedType);
        stored.putLong("amount", 12L);
        CompoundTag mekSlot = new CompoundTag();
        mekSlot.putInt("container", 0);
        mekSlot.put("stored", stored);
        ListTag mekItems = new ListTag();
        mekItems.add(mekSlot);
        CompoundTag mekmmBe = new CompoundTag();
        mekmmBe.putString("id", "mekmm:basic_replicating_factory");
        mekmmBe.put("items", mekItems);
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(mekmmBe), FORWARD_ITEMS, Map.of(), false, RETIRING));
        assertEquals("resourceunified:osmium_ingot", storedType.getStringOr("id", ""));

        // 6. Standard modded containers (Storage Delight, Farmer's Delight cabinet & cooking pot, VisualWorkbench)
        CompoundTag sdCabinet = new CompoundTag();
        sdCabinet.putString("id", "storagedelight:cabinet");
        ListTag sdItems = new ListTag();
        sdItems.add(slottedStack(0, "alltheores:osmium_ingot", 8));
        sdCabinet.put("Items", sdItems);
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(sdCabinet), FORWARD_ITEMS, Map.of(), false, RETIRING));
        assertEquals("resourceunified:osmium_ingot", sdItems.getCompound(0).orElseThrow().getStringOr("id", ""));

        CompoundTag vwTable = new CompoundTag();
        vwTable.putString("id", "visualworkbench:crafting_table");
        ListTag vwItems = new ListTag();
        vwItems.add(slottedStack(0, "jaopca:dusts.osmium", 3));
        vwTable.put("Items", vwItems);
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(vwTable), FORWARD_ITEMS, Map.of(), false, RETIRING));
        assertEquals("resourceunified:osmium_dust", vwItems.getCompound(0).orElseThrow().getStringOr("id", ""));

        CompoundTag fdPot = new CompoundTag();
        fdPot.putString("id", "farmersdelight:cooking_pot");
        ListTag fdInvItems = new ListTag();
        fdInvItems.add(slottedStack(0, "alltheores:silver_ingot", 2));
        CompoundTag fdInv = new CompoundTag();
        fdInv.putInt("Size", 9);
        fdInv.put("Items", fdInvItems);
        fdPot.put("Inventory", fdInv);
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(fdPot), FORWARD_ITEMS, Map.of(), false, RETIRING));
        assertEquals("resourceunified:silver_ingot", fdInvItems.getCompound(0).orElseThrow().getStringOr("id", ""));

        // 7. Unknown non-standard payload STILL rejected cleanly by remaining()
        CompoundTag unknownBe = new CompoundTag();
        unknownBe.putString("id", "unknownmod:custom_vault");
        ListTag customPayload = new ListTag();
        CompoundTag nonStandardEntry = new CompoundTag();
        nonStandardEntry.putString("id", "alltheores:osmium_ingot");
        nonStandardEntry.putString("customFormat", "opaque");
        customPayload.add(nonStandardEntry);
        unknownBe.put("Items", customPayload);
        assertThrows(IllegalStateException.class,
            () -> MaterialNbt.rewrite(chunkWithBlockEntity(unknownBe), FORWARD_ITEMS, Map.of(), false, RETIRING));
    }

    @Test
    void worldTransactionMigratesCompleteSurvivalWorldFilesEndToEnd(@TempDir Path tempDir) throws IOException {
        Path world = tempDir.resolve("SurvivalWorld");
        Files.createDirectories(world.resolve("deaths/fd5e2939-7c91-4c0f-9398-a01fd08cabe3"));
        Files.createDirectories(world.resolve("players/data"));
        Files.createDirectories(world.resolve("data/dankstorage"));
        Files.createDirectories(world.resolve("data/araxers_bestiary"));
        Files.createDirectories(world.resolve("data/lootr/0"));
        Files.createDirectories(world.resolve("data/ae_universal_cell_data"));
        Files.createDirectories(world.resolve("data/beyonddimensions"));

        // 1. Real Corpse death file at deaths/<player-uuid>/<death-uuid>.dat
        CompoundTag death = new CompoundTag();
        death.putString("PlayerName", "SurvivalPlayer");
        death.putLong("Timestamp", 1733000000L);
        ListTag mainInv = new ListTag();
        for (int i = 0; i < 21; i++) mainInv.add(stack("minecraft:stone", 1));
        mainInv.add(stack("alltheores:osmium_ingot", 14));
        death.put("MainInventory", mainInv);
        death.put("ArmorInventory", new ListTag());
        death.put("OffHandInventory", new ListTag());
        death.put("Items", new ListTag());
        CompoundTag eqItem = new CompoundTag();
        eqItem.putString("slot", "mainhand");
        eqItem.put("item", stack("jaopca:dusts.osmium", 2));
        ListTag eq = new ListTag();
        eq.add(eqItem);
        death.put("Equipment", eq);
        Path deathFile = world.resolve("deaths/fd5e2939-7c91-4c0f-9398-a01fd08cabe3/081a8be6-66d7-4f20-a603-1f441478ae6b.dat");
        NbtIo.writeCompressed(death, deathFile);

        // 2. Player file with Curios 15.0.0 attachment
        CompoundTag curioSlot = new CompoundTag();
        curioSlot.putInt("Slot", 0);
        curioSlot.put("Stack", stack("alltheores:silver_ingot", 3));
        ListTag curioItems = new ListTag();
        curioItems.add(curioSlot);
        CompoundTag curioStacks = new CompoundTag();
        curioStacks.put("Items", curioItems);
        CompoundTag back = new CompoundTag();
        back.put("Stacks", curioStacks);
        CompoundTag backWrap = new CompoundTag();
        backWrap.put("back", back);
        ListTag curiosList = new ListTag();
        curiosList.add(backWrap);
        CompoundTag curiosInv = new CompoundTag();
        curiosInv.put("Curios", curiosList);
        CompoundTag attachments = new CompoundTag();
        attachments.put("curios:inventory", curiosInv);
        CompoundTag player = new CompoundTag();
        player.put("Inventory", new ListTag());
        player.put("neoforge:attachments", attachments);
        Path playerFile = world.resolve("players/data/fd5e2939-7c91-4c0f-9398-a01fd08cabe3.dat");
        NbtIo.writeCompressed(player, playerFile);

        // 3. Dank Storage SavedData (oversized count)
        ListTag dankItems = new ListTag();
        dankItems.add(slottedStack(0, "alltheores:osmium_ingot", 100_000));
        CompoundTag dankContents = new CompoundTag();
        dankContents.put("Items", dankItems);
        CompoundTag dankRec = new CompoundTag();
        dankRec.putInt("id", 1);
        dankRec.put("contents", dankContents);
        ListTag dankDatas = new ListTag();
        dankDatas.add(dankRec);
        CompoundTag dankData = new CompoundTag();
        dankData.put("datas", dankDatas);
        CompoundTag dankRoot = new CompoundTag();
        dankRoot.put("data", dankData);
        Path dankFile = world.resolve("data/dankstorage/datas.dat");
        NbtIo.writeCompressed(dankRoot, dankFile);

        // 4. Araxer's Bestiary ObservedDropsData
        CompoundTag drop = new CompoundTag();
        drop.putString("ItemId", "alltheores:osmium_ingot");
        drop.putInt("Frequency", 2);
        ListTag drops = new ListTag();
        drops.add(drop);
        CompoundTag comp = new CompoundTag();
        comp.putString("ItemId", "alltheores:osmium_ingot");
        comp.putFloat("Chance", 0.25f);
        ListTag compList = new ListTag();
        compList.add(comp);
        CompoundTag lastComputed = new CompoundTag();
        lastComputed.put("Items", compList);
        CompoundTag entityDrop = new CompoundTag();
        entityDrop.putString("EntityId", "minecraft:zombie");
        entityDrop.put("ItemDrops", drops);
        entityDrop.put("LastComputed", lastComputed);
        ListTag entityDrops = new ListTag();
        entityDrops.add(entityDrop);
        CompoundTag bestiaryData = new CompoundTag();
        bestiaryData.put("EntityDrops", entityDrops);
        CompoundTag bestiaryRoot = new CompoundTag();
        bestiaryRoot.put("data", bestiaryData);
        Path bestiaryFile = world.resolve("data/araxers_bestiary/araxers_bestiary_observed_drops.dat");
        NbtIo.writeCompressed(bestiaryRoot, bestiaryFile);

        // 5. Lootr section file (top-level ListTag under "data")
        ListTag lootInv = new ListTag();
        lootInv.add(stack("jaopca:dusts.osmium", 5));
        CompoundTag lootInvs = new CompoundTag();
        lootInvs.put("fd5e2939-7c91-4c0f-9398-a01fd08cabe3", lootInv);
        CompoundTag lootInfo = new CompoundTag();
        lootInfo.putString("type", "lootr:barrel");
        lootInfo.putIntArray("uuid", new int[] {7, 8, 9, 10});
        CompoundTag lootStore = new CompoundTag();
        lootStore.putBoolean("hasInventories", true);
        lootStore.put("info", lootInfo);
        lootStore.put("inventories", lootInvs);
        ListTag lootDataList = new ListTag();
        lootDataList.add(lootStore);
        CompoundTag lootRoot = new CompoundTag();
        lootRoot.putInt("DataVersion", 4790);
        lootRoot.put("data", lootDataList);
        Path lootFile = world.resolve("data/lootr/0/0.dat");
        NbtIo.writeCompressed(lootRoot, lootFile);

        WorldMappings mappings = new WorldMappings(
            FORWARD_ITEMS, FORWARD_BLOCKS, RETURN_ITEMS, Map.of(), Map.of(), Map.of(), Map.of());
        MigrationProgress noop = ignored -> {};
        String result = WorldTransaction.execute(world, mappings, false, 0L, noop,
            staged -> new WorldFiles(staged, mappings, false, RETIRING, noop).convert());
        assertTrue(result.startsWith("READY install\n"), result);

        // Verify all 5 files migrated cleanly on disk
        CompoundTag afterDeath = NbtIo.readCompressed(deathFile, NbtAccounter.create(16L << 20));
        assertEquals("resourceunified:osmium_ingot",
            afterDeath.getListOrEmpty("MainInventory").getCompound(21).orElseThrow().getStringOr("id", ""));
        assertEquals("resourceunified:osmium_dust",
            afterDeath.getListOrEmpty("Equipment").getCompound(0).orElseThrow().getCompoundOrEmpty("item").getStringOr("id", ""));

        CompoundTag afterPlayer = NbtIo.readCompressed(playerFile, NbtAccounter.create(16L << 20));
        assertEquals("resourceunified:silver_ingot",
            afterPlayer.getCompoundOrEmpty("neoforge:attachments").getCompoundOrEmpty("curios:inventory")
                .getListOrEmpty("Curios").getCompound(0).orElseThrow().getCompoundOrEmpty("back")
                .getCompoundOrEmpty("Stacks").getListOrEmpty("Items").getCompound(0).orElseThrow()
                .getCompoundOrEmpty("Stack").getStringOr("id", ""));

        CompoundTag afterDank = NbtIo.readCompressed(dankFile, NbtAccounter.create(16L << 20));
        CompoundTag afterDankItem = afterDank.getCompoundOrEmpty("data").getListOrEmpty("datas")
            .getCompound(0).orElseThrow().getCompoundOrEmpty("contents").getListOrEmpty("Items").getCompound(0).orElseThrow();
        assertEquals("resourceunified:osmium_ingot", afterDankItem.getStringOr("id", ""));
        assertEquals(100_000, afterDankItem.getIntOr("count", 0));

        CompoundTag afterBestiary = NbtIo.readCompressed(bestiaryFile, NbtAccounter.create(16L << 20));
        assertEquals("resourceunified:osmium_ingot",
            afterBestiary.getCompoundOrEmpty("data").getListOrEmpty("EntityDrops").getCompound(0).orElseThrow()
                .getCompoundOrEmpty("LastComputed").getListOrEmpty("Items").getCompound(0).orElseThrow()
                .getStringOr("ItemId", ""));

        CompoundTag afterLootr = NbtIo.readCompressed(lootFile, NbtAccounter.create(16L << 20));
        assertEquals("resourceunified:osmium_dust",
            afterLootr.getListOrEmpty("data").getCompound(0).orElseThrow().getCompoundOrEmpty("inventories")
                .getListOrEmpty("fd5e2939-7c91-4c0f-9398-a01fd08cabe3").getCompound(0).orElseThrow()
                .getStringOr("id", ""));
    }
}
