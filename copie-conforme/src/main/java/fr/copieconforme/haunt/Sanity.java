package fr.copieconforme.haunt;

import com.mojang.serialization.Codec;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.ImitatorEntity;
import fr.copieconforme.entity.ScareMob;
import fr.copieconforme.entity.TallEntity;
import fr.copieconforme.entity.TreeMimic;
import fr.copieconforme.net.ModNetwork;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

import java.util.function.Supplier;

/**
 * La santé mentale (0 à 100), sauvegardée avec le joueur. Elle baisse dans le noir, la nuit dehors, seul, près
 * des monstres et à chaque screamer ; elle remonte à la lumière, en plein jour, près des autres joueurs et en
 * mangeant. Plus elle est basse, plus les frayeurs arrivent souvent (et le client hallucine).
 */
public final class Sanity {
    public static final DeferredRegister<AttachmentType<?>> ATTACHMENTS = DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, CopieConforme.MODID);
    public static final Supplier<AttachmentType<Float>> SANITY = ATTACHMENTS.register("sanity",
            () -> AttachmentType.builder(() -> 100.0F).serialize(Codec.FLOAT).build());

    private Sanity() {
    }

    public static float get(ServerPlayer player) {
        return player.getData(SANITY);
    }

    public static void set(ServerPlayer player, float value) {
        float v = Mth.clamp(value, 0.0F, 100.0F);
        float old = player.getData(SANITY);
        player.setData(SANITY, v);
        if (Math.round(old * 2) != Math.round(v * 2)) {
            sync(player);
        }
    }

    public static void add(ServerPlayer player, float delta) {
        set(player, get(player) + delta);
    }

    public static void sync(ServerPlayer player) {
        ModNetwork.scare(player, "sanity", Math.round(get(player) * 10), 0.0F);
    }

    /** Une fois par seconde. */
    public static void tick(ServerPlayer player) {
        if (player.isCreative() || player.isSpectator() || !player.isAlive()) {
            return;
        }
        ServerLevel level = player.serverLevel();
        float delta = 0.0F;
        int block = level.getBrightness(LightLayer.BLOCK, player.blockPosition());
        int raw = level.getMaxLocalRawBrightness(player.blockPosition());
        boolean outside = level.canSeeSky(player.blockPosition().above());
        boolean night = Scenes.isNight(level);
        if (raw < 4) {
            delta -= 0.45F;
        } else if (raw < 8) {
            delta -= 0.12F;
        }
        if (night && outside) {
            delta -= 0.1F;
        }
        if (block >= 12) {
            delta += 0.25F;
        }
        if (!night && outside && raw >= 12) {
            delta += 0.15F;
        }
        if (level.dimension() != Level.OVERWORLD) {
            delta -= 0.2F;
        }
        boolean friend = false;
        for (ServerPlayer other : level.players()) {
            if (other != player && !other.isSpectator() && other.distanceTo(player) < 10) {
                friend = true;
                break;
            }
        }
        delta += friend ? 0.25F : -0.05F;
        for (Entity e : level.getEntities(player, player.getBoundingBox().inflate(16), Sanity::scary)) {
            if (e.broadcastToPlayer(player)) {
                delta -= e.distanceTo(player) < 6 ? 1.6F : 0.7F;
            }
        }
        add(player, delta);
    }

    private static boolean scary(Entity e) {
        return e instanceof ScareMob || e instanceof ImitatorEntity || e instanceof TallEntity
                || (e instanceof TreeMimic tree && tree.getState() != TreeMimic.HIDDEN);
    }

    /** Un screamer coûte cher. */
    public static void onJumpscare(ServerPlayer player) {
        add(player, -12.0F);
    }

    /** Manger fait du bien. */
    public static void onEat(LivingEntityUseItemEvent.Finish event) {
        if (event.getEntity() instanceof ServerPlayer player && event.getItem().has(net.minecraft.core.component.DataComponents.FOOD)) {
            add(player, 4.0F);
        }
    }

    /** Les frayeurs arrivent jusqu'à deux fois plus souvent quand la santé mentale s'effondre. */
    public static double scareBoost(ServerPlayer player) {
        float s = get(player);
        return s >= 60 ? 1.0 : 1.0 + (60 - s) / 60.0;
    }
}
