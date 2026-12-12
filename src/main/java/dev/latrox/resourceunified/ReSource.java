package dev.latrox.resourceunified;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;
import dev.latrox.resourceunified.client.ReSourceClientInit;
import dev.latrox.resourceunified.migration.RetirementPolicy;
import dev.latrox.resourceunified.migration.PreservedOreBlock;
import dev.latrox.resourceunified.migration.WorldMigration;
import dev.latrox.resourceunified.migration.retire.RetiredMaterials;
import dev.latrox.resourceunified.migration.retire.RetiredMining;
import dev.latrox.resourceunified.pack.CustomMaterialRegistry;
import dev.latrox.resourceunified.pack.MaterialSelectionLootModifier;
import dev.latrox.resourceunified.pack.PackConfig;
import dev.latrox.resourceunified.pack.OreDistributionScanner;
import dev.latrox.resourceunified.pack.PackGameplayHooks;
import dev.latrox.resourceunified.pack.PackIdentitySync;
import dev.latrox.resourceunified.pack.PackVirtualResources;
import dev.latrox.resourceunified.pack.WorldgenConfig;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.neoforged.fml.loading.FMLEnvironment;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.world.BiomeModifier;
import net.neoforged.neoforge.event.AddPackFindersEvent;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

@Mod(ReSource.ID)
public final class ReSource {
    public static final String ID = "resourceunified";
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(ID);
    private static final DeferredRegister<MapCodec<? extends IGlobalLootModifier>> LOOT_MODIFIERS =
        DeferredRegister.create(NeoForgeRegistries.Keys.GLOBAL_LOOT_MODIFIER_SERIALIZERS, ID);
    private static final DeferredRegister<MapCodec<? extends BiomeModifier>> BIOME_MODIFIERS =
        DeferredRegister.create(NeoForgeRegistries.Keys.BIOME_MODIFIER_SERIALIZERS, ID);
    static {
        ITEMS.registerSimpleItem("preserved_material");
        LOOT_MODIFIERS.register("material_selection", () -> MaterialSelectionLootModifier.CODEC);
        BIOME_MODIFIERS.register("add_ore_features", () -> ProviderOreFeatures.CODEC);
    }
    static final OreFamily SILVER = registerOre("silver", "Silver");
    static final OreFamily TIN = registerOre("tin", "Tin");
    static final OreFamily LEAD = registerOre("lead", "Lead");
    static final OreFamily NICKEL = registerOre("nickel", "Nickel");
    static final List<OreFamily> ORES = List.of(SILVER, TIN, LEAD, NICKEL);
    static final MaterialForms MATERIALS = MaterialForms.register(ITEMS, BLOCKS, ORES);

    static final ExtendedMaterials EXTENDED = ExtendedMaterials.register(ITEMS, BLOCKS);

    private static volatile PackConfig packConfig = PackConfig.DEFAULT;
    private static volatile CustomMaterialRegistry customMaterials =
        CustomMaterialRegistry.register(PackConfig.DEFAULT, BLOCKS, ITEMS);

    public static final DeferredBlock<Block> SILVER_ORE = SILVER.stone();
    public static final DeferredBlock<Block> DEEPSLATE_SILVER_ORE = SILVER.deepslate();
    public static final DeferredItem<BlockItem> SILVER_ORE_ITEM = SILVER.stoneItem();
    public static final DeferredItem<BlockItem> DEEPSLATE_SILVER_ORE_ITEM = SILVER.deepslateItem();
    public static final DeferredItem<Item> RAW_SILVER = SILVER.raw();

    record OreFamily(String id, String name, DeferredBlock<Block> stone, DeferredBlock<Block> deepslate,
                     DeferredItem<BlockItem> stoneItem, DeferredItem<BlockItem> deepslateItem,
                     DeferredItem<Item> raw) {}

    private static OreFamily registerOre(String id, String name) {
        String stoneId = id + "_ore";
        String deepslateId = "deepslate_" + stoneId;
        var stone = BLOCKS.registerSimpleBlock(stoneId, () -> BlockBehaviour.Properties.ofFullCopy(Blocks.IRON_ORE));
        var deepslate = BLOCKS.registerSimpleBlock(deepslateId, () -> BlockBehaviour.Properties.ofFullCopy(Blocks.DEEPSLATE_IRON_ORE));
        return new OreFamily(id, name, stone, deepslate, ITEMS.registerSimpleBlockItem(stoneId, stone),
            ITEMS.registerSimpleBlockItem(deepslateId, deepslate), ITEMS.registerSimpleItem("raw_" + id));
    }

