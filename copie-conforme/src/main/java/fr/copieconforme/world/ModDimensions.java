package fr.copieconforme.world;

import com.mojang.serialization.MapCodec;
import fr.copieconforme.CopieConforme;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** « La Copie » : votre monde, recopié de travers (dimension déclarée dans data/copieconforme/dimension). */
public final class ModDimensions {
    public static final ResourceKey<Level> LA_COPIE = ResourceKey.create(Registries.DIMENSION, CopieConforme.id("la_copie"));

    public static final DeferredRegister<MapCodec<? extends ChunkGenerator>> CHUNK_GENERATORS =
            DeferredRegister.create(Registries.CHUNK_GENERATOR, CopieConforme.MODID);

    public static final DeferredHolder<MapCodec<? extends ChunkGenerator>, MapCodec<CopieChunkGenerator>> COPIE_GENERATOR =
            CHUNK_GENERATORS.register("copie", () -> CopieChunkGenerator.CODEC);

    private ModDimensions() {
    }

    public static boolean isCopie(Level level) {
        return level.dimension() == LA_COPIE;
    }
}
