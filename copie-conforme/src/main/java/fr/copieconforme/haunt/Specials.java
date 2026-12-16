package fr.copieconforme.haunt;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Les frayeurs qui dépendent de l'endroit, pas du tirage au sort : regarder trop longtemps au fond d'un puits,
 * marcher sur un lac gelé. Vérifié quatre fois par seconde.
 */
public final class Specials {
    private Specials() {
    }

    public static void tick(MinecraftServer server, long now) {
        if (Director.phase(server) < 1) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!Director.eligible(player)) {
                continue;
            }
            PlayerMemory mem = Director.memory(player);
            boolean busy = Scenes.hasActive(player);
            well(player, mem, now, busy);
            ice(player, mem, now, busy);
        }
    }

    /** Une seconde à fixer l'eau d'un puits : un visage apparaît dessous (six fois sur dix). */
    private static void well(ServerPlayer player, PlayerMemory mem, long now, boolean busy) {
        if (busy || mem.onCooldown(SceneType.WELL, now)) {
            mem.wellLook = 0;
            return;
        }
        ServerLevel level = player.serverLevel();
        BlockPos water = Scenes.wellUnderLook(level, player);
        if (water == null) {
            mem.wellLook = Math.max(0, mem.wellLook - 5);
            return;
        }
        mem.wellLook += 5;
        if (mem.wellLook >= 20) {
            mem.wellLook = 0;
            if (player.getRandom().nextFloat() < 0.6F && Scenes.wellFace(level, player, water)) {
                mem.used(SceneType.WELL, now);
            } else {
                mem.cooldowns.put(SceneType.WELL, now + 600);
            }
        }
    }

    /** Cinq secondes sur un lac gelé : quelque chose vous suit dessous (quatre fois sur dix). */
    private static void ice(ServerPlayer player, PlayerMemory mem, long now, boolean busy) {
        if (busy || mem.onCooldown(SceneType.ICE, now)) {
            mem.iceTicks = 0;
            return;
        }
        ServerLevel level = player.serverLevel();
        mem.iceTicks = Scenes.onFrozenLake(level, player) ? mem.iceTicks + 5 : 0;
        if (mem.iceTicks >= 100) {
            mem.iceTicks = 0;
            if (player.getRandom().nextFloat() < 0.4F && Scenes.underIce(level, player, false)) {
                mem.used(SceneType.ICE, now);
            } else {
                mem.cooldowns.put(SceneType.ICE, now + 1200);
            }
        }
    }
}
