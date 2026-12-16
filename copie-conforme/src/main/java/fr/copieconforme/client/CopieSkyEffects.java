package fr.copieconforme.client;

import fr.copieconforme.world.ModDimensions;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ViewportEvent;

import javax.annotation.Nullable;

/**
 * Le ciel de la Copie : pas de soleil, pas de lune, pas de nuages, pas d'étoiles. Juste un gris mort
 * et un brouillard qui avale tout au-delà de quelques dizaines de blocs.
 */
public class CopieSkyEffects extends DimensionSpecialEffects {
    private static final float FOG_R = 0.36F;
    private static final float FOG_G = 0.36F;
    private static final float FOG_B = 0.38F;

    public CopieSkyEffects() {
        super(Float.NaN, true, SkyType.NONE, false, false);
    }

    @Override
    public Vec3 getBrightnessDependentFogColor(Vec3 color, float brightness) {
        return new Vec3(FOG_R, FOG_G, FOG_B);
    }

    @Override
    public boolean isFoggyAt(int x, int z) {
        return true;
    }

    @Nullable
    @Override
    public float[] getSunriseColor(float timeOfDay, float partialTicks) {
        return null;
    }

    /**
     * Le ciel est « couvert » (les shaders comme Hysteria en font un gris diffus), mais il ne pleut jamais :
     * pas de gouttes, pas de bruit de pluie.
     */
    @Override
    public boolean renderSnowAndRain(ClientLevel level, int ticks, float partialTick, LightTexture lightTexture, double camX, double camY, double camZ) {
        return true;
    }

    @Override
    public boolean tickRain(ClientLevel level, int ticks, Camera camera) {
        return true;
    }

    private static boolean inCopie() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && ModDimensions.isCopie(mc.level);
    }

    /** À chaque tick client dans la Copie : ciel couvert pour les shaders. */
    public static void onClientTick(Minecraft mc) {
        if (mc.level != null && ModDimensions.isCopie(mc.level)) {
            mc.level.setRainLevel(1.0F);
            mc.level.setThunderLevel(0.0F);
        }
    }

    public static void onFogColor(ViewportEvent.ComputeFogColor event) {
        if (inCopie()) {
            event.setRed(FOG_R);
            event.setGreen(FOG_G);
            event.setBlue(FOG_B);
        }
    }

    public static void onRenderFog(ViewportEvent.RenderFog event) {
        if (inCopie() && event.getMode() == FogRenderer.FogMode.FOG_TERRAIN) {
            event.setNearPlaneDistance(2.0F);
            event.setFarPlaneDistance(Math.min(event.getFarPlaneDistance(), 72.0F));
            event.setCanceled(true);
        }
    }
}
