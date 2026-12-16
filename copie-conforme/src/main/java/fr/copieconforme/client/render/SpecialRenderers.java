package fr.copieconforme.client.render;

import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import fr.copieconforme.entity.DisparuEntity;
import fr.copieconforme.entity.GeleEntity;
import fr.copieconforme.entity.PuppeteerEntity;
import fr.copieconforme.story.Story;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import software.bernie.geckolib.cache.object.BakedGeoModel;
import software.bernie.geckolib.cache.object.GeoBone;

import java.util.Map;
import java.util.WeakHashMap;

/** Les rendus particuliers : le Gelé couché sous la glace, les fils du Marionnettiste, le déguisement du Disparu. */
public final class SpecialRenderers {
    private SpecialRenderers() {
    }

    /** Le Gelé : un visage plat cerclé de bras, toujours couché sous la glace (le modèle est fait à plat). */
    public static class Gele extends ScareMobRenderer<GeleEntity> {
        public Gele(EntityRendererProvider.Context context) {
            super(context, "gele", 0.0F);
        }
    }

    /** Le Marionnettiste : des fils partent des mains de ses deux bras de devant jusqu'à votre tête, et d'autres montent vers le ciel. */
    public static class Puppeteer extends ScareMobRenderer<PuppeteerEntity> {
        private static final String[] STRINGS = {"string_r", "string_l", "string_up"};

        public Puppeteer(EntityRendererProvider.Context context) {
            super(context, "marionnettiste", 0.0F);
        }

        @Override
        public void preRender(PoseStack poseStack, PuppeteerEntity animatable, BakedGeoModel model, MultiBufferSource bufferSource,
                              VertexConsumer buffer, boolean isReRender, float partialTick, int packedLight, int packedOverlay, int colour) {
            for (String name : STRINGS) {
                this.getGeoModel().getBone(name).ifPresent(b -> b.setTrackingMatrices(true));
            }
            super.preRender(poseStack, animatable, model, bufferSource, buffer, isReRender, partialTick, packedLight, packedOverlay, colour);
        }

        @Override
        public void render(PuppeteerEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffer, int light) {
            super.render(entity, yaw, partialTick, poseStack, buffer, light);
            LocalPlayer player = Minecraft.getInstance().player;
            if (player == null || entity.getStringTarget().isEmpty() || !entity.getStringTarget().get().equals(player.getUUID())) {
                return;
            }
            Vec3 origin = entity.getPosition(partialTick);
            Vec3 eye = player.getEyePosition(partialTick).subtract(origin);
            VertexConsumer lines = buffer.getBuffer(RenderType.lines());
            PoseStack.Pose pose = poseStack.last();
            float time = entity.tickCount + partialTick;
            for (String name : STRINGS) {
                GeoBone bone = this.getGeoModel().getBone(name).orElse(null);
                if (bone == null || !bone.isTrackingMatrices()) {
                    continue;
                }
                Vector3d w = bone.getWorldPosition();
                // GeckoLib calcule la position monde sans interpolation : on la ramène à l'origine interpolée.
                Vec3 start = new Vec3(w.x - entity.getX(), w.y - entity.getY(), w.z - entity.getZ());
                if (name.equals("string_up")) {
                    // suspendu à rien : trois fils qui montent se perdre dans le noir
                    for (int k = 0; k < 3; k++) {
                        Vec3 top = start.add((k - 1) * 0.35, 24.0, (k - 1) * 0.2);
                        lines.addVertex(pose, (float) start.x, (float) start.y, (float) start.z).setColor(205, 200, 190, 170).setNormal(pose, 0.0F, 1.0F, 0.0F);
                        lines.addVertex(pose, (float) top.x, (float) top.y, (float) top.z).setColor(205, 200, 190, 0).setNormal(pose, 0.0F, 1.0F, 0.0F);
                    }
                    continue;
                }
                Vec3 prev = start;
                int segments = 10;
                for (int i = 1; i <= segments; i++) {
                    float f = i / (float) segments;
                    Vec3 p = start.lerp(eye, f);
                    // Le fil se tend et se relâche, avec une légère courbe.
                    double sag = Math.sin(f * Math.PI) * (0.25 + 0.08 * Mth.sin(time * 0.3F + name.length()));
                    p = p.add(0, -sag, 0);
                    Vec3 n = p.subtract(prev).normalize();
                    lines.addVertex(pose, (float) prev.x, (float) prev.y, (float) prev.z).setColor(225, 222, 210, 200).setNormal(pose, (float) n.x, (float) n.y, (float) n.z);
                    lines.addVertex(pose, (float) p.x, (float) p.y, (float) p.z).setColor(225, 222, 210, 200).setNormal(pose, (float) n.x, (float) n.y, (float) n.z);
                    prev = p;
                }
            }
        }
    }

    /** Le Disparu : déguisé, on dessine « Leo » (un joueur) ; révélé, sa vraie forme GeckoLib. */
    public static class Disparu extends EntityRenderer<DisparuEntity> {
        private final ScareMobRenderer<DisparuEntity> geo;
        private final Map<DisparuEntity, DummyPlayer> disguises = new WeakHashMap<>();

        public Disparu(EntityRendererProvider.Context context) {
            super(context);
            this.geo = new ScareMobRenderer<>(context, "disparu", 0.5F);
            this.shadowRadius = 0.5F;
        }

        @Override
        public void render(DisparuEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffer, int light) {
            if (entity.isRevealed() || !(entity.level() instanceof ClientLevel level)) {
                this.geo.render(entity, yaw, partialTick, poseStack, buffer, light);
                return;
            }
            DummyPlayer leo = this.disguises.computeIfAbsent(entity,
                    e -> new DummyPlayer(level, new GameProfile(Story.DISPARU, Story.DISPARU_NAME), Story.DISPARU));
            copy(entity, leo);
            Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(leo).render(leo, yaw, partialTick, poseStack, buffer, light);
        }

        private static void copy(DisparuEntity from, DummyPlayer to) {
            to.setPos(from.getX(), from.getY(), from.getZ());
            to.xo = from.xo;
            to.yo = from.yo;
            to.zo = from.zo;
            to.xOld = from.xOld;
            to.yOld = from.yOld;
            to.zOld = from.zOld;
            to.setYRot(from.getYRot());
            to.yRotO = from.yRotO;
            to.setXRot(from.getXRot());
            to.xRotO = from.xRotO;
            to.yBodyRot = from.yBodyRot;
            to.yBodyRotO = from.yBodyRotO;
            to.yHeadRot = from.yHeadRot;
            to.yHeadRotO = from.yHeadRotO;
            to.tickCount = from.tickCount;
            to.walkAnimation.position = from.walkAnimation.position;
            to.walkAnimation.speed = from.walkAnimation.speed;
            to.walkAnimation.speedOld = from.walkAnimation.speedOld;
            to.setOnGround(from.onGround());
        }

        @Override
        public ResourceLocation getTextureLocation(DisparuEntity entity) {
            return this.geo.getTextureLocation(entity);
        }

        @Override
        protected boolean shouldShowName(DisparuEntity entity) {
            return false;
        }
    }
}
