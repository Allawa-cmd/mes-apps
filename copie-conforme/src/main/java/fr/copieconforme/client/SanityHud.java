package fr.copieconforme.client;

import com.mojang.blaze3d.systems.RenderSystem;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/**
 * La jauge de santé mentale, au-dessus de la faim : un cerveau (sain, fissuré, en sang) et une barre qui passe
 * du bleu pâle à l'ambre puis au rouge, qui palpite et tremble quand on perd pied. Et les hallucinations.
 */
public final class SanityHud {
    private static final ResourceLocation BRAIN = CopieConforme.id("textures/gui/brain.png");
    private static final RandomSource RANDOM = RandomSource.create();
    private static final int BAR = 62;
    /** Valeur envoyée par le serveur (0 à 100) et valeur affichée (lissée). */
    private static float target = 100.0F;
    private static float shown = 100.0F;
    private static float lastDrop;
    private static int flashDrop;
    private static int nextHallucination = 400;

    private SanityHud() {
    }

    public static float value() {
        return target;
    }

    public static void set(float value) {
        if (value < target - 5) {
            lastDrop = target - value;
            flashDrop = 20;
        }
        target = value;
    }

    public static void onClientTick(Minecraft mc) {
        if (mc.level == null) {
            target = shown = 100.0F;
            return;
        }
        if (flashDrop > 0) {
            flashDrop--;
        }
        if (mc.player == null || mc.isPaused() || !(mc.gameMode != null && mc.gameMode.canHurtPlayer())) {
            return;
        }
        // Hallucinations : plus la santé est basse, plus elles sont fréquentes.
        if (target < 45 && --nextHallucination <= 0) {
            hallucinate(mc);
            nextHallucination = (int) Mth.lerp(target / 45.0F, 160, 900) + RANDOM.nextInt(300);
        }
    }

    private static void hallucinate(Minecraft mc) {
        Vec3 look = mc.player.getViewVector(1.0F);
        Vec3 behind = mc.player.position().subtract(look.x * 3, 0, look.z * 3);
        int pick = RANDOM.nextInt(target < 20 ? 5 : 3);
        switch (pick) {
            case 0 -> mc.level.playLocalSound(behind.x, behind.y + 1.6, behind.z,
                    ModSounds.WHISPER_FR.get(),
                    SoundSource.HOSTILE, 0.5F, 0.9F + RANDOM.nextFloat() * 0.2F, false);
            case 1 -> {
                for (int i = 0; i < 4; i++) {
                    Vec3 step = mc.player.position().subtract(look.x * (6 - i), 0, look.z * (6 - i));
                    float vol = 0.25F + i * 0.08F;
                    mc.level.playLocalSound(step.x, step.y, step.z, SoundEvents.GRASS_STEP, SoundSource.HOSTILE, vol, 0.8F, false);
                }
            }
            case 2 -> mc.getSoundManager().play(SimpleSoundInstance.forUI(ModSounds.HEARTBEAT.get(), 0.6F, 1.0F));
            case 3 -> ClientScares.onScare(new fr.copieconforme.net.ScarePayload("glitch", 6, 1.0F, ""));
            default -> mc.level.playLocalSound(behind.x, behind.y + 1.0, behind.z, ModSounds.BREATH.get(), SoundSource.HOSTILE, 0.8F, 0.8F, false);
        }
    }

    /** Assombrissement et vignette qui montent quand la santé descend sous 40. */
    public static float dread() {
        return target >= 40 ? 0.0F : (40 - target) / 40.0F;
    }

    public static void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.player == null || !(mc.gameMode != null && mc.gameMode.canHurtPlayer())) {
            return;
        }
        shown += (target - shown) * 0.08F;
        int w = g.guiWidth();
        int h = g.guiHeight();
        int right = w / 2 + 91;
        int y = h - mc.gui.rightHeight;
        mc.gui.rightHeight += 10;
        float s = shown / 100.0F;
        float time = mc.player.tickCount + delta.getGameTimeDeltaPartialTick(false);
        int jitter = target < 15 ? RANDOM.nextInt(3) - 1 : 0;
        int x0 = right - BAR - 11 + jitter;
        int by = y + 1;

        RenderSystem.enableBlend();
        // Cerveau : sain, fissuré, en sang ; il bat quand ça va mal.
        int state = target >= 55 ? 0 : target >= 25 ? 1 : 2;
        float pulse = target < 30 ? 1.0F + 0.12F * Math.max(0.0F, Mth.sin(time * (0.35F + (30 - target) * 0.02F))) : 1.0F;
        g.pose().pushPose();
        g.pose().translate(right - 9 + jitter + 4.5F, by + 3.5F, 0);
        g.pose().scale(pulse * 9.0F / 16.0F, pulse * 9.0F / 16.0F, 1.0F);
        g.blit(BRAIN, -8, -8, state * 16, 0, 16, 16, 48, 16);
        g.pose().popPose();

        // Barre : cadre sombre, fond, remplissage coloré, reflet, graduations.
        g.fill(x0 - 1, by - 1, x0 + BAR + 1, by + 8, 0xC0000000);
        g.fill(x0, by, x0 + BAR, by + 7, 0xFF1A1418);
        int fill = Math.round(BAR * Mth.clamp(s, 0.0F, 1.0F));
        int top = color(s, false);
        int bottom = color(s, true);
        if (target < 30) {
            float a = 0.65F + 0.35F * Mth.sin(time * 0.4F);
            top = fade(top, a);
            bottom = fade(bottom, a);
        }
        // La barre se vide de droite à gauche, comme la faim.
        g.fillGradient(x0 + BAR - fill, by, x0 + BAR, by + 7, top, bottom);
        g.fill(x0 + BAR - fill, by, x0 + BAR, by + 1, 0x40FFFFFF);
        if (flashDrop > 0) {
            int lost = Math.min(BAR - fill, Math.round(BAR * lastDrop / 100.0F));
            g.fill(x0 + BAR - fill - lost, by, x0 + BAR - fill, by + 7, (flashDrop * 10 << 24) | 0xFFFFFF);
        }
        for (int i = 1; i < 4; i++) {
            int tx = x0 + BAR * i / 4;
            g.fill(tx, by + 4, tx + 1, by + 7, 0x50000000);
        }
        RenderSystem.disableBlend();
    }

    private static int color(float s, boolean dark) {
        int r;
        int gr;
        int b;
        if (s > 0.6F) {
            r = 150; gr = 210; b = 230;
        } else if (s > 0.3F) {
            r = 225; gr = 160; b = 60;
        } else {
            r = 200; gr = 30; b = 40;
        }
        if (dark) {
            r = r * 6 / 10;
            gr = gr * 6 / 10;
            b = b * 6 / 10;
        }
        return 0xFF000000 | (r << 16) | (gr << 8) | b;
    }

    private static int fade(int color, float a) {
        return ((int) (a * 255) << 24) | (color & 0xFFFFFF);
    }
}
