package fr.copieconforme.block;

import fr.copieconforme.item.ImprintItem;
import fr.copieconforme.registry.ModSounds;
import fr.copieconforme.story.Story;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;

/** L'autel sous la cabane : trois encoches, une par Empreinte. Les trois remplies, quelque chose s'ouvre. */
public class AltarBlock extends Block {
    public static final BooleanProperty CABIN = BooleanProperty.create("cabin");
    public static final BooleanProperty VILLAGE = BooleanProperty.create("village");
    public static final BooleanProperty MINE = BooleanProperty.create("mine");

    public AltarBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(CABIN, false).setValue(VILLAGE, false).setValue(MINE, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(CABIN, VILLAGE, MINE);
    }

    public static int filled(BlockState state) {
        return (state.getValue(CABIN) ? 1 : 0) + (state.getValue(VILLAGE) ? 1 : 0) + (state.getValue(MINE) ? 1 : 0);
    }

    public static BooleanProperty socket(ImprintItem.Kind kind) {
        return switch (kind) {
            case CABIN -> CABIN;
            case VILLAGE -> VILLAGE;
            case MINE -> MINE;
        };
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player,
                                              InteractionHand hand, BlockHitResult hitResult) {
        if (!(stack.getItem() instanceof ImprintItem imprint)) {
            if (!level.isClientSide) {
                player.displayClientMessage(Component.translatable("copieconforme.altar.hint", filled(state)), true);
            }
            return ItemInteractionResult.sidedSuccess(level.isClientSide);
        }
        BooleanProperty socket = socket(imprint.getKind());
        if (state.getValue(socket)) {
            return ItemInteractionResult.FAIL;
        }
        if (!level.isClientSide && level instanceof ServerLevel server) {
            BlockState filledState = state.setValue(socket, true);
            level.setBlock(pos, filledState, Block.UPDATE_ALL);
            if (!player.getAbilities().instabuild) {
                stack.shrink(1);
            }
            level.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.BLOCKS, 1.4F, 0.6F);
            level.playSound(null, pos, ModSounds.REVEAL.get(), SoundSource.BLOCKS, 0.8F, 0.6F);
            server.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, pos.getX() + 0.5, pos.getY() + 1.1, pos.getZ() + 0.5, 20, 0.3, 0.2, 0.3, 0.02);
            int count = filled(filledState);
            player.displayClientMessage(Component.translatable("copieconforme.altar.inserted", count), true);
            if (count == 3) {
                Story.onAltarComplete(server, pos);
            }
        }
        return ItemInteractionResult.sidedSuccess(level.isClientSide);
    }
}
