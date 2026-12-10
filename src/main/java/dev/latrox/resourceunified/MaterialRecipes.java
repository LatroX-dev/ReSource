package dev.latrox.resourceunified;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.recipes.RecipeBuilder;
import net.minecraft.data.recipes.RecipeCategory;
import net.minecraft.data.recipes.RecipeOutput;
import net.minecraft.data.recipes.RecipeProvider;
import net.minecraft.data.recipes.SimpleCookingRecipeBuilder;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.neoforged.neoforge.common.data.RecipePrioritiesProvider;
import net.neoforged.neoforge.data.event.GatherDataEvent;

final class MaterialRecipes extends RecipeProvider {
    private enum Method { SMELTING, BLASTING, PACKING, UNPACKING }

    private record Conversion(Method method, String input, String result, float experience) {
        Identifier id() {
            return Identifier.fromNamespaceAndPath(ReSource.ID, method.name().toLowerCase(Locale.ROOT) + "/" + input);
        }
    }

    private final List<Conversion> conversions;

    private MaterialRecipes(HolderLookup.Provider registries, RecipeOutput output, List<Conversion> conversions) {
        super(registries, output);
        this.conversions = conversions;
    }

    static void generate(GatherDataEvent.Client event) {
        List<Conversion> conversions = new ArrayList<>();
        for (var ore : ReSource.ORES) {
            String metal = ore.id();
            String raw = ore.raw().getId().getPath();
            String ingot = metal + "_ingot";
            String block = metal + "_block";
            String rawBlock = raw + "_block";
            boolean silverOrTin = metal.equals("silver") || metal.equals("tin");
            cooking(conversions, ore.stone().getId().getPath(), ingot, 0.7F, 0.7F);
            cooking(conversions, ore.deepslate().getId().getPath(), ingot, 0.7F, 0.7F);
            cooking(conversions, raw, ingot, silverOrTin ? 0.6F : 0.25F, 0.7F);
            cooking(conversions, metal + "_dust", ingot, silverOrTin ? 0.3F : 0.25F, 0.0F);
            cooking(conversions, rawBlock, block, 0.7F, 0.7F);
            storage(conversions, raw, rawBlock);
            storage(conversions, ingot, block);
            storage(conversions, metal + "_nugget", ingot);
        }
        event.createProvider((pack, lookup) -> new RecipeProvider.Runner(pack, lookup) {
            @Override
            protected RecipeProvider createRecipeProvider(HolderLookup.Provider registry, RecipeOutput output) {
                return new MaterialRecipes(registry, output, conversions);
            }

            @Override
            public String getName() {
                return "ReSource material recipes";
            }
        });
        // Prefer our exact item match over a generic material-tag recipe. Inputs
        // belonging to other mods keep their existing recipes and priorities.
        event.createProvider((pack, lookup) -> new RecipePrioritiesProvider(pack, lookup, ReSource.ID) {
            @Override
            protected void start() {
                conversions.forEach(route -> add(route.id(), 1));
            }
        });
    }

    private static void cooking(List<Conversion> conversions, String input, String result,
                                float smeltingExperience, float blastingExperience) {
        conversions.add(new Conversion(Method.SMELTING, input, result, smeltingExperience));
        conversions.add(new Conversion(Method.BLASTING, input, result, blastingExperience));
    }

    private static void storage(List<Conversion> conversions, String unpacked, String packed) {
        conversions.add(new Conversion(Method.PACKING, unpacked, packed, 0));
        conversions.add(new Conversion(Method.UNPACKING, packed, unpacked, 0));
    }

    private Item item(String path) {
        var key = ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(ReSource.ID, path));
        return items.getOrThrow(key).value();
    }

    @Override
    protected void buildRecipes() {
        for (var route : conversions) {
            Item input = item(route.input());
            Item result = item(route.result());
            RecipeBuilder builder = switch (route.method()) {
                case SMELTING -> SimpleCookingRecipeBuilder.smelting(Ingredient.of(input), RecipeCategory.MISC,
                    CookingBookCategory.MISC, result, route.experience(), 200);
                case BLASTING -> SimpleCookingRecipeBuilder.blasting(Ingredient.of(input), RecipeCategory.MISC,
                    CookingBookCategory.MISC, result, route.experience(), 100);
                case PACKING -> shaped(RecipeCategory.MISC, result)
                    .define('#', input).pattern("###").pattern("###").pattern("###");
                case UNPACKING -> shapeless(RecipeCategory.MISC, result, 9).requires(input);
            };
            builder.unlockedBy(getHasName(input), has(input)).save(output, ResourceKey.create(Registries.RECIPE, route.id()));
        }
    }
}
