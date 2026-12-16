package fr.copieconforme.entity;

import fr.copieconforme.CCConfig;
import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.haunt.SpawnFinder;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModDamage;
import fr.copieconforme.registry.ModSounds;
import fr.copieconforme.voice.Voice;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.OpenDoorGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.SoundType;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * L'Imitateur. Chaque apparition est une « scène » courte : il apparaît pour un joueur,
 * déguisé en mob, en joueur ou sous sa vraie forme, joue son rôle puis disparaît.
 * Il n'est jamais sauvegardé avec le monde et ne peut pas être tué (sauf /kill).
 */
public class ImitatorEntity extends PathfinderMob implements GeoEntity {
    public enum Form { MOB, PLAYER, TRUE }

    /** DECOY : faux double du final (une illusion) ; STATUE : copie immobile d'un joueur, dans la Copie. */
    public enum Mode { IDLE, MIRROR, WATCH, LEAVE, LURE, WALK_PATH, STALK, CHASE, STALL, AMBUSH, SHOWCASE, FLEE, DECOY, STATUE }

    public static final int ANIM_AUTO = 0;
    public static final int ANIM_RUN = 2;
    public static final int ANIM_STARE = 4;
    public static final int ANIM_REVEAL = 5;
    public static final int ANIM_ATTACK = 6;
    public static final int ANIM_FLEE = 7;

    /** Lumière de bloc à partir de laquelle il refuse d'avancer (une torche posée éclaire à 14). */
    public static final int REPEL_LIGHT = 11;

