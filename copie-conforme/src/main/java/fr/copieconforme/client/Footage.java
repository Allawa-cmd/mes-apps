package fr.copieconforme.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import fr.copieconforme.CopieConforme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * « La vidéo trouvée » : le jeu garde en mémoire (carte graphique) une image de ce que vous voyez toutes les
 * 8 secondes, sur les 10 dernières minutes. Une vieille télé peut ensuite vous la repasser.
 * Rien n'est écrit sur le disque.
 */
public final class Footage {
    public static final int WIDTH = 160;
    public static final int HEIGHT = 90;
    public static final int FRAMES = 75;
    private static final int EVERY = 160;
    public static final ResourceLocation FRAME_TEXTURE = CopieConforme.id("dynamic/footage");

    private static final TextureTarget[] RING = new TextureTarget[FRAMES];
    private static final long[] STAMPS = new long[FRAMES];
    private static int next;
    private static int count;
    private static long clientTicks;
    private static long lastCapture = Long.MIN_VALUE / 2;
    private static TextureTarget live;
    private static int liveFrames;
    private static DynamicTexture frame;
    private static int shownId = -1;

    private Footage() {
    }

    public static void onClientTick(Minecraft mc) {
        if (mc.level == null) {
            if (count > 0) {
                count = 0;
                next = 0;
            }
            return;
        }
        clientTicks++;
        if (liveFrames > 0) {
            liveFrames--;
        }
    }

    /** Appelé juste après le rendu du monde (avant l'interface) : l'image ne contient ni la barre ni les menus. */
    public static void capture(Minecraft mc, RenderTarget main) {
        if (mc.level == null || mc.player == null) {
            return;
        }
        if (liveFrames > 0) {
            if (live == null) {
                live = target();
            }
            blit(main, live);
        }
        if (clientTicks - lastCapture < EVERY) {
            return;
        }
        lastCapture = clientTicks;
        if (RING[next] == null) {
            RING[next] = target();
        }
        blit(main, RING[next]);
        STAMPS[next] = clientTicks;
        next = (next + 1) % FRAMES;
        count = Math.min(count + 1, FRAMES);
    }

    private static TextureTarget target() {
        TextureTarget t = new TextureTarget(WIDTH, HEIGHT, false, Minecraft.ON_OSX);
        t.setFilterMode(GL11.GL_NEAREST);
        return t;
    }

    private static void blit(RenderTarget from, RenderTarget to) {
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, from.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, to.frameBufferId);
        GlStateManager._glBlitFrameBuffer(0, 0, from.width, from.height, 0, 0, to.width, to.height, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
        from.bindWrite(true);
    }

    public static int frameCount() {
        return count;
    }

    /** Âge (en ticks) de l'image i, 0 = la plus ancienne. */
    public static long ageTicks(int i) {
        return clientTicks - STAMPS[slot(i)];
    }

    private static int slot(int i) {
        int oldest = (next - count + FRAMES) % FRAMES;
        return (oldest + Math.max(0, Math.min(i, count - 1))) % FRAMES;
    }

    /** La télé demande le direct : on recopie l'écran à chaque image pendant un instant. */
    public static void wantLive() {
        liveFrames = 3;
    }

    /** Fait pointer la texture FRAME_TEXTURE sur l'image i (ou sur le direct si i < 0). Renvoie false s'il n'y a rien. */
    public static boolean bind(int i) {
        int id;
        if (i < 0) {
            if (live == null) {
                return false;
            }
            id = live.getColorTextureId();
        } else {
            if (count == 0 || RING[slot(i)] == null) {
                return false;
            }
            id = RING[slot(i)].getColorTextureId();
        }
        if (frame == null) {
            frame = new DynamicTexture(WIDTH, HEIGHT, false);
            Minecraft.getInstance().getTextureManager().register(FRAME_TEXTURE, frame);
        }
        if (id != shownId || i < 0) {
            // Copie dans une vraie texture : les shaders (Iris) ne savent pas lire une texture empruntée.
            com.mojang.blaze3d.systems.RenderSystem.bindTexture(id);
            frame.getPixels().downloadTexture(0, true);
            frame.upload();
            shownId = id;
        }
        return true;
    }
}
