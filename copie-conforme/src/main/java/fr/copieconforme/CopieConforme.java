package fr.copieconforme;

import com.mojang.logging.LogUtils;
import fr.copieconforme.haunt.GameEvents;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModBlockEntities;
import fr.copieconforme.registry.ModBlocks;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModItems;
import fr.copieconforme.registry.ModSounds;
import fr.copieconforme.world.ModDimensions;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/** Point d'entrée commun (client et serveur) de Copie Conforme. */
@Mod(CopieConforme.MODID)
public class CopieConforme {
    public static final String MODID = "copieconforme";
    public static final Logger LOGGER = LogUtils.getLogger();

    public CopieConforme(IEventBus modBus, ModContainer container) {
        ModEntities.ENTITY_TYPES.register(modBus);
        ModBlocks.BLOCKS.register(modBus);
        ModBlockEntities.BLOCK_ENTITIES.register(modBus);
        fr.copieconforme.haunt.Sanity.ATTACHMENTS.register(modBus);
        ModItems.ITEMS.register(modBus);
        ModSounds.SOUNDS.register(modBus);
        ModDimensions.CHUNK_GENERATORS.register(modBus);

        modBus.addListener(ModEntities::onAttributes);
        modBus.addListener(ModItems::onCreativeTabs);
        modBus.addListener(ModNetwork::register);

        container.registerConfig(ModConfig.Type.COMMON, CCConfig.COMMON_SPEC);
        container.registerConfig(ModConfig.Type.CLIENT, CCConfig.CLIENT_SPEC);

        GameEvents.register(NeoForge.EVENT_BUS);
        LOGGER.info("Copie Conforme : quelque chose vous observe.");
    }

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MODID, path);
    }
}
