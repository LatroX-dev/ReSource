package dev.latrox.resourceunified.migration;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/** Item inventories of known machine block entity types. Energy, fluids, filters and recipes use other codecs. */
final class SavedMachineMaterials {
    private enum Layout { SLOTTED, FTBIC, MEKANISM, ENERGIZED_POWER, ENDER_IO, ORDERED, REMATTER }
    private static final Map<String, Layout> TYPES = layouts();

    private SavedMachineMaterials() {}

    private static Map<String, Layout> layouts() {
        var types = new HashMap<String, Layout>();
        register(types, Layout.SLOTTED, "minecraft", """
            blast_furnace brewing_stand campfire chiseled_bookshelf crafter dispenser dropper furnace hopper
            smoker
            """);
        register(types, Layout.ENDER_IO, "enderio", """
            alloy_smelter attractor_obelisk aversion_obelisk crafter drain farming_station fluid_tank
            impulse_hopper inhibitor_obelisk niard painted_travel_anchor painting_machine powered_spawner
            pressurized_fluid_tank relocator_obelisk sag_mill slice_and_splice soul_binder soul_engine
            stirling_generator travel_anchor vacuum_chest vat weather_obelisk wired_charger wireless_charger
            """);
        register(types, Layout.ENERGIZED_POWER, "energizedpower", """
            advanced_auto_crafter advanced_charger advanced_crusher advanced_fluid_pump advanced_powered_furnace
            advanced_pulverizer advanced_uncharger assembling_machine auto_crafter auto_press_mold_maker
            auto_stonecutter block_placer charger coal_engine compressor crusher crystal_growth_chamber
            elite_auto_crafter elite_charger elite_powered_furnace elite_uncharger energizer filtration_plant
            fluid_drainer fluid_filler fluid_freezer fluid_pump fluid_transposer induction_smelter metal_press
            plant_growth_chamber powered_furnace pulverizer sawmill stone_liquefier stone_solidifier teleporter
            uncharger
            """);
        register(types, Layout.FTBIC, "ftbic", """
            advanced_canning_machine advanced_centrifuge advanced_compressor advanced_extruder
            advanced_hydroponic_accelerator advanced_macerator advanced_ore_washer advanced_powered_furnace
            advanced_roller alloy_smelter antimatter_constructor basic_generator batch_feeder canning_machine
            centrifuge charge_pad compressor ev_battery_box extruder geothermal_generator hv_battery_box
            hydroponic_accelerator lv_battery_box macerator mv_battery_box nuclear_reactor ore_washer
            powered_crafting_table powered_furnace pump quarry reactor_simulator reprocessor roller
            """);
        register(types, Layout.MEKANISM, "mekanism", """
            advanced_bin advanced_chemical_tank advanced_combining_factory advanced_compressing_factory
            advanced_crushing_factory advanced_energy_cube advanced_enriching_factory advanced_fluid_tank
            advanced_infusing_factory advanced_injecting_factory advanced_logistical_transporter
            advanced_purifying_factory advanced_sawing_factory advanced_smelting_factory
            antiprotonic_nucleosynthesizer basic_bin basic_chemical_tank basic_combining_factory
            basic_compressing_factory basic_crushing_factory basic_energy_cube basic_enriching_factory
            basic_fluid_tank basic_infusing_factory basic_injecting_factory basic_logistical_transporter
            basic_purifying_factory basic_sawing_factory basic_smelting_factory chemical_crystallizer
            chemical_dissolution_chamber chemical_infuser chemical_injection_chamber chemical_oxidizer
            chemical_washer combiner creative_bin creative_chemical_tank creative_energy_cube
            creative_fluid_tank crusher digital_miner dimensional_stabilizer diversion_transporter
            electric_pump electrolytic_separator elite_bin elite_chemical_tank elite_combining_factory
            elite_compressing_factory elite_crushing_factory elite_energy_cube elite_enriching_factory
            elite_fluid_tank elite_infusing_factory elite_injecting_factory elite_logistical_transporter
            elite_purifying_factory elite_sawing_factory elite_smelting_factory energized_smelter
            enrichment_chamber fluidic_plenisher formulaic_assemblicator fuelwood_heater isotopic_centrifuge
            laser_tractor_beam logistical_sorter metallurgic_infuser modification_station
            nutritional_liquifier oredictionificator osmium_compressor painting_machine personal_barrel
            personal_chest pigment_extractor pigment_mixer precision_sawmill pressurized_reaction_chamber
            purification_chamber qio_dashboard qio_drive_array qio_exporter resistive_heater
            restrictive_transporter rotary_condensentrator security_desk seismic_vibrator
            solar_neutron_activator teleporter ultimate_bin ultimate_chemical_tank
            ultimate_combining_factory ultimate_compressing_factory ultimate_crushing_factory
            ultimate_energy_cube ultimate_enriching_factory ultimate_fluid_tank ultimate_infusing_factory
            ultimate_injecting_factory ultimate_logistical_transporter ultimate_purifying_factory
            ultimate_sawing_factory ultimate_smelting_factory
            """);
        register(types, Layout.ORDERED, "oritech", """
            assembler atomic_forge basic_generator bio_generator centrifuge foundry fragment_forge fuel_generator
            industrial_chiller lava_generator powered_furnace pulverizer refinery steam_engine tainted_refinery
            """);
        register(types, Layout.REMATTER, "rematter", """
            machine
            """);
        return Map.copyOf(types);
    }

