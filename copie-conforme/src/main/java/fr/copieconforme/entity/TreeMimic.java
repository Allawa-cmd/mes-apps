package fr.copieconforme.entity;

import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.UUID;

/**
 * L'Arbre qui sourit. Un arbre exactement comme les autres (souvent un vrai arbre, qui disparaît du monde :
 * c'était lui). Approchez : la deuxième bûche se retourne, des yeux, un sourire immense. Des racines en pattes
 * d'araignée lui poussent, il vous court dessus en zigzag, vous attrape, vous soulève devant son visage.
 * Il craint le feu et la hache ; la Lanterne fait trembler ses feuilles.
 */
public class TreeMimic extends PathfinderMob {
    public static final int HIDDEN = 0;
    public static final int TURN = 1;
    public static final int RISE = 2;
    public static final int CHASE = 3;
    public static final int GRAB = 4;
    public static final int SINK = 5;
    public static final int TURN_TICKS = 28;
    public static final int RISE_TICKS = 30;
    public static final int GRAB_TICKS = 46;
    public static final int SINK_TICKS = 36;
    /** Hauteur à laquelle il se dresse sur ses racines. */
    public static final float RISE_HEIGHT = 1.4F;

    private static final EntityDataAccessor<Integer> DATA_STATE = SynchedEntityData.defineId(TreeMimic.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<CompoundTag> DATA_SHAPE = SynchedEntityData.defineId(TreeMimic.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<Float> DATA_FACE_YAW = SynchedEntityData.defineId(TreeMimic.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_SHAKE = SynchedEntityData.defineId(TreeMimic.class, EntityDataSerializers.INT);

    // Côté client : le tick où l'état a changé (pour animer sans réseau).
    public int stateStartTick;
    @Nullable
    private TreeShape clientShape;
    private CompoundTag clientShapeTag = new CompoundTag();

    // Côté serveur
    @Nullable
    private UUID targetId;
    @Nullable
    private TreeShape shape;
    @Nullable
    private BlockPos origin;
    private boolean fromWorld;
    private int stateTicks;
    private int life;
    private int zig = 1;
    private int soundCooldown;
    private int lanternCooldown;
    @Nullable
    private Vec3 holdDir;

    public TreeMimic(EntityType<? extends TreeMimic> type, Level level) {
        super(type, level);
        this.xpReward = 0;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 60.0)
                .add(Attributes.MOVEMENT_SPEED, 0.34)
                .add(Attributes.FOLLOW_RANGE, 64.0)
                .add(Attributes.STEP_HEIGHT, 1.6)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0)
                .add(Attributes.ARMOR, 4.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_STATE, HIDDEN);
        builder.define(DATA_SHAPE, new CompoundTag());
        builder.define(DATA_FACE_YAW, 0.0F);
        builder.define(DATA_SHAKE, 0);
    }

    // ------------------------------------------------------------------ état
    public int getState() {
        return this.entityData.get(DATA_STATE);
    }

    private void setState(int state) {
        this.entityData.set(DATA_STATE, state);
        this.stateTicks = 0;
        this.refreshDimensions();
    }

    public float getFaceYaw() {
        return this.entityData.get(DATA_FACE_YAW);
    }

    public int getShake() {
        return this.entityData.get(DATA_SHAKE);
    }

    /** La forme, vue du client (relue quand le serveur la change). */
    @Nullable
    public TreeShape getShape() {
        if (!this.level().isClientSide) {
            return this.shape;
        }
        CompoundTag tag = this.entityData.get(DATA_SHAPE);
        if (this.clientShape == null || tag != this.clientShapeTag) {
            this.clientShapeTag = tag;
            this.clientShape = tag.isEmpty() ? null : TreeShape.fromTag(tag);
        }
        return this.clientShape;
    }

    public void setup(ServerPlayer target, TreeShape shape, BlockPos base, boolean fromWorld) {
        this.targetId = target.getUUID();
        this.shape = shape;
        this.origin = base.immutable();
        this.fromWorld = fromWorld;
        this.entityData.set(DATA_SHAPE, shape.toTag());
        this.moveTo(base.getX() + 0.5, base.getY(), base.getZ() + 0.5, 0.0F, 0.0F);
        this.setYHeadRot(0.0F);
        this.setYBodyRot(0.0F);
        this.refreshDimensions();
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (DATA_STATE.equals(key)) {
            this.stateStartTick = this.tickCount;
            this.refreshDimensions();
        }
    }

    @Override
    public EntityDimensions getDefaultDimensions(Pose pose) {
        int state = this.entityData.get(DATA_STATE);
        if (state == HIDDEN || state == TURN) {
            TreeShape s = this.getShape();
            int trunk = s != null ? Math.max(4, s.trunk) : 5;
            return EntityDimensions.fixed(0.98F, trunk).withEyeHeight(1.5F);
        }
        return EntityDimensions.fixed(0.9F, 2.8F).withEyeHeight(1.5F + RISE_HEIGHT);
    }

    @Nullable
    private ServerPlayer target() {
        if (this.targetId == null || !(this.level() instanceof ServerLevel level)) {
            return null;
        }
        return level.getPlayerByUUID(this.targetId) instanceof ServerPlayer sp ? sp : null;
    }

    // ------------------------------------------------------------------ IA
    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        this.stateTicks++;
        this.life++;
        if (this.soundCooldown > 0) {
            this.soundCooldown--;
        }
        if (this.lanternCooldown > 0) {
            this.lanternCooldown--;
        }
        if (this.getShake() > 0) {
            this.entityData.set(DATA_SHAKE, this.getShake() - 1);
        }
        ServerPlayer target = this.target();
        boolean valid = target != null && target.isAlive() && !target.isSpectator() && target.level() == this.level();
        switch (this.getState()) {
            case HIDDEN -> this.tickHidden(target, valid);
            case TURN -> this.tickTurn(target, valid);
            case RISE -> this.tickRise(target, valid);
            case CHASE -> this.tickChase(target, valid);
            case GRAB -> this.tickGrab(target, valid);
            case SINK -> this.tickSink();
            default -> {
            }
        }
    }

