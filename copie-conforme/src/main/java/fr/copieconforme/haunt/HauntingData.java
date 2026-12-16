package fr.copieconforme.haunt;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Progression de la hantise, sauvegardée avec le monde. */
public class HauntingData extends SavedData {
    private static final String NAME = "copieconforme_haunting";

    /** Temps de jeu au début de la hantise (-1 = pas encore commencée). */
    public long startGameTime = -1L;
    /** Jour (dayTime / 24000) au début de la hantise. */
    public long startDay;
    /** Phase imposée par commande (-1 = automatique). */
    public int forcedPhase = -1;
    public boolean paused;
    /** Joueurs morts : l'Imitateur a leur copie parfaite. */
    public final Set<UUID> perfectCopies = new HashSet<>();
    /** Blocs de lumière posés par les lanternes tenues en main, à nettoyer après un crash. */
    public final List<LightRecord> lights = new ArrayList<>();

    public record LightRecord(ResourceKey<Level> dim, BlockPos pos) {
    }

    public static HauntingData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(HauntingData::new, HauntingData::load, null), NAME);
    }

    public static HauntingData load(CompoundTag tag, HolderLookup.Provider registries) {
        HauntingData data = new HauntingData();
        data.startGameTime = tag.getLong("startGameTime");
        data.startDay = tag.getLong("startDay");
        data.forcedPhase = tag.contains("forcedPhase") ? tag.getInt("forcedPhase") : -1;
        data.paused = tag.getBoolean("paused");
        for (Tag t : tag.getList("perfectCopies", Tag.TAG_INT_ARRAY)) {
            data.perfectCopies.add(NbtUtils.loadUUID(t));
        }
        for (Tag t : tag.getList("lights", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            ResourceLocation dim = ResourceLocation.tryParse(c.getString("dim"));
            if (dim != null) {
                data.lights.add(new LightRecord(ResourceKey.create(Registries.DIMENSION, dim),
                        new BlockPos(c.getInt("x"), c.getInt("y"), c.getInt("z"))));
            }
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putLong("startGameTime", this.startGameTime);
        tag.putLong("startDay", this.startDay);
        tag.putInt("forcedPhase", this.forcedPhase);
        tag.putBoolean("paused", this.paused);
        ListTag copies = new ListTag();
        for (UUID id : this.perfectCopies) {
            copies.add(NbtUtils.createUUID(id));
        }
        tag.put("perfectCopies", copies);
        ListTag lightList = new ListTag();
        for (LightRecord r : this.lights) {
            CompoundTag c = new CompoundTag();
            c.putString("dim", r.dim().location().toString());
            c.putInt("x", r.pos().getX());
            c.putInt("y", r.pos().getY());
            c.putInt("z", r.pos().getZ());
            lightList.add(c);
        }
        tag.put("lights", lightList);
        return tag;
    }
}