    private static void register(Map<String, Layout> types, Layout layout, String namespace, String paths) {
        for (String path : paths.trim().split("\\s+")) types.put(namespace + ":" + path, layout);
    }

    static boolean supports(CompoundTag entity) {
        var layout = TYPES.get(entity.getStringOr("id", ""));
        return layout != null && (layout != Layout.REMATTER || entity.getIntOr("schema", -1) == 3);
    }

    static void visit(CompoundTag entity, Consumer<CompoundTag> visitor) {
        var layout = TYPES.get(entity.getStringOr("id", ""));
        if (layout == null) return;
        switch (layout) {
            case SLOTTED -> slots(entity, "Items", "Slot", visitor);
            case ORDERED -> slots(entity, "items", null, visitor);
            case REMATTER -> {
                if (entity.getIntOr("schema", -1) == 3) slots(entity, "items", null, visitor);
            }
            case FTBIC -> wrappedSlots(entity, "Inventory", "Slot", "Item", visitor);
            case ENERGIZED_POWER -> slots(entity.getCompoundOrEmpty("inventory"), "Items", "Slot", visitor);
            case ENDER_IO -> {
                var inventory = entity.getCompoundOrEmpty("Items");
                // Ender IO's reader prefers its legacy slotted list when both are present.
                if (inventory.contains("Items")) slots(inventory, "Items", "Slot", visitor);
                else wrappedSlots(inventory, "Contents", "Index", "Stack", visitor);
                enderIoTaskOutputs(entity, visitor);
            }
            case MEKANISM -> {
                for (Tag tag : entity.getListOrEmpty("items")) {
                    if (!(tag instanceof CompoundTag slot)) continue;
                    if (slot.get("container") instanceof NumericTag) {
                        visitMekanismStored(slot.getCompoundOrEmpty("stored"), visitor);
                        if (slot.get("lock_type") instanceof CompoundTag lockType) {
                            visitMekanismResource(lockType, visitor);
                        }
                    } else if (slot.get("item") instanceof CompoundTag transit) {
                        // Mekanism Logistical Transporters store in-transit LargeResourceStack<ItemResource> under items[*].item.
                        visitMekanismStored(transit, visitor);
                    }
                }
                if (entity.get("overflow") instanceof ListTag overflow) {
                    visitMekanismOverflowComponent(overflow, visitor);
                }
            }
        }
    }

    /** Visits item stacks stored inside a picked-up Mekanism {@code mekanism:items} data component. */
    static void visitMekanismItemsComponent(CompoundTag attached, Consumer<CompoundTag> visitor) {
        for (Tag tag : attached.getListOrEmpty("containers")) {
            if (tag instanceof CompoundTag stored) {
                visitMekanismStored(stored, visitor);
            }
        }
    }

    /** Visits item stacks inside a picked-up Mekanism Portable QIO Dashboard's {@code mekanism:qio_dashboard} component. */
    static void visitMekanismDashboardComponent(CompoundTag dashboard, Consumer<CompoundTag> visitor) {
        for (Tag tag : dashboard.getListOrEmpty("items")) {
            if (tag instanceof CompoundTag stored) {
                visitMekanismStored(stored, visitor);
            }
        }
    }

