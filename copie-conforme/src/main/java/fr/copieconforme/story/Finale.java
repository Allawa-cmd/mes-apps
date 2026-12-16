package fr.copieconforme.story;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.block.CopyPortalBlock;
import fr.copieconforme.entity.FailedCopyEntity;
import fr.copieconforme.entity.ImitatorBoss;
import fr.copieconforme.entity.ImitatorEntity;
import fr.copieconforme.haunt.Director;
import fr.copieconforme.haunt.PlayerMemory;
import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.haunt.SpawnFinder;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModBlocks;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModSounds;
import fr.copieconforme.world.CopieChunkGenerator;
import fr.copieconforme.world.ModDimensions;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AttachedStemBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * L'étape 3 : le portail qui s'ouvre à la Lanterne, la Copie (votre monde, recopié de travers), l'Imitateur enfin mortel,
 * l'effondrement, le générique… et le détail qui cloche au retour.
 */
public final class Finale {
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final RandomSource RANDOM = RandomSource.create();
    private static final List<CopyJob> JOBS = new ArrayList<>();
    private static final Map<UUID, Long> DARK_HINTS = new HashMap<>();
    @Nullable
    private static Runnable afterJobs;
    private static boolean opening;
    private static int charge;
    private static long lastCharge;
    private static double collapseRadius;
    /** Compteur d'appels de l'effondrement (un appel toutes les 5 ticks). */
    private static long collapseCalls;
    @Nullable
    private static UUID bossId;

    private Finale() {
    }

    public static void reset() {
        JOBS.clear();
        DARK_HINTS.clear();
        afterJobs = null;
        opening = false;
        charge = 0;
        collapseRadius = 0;
        bossId = null;
    }

    @Nullable
    public static ServerLevel copie(MinecraftServer server) {
        return server.getLevel(ModDimensions.LA_COPIE);
    }

    public static boolean isOpening() {
        return opening;
    }

    // ------------------------------------------------------------------ démarrage
    public static void onServerStarted(MinecraftServer server) {
        updateAnchors(server);
        StoryData d = StoryData.get(server);
        TwistNames.set(d.twistPlayer, d.twistName);
    }

    /** Les lieux autour desquels la Copie est « finie » : cabane, spawn, village, mine, et les lits recopiés. */
    public static void updateAnchors(MinecraftServer server) {
        StoryData d = StoryData.get(server);
        List<BlockPos> list = new ArrayList<>();
        if (d.cabin != null) {
            list.add(Places.cabinCenter(d.cabin));
        }
        list.add(server.overworld().getSharedSpawnPos());
        if (d.village != null) {
            list.add(d.village);
        }
        if (d.mine != null) {
            list.add(d.mine);
        }
        list.addAll(d.copiedBeds);
        CopieChunkGenerator.setAnchors(list);
    }

    // ------------------------------------------------------------------ le portail
    private static Vec3 portalCenter(BlockPos portal) {
        return new Vec3(portal.getX() + 2.0, portal.getY() + 2.5, portal.getZ() + 0.5);
    }

