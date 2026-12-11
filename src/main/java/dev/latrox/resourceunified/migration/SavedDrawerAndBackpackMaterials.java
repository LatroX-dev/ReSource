package dev.latrox.resourceunified.migration;

import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;

/**
 * Storage protection and offline migration support for:
 * <ul>
 *   <li>Functional Storage (1x1/1x2/2x2 wooden &amp; framed drawers, compacting drawers,
 *       simple compacting drawers, armory cabinets, picked-up drawer items, and Ender Drawers saved data).</li>
 *   <li>Storage Drawers (1/2/4-slot standard drawers, 2/3-slot compacting/fractional drawers,
 *       taped drawers via block_entity_data, and detached drawer items).</li>
 *   <li>Sophisticated Backpacks (placed backpack block entities and the global
 *       {@code sophisticatedbackpacks:backpack_storage} saved data, preserving oversized stack counts).</li>
 *   <li>Sophisticated Storage picked-up shulker boxes and packing-taped containers
 *       ({@code sophisticatedstorage:item_contents_storage} saved data, preserving oversized stack counts).</li>
 * </ul>
 */
public final class SavedDrawerAndBackpackMaterials {
    public static final Identifier FUNCTIONAL_ENDER_STORAGE =
        Identifier.fromNamespaceAndPath("functionalstorage", "ender");
    public static final Identifier SOPHISTICATED_BACKPACK_STORAGE =
        Identifier.fromNamespaceAndPath("sophisticatedbackpacks", "backpack_storage");
    public static final Identifier SOPHISTICATED_STORAGE_CONTENTS =
        Identifier.fromNamespaceAndPath("sophisticatedstorage", "item_contents_storage");
    public static final Identifier SOPHISTICATED_LINKED_STORAGE_GROUPS =
        Identifier.fromNamespaceAndPath("sophisticatedcore", "linked_storage_groups");
    public static final Identifier SOPHISTICATED_LINKED_STORAGE_GROUPS_LEGACY =
        Identifier.fromNamespaceAndPath("sophisticatedcore", "sophisticatedcore_linked_storage_groups");
    public static final Identifier SOPHISTICATED_MOVING_STORAGE =
        Identifier.fromNamespaceAndPath("sophisticatedstorageinmotion", "moving_storage_data");
    public static final Identifier SOPHISTICATED_SETTINGS_TEMPLATES =
        Identifier.fromNamespaceAndPath("sophisticatedcore", "settings_templates");
    public static final Identifier SOPHISTICATED_BACKPACK_TEMPLATES =
        Identifier.fromNamespaceAndPath("sophisticatedbackpacks", "backpack_templates");
    public static final Identifier SOPHISTICATED_MOUNTED_STORAGE =
        Identifier.fromNamespaceAndPath("sophisticatedcore", "mounted_storage");
    public static final Identifier DANK_STORAGE_DATAS =
        Identifier.fromNamespaceAndPath("dankstorage", "datas");
    static final Identifier MEKANISM_PERSONAL_STORAGE_MIGRATION =
        Identifier.fromNamespaceAndPath("mekanism", "personal_storage/migration");
    static final Identifier MEKANISM_INVENTORY_FREQUENCY_MIGRATION =
        Identifier.fromNamespaceAndPath("mekanism", "frequency/inventory/migration");

    private static final String FUNCTIONAL_NS = "functionalstorage:";
    private static final String BACKPACK_BE = "sophisticatedbackpacks:backpack";
    private static final String DECORATION_TABLE_BE = "sophisticatedstorage:decoration_table";
    private static final String DANK_DOCK_BE = "dankstorage:dock";
    private static final String TRAVELERS_BACKPACK_BE = "travelersbackpack:travelers_backpack";
    private static final Set<String> STORAGE_DRAWER_BES = Set.of(
        "storagedrawers:standard_drawers_1",
        "storagedrawers:standard_drawers_2",
        "storagedrawers:standard_drawers_4",
        "storagedrawers:fractional_drawers_2",
        "storagedrawers:fractional_drawers_3",
        "storagedrawers:trim",
        "storagedrawers:controller",
        "storagedrawers:controller_io",
        "storagedrawers:framing_table");

    private SavedDrawerAndBackpackMaterials() {}

    public static boolean isMekanismPersonalStorage(Identifier id) {
        return id != null && "mekanism".equals(id.getNamespace()) && id.getPath().startsWith("personal_storage/");
    }

    public static boolean isMekanismInventoryFrequency(Identifier id) {
        return id != null && "mekanism".equals(id.getNamespace()) && id.getPath().startsWith("frequency/inventory/");
    }

