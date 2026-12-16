package fr.copieconforme.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import fr.copieconforme.client.Darkness;
import net.minecraft.client.renderer.LightTexture;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Assombrit la table de lumière juste avant qu'elle soit envoyée à la carte graphique. */
@Mixin(LightTexture.class)
public abstract class LightTextureMixin {
    @Shadow
    @Final
    private NativeImage lightPixels;

    @Inject(method = "updateLightTexture", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/texture/DynamicTexture;upload()V"))
    private void copieconforme$darken(float partialTicks, CallbackInfo ci) {
        Darkness.apply(this.lightPixels);
    }
}
