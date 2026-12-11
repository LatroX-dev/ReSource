package dev.latrox.resourceunified.migration;

import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/** Protect saved stacks before a missing item or component makes a chest slot unreadable. */
public final class SavedMaterialStacks {
    private static final String CARRIER = "resourceunified:preserved_material";
    private static final String CUSTOM_DATA = "minecraft:custom_data";
    private static final Set<String> TRANSFERABLE = Set.of("minecraft:custom_name", CUSTOM_DATA, "minecraft:lore");
    private static final Set<String> IRON_CHESTS = Set.of(
        "ironchest:copper_chest", "ironchest:crystal_chest", "ironchest:diamond_chest", "ironchest:dirt_chest",
        "ironchest:gold_chest", "ironchest:iron_chest", "ironchest:obsidian_chest", "ironchest:trapped_copper_chest",
        "ironchest:trapped_crystal_chest", "ironchest:trapped_diamond_chest", "ironchest:trapped_dirt_chest",
        "ironchest:trapped_gold_chest", "ironchest:trapped_iron_chest", "ironchest:trapped_obsidian_chest");
    private static final Set<String> SOPHISTICATED_STORAGE = Set.of(
        "sophisticatedstorage:chest",
        "sophisticatedstorage:barrel",
        "sophisticatedstorage:limited_barrel",
        "sophisticatedstorage:shulker_box",
        "sophisticatedstorage:tank");
    private static final Set<String> STORAGE_DELIGHT_BES = Set.of(
        "storagedelight:cabinet",
        "storagedelight:cabinet_variant",
        "storagedelight:glass_cabinet",
        "storagedelight:countertop",
        "storagedelight:drawer",
        "storagedelight:drawer_door",
        "storagedelight:drawer_books",
        "storagedelight:small_drawers",
        "storagedelight:bookshelf_door");
    private static final Set<String> STACK_FIELDS = Set.of("id", "components", "count", "Slot", "slot");

    private SavedMaterialStacks() {}

    public static boolean restore(CompoundTag chunk) {
        boolean[] changed = {false};
        visitContainerItems(chunk, stack -> changed[0] |= recoverStack(stack));
        return changed[0];
    }

    static boolean supportsBlockInventory(CompoundTag blockEntity) {
        String id = blockEntity.getStringOr("id", "");
        return switch (id) {
            case "minecraft:chest", "minecraft:trapped_chest", "minecraft:barrel", "minecraft:shulker_box",
                 "minecraft:decorated_pot", "mekanism:cardboard_box" -> true;
            default -> SOPHISTICATED_STORAGE.contains(id) || IRON_CHESTS.contains(id)
                || STORAGE_DELIGHT_BES.contains(id)
                || SavedAeMaterials.supportsDrive(blockEntity)
                || SavedDrawerAndBackpackMaterials.supportsBlockEntity(blockEntity)
                || SavedMachineMaterials.supports(blockEntity);
        };
    }

    static void visitContainerItems(CompoundTag chunk, Consumer<CompoundTag> visitor) {
        for (Tag entry : chunk.getListOrEmpty("block_entities")) {
            if (entry instanceof CompoundTag entity) visitBlockInventory(entity, visitor);
        }
        for (Tag entry : chunk.getListOrEmpty("TileEntities")) {
            if (entry instanceof CompoundTag entity) visitBlockInventory(entity, visitor);
        }
        if (chunk.get("Level") instanceof CompoundTag level) {
            for (Tag entry : level.getListOrEmpty("TileEntities")) {
                if (entry instanceof CompoundTag entity) visitBlockInventory(entity, visitor);
            }
        }
    }

    static void visitBlockInventory(CompoundTag entity, Consumer<CompoundTag> visitor) {
        if (visitModChestSlots(entity, stack -> visitStack(stack, visitor))) return;
        if (SavedAeMaterials.visitDrive(entity, stack -> visitStack(stack, visitor))) return;
        if (SavedMachineMaterials.supports(entity)) {
            SavedMachineMaterials.visit(entity, stack -> visitStack(stack, visitor));
            return;
        }
        if ("minecraft:decorated_pot".equals(entity.getStringOr("id", ""))) {
            visitField(entity, "item", visitor);
            return;
        }
        if ("mekanism:cardboard_box".equals(entity.getStringOr("id", ""))) {
            if (entity.getCompoundOrEmpty("components").get("mekanism:block_data") instanceof CompoundTag bd
                    && bd.get("block_entity_tag") instanceof CompoundTag boxedBe) {
                visitBlockInventory(boxedBe, visitor);
            }
            return;
        }
        if (supportsBlockInventory(entity)) visitList(entity.get("Items"), visitor);
    }

