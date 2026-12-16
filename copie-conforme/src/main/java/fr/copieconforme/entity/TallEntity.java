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
import software.bernie.geckolib.animation.RawAnimation;
import software.bernie.geckolib.util.GeckoLibUtil;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * Le Grand Mince : une silhouette de six blocs, immobile au bord du brouillard. La fixer la fait disparaître.
 * La troisième fois, il est accroupi contre votre fenêtre et regarde dedans.
 */
public class TallEntity extends PathfinderMob implements GeoEntity {
    private static final EntityDataAccessor<Boolean> DATA_LEAN = SynchedEntityData.defineId(TallEntity.class, EntityDataSerializers.BOOLEAN);
    private static final RawAnimation IDLE = RawAnimation.begin().thenLoop("animation.tall.idle");
    private static final RawAnimation LEAN = RawAnimation.begin().thenPlayAndHold("animation.tall.lean");

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    @Nullable
    private UUID targetId;
    private int life;
    private int staredTicks;
    private int seenTicks;

    public TallEntity(EntityType<? extends TallEntity> type, Level level) {
        super(type, level);
        this.xpReward = 0;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 100.0).add(Attributes.MOVEMENT_SPEED, 0.0).add(Attributes.KNOCKBACK_RESISTANCE, 1.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_LEAN, false);
    }

    public boolean isLeaning() {
        return this.entityData.get(DATA_LEAN);
    }

    public void setup(ServerPlayer target, boolean window) {
        this.targetId = target.getUUID();
        this.entityData.set(DATA_LEAN, window);
        if (window) {
            this.setNoGravity(true);
            this.noPhysics = true;
        }
    }

    @Nullable
    private ServerPlayer target() {
        if (this.targetId == null || !(this.level() instanceof ServerLevel level)) {
            return null;
        }
        return level.getPlayerByUUID(this.targetId) instanceof ServerPlayer sp ? sp : null;
    }

    @Override
    public boolean broadcastToPlayer(ServerPlayer player) {
        return this.targetId == null || player.getUUID().equals(this.targetId) || player.isSpectator();
    }

    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        this.life++;
        ServerPlayer target = this.target();
        if (target == null || !target.isAlive() || target.level() != this.level() || target.isSpectator()) {
            this.discard();
            return;
        }
        float yaw = (float) (Mth.atan2(target.getZ() - this.getZ(), target.getX() - this.getX()) * Mth.RAD_TO_DEG) - 90.0F;
        this.setYRot(yaw);
        this.setYBodyRot(yaw);
        this.setYHeadRot(yaw);
        this.getLookControl().setLookAt(target, 30.0F, 30.0F);
        boolean seen = this.seenBy(target, 0.9);
        if (this.isLeaning()) {
            // À la fenêtre : il vous laisse le voir… une seconde.
            this.seenTicks = seen ? this.seenTicks + 1 : this.seenTicks;
            if (this.seenTicks == 1) {
                Scenes.sound(target, ModSounds.STING, target.position(), 1.0F, 0.8F);
                ModNetwork.scare(target, "heartbeat", 160, 1.0F);
            }
            if (this.seenTicks > 26 || this.life > 900 || (this.seenTicks > 0 && !seen)) {
                this.leave(target, this.seenTicks > 0);
            }
            return;
        }
        double dist = this.distanceTo(target);
        boolean stared = this.seenBy(target, 0.985);
        this.staredTicks = stared ? this.staredTicks + 1 : 0;
        if (this.staredTicks > 8 || dist < 26 || this.life > 1400) {
            this.leave(target, this.staredTicks > 8 || dist < 26);
        }
    }

    /** Il n'est plus là. Si on le regardait, l'image grésille une fraction de seconde. */
    private void leave(ServerPlayer target, boolean glitch) {
        if (glitch) {
            ModNetwork.scare(target, "glitch", 5, 1.0F);
            Scenes.sound(target, ModSounds.TALL_DRONE, target.position(), 0.8F, 1.0F);
        }
        this.discard();
    }

    private boolean seenBy(Player player, double threshold) {
        Vec3 look = player.getViewVector(1.0F).normalize();
        double headY = this.isLeaning() ? this.getY() + 1.9 : this.getY() + this.getBbHeight() * 0.85;
        Vec3 to = new Vec3(this.getX() - player.getX(), headY - player.getEyeY(), this.getZ() - player.getZ());
        double len = to.length();
        if (len < 0.01) {
            return true;
        }
        return look.dot(to.scale(1.0 / len)) > threshold && (this.isLeaning() || player.hasLineOfSight(this));
    }

    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        return !source.is(DamageTypes.GENERIC_KILL) && !source.is(DamageTypes.FELL_OUT_OF_WORLD);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (!this.level().isClientSide && source.getEntity() instanceof ServerPlayer player) {
            this.leave(player, true);
            return false;
        }
        return super.hurt(source, amount);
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
    public AABB getBoundingBoxForCulling() {
        return this.getBoundingBox().inflate(2.5, 1.0, 2.5);
    }

    @Nullable
    @Override
    protected SoundEvent getAmbientSound() {
        return null;
    }

    @Override
    protected void playStepSound(BlockPos pos, BlockState state) {
    }

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, 0, state -> state.setAndContinue(this.isLeaning() ? LEAN : IDLE)));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }
}
