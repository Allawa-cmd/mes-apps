package fr.copieconforme.voice;

import fr.copieconforme.CCConfig;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.util.UUID;

/**
 * Pont vers Simple Voice Chat. Ce code ne touche jamais aux classes du chat vocal :
 * c'est le plugin (chargé seulement si Simple Voice Chat est installé) qui branche son implémentation ici.
 */
public final class Voice {
    public interface Bridge {
        boolean hasSnippet(UUID speaker);

        boolean play(UUID speaker, Entity source, ServerPlayer listener, float pitch);

        void clear();
    }

    private static volatile Bridge bridge;

    private Voice() {
    }

    public static void set(Bridge newBridge) {
        bridge = newBridge;
    }

    public static boolean available() {
        return bridge != null && CCConfig.COMMON.voiceMimic.get();
    }

    public static boolean hasSnippet(UUID speaker) {
        Bridge b = bridge;
        return b != null && CCConfig.COMMON.voiceMimic.get() && b.hasSnippet(speaker);
    }

    public static boolean play(UUID speaker, Entity source, ServerPlayer listener, float pitch) {
        Bridge b = bridge;
        return b != null && CCConfig.COMMON.voiceMimic.get() && b.play(speaker, source, listener, pitch);
    }

    public static void clear() {
        Bridge b = bridge;
        if (b != null) {
            b.clear();
        }
    }
}