    public static boolean isSupportedSavedData(Identifier id) {
        return FUNCTIONAL_ENDER_STORAGE.equals(id)
            || SOPHISTICATED_BACKPACK_STORAGE.equals(id)
            || SOPHISTICATED_STORAGE_CONTENTS.equals(id)
            || SOPHISTICATED_LINKED_STORAGE_GROUPS.equals(id)
            || SOPHISTICATED_LINKED_STORAGE_GROUPS_LEGACY.equals(id)
            || SOPHISTICATED_MOVING_STORAGE.equals(id)
            || SOPHISTICATED_SETTINGS_TEMPLATES.equals(id)
            || SOPHISTICATED_BACKPACK_TEMPLATES.equals(id)
            || SOPHISTICATED_MOUNTED_STORAGE.equals(id)
            || DANK_STORAGE_DATAS.equals(id)
            || isMekanismPersonalStorage(id)
            || isMekanismInventoryFrequency(id);
    }

    static boolean supportsBlockEntity(CompoundTag entity) {
        String id = entity.getStringOr("id", "");
        if (STORAGE_DRAWER_BES.contains(id) || BACKPACK_BE.equals(id) || DECORATION_TABLE_BE.equals(id)
                || DANK_DOCK_BE.equals(id) || TRAVELERS_BACKPACK_BE.equals(id)) {
            return true;
        }
        return id.startsWith(FUNCTIONAL_NS) && functionalHandler(entity) != null;
    }

    /**
     * Visits outer stack records stored in a Functional Storage, Storage Drawers, or placed
     * Sophisticated Backpack block entity. Returns {@code true} if the block entity was recognized.
     */
    static boolean visitBlockEntity(CompoundTag entity, Consumer<CompoundTag> visitor) {
        String id = entity.getStringOr("id", "");
        if (id.startsWith(FUNCTIONAL_NS)) {
            CompoundTag handler = functionalHandler(entity);
            if (handler != null) {
                visitFunctionalHandler(handler, visitor);
                return true;
            }
        }
        if (STORAGE_DRAWER_BES.contains(id)) {
            visitStorageDrawers(entity, visitor);
            return true;
        }
        if (BACKPACK_BE.equals(id)) {
            if (entity.get("backpackData") instanceof CompoundTag backpackStack && backpackStack.contains("id")) {
                visitor.accept(backpackStack);
            }
            return true;
        }
        if (DANK_DOCK_BE.equals(id)) {
            if (entity.get("dank") instanceof CompoundTag dankStack && dankStack.contains("id")) {
                visitor.accept(dankStack);
            }
            return true;
        }
        if (TRAVELERS_BACKPACK_BE.equals(id)) {
            if (entity.get("Backpack") instanceof CompoundTag backpackStack && backpackStack.contains("id")) {
                visitor.accept(backpackStack);
            }
            return true;
        }
        if (DECORATION_TABLE_BE.equals(id)) {
            for (String key : List.of("decorativeBlocks", "dyes", "storageBlock")) {
                if (entity.get(key) instanceof CompoundTag handler) {
                    for (Tag entry : handler.getListOrEmpty("stacks")) {
                        if (entry instanceof CompoundTag stack && stack.contains("id")) {
                            visitor.accept(stack);
                        }
                    }
                }
            }
            if (entity.get("result") instanceof CompoundTag result && result.contains("id")) {
                visitor.accept(result);
            }
            return true;
        }
        return false;
    }

    /** Visits item stacks inside a picked-up Functional Storage drawer's {@code functionalstorage:tile} component. */
    static void visitFunctionalStorageTile(CompoundTag tile, Consumer<CompoundTag> visitor) {
        CompoundTag handler = functionalHandler(tile);
        if (handler != null) {
            visitFunctionalHandler(handler, visitor);
        }
    }

    private static CompoundTag functionalHandler(CompoundTag parent) {
        if (parent.get("TitaniumData") instanceof CompoundTag titanium
                && titanium.get("handler") instanceof CompoundTag handler) {
            return handler;
        }
        return parent.get("handler") instanceof CompoundTag handler ? handler : null;
    }

