package fr.copieconforme.registry;

import fr.copieconforme.CopieConforme;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageType;

/** Type de dégâts « copié » (défini en JSON dans data/copieconforme/damage_type/copied.json). */
public final class ModDamage {
    public static final ResourceKey<DamageType> COPIED = ResourceKey.create(Registries.DAMAGE_TYPE, CopieConforme.id("copied"));

    private ModDamage() {
    }
}
