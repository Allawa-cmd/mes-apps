package fr.copieconforme.story;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Où sont les lieux de l'histoire et ce que les joueurs y ont déjà fait. Sauvegardé avec le monde. */
public class StoryData extends SavedData {
    private static final String NAME = "copieconforme_story";

    public boolean setupDone;
    /** Origine de la cabane (coin nord-ouest, au niveau où l'on marche). */
    @Nullable
    public BlockPos cabin;
    /** Case du puits de mine au niveau du sol. */
    @Nullable
    public BlockPos mine;
    /** Centre du village (sa cloche une fois trouvée). */
    @Nullable
    public BlockPos village;
    @Nullable
    public BlockPos bell;
    /** true : hameau construit par le mod ; false : vrai village du monde. */
    public boolean hamlet;
    public boolean villageResolved;
    public boolean hamletVillagers;
    public final List<BlockPos> mineTorches = new ArrayList<>();

    public boolean cabinVisited;
    public boolean cabinTaken;
    public boolean villageInfected;
    public boolean villageRevealed;
    public boolean villageTaken;
    public boolean mineTaken;
    public boolean finale;
    /** Phase minimale imposée par l'avancée de l'histoire (-1 = aucune). */
    public int minPhase = -1;
    public final Set<UUID> notesGiven = new HashSet<>();

    // Étape 3 : la Copie
    public boolean portalOpen;
    public boolean bossDefeated;
    public long collapseStart = -1L;
    @Nullable
    public BlockPos collapseCenter;
    public boolean ended;
    @Nullable
    public UUID twistPlayer;
    public String twistName = "";
    public String openerName = "";
    public boolean copyHamlet;
    public boolean copyMine;
    /** Ceux qui sont entrés dans la Copie (et leur pseudo), dans l'ordre. */
    public final Map<UUID, String> participants = new LinkedHashMap<>();
    /** Les lits recopiés dans la Copie (ils font partie des lieux « finis »). */
    public final List<BlockPos> copiedBeds = new ArrayList<>();

    public boolean collapsing() {
        return this.collapseStart >= 0 && !this.ended;
    }

