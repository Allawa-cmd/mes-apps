package fr.copieconforme.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.boss.HorrorBoss;
import fr.copieconforme.boss.MarionnettisteBoss;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoEntityRenderer;
import software.bernie.geckolib.renderer.layer.GeoRenderLayer;

/** Rendu des boss : modèle GeckoLib, parties lumineuses ; pour le Marionnettiste géant, ses fils. */
public class BossRenderer<T extends HorrorBoss> extends GeoEntityRenderer<T> {
    private final String name;

    public BossRenderer(EntityRendererProvider.Context context, String name, float shadow) {
        super(context, new Model<>(name));
        this.name = name;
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

    @Override
    public void preRender(PoseStack poseStack, T animatable, BakedGeoModel model, MultiBufferSource bufferSource, VertexConsumer buffer,
                          boolean isReRender, float partialTick, int packedLight, int packedOverlay, int colour) {
        if (animatable instanceof MarionnettisteBoss) {
            for (int i = 1; i <= 8; i++) {
                this.getGeoModel().getBone("string" + i).ifPresent(b -> b.setTrackingMatrices(true));
            }
        }
        super.preRender(poseStack, animatable, model, bufferSource, buffer, isReRender, partialTick, packedLight, packedOverlay, colour);
    }

    @Override
    public void render(T entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffer, int light) {
        super.render(entity, yaw, partialTick, poseStack, buffer, light);
        if (!(entity instanceof MarionnettisteBoss boss)) {
            return;
        }
        // Chaque main tient un fil qui monte se perdre dans les cintres ; pendant le contrôle, deux fils vont jusqu'à la tête de sa victime.
        VertexConsumer lines = buffer.getBuffer(RenderType.lines());
        PoseStack.Pose pose = poseStack.last();
        Vec3 origin = entity.getPosition(partialTick);
        Player victim = boss.getControlled().map(id -> Minecraft.getInstance().level.getPlayerByUUID(id)).orElse(null);
        for (int i = 1; i <= 8; i++) {
            GeoBone bone = this.getGeoModel().getBone("string" + i).orElse(null);
            if (bone == null || !bone.isTrackingMatrices()) {
                continue;
            }
            Vector3d w = bone.getWorldPosition();
            Vec3 a = new Vec3(w.x - entity.getX(), w.y - entity.getY(), w.z - entity.getZ());
            Vec3 b = victim != null && i <= 2 ? victim.getEyePosition(partialTick).subtract(origin) : a.add(0, 20, 0);
            Vec3 n = b.subtract(a).normalize();
            lines.addVertex(pose, (float) a.x, (float) a.y, (float) a.z).setColor(225, 220, 205, 210).setNormal(pose, (float) n.x, (float) n.y, (float) n.z);
            lines.addVertex(pose, (float) b.x, (float) b.y, (float) b.z).setColor(225, 220, 205, victim != null && i <= 2 ? 210 : 0).setNormal(pose, (float) n.x, (float) n.y, (float) n.z);
        }
    }

    public static class Model<T extends HorrorBoss> extends GeoModel<T> {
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
    }
}
