package fr.copieconforme.client;

import fr.copieconforme.client.render.DummyPlayer;
import fr.copieconforme.entity.CreuxEntity;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Le traître : pendant 30 secondes, un seul joueur voit tous les autres comme des Creux (un trou plein de dents
 * à la place du visage). Les autres ne voient rien d'anormal… et ne comprennent pas pourquoi il les frappe.
 */
public final class TraitorVision {
    private static final RandomSource RANDOM = RandomSource.create();
    private static final Map<UUID, CreuxEntity> DUMMIES = new HashMap<>();
    private static int ticks;

    private TraitorVision() {
    }

    public static void start(int duration) {
        ticks = Math.max(ticks, duration);
    }

    public static boolean active() {
        return ticks > 0;
    }

    public static void onClientTick(Minecraft mc) {
        if (ticks <= 0) {
            if (!DUMMIES.isEmpty()) {
                DUMMIES.clear();
            }
            return;
        }
        ticks--;
        if (mc.level == null || mc.player == null) {
            ticks = 0;
            return;
        }
        // De temps en temps, l'un d'eux respire trop fort.
        if (RANDOM.nextInt(90) == 0) {
            for (Player other : mc.level.players()) {
                if (other != mc.player && other.distanceTo(mc.player) < 24.0F) {
                    mc.level.playLocalSound(other.getX(), other.getEyeY(), other.getZ(), ModSounds.BREATH.get(), SoundSource.HOSTILE,
                            0.9F, 0.85F + RANDOM.nextFloat() * 0.2F, false);
                    break;
                }
            }
        }
    }

    public static void onRenderPlayer(RenderPlayerEvent.Pre event) {
        if (ticks <= 0) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Player player = event.getEntity();
        if (player == mc.player || player instanceof DummyPlayer || mc.level == null) {
            return;
        }
        CreuxEntity dummy = DUMMIES.computeIfAbsent(player.getUUID(), id -> ModEntities.CREUX.get().create(mc.level));
        if (dummy == null) {
            return;
        }
        event.setCanceled(true);
        copy(player, dummy);
        @SuppressWarnings("unchecked")
        EntityRenderer<CreuxEntity> renderer = (EntityRenderer<CreuxEntity>) mc.getEntityRenderDispatcher().getRenderer(dummy);
        renderer.render(dummy, player.getYRot(), event.getPartialTick(), event.getPoseStack(), event.getMultiBufferSource(), event.getPackedLight());
    }

    private static void copy(Player from, CreuxEntity to) {
        to.setPos(from.getX(), from.getY(), from.getZ());
        to.xo = from.xo;
        to.yo = from.yo;
        to.zo = from.zo;
        to.xOld = from.xOld;
        to.yOld = from.yOld;
        to.zOld = from.zOld;
        to.setYRot(from.getYRot());
        to.yRotO = from.yRotO;
        to.setXRot(from.getXRot());
        to.xRotO = from.xRotO;
        to.yBodyRot = from.yBodyRot;
        to.yBodyRotO = from.yBodyRotO;
        to.yHeadRot = from.yHeadRot;
        to.yHeadRotO = from.yHeadRotO;
        to.tickCount = from.tickCount;
        to.walkAnimation.position = from.walkAnimation.position;
        to.walkAnimation.speed = from.walkAnimation.speed;
        to.walkAnimation.speedOld = from.walkAnimation.speedOld;
        to.setOnGround(from.onGround());
        to.setAnim(from.isSprinting() ? CreuxEntity.RUN : CreuxEntity.IDLE);
    }
}
