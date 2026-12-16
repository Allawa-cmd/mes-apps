package fr.copieconforme.boss;

import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.net.ModNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.Mth;
import net.minecraft.world.BossEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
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
import java.util.ArrayList;
import java.util.List;

/**
 * Base des trois boss d'horreur : barre de boss, trois phases (au-dessus de 66 %, au-dessus de 33 %, en dessous),
 * une animation jouée par numéro, une attaque spéciale en cours à la fois, mort mise en scène, arène dans le ciel.
 * Chaque boss liste ses animations (le numéro est l'index dans ce tableau).
 */
public abstract class HorrorBoss extends PathfinderMob implements GeoEntity {
    private static final EntityDataAccessor<Integer> DATA_ANIM = SynchedEntityData.defineId(HorrorBoss.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_ANIM_SEQ = SynchedEntityData.defineId(HorrorBoss.class, EntityDataSerializers.INT);

    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);
    private final ServerBossEvent bar;
    private final RawAnimation[] anims;
    private final boolean[] loops;
    private int clientSeq = -1;
    @Nullable
    private AnimationController<HorrorBoss> controller;
    /** Attaque en cours (numéro propre au boss) et depuis combien de ticks ; 0 = aucune. */
    protected int attack;
    protected int attackTicks;
    protected int cooldown = 60;
    protected int phase = 1;
    protected int dyingTicks = -1;
    @Nullable
    protected BossArena arena;

    protected HorrorBoss(EntityType<? extends HorrorBoss> type, Level level, String name, String[] animNames, boolean[] loops, BossEvent.BossBarColor color) {
        super(type, level);
        this.xpReward = 0;
        this.bar = new ServerBossEvent(Component.translatable("entity.copieconforme." + name), color, BossEvent.BossBarOverlay.NOTCHED_10);
        this.bar.setDarkenScreen(true);
        this.bar.setCreateWorldFog(true);
        this.anims = new RawAnimation[animNames.length];
        for (int i = 0; i < animNames.length; i++) {
            String full = "animation." + name + "." + animNames[i];
            this.anims[i] = loops[i] ? RawAnimation.begin().thenLoop(full) : RawAnimation.begin().thenPlayAndHold(full);
        }
        this.loops = loops;
        this.setPersistenceRequired();
    }

