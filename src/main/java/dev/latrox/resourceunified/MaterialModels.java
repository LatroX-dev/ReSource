package dev.latrox.resourceunified;

import java.util.stream.Stream;
import net.minecraft.client.data.models.BlockModelGenerators;
import net.minecraft.client.data.models.ItemModelGenerators;
import net.minecraft.client.data.models.ModelProvider;
import net.minecraft.client.data.models.model.ModelTemplates;
import net.minecraft.client.data.models.model.TexturedModel;
import net.minecraft.core.Holder;
import net.minecraft.data.PackOutput;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

final class MaterialModels extends ModelProvider {
    MaterialModels(PackOutput output) {
        super(output, ReSource.ID);
    }

    @Override
    protected void registerModels(BlockModelGenerators blocks, ItemModelGenerators items) {
        for (var form : ReSource.MATERIALS.ingredients()) {
            items.generateFlatItem(form.item().get(), ModelTemplates.FLAT_ITEM);
        }
        for (var form : ReSource.MATERIALS.storage()) {
            blocks.createTrivialBlock(form.block().get(), TexturedModel.CUBE_TOP_BOTTOM);
        }
    }

    // The existing layered ore models and raw item models are authored separately.
    @Override
    protected Stream<? extends Holder<Block>> getKnownBlocks() {
        return ReSource.MATERIALS.storage().stream().map(MaterialForms.Storage::block);
    }

    @Override
    protected Stream<? extends Holder<Item>> getKnownItems() {
        return Stream.concat(
            ReSource.MATERIALS.ingredients().stream().map(MaterialForms.Ingredient::item),
            ReSource.MATERIALS.storage().stream().map(MaterialForms.Storage::item)
        );
    }
}
