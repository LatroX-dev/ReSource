package dev.latrox.resourceunified.mixin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.neoforged.fml.ModList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Guards JAMD ore target configs against uninstalled optional ore providers by replacing
 * missing non-vanilla block targets with zero-probability air placeholders so later
 * dimension features keep their placement indices and decoration seeds.
 */
@Pseudo
@Mixin(targets = "com.unrealdinnerbone.jamd.util.OreRegistry", remap = false)
abstract class JamdOreTargetsMixin {
    @ModifyExpressionValue(
        method = "getFeatures(Lcom/unrealdinnerbone/jamd/WorldType;)Ljava/util/List;",
        at = @At(value = "INVOKE", target = "Lcom/google/gson/JsonParser;parseString(Ljava/lang/String;)Lcom/google/gson/JsonElement;"),
        require = 0)
    private static JsonElement resourceunified$availableJamdTargets(JsonElement parsed) {
        if (!(parsed instanceof JsonObject config) || !config.has("ores") || !config.get("ores").isJsonArray()) {
            return parsed;
        }
        for (var entry : config.getAsJsonArray("ores")) {
            if (!(entry instanceof JsonObject ore) || !ore.has("targets") || !ore.get("targets").isJsonArray()) {
                continue;
            }
            for (var element : ore.getAsJsonArray("targets")) {
                if (!(element instanceof JsonObject target) || !(target.get("state") instanceof JsonObject state)) {
                    continue;
                }
                var name = state.get("Name");
                if (name == null || !name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()) {
                    continue;
                }
                var id = Identifier.tryParse(name.getAsString());
                if (id == null) {
                    continue;
                }
                Identifier source = id;
                if (target.get("resourceunified:provider") instanceof JsonObject hint
                        && hint.get("output") instanceof JsonPrimitive output && output.isString()
                        && output.getAsString().equals(id.toString())
                        && hint.get("source") instanceof JsonPrimitive original && original.isString()) {
                    var provider = Identifier.tryParse(original.getAsString());
                    if (provider != null) source = provider;
                }
                if (!resourceunified$absent(id) && !resourceunified$absent(source)) {
                    continue;
                }
                var never = new JsonObject();
                never.addProperty("predicate_type", "minecraft:random_block_match");
                never.addProperty("block", "minecraft:air");
                never.addProperty("probability", 0.0);
                target.add("target", never);
                var inactive = new JsonObject();
                inactive.addProperty("Name", "minecraft:air");
                target.add("state", inactive);
            }
        }
        return parsed;
    }

    @Unique
    private static boolean resourceunified$absent(Identifier id) {
        return !id.getNamespace().equals("minecraft")
            && !ModList.get().isLoaded(id.getNamespace())
            && !BuiltInRegistries.BLOCK.containsKey(id);
    }
}