    /** Visits overflowed item stacks inside a picked-up Mekanism {@code mekanism:overflow} list component. */
    static void visitMekanismOverflowComponent(ListTag overflow, Consumer<CompoundTag> visitor) {
        for (Tag tag : overflow) {
            if (!(tag instanceof CompoundTag entry)) continue;
            int count = entry.getIntOr("count", 0);
            if (count > 0 && entry.get("type") instanceof CompoundTag type) {
                boolean wasSealed = SavedMaterialStacks.isSealedParcel(type);
                CompoundTag before = wasSealed ? type.copy() : null;
                stack(type, visitor);
                if (wasSealed && !SavedMaterialStacks.isSealedParcel(type)) {
                    int factor = type.getIntOr("count", 1);
                    if (factor > 1) {
                        try {
                            entry.putInt("count", Math.multiplyExact(count, factor));
                            type.remove("count");
                        } catch (ArithmeticException overflowEx) {
                            type.keySet().clear();
                            before.entrySet().forEach(e -> type.put(e.getKey(), e.getValue()));
                        }
                    } else {
                        type.remove("count");
                    }
                } else if (!wasSealed) {
                    type.remove("count");
                }
            }
        }
    }

    /** Visits the locked item inside a picked-up Mekanism Bin's {@code mekanism:lock} data component. */
    static void visitMekanismLockComponent(CompoundTag lock, Consumer<CompoundTag> visitor) {
        if (lock.get("output") instanceof CompoundTag output) {
            visitMekanismResource(output, visitor);
        }
    }

    /** Visits a unit Mekanism {@code ItemResource} ({@code {id, components?}}) without a quantity field. */
    static void visitMekanismResource(CompoundTag resource, Consumer<CompoundTag> visitor) {
        if (!resource.contains("id") || SavedMaterialStacks.isSealedParcel(resource)) return;
        stack(resource, visitor);
        resource.remove("count");
    }

    /**
     * Visits a Mekanism {@code LargeResourceStack} ({@code {type, amount}}), scaling {@code amount}
     * if a sealed parcel unwraps and preserving the parcel intact on overflow so live loads never crash.
     */
    static void visitMekanismStored(CompoundTag stored, Consumer<CompoundTag> visitor) {
        long amount = stored.getLongOr("amount", 0);
        if (amount > 0 && stored.get("type") instanceof CompoundTag type) {
            boolean wasSealed = SavedMaterialStacks.isSealedParcel(type);
            CompoundTag before = wasSealed ? type.copy() : null;
            stack(type, visitor);
            if (wasSealed && !SavedMaterialStacks.isSealedParcel(type)) {
                int factor = type.getIntOr("count", 1);
                if (factor > 1) {
                    try {
                        stored.putLong("amount", Math.multiplyExact(amount, factor));
                        type.remove("count");
                    } catch (ArithmeticException overflow) {
                        type.keySet().clear();
                        before.entrySet().forEach(e -> type.put(e.getKey(), e.getValue()));
                    }
                } else {
                    type.remove("count");
                }
            } else if (!wasSealed) {
                // ItemResource.CODEC stores {id, components?} without a count field; strip any synthetic
                // count added by preserve()/encodeAsToken() so disk comparisons stay idempotent.
                type.remove("count");
            }
        }
    }

    private static void enderIoTaskOutputs(CompoundTag entity, Consumer<CompoundTag> visitor) {
        switch (entity.getStringOr("id", "")) {
            case "enderio:alloy_smelter", "enderio:painting_machine", "enderio:sag_mill", "enderio:slice_and_splice",
                    "enderio:soul_binder", "enderio:vat", "enderio:weather_obelisk" -> {
                var task = entity.getCompoundOrEmpty("CraftingTaskHost").getCompoundOrEmpty("Task");
                if (!task.getBooleanOr("HasDeterminedOutputs", false)) return;
                // OutputStack uses Either<ItemStack, FluidStack>. A fluid always has its mandatory amount field.
                for (Tag entry : task.getListOrEmpty("Outputs")) {
                    if (entry instanceof CompoundTag output && !output.contains("amount")) stack(output, visitor);
                }
            }
            default -> { }
        }
    }

    private static void wrappedSlots(CompoundTag parent, String key, String index, String field,
                                     Consumer<CompoundTag> visitor) {
        for (Tag entry : parent.getListOrEmpty(key)) {
            if (entry instanceof CompoundTag slot && slot.get(index) instanceof NumericTag) stack(slot.get(field), visitor);
        }
    }

    private static void slots(CompoundTag parent, String key, String index, Consumer<CompoundTag> visitor) {
        for (Tag entry : parent.getListOrEmpty(key)) {
            if (entry instanceof CompoundTag slot && (index == null || slot.get(index) instanceof NumericTag)) {
                stack(slot, visitor);
            }
        }
    }

    private static void stack(Tag value, Consumer<CompoundTag> visitor) {
        if (value instanceof CompoundTag item && item.get("id") instanceof StringTag) visitor.accept(item);
    }
}
