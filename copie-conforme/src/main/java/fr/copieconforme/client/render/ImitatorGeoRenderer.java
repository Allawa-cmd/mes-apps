package fr.copieconforme.client.render;

import fr.copieconforme.entity.ImitatorEntity;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import software.bernie.geckolib.renderer.GeoEntityRenderer;

/** Rendu GeckoLib de la vraie forme (utilisé par ImitatorRenderer). */
public class ImitatorGeoRenderer extends GeoEntityRenderer<ImitatorEntity> {
    public ImitatorGeoRenderer(EntityRendererProvider.Context context) {
        super(context, new ImitatorGeoModel());
        this.shadowRadius = 0.6F;
        this.addRenderLayer(new ImitatorCorruptionLayer(this));
        this.addRenderLayer(new ImitatorEyesLayer(this));
    }
}
