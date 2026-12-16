package fr.copieconforme.haunt;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;

/** Trouve un endroit où faire apparaître quelque chose autour d'un joueur. */
public final class SpawnFinder {
    public enum Pref { ANY, BEHIND, IN_VIEW, DARK }

    private SpawnFinder() {
    }

    @Nullable
    public static Vec3 find(ServerLevel level, ServerPlayer player, double minDist, double maxDist, Pref pref, int tries) {
        RandomSource random = player.getRandom();
        Vec3 look = player.getViewVector(1.0F);
        double base = Math.atan2(look.z, look.x);
        for (int i = 0; i < tries; i++) {
            double angle = switch (pref) {
                case IN_VIEW -> base + (random.nextDouble() - 0.5) * Math.toRadians(60);
                case BEHIND -> base + Math.PI + (random.nextDouble() - 0.5) * Math.toRadians(100);
                default -> random.nextDouble() * Math.PI * 2;
            };
            double dist = minDist + random.nextDouble() * (maxDist - minDist);
            BlockPos approx = BlockPos.containing(player.getX() + Math.cos(angle) * dist, player.getY(), player.getZ() + Math.sin(angle) * dist);
            BlockPos ground = groundNear(level, approx, player);
            if (ground == null) {
                continue;
            }
            if (pref == Pref.DARK && level.getMaxLocalRawBrightness(ground) > 6) {
                continue;
            }
            if (pref == Pref.IN_VIEW && !visible(level, player, ground)) {
                continue;
            }
            return Vec3.atBottomCenterOf(ground);
        }
        return null;
    }

    /** Le joueur voit-il cet endroit (rien entre ses yeux et la tête de ce qui s'y tiendrait) ? */
    public static boolean visible(ServerLevel level, ServerPlayer player, BlockPos pos) {
        Vec3 eye = player.getEyePosition();
        Vec3 target = Vec3.atBottomCenterOf(pos).add(0, 1.5, 0);
        BlockHitResult hit = level.clip(new ClipContext(eye, target, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.MISS || hit.getLocation().distanceToSqr(target) < 1.0;
    }

    /** Un sol praticable près de approx : en surface si le joueur est dehors, sinon à son niveau. */
    @Nullable
    public static BlockPos groundNear(ServerLevel level, BlockPos approx, ServerPlayer player) {
        if (!level.isLoaded(approx)) {
            return null;
        }
        boolean outside = level.canSeeSky(player.blockPosition().above());
        if (outside) {
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, approx.getX(), approx.getZ());
            BlockPos pos = new BlockPos(approx.getX(), y, approx.getZ());
            if (Math.abs(y - player.getY()) < 14 && standable(level, pos)) {
                return pos;
            }
        }
        for (int dy = 6; dy >= -8; dy--) {
            BlockPos pos = approx.offset(0, dy, 0);
            if (standable(level, pos)) {
                return pos;
            }
        }
        return null;
    }

    public static boolean standable(Level level, BlockPos pos) {
        BlockPos below = pos.below();
        BlockState ground = level.getBlockState(below);
        return ground.isFaceSturdy(level, below, Direction.UP)
                && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()
                && level.getFluidState(pos).isEmpty()
                && level.getFluidState(below).isEmpty();
    }
}
