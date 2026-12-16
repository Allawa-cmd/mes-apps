package fr.copieconforme.entity;

import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.RawAnimation;

import javax.annotation.Nullable;

/**
 * L'Affamé. Il surgit du noir et vous court dessus ; il vous attrape, vous soulève jusqu'à sa tête — votre caméra
 * ne peut pas se détourner — et sa mâchoire se décroche jusqu'à sa poitrine. Puis il vous jette.
 * La lumière forte l'arrête : il hurle au bord et s'en va.
 */
public class AffameEntity extends ScareMob {
    public static final int IDLE = 0;
    public static final int RUN = 1;
    public static final int GRAB = 2;
    public static final int THROW = 3;
    /** Hauteur de ses yeux quand il tient quelqu'un (tête penchée). */
    public static final double GRAB_EYES = 2.17;
    private static final int REPEL_LIGHT = 11;

    private static final RawAnimation A_IDLE = RawAnimation.begin().thenLoop("animation.affame.idle");
    private static final RawAnimation A_RUN = RawAnimation.begin().thenLoop("animation.affame.run");
    private static final RawAnimation A_GRAB = RawAnimation.begin().thenPlayAndHold("animation.affame.grab");
    private static final RawAnimation A_THROW = RawAnimation.begin().thenPlayAndHold("animation.affame.throw");

    @Nullable
    private Vec3 holdDir;
    private boolean grabNow;

    public AffameEntity(EntityType<? extends AffameEntity> type, Level level) {
        super(type, level);
    }

    /** Pour filmer : il attrape tout de suite au lieu de courir d'abord. */
    public void grabImmediately() {
        this.grabNow = true;
    }

    @Override
    protected void tickScene(ServerPlayer target) {
        double dist = this.distanceTo(target);
        switch (this.stage) {
            case 0 -> {
                if (this.grabNow) {
                    this.startGrab(target);
                    return;
                }
                if (this.stageTicks == 1) {
                    this.setAnim(RUN);
                    this.playToViewers(ModSounds.AFFAME_ROAR, 2.2F, 1.0F, 64);
                    ModNetwork.scare(target, "heartbeat", 300, 1.0F);
                }
                this.lookAt(target);
                if (dist < 1.9) {
                    this.startGrab(target);
                    return;
                }
                Vec3 to = target.position().subtract(this.position());
                BlockPos ahead = BlockPos.containing(this.position().add(to.normalize().scale(1.5)));
                if (this.level().getBrightness(LightLayer.BLOCK, ahead) >= REPEL_LIGHT
                        || this.level().getBrightness(LightLayer.BLOCK, target.blockPosition()) >= REPEL_LIGHT && dist < 8) {
                    // La lumière l'arrête net : il hurle et repart dans le noir.
                    this.getNavigation().stop();
                    this.setAnim(IDLE);
                    this.playToViewers(ModSounds.AFFAME_ROAR, 1.6F, 1.3F, 48);
                    this.setStage(9);
                    return;
                }
                if (this.stageTicks % 4 == 1) {
                    this.getNavigation().moveTo(target, 1.5);
                }
                if (this.stageTicks % 60 == 30) {
                    this.playToViewers(ModSounds.BREATH, 1.2F, 0.6F, 24);
                }
                if (this.stageTicks > 600) {
                    this.vanish();
                }
            }
            case 1 -> this.tickGrab(target);
            case 2 -> {
                if (this.stageTicks > 14) {
                    this.vanish();
                }
            }
            default -> {
                this.getNavigation().stop();
                if (this.stageTicks > 30) {
                    this.vanish();
                }
            }
        }
    }

    private void startGrab(ServerPlayer target) {
        this.getNavigation().stop();
        Vec3 dir = target.position().subtract(this.position()).multiply(1, 0, 1);
        this.holdDir = dir.lengthSqr() < 1.0E-4 ? new Vec3(0, 0, 1) : dir.normalize();
        this.setStage(1);
        this.setAnim(GRAB);
        ModNetwork.scare(target, "lookat", 58, 0.0F, this.getId() + ":" + GRAB_EYES);
        ModNetwork.scare(target, "heartbeat", 120, 1.0F);
        this.playToViewers(ModSounds.AFFAME_JAW, 1.3F, 0.9F, 32);
    }

    private void tickGrab(ServerPlayer target) {
        this.getNavigation().stop();
        Vec3 dir = this.holdDir != null ? this.holdDir : new Vec3(0, 0, 1);
        float yaw = (float) (Mth.atan2(dir.z, dir.x) * Mth.RAD_TO_DEG) - 90.0F;
        this.setYRot(yaw);
        this.setYBodyRot(yaw);
        this.setYHeadRot(yaw);
        double lift = Math.min(1.0, this.stageTicks / 12.0);
        if (this.stageTicks < 50) {
            // Vos yeux à hauteur des siens, à un bras de sa gueule.
            Vec3 hold = this.position().add(dir.scale(1.3)).add(0, (GRAB_EYES - 1.62 - 0.1) * lift, 0);
            PlayerGrip.hold(target, hold);
        }
        if (this.stageTicks == 8 || this.stageTicks == 18 || this.stageTicks == 30) {
            this.playToViewers(ModSounds.AFFAME_JAW, 1.2F, 0.8F + this.stageTicks * 0.01F, 24);
            ModNetwork.scare(target, "shake", 10, 0.6F + this.stageTicks * 0.02F);
        }
        if (this.stageTicks == 42) {
            this.screamer(target, "affame", 0.0F);
        }
        if (this.stageTicks == 50) {
            this.setAnim(THROW);
            PlayerGrip.toss(target, dir, 6.0F, this.damageSources().mobAttack(this));
            ModNetwork.scare(target, "lookat", 0, 0.0F, "");
            Scenes.sound(target, ModSounds.AFFAME_ROAR, this.position(), 1.4F, 1.2F);
            this.setStage(2);
        }
    }

    @Override
    protected RawAnimation animation(int anim, AnimationState<ScareMob> state) {
        return switch (anim) {
            case RUN -> A_RUN;
            case GRAB -> A_GRAB;
            case THROW -> A_THROW;
            default -> A_IDLE;
        };
    }

    @Override
    protected boolean snaps(int anim) {
        return anim == GRAB || anim == THROW;
    }
}
