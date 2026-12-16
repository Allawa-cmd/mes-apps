package fr.copieconforme.story;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.event.PlayLevelSoundEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Le twist : l'un de vous est peut-être resté une copie. Son pseudo garde une lettre en trop (chat, liste des joueurs,
 * nom au-dessus de la tête) et, pour les autres, ses pas ne font plus aucun bruit.
 * Valable des deux côtés : le serveur le lit dans la sauvegarde, le client le reçoit par le réseau.
 */
public final class TwistNames {
    @Nullable
    private static volatile UUID player;
    private static volatile String name = "";
    @Nullable
    private static Set<SoundEvent> stepSounds;

    private TwistNames() {
    }

    public static void set(@Nullable UUID uuid, String misspelled) {
        player = uuid;
        name = misspelled == null ? "" : misspelled;
    }

    @Nullable
    public static UUID player() {
        return player;
    }

    public static String name() {
        return name;
    }

    public static boolean is(UUID uuid) {
        UUID p = player;
        return p != null && p.equals(uuid) && !name.isEmpty();
    }

    public static void onNameFormat(PlayerEvent.NameFormat event) {
        if (is(event.getEntity().getUUID())) {
            event.setDisplayname(Component.literal(name));
        }
    }

    public static void onTabListName(PlayerEvent.TabListNameFormat event) {
        if (is(event.getEntity().getUUID())) {
            event.setDisplayName(Component.literal(name));
        }
    }

    /** Ses pas ne font plus de bruit (pour les autres : son propre client les joue encore). */
    public static void onSound(PlayLevelSoundEvent.AtPosition event, @Nullable MinecraftServer server) {
        UUID p = player;
        if (p == null || server == null || event.getLevel().isClientSide()) {
            return;
        }
        ServerPlayer copy = server.getPlayerList().getPlayer(p);
        if (copy == null || copy.level() != event.getLevel() || copy.position().distanceToSqr(event.getPosition()) > 1.0E-4) {
            return;
        }
        if (stepSounds().contains(event.getSound().value())) {
            event.setCanceled(true);
        }
    }

    private static Set<SoundEvent> stepSounds() {
        Set<SoundEvent> set = stepSounds;
        if (set == null) {
            set = new HashSet<>();
            for (Block block : BuiltInRegistries.BLOCK) {
                set.add(block.defaultBlockState().getSoundType().getStepSound());
            }
            stepSounds = set;
        }
        return set;
    }
}
