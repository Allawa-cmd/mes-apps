package fr.copieconforme.entity;

import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.RawAnimation;

import javax.annotation.Nullable;

/**
 * Le Gelé, sous la glace des lacs. Couché sur le dos sous vos pieds, il vous suit, frappe, plaque ses mains
 * contre la glace qui se fissure… puis elle cède et il vous tire au fond.
 */
public class GeleEntity extends ScareMob {
    public static final int SWIM = 0;
    public static final int KNOCK = 1;
    public static final int PRESS = 2;
    public static final int PULL = 3;

    private static final EntityDataAccessor<Boolean> DATA_FLAT = SynchedEntityData.defineId(GeleEntity.class, EntityDataSerializers.BOOLEAN);
    private static final RawAnimation A_SWIM = RawAnimation.begin().thenLoop("animation.gele.swim");
    private static final RawAnimation A_KNOCK = RawAnimation.begin().thenLoop("animation.gele.knock");
    private static final RawAnimation A_PRESS = RawAnimation.begin().thenPlayAndHold("animation.gele.press");
    private static final RawAnimation A_PULL = RawAnimation.begin().thenLoop("animation.gele.pull");

    private double iceY;
    private int offIce;
    @Nullable
    private BlockPos crackPos;

    public GeleEntity(EntityType<? extends GeleEntity> type, Level level) {
        super(type, level);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_FLAT, true);
    }

    /** Couché sur le dos, le visage vers le haut (sous la glace). */
    public boolean isFlat() {
        return this.entityData.get(DATA_FLAT);
    }

    public void setFlat(boolean flat) {
        this.entityData.set(DATA_FLAT, flat);
    }

    public void setIce(double y) {
        this.iceY = y;
        this.noPhysics = true;
        this.setNoGravity(true);
    }

    private static boolean isIce(BlockState state) {
        return state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE);
    }

    @Override
    protected void tickScene(ServerPlayer target) {
        this.noPhysics = true;
        this.setNoGravity(true);
        this.setDeltaMovement(Vec3.ZERO);
        this.getNavigation().stop();
        Level level = this.level();
        BlockPos under = BlockPos.containing(target.getX(), target.getY() - 0.2, target.getZ());
        if (this.stage == 0) {
            boolean onIce = isIce(level.getBlockState(under)) && level.getFluidState(under.below()).is(FluidTags.WATER);
            this.offIce = onIce ? 0 : this.offIce + 1;
            if (this.offIce > 60) {
                this.clearCracks();
                this.vanish();
                return;
            }
            if (onIce) {
                this.iceY = under.getY();
            }
            // Il suit vos pas juste sous la glace (ses mains touchent le dessous de la glace, 1 bloc au-dessus de lui),
            // le visage tourné comme vous : en regardant vos pieds, vous le voyez à l'endroit.
            this.glide(new Vec3(target.getX(), this.iceY - 1.0, target.getZ()), 0.16, false);
            this.setYRot(target.getYRot());
            this.setYBodyRot(target.getYRot());
            this.setYHeadRot(target.getYRot());
            int t = this.stageTicks;
            if (t == 30) {
                this.setAnim(KNOCK);
            }
            if (t == 40 || t == 64 || t == 88) {
                Scenes.sound(target, ModSounds.ICE_KNOCK, Vec3.atCenterOf(under), 1.5F, 0.9F + this.random.nextFloat() * 0.15F);
                ModNetwork.scare(target, "shake", 6, 0.35F);
            } else if (t == 105) {
                this.setAnim(PRESS);
                this.playToViewers(ModSounds.GELE_MOAN, 1.2F, 0.9F, 24);
            } else if (t == 125 || t == 148 || t == 168) {
                this.crack(target, under, t == 125 ? 3 : t == 148 ? 6 : 9);
            } else if (t >= 186 && onIce) {
                this.breakIce(target, under);
                this.showToAll();
                this.setStage(1);
                this.entityData.set(DATA_FLAT, false);
                this.setAnim(PULL);
                this.screamer(target, "gele", 0.0F);
            }
            return;
        }
        // Des mains vous tirent vers le fond.
        this.setPos(target.getX(), target.getY() - 1.9, target.getZ());
        this.lookAt(target);
        target.setDeltaMovement(target.getDeltaMovement().x * 0.3, -0.3, target.getDeltaMovement().z * 0.3);
        target.hurtMarked = true;
        target.setAirSupply(Math.max(-10, target.getAirSupply() - 5));
        if (this.stageTicks % 12 == 0) {
            ModNetwork.scare(target, "shake", 10, 0.8F);
            Scenes.sound(target, ModSounds.GELE_MOAN, target.position(), 0.9F, 0.7F);
        }
        if (this.stageTicks >= 60) {
            target.hurt(this.damageSources().drown(), 4.0F);
            this.vanish();
        }
    }

    private int crackId(int i) {
        return -(this.getId() * 16 + i) - 1;
    }

    private void crack(ServerPlayer target, BlockPos under, int progress) {
        if (!isIce(this.level().getBlockState(under)) || !(this.level() instanceof ServerLevel sl)) {
            return;
        }
        if (this.crackPos != null && !this.crackPos.equals(under)) {
            this.clearCracks();
        }
        this.crackPos = under.immutable();
        int i = 0;
        for (BlockPos p : BlockPos.betweenClosed(under.offset(-1, 0, -1), under.offset(1, 0, 1))) {
            int ring = Math.abs(p.getX() - under.getX()) + Math.abs(p.getZ() - under.getZ());
            int stage = progress - ring * 3;
            if (isIce(sl.getBlockState(p)) && stage > 0) {
                sl.destroyBlockProgress(this.crackId(ring == 0 ? 0 : 1 + i), p.immutable(), stage);
            }
            if (ring > 0) {
                i++;
            }
        }
        Scenes.sound(target, ModSounds.ICE_CRACK, Vec3.atCenterOf(under), 1.0F + progress * 0.08F, 1.1F - progress * 0.03F);
        ModNetwork.scare(target, "shake", 8, 0.25F + progress * 0.05F);
    }

    private void clearCracks() {
        if (this.crackPos == null || !(this.level() instanceof ServerLevel sl)) {
            return;
        }
        int i = 0;
        for (BlockPos p : BlockPos.betweenClosed(this.crackPos.offset(-1, 0, -1), this.crackPos.offset(1, 0, 1))) {
            boolean center = p.getX() == this.crackPos.getX() && p.getZ() == this.crackPos.getZ();
            sl.destroyBlockProgress(this.crackId(center ? 0 : 1 + i), p.immutable(), -1);
            if (!center) {
                i++;
            }
        }
        this.crackPos = null;
    }

    private void breakIce(ServerPlayer target, BlockPos under) {
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        this.clearCracks();
        for (BlockPos pos : BlockPos.betweenClosed(under.offset(-1, 0, -1), under.offset(1, 0, 1))) {
            BlockState state = level.getBlockState(pos);
            if (isIce(state)) {
                level.levelEvent(2001, pos, Block.getId(state));
                level.setBlock(pos, Blocks.WATER.defaultBlockState(), 3);
            }
        }
        Scenes.sound(target, ModSounds.ICE_CRACK, target.position(), 2.0F, 0.7F);
        Scenes.sound(target, SoundEvents.PLAYER_SPLASH_HIGH_SPEED, target.position(), 1.0F, 0.9F);
        ModNetwork.scare(target, "shake", 25, 1.2F);
        ModNetwork.scare(target, "heartbeat", 200, 1.0F);
    }

    @Override
    public void remove(RemovalReason reason) {
        this.clearCracks();
        super.remove(reason);
    }

    @Override
    protected RawAnimation animation(int anim, AnimationState<ScareMob> state) {
        return switch (anim) {
            case KNOCK -> A_KNOCK;
            case PRESS -> A_PRESS;
            case PULL -> A_PULL;
            default -> A_SWIM;
        };
    }
}
