package fr.copieconforme.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.ImitatorEntity;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.renderer.GeoRenderer;
import software.bernie.geckolib.renderer.layer.GeoRenderLayer;

/**
 * Corruption posée par-dessus la skin copiée : orbites vides, larmes et veines noires, mains pourries,
 * gueule noire, dents et griffes. Ton pote, mais quelque chose a pourri de l'intérieur.
 */
public class ImitatorCorruptionLayer extends GeoRenderLayer<ImitatorEntity> {
    private static final ResourceLocation CORRUPTION = CopieConforme.id("textures/entity/imitator_corruption.png");

    public ImitatorCorruptionLayer(GeoRenderer<ImitatorEntity> renderer) {
        super(renderer);
    }

    @Override
    public void render(PoseStack poseStack, ImitatorEntity animatable, BakedGeoModel bakedModel, RenderType renderType,
                       MultiBufferSource bufferSource, VertexConsumer buffer, float partialTick, int packedLight, int packedOverlay) {
        RenderType corruption = RenderType.entityTranslucent(CORRUPTION);
        this.getRenderer().reRender(bakedModel, poseStack, bufferSource, animatable, corruption, bufferSource.getBuffer(corruption),
                partialTick, packedLight, packedOverlay, 0xFFFFFFFF);
    }
}