    /** Visit actual outer stack records once. A migration adapter can apply its own nested-stack handling. */
    static boolean visitModChestSlots(CompoundTag entity, Consumer<CompoundTag> visitor) {
        return visitModChestSlots(entity, visitor, null);
    }

    static boolean visitModChestSlots(CompoundTag entity, Consumer<CompoundTag> visitor,
                                      BiConsumer<String, CompoundTag> entityVisitor) {
        String id = entity.getStringOr("id", "");
        if (IRON_CHESTS.contains(id) || STORAGE_DELIGHT_BES.contains(id)) {
            for (Tag entry : entity.getListOrEmpty("Items")) {
                if (entry instanceof CompoundTag stack && stack.contains("id")) visitor.accept(stack);
            }
            return true;
        }
        if (SavedDrawerAndBackpackMaterials.visitBlockEntity(entity, visitor)) return true;
        // Every Sophisticated Storage container tier (chest, barrel, limited barrel, shulker box, tank)
        // shares StorageBlockEntity's wrapper layout, where slot counts may exceed normal ItemStack limits.
        if (!SOPHISTICATED_STORAGE.contains(id)) return false;
        var wrapper = entity.getCompoundOrEmpty("storageWrapper");
        if (wrapper.get("contents") instanceof CompoundTag contents) {
            SavedDrawerAndBackpackMaterials.visitSophisticatedContents(contents, visitor, entityVisitor);
        }
        if (wrapper.get("renderData") instanceof CompoundTag renderData) {
            SavedDrawerAndBackpackMaterials.visitSophisticatedRenderData(renderData, visitor);
        }
        if (wrapper.get("renderInfo") instanceof CompoundTag renderInfo) {
            SavedDrawerAndBackpackMaterials.visitSophisticatedRenderData(renderInfo, visitor);
        }
        for (String tankKey : List.of("tankContents", "tankSharedContents")) {
            if (entity.get(tankKey) instanceof CompoundTag tankContents) {
                SavedDrawerAndBackpackMaterials.visitSophisticatedContents(tankContents, visitor, entityVisitor);
            }
        }
        return true;
    }

    /**
     * Visits outer item stacks held by a saved entity without double-wrapping {@code stackVisitor}
     * (used for Mob Catcher runtime protection, where {@code entityNbt} is saved via
     * {@code Entity.saveWithoutId} and the entity type lives on sibling {@code entityType}).
     */
    static void visitEntityStacks(String fallbackType, CompoundTag entity, Consumer<CompoundTag> stackVisitor) {
        String id = entity.getStringOr("id", "");
        if (id.isEmpty() && fallbackType != null) id = fallbackType;
        for (String field : List.of("Inventory", "EnderItems", "ArmorItems", "HandItems", "Items")) {
            visitDirectStackList(entity.get(field), stackVisitor);
        }
        if (entity.get("equipment") instanceof CompoundTag eq) {
            for (String slot : List.of("mainhand", "offhand", "head", "chest", "legs", "feet", "body", "saddle")) {
                visitDirectStackField(eq, slot, stackVisitor);
            }
        }
        for (String key : List.of("SaddleItem", "ArmorItem", "DecorItem", "body_armor_item", "saddle", "Item", "item")) {
            visitDirectStackField(entity, key, stackVisitor);
        }
        if (entity.get("storageHolder") instanceof CompoundTag holder) {
            visitDirectStackField(holder, "storageItem", stackVisitor);
        }
        visitEntityAttachmentsDirect(entity, stackVisitor);
        if ("corpse:corpse".equals(id) || (entity.get("Death") instanceof CompoundTag death && isCorpseDeath(death))) {
            if (entity.get("Death") instanceof CompoundTag death) visitCorpseDeathDirect(death, stackVisitor);
        }
        if (entity.get("Offers") instanceof CompoundTag offers) {
            for (Tag entry : offers.getListOrEmpty("Recipes")) {
                if (entry instanceof CompoundTag trade) {
                    for (String key : List.of("buy", "buyB", "sell")) {
                        visitDirectStackField(trade, key, stackVisitor);
                    }
                }
            }
        }
        if ("mekanism:robit".equals(id)) {
            for (Tag entry : entity.getListOrEmpty("items")) {
                if (entry instanceof CompoundTag slot && slot.get("stored") instanceof CompoundTag stored) {
                    SavedMachineMaterials.visitMekanismStored(stored, stackVisitor);
                }
            }
        }
        if (entity.get("RootVehicle") instanceof CompoundTag rootVehicle
                && rootVehicle.get("Entity") instanceof CompoundTag vehicle) {
            visitEntityStacks("", vehicle, stackVisitor);
        }
        for (Tag passenger : entity.getListOrEmpty("Passengers")) {
            if (passenger instanceof CompoundTag child) visitEntityStacks("", child, stackVisitor);
        }
        for (String shoulder : List.of("ShoulderEntityLeft", "ShoulderEntityRight")) {
            if (entity.get(shoulder) instanceof CompoundTag child) visitEntityStacks("", child, stackVisitor);
        }
    }

