package fr.copieconforme.net;

import fr.copieconforme.client.ClientScares;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public final class ModNetwork {
    private ModNetwork() {
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");
        // La classe client n'est chargée qu'à l'exécution du handler, qui n'arrive que côté client.
        registrar.playToClient(ScarePayload.TYPE, ScarePayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> ClientScares.onScare(payload)));
    }

    public static void scare(ServerPlayer player, String effect, int duration, float strength) {
        scare(player, effect, duration, strength, "");
    }

    public static void scare(ServerPlayer player, String effect, int duration, float strength, String text) {
        if (effect.equals("jumpscare")) {
            fr.copieconforme.haunt.Sanity.onJumpscare(player);
        }
        PacketDistributor.sendToPlayer(player, new ScarePayload(effect, duration, strength, text));
    }
}
