package fr.copieconforme.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.TallEntity;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoEntityRenderer;
import software.bernie.geckolib.renderer.layer.GeoRenderLayer;

/** Le Grand Mince (modèle GeckoLib de tools/make_tall.py). */
public class TallRenderer extends GeoEntityRenderer<TallEntity> {
    public TallRenderer(EntityRendererProvider.Context context) {
        super(context, new Model());
        this.shadowRadius = 0.0F;
        // Le visage luit à peine : la nuit, on le devine au bord du brouillard.
        this.addRenderLayer(new GeoRenderLayer<>(this) {
            private static final ResourceLocation GLOW = CopieConforme.id("textures/entity/tall_glowmask.png");

            @Override
            public void render(PoseStack poseStack, TallEntity animatable, BakedGeoModel bakedModel, RenderType renderType,
                               MultiBufferSource bufferSource, VertexConsumer buffer, float partialTick, int packedLight, int packedOverlay) {
                RenderType glow = RenderType.eyes(GLOW);
                this.getRenderer().reRender(bakedModel, poseStack, bufferSource, animatable, glow, bufferSource.getBuffer(glow),
                        partialTick, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0xFFFFFFFF);
            }
        });
    }

    private static final class Model extends GeoModel<TallEntity> {
        private static final ResourceLocation GEO = CopieConforme.id("geo/entity/tall.geo.json");
        private static final ResourceLocation TEXTURE = CopieConforme.id("textures/entity/tall.png");
        private static final ResourceLocation ANIMATIONS = CopieConforme.id("animations/entity/tall.animation.json");

        @Override
        public ResourceLocation getModelResource(TallEntity animatable) {
            return GEO;
        }

        @Override
        public ResourceLocation getTextureResource(TallEntity animatable) {
            return TEXTURE;
        }

        @Override
        public ResourceLocation getAnimationResource(TallEntity animatable) {
            return ANIMATIONS;
        }

        @Override
        public RenderType getRenderType(TallEntity animatable, ResourceLocation texture) {
            return RenderType.entityCutoutNoCull(texture);
        }
    }
}