    private static void visitFunctionalHandler(CompoundTag handler, Consumer<CompoundTag> visitor) {
        boolean structured = false;
        boolean compacting = handler.contains("Parent");
        if (handler.get("BigItems") instanceof CompoundTag bigItems) {
            structured = true;
            for (String slotKey : bigItems.keySet()) {
                if (bigItems.get(slotKey) instanceof CompoundTag slot
                        && slot.get("Stack") instanceof CompoundTag stack && stack.contains("id")) {
                    if (compacting) {
                        // In Functional Storage compacting drawers, BigItems[i].Amount stores the tier
                        // conversion divisor (e.g. 1/9/81), not the item quantity (which lives on handler.Amount).
                        if (!SavedMaterialStacks.isSealedParcel(stack)) {
                            visitUnitPrototype(stack, visitor);
                        }
                    } else {
                        visitUnitSlot(slot, "Amount", stack, visitor);
                    }
                }
            }
        }
        if (handler.get("Parent") instanceof CompoundTag parent && parent.contains("id")) {
            structured = true;
            if (!SavedMaterialStacks.isSealedParcel(parent)) {
                visitUnitPrototype(parent, visitor);
            }
        }
        if (!structured) {
            // ArmoryCabinetInventoryHandler stores slot index -> serialized ItemStack directly under handler.
            for (String slotKey : handler.keySet()) {
                if (isNonNegativeInt(slotKey)
                        && handler.get(slotKey) instanceof CompoundTag stack && stack.contains("id")) {
                    visitor.accept(stack);
                }
            }
        }
    }

    private static void visitStorageDrawers(CompoundTag entity, Consumer<CompoundTag> visitor) {
        Tag drawersTag = entity.get("Drawers");
        if (drawersTag instanceof ListTag list) {
            for (Tag entry : list) {
                if (entry instanceof CompoundTag slot
                        && slot.get("Item") instanceof CompoundTag stack && stack.contains("id")) {
                    visitUnitSlot(slot, "Count", stack, visitor);
                }
            }
        } else if (drawersTag instanceof CompoundTag fractional) {
            // Fractional/compacting Storage Drawers store the combined count on fractional.Count,
            // while Items[i] only holds the tier prototype and Conv ratio (no per-entry Count key).
            for (Tag entry : fractional.getListOrEmpty("Items")) {
                if (entry instanceof CompoundTag slot
                        && slot.get("Item") instanceof CompoundTag stack && stack.contains("id")) {
                    if (!SavedMaterialStacks.isSealedParcel(stack)) {
                        visitUnitPrototype(stack, visitor);
                    }
                }
            }
        }
        for (String matKey : List.of("MatB", "MatS", "MatF", "MatT", "Input", "Result")) {
            if (entity.get(matKey) instanceof CompoundTag matStack && matStack.contains("id")) {
                visitor.accept(matStack);
            }
        }
    }

    /** Visits framing block items inside a picked-up Storage Drawers {@code storagedrawers:frame_data} component. */
    static void visitStorageDrawersFrameData(CompoundTag frameData, Consumer<CompoundTag> visitor) {
        for (String part : List.of("base", "side", "front", "trim")) {
            if (frameData.get(part) instanceof CompoundTag matStack && matStack.contains("id")) {
                visitor.accept(matStack);
            }
        }
    }

    /** Visits a Storage Drawers {@code storagedrawers:detached_drawer_content} component with {@code itemCount} scaling. */
    static void visitDetachedDrawer(CompoundTag detached, Consumer<CompoundTag> visitor) {
        if (detached.get("item") instanceof CompoundTag stack && stack.contains("id")) {
            visitUnitSlot(detached, "itemCount", stack, visitor);
        }
    }

    /** Visits item stacks stored in Functional Storage's {@code functionalstorage:ender} saved data. */
    static void visitEnderData(CompoundTag data, Consumer<CompoundTag> visitor) {
        if (!(data.get("Ender") instanceof CompoundTag ender)) {
            return;
        }
        for (String freq : ender.keySet()) {
            if (ender.get(freq) instanceof CompoundTag handler) {
                visitFunctionalHandler(handler, visitor);
            }
        }
    }

    /**
     * Visits item stacks stored in Sophisticated Backpacks' {@code sophisticatedbackpacks:backpack_storage}
     * saved data (supporting both the current UUID-map codec and the legacy list format) while
     * preserving oversized stack-upgrade counts.
     */
    static void visitBackpackData(CompoundTag data, Consumer<CompoundTag> visitor) {
        visitBackpackData(data, visitor, null);
    }

    static void visitBackpackData(CompoundTag data, Consumer<CompoundTag> visitor,
                                  BiConsumer<String, CompoundTag> entityVisitor) {
        visitSophisticatedContentsMap(data.get("backpackContents"), visitor, entityVisitor);
    }

    /**
     * Visits item stacks stored in Sophisticated Storage's {@code sophisticatedstorage:item_contents_storage}
     * saved data (picked-up shulker boxes and packing-taped chests/barrels), preserving oversized stack counts.
     */
    static void visitSophisticatedStorageContents(CompoundTag data, Consumer<CompoundTag> visitor) {
        visitSophisticatedStorageContents(data, visitor, null);
    }

