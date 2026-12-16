package fr.copieconforme.boss;

import fr.copieconforme.entity.ImitatorEntity;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Le Marionnettiste géant, dans son théâtre.
 * Phase 1 : suspendu dans les cintres, il fait danser ses pantins (des Imitateurs) ; seules les flèches coupent
 * ses fils (il donne un arc à chacun en entrant).
 * Phase 2 : ses fils prennent votre caméra et vos pas, il vous attire jusqu'à lui, puis frappe.
 * Phase 3 : il descend lui-même sur scène : on peut enfin le frapper, mais il frappe plus vite.
 */
public class MarionnettisteBoss extends HorrorBoss {
    private static final String[] ANIMS = {"idle", "descend", "puppets", "control", "slam", "laugh", "hurt", "death"};
    private static final boolean[] LOOPS = {true, false, false, true, false, false, false, false};
    private static final int A_PUPPETS = 1;
    private static final int A_CONTROL = 2;
    private static final int A_SLAM = 3;
    private static final int A_DESCEND = 4;
    public static final double EYES = 4.1;

    private static final EntityDataAccessor<Optional<UUID>> DATA_CONTROLLED = SynchedEntityData.defineId(MarionnettisteBoss.class, EntityDataSerializers.OPTIONAL_UUID);
    private double hoverY = Double.NaN;
    private boolean armed;

