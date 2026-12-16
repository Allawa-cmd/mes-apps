package fr.copieconforme.boss;

import fr.copieconforme.entity.PlayerGrip;
import fr.copieconforme.entity.TreeMimic;
import fr.copieconforme.entity.TreeShape;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.BossEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Le Roi-Arbre, dans sa forêt morte.
 * Phase 1 : il plante ses racines et en fait jaillir sous vos pieds.
 * Phase 2 : il se dresse sur ses six pattes, charge, griffe, attrape un joueur et le soulève jusqu'à sa bouche.
 * Phase 3 : il fait pousser des arbres qui sourient et se régénère… sauf s'il brûle. Il faut le brûler.
 */
public class RoiArbreBoss extends HorrorBoss {
    private static final String[] ANIMS = {"idle", "roots", "walk", "charge", "swipe", "grab", "summon", "burn", "death"};
    private static final boolean[] LOOPS = {true, false, true, true, false, false, false, true, false};
    private static final int A_ROOTS = 1;
    private static final int A_SWIPE = 2;
    private static final int A_GRAB = 3;
    private static final int A_CHARGE = 4;
    private static final int A_SUMMON = 5;
    public static final double EYES = 5.77;

    private final List<Vec3> marks = new ArrayList<>();
    @Nullable
    private ServerPlayer victim;

    public RoiArbreBoss(EntityType<? extends RoiArbreBoss> type, Level level) {
        super(type, level, "roi_arbre", ANIMS, LOOPS, BossEvent.BossBarColor.GREEN);
    }

    @Override
    protected int idleAnim() {
        return 0;
    }

    @Override
    protected int deathAnim() {
        return 8;
    }

    @Override
    protected void onPhase(int newPhase, List<ServerPlayer> players) {
        if (newPhase == 3) {
            this.startAttack(A_SUMMON, 6);
        } else {
            this.soundAll(ModSounds.TREE_ROOTS, 2.0F, 0.6F);
            this.shakeAll(25, 0.9F);
        }
        this.soundAll(ModSounds.TREE_SCREAM, 2.0F, 0.7F);
    }

    @Override
    protected void tickFight(List<ServerPlayer> players) {
        ServerPlayer near = this.nearest(players);
        if (near == null) {
            return;
        }
        double dist = near.distanceTo(this);
        // Phase 3 : il repousse, sauf s'il brûle.
        if (this.phase == 3 && this.tickCount % 20 == 0) {
            if (this.isOnFire()) {
                if (this.attack == 0) {
                    this.play(7);
                }
            } else {
                this.heal(2.0F);
            }
        }
        switch (this.attack) {
            case 0 -> {
                this.lookAt(near);
                boolean moving = this.phase >= 2 && dist > 4.0;
                if (moving) {
                    if (this.tickCount % 5 == 0) {
                        this.getNavigation().moveTo(near, 1.0);
                    }
                    if (this.getAnim() != 2 && !this.isOnFire()) {
                        this.play(2);
                    }
                } else {
                    this.getNavigation().stop();
                    if (this.getAnim() == 2) {
                        this.play(0);
                    }
                }
                if (this.cooldown > 0) {
                    return;
                }
                if (this.phase >= 2 && dist < 4.5) {
                    if (this.random.nextFloat() < 0.4F) {
                        this.victim = near;
                        this.startAttack(A_GRAB, 5);
                    } else {
                        this.startAttack(A_SWIPE, 4);
                    }
                } else if (this.phase >= 2 && dist > 10 && this.random.nextFloat() < 0.5F) {
                    this.startAttack(A_CHARGE, 3);
                    this.soundAll(ModSounds.TREE_SKITTER, 2.0F, 0.7F);
                } else {
                    this.startAttack(A_ROOTS, 1);
                    this.marks.clear();
                }
            }
            case A_ROOTS -> this.tickRoots(players);
            case A_SWIPE -> {
                this.getNavigation().stop();
                this.lookAt(near);
                if (this.attackTicks == 9) {
                    for (ServerPlayer p : players) {
                        Vec3 to = p.position().subtract(this.position());
                        if (to.length() < 5.0 && to.normalize().dot(this.forward()) > 0.2) {
                            p.hurt(this.damageSources().mobAttack(this), 8.0F);
                            p.setDeltaMovement(to.normalize().x * 1.6, 0.5, to.normalize().z * 1.6);
                            p.hurtMarked = true;
                        }
                    }
                    this.soundAll(ModSounds.TREE_CREAK, 1.6F, 1.4F);
                }
                if (this.attackTicks >= 16) {
                    this.endAttack(30);
                }
            }
            case A_CHARGE -> {
                this.face(near.position());
                if (this.attackTicks % 3 == 0) {
                    this.getNavigation().moveTo(near, 1.9);
                }
                if (dist < 2.8) {
                    near.hurt(this.damageSources().mobAttack(this), 8.0F);
                    Vec3 to = near.position().subtract(this.position()).normalize();
                    near.setDeltaMovement(to.x * 2.0, 0.6, to.z * 2.0);
                    near.hurtMarked = true;
                    this.shakeAll(15, 1.0F);
                    this.endAttack(40);
                } else if (this.attackTicks > 50) {
                    this.endAttack(30);
                }
            }
            case A_GRAB -> this.tickGrab();
            case A_SUMMON -> {
                this.getNavigation().stop();
                if (this.attackTicks == 25 && this.level() instanceof ServerLevel level) {
                    for (int i = 0; i < 3; i++) {
                        double a = this.random.nextDouble() * Math.PI * 2;
                        BlockPos base = BlockPos.containing(this.getX() + Math.cos(a) * 9, this.getY(), this.getZ() + Math.sin(a) * 9);
                        TreeMimic tree = ModEntities.TREE_MIMIC.get().create(level);
                        if (tree != null) {
                            tree.setup(near, TreeShape.synthetic(Blocks.DARK_OAK_LOG.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState()), base, false);
                            level.addFreshEntity(tree);
                        }
                    }
                    this.shakeAll(30, 1.0F);
                }
                if (this.attackTicks >= 40) {
                    this.endAttack(50);
                }
            }
            default -> this.endAttack(30);
        }
    }

