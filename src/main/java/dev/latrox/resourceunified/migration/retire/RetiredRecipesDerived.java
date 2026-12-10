package dev.latrox.resourceunified.migration.retire;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;
import java.io.IOException;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.neoforged.neoforge.common.ModConfigSpec;

/** Ender IO appends these live wrappers after all data recipes have been decoded. */
final class RetiredRecipesDerived {
    private static final String PREFIX = "smelting/";
    private static final String ALLOY_PACKAGE = "com.enderio.enderio.content.machines.alloy.";

    private RetiredRecipesDerived() {}

    static boolean regenerated(MinecraftServer server, RecipeHolder<?> holder, JsonObject recipe, DynamicOps<JsonElement> ops) throws IOException {
        var id = holder.id().identifier();
        if (!id.getNamespace().equals("enderio") || !id.getPath().startsWith(PREFIX)) return false;
        int split = id.getPath().indexOf('/', PREFIX.length());
        if (split <= PREFIX.length() || split == id.getPath().length() - 1) return false;
        var source = Identifier.fromNamespaceAndPath(id.getPath().substring(PREFIX.length(), split), id.getPath().substring(split + 1));
        var parent = server.getRecipeManager().byKey(ResourceKey.create(Registries.RECIPE, source));
        if (parent.isEmpty() || !(parent.get().value() instanceof SmeltingRecipe furnace)) return false;

        // A data or event override may have replaced a generated wrapper. Only omit it
        // if re-running Ender IO on the same furnace demonstrably reproduces every field.
        var type = holder.value().getClass();
        if (!type.getName().equals(ALLOY_PACKAGE + "WrappedAlloySmeltingRecipe")
                && !type.getName().equals(ALLOY_PACKAGE + "AlloySmeltingRecipe")) {
            throw new IOException("Unrecognized recipe would collide with the wrapper generated for " + source);
        }
        var original = Recipe.CODEC.encodeStart(ops, furnace).getOrThrow().getAsJsonObject();
        var input = new JsonObject();
        input.add("ingredient", original.get("ingredient"));
        input.addProperty("count", 1);
        var inputs = new JsonArray();
        inputs.add(input);
        var expected = new JsonObject();
        expected.addProperty("type", "enderio:alloy_smelting");
        expected.add("inputs", inputs);
        expected.add("output", original.get("result"));
        expected.addProperty("experience", furnace.experience());
        expected.addProperty("energy", vanillaEnergy(type));
        expected.addProperty("is_smelting", true);
        if (!expected.equals(recipe)) {
            throw new IOException("A modified recipe would collide with the wrapper generated for " + source);
        }
        return true;
    }

    /** Read the same optional-mod config entry as the generator (no dependency in a standalone world). */
    private static int vanillaEnergy(Class<?> recipeType) throws IOException {
        try {
            var config = recipeType.getClassLoader().loadClass("com.enderio.enderio.config.machines.MachinesConfig");
            var common = config.getField("COMMON").get(null);
            var energy = common.getClass().getField("ENERGY").get(common);
            var value = energy.getClass().getField("ALLOY_SMELTER_VANILLA_ITEM_ENERGY").get(energy);
            if (value instanceof ModConfigSpec.IntValue cost) return cost.get();
            throw new IOException("Unknown Ender IO smelting energy config type");
        } catch (ReflectiveOperationException e) {
            throw new IOException("Cannot verify configured Ender IO smelting energy", e);
        }
    }
}
