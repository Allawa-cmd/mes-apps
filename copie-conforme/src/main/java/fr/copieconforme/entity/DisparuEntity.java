package fr.copieconforme.entity;

import fr.copieconforme.haunt.Director;
import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.control.BodyRotationControl;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.RawAnimation;

import javax.annotation.Nullable;

/**
 * Le Disparu : la copie ratée de Leo. La nuit, il frappe à votre porte avec la voix de Leo et supplie qu'on lui
 * ouvre. Ouvrez : il est là, dos tourné, et sa tête se retourne à l'envers… puis son cou s'étire. Ou bien il
 * n'y a personne — il est déjà dans la maison, derrière vous.
 */
public class DisparuEntity extends ScareMob {
    public static final int IDLE = 0;
    public static final int WALK = 1;
    public static final int RUN = 2;
    public static final int STRETCH = 3;
    public static final int ATTACK = 4;

    public enum Role { DOOR, DOOR_TWIST, INSIDE }

    private static final EntityDataAccessor<Boolean> DATA_REVEALED = SynchedEntityData.defineId(DisparuEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> DATA_FREEZE_BODY = SynchedEntityData.defineId(DisparuEntity.class, EntityDataSerializers.BOOLEAN);
    private static final RawAnimation A_IDLE = RawAnimation.begin().thenLoop("animation.disparu.idle");
    private static final RawAnimation A_WALK = RawAnimation.begin().thenLoop("animation.disparu.walk");
    private static final RawAnimation A_RUN = RawAnimation.begin().thenLoop("animation.disparu.run");
    private static final RawAnimation A_STRETCH = RawAnimation.begin().thenPlayAndHold("animation.disparu.stretch");
    private static final RawAnimation A_ATTACK = RawAnimation.begin().thenPlayAndHold("animation.disparu.attack");

    private Role role = Role.DOOR;
    @Nullable
    private BlockPos door;
    private int seenTicks;

    public DisparuEntity(EntityType<? extends DisparuEntity> type, Level level) {
        super(type, level);
        if (this.getNavigation() instanceof GroundPathNavigation nav) {
            nav.setCanOpenDoors(true);
            nav.setCanPassDoors(true);
        }
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_REVEALED, false);
        builder.define(DATA_FREEZE_BODY, false);
    }

    @Override
    protected BodyRotationControl createBodyControl() {
        return new BodyRotationControl(this) {
            @Override
            public void clientTick() {
                if (!DisparuEntity.this.entityData.get(DATA_FREEZE_BODY)) {
                    super.clientTick();
                }
            }
        };
    }

    /** Encore déguisé en Leo (le rendu dessine un joueur), ou sous sa vraie forme. */
    public boolean isRevealed() {
        return this.entityData.get(DATA_REVEALED);
    }

    /** Côté client (screamer en 3D) : directement sous sa vraie forme. */
    public void forceReveal() {
        this.entityData.set(DATA_REVEALED, true);
    }

    public void setRole(Role role, @Nullable BlockPos door) {
        this.role = role;
        this.door = door != null ? door.immutable() : null;
        this.entityData.set(DATA_FREEZE_BODY, role == Role.DOOR_TWIST);
    }

    private void reveal(ServerPlayer target) {
        this.showToAll();
        this.entityData.set(DATA_FREEZE_BODY, false);
        this.entityData.set(DATA_REVEALED, true);
        this.setAnim(STRETCH);
        this.playToViewers(ModSounds.DISPARU_NECK, 1.4F, 1.0F, 32);
        Scenes.sound(target, ModSounds.STING, target.position(), 1.0F, 1.0F);
        ModNetwork.scare(target, "shake", 16, 0.8F);
    }

    @Override
    protected void tickScene(ServerPlayer target) {
        switch (this.role) {
            case DOOR, DOOR_TWIST -> this.tickDoor(target);
            case INSIDE -> this.tickInside(target);
        }
    }

