package dev.latrox.resourceunified;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

record MaterialForms(List<Ingredient> ingredients, List<Storage> storage) {
    record Ingredient(DeferredItem<Item> item, String name) {}
    record Storage(DeferredBlock<Block> block, DeferredItem<BlockItem> item, String name) {}

    private record Form(String suffix, String name) {}

    private static final List<Form> COMMON = List.of(
        new Form("ore_chunk", "%s Ore Chunk"),
        new Form("crushed_ore", "Crushed %s Ore"),
        new Form("washed_ore", "Washed %s Ore"),
        new Form("concentrate", "%s Ore Concentrate"),
        new Form("dust", "%s Dust"),
        new Form("processing_clump", "%s Processing Clump"),
        new Form("small_processing_clump", "Small %s Processing Clump"),
        new Form("processing_gem", "%s Processing Gem"),
        new Form("arcane_cluster", "Arcane %s Cluster"),
        new Form("ingot", "%s Ingot"),
        new Form("nugget", "%s Nugget"),
        new Form("plate", "%s Plate"),
        new Form("rod", "%s Rod"),
        new Form("wire", "%s Wire"),
        new Form("gear", "%s Gear"),
        new Form("screw", "%s Screw")
    );

    private static final List<Form> CHEMICAL_PROCESSING = List.of(
        new Form("crystal", "%s Crystal"),
        new Form("shard", "%s Shard"),
        new Form("clump", "%s Clump"),
        new Form("dirty_dust", "Dirty %s Dust"),
        new Form("enriched", "Enriched %s")
    );

    static MaterialForms register(DeferredRegister.Items items, DeferredRegister.Blocks blocks,
                                  List<ReSource.OreFamily> ores) {
        List<Ingredient> ingredients = new ArrayList<>();
        List<Storage> storage = new ArrayList<>();
        for (var ore : ores) {
            addForms(items, ingredients, ore, COMMON);
            if (!ore.id().equals("nickel")) {
                addForms(items, ingredients, ore, CHEMICAL_PROCESSING);
            }
            storage.add(registerStorage(blocks, items, ore.id() + "_block", "Block of " + ore.name(), Blocks.IRON_BLOCK));
            storage.add(registerStorage(blocks, items, "raw_" + ore.id() + "_block", "Block of Raw " + ore.name(), Blocks.RAW_IRON_BLOCK));
        }
        ingredients.add(new Ingredient(items.registerSimpleItem("silver_tiny_dust"), "Tiny Pile of Silver Dust"));
        ingredients.add(new Ingredient(items.registerSimpleItem("nickel_small_dust"), "Small Pile of Nickel Dust"));
        ingredients.add(new Ingredient(items.registerSimpleItem("raw_platinum"), "Raw Platinum"));
        ingredients.add(new Ingredient(items.registerSimpleItem("platinum_small_processing_clump"), "Small Platinum Processing Clump"));
        ingredients.add(new Ingredient(items.registerSimpleItem("platinum_small_dust"), "Small Pile of Platinum Dust"));
        for (String alloy : List.of("electrum", "bronze", "enderium", "invar", "constantan", "adamant", "energite")) {
            String name = Character.toUpperCase(alloy.charAt(0)) + alloy.substring(1) + " Ingot";
            ingredients.add(new Ingredient(items.registerSimpleItem(alloy + "_ingot"), name));
        }
        return new MaterialForms(List.copyOf(ingredients), List.copyOf(storage));
    }

    private static void addForms(DeferredRegister.Items items, List<Ingredient> result, ReSource.OreFamily ore,
                                 List<Form> forms) {
        for (Form form : forms) {
            result.add(new Ingredient(items.registerSimpleItem(ore.id() + "_" + form.suffix()), form.name().formatted(ore.name())));
        }
    }

    private static Storage registerStorage(DeferredRegister.Blocks blocks, DeferredRegister.Items items,
                                           String id, String name, Block base) {
        var block = blocks.registerSimpleBlock(id, () -> BlockBehaviour.Properties.ofFullCopy(base));
        return new Storage(block, items.registerSimpleBlockItem(id, block), name);
    }
}
