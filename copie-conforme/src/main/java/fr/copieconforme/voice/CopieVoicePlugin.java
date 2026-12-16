package fr.copieconforme.voice;

import de.maxhenkel.voicechat.api.ForgeVoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.AudioPlayer;
import de.maxhenkel.voicechat.api.audiochannel.EntityAudioChannel;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import fr.copieconforme.CCConfig;
import fr.copieconforme.CopieConforme;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Plugin Simple Voice Chat : garde en mémoire vive quelques bouts de phrase de chaque joueur
 * (jamais écrits sur le disque, effacés à l'arrêt) et les rejoue depuis l'Imitateur, pour un seul joueur.
 */
@ForgeVoicechatPlugin
public class CopieVoicePlugin implements VoicechatPlugin {
    private static final int SAMPLE_RATE = 48000;
    private static final int FRAME = 960;
    private static final int MAX_SNIPPET = SAMPLE_RATE * 4;
    private static final int MIN_SNIPPET = SAMPLE_RATE * 6 / 10;
    private static final int MAX_SNIPPETS = 10;
    private static final long GAP_MS = 450;

    private volatile VoicechatServerApi api;
    private final Map<UUID, OpusDecoder> decoders = new ConcurrentHashMap<>();
    private final Map<UUID, Recorder> recorders = new ConcurrentHashMap<>();
    private final Random random = new Random();

    @Override
    public String getPluginId() {
        return CopieConforme.MODID;
    }

    @Override
    public void initialize(VoicechatApi voicechatApi) {
        CopieConforme.LOGGER.info("Copie Conforme : Simple Voice Chat détecté, l'Imitateur pourra imiter les voix.");
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, event -> {
            this.api = event.getVoicechat();
            Voice.set(new Bridge());
        });
        registration.registerEvent(VoicechatServerStoppedEvent.class, event -> {
            Voice.set(null);
            this.clearAll();
            this.api = null;
        });
        registration.registerEvent(MicrophonePacketEvent.class, this::onMicrophone);
    }

    private void onMicrophone(MicrophonePacketEvent event) {
        VoicechatServerApi serverApi = this.api;
        if (serverApi == null || !CCConfig.COMMON.voiceMimic.get()) {
            return;
        }
        VoicechatConnection sender = event.getSenderConnection();
        if (sender == null) {
            return;
        }
        UUID id = sender.getPlayer().getUuid();
        Recorder recorder = this.recorders.computeIfAbsent(id, k -> new Recorder());
        byte[] data = event.getPacket().getOpusEncodedData();
        if (data == null || data.length == 0) {
            recorder.finish();
            return;
        }
        OpusDecoder decoder = this.decoders.computeIfAbsent(id, k -> serverApi.createDecoder());
        recorder.append(decoder.decode(data));
    }

    private void clearAll() {
        this.decoders.values().forEach(OpusDecoder::close);
        this.decoders.clear();
        this.recorders.clear();
    }

    /** Découpe le flux d'un joueur en bouts de phrase séparés par des silences. */
    private static final class Recorder {
        private final ArrayDeque<short[]> snippets = new ArrayDeque<>();
        private short[] current = new short[MAX_SNIPPET];
        private int length;
        private long lastPacket;

        synchronized void append(short[] pcm) {
            long now = System.currentTimeMillis();
            if (this.length > 0 && now - this.lastPacket > GAP_MS) {
                this.finish();
            }
            this.lastPacket = now;
            int n = Math.min(pcm.length, MAX_SNIPPET - this.length);
            System.arraycopy(pcm, 0, this.current, this.length, n);
            this.length += n;
            if (this.length >= MAX_SNIPPET) {
                this.finish();
            }
        }

        synchronized void finish() {
            if (this.length >= MIN_SNIPPET) {
                short[] copy = new short[this.length];
                System.arraycopy(this.current, 0, copy, 0, this.length);
                this.snippets.addLast(copy);
                while (this.snippets.size() > MAX_SNIPPETS) {
                    this.snippets.removeFirst();
                }
            }
            this.length = 0;
        }

        synchronized List<short[]> all() {
            return new ArrayList<>(this.snippets);
        }
    }

    private final class Bridge implements Voice.Bridge {
        @Override
        public boolean hasSnippet(UUID speaker) {
            Recorder r = CopieVoicePlugin.this.recorders.get(speaker);
            return r != null && !r.all().isEmpty();
        }

        @Override
        public boolean play(UUID speaker, Entity source, ServerPlayer listener, float pitch) {
            VoicechatServerApi serverApi = CopieVoicePlugin.this.api;
            Recorder recorder = CopieVoicePlugin.this.recorders.get(speaker);
            if (serverApi == null || recorder == null) {
                return false;
            }
            List<short[]> clips = recorder.all();
            if (clips.isEmpty()) {
                return false;
            }
            short[] clip = clips.get(CopieVoicePlugin.this.random.nextInt(clips.size()));
            short[] audio = pitch == 1.0F ? clip : resample(clip, pitch);
            EntityAudioChannel channel = serverApi.createEntityAudioChannel(UUID.randomUUID(), serverApi.fromEntity(source));
            if (channel == null) {
                return false;
            }
            channel.setDistance(32.0F);
            UUID listenerId = listener.getUUID();
            channel.setFilter(player -> player.getUuid().equals(listenerId));
            AudioPlayer player = serverApi.createAudioPlayer(channel, serverApi.createEncoder(), frames(audio));
            player.startPlaying();
            return true;
        }

        @Override
        public void clear() {
            CopieVoicePlugin.this.clearAll();
        }
    }

    /** Ralentit légèrement la voix (pitch &lt; 1) : la copie imparfaite sonne « presque » juste. */
    private static short[] resample(short[] in, float pitch) {
        int outLen = (int) (in.length / pitch);
        short[] out = new short[outLen];
        for (int i = 0; i < outLen; i++) {
            double src = i * pitch;
            int a = (int) src;
            int b = Math.min(a + 1, in.length - 1);
            double t = src - a;
            out[i] = (short) Math.round(in[a] * (1 - t) + in[b] * t);
        }
        return out;
    }

    private static Supplier<short[]> frames(short[] audio) {
        return new Supplier<>() {
            private int pos;

            @Override
            public short[] get() {
                if (this.pos >= audio.length) {
                    return null;
                }
                short[] frame = new short[FRAME];
                int n = Math.min(FRAME, audio.length - this.pos);
                System.arraycopy(audio, this.pos, frame, 0, n);
                this.pos += n;
                return frame;
            }
        };
    }
}
