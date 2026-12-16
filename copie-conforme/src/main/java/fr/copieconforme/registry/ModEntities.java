package fr.copieconforme.registry;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.FailedCopyEntity;
import fr.copieconforme.entity.ImitatorBoss;
import fr.copieconforme.entity.AffameEntity;
import fr.copieconforme.entity.CreuxEntity;
import fr.copieconforme.entity.DisparuEntity;
import fr.copieconforme.entity.GeleEntity;
import fr.copieconforme.entity.ImitatorEntity;
import fr.copieconforme.entity.NoyeeEntity;
import fr.copieconforme.entity.PuppeteerEntity;
import fr.copieconforme.entity.ScareMob;
import fr.copieconforme.entity.TallEntity;
import fr.copieconforme.entity.TreeMimic;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModEntities {
    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES = DeferredRegister.create(Registries.ENTITY_TYPE, CopieConforme.MODID);

    public static final DeferredHolder<EntityType<?>, EntityType<ImitatorEntity>> IMITATOR = ENTITY_TYPES.register("imitator",
            () -> EntityType.Builder.of(ImitatorEntity::new, MobCategory.MONSTER)
                    .sized(0.6F, 1.8F)
                    .fireImmune()
                    .clientTrackingRange(10)
                    .updateInterval(2)
                    .build("imitator"));

    public static final DeferredHolder<EntityType<?>, EntityType<ImitatorBoss>> IMITATOR_BOSS = ENTITY_TYPES.register("imitator_boss",
            () -> EntityType.Builder.of(ImitatorBoss::new, MobCategory.MONSTER)
                    .sized(0.6F, 1.8F)
                    .fireImmune()
                    .clientTrackingRange(16)
                    .updateInterval(2)
                    .build("imitator_boss"));

    public static final DeferredHolder<EntityType<?>, EntityType<TreeMimic>> TREE_MIMIC = ENTITY_TYPES.register("tree_mimic",
            () -> EntityType.Builder.of(TreeMimic::new, MobCategory.MONSTER)
                    .sized(0.98F, 5.0F)
                    .clientTrackingRange(10)
                    .updateInterval(2)
                    .build("tree_mimic"));

    public static final DeferredHolder<EntityType<?>, EntityType<TallEntity>> TALL = ENTITY_TYPES.register("tall",
            () -> EntityType.Builder.of(TallEntity::new, MobCategory.MONSTER)
                    .sized(0.8F, 5.8F)
                    .eyeHeight(5.4F)
                    .fireImmune()
                    .clientTrackingRange(16)
                    .updateInterval(4)
                    .build("tall"));

    // Un monstre par frayeur
    public static final DeferredHolder<EntityType<?>, EntityType<NoyeeEntity>> NOYEE = scare("noyee", NoyeeEntity::new, 1.0F, 1.0F, 10);
    public static final DeferredHolder<EntityType<?>, EntityType<GeleEntity>> GELE = scare("gele", GeleEntity::new, 1.8F, 0.6F, 10);
    public static final DeferredHolder<EntityType<?>, EntityType<PuppeteerEntity>> PUPPETEER = scare("marionnettiste", PuppeteerEntity::new, 1.6F, 2.9F, 10);
    public static final DeferredHolder<EntityType<?>, EntityType<DisparuEntity>> DISPARU = scare("disparu", DisparuEntity::new, 0.9F, 1.9F, 10);
    public static final DeferredHolder<EntityType<?>, EntityType<AffameEntity>> AFFAME = scare("affame", AffameEntity::new, 0.9F, 1.3F, 12);
    public static final DeferredHolder<EntityType<?>, EntityType<CreuxEntity>> CREUX = scare("creux", CreuxEntity::new, 0.9F, 1.9F, 8);

    // Les trois boss d'horreur
    public static final DeferredHolder<EntityType<?>, EntityType<fr.copieconforme.boss.MereBoss>> MERE = boss("mere", fr.copieconforme.boss.MereBoss::new, 4.5F, 3.5F);
    public static final DeferredHolder<EntityType<?>, EntityType<fr.copieconforme.boss.RoiArbreBoss>> ROI_ARBRE = boss("roi_arbre", fr.copieconforme.boss.RoiArbreBoss::new, 2.4F, 7.5F);
    public static final DeferredHolder<EntityType<?>, EntityType<fr.copieconforme.boss.MarionnettisteBoss>> MARIONNETTISTE_GEANT = boss("marionnettiste_geant", fr.copieconforme.boss.MarionnettisteBoss::new, 3.0F, 5.5F);

    public static final DeferredHolder<EntityType<?>, EntityType<FailedCopyEntity>> FAILED_COW = failed("failed_cow", 0.9F, 1.4F);
    public static final DeferredHolder<EntityType<?>, EntityType<FailedCopyEntity>> FAILED_PIG = failed("failed_pig", 0.9F, 0.9F);
    public static final DeferredHolder<EntityType<?>, EntityType<FailedCopyEntity>> FAILED_VILLAGER = failed("failed_villager", 0.6F, 1.95F);

    private ModEntities() {
    }

    private static <T extends ScareMob> DeferredHolder<EntityType<?>, EntityType<T>> scare(String name, EntityType.EntityFactory<T> factory,
                                                                                              float w, float h, int range) {
        return ENTITY_TYPES.register(name, () -> EntityType.Builder.of(factory, MobCategory.MONSTER)
                .sized(w, h)
                .fireImmune()
                .clientTrackingRange(range)
                .updateInterval(2)
                .build(name));
    }

    private static <T extends fr.copieconforme.boss.HorrorBoss> DeferredHolder<EntityType<?>, EntityType<T>> boss(String name, EntityType.EntityFactory<T> factory, float w, float h) {
        return ENTITY_TYPES.register(name, () -> EntityType.Builder.of(factory, MobCategory.MONSTER)
                .sized(w, h)
                .clientTrackingRange(16)
                .updateInterval(2)
                .build(name));
    }

    private static DeferredHolder<EntityType<?>, EntityType<FailedCopyEntity>> failed(String name, float w, float h) {
        return ENTITY_TYPES.register(name, () -> EntityType.Builder.of(FailedCopyEntity::new, MobCategory.MONSTER)
                .sized(w, h)
                .clientTrackingRange(8)
                .build(name));
    }

    public static void onAttributes(EntityAttributeCreationEvent event) {
        event.put(IMITATOR.get(), ImitatorEntity.createAttributes().build());
        event.put(IMITATOR_BOSS.get(), ImitatorBoss.createBossAttributes().build());
        event.put(TREE_MIMIC.get(), TreeMimic.createAttributes().build());
        event.put(TALL.get(), TallEntity.createAttributes().build());
        event.put(NOYEE.get(), ScareMob.createAttributes(0.3).build());
        event.put(GELE.get(), ScareMob.createAttributes(0.2).build());
        event.put(PUPPETEER.get(), ScareMob.createAttributes(0.25).build());
        event.put(DISPARU.get(), ScareMob.createAttributes(0.32).build());
        event.put(AFFAME.get(), ScareMob.createAttributes(0.36).build());
        event.put(CREUX.get(), ScareMob.createAttributes(0.3).build());
        event.put(MERE.get(), fr.copieconforme.boss.HorrorBoss.bossAttributes(320.0, 0.0).build());
        event.put(ROI_ARBRE.get(), fr.copieconforme.boss.HorrorBoss.bossAttributes(380.0, 0.3).build());
        event.put(MARIONNETTISTE_GEANT.get(), fr.copieconforme.boss.HorrorBoss.bossAttributes(260.0, 0.0).build());
        AttributeSupplier copies = FailedCopyEntity.createAttributes().build();
        event.put(FAILED_COW.get(), copies);
        event.put(FAILED_PIG.get(), copies);
        event.put(FAILED_VILLAGER.get(), copies);
    }
}
