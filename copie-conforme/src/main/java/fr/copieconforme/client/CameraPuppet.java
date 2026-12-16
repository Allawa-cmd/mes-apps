package fr.copieconforme.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

/**
 * La caméra ne vous appartient plus : elle se tourne toute seule vers quelque chose (lentement, la Marionnette)
 * ou reste clouée dessus (quand on vous tient devant un visage).
 */
public final class CameraPuppet {
    private static int targetId = -1;
    private static double aimHeight = -1;
    private static int ticksLeft;
    /** Degrés par tick ; 0 = verrouillée. */
    private static float speed;

    private CameraPuppet() {
    }

    /** text = « idEntité » ou « idEntité:hauteurDuRegard » (en blocs au-dessus de ses pieds). */
    public static void start(String text, int duration, float degreesPerTick) {
        if (duration <= 0) {
            stop();
            return;
        }
        try {
            int colon = text.indexOf(':');
            targetId = Integer.parseInt(colon < 0 ? text : text.substring(0, colon));
            aimHeight = colon < 0 ? -1 : Double.parseDouble(text.substring(colon + 1));
        } catch (NumberFormatException e) {
            stop();
            return;
        }
        ticksLeft = duration;
        speed = degreesPerTick;
    }

    public static void stop() {
        targetId = -1;
        ticksLeft = 0;
    }

    public static boolean active() {
        return targetId >= 0;
    }

    public static void onClientTick() {
        if (ticksLeft > 0 && --ticksLeft == 0) {
            stop();
        }
    }

    public static void onRenderFrame(RenderFrameEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        if (targetId < 0 || mc.player == null || mc.level == null || mc.isPaused()) {
            return;
        }
        Entity target = mc.level.getEntity(targetId);
        if (target == null || target.isRemoved()) {
            stop();
            return;
        }
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        LocalPlayer player = mc.player;
        Vec3 eye = player.getEyePosition(partial);
        Vec3 feet = target.getPosition(partial);
        double height = aimHeight >= 0 ? aimHeight : target.getBbHeight() * 0.85;
        double dx = feet.x - eye.x;
        double dy = feet.y + height - eye.y;
        double dz = feet.z - eye.z;
        float wantYaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        float wantPitch = Mth.clamp((float) -(Mth.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * Mth.RAD_TO_DEG), -90.0F, 90.0F);
        float yaw;
        float pitch;
        if (speed <= 0.0F) {
            // Verrouillée (on garde la continuité de l'angle pour ne pas faire sauter l'interpolation).
            yaw = player.getYRot() + Mth.wrapDegrees(wantYaw - player.getYRot());
            pitch = wantPitch;
        } else {
            float step = speed * Math.max(0.0F, event.getPartialTick().getRealtimeDeltaTicks());
            yaw = Mth.approachDegrees(player.getYRot(), wantYaw, step);
            pitch = Mth.approach(player.getXRot(), wantPitch, step * 0.7F);
        }
        player.setYRot(yaw);
        player.yRotO = yaw;
        player.setXRot(pitch);
        player.xRotO = pitch;
    }
}
