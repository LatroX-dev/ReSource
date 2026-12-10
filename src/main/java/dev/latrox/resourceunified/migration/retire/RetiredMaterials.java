package dev.latrox.resourceunified.migration.retire;

import dev.latrox.resourceunified.migration.RetirementPolicy;
import dev.latrox.resourceunified.pack.ComponentGuard;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.registries.RegisterEvent;

/** Material IDs that can survive the removal of the selected suppliers from this world. */
public record RetiredMaterials(Map<String, String> items, Map<String, String> blocks) {
    private static final String CORE = "resourceunified";
    private static final Set<String> ATO_GEMS = Set.of("cinnabar", "fluorite", "peridot", "ruby", "sapphire");
    private static final Set<String> ATO_HAMMERS = Set.of("copper_ore_hammer", "iron_ore_hammer",
        "bronze_ore_hammer", "invar_ore_hammer", "platinum_ore_hammer");
    private static final Set<String> PERSISTENT_REGISTRIES = Set.of("minecraft:fluid", "minecraft:entity_type",
        "minecraft:block_entity_type", "minecraft:data_component_type", "minecraft:enchantment",
        "minecraft:potion", "minecraft:mob_effect", "mekanism:chemical");
    // A previous release allowed these four JAOPCA-generated forms to appear only when
    // ReSource was already installed. Reading that release's worlds must work before
    // a player inventory or chunk has its first opportunity to decode a stack.
    private static final Map<String, String> PREVIOUS_STORAGE = Map.of(
        "jaopca:storage_blocks.atlantic_gold", "resourceunified:atlantic_gold_block",
        "jaopca:storage_blocks.charged_ender", "resourceunified:charged_ender_block",
        "jaopca:storage_blocks.charged_redstone", "resourceunified:charged_redstone_block",
        "jaopca:storage_blocks.refined_obsidian", "resourceunified:refined_obsidian_block");
    private static final Identifier TRIM = Identifier.withDefaultNamespace("provides_trim_material");

    public RetiredMaterials {
        items = Collections.unmodifiableSortedMap(new TreeMap<>(items));
        blocks = Collections.unmodifiableSortedMap(new TreeMap<>(blocks));
    }

    public static RetiredMaterials resolve(MinecraftServer server, Set<String> retiring) throws IOException {
        var items = new TreeMap<String, String>();
        var blocks = new TreeMap<String, String>();
        var issues = new ArrayList<String>();
        var itemRegistry = server.registryAccess().lookupOrThrow(Registries.ITEM);
        var blockRegistry = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        for (var id : itemRegistry.keySet().stream().filter(key -> retiring.contains(key.getNamespace())).sorted().toList()) {
            try {
                var old = itemRegistry.getOptional(id).orElseThrow();
                var targetId = destination(id, old);
                var target = itemRegistry.getOptional(targetId).orElseThrow(() -> new IOException("missing item " + targetId));
                checkItem(id, old, target);
                if (old instanceof BlockItem original && target instanceof BlockItem replacement) {
                    if (!id.equals(blockRegistry.getKey(original.getBlock()))
                            || !targetId.equals(blockRegistry.getKey(replacement.getBlock()))) {
                        throw new IOException("block item does not represent its corresponding registered block");
                    }
                    checkBlock(id, original.getBlock(), replacement.getBlock());
                    blocks.put(id.toString(), targetId.toString());
                }
                items.put(id.toString(), targetId.toString());
            } catch (IOException e) {
                issues.add(id + " (" + e.getMessage() + ")");
            }
        }
        // A block without a corresponding item cannot be inferred from its name alone.
        for (var id : blockRegistry.keySet()) {
            if (retiring.contains(id.getNamespace())
                    && itemRegistry.getOptional(id).filter(BlockItem.class::isInstance).isEmpty()) {
                issues.add(id + " (block without corresponding block item)");
            }
        }
        server.registryAccess().registries()
            .filter(entry -> PERSISTENT_REGISTRIES.contains(entry.key().identifier().toString()))
            .forEach(entry -> addUnsupported(issues, entry.value(), retiring));
        if (!issues.isEmpty()) {
            Collections.sort(issues);
            throw new IOException("Cannot retire " + issues.size() + " registry entries: "
                + String.join(", ", issues.subList(0, Math.min(20, issues.size()))));
        }
        return new RetiredMaterials(items, blocks);
    }

    public static void registerHistoricalAliases(RegisterEvent event) {
        if (!RetirementPolicy.providers().contains("jaopca") || !ModList.get().isLoaded("jaopca")) return;
        if (!event.getRegistryKey().equals(Registries.ITEM) && !event.getRegistryKey().equals(Registries.BLOCK)) return;
        var registry = event.getRegistry();
        PREVIOUS_STORAGE.forEach((source, target) -> {
            Identifier id = Identifier.parse(target);
            if (!registry.containsKey(id)) throw new IllegalStateException("Missing durable JAOPCA migration target " + id);
            registry.addAlias(Identifier.parse(source), id);
        });
    }

