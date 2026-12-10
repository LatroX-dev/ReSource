package dev.latrox.resourceunified.migration;

import com.mojang.serialization.MapCodec;
import dev.latrox.resourceunified.ReSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

/** An ore without a compatible replacement stays in place until its original mod returns. */
public final class PreservedOreBlock extends BaseEntityBlock {
    private static final MapCodec<PreservedOreBlock> CODEC = simpleCodec(PreservedOreBlock::new);
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(ReSource.ID);
    private static final DeferredRegister<BlockEntityType<?>> TYPES =
        DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, ReSource.ID);
    private static final java.util.function.Supplier<PreservedOreBlock> BLOCK = BLOCKS.registerBlock("preserved_ore",
        PreservedOreBlock::new, () -> BlockBehaviour.Properties.ofFullCopy(Blocks.BEDROCK).noLootTable().pushReaction(PushReaction.BLOCK));
    private static final java.util.function.Supplier<BlockEntityType<Original>> TYPE = TYPES.register("preserved_ore",
        () -> new BlockEntityType<>(Original::new, true, BLOCK.get()));

    public static void register(IEventBus bus) {
        BLOCKS.register(bus);
        TYPES.register(bus);
    }

    private PreservedOreBlock(BlockBehaviour.Properties properties) {
        super(properties);
        registerDefaultState(defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder) {
        builder.add(BlockStateProperties.WATERLOGGED);
    }

    @Override
    protected FluidState getFluidState(BlockState state) {
        return state.getValue(BlockStateProperties.WATERLOGGED) ? Fluids.WATER.getSource(false) : super.getFluidState(state);
    }

    @Override
    protected MapCodec<PreservedOreBlock> codec() { return CODEC; }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new Original(pos, state); }

    static final class Original extends BlockEntity {
        static final String STATE = "original_state", ENTITY = "original_block_entity";
        private CompoundTag originalState;
        private CompoundTag originalEntity;

        Original(BlockPos pos, BlockState state) { super(TYPE.get(), pos, state); }

        @Override
        protected void loadAdditional(ValueInput input) {
            super.loadAdditional(input);
            originalState = input.read(STATE, CompoundTag.CODEC).orElse(null);
            originalEntity = input.read(ENTITY, CompoundTag.CODEC).orElse(null);
        }

        @Override
        protected void saveAdditional(ValueOutput output) {
            super.saveAdditional(output);
            if (originalState != null) output.store(STATE, CompoundTag.CODEC, originalState);
            if (originalEntity != null) output.store(ENTITY, CompoundTag.CODEC, originalEntity);
        }
    }
}
