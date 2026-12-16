package fr.copieconforme.client;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.client.render.FailedCopyRenderer;
import fr.copieconforme.client.render.ImitatorRenderer;
import fr.copieconforme.client.render.OldTvRenderer;
import fr.copieconforme.client.render.ScareMobRenderer;
import fr.copieconforme.client.render.SpecialRenderers;
import fr.copieconforme.client.render.TallRenderer;
import fr.copieconforme.client.render.TreeMimicRenderer;
import fr.copieconforme.registry.ModBlockEntities;
import fr.copieconforme.dev.AutoTest;
import fr.copieconforme.entity.ImitatorBoss;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModItems;
import net.minecraft.client.model.CowModel;
import net.minecraft.client.model.PigModel;
import net.minecraft.client.model.VillagerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.item.ItemProperties;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

/** Point d'entrée côté client (jamais chargé sur un serveur dédié). */
@Mod(value = CopieConforme.MODID, dist = Dist.CLIENT)
public class CopieConformeClient {
    public CopieConformeClient(IEventBus modBus, ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        modBus.addListener(CopieConformeClient::onRenderers);
        modBus.addListener(CopieConformeClient::onSetup);
        modBus.addListener(CopieConformeClient::onGuiLayers);
        modBus.addListener(CopieConformeClient::onDimensionEffects);
        NeoForge.EVENT_BUS.addListener(ClientScares::onClientTick);
        NeoForge.EVENT_BUS.addListener(ClientScares::onCameraAngles);
        NeoForge.EVENT_BUS.addListener(CopieSkyEffects::onFogColor);
        NeoForge.EVENT_BUS.addListener(CopieSkyEffects::onRenderFog);
        NeoForge.EVENT_BUS.addListener(CameraPuppet::onRenderFrame);
        NeoForge.EVENT_BUS.addListener(ScreenFx::onRenderGuiPre);
        NeoForge.EVENT_BUS.addListener(InventoryCurse::onOpening);
        NeoForge.EVENT_BUS.addListener(InventoryCurse::onRender);
        NeoForge.EVENT_BUS.addListener(InventoryCurse::onKey);
        NeoForge.EVENT_BUS.addListener(InventoryCurse::onMouse);
        NeoForge.EVENT_BUS.addListener(HauntedScreenshot::onScreenshot);
        NeoForge.EVENT_BUS.addListener(TraitorVision::onRenderPlayer);
        AutoTest.init(NeoForge.EVENT_BUS);
    }

    private static void onRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(ModEntities.IMITATOR.get(), ImitatorRenderer::new);
        event.registerEntityRenderer(ModEntities.IMITATOR_BOSS.get(), CopieConformeClient::bossRenderer);
        event.registerEntityRenderer(ModEntities.TREE_MIMIC.get(), TreeMimicRenderer::new);
        event.registerEntityRenderer(ModEntities.TALL.get(), TallRenderer::new);
        event.registerEntityRenderer(ModEntities.NOYEE.get(), ctx -> new ScareMobRenderer<>(ctx, "noyee", 0.4F));
        event.registerEntityRenderer(ModEntities.GELE.get(), SpecialRenderers.Gele::new);
        event.registerEntityRenderer(ModEntities.PUPPETEER.get(), SpecialRenderers.Puppeteer::new);
        event.registerEntityRenderer(ModEntities.DISPARU.get(), SpecialRenderers.Disparu::new);
        event.registerEntityRenderer(ModEntities.AFFAME.get(), ctx -> new ScareMobRenderer<>(ctx, "affame", 0.6F));
        event.registerEntityRenderer(ModEntities.CREUX.get(), ctx -> new ScareMobRenderer<>(ctx, "creux", 0.5F));
        event.registerEntityRenderer(ModEntities.MERE.get(), ctx -> new fr.copieconforme.client.render.BossRenderer<>(ctx, "mere", 2.5F));
        event.registerEntityRenderer(ModEntities.ROI_ARBRE.get(), ctx -> new fr.copieconforme.client.render.BossRenderer<>(ctx, "roi_arbre", 2.0F));
        event.registerEntityRenderer(ModEntities.MARIONNETTISTE_GEANT.get(), ctx -> new fr.copieconforme.client.render.BossRenderer<>(ctx, "marionnettiste_geant", 0.0F));
        event.registerBlockEntityRenderer(ModBlockEntities.OLD_TV.get(), OldTvRenderer::new);
        event.registerEntityRenderer(ModEntities.FAILED_COW.get(),
                ctx -> new FailedCopyRenderer<>(ctx, new CowModel<>(ctx.bakeLayer(ModelLayers.COW)), 0.7F, "failed_cow"));
        event.registerEntityRenderer(ModEntities.FAILED_PIG.get(),
                ctx -> new FailedCopyRenderer<>(ctx, new PigModel<>(ctx.bakeLayer(ModelLayers.PIG)), 0.7F, "failed_pig"));
        event.registerEntityRenderer(ModEntities.FAILED_VILLAGER.get(),
                ctx -> new FailedCopyRenderer<>(ctx, new VillagerModel<>(ctx.bakeLayer(ModelLayers.VILLAGER)), 0.5F, "failed_villager"));
    }

    /** Le boss se dessine exactement comme l'Imitateur (même rendu, mêmes déguisements). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static EntityRenderer<ImitatorBoss> bossRenderer(EntityRendererProvider.Context context) {
        return (EntityRenderer) new ImitatorRenderer(context);
    }

    private static void onSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> ItemProperties.register(ModItems.TRUTH_LANTERN.get(), CopieConforme.id("lit"),
                (stack, level, entity, seed) -> entity != null && entity.isUsingItem() && entity.getUseItem() == stack ? 1.0F : 0.0F));
    }

    private static void onDimensionEffects(RegisterDimensionSpecialEffectsEvent event) {
        event.register(CopieConforme.id("la_copie"), new CopieSkyEffects());
    }

    private static void onGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(net.neoforged.neoforge.client.gui.VanillaGuiLayers.FOOD_LEVEL, CopieConforme.id("sanity"), SanityHud::render);
        event.registerAboveAll(CopieConforme.id("scares"), ClientScares::renderOverlay);
    }
}
