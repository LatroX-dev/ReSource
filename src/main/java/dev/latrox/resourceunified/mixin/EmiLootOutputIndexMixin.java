package dev.latrox.resourceunified.mixin;

import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.stack.EmiStack;
import dev.latrox.resourceunified.compat.emi.MaterialSlotProjection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.world.item.Item;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Re-indexes loot-table and worldgen viewer outputs under their canonical replacement items
 * in standalone modpacks so viewing recipes for a unified material shows its loot/worldgen sources.
 */
@Pseudo
@Mixin(targets = "dev.emi.emi.registry.EmiRecipes$Manager", remap = false)
abstract class EmiLootOutputIndexMixin {
    @Shadow @Final private List<EmiRecipe> recipes;
    @Shadow private Map<EmiStack, List<EmiRecipe>> byOutput;

    @Inject(method = "<init>(Ljava/util/List;Ljava/util/Map;Ljava/util/List;Z)V", at = @At("RETURN"), require = 0)
    private void resourceunified$redirectLootOutputs(CallbackInfo ci) {
        if (!MaterialSlotProjection.isActive() || this.recipes == null || this.byOutput == null) {
            return;
        }
        for (EmiRecipe recipe : this.recipes) {
            var category = recipe.getCategory();
            if (category == null || !MaterialSlotProjection.isLootOutputCategory(category.getId())) {
                continue;
            }
            List<EmiStack> outputs;
            try {
                outputs = recipe.getOutputs();
            } catch (RuntimeException | LinkageError ignored) {
                continue;
            }
            if (outputs == null || outputs.isEmpty()) {
                continue;
            }
            for (EmiStack out : outputs) {
                Item canonical = MaterialSlotProjection.canonicalLootOutputItem(out);
                if (canonical == null) {
                    continue;
                }
                EmiStack targetKey = EmiStack.of(canonical);
                List<EmiRecipe> targetList = this.byOutput.get(targetKey);
                if (targetList == null) {
                    this.byOutput.put(targetKey, List.of(recipe));
                } else if (!targetList.contains(recipe)) {
                    var updated = new ArrayList<EmiRecipe>(targetList.size() + 1);
                    updated.addAll(targetList);
                    updated.add(recipe);
                    this.byOutput.put(targetKey, List.copyOf(updated));
                }
                EmiStack oldKey = out.copy();
                List<EmiRecipe> oldList = this.byOutput.get(oldKey);
                if (oldList != null && oldList.contains(recipe)) {
                    var remaining = new ArrayList<EmiRecipe>(oldList.size());
                    for (EmiRecipe existing : oldList) {
                        if (existing != recipe) remaining.add(existing);
                    }
                    if (remaining.isEmpty()) {
                        this.byOutput.remove(oldKey);
                    } else {
                        this.byOutput.put(oldKey, List.copyOf(remaining));
                    }
                }
            }
        }
    }
}
