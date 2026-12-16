package fr.copieconforme.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import fr.copieconforme.CCConfig;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

/**
 * Effets appliqués à l'image du monde, juste avant l'interface : le monde en miroir (après la fausse mort)
 * et l'enregistrement des images pour la vieille télé.
 */
public final class ScreenFx {
    private static TextureTarget temp;
    private static int mirrorTicks;

    private ScreenFx() {
    }

    public static void mirror(int ticks) {
        mirrorTicks = Math.max(mirrorTicks, ticks);
    }

    public static boolean mirrored() {
        return mirrorTicks > 0;
    }

    public static void onClientTick(Minecraft mc) {
        if (mirrorTicks > 0 && !mc.isPaused()) {
            mirrorTicks--;
        }
        if (mc.level == null) {
            mirrorTicks = 0;
        }
    }

    public static void onRenderGuiPre(RenderGuiEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc.getMainRenderTarget();
        Footage.capture(mc, main);
        if (mirrorTicks > 0 && CCConfig.CLIENT.screenEffects.get()) {
            flip(main);
        }
        if (ClientScares.hideHud()) {
            // Pendant la fausse mort, pas de barre ni de cœurs pleins pour trahir le mensonge.
            event.setCanceled(true);
        }
    }

    /** Retourne l'image de gauche à droite (un aller-retour par une image temporaire). */
    private static void flip(RenderTarget main) {
        int w = main.width;
        int h = main.height;
        if (temp == null) {
            temp = new TextureTarget(w, h, false, Minecraft.ON_OSX);
        } else if (temp.width != w || temp.height != h) {
            temp.resize(w, h, Minecraft.ON_OSX);
        }
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, temp.frameBufferId);
        GlStateManager._glBlitFrameBuffer(0, 0, w, h, w, 0, 0, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, temp.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, main.frameBufferId);
        GlStateManager._glBlitFrameBuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        main.bindWrite(true);
    }
}