    private static void visitDirectStackList(Tag value, Consumer<CompoundTag> stackVisitor) {
        if (!(value instanceof ListTag list)) return;
        for (int i = 0; i < list.size(); i++) {
            Tag entry = list.get(i);
            if (entry instanceof CompoundTag stack && stack.contains("id")) {
                stackVisitor.accept(stack);
            } else if (entry instanceof StringTag idTag) {
                var stack = new CompoundTag();
                stack.put("id", idTag);
                stackVisitor.accept(stack);
                if (stack.size() == 1 && stack.get("id") != null) list.set(i, stack.get("id"));
                else list.set(i, stack);
            }
        }
    }

    private static void visitDirectStackField(CompoundTag parent, String key, Consumer<CompoundTag> stackVisitor) {
        Tag value = parent.get(key);
        if (value instanceof CompoundTag stack && stack.contains("id")) {
            stackVisitor.accept(stack);
        } else if (value instanceof StringTag idTag) {
            var stack = new CompoundTag();
            stack.put("id", idTag);
            stackVisitor.accept(stack);
            if (stack.size() == 1 && stack.get("id") != null) parent.put(key, stack.get("id"));
            else parent.put(key, stack);
        }
    }

    public static boolean isSealedParcel(CompoundTag stack) {
        return sealedParcel(stack);
    }

    // A sealed parcel represents its own internal quantity. Even an oversized storage
    // must not decode several such parcels as one or replace their count with one unit.
    private static boolean sealedParcel(CompoundTag stack) {
        String id = stack.getStringOr("id", "");
        if (CARRIER.equals(id)) return payload(stack).getBooleanOr("sealed", false);
        if (!"minecraft:debug_stick".equals(id)) return false;
        var stored = stack.getCompoundOrEmpty("components").getCompoundOrEmpty(CUSTOM_DATA)
            .getCompoundOrEmpty("resourceunified:stored_material_v1");
        return stored.contains("sealed_count") || CARRIER.equals(stored.getStringOr("id", ""))
            && payload(stored).getBooleanOr("sealed", false);
    }

