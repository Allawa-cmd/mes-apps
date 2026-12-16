package fr.copieconforme.haunt;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Ce que l'Imitateur sait d'un joueur. Tout reste en mémoire vive : rien n'est écrit sur le disque.
 */
public class PlayerMemory {
    private static final int MAX_POSITIONS = 600;

    public long nextScare;
    public long nextHunt;
    public int alerts;
    public final Map<SceneType, Long> cooldowns = new EnumMap<>(SceneType.class);
    @Nullable
    public SceneType lastScene;
    @Nullable
    public UUID activeImitator;
    /** Combien de fois le Grand Mince s'est montré (la troisième, il est à la fenêtre). */
    public int tallSightings;
    /** Depuis combien de ticks il regarde au fond d'un puits / il marche sur un lac gelé. */
    public int wellLook;
    public int iceTicks;
    /** Dernière phase envoyée à son client (-99 = à renvoyer). */
    public int sentPhase = -99;

    /** Une position par seconde sur les 10 dernières minutes (pour refaire votre chemin). */
    public final ArrayDeque<PosRecord> positions = new ArrayDeque<>();
    /** Vos derniers messages de chat (l'Imitateur peut les répéter). */
    public final ArrayDeque<String> chat = new ArrayDeque<>();
    /** Les derniers blocs cassés (pour l'écho de pioche). */
    public final ArrayDeque<Long> breaks = new ArrayDeque<>();

    // Lumière tenue en main (bloc de lumière invisible placé à votre tête)
    @Nullable
    public BlockPos lightPos;
    public int lightLevel;
    public boolean lightWater;
    @Nullable
    public ResourceKey<Level> lightDim;

    public record PosRecord(long tick, ResourceKey<Level> dim, Vec3 pos) {
    }

    public void recordPosition(ServerPlayer player, long tick) {
        this.positions.addLast(new PosRecord(tick, player.level().dimension(), player.position()));
        while (this.positions.size() > MAX_POSITIONS) {
            this.positions.removeFirst();
        }
    }

    public void recordChat(String text) {
        String t = text.strip();
        if (t.isEmpty() || t.startsWith("/")) {
            return;
        }
        if (t.length() > 80) {
            t = t.substring(0, 80);
        }
        this.chat.addLast(t);
        while (this.chat.size() > 15) {
            this.chat.removeFirst();
        }
    }

    public void recordBreak(long tick) {
        this.breaks.addLast(tick);
        while (this.breaks.size() > 12) {
            this.breaks.removeFirst();
        }
    }

    public boolean recentlyMined(long now) {
        Long last = this.breaks.peekLast();
        return last != null && now - last < 600;
    }

    public boolean onCooldown(SceneType type, long now) {
        Long until = this.cooldowns.get(type);
        return until != null && now < until;
    }

    public void used(SceneType type, long now) {
        this.cooldowns.put(type, now + type.cooldown);
        this.lastScene = type;
    }

    /** Un bout du chemin parcouru entre maxAgo et minAgo ticks dans le passé, dans la dimension donnée. */
    public List<Vec3> pathBetween(long now, long maxAgo, long minAgo, ResourceKey<Level> dim, int maxPoints) {
        List<Vec3> out = new ArrayList<>();
        for (PosRecord r : this.positions) {
            long age = now - r.tick();
            if (age <= maxAgo && age >= minAgo && r.dim() == dim) {
                if (out.isEmpty() || out.get(out.size() - 1).distanceToSqr(r.pos()) > 0.5) {
                    out.add(r.pos());
                }
                if (out.size() >= maxPoints) {
                    break;
                }
            }
        }
        return out;
    }
}
