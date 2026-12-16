package fr.copieconforme.boss;

import fr.copieconforme.entity.FailedCopyEntity;
import fr.copieconforme.entity.PlayerGrip;
import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.List;

/**
 * La Mère des copies : une masse de chair couverte des visages des joueurs copiés.
 * Phase 1 : elle « accouche » de copies ratées et écrase ce qui s'approche.
 * Phase 2 : ses tentacules attrapent un joueur et le traînent jusqu'à sa gueule (les autres le voient).
 * Phase 3 : elle hurle, la salle devient noire, elle disparaît et imite vos voix : seule la Lanterne la montre
 * (et la rend vulnérable).
 */
public class MereBoss extends HorrorBoss {
    private static final String[] ANIMS = {"idle", "spawn", "grab", "pull", "slam", "scream", "hurt", "death"};
    private static final boolean[] LOOPS = {true, false, false, false, false, false, false, false};
    private static final int A_SPAWN = 1;
    private static final int A_GRAB = 2;
    private static final int A_SLAM = 3;
    private static final int A_SCREAM = 4;
    public static final double EYES = 1.75;

    @Nullable
    private ServerPlayer victim;
    @Nullable
    private Vec3 seizedAt;
    private int lit;

    public MereBoss(EntityType<? extends MereBoss> type, Level level) {
        super(type, level, "mere", ANIMS, LOOPS, BossEvent.BossBarColor.RED);
    }

    @Override
    protected int idleAnim() {
        return 0;
    }

    @Override
    protected int deathAnim() {
        return 7;
    }

    /** La Lanterne de vérité la montre et la rend vulnérable un instant. */
    public void onLantern() {
        this.lit = 60;
    }

    @Override
    protected void onPhase(int newPhase, List<ServerPlayer> players) {
        if (newPhase == 3) {
            this.startAttack(A_SCREAM, 5);
            this.soundAll(ModSounds.STORY_CHORUS, 2.0F, 0.7F);
            this.shakeAll(40, 1.2F);
            for (ServerPlayer p : players) {
                ModNetwork.scare(p, "heartbeat", 400, 1.0F);
            }
        } else {
            this.soundAll(ModSounds.BOSS_LAUGH, 1.8F, 0.6F);
        }
    }

