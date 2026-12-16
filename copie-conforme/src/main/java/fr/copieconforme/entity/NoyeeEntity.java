package fr.copieconforme.entity;

import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.RawAnimation;

/**
 * La Noyée, au fond du puits. Fixez l'eau trop longtemps : ses cheveux s'écartent, elle remonte en grimpant
 * aux parois, rampe vers vous comme une araignée et vous saute au visage.
 */
public class NoyeeEntity extends ScareMob {
    public static final int FLOAT = 0;
    public static final int CLIMB = 1;
    public static final int CRAWL = 2;
    public static final int REVEAL = 3;
    public static final int LUNGE = 4;
    /** Hauteur de ses yeux (tête renversée entre ses épaules, en pont). */
    public static final double EYES = 0.53;

    private static final RawAnimation A_FLOAT = RawAnimation.begin().thenLoop("animation.noyee.float");
    private static final RawAnimation A_CLIMB = RawAnimation.begin().thenLoop("animation.noyee.climb");
    private static final RawAnimation A_CRAWL = RawAnimation.begin().thenLoop("animation.noyee.crawl");
    private static final RawAnimation A_REVEAL = RawAnimation.begin().thenPlayAndHold("animation.noyee.reveal");
    private static final RawAnimation A_LUNGE = RawAnimation.begin().thenPlayAndHold("animation.noyee.lunge");

    private double surfaceY;
    private int seenTicks;
    private int unseenTicks;

    public NoyeeEntity(EntityType<? extends NoyeeEntity> type, Level level) {
        super(type, level);
    }

    public void setSurface(double y) {
        this.surfaceY = y;
        this.noPhysics = true;
        this.setNoGravity(true);
    }

    @Override
    protected void tickScene(ServerPlayer target) {
        this.noPhysics = true;
        this.setNoGravity(true);
        this.setDeltaMovement(Vec3.ZERO);
        this.getNavigation().stop();
        double dist = this.distanceTo(target);
        switch (this.stage) {
            case 0 -> {
                // Sous l'eau : elle vous regarde regarder.
                this.lookAt(target);
                BlockPos gaze = target.getXRot() > 25.0F ? Scenes.wellUnderLook((ServerLevel) this.level(), target) : null;
                boolean watched = target.getXRot() > 25.0F && (this.seenAt(target, EYES, 0.9)
                        || (gaze != null && gaze.distToCenterSqr(this.getX(), gaze.getY() + 0.5, this.getZ()) < 4.5));
                this.seenTicks = watched ? this.seenTicks + 1 : this.seenTicks;
                this.unseenTicks = watched ? 0 : this.unseenTicks + 1;
                if (this.stageTicks % 30 == 0 && this.level() instanceof ServerLevel level) {
                    level.sendParticles(target, ParticleTypes.BUBBLE, true, this.getX(), this.surfaceY - 0.5, this.getZ(), 4, 0.2, 0.2, 0.2, 0.02);
                }
                if (this.stageTicks > 15 && this.unseenTicks > 40) {
                    this.discard();
                    return;
                }
                if (this.seenTicks == 36) {
                    this.setAnim(REVEAL);
                    this.playToViewers(ModSounds.NOYEE_GURGLE, 1.2F, 1.0F, 24);
                    ModNetwork.scare(target, "heartbeat", 160, 1.0F);
                }
                if (this.seenTicks >= 64) {
                    this.setStage(1);
                    this.setAnim(CLIMB);
                    this.playToViewers(ModSounds.WELL_CLIMB, 1.4F, 1.0F, 24);
                    ModNetwork.scare(target, "shake", 14, 0.6F);
                }
            }
            case 1 -> {
                // Elle grimpe aux parois.
                this.lookAt(target);
                if (this.getY() < this.surfaceY + 0.2) {
                    this.setPos(this.getX(), this.getY() + 0.24, this.getZ());
                    if (Math.abs(this.getY() + EYES - this.surfaceY) < 0.25 && this.level() instanceof ServerLevel level) {
                        level.sendParticles(ParticleTypes.SPLASH, this.getX(), this.surfaceY + 0.1, this.getZ(), 30, 0.4, 0.1, 0.4, 0.1);
                        Scenes.sound(target, SoundEvents.PLAYER_SPLASH, this.position(), 1.0F, 0.8F);
                    }
                } else {
                    this.setStage(2);
                    this.setAnim(CRAWL);
                    this.showToAll();
                    this.playToViewers(ModSounds.NOYEE_CRAWL, 1.3F, 1.0F, 24);
                }
            }
            case 2 -> {
                // Elle rampe vers vous, vite.
                this.glide(target.position(), 0.36, true);
                this.lookAt(target);
                if (this.stageTicks % 14 == 0) {
                    this.playToViewers(ModSounds.NOYEE_CRAWL, 1.0F, 0.9F + this.random.nextFloat() * 0.2F, 24);
                }
                if (dist < 2.2 || this.stageTicks > 80) {
                    this.setStage(3);
                    this.setAnim(LUNGE);
                    this.faceTowards(target.position());
                    this.screamer(target, "noyee", 6.0F);
                }
            }
            default -> {
                if (this.stageTicks > 10) {
                    this.vanish();
                }
            }
        }
    }

    @Override
    protected RawAnimation animation(int anim, AnimationState<ScareMob> state) {
        return switch (anim) {
            case CLIMB -> A_CLIMB;
            case CRAWL -> A_CRAWL;
            case REVEAL -> A_REVEAL;
            case LUNGE -> A_LUNGE;
            default -> A_FLOAT;
        };
    }

    @Override
    protected boolean snaps(int anim) {
        return anim == LUNGE || anim == REVEAL;
    }
}