    static void visitSophisticatedStorageContents(CompoundTag data, Consumer<CompoundTag> visitor,
                                                  BiConsumer<String, CompoundTag> entityVisitor) {
        visitSophisticatedContentsMap(data.get("storageContents"), visitor, entityVisitor);
        if (data.get("additionalBeData") instanceof CompoundTag extra) {
            for (String uuid : extra.keySet()) {
                if (extra.get(uuid) instanceof CompoundTag beData) {
                    if (beData.get("storageWrapper") instanceof CompoundTag wrapper) {
                        if (wrapper.get("contents") instanceof CompoundTag contents) {
                            visitSophisticatedContents(contents, visitor, entityVisitor);
                        }
                        if (wrapper.get("renderData") instanceof CompoundTag renderData) {
                            visitSophisticatedRenderData(renderData, visitor);
                        }
                        if (wrapper.get("renderInfo") instanceof CompoundTag renderInfo) {
                            visitSophisticatedRenderData(renderInfo, visitor);
                        }
                    }
                    if (beData.get("renderInfo") instanceof CompoundTag renderInfo) {
                        visitSophisticatedRenderData(renderInfo, visitor);
                    }
                    for (String tankKey : List.of("tankContents", "tankSharedContents")) {
                        if (beData.get(tankKey) instanceof CompoundTag tankContents) {
                            visitSophisticatedContents(tankContents, visitor, entityVisitor);
                        }
                    }
                }
            }
        }
    }

    /** Visits saved settings templates in {@code sophisticatedcore:settings_templates}. */
    static void visitSophisticatedSettingsTemplates(CompoundTag data, Consumer<CompoundTag> visitor,
                                                    BiConsumer<String, CompoundTag> entityVisitor) {
        for (String mapKey : List.of("playerTemplates", "playerNamedTemplates")) {
            if (data.get(mapKey) instanceof CompoundTag byPlayer) {
                for (String playerKey : byPlayer.keySet()) {
                    if (byPlayer.get(playerKey) instanceof CompoundTag templates) {
                        for (String templateKey : templates.keySet()) {
                            if (templates.get(templateKey) instanceof CompoundTag settings) {
                                visitSophisticatedSettings(settings, visitor, entityVisitor);
                            }
                        }
                    }
                }
            }
        }
    }

    /** Visits saved backpack templates in {@code sophisticatedbackpacks:backpack_templates}. */
    static void visitBackpackTemplates(CompoundTag data, Consumer<CompoundTag> visitor,
                                       BiConsumer<String, CompoundTag> entityVisitor) {
        if (data.get("backpackTemplates") instanceof CompoundTag templates) {
            for (String key : templates.keySet()) {
                if (templates.get(key) instanceof CompoundTag template
                        && template.get("contents") instanceof CompoundTag contents) {
                    visitSophisticatedContents(contents, visitor, entityVisitor);
                }
            }
        }
    }

    private static void visitSophisticatedContentsMap(Tag contentsTag, Consumer<CompoundTag> visitor,
                                                      BiConsumer<String, CompoundTag> entityVisitor) {
        if (contentsTag instanceof CompoundTag map) {
            for (String uuid : map.keySet()) {
                if (map.get(uuid) instanceof CompoundTag container) {
                    visitSophisticatedContents(container, visitor, entityVisitor);
                }
            }
        } else if (contentsTag instanceof ListTag legacyList) {
            for (Tag entry : legacyList) {
                if (entry instanceof CompoundTag record
                        && record.get("contents") instanceof CompoundTag container) {
                    visitSophisticatedContents(container, visitor, entityVisitor);
                }
            }
        }
    }

    /**
     * Visits a Sophisticated Core {@code ContainerContents} compound (shared by placed
     * Sophisticated Storage containers, {@code sophisticatedbackpacks:backpack_storage}, and
     * {@code sophisticatedstorage:item_contents_storage}): oversized inventory slots, installed
     * upgrades (including legacy {@code upgradeInventory}), remembered slot filters, captured mobs,
     * and tank fluid containers.
     */
    static void visitSophisticatedContents(CompoundTag container, Consumer<CompoundTag> visitor) {
        visitSophisticatedContents(container, visitor, null);
    }