    private void tickHidden(@Nullable ServerPlayer target, boolean valid) {
        this.getNavigation().stop();
        this.setYRot(0.0F);
        this.setYBodyRot(0.0F);
        this.setYHeadRot(0.0F);
        if (!valid || this.life > 6000 || this.distanceTo(target) > 96) {
            // Personne n'est venu : il redevient un arbre, vraiment.
            this.restoreAndLeave();
            return;
        }
        double dist = this.distanceTo(target);
        if (dist < 4.5) {
            this.wake(target);
        } else if (dist < 24 && this.life % 300 == 150) {
            // Un craquement de bois, un bruissement : juste assez pour donner envie d'aller voir.
            this.level().playSound(null, this.getX(), this.getY() + 3.0, this.getZ(), SoundEvents.AZALEA_LEAVES_BREAK, SoundSource.HOSTILE, 0.7F, 0.5F);
            this.level().playSound(null, this.getX(), this.getY() + 1.5, this.getZ(), ModSounds.TREE_CREAK.value(), SoundSource.HOSTILE, 0.35F, 1.3F);
        }
    }

    private void wake(ServerPlayer target) {
        float yaw = (float) (Mth.atan2(target.getZ() - this.getZ(), target.getX() - this.getX()) * Mth.RAD_TO_DEG) - 90.0F;
        this.entityData.set(DATA_FACE_YAW, yaw);
        this.setState(TURN);
        this.playAround(ModSounds.TREE_CREAK, 1.6F, 0.9F);
        ModNetwork.scare(target, "heartbeat", 200, 1.0F);
    }