    static void visitStack(CompoundTag stack, Consumer<CompoundTag> visitor) {
        if (!stack.contains("id")) return;
        visitor.accept(stack);
        SavedAeMaterials.visitCell(stack, unit -> visitStack(unit, visitor));
        // Only visit typed item fields. In particular custom_data (including the
        // protected original) is opaque even if it contains an object shaped like an ItemStack.
        var components = stack.getCompoundOrEmpty("components");
        for (Tag element : components.getListOrEmpty("minecraft:container")) {
            if (element instanceof CompoundTag slot) visitField(slot, "item", visitor);
        }
        visitList(components.get("minecraft:bundle_contents"), visitor);
        visitList(components.get("minecraft:charged_projectiles"), visitor);
        if (components.get("minecraft:block_entity_data") instanceof CompoundTag entity) visitBlockInventory(entity, visitor);
        if (components.get("mekanism:items") instanceof CompoundTag attached) {
            SavedMachineMaterials.visitMekanismItemsComponent(attached, nested -> visitStack(nested, visitor));
        }
        if (components.get("mekanism:lock") instanceof CompoundTag lock) {
            SavedMachineMaterials.visitMekanismLockComponent(lock, nested -> visitStack(nested, visitor));
        }
        if (components.get("mekanism:qio_dashboard") instanceof CompoundTag dashboard) {
            SavedMachineMaterials.visitMekanismDashboardComponent(dashboard, nested -> visitStack(nested, visitor));
        }
        if (components.get("mekanism:overflow") instanceof ListTag overflow) {
            SavedMachineMaterials.visitMekanismOverflowComponent(overflow, nested -> visitStack(nested, visitor));
        }
        if (components.get("mekanism:block_data") instanceof CompoundTag blockData
                && blockData.get("block_entity_tag") instanceof CompoundTag boxedBe) {
            visitBlockInventory(boxedBe, visitor);
        }
        if (components.get("functionalstorage:tile") instanceof CompoundTag tile) {
            SavedDrawerAndBackpackMaterials.visitFunctionalStorageTile(tile, nested -> visitStack(nested, visitor));
        }
        if (components.get("storagedrawers:detached_drawer_content") instanceof CompoundTag detached) {
            SavedDrawerAndBackpackMaterials.visitDetachedDrawer(detached, nested -> visitStack(nested, visitor));
        }
        if (components.get("storagedrawers:frame_data") instanceof CompoundTag frameData) {
            SavedDrawerAndBackpackMaterials.visitStorageDrawersFrameData(frameData, nested -> visitStack(nested, visitor));
        }
        for (String key : List.of(
                "sophisticatedcore:cooking_inventory",
                "sophisticatedcore:lenient_container",
                "sophisticatedstorage:tank_upgrades",
                "sophisticatedstorage:tank_containers")) {
            for (Tag element : components.getListOrEmpty(key)) {
                if (element instanceof CompoundTag slot) visitField(slot, "item", visitor);
            }
        }
        for (String key : List.of(
                "sophisticatedcore:filter_attributes",
                "sophisticatedcore:input_filter_attributes",
                "sophisticatedcore:fuel_filter_attributes",
                "sophisticatedstorage:output_filter_attributes")) {
            if (components.get(key) instanceof CompoundTag attr) {
                for (Tag element : attr.getListOrEmpty("filter_items")) {
                    if (element instanceof CompoundTag slot) visitField(slot, "item", visitor);
                }
            }
        }
        for (Tag element : components.getListOrEmpty("sophisticatedcore:alchemy_filter_attributes")) {
            if (element instanceof CompoundTag entry) visitField(entry, "filter", visitor);
        }
        if (components.get("sophisticatedcore:render_data") instanceof CompoundTag renderData) {
            SavedDrawerAndBackpackMaterials.visitSophisticatedRenderData(renderData, nested -> visitStack(nested, visitor));
        }
        if (components.get("refinedstorage:configuration_card_state") instanceof CompoundTag rsCard) {
            visitList(rsCard.get("upgrades"), visitor);
        }
        if (components.get("ae2:exported_upgrades") instanceof CompoundTag exportedUpgrades) {
            visitList(exportedUpgrades.get("upgrades"), visitor);
        }
        if (components.get("extendedae:tape_tile_data") instanceof CompoundTag tapeTile
                && tapeTile.get("ctx") instanceof CompoundTag packedBe) {
            visitBlockInventory(packedBe, visitor);
        }
        for (String key : List.of(
                "sophisticatedcore:input_item",
                "sophisticatedcore:result_item",
                "sophisticatedstorageinmotion:storage_item")) {
            visitField(components, key, visitor);
        }
        if (components.get("dankstorage:total_selected") instanceof CompoundTag totalSelected
                && totalSelected.get("selected") instanceof CompoundTag selected && selected.contains("id")) {
            SavedDrawerAndBackpackMaterials.visitOversizedStack(selected, nested -> visitStack(nested, visitor));
        }
        if (components.get("dankstorage:top_stack") instanceof CompoundTag topStack
                && topStack.get("stack") instanceof CompoundTag top && top.contains("id")) {
            SavedDrawerAndBackpackMaterials.visitOversizedStack(top, nested -> visitStack(nested, visitor));
        }
        for (String key : List.of(
                "travelersbackpack:backpack_container",
                "travelersbackpack:upgrades",
                "travelersbackpack:tools_container",
                "travelersbackpack:starter_upgrades")) {
            for (Tag element : components.getListOrEmpty(key)) {
                if (element instanceof CompoundTag slot) visitField(slot, "item", visitor);
            }
        }
        if (components.get("travelersbackpack:slots") instanceof CompoundTag tbSlots) {
            for (Tag element : tbSlots.getListOrEmpty("memory")) {
                if (element instanceof CompoundTag entry) visitField(entry, "item", visitor);
            }
        }
    }

