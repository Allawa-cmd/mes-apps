package fr.copieconforme.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.TreeMimic;
import fr.copieconforme.entity.TreeShape;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.RenderTypeHelper;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Map;

/**
 * L'Arbre qui sourit, dessiné avec les vrais modèles de blocs (mêmes bûches, mêmes feuilles teintées par le
 * biome, même lumière) : impossible à distinguer d'un arbre… jusqu'à ce que la tête se retourne.
 */
public class TreeMimicRenderer extends EntityRenderer<TreeMimic> {
    private static final ResourceLocation GRIN = CopieConforme.id("textures/entity/tree_grin.png");
    private static final ResourceLocation GRIN_OPEN = CopieConforme.id("textures/entity/tree_grin_open.png");
    private static final ResourceLocation EYES = CopieConforme.id("textures/entity/tree_eyes.png");
    private static final float[] LEG_ANGLES = {30, 90, 150, 210, 270, 330};
    private final BlockRenderDispatcher blocks;

    public TreeMimicRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.blocks = context.getBlockRenderDispatcher();
        this.shadowRadius = 0.0F;
    }

    @Override
    public void render(TreeMimic e, float yaw, float partialTick, PoseStack ps, MultiBufferSource buffer, int light) {
        TreeShape shape = e.getShape();
        if (shape == null) {
            return;
        }
        int state = e.getState();
        float t = e.tickCount - e.stateStartTick + partialTick;
        this.shadowRadius = state == TreeMimic.HIDDEN || state == TreeMimic.TURN ? 0.0F : 0.9F;
        float body = Mth.rotLerp(partialTick, e.yBodyRotO, e.yBodyRot);
        float lift = switch (state) {
            case TreeMimic.RISE -> TreeMimic.RISE_HEIGHT * smooth(t / TreeMimic.RISE_TICKS);
            case TreeMimic.CHASE, TreeMimic.GRAB -> TreeMimic.RISE_HEIGHT;
            case TreeMimic.SINK -> TreeMimic.RISE_HEIGHT * (1.0F - smooth(t / 10.0F)) - 7.5F * smooth((t - 8.0F) / (TreeMimic.SINK_TICKS - 8.0F));
            default -> 0.0F;
        };
        float legs = switch (state) {
            case TreeMimic.RISE -> smooth(t / TreeMimic.RISE_TICKS);
            case TreeMimic.CHASE, TreeMimic.GRAB -> 1.0F;
            case TreeMimic.SINK -> 1.0F - smooth(t / 12.0F);
            default -> 0.0F;
        };
        float headRel = switch (state) {
            case TreeMimic.TURN -> e.getFaceYaw() + 180.0F * (1.0F - smooth(t / TreeMimic.TURN_TICKS)) - body;
            case TreeMimic.RISE -> e.getFaceYaw() - body;
            default -> 0.0F;
        };
        boolean face = state != TreeMimic.HIDDEN;
        boolean open = (state == TreeMimic.GRAB && t > 18) || (state == TreeMimic.CHASE && (e.tickCount / 7) % 6 == 0);
        float walkPos = e.walkAnimation.position(partialTick);
        float walkSpeed = Math.min(1.0F, e.walkAnimation.speed(partialTick) * 1.6F);
        float time = e.tickCount + partialTick;

        ps.pushPose();
        ps.mulPose(Axis.YP.rotationDegrees(-body));
        if (state == TreeMimic.CHASE) {
            ps.mulPose(Axis.ZP.rotationDegrees(Mth.sin(walkPos * 0.9F) * 5.0F * walkSpeed));
            ps.mulPose(Axis.XP.rotationDegrees(6.0F * walkSpeed));
        }
        ps.translate(0.0F, lift, 0.0F);
        BlockPos world = BlockPos.containing(e.getX(), e.getY() + Math.max(0.0F, lift), e.getZ());
        RandomSource random = RandomSource.create();
        int shake = e.getShake();
        for (Map.Entry<BlockPos, BlockState> entry : shape.blocks.entrySet()) {
            BlockPos rel = entry.getKey();
            BlockState bs = entry.getValue();
            boolean head = rel.getX() == 0 && rel.getY() == 1 && rel.getZ() == 0;
            ps.pushPose();
            ps.translate(rel.getX() - 0.5F, rel.getY(), rel.getZ() - 0.5F);
            if (head && headRel != 0.0F) {
                ps.translate(0.5F, 0.0F, 0.5F);
                ps.mulPose(Axis.YP.rotationDegrees(-headRel));
                ps.translate(-0.5F, 0.0F, -0.5F);
            }
            if (bs.getBlock() instanceof LeavesBlock && (shake > 0 || state == TreeMimic.CHASE || state == TreeMimic.GRAB || state == TreeMimic.TURN)) {
                float amp = shake > 0 ? 0.07F : 0.035F;
                ps.translate(Mth.sin(time * 1.7F + rel.getX() * 3 + rel.getY()) * amp,
                        Mth.sin(time * 2.3F + rel.getZ() * 5) * amp * 0.5F,
                        Mth.cos(time * 1.9F + rel.getY() * 2) * amp);
            }
            this.block(e, bs, world.offset(rel), ps, buffer, random);
            if (face && head) {
                face(ps, buffer, light, open);
            }
            ps.popPose();
        }
        if (legs > 0.01F) {
            this.legs(e, shape.log(), ps, buffer, light, legs, lift, state, t, walkPos, walkSpeed);
        }
        ps.popPose();
        super.render(e, yaw, partialTick, ps, buffer, light);
    }

    private void block(TreeMimic e, BlockState bs, BlockPos pos, PoseStack ps, MultiBufferSource buffer, RandomSource random) {
        BakedModel model = this.blocks.getBlockModel(bs);
        long seed = bs.getSeed(pos);
        for (RenderType type : model.getRenderTypes(bs, RandomSource.create(seed), ModelData.EMPTY)) {
            this.blocks.getModelRenderer().tesselateBlock(e.level(), model, bs, pos, ps,
                    buffer.getBuffer(RenderTypeHelper.getMovingBlockRenderType(type)), false, random, seed,
                    OverlayTexture.NO_OVERLAY, ModelData.EMPTY, type);
        }
    }

    /** Le visage sur la face +Z de la bûche-tête : sourire (fermé ou grand ouvert) et yeux qui brillent dans le noir. */
    private static void face(PoseStack ps, MultiBufferSource buffer, int light, boolean open) {
        PoseStack.Pose pose = ps.last();
        quad(buffer.getBuffer(RenderType.entityCutoutNoCull(open ? GRIN_OPEN : GRIN)), pose, light, 1.003F);
        quad(buffer.getBuffer(RenderType.eyes(EYES)), pose, 0xF000F0, 1.004F);
    }

    private static void quad(VertexConsumer vc, PoseStack.Pose pose, int light, float z) {
        vertex(vc, pose, 0.0F, 0.0F, z, 0.0F, 1.0F, light);
        vertex(vc, pose, 1.0F, 0.0F, z, 1.0F, 1.0F, light);
        vertex(vc, pose, 1.0F, 1.0F, z, 1.0F, 0.0F, light);
        vertex(vc, pose, 0.0F, 1.0F, z, 0.0F, 0.0F, light);
    }

    private static void vertex(VertexConsumer vc, PoseStack.Pose pose, float x, float y, float z, float u, float v, int light) {
        vc.addVertex(pose, x, y, z).setColor(255, 255, 255, 255).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, 0.0F, 0.0F, 1.0F);
    }

    /** Six racines en pattes d'araignée ; les deux de devant vous enserrent quand il vous tient. */
    private void legs(TreeMimic e, BlockState log, PoseStack ps, MultiBufferSource buffer, int light, float ext,
                      float lift, int state, float t, float walkPos, float walkSpeed) {
        BlockState bar = log.hasProperty(RotatedPillarBlock.AXIS) ? log.setValue(RotatedPillarBlock.AXIS, Direction.Axis.Y) : log;
        for (int i = 0; i < LEG_ANGLES.length; i++) {
            float a = LEG_ANGLES[i] * Mth.DEG_TO_RAD;
            float cx = Mth.cos(a);
            float cz = Mth.sin(a);
            Vector3f hip = new Vector3f(cx * 0.36F, 0.3F, cz * 0.36F);
            float phase = walkPos * 0.75F + (i % 2 == 0 ? 0.0F : Mth.PI);
            float step = state == TreeMimic.CHASE ? Math.max(0.0F, Mth.sin(phase)) * 0.5F * walkSpeed : 0.0F;
            float stride = state == TreeMimic.CHASE ? Mth.cos(phase) * 0.45F * walkSpeed : 0.0F;
            float reach = 1.55F + 0.12F * Mth.sin(i * 1.7F);
            Vector3f foot = new Vector3f(cx * reach, -lift + step, cz * reach + stride);
            boolean arm = state == TreeMimic.GRAB && (i == 0 || i == 2);
            if (arm) {
                float wrap = smooth(t / 8.0F);
                Vector3f hold = new Vector3f(i == 0 ? 0.42F : -0.42F, 0.85F, 1.2F);
                foot.lerp(hold, wrap);
            }
            // pied à moitié replié pendant qu'elles poussent
            Vector3f footNow = new Vector3f(hip).lerp(foot, ext);
            Vector3f mid = new Vector3f(hip).lerp(footNow, 0.45F);
            Vector3f out = new Vector3f(cx, 0.0F, cz).mul(0.55F * ext);
            Vector3f knee = mid.add(out).add(0.0F, (arm ? 0.35F : 1.0F) * ext, 0.0F);
            // Une vraie racine : épaisse contre le tronc, qui s'affine en courbe jusqu'à la pointe.
            int parts = 6;
            Vector3f prev = new Vector3f(hip);
            for (int k = 1; k <= parts; k++) {
                float s = k / (float) parts;
                Vector3f p = bezier(hip, knee, footNow, s);
                float th = 0.32F - 0.22F * (k - 1) / (parts - 1);
                this.segment(ps, buffer, light, bar, prev, p, th);
                if (k == 2) {
                    // une radicelle qui part du genou vers le sol
                    Vector3f spur = new Vector3f(p).add(cx * 0.4F * ext, -0.55F * ext, cz * 0.4F * ext);
                    this.segment(ps, buffer, light, bar, p, spur, 0.1F);
                }
                prev = p;
            }
            // deux griffes de racine au bout, écartées
            Vector3f side = new Vector3f(-cz, 0.0F, cx).mul(0.16F * ext);
            Vector3f claw = new Vector3f(footNow).add(cx * 0.32F * ext, -0.12F * ext, cz * 0.32F * ext);
            this.segment(ps, buffer, light, bar, footNow, new Vector3f(claw).add(side), 0.08F);
            this.segment(ps, buffer, light, bar, footNow, new Vector3f(claw).sub(side), 0.07F);
        }
    }

    private static Vector3f bezier(Vector3f a, Vector3f c, Vector3f b, float t) {
        float u = 1.0F - t;
        return new Vector3f(a).mul(u * u).add(new Vector3f(c).mul(2.0F * u * t)).add(new Vector3f(b).mul(t * t));
    }

    private void segment(PoseStack ps, MultiBufferSource buffer, int light, BlockState bar, Vector3f a, Vector3f b, float th) {
        Vector3f d = new Vector3f(b).sub(a);
        float len = d.length();
        if (len < 1.0E-3F) {
            return;
        }
        ps.pushPose();
        ps.translate(a.x, a.y, a.z);
        ps.mulPose(new Quaternionf().rotationTo(0.0F, 1.0F, 0.0F, d.x / len, d.y / len, d.z / len));
        ps.scale(th, len, th);
        ps.translate(-0.5F, 0.0F, -0.5F);
        this.blocks.renderSingleBlock(bar, ps, buffer, light, OverlayTexture.NO_OVERLAY);
        ps.popPose();
    }

    private static float smooth(float v) {
        float c = Mth.clamp(v, 0.0F, 1.0F);
        return c * c * (3.0F - 2.0F * c);
    }

    @Override
    public ResourceLocation getTextureLocation(TreeMimic entity) {
        return TextureAtlas.LOCATION_BLOCKS;
    }

    @Override
    protected boolean shouldShowName(TreeMimic entity) {
        return false;
    }
}
