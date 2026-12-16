package fr.copieconforme.client.render;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.FailedCopyEntity;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.resources.ResourceLocation;

/** Modèle vanilla (vache, cochon, villageois) avec une texture « ratée ». */
public class FailedCopyRenderer<M extends EntityModel<FailedCopyEntity>> extends MobRenderer<FailedCopyEntity, M> {
    private final ResourceLocation texture;

    public FailedCopyRenderer(EntityRendererProvider.Context context, M model, float shadow, String textureName) {
        super(context, model, shadow);
        this.texture = CopieConforme.id("textures/entity/" + textureName + ".png");
    }

    @Override
    public ResourceLocation getTextureLocation(FailedCopyEntity entity) {
        return this.texture;
    }
}
