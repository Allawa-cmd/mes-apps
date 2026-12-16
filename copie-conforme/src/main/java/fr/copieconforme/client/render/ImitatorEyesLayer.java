package fr.copieconforme.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.ImitatorEntity;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.renderer.GeoRenderer;
import software.bernie.geckolib.renderer.layer.GeoRenderLayer;

/** Deux pupilles qui brillent : dans le noir total, c'est tout ce qu'on voit de lui. */
public class ImitatorEyesLayer extends GeoRenderLayer<ImitatorEntity> {
    private static final ResourceLocation EYES = CopieConforme.id("textures/entity/imitator_eyes.png");

    public ImitatorEyesLayer(GeoRenderer<ImitatorEntity> renderer) {
        super(renderer);
    }

    @Override
    public void render(PoseStack poseStack, ImitatorEntity animatable, BakedGeoModel bakedModel, RenderType renderType,
                       MultiBufferSource bufferSource, VertexConsumer buffer, float partialTick, int packedLight, int packedOverlay) {
        RenderType eyes = RenderType.eyes(EYES);
        this.getRenderer().reRender(bakedModel, poseStack, bufferSource, animatable, eyes, bufferSource.getBuffer(eyes),
                partialTick, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0xFFFFFFFF);
    }
}
