package fr.copieconforme.client.render;

import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.vertex.PoseStack;
import fr.copieconforme.entity.ImitatorEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Rendu de l'Imitateur : sous un déguisement, on dessine un vrai mob ou un « joueur » fantôme
 * qui recopie ses mouvements ; sous sa vraie forme, le modèle GeckoLib étiré.
 */
public class ImitatorRenderer extends EntityRenderer<ImitatorEntity> {
    private final ImitatorGeoRenderer geo;
    private final Map<ImitatorEntity, Disguise> disguises = new WeakHashMap<>();

    private record Disguise(String key, Entity entity) {
    }

    public ImitatorRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.geo = new ImitatorGeoRenderer(context);
        this.shadowRadius = 0.5F;
    }

    @Override
    public void render(ImitatorEntity entity, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffer, int light) {
        if (entity.getForm() != ImitatorEntity.Form.TRUE) {
            Entity dummy = this.disguiseFor(entity);
            if (dummy != null) {
                copyState(entity, dummy);
                renderDummy(dummy, yaw, partialTick, poseStack, buffer, light);
                return;
            }
        }
        this.geo.render(entity, yaw, partialTick, poseStack, buffer, light);
    }

    @Override
    public ResourceLocation getTextureLocation(ImitatorEntity entity) {
        return ImitatorGeoModel.DEFAULT_TEXTURE;
    }

    @Override
    protected boolean shouldShowName(ImitatorEntity entity) {
        return false;
    }

    @Nullable
    private Entity disguiseFor(ImitatorEntity entity) {
        String key = entity.getForm() == ImitatorEntity.Form.MOB
                ? "mob|" + entity.getMobType()
                : "player|" + entity.getCopyUuid().map(UUID::toString).orElse("") + "|" + entity.getCopyName();
        Disguise current = this.disguises.get(entity);
        if (current != null && current.key().equals(key)) {
            return current.entity();
        }
        Entity created = create(entity);
        if (created != null) {
            this.disguises.put(entity, new Disguise(key, created));
        }
        return created;
    }

    @Nullable
    private static Entity create(ImitatorEntity entity) {
        if (!(entity.level() instanceof ClientLevel level)) {
            return null;
        }
        if (entity.getForm() == ImitatorEntity.Form.MOB) {
            EntityType<?> type = entity.getMobType();
            if (type == null) {
                return null;
            }
            Entity mob = type.create(level);
            if (mob instanceof Mob m) {
                m.setNoAi(true);
            }
            return mob;
        }
        UUID uuid = entity.getCopyUuid().orElse(null);
        if (uuid == null) {
            return null;
        }
        return new DummyPlayer(level, new GameProfile(uuid, entity.getCopyName()), uuid);
    }

    private static void copyState(ImitatorEntity from, Entity to) {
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
        to.tickCount = from.tickCount;
        to.setOnGround(from.onGround());
        if (to instanceof LivingEntity living) {
            living.yBodyRot = from.yBodyRot;
            living.yBodyRotO = from.yBodyRotO;
            living.yHeadRot = from.yHeadRot;
            living.yHeadRotO = from.yHeadRotO;
            living.walkAnimation.position = from.walkAnimation.position;
            living.walkAnimation.speed = from.walkAnimation.speed;
            living.walkAnimation.speedOld = from.walkAnimation.speedOld;
            living.swinging = from.swinging;
            living.swingTime = from.swingTime;
            living.attackAnim = from.attackAnim;
            living.oAttackAnim = from.oAttackAnim;
            living.swingingArm = from.swingingArm;
            ItemStack held = from.getMainHandItem();
            if (!ItemStack.matches(living.getMainHandItem(), held)) {
                living.setItemSlot(EquipmentSlot.MAINHAND, held.copy());
            }
        }
    }

    private static <E extends Entity> void renderDummy(E dummy, float yaw, float partialTick, PoseStack poseStack, MultiBufferSource buffer, int light) {
        EntityRenderer<? super E> renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(dummy);
        renderer.render(dummy, yaw, partialTick, poseStack, buffer, light);
    }
}
