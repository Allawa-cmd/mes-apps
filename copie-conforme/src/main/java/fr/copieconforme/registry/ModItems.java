package fr.copieconforme.registry;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.item.ImprintItem;
import fr.copieconforme.item.TruthLanternItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModItems {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(CopieConforme.MODID);

    public static final DeferredItem<TruthLanternItem> TRUTH_LANTERN = ITEMS.register("truth_lantern",
            () -> new TruthLanternItem(new Item.Properties()));

    public static final DeferredItem<ImprintItem> IMPRINT_CABIN = ITEMS.register("imprint_cabin",
            () -> new ImprintItem(ImprintItem.Kind.CABIN, new Item.Properties().rarity(Rarity.UNCOMMON)));
    public static final DeferredItem<ImprintItem> IMPRINT_VILLAGE = ITEMS.register("imprint_village",
            () -> new ImprintItem(ImprintItem.Kind.VILLAGE, new Item.Properties().rarity(Rarity.UNCOMMON)));
    public static final DeferredItem<ImprintItem> IMPRINT_MINE = ITEMS.register("imprint_mine",
            () -> new ImprintItem(ImprintItem.Kind.MINE, new Item.Properties().rarity(Rarity.UNCOMMON)));

    // Invocations de boss (fabricables en survie) et remède contre la peur
    public static final DeferredItem<fr.copieconforme.item.BossSummonItem> MOTHER_EYE = ITEMS.register("mother_eye",
            () -> new fr.copieconforme.item.BossSummonItem("mere", new Item.Properties().rarity(Rarity.EPIC)));
    public static final DeferredItem<fr.copieconforme.item.BossSummonItem> ROTTEN_ACORN = ITEMS.register("rotten_acorn",
            () -> new fr.copieconforme.item.BossSummonItem("roi", new Item.Properties().rarity(Rarity.EPIC)));
    public static final DeferredItem<fr.copieconforme.item.BossSummonItem> PUPPET_CROSS = ITEMS.register("puppet_cross",
            () -> new fr.copieconforme.item.BossSummonItem("marionnettiste", new Item.Properties().rarity(Rarity.EPIC)));
    public static final DeferredItem<fr.copieconforme.item.CalmTeaItem> CALM_TEA = ITEMS.register("calm_tea",
            () -> new fr.copieconforme.item.CalmTeaItem(new Item.Properties().stacksTo(16)
                    .food(new net.minecraft.world.food.FoodProperties.Builder().nutrition(2).saturationModifier(0.3F).alwaysEdible().build())));

    public static final DeferredItem<BlockItem> ALTAR = ITEMS.register("altar",
            () -> new BlockItem(ModBlocks.ALTAR.get(), new Item.Properties().rarity(Rarity.EPIC)));

    private ModItems() {
    }

    public static ImprintItem imprint(ImprintItem.Kind kind) {
        return switch (kind) {
            case CABIN -> IMPRINT_CABIN.get();
            case VILLAGE -> IMPRINT_VILLAGE.get();
            case MINE -> IMPRINT_MINE.get();
        };
    }

    public static void onCreativeTabs(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            event.accept(TRUTH_LANTERN.get());
            event.accept(IMPRINT_CABIN.get());
            event.accept(IMPRINT_VILLAGE.get());
            event.accept(IMPRINT_MINE.get());
            event.accept(ALTAR.get());
            event.accept(MOTHER_EYE.get());
            event.accept(ROTTEN_ACORN.get());
            event.accept(PUPPET_CROSS.get());
            event.accept(CALM_TEA.get());
        }
    }
}
