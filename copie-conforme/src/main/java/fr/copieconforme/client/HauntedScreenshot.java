package fr.copieconforme.client;

import com.mojang.blaze3d.platform.NativeImage;
import fr.copieconforme.CopieConforme;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.neoforged.neoforge.client.event.ScreenshotEvent;

import java.io.InputStream;

/**
 * La capture hantée : parfois, une capture d'écran (F2) garde quelque chose qui n'était pas là.
 * Une longue silhouette au fond, ou un visage qui dépasse du bord, à moitié dans l'ombre.
 * Rien à l'écran au moment de la capture : on ne le découvre qu'en ouvrant l'image.
 */
public final class HauntedScreenshot {
    /** Un visage gris aux yeux blancs (celui du Disparu), à moitié dans l'ombre. */
    private static final ResourceLocation FACE = CopieConforme.id("textures/gui/jumpscare_disparu.png");
    private static final RandomSource RANDOM = RandomSource.create();
    private static int armed;
    private static long lastHaunt = Long.MIN_VALUE / 2;
    /** Pour les tests : la dernière capture a-t-elle été hantée ? */
    public static String lastResult = "";

    private HauntedScreenshot() {
    }

    public static void arm(int ticks) {
        armed = Math.max(armed, ticks);
    }

    public static void onClientTick() {
        if (armed > 0) {
            armed--;
        }
    }

    public static void onScreenshot(ScreenshotEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        boolean forced = armed > 0;
        long now = mc.level.getGameTime();
        if (!forced) {
            String name = event.getScreenshotFile().getName();
            if (name.startsWith("cc_") || ClientScares.phase() < 1 || now - lastHaunt < 12000 || RANDOM.nextInt(3) != 0) {
                return;
            }
        }
        armed = 0;
        lastHaunt = now;
        try {
            boolean figure = RANDOM.nextBoolean();
            if (figure) {
                figure(event.getImage());
            } else {
                face(mc, event.getImage());
            }
            lastResult = figure ? "silhouette" : "visage";
        } catch (Exception e) {
            CopieConforme.LOGGER.warn("Copie Conforme : capture hantée impossible", e);
        }
    }

    /** Une silhouette trop grande et trop maigre, au fond, là où c'est le plus sombre. */
    private static void figure(NativeImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int height = (int) (h * (0.30F + RANDOM.nextFloat() * 0.14F));
        int width = Math.max(8, (int) (height * 0.34F));
        int foot = (int) (h * (0.60F + RANDOM.nextFloat() * 0.08F));
        int cx = darkestColumn(img, w, h, width);
        int top = foot - height;
        float headR = height * 0.075F;
        float headCy = top + headR * 1.1F;
        float shoulderY = top + headR * 2.6F;
        float hipY = top + height * 0.55F;
        float bodyHalf = width * 0.17F;
        float armX = width * 0.26F;
        float armEnd = top + height * 0.86F;
        float legX = width * 0.09F;
        for (int py = Math.max(0, top - 2); py < Math.min(h, foot + 2); py++) {
            for (int px = Math.max(0, cx - width); px < Math.min(w, cx + width); px++) {
                float dx = px - cx;
                float a = 0.0F;
                // tête (ovale) et cou
                a = Math.max(a, soft(1.0F - (float) Math.sqrt((dx * dx) / (headR * headR * 0.62F) + Math.pow(py - headCy, 2) / (headR * headR)), headR));
                if (py > headCy && py < shoulderY) {
                    a = Math.max(a, edge(headR * 0.28F - Math.abs(dx)));
                }
                // buste qui s'affine vers la taille
                if (py >= shoulderY && py <= hipY) {
                    float k = (py - shoulderY) / (hipY - shoulderY);
                    a = Math.max(a, edge(bodyHalf * (1.25F - 0.45F * k) - Math.abs(dx)));
                }
                // bras interminables, un peu écartés
                if (py >= shoulderY && py <= armEnd) {
                    float k = (py - shoulderY) / (armEnd - shoulderY);
                    float ax = bodyHalf + (armX - bodyHalf) * Math.min(1.0F, k * 2.0F);
                    a = Math.max(a, edge(1.6F + width * 0.025F - Math.abs(Math.abs(dx) - ax)));
                }
                // jambes
                if (py > hipY) {
                    a = Math.max(a, edge(1.4F + width * 0.03F - Math.abs(Math.abs(dx) - legX)));
                }
                if (a <= 0.0F) {
                    continue;
                }
                a *= 0.86F;
                int c = img.getPixelRGBA(px, py);
                int n = RANDOM.nextInt(9) - 4;
                img.setPixelRGBA(px, py, mix(c, 12 + n, 10 + n, 12 + n, a));
            }
        }
        // un visage pâle sans traits, deux trous pour les yeux
        for (int py = (int) (headCy - headR); py < headCy + headR; py++) {
            for (int px = (int) (cx - headR); px < cx + headR; px++) {
                if (px < 0 || py < 0 || px >= w || py >= h) {
                    continue;
                }
                float dx = px - cx;
                float dy = py - headCy - headR * 0.08F;
                float inside = 1.0F - (float) Math.sqrt((dx * dx) / (headR * headR * 0.36F) + (dy * dy) / (headR * headR * 0.6F));
                if (inside <= 0.0F) {
                    continue;
                }
                boolean eye = Math.abs(Math.abs(dx) - headR * 0.24F) < headR * 0.11F && Math.abs(dy + headR * 0.15F) < headR * 0.09F;
                int c = img.getPixelRGBA(px, py);
                img.setPixelRGBA(px, py, eye ? mix(c, 6, 4, 4, 0.9F) : mix(c, 196, 190, 184, Math.min(0.62F, inside * 2.5F)));
            }
        }
    }

