package fr.copieconforme.registry;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.block.OldTvBlockEntity;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModBlockEntities {
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, CopieConforme.MODID);

    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<OldTvBlockEntity>> OLD_TV = BLOCK_ENTITIES.register("old_tv",
            () -> BlockEntityType.Builder.of(OldTvBlockEntity::new, ModBlocks.OLD_TV.get()).build(null));

    private ModBlockEntities() {
    }
}
