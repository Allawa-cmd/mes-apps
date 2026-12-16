package fr.copieconforme.client;

import com.mojang.blaze3d.platform.NativeImage;
import fr.copieconforme.CCConfig;
import fr.copieconforme.world.ModDimensions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.Level;

/**
 * Noir total : on retouche la table de lumière du jeu pour que l'absence de lumière soit vraiment noire.
 * Les zones bien éclairées ne changent pas ; la pleine lune laisse deviner les formes, la nouvelle lune non.
 */
public final class Darkness {
    private Darkness() {
    }

    public static void apply(NativeImage pixels) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null) {
            return;
        }
        CCConfig.DarknessMode mode = CCConfig.CLIENT.darkness.get();
        if (mode == CCConfig.DarknessMode.VANILLA || (level.dimension() != Level.OVERWORLD && !ModDimensions.isCopie(level))) {
            return;
        }
        if (mc.player.hasEffect(MobEffects.NIGHT_VISION)) {
            return;
        }
        float sky = Mth.clamp((level.getSkyDarken(1.0F) - 0.2F) / 0.8F, 0.0F, 1.0F);
        float moon = level.getMoonBrightness() * 0.10F;
        // Dans la Copie, le jour ne passe pas : une pénombre fixe, quelle que soit l'heure (réglée pour les shaders).
        float skyFactor = ModDimensions.isCopie(level) ? 0.30F : sky + (1.0F - sky) * moon;
        for (int skyLight = 0; skyLight < 16; skyLight++) {
            for (int blockLight = 0; blockLight < 16; blockLight++) {
                float effSky = skyLight / 15.0F * skyFactor;
                float effBlock = blockLight / 15.0F;
                float eff = Math.max(effSky, effBlock);
                float m = Mth.clamp(eff / 0.42F, 0.0F, 1.0F);
                m = m * m * (3.0F - 2.0F * m);
                if (mode == CCConfig.DarknessMode.DARK) {
                    m = 0.35F + 0.65F * m;
                }
                int abgr = pixels.getPixelRGBA(blockLight, skyLight);
                int r = (int) ((abgr & 0xFF) * m);
                int g = (int) (((abgr >> 8) & 0xFF) * m);
                int b = (int) (((abgr >> 16) & 0xFF) * m);
                pixels.setPixelRGBA(blockLight, skyLight, 0xFF000000 | (b << 16) | (g << 8) | r);
            }
        }
    }
}
