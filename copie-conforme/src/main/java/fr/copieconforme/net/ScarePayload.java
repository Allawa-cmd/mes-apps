package fr.copieconforme.net;

import fr.copieconforme.CopieConforme;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Effet d'écran envoyé par le serveur à un seul joueur.
 * effect : jumpscare, shake, flash, glitch, heartbeat, title, disconnect, toast
 */
public record ScarePayload(String effect, int duration, float strength, String text) implements CustomPacketPayload {
    public static final Type<ScarePayload> TYPE = new Type<>(CopieConforme.id("scare"));
    public static final StreamCodec<ByteBuf, ScarePayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, ScarePayload::effect,
            ByteBufCodecs.VAR_INT, ScarePayload::duration,
            ByteBufCodecs.FLOAT, ScarePayload::strength,
            ByteBufCodecs.STRING_UTF8, ScarePayload::text,
            ScarePayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
