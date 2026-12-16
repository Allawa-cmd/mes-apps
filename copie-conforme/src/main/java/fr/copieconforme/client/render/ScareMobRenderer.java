package fr.copieconforme.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.ScareMob;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.constant.DataTickets;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.model.data.EntityModelData;
import software.bernie.geckolib.renderer.GeoEntityRenderer;
import software.bernie.geckolib.renderer.layer.GeoRenderLayer;

/**
 * Rendu GeckoLib commun aux monstres des frayeurs : modèle geo/entity/&lt;nom&gt;.geo.json, texture
 * textures/entity/&lt;nom&gt;.png, parties lumineuses &lt;nom&gt;_glow.png (yeux qui brillent dans le noir),
 * tête qui suit le regard de l'entité.
 */
public class ScareMobRenderer<T extends ScareMob> extends GeoEntityRenderer<T> {
    public ScareMobRenderer(EntityRendererProvider.Context context, String name, float shadow) {
        super(context, new Model<>(name));
        this.shadowRadius = shadow;
        ResourceLocation glow = CopieConforme.id("textures/entity/" + name + "_glow.png");
        this.addRenderLayer(new GeoRenderLayer<>(this) {
            @Override
            public void render(PoseStack poseStack, T animatable, BakedGeoModel bakedModel, RenderType renderType,
                               MultiBufferSource bufferSource, VertexConsumer buffer, float partialTick, int packedLight, int packedOverlay) {
                RenderType eyes = RenderType.eyes(glow);
                this.getRenderer().reRender(bakedModel, poseStack, bufferSource, animatable, eyes, bufferSource.getBuffer(eyes),
                        partialTick, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0xFFFFFFFF);
            }
        });
    }

    public static class Model<T extends ScareMob> extends GeoModel<T> {
        private final ResourceLocation geo;
        private final ResourceLocation texture;
        private final ResourceLocation animations;

        public Model(String name) {
            this.geo = CopieConforme.id("geo/entity/" + name + ".geo.json");
            this.texture = CopieConforme.id("textures/entity/" + name + ".png");
            this.animations = CopieConforme.id("animations/entity/" + name + ".animation.json");
        }

        @Override
        public ResourceLocation getModelResource(T animatable) {
            return this.geo;
        }

        @Override
        public ResourceLocation getTextureResource(T animatable) {
            return this.texture;
        }

        @Override
        public ResourceLocation getAnimationResource(T animatable) {
            return this.animations;
        }

        @Override
        public RenderType getRenderType(T animatable, ResourceLocation texture) {
            return RenderType.entityCutoutNoCull(texture);
        }

        @Override
        public void setCustomAnimations(T animatable, long instanceId, AnimationState<T> state) {
            super.setCustomAnimations(animatable, instanceId, state);
            GeoBone head = this.getAnimationProcessor().getBone("head");
            EntityModelData data = state.getData(DataTickets.ENTITY_MODEL_DATA);
            if (head != null && data != null) {
                head.setRotX(head.getRotX() + data.headPitch() * Mth.DEG_TO_RAD * 0.6F);
                head.setRotY(head.getRotY() + data.netHeadYaw() * Mth.DEG_TO_RAD * 0.6F);
            }
        }
    }
}
