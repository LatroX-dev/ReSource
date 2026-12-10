package dev.latrox.resourceunified.pack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.jspecify.annotations.Nullable;

/**
 * Deterministically registers pack-declared custom materials and their chosen forms
 * before registry freeze on both client and dedicated server.
 */
public final class CustomMaterialRegistry {
    public record RegisteredForm(
        PackConfig.MaterialDeclaration material,
        MaterialForm form,
        String path,
        String displayName,
        @Nullable DeferredBlock<Block> block,
        DeferredItem<? extends Item> item
    ) {}

    private final List<RegisteredForm> entries;
    private final Map<String, RegisteredForm> byPath;

    private CustomMaterialRegistry(List<RegisteredForm> entries, Map<String, RegisteredForm> byPath) {
        this.entries = List.copyOf(entries);
        this.byPath = Map.copyOf(byPath);
    }

    public static CustomMaterialRegistry register(PackConfig config, DeferredRegister.Blocks blocks,
                                                  DeferredRegister.Items items) {
        if (!config.hasCustomMaterials()) {
            return new CustomMaterialRegistry(List.of(), Map.of());
        }
        List<RegisteredForm> entries = new ArrayList<>();
        Map<String, RegisteredForm> byPath = new LinkedHashMap<>();

        for (PackConfig.MaterialDeclaration material : config.materials()) {
            for (MaterialForm form : material.forms()) {
                String path = form.registryPath(material.id());
                String displayName = form.displayName(material.displayName());
                DeferredBlock<Block> block = null;
                DeferredItem<? extends Item> item;
                if (form.isBlock()) {
                    Block base = baseBlockFor(form);
                    int lightLevel = form.isOre() ? material.lightLevel() : 0;
                    block = blocks.registerSimpleBlock(path, () -> {
                        var props = BlockBehaviour.Properties.ofFullCopy(base);
                        if (lightLevel > 0) {
                            props.lightLevel(state -> lightLevel);
                        }
                        return props;
                    });
                    item = items.registerSimpleBlockItem(path, block);
                } else {
                    item = items.registerSimpleItem(path);
                }
                RegisteredForm registered = new RegisteredForm(material, form, path, displayName, block, item);
                entries.add(registered);
                byPath.put(path, registered);
            }
        }
        return new CustomMaterialRegistry(entries, byPath);
    }

    public List<RegisteredForm> entries() {
        return entries;
    }

    public Map<String, RegisteredForm> byPath() {
        return byPath;
    }

    public void populateCreativeTabs(BuildCreativeModeTabContentsEvent event, Set<Identifier> active) {
        for (RegisteredForm entry : entries) {
            var tab = switch (entry.form().kind()) {
                case ORE -> CreativeModeTabs.NATURAL_BLOCKS;
                case STORAGE_BLOCK -> CreativeModeTabs.BUILDING_BLOCKS;
                case ITEM -> CreativeModeTabs.INGREDIENTS;
            };
            if (event.getTabKey().equals(tab)) {
                Item item = entry.item().get();
                if (active.isEmpty() || active.contains(BuiltInRegistries.ITEM.getKey(item))) {
                    event.accept(item);
                }
            }
        }
    }

    private static Block baseBlockFor(MaterialForm form) {
        return switch (form) {
            case ORE -> Blocks.IRON_ORE;
            case DEEPSLATE_ORE -> Blocks.DEEPSLATE_IRON_ORE;
            case NETHER_ORE -> Blocks.NETHER_GOLD_ORE;
            case END_ORE -> Blocks.IRON_ORE;
            case RAW_BLOCK -> Blocks.RAW_IRON_BLOCK;
            case BLOCK -> Blocks.IRON_BLOCK;
            default -> throw new IllegalStateException("Non-block form " + form);
        };
    }
}
