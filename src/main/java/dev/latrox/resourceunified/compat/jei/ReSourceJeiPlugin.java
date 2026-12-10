package dev.latrox.resourceunified.compat.jei;

import dev.latrox.resourceunified.NativeOrePlacements;
import dev.latrox.resourceunified.OreAvailability;
import dev.latrox.resourceunified.ReSource;
import dev.latrox.resourceunified.pack.PackGameplayHooks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.IRecipeManager;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.recipe.types.IRecipeType;
import mezz.jei.api.registration.IIngredientAliasRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.jspecify.annotations.Nullable;

/**
 * Optional JEI integration providing full standalone parity:
 * <ul>
 *   <li>Hides unused ReSource forms and replaced duplicate supplier items from the connected server's live availability.</li>
 *   <li>Registers localized search aliases for replaced supplier items.</li>
 *   <li>Displays dynamic live {@code Ore Generation} recipe pages (automatically hidden when externally managed).</li>
 * </ul>
 * Never classloaded when JEI is absent.
 */
@JeiPlugin
public final class ReSourceJeiPlugin implements IModPlugin {
    private static final Identifier UID = Identifier.fromNamespaceAndPath(ReSource.ID, "jei_plugin");
    public static final IRecipeType<NativeOrePlacements.OreGenEntry> ORE_GEN_RECIPE_TYPE =
        IRecipeType.create(ReSource.ID, "ore_generation", NativeOrePlacements.OreGenEntry.class);

