package fr.copieconforme.entity;

import fr.copieconforme.haunt.Director;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.EnumSet;

/**
 * Copie ratée (vache, cochon ou villageois mal copiés). Presque inoffensive :
 * elle vous fixe, s'approche quand vous ne regardez pas et prévient l'Imitateur.
 * Frappée, elle hurle et disparaît.
 */
public class FailedCopyEntity extends PathfinderMob {
    private int life;
    private int alertCooldown = 100;

    public FailedCopyEntity(EntityType<? extends FailedCopyEntity> type, Level level) {
        super(type, level);
        this.xpReward = 0;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 8.0)
                .add(Attributes.MOVEMENT_SPEED, 0.22)
                .add(Attributes.FOLLOW_RANGE, 40.0);
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new UncannyGoal(this));
        this.goalSelector.addGoal(6, new WaterAvoidingRandomStrollGoal(this, 0.5));
    }

    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        if (++this.life > 6000) {
            this.discard();
            return;
        }
        if (--this.alertCooldown <= 0) {
            this.alertCooldown = 200;
            Player p = this.level().getNearestPlayer(this, 20.0);
            if (p instanceof ServerPlayer sp && !sp.isSpectator() && this.hasLineOfSight(sp)) {
                Director.alert(sp);
            }
        }
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        // Frappée par un joueur (ou une de ses flèches) : elle hurle et disparaît. Le reste, c'est des dégâts normaux.
        if (!this.level().isClientSide && source.getEntity() instanceof Player) {
            this.screamAndVanish();
            return true;
        }
        return super.hurt(source, amount);
    }

    public void screamAndVanish() {
        if (this.isRemoved() || !(this.level() instanceof ServerLevel level)) {
            return;
        }
        level.playSound(null, this.getX(), this.getY(), this.getZ(), ModSounds.FAILED_SCREAM.get(), SoundSource.HOSTILE,
                1.2F, 0.9F + this.random.nextFloat() * 0.2F);
        level.sendParticles(ParticleTypes.LARGE_SMOKE, this.getX(), this.getY() + this.getBbHeight() / 2, this.getZ(),
                14, 0.3, 0.4, 0.3, 0.02);
        this.discard();
    }

    @Nullable
    @Override
    protected SoundEvent getAmbientSound() {
        EntityType<?> type = this.getType();
        if (type == ModEntities.FAILED_PIG.get()) {
            return SoundEvents.PIG_AMBIENT;
        }
        if (type == ModEntities.FAILED_VILLAGER.get()) {
            return SoundEvents.VILLAGER_AMBIENT;
        }
        return SoundEvents.COW_AMBIENT;
    }

    @Override
    public float getVoicePitch() {
        return 0.45F + this.random.nextFloat() * 0.1F;
    }

    @Override
    public int getAmbientSoundInterval() {
        return 300;
    }

    @Nullable
    @Override
    protected SoundEvent getHurtSound(DamageSource source) {
        return null;
    }

    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    public boolean removeWhenFarAway(double distanceToClosestPlayer) {
        return true;
    }

    /** Fixe le joueur le plus proche ; s'approche seulement quand il ne regarde pas. */
    static class UncannyGoal extends Goal {
        private final PathfinderMob mob;
        @Nullable
        private Player player;
        private int repath;

        UncannyGoal(PathfinderMob mob) {
            this.mob = mob;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            this.player = this.mob.level().getNearestPlayer(this.mob, 32.0);
            return this.player != null && !this.player.isSpectator();
        }

        @Override
        public boolean canContinueToUse() {
            return this.player != null && this.player.isAlive() && !this.player.isSpectator() && this.mob.distanceToSqr(this.player) < 36 * 36;
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void stop() {
            this.player = null;
            this.mob.getNavigation().stop();
        }

        @Override
        public void tick() {
            if (this.player == null) {
                return;
            }
            this.mob.getLookControl().setLookAt(this.player, 90.0F, 90.0F);
            double dist = this.mob.distanceTo(this.player);
            if (this.isWatched() || dist < 5.0) {
                this.mob.getNavigation().stop();
            } else if (--this.repath <= 0) {
                this.repath = 10;
                this.mob.getNavigation().moveTo(this.player, 0.9);
            }
        }

        private boolean isWatched() {
            Vec3 look = this.player.getViewVector(1.0F).normalize();
            Vec3 to = this.mob.position().add(0, this.mob.getBbHeight() / 2, 0).subtract(this.player.getEyePosition()).normalize();
            return look.dot(to) > 0.8 && this.player.hasLineOfSight(this.mob);
        }
    }
}