    public static StoryData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(StoryData::new, StoryData::load, null), NAME);
    }

    public void raisePhase(int phase) {
        if (phase > this.minPhase) {
            this.minPhase = phase;
            this.setDirty();
        }
    }

    public static StoryData load(CompoundTag tag, HolderLookup.Provider registries) {
        StoryData d = new StoryData();
        d.setupDone = tag.getBoolean("setupDone");
        d.cabin = getPos(tag, "cabin");
        d.mine = getPos(tag, "mine");
        d.village = getPos(tag, "village");
        d.bell = getPos(tag, "bell");
        d.hamlet = tag.getBoolean("hamlet");
        d.villageResolved = tag.getBoolean("villageResolved");
        d.hamletVillagers = tag.getBoolean("hamletVillagers");
        for (Tag t : tag.getList("mineTorches", Tag.TAG_INT_ARRAY)) {
            int[] a = ((IntArrayTag) t).getAsIntArray();
            if (a.length == 3) {
                d.mineTorches.add(new BlockPos(a[0], a[1], a[2]));
            }
        }
        d.cabinVisited = tag.getBoolean("cabinVisited");
        d.cabinTaken = tag.getBoolean("cabinTaken");
        d.villageInfected = tag.getBoolean("villageInfected");
        d.villageRevealed = tag.getBoolean("villageRevealed");
        d.villageTaken = tag.getBoolean("villageTaken");
        d.mineTaken = tag.getBoolean("mineTaken");
        d.finale = tag.getBoolean("finale");
        d.minPhase = tag.contains("minPhase") ? tag.getInt("minPhase") : -1;
        for (Tag t : tag.getList("notesGiven", Tag.TAG_INT_ARRAY)) {
            d.notesGiven.add(NbtUtils.loadUUID(t));
        }
        d.portalOpen = tag.getBoolean("portalOpen");
        d.bossDefeated = tag.getBoolean("bossDefeated");
        d.collapseStart = tag.contains("collapseStart") ? tag.getLong("collapseStart") : -1L;
        d.collapseCenter = getPos(tag, "collapseCenter");
        d.ended = tag.getBoolean("ended");
        d.twistPlayer = tag.hasUUID("twistPlayer") ? tag.getUUID("twistPlayer") : null;
        d.twistName = tag.getString("twistName");
        d.openerName = tag.getString("openerName");
        d.copyHamlet = tag.getBoolean("copyHamlet");
        d.copyMine = tag.getBoolean("copyMine");
        for (Tag t : tag.getList("participants", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            if (c.hasUUID("id")) {
                d.participants.put(c.getUUID("id"), c.getString("name"));
            }
        }
        for (Tag t : tag.getList("copiedBeds", Tag.TAG_INT_ARRAY)) {
            int[] a = ((IntArrayTag) t).getAsIntArray();
            if (a.length == 3) {
                d.copiedBeds.add(new BlockPos(a[0], a[1], a[2]));
            }
        }
        return d;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putBoolean("setupDone", this.setupDone);
        putPos(tag, "cabin", this.cabin);
        putPos(tag, "mine", this.mine);
        putPos(tag, "village", this.village);
        putPos(tag, "bell", this.bell);
        tag.putBoolean("hamlet", this.hamlet);
        tag.putBoolean("villageResolved", this.villageResolved);
        tag.putBoolean("hamletVillagers", this.hamletVillagers);
        ListTag torches = new ListTag();
        for (BlockPos p : this.mineTorches) {
            torches.add(new IntArrayTag(new int[]{p.getX(), p.getY(), p.getZ()}));
        }
        tag.put("mineTorches", torches);
        tag.putBoolean("cabinVisited", this.cabinVisited);
        tag.putBoolean("cabinTaken", this.cabinTaken);
        tag.putBoolean("villageInfected", this.villageInfected);
        tag.putBoolean("villageRevealed", this.villageRevealed);
        tag.putBoolean("villageTaken", this.villageTaken);
        tag.putBoolean("mineTaken", this.mineTaken);
        tag.putBoolean("finale", this.finale);
        tag.putInt("minPhase", this.minPhase);
        ListTag notes = new ListTag();
        for (UUID id : this.notesGiven) {
            notes.add(NbtUtils.createUUID(id));
        }
        tag.put("notesGiven", notes);
        tag.putBoolean("portalOpen", this.portalOpen);
        tag.putBoolean("bossDefeated", this.bossDefeated);
        tag.putLong("collapseStart", this.collapseStart);
        putPos(tag, "collapseCenter", this.collapseCenter);
        tag.putBoolean("ended", this.ended);
        if (this.twistPlayer != null) {
            tag.putUUID("twistPlayer", this.twistPlayer);
        }
        tag.putString("twistName", this.twistName);
        tag.putString("openerName", this.openerName);
        tag.putBoolean("copyHamlet", this.copyHamlet);
        tag.putBoolean("copyMine", this.copyMine);
        ListTag people = new ListTag();
        for (Map.Entry<UUID, String> e : this.participants.entrySet()) {
            CompoundTag c = new CompoundTag();
            c.putUUID("id", e.getKey());
            c.putString("name", e.getValue());
            people.add(c);
        }
        tag.put("participants", people);
        ListTag beds = new ListTag();
        for (BlockPos p : this.copiedBeds) {
            beds.add(new IntArrayTag(new int[]{p.getX(), p.getY(), p.getZ()}));
        }
        tag.put("copiedBeds", beds);
        return tag;
    }

    private static void putPos(CompoundTag tag, String key, @Nullable BlockPos pos) {
        if (pos != null) {
            tag.putIntArray(key, new int[]{pos.getX(), pos.getY(), pos.getZ()});
        }
    }

    @Nullable
    private static BlockPos getPos(CompoundTag tag, String key) {
        int[] a = tag.getIntArray(key);
        return a.length == 3 ? new BlockPos(a[0], a[1], a[2]) : null;
    }
}
