package fr.copieconforme.registry;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.block.AltarBlock;
import fr.copieconforme.block.CopyPortalBlock;
import fr.copieconforme.block.OldTvBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModBlocks {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(CopieConforme.MODID);

    /** Incassable : on ne peut pas le déplacer. Il s'éclaire à chaque Empreinte posée. */
    public static final DeferredBlock<AltarBlock> ALTAR = BLOCKS.register("altar", () -> new AltarBlock(BlockBehaviour.Properties.of()
            .mapColor(MapColor.COLOR_BLACK)
            .strength(-1.0F, 3600000.0F)
            .noLootTable()
            .noOcclusion()
            .pushReaction(PushReaction.BLOCK)
            .sound(SoundType.DEEPSLATE_BRICKS)
            .lightLevel(state -> AltarBlock.filled(state) * 4)));

    /** Le passage vers la Copie. Sa lumière (11) suffit à tenir l'Imitateur à distance. */
    public static final DeferredBlock<CopyPortalBlock> COPY_PORTAL = BLOCKS.register("copy_portal", () -> new CopyPortalBlock(BlockBehaviour.Properties.of()
            .mapColor(MapColor.COLOR_PURPLE)
            .noCollission()
            .strength(-1.0F, 3600000.0F)
            .noLootTable()
            .pushReaction(PushReaction.BLOCK)
            .sound(SoundType.GLASS)
            .lightLevel(state -> 11)));

    /** La vieille télé de « La vidéo trouvée » : elle n'existe que le temps de la diffusion. */
    public static final DeferredBlock<OldTvBlock> OLD_TV = BLOCKS.register("old_tv", () -> new OldTvBlock(BlockBehaviour.Properties.of()
            .mapColor(MapColor.COLOR_BROWN)
            .strength(1.0F)
            .noLootTable()
            .sound(SoundType.WOOD)
            .lightLevel(state -> state.getValue(OldTvBlock.ON) ? 6 : 0)));

    private ModBlocks() {
    }
}
