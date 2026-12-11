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
import dev.latrox.resourceunified.client.OreGenerationGraphRenderer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
            super(category, id, OreGenerationGraphRenderer.PANEL_WIDTH, OreGenerationGraphRenderer.PANEL_HEIGHT);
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
            boolean hasDrop = !dropStack.getKey().equals(oreStack.getKey());
            int textX = 26;
            if (hasDrop) {
                widgets.addSlot(dropStack, 26, 4).recipeContext(this);
                textX = 48;
            }
            int headerW = OreGenerationGraphRenderer.PANEL_WIDTH - textX;
            widgets.addDrawable(textX, 0, headerW, 24,
                (graphics, mouseX, mouseY, delta) ->
                    OreGenerationGraphRenderer.renderHeaderLocal(graphics, entry, headerW));
            widgets.addDrawable(
                0,
                OreGenerationGraphRenderer.GRAPH_SECTION_Y,
                OreGenerationGraphRenderer.PANEL_WIDTH,
                OreGenerationGraphRenderer.PANEL_HEIGHT - OreGenerationGraphRenderer.GRAPH_SECTION_Y,
                (graphics, mouseX, mouseY, delta) ->
                    OreGenerationGraphRenderer.renderGraphLocal(
                        graphics, entry, mouseX, mouseY - OreGenerationGraphRenderer.GRAPH_SECTION_Y))
                .tooltip((mx, my) -> OreGenerationGraphRenderer.emiTooltip(entry, mx, my));
        }
    }
}