    /** Il plante ses racines ; une seconde plus tard, elles jaillissent là où vous étiez. */
    private void tickRoots(List<ServerPlayer> players) {
        this.getNavigation().stop();
        if (!(this.level() instanceof ServerLevel level)) {
            return;
        }
        if (this.attackTicks == 12) {
            for (ServerPlayer p : players) {
                this.marks.add(p.position());
            }
            this.soundAll(ModSounds.TREE_ROOTS, 1.8F, 0.8F);
        }
        if (this.attackTicks > 12 && this.attackTicks < 30) {
            for (Vec3 m : this.marks) {
                level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.ROOTED_DIRT.defaultBlockState()), m.x, m.y + 0.1, m.z, 6, 0.6, 0.05, 0.6, 0.05);
            }
        }
        if (this.attackTicks == 30) {
            for (Vec3 m : this.marks) {
                level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, Blocks.MANGROVE_ROOTS.defaultBlockState()), m.x, m.y + 0.6, m.z, 60, 0.5, 0.8, 0.5, 0.2);
                level.playSound(null, m.x, m.y, m.z, SoundEvents.ROOTED_DIRT_BREAK, SoundSource.HOSTILE, 1.5F, 0.6F);
                for (ServerPlayer p : players) {
                    if (p.position().distanceTo(m) < 1.7) {
                        p.hurt(this.damageSources().mobAttack(this), 6.0F);
                        p.setDeltaMovement(p.getDeltaMovement().x, 1.0, p.getDeltaMovement().z);
                        p.hurtMarked = true;
                    }
                }
            }
            this.shakeAll(10, 0.6F);
        }
        if (this.attackTicks >= 38) {
            this.endAttack(this.phase == 1 ? 60 : 80);
        }
    }

    /** Une griffe vous saisit et vous monte jusqu'à son visage ; la bouche s'ouvre ; elle croque, puis jette. */
    private void tickGrab() {
        this.getNavigation().stop();
        ServerPlayer v = this.victim;
        if (v == null || !v.isAlive()) {
            this.endAttack(30);
            return;
        }
        this.face(v.position());
        if (this.attackTicks == 6) {
            ModNetwork.scare(v, "lookat", 56, 0.0F, this.getId() + ":" + EYES);
            this.soundAll(ModSounds.TREE_GIGGLE, 1.8F, 0.7F);
        }
        if (this.attackTicks >= 6 && this.attackTicks < 50) {
            float f = Math.min(1.0F, (this.attackTicks - 6) / 18.0F);
            Vec3 hold = this.position().add(this.forward().scale(2.9 - f * 1.3)).add(0, f * 4.0, 0);
            PlayerGrip.hold(v, hold);
        }
        if (this.attackTicks == 50) {
            ModNetwork.scare(v, "jumpscare", 22, 1.0F, "tree");
            PlayerGrip.toss(v, this.forward(), 10.0F, this.damageSources().mobAttack(this));
            ModNetwork.scare(v, "lookat", 0, 0.0F, "");
            this.endAttack(60);
        }
    }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (stack.is(Items.FLINT_AND_STEEL) || stack.is(Items.FIRE_CHARGE) || stack.is(Items.TORCH) || stack.is(Items.SOUL_TORCH)) {
            if (!this.level().isClientSide) {
                this.igniteForSeconds(10.0F);
                this.level().playSound(null, this.blockPosition(), SoundEvents.FLINTANDSTEEL_USE, SoundSource.PLAYERS, 1.0F, 1.0F);
            }
            return InteractionResult.sidedSuccess(this.level().isClientSide);
        }
        return super.mobInteract(player, hand);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        boolean fire = source.is(DamageTypeTags.IS_FIRE);
        boolean axe = source.getEntity() instanceof Player p && p.getMainHandItem().getItem() instanceof AxeItem;
        return super.hurt(source, fire ? amount * 3.0F : axe ? amount * 2.0F : amount * 0.6F);
    }

    @Override
    public boolean fireImmune() {
        return false;
    }
}