    private static final TagKey<Item> ALWAYS_VISIBLE = TagKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath(ReSource.ID, "emi/always_visible"));
    private static final TagKey<Item> PRESERVE_NATIVE_MATERIALS = TagKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath(ReSource.ID, "preserve_native_materials"));
    private static final TagKey<Item> HIDDEN_FROM_RECIPE_VIEWERS = TagKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath("c", "hidden_from_recipe_viewers"));

    private static final Object LOCK = new Object();
    private static volatile @Nullable IJeiRuntime activeRuntime;
    private static final Set<Item> hiddenItems = new HashSet<>();
    private static final Set<NativeOrePlacements.OreGenEntry> knownWorldgen = new HashSet<>();
    private static final Set<NativeOrePlacements.OreGenEntry> visibleWorldgen = new HashSet<>();
    private static boolean listenerRegistered;

    @Override
    public Identifier getPluginUid() {
        return UID;
    }

    @Override
    public void registerCategories(IRecipeCategoryRegistration registration) {
        registration.addRecipeCategories(new OreGenJeiCategory(registration.getJeiHelpers().getGuiHelper()));
    }

    @Override
    public void registerRecipes(IRecipeRegistration registration) {
        synchronized (LOCK) {
            knownWorldgen.clear();
            visibleWorldgen.clear();
            if (!ReSource.packConfig().emi().worldgenPages()) {
                return;
            }
            List<NativeOrePlacements.OreGenEntry> entries = validWorldgenEntries(OreAvailability.clientWorldgenEntries());
            if (!entries.isEmpty()) {
                registration.addRecipes(ORE_GEN_RECIPE_TYPE, entries);
                knownWorldgen.addAll(entries);
                visibleWorldgen.addAll(entries);
            }
        }
    }

    @Override
    public void registerIngredientAliases(IIngredientAliasRegistration registration) {
        var options = ReSource.packConfig().emi();
        if (!options.hideReplacedItems() || !options.searchAliases()) {
            return;
        }
        var replacements = OreAvailability.clientReplacements();
        if (!OreAvailability.isClientSynced() && replacements.isEmpty()
                && ServerLifecycleHooks.getCurrentServer() != null) {
            replacements = PackGameplayHooks.clientReplacements();
        }
        if (replacements.isEmpty()) {
            return;
        }
        Set<Item> preserved = collectPreservedItems();
        var added = new HashMap<Item, Set<String>>();
        replacements.forEach((sourceId, targetId) -> {
            if (sourceId.equals(targetId) || ReSource.ID.equals(sourceId.getNamespace())) {
                return;
            }
            Item src = BuiltInRegistries.ITEM.get(sourceId).map(Holder.Reference::value).orElse(null);
            Item dst = BuiltInRegistries.ITEM.get(targetId).map(Holder.Reference::value).orElse(null);
            if (src == null || dst == null || src == dst || preserved.contains(src)) {
                return;
            }
            String srcName = src.getName(src.getDefaultInstance()).getString();
            String dstName = dst.getName(dst.getDefaultInstance()).getString();
            if (!srcName.isBlank() && !srcName.equalsIgnoreCase(dstName)
                    && added.computeIfAbsent(dst, ignored -> new HashSet<>()).add(srcName)) {
                registration.addAlias(dst, srcName);
            }
        });
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime runtime) {
        synchronized (LOCK) {
            activeRuntime = runtime;
            hiddenItems.clear();
            if (!listenerRegistered) {
                listenerRegistered = true;
                OreAvailability.onClientUpdate(ReSourceJeiPlugin::refreshVisibility);
            }
        }
        refreshVisibility();
    }

    @Override
    public void onRuntimeUnavailable() {
        synchronized (LOCK) {
            activeRuntime = null;
            hiddenItems.clear();
            knownWorldgen.clear();
            visibleWorldgen.clear();
        }
    }

    public static void refreshVisibility() {
        IJeiRuntime runtime = activeRuntime;
        if (runtime == null) {
            return;
        }
        synchronized (LOCK) {
            if (activeRuntime != runtime) {
                return;
            }
            refreshIngredients(runtime.getIngredientManager());
            refreshWorldgenRecipes(runtime.getRecipeManager());
        }
    }

    private static void refreshIngredients(IIngredientManager manager) {
        Set<Item> presentPlain = new HashSet<>();
        for (ItemStack stack : manager.getAllItemStacks()) {
            if (!stack.isEmpty() && stack.getComponentsPatch().isEmpty()) {
                presentPlain.add(stack.getItem());
            }
        }

        Set<Item> desiredHidden = computeHiddenItems();
        Set<Item> desiredVisibleOwn = computeVisibleOwnItems();
        Set<Item> viewerHidden = new HashSet<>();
        BuiltInRegistries.ITEM.get(HIDDEN_FROM_RECIPE_VIEWERS).stream()
            .flatMap(HolderSet::stream).map(Holder::value).forEach(viewerHidden::add);

        List<ItemStack> toAdd = new ArrayList<>();
        Set<Item> addSet = new HashSet<>();
        for (Item prev : hiddenItems) {
            if (!desiredHidden.contains(prev) && !presentPlain.contains(prev) && addSet.add(prev)) {
                toAdd.add(new ItemStack(prev));
            }
        }
        for (Item own : desiredVisibleOwn) {
            if (!desiredHidden.contains(own) && !viewerHidden.contains(own)
                    && !presentPlain.contains(own) && addSet.add(own)) {
                toAdd.add(new ItemStack(own));
            }
        }

        List<ItemStack> toHide = new ArrayList<>();
        Set<Item> nextTrackedHidden = new HashSet<>();
        for (Item prev : hiddenItems) {
            if (desiredHidden.contains(prev)) {
                nextTrackedHidden.add(prev);
            }
        }
        for (Item next : desiredHidden) {
            if (presentPlain.contains(next)) {
                toHide.add(new ItemStack(next));
                nextTrackedHidden.add(next);
            }
        }
        if (!toAdd.isEmpty()) {
            manager.addIngredientsAtRuntime(VanillaTypes.ITEM_STACK, toAdd);
        }
        if (!toHide.isEmpty()) {
            manager.removeIngredientsAtRuntime(VanillaTypes.ITEM_STACK, toHide);
        }
        hiddenItems.clear();
        hiddenItems.addAll(nextTrackedHidden);
    }

    private static void refreshWorldgenRecipes(IRecipeManager recipeManager) {
        List<NativeOrePlacements.OreGenEntry> desired = ReSource.packConfig().emi().worldgenPages()
            ? validWorldgenEntries(OreAvailability.clientWorldgenEntries())
            : List.of();
        Set<NativeOrePlacements.OreGenEntry> desiredSet = new HashSet<>(desired);

        List<NativeOrePlacements.OreGenEntry> toHide = new ArrayList<>();
        for (NativeOrePlacements.OreGenEntry active : visibleWorldgen) {
            if (!desiredSet.contains(active)) {
                toHide.add(active);
            }
        }
        if (!toHide.isEmpty()) {
            recipeManager.hideRecipes(ORE_GEN_RECIPE_TYPE, toHide);
        }

        List<NativeOrePlacements.OreGenEntry> toAdd = new ArrayList<>();
        List<NativeOrePlacements.OreGenEntry> toUnhide = new ArrayList<>();
        for (NativeOrePlacements.OreGenEntry entry : desired) {
            if (knownWorldgen.add(entry)) {
                toAdd.add(entry);
            } else if (!visibleWorldgen.contains(entry)) {
                toUnhide.add(entry);
            }
        }
        if (!toAdd.isEmpty()) {
            recipeManager.addRecipes(ORE_GEN_RECIPE_TYPE, toAdd);
        }
        if (!toUnhide.isEmpty()) {
            recipeManager.unhideRecipes(ORE_GEN_RECIPE_TYPE, toUnhide);
        }

        visibleWorldgen.clear();
        visibleWorldgen.addAll(desiredSet);

        if (desiredSet.isEmpty()) {
            recipeManager.hideRecipeCategory(ORE_GEN_RECIPE_TYPE);
        } else {
            recipeManager.unhideRecipeCategory(ORE_GEN_RECIPE_TYPE);
        }
    }

    private static List<NativeOrePlacements.OreGenEntry> validWorldgenEntries(
            List<NativeOrePlacements.OreGenEntry> raw) {
        if (raw.isEmpty()) {
            return List.of();
        }
        List<NativeOrePlacements.OreGenEntry> valid = new ArrayList<>(raw.size());
        for (NativeOrePlacements.OreGenEntry entry : raw) {
            if (BuiltInRegistries.ITEM.containsKey(entry.oreBlock())) {
                valid.add(entry);
            }
        }
        return valid;
    }

    private static Set<Item> computeVisibleOwnItems() {
        var active = OreAvailability.clientActiveForms();
        var natural = OreAvailability.clientNaturalItems();
        Set<Item> visible = new HashSet<>();
        BuiltInRegistries.ITEM.get(ALWAYS_VISIBLE).stream()
            .flatMap(HolderSet::stream).map(Holder::value)
            .filter(item -> ReSource.ID.equals(BuiltInRegistries.ITEM.getKey(item).getNamespace()))
            .forEach(visible::add);
        for (Identifier id : active) {
            if (ReSource.ID.equals(id.getNamespace())) {
                BuiltInRegistries.ITEM.get(id).map(Holder.Reference::value).ifPresent(visible::add);
            }
        }
        for (Identifier id : natural) {
            if (ReSource.ID.equals(id.getNamespace())) {
                BuiltInRegistries.ITEM.get(id).map(Holder.Reference::value).ifPresent(visible::add);
            }
        }
        return visible;
    }

    private static Set<Item> collectPreservedItems() {
        Set<Item> preserved = new HashSet<>();
        BuiltInRegistries.ITEM.get(ALWAYS_VISIBLE).stream()
            .flatMap(HolderSet::stream).map(Holder::value).forEach(preserved::add);
        BuiltInRegistries.ITEM.get(PRESERVE_NATIVE_MATERIALS).stream()
            .flatMap(HolderSet::stream).map(Holder::value).forEach(preserved::add);
        return preserved;
    }

    private static Set<Item> computeHiddenItems() {
        var active = OreAvailability.clientActiveForms();
        var natural = OreAvailability.clientNaturalItems();
        var replacements = OreAvailability.clientReplacements();
        if (!OreAvailability.isClientSynced() && active.isEmpty() && natural.isEmpty() && replacements.isEmpty()) {
            return Set.of();
        }
        Set<Item> preserved = collectPreservedItems();

        Set<Item> hidden = new HashSet<>();
        BuiltInRegistries.ITEM.entrySet().forEach(entry -> {
            Identifier id = entry.getKey().identifier();
            if (!ReSource.ID.equals(id.getNamespace())) return;
            Item item = entry.getValue();
            if (!preserved.contains(item) && !active.contains(id) && !natural.contains(id)) {
                hidden.add(item);
            }
        });
        if (ReSource.packConfig().emi().hideReplacedItems() && !replacements.isEmpty()) {
            replacements.forEach((sourceId, targetId) -> {
                if (sourceId.equals(targetId)) return;
                Item src = BuiltInRegistries.ITEM.get(sourceId).map(Holder.Reference::value).orElse(null);
                Item dst = BuiltInRegistries.ITEM.get(targetId).map(Holder.Reference::value).orElse(null);
                if (src != null && dst != null && src != dst && !preserved.contains(src)) {
                    hidden.add(src);
                }
            });
        }
        return hidden;
    }

    private static final class OreGenJeiCategory implements IRecipeCategory<NativeOrePlacements.OreGenEntry> {
        private static final int WIDTH = 180;
        private static final int HEIGHT = 44;

        private final Component title = Component.translatable("jei.category.resourceunified.ore_generation");
        private final IDrawable icon;

        OreGenJeiCategory(IGuiHelper guiHelper) {
            this.icon = guiHelper.createDrawableItemLike(Items.IRON_ORE);
        }

        @Override
        public IRecipeType<NativeOrePlacements.OreGenEntry> getRecipeType() {
            return ORE_GEN_RECIPE_TYPE;
        }

        @Override
        public Component getTitle() {
            return title;
        }

        @Override
        public int getWidth() {
            return WIDTH;
        }

        @Override
        public int getHeight() {
            return HEIGHT;
        }

        @Override
        public IDrawable getIcon() {
            return icon;
        }

        @Override
        public Identifier getIdentifier(NativeOrePlacements.OreGenEntry entry) {
            return Identifier.fromNamespaceAndPath(
                ReSource.ID,
                "ore_generation/" + entry.oreBlock().getPath()
                    + "/" + entry.dimension().getNamespace()
                    + "/" + entry.dimension().getPath());
        }

        @Override
        public void setRecipe(IRecipeLayoutBuilder builder, NativeOrePlacements.OreGenEntry entry, IFocusGroup focuses) {
            Item oreItem = BuiltInRegistries.ITEM.get(entry.oreBlock()).map(Holder.Reference::value).orElse(null);
            if (oreItem == null) {
                return;
            }
            Item dropItem = BuiltInRegistries.ITEM.get(entry.dropItem()).map(Holder.Reference::value).orElse(oreItem);
            builder.addSlot(RecipeIngredientRole.OUTPUT, 4, 4)
                .setStandardSlotBackground()
                .add(new ItemStack(oreItem));
            if (dropItem != oreItem) {
                builder.addSlot(RecipeIngredientRole.OUTPUT, 26, 4)
                    .setStandardSlotBackground()
                    .add(new ItemStack(dropItem));
            }
        }

        @Override
        public void draw(NativeOrePlacements.OreGenEntry entry, IRecipeSlotsView slotsView,
                         GuiGraphicsExtractor guiGraphics, double mouseX, double mouseY) {
            Font font = Minecraft.getInstance().font;
            Item oreItem = BuiltInRegistries.ITEM.get(entry.oreBlock()).map(Holder.Reference::value).orElse(null);
            Item dropItem = BuiltInRegistries.ITEM.get(entry.dropItem()).map(Holder.Reference::value).orElse(oreItem);
            int textX = (oreItem == null || dropItem == oreItem) ? 26 : 48;
            int textMax = WIDTH - textX - 4;
            guiGraphics.text(font, ellipsize(font, formatDimension(entry.dimension()), textMax), textX, 5, 0xFF3F3F3F, false);
            guiGraphics.text(font,
                ellipsize(font, "Y " + entry.minY() + " .. " + entry.maxY() + " (" + entry.distribution() + ")", textMax),
                textX, 16, 0xFF555555, false);
            guiGraphics.text(font, ellipsize(font, entry.summary(), WIDTH - 8), 4, 30, 0xFF666666, false);
        }

        private static String ellipsize(Font font, String text, int maxWidth) {
            if (font.width(text) <= maxWidth) {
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