    /** Le visage de l'Imitateur, assombri et flou, qui dépasse du bord de l'image. */
    private static void face(Minecraft mc, NativeImage img) throws Exception {
        int w = img.getWidth();
        int h = img.getHeight();
        try (InputStream in = mc.getResourceManager().open(FACE); NativeImage src = NativeImage.read(in)) {
            int size = (int) (h * (0.42F + RANDOM.nextFloat() * 0.12F));
            boolean left = RANDOM.nextBoolean();
            int x0 = left ? -(int) (size * 0.38F) : w - (int) (size * 0.62F);
            int y0 = (int) (h * (0.18F + RANDOM.nextFloat() * 0.22F));
            int sw = src.getWidth();
            int sh = src.getHeight();
            for (int py = Math.max(0, y0); py < Math.min(h, y0 + size); py++) {
                for (int px = Math.max(0, x0); px < Math.min(w, x0 + size); px++) {
                    float u = (px - x0) / (float) size;
                    float v = (py - y0) / (float) size;
                    float r = (float) Math.sqrt((u - 0.5F) * (u - 0.5F) + (v - 0.48F) * (v - 0.48F));
                    float a = 0.64F * (1.0F - smoothstep(0.24F, 0.46F, r));
                    if (a <= 0.01F) {
                        continue;
                    }
                    int s = src.getPixelRGBA(Math.min(sw - 1, (int) (u * sw)), Math.min(sh - 1, (int) (v * sh)));
                    int sr = s & 0xFF;
                    int sg = (s >> 8) & 0xFF;
                    int sb = (s >> 16) & 0xFF;
                    int grey = (sr * 3 + sg * 5 + sb * 2) / 10;
                    int fr = (int) ((sr * 0.5F + grey * 0.5F) * 0.68F);
                    int fg = (int) ((sg * 0.5F + grey * 0.5F) * 0.62F);
                    int fb = (int) ((sb * 0.5F + grey * 0.5F) * 0.62F);
                    int c = img.getPixelRGBA(px, py);
                    img.setPixelRGBA(px, py, mix(c, fr, fg, fb, a));
                }
            }
        }
    }

    /** La bande verticale la plus sombre au milieu de l'image (hors du centre, là où on ne regarde pas). */
    private static int darkestColumn(NativeImage img, int w, int h, int width) {
        int strips = 12;
        int best = w / 6;
        float bestLum = Float.MAX_VALUE;
        for (int s = 0; s < strips; s++) {
            int cx = (int) ((s + 0.5F) * w / strips);
            if (Math.abs(cx - w / 2) < w * 0.15F || cx < width || cx > w - width) {
                continue;
            }
            float lum = 0.0F;
            int n = 0;
            for (int y = (int) (h * 0.35F); y < h * 0.7F; y += 6) {
                for (int x = cx - width / 2; x < cx + width / 2; x += 4) {
                    int c = img.getPixelRGBA(Mth.clamp(x, 0, w - 1), y);
                    lum += (c & 0xFF) + ((c >> 8) & 0xFF) + ((c >> 16) & 0xFF);
                    n++;
                }
            }
            lum = lum / Math.max(1, n) + RANDOM.nextFloat() * 40.0F;
            if (lum < bestLum) {
                bestLum = lum;
                best = cx;
            }
        }
        return best;
    }

    private static float edge(float d) {
        return Mth.clamp(d / 1.5F + 0.5F, 0.0F, 1.0F);
    }

    private static float soft(float inside, float radius) {
        return Mth.clamp(inside * radius / 1.5F, 0.0F, 1.0F);
    }

    private static float smoothstep(float a, float b, float x) {
        float t = Mth.clamp((x - a) / (b - a), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    /** Mélange une couleur (format ABGR de NativeImage) vers r, g, b avec l'opacité a. */
    private static int mix(int c, int r, int g, int b, float a) {
        int cr = c & 0xFF;
        int cg = (c >> 8) & 0xFF;
        int cb = (c >> 16) & 0xFF;
        int nr = Mth.clamp((int) (cr + (r - cr) * a), 0, 255);
        int ng = Mth.clamp((int) (cg + (g - cg) * a), 0, 255);
        int nb = Mth.clamp((int) (cb + (b - cb) * a), 0, 255);
        return 0xFF000000 | (nb << 16) | (ng << 8) | nr;
    }
}
