package fr.copieconforme.entity;

import fr.copieconforme.CCConfig;
import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.haunt.SpawnFinder;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModDamage;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModSounds;
import fr.copieconforme.story.Finale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.BossEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractCandleBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * L'Imitateur au cœur de la Copie. Ici, il peut mourir… mais seulement dans la lumière.
 * Phase 1 : il a votre visage. Phase 2 : il se dédouble (un seul est vrai). Phase 3 : sa vraie forme, enragée.
 */
public class ImitatorBoss extends ImitatorEntity {
    public static final float MAX_HP = 90.0F;

    private final ServerBossEvent bossEvent = new ServerBossEvent(Component.translatable("copieconforme.boss.name"),
            BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.NOTCHED_10);
    private final Map<UUID, Long> lastJumpscare = new HashMap<>();
    private final List<UUID> decoys = new ArrayList<>();
    @Nullable
    private UUID copied;
    private String copiedName = "";
    private int phase = 1;
    private boolean introDone;
    private int introTicks = -1;
    private int stareTicks;
    private int litTicks;
    private int attackCooldown;
    private int snuffCooldown = 200;
    private int lightCamp;
    private int idleTicks;
    private int dying;
    private int stagger;
    private int decoyWaves;
    private int decoyTimer;
    private float introYaw;

    public ImitatorBoss(EntityType<? extends ImitatorBoss> type, Level level) {
        super(type, level);
        this.bossEvent.setVisible(false);
        this.bossEvent.setDarkenScreen(true);
    }