    /** Il frappe et supplie derrière la porte ; si on ouvre… */
    private void tickDoor(ServerPlayer target) {
        if (this.stage == 0) {
            this.getNavigation().stop();
            BlockState state = this.door != null ? this.level().getBlockState(this.door) : Blocks.AIR.defaultBlockState();
            if (this.door == null || !(state.getBlock() instanceof DoorBlock)) {
                this.discard();
                return;
            }
            Vec3 doorFoot = Vec3.atBottomCenterOf(this.door);
            Vec3 voice = doorFoot.add(this.position().subtract(doorFoot).multiply(0.5, 0, 0.5)).add(0, 1.4, 0);
            if (state.getValue(DoorBlock.OPEN)) {
                if (this.role == Role.DOOR) {
                    // Personne. Il est déjà dedans.
                    if (this.level() instanceof ServerLevel level) {
                        Director.schedule(level.getServer(), 25, () -> Scenes.leoInside(level, target));
                    }
                    this.discard();
                } else {
                    this.setStage(1);
                    ModNetwork.scare(target, "heartbeat", 160, 1.0F);
                    this.playToViewers(ModSounds.DISPARU_NECK, 0.6F, 1.4F, 16);
                }
                return;
            }
            if (this.role == Role.DOOR_TWIST) {
                this.setYHeadRot(this.yBodyRot);
            } else {
                this.getLookControl().setLookAt(Vec3.atCenterOf(this.door));
            }
            int t = this.stageTicks;
            if (t == 2) {
                Scenes.sound(target, ModSounds.KNOCK, voice, 1.2F, 1.0F);
            } else if (t == 55) {
                Scenes.sound(target, Scenes.leoLine(target, "open"), voice, 1.3F, 1.0F);
            } else if (t == 135) {
                Scenes.sound(target, ModSounds.KNOCK, voice, 1.5F, 1.05F);
            } else if (t == 175) {
                Scenes.sound(target, Scenes.leoLine(target, "coming"), voice, 1.5F, 1.0F);
            } else if (t == 200 || t == 214) {
                Scenes.sound(target, ModSounds.KNOCK, voice, 1.7F, 1.25F);
            } else if (t == 320) {
                Scenes.sound(target, Scenes.leoLine(target, "beg"), voice, 1.1F, 0.97F);
            } else if (t > 460) {
                this.discard();
            }
            return;
        }
        this.tickRevealed(target, 36);
    }

    /** « Merci quand même. » Il est derrière vous ; regardez-le et il se révèle. */
    private void tickInside(ServerPlayer target) {
        if (this.stage == 0) {
            this.getNavigation().stop();
            this.lookAt(target);
            if (this.stageTicks == 4) {
                Scenes.sound(target, Scenes.leoLine(target, "thanks"), this.position().add(0, 1.6, 0), 0.9F, 1.0F);
            }
            if (this.seenAt(target, 1.6, 0.9) && this.stageTicks > 6 && ++this.seenTicks >= 8) {
                this.setStage(1);
            } else if (this.stageTicks > 300) {
                this.vanish();
            }
            return;
        }
        this.tickRevealed(target, 1);
    }

    /** Commun : la tête se retourne (en Leo), il se révèle, le cou s'étire, il fonce et frappe. */
    private void tickRevealed(ServerPlayer target, int turnTicks) {
        double dist = this.distanceTo(target);
        switch (this.stage) {
            case 1 -> {
                this.getNavigation().stop();
                // La tête de « Leo » se retourne lentement, à l'envers.
                this.getLookControl().setLookAt(target.getX(), target.getEyeY(), target.getZ(), 6.0F, 30.0F);
                if (this.stageTicks >= turnTicks) {
                    this.reveal(target);
                    this.setStage(2);
                }
            }
            case 2 -> {
                this.getNavigation().stop();
                this.lookAt(target);
                if (this.stageTicks >= 30) {
                    this.setStage(3);
                    this.setAnim(RUN);
                    this.playToViewers(ModSounds.DISPARU_SCREAM, 1.5F, 1.0F, 32);
                }
            }
            case 3 -> {
                this.lookAt(target);
                if (this.stageTicks % 5 == 1) {
                    this.getNavigation().moveTo(target, 1.35);
                }
                if (dist < 2.0 || this.stageTicks > 200) {
                    this.getNavigation().stop();
                    this.setStage(4);
                    this.setAnim(ATTACK);
                    this.faceTowards(target.position());
                    this.screamer(target, "disparu", 6.0F);
                }
            }
            default -> {
                if (this.stageTicks > 12) {
                    this.vanish();
                }
            }
        }
    }

    @Override
    protected void onPlayerHit(ServerPlayer player) {
        if (!this.isRevealed() && this.getScareTarget() == player) {
            this.setStage(1);
            this.reveal(player);
            this.setStage(2);
            return;
        }
        super.onPlayerHit(player);
    }

    @Override
    protected RawAnimation animation(int anim, AnimationState<ScareMob> state) {
        return switch (anim) {
            case RUN -> A_RUN;
            case STRETCH -> A_STRETCH;
            case ATTACK -> A_ATTACK;
            default -> state.isMoving() ? A_WALK : A_IDLE;
        };
    }

    @Override
    protected boolean snaps(int anim) {
        return anim == STRETCH || anim == ATTACK;
    }
}