    /** The staged disk pass must also rewrite these now-unregistered 0.8.6 storage IDs. */
    public static Map<String,String> withHistoricalStorage(Map<String,String> live, Set<String> retiring) {
        if (!retiring.contains("jaopca")) return live;
        var result = new TreeMap<>(PREVIOUS_STORAGE);
        result.putAll(live);
        return Collections.unmodifiableSortedMap(result);
    }

    private static void addUnsupported(List<String> issues, Registry<?> registry, Set<String> retiring) {
        for (var id : registry.keySet()) {
            if (retiring.contains(id.getNamespace())) issues.add(id + " (" + registry.key().identifier() + ")");
        }
    }

    private static Identifier destination(Identifier source, Item item) throws IOException {
        String path = source.getPath();
        String target;
        if (source.getNamespace().equals("alltheores")) {
            target = path;
            if (ATO_GEMS.contains(path)) {
                requireTag(item, "c:gems/" + path);
                target = path + "_gem";
            }
        } else if (source.getNamespace().equals("jaopca")) {
            int dot = path.indexOf('.');
            if (dot <= 0 || !path.substring(dot + 1).matches("[a-z0-9_]+")) {
                throw new IOException("unknown generated material ID");
            }
            String form = path.substring(0, dot);
            String material = path.substring(dot + 1);
            var shape = switch (form) {
                case "storage_blocks" -> new Form("c:storage_blocks/", "", "_block");
                case "raw_storage_blocks" -> new Form("c:storage_blocks/raw_", "raw_", "_block");
                case "raw_materials" -> new Form("c:raw_materials/", "raw_", "");
                case "oritech_clumps" -> new Form("oritech:clumps/", "", "_processing_clump");
                case "oritech_small_clumps" -> new Form("oritech:small_clumps/", "", "_small_processing_clump");
                case "oritech_gems" -> new Form("oritech:gems/", "", "_processing_gem");
                case "thaumaturge_clusters" -> new Form("thaumaturge:clusters/", "", "_arcane_cluster");
                case "dusts", "tiny_dusts", "small_dusts", "gems", "ingots", "nuggets", "plates",
                        "gears", "rods", "wires", "screws", "pellets" ->
                    new Form("c:" + form + "/", "", "_" + form.substring(0, form.length() - 1));
                default -> throw new IOException("unknown generated material form " + form);
            };
            requireTag(item, shape.tag + material);
            target = shape.prefix + material + shape.suffix;
        } else {
            throw new IOException("no material adapter for supplier");
        }
        return Identifier.fromNamespaceAndPath(CORE, target);
    }

    private record Form(String tag, String prefix, String suffix) {}

    private static void requireTag(Item item, String tag) throws IOException {
        if (!item.builtInRegistryHolder().is(TagKey.create(Registries.ITEM, Identifier.parse(tag)))) {
            throw new IOException("missing material tag #" + tag);
        }
    }

    private static void checkItem(Identifier id, Item item, Item target) throws IOException {
        boolean hammer = id.getNamespace().equals("alltheores") && ATO_HAMMERS.contains(id.getPath());
        String type = item.getClass().getName();
        boolean expectedClass;
        if (hammer) {
            expectedClass = type.equals("net.allthemods.alltheores.common.item.OreHammer")
                && target.getClass().getName().equals("dev.latrox.resourceunified.ExtendedMaterials$OreHammer");
        } else if (item instanceof BlockItem) {
            expectedClass = (item.getClass() == BlockItem.class || type.equals("thelm.jaopca.blocks.JAOPCABlockItem"))
                && target.getClass() == BlockItem.class;
        } else {
            expectedClass = (item.getClass() == Item.class || type.equals("thelm.jaopca.items.JAOPCAItem"))
                && target.getClass() == Item.class;
        }
        if (!expectedClass) throw new IOException("unsupported item behaviour: " + type + " -> " + target.getClass().getName());
        // A plain ingot can acquire a trim material in the surviving pack. An existing trim
        // material must still match, as must every other non-identity prototype component.
        Set<Identifier> ignored = !hammer && item.getClass() == Item.class && id.getPath().endsWith("_ingot")
                && item.components().get(DataComponents.PROVIDES_TRIM_MATERIAL) == null ? Set.of(TRIM) : Set.of();
        var check = ComponentGuard.checkPrototypeCompatibility(item, target, ignored);
        if (!check.allowed()) throw new IOException(check.reason());
    }

    private static void checkBlock(Identifier id, Block block, Block target) throws IOException {
        String type = block.getClass().getName();
        boolean standard = block.getClass() == Block.class || type.equals("thelm.jaopca.blocks.JAOPCABlock");
        boolean simpleScriptBlock = type.equals("dev.latvian.mods.kubejs.block.custom.BasicKubeBlock")
            && Set.of("jaopca:storage_blocks.salt", "jaopca:storage_blocks.sulfur").contains(id.toString());
        if ((!standard && !simpleScriptBlock) || target.getClass() != Block.class
                || block instanceof EntityBlock || target instanceof EntityBlock
                || !block.getStateDefinition().getProperties().isEmpty() || !target.getStateDefinition().getProperties().isEmpty()) {
            throw new IOException("block behaviour or state requires an explicit migration");
        }
    }
}