    private void tickTurn(@Nullable ServerPlayer target, boolean valid) {
        this.getNavigation().stop();
        if (!valid) {
            this.setState(SINK);
            return;
        }
        if (this.stateTicks == TURN_TICKS) {
            this.playAround(ModSounds.TREE_GIGGLE, 1.5F, 1.0F);
        }
        if (this.stateTicks >= TURN_TICKS + 22) {
            this.setState(RISE);
            this.playAround(ModSounds.TREE_ROOTS, 1.8F, 0.9F);
            ModNetwork.scare(target, "shake", 25, 0.7F);
        }
    }

    private void tickRise(@Nullable ServerPlayer target, boolean valid) {
        this.getNavigation().stop();
        float yaw = this.getFaceYaw() * Math.min(1.0F, this.stateTicks / (float) RISE_TICKS);
        this.setYRot(yaw);
        this.setYBodyRot(yaw);
        this.setYHeadRot(yaw);
        if (this.stateTicks % 4 == 0 && this.level() instanceof ServerLevel level) {
            level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DIRT.defaultBlockState()),
                    this.getX(), this.getY() + 0.1, this.getZ(), 12, 0.9, 0.1, 0.9, 0.1);
        }
        if (this.stateTicks >= RISE_TICKS) {
            this.setState(valid ? CHASE : SINK);
        }
    }

    private void tickChase(@Nullable ServerPlayer target, boolean valid) {
        if (!valid || this.stateTicks > 500 || this.distanceTo(target) > 48) {
            this.setState(SINK);
            this.playAround(ModSounds.TREE_ROOTS, 1.4F, 1.1F);
            return;
        }
        double dist = this.distanceTo(target);
        this.getLookControl().setLookAt(target, 60.0F, 60.0F);
        if (dist < 2.3) {
            this.startGrab(target);
            return;
        }
        if (this.stateTicks % 14 == 0) {
            this.zig = -this.zig;
        }
        if (this.stateTicks % 4 == 1) {
            Vec3 to = target.position().subtract(this.position()).multiply(1, 0, 1);
            Vec3 side = to.lengthSqr() < 1.0E-4 ? Vec3.ZERO : new Vec3(-to.z, 0, to.x).normalize();
            double swing = 3.0 * Math.min(1.0, dist / 9.0) * this.zig;
            Vec3 goal = target.position().add(side.scale(swing));
            this.getNavigation().moveTo(goal.x, goal.y, goal.z, dist > 12 ? 1.35 : 1.15);
        }
        if (this.soundCooldown == 0) {
            this.playAround(ModSounds.TREE_SKITTER, 1.4F, 0.9F + this.random.nextFloat() * 0.2F);
            this.soundCooldown = 18;
        }
        if (this.stateTicks % 100 == 50) {
            this.playAround(ModSounds.TREE_GIGGLE, 1.2F, 0.8F + this.random.nextFloat() * 0.3F);
        }
    }

    private void startGrab(ServerPlayer target) {
        this.getNavigation().stop();
        Vec3 dir = target.position().subtract(this.position()).multiply(1, 0, 1);
        this.holdDir = dir.lengthSqr() < 1.0E-4 ? new Vec3(0, 0, 1) : dir.normalize();
        float yaw = (float) (Mth.atan2(this.holdDir.z, this.holdDir.x) * Mth.RAD_TO_DEG) - 90.0F;
        this.setYRot(yaw);
        this.setYBodyRot(yaw);
        this.setYHeadRot(yaw);
        this.setState(GRAB);
        ModNetwork.scare(target, "lookat", GRAB_TICKS + 4, 0.0F, this.getId() + ":" + (1.5F + RISE_HEIGHT));
        ModNetwork.scare(target, "shake", 20, 0.8F);
        this.playAround(ModSounds.TREE_ROOTS, 1.6F, 1.2F);
    }

    private void tickGrab(@Nullable ServerPlayer target, boolean valid) {
        this.getNavigation().stop();
        if (!valid || this.holdDir == null) {
            this.setState(SINK);
            return;
        }
        float yaw = (float) (Mth.atan2(this.holdDir.z, this.holdDir.x) * Mth.RAD_TO_DEG) - 90.0F;
        this.setYRot(yaw);
        this.setYBodyRot(yaw);
        this.setYHeadRot(yaw);
        double lift = Math.min(1.0, this.stateTicks / 10.0);
        // Ses yeux à la hauteur des vôtres, à un bras de son visage.
        double eyeY = this.getY() + RISE_HEIGHT + 1.5;
        Vec3 hold = this.position().add(this.holdDir.scale(1.25)).add(0, (eyeY - this.getY() - 1.62) * lift, 0);
        if (this.stateTicks < GRAB_TICKS) {
            PlayerGrip.hold(target, hold);
        }
        if (this.stateTicks == 12) {
            this.playAround(ModSounds.TREE_GIGGLE, 1.6F, 0.75F);
        } else if (this.stateTicks == 26) {
            ModNetwork.scare(target, "shake", 18, 1.0F);
            this.playAround(ModSounds.TREE_CREAK, 1.4F, 1.4F);
        } else if (this.stateTicks == GRAB_TICKS) {
            ModNetwork.scare(target, "jumpscare", 22, 1.0F, "tree");
            PlayerGrip.toss(target, this.holdDir, 8.0F, this.damageSources().mobAttack(this));
            ModNetwork.scare(target, "lookat", 0, 0.0F, "");
            this.setState(SINK);
        }
    }

    private void tickSink() {
        this.getNavigation().stop();
        if (this.stateTicks % 4 == 0 && this.level() instanceof ServerLevel level) {
            level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.DIRT.defaultBlockState()),
                    this.getX(), this.getY() + 0.1, this.getZ(), 14, 0.7, 0.1, 0.7, 0.1);
        }
        if (this.stateTicks == 2) {
            this.playAround(ModSounds.TREE_ROOTS, 1.4F, 0.7F);
        }
        if (this.stateTicks >= SINK_TICKS) {
            this.discard();
        }
    }

    /** Il ne s'est pas réveillé : on remet le vrai arbre à sa place et il s'en va. */
    private void restoreAndLeave() {
        if (this.fromWorld && this.shape != null && this.origin != null && this.level() instanceof ServerLevel level) {
            for (var e : this.shape.blocks.entrySet()) {
                BlockPos p = this.origin.offset(e.getKey());
                if (level.getBlockState(p).isAir()) {
                    level.setBlock(p, e.getValue(), 2 | 16);
                }
            }
        }
        this.discard();
    }

    private void playAround(Holder<SoundEvent> sound, float volume, float pitch) {
        this.level().playSound(null, this.getX(), this.getY() + 2.0, this.getZ(), sound.value(), SoundSource.HOSTILE, volume, pitch);
    }

    // ------------------------------------------------------------------ feu, hache, Lanterne
    /** La Lanterne : ses feuilles tremblent (il ne peut pas s'en empêcher). */
    public void onLanternLight(ServerPlayer player) {
        if (this.getState() == HIDDEN && this.lanternCooldown == 0) {
            this.entityData.set(DATA_SHAKE, 30);
            this.lanternCooldown = 50;
            this.level().playSound(null, this.getX(), this.getY() + 3.0, this.getZ(), SoundEvents.AZALEA_LEAVES_BREAK, SoundSource.HOSTILE, 1.2F, 0.6F);
            this.level().playSound(null, this.getX(), this.getY() + 1.5, this.getZ(), ModSounds.TREE_CREAK.value(), SoundSource.HOSTILE, 0.5F, 1.5F);
        }
    }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (stack.is(Items.FLINT_AND_STEEL) || stack.is(Items.FIRE_CHARGE) || stack.is(Items.TORCH) || stack.is(Items.SOUL_TORCH)) {
            if (!this.level().isClientSide) {
                this.igniteForSeconds(8.0F);
                this.level().playSound(null, this.blockPosition(), SoundEvents.FLINTANDSTEEL_USE, SoundSource.PLAYERS, 1.0F, 1.0F);
                if (stack.is(Items.FLINT_AND_STEEL)) {
                    stack.hurtAndBreak(1, player, net.minecraft.world.entity.LivingEntity.getSlotForHand(hand));
                } else if (stack.is(Items.FIRE_CHARGE)) {
                    stack.consume(1, player);
                }
                if (this.getState() == HIDDEN && player instanceof ServerPlayer sp) {
                    this.targetId = sp.getUUID();
                    this.wake(sp);
                }
            }
            return InteractionResult.sidedSuccess(this.level().isClientSide);
        }
        return super.mobInteract(player, hand);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide) {
            return false;
        }
        if (source.is(DamageTypes.GENERIC_KILL) || source.is(DamageTypes.FELL_OUT_OF_WORLD)) {
            return super.hurt(source, amount);
        }
        boolean fire = source.is(DamageTypeTags.IS_FIRE);
        boolean axe = source.getEntity() instanceof Player p && p.getMainHandItem().getItem() instanceof AxeItem;
        float real = fire ? amount * 3.0F : axe ? amount * 2.5F : amount * 0.25F;
        if (source.getEntity() instanceof ServerPlayer sp && !sp.isCreative() && this.getState() == HIDDEN) {
            this.targetId = sp.getUUID();
            this.wake(sp);
        }
        boolean hit = super.hurt(source, real);
        if (hit && (fire || axe) && this.soundCooldown <= 6) {
            this.playAround(ModSounds.TREE_CREAK, 1.3F, 1.6F);
        }
        if (hit && fire && this.getState() == CHASE && this.getHealth() < this.getMaxHealth() * 0.5F) {
            // Il brûle : il s'enfonce dans la terre en hurlant.
            this.setState(SINK);
            this.playAround(ModSounds.FAILED_SCREAM, 1.5F, 0.6F);
        }
        return hit;
    }

    @Override
    protected void tickDeath() {
        if (this.deathTime == 0 && this.level() instanceof ServerLevel level) {
            // Il éclate en bûches et en feuilles.
            TreeShape s = this.shape;
            if (s != null) {
                BlockPos base = this.blockPosition();
                int n = 0;
                for (var e : s.blocks.entrySet()) {
                    if (n++ % 3 == 0) {
                        level.levelEvent(2001, base.offset(e.getKey()), net.minecraft.world.level.block.Block.getId(e.getValue()));
                    }
                }
                this.spawnAtLocation(new ItemStack(s.log().getBlock(), 2 + this.random.nextInt(3)));
                this.spawnAtLocation(new ItemStack(Items.STICK, 3 + this.random.nextInt(4)));
            }
            this.playAround(ModSounds.FAILED_SCREAM, 1.6F, 0.5F);
            this.discard();
            return;
        }
        super.tickDeath();
    }

    // ------------------------------------------------------------------ règles
    @Override
    public boolean canBeCollidedWith() {
        int state = this.getState();
        return state == HIDDEN || state == TURN;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    protected void doPush(Entity entity) {
    }

    @Override
    public boolean isPushedByFluid() {
        return false;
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
    public AABB getBoundingBoxForCulling() {
        return this.getBoundingBox().inflate(3.5, 2.5, 3.5);
    }

    @Override
    public int getMaxHeadYRot() {
        return 60;
    }

    @Nullable
    @Override
    protected SoundEvent getAmbientSound() {
        return null;
    }

    @Nullable
    @Override
    protected SoundEvent getHurtSound(DamageSource source) {
        return SoundEvents.WOOD_HIT;
    }

    @Nullable
    @Override
    protected SoundEvent getDeathSound() {
        return SoundEvents.WOOD_BREAK;
    }

    @Override
    protected void playStepSound(BlockPos pos, BlockState state) {
    }

    @Override
    public boolean isAlliedTo(Entity other) {
        return other instanceof ImitatorEntity;
    }
}
