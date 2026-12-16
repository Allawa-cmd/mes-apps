package fr.copieconforme.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.block.OldTvBlock;
import fr.copieconforme.block.OldTvBlockEntity;
import fr.copieconforme.client.Footage;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

/**
 * L'écran de la vieille télé : neige, puis votre propre vidéo d'il y a dix minutes (accélérée, en noir et
 * hachée), puis… le direct : ce que vous voyez en ce moment, la télé dans la télé dans la télé.
 */
public class OldTvRenderer implements BlockEntityRenderer<OldTvBlockEntity> {
    private static final ResourceLocation STATIC = CopieConforme.id("textures/gui/static.png");
    private static final RandomSource RANDOM = RandomSource.create();
    private static final float X0 = -0.375F;
    private static final float X1 = 0.375F;
    private static final float Y0 = 0.25F;
    private static final float Y1 = 0.875F;
    private static final float Z = 0.5008F;
    private static final int FULL = 0xF000F0;
    private final Font font;

    public OldTvRenderer(BlockEntityRendererProvider.Context context) {
        this.font = context.getFont();
    }

    @Override
    public void render(OldTvBlockEntity tv, float partialTick, PoseStack ps, MultiBufferSource buffer, int light, int overlay) {
        BlockState state = tv.getBlockState();
        if (tv.getLevel() == null || !state.hasProperty(OldTvBlock.ON) || !state.getValue(OldTvBlock.ON) || tv.start() < 0) {
            return;
        }
        float t = tv.getLevel().getGameTime() - tv.start() + partialTick;
        if (t < 0) {
            return;
        }
        Direction facing = state.getValue(OldTvBlock.FACING);
        ps.pushPose();
        ps.translate(0.5F, 0.0F, 0.5F);
        ps.mulPose(Axis.YP.rotationDegrees(-facing.toYRot()));
        int footageEnd = OldTvBlockEntity.STATIC_TICKS + OldTvBlockEntity.FOOTAGE_TICKS;
        int liveEnd = footageEnd + OldTvBlockEntity.LIVE_TICKS;
        if (t < OldTvBlockEntity.STATIC_TICKS || t >= liveEnd) {
            snow(ps, buffer, 1.0F);
        } else if (t < footageEnd) {
            int n = Footage.frameCount();
            int i = (int) ((t - OldTvBlockEntity.STATIC_TICKS) / OldTvBlockEntity.FOOTAGE_TICKS * n);
            if (n > 0 && Footage.bind(i)) {
                frame(ps, buffer);
                snow(ps, buffer, 0.16F);
                boolean blink = ((int) t / 10) % 2 == 0;
                text(ps, buffer, Component.translatable("copieconforme.tv.rec").getString(), true, blink ? 0xFFE02020 : 0x00000000);
                long secs = Footage.ageTicks(i) / 20;
                text(ps, buffer, String.format("-%02d:%02d", secs / 60, secs % 60), false, 0xFFE8E8E8);
            } else {
                snow(ps, buffer, 1.0F);
                text(ps, buffer, Component.translatable("copieconforme.tv.nosignal").getString(), true, 0xFFE8E8E8);
            }
        } else {
            Footage.wantLive();
            if (Footage.bind(-1)) {
                frame(ps, buffer);
                snow(ps, buffer, 0.12F);
            } else {
                snow(ps, buffer, 1.0F);
            }
            text(ps, buffer, Component.translatable("copieconforme.tv.live").getString(), true, ((int) t / 6) % 2 == 0 ? 0xFFE02020 : 0xFFFFFFFF);
        }
        ps.popPose();
    }

    /** L'image enregistrée, recadrée au format de l'écran (les textures d'écran sont à l'envers en hauteur). */
    private static void frame(PoseStack ps, MultiBufferSource buffer) {
        VertexConsumer vc = buffer.getBuffer(RenderType.entitySolid(Footage.FRAME_TEXTURE));
        float crop = (X1 - X0) / (Y1 - Y0) / (Footage.WIDTH / (float) Footage.HEIGHT);
        float u0 = 0.5F - crop / 2.0F;
        float u1 = 0.5F + crop / 2.0F;
        quad(vc, ps.last(), Z, u0, 0.0F, u1, 1.0F, true, 255);
    }

    private static void snow(PoseStack ps, MultiBufferSource buffer, float alpha) {
        float u = RANDOM.nextFloat() * 0.6F;
        float v = RANDOM.nextFloat() * 0.6F;
        if (alpha >= 1.0F) {
            quad(buffer.getBuffer(RenderType.entitySolid(STATIC)), ps.last(), Z, u, v, u + 0.36F, v + 0.3F, false, 255);
        } else {
            quad(buffer.getBuffer(RenderType.entityTranslucent(STATIC)), ps.last(), Z + 0.0004F, u, v, u + 0.36F, v + 0.3F, false, (int) (alpha * 255));
        }
    }

    /** Un rectangle sur l'écran ; flipV pour les images venues de la carte graphique. */
    private static void quad(VertexConsumer vc, PoseStack.Pose pose, float z, float u0, float v0, float u1, float v1, boolean flipV, int alpha) {
        float top = flipV ? v1 : v0;
        float bottom = flipV ? v0 : v1;
        vertex(vc, pose, X0, Y0, z, u0, bottom, alpha);
        vertex(vc, pose, X1, Y0, z, u1, bottom, alpha);
        vertex(vc, pose, X1, Y1, z, u1, top, alpha);
        vertex(vc, pose, X0, Y1, z, u0, top, alpha);
    }

    private static void vertex(VertexConsumer vc, PoseStack.Pose pose, float x, float y, float z, float u, float v, int alpha) {
        // Normale vers le haut : l'écran s'éclaire lui-même, quelle que soit sa direction.
        vc.addVertex(pose, x, y, z).setColor(255, 255, 255, alpha).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(FULL).setNormal(pose, 0.0F, 1.0F, 0.0F);
    }

    /** Texte d'incrustation façon caméscope, en haut à gauche ou en bas à droite. */
    private void text(PoseStack ps, MultiBufferSource buffer, String text, boolean topLeft, int color) {
        if ((color >>> 24) == 0) {
            return;
        }
        float s = 0.0085F;
        float w = this.font.width(text) * s;
        ps.pushPose();
        if (topLeft) {
            ps.translate(X0 + 0.035F, Y1 - 0.03F, Z + 0.001F);
        } else {
            ps.translate(X1 - 0.035F - w, Y0 + 0.03F + 9 * s, Z + 0.001F);
        }
        ps.scale(s, -s, s);
        this.font.drawInBatch(text, 0.0F, 0.0F, color, true, ps.last().pose(), buffer, Font.DisplayMode.POLYGON_OFFSET, 0, FULL);
        ps.popPose();
    }
}