    public MarionnettisteBoss(EntityType<? extends MarionnettisteBoss> type, Level level) {
        super(type, level, "marionnettiste_geant", ANIMS, LOOPS, BossEvent.BossBarColor.PURPLE);
        this.setNoGravity(true);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_CONTROLLED, Optional.empty());
    }

    /** Le joueur dont il tient la tête par ses fils (le client les dessine). */
    public Optional<UUID> getControlled() {
        return this.entityData.get(DATA_CONTROLLED);
    }

    @Override
    protected int idleAnim() {
        return 0;
    }

    @Override
    protected int deathAnim() {
        return 7;
    }

    @Override
    protected void onPhase(int newPhase, List<ServerPlayer> players) {
        this.entityData.set(DATA_CONTROLLED, Optional.empty());
        if (newPhase == 3) {
            this.startAttack(A_DESCEND, 5);
            this.soundAll(ModSounds.PUPPET_LAUGH, 2.0F, 0.6F);
        } else {
            this.soundAll(ModSounds.PUPPET_LAUGH, 1.6F, 0.9F);
        }
    }

    @Override
    protected void tickFight(List<ServerPlayer> players) {
        this.setNoGravity(true);
        this.getNavigation().stop();
        if (Double.isNaN(this.hoverY)) {
            this.hoverY = this.getY();
        }
        if (!this.armed) {
            // Une arme pour couper les fils.
            this.armed = true;
            for (ServerPlayer p : players) {
                p.getInventory().add(new ItemStack(Items.BOW));
                p.getInventory().add(new ItemStack(Items.ARROW, 32));
            }
            this.startAttack(A_PUPPETS, 1);
        }
        // Il flotte dans les cintres, puis descend sur scène en phase 3.
        double want = this.phase == 3 ? this.hoverY - 4.0 : this.hoverY + Math.sin(this.tickCount * 0.05) * 0.3;
        this.setDeltaMovement(Vec3.ZERO);
        this.setPos(this.getX(), this.getY() + (want - this.getY()) * 0.05, this.getZ());
        ServerPlayer near = this.nearest(players);
        if (near == null) {
            return;
        }
        if (this.attack != A_CONTROL) {
            this.face(near.position());
        }
        switch (this.attack) {
            case 0 -> {
                if (this.cooldown > 0) {
                    return;
                }
                float r = this.random.nextFloat();
                if (this.phase >= 2 && r < 0.45F) {
                    ServerPlayer v = players.get(this.random.nextInt(players.size()));
                    this.entityData.set(DATA_CONTROLLED, Optional.of(v.getUUID()));
                    ModNetwork.scare(v, "lookat", 90, 3.0F, this.getId() + ":" + EYES);
                    this.startAttack(A_CONTROL, 3);
                    this.soundAll(ModSounds.PUPPET_CREAK, 1.6F, 0.7F);
                } else if (near.distanceTo(this) < 7.0 || (this.phase == 3 && r < 0.75F)) {
                    this.startAttack(A_SLAM, 4);
                } else {
                    this.startAttack(A_PUPPETS, 2);
                }
            }
            case A_PUPPETS -> {
                if (this.attackTicks == 15 && this.level() instanceof ServerLevel level) {
                    int alive = level.getEntitiesOfClass(ImitatorEntity.class, this.getBoundingBox().inflate(40)).size();
                    for (int i = alive; i < Math.min(3, alive + 2); i++) {
                        ImitatorEntity im = ModEntities.IMITATOR.get().create(level);
                        if (im == null) {
                            continue;
                        }
                        ServerPlayer t = players.get(this.random.nextInt(players.size()));
                        Vec3 p = this.position().add(this.forward().scale(3.0)).add((i - 1) * 2.5, -this.getY() + this.hoverY - 5.0, 0);
                        im.moveTo(p.x, Math.max(p.y, this.hoverY - 6.0), p.z, this.getYRot(), 0.0F);
                        im.trueForm(false);
                        im.setupScene(t, false, ImitatorEntity.Mode.CHASE, 500);
                        level.addFreshEntity(im);
                    }
                    this.soundAll(ModSounds.PUPPET_LAUGH, 1.4F, 1.2F);
                }
                if (this.attackTicks >= 30) {
                    this.endAttack(this.phase == 1 ? 100 : 140);
                }
            }
            case A_CONTROL -> {
                ServerPlayer v = this.getControlled().map(id -> this.level().getPlayerByUUID(id)).filter(p -> p instanceof ServerPlayer)
                        .map(p -> (ServerPlayer) p).orElse(null);
                if (v == null || !v.isAlive()) {
                    this.entityData.set(DATA_CONTROLLED, Optional.empty());
                    this.endAttack(30);
                    return;
                }
                this.face(v.position());
                // Ses fils tirent vos pas vers lui.
                Vec3 to = new Vec3(this.getX() - v.getX(), 0, this.getZ() - v.getZ());
                if (to.length() > 3.0) {
                    Vec3 pull = to.normalize().scale(0.13);
                    v.setDeltaMovement(pull.x, v.getDeltaMovement().y, pull.z);
                    v.hurtMarked = true;
                }
                if (this.attackTicks % 20 == 0) {
                    ModNetwork.scare(v, "shake", 8, 0.3F);
                }
                if (this.attackTicks >= 80) {
                    this.entityData.set(DATA_CONTROLLED, Optional.empty());
                    ModNetwork.scare(v, "lookat", 0, 0.0F, "");
                    this.startAttack(A_SLAM, 4);
                }
            }
            case A_SLAM -> {
                if (this.attackTicks == 12) {
                    Vec3 hit = this.position().add(this.forward().scale(3.5));
                    this.blast(new Vec3(hit.x, near.getY(), hit.z), 4.5, this.phase == 3 ? 9.0F : 7.0F, 1.4);
                    this.shakeAll(14, 0.9F);
                    this.soundAll(ModSounds.STORY_RUMBLE, 1.2F, 1.4F);
                }
                if (this.attackTicks >= 22) {
                    this.endAttack(this.phase == 3 ? 25 : 45);
                }
            }
            case A_DESCEND -> {
                if (this.attackTicks >= 50) {
                    this.endAttack(30);
                }
            }
            default -> this.endAttack(30);
        }
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (!this.level().isClientSide && this.phase < 3 && !(source.getDirectEntity() instanceof Projectile) && !source.is(net.minecraft.tags.DamageTypeTags.IS_PROJECTILE) && !source.is(DamageTypes.GENERIC_KILL)) {
            // Trop haut, et ses fils le retiennent : il rit.
            if (this.tickCount % 10 == 0) {
                this.soundAll(ModSounds.PUPPET_LAUGH, 1.0F, 1.3F);
            }
            return false;
        }
        boolean hit = super.hurt(source, amount);
        if (hit && this.attack == 0 && this.dyingTicks < 0) {
            this.play(6);
        }
        return hit;
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        return this.getBoundingBox().inflate(8.0);
    }
}