    private static void visitList(Tag value, Consumer<CompoundTag> visitor) {
        if (!(value instanceof ListTag list)) return;
        for (int i = 0; i < list.size(); i++) {
            Tag old = list.get(i);
            Tag current = visitTemplate(old, visitor);
            if (current != old) list.set(i, current);
        }
    }

    private static void visitField(CompoundTag parent, String key, Consumer<CompoundTag> visitor) {
        Tag old = parent.get(key);
        if (old == null) return;
        Tag current = visitTemplate(old, visitor);
        if (current != old) parent.put(key, current);
    }

    private static Tag visitTemplate(Tag value, Consumer<CompoundTag> visitor) {
        if (value instanceof CompoundTag stack) visitStack(stack, visitor);
        if (value instanceof StringTag id) {
            // ItemStackTemplate.CODEC also accepts a bare item identifier.
            var stack = new CompoundTag();
            stack.put("id", id);
            visitor.accept(stack);
            if (stack.size() == 1 && stack.get("id") != null) return stack.get("id");
            return stack;
        }
        return value;
    }

    static boolean recoverStack(CompoundTag stack) {
        String source = stack.getStringOr("id", "");
        if (CARRIER.equals(source)) {
            return unwrap(stack, false);
        }

        String target = MissingMaterialItems.replacement(source);
        if (target == null) {
            // A different mod may have provided a component on a still registered material.
            if (!MissingMaterialItems.isTrackedItem(source) || canRead(stack, source)) return false;
            preserve(stack);
            return true;
        }
        if (!CARRIER.equals(target) && STACK_FIELDS.containsAll(stack.keySet())
                && TRANSFERABLE.containsAll(stack.getCompoundOrEmpty("components").keySet())
                && canRead(stack, target)) {
            stack.putString("id", target);
        } else {
            preserve(stack);
        }
        return true;
    }

    /** A player may never have logged in between removal of the supplier and removal of ReSource. */
    static boolean recoverUnreadablePlayerStacks(CompoundTag player) {
        boolean[] changed = {false};
        visitPlayerInventory(player, stack -> changed[0] |= recoverUnreadableStack(stack));
        return changed[0];
    }

    static boolean recoverUnreadableCorpseDeath(CompoundTag death) {
        boolean[] changed = {false};
        visitCorpseDeath(death, stack -> changed[0] |= recoverUnreadableStack(stack));
        return changed[0];
    }

    static boolean recoverUnreadableStack(CompoundTag stack) {
        if (stack.contains("tag") || stack.contains("Count")) return false;
        String source = stack.getStringOr("id", "");
        return (MissingMaterialItems.isTrackedItem(source) || MissingMaterialItems.replacement(source) != null)
            && !canRead(stack, source) && recoverStack(stack);
    }