    static void visitSophisticatedContents(CompoundTag container, Consumer<CompoundTag> visitor,
                                           BiConsumer<String, CompoundTag> entityVisitor) {
        var inventory = container.getCompoundOrEmpty("inventory");
        String field = inventory.contains("stacks") ? "stacks" : "Items";
        for (Tag entry : inventory.getListOrEmpty(field)) {
            if (!(entry instanceof CompoundTag stack) || !stack.contains("id")) {
                continue;
            }
            visitOversizedStack(stack, visitor);
        }
        for (String upgradeKey : List.of("upgrades", "upgradeInventory")) {
            if (container.get(upgradeKey) instanceof CompoundTag upgrades) {
                String upgradeField = upgrades.contains("stacks") ? "stacks" : "Items";
                for (Tag entry : upgrades.getListOrEmpty(upgradeField)) {
                    if (entry instanceof CompoundTag stack && stack.contains("id")) {
                        visitor.accept(stack);
                    }
                }
            }
        }
        if (container.get("settings") instanceof CompoundTag settings) {
            visitSophisticatedSettings(settings, visitor, entityVisitor);
        }
        if (container.get("tank") instanceof CompoundTag tank) {
            for (Tag entry : tank.getListOrEmpty("fluidContainers")) {
                if (entry instanceof CompoundTag slot) {
                    visitDisplayItemField(slot, "item", visitor);
                }
            }
        }
    }

    private static void visitSophisticatedSettings(CompoundTag settings, Consumer<CompoundTag> visitor,
                                                   BiConsumer<String, CompoundTag> entityVisitor) {
        if (settings.get("categories") instanceof CompoundTag categories) {
            if (categories.get("memory") instanceof CompoundTag memory) {
                visitSophisticatedMemoryCategory(memory, visitor);
            }
            if (categories.get("capturedMobs") instanceof CompoundTag capturedMobs) {
                visitSophisticatedCapturedMobs(capturedMobs, visitor, entityVisitor);
            }
        }
        // Pre-26.1.2 legacy Sophisticated settings stored memory directly under settings.memory.
        if (settings.get("memory") instanceof CompoundTag legacyMemory) {
            visitSophisticatedMemoryCategory(legacyMemory, visitor);
        }
    }

    private static void visitSophisticatedMemoryCategory(CompoundTag memory, Consumer<CompoundTag> visitor) {
        if (memory.get("slotFilterStacks") instanceof CompoundTag filterStacks) {
            for (String slotKey : filterStacks.keySet()) {
                if (filterStacks.get(slotKey) instanceof CompoundTag stack && stack.contains("id")) {
                    visitUnitPrototype(stack, visitor);
                }
            }
        }
        if (memory.get("slotFilterItems") instanceof CompoundTag filterItems) {
            for (String slotKey : List.copyOf(filterItems.keySet())) {
                if (filterItems.get(slotKey) instanceof StringTag idTag) {
                    String oldId = idTag.value();
                    if (oldId.isEmpty() || "minecraft:air".equals(oldId)) continue;
                    CompoundTag synthetic = new CompoundTag();
                    synthetic.putString("id", oldId);
                    visitor.accept(synthetic);
                    String newId = synthetic.getStringOr("id", "");
                    // slotFilterItems uses bare Item.CODEC (no components/markers), so only write back
                    // clean plain item ID replacements (never debug_stick tokens or preserved carriers).
                    if (!newId.isEmpty() && !newId.equals(oldId)
                            && !synthetic.contains("components")
                            && !synthetic.contains(PortableMaterialStacks.KEY)) {
                        filterItems.putString(slotKey, newId);
                    }
                }
            }
        }
    }

    private static void visitSophisticatedCapturedMobs(CompoundTag capturedMobs, Consumer<CompoundTag> visitor,
                                                       BiConsumer<String, CompoundTag> entityVisitor) {
        for (Tag entry : capturedMobs.getListOrEmpty("capturedMobs")) {
            if (entry instanceof CompoundTag mob && mob.get("entityNbt") instanceof CompoundTag entityNbt) {
                String entityType = mob.getStringOr("entityType", "");
                if (entityVisitor != null) {
                    entityVisitor.accept(entityType, entityNbt);
                } else {
                    SavedMaterialStacks.visitEntityStacks(entityType, entityNbt, visitor);
                }
            }
        }
    }

    /** Visits item stacks stored in Sophisticated Core's {@code sophisticatedcore:linked_storage_groups} saved data. */
    static void visitSophisticatedLinkedGroups(CompoundTag data, Consumer<CompoundTag> visitor) {
        visitSophisticatedLinkedGroups(data, visitor, null);
    }

    static void visitSophisticatedLinkedGroups(CompoundTag data, Consumer<CompoundTag> visitor,
                                               BiConsumer<String, CompoundTag> entityVisitor) {
        Tag groupsTag = data.get("groups");
        if (groupsTag instanceof ListTag list) {
            for (Tag entry : list) {
                if (entry instanceof CompoundTag group) {
                    visitLinkedGroup(group, visitor, entityVisitor);
                }
            }
        } else if (groupsTag instanceof CompoundTag map) {
            for (String key : map.keySet()) {
                if (map.get(key) instanceof CompoundTag group) {
                    visitLinkedGroup(group, visitor, entityVisitor);
                }
            }
        }
    }

