package fr.copieconforme.entity;

import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * Base commune des monstres des frayeurs (la Noyée, le Gelé, le Marionnettiste, le Disparu, l'Affamé…) :
 * une apparition courte pour un joueur, invulnérable, jamais sauvegardée, animée par GeckoLib.
 * L'animation jouée est un simple numéro synchronisé, que chaque monstre traduit en animation.
 */
public abstract class ScareMob extends PathfinderMob implements GeoEntity {
    private static final EntityDataAccessor<Integer> DATA_ANIM = SynchedEntityData.defineId(ScareMob.class, EntityDataSerializers.INT);

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    @Nullable
    private SnapController controller;
    @Nullable
    protected UUID targetId;
    protected boolean targetOnly = true;
    protected int life;
    protected int maxLife = 1200;
    protected int stage;
    protected int stageTicks;
    /** Vitrine (tests, tournage) : immobile, joue l'animation demandée, ne disparaît jamais. */
    private boolean display;

    protected ScareMob(EntityType<? extends ScareMob> type, Level level) {
        super(type, level);
        this.xpReward = 0;
    }

    public static AttributeSupplier.Builder createAttributes(double speed) {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 200.0)
                .add(Attributes.MOVEMENT_SPEED, speed)
                .add(Attributes.FOLLOW_RANGE, 64.0)
                .add(Attributes.STEP_HEIGHT, 1.0)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_ANIM, 0);
    }

    public int getAnim() {
        return this.entityData.get(DATA_ANIM);
    }

    public void setAnim(int anim) {
        if (this.entityData.get(DATA_ANIM) != anim) {
            this.entityData.set(DATA_ANIM, anim);
        }
    }

    /** Pour qui joue la scène ; onlyTarget = les autres joueurs ne voient rien. */
    public void setup(ServerPlayer target, boolean onlyTarget, int lifetime) {
        this.targetId = target.getUUID();
        this.targetOnly = onlyTarget;
        this.maxLife = lifetime;
    }

    public void setDisplay(int anim) {
        this.display = true;
        this.setAnim(anim);
    }

    /** Au moment de l'attaque, les autres joueurs voient aussi le monstre (et sa victime). */
    public void showToAll() {
        this.targetOnly = false;
    }

    protected void setStage(int stage) {
        this.stage = stage;
        this.stageTicks = 0;
    }

    @Nullable
    public ServerPlayer getScareTarget() {
        if (this.targetId == null || !(this.level() instanceof ServerLevel level)) {
            return null;
        }
        return level.getPlayerByUUID(this.targetId) instanceof ServerPlayer sp ? sp : null;
    }

    @Override
    public boolean broadcastToPlayer(ServerPlayer player) {
        if (this.targetOnly && this.targetId != null) {
            return player.getUUID().equals(this.targetId) || player.isSpectator();
        }
        return true;
    }

    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        if (this.display) {
            this.getNavigation().stop();
            this.setDeltaMovement(Vec3.ZERO);
            return;
        }
        this.life++;
        this.stageTicks++;
        ServerPlayer target = this.getScareTarget();
        if (target == null || !target.isAlive() || target.isSpectator() || target.level() != this.level() || this.life > this.maxLife) {
            this.onLost();
            return;
        }
        this.tickScene(target);
    }

    /** La scène elle-même, à chaque tick, tant que sa cible est là. */
    protected abstract void tickScene(ServerPlayer target);

    /** La cible est partie (ou la scène a trop duré). */
    protected void onLost() {
        this.vanish();
    }

    // ------------------------------------------------------------------ outils
    protected void lookAt(Entity target) {
        this.getLookControl().setLookAt(target, 180.0F, 180.0F);
    }

    protected void faceTowards(Vec3 pos) {
        float yaw = (float) (Mth.atan2(pos.z - this.getZ(), pos.x - this.getX()) * Mth.RAD_TO_DEG) - 90.0F;
        this.setYRot(yaw);
        this.setYBodyRot(yaw);
        this.setYHeadRot(yaw);
    }

    /** Le joueur regarde-t-il ce point du monstre (hauteur au-dessus de ses pieds, en blocs) ? */
    public boolean seenAt(Player player, double height, double threshold) {
        Vec3 look = player.getViewVector(1.0F).normalize();
        Vec3 to = new Vec3(this.getX() - player.getX(), this.getY() + height - player.getEyeY(), this.getZ() - player.getZ());
        double len = to.length();
        if (len < 0.01) {
            return true;
        }
        return look.dot(to.scale(1.0 / len)) > threshold && player.hasLineOfSight(this);
    }

    /** Se déplace en ligne droite (sans collision) vers un point. */
    protected void glide(Vec3 goal, double speed, boolean turn) {
        Vec3 d = goal.subtract(this.position());
        double len = d.length();
        Vec3 next = len > speed ? this.position().add(d.scale(speed / len)) : goal;
        if (turn && d.horizontalDistanceSqr() > 0.0025) {
            float yaw = (float) (Mth.atan2(d.z, d.x) * Mth.RAD_TO_DEG) - 90.0F;
            this.setYRot(yaw);
            this.setYBodyRot(yaw);
        }
        this.setPos(next.x, next.y, next.z);
    }

    /** Le screamer de ce monstre (image et cri à lui), puis les dégâts. */
    protected void screamer(ServerPlayer target, String variant, float damage) {
        ModNetwork.scare(target, "jumpscare", 22, 1.0F, variant);
        if (damage > 0) {
            target.hurt(this.damageSources().mobAttack(this), damage);
        }
    }

    public void playToViewers(Holder<SoundEvent> sound, float volume, float pitch, double range) {
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        for (ServerPlayer p : level.players()) {
            if (this.targetOnly && !p.getUUID().equals(this.targetId)) {
                continue;
            }
            if (p.distanceToSqr(this) <= range * range) {
                Scenes.sound(p, sound, this.position(), volume, pitch);
            }
        }
    }

    /** Disparaît dans la fumée (seulement pour ceux qui le voient). */
    public void vanish() {
        if (this.isRemoved()) {
            return;
        }
        if (this.level() instanceof ServerLevel level) {
            double h = this.getBbHeight();
            for (ServerPlayer p : level.players()) {
                if ((this.targetOnly && !p.getUUID().equals(this.targetId)) || p.distanceToSqr(this) > 48 * 48) {
                    continue;
                }
                level.sendParticles(p, ParticleTypes.LARGE_SMOKE, true, this.getX(), this.getY() + h / 2, this.getZ(), 20, 0.35, h / 3, 0.35, 0.02);
                level.sendParticles(p, ParticleTypes.SOUL, true, this.getX(), this.getY() + h / 2, this.getZ(), 5, 0.3, h / 4, 0.3, 0.01);
            }
        }
        this.discard();
    }

    // ------------------------------------------------------------------ règles
    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        return !source.is(DamageTypes.GENERIC_KILL) && !source.is(DamageTypes.FELL_OUT_OF_WORLD) && !source.isCreativePlayer();
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (!this.level().isClientSide && source.getEntity() instanceof ServerPlayer player && !source.isCreativePlayer()) {
            this.onPlayerHit(player);
            return false;
        }
        return super.hurt(source, amount);
    }

    /** Un joueur le frappe : par défaut, il hurle et disparaît. */
    protected void onPlayerHit(ServerPlayer player) {
        this.playToViewers(ModSounds.FAILED_SCREAM, 1.0F, 0.7F, 32);
        this.vanish();
    }

    @Override
    public boolean removeWhenFarAway(double distanceToClosestPlayer) {
        return false;
    }

    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    protected void doPush(Entity entity) {
    }

    @Override
    public boolean isAffectedByFluids() {
        return !this.noPhysics;
    }

    @Override
    public boolean canDrownInFluidType(net.neoforged.neoforge.fluids.FluidType type) {
        return false;
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        return this.getBoundingBox().inflate(2.0);
    }

    @Override
    public int getMaxHeadYRot() {
        return 175;
    }

    @Nullable
    @Override
    protected SoundEvent getAmbientSound() {
        return null;
    }

    @Nullable
    @Override
    protected SoundEvent getHurtSound(DamageSource source) {
        return null;
    }

    @Nullable
    @Override
    protected SoundEvent getDeathSound() {
        return null;
    }

    @Override
    protected void playStepSound(BlockPos pos, BlockState state) {
    }

    // ------------------------------------------------------------------ GeckoLib
    /** L'animation à jouer pour ce numéro (state.isMoving() dit s'il marche). */
    protected abstract RawAnimation animation(int anim, AnimationState<ScareMob> state);

    /** Les animations qui doivent démarrer net (sans fondu). */
    protected boolean snaps(int anim) {
        return false;
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        this.controller = new SnapController(this, 4, this::animate);
        controllers.add(this.controller);
    }

    private PlayState animate(AnimationState<ScareMob> state) {
        int anim = this.getAnim();
        if (this.controller != null) {
            this.controller.setTransition(this.snaps(anim) ? 0 : 4);
        }
        return state.setAndContinue(this.animation(anim, state));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }

    private static final class SnapController extends AnimationController<ScareMob> {
        SnapController(ScareMob entity, int transitionTicks, AnimationStateHandler<ScareMob> handler) {
            super(entity, transitionTicks, handler);
        }

        void setTransition(double ticks) {
            this.transitionLength = ticks;
        }
    }
}
