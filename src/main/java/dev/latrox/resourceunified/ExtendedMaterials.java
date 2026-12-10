package dev.latrox.resourceunified;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.jspecify.annotations.Nullable;

record ExtendedMaterials(List<Entry> entries) {
    enum Kind { ITEM, BLOCK, ORE, HAMMER }
    record Entry(String id, String label, Kind kind, DeferredItem<? extends Item> item) {}

    static ExtendedMaterials register(DeferredRegister.Items items, DeferredRegister.Blocks blocks) {
        var entries = new ArrayList<Entry>();
        var ids = new HashSet<String>();
        try (var stream = Objects.requireNonNull(ExtendedMaterials.class.getResourceAsStream("/resourceunified/materials.tsv"));
             var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                String[] fields = line.split("\t", -1);
                if (fields.length != 4 || !ids.add(fields[0])) {
                    throw new IllegalStateException("Invalid material entry " + line);
                }
                String id = fields[0];
                Kind kind = Kind.valueOf(fields[1]);
                DeferredItem<? extends Item> item = switch (kind) {
                    case ORE, BLOCK -> {
                        var base = kind == Kind.ORE ? (id.startsWith("deepslate_") ? Blocks.DEEPSLATE_IRON_ORE : Blocks.IRON_ORE)
                            : (id.startsWith("raw_") ? Blocks.RAW_IRON_BLOCK : Blocks.IRON_BLOCK);
                        var block = blocks.registerSimpleBlock(id, () -> {
                            var properties = BlockBehaviour.Properties.ofFullCopy(id.equals("salt_deposit") ? Blocks.SAND : base);
                            if (kind == Kind.ORE && (id.equals("uranium_ore") || id.endsWith("_uranium_ore"))) {
                                properties.lightLevel(state -> 3);
                            }
                            return properties;
                        });
                        yield items.registerSimpleBlockItem(id, block);
                    }
                    case HAMMER -> items.registerItem(id, OreHammer::new,
                        () -> new Item.Properties().durability(Integer.parseInt(fields[3])).setNoCombineRepair());
                    case ITEM -> items.registerSimpleItem(id);
                };
                entries.add(new Entry(id, fields[2], kind, item));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read material registry", e);
        }
        return new ExtendedMaterials(List.copyOf(entries));
    }

    private static final class OreHammer extends Item {
        OreHammer(Properties properties) { super(properties); }

        @Override
        public @Nullable ItemStackTemplate getCraftingRemainder(ItemInstance instance) {
            ItemStack remainder = switch (instance) {
                case ItemStack stack -> stack.copyWithCount(1);
                case ItemStackTemplate template -> template.create().copyWithCount(1);
                default -> ItemStack.EMPTY;
            };
            if (remainder.isEmpty()) return null;
            if (remainder.has(DataComponents.UNBREAKABLE) || remainder.getMaxDamage() <= 0) {
                return ItemStackTemplate.fromNonEmptyStack(remainder);
            }
            if (remainder.getDamageValue() + 1 >= remainder.getMaxDamage()) return null;
            remainder.setDamageValue(remainder.getDamageValue() + 1);
            return ItemStackTemplate.fromNonEmptyStack(remainder);
        }
    }
}
