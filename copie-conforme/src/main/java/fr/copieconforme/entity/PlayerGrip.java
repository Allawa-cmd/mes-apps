package fr.copieconforme.entity;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/** Tenir un joueur en l'air devant un visage (l'Arbre, l'Affamé), puis le jeter. */
public final class PlayerGrip {
    private PlayerGrip() {
    }

    /** Replacé à cet endroit à chaque tick, sans toucher à sa caméra (le client la verrouille lui-même). */
    public static void hold(ServerPlayer player, Vec3 pos) {
        player.connection.teleport(pos.x, pos.y, pos.z, 0.0F, 0.0F, EnumSet.of(RelativeMovement.X_ROT, RelativeMovement.Y_ROT));
        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0.0F;
    }

    /** Le lâche et le projette en arrière. */
    public static void toss(ServerPlayer player, Vec3 dir, float damage, DamageSource source) {
        player.fallDistance = 0.0F;
        player.hurt(source, damage);
        player.setDeltaMovement(dir.x * 1.5, 0.55, dir.z * 1.5);
        player.hurtMarked = true;
    }
}