    private static void visitLinkedGroup(CompoundTag group, Consumer<CompoundTag> visitor,
                                         BiConsumer<String, CompoundTag> entityVisitor) {
        if (group.get("contents") instanceof CompoundTag contents) {
            visitSophisticatedContents(contents, visitor, entityVisitor);
        }
        if (group.get("virtual_carrier") instanceof CompoundTag carrier) {
            if (carrier.contains("id")) {
                visitor.accept(carrier);
            }
            if (carrier.get("renderInfo") instanceof CompoundTag renderInfo) {
                visitSophisticatedRenderData(renderInfo, visitor);
            }
            if (carrier.get("renderData") instanceof CompoundTag renderData) {
                visitSophisticatedRenderData(renderData, visitor);
            }
        }
    }

    /** Visits buffered item stacks stored in Mekanism's {@code mekanism:frequency/inventory/*} Entangloporter saved data. */
    static void visitMekanismInventoryFrequencyData(CompoundTag data, Consumer<CompoundTag> visitor) {
        for (Tag entry : data.getListOrEmpty("freq_list")) {
            if (entry instanceof CompoundTag freq && freq.get("item") instanceof CompoundTag stored) {
                SavedMachineMaterials.visitMekanismStored(stored, visitor);
            }
        }
    }

    /**
     * Visits oversized item stacks and ghost filter stacks stored in Dank Storage's
     * {@code dankstorage:datas} saved data (supporting both {@code data.datas[*].contents} and
     * legacy {@code data.contents}).
     */
    static void visitDankData(CompoundTag data, Consumer<CompoundTag> visitor) {
        for (Tag entry : data.getListOrEmpty("datas")) {
            if (entry instanceof CompoundTag record && record.get("contents") instanceof CompoundTag contents) {
                visitDankContents(contents, visitor);
            }
        }
        if (data.get("contents") instanceof CompoundTag legacyContents) {
            visitDankContents(legacyContents, visitor);
        }
    }

    private static void visitDankContents(CompoundTag contents, Consumer<CompoundTag> visitor) {
        for (String key : List.of("Items", "GhostItems")) {
            for (Tag entry : contents.getListOrEmpty(key)) {
                if (entry instanceof CompoundTag stack && stack.contains("id")) {
                    visitOversizedStack(stack, visitor);
                }
            }
        }
    }

    /**
     * Visits Sophisticated Core's {@code RenderData} compound ({@code storageWrapper.renderData} or
     * {@code sophisticatedcore:render_data} component), which mirrors installed upgrade {@code ItemStack}s
     * ({@code upgradeItems}) and displayed item templates ({@code display.displayItems[*].item}).
     */
    static void visitSophisticatedRenderData(CompoundTag renderData, Consumer<CompoundTag> visitor) {
        for (Tag entry : renderData.getListOrEmpty("upgradeItems")) {
            if (entry instanceof CompoundTag stack && stack.contains("id")) {
                visitor.accept(stack);
            }
        }
        if (renderData.get("display") instanceof CompoundTag display) {
            for (Tag entry : display.getListOrEmpty("displayItems")) {
                if (entry instanceof CompoundTag displayItem) {
                    visitDisplayItemField(displayItem, "item", visitor);
                }
            }
        }
        // Pre-26.1.2 legacy RenderData stored displayed items under itemDisplay.items[*].item or itemDisplay.item.
        if (renderData.get("itemDisplay") instanceof CompoundTag itemDisplay) {
            for (Tag entry : itemDisplay.getListOrEmpty("items")) {
                if (entry instanceof CompoundTag itemEntry) {
                    visitDisplayItemField(itemEntry, "item", visitor);
                }
            }
            visitDisplayItemField(itemDisplay, "item", visitor);
        }
    }

    private static void visitDisplayItemField(CompoundTag parent, String key, Consumer<CompoundTag> visitor) {
        Tag value = parent.get(key);
        if (value instanceof CompoundTag stack && stack.contains("id")) {
            visitor.accept(stack);
        } else if (value instanceof StringTag idTag) {
            var stack = new CompoundTag();
            stack.put("id", idTag);
            visitor.accept(stack);
            if (stack.size() == 1 && stack.get("id") != null) parent.put(key, stack.get("id"));
            else parent.put(key, stack);
        }
    }

    private static void visitBackpackContainer(CompoundTag container, Consumer<CompoundTag> visitor) {
        visitSophisticatedContents(container, visitor);
    }

