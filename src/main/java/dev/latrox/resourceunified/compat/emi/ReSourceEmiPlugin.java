package dev.latrox.resourceunified.compat.emi;

import dev.emi.emi.api.EmiEntrypoint;
import dev.emi.emi.api.EmiPlugin;
import dev.emi.emi.api.EmiRegistry;
import dev.emi.emi.api.recipe.BasicEmiRecipe;
import dev.emi.emi.api.recipe.EmiRecipeCategory;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.widget.WidgetHolder;
import dev.latrox.resourceunified.NativeOrePlacements;
import dev.latrox.resourceunified.OreAvailability;
import dev.latrox.resourceunified.ReSource;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/**
 * Registers dynamic EMI ore-generation viewer pages from the connected server's live
 * natural ore placements in standalone modpacks (inactive when externally managed).
 */
@EmiEntrypoint
public final class ReSourceEmiPlugin implements EmiPlugin {
    public static final Identifier ORE_GEN_CATEGORY_ID =
        Identifier.fromNamespaceAndPath(ReSource.ID, "ore_generation");
    private static final TagKey<Item> ALWAYS_VISIBLE = TagKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath(ReSource.ID, "emi/always_visible"));
    private static final TagKey<Item> PRESERVE_NATIVE_MATERIALS = TagKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath(ReSource.ID, "preserve_native_materials"));

    @Override
    public void register(EmiRegistry registry) {
        var emiOptions = ReSource.packConfig().emi();
        if (emiOptions.hideReplacedItems() && emiOptions.searchAliases()) {
            var replacements = OreAvailability.clientReplacements();
            if (!replacements.isEmpty()) {
                Set<Item> preserved = new HashSet<>();
                BuiltInRegistries.ITEM.get(ALWAYS_VISIBLE).stream()
                    .flatMap(HolderSet::stream).map(Holder::value).forEach(preserved::add);
                BuiltInRegistries.ITEM.get(PRESERVE_NATIVE_MATERIALS).stream()
                    .flatMap(HolderSet::stream).map(Holder::value).forEach(preserved::add);
                var added = new java.util.HashMap<Item, java.util.Set<String>>();
                replacements.forEach((sourceId, targetId) -> {
                    if (sourceId.equals(targetId) || ReSource.ID.equals(sourceId.getNamespace())) return;
                    Item src = BuiltInRegistries.ITEM.get(sourceId).map(Holder.Reference::value).orElse(null);
                    Item dst = BuiltInRegistries.ITEM.get(targetId).map(Holder.Reference::value).orElse(null);
                    if (src == null || dst == null || src == dst || preserved.contains(src)) return;
                    String srcName = src.getName(src.getDefaultInstance()).getString();
                    String dstName = dst.getName(dst.getDefaultInstance()).getString();
                    if (!srcName.isBlank() && !srcName.equalsIgnoreCase(dstName)
                            && added.computeIfAbsent(dst, ignored -> new java.util.HashSet<>()).add(srcName)) {
                        registry.addAlias(EmiStack.of(dst), Component.literal(srcName));
                    }
                });
            }
        }
        if (!emiOptions.worldgenPages()) {
            return;
        }
        List<NativeOrePlacements.OreGenEntry> entries = OreAvailability.clientWorldgenEntries();
        if (entries.isEmpty()) {
            return;
        }
        EmiRecipeCategory category = new EmiRecipeCategory(ORE_GEN_CATEGORY_ID, EmiStack.of(Items.IRON_ORE));
        registry.addCategory(category);
        for (NativeOrePlacements.OreGenEntry entry : entries) {
            Item oreItem = BuiltInRegistries.ITEM.get(entry.oreBlock()).map(Holder.Reference::value).orElse(null);
            Item dropItem = BuiltInRegistries.ITEM.get(entry.dropItem()).map(Holder.Reference::value).orElse(null);
            if (oreItem == null) {
                continue;
            }
            if (dropItem == null) {
                dropItem = oreItem;
            }
            Identifier recipeId = Identifier.fromNamespaceAndPath(
                ReSource.ID,
                "/ore_generation/" + entry.oreBlock().getPath()
                    + "/" + entry.dimension().getNamespace()
                    + "/" + entry.dimension().getPath());
            registry.addRecipe(new OreGenerationRecipe(category, recipeId, oreItem, dropItem, entry));
        }
    }

    private static final class OreGenerationRecipe extends BasicEmiRecipe {
        private final EmiStack oreStack;
        private final EmiStack dropStack;
        private final NativeOrePlacements.OreGenEntry entry;

        OreGenerationRecipe(EmiRecipeCategory category, Identifier id, Item oreItem, Item dropItem,
                            NativeOrePlacements.OreGenEntry entry) {
            super(category, id, 180, 44);
            this.oreStack = EmiStack.of(oreItem);
            this.dropStack = EmiStack.of(dropItem);
            this.entry = entry;
            this.outputs.add(this.oreStack);
            if (dropItem != oreItem) {
                this.outputs.add(this.dropStack);
            }
        }

        @Override
        public boolean supportsRecipeTree() {
            return false;
        }

        @Override
        public void addWidgets(WidgetHolder widgets) {
            widgets.addSlot(oreStack, 4, 4).recipeContext(this);
            int textX = 26;
            if (!dropStack.getKey().equals(oreStack.getKey())) {
                widgets.addSlot(dropStack, 26, 4).recipeContext(this);
                textX = 48;
            }
            int textMax = 180 - textX - 4;
            widgets.addText(Component.literal(ellipsize(formatDimension(entry.dimension()), textMax)), textX, 5, 0xFF3F3F3F, false);
            widgets.addText(
                Component.literal(ellipsize("Y " + entry.minY() + " .. " + entry.maxY() + " (" + entry.distribution() + ")", textMax)),
                textX, 16, 0xFF555555, false);
            widgets.addText(Component.literal(ellipsize(entry.summary(), 172)), 4, 30, 0xFF666666, false);
        }

        private static String ellipsize(String text, int maxWidth) {
            Font font = Minecraft.getInstance().font;
            if (font == null || font.width(text) <= maxWidth) {
                return text;
            }
            int ellipsisWidth = font.width("...");
            if (maxWidth <= ellipsisWidth) {
                return "...";
            }
            return font.plainSubstrByWidth(text, maxWidth - ellipsisWidth) + "...";
        }

        private static String formatDimension(Identifier dim) {
            return switch (dim.toString()) {
                case "minecraft:overworld" -> "Overworld";
                case "minecraft:the_nether" -> "The Nether";
                case "minecraft:the_end" -> "The End";
                default -> {
                    String[] parts = dim.getPath().split("[_/]");
                    StringBuilder out = new StringBuilder();
                    for (String p : parts) {
                        if (p.isEmpty()) continue;
                        if (!out.isEmpty()) out.append(' ');
                        out.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
                    }
                    yield out.isEmpty() ? dim.toString() : out.toString();
                }
            };
        }
    }
}