    /** La Lanterne de vérité tenue allumée devant le cadre : la lumière révèle le passage. */
    public static void onLanternSweep(ServerPlayer player) {
        if (player.level().dimension() != Level.OVERWORLD) {
            return;
        }
        StoryData d = StoryData.get(player.getServer());
        if (!d.finale || d.portalOpen || d.ended || opening || d.cabin == null) {
            return;
        }
        Vec3 center = portalCenter(Places.portal(d.cabin));
        Vec3 to = center.subtract(player.getEyePosition());
        double dist = to.length();
        if (dist > 9.0 || dist < 0.01 || player.getViewVector(1.0F).dot(to.scale(1.0 / dist)) < 0.6) {
            return;
        }
        long now = player.getServer().getTickCount();
        if (now - lastCharge > 40) {
            charge = 0;
        }
        lastCharge = now;
        charge++;
        ServerLevel level = player.serverLevel();
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, center.x, center.y, center.z, 4 + charge, 0.5, 0.9, 0.1, 0.03);
        if (charge % 8 == 0) {
            level.playSound(null, BlockPos.containing(center), ModSounds.GLITCH.get(), net.minecraft.sounds.SoundSource.BLOCKS, 0.7F, 0.6F + charge * 0.02F);
        }
        if (charge >= 30) {
            openPortal(level, player);
        }
    }

    /** Ouvre le passage : la Copie se construit d'abord (quelques secondes), puis le portail s'allume des deux côtés. */
    public static boolean openPortal(ServerLevel overworld, @Nullable ServerPlayer opener) {
        MinecraftServer server = overworld.getServer();
        StoryData d = StoryData.get(server);
        if (d.portalOpen || opening || d.cabin == null) {
            return false;
        }
        ServerLevel copie = copie(server);
        if (copie == null) {
            CopieConforme.LOGGER.error("Copie Conforme : la dimension copieconforme:la_copie est introuvable");
            return false;
        }
        opening = true;
        charge = 0;
        BlockPos portal = Places.portal(d.cabin);
        for (BlockPos p : Places.portalFrame(portal)) {
            if (!overworld.getBlockState(p).is(Blocks.CRYING_OBSIDIAN)) {
                overworld.setBlock(p, Blocks.CRYING_OBSIDIAN.defaultBlockState(), 3);
            }
        }
        List<ServerPlayer> online = server.getPlayerList().getPlayers();
        d.copiedBeds.clear();
        for (ServerPlayer p : online) {
            BlockPos bed = p.getRespawnPosition();
            if (bed != null && p.getRespawnDimension() == Level.OVERWORLD) {
                d.copiedBeds.add(bed);
            }
        }
        d.openerName = opener != null ? opener.getGameProfile().getName() : online.isEmpty() ? "" : online.get(0).getGameProfile().getName();
        d.setDirty();
        updateAnchors(server);
        Vec3 center = portalCenter(portal);
        for (ServerPlayer p : playersNear(overworld, center, 48)) {
            Scenes.sound(p, ModSounds.PORTAL_OPEN, center, 1.5F, 0.8F);
            ModNetwork.scare(p, "shake", 50, 0.6F);
        }
        BlockPos c = d.cabin;
        // La clairière telle quelle (sans la cabane), puis la cabane… en miroir.
        CopyJob clearing = new CopyJob(c.offset(-3, -7, -3), c.offset(17, 16, 9), false, 0);
        clearing.exclude(c.offset(0, -7, 0), c.offset(8, 8, 6));
        JOBS.add(clearing);
        JOBS.add(new CopyJob(c.offset(0, -7, 0), c.offset(8, 8, 6), true, 2 * c.getX() + 8));
        BlockPos spawn = overworld.getSharedSpawnPos();
        JOBS.add(new CopyJob(spawn.offset(-20, -8, -20), spawn.offset(20, 20, 20), false, 0));
        for (BlockPos bed : d.copiedBeds) {
            JOBS.add(new CopyJob(bed.offset(-16, -6, -16), bed.offset(16, 16, 16), false, 0));
        }
        afterJobs = () -> finishOpening(overworld, copie);
        return true;
    }

    private static void finishOpening(ServerLevel overworld, ServerLevel copie) {
        StoryData d = StoryData.get(overworld.getServer());
        opening = false;
        if (d.cabin == null) {
            return;
        }
        BlockPos portal = Places.portal(d.cabin);
        for (BlockPos p : Places.portalFrame(portal)) {
            copie.setBlock(p, Blocks.CRYING_OBSIDIAN.defaultBlockState(), 3);
        }
        fillPortal(overworld, portal);
        fillPortal(copie, portal);
        d.portalOpen = true;
        d.setDirty();
        Vec3 center = portalCenter(portal);
        overworld.sendParticles(ParticleTypes.REVERSE_PORTAL, center.x, center.y, center.z, 120, 0.6, 1.0, 0.2, 0.1);
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(overworld);
        if (bolt != null) {
            bolt.moveTo(Vec3.atBottomCenterOf(portal.offset(2, 0, 2)));
            bolt.setVisualOnly(true);
            overworld.addFreshEntity(bolt);
        }
        for (ServerPlayer p : playersNear(overworld, center, 64)) {
            Scenes.sound(p, ModSounds.PORTAL_OPEN, center, 2.0F, 1.0F);
            ModNetwork.scare(p, "flash", 8, 0.5F);
            ModNetwork.scare(p, "shake", 20, 0.8F);
        }
    }

    private static void fillPortal(ServerLevel level, BlockPos portal) {
        BlockState state = ModBlocks.COPY_PORTAL.get().defaultBlockState();
        for (int x = 1; x <= 2; x++) {
            for (int y = 1; y <= 3; y++) {
                level.setBlock(portal.offset(x, y, 0), state, Block.UPDATE_CLIENTS);
            }
        }
    }

    private static void closePortal(ServerLevel level, BlockPos portal) {
        for (int x = 1; x <= 2; x++) {
            for (int y = 1; y <= 3; y++) {
                BlockPos p = portal.offset(x, y, 0);
                if (level.getBlockState(p).getBlock() instanceof CopyPortalBlock) {
                    level.setBlock(p, AIR, Block.UPDATE_CLIENTS);
                }
            }
        }
    }

    /** Où mène le passage : de votre monde vers la Copie, et retour, juste devant le cadre. */
    @Nullable
    public static DimensionTransition portalDestination(ServerLevel level, Entity entity) {
        if (!(entity instanceof ServerPlayer)) {
            return null;
        }
        MinecraftServer server = level.getServer();
        StoryData d = StoryData.get(server);
        if (d.cabin == null || !d.portalOpen) {
            return null;
        }
        ServerLevel dest = level.dimension() == Level.OVERWORLD ? copie(server) : server.overworld();
        if (dest == null) {
            return null;
        }
        BlockPos portal = Places.portal(d.cabin);
        Vec3 pos = new Vec3(portal.getX() + 2.0, portal.getY(), portal.getZ() + 2.0);
        return new DimensionTransition(dest, pos, Vec3.ZERO, 90.0F, 0.0F, DimensionTransition.DO_NOTHING);
    }

    // ------------------------------------------------------------------ la Copie se construit
    /** Recopie une zone de votre monde dans la Copie, une tranche par tick (en miroir pour la cabane). */
    private static final class CopyJob {
        /** Recopie à l'identique : pas de mise à jour des voisins, donc rien qui casse ni qui tombe par terre. */
        static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
        final BlockPos min;
        final BlockPos max;
        final boolean mirror;
        final int mirrorSum;
        @Nullable
        BlockPos exMin;
        @Nullable
        BlockPos exMax;
        int x;
        boolean noteGiven;

        CopyJob(BlockPos min, BlockPos max, boolean mirror, int mirrorSum) {
            this.min = min;
            this.max = max;
            this.mirror = mirror;
            this.mirrorSum = mirrorSum;
            this.x = min.getX();
        }

        void exclude(BlockPos from, BlockPos to) {
            this.exMin = from;
            this.exMax = to;
        }

        private boolean excluded(int x, int y, int z) {
            return this.exMin != null && this.exMax != null && x >= this.exMin.getX() && x <= this.exMax.getX()
                    && y >= this.exMin.getY() && y <= this.exMax.getY() && z >= this.exMin.getZ() && z <= this.exMax.getZ();
        }

        boolean done() {
            return this.x > this.max.getX();
        }

        void step(ServerLevel from, ServerLevel to) {
            BlockPos.MutableBlockPos src = new BlockPos.MutableBlockPos();
            int minY = Math.max(this.min.getY(), from.getMinBuildHeight());
            int maxY = Math.min(this.max.getY(), from.getMaxBuildHeight() - 1);
            for (int z = this.min.getZ(); z <= this.max.getZ(); z++) {
                for (int y = minY; y <= maxY; y++) {
                    if (this.excluded(this.x, y, z)) {
                        continue;
                    }
                    src.set(this.x, y, z);
                    BlockState s = from.getBlockState(src);
                    BlockState t = transform(s, this.mirror);
                    BlockPos dst = new BlockPos(this.mirror ? this.mirrorSum - this.x : this.x, y, z);
                    if (to.getBlockState(dst) != t) {
                        to.setBlock(dst, t, FLAGS);
                    }
                    if (t.hasBlockEntity()) {
                        afterCopy(from, src.immutable(), to, dst, t, this);
                    }
                }
            }
            this.x++;
        }
    }

    private static void runJobs(MinecraftServer server) {
        ServerLevel copie = copie(server);
        if (copie == null) {
            JOBS.clear();
            opening = false;
            return;
        }
        long start = System.nanoTime();
        while (!JOBS.isEmpty() && System.nanoTime() - start < 25_000_000L) {
            CopyJob job = JOBS.get(0);
            job.step(server.overworld(), copie);
            if (job.done()) {
                JOBS.remove(0);
            }
        }
        if (JOBS.isEmpty() && afterJobs != null) {
            Runnable r = afterJobs;
            afterJobs = null;
            r.run();
        }
    }

    /** Ce que devient un bloc en passant dans la Copie. */
    static BlockState transform(BlockState s, boolean mirror) {
        if (s.isAir()) {
            return s;
        }
        if (mirror) {
            s = s.mirror(Mirror.FRONT_BACK);
        }
        Block b = s.getBlock();
        if (b instanceof CopyPortalBlock || s.is(Blocks.LIGHT) || b instanceof BedBlock) {
            return AIR;
        }
        if (b instanceof CropBlock || b instanceof StemBlock || b instanceof AttachedStemBlock) {
            return AIR;
        }
        if (b instanceof DoorBlock && s.hasProperty(DoorBlock.OPEN)) {
            s = s.setValue(DoorBlock.OPEN, true);
        }
        if (s.is(BlockTags.SMALL_FLOWERS)) {
            return Blocks.DEAD_BUSH.defaultBlockState();
        }
        if (s.is(BlockTags.TALL_FLOWERS) && s.hasProperty(DoublePlantBlock.HALF)) {
            return s.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER ? Blocks.DEAD_BUSH.defaultBlockState() : AIR;
        }
        return Places.wrong(s);
    }

    private static void afterCopy(ServerLevel from, BlockPos src, ServerLevel to, BlockPos dst, BlockState t, CopyJob job) {
        BlockEntity srcBe = from.getBlockEntity(src);
        BlockEntity dstBe = to.getBlockEntity(dst);
        if (srcBe instanceof SignBlockEntity s && dstBe instanceof SignBlockEntity d) {
            d.setText(reversed(s.getFrontText()), true);
            d.setText(reversed(s.getBackText()), false);
            d.setWaxed(true);
        } else if (t.getBlock() instanceof LecternBlock) {
            BlockState empty = t.setValue(LecternBlock.HAS_BOOK, false);
            to.setBlock(dst, empty, CopyJob.FLAGS);
            LecternBlock.tryPlaceBook(null, to, dst, empty, copiedJournal(to.getServer()));
        } else if (dstBe instanceof RandomizableContainerBlockEntity container && !job.noteGiven && container.isEmpty()) {
            job.noteGiven = true;
            container.setItem(13, StoryBooks.memory(said(to.getServer(), 4), author(to.getServer())));
        }
    }

    /** Le texte d'un panneau, en miroir : lignes et lettres à l'envers. */
    private static SignText reversed(SignText text) {
        Component[] lines = text.getMessages(false);
        SignText out = new SignText();
        for (int i = 0; i < 4; i++) {
            Component src = lines[3 - i];
            Component rev;
            if (src.getContents() instanceof TranslatableContents tc && tc.getKey().startsWith("copieconforme.sign.")) {
                rev = Component.translatable(tc.getKey() + ".rev");
            } else {
                rev = Component.literal(new StringBuilder(src.getString()).reverse().toString());
            }
            out = out.setMessage(i, rev);
        }
        return out.setColor(text.getColor()).setHasGlowingText(text.hasGlowingText());
    }

    private static ItemStack copiedJournal(MinecraftServer server) {
        return StoryBooks.copiedJournal(said(server, 5), server.overworld().getSharedSpawnPos(), author(server));
    }

    /** Vos propres phrases du chat, entre guillemets (gardées seulement en mémoire vive). */
    private static String said(MinecraftServer server, int max) {
        List<String> lines = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            for (String s : Director.memory(p).chat) {
                if (lines.size() >= max) {
                    break;
                }
                lines.add("« " + (s.length() > 40 ? s.substring(0, 40) + "…" : s) + " »");
            }
        }
        return String.join("\n", lines);
    }

    private static String author(MinecraftServer server) {
        String name = StoryData.get(server).openerName;
        return name.isEmpty() ? "?" : ImitatorEntity.misspell(name, RANDOM);
    }

    // ------------------------------------------------------------------ dans la Copie
    public static void onEnterCopie(ServerPlayer player) {
        StoryData d = StoryData.get(player.getServer());
        if (d.participants.putIfAbsent(player.getUUID(), player.getGameProfile().getName()) == null) {
            d.setDirty();
        }
        Scenes.sound(player, ModSounds.DRONE, player.position(), 0.8F, 0.6F);
        ModNetwork.scare(player, "title", 600, 0.0F, "copieconforme.title.copie");
        if (!d.bossDefeated) {
            // Un peu plus tard : le temps que la Copie se charge autour de vous.
            Director.schedule(player.getServer(), 60, () -> {
                if (player.isAlive() && ModDimensions.isCopie(player.level()) && !StoryData.get(player.getServer()).bossDefeated) {
                    spawnStatues(player.serverLevel(), player, d);
                }
            });
        }
    }

    /** Un sol où se tenir près de pos (le chunk est chargé au besoin). */
    @Nullable
    private static BlockPos groundAt(ServerLevel level, BlockPos pos) {
        level.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
        for (int dy = 6; dy >= -10; dy--) {
            BlockPos p = pos.offset(0, dy, 0);
            if (SpawnFinder.standable(level, p)) {
                return p;
            }
        }
        return null;
    }

    /** Des copies immobiles de vous, là où vous êtes passés dans votre monde. */
    private static void spawnStatues(ServerLevel copie, ServerPlayer player, StoryData d) {
        PlayerMemory mem = Director.memory(player);
        List<Vec3> spots = new ArrayList<>();
        for (PlayerMemory.PosRecord r : mem.positions) {
            if (r.dim() != Level.OVERWORLD || r.pos().distanceTo(player.position()) < 12
                    || CopieChunkGenerator.distance((int) r.pos().x, (int) r.pos().z) > CopieChunkGenerator.COPY_RADIUS - 8) {
                continue;
            }
            if (spots.stream().allMatch(s -> s.distanceTo(r.pos()) > 14)) {
                spots.add(r.pos());
            }
            if (spots.size() >= 4) {
                break;
            }
        }
        if (spots.size() < 2 && d.cabin != null) {
            Vec3 c = Vec3.atBottomCenterOf(Places.cabinCenter(d.cabin));
            for (int i = 0; i < 3; i++) {
                double a = RANDOM.nextDouble() * Math.PI * 2;
                spots.add(c.add(Math.cos(a) * (12 + RANDOM.nextInt(10)), 0, Math.sin(a) * (12 + RANDOM.nextInt(10))));
            }
        }
        for (Vec3 s : spots) {
            BlockPos ground = groundAt(copie, BlockPos.containing(s));
            ImitatorEntity statue = ground == null ? null : ModEntities.IMITATOR.get().create(copie);
            if (statue == null) {
                continue;
            }
            statue.moveTo(ground.getX() + 0.5, ground.getY(), ground.getZ() + 0.5, RANDOM.nextFloat() * 360.0F, 0.0F);
            statue.disguiseAsPlayer(player.getUUID(), player.getGameProfile().getName(), false);
            statue.setupScene(player, false, ImitatorEntity.Mode.STATUE, 24000);
            copie.addFreshEntity(statue);
        }
    }

    public static void tick(MinecraftServer server) {
        if (!JOBS.isEmpty()) {
            runJobs(server);
        }
        StoryData d = StoryData.get(server);
        if (!d.portalOpen || d.ended) {
            return;
        }
        ServerLevel copie = copie(server);
        if (copie == null) {
            return;
        }
        long now = server.getTickCount();
        if (d.collapsing() && now % 5 == 0) {
            tickCollapse(copie, d);
        }
        if (now % 10 != 0) {
            return;
        }
        List<ServerPlayer> inside = copie.players().stream().filter(p -> !p.isSpectator() && p.isAlive()).toList();
        if (!inside.isEmpty()) {
            stareMobs(copie, inside);
            if (!d.bossDefeated && !d.collapsing()) {
                checkArena(server, copie, inside);
            }
            lazyCopies(copie, d, inside);
        } else if (d.collapsing() && copie.getGameTime() - d.collapseStart > 40) {
            startEnding(server);
        }
    }

    /** Les animaux figés de la Copie vous fixent… surtout quand vous ne les regardez pas. */
    private static void stareMobs(ServerLevel copie, List<ServerPlayer> inside) {
        for (ServerPlayer p : inside) {
            for (Mob mob : copie.getEntitiesOfClass(Mob.class, p.getBoundingBox().inflate(20),
                    m -> m.isNoAi() && !(m instanceof ImitatorEntity) && !(m instanceof FailedCopyEntity))) {
                Vec3 to = mob.getEyePosition().subtract(p.getEyePosition());
                if (p.getViewVector(1.0F).dot(to.normalize()) > 0.5) {
                    continue;
                }
                float yaw = (float) (Mth.atan2(p.getZ() - mob.getZ(), p.getX() - mob.getX()) * Mth.RAD_TO_DEG) - 90.0F;
                mob.setYRot(yaw);
                mob.setYHeadRot(yaw);
                mob.setYBodyRot(yaw);
            }
        }
    }

    private static void checkArena(MinecraftServer server, ServerLevel copie, List<ServerPlayer> inside) {
        if (boss(copie) != null) {
            return;
        }
        BlockPos spawn = server.overworld().getSharedSpawnPos();
        for (ServerPlayer p : inside) {
            if (Math.hypot(p.getX() - spawn.getX(), p.getZ() - spawn.getZ()) < 30) {
                spawnBoss(copie, spawn, p);
                return;
            }
        }
    }

    @Nullable
    public static ImitatorBoss boss(ServerLevel copie) {
        if (bossId != null && copie.getEntity(bossId) instanceof ImitatorBoss b && b.isAlive()) {
            return b;
        }
        return null;
    }

    /** Il vous attend là où vous êtes arrivés dans votre monde : de dos, avec votre visage. */
    public static ImitatorBoss spawnBoss(ServerLevel copie, BlockPos spawn, ServerPlayer face) {
        ImitatorBoss old = boss(copie);
        if (old != null) {
            return old;
        }
        ImitatorBoss boss = ModEntities.IMITATOR_BOSS.get().create(copie);
        if (boss == null) {
            return null;
        }
        BlockPos ground = null;
        for (int dy = 4; dy >= -6 && ground == null; dy--) {
            if (SpawnFinder.standable(copie, spawn.offset(0, dy, 0))) {
                ground = spawn.offset(0, dy, 0);
            }
        }
        if (ground == null) {
            ground = new BlockPos(spawn.getX(), copie.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, spawn.getX(), spawn.getZ()), spawn.getZ());
        }
        Vec3 pos = Vec3.atBottomCenterOf(ground);
        float yaw = (float) (Mth.atan2(face.getZ() - pos.z, face.getX() - pos.x) * Mth.RAD_TO_DEG) - 90.0F + 180.0F;
        boss.moveTo(pos.x, pos.y, pos.z, yaw, 0.0F);
        boss.setupBoss(face, yaw);
        copie.addFreshEntity(boss);
        bossId = boss.getUUID();
        return boss;
    }

    /** Une fois toutes les 30 s au plus : on rappelle la règle. */
    public static void darkHint(ServerPlayer player) {
        long now = player.getServer().getTickCount();
        Long last = DARK_HINTS.get(player.getUUID());
        if (last == null || now - last > 600) {
            DARK_HINTS.put(player.getUUID(), now);
            player.displayClientMessage(Component.translatable("copieconforme.boss.dark_hint").withStyle(ChatFormatting.DARK_PURPLE, ChatFormatting.ITALIC), true);
        }
    }

    /** Le hameau et la mine n'existent dans la Copie que lorsqu'on s'en approche (recopiés de travers). */
    private static void lazyCopies(ServerLevel copie, StoryData d, List<ServerPlayer> inside) {
        long seed = copie.getServer().overworld().getSeed();
        if (d.hamlet && !d.copyHamlet && d.village != null && anyNear(inside, d.village, 140)) {
            d.copyHamlet = true;
            d.setDirty();
            Places.buildHamlet(copie, d.village.below(), RandomSource.create(seed ^ 0xA11L), true);
            Story.spawnHamletVillagers(copie, d.village.below());
        }
        if (d.mine != null && !d.copyMine && anyNear(inside, d.mine, 140)) {
            d.copyMine = true;
            d.setDirty();
            Places.buildMine(copie, d.mine, RandomSource.create(seed ^ 0xB22L), true);
        }
    }

    // ------------------------------------------------------------------ l'effondrement
    public static void onBossDefeated(ServerLevel copie, BlockPos where) {
        StoryData d = StoryData.get(copie.getServer());
        if (d.bossDefeated) {
            return;
        }
        d.bossDefeated = true;
        d.collapseStart = copie.getGameTime();
        d.collapseCenter = where;
        d.setDirty();
        bossId = null;
        collapseRadius = 6;
        for (ImitatorEntity e : copie.getEntities(EntityTypeTest.forClass(ImitatorEntity.class), e -> e.isAlive())) {
            e.vanish();
        }
        for (ServerPlayer p : copie.players()) {
            Scenes.sound(p, ModSounds.COLLAPSE, p.position(), 1.5F, 1.0F);
            ModNetwork.scare(p, "shake", 80, 0.9F);
            p.displayClientMessage(Component.translatable("copieconforme.collapse.run").withStyle(ChatFormatting.DARK_RED, ChatFormatting.BOLD), true);
        }
    }

    /** La Copie se défait autour du lieu de sa mort, de plus en plus loin : il faut courir jusqu'au portail. */
    private static void tickCollapse(ServerLevel copie, StoryData d) {
        BlockPos c = d.collapseCenter;
        if (c == null) {
            return;
        }
        // 4 secondes de répit (le cri, la terre qui tremble), puis le front avance moins vite qu'un joueur qui court.
        double t = (copie.getGameTime() - d.collapseStart) / 20.0;
        double r = Math.max(0.0, (t - 4.0) * 2.8);
        collapseRadius = r;
        if (r <= 0.0) {
            return;
        }
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 150; i++) {
            double a = RANDOM.nextDouble() * Math.PI * 2;
            double rr = Math.max(0, r - 7) + RANDOM.nextDouble() * 7;
            int x = c.getX() + (int) Math.round(Math.cos(a) * rr);
            int z = c.getZ() + (int) Math.round(Math.sin(a) * rr);
            if (!copie.hasChunk(x >> 4, z >> 4)) {
                continue;
            }
            int top = copie.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
            int depth = RANDOM.nextFloat() < 0.35F ? 14 : 4;
            for (int y = top - 1; y >= top - depth && y > copie.getMinBuildHeight(); y--) {
                copie.setBlock(m.set(x, y, z), AIR, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            }
        }
        for (int i = 0; i < 120; i++) {
            double a = RANDOM.nextDouble() * Math.PI * 2;
            double rr = RANDOM.nextDouble() * r;
            int x = c.getX() + (int) Math.round(Math.cos(a) * rr);
            int z = c.getZ() + (int) Math.round(Math.sin(a) * rr);
            if (!copie.hasChunk(x >> 4, z >> 4)) {
                continue;
            }
            int top = copie.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
            if (!copie.getBlockState(m.set(x, top, z)).isAir()) {
                copie.setBlock(m, Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            }
        }
        long calls = ++collapseCalls;
        for (ServerPlayer p : copie.players()) {
            if (p.isSpectator() || !p.isAlive()) {
                continue;
            }
            double dist = Math.hypot(p.getX() - c.getX(), p.getZ() - c.getZ());
            copie.sendParticles(p, ParticleTypes.ASH, true, p.getX(), p.getY() + 2, p.getZ(), 40, 10, 5, 10, 0.0);
            if (calls % 4 == 0) {
                p.displayClientMessage(Component.translatable("copieconforme.collapse.run").withStyle(ChatFormatting.DARK_RED, ChatFormatting.BOLD), true);
            }
            if (calls % 8 == 0) {
                Vec3 behind = p.position().add(new Vec3(c.getX() - p.getX(), 0, c.getZ() - p.getZ()).normalize().scale(12));
                Scenes.sound(p, ModSounds.COLLAPSE, behind, 1.4F, 0.9F + RANDOM.nextFloat() * 0.2F);
            }
            if (dist < r - 1) {
                // Rattrapé : la Copie vous « décopie ». Mortel en quelques secondes.
                if (calls % 2 == 0) {
                    p.hurt(copie.damageSources().magic(), 3.0F);
                }
                if (calls % 4 == 0) {
                    ModNetwork.scare(p, "glitch", 6, 0.8F);
                }
            }
        }
        if (d.cabin != null) {
            BlockPos portal = Places.portal(d.cabin);
            if (r > Math.hypot(portal.getX() - c.getX(), portal.getZ() - c.getZ()) + 4
                    && copie.getBlockState(portal.offset(1, 1, 0)).getBlock() instanceof CopyPortalBlock) {
                closePortal(copie, portal);
                // Trop tard pour le portail : la Copie vous recrache quand même chez vous, sans gloire.
                MinecraftServer server = copie.getServer();
                Director.schedule(server, 60, () -> startEnding(server));
            }
        }
    }

    // ------------------------------------------------------------------ le retour, le générique, le twist
    /** Tout le monde est sorti de la Copie : le passage se referme, le jour se lève… et l'un de vous n'est peut-être pas revenu. */
    public static void startEnding(MinecraftServer server) {
        StoryData d = StoryData.get(server);
        if (d.ended) {
            return;
        }
        d.ended = true;
        d.bossDefeated = true;
        d.setDirty();
        ServerLevel ow = server.overworld();
        ServerLevel copie = copie(server);
        if (d.cabin != null) {
            BlockPos portal = Places.portal(d.cabin);
            closePortal(ow, portal);
            if (copie != null) {
                closePortal(copie, portal);
            }
            List<BlockPos> frame = Places.portalFrame(portal);
            for (int i = 0; i < frame.size(); i++) {
                BlockPos p = frame.get(i);
                Director.schedule(server, 10 + i * 3, () -> {
                    ow.destroyBlock(p, false);
                    ow.sendParticles(ParticleTypes.LARGE_SMOKE, p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5, 8, 0.3, 0.3, 0.3, 0.02);
                });
            }
        }
        // Ceux qui sont encore dans la Copie (portail refermé, ou fin forcée) rentrent quand même chez eux.
        for (ServerPlayer p : new ArrayList<>(server.getPlayerList().getPlayers())) {
            if (p.level().dimension() != Level.OVERWORLD) {
                BlockPos bed = p.getRespawnPosition();
                boolean home = bed != null && p.getRespawnDimension() == Level.OVERWORLD;
                BlockPos to = home ? bed : ow.getSharedSpawnPos();
                to = ow.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, to);
                p.teleportTo(ow, to.getX() + 0.5, to.getY(), to.getZ() + 0.5, p.getYRot(), p.getXRot());
                p.fallDistance = 0;
                if (!home) {
                    p.setRespawnPosition(Level.OVERWORLD, ow.getSharedSpawnPos(), 0.0F, false, false);
                }
            }
        }
        long t = ow.getDayTime();
        long inDay = Math.floorMod(t, 24000L);
        ow.setDayTime(t - inDay + (inDay < 23000L ? 23000L : 47000L));
        server.getPlayerList().broadcastAll(new ClientboundSetTimePacket(ow.getGameTime(), ow.getDayTime(),
                ow.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)), ow.dimension());
        ow.setWeatherParameters(12000, 0, false, false);
        long now = server.getTickCount();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            ModNetwork.scare(p, "flash", 20, 0.4F);
            PlayerMemory mem = Director.memory(p);
            mem.nextScare = now + 24000 + RANDOM.nextInt(24000);
            mem.nextHunt = 0;
        }
        Director.schedule(server, 80, () -> {
            applyTwist(server, d);
            List<String> names = new ArrayList<>(d.participants.values());
            if (names.isEmpty()) {
                server.getPlayerList().getPlayers().forEach(p -> names.add(p.getGameProfile().getName()));
            }
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                ModNetwork.scare(p, "credits", 0, 0.0F, String.join(", ", names));
            }
        });
    }

    private static void applyTwist(MinecraftServer server, StoryData d) {
        List<ServerPlayer> online = server.getPlayerList().getPlayers();
        List<ServerPlayer> pool = online.stream().filter(p -> d.participants.containsKey(p.getUUID())).toList();
        if (pool.isEmpty()) {
            pool = online;
        }
        if (pool.isEmpty()) {
            return;
        }
        setTwist(server, pool.get(RANDOM.nextInt(pool.size())));
    }

    /** Ce joueur-là garde le détail qui cloche (null = plus personne). */
    public static void setTwist(MinecraftServer server, @Nullable ServerPlayer chosen) {
        StoryData d = StoryData.get(server);
        UUID previous = d.twistPlayer;
        d.twistPlayer = chosen == null ? null : chosen.getUUID();
        d.twistName = chosen == null ? "" : ImitatorEntity.misspell(chosen.getGameProfile().getName(), RANDOM);
        d.setDirty();
        TwistNames.set(d.twistPlayer, d.twistName);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            sendTwist(p, d);
            if (p.getUUID().equals(previous) || (chosen != null && p == chosen)) {
                p.refreshDisplayName();
                p.refreshTabListName();
            }
        }
    }

    public static void sendTwist(ServerPlayer to, StoryData d) {
        ModNetwork.scare(to, "twist", 0, 0.0F, d.twistPlayer == null ? "" : d.twistPlayer + "|" + d.twistName);
    }

    /** À chaque connexion, le client apprend qui porte le détail qui cloche (ou que personne ne le porte). */
    public static void onLogin(ServerPlayer player) {
        sendTwist(player, StoryData.get(player.getServer()));
    }

    // ------------------------------------------------------------------ règles de la dimension
    /** Dans la Copie, les créatures ne bougent pas : ce sont des copies figées. */
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || !ModDimensions.isCopie(event.getLevel())) {
            return;
        }
        if (event.getEntity() instanceof Mob mob && !(mob instanceof ImitatorEntity) && !(mob instanceof FailedCopyEntity)) {
            mob.setNoAi(true);
            mob.setSilent(true);
            mob.setPersistenceRequired();
        }
    }

    /** Rien n'apparaît naturellement dans la Copie. */
    public static void onFinalizeSpawn(FinalizeSpawnEvent event) {
        if (event.getSpawnType() == MobSpawnType.NATURAL && ModDimensions.isCopie(event.getLevel().getLevel())) {
            event.setSpawnCancelled(true);
        }
    }

    // ------------------------------------------------------------------ outils
    private static boolean anyNear(List<ServerPlayer> players, BlockPos pos, double radius) {
        for (ServerPlayer p : players) {
            if (Math.hypot(p.getX() - pos.getX(), p.getZ() - pos.getZ()) < radius) {
                return true;
            }
        }
        return false;
    }

    private static List<ServerPlayer> playersNear(ServerLevel level, Vec3 pos, double radius) {
        return level.players().stream().filter(p -> !p.isSpectator() && p.position().distanceTo(pos) < radius).toList();
    }

    /** Pour les commandes : est-ce bien un joueur dans la Copie ? */
    public static boolean inCopie(Player player) {
        return ModDimensions.isCopie(player.level());
    }
}