    /** Visits item slots stored in Mekanism's {@code mekanism:personal_storage/<player-uuid>} saved data. */
    static void visitMekanismPersonalStorageData(CompoundTag data, Consumer<CompoundTag> visitor) {
        for (String key : data.keySet()) {
            if (data.get(key) instanceof ListTag slots) {
                for (Tag entry : slots) {
                    if (entry instanceof CompoundTag slot) {
                        SavedMachineMaterials.visitMekanismStored(slot, visitor);
                    }
                }
            }
        }
    }

    static void visitSavedData(Identifier id, CompoundTag root, Consumer<CompoundTag> visitor) {
        CompoundTag data = root.getCompoundOrEmpty("data");
        if (FUNCTIONAL_ENDER_STORAGE.equals(id)) {
            visitEnderData(data, stack -> SavedMaterialStacks.visitStack(stack, visitor));
        } else if (SOPHISTICATED_BACKPACK_STORAGE.equals(id)) {
            visitBackpackData(data, stack -> SavedMaterialStacks.visitStack(stack, visitor));
        } else if (SOPHISTICATED_STORAGE_CONTENTS.equals(id)
                || SOPHISTICATED_MOVING_STORAGE.equals(id)
                || SOPHISTICATED_MOUNTED_STORAGE.equals(id)) {
            visitSophisticatedStorageContents(data, stack -> SavedMaterialStacks.visitStack(stack, visitor));
        } else if (SOPHISTICATED_LINKED_STORAGE_GROUPS.equals(id) || SOPHISTICATED_LINKED_STORAGE_GROUPS_LEGACY.equals(id)) {
            visitSophisticatedLinkedGroups(data, stack -> SavedMaterialStacks.visitStack(stack, visitor));
        } else if (SOPHISTICATED_SETTINGS_TEMPLATES.equals(id)) {
            visitSophisticatedSettingsTemplates(data, stack -> SavedMaterialStacks.visitStack(stack, visitor), null);
        } else if (SOPHISTICATED_BACKPACK_TEMPLATES.equals(id)) {
            visitBackpackTemplates(data, stack -> SavedMaterialStacks.visitStack(stack, visitor), null);
        } else if (DANK_STORAGE_DATAS.equals(id)) {
            visitDankData(data, stack -> SavedMaterialStacks.visitStack(stack, visitor));
        } else if (isMekanismPersonalStorage(id)) {
            visitMekanismPersonalStorageData(data, stack -> SavedMaterialStacks.visitStack(stack, visitor));
        } else if (isMekanismInventoryFrequency(id)) {
            visitMekanismInventoryFrequencyData(data, stack -> SavedMaterialStacks.visitStack(stack, visitor));
        }
    }

    /** Returns {@code true} if the saved data contains any tracked, portable, missing, or preserved material item. */
    public static boolean applies(Identifier id, CompoundTag root) {
        if (!isSupportedSavedData(id)) {
            return false;
        }
        boolean[] tracked = {false};
        visitSavedData(id, root, stack -> {
            if (tracked[0]) return;
            String item = stack.getStringOr("id", "");
            if (stack.contains(PortableMaterialStacks.KEY)
                    || MissingMaterialItems.isTrackedItem(item)
                    || MissingMaterialItems.replacement(item) != null
                    || MissingMaterialItems.isMaterialForm(item)
                    || MissingMaterialItems.PRESERVED_ITEM.equals(item)
                    || stack.getCompoundOrEmpty("components").getCompoundOrEmpty("minecraft:custom_data")
                        .contains(PortableMaterialStacks.KEY)) {
                tracked[0] = true;
            }
        });
        return tracked[0];
    }

    /** Decodes portable representations and recovers missing-supplier materials before codecs run. */
    public static boolean readSavedData(Identifier id, CompoundTag root) {
        boolean[] changed = {false};
        visitSavedData(id, root, stack -> {
            changed[0] |= PortableMaterialStacks.decode(stack);
            changed[0] |= SavedMaterialStacks.recoverStack(stack);
        });
        return changed[0];
    }

    /** Encodes portable representations on disk save so ReSource materials remain readable across mod changes. */
    public static void writeSavedData(Identifier id, CompoundTag root) {
        visitSavedData(id, root, PortableMaterialStacks::encodeStack);
    }

    static boolean decodeForMigration(Identifier id, CompoundTag root) {
        boolean[] changed = {false};
        visitSavedData(id, root, stack -> changed[0] |= PortableMaterialStacks.decode(stack));
        return changed[0];
    }

    static boolean recoverForRemoval(Identifier id, CompoundTag root) {
        boolean[] changed = {false};
        visitSavedData(id, root, stack -> {
            changed[0] |= SavedMaterialStacks.recoverUnreadableStack(stack);
            changed[0] |= SavedMaterialStacks.unwrapStackForRemoval(stack);
        });
        return changed[0];
    }