    private static boolean canRead(CompoundTag stack, String as) {
        Identifier id = Identifier.tryParse(as);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id) || as.equals("minecraft:air")) return false;
        int count = amount(stack);
        if (count < 1 || count > 99 || !STACK_FIELDS.containsAll(stack.keySet())) return false;
        var item = BuiltInRegistries.ITEM.getValue(id);
        if (!id.equals(BuiltInRegistries.ITEM.getKey(item))) return false;
        if (!stack.contains("components") || stack.get("components") instanceof CompoundTag patch && patch.isEmpty()) {
            return count <= item.getDefaultMaxStackSize();
        }
        if (!(stack.get("components") instanceof CompoundTag patch)) return false;
        for (String key : patch.keySet()) {
            var component = Identifier.tryParse(key.startsWith("!") ? key.substring(1) : key);
            if (component == null || !BuiltInRegistries.DATA_COMPONENT_TYPE.containsKey(component)) return false;
        }
        var input = stack.copy();
        input.putString("id", as);
        var server = ServerLifecycleHooks.getCurrentServer();
        var registries = server == null ? RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY) : server.registryAccess();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        try {
            return ItemStack.CODEC.parse(ops, input).result().filter(value -> value.getCount() == count
                && ItemStack.validateStrict(value).isSuccess()).isPresent();
        } catch (RuntimeException badComponent) {
            // A third-party component codec can throw on obsolete data instead of returning a DataResult.
            // Retain the original raw payload until its provider can read it.
            return false;
        }
    }

    private static int amount(CompoundTag stack) {
        Tag value = stack.get("count");
        if (value == null) return 1;
        if (!(value instanceof NumericTag number)) return -1;
        int count = number.intValue();
        return number.doubleValue() == count ? count : -1;
    }

    static void preserve(CompoundTag stack) {
        var original = stack.copy();
        original.remove("Slot"); // The slot belongs to the container, not the movable item.
        original.remove("slot");
        int count = amount(original);
        boolean hasDamage = original.getCompoundOrEmpty("components").contains("minecraft:damage");
        boolean sealed = count < 1 || count > 64 || (count > 1 && hasDamage);
        if (!sealed) original.remove("count");

        var payload = new CompoundTag();
        payload.putInt("schema", 1);
        payload.put("original", original);
        if (sealed) payload.putBoolean("sealed", true);
        var data = new CompoundTag();
        data.put(CARRIER, payload);
        var components = new CompoundTag();
        components.put(CUSTOM_DATA, data);
        // Never set max_stack_size below carrier count (1 <= carrier.count <= max_stack_size).
        // For count == 1 damaged or non-ReSource items, cap at 1 so unstackable items cannot merge and fail unwrap.
        boolean forceSingleStack = sealed
            || (count == 1 && (hasDamage || !MissingMaterialItems.isMaterialForm(original.getStringOr("id", ""))));
        if (forceSingleStack) components.putInt("minecraft:max_stack_size", 1);
        var title = new CompoundTag();
        title.putString("translate", "item.resourceunified.preserved_material.named");
        title.putString("fallback", "Preserved material (%s)");
        var args = new ListTag();
        args.add(StringTag.valueOf(original.getStringOr("id", "")));
        title.put("with", args);
        components.put("minecraft:item_name", title);
        var carrier = new CompoundTag();
        carrier.putString("id", CARRIER);
        carrier.putInt("count", sealed ? 1 : count);
        carrier.put("components", components);
        replace(stack, carrier);
    }

    static String originalIdForDisplay(CompoundTag stack) {
        var original = payload(stack).getCompoundOrEmpty("original");
        return original.getStringOr("id", stack.getStringOr("id", ""));
    }

    private static CompoundTag payload(CompoundTag stack) {
        return stack.getCompoundOrEmpty("components").getCompoundOrEmpty(CUSTOM_DATA).getCompoundOrEmpty(CARRIER);
    }

    private static void replace(CompoundTag stack, CompoundTag replacement) {
        Tag slot = stack.get("Slot");
        Tag lowerSlot = stack.get("slot");
        stack.keySet().clear();
        replacement.entrySet().forEach(entry -> stack.put(entry.getKey(), entry.getValue()));
        if (slot != null) stack.put("Slot", slot);
        if (lowerSlot != null) stack.put("slot", lowerSlot);
    }

    static boolean unwrapStackForRemoval(CompoundTag stack) {
        return CARRIER.equals(stack.getStringOr("id", "")) && unwrap(stack, true);
    }

    private static boolean unwrap(CompoundTag carrier, boolean removing) {
        var payload = payload(carrier);
        var original = payload.getCompoundOrEmpty("original").copy();
        String id = original.getStringOr("id", "");
        boolean sealed = payload.getBooleanOr("sealed", false);
        if (!sealed) original.putInt("count", amount(carrier));
        // Honour an anvil rename applied while this stack was in preservation.
        var name = carrier.getCompoundOrEmpty("components").get("minecraft:custom_name");
        if (name != null) {
            var patch = original.getCompoundOrEmpty("components");
            patch.put("minecraft:custom_name", name.copy());
            original.put("components", patch);
        }
        if (payload.getIntOr("schema", 0) != 1 || CARRIER.equals(id)
                || sealed && amount(carrier) != 1 || !canRead(original, id)) {
            if (removing) throw new IllegalStateException("Cannot restore preserved material " + id
                + " and its components. Restore the original item and component providers before removing ReSource.");
            return false;
        }
        replace(carrier, original);
        return true;
    }

    /** Inspect normal inventories even if a carrier was moved into an offline player's inventory.
     * Other storage adapters call unwrapStackForRemoval only on their own typed item records. */
    public static boolean unwrapForRemoval(Tag document) {
        if (!(document instanceof CompoundTag root)) return false;
        boolean[] changed = {false};
        Consumer<CompoundTag> visitor = stack -> changed[0] |= unwrapStackForRemoval(stack);
        visitContainerItems(root, visitor);
        visitEntityInventory(root, visitor);
        if (isCorpseDeath(root)) visitCorpseDeath(root, visitor);
        visitLootrData(root, visitor);
        for (Tag entry : root.getListOrEmpty("entities")) {
            if (entry instanceof CompoundTag entity) visitEntityInventory(entity, visitor);
        }
        for (Tag entry : root.getListOrEmpty("Entities")) {
            if (entry instanceof CompoundTag entity) visitEntityInventory(entity, visitor);
        }
        if (root.get("Level") instanceof CompoundTag level) {
            for (Tag entry : level.getListOrEmpty("Entities")) {
                if (entry instanceof CompoundTag entity) visitEntityInventory(entity, visitor);
            }
        }
        if (root.getCompoundOrEmpty("Data").get("Player") instanceof CompoundTag player) visitEntityInventory(player, visitor);
        return changed[0];
    }

    static boolean isCorpseDeath(CompoundTag node) {
        return node.contains("MainInventory")
            || node.contains("ArmorInventory")
            || node.contains("OffHandInventory")
            || (node.contains("Equipment") && (node.contains("PlayerUuid") || node.contains("Timestamp") || node.contains("Items")));
    }

    static void visitCorpseDeath(CompoundTag death, Consumer<CompoundTag> visitor) {
        for (String field : List.of("MainInventory", "ArmorInventory", "OffHandInventory", "Items")) {
            visitList(death.get(field), visitor);
        }
        for (Tag entry : death.getListOrEmpty("Equipment")) {
            if (entry instanceof CompoundTag slot) {
                if (slot.contains("item")) visitField(slot, "item", visitor);
                else if (slot.contains("id")) visitStack(slot, visitor);
            }
        }
    }

    private static void visitCorpseDeathDirect(CompoundTag death, Consumer<CompoundTag> stackVisitor) {
        for (String field : List.of("MainInventory", "ArmorInventory", "OffHandInventory", "Items")) {
            visitDirectStackList(death.get(field), stackVisitor);
        }
        for (Tag entry : death.getListOrEmpty("Equipment")) {
            if (entry instanceof CompoundTag slot) {
                if (slot.contains("item")) visitDirectStackField(slot, "item", stackVisitor);
                else if (slot.contains("id")) stackVisitor.accept(slot);
            }
        }
    }

    static void visitLootrData(CompoundTag root, Consumer<CompoundTag> visitor) {
        if (!(root.get("data") instanceof ListTag stores)) return;
        for (Tag entry : stores) {
            if (entry instanceof CompoundTag store
                    && store.contains("info")
                    && store.get("inventories") instanceof CompoundTag inventories) {
                for (String playerUuid : inventories.keySet()) {
                    visitList(inventories.get(playerUuid), visitor);
                }
            }
        }
    }

    static void visitPlayerInventory(CompoundTag entity, Consumer<CompoundTag> visitor) {
        visitList(entity.get("Inventory"), visitor);
        visitList(entity.get("EnderItems"), visitor);
        var equipment = entity.getCompoundOrEmpty("equipment");
        for (String key : Set.of("mainhand", "offhand", "head", "chest", "legs", "feet", "body", "saddle"))
            visitField(equipment, key, visitor);
        visitEntityAttachments(entity, visitor);
    }

    private static void visitEntityAttachments(CompoundTag entity, Consumer<CompoundTag> visitor) {
        if (!(entity.get("neoforge:attachments") instanceof CompoundTag attachments)) return;
        if (attachments.get("curios:inventory") instanceof CompoundTag curiosInv) {
            visitCuriosInventory(curiosInv, visitor);
        }
        if (attachments.get("travelersbackpack:travelers_backpack") instanceof CompoundTag tb) {
            visitField(tb, "Backpack", visitor);
        }
        if (attachments.get("sophisticatedstorageinmotion:storage_item") instanceof CompoundTag ssim) {
            visitField(ssim, "storage_item", visitor);
        }
    }

    private static void visitEntityAttachmentsDirect(CompoundTag entity, Consumer<CompoundTag> stackVisitor) {
        if (!(entity.get("neoforge:attachments") instanceof CompoundTag attachments)) return;
        if (attachments.get("curios:inventory") instanceof CompoundTag curiosInv) {
            visitCuriosInventoryDirect(curiosInv, stackVisitor);
        }
        if (attachments.get("travelersbackpack:travelers_backpack") instanceof CompoundTag tb) {
            visitDirectStackField(tb, "Backpack", stackVisitor);
        }
        if (attachments.get("sophisticatedstorageinmotion:storage_item") instanceof CompoundTag ssim) {
            visitDirectStackField(ssim, "storage_item", stackVisitor);
        }
    }

    private static void visitCuriosInventory(CompoundTag curiosInv, Consumer<CompoundTag> visitor) {
        for (Tag entry : curiosInv.getListOrEmpty("Curios")) {
            if (!(entry instanceof CompoundTag record)) continue;
            if (record.get("StacksHandler") instanceof CompoundTag handler) {
                visitCuriosStacksHandler(handler, visitor);
            } else if (record.contains("Stacks") || record.contains("Cosmetics") || record.contains("invalidStacks")) {
                visitCuriosStacksHandler(record, visitor);
            } else {
                for (String slotType : record.keySet()) {
                    if (record.get(slotType) instanceof CompoundTag handler) {
                        visitCuriosStacksHandler(handler, visitor);
                    }
                }
            }
        }
        visitList(curiosInv.get("invalidStacks"), visitor);
    }

    private static void visitCuriosStacksHandler(CompoundTag handler, Consumer<CompoundTag> visitor) {
        for (String section : List.of("Stacks", "Cosmetics")) {
            if (handler.get(section) instanceof CompoundTag inv) {
                for (Tag item : inv.getListOrEmpty("Items")) {
                    if (item instanceof CompoundTag slot) {
                        if (slot.contains("Stack")) visitField(slot, "Stack", visitor);
                        else if (slot.contains("item")) visitField(slot, "item", visitor);
                        else if (slot.contains("id")) visitStack(slot, visitor);
                    }
                }
            }
        }
        visitList(handler.get("invalidStacks"), visitor);
    }

    private static void visitCuriosInventoryDirect(CompoundTag curiosInv, Consumer<CompoundTag> stackVisitor) {
        for (Tag entry : curiosInv.getListOrEmpty("Curios")) {
            if (!(entry instanceof CompoundTag record)) continue;
            if (record.get("StacksHandler") instanceof CompoundTag handler) {
                visitCuriosStacksHandlerDirect(handler, stackVisitor);
            } else if (record.contains("Stacks") || record.contains("Cosmetics") || record.contains("invalidStacks")) {
                visitCuriosStacksHandlerDirect(record, stackVisitor);
            } else {
                for (String slotType : record.keySet()) {
                    if (record.get(slotType) instanceof CompoundTag handler) {
                        visitCuriosStacksHandlerDirect(handler, stackVisitor);
                    }
                }
            }
        }
        visitDirectStackList(curiosInv.get("invalidStacks"), stackVisitor);
    }

    private static void visitCuriosStacksHandlerDirect(CompoundTag handler, Consumer<CompoundTag> stackVisitor) {
        for (String section : List.of("Stacks", "Cosmetics")) {
            if (handler.get(section) instanceof CompoundTag inv) {
                for (Tag item : inv.getListOrEmpty("Items")) {
                    if (item instanceof CompoundTag slot) {
                        if (slot.contains("Stack")) visitDirectStackField(slot, "Stack", stackVisitor);
                        else if (slot.contains("item")) visitDirectStackField(slot, "item", stackVisitor);
                        else if (slot.contains("id")) stackVisitor.accept(slot);
                    }
                }
            }
        }
        visitDirectStackList(handler.get("invalidStacks"), stackVisitor);
    }

    private static void visitEntityInventory(CompoundTag entity, Consumer<CompoundTag> visitor) {
        visitPlayerInventory(entity, visitor);
        var id = entity.getStringOr("id", "");
        if ("corpse:corpse".equals(id) || (entity.get("Death") instanceof CompoundTag d && isCorpseDeath(d))) {
            if (entity.get("Death") instanceof CompoundTag death) visitCorpseDeath(death, visitor);
        }
        if (id.startsWith("minecraft:")) visitList(entity.get("Items"), visitor);
        if (id.equals("minecraft:item") || id.equals("minecraft:item_frame") || id.equals("minecraft:glow_item_frame"))
            visitField(entity, "Item", visitor);
        for (Tag entry : entity.getListOrEmpty("Passengers")) {
            if (entry instanceof CompoundTag passenger) visitEntityInventory(passenger, visitor);
        }
    }
}
