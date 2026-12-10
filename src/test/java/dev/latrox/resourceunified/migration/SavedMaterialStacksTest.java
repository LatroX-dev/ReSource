package dev.latrox.resourceunified.migration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class SavedMaterialStacksTest {
    @Test
    void visitsAllSophisticatedStorageContainerTypesAndPreservesOversizedCounts() {
        for (String type : List.of(
                "sophisticatedstorage:chest",
                "sophisticatedstorage:barrel",
                "sophisticatedstorage:limited_barrel",
                "sophisticatedstorage:shulker_box")) {
            CompoundTag entity = new CompoundTag();
            entity.putString("id", type);
            CompoundTag stack = item("mekanism:ingot_tin", 5000);
            ListTag stacks = new ListTag();
            stacks.add(stack);
            CompoundTag inv = new CompoundTag();
            inv.put("stacks", stacks);
            CompoundTag contents = new CompoundTag();
            contents.put("inventory", inv);
            CompoundTag wrapper = new CompoundTag();
            wrapper.put("contents", contents);
            entity.put("storageWrapper", wrapper);

            assertTrue(SavedMaterialStacks.supportsBlockInventory(entity), type);
            List<String> seen = new ArrayList<>();
            assertTrue(SavedMaterialStacks.visitModChestSlots(entity, visited -> {
                seen.add(visited.getStringOr("id", ""));
                assertEquals(1, visited.getIntOr("count", -1));
                visited.putString("id", "resourceunified:tin_ingot");
            }), type);
            assertEquals(List.of("mekanism:ingot_tin"), seen);
            assertEquals("resourceunified:tin_ingot", stack.getStringOr("id", ""));
            assertEquals(5000, stack.getIntOr("count", -1));
        }
    }

    @Test
    void supportsFunctionalStorageDrawersCompactingArmoryPickedUpAndEnderData() {
        // 1. Standard wooden/framed drawer (Titanium 4.0.16 wraps @Save fields inside TitaniumData)
        CompoundTag drawer = new CompoundTag();
        drawer.putString("id", "functionalstorage:oak_1");
        CompoundTag slot0 = new CompoundTag();
        slot0.put("Stack", item("mekanism:ingot_tin", 1));
        slot0.putInt("Amount", 4096);
        CompoundTag bigItems = new CompoundTag();
        bigItems.put("0", slot0);
        CompoundTag handler = new CompoundTag();
        handler.put("BigItems", bigItems);
        CompoundTag titaniumData = new CompoundTag();
        titaniumData.put("handler", handler);
        drawer.put("TitaniumData", titaniumData);

        assertTrue(SavedMaterialStacks.supportsBlockInventory(drawer));
        CompoundTag chunk = chunkWithBlockEntity(drawer);
        assertTrue(MaterialNbt.rewrite(chunk, Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot"), Map.of(), false));
        assertEquals("resourceunified:tin_ingot", slot0.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals(4096, slot0.getIntOr("Amount", -1));

        // 2. Compacting drawer (Parent + BigItems tiers)
        CompoundTag compacting = new CompoundTag();
        compacting.putString("id", "functionalstorage:compacting_drawer");
        CompoundTag cHandler = new CompoundTag();
        cHandler.put("Parent", item("mekanism:block_tin", 1));
        cHandler.putInt("Amount", 8100);
        CompoundTag cBig = new CompoundTag();
        CompoundTag t0 = new CompoundTag(); t0.put("Stack", item("mekanism:nugget_tin", 1)); t0.putInt("Amount", 9);
        CompoundTag t1 = new CompoundTag(); t1.put("Stack", item("mekanism:ingot_tin", 1)); t1.putInt("Amount", 1);
        CompoundTag t2 = new CompoundTag(); t2.put("Stack", item("mekanism:block_tin", 1)); t2.putInt("Amount", 1);
        cBig.put("0", t0); cBig.put("1", t1); cBig.put("2", t2);
        cHandler.put("BigItems", cBig);
        compacting.put("handler", cHandler);

        Map<String, String> rules = Map.of(
            "mekanism:nugget_tin", "resourceunified:tin_nugget",
            "mekanism:ingot_tin", "resourceunified:tin_ingot",
            "mekanism:block_tin", "resourceunified:tin_block");
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(compacting), rules, Map.of(), false));
        assertEquals("resourceunified:tin_block", cHandler.getCompoundOrEmpty("Parent").getStringOr("id", ""));
        assertEquals("resourceunified:tin_nugget", t0.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", t1.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", t2.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals(8100, cHandler.getIntOr("Amount", -1));

        // 3. Armory cabinet
        CompoundTag armory = new CompoundTag();
        armory.putString("id", "functionalstorage:armory_cabinet");
        CompoundTag aHandler = new CompoundTag();
        aHandler.put("0", item("mekanism:ingot_tin", 1));
        armory.put("handler", aHandler);
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(armory), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", aHandler.getCompoundOrEmpty("0").getStringOr("id", ""));

        // 4. Picked-up drawer inside a chest via functionalstorage:tile component
        CompoundTag pickedItem = item("functionalstorage:oak_1", 1);
        CompoundTag pickedTile = new CompoundTag();
        CompoundTag pickedSlot = new CompoundTag();
        pickedSlot.put("Stack", item("mekanism:ingot_tin", 1));
        pickedSlot.putInt("Amount", 512);
        CompoundTag pickedBig = new CompoundTag();
        pickedBig.put("0", pickedSlot);
        CompoundTag pickedHandler = new CompoundTag();
        pickedHandler.put("BigItems", pickedBig);
        pickedTile.put("handler", pickedHandler);
        CompoundTag pickedComponents = new CompoundTag();
        pickedComponents.put("functionalstorage:tile", pickedTile);
        pickedItem.put("components", pickedComponents);
        assertTrue(MaterialNbt.rewrite(chunkWithChestHolding(pickedItem), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", pickedSlot.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals(512, pickedSlot.getIntOr("Amount", -1));

        // 5. Ender Drawer SavedData (data/functionalstorage/ender.dat)
        CompoundTag enderRoot = new CompoundTag();
        CompoundTag enderData = new CompoundTag();
        CompoundTag enderMap = new CompoundTag();
        CompoundTag freqHandler = new CompoundTag();
        CompoundTag freqSlot = new CompoundTag();
        freqSlot.put("Stack", item("mekanism:ingot_tin", 1));
        freqSlot.putInt("Amount", 10000);
        CompoundTag freqBig = new CompoundTag();
        freqBig.put("0", freqSlot);
        freqHandler.put("BigItems", freqBig);
        enderMap.put("tin-freq-1", freqHandler);
        enderData.put("Ender", enderMap);
        enderRoot.put("data", enderData);
        assertTrue(MaterialNbt.rewrite(enderRoot, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", freqSlot.getCompoundOrEmpty("Stack").getStringOr("id", ""));
        assertEquals(10000, freqSlot.getIntOr("Amount", -1));
    }

    @Test
    void supportsStorageDrawersStandardFractionalTapedAndDetached() {
        Map<String, String> rules = Map.of(
            "mekanism:ingot_tin", "resourceunified:tin_ingot",
            "mekanism:block_tin", "resourceunified:tin_block",
            "mekanism:nugget_tin", "resourceunified:tin_nugget");

        // 1. Standard drawer
        CompoundTag stdDrawer = new CompoundTag();
        stdDrawer.putString("id", "storagedrawers:standard_drawers_4");
        ListTag slots = new ListTag();
        CompoundTag s0 = new CompoundTag();
        s0.put("Item", item("mekanism:ingot_tin", 1));
        s0.putInt("Count", 2048);
        s0.putBoolean("Missing", false);
        slots.add(s0);
        stdDrawer.put("Drawers", slots);
        assertTrue(SavedMaterialStacks.supportsBlockInventory(stdDrawer));
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(stdDrawer), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", s0.getCompoundOrEmpty("Item").getStringOr("id", ""));
        assertEquals(2048, s0.getIntOr("Count", -1));

        // 2. Fractional (compacting) drawer
        CompoundTag fracDrawer = new CompoundTag();
        fracDrawer.putString("id", "storagedrawers:fractional_drawers_3");
        CompoundTag fracGroup = new CompoundTag();
        fracGroup.putInt("Count", 900);
        ListTag fracItems = new ListTag();
        CompoundTag f0 = new CompoundTag(); f0.put("Item", item("mekanism:block_tin", 1)); f0.putByte("Slot", (byte) 0); f0.putInt("Conv", 81);
        CompoundTag f1 = new CompoundTag(); f1.put("Item", item("mekanism:ingot_tin", 1)); f1.putByte("Slot", (byte) 1); f1.putInt("Conv", 9);
        CompoundTag f2 = new CompoundTag(); f2.put("Item", item("mekanism:nugget_tin", 1)); f2.putByte("Slot", (byte) 2); f2.putInt("Conv", 1);
        fracItems.add(f0); fracItems.add(f1); fracItems.add(f2);
        fracGroup.put("Items", fracItems);
        fracDrawer.put("Drawers", fracGroup);
        assertTrue(SavedMaterialStacks.supportsBlockInventory(fracDrawer));
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(fracDrawer), rules, Map.of(), false));
        assertEquals("resourceunified:tin_block", f0.getCompoundOrEmpty("Item").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", f1.getCompoundOrEmpty("Item").getStringOr("id", ""));
        assertEquals("resourceunified:tin_nugget", f2.getCompoundOrEmpty("Item").getStringOr("id", ""));
        assertEquals(900, fracGroup.getIntOr("Count", -1));

        // 3. Detached drawer inside a chest
        CompoundTag detachedItem = item("storagedrawers:detached_drawer", 1);
        CompoundTag detachedComp = new CompoundTag();
        detachedComp.put("item", item("mekanism:ingot_tin", 1));
        detachedComp.putInt("itemCount", 777);
        CompoundTag comps = new CompoundTag();
        comps.put("storagedrawers:detached_drawer_content", detachedComp);
        detachedItem.put("components", comps);
        assertTrue(MaterialNbt.rewrite(chunkWithChestHolding(detachedItem), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", detachedComp.getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals(777, detachedComp.getIntOr("itemCount", -1));
    }

    @Test
    void supportsSophisticatedBackpacksSavedDataAndOversizedStackCounts() {
        Map<String, String> rules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");

        // Current MC 26.1.2 UUID-map BackpackStorage format with oversized stack count
        CompoundTag stack = item("mekanism:ingot_tin", 2048);
        ListTag stacks = new ListTag();
        stacks.add(stack);
        CompoundTag inv = new CompoundTag();
        inv.put("stacks", stacks);
        CompoundTag container = new CompoundTag();
        container.put("inventory", inv);
        CompoundTag bpMap = new CompoundTag();
        bpMap.put("11111111-2222-3333-4444-555555555555", container);
        CompoundTag data = new CompoundTag();
        data.put("backpackContents", bpMap);
        CompoundTag root = new CompoundTag();
        root.put("data", data);

        assertTrue(MaterialNbt.rewrite(root, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", stack.getStringOr("id", ""));
        assertEquals(2048, stack.getIntOr("count", -1));

        // Legacy list BackpackStorage format
        CompoundTag legacyStack = item("mekanism:ingot_tin", 1024);
        ListTag legacyItems = new ListTag();
        legacyItems.add(legacyStack);
        CompoundTag legacyInv = new CompoundTag();
        legacyInv.put("Items", legacyItems);
        CompoundTag legacyContents = new CompoundTag();
        legacyContents.put("inventory", legacyInv);
        CompoundTag legacyEntry = new CompoundTag();
        legacyEntry.put("contents", legacyContents);
        ListTag legacyList = new ListTag();
        legacyList.add(legacyEntry);
        CompoundTag legacyData = new CompoundTag();
        legacyData.put("backpackContents", legacyList);
        CompoundTag legacyRoot = new CompoundTag();
        legacyRoot.put("data", legacyData);

        assertTrue(MaterialNbt.rewrite(legacyRoot, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", legacyStack.getStringOr("id", ""));
        assertEquals(1024, legacyStack.getIntOr("count", -1));

        // Placed backpack block entity
        CompoundTag placedBp = new CompoundTag();
        placedBp.putString("id", "sophisticatedbackpacks:backpack");
        placedBp.put("backpackData", item("sophisticatedbackpacks:backpack", 1));
        assertTrue(SavedMaterialStacks.supportsBlockInventory(placedBp));
    }

    @Test
    void worldTransactionSupportsSymlinkedParentSavesDirAndRejectsInternalSymlinks(@TempDir Path tempDir) throws Exception {
        Path realSaves = Files.createDirectory(tempDir.resolve("real_saves"));
        Path symlinkSaves;
        try {
            symlinkSaves = Files.createSymbolicLink(tempDir.resolve("saves"), realSaves);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "OS/user cannot create symlinks: " + e.getMessage());
            return;
        }
        Path world = Files.createDirectory(symlinkSaves.resolve("TestWorld"));
        Path levelDat = world.resolve("level.dat");
        Files.writeString(levelDat, "initial");

        // History / stale WORKING cleanup should work cleanly under a symlinked saves/ directory.
        Path hist = WorldTransaction.history(world);
        Files.createDirectories(hist);
        String orphanRun = java.util.UUID.randomUUID().toString();
        Files.createDirectories(hist.resolve(orphanRun).resolve("backup"));
        Files.writeString(hist.resolve("last-result.txt"), "WORKING " + orphanRun + "\n");
        assertFalse(WorldTransaction.recover(world));
        assertTrue(Files.readString(hist.resolve("last-result.txt")).startsWith("INTERRUPTED"));
        assertFalse(Files.exists(hist.resolve(orphanRun)));

        // Direct symlinked world folder must be refused before any transaction starts.
        Path linkedWorld = Files.createSymbolicLink(tempDir.resolve("linked_world"), world);
        assertThrows(java.io.IOException.class,
            () -> WorldTransaction.preview(linkedWorld, null, false));
    }

    @Test
    void qioKeepsSealedParcelsIntactWithoutStrippingCount() {
        CompoundTag sealedParcel = new CompoundTag();
        sealedParcel.putString("id", "resourceunified:preserved_material");
        CompoundTag original = new CompoundTag();
        original.putString("id", "othermod:tin_ingot");
        original.putInt("count", 80);
        CompoundTag payload = new CompoundTag();
        payload.putInt("schema", 1);
        payload.putBoolean("sealed", true);
        payload.put("original", original);
        CompoundTag customData = new CompoundTag();
        customData.put("resourceunified:preserved_material", payload);
        CompoundTag components = new CompoundTag();
        components.put("minecraft:custom_data", customData);
        sealedParcel.put("components", components);

        CompoundTag items = new CompoundTag();
        items.put("00000000-0000-0000-0000-000000000001", sealedParcel);
        CompoundTag data = new CompoundTag();
        data.put("items", items);
        CompoundTag root = new CompoundTag();
        root.put("data", data);

        boolean changed = SavedQioMaterials.visit(root, unit -> {
            unit.putString("id", "othermod:tin_ingot");
            unit.putInt("count", 80);
        });
        assertFalse(changed);
        assertEquals("resourceunified:preserved_material",
            items.getCompoundOrEmpty("00000000-0000-0000-0000-000000000001").getStringOr("id", ""));
    }

    @Test
    void compactingAndFractionalDrawersProtectTierRatiosAndDetachedDrawerScalesItemCount() {
        // 1. Functional Storage compacting drawer: BigItems[0].Amount is tier ratio (9), NOT item count.
        CompoundTag sealed = sealedParcel("othermod:tin_ingot", 80);
        CompoundTag bigSlot = new CompoundTag();
        bigSlot.put("Stack", sealed.copy());
        bigSlot.putInt("Amount", 9);
        CompoundTag bigItems = new CompoundTag();
        bigItems.put("0", bigSlot);
        CompoundTag handler = new CompoundTag();
        handler.put("BigItems", bigItems);
        handler.put("Parent", item("othermod:tin_block", 1));
        handler.putInt("Amount", 500);
        CompoundTag compactingBe = new CompoundTag();
        compactingBe.putString("id", "functionalstorage:compacting_drawer");
        compactingBe.put("handler", handler);

        SavedDrawerAndBackpackMaterials.visitBlockEntity(compactingBe, unit -> {
            if ("resourceunified:preserved_material".equals(unit.getStringOr("id", ""))) {
                unit.putString("id", "othermod:tin_ingot");
                unit.putInt("count", 80);
            }
        });
        // Tier divisor MUST stay 9 and sealed parcel stays sealed.
        assertEquals(9, bigSlot.getIntOr("Amount", -1));
        assertEquals("resourceunified:preserved_material", bigSlot.getCompoundOrEmpty("Stack").getStringOr("id", ""));

        // 2. Storage Drawers detached drawer: itemCount MUST scale when a sealed parcel unwraps.
        CompoundTag detached = new CompoundTag();
        detached.put("item", sealed.copy());
        detached.putInt("itemCount", 5);
        SavedDrawerAndBackpackMaterials.visitDetachedDrawer(detached, unit -> {
            unit.keySet().clear();
            unit.putString("id", "othermod:tin_ingot");
            unit.putInt("count", 80);
        });
        assertEquals("othermod:tin_ingot", detached.getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals(400, detached.getIntOr("itemCount", -1));
        assertEquals(1, detached.getCompoundOrEmpty("item").getIntOr("count", -1));
    }

    @Test
    void pickedUpMekanismItemsComponentScalesSealedParcelsAndSurvivesOverflow() {
        CompoundTag stored = new CompoundTag();
        stored.put("type", sealedParcel("othermod:tin_ingot", 10));
        stored.putLong("amount", 100L);
        CompoundTag overflowStored = new CompoundTag();
        overflowStored.put("type", sealedParcel("othermod:tin_ingot", 10));
        overflowStored.putLong("amount", Long.MAX_VALUE);

        ListTag containers = new ListTag();
        containers.add(stored);
        containers.add(overflowStored);
        CompoundTag attached = new CompoundTag();
        attached.put("containers", containers);

        CompoundTag binComponents = new CompoundTag();
        binComponents.put("mekanism:items", attached);
        CompoundTag binStack = item("mekanism:ultimate_bin", 1);
        binStack.put("components", binComponents);

        SavedMaterialStacks.visitStack(binStack, unit -> {
            if ("resourceunified:preserved_material".equals(unit.getStringOr("id", ""))) {
                unit.keySet().clear();
                unit.putString("id", "othermod:tin_ingot");
                unit.putInt("count", 10);
            }
        });
        // Normal slot scaled cleanly: 100 * 10 = 1000
        assertEquals("othermod:tin_ingot", stored.getCompoundOrEmpty("type").getStringOr("id", ""));
        assertEquals(1000L, stored.getLongOr("amount", -1L));
        // Overflow slot stayed safely sealed instead of throwing ArithmeticException!
        assertEquals("resourceunified:preserved_material", overflowStored.getCompoundOrEmpty("type").getStringOr("id", ""));
        assertEquals(Long.MAX_VALUE, overflowStored.getLongOr("amount", -1L));
    }

    @Test
    void materialNbtRemainingRejectsUndecodedStoredMaterialTokenOnRemove() {
        CompoundTag stored = new CompoundTag();
        stored.putString("id", "resourceunified:tin_ingot");
        stored.putInt("sealed_count", 120);
        CompoundTag customData = new CompoundTag();
        customData.put(PortableMaterialStacks.KEY, stored);
        CompoundTag comps = new CompoundTag();
        comps.put("minecraft:custom_data", customData);
        CompoundTag token = item("minecraft:debug_stick", 1);
        token.put("components", comps);
        // Put token in an unknown/unhandled container field so decoders do not touch it.
        CompoundTag unknownBe = new CompoundTag();
        unknownBe.putString("id", "unknownmod:vault");
        unknownBe.put("held", token);
        CompoundTag chunk = chunkWithBlockEntity(unknownBe);

        var rules = new MaterialNbt.ItemRules(Map.of("resourceunified:tin_ingot", "mekanism:ingot_tin"), Map.of());
        assertThrows(IllegalStateException.class, () -> MaterialNbt.rewrite(chunk, rules, Map.of(), true, java.util.Set.of()));
    }

    @Test
    void worldTransactionCommitsReadOnlyFilesCleanly(@TempDir Path tempDir) throws Exception {
        Path world = Files.createDirectory(tempDir.resolve("ReadOnlyWorld"));
        Path roFile = world.resolve("readonly.txt");
        Files.writeString(roFile, "v1");
        boolean madeReadOnly = roFile.toFile().setReadOnly();
        try {
            WorldMappings empty = new WorldMappings(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
            String result = WorldTransaction.execute(world, empty, false, 0L, staged -> {
                Path stagedFile = staged.resolve("readonly.txt");
                stagedFile.toFile().setWritable(true);
                Files.writeString(stagedFile, "v2");
                if (madeReadOnly) stagedFile.toFile().setReadOnly();
                return "updated 1 file";
            });
            assertTrue(result.startsWith("READY install\n"));
            assertEquals("v2", Files.readString(roFile));
        } finally {
            roFile.toFile().setWritable(true);
        }
    }

    @Test
    void materialStatisticsStripsEphemeralPreservedCarriersOnRemove(@TempDir Path tempDir) throws Exception {
        Path stats = tempDir.resolve("player.json");
        Files.writeString(stats, """
            {
              "stats": {
                "minecraft:picked_up": {
                  "resourceunified:tin_ingot": 12,
                  "resourceunified:preserved_material": 3
                },
                "minecraft:mined": {
                  "resourceunified:preserved_ore": 1
                }
              }
            }
            """);
        boolean changed = MaterialStatistics.rewrite(
            stats,
            Map.of("resourceunified:tin_ingot", "mekanism:ingot_tin"),
            Map.of(),
            true);
        assertTrue(changed);
        String out = Files.readString(stats);
        assertTrue(out.contains("mekanism:ingot_tin"));
        assertFalse(out.contains("preserved_material"));
        assertFalse(out.contains("preserved_ore"));
    }

    @Test
    void savedAeMaterialsSupportsExtendedCellHolders() {
        for (String id : java.util.List.of("ae2:drive", "ae2:chest", "ae2:io_port", "ae2:cell_workbench", "extendedae:ex_drive")) {
            CompoundTag holder = new CompoundTag();
            holder.putString("id", id);
            assertTrue(SavedMaterialStacks.supportsBlockInventory(holder), id);
        }
    }

    @Test
    void preserveAndPortableTokenMaintainValidStackSizeInvariant() {
        // 1. Multi-item non-material stack: carrier keeps count=32 and MUST NOT set max_stack_size=1.
        CompoundTag multi = item("othermod:tin_ingot", 32);
        SavedMaterialStacks.preserve(multi);
        assertEquals("resourceunified:preserved_material", multi.getStringOr("id", ""));
        assertEquals(32, multi.getIntOr("count", -1));
        CompoundTag multiComps = multi.getCompoundOrEmpty("components");
        assertFalse(multiComps.contains("minecraft:max_stack_size"));
        assertFalse(multiComps.getCompoundOrEmpty("minecraft:custom_data")
            .getCompoundOrEmpty("resourceunified:preserved_material").getBooleanOr("sealed", false));

        // Encoding that preserved stack as a portable token MUST keep count=32 and max_stack_size >= 32 (64),
        // and round-trip cleanly back to preserved_material.
        CompoundTag multiToken = multi.copy();
        PortableMaterialStacks.encodeAsToken(multiToken);
        assertEquals("minecraft:debug_stick", multiToken.getStringOr("id", ""));
        assertEquals(32, multiToken.getIntOr("count", -1));
        assertEquals(64, multiToken.getCompoundOrEmpty("components").getIntOr("minecraft:max_stack_size", -1));
        assertTrue(PortableMaterialStacks.decode(multiToken));
        assertEquals("resourceunified:preserved_material", multiToken.getStringOr("id", ""));
        assertEquals(32, multiToken.getIntOr("count", -1));

        // 2. Count=1 non-material item: capped at max_stack_size=1 so unstackables cannot merge.
        CompoundTag single = item("othermod:special_tool", 1);
        SavedMaterialStacks.preserve(single);
        assertEquals(1, single.getIntOr("count", -1));
        assertEquals(1, single.getCompoundOrEmpty("components").getIntOr("minecraft:max_stack_size", -1));

        // 3. Damaged stack with count > 1: sealed at count=1 with max_stack_size=1 (MC validateStrict safe).
        CompoundTag damagedMulti = item("othermod:hammer", 5);
        CompoundTag dmgComps = new CompoundTag();
        dmgComps.putInt("minecraft:damage", 10);
        damagedMulti.put("components", dmgComps);
        SavedMaterialStacks.preserve(damagedMulti);
        assertEquals(1, damagedMulti.getIntOr("count", -1));
        assertEquals(1, damagedMulti.getCompoundOrEmpty("components").getIntOr("minecraft:max_stack_size", -1));
        assertTrue(damagedMulti.getCompoundOrEmpty("components")
            .getCompoundOrEmpty("minecraft:custom_data")
            .getCompoundOrEmpty("resourceunified:preserved_material")
            .getBooleanOr("sealed", false));

        // 4. Oversized stack (count=80): sealed at count=1 with max_stack_size=1 in both preserve and token.
        CompoundTag oversized = item("othermod:tin_ingot", 80);
        SavedMaterialStacks.preserve(oversized);
        assertEquals(1, oversized.getIntOr("count", -1));
        assertEquals(1, oversized.getCompoundOrEmpty("components").getIntOr("minecraft:max_stack_size", -1));

        CompoundTag oversizedToken = item("resourceunified:preserved_material", 80);
        PortableMaterialStacks.encodeAsToken(oversizedToken);
        assertEquals(1, oversizedToken.getIntOr("count", -1));
        assertEquals(1, oversizedToken.getCompoundOrEmpty("components").getIntOr("minecraft:max_stack_size", -1));
        assertTrue(PortableMaterialStacks.decode(oversizedToken));
        assertEquals("resourceunified:preserved_material", oversizedToken.getStringOr("id", ""));
        assertEquals(80, oversizedToken.getIntOr("count", -1));

        // 5. Damaged stack with count > 1 encoded as token: sealed cleanly and round-trips.
        CompoundTag damagedToken = item("resourceunified:preserved_material", 5);
        CompoundTag tokDmg = new CompoundTag();
        tokDmg.putInt("minecraft:damage", 3);
        damagedToken.put("components", tokDmg);
        PortableMaterialStacks.encodeAsToken(damagedToken);
        assertEquals(1, damagedToken.getIntOr("count", -1));
        assertEquals(1, damagedToken.getCompoundOrEmpty("components").getIntOr("minecraft:max_stack_size", -1));
        assertTrue(PortableMaterialStacks.decode(damagedToken));
        assertEquals("resourceunified:preserved_material", damagedToken.getStringOr("id", ""));
        assertEquals(5, damagedToken.getIntOr("count", -1));
    }

    @Test
    void ae2CellWorkbenchRewritesCellListInBothBlockInventoryAndMaterialNbt() {
        CompoundTag storedEntry = new CompoundTag();
        storedEntry.putString("#t", "ae2:i");
        storedEntry.putString("id", "mekanism:ingot_tin");
        storedEntry.putLong("#", 256L);
        ListTag stock = new ListTag();
        stock.add(storedEntry);
        CompoundTag cellComps = new CompoundTag();
        cellComps.put("ae2:storage_cell_inv", stock);
        CompoundTag cellStack = item("ae2:item_storage_cell_1k", 1);
        cellStack.put("components", cellComps);
        ListTag cellList = new ListTag();
        cellList.add(cellStack);
        CompoundTag workbench = new CompoundTag();
        workbench.putString("id", "ae2:cell_workbench");
        workbench.put("cell", cellList);

        // 1. SavedMaterialStacks.visitBlockInventory traverses "cell" list (not "inv") and its stock.
        List<String> visitedIds = new ArrayList<>();
        SavedMaterialStacks.visitBlockInventory(workbench.copy(), unit -> visitedIds.add(unit.getStringOr("id", "")));
        assertTrue(visitedIds.contains("mekanism:ingot_tin"), "Expected cell contents to be visited: " + visitedIds);

        // 2. MaterialNbt.rewrite rewrites cell partition filters inside ae2:cell_workbench's "cell" list.
        CompoundTag filterEntry = new CompoundTag();
        filterEntry.putString("#t", "ae2:i");
        filterEntry.putString("id", "mekanism:ingot_tin");
        ListTag filters = new ListTag();
        filters.add(filterEntry);
        CompoundTag filterCellComps = new CompoundTag();
        filterCellComps.put("ae2:storage_cell_config_inv", filters);
        CompoundTag filterCellStack = item("ae2:item_storage_cell_1k", 1);
        filterCellStack.put("components", filterCellComps);
        ListTag wbCells = new ListTag();
        wbCells.add(filterCellStack);
        CompoundTag workbench2 = new CompoundTag();
        workbench2.putString("id", "ae2:cell_workbench");
        workbench2.put("cell", wbCells);

        CompoundTag chunk = chunkWithBlockEntity(workbench2);
        assertTrue(MaterialNbt.rewrite(chunk, Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot"), Map.of(), false));
        assertEquals("resourceunified:tin_ingot",
            filterCellStack.getCompoundOrEmpty("components")
                .getListOrEmpty("ae2:storage_cell_config_inv")
                .getCompoundOrEmpty(0)
                .getStringOr("id", ""));
    }

    @Test
    void recoverUnreadablePlayerStacksSkipsPre1205LegacyStacks() {
        CompoundTag legacyStack = new CompoundTag();
        legacyStack.putString("id", "mekanism:ingot_tin");
        legacyStack.putByte("Count", (byte) 4);
        CompoundTag legacyTag = new CompoundTag();
        legacyTag.putInt("Damage", 0);
        legacyStack.put("tag", legacyTag);
        ListTag inv = new ListTag();
        inv.add(legacyStack);
        CompoundTag player = new CompoundTag();
        player.put("Inventory", inv);

        assertFalse(SavedMaterialStacks.recoverUnreadablePlayerStacks(player));
        assertEquals("mekanism:ingot_tin", legacyStack.getStringOr("id", ""));
        assertEquals((byte) 4, legacyStack.getByteOr("Count", (byte) -1));
    }

    @Test
    void materialOriginsRoundTripsPre118SingleEntry256LongSection() {
        // Pre-1.18 chunk layout: Level.Sections with 1-entry Palette and 256-long BlockStates.
        CompoundTag state = new CompoundTag();
        state.putString("Name", "mekanism:tin_ore");
        ListTag palette = new ListTag();
        palette.add(state);
        CompoundTag section = new CompoundTag();
        section.putByte("Y", (byte) 1);
        section.put("Palette", palette);
        section.putLongArray("BlockStates", new long[256]);
        ListTag sections = new ListTag();
        sections.add(section);
        CompoundTag level = new CompoundTag();
        level.put("Sections", sections);
        CompoundTag chunk = new CompoundTag();
        chunk.put("Level", level);

        Map<String, String> forwardBlocks = Map.of(
            "mekanism:tin_ore", "resourceunified:tin_ore",
            "ftbic:tin_ore", "resourceunified:tin_ore");
        Map<String, String> returnBlocks = Map.of("resourceunified:tin_ore", "ftbic:tin_ore");

        CompoundTag ledger = new CompoundTag();
        MaterialOrigins.capture(chunk, ledger, Map.of(), forwardBlocks, Map.of(), returnBlocks);
        assertFalse(ledger.isEmpty(), "Expected pre-1.18 1-entry 256-long section origin to be captured");

        // Forward rewrite changes palette entry to canonical block.
        state.putString("Name", "resourceunified:tin_ore");

        // Reverse restore must unpack the 256-long 1-entry section and restore mekanism:tin_ore!
        MaterialOrigins.RegistryAccess fakeRegistry = new MaterialOrigins.RegistryAccess() {
            @Override public boolean hasItem(net.minecraft.resources.Identifier id) { return true; }
            @Override public boolean hasBlock(net.minecraft.resources.Identifier id) { return true; }
            @Override public boolean blockRetainsProperties(net.minecraft.resources.Identifier id, CompoundTag st) { return true; }
        };
        assertTrue(MaterialOrigins.restore(chunk, ledger, Map.of(), forwardBlocks, Map.of(), returnBlocks, fakeRegistry));
        assertEquals("mekanism:tin_ore",
            section.getListOrEmpty("Palette").getCompoundOrEmpty(0).getStringOr("Name", ""));
        assertEquals(256, section.getLongArray("BlockStates").orElseThrow().length);
    }

    @Test
    void worldTransactionPreviewCleansUpReadOnlyFiles(@TempDir Path tempDir) throws Exception {
        Path world = Files.createDirectory(tempDir.resolve("PreviewRoWorld"));
        Path roFile = world.resolve("readonly.txt");
        Files.writeString(roFile, "locked");
        roFile.toFile().setReadOnly();
        try {
            WorldMappings empty = new WorldMappings(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
            String preview = WorldTransaction.preview(world, empty, false);
            assertNotNull(preview);
            assertEquals("locked", Files.readString(roFile));
        } finally {
            roFile.toFile().setWritable(true);
        }
    }

    @Test
    void materialNbtGenericMekanismFallbackRewritesStoredContainers() {
        // Mekanism block entities not in SavedMachineMaterials' explicit list still store typed
        // LargeResourceStack<ItemResource> slots in lowercase "items" -> [{slot, stored: {type, amount}}].
        CompoundTag stored = new CompoundTag();
        stored.put("type", item("mekanism:ingot_tin", 1));
        stored.putLong("amount", 128L);
        CompoundTag slot = new CompoundTag();
        slot.putInt("slot", 0);
        slot.put("stored", stored);
        ListTag items = new ListTag();
        items.add(slot);

        CompoundTag customMekBe = new CompoundTag();
        customMekBe.putString("id", "mekanism:custom_future_machine");
        customMekBe.put("items", items);

        assertTrue(MaterialNbt.rewrite(
            chunkWithBlockEntity(customMekBe),
            Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot"),
            Map.of(),
            false));
        assertEquals("resourceunified:tin_ingot", stored.getCompoundOrEmpty("type").getStringOr("id", ""));
        assertEquals(128L, stored.getLongOr("amount", -1L));
    }

    @Test
    void supportsSophisticatedStorageItemContentsSavedData() {
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_STORAGE_CONTENTS));

        CompoundTag stack = item("mekanism:ingot_tin", 4096);
        ListTag stacks = new ListTag();
        stacks.add(stack);
        CompoundTag inv = new CompoundTag();
        inv.put("stacks", stacks);
        CompoundTag container = new CompoundTag();
        container.put("inventory", inv);
        CompoundTag storageMap = new CompoundTag();
        storageMap.put("22222222-3333-4444-5555-666666666666", container);
        CompoundTag data = new CompoundTag();
        data.put("storageContents", storageMap);
        CompoundTag root = new CompoundTag();
        root.put("data", data);

        // Offline migration rewrites data.storageContents.<uuid>.inventory.stacks without throwing on remaining()
        assertTrue(MaterialNbt.rewrite(root, Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot"), Map.of(), false));
        assertEquals("resourceunified:tin_ingot", stack.getStringOr("id", ""));
        assertEquals(4096, stack.getIntOr("count", -1));

        // Runtime SavedData visit also reaches data.storageContents cleanly
        List<String> seen = new ArrayList<>();
        SavedDrawerAndBackpackMaterials.visitSavedData(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_STORAGE_CONTENTS,
            root,
            visited -> seen.add(visited.getStringOr("id", "")));
        assertEquals(List.of("resourceunified:tin_ingot"), seen);
    }

    @Test
    void supportsLockedMekanismBinsPlacedAndPickedUp() {
        Map<String, String> rules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");

        // 1. Placed locked Mekanism Bin (items[0].stored + items[0].lock_type)
        CompoundTag stored = new CompoundTag();
        CompoundTag storedType = new CompoundTag();
        storedType.putString("id", "mekanism:ingot_tin");
        stored.put("type", storedType);
        stored.putLong("amount", 1024L);
        CompoundTag lockType = new CompoundTag();
        lockType.putString("id", "mekanism:ingot_tin");
        CompoundTag slot = new CompoundTag();
        slot.putInt("container", 0);
        slot.put("stored", stored);
        slot.put("lock_type", lockType);
        ListTag items = new ListTag();
        items.add(slot);
        CompoundTag binBe = new CompoundTag();
        binBe.putString("id", "mekanism:ultimate_bin");
        binBe.put("items", items);

        // Runtime recovery visitor reaches both stored.type and lock_type
        List<String> runtimeSeen = new ArrayList<>();
        SavedMaterialStacks.visitBlockInventory(binBe.copy(), s -> runtimeSeen.add(s.getStringOr("id", "")));
        assertEquals(List.of("mekanism:ingot_tin", "mekanism:ingot_tin"), runtimeSeen);

        // Offline migration rewrites both stored.type and lock_type without leaving stray count on lock_type
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(binBe), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", storedType.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", lockType.getStringOr("id", ""));
        assertFalse(lockType.contains("count"));
        assertEquals(1024L, stored.getLongOr("amount", -1L));

        // 2. Picked-up locked Mekanism Bin inside a chest (components."mekanism:items" + components."mekanism:lock".output)
        CompoundTag pickedStored = new CompoundTag();
        CompoundTag pickedType = new CompoundTag();
        pickedType.putString("id", "mekanism:ingot_tin");
        pickedStored.put("type", pickedType);
        pickedStored.putLong("amount", 512L);
        ListTag containers = new ListTag();
        containers.add(pickedStored);
        CompoundTag mekItems = new CompoundTag();
        mekItems.put("containers", containers);
        CompoundTag lockOutput = new CompoundTag();
        lockOutput.putString("id", "mekanism:ingot_tin");
        CompoundTag mekLock = new CompoundTag();
        mekLock.put("output", lockOutput);
        CompoundTag comps = new CompoundTag();
        comps.put("mekanism:items", mekItems);
        comps.put("mekanism:lock", mekLock);
        CompoundTag pickedBin = item("mekanism:ultimate_bin", 1);
        pickedBin.put("components", comps);

        assertTrue(MaterialNbt.rewrite(chunkWithChestHolding(pickedBin), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", pickedType.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", lockOutput.getStringOr("id", ""));
        assertFalse(lockOutput.contains("count"));
        assertEquals(512L, pickedStored.getLongOr("amount", -1L));
    }

    @Test
    void sophisticatedOversizedMultiStacksDoNotGetCappedToMaxStackSizeOne() {
        // Placed Sophisticated chest with count=5000 external stack preserved & portable-tokenized
        CompoundTag stack = item("othermod:tin_ingot", 5000);
        ListTag stacks = new ListTag();
        stacks.add(stack);
        CompoundTag inv = new CompoundTag();
        inv.put("stacks", stacks);
        CompoundTag contents = new CompoundTag();
        contents.put("inventory", inv);
        CompoundTag wrapper = new CompoundTag();
        wrapper.put("contents", contents);
        CompoundTag chest = new CompoundTag();
        chest.putString("id", "sophisticatedstorage:chest");
        chest.put("storageWrapper", wrapper);

        assertTrue(SavedMaterialStacks.visitModChestSlots(chest, SavedMaterialStacks::preserve));
        assertEquals("resourceunified:preserved_material", stack.getStringOr("id", ""));
        assertEquals(5000, stack.getIntOr("count", -1));
        assertFalse(stack.getCompoundOrEmpty("components").contains("minecraft:max_stack_size"));

        // Now encode that preserved 5000-count stack as a portable token through Sophisticated storage
        assertTrue(SavedMaterialStacks.visitModChestSlots(chest, PortableMaterialStacks::encodeAsToken));
        assertEquals("minecraft:debug_stick", stack.getStringOr("id", ""));
        assertEquals(5000, stack.getIntOr("count", -1));
        assertEquals(64, stack.getCompoundOrEmpty("components").getIntOr("minecraft:max_stack_size", -1));

        // Decode back through Sophisticated storage -> restores preserved_material with count=5000 intact
        assertTrue(SavedMaterialStacks.visitModChestSlots(chest, PortableMaterialStacks::decode));
        assertEquals("resourceunified:preserved_material", stack.getStringOr("id", ""));
        assertEquals(5000, stack.getIntOr("count", -1));
    }

    @Test
    void supportsMekanismPersonalStorageSavedData() {
        var psId = net.minecraft.resources.Identifier.parse("mekanism:personal_storage/11111111-2222-3333-4444-555555555555");
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(psId));

        CompoundTag type = new CompoundTag();
        type.putString("id", "mekanism:ingot_tin");
        CompoundTag slot = new CompoundTag();
        slot.putInt("slot", 0);
        slot.put("type", type);
        slot.putLong("amount", 64L);
        ListTag slots = new ListTag();
        slots.add(slot);
        CompoundTag data = new CompoundTag();
        data.put("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", slots);
        CompoundTag root = new CompoundTag();
        root.put("data", data);

        // Offline migration rewrites data.<inv-uuid>[0].type.id without throwing in remaining() or leaving count
        assertTrue(MaterialNbt.rewrite(root, Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot"), Map.of(), false));
        assertEquals("resourceunified:tin_ingot", type.getStringOr("id", ""));
        assertEquals(64L, slot.getLongOr("amount", -1L));
        assertFalse(type.contains("count"));

        // Runtime SavedData visit reaches personal storage slots cleanly
        List<String> seen = new ArrayList<>();
        SavedDrawerAndBackpackMaterials.visitSavedData(psId, root, s -> seen.add(s.getStringOr("id", "")));
        assertEquals(List.of("resourceunified:tin_ingot"), seen);
    }

    @Test
    void supportsSophisticatedMemoryFiltersUpgradesAndUpgradeComponents() {
        Map<String, String> rules = Map.of(
            "mekanism:ingot_tin", "resourceunified:tin_ingot",
            "mekanism:raw_tin", "resourceunified:raw_tin");

        // Build an upgrade item with cooking_inventory, filter_attributes, input_item, and result_item
        CompoundTag cookSlot = new CompoundTag();
        cookSlot.putInt("slot", 0);
        cookSlot.put("item", item("mekanism:raw_tin", 16));
        ListTag cookingInv = new ListTag();
        cookingInv.add(cookSlot);

        CompoundTag filterSlot = new CompoundTag();
        filterSlot.putInt("slot", 0);
        filterSlot.put("item", item("mekanism:ingot_tin", 1));
        ListTag filterItems = new ListTag();
        filterItems.add(filterSlot);
        CompoundTag filterAttr = new CompoundTag();
        filterAttr.put("filter_items", filterItems);

        CompoundTag upgradeComps = new CompoundTag();
        upgradeComps.put("sophisticatedcore:cooking_inventory", cookingInv);
        upgradeComps.put("sophisticatedcore:filter_attributes", filterAttr);
        upgradeComps.put("sophisticatedcore:input_item", item("mekanism:raw_tin", 1));
        upgradeComps.put("sophisticatedcore:result_item", item("mekanism:ingot_tin", 1));
        CompoundTag upgradeItem = item("sophisticatedstorage:auto_smelting_upgrade", 1);
        upgradeItem.put("components", upgradeComps);

        ListTag upgradeStacks = new ListTag();
        upgradeStacks.add(upgradeItem);
        CompoundTag upgrades = new CompoundTag();
        upgrades.put("stacks", upgradeStacks);

        // Remembered memory slot filters (both bare Item.CODEC slotFilterItems and ItemStack slotFilterStacks)
        CompoundTag slotFilterItems = new CompoundTag();
        slotFilterItems.putString("0", "mekanism:ingot_tin");
        CompoundTag slotFilterStacks = new CompoundTag();
        slotFilterStacks.put("1", item("mekanism:raw_tin", 1));
        CompoundTag memory = new CompoundTag();
        memory.put("slotFilterItems", slotFilterItems);
        memory.put("slotFilterStacks", slotFilterStacks);
        CompoundTag categories = new CompoundTag();
        categories.put("memory", memory);
        CompoundTag settings = new CompoundTag();
        settings.put("categories", categories);

        CompoundTag contents = new CompoundTag();
        contents.put("upgrades", upgrades);
        contents.put("settings", settings);
        CompoundTag wrapper = new CompoundTag();
        wrapper.put("contents", contents);
        CompoundTag barrel = new CompoundTag();
        barrel.putString("id", "sophisticatedstorage:barrel");
        barrel.put("storageWrapper", wrapper);

        // Offline migration rewrites ALL subtrees cleanly without throwing in remaining()
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(barrel), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", slotFilterItems.getStringOr("0", ""));
        assertEquals("resourceunified:raw_tin", slotFilterStacks.getCompoundOrEmpty("1").getStringOr("id", ""));
        assertEquals("resourceunified:raw_tin", cookSlot.getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", filterSlot.getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:raw_tin", upgradeComps.getCompoundOrEmpty("sophisticatedcore:input_item").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", upgradeComps.getCompoundOrEmpty("sophisticatedcore:result_item").getStringOr("id", ""));

        // Bare Item.CODEC slotFilterItems MUST NOT be corrupted into a debug_stick token or preserved carrier
        slotFilterItems.putString("2", "othermod:missing_ingot");
        SavedMaterialStacks.visitBlockInventory(barrel, stack -> {
            if ("othermod:missing_ingot".equals(stack.getStringOr("id", ""))) {
                SavedMaterialStacks.preserve(stack);
            }
        });
        assertEquals("othermod:missing_ingot", slotFilterItems.getStringOr("2", ""));
    }

    @Test
    void supportsStorageDrawersFramedMaterialsPlacedAndPickedUp() {
        Map<String, String> rules = Map.of("mekanism:block_tin", "resourceunified:tin_block");

        // 1. Placed framed drawer (MatB/MatS/MatF/MatT)
        CompoundTag framedBe = new CompoundTag();
        framedBe.putString("id", "storagedrawers:standard_drawers_1");
        framedBe.put("MatB", item("mekanism:block_tin", 1));
        framedBe.put("MatS", item("mekanism:block_tin", 1));
        framedBe.put("MatF", item("minecraft:oak_planks", 1));
        framedBe.put("MatT", item("mekanism:block_tin", 1));

        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(framedBe), rules, Map.of(), false));
        assertEquals("resourceunified:tin_block", framedBe.getCompoundOrEmpty("MatB").getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", framedBe.getCompoundOrEmpty("MatS").getStringOr("id", ""));
        assertEquals("minecraft:oak_planks", framedBe.getCompoundOrEmpty("MatF").getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", framedBe.getCompoundOrEmpty("MatT").getStringOr("id", ""));

        // 2. Picked-up framed drawer inside a chest (components."storagedrawers:frame_data")
        CompoundTag frameData = new CompoundTag();
        frameData.put("base", item("mekanism:block_tin", 1));
        frameData.put("side", item("mekanism:block_tin", 1));
        frameData.put("front", item("minecraft:oak_planks", 1));
        frameData.put("trim", item("mekanism:block_tin", 1));
        CompoundTag comps = new CompoundTag();
        comps.put("storagedrawers:frame_data", frameData);
        CompoundTag pickedDrawer = item("storagedrawers:oak_full_drawers_1", 1);
        pickedDrawer.put("components", comps);

        assertTrue(MaterialNbt.rewrite(chunkWithChestHolding(pickedDrawer), rules, Map.of(), false));
        assertEquals("resourceunified:tin_block", frameData.getCompoundOrEmpty("base").getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", frameData.getCompoundOrEmpty("side").getStringOr("id", ""));
        assertEquals("minecraft:oak_planks", frameData.getCompoundOrEmpty("front").getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", frameData.getCompoundOrEmpty("trim").getStringOr("id", ""));
    }

    @Test
    void materialOriginsRoundTripsLockedMekanismBinPlacedAndPickedUp() {
        Map<String, String> forwardItems = Map.of(
            "alltheores:tin_ingot", "resourceunified:tin_ingot",
            "mekanism:ingot_tin", "resourceunified:tin_ingot");
        Map<String, String> returnItems = Map.of("resourceunified:tin_ingot", "mekanism:ingot_tin");

        // 1. Placed locked Mekanism Bin holding alltheores:tin_ingot
        CompoundTag storedType = new CompoundTag();
        storedType.putString("id", "alltheores:tin_ingot");
        CompoundTag stored = new CompoundTag();
        stored.put("type", storedType);
        stored.putLong("amount", 500L);
        CompoundTag lockType = new CompoundTag();
        lockType.putString("id", "alltheores:tin_ingot");
        CompoundTag slot = new CompoundTag();
        slot.putInt("container", 0);
        slot.put("stored", stored);
        slot.put("lock_type", lockType);
        ListTag items = new ListTag();
        items.add(slot);
        CompoundTag binBe = new CompoundTag();
        binBe.putString("id", "mekanism:ultimate_bin");
        binBe.putInt("x", 10);
        binBe.putInt("y", 64);
        binBe.putInt("z", 20);
        binBe.put("items", items);

        // 2. Picked-up locked Mekanism Bin inside a chest
        CompoundTag lockOutput = new CompoundTag();
        lockOutput.putString("id", "alltheores:tin_ingot");
        CompoundTag mekLock = new CompoundTag();
        mekLock.put("output", lockOutput);
        CompoundTag pickedComps = new CompoundTag();
        pickedComps.put("mekanism:lock", mekLock);
        CompoundTag pickedBin = item("mekanism:ultimate_bin", 1);
        pickedBin.put("components", pickedComps);
        CompoundTag chest = new CompoundTag();
        chest.putString("id", "minecraft:chest");
        chest.putInt("x", 12);
        chest.putInt("y", 64);
        chest.putInt("z", 20);
        ListTag chestItems = new ListTag();
        pickedBin.putByte("Slot", (byte) 0);
        chestItems.add(pickedBin);
        chest.put("Items", chestItems);

        CompoundTag chunk = new CompoundTag();
        ListTag bes = new ListTag();
        bes.add(binBe);
        bes.add(chest);
        chunk.put("block_entities", bes);

        CompoundTag ledger = new CompoundTag();
        MaterialOrigins.capture(chunk, ledger, forwardItems, Map.of(), returnItems, Map.of());
        assertFalse(ledger.isEmpty());

        assertTrue(MaterialNbt.rewrite(chunk, forwardItems, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", storedType.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", lockType.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", lockOutput.getStringOr("id", ""));

        MaterialOrigins.RegistryAccess fakeRegistry = new MaterialOrigins.RegistryAccess() {
            @Override public boolean hasItem(net.minecraft.resources.Identifier id) { return true; }
            @Override public boolean hasBlock(net.minecraft.resources.Identifier id) { return true; }
            @Override public boolean blockRetainsProperties(net.minecraft.resources.Identifier id, CompoundTag st) { return true; }
        };
        assertTrue(MaterialOrigins.restore(chunk, ledger, forwardItems, Map.of(), returnItems, Map.of(), fakeRegistry));
        assertEquals("alltheores:tin_ingot", storedType.getStringOr("id", ""));
        assertEquals("alltheores:tin_ingot", lockType.getStringOr("id", ""));
        assertEquals("alltheores:tin_ingot", lockOutput.getStringOr("id", ""));
    }

    @Test
    void supportsSophisticatedAlchemyListRenderDataAndStorageUpgradeComponents() {
        Map<String, String> rules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");

        // 1. Alchemy filter attributes (ListTag of {filter, condition, value}) + output_filter_attributes + tank_upgrades/containers
        CompoundTag alchemyEntry = new CompoundTag();
        alchemyEntry.put("filter", item("mekanism:ingot_tin", 1));
        alchemyEntry.putString("condition", "equal");
        ListTag alchemyList = new ListTag();
        alchemyList.add(alchemyEntry);

        CompoundTag outFilterSlot = new CompoundTag();
        outFilterSlot.putInt("slot", 0);
        outFilterSlot.put("item", item("mekanism:ingot_tin", 1));
        ListTag outFilterItems = new ListTag();
        outFilterItems.add(outFilterSlot);
        CompoundTag outFilterAttr = new CompoundTag();
        outFilterAttr.put("filter_items", outFilterItems);

        CompoundTag tankSlot = new CompoundTag();
        tankSlot.putInt("slot", 0);
        tankSlot.put("item", item("mekanism:ingot_tin", 1));
        ListTag tankContainers = new ListTag();
        tankContainers.add(tankSlot);

        CompoundTag upgradeComps = new CompoundTag();
        upgradeComps.put("sophisticatedcore:alchemy_filter_attributes", alchemyList);
        upgradeComps.put("sophisticatedstorage:output_filter_attributes", outFilterAttr);
        upgradeComps.put("sophisticatedstorage:tank_containers", tankContainers);
        CompoundTag upgradeStack = item("sophisticatedstorage:advanced_hopper_upgrade", 1);
        upgradeStack.put("components", upgradeComps);

        // 2. RenderData on storageWrapper.renderData (upgradeItems + display.displayItems[*].item)
        ListTag renderUpgrades = new ListTag();
        renderUpgrades.add(upgradeStack);
        CompoundTag dispItem = new CompoundTag();
        dispItem.putString("item", "mekanism:ingot_tin");
        ListTag dispItems = new ListTag();
        dispItems.add(dispItem);
        CompoundTag display = new CompoundTag();
        display.put("displayItems", dispItems);
        CompoundTag renderData = new CompoundTag();
        renderData.put("upgradeItems", renderUpgrades);
        renderData.put("display", display);

        CompoundTag wrapper = new CompoundTag();
        wrapper.put("renderData", renderData);
        CompoundTag chest = new CompoundTag();
        chest.putString("id", "sophisticatedstorage:chest");
        chest.put("storageWrapper", wrapper);

        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(chest), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", alchemyEntry.getCompoundOrEmpty("filter").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", outFilterSlot.getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", tankSlot.getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", dispItem.getStringOr("item", ""));

        // 3. Backpack item carrying sophisticatedcore:render_data component
        CompoundTag bpDisp = new CompoundTag();
        bpDisp.put("item", item("mekanism:ingot_tin", 1));
        ListTag bpDispList = new ListTag();
        bpDispList.add(bpDisp);
        CompoundTag bpDisplay = new CompoundTag();
        bpDisplay.put("displayItems", bpDispList);
        CompoundTag bpRender = new CompoundTag();
        bpRender.put("display", bpDisplay);
        CompoundTag bpComps = new CompoundTag();
        bpComps.put("sophisticatedcore:render_data", bpRender);
        CompoundTag bpItem = item("sophisticatedbackpacks:backpack", 1);
        bpItem.put("components", bpComps);

        assertTrue(MaterialNbt.rewrite(chunkWithChestHolding(bpItem), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", bpDisp.getCompoundOrEmpty("item").getStringOr("id", ""));
    }

    @Test
    void supportsStorageDrawersTrimControllerIoAndFramingTable() {
        Map<String, String> rules = Map.of("mekanism:block_tin", "resourceunified:tin_block");
        for (String id : List.of("storagedrawers:trim", "storagedrawers:controller", "storagedrawers:controller_io")) {
            CompoundTag be = new CompoundTag();
            be.putString("id", id);
            be.put("MatS", item("mekanism:block_tin", 1));
            assertTrue(SavedMaterialStacks.supportsBlockInventory(be), id);
            assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(be), rules, Map.of(), false), id);
            assertEquals("resourceunified:tin_block", be.getCompoundOrEmpty("MatS").getStringOr("id", ""), id);
        }

        CompoundTag framingTable = new CompoundTag();
        framingTable.putString("id", "storagedrawers:framing_table");
        framingTable.put("MatB", item("mekanism:block_tin", 1));
        framingTable.put("Input", item("mekanism:block_tin", 1));
        framingTable.put("Result", item("mekanism:block_tin", 1));
        assertTrue(SavedMaterialStacks.supportsBlockInventory(framingTable));
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(framingTable), rules, Map.of(), false));
        assertEquals("resourceunified:tin_block", framingTable.getCompoundOrEmpty("MatB").getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", framingTable.getCompoundOrEmpty("Input").getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", framingTable.getCompoundOrEmpty("Result").getStringOr("id", ""));
    }

    @Test
    void supportsMekanismFiltersWrapperQioDashboardOverflowAndCardboardBox() {
        Map<String, String> itemRules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");
        Map<String, String> blockRules = Map.of("mekanism:tin_ore", "resourceunified:tin_ore");

        // 1. Picked-up machine with mekanism:filters CompoundTag wrapper + mekanism:overflow + mekanism:qio_dashboard
        CompoundTag sorterFilter = new CompoundTag();
        sorterFilter.putString("type", "sorter_itemstack_filter");
        sorterFilter.put("target_stack", item("mekanism:ingot_tin", 1));
        ListTag filterList = new ListTag();
        filterList.add(sorterFilter);
        CompoundTag filterAware = new CompoundTag();
        filterAware.put("filters", filterList);

        CompoundTag dashType = new CompoundTag();
        dashType.putString("id", "mekanism:ingot_tin");
        CompoundTag dashSlot = new CompoundTag();
        dashSlot.put("type", dashType);
        dashSlot.putLong("amount", 32L);
        ListTag dashItems = new ListTag();
        dashItems.add(dashSlot);
        CompoundTag dashboard = new CompoundTag();
        dashboard.put("items", dashItems);

        CompoundTag overflowType = new CompoundTag();
        overflowType.putString("id", "mekanism:ingot_tin");
        CompoundTag overflowEntry = new CompoundTag();
        overflowEntry.put("type", overflowType);
        overflowEntry.putInt("count", 15);
        ListTag overflowList = new ListTag();
        overflowList.add(overflowEntry);

        CompoundTag itemComps = new CompoundTag();
        itemComps.put("mekanism:filters", filterAware);
        itemComps.put("mekanism:qio_dashboard", dashboard);
        itemComps.put("mekanism:overflow", overflowList);
        CompoundTag mekItem = item("mekanism:portable_qio_dashboard", 1);
        mekItem.put("components", itemComps);

        assertTrue(MaterialNbt.rewrite(chunkWithChestHolding(mekItem), itemRules, blockRules, false));
        assertEquals("resourceunified:tin_ingot", sorterFilter.getCompoundOrEmpty("target_stack").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", dashType.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", overflowType.getStringOr("id", ""));
        assertFalse(overflowType.contains("count"));
        assertEquals(15, overflowEntry.getIntOr("count", -1));

        // 2. Placed Cardboard Box with mekanism:block_data (state + boxed chest block_entity_tag)
        CompoundTag boxedState = new CompoundTag();
        boxedState.putString("Name", "mekanism:tin_ore");
        CompoundTag boxedChest = new CompoundTag();
        boxedChest.putString("id", "minecraft:chest");
        ListTag boxedItems = new ListTag();
        CompoundTag tinStack = item("mekanism:ingot_tin", 8);
        tinStack.putByte("Slot", (byte) 0);
        boxedItems.add(tinStack);
        boxedChest.put("Items", boxedItems);

        CompoundTag blockData = new CompoundTag();
        blockData.put("state", boxedState);
        blockData.put("block_entity_tag", boxedChest);
        CompoundTag boxComps = new CompoundTag();
        boxComps.put("mekanism:block_data", blockData);
        CompoundTag cardboardBoxBe = new CompoundTag();
        cardboardBoxBe.putString("id", "mekanism:cardboard_box");
        cardboardBoxBe.put("components", boxComps);

        assertTrue(SavedMaterialStacks.supportsBlockInventory(cardboardBoxBe));
        List<String> runtimeSeen = new ArrayList<>();
        SavedMaterialStacks.visitBlockInventory(cardboardBoxBe.copy(), s -> runtimeSeen.add(s.getStringOr("id", "")));
        assertEquals(List.of("mekanism:ingot_tin"), runtimeSeen);

        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(cardboardBoxBe), itemRules, blockRules, false));
        assertEquals("resourceunified:tin_ore", boxedState.getStringOr("Name", ""));
        assertEquals("resourceunified:tin_ingot", tinStack.getStringOr("id", ""));
    }

    @Test
    void supportsMekanismFormulaItemTargetRedstoneAdapterAndOredictionificator() {
        Map<String, String> rules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");

        // 1. Crafting Formula + QIO Redstone Adapter item components
        CompoundTag formulaItem = new CompoundTag();
        formulaItem.putString("id", "mekanism:ingot_tin");
        ListTag formulaItems = new ListTag();
        formulaItems.add(formulaItem);
        formulaItems.add(new CompoundTag()); // empty ItemResource slot
        CompoundTag formulaComp = new CompoundTag();
        formulaComp.put("items", formulaItems);
        formulaComp.putBoolean("invalid", false);

        CompoundTag itemTarget = new CompoundTag();
        itemTarget.putString("id", "mekanism:ingot_tin");

        CompoundTag comps = new CompoundTag();
        comps.put("mekanism:formula", formulaComp);
        comps.put("mekanism:item_target", itemTarget);
        CompoundTag stack = item("mekanism:crafting_formula", 1);
        stack.put("components", comps);

        assertTrue(MaterialNbt.rewrite(chunkWithChestHolding(stack), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", formulaItem.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", itemTarget.getStringOr("id", ""));

        // 2. Placed QIO Redstone Adapter (single_item) + Oredictionificator filter (selected)
        CompoundTag singleItem = new CompoundTag();
        singleItem.putString("id", "mekanism:ingot_tin");
        CompoundTag adapterBe = new CompoundTag();
        adapterBe.putString("id", "mekanism:qio_redstone_adapter");
        adapterBe.put("single_item", singleItem);

        CompoundTag oredictFilter = new CompoundTag();
        oredictFilter.putString("type", "oredictionificator_item_filter");
        oredictFilter.putString("filter", "c:ingots/tin");
        oredictFilter.putString("selected", "mekanism:ingot_tin");
        ListTag filters = new ListTag();
        filters.add(oredictFilter);
        CompoundTag oredictBe = new CompoundTag();
        oredictBe.putString("id", "mekanism:oredictionificator");
        oredictBe.put("filters", filters);

        CompoundTag chunk = new CompoundTag();
        ListTag bes = new ListTag();
        bes.add(adapterBe);
        bes.add(oredictBe);
        chunk.put("block_entities", bes);

        assertTrue(MaterialNbt.rewrite(chunk, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", singleItem.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", oredictFilter.getStringOr("selected", ""));
    }

    @Test
    void supportsMekanismDigitalMinerOverflowAndLogisticalTransporterTransitItems() {
        Map<String, String> rules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");

        // 1. Placed Digital Miner with overflow list
        CompoundTag overflowType = new CompoundTag();
        overflowType.putString("id", "mekanism:ingot_tin");
        CompoundTag overflowEntry = new CompoundTag();
        overflowEntry.put("type", overflowType);
        overflowEntry.putInt("count", 42);
        ListTag overflow = new ListTag();
        overflow.add(overflowEntry);
        CompoundTag minerBe = new CompoundTag();
        minerBe.putString("id", "mekanism:digital_miner");
        minerBe.put("overflow", overflow);

        // 2. Placed Logistical Transporter with in-transit items[*].item
        CompoundTag transitType = new CompoundTag();
        transitType.putString("id", "mekanism:ingot_tin");
        CompoundTag transitStack = new CompoundTag();
        transitStack.put("type", transitType);
        transitStack.putLong("amount", 16L);
        CompoundTag transitSlot = new CompoundTag();
        transitSlot.put("item", transitStack);
        ListTag transitItems = new ListTag();
        transitItems.add(transitSlot);
        CompoundTag transporterBe = new CompoundTag();
        transporterBe.putString("id", "mekanism:ultimate_logistical_transporter");
        transporterBe.put("items", transitItems);

        assertTrue(SavedMaterialStacks.supportsBlockInventory(minerBe));
        assertTrue(SavedMaterialStacks.supportsBlockInventory(transporterBe));

        List<String> runtimeSeen = new ArrayList<>();
        SavedMaterialStacks.visitBlockInventory(minerBe.copy(), s -> runtimeSeen.add(s.getStringOr("id", "")));
        SavedMaterialStacks.visitBlockInventory(transporterBe.copy(), s -> runtimeSeen.add(s.getStringOr("id", "")));
        assertEquals(List.of("mekanism:ingot_tin", "mekanism:ingot_tin"), runtimeSeen);

        CompoundTag chunk = new CompoundTag();
        ListTag bes = new ListTag();
        bes.add(minerBe);
        bes.add(transporterBe);
        chunk.put("block_entities", bes);
        assertTrue(MaterialNbt.rewrite(chunk, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", overflowType.getStringOr("id", ""));
        assertEquals(42, overflowEntry.getIntOr("count", -1));
        assertEquals("resourceunified:tin_ingot", transitType.getStringOr("id", ""));
        assertEquals(16L, transitStack.getLongOr("amount", -1L));
    }

    @Test
    void supportsMekanismConfigCardReplaceStackAndMinerReplaceTarget() {
        Map<String, String> rules = Map.of(
            "mekanism:ingot_tin", "resourceunified:tin_ingot",
            "mekanism:block_tin", "resourceunified:tin_block");

        // 1. Picked-up Configuration Card + Digital Miner replace_stack component
        CompoundTag cardFilter = new CompoundTag();
        cardFilter.putString("type", "miner_tag_filter");
        cardFilter.putString("tag", "c:ores/tin");
        cardFilter.putString("replace_target", "mekanism:block_tin");
        ListTag cardFilters = new ListTag();
        cardFilters.add(cardFilter);
        CompoundTag cardSingle = new CompoundTag();
        cardSingle.putString("id", "mekanism:ingot_tin");
        CompoundTag cardConfig = new CompoundTag();
        cardConfig.put("filters", cardFilters);
        cardConfig.put("single_item", cardSingle);
        cardConfig.putString("replace_target", "mekanism:block_tin");
        CompoundTag configData = new CompoundTag();
        configData.put("config", cardConfig);

        CompoundTag comps = new CompoundTag();
        comps.put("mekanism:configuration_data", configData);
        comps.putString("mekanism:replace_stack", "mekanism:block_tin");
        CompoundTag cardItem = item("mekanism:configuration_card", 1);
        cardItem.put("components", comps);

        assertTrue(MaterialNbt.rewrite(chunkWithChestHolding(cardItem), rules, Map.of(), false));
        assertEquals("resourceunified:tin_block", cardFilter.getStringOr("replace_target", ""));
        assertEquals("resourceunified:tin_ingot", cardSingle.getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", cardConfig.getStringOr("replace_target", ""));
        assertEquals("resourceunified:tin_block", comps.getStringOr("mekanism:replace_stack", ""));

        // 2. Placed Digital Miner with root replace_target + miner filter replace_target
        CompoundTag placedFilter = new CompoundTag();
        placedFilter.putString("type", "miner_itemstack_filter");
        placedFilter.put("target_stack", item("mekanism:ingot_tin", 1));
        placedFilter.putString("replace_target", "mekanism:block_tin");
        ListTag placedFilters = new ListTag();
        placedFilters.add(placedFilter);
        CompoundTag minerBe = new CompoundTag();
        minerBe.putString("id", "mekanism:digital_miner");
        minerBe.putString("replace_target", "mekanism:block_tin");
        minerBe.put("filters", placedFilters);

        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(minerBe), rules, Map.of(), false));
        assertEquals("resourceunified:tin_block", minerBe.getStringOr("replace_target", ""));
        assertEquals("resourceunified:tin_ingot", placedFilter.getCompoundOrEmpty("target_stack").getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", placedFilter.getStringOr("replace_target", ""));
    }

    @Test
    void supportsLinkedStorageGroupsInventoryFrequencyMovingStorageAndRobit() {
        Map<String, String> rules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");

        // 1. sophisticatedcore:linked_storage_groups
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_LINKED_STORAGE_GROUPS));
        CompoundTag linkedStack = item("mekanism:ingot_tin", 256);
        ListTag linkedStacks = new ListTag();
        linkedStacks.add(linkedStack);
        CompoundTag linkedInv = new CompoundTag();
        linkedInv.put("stacks", linkedStacks);
        CompoundTag linkedContents = new CompoundTag();
        linkedContents.put("inventory", linkedInv);
        CompoundTag group = new CompoundTag();
        group.putString("id", "33333333-4444-5555-6666-777777777777");
        group.put("contents", linkedContents);
        ListTag groups = new ListTag();
        groups.add(group);
        CompoundTag linkedData = new CompoundTag();
        linkedData.put("groups", groups);
        CompoundTag linkedRoot = new CompoundTag();
        linkedRoot.put("data", linkedData);
        assertTrue(MaterialNbt.rewrite(linkedRoot, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", linkedStack.getStringOr("id", ""));
        assertEquals(256, linkedStack.getIntOr("count", -1));

        // 2. mekanism:frequency/inventory/public
        var freqId = net.minecraft.resources.Identifier.parse("mekanism:frequency/inventory/public");
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(freqId));
        CompoundTag freqType = new CompoundTag();
        freqType.putString("id", "mekanism:ingot_tin");
        CompoundTag freqStored = new CompoundTag();
        freqStored.put("type", freqType);
        freqStored.putLong("amount", 64L);
        CompoundTag freqEntry = new CompoundTag();
        freqEntry.putString("name", "main");
        freqEntry.put("item", freqStored);
        ListTag freqList = new ListTag();
        freqList.add(freqEntry);
        CompoundTag freqData = new CompoundTag();
        freqData.put("freq_list", freqList);
        CompoundTag freqRoot = new CompoundTag();
        freqRoot.put("data", freqData);
        assertTrue(MaterialNbt.rewrite(freqRoot, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", freqType.getStringOr("id", ""));
        assertEquals(64L, freqStored.getLongOr("amount", -1L));

        // 3. sophisticatedstorageinmotion:moving_storage_data
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_MOVING_STORAGE));

        // 4. mekanism:robit entity
        CompoundTag robitType = new CompoundTag();
        robitType.putString("id", "mekanism:ingot_tin");
        CompoundTag robitStored = new CompoundTag();
        robitStored.put("type", robitType);
        robitStored.putLong("amount", 12L);
        CompoundTag robitSlot = new CompoundTag();
        robitSlot.putInt("container", 0);
        robitSlot.put("stored", robitStored);
        ListTag robitItems = new ListTag();
        robitItems.add(robitSlot);
        CompoundTag robit = new CompoundTag();
        robit.putString("id", "mekanism:robit");
        robit.put("items", robitItems);
        ListTag entities = new ListTag();
        entities.add(robit);
        CompoundTag entityChunk = new CompoundTag();
        entityChunk.put("Entities", entities);
        assertTrue(MaterialNbt.rewrite(entityChunk, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", robitType.getStringOr("id", ""));
        assertEquals(12L, robitStored.getLongOr("amount", -1L));
    }

    @Test
    void supportsSophisticatedTankFluidContainersAndDecorationTable() {
        Map<String, String> rules = Map.of(
            "mekanism:ingot_tin", "resourceunified:tin_ingot",
            "mekanism:block_tin", "resourceunified:tin_block");

        // 1. Placed sophisticatedstorage:tank with tankContents.tank.fluidContainers
        CompoundTag containerSlot = new CompoundTag();
        containerSlot.putInt("slot", 0);
        containerSlot.put("item", item("mekanism:ingot_tin", 1));
        ListTag fluidContainers = new ListTag();
        fluidContainers.add(containerSlot);
        CompoundTag tankData = new CompoundTag();
        tankData.put("fluidContainers", fluidContainers);
        CompoundTag tankContents = new CompoundTag();
        tankContents.put("tank", tankData);
        CompoundTag tankBe = new CompoundTag();
        tankBe.putString("id", "sophisticatedstorage:tank");
        tankBe.put("tankContents", tankContents);

        assertTrue(SavedMaterialStacks.supportsBlockInventory(tankBe));
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(tankBe), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", containerSlot.getCompoundOrEmpty("item").getStringOr("id", ""));

        // 2. Placed sophisticatedstorage:decoration_table
        CompoundTag decoStack = item("mekanism:block_tin", 4);
        ListTag decoStacks = new ListTag();
        decoStacks.add(decoStack);
        CompoundTag decoHandler = new CompoundTag();
        decoHandler.put("stacks", decoStacks);
        CompoundTag decoTable = new CompoundTag();
        decoTable.putString("id", "sophisticatedstorage:decoration_table");
        decoTable.put("decorativeBlocks", decoHandler);
        decoTable.put("result", item("mekanism:block_tin", 1));

        assertTrue(SavedMaterialStacks.supportsBlockInventory(decoTable));
        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(decoTable), rules, Map.of(), false));
        assertEquals("resourceunified:tin_block", decoStack.getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", decoTable.getCompoundOrEmpty("result").getStringOr("id", ""));
    }

    @Test
    void supportsLinkedGroupVirtualCarrierAdditionalBeDataAndInMotionEntities() {
        Map<String, String> rules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");

        // 1. Legacy linked_storage_groups ID supported + virtual_carrier (both Storage renderInfo & Backpack ItemStack)
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_LINKED_STORAGE_GROUPS_LEGACY));

        CompoundTag vcDispItem = new CompoundTag();
        vcDispItem.putString("item", "mekanism:ingot_tin");
        ListTag vcDispList = new ListTag();
        vcDispList.add(vcDispItem);
        CompoundTag vcDisplay = new CompoundTag();
        vcDisplay.put("displayItems", vcDispList);
        CompoundTag vcRenderInfo = new CompoundTag();
        vcRenderInfo.put("display", vcDisplay);
        CompoundTag storageCarrier = new CompoundTag();
        storageCarrier.put("renderInfo", vcRenderInfo);
        CompoundTag storageGroup = new CompoundTag();
        storageGroup.put("virtual_carrier", storageCarrier);

        CompoundTag bpUpgradeSlot = new CompoundTag();
        bpUpgradeSlot.putInt("slot", 0);
        bpUpgradeSlot.put("item", item("mekanism:ingot_tin", 1));
        ListTag bpFilterItems = new ListTag();
        bpFilterItems.add(bpUpgradeSlot);
        CompoundTag bpFilterAttr = new CompoundTag();
        bpFilterAttr.put("filter_items", bpFilterItems);
        CompoundTag bpUpgradeComps = new CompoundTag();
        bpUpgradeComps.put("sophisticatedcore:filter_attributes", bpFilterAttr);
        CompoundTag bpUpgrade = item("sophisticatedbackpacks:filter_upgrade", 1);
        bpUpgrade.put("components", bpUpgradeComps);
        ListTag bpRenderUpgrades = new ListTag();
        bpRenderUpgrades.add(bpUpgrade);
        CompoundTag bpRenderData = new CompoundTag();
        bpRenderData.put("upgradeItems", bpRenderUpgrades);
        CompoundTag bpCarrierComps = new CompoundTag();
        bpCarrierComps.put("sophisticatedcore:render_data", bpRenderData);
        CompoundTag bpCarrier = item("sophisticatedbackpacks:backpack", 1);
        bpCarrier.put("components", bpCarrierComps);
        CompoundTag bpGroup = new CompoundTag();
        bpGroup.put("virtual_carrier", bpCarrier);

        ListTag groups = new ListTag();
        groups.add(storageGroup);
        groups.add(bpGroup);
        CompoundTag linkedData = new CompoundTag();
        linkedData.put("groups", groups);
        CompoundTag linkedRoot = new CompoundTag();
        linkedRoot.put("data", linkedData);

        assertTrue(MaterialNbt.rewrite(linkedRoot, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", vcDispItem.getStringOr("item", ""));
        assertEquals("resourceunified:tin_ingot", bpUpgradeSlot.getCompoundOrEmpty("item").getStringOr("id", ""));

        // 2. item_contents_storage additionalBeData.<uuid>.storageWrapper.renderData
        CompoundTag extraDisp = new CompoundTag();
        extraDisp.putString("item", "mekanism:ingot_tin");
        ListTag extraDispList = new ListTag();
        extraDispList.add(extraDisp);
        CompoundTag extraDisplay = new CompoundTag();
        extraDisplay.put("displayItems", extraDispList);
        CompoundTag extraRender = new CompoundTag();
        extraRender.put("display", extraDisplay);
        CompoundTag extraWrapper = new CompoundTag();
        extraWrapper.put("renderData", extraRender);
        CompoundTag extraBe = new CompoundTag();
        extraBe.put("storageWrapper", extraWrapper);
        CompoundTag additionalBeData = new CompoundTag();
        additionalBeData.put("44444444-5555-6666-7777-888888888888", extraBe);
        CompoundTag extraData = new CompoundTag();
        extraData.put("additionalBeData", additionalBeData);
        CompoundTag extraRoot = new CompoundTag();
        extraRoot.put("data", extraData);

        assertTrue(MaterialNbt.rewrite(extraRoot, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot", extraDisp.getStringOr("item", ""));

        // 3. sophisticatedstorageinmotion entities (storageHolder.storageItem + neoforge:attachments) & picked-up item
        CompoundTag innerDisp = new CompoundTag();
        innerDisp.putString("item", "mekanism:ingot_tin");
        ListTag innerDispList = new ListTag();
        innerDispList.add(innerDisp);
        CompoundTag innerDisplay = new CompoundTag();
        innerDisplay.put("displayItems", innerDispList);
        CompoundTag innerRender = new CompoundTag();
        innerRender.put("display", innerDisplay);
        CompoundTag innerComps = new CompoundTag();
        innerComps.put("sophisticatedcore:render_data", innerRender);
        CompoundTag innerChest = item("sophisticatedstorage:chest", 1);
        innerChest.put("components", innerComps);

        CompoundTag holder = new CompoundTag();
        holder.put("storageItem", innerChest.copy());
        CompoundTag attInner = new CompoundTag();
        attInner.put("storage_item", innerChest.copy());
        CompoundTag attachments = new CompoundTag();
        attachments.put("sophisticatedstorageinmotion:storage_item", attInner);
        CompoundTag cart = new CompoundTag();
        cart.putString("id", "sophisticatedstorageinmotion:storage_minecart");
        cart.put("storageHolder", holder);
        cart.put("neoforge:attachments", attachments);
        ListTag entities = new ListTag();
        entities.add(cart);
        CompoundTag entityChunk = new CompoundTag();
        entityChunk.put("Entities", entities);

        assertTrue(MaterialNbt.rewrite(entityChunk, rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot",
            holder.getCompoundOrEmpty("storageItem").getCompoundOrEmpty("components")
                .getCompoundOrEmpty("sophisticatedcore:render_data").getCompoundOrEmpty("display")
                .getListOrEmpty("displayItems").getCompoundOrEmpty(0).getStringOr("item", ""));
        assertEquals("resourceunified:tin_ingot",
            attInner.getCompoundOrEmpty("storage_item").getCompoundOrEmpty("components")
                .getCompoundOrEmpty("sophisticatedcore:render_data").getCompoundOrEmpty("display")
                .getListOrEmpty("displayItems").getCompoundOrEmpty(0).getStringOr("item", ""));

        CompoundTag pickedCartComps = new CompoundTag();
        pickedCartComps.put("sophisticatedstorageinmotion:storage_item", innerChest.copy());
        CompoundTag pickedCart = item("sophisticatedstorageinmotion:storage_minecart", 1);
        pickedCart.put("components", pickedCartComps);
        assertTrue(MaterialNbt.rewrite(chunkWithChestHolding(pickedCart), rules, Map.of(), false));
        assertEquals("resourceunified:tin_ingot",
            pickedCartComps.getCompoundOrEmpty("sophisticatedstorageinmotion:storage_item")
                .getCompoundOrEmpty("components").getCompoundOrEmpty("sophisticatedcore:render_data")
                .getCompoundOrEmpty("display").getListOrEmpty("displayItems")
                .getCompoundOrEmpty(0).getStringOr("item", ""));
    }

    @Test
    void supportsSophisticatedSettingsTemplatesBackpackTemplatesMountedLegacyAndMobCatcher() {
        Map<String, String> itemRules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");
        Map<String, String> blockRules = Map.of("mekanism:tin_ore", "resourceunified:tin_ore");

        // 1. sophisticatedcore:settings_templates (playerTemplates + playerNamedTemplates)
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_SETTINGS_TEMPLATES));
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_BACKPACK_TEMPLATES));
        assertTrue(SavedDrawerAndBackpackMaterials.isSupportedSavedData(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_MOUNTED_STORAGE));

        CompoundTag tplFilterItems = new CompoundTag();
        tplFilterItems.putString("0", "mekanism:ingot_tin");
        CompoundTag tplFilterStacks = new CompoundTag();
        tplFilterStacks.put("1", item("mekanism:ingot_tin", 1));
        CompoundTag tplMemory = new CompoundTag();
        tplMemory.put("slotFilterItems", tplFilterItems);
        tplMemory.put("slotFilterStacks", tplFilterStacks);
        CompoundTag tplCategories = new CompoundTag();
        tplCategories.put("memory", tplMemory);
        CompoundTag tplSettings = new CompoundTag();
        tplSettings.put("categories", tplCategories);
        CompoundTag slotMap = new CompoundTag();
        slotMap.put("0", tplSettings);
        CompoundTag playerTemplates = new CompoundTag();
        playerTemplates.put("55555555-6666-7777-8888-999999999999", slotMap);
        CompoundTag tplData = new CompoundTag();
        tplData.put("playerTemplates", playerTemplates);
        CompoundTag tplRoot = new CompoundTag();
        tplRoot.put("data", tplData);
        assertTrue(MaterialNbt.rewrite(tplRoot, itemRules, blockRules, false));
        assertEquals("resourceunified:tin_ingot", tplFilterItems.getStringOr("0", ""));
        assertEquals("resourceunified:tin_ingot", tplFilterStacks.getCompoundOrEmpty("1").getStringOr("id", ""));

        // 2. Mob Catcher captured villager + enderman + Robit (real format: sibling entityType, entityNbt WITHOUT id!)
        CompoundTag trade = new CompoundTag();
        trade.put("buy", item("mekanism:ingot_tin", 2));
        trade.put("sell", item("minecraft:emerald", 1));
        ListTag recipes = new ListTag();
        recipes.add(trade);
        CompoundTag offers = new CompoundTag();
        offers.put("Recipes", recipes);
        CompoundTag villagerNbt = new CompoundTag();
        villagerNbt.put("Offers", offers);
        CompoundTag villagerEntry = new CompoundTag();
        villagerEntry.putString("entityType", "minecraft:villager");
        villagerEntry.put("entityNbt", villagerNbt);

        CompoundTag carriedState = new CompoundTag();
        carriedState.putString("Name", "mekanism:tin_ore");
        CompoundTag endermanNbt = new CompoundTag();
        endermanNbt.put("carriedBlockState", carriedState);
        CompoundTag endermanEntry = new CompoundTag();
        endermanEntry.putString("entityType", "minecraft:enderman");
        endermanEntry.put("entityNbt", endermanNbt);

        CompoundTag robitRes = new CompoundTag();
        robitRes.putString("id", "mekanism:ingot_tin");
        CompoundTag robitStored = new CompoundTag();
        robitStored.put("type", robitRes);
        robitStored.putLong("amount", 7L);
        CompoundTag robitSlot = new CompoundTag();
        robitSlot.put("stored", robitStored);
        ListTag robitItems = new ListTag();
        robitItems.add(robitSlot);
        CompoundTag robitNbt = new CompoundTag();
        robitNbt.put("items", robitItems);
        CompoundTag robitEntry = new CompoundTag();
        robitEntry.putString("entityType", "mekanism:robit");
        robitEntry.put("entityNbt", robitNbt);

        // Runtime visit count check (zero double-wrapping on nested containers!)
        CompoundTag innerShulkerSlot = new CompoundTag();
        innerShulkerSlot.putInt("slot", 0);
        innerShulkerSlot.put("item", item("mekanism:ingot_tin", 3));
        ListTag shulkerContainer = new ListTag();
        shulkerContainer.add(innerShulkerSlot);
        CompoundTag shulkerComps = new CompoundTag();
        shulkerComps.put("minecraft:container", shulkerContainer);
        CompoundTag shulkerBox = item("minecraft:shulker_box", 1);
        shulkerBox.put("components", shulkerComps);
        ListTag donkeyItems = new ListTag();
        donkeyItems.add(shulkerBox);
        CompoundTag donkeyNbt = new CompoundTag();
        donkeyNbt.put("Items", donkeyItems);
        CompoundTag donkeyEntry = new CompoundTag();
        donkeyEntry.putString("entityType", "minecraft:donkey");
        donkeyEntry.put("entityNbt", donkeyNbt);

        ListTag mobList = new ListTag();
        mobList.add(villagerEntry);
        mobList.add(endermanEntry);
        mobList.add(robitEntry);
        mobList.add(donkeyEntry);
        CompoundTag capturedMobs = new CompoundTag();
        capturedMobs.put("capturedMobs", mobList);
        CompoundTag bpCats = new CompoundTag();
        bpCats.put("capturedMobs", capturedMobs);
        CompoundTag bpSettings = new CompoundTag();
        bpSettings.put("categories", bpCats);
        CompoundTag bpContents = new CompoundTag();
        bpContents.put("settings", bpSettings);
        CompoundTag bpTemplate = new CompoundTag();
        bpTemplate.put("contents", bpContents);
        CompoundTag bpTemplatesMap = new CompoundTag();
        bpTemplatesMap.put("pack:starter", bpTemplate);
        CompoundTag bpTplData = new CompoundTag();
        bpTplData.put("backpackTemplates", bpTemplatesMap);
        CompoundTag bpTplRoot = new CompoundTag();
        bpTplRoot.put("data", bpTplData);

        // Verify runtime visitSavedData visits each stack inside captured mobs EXACTLY ONCE (no 2^d double-wrapping)
        java.util.List<String> visitedIds = new java.util.ArrayList<>();
        SavedDrawerAndBackpackMaterials.visitSavedData(
            SavedDrawerAndBackpackMaterials.SOPHISTICATED_BACKPACK_TEMPLATES,
            bpTplRoot.copy(),
            stack -> visitedIds.add(stack.getStringOr("id", "")));
        assertEquals(3, visitedIds.stream().filter("mekanism:ingot_tin"::equals).count());
        assertEquals(1, visitedIds.stream().filter("minecraft:shulker_box"::equals).count());

        assertTrue(MaterialNbt.rewrite(bpTplRoot, itemRules, blockRules, false));
        assertEquals("resourceunified:tin_ingot", trade.getCompoundOrEmpty("buy").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ore", carriedState.getStringOr("Name", ""));
        assertEquals("resourceunified:tin_ingot", robitRes.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", innerShulkerSlot.getCompoundOrEmpty("item").getStringOr("id", ""));

        // 3. Legacy Sophisticated renderInfo.itemDisplay, upgradeInventory.Items, and settings.memory
        CompoundTag legacyDispItem = new CompoundTag();
        legacyDispItem.put("item", item("mekanism:ingot_tin", 1));
        ListTag legacyDispItems = new ListTag();
        legacyDispItems.add(legacyDispItem);
        CompoundTag itemDisplay = new CompoundTag();
        itemDisplay.put("items", legacyDispItems);
        CompoundTag renderInfo = new CompoundTag();
        renderInfo.put("itemDisplay", itemDisplay);

        CompoundTag legacyUpgradeFilter = new CompoundTag();
        legacyUpgradeFilter.putInt("slot", 0);
        legacyUpgradeFilter.put("item", item("mekanism:ingot_tin", 1));
        ListTag legacyUpFilterList = new ListTag();
        legacyUpFilterList.add(legacyUpgradeFilter);
        CompoundTag legacyUpAttr = new CompoundTag();
        legacyUpAttr.put("filter_items", legacyUpFilterList);
        CompoundTag legacyUpComps = new CompoundTag();
        legacyUpComps.put("sophisticatedcore:filter_attributes", legacyUpAttr);
        CompoundTag legacyUpItem = item("sophisticatedstorage:filter_upgrade", 1);
        legacyUpItem.put("components", legacyUpComps);
        ListTag legacyUpItems = new ListTag();
        legacyUpItems.add(legacyUpItem);
        CompoundTag upgradeInventory = new CompoundTag();
        upgradeInventory.put("Items", legacyUpItems);

        CompoundTag legacyMemItems = new CompoundTag();
        legacyMemItems.putString("0", "mekanism:ingot_tin");
        CompoundTag legacyMem = new CompoundTag();
        legacyMem.put("slotFilterItems", legacyMemItems);
        CompoundTag legacySettings = new CompoundTag();
        legacySettings.put("memory", legacyMem);
        CompoundTag legacyContents = new CompoundTag();
        legacyContents.put("upgradeInventory", upgradeInventory);
        legacyContents.put("settings", legacySettings);

        CompoundTag legacyWrapper = new CompoundTag();
        legacyWrapper.put("contents", legacyContents);
        legacyWrapper.put("renderInfo", renderInfo);
        CompoundTag legacyChest = new CompoundTag();
        legacyChest.putString("id", "sophisticatedstorage:chest");
        legacyChest.put("storageWrapper", legacyWrapper);

        assertTrue(MaterialNbt.rewrite(chunkWithBlockEntity(legacyChest), itemRules, blockRules, false));
        assertEquals("resourceunified:tin_ingot", legacyDispItem.getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", legacyUpgradeFilter.getCompoundOrEmpty("item").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", legacyMemItems.getStringOr("0", ""));
    }

    @Test
    void supportsRefinedStorageConfigCardAndAe2Facades() {
        Map<String, String> itemRules = Map.of("mekanism:block_tin", "resourceunified:tin_block");
        Map<String, String> blockRules = Map.of("mekanism:block_tin", "resourceunified:tin_block");

        // 1. refinedstorage:configuration_card_state (config.rf + upgrades)
        CompoundTag rsInnerRes = new CompoundTag();
        rsInnerRes.putString("type", "refinedstorage:item");
        rsInnerRes.putString("item", "mekanism:block_tin");
        CompoundTag rsAmount = new CompoundTag();
        rsAmount.put("resource", rsInnerRes);
        rsAmount.putLong("amount", 1L);
        CompoundTag rfEntry = new CompoundTag();
        rfEntry.put("resource", rsAmount);
        ListTag rf = new ListTag();
        rf.add(rfEntry);
        CompoundTag rsCfg = new CompoundTag();
        rsCfg.put("rf", rf);
        ListTag rsUpgrades = new ListTag();
        rsUpgrades.add(item("mekanism:block_tin", 1));
        CompoundTag rsCardState = new CompoundTag();
        rsCardState.put("config", rsCfg);
        rsCardState.put("upgrades", rsUpgrades);
        CompoundTag rsCardComps = new CompoundTag();
        rsCardComps.put("refinedstorage:configuration_card_state", rsCardState);
        CompoundTag rsCard = item("refinedstorage:configuration_card", 1);
        rsCard.put("components", rsCardComps);

        // 2. ae2:facade item with ae2:facade_item component
        CompoundTag facadeComps = new CompoundTag();
        facadeComps.putString("ae2:facade_item", "mekanism:block_tin");
        CompoundTag facadeItem = item("ae2:facade", 1);
        facadeItem.put("components", facadeComps);

        // 3. ae2:cable_bus with facadeNorth BlockState
        CompoundTag facadeState = new CompoundTag();
        facadeState.putString("Name", "mekanism:block_tin");
        CompoundTag cableBus = new CompoundTag();
        cableBus.putString("id", "ae2:cable_bus");
        cableBus.put("facadeNorth", facadeState);

        CompoundTag chest = new CompoundTag();
        chest.putString("id", "minecraft:chest");
        ListTag chestItems = new ListTag();
        rsCard.putByte("Slot", (byte) 0);
        facadeItem.putByte("Slot", (byte) 1);
        chestItems.add(rsCard);
        chestItems.add(facadeItem);
        chest.put("Items", chestItems);

        CompoundTag chunk = new CompoundTag();
        ListTag bes = new ListTag();
        bes.add(chest);
        bes.add(cableBus);
        chunk.put("block_entities", bes);

        assertTrue(MaterialNbt.rewrite(chunk, itemRules, blockRules, false));
        assertEquals("resourceunified:tin_block", rsInnerRes.getStringOr("item", ""));
        assertEquals("resourceunified:tin_block", rsUpgrades.getCompoundOrEmpty(0).getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", facadeComps.getStringOr("ae2:facade_item", ""));
        assertEquals("resourceunified:tin_block", facadeState.getStringOr("Name", ""));
    }

    @Test
    void supportsRefinedStorageCraftingPatternGridExternalTrackedAndAutocrafterTasks() {
        Map<String, String> itemRules = Map.of(
            "mekanism:ingot_tin", "resourceunified:tin_ingot",
            "ftbic:tin_ingot", "resourceunified:tin_ingot");

        // 1. Crafting Grid matrix + Pattern Grid slots & processing_input/output
        CompoundTag gridBe = new CompoundTag();
        gridBe.putString("id", "refinedstorage:pattern_grid");
        for (String slotField : List.of("matrix", "pattern_input", "pattern_output",
                "stonecutter_input", "smithing_input", "crafting_input")) {
            CompoundTag slot = new CompoundTag();
            slot.putInt("slot", 0);
            slot.put("item", item("mekanism:ingot_tin", 1));
            ListTag list = new ListTag();
            list.add(slot);
            gridBe.put(slotField, list);
        }
        for (String procField : List.of("processing_input", "processing_output")) {
            CompoundTag res = new CompoundTag();
            res.putString("type", "refinedstorage:item");
            res.putString("item", "mekanism:ingot_tin");
            CompoundTag amt = new CompoundTag();
            amt.put("resource", res);
            amt.putLong("amount", 4L);
            CompoundTag opt = new CompoundTag();
            opt.put("resource", amt);
            ListTag list = new ListTag();
            list.add(opt);
            gridBe.put(procField, list);
        }

        // 2. External Storage tracked resources (tr) with colliding unified keys coalescing to latest timestamp
        CompoundTag trBe = new CompoundTag();
        trBe.putString("id", "refinedstorage:external_storage");
        CompoundTag trRes1 = new CompoundTag();
        trRes1.putString("type", "refinedstorage:item");
        trRes1.putString("item", "mekanism:ingot_tin");
        CompoundTag tr1 = new CompoundTag();
        tr1.put("resource", trRes1);
        tr1.putString("by", "Alice");
        tr1.putLong("at", 100L);
        CompoundTag trRes2 = new CompoundTag();
        trRes2.putString("type", "refinedstorage:item");
        trRes2.putString("item", "ftbic:tin_ingot");
        CompoundTag tr2 = new CompoundTag();
        tr2.put("resource", trRes2);
        tr2.putString("by", "Bob");
        tr2.putLong("at", 250L);
        ListTag trList = new ListTag();
        trList.add(tr1);
        trList.add(tr2);
        trBe.put("tr", trList);

        // 3. Autocrafter in-flight tasks (TaskSnapshotCodecs)
        CompoundTag taskRes = new CompoundTag();
        taskRes.putString("type", "refinedstorage:item");
        taskRes.putString("item", "mekanism:ingot_tin");

        CompoundTag initRes = new CompoundTag();
        initRes.putString("type", "refinedstorage:item");
        initRes.putString("item", "mekanism:ingot_tin");
        CompoundTag initAmt = new CompoundTag();
        initAmt.put("resource", initRes);
        initAmt.putLong("amount", 9L);
        ListTag initReqs = new ListTag();
        initReqs.add(initAmt);

        CompoundTag ingInput = new CompoundTag();
        ingInput.putString("type", "refinedstorage:item");
        ingInput.putString("item", "mekanism:ingot_tin");
        ListTag ingInputs = new ListTag();
        ingInputs.add(ingInput);
        CompoundTag patIng = new CompoundTag();
        patIng.putLong("amount", 1L);
        patIng.put("inputs", ingInputs);
        ListTag patIngs = new ListTag();
        patIngs.add(patIng);
        CompoundTag patOutRes = new CompoundTag();
        patOutRes.putString("type", "refinedstorage:item");
        patOutRes.putString("item", "ftbic:tin_ingot");
        CompoundTag patOutAmt = new CompoundTag();
        patOutAmt.put("resource", patOutRes);
        patOutAmt.putLong("amount", 1L);
        ListTag patOuts = new ListTag();
        patOuts.add(patOutAmt);
        CompoundTag taskPattern = new CompoundTag();
        taskPattern.put("ingredients", patIngs);
        taskPattern.put("outputs", patOuts);
        taskPattern.put("byproducts", new ListTag());

        // Possibilities with 2 colliding unified items -> should coalesce available = 5 + 3 = 8
        CompoundTag possRes1 = new CompoundTag();
        possRes1.putString("type", "refinedstorage:item");
        possRes1.putString("item", "mekanism:ingot_tin");
        CompoundTag poss1 = new CompoundTag();
        poss1.put("resource", possRes1);
        poss1.putLong("available", 5L);
        CompoundTag possRes2 = new CompoundTag();
        possRes2.putString("type", "refinedstorage:item");
        possRes2.putString("item", "ftbic:tin_ingot");
        CompoundTag poss2 = new CompoundTag();
        poss2.put("resource", possRes2);
        poss2.putLong("available", 3L);
        ListTag possibilities = new ListTag();
        possibilities.add(poss1);
        possibilities.add(poss2);
        CompoundTag ingEntry = new CompoundTag();
        ingEntry.putInt("index", 0);
        ingEntry.put("possibilities", possibilities);
        ListTag snapIngs = new ListTag();
        snapIngs.add(ingEntry);

        CompoundTag sinkDetails = new CompoundTag();
        sinkDetails.putString("name", "furnace");
        sinkDetails.put("stack", item("mekanism:ingot_tin", 1));
        CompoundTag extExpRes = new CompoundTag();
        extExpRes.putString("type", "refinedstorage:item");
        extExpRes.putString("item", "mekanism:ingot_tin");
        CompoundTag extExpAmt = new CompoundTag();
        extExpAmt.put("resource", extExpRes);
        extExpAmt.putLong("amount", 2L);
        ListTag extExpected = new ListTag();
        extExpected.add(extExpAmt);
        CompoundTag extPattern = new CompoundTag();
        extPattern.put("expectedOutputs", extExpected);
        extPattern.put("simulatedIterationInputs", new ListTag());
        extPattern.put("lastSinkDetails", sinkDetails);

        CompoundTag patSnap = new CompoundTag();
        patSnap.put("pattern", taskPattern.copy());
        patSnap.put("ingredients", snapIngs);
        patSnap.put("externalPattern", extPattern);

        CompoundTag patEntry = new CompoundTag();
        patEntry.put("pattern", taskPattern);
        patEntry.put("snapshot", patSnap);
        ListTag patEntries = new ListTag();
        patEntries.add(patEntry);

        CompoundTag task = new CompoundTag();
        task.put("resource", taskRes);
        task.put("initialRequirements", initReqs);
        task.put("internalStorage", new ListTag());
        task.put("patterns", patEntries);
        task.put("completedPatterns", new ListTag());
        ListTag tasks = new ListTag();
        tasks.add(task);

        CompoundTag crafterBe = new CompoundTag();
        crafterBe.putString("id", "refinedstorage:autocrafter");
        crafterBe.put("tasks", tasks);

        CompoundTag chunk = new CompoundTag();
        ListTag bes = new ListTag();
        bes.add(gridBe);
        bes.add(trBe);
        bes.add(crafterBe);
        chunk.put("block_entities", bes);

        assertTrue(MaterialNbt.rewrite(chunk, itemRules, Map.of(), false));
        for (String slotField : List.of("matrix", "pattern_input", "pattern_output",
                "stonecutter_input", "smithing_input", "crafting_input")) {
            assertEquals("resourceunified:tin_ingot",
                gridBe.getListOrEmpty(slotField).getCompoundOrEmpty(0).getCompoundOrEmpty("item").getStringOr("id", ""));
        }
        assertEquals("resourceunified:tin_ingot",
            gridBe.getListOrEmpty("processing_input").getCompoundOrEmpty(0)
                .getCompoundOrEmpty("resource").getCompoundOrEmpty("resource").getStringOr("item", ""));
        assertEquals(1, trBe.getListOrEmpty("tr").size());
        assertEquals("resourceunified:tin_ingot",
            trBe.getListOrEmpty("tr").getCompoundOrEmpty(0).getCompoundOrEmpty("resource").getStringOr("item", ""));
        assertEquals("Bob", trBe.getListOrEmpty("tr").getCompoundOrEmpty(0).getStringOr("by", ""));
        assertEquals(250L, trBe.getListOrEmpty("tr").getCompoundOrEmpty(0).getLongOr("at", 0L));
        assertEquals("resourceunified:tin_ingot", taskRes.getStringOr("item", ""));
        assertEquals("resourceunified:tin_ingot", initRes.getStringOr("item", ""));
        assertEquals("resourceunified:tin_ingot", ingInput.getStringOr("item", ""));
        assertEquals("resourceunified:tin_ingot", patOutRes.getStringOr("item", ""));
        assertEquals("resourceunified:tin_ingot", extExpRes.getStringOr("item", ""));
        assertEquals("resourceunified:tin_ingot", sinkDetails.getCompoundOrEmpty("stack").getStringOr("id", ""));
        assertEquals(1, ingEntry.getListOrEmpty("possibilities").size());
        assertEquals(8L, ingEntry.getListOrEmpty("possibilities").getCompoundOrEmpty(0).getLongOr("available", 0L));
    }

    @Test
    void supportsAe2ExtendedAeAndImportExportCardPaths() {
        Map<String, String> itemRules = Map.of("mekanism:ingot_tin", "resourceunified:tin_ingot");
        Map<String, String> blockRules = Map.of("mekanism:block_tin", "resourceunified:tin_block");

        // 1. AE2 Molecular Assembler myPlan + ExtendedAE ExMolecularAssembler #ct0..#ct7
        CompoundTag maBe = new CompoundTag();
        maBe.putString("id", "ae2:molecular_assembler");
        maBe.put("myPlan", item("mekanism:ingot_tin", 1));

        CompoundTag ct0 = new CompoundTag();
        ct0.put("myPlan", item("mekanism:ingot_tin", 1));
        CompoundTag exMaBe = new CompoundTag();
        exMaBe.putString("id", "extendedae:ex_molecular_assembler");
        exMaBe.put("#ct0", ct0);

        // 2. ExtendedAE AssemblerMatrixPattern (singular pattern), IngredientBuffer (buffer), Caner (stuff/target/emptyKey), CrystalAssembler (tank_in)
        CompoundTag patBe = new CompoundTag();
        patBe.putString("id", "extendedae:assembler_matrix_pattern");
        ListTag patList = new ListTag();
        patList.add(item("mekanism:ingot_tin", 1));
        patBe.put("pattern", patList);

        CompoundTag bufEntry = new CompoundTag();
        bufEntry.putString("#t", "ae2:i");
        bufEntry.putString("id", "mekanism:ingot_tin");
        bufEntry.putLong("#", 12L);
        ListTag bufList = new ListTag();
        bufList.add(bufEntry);
        CompoundTag bufBe = new CompoundTag();
        bufBe.putString("id", "extendedae:ingredient_buffer");
        bufBe.put("buffer", bufList);

        CompoundTag stuffEntry = new CompoundTag();
        stuffEntry.putString("#t", "ae2:i");
        stuffEntry.putString("id", "mekanism:ingot_tin");
        ListTag stuffList = new ListTag();
        stuffList.add(stuffEntry);
        CompoundTag emptyKey = new CompoundTag();
        emptyKey.putString("id", "mekanism:ingot_tin"); // AEKey.toTag omits #t
        CompoundTag canerBe = new CompoundTag();
        canerBe.putString("id", "extendedae:caner");
        canerBe.put("stuff", stuffList);
        canerBe.put("target", item("mekanism:ingot_tin", 1));
        canerBe.put("emptyKey", emptyKey);

        CompoundTag tankEntry = new CompoundTag();
        tankEntry.putString("#t", "ae2:i");
        tankEntry.putString("id", "mekanism:ingot_tin");
        ListTag tankList = new ListTag();
        tankList.add(tankEntry);
        CompoundTag crystalBe = new CompoundTag();
        crystalBe.putString("id", "extendedae:crystal_assembler");
        crystalBe.put("tank_in", tankList);

        // 3. Components: ae2:exported_upgrades, ae2importexportcard:filter_config, extendedae:tape_part_data, extendedae:tape_tile_data
        CompoundTag filterEntry = new CompoundTag();
        filterEntry.putString("#t", "ae2:i");
        filterEntry.putString("id", "mekanism:ingot_tin");
        ListTag filterList = new ListTag();
        filterList.add(filterEntry);
        CompoundTag filterCfg = new CompoundTag();
        filterCfg.put("", filterList);
        CompoundTag cardComps = new CompoundTag();
        cardComps.put("ae2importexportcard:filter_config", filterCfg);
        CompoundTag ieCard = item("ae2importexportcard:import_card", 1);
        ieCard.put("components", cardComps);

        ListTag exportedUpgradesList = new ListTag();
        exportedUpgradesList.add(ieCard);
        CompoundTag exportedUpgrades = new CompoundTag();
        exportedUpgrades.put("upgrades", exportedUpgradesList);
        CompoundTag memCardComps = new CompoundTag();
        memCardComps.put("ae2:exported_upgrades", exportedUpgrades);
        CompoundTag memCard = item("ae2:memory_card", 1);
        memCard.put("components", memCardComps);

        CompoundTag partCfgEntry = new CompoundTag();
        partCfgEntry.putString("#t", "ae2:i");
        partCfgEntry.putString("id", "mekanism:ingot_tin");
        ListTag partCfgList = new ListTag();
        partCfgList.add(partCfgEntry);
        CompoundTag partCtx = new CompoundTag();
        partCtx.put("config", partCfgList);
        CompoundTag partData = new CompoundTag();
        partData.putString("id", "ae2:export_bus");
        partData.put("ctx", partCtx);
        CompoundTag tapePartComps = new CompoundTag();
        tapePartComps.put("extendedae:tape_part_data", partData);
        CompoundTag tapePart = item("extendedae:package", 1);
        tapePart.put("components", tapePartComps);

        CompoundTag tileState = new CompoundTag();
        tileState.putString("Name", "mekanism:block_tin");
        CompoundTag tileCtx = new CompoundTag();
        tileCtx.putString("id", "ae2:molecular_assembler");
        tileCtx.put("myPlan", item("mekanism:ingot_tin", 1));
        CompoundTag tileData = new CompoundTag();
        tileData.putString("id", "ae2:molecular_assembler");
        tileData.putString("block_id", "mekanism:block_tin");
        tileData.put("state", tileState);
        tileData.put("ctx", tileCtx);
        CompoundTag tapeTileComps = new CompoundTag();
        tapeTileComps.put("extendedae:tape_tile_data", tileData);
        CompoundTag tapeTile = item("extendedae:package", 1);
        tapeTile.put("components", tapeTileComps);

        CompoundTag chest = new CompoundTag();
        chest.putString("id", "minecraft:chest");
        ListTag chestItems = new ListTag();
        memCard.putByte("Slot", (byte) 0);
        tapePart.putByte("Slot", (byte) 1);
        tapeTile.putByte("Slot", (byte) 2);
        chestItems.add(memCard);
        chestItems.add(tapePart);
        chestItems.add(tapeTile);
        chest.put("Items", chestItems);

        CompoundTag chunk = new CompoundTag();
        ListTag bes = new ListTag();
        bes.add(maBe);
        bes.add(exMaBe);
        bes.add(patBe);
        bes.add(bufBe);
        bes.add(canerBe);
        bes.add(crystalBe);
        bes.add(chest);
        chunk.put("block_entities", bes);

        assertTrue(MaterialNbt.rewrite(chunk, itemRules, blockRules, false));
        assertEquals("resourceunified:tin_ingot", maBe.getCompoundOrEmpty("myPlan").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", ct0.getCompoundOrEmpty("myPlan").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", patList.getCompoundOrEmpty(0).getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", bufEntry.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", stuffEntry.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", canerBe.getCompoundOrEmpty("target").getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", emptyKey.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", tankEntry.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", filterEntry.getStringOr("id", ""));
        assertEquals("resourceunified:tin_ingot", partCfgEntry.getStringOr("id", ""));
        assertEquals("resourceunified:tin_block", tileData.getStringOr("block_id", ""));
        assertEquals("resourceunified:tin_block", tileState.getStringOr("Name", ""));
        assertEquals("resourceunified:tin_ingot", tileCtx.getCompoundOrEmpty("myPlan").getStringOr("id", ""));
    }

    @Test
    void supportsSophisticatedDecorativeBarrelMaterialsAndRemainingParts() {
        Map<String, String> blockRules = Map.of(
            "mekanism:block_tin", "resourceunified:tin_block",
            "ftbic:tin_block", "resourceunified:tin_block");

        // 1. Placed BarrelBlockEntity materials
        CompoundTag barrelMats = new CompoundTag();
        barrelMats.putString("all", "mekanism:block_tin");
        barrelMats.putString("trim", "ftbic:tin_block");
        CompoundTag barrelBe = new CompoundTag();
        barrelBe.putString("id", "sophisticatedstorage:barrel");
        barrelBe.put("materials", barrelMats);

        // 2. Placed DecorationTableBlockEntity remainingParts (colliding keys sum: 4 + 3 = 7)
        CompoundTag tableParts = new CompoundTag();
        tableParts.putInt("mekanism:block_tin", 4);
        tableParts.putInt("ftbic:tin_block", 3);
        CompoundTag tableBe = new CompoundTag();
        tableBe.putString("id", "sophisticatedstorage:decoration_table");
        tableBe.put("remainingParts", tableParts);

        // 3. Item components: barrel_materials, simple_material, remaining_parts (colliding keys sum: 2 + 5 = 7)
        CompoundTag itemBarrelMats = new CompoundTag();
        itemBarrelMats.putString("main", "mekanism:block_tin");
        CompoundTag itemParts = new CompoundTag();
        itemParts.putInt("mekanism:block_tin", 2);
        itemParts.putInt("ftbic:tin_block", 5);
        CompoundTag brushComps = new CompoundTag();
        brushComps.put("sophisticatedstorage:barrel_materials", itemBarrelMats);
        brushComps.putString("sophisticatedstorage:simple_material", "mekanism:block_tin");
        brushComps.put("sophisticatedstorage:remaining_parts", itemParts);
        CompoundTag brush = item("sophisticatedstorage:paintbrush", 1);
        brush.put("components", brushComps);

        CompoundTag chest = new CompoundTag();
        chest.putString("id", "minecraft:chest");
        ListTag chestItems = new ListTag();
        brush.putByte("Slot", (byte) 0);
        chestItems.add(brush);
        chest.put("Items", chestItems);

        CompoundTag chunk = new CompoundTag();
        ListTag bes = new ListTag();
        bes.add(barrelBe);
        bes.add(tableBe);
        bes.add(chest);
        chunk.put("block_entities", bes);

        assertTrue(MaterialNbt.rewrite(chunk, Map.of(), blockRules, false));
        assertEquals("resourceunified:tin_block", barrelMats.getStringOr("all", ""));
        assertEquals("resourceunified:tin_block", barrelMats.getStringOr("trim", ""));
        assertEquals(7, tableParts.getIntOr("resourceunified:tin_block", 0));
        assertFalse(tableParts.contains("mekanism:block_tin"));
        assertFalse(tableParts.contains("ftbic:tin_block"));
        assertEquals("resourceunified:tin_block", itemBarrelMats.getStringOr("main", ""));
        assertEquals("resourceunified:tin_block", brushComps.getStringOr("sophisticatedstorage:simple_material", ""));
        assertEquals(7, itemParts.getIntOr("resourceunified:tin_block", 0));
        assertFalse(itemParts.contains("mekanism:block_tin"));
        assertFalse(itemParts.contains("ftbic:tin_block"));

        // 4. additionalBeData inside item_contents_storage.dat
        CompoundTag extraBarrelMats = new CompoundTag();
        extraBarrelMats.putString("all", "mekanism:block_tin");
        CompoundTag extraBe = new CompoundTag();
        extraBe.put("materials", extraBarrelMats);
        CompoundTag additionalBeData = new CompoundTag();
        additionalBeData.put("11111111-2222-3333-4444-555555555555", extraBe);
        CompoundTag sdData = new CompoundTag();
        sdData.put("additionalBeData", additionalBeData);
        CompoundTag sdRoot = new CompoundTag();
        sdRoot.put("data", sdData);
        assertTrue(MaterialNbt.rewrite(sdRoot, Map.of(), blockRules, false));
        assertEquals("resourceunified:tin_block", extraBarrelMats.getStringOr("all", ""));
    }

    private static CompoundTag sealedParcel(String origId, int origCount) {
        CompoundTag sealedParcel = new CompoundTag();
        sealedParcel.putString("id", "resourceunified:preserved_material");
        CompoundTag original = new CompoundTag();
        original.putString("id", origId);
        original.putInt("count", origCount);
        CompoundTag payload = new CompoundTag();
        payload.putInt("schema", 1);
        payload.putBoolean("sealed", true);
        payload.put("original", original);
        CompoundTag customData = new CompoundTag();
        customData.put("resourceunified:preserved_material", payload);
        CompoundTag components = new CompoundTag();
        components.put("minecraft:custom_data", customData);
        sealedParcel.put("components", components);
        return sealedParcel;
    }

    private static CompoundTag item(String id, int count) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", id);
        tag.put("count", IntTag.valueOf(count));
        return tag;
    }

    private static CompoundTag chunkWithBlockEntity(CompoundTag entity) {
        CompoundTag chunk = new CompoundTag();
        ListTag bes = new ListTag();
        bes.add(entity);
        chunk.put("block_entities", bes);
        return chunk;
    }

    private static CompoundTag chunkWithChestHolding(CompoundTag heldStack) {
        CompoundTag chest = new CompoundTag();
        chest.putString("id", "minecraft:chest");
        ListTag items = new ListTag();
        heldStack.putByte("Slot", (byte) 0);
        items.add(heldStack);
        chest.put("Items", items);
        return chunkWithBlockEntity(chest);
    }
}