    private static Set<String> collectBuiltInPaths() {
        Set<String> paths = new HashSet<>();
        BLOCKS.getEntries().forEach(entry -> paths.add(entry.getId().getPath()));
        ITEMS.getEntries().forEach(entry -> paths.add(entry.getId().getPath()));
        paths.add("preserved_ore");
        return Set.copyOf(paths);
    }

    public static PackConfig packConfig() {
        return packConfig;
    }

    public static void updatePackConfig(PackConfig updated) {
        packConfig = updated == null ? PackConfig.DEFAULT : updated;
        PackConfig.setActive(packConfig);
    }

    public static CustomMaterialRegistry customMaterials() {
        return customMaterials;
    }

    public ReSource(IEventBus bus, ModContainer container) {
        RetirementPolicy.providers();
        PackConfig loaded = PackConfig.loadFromConfigDir(
            FMLPaths.CONFIGDIR.get(),
            FMLPaths.GAMEDIR.get().resolve("logs"),
            collectBuiltInPaths());
        packConfig = loaded;
        PackConfig.setActive(loaded);
        WorldgenConfig.loadFromConfigDir(
            FMLPaths.CONFIGDIR.get(),
            FMLPaths.GAMEDIR.get().resolve("logs"));
        customMaterials = CustomMaterialRegistry.register(loaded, BLOCKS, ITEMS);

        BLOCKS.register(bus);
        ITEMS.register(bus);
        LOOT_MODIFIERS.register(bus);
        BIOME_MODIFIERS.register(bus);
        bus.addListener(RetiredMaterials::registerHistoricalAliases);
        bus.addListener(RetiredMining::registerDataMap);
        bus.addListener(this::onCommonSetup);
        bus.addListener(this::populateCreativeTabs);
        bus.addListener(this::onAddPackFinders);
        PackIdentitySync.register(bus);
        WorldMigration.register(bus);
        PreservedOreBlock.register(bus);
        DeferredOreWrites.register(bus);
        OreAvailability.register(bus);
        PackGameplayHooks.register(loaded);
        OreDistributionScanner.register();
        if (FMLEnvironment.getDist().isClient()) {
            ReSourceClientInit.register(container);
        }
    }

    private void onAddPackFinders(AddPackFindersEvent event) {
        PackVirtualResources.onAddPackFinders(event, packConfig);
    }

    private void populateCreativeTabs(BuildCreativeModeTabContentsEvent event) {
        var active = FMLEnvironment.getDist().isClient() ? OreAvailability.clientActiveForms() : PackGameplayHooks.activeForms();
        java.util.function.Consumer<Item> accept = item -> {
            if (active.contains(BuiltInRegistries.ITEM.getKey(item))) event.accept(item);
        };
        for (var entry : EXTENDED.entries()) {
            var tab = switch (entry.kind()) {
                case BLOCK -> CreativeModeTabs.BUILDING_BLOCKS;
                case ORE -> CreativeModeTabs.NATURAL_BLOCKS;
                case HAMMER -> CreativeModeTabs.TOOLS_AND_UTILITIES;
                case ITEM -> CreativeModeTabs.INGREDIENTS;
            };
            if (event.getTabKey().equals(tab)) accept.accept(entry.item().get());
        }
        if (event.getTabKey().equals(CreativeModeTabs.NATURAL_BLOCKS)) {
            for (OreFamily ore : ORES) {
                accept.accept(ore.stoneItem().get());
                accept.accept(ore.deepslateItem().get());
            }
        } else if (event.getTabKey().equals(CreativeModeTabs.INGREDIENTS)) {
            for (OreFamily ore : ORES) {
                accept.accept(ore.raw().get());
            }
            MATERIALS.ingredients().forEach(form -> accept.accept(form.item().get()));
        } else if (event.getTabKey().equals(CreativeModeTabs.BUILDING_BLOCKS)) {
            MATERIALS.storage().forEach(form -> accept.accept(form.item().get()));
        }
        customMaterials.populateCreativeTabs(event, active);
    }

    private void onCommonSetup(FMLCommonSetupEvent event) {
        PackGameplayHooks.validateEarlyRegistryAndProviders(packConfig);
        LogUtils.getLogger().info("ReSource initialized ({} blocks, {} items, profile='{}', custom forms={})",
            BLOCKS.getEntries().size(), ITEMS.getEntries().size(),
            packConfig.profileId(), customMaterials.entries().size());
    }
}
