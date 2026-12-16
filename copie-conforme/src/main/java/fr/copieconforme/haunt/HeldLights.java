package fr.copieconforme.haunt;

import fr.copieconforme.CCConfig;
import fr.copieconforme.item.TruthLanternItem;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LightBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Lumière tenue en main : un bloc de lumière invisible suit la tête du joueur.
 * Une torche en main éclaire à 10 (assez pour voir, pas assez pour repousser l'Imitateur, qui craint 11+).
 * La Lanterne de vérité allumée éclaire à 15.
 */
public final class HeldLights {
    private HeldLights() {
    }

    public static void tick(ServerPlayer player, PlayerMemory mem) {
        ServerLevel level = player.serverLevel();
        int want = player.isSpectator() ? 0 : lightLevel(player);
        BlockPos pos = want > 0 ? findSpot(level, player, mem) : null;
        if (pos != null && pos.equals(mem.lightPos) && mem.lightDim == level.dimension() && mem.lightLevel == want) {
            return;
        }
        remove(player.getServer(), mem);
        if (pos != null) {
            place(level, pos, want, mem);
        }
    }

    public static int lightLevel(ServerPlayer player) {
        int best = 0;
        if (player.isUsingItem() && player.getUseItem().getItem() instanceof TruthLanternItem) {
            best = 15;
        }
        if (CCConfig.COMMON.heldLights.get()) {
            for (InteractionHand hand : InteractionHand.values()) {
                ItemStack stack = player.getItemInHand(hand);
                if (stack.getItem() instanceof BlockItem item) {
                    int emission = item.getBlock().defaultBlockState().getLightEmission();
                    if (emission > 0) {
                        best = Math.max(best, Math.min(10, Math.max(1, emission - 4)));
                    }
                }
            }
        }
        return best;
    }

    private static BlockPos findSpot(ServerLevel level, ServerPlayer player, PlayerMemory mem) {
        BlockPos eye = BlockPos.containing(player.getX(), player.getEyeY(), player.getZ());
        if (canPlace(level, eye, mem)) {
            return eye;
        }
        BlockPos feet = player.blockPosition();
        return canPlace(level, feet, mem) ? feet : null;
    }

    private static boolean canPlace(ServerLevel level, BlockPos pos, PlayerMemory mem) {
        BlockState state = level.getBlockState(pos);
        if (state.is(Blocks.LIGHT)) {
            return pos.equals(mem.lightPos);
        }
        return state.isAir() || (state.is(Blocks.WATER) && state.getFluidState().isSource());
    }

    private static void place(ServerLevel level, BlockPos pos, int lightLevel, PlayerMemory mem) {
        BlockState current = level.getBlockState(pos);
        boolean water = current.is(Blocks.WATER) || (current.is(Blocks.LIGHT) && current.getValue(LightBlock.WATERLOGGED));
        level.setBlock(pos, Blocks.LIGHT.defaultBlockState().setValue(LightBlock.LEVEL, lightLevel).setValue(LightBlock.WATERLOGGED, water), Block.UPDATE_CLIENTS);
        mem.lightPos = pos.immutable();
        mem.lightLevel = lightLevel;
        mem.lightWater = water;
        mem.lightDim = level.dimension();
        HauntingData data = HauntingData.get(level.getServer());
        data.lights.add(new HauntingData.LightRecord(level.dimension(), mem.lightPos));
        data.setDirty();
    }

    public static void remove(MinecraftServer server, PlayerMemory mem) {
        if (mem.lightPos == null || mem.lightDim == null) {
            return;
        }
        ServerLevel level = server.getLevel(mem.lightDim);
        if (level != null && level.isLoaded(mem.lightPos) && level.getBlockState(mem.lightPos).is(Blocks.LIGHT)) {
            level.setBlock(mem.lightPos, mem.lightWater ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        HauntingData data = HauntingData.get(server);
        BlockPos old = mem.lightPos;
        if (data.lights.removeIf(r -> r.pos().equals(old) && r.dim() == mem.lightDim)) {
            data.setDirty();
        }
        mem.lightPos = null;
        mem.lightDim = null;
    }

    /** Au démarrage : enlève les blocs de lumière restés après un arrêt brutal. */
    public static void cleanupLeftovers(MinecraftServer server) {
        HauntingData data = HauntingData.get(server);
        for (HauntingData.LightRecord r : data.lights) {
            ServerLevel level = server.getLevel(r.dim());
            if (level != null) {
                BlockState state = level.getBlockState(r.pos());
                if (state.is(Blocks.LIGHT)) {
                    level.setBlock(r.pos(), state.getValue(LightBlock.WATERLOGGED) ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                }
            }
        }
        if (!data.lights.isEmpty()) {
            data.lights.clear();
            data.setDirty();
        }
    }
}