    private static void visitUnitSlot(CompoundTag slot, String amountKey, CompoundTag stack,
                                      Consumer<CompoundTag> visitor) {
        boolean wasSealed = SavedMaterialStacks.isSealedParcel(stack);
        CompoundTag sealedSnapshot = wasSealed ? stack.copy() : null;
        Tag savedCount = stack.get("count");
        boolean replacedCount = savedCount != null && !(savedCount instanceof NumericTag n && n.intValue() == 1);
        if (replacedCount) {
            stack.put("count", IntTag.valueOf(1));
        }
        boolean restoredExplicitly = false;
        try {
            visitor.accept(stack);
            if (wasSealed && !SavedMaterialStacks.isSealedParcel(stack)) {
                int factor = readCount(stack);
                if (factor < 1) {
                    restoreTag(stack, sealedSnapshot);
                    restoredExplicitly = true;
                    return;
                }
                if (factor > 1) {
                    Tag amountTag = slot.get(amountKey);
                    if (amountTag instanceof NumericTag num) {
                        try {
                            long scaled = Math.multiplyExact(num.longValue(), factor);
                            if (amountTag instanceof net.minecraft.nbt.LongTag) {
                                slot.putLong(amountKey, scaled);
                            } else {
                                slot.putInt(amountKey, Math.toIntExact(scaled));
                            }
                            stack.put("count", IntTag.valueOf(1));
                            restoredExplicitly = true;
                            return;
                        } catch (ArithmeticException overflow) {
                            // Fall through to restore sealed parcel cleanly rather than crashing chunk load or dropping count.
                        }
                    }
                    restoreTag(stack, sealedSnapshot);
                    restoredExplicitly = true;
                }
            }
        } finally {
            if (!restoredExplicitly && replacedCount) {
                stack.put("count", savedCount);
            }
        }
    }

    private static void restoreTag(CompoundTag target, CompoundTag snapshot) {
        target.keySet().clear();
        snapshot.entrySet().forEach(e -> target.put(e.getKey(), e.getValue()));
    }

    private static void visitUnitPrototype(CompoundTag stack, Consumer<CompoundTag> visitor) {
        Tag count = stack.get("count");
        if (count == null || (count instanceof NumericTag n && n.intValue() == 1)) {
            visitor.accept(stack);
            return;
        }
        Tag saved = stack.put("count", IntTag.valueOf(1));
        try {
            visitor.accept(stack);
        } finally {
            stack.put("count", saved);
        }
    }

    static void visitOversizedStack(CompoundTag stack, Consumer<CompoundTag> visitor) {
        int count = readCount(stack);
        if (count <= 1 || SavedMaterialStacks.isSealedParcel(stack)) {
            visitor.accept(stack);
            return;
        }
        CompoundTag preComps = stack.getCompoundOrEmpty("components");
        boolean hadSingleCap = preComps.getIntOr("minecraft:max_stack_size", 64) == 1;
        boolean hadDamage = preComps.contains("minecraft:damage");
        Tag quantity = stack.put("count", IntTag.valueOf(1));
        try {
            visitor.accept(stack);
            // Temporarily setting count=1 causes preserve()/encodeAsToken() to cap non-material stacks at
            // max_stack_size=1. Clear that artificial cap on unsealed multi-item stacks before restoring quantity
            // so Sophisticated containers retain full 64x slot capacity and valid stack-size invariants.
            if (!hadSingleCap && !hadDamage && !SavedMaterialStacks.isSealedParcel(stack)) {
                String afterId = stack.getStringOr("id", "");
                CompoundTag afterComps = stack.getCompoundOrEmpty("components");
                if (afterComps.getIntOr("minecraft:max_stack_size", -1) == 1) {
                    if (MissingMaterialItems.PRESERVED_ITEM.equals(afterId)) {
                        afterComps.remove("minecraft:max_stack_size");
                    } else if ("minecraft:debug_stick".equals(afterId)
                            && afterComps.getCompoundOrEmpty("minecraft:custom_data")
                                .contains(PortableMaterialStacks.KEY)) {
                        afterComps.putInt("minecraft:max_stack_size", 64);
                    }
                }
            }
        } finally {
            stack.put("count", quantity);
        }
    }

    private static int readCount(CompoundTag stack) {
        Tag value = stack.get("count");
        if (value == null) return 1;
        if (!(value instanceof NumericTag number)) return -1;
        int count = number.intValue();
        return number.doubleValue() == count ? count : -1;
    }

    private static boolean isNonNegativeInt(String key) {
        if (key.isEmpty()) return false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }
}
