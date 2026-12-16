package fr.copieconforme.client.render;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.ImitatorEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.constant.DataTickets;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.model.data.EntityModelData;

import java.util.UUID;

/** Modèle de la vraie forme. Texture : la skin du joueur copié (étirée) ou la peau grise par défaut. */
public class ImitatorGeoModel extends GeoModel<ImitatorEntity> {
    public static final ResourceLocation DEFAULT_TEXTURE = CopieConforme.id("textures/entity/imitator.png");
    private static final ResourceLocation MODEL = CopieConforme.id("geo/entity/imitator.geo.json");
    private static final ResourceLocation ANIMATIONS = CopieConforme.id("animations/entity/imitator.animation.json");

    @Override
    public ResourceLocation getModelResource(ImitatorEntity entity) {
        return MODEL;
    }

    @Override
    public ResourceLocation getTextureResource(ImitatorEntity entity) {
        return texture(entity);
    }

    @Override
    public ResourceLocation getAnimationResource(ImitatorEntity entity) {
        return ANIMATIONS;
    }

    @Override
    public RenderType getRenderType(ImitatorEntity entity, ResourceLocation texture) {
        return RenderType.entityCutoutNoCull(texture);
    }

    public static ResourceLocation texture(ImitatorEntity entity) {
        if (entity.usesCopiedSkin()) {
            UUID uuid = entity.getCopyUuid().orElse(null);
            if (uuid != null) {
                ClientPacketListener connection = Minecraft.getInstance().getConnection();
                PlayerInfo info = connection != null ? connection.getPlayerInfo(uuid) : null;
                return info != null ? info.getSkin().texture() : DefaultPlayerSkin.get(uuid).texture();
            }
        }
        return DEFAULT_TEXTURE;
    }

    @Override
    public void setCustomAnimations(ImitatorEntity entity, long instanceId, AnimationState<ImitatorEntity> state) {
        super.setCustomAnimations(entity, instanceId, state);
        GeoBone head = this.getAnimationProcessor().getBone("head");
        EntityModelData data = state.getData(DataTickets.ENTITY_MODEL_DATA);
        if (head != null && data != null) {
            head.setRotX(head.getRotX() + data.headPitch() * Mth.DEG_TO_RAD);
            head.setRotY(head.getRotY() + data.netHeadYaw() * Mth.DEG_TO_RAD);
        }
    }
}