    @Override
    protected void tickFight(List<ServerPlayer> players) {
        this.getNavigation().stop();
        if (this.lit > 0) {
            this.lit--;
        }
        boolean hidden = this.phase == 3 && this.lit == 0 && this.attack != A_SCREAM;
        this.setInvisible(hidden);
        ServerPlayer near = this.nearest(players);
        if (near != null && this.attack != A_GRAB) {
            this.face(near.position());
        }
        if (this.phase == 3 && this.tickCount % 40 == 0) {
            for (ServerPlayer p : players) {
                p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 70, 0, false, false));
            }
        }
        if (this.phase == 3 && this.tickCount % 110 == 0 && !players.isEmpty()) {
            // Elle prend vos voix : un appel, juste derrière quelqu'un.
            ServerPlayer p = players.get(this.random.nextInt(players.size()));
            Vec3 behind = p.position().subtract(p.getViewVector(1.0F).multiply(2.5, 0, 2.5)).add(0, 1.6, 0);
            Scenes.sound(p, Scenes.callFor(p), behind, 1.2F, 0.95F);
        }
        switch (this.attack) {
            case 0 -> {
                if (this.cooldown > 0 || near == null) {
                    return;
                }
                if (near.distanceTo(this) < 6.5) {
                    this.startAttack(A_SLAM, 4);
                } else if (this.phase >= 2 && this.random.nextFloat() < 0.55F) {
                    this.victim = players.get(this.random.nextInt(players.size()));
                    this.face(this.victim.position());
                    this.seizedAt = null;
                    this.startAttack(A_GRAB, 2);
                    this.soundAll(ModSounds.AFFAME_JAW, 1.4F, 0.6F);
                } else {
                    this.startAttack(A_SPAWN, 1);
                    this.soundAll(ModSounds.STORY_IMPRINT, 1.5F, 0.6F);
                }
            }
            case A_SPAWN -> {
                if (this.attackTicks == 20 && this.level() instanceof ServerLevel level) {
                    int count = this.phase == 1 ? 2 : 1;
                    for (int i = 0; i < count; i++) {
                        EntityType<FailedCopyEntity> t = switch (this.random.nextInt(3)) {
                            case 0 -> ModEntities.FAILED_COW.get();
                            case 1 -> ModEntities.FAILED_PIG.get();
                            default -> ModEntities.FAILED_VILLAGER.get();
                        };
                        FailedCopyEntity copy = t.create(level);
                        if (copy != null) {
                            Vec3 p = this.position().add(this.forward().scale(3.0)).add((i - 0.5) * 2.5, 0, 0);
                            copy.moveTo(p.x, p.y, p.z, this.getYRot(), 0.0F);
                            level.addFreshEntity(copy);
                        }
                    }
                    this.soundAll(ModSounds.FAILED_SCREAM, 1.6F, 0.7F);
                }
                if (this.attackTicks >= 32) {
                    this.endAttack(this.phase == 1 ? 90 : 70);
                }
            }
            case A_SLAM -> {
                if (this.attackTicks == 13) {
                    this.blast(this.position(), 7.0, 7.0F, 1.5);
                    this.shakeAll(18, 1.0F);
                    this.soundAll(ModSounds.STORY_RUMBLE, 1.5F, 1.2F);
                }
                if (this.attackTicks >= 22) {
                    this.endAttack(45);
                }
            }
            case A_GRAB -> this.tickGrab();
            case A_SCREAM -> {
                if (this.attackTicks >= 30) {
                    this.endAttack(40);
                }
            }
            default -> this.endAttack(40);
        }
    }

    /** Le tentacule jaillit, saisit, et traîne sa prise jusqu'à la gueule. Tout le monde le voit. */
    private void tickGrab() {
        ServerPlayer v = this.victim;
        if (v == null || !v.isAlive() || v.distanceTo(this) > 20) {
            this.endAttack(40);
            return;
        }
        Vec3 maw = this.position().add(this.forward().scale(2.4)).add(0, 0.4, 0);
        if (this.attackTicks == 12) {
            if (v.distanceTo(this) < 9.5 && this.seesAhead(v)) {
                this.seizedAt = v.position();
                this.setInvisible(false);
                ModNetwork.scare(v, "lookat", 70, 0.0F, this.getId() + ":" + EYES);
                ModNetwork.scare(v, "shake", 20, 0.8F);
                this.play(3);
            } else {
                this.endAttack(30);
                return;
            }
        }
        if (this.seizedAt != null && this.attackTicks > 12) {
            float f = Math.min(1.0F, (this.attackTicks - 12) / 45.0F);
            Vec3 at = this.seizedAt.lerp(maw, f * f).add(0, Math.sin(f * Math.PI) * 1.2, 0);
            PlayerGrip.hold(v, at);
        }
        if (this.attackTicks == 60) {
            ModNetwork.scare(v, "jumpscare", 22, 1.0F, "creux");
            PlayerGrip.toss(v, this.forward(), 8.0F, this.damageSources().mobAttack(this));
            ModNetwork.scare(v, "lookat", 0, 0.0F, "");
            this.endAttack(70);
        }
    }

    private boolean seesAhead(ServerPlayer v) {
        Vec3 to = v.position().subtract(this.position()).multiply(1, 0, 1).normalize();
        return to.dot(this.forward()) > 0.2;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (!this.level().isClientSide && this.phase == 3 && this.lit == 0 && !source.is(DamageTypes.GENERIC_KILL)) {
            // Dans le noir, on ne touche que de la chair qui se referme aussitôt.
            return false;
        }
        boolean hit = super.hurt(source, amount);
        if (hit && this.attack == 0 && this.dyingTicks < 0 && this.random.nextFloat() < 0.3F) {
            this.play(6);
        }
        return hit;
    }
}
