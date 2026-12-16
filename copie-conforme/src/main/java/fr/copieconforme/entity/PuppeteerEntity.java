package fr.copieconforme.entity;

import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.RawAnimation;

import java.util.Optional;
import java.util.UUID;

/**
 * Le Marionnettiste. Il se tient derrière vous, les doigts levés : des fils partent de ses doigts jusqu'à votre
 * tête, et votre caméra se tourne toute seule vers lui. Quand vous le voyez enfin, sa tête se casse sur le côté,
 * sa mâchoire de pantin tombe… et il se jette sur vous.
 */
public class PuppeteerEntity extends ScareMob {
    public static final int IDLE = 0;
    public static final int PULL = 1;
    public static final int REVEAL = 2;
    public static final int LUNGE = 3;
    public static final int BOW = 4;
    public static final double HEAD = 2.3;

    /** À qui sont attachés les fils (le client les dessine jusqu'à sa tête). */
    private static final EntityDataAccessor<Optional<UUID>> DATA_STRINGS = SynchedEntityData.defineId(PuppeteerEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final RawAnimation A_IDLE = RawAnimation.begin().thenLoop("animation.marionnettiste.idle");
    private static final RawAnimation A_PULL = RawAnimation.begin().thenLoop("animation.marionnettiste.pull");
    private static final RawAnimation A_REVEAL = RawAnimation.begin().thenPlayAndHold("animation.marionnettiste.reveal");
    private static final RawAnimation A_LUNGE = RawAnimation.begin().thenPlayAndHold("animation.marionnettiste.lunge");
    private static final RawAnimation A_BOW = RawAnimation.begin().thenPlayAndHold("animation.marionnettiste.bow");

    private int seenTicks;

    public PuppeteerEntity(EntityType<? extends PuppeteerEntity> type, Level level) {
        super(type, level);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_STRINGS, Optional.empty());
    }

    public Optional<UUID> getStringTarget() {
        return this.entityData.get(DATA_STRINGS);
    }

    @Override
    public void setup(ServerPlayer target, boolean onlyTarget, int lifetime) {
        super.setup(target, onlyTarget, lifetime);
        this.setNoGravity(true);
        this.entityData.set(DATA_STRINGS, Optional.of(target.getUUID()));
        this.setAnim(PULL);
    }

    @Override
    protected void tickScene(ServerPlayer target) {
        this.getNavigation().stop();
        this.lookAt(target);
        switch (this.stage) {
            case 0 -> {
                if (this.stageTicks == 2) {
                    ModNetwork.scare(target, "lookat", 170, 2.4F, this.getId() + ":" + HEAD);
                    ModNetwork.scare(target, "heartbeat", 200, 1.0F);
                    this.playToViewers(ModSounds.PUPPET_CREAK, 1.0F, 1.0F, 24);
                }
                if (this.stageTicks % 40 == 20) {
                    this.playToViewers(ModSounds.PUPPET_CREAK, 0.7F, 0.8F + this.random.nextFloat() * 0.3F, 24);
                }
                if (this.seenAt(target, HEAD, 0.9) && ++this.seenTicks >= 12) {
                    this.setStage(1);
                    this.setAnim(REVEAL);
                    Scenes.sound(target, ModSounds.STING, target.position(), 1.0F, 0.9F);
                    this.playToViewers(ModSounds.PUPPET_LAUGH, 1.3F, 1.0F, 24);
                    ModNetwork.scare(target, "shake", 18, 0.8F);
                } else if (this.stageTicks > 240) {
                    this.release(target);
                    this.vanish();
                }
            }
            case 1 -> {
                if (this.stageTicks >= 30) {
                    this.setStage(2);
                    this.setAnim(LUNGE);
                    this.showToAll();
                    this.entityData.set(DATA_STRINGS, Optional.empty());
                    this.release(target);
                    this.screamer(target, "marionnettiste", 4.0F);
                }
            }
            default -> {
                if (this.stageTicks > 12) {
                    this.vanish();
                }
            }
        }
    }

    private void release(ServerPlayer target) {
        ModNetwork.scare(target, "lookat", 0, 0.0F, "");
    }

    @Override
    protected RawAnimation animation(int anim, AnimationState<ScareMob> state) {
        return switch (anim) {
            case PULL -> A_PULL;
            case REVEAL -> A_REVEAL;
            case LUNGE -> A_LUNGE;
            case BOW -> A_BOW;
            default -> A_IDLE;
        };
    }

    @Override
    protected boolean snaps(int anim) {
        return anim == REVEAL || anim == LUNGE;
    }
}