    public static AttributeSupplier.Builder createBossAttributes() {
        return ImitatorEntity.createAttributes()
                .add(Attributes.MAX_HEALTH, MAX_HP)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.5)
                .add(Attributes.FOLLOW_RANGE, 96.0);
    }

    /** Il attend au milieu de l'arène, de dos, avec le visage de ce joueur. */
    public void setupBoss(ServerPlayer face, float yaw) {
        this.copied = face.getUUID();
        this.copiedName = face.getGameProfile().getName();
        this.disguiseAsPlayer(this.copied, this.copiedName, true);
        this.setupScene(face, false, Mode.IDLE, Integer.MAX_VALUE);
        this.introYaw = yaw;
        this.setYRot(yaw);
        this.setYHeadRot(yaw);
        this.setYBodyRot(yaw);
        this.setHealth(MAX_HP);
    }

    public int getPhase() {
        return this.phase;
    }

    public boolean isDying() {
        return this.dying > 0;
    }

    // ------------------------------------------------------------------ IA
    @Override
    protected void customServerAiStep() {
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        this.bossEvent.setProgress(Mth.clamp(this.getHealth() / this.getMaxHealth(), 0.0F, 1.0F));
        if (this.tickCount % 20 == 0) {
            this.syncBossBar(level);
        }
        if (this.dying > 0) {
            this.tickDeath(level);
            return;
        }
        if (this.litTicks > 0) {
            this.litTicks--;
            if (this.litTicks == 0) {
                this.setGlowingTag(false);
            }
        }
        if (this.attackCooldown > 0) {
            this.attackCooldown--;
        }
        ServerPlayer target = this.nearestPlayer(level, 64.0);
        if (target == null) {
            this.getNavigation().stop();
            if (++this.idleTicks > 600) {
                this.vanish();
            }
            return;
        }
        this.idleTicks = 0;
        if (!this.introDone) {
            this.tickIntro(level, target);
            return;
        }
        if (this.getForm() == Form.PLAYER && this.tickCount % 40 == 0) {
            this.refreshHeldItem();
        }
        if (this.stagger > 0) {
            this.stagger--;
            this.getNavigation().stop();
            this.lookAt(target);
            if (this.stagger == 0) {
                this.setAnim(ANIM_RUN);
            }
            return;
        }
        this.checkPhase(level);
        this.tickFight(level, target);
    }

    /** De dos, immobile. Quand on s'approche ou qu'on le fixe trop longtemps, sa tête se retourne d'un coup. */
    private void tickIntro(ServerLevel level, ServerPlayer target) {
        this.getNavigation().stop();
        if (this.introTicks < 0) {
            this.setYRot(this.introYaw);
            this.setYHeadRot(this.introYaw);
            this.setYBodyRot(this.introYaw);
            this.stareTicks = this.isSeenBy(target, 0.93) ? this.stareTicks + 1 : 0;
            if (this.distanceTo(target) < 9.0 || this.stareTicks > 30) {
                this.introTicks = 0;
                float yaw = (float) (Mth.atan2(target.getZ() - this.getZ(), target.getX() - this.getX()) * Mth.RAD_TO_DEG) - 90.0F;
                this.setYHeadRot(yaw);
                for (ServerPlayer p : this.playersAround(level, 48.0)) {
                    Scenes.sound(p, ModSounds.STING, p.position(), 1.2F, 0.7F);
                    ModNetwork.scare(p, "shake", 20, 0.8F);
                }
                Scenes.sound(target, Scenes.french(target) ? ModSounds.VOICE_BOSS_FR : ModSounds.VOICE_BOSS_EN, this.getEyePosition(), 1.4F, 1.0F);
            }
            return;
        }
        this.lookAt(target);
        if (++this.introTicks >= 30) {
            this.introDone = true;
            this.bossEvent.setVisible(true);
            this.syncBossBar(level);
            this.setAnim(ANIM_RUN);
        }
    }

    private void tickFight(ServerLevel level, ServerPlayer target) {
        double dist = this.distanceTo(target);
        double speed = switch (this.phase) {
            case 1 -> 1.05;
            case 2 -> 1.1;
            default -> 1.3;
        };
        if (this.litTicks > 0) {
            speed *= 0.55;
        }
        this.lookAt(target);
        this.updateHunched();
        if (dist < 2.2 && this.attackCooldown == 0) {
            this.hit(target);
            this.attackCooldown = this.phase == 3 ? 18 : 26;
            return;
        }
        // Il refuse la lumière… sauf si vous vous y cachez trop longtemps : alors il fonce quand même.
        boolean targetLit = this.lightAt(target.blockPosition()) >= REPEL_LIGHT || this.lightAt(target.blockPosition().above()) >= REPEL_LIGHT;
        this.lightCamp = targetLit ? this.lightCamp + 1 : 0;
        Vec3 dir = target.position().subtract(this.position()).multiply(1, 0, 1);
        BlockPos ahead = BlockPos.containing(this.position().add(dir.lengthSqr() > 1.0E-4 ? dir.normalize().scale(1.5) : Vec3.ZERO));
        boolean blocked = this.lightAt(ahead) >= REPEL_LIGHT && this.lightCamp < 140 && !this.isLit();
        if (blocked) {
            this.getNavigation().stop();
            this.setAnim(this.getForm() == Form.TRUE ? ANIM_STARE : ANIM_AUTO);
        } else {
            if (this.tickCount % 5 == 0) {
                this.getNavigation().moveTo(target, speed);
            }
            this.setAnim(ANIM_RUN);
        }
        if (this.tickCount % 70 == 0) {
            this.playToViewers(ModSounds.RUN, 1.2F, 0.9F + this.random.nextFloat() * 0.2F, 40);
        }
        if (dist < 10 && this.tickCount % 50 == 0) {
            this.playToViewers(ModSounds.BREATH, 1.0F, 0.85F + this.random.nextFloat() * 0.3F, 24);
        }
        if (this.phase == 3 && --this.snuffCooldown <= 0) {
            this.snuffAround(level, target, 7);
            this.snuffCooldown = 240;
            this.playToViewers(ModSounds.FAR_SCREAM, 1.6F, 1.1F, 64);
        }
        if (this.phase == 2) {
            this.tickDecoys(level);
        }
    }

    private void hit(ServerPlayer target) {
        this.swing(InteractionHand.MAIN_HAND);
        if (this.getForm() == Form.TRUE) {
            this.setAnim(ANIM_ATTACK);
        }
        Holder<DamageType> type = this.level().registryAccess().registryOrThrow(Registries.DAMAGE_TYPE).getHolderOrThrow(ModDamage.COPIED);
        float damage = this.phase == 1 ? 5.0F : this.phase == 2 ? 6.0F : 7.0F;
        target.hurt(new DamageSource(type, this), damage);
        target.knockback(0.9, this.getX() - target.getX(), this.getZ() - target.getZ());
        target.hurtMarked = true;
        Long last = this.lastJumpscare.get(target.getUUID());
        if (CCConfig.COMMON.jumpscares.get() && (last == null || this.tickCount - last > 300)) {
            ModNetwork.scare(target, "jumpscare", 22, 1.0F);
            this.lastJumpscare.put(target.getUUID(), (long) this.tickCount);
        } else {
            ModNetwork.scare(target, "shake", 14, 0.8F);
            Scenes.sound(target, ModSounds.SCREAM, this.position(), 0.7F, 1.1F);
        }
    }

    private void checkPhase(ServerLevel level) {
        float hp = this.getHealth();
        if (this.phase == 1 && hp <= MAX_HP * 2.0F / 3.0F) {
            this.enterPhase2(level);
        } else if (this.phase == 2 && hp <= MAX_HP / 3.0F) {
            this.enterPhase3(level);
        }
    }

    /** Pour les tests et le tournage : sauter directement à une phase. */
    public void forcePhase(int target) {
        if (!(this.level() instanceof ServerLevel level) || this.dying > 0) {
            return;
        }
        this.introDone = true;
        this.bossEvent.setVisible(true);
        if (target >= 2 && this.phase < 2) {
            this.setHealth(MAX_HP * 2.0F / 3.0F - 1.0F);
            this.enterPhase2(level);
        }
        if (target >= 3 && this.phase < 3) {
            this.setHealth(MAX_HP / 3.0F - 1.0F);
            this.enterPhase3(level);
        }
    }

    /** Il se dédouble : plusieurs « vous », un seul est vrai. La Lanterne fait hurler les faux. */
    private void enterPhase2(ServerLevel level) {
        this.phase = 2;
        this.puff(16);
        this.playToViewers(ModSounds.REVEAL, 1.3F, 1.1F, 48);
        for (ServerPlayer p : this.playersAround(level, 64.0)) {
            ModNetwork.scare(p, "glitch", 10, 1.0F);
        }
        this.spawnDecoys(level);
        this.stagger = 10;
    }

    private void spawnDecoys(ServerLevel level) {
        List<ServerPlayer> players = this.playersAround(level, 64.0);
        if (players.isEmpty() || this.copied == null) {
            return;
        }
        this.decoyWaves++;
        this.decoyTimer = 0;
        int count = Mth.clamp(players.size() + 2, 3, 6);
        List<Vec3> spots = new ArrayList<>();
        for (int i = 0; i < count * 4 && spots.size() < count; i++) {
            double a = this.random.nextDouble() * Math.PI * 2;
            double r = 5 + this.random.nextDouble() * 6;
            BlockPos ground = SpawnFinder.groundNear(level, BlockPos.containing(this.getX() + Math.cos(a) * r, this.getY(), this.getZ() + Math.sin(a) * r), players.get(0));
            if (ground != null) {
                spots.add(Vec3.atBottomCenterOf(ground));
            }
        }
        for (Vec3 spot : spots) {
            ImitatorEntity decoy = ModEntities.IMITATOR.get().create(level);
            if (decoy == null) {
                continue;
            }
            decoy.moveTo(spot.x, spot.y, spot.z, this.random.nextFloat() * 360.0F, 0.0F);
            decoy.disguiseAsPlayer(this.copied, this.copiedName, true);
            decoy.setupScene(players.get(this.random.nextInt(players.size())), false, Mode.DECOY, 1200);
            level.addFreshEntity(decoy);
            this.decoys.add(decoy.getUUID());
        }
        // Le vrai change de place avec l'un d'eux.
        if (!spots.isEmpty()) {
            Vec3 swap = spots.get(this.random.nextInt(spots.size()));
            Vec3 here = this.position();
            this.teleportTo(swap.x, swap.y, swap.z);
            ImitatorEntity first = this.decoy(level, 0);
            if (first != null) {
                first.teleportTo(here.x, here.y, here.z);
            }
        }
    }

    @Nullable
    private ImitatorEntity decoy(ServerLevel level, int index) {
        if (index >= this.decoys.size()) {
            return null;
        }
        return level.getEntity(this.decoys.get(index)) instanceof ImitatorEntity e && e.isAlive() ? e : null;
    }

    private void tickDecoys(ServerLevel level) {
        this.decoys.removeIf(id -> !(level.getEntity(id) instanceof ImitatorEntity e) || !e.isAlive());
        if (this.decoys.size() < 2 && ++this.decoyTimer > 300 && this.decoyWaves < 3) {
            this.spawnDecoys(level);
        }
    }

    private void clearDecoys(ServerLevel level) {
        for (UUID id : this.decoys) {
            if (level.getEntity(id) instanceof ImitatorEntity e) {
                e.vanish();
            }
        }
        this.decoys.clear();
    }

    /** Sa vraie forme : plus rapide, et il éteint les lumières autour de vous. */
    private void enterPhase3(ServerLevel level) {
        this.phase = 3;
        this.clearDecoys(level);
        this.puff(20);
        this.trueForm(true);
        this.setAnim(ANIM_REVEAL);
        this.stagger = 25;
        this.snuffCooldown = 120;
        this.playToViewers(ModSounds.REVEAL, 1.5F, 0.8F, 48);
        for (ServerPlayer p : this.playersAround(level, 64.0)) {
            Scenes.sound(p, ModSounds.FAR_SCREAM, this.position(), 2.0F, 0.9F);
            ModNetwork.scare(p, "shake", 30, 1.0F);
        }
    }

    /** Éteint torches, lanternes, bougies et feux de camp près du joueur visé. */
    private void snuffAround(ServerLevel level, ServerPlayer target, int radius) {
        int done = 0;
        BlockPos center = target.blockPosition();
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-radius, -3, -radius), center.offset(radius, 3, radius))) {
            if (done >= 4) {
                break;
            }
            BlockState s = level.getBlockState(pos);
            boolean changed = true;
            if (s.is(Blocks.TORCH) || s.is(Blocks.WALL_TORCH) || s.is(Blocks.SOUL_TORCH) || s.is(Blocks.SOUL_WALL_TORCH)
                    || s.is(Blocks.LANTERN) || s.is(Blocks.SOUL_LANTERN)) {
                level.removeBlock(pos, false);
            } else if (s.getBlock() instanceof AbstractCandleBlock && s.getValue(AbstractCandleBlock.LIT)) {
                level.setBlock(pos, s.setValue(AbstractCandleBlock.LIT, false), 3);
            } else if (s.getBlock() instanceof CampfireBlock && s.getValue(CampfireBlock.LIT)) {
                level.setBlock(pos, s.setValue(CampfireBlock.LIT, false), 3);
            } else {
                changed = false;
            }
            if (changed) {
                done++;
                level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.7F, 1.4F);
                level.sendParticles(ParticleTypes.SMOKE, pos.getX() + 0.5, pos.getY() + 0.6, pos.getZ() + 0.5, 8, 0.1, 0.1, 0.1, 0.01);
            }
        }
    }

    // ------------------------------------------------------------------ dégâts : seulement dans la lumière
    public boolean isLit() {
        return this.litTicks > 0 || this.lightAt(this.blockPosition()) >= REPEL_LIGHT || this.lightAt(this.blockPosition().above()) >= REPEL_LIGHT;
    }

    @Override
    public void onLanternLight(ServerPlayer player) {
        if (this.dying > 0 || !this.introDone) {
            return;
        }
        if (this.litTicks == 0) {
            this.playToViewers(ModSounds.FLEE, 1.0F, 1.0F, 32);
        }
        this.litTicks = 30;
        if (this.phase == 2) {
            this.setGlowingTag(true);
        }
    }

    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        if (source.is(DamageTypes.GENERIC_KILL) || source.is(DamageTypes.FELL_OUT_OF_WORLD)) {
            return false;
        }
        return this.dying > 0 || !(source.getEntity() instanceof net.minecraft.world.entity.player.Player);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide) {
            return false;
        }
        if (source.is(DamageTypes.GENERIC_KILL) || source.is(DamageTypes.FELL_OUT_OF_WORLD)) {
            return this.livingHurt(source, amount);
        }
        if (!(source.getEntity() instanceof ServerPlayer player) || this.dying > 0) {
            return false;
        }
        if (!this.introDone) {
            return false;
        }
        if (!this.isLit()) {
            // Dans le noir, il ne meurt pas : il rit.
            Scenes.sound(player, ModSounds.BOSS_LAUGH, this.getEyePosition(), 1.0F, 0.9F + this.random.nextFloat() * 0.2F);
            Finale.darkHint(player);
            if (this.level() instanceof ServerLevel level) {
                level.sendParticles(ParticleTypes.SMOKE, this.getX(), this.getY() + 1.2, this.getZ(), 8, 0.2, 0.4, 0.2, 0.01);
            }
            return false;
        }
        if (this.getHealth() - amount <= 1.0F) {
            this.setHealth(1.0F);
            this.startDeath();
            return true;
        }
        boolean hurt = this.livingHurt(source, amount);
        if (hurt) {
            this.playToViewers(ModSounds.FLEE, 1.0F, 1.3F, 32);
        }
        return hurt;
    }

    /** Sa mort : il se fige, hurle, et part en fumée. Puis la Copie s'effondre. */
    public void startDeath() {
        if (this.dying > 0 || !(this.level() instanceof ServerLevel level)) {
            return;
        }
        this.dying = 1;
        this.introDone = true;
        this.getNavigation().stop();
        this.clearDecoys(level);
        if (this.getForm() != Form.TRUE) {
            this.trueForm(true);
        }
        this.setAnim(ANIM_REVEAL);
        for (ServerPlayer p : this.playersAround(level, 80.0)) {
            Scenes.sound(p, ModSounds.SCREAM, this.position(), 1.6F, 0.7F);
            ModNetwork.scare(p, "shake", 60, 1.0F);
            ModNetwork.scare(p, "flash", 10, 0.6F);
        }
    }

    private void tickDeath(ServerLevel level) {
        this.dying++;
        this.getNavigation().stop();
        level.sendParticles(ParticleTypes.LARGE_SMOKE, this.getX(), this.getY() + 1.5, this.getZ(), 6, 0.4, 0.8, 0.4, 0.02);
        level.sendParticles(ParticleTypes.SOUL, this.getX(), this.getY() + 1.5, this.getZ(), 2, 0.3, 0.8, 0.3, 0.04);
        if (this.dying == 45) {
            for (ServerPlayer p : this.playersAround(level, 96.0)) {
                Scenes.sound(p, ModSounds.FAR_SCREAM, this.position(), 2.5F, 0.6F);
            }
        }
        if (this.dying >= 70) {
            this.puff(60);
            BlockPos where = this.blockPosition();
            this.bossEvent.removeAllPlayers();
            this.discard();
            Finale.onBossDefeated(level, where);
        }
    }

    // ------------------------------------------------------------------ outils
    @Nullable
    private ServerPlayer nearestPlayer(ServerLevel level, double range) {
        ServerPlayer best = null;
        double bestDist = range * range;
        for (ServerPlayer p : level.players()) {
            if (p.isSpectator() || p.isCreative() || !p.isAlive()) {
                continue;
            }
            double d = p.distanceToSqr(this);
            if (d < bestDist) {
                bestDist = d;
                best = p;
            }
        }
        return best;
    }

    private List<ServerPlayer> playersAround(ServerLevel level, double range) {
        return level.players().stream().filter(p -> !p.isSpectator() && p.distanceToSqr(this) < range * range).toList();
    }

    private void syncBossBar(ServerLevel level) {
        for (ServerPlayer p : level.getServer().getPlayerList().getPlayers()) {
            if (this.introDone && p.level() == level && p.distanceToSqr(this) < 80 * 80) {
                this.bossEvent.addPlayer(p);
            } else {
                this.bossEvent.removePlayer(p);
            }
        }
    }

    @Override
    public void remove(Entity.RemovalReason reason) {
        this.bossEvent.removeAllPlayers();
        super.remove(reason);
    }
}