    public static AttributeSupplier.Builder bossAttributes(double health, double speed) {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, health)
                .add(Attributes.MOVEMENT_SPEED, speed)
                .add(Attributes.FOLLOW_RANGE, 64.0)
                .add(Attributes.STEP_HEIGHT, 1.5)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0)
                .add(Attributes.ARMOR, 6.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_ANIM, 0);
        builder.define(DATA_ANIM_SEQ, 0);
    }

    public void setArena(BossArena arena) {
        this.arena = arena;
    }

    /** Joue une animation (même si c'est la même qu'avant : elle repart du début). */
    protected void play(int anim) {
        this.entityData.set(DATA_ANIM, anim);
        this.entityData.set(DATA_ANIM_SEQ, this.entityData.get(DATA_ANIM_SEQ) + 1);
    }

    public int getAnim() {
        return this.entityData.get(DATA_ANIM);
    }

    protected void startAttack(int id, int anim) {
        this.attack = id;
        this.attackTicks = 0;
        this.play(anim);
    }

    protected void endAttack(int cooldownTicks) {
        this.attack = 0;
        this.attackTicks = 0;
        this.cooldown = cooldownTicks;
        this.play(this.idleAnim());
    }

    protected abstract int idleAnim();

    protected abstract int deathAnim();

    /** Le combat, à chaque tick, une fois la phase et la barre à jour. */
    protected abstract void tickFight(List<ServerPlayer> players);

    /** La phase change : chaque boss a sa transition. */
    protected void onPhase(int newPhase, List<ServerPlayer> players) {
    }

    public List<ServerPlayer> fighters() {
        List<ServerPlayer> out = new ArrayList<>();
        if (this.level() instanceof ServerLevel level) {
            for (ServerPlayer p : level.players()) {
                if (p.isAlive() && !p.isSpectator() && p.distanceTo(this) < 48) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    @Nullable
    protected ServerPlayer nearest(List<ServerPlayer> players) {
        ServerPlayer best = null;
        double d = Double.MAX_VALUE;
        for (ServerPlayer p : players) {
            double dist = p.distanceToSqr(this);
            if (dist < d) {
                d = dist;
                best = p;
            }
        }
        return best;
    }

    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        List<ServerPlayer> players = this.fighters();
        for (ServerPlayer p : players) {
            this.bar.addPlayer(p);
        }
        for (ServerPlayer p : new ArrayList<>(this.bar.getPlayers())) {
            if (!players.contains(p)) {
                this.bar.removePlayer(p);
            }
        }
        this.bar.setProgress(this.getHealth() / this.getMaxHealth());
        if (this.dyingTicks >= 0) {
            return;
        }
        if (players.isEmpty()) {
            // Plus personne : le combat s'arrête, tout le monde rentre chez soi.
            if (this.tickCount > 200 && this.arena != null) {
                this.arena.close((ServerLevel) this.level());
            }
            if (this.tickCount > 200) {
                this.discard();
            }
            return;
        }
        float hp = this.getHealth() / this.getMaxHealth();
        int want = hp > 0.66F ? 1 : hp > 0.33F ? 2 : 3;
        if (want > this.phase) {
            this.phase = want;
            this.attack = 0;
            this.onPhase(want, players);
        }
        if (this.cooldown > 0) {
            this.cooldown--;
        }
        if (this.attack != 0) {
            this.attackTicks++;
        }
        this.tickFight(players);
    }

    // ------------------------------------------------------------------ outils
    protected void lookAt(Entity e) {
        this.getLookControl().setLookAt(e, 30.0F, 30.0F);
    }

    protected void face(Vec3 pos) {
        float yaw = (float) (Mth.atan2(pos.z - this.getZ(), pos.x - this.getX()) * Mth.RAD_TO_DEG) - 90.0F;
        this.setYRot(yaw);
        this.setYBodyRot(yaw);
        this.setYHeadRot(yaw);
    }

    protected Vec3 forward() {
        float yaw = this.getYRot() * Mth.DEG_TO_RAD;
        return new Vec3(-Mth.sin(yaw), 0, Mth.cos(yaw));
    }

    protected void soundAll(Holder<SoundEvent> sound, float volume, float pitch) {
        for (ServerPlayer p : this.fighters()) {
            Scenes.sound(p, sound, this.position(), volume, pitch);
        }
    }

    protected void shakeAll(int ticks, float strength) {
        for (ServerPlayer p : this.fighters()) {
            ModNetwork.scare(p, "shake", ticks, strength);
        }
    }

    /** Dégâts de zone autour d'un point, avec projection. */
    protected void blast(Vec3 center, double radius, float damage, double push) {
        for (ServerPlayer p : this.fighters()) {
            double d = p.position().distanceTo(center);
            if (d < radius) {
                p.hurt(this.damageSources().mobAttack(this), damage);
                Vec3 away = p.position().subtract(center).multiply(1, 0, 1);
                away = away.lengthSqr() < 1.0E-4 ? new Vec3(0, 0, 1) : away.normalize();
                p.setDeltaMovement(away.x * push, 0.45, away.z * push);
                p.hurtMarked = true;
            }
        }
    }

    // ------------------------------------------------------------------ mort
    @Override
    public void die(DamageSource source) {
        if (this.dyingTicks >= 0) {
            return;
        }
        this.dyingTicks = 0;
        this.attack = 0;
        this.play(this.deathAnim());
        this.setHealth(1.0F);
        this.onDeathStart();
    }

    protected void onDeathStart() {
    }

    /** Ce que chaque joueur présent reçoit à la mort du boss. */
    protected List<net.minecraft.world.item.ItemStack> loot() {
        return List.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 4 + this.random.nextInt(3)),
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.TOTEM_OF_UNDYING),
                new net.minecraft.world.item.ItemStack(fr.copieconforme.registry.ModItems.CALM_TEA.get(), 3));
    }

    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide && this.dyingTicks >= 0) {
            this.dyingTicks++;
            this.getNavigation().stop();
            this.setDeltaMovement(Vec3.ZERO);
            if (this.dyingTicks == 70 && this.level() instanceof ServerLevel level) {
                ExperienceOrb.award(level, this.position(), 400);
                for (ServerPlayer p : this.fighters()) {
                    p.displayClientMessage(Component.translatable("copieconforme.boss.defeated"), true);
                    // La peur retombe d'un coup, et chacun repart avec sa part.
                    fr.copieconforme.haunt.Sanity.set(p, 100.0F);
                    for (net.minecraft.world.item.ItemStack loot : this.loot()) {
                        if (!p.getInventory().add(loot)) {
                            p.drop(loot, false);
                        }
                    }
                }
                this.bar.removeAllPlayers();
                if (this.arena != null) {
                    BossArena a = this.arena;
                    fr.copieconforme.haunt.Director.schedule(level.getServer(), 100, () -> a.close(level));
                }
                this.discard();
            }
        }
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.dyingTicks >= 0 && !source.is(DamageTypes.GENERIC_KILL)) {
            return false;
        }
        return super.hurt(source, amount);
    }

    @Override
    public void remove(RemovalReason reason) {
        this.bar.removeAllPlayers();
        super.remove(reason);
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
    public boolean canChangeDimensions(Level from, Level to) {
        return false;
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        return this.getBoundingBox().inflate(6.0);
    }

    @Override
    protected void playStepSound(BlockPos pos, BlockState state) {
    }

    // ------------------------------------------------------------------ GeckoLib
    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        this.controller = new AnimationController<>(this, 3, this::animate);
        controllers.add(this.controller);
    }

    private PlayState animate(AnimationState<HorrorBoss> state) {
        int seq = this.entityData.get(DATA_ANIM_SEQ);
        int anim = Mth.clamp(this.getAnim(), 0, this.anims.length - 1);
        if (seq != this.clientSeq && this.controller != null) {
            this.clientSeq = seq;
            this.controller.forceAnimationReset();
        }
        return state.setAndContinue(this.anims[anim]);
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }
}