    private static final EntityDataAccessor<Integer> DATA_FORM = SynchedEntityData.defineId(ImitatorEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<String> DATA_MOB_TYPE = SynchedEntityData.defineId(ImitatorEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Optional<UUID>> DATA_COPY_UUID = SynchedEntityData.defineId(ImitatorEntity.class, EntityDataSerializers.OPTIONAL_UUID);
    private static final EntityDataAccessor<String> DATA_COPY_NAME = SynchedEntityData.defineId(ImitatorEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Integer> DATA_ANIM = SynchedEntityData.defineId(ImitatorEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> DATA_HUNCHED = SynchedEntityData.defineId(ImitatorEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> DATA_SKIN = SynchedEntityData.defineId(ImitatorEntity.class, EntityDataSerializers.BOOLEAN);

    private static final RawAnimation IDLE = RawAnimation.begin().thenLoop("animation.imitator.idle");
    private static final RawAnimation WALK = RawAnimation.begin().thenLoop("animation.imitator.walk");
    private static final RawAnimation RUN = RawAnimation.begin().thenLoop("animation.imitator.run");
    private static final RawAnimation HUNCH = RawAnimation.begin().thenLoop("animation.imitator.hunch");
    private static final RawAnimation STARE = RawAnimation.begin().thenLoop("animation.imitator.stare");
    private static final RawAnimation REVEAL = RawAnimation.begin().thenPlay("animation.imitator.reveal").thenLoop("animation.imitator.stare");
    private static final RawAnimation ATTACK = RawAnimation.begin().thenPlay("animation.imitator.attack").thenLoop("animation.imitator.stare");
    private static final RawAnimation FLEE = RawAnimation.begin().thenLoop("animation.imitator.flee");

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    @Nullable
    private SnapController controller;

    // État de la scène (côté serveur uniquement)
    @Nullable
    private UUID targetId;
    private boolean targetOnly;
    private Mode mode = Mode.IDLE;
    private Mode afterReveal = Mode.FLEE;
    private int modeTicks;
    private int lifeTicks;
    private int maxLife = 1200;
    private int revealTicks;
    private int staredTicks;
    private boolean noticed;
    private int soundCooldown;
    private int lastHeldRefresh = -100;
    private int wrongSlot = -1;
    private boolean perfect;
    private final List<Vec3> path = new ArrayList<>();
    private int pathIndex;
    @Nullable
    private Vec3 goal;
    private double chaseSpeed = 1.2;
    /** Zone de traque (la mine) : si sa cible en sort, il hurle et abandonne. */
    @Nullable
    private AABB leash;

    public ImitatorEntity(EntityType<? extends ImitatorEntity> type, Level level) {
        super(type, level);
        if (this.getNavigation() instanceof GroundPathNavigation nav) {
            nav.setCanOpenDoors(true);
            nav.setCanPassDoors(true);
        }
        this.xpReward = 0;
        this.setDropChance(EquipmentSlot.MAINHAND, 0.0F);
        this.setDropChance(EquipmentSlot.OFFHAND, 0.0F);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 200.0)
                .add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.FOLLOW_RANGE, 64.0)
                .add(Attributes.STEP_HEIGHT, 1.0)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_FORM, Form.TRUE.ordinal());
        builder.define(DATA_MOB_TYPE, "minecraft:cow");
        builder.define(DATA_COPY_UUID, Optional.empty());
        builder.define(DATA_COPY_NAME, "");
        builder.define(DATA_ANIM, ANIM_AUTO);
        builder.define(DATA_HUNCHED, false);
        builder.define(DATA_SKIN, false);
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new OpenDoorGoal(this, true));
    }

    // ------------------------------------------------------------------ apparence
    public Form getForm() {
        int i = this.entityData.get(DATA_FORM);
        return Form.values()[Math.max(0, Math.min(i, Form.values().length - 1))];
    }

    @Nullable
    public EntityType<?> getMobType() {
        ResourceLocation id = ResourceLocation.tryParse(this.entityData.get(DATA_MOB_TYPE));
        return id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
    }

    public Optional<UUID> getCopyUuid() {
        return this.entityData.get(DATA_COPY_UUID);
    }

    public String getCopyName() {
        return this.entityData.get(DATA_COPY_NAME);
    }

    public int getAnim() {
        return this.entityData.get(DATA_ANIM);
    }

    public boolean isHunched() {
        return this.entityData.get(DATA_HUNCHED);
    }

    public boolean usesCopiedSkin() {
        return this.entityData.get(DATA_SKIN);
    }

    public Mode getMode() {
        return this.mode;
    }

    public void disguiseAsMob(EntityType<?> type) {
        this.entityData.set(DATA_FORM, Form.MOB.ordinal());
        this.entityData.set(DATA_MOB_TYPE, BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
        this.refreshDimensions();
    }

    public void disguiseAsPlayer(UUID who, String realName, boolean perfectCopy) {
        this.perfect = perfectCopy;
        this.entityData.set(DATA_FORM, Form.PLAYER.ordinal());
        this.entityData.set(DATA_COPY_UUID, Optional.of(who));
        this.entityData.set(DATA_COPY_NAME, perfectCopy ? realName : misspell(realName, this.random));
        this.entityData.set(DATA_SKIN, true);
        this.refreshDimensions();
    }

    /** Vraie forme. Avec la skin du joueur copié s'il y en a un (« ton pote, étiré »). */
    public void trueForm(boolean useCopiedSkin) {
        this.entityData.set(DATA_FORM, Form.TRUE.ordinal());
        this.entityData.set(DATA_SKIN, useCopiedSkin && this.getCopyUuid().isPresent());
        this.refreshDimensions();
    }

    public void setCopiedPlayerForSkin(UUID who, String name) {
        this.entityData.set(DATA_COPY_UUID, Optional.of(who));
        this.entityData.set(DATA_COPY_NAME, name);
    }

    public static String misspell(String name, RandomSource random) {
        if (name.isEmpty()) {
            return "?";
        }
        int i = random.nextInt(name.length());
        return name.substring(0, i + 1) + name.charAt(i) + name.substring(i + 1);
    }

    @Override
    public EntityDimensions getDefaultDimensions(Pose pose) {
        if (this.getForm() == Form.MOB) {
            EntityType<?> type = this.getMobType();
            if (type != null) {
                return type.getDimensions();
            }
        }
        return super.getDefaultDimensions(pose);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (DATA_FORM.equals(key) || DATA_MOB_TYPE.equals(key)) {
            this.refreshDimensions();
        }
    }

    // ------------------------------------------------------------------ scène
    public void setupScene(ServerPlayer target, boolean onlyTarget, Mode startMode, int lifetime) {
        this.targetId = target.getUUID();
        this.targetOnly = onlyTarget;
        this.maxLife = lifetime;
        this.setMode(startMode);
    }

    public void setMode(Mode newMode) {
        this.mode = newMode;
        this.modeTicks = 0;
        if (newMode == Mode.LEAVE || newMode == Mode.FLEE) {
            this.goal = null;
        }
        switch (newMode) {
            case CHASE -> this.setAnim(ANIM_RUN);
            case FLEE -> this.setAnim(ANIM_FLEE);
            case STALL, SHOWCASE, AMBUSH -> this.setAnim(this.getForm() == Form.TRUE ? ANIM_STARE : ANIM_AUTO);
            case WATCH -> this.setAnim(this.getForm() == Form.TRUE ? ANIM_STARE : ANIM_AUTO);
            default -> this.setAnim(ANIM_AUTO);
        }
    }

    public void setPath(List<Vec3> points) {
        this.path.clear();
        this.path.addAll(points);
        this.pathIndex = 0;
    }

    public void setGoal(@Nullable Vec3 goal) {
        this.goal = goal;
    }

    public void setChaseSpeed(double speed) {
        this.chaseSpeed = speed;
    }

    public void setLeash(@Nullable AABB box) {
        this.leash = box;
    }

    public boolean isTargetOnly() {
        return this.targetOnly;
    }

    @Nullable
    public ServerPlayer getScareTarget() {
        if (this.targetId == null || !(this.level() instanceof ServerLevel level)) {
            return null;
        }
        Player p = level.getPlayerByUUID(this.targetId);
        return p instanceof ServerPlayer sp ? sp : null;
    }

    protected void setAnim(int anim) {
        if (this.entityData.get(DATA_ANIM) != anim) {
            this.entityData.set(DATA_ANIM, anim);
        }
    }

    @Override
    public boolean broadcastToPlayer(ServerPlayer player) {
        if (this.targetOnly && this.targetId != null) {
            return player.getUUID().equals(this.targetId) || player.isSpectator();
        }
        return true;
    }

    // ------------------------------------------------------------------ IA
    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        ServerPlayer target = this.getScareTarget();
        this.lifeTicks++;
        this.modeTicks++;
        if (target == null || !target.isAlive() || target.level() != this.level() || target.isSpectator()) {
            this.vanish();
            return;
        }
        if (this.lifeTicks > this.maxLife && this.mode != Mode.FLEE) {
            this.vanish();
            return;
        }
        if (this.soundCooldown > 0) {
            this.soundCooldown--;
        }
        if (this.revealTicks > 0) {
            this.revealTicks--;
            this.getNavigation().stop();
            this.lookAt(target);
            if (this.revealTicks == 0) {
                this.setMode(this.afterReveal);
            }
            return;
        }

        double dist = this.distanceTo(target);
        boolean seen = this.isSeenBy(target, 0.80);
        boolean stared = this.isSeenBy(target, 0.95);
        this.staredTicks = stared ? this.staredTicks + 1 : 0;
        if (this.staredTicks > 40) {
            this.noticed = true;
        }

        switch (this.mode) {
            case MIRROR -> this.tickMirror(target, dist);
            case WATCH -> this.tickWatch(target, dist, seen);
            case LEAVE -> this.tickLeave(target, seen);
            case LURE -> this.tickLure(target, dist);
            case WALK_PATH -> this.tickPath(target, dist);
            case STALK -> this.tickStalk(target, dist, seen);
            case CHASE -> this.tickChase(target, dist);
            case STALL -> this.tickStall(target, dist);
            case AMBUSH -> this.tickAmbush(target, dist, seen);
            case SHOWCASE -> {
                this.getNavigation().stop();
                this.lookAt(target);
            }
            case FLEE -> this.tickFlee(target);
            case DECOY -> this.tickDecoy(target, dist);
            case STATUE -> this.tickStatue();
            default -> this.lookAt(target);
        }

        if (this.getForm() == Form.PLAYER && this.tickCount - this.lastHeldRefresh > 40) {
            this.refreshHeldItem();
        }
    }

    protected void lookAt(Entity target) {
        this.getLookControl().setLookAt(target, 180.0F, 180.0F);
    }

    /**
     * Faux double : il s'approche, puis vous encercle et vous fixe avec les autres. Il ne bondit que quand vous ne le
     * regardez pas ; au contact il hurle et s'évapore. Ce n'était qu'une illusion… mais laquelle est la vraie ?
     */
    private void tickDecoy(ServerPlayer target, double dist) {
        this.lookAt(target);
        if (dist < 1.7) {
            ModNetwork.scare(target, "shake", 12, 0.7F);
            Scenes.sound(target, ModSounds.SCREAM, this.position(), 0.8F, 1.2F);
            this.screamVanish();
            return;
        }
        boolean seen = this.isSeenBy(target, 0.8);
        if (dist > 4.5) {
            if (this.modeTicks % 5 == 1) {
                this.getNavigation().moveTo(target, 1.0);
            }
        } else if (!seen && this.modeTicks > 80 && this.random.nextInt(70) == 0) {
            this.getNavigation().moveTo(target, 1.4);
        } else if (seen) {
            this.getNavigation().stop();
        }
    }

    /** Copie immobile : elle tourne la tête vers vous, et n'est plus là quand vous arrivez. */
    private void tickStatue() {
        this.getNavigation().stop();
        Player near = this.level().getNearestPlayer(this, 24.0);
        if (near != null) {
            this.lookAt(near);
            if (this.distanceTo(near) < 3.5) {
                this.vanish();
            }
        }
    }

    /** Hurle comme une copie ratée, puis disparaît en fumée. */
    public void screamVanish() {
        this.playToViewers(ModSounds.FAILED_SCREAM, 1.0F, 0.8F + this.random.nextFloat() * 0.3F, 32);
        this.vanish();
    }

    /** Copie d'animal : il refait vos déplacements et vos gestes, puis s'éloigne si vous approchez. */
    private void tickMirror(ServerPlayer target, double dist) {
        double dx = target.getX() - target.xo;
        double dz = target.getZ() - target.zo;
        double speed = Math.sqrt(dx * dx + dz * dz);
        if (speed > 0.03) {
            this.getNavigation().moveTo(this.getX() + dx * 12, this.getY(), this.getZ() + dz * 12, Math.min(1.4, 0.6 + speed * 4));
        } else {
            this.getNavigation().stop();
        }
        this.lookAt(target);
        if (target.swinging && this.soundCooldown == 0) {
            this.playToViewers(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(SoundType.STONE.getHitSound()), 0.6F, 0.8F, 32);
            this.swing(InteractionHand.MAIN_HAND);
            this.soundCooldown = 6;
        }
        if (dist < 7 || this.staredTicks > 60) {
            this.setMode(Mode.LEAVE);
        }
    }

    /** Faux pote au loin : il vous fixe. Approchez, il s'en va. Remarquez-le, il disparaît dès que vous détournez les yeux. */
    private void tickWatch(ServerPlayer target, double dist, boolean seen) {
        this.getNavigation().stop();
        this.lookAt(target);
        if (dist < 11) {
            this.setMode(Mode.LEAVE);
        } else if (this.noticed && !seen) {
            this.vanish();
        }
    }

    private void tickLeave(ServerPlayer target, boolean seen) {
        if (this.goal == null) {
            Vec3 away = this.position().subtract(target.position()).multiply(1, 0, 1).normalize();
            this.goal = this.position().add(away.scale(14));
        }
        this.getNavigation().moveTo(this.goal.x, this.goal.y, this.goal.z, 1.0);
        if ((!seen && this.modeTicks > 20) || this.modeTicks > 140) {
            this.vanish();
        }
    }

    /** Il vous attire vers un coin sombre en s'arrêtant pour vous attendre, et vous appelle. */
    private void tickLure(ServerPlayer target, double dist) {
        if (this.goal == null) {
            this.goal = this.computeLureGoal(target);
        }
        double toGoal = this.position().distanceTo(this.goal);
        if (toGoal < 2.0) {
            this.getNavigation().stop();
            this.lookAt(target);
            if (this.modeTicks % 120 == 0) {
                this.callOut(target);
            }
            if (dist < 6) {
                this.vanish();
            }
            return;
        }
        if (dist > 26) {
            this.getNavigation().stop();
            this.lookAt(target);
            if (this.soundCooldown == 0) {
                this.callOut(target);
                this.soundCooldown = 180;
            }
        } else {
            this.getNavigation().moveTo(this.goal.x, this.goal.y, this.goal.z, dist < 9 ? 1.15 : 0.85);
        }
    }

    private Vec3 computeLureGoal(ServerPlayer target) {
        Vec3 away = this.position().subtract(target.position()).multiply(1, 0, 1);
        if (away.lengthSqr() < 0.01) {
            away = new Vec3(1, 0, 0);
        }
        away = away.normalize();
        if (this.level() instanceof ServerLevel level) {
            for (int i = 0; i < 12; i++) {
                double angle = (this.random.nextDouble() - 0.5) * Math.toRadians(70);
                Vec3 dir = away.yRot((float) angle);
                BlockPos approx = BlockPos.containing(this.position().add(dir.scale(22 + this.random.nextInt(10))));
                BlockPos ground = SpawnFinder.groundNear(level, approx, target);
                if (ground != null && level.getBrightness(LightLayer.BLOCK, ground) < 6) {
                    return Vec3.atBottomCenterOf(ground);
                }
            }
        }
        return this.position().add(away.scale(20));
    }

    private void callOut(ServerPlayer target) {
        UUID copy = this.getCopyUuid().orElse(null);
        if (copy != null && Voice.available() && Voice.play(copy, this, target, this.perfect ? 1.0F : 0.94F)) {
            return;
        }
        Scenes.sound(target, Scenes.callFor(target), this.position(), 1.3F, this.perfect ? 1.0F : 0.92F);
    }

    private void tickPath(ServerPlayer target, double dist) {
        if (this.pathIndex >= this.path.size()) {
            this.vanish();
            return;
        }
        Vec3 point = this.path.get(this.pathIndex);
        if (this.position().distanceToSqr(point.x, this.getY(), point.z) < 1.5) {
            this.pathIndex++;
            return;
        }
        if (this.getNavigation().isDone() || this.modeTicks % 20 == 0) {
            this.getNavigation().moveTo(point.x, point.y, point.z, 1.0);
        }
        if (dist < 7) {
            this.setMode(Mode.LEAVE);
        }
    }

    /** Il n'avance que quand on ne le regarde pas. */
    private void tickStalk(ServerPlayer target, double dist, boolean seen) {
        this.lookAt(target);
        if (seen) {
            this.getNavigation().stop();
            return;
        }
        if (dist < 3.0) {
            if (CCConfig.COMMON.jumpscares.get()) {
                this.reveal(Mode.CHASE);
            } else {
                this.vanish();
            }
            return;
        }
        if (this.modeTicks % 10 == 0) {
            this.getNavigation().moveTo(target, 1.05);
        }
    }

    /** La traque. La lumière forte le fait reculer. */
    private void tickChase(ServerPlayer target, double dist) {
        this.setAnim(ANIM_RUN);
        this.updateHunched();
        this.lookAt(target);
        if (this.leash != null && !this.leash.contains(target.position())) {
            this.playToViewers(ModSounds.FAR_SCREAM, 2.0F, 0.9F, 64);
            this.vanish();
            return;
        }
        if (dist < 1.8) {
            this.attack(target);
            return;
        }
        Vec3 toTarget = target.position().subtract(this.position());
        BlockPos ahead = BlockPos.containing(this.position().add(toTarget.normalize().scale(1.5)));
        if (this.lightAt(ahead) >= REPEL_LIGHT || this.lightAt(this.blockPosition()) >= REPEL_LIGHT) {
            this.setMode(Mode.STALL);
            return;
        }
        if (this.modeTicks % 5 == 1) {
            this.getNavigation().moveTo(target, this.chaseSpeed);
        }
        if (this.soundCooldown == 0) {
            Scenes.sound(target, ModSounds.CHASE, target.position(), 0.8F, 1.0F);
            this.soundCooldown = 158;
        }
        if (this.modeTicks % 70 == 1) {
            this.playToViewers(ModSounds.RUN, 1.5F, 0.9F + this.random.nextFloat() * 0.2F, 40);
        }
        if (dist < 10 && this.modeTicks % 50 == 0) {
            this.playToViewers(ModSounds.BREATH, 1.0F, 0.85F + this.random.nextFloat() * 0.3F, 24);
        }
        if (this.modeTicks > 700) {
            this.playToViewers(ModSounds.FAR_SCREAM, 2.0F, 1.0F, 64);
            this.vanish();
        }
    }

    /** Bloqué au bord de la lumière : il vous fixe, éteint parfois une torche, puis recule. */
    private void tickStall(ServerPlayer target, double dist) {
        this.getNavigation().stop();
        this.lookAt(target);
        this.setAnim(ANIM_STARE);
        BlockPos targetPos = target.blockPosition();
        if (this.modeTicks > 20 && this.lightAt(targetPos) < REPEL_LIGHT && this.lightAt(this.blockPosition()) < REPEL_LIGHT) {
            this.setMode(Mode.CHASE);
            return;
        }
        if (this.modeTicks == 60 && CCConfig.COMMON.torchSnuffing.get() && this.level() instanceof ServerLevel level) {
            Scenes.snuffTorchNear(level, this.blockPosition(), 6);
        }
        if (this.modeTicks > 110) {
            this.setMode(Mode.FLEE);
        }
    }

    private void tickAmbush(ServerPlayer target, double dist, boolean seen) {
        this.getNavigation().stop();
        this.lookAt(target);
        if (seen && dist < 8) {
            Scenes.sound(target, ModSounds.STING, target.position(), 1.0F, 1.0F);
            ModNetwork.scare(target, "shake", 18, 0.9F);
            ModNetwork.scare(target, "flash", 6, 0.35F);
            this.reveal(Mode.FLEE);
        } else if (this.modeTicks > 400) {
            this.vanish();
        }
    }

    /** Il détale, puis disparaît dès qu'on ne le regarde plus (ou dans un nuage de fumée s'il reste en vue). */
    private void tickFlee(ServerPlayer target) {
        this.setAnim(ANIM_FLEE);
        if (this.goal == null) {
            Vec3 away = this.position().subtract(target.position()).multiply(1, 0, 1).normalize();
            this.goal = this.position().add(away.scale(20));
            this.playToViewers(ModSounds.FLEE, 1.0F, 1.0F, 32);
        }
        this.getNavigation().moveTo(this.goal.x, this.goal.y, this.goal.z, 1.5);
        this.getLookControl().setLookAt(this.goal.x, this.goal.y + 2.0, this.goal.z, 180.0F, 180.0F);
        if ((this.modeTicks > 25 && !this.isSeenBy(target, 0.5)) || this.modeTicks > 80) {
            this.vanish();
        }
    }

    private void attack(ServerPlayer target) {
        this.setAnim(ANIM_ATTACK);
        this.swing(InteractionHand.MAIN_HAND);
        Holder<net.minecraft.world.damagesource.DamageType> type = this.level().registryAccess()
                .registryOrThrow(Registries.DAMAGE_TYPE).getHolderOrThrow(ModDamage.COPIED);
        target.hurt(new DamageSource(type), 12.0F);
        target.knockback(1.2, this.getX() - target.getX(), this.getZ() - target.getZ());
        target.hurtMarked = true;
        if (CCConfig.COMMON.jumpscares.get()) {
            ModNetwork.scare(target, "jumpscare", 22, 1.0F);
        } else {
            ModNetwork.scare(target, "shake", 20, 1.0F);
            Scenes.sound(target, ModSounds.SCREAM, this.position(), 1.2F, 1.0F);
        }
        this.vanish();
    }

    /** Se révèle (vraie forme, craquements) puis passe au mode demandé. */
    public void reveal(Mode after) {
        if (this.getForm() != Form.TRUE) {
            this.puff(10);
            this.trueForm(true);
        }
        this.getNavigation().stop();
        this.setAnim(ANIM_REVEAL);
        this.revealTicks = 20;
        this.afterReveal = after;
        this.playToViewers(ModSounds.REVEAL, 1.3F, 0.9F, 32);
    }

    /** Touché par la lumière de la Lanterne de vérité. */
    public void onLanternLight(ServerPlayer player) {
        if (this.mode == Mode.DECOY || this.mode == Mode.STATUE) {
            this.screamVanish();
            return;
        }
        if (this.mode == Mode.FLEE || this.revealTicks > 0 || this.isRemoved()) {
            return;
        }
        if (this.getForm() != Form.TRUE) {
            this.reveal(Mode.FLEE);
        } else {
            this.setMode(Mode.FLEE);
        }
    }

    /** Frapper un « pote » louche : si c'est lui, il se révèle et fuit. */
    private void onPlayerHit(ServerPlayer player) {
        if (this.mode == Mode.CHASE || this.mode == Mode.STALL || this.mode == Mode.FLEE || this.revealTicks > 0) {
            return;
        }
        ModNetwork.scare(player, "shake", 10, 0.6F);
        this.reveal(Mode.FLEE);
    }

    /** Disparaît. Si quelqu'un le regarde à ce moment-là, il se dissout dans la fumée au lieu de s'évaporer d'un coup. */
    public void vanish() {
        if (this.isRemoved()) {
            return;
        }
        this.puff(24);
        this.discard();
    }

    /** Fumée noire et âmes, envoyées seulement aux joueurs qui le voient. */
    protected void puff(int amount) {
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        double height = this.getForm() == Form.TRUE ? 3.0 : this.getBbHeight();
        double cy = this.getY() + height / 2;
        for (ServerPlayer p : level.players()) {
            if ((this.targetOnly && !p.getUUID().equals(this.targetId)) || p.distanceToSqr(this) > 48 * 48 || !this.isSeenBy(p, 0.6)) {
                continue;
            }
            level.sendParticles(p, ParticleTypes.LARGE_SMOKE, true, this.getX(), cy, this.getZ(), amount, 0.35, height / 3, 0.35, 0.02);
            level.sendParticles(p, ParticleTypes.SOUL, true, this.getX(), cy, this.getZ(), Math.max(2, amount / 4), 0.3, height / 4, 0.3, 0.01);
        }
    }

    protected int lightAt(BlockPos pos) {
        return this.level().getBrightness(LightLayer.BLOCK, pos);
    }

    protected void updateHunched() {
        BlockPos head = this.blockPosition().above(2);
        boolean low = !this.level().getBlockState(head).getCollisionShape(this.level(), head).isEmpty();
        if (low != this.isHunched()) {
            this.entityData.set(DATA_HUNCHED, low);
        }
    }

    protected void refreshHeldItem() {
        this.lastHeldRefresh = this.tickCount;
        UUID copy = this.getCopyUuid().orElse(null);
        if (copy == null || !(this.level() instanceof ServerLevel level)) {
            return;
        }
        ServerPlayer real = level.getServer().getPlayerList().getPlayer(copy);
        if (real == null) {
            return;
        }
        ItemStack want;
        if (this.perfect) {
            want = real.getMainHandItem().copy();
        } else {
            // Indice : il tient un objet de la barre du vrai joueur, mais pas le bon.
            if (this.wrongSlot < 0) {
                this.wrongSlot = this.random.nextInt(9);
            }
            ItemStack candidate = real.getInventory().getItem(this.wrongSlot);
            want = ItemStack.isSameItemSameComponents(candidate, real.getMainHandItem()) ? ItemStack.EMPTY : candidate.copy();
        }
        if (!ItemStack.matches(this.getMainHandItem(), want)) {
            this.setItemSlot(EquipmentSlot.MAINHAND, want);
        }
    }

    public boolean isSeenBy(Player player, double threshold) {
        Vec3 look = player.getViewVector(1.0F).normalize();
        Vec3 to = new Vec3(this.getX() - player.getX(), this.getEyeY() - player.getEyeY(), this.getZ() - player.getZ());
        double len = to.length();
        if (len < 0.01) {
            return true;
        }
        return look.dot(to.scale(1.0 / len)) > threshold && player.hasLineOfSight(this);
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

    // ------------------------------------------------------------------ règles de base
    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        return !source.is(DamageTypes.GENERIC_KILL) && !source.is(DamageTypes.FELL_OUT_OF_WORLD) && !source.isCreativePlayer();
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (!this.level().isClientSide && source.getEntity() instanceof ServerPlayer player && !source.isCreativePlayer()) {
            if (this.mode == Mode.DECOY || this.mode == Mode.STATUE) {
                this.screamVanish();
                return false;
            }
            this.onPlayerHit(player);
            return false;
        }
        return super.hurt(source, amount);
    }

    /** Les dégâts « normaux » d'une créature, pour la forme mortelle du final. */
    protected boolean livingHurt(DamageSource source, float amount) {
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
    public boolean canDrownInFluidType(net.neoforged.neoforge.fluids.FluidType type) {
        return false;
    }

    @Override
    public int getMaxHeadYRot() {
        return 175;
    }

    @Override
    public int getHeadRotSpeed() {
        return 40;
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
        // Indice : les copies imparfaites ne font aucun bruit de pas.
        if (this.getForm() == Form.PLAYER && this.perfect) {
            SoundType type = state.getSoundType();
            this.playToViewers(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(type.getStepSound()), type.getVolume() * 0.15F, type.getPitch(), 16);
        }
    }

    // ------------------------------------------------------------------ GeckoLib
    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        this.controller = new SnapController(this, 4, this::animate);
        controllers.add(this.controller);
    }

    private PlayState animate(AnimationState<ImitatorEntity> state) {
        boolean hunched = this.isHunched();
        // Révélation et attaque démarrent net (sans fondu de 4 ticks qui faisait « grandir puis rapetisser » le modèle).
        if (this.controller != null) {
            int anim = this.getAnim();
            this.controller.setTransition(anim == ANIM_REVEAL || anim == ANIM_ATTACK ? 0 : 4);
        }
        return switch (this.getAnim()) {
            case ANIM_REVEAL -> state.setAndContinue(REVEAL);
            case ANIM_ATTACK -> state.setAndContinue(ATTACK);
            case ANIM_FLEE -> state.setAndContinue(FLEE);
            case ANIM_RUN -> state.setAndContinue(hunched ? HUNCH : RUN);
            case ANIM_STARE -> state.setAndContinue(STARE);
            default -> state.setAndContinue(state.isMoving() ? (hunched ? HUNCH : WALK) : IDLE);
        };
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }

    /** Contrôleur GeckoLib dont on peut changer la durée de fondu selon l'animation. */
    private static final class SnapController extends AnimationController<ImitatorEntity> {
        SnapController(ImitatorEntity entity, int transitionTicks, AnimationStateHandler<ImitatorEntity> handler) {
            super(entity, transitionTicks, handler);
        }

        void setTransition(double ticks) {
            this.transitionLength = ticks;
        }
    }
}
