package fr.copieconforme.story;

import fr.copieconforme.CCConfig;
import fr.copieconforme.CopieConforme;
import fr.copieconforme.entity.FailedCopyEntity;
import fr.copieconforme.entity.ImitatorEntity;
import fr.copieconforme.haunt.Director;
import fr.copieconforme.haunt.SceneType;
import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.haunt.SpawnFinder;
import fr.copieconforme.item.ImprintItem;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModItems;
import fr.copieconforme.registry.ModSounds;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.StructureTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * L'histoire de l'étape 2 : la note de Leo, sa cabane, le village dont les habitants ont été copiés,
 * la vieille mine, et l'autel qui attend les trois Empreintes.
 */
public final class Story {
    /** Le Disparu : l'Imitateur prend parfois son apparence (skin par défaut, pseudo mal écrit). */
    public static final UUID DISPARU = UUID.nameUUIDFromBytes("copieconforme:disparu".getBytes(StandardCharsets.UTF_8));
    public static final String DISPARU_NAME = "Leo";

    private static final double VILLAGE_RADIUS = 64.0;
    private static final RandomSource RANDOM = RandomSource.create();
    private static final Map<UUID, Long> ECHO_COOLDOWN = new HashMap<>();
    /** Joueurs que la traque finale attend (elle commence dès qu'ils sortent de la cave). */
    private static final Set<UUID> PENDING_HUNT = new HashSet<>();

    private Story() {
    }

    public static void reset() {
        ECHO_COOLDOWN.clear();
        PENDING_HUNT.clear();
    }

    // ------------------------------------------------------------------ mise en place (une seule fois par monde)
    public static void setup(MinecraftServer server) {
        StoryData data = StoryData.get(server);
        if (data.setupDone) {
            return;
        }
        ServerLevel level = server.overworld();
        long start = System.currentTimeMillis();
        try {
            BlockPos spawn = level.getSharedSpawnPos();
            RandomSource rnd = RandomSource.create(level.getSeed() ^ 0x5EEDC0DEL);
            Places.Site cabin = Places.findSite(level, spawn, 180, 260, List.of(), 0, 6, 4, true, rnd);
            Places.Site mine = Places.findSite(level, spawn, 300, 450, List.of(cabin.angle()), Math.toRadians(100), 3, 6, false, rnd);
            // Un vrai village est réutilisé s'il est assez proche ; sinon le mod construit un hameau.
            BlockPos village = level.findNearestMapStructure(StructureTags.VILLAGE, spawn, 32, false);
            if (village != null && Math.hypot(village.getX() - spawn.getX(), village.getZ() - spawn.getZ()) > 520) {
                village = null;
            }
            Places.Site hamlet = null;
            if (village == null) {
                hamlet = Places.findSite(level, spawn, 220, 320, List.of(cabin.angle(), mine.angle()), Math.toRadians(70), 12, 6, false, rnd);
                village = hamlet.pos().above();
            } else {
                village = new BlockPos(village.getX(), level.getSeaLevel(), village.getZ());
            }
            BlockPos cabinOrigin = cabin.pos().offset(-4, 0, -3);
            data.cabin = cabinOrigin;
            data.mine = mine.pos();
            data.village = village;
            data.hamlet = hamlet != null;
            Places.buildCabin(level, cabinOrigin, village, mine.pos(), rnd);
            data.mineTorches.clear();
            data.mineTorches.addAll(Places.buildMine(level, mine.pos(), rnd));
            if (hamlet != null) {
                data.bell = Places.buildHamlet(level, hamlet.pos(), rnd);
                data.village = data.bell;
                data.villageResolved = true;
            }
            // Garder ces chunks chargés quelques secondes, le temps que l'éclairage se calcule.
            for (BlockPos p : List.of(cabinOrigin, mine.pos(), mine.pos().offset(0, 0, Places.TUNNEL + 6), data.village)) {
                level.getChunkSource().addRegionTicket(TicketType.PORTAL, new ChunkPos(p), 2, p);
            }
        } catch (RuntimeException e) {
            CopieConforme.LOGGER.error("Copie Conforme : impossible de poser tous les lieux de l'histoire", e);
        }
        data.setupDone = true;
        data.setDirty();
        CopieConforme.LOGGER.info("Copie Conforme : lieux posés en {} ms (cabane {}, village {} {}, mine {})",
                System.currentTimeMillis() - start, data.cabin, data.hamlet ? "hameau" : "vrai village", data.village, data.mine);
    }

    /** Chaque joueur reçoit la note déchirée de Leo à sa première connexion. */
    public static void onLogin(ServerPlayer player) {
        StoryData data = StoryData.get(player.getServer());
        if (data.cabin == null || !data.notesGiven.add(player.getUUID())) {
            return;
        }
        data.setDirty();
        ItemStack note = StoryBooks.note(data.cabin);
        if (!player.getInventory().add(note)) {
            player.drop(note, false);
        }
    }

    // ------------------------------------------------------------------ chaque tick
    public static void tick(MinecraftServer server) {
        StoryData data = StoryData.get(server);
        if (!data.setupDone) {
            return;
        }
        ServerLevel level = server.overworld();
        long now = server.getTickCount();
        if (now % 4 == 0 && data.villageInfected && !data.villageRevealed && data.villageResolved && data.village != null) {
            tickCopies(level, data, now);
        }
        if (now % 20 != 0) {
            return;
        }
        List<ServerPlayer> players = level.players().stream().filter(p -> !p.isSpectator() && p.isAlive()).toList();
        if (players.isEmpty()) {
            return;
        }
        if (data.cabin != null) {
            tickCabin(level, data, players);
        }
        if (data.village != null) {
            tickVillage(level, data, players);
        }
        if (data.mine != null) {
            tickMine(level, data, players);
        }
        if (data.finale && !data.ended && data.cabin != null) {
            tickFinale(level, data, players);
        }
    }

    private static void tickCabin(ServerLevel level, StoryData data, List<ServerPlayer> players) {
        BlockPos cabin = data.cabin;
        if (!data.cabinVisited && anyInside(players, Places.cabinInside(cabin))) {
            data.cabinVisited = true;
            data.setDirty();
            // La porte se referme derrière vous.
            BlockPos door = Places.door(cabin);
            Director.schedule(level.getServer(), 50, () -> {
                BlockState s = level.getBlockState(door);
                if (s.getBlock() instanceof DoorBlock d && s.getValue(DoorBlock.OPEN)) {
                    d.setOpen(null, level, s, door, false);
                }
            });
        }
        if (!data.cabinTaken) {
            keepImprint(level, players, Places.cabinImprint(cabin), ImprintItem.Kind.CABIN, true, 3);
        }
    }

    private static void tickVillage(ServerLevel level, StoryData data, List<ServerPlayer> players) {
        Vec3 center = Vec3.atCenterOf(data.village);
        if (!data.villageResolved && nearest(players, center) < 160) {
            resolveVillage(level, data);
        }
        if (!data.villageResolved) {
            return;
        }
        if (data.hamlet && !data.hamletVillagers && nearest(players, center) < 96 && level.isPositionEntityTicking(data.village)) {
            spawnHamletVillagers(level, data.village.below());
            data.hamletVillagers = true;
            data.setDirty();
        }
        if (!data.villageInfected && data.cabinVisited) {
            for (ServerPlayer p : players) {
                if (p.position().distanceTo(center) < 90) {
                    infect(level, data, p);
                    break;
                }
            }
        }
        if (data.villageRevealed && !data.villageTaken && data.bell != null) {
            keepImprint(level, players, data.bell, ImprintItem.Kind.VILLAGE, false, 10);
        }
    }

    private static void tickMine(ServerLevel level, StoryData data, List<ServerPlayer> players) {
        if (data.mineTaken) {
            return;
        }
        keepImprint(level, players, Places.mineImprint(data.mine), ImprintItem.Kind.MINE, true, 3);
        AABB bounds = Places.mineBounds(data.mine);
        Vec3 crevice = Vec3.atCenterOf(Places.mineCrevice(data.mine));
        for (ServerPlayer p : players) {
            if (bounds.contains(p.position()) && RANDOM.nextInt(45) == 0) {
                if (RANDOM.nextBoolean()) {
                    Scenes.sound(p, Scenes.callFor(p), crevice, 1.4F, 0.92F);
                } else {
                    Scenes.sound(p, Scenes.whisperFor(p), behind(p, 2.0), 0.5F, 1.0F);
                }
            }
        }
    }

    private static void tickFinale(ServerLevel level, StoryData data, List<ServerPlayer> players) {
        BlockPos portal = Places.portal(data.cabin);
        Vec3 inside = new Vec3(portal.getX() + 2.0, portal.getY() + 2.5, portal.getZ() + 0.5);
        AABB cellar = Places.cellar(data.cabin);
        boolean closed = !data.portalOpen && !Finale.isOpening();
        for (ServerPlayer p : players) {
            double d = p.position().distanceTo(inside);
            if (closed && d < 24) {
                level.sendParticles(p, ParticleTypes.REVERSE_PORTAL, false, inside.x, inside.y, inside.z, 14, 0.5, 0.8, 0.1, 0.02);
            }
            if (closed && d < 3.5) {
                p.displayClientMessage(Component.translatable("copieconforme.portal.closed").withStyle(ChatFormatting.DARK_PURPLE, ChatFormatting.ITALIC), true);
            }
            if (PENDING_HUNT.contains(p.getUUID()) && !cellar.contains(p.position()) && huntable(p)) {
                if (Scenes.run(SceneType.HUNT, p, true)) {
                    PENDING_HUNT.remove(p.getUUID());
                }
            }
        }
    }

    // ------------------------------------------------------------------ les Empreintes
    /** Une Empreinte attend son porteur : elle flotte à sa place tant que personne ne l'a prise. */
    private static void keepImprint(ServerLevel level, List<ServerPlayer> players, BlockPos pos, ImprintItem.Kind kind, boolean floating, int search) {
        Vec3 c = Vec3.atCenterOf(pos);
        double near = nearest(players, c);
        if (near > 32 || !level.isPositionEntityTicking(pos)) {
            return;
        }
        List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(search),
                e -> e.getItem().getItem() instanceof ImprintItem im && im.getKind() == kind);
        if (items.isEmpty()) {
            for (ServerPlayer p : level.getServer().getPlayerList().getPlayers()) {
                if (p.getInventory().hasAnyMatching(s -> s.getItem() instanceof ImprintItem im && im.getKind() == kind)) {
                    return;
                }
            }
            ItemEntity item = new ItemEntity(level, c.x, pos.getY() + 0.25, c.z, new ItemStack(ModItems.imprint(kind)), 0, 0, 0);
            item.setNoGravity(floating);
            item.setUnlimitedLifetime();
            item.setNoPickUpDelay();
            if (!floating) {
                item.setGlowingTag(true);
            }
            level.addFreshEntity(item);
            return;
        }
        if (near < 16) {
            ItemEntity e = items.get(0);
            level.sendParticles(ParticleTypes.REVERSE_PORTAL, e.getX(), e.getY() + 0.3, e.getZ(), 5, 0.2, 0.2, 0.2, 0.01);
        }
    }

    /** Appelé par l'Empreinte dès qu'elle est dans l'inventaire d'un joueur. */
    public static void onImprintHeld(ServerPlayer player, ImprintItem.Kind kind) {
        StoryData data = StoryData.get(player.getServer());
        switch (kind) {
            case CABIN -> {
                if (data.cabinTaken) {
                    return;
                }
                data.cabinTaken = true;
                data.raisePhase(1);
                cabinImprintTaken(player, data);
            }
            case VILLAGE -> {
                if (data.villageTaken) {
                    return;
                }
                data.villageTaken = true;
                data.raisePhase(2);
                Scenes.sound(player, ModSounds.STORY_IMPRINT, player.position(), 1.0F, 0.9F);
                Director.schedule(player.getServer(), 30, () -> Scenes.sound(player, Scenes.whisperFor(player), behind(player, 2.5), 0.6F, 0.95F));
            }
            case MINE -> {
                if (data.mineTaken) {
                    return;
                }
                data.mineTaken = true;
                data.raisePhase(3);
                if (data.mine != null && Places.mineBounds(data.mine).contains(player.position())) {
                    mineBlackout(player.serverLevel(), data, player);
                } else {
                    Scenes.sound(player, ModSounds.STORY_IMPRINT, player.position(), 1.0F, 0.8F);
                }
            }
        }
        data.setDirty();
    }

    private static void cabinImprintTaken(ServerPlayer player, StoryData data) {
        MinecraftServer server = player.getServer();
        ServerLevel level = player.serverLevel();
        Scenes.sound(player, ModSounds.STORY_IMPRINT, player.position(), 1.0F, 1.0F);
        ModNetwork.scare(player, "flash", 6, 0.3F);
        Director.schedule(server, 25, () -> Scenes.sound(player, Scenes.whisperFor(player), behind(player, 2.0), 0.7F, 0.9F));
        if (data.cabin == null) {
            return;
        }
        // La trappe se referme au-dessus de vous...
        BlockPos trap = Places.trapdoor(data.cabin);
        Director.schedule(server, 30, () -> {
            BlockState s = level.getBlockState(trap);
            if (s.getBlock() instanceof TrapDoorBlock && s.getValue(TrapDoorBlock.OPEN)) {
                level.setBlock(trap, s.setValue(TrapDoorBlock.OPEN, false), 3);
                level.playSound(null, trap, SoundEvents.WOODEN_TRAPDOOR_CLOSE, SoundSource.BLOCKS, 1.0F, 0.7F);
            }
        });
        // ... et quelqu'un marche sur le plancher, juste au-dessus.
        for (int i = 0; i < 6; i++) {
            Vec3 step = Vec3.atCenterOf(data.cabin.offset(1 + i, 0, 2 + (i % 2)));
            Director.schedule(server, 90 + i * 10, () -> Scenes.sound(player, SoundEvents.WOOD_STEP, step, 0.9F, 0.8F));
        }
    }

    // ------------------------------------------------------------------ la mine
    /** L'Empreinte arrachée à son piédestal : les torches meurent une à une, puis il sort de la crevasse. */
    private static void mineBlackout(ServerLevel level, StoryData data, ServerPlayer taker) {
        MinecraftServer server = level.getServer();
        AABB bounds = Places.mineBounds(data.mine);
        Vec3 crevice = Vec3.atBottomCenterOf(Places.mineCrevice(data.mine));
        for (ServerPlayer p : playersIn(level, bounds)) {
            Scenes.sound(p, ModSounds.STING, p.position(), 1.0F, 0.8F);
            ModNetwork.scare(p, "heartbeat", 600, 1.0F);
        }
        List<BlockPos> torches = new ArrayList<>(data.mineTorches);
        BlockPos from = Places.mineImprint(data.mine);
        torches.sort((a, b) -> Double.compare(a.distSqr(from), b.distSqr(from)));
        for (int i = 0; i < torches.size(); i++) {
            BlockPos pos = torches.get(i);
            Director.schedule(server, 10 + i * 3, () -> Scenes.snuffTorch(level, pos, false));
        }
        int t = 10 + torches.size() * 3 + 15;
        Director.schedule(server, t, () -> {
            for (ServerPlayer p : playersIn(level, bounds)) {
                Scenes.sound(p, ModSounds.FAR_SCREAM, crevice, 2.2F, 0.9F);
                ModNetwork.scare(p, "shake", 25, 0.6F);
            }
        });
        Director.schedule(server, t + 40, () -> {
            if (!taker.isAlive() || taker.level() != level) {
                return;
            }
            ImitatorEntity hunter = ModEntities.IMITATOR.get().create(level);
            if (hunter == null) {
                return;
            }
            hunter.moveTo(crevice.x, crevice.y, crevice.z, 180.0F, 0.0F);
            hunter.setCopiedPlayerForSkin(taker.getUUID(), taker.getGameProfile().getName());
            hunter.trueForm(true);
            hunter.setChaseSpeed(1.1);
            hunter.setLeash(bounds);
            hunter.setupScene(taker, false, ImitatorEntity.Mode.CHASE, 1400);
            level.addFreshEntity(hunter);
            Director.memory(taker).activeImitator = hunter.getUUID();
            hunter.playToViewers(ModSounds.REVEAL, 1.4F, 0.8F, 40);
        });
    }

    public static void onBreak(ServerPlayer player, BlockPos pos) {
        StoryData data = StoryData.get(player.getServer());
        if (data.mine == null || data.mineTaken || !Places.mineBounds(data.mine).contains(Vec3.atCenterOf(pos))) {
            return;
        }
        long now = player.getServer().getTickCount();
        Long last = ECHO_COOLDOWN.get(player.getUUID());
        if (last != null && now - last < 500) {
            return;
        }
        ECHO_COOLDOWN.put(player.getUUID(), now);
        Scenes.run(SceneType.MINING_ECHO, player, true);
    }

    // ------------------------------------------------------------------ le village
    private static void resolveVillage(ServerLevel level, StoryData data) {
        BlockPos guess = data.village;
        int cx = guess.getX() >> 4;
        int cz = guess.getZ() >> 4;
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        boolean coreLoaded = true;
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx + dx, cz + dz);
                if (chunk == null) {
                    if (Math.abs(dx) <= 1 && Math.abs(dz) <= 1) {
                        coreLoaded = false;
                    }
                    continue;
                }
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be instanceof BellBlockEntity) {
                        BlockPos p = be.getBlockPos();
                        double d = Mth.square(p.getX() - guess.getX()) + Mth.square(p.getZ() - guess.getZ());
                        if (d < bestDist) {
                            bestDist = d;
                            best = p;
                        }
                    }
                }
            }
        }
        if (best == null && !coreLoaded) {
            return;
        }
        if (best == null) {
            best = Places.buildBellPost(level, guess);
        }
        data.bell = best;
        data.village = best;
        data.villageResolved = true;
        data.setDirty();
        CopieConforme.LOGGER.info("Copie Conforme : cloche du village en {}", best);
    }

    public static void spawnHamletVillagers(ServerLevel level, BlockPos ground) {
        for (int i = 0; i < 5; i++) {
            Villager v = EntityType.VILLAGER.create(level);
            if (v == null) {
                continue;
            }
            double a = i * Math.PI * 2 / 5 + 0.4;
            v.moveTo(ground.getX() + 0.5 + Math.cos(a) * 5, ground.getY(), ground.getZ() + 0.5 + Math.sin(a) * 5, RANDOM.nextFloat() * 360, 0);
            level.addFreshEntity(v);
        }
    }

    private static List<Villager> copies(ServerLevel level, BlockPos center) {
        return level.getEntitiesOfClass(Villager.class, new AABB(center).inflate(VILLAGE_RADIUS, 32, VILLAGE_RADIUS), Villager::isAlive);
    }

    /** Le village est « infecté » : tous les villageois se tournent vers vous, en même temps. */
    private static void infect(ServerLevel level, StoryData data, ServerPlayer player) {
        data.villageInfected = true;
        data.setDirty();
        Scenes.sound(player, ModSounds.DRONE, player.position(), 0.6F, 0.7F);
        for (Villager v : copies(level, data.village)) {
            v.getNavigation().stop();
            face(v, player);
        }
    }

    /** Les copies : elles vous fixent, et avancent quand vous ne les regardez pas. */
    private static void tickCopies(ServerLevel level, StoryData data, long now) {
        for (Villager v : copies(level, data.village)) {
            if (v.isSleeping()) {
                continue;
            }
            Player p = level.getNearestPlayer(v.getX(), v.getY(), v.getZ(), 24.0, e -> !e.isSpectator());
            if (p == null) {
                continue;
            }
            v.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new EntityTracker(p, true));
            double d = v.distanceTo(p);
            if (!looksAt(p, v, 0.55) && d > 3.0) {
                v.getBrain().setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(new EntityTracker(p, false), 0.45F, 2));
            } else {
                v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                v.getNavigation().stop();
            }
            v.setYHeadRot(yawTo(v, p));
            if (now % 200 == 0 && RANDOM.nextInt(4) == 0) {
                level.playSound(null, v, SoundEvents.VILLAGER_AMBIENT, SoundSource.NEUTRAL, 1.0F, 0.5F);
            }
        }
    }

    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (event.getLevel().isClientSide() || !(event.getTarget() instanceof Villager v) || !(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        StoryData data = StoryData.get(level.getServer());
        if (!data.villageInfected || data.villageRevealed || data.village == null
                || v.distanceToSqr(Vec3.atCenterOf(data.village)) > VILLAGE_RADIUS * VILLAGE_RADIUS) {
            return;
        }
        // Une copie ne fait pas de commerce : elle secoue la tête et continue de vous fixer.
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
        if (event.getHand() == InteractionHand.MAIN_HAND) {
            v.setUnhappyCounter(40);
            level.playSound(null, v, SoundEvents.VILLAGER_NO, SoundSource.NEUTRAL, 1.0F, 0.45F);
        }
    }

    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (event.getLevel().isClientSide() || event.getHand() != InteractionHand.MAIN_HAND || !(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (!(event.getLevel().getBlockState(event.getPos()).getBlock() instanceof BellBlock)) {
            return;
        }
        StoryData data = StoryData.get(player.getServer());
        if (data.villageInfected && !data.villageRevealed && data.village != null && event.getPos().distSqr(data.village) < 48 * 48) {
            revealVillage(player.serverLevel(), player);
        }
    }

    /** La cloche sonne : les copies se figent, hurlent en chœur, puis redeviennent ce qu'elles sont avant de disparaître. */
    public static void revealVillage(ServerLevel level, @Nullable ServerPlayer ringer) {
        StoryData data = StoryData.get(level.getServer());
        if (data.village == null || data.villageRevealed) {
            return;
        }
        data.villageInfected = true;
        data.villageRevealed = true;
        data.setDirty();
        MinecraftServer server = level.getServer();
        BlockPos bell = data.bell != null ? data.bell : data.village;
        Vec3 c = Vec3.atCenterOf(bell);
        List<Villager> list = new ArrayList<>(copies(level, data.village));
        List<ServerPlayer> near = playersNear(level, c, 96);
        Entity focus = ringer != null ? ringer : near.isEmpty() ? null : near.get(0);
        for (Villager v : list) {
            v.getNavigation().stop();
            v.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            if (v.isSleeping()) {
                v.stopSleeping();
            }
            if (focus != null) {
                face(v, focus);
            }
            v.setNoAi(true);
        }
        for (ServerPlayer p : near) {
            Scenes.sound(p, ModSounds.STORY_BELL, c, 2.0F, 1.0F);
            Scenes.sound(p, ModSounds.STING, p.position(), 0.9F, 0.8F);
        }
        Director.schedule(server, 24, () -> {
            for (ServerPlayer p : playersNear(level, c, 96)) {
                Scenes.sound(p, ModSounds.STORY_CHORUS, c, 2.5F, 1.0F);
                ModNetwork.scare(p, "glitch", 14, 1.0F);
                ModNetwork.scare(p, "shake", 40, 0.8F);
            }
        });
        for (int i = 0; i < list.size(); i++) {
            Villager v = list.get(i);
            Director.schedule(server, 30 + i * 4, () -> dissolve(level, v));
        }
        Director.schedule(server, 30 + list.size() * 4 + 25, () -> dropVillageImprint(level, data, bell));
    }

    private static void dissolve(ServerLevel level, Villager v) {
        if (!v.isAlive()) {
            return;
        }
        Vec3 pos = v.position();
        float yaw = v.getYHeadRot();
        v.discard();
        level.sendParticles(ParticleTypes.SOUL, pos.x, pos.y + 1.0, pos.z, 6, 0.3, 0.5, 0.3, 0.02);
        FailedCopyEntity copy = ModEntities.FAILED_VILLAGER.get().create(level);
        if (copy == null) {
            return;
        }
        copy.moveTo(pos.x, pos.y, pos.z, yaw, 0.0F);
        copy.setYHeadRot(yaw);
        copy.setYBodyRot(yaw);
        copy.setNoAi(true);
        level.addFreshEntity(copy);
        Director.schedule(level.getServer(), 8, copy::screamAndVanish);
    }

    private static void dropVillageImprint(ServerLevel level, StoryData data, BlockPos bell) {
        if (data.villageTaken) {
            return;
        }
        ItemEntity item = new ItemEntity(level, bell.getX() + 0.5, bell.getY() + 0.6, bell.getZ() + 0.5,
                new ItemStack(ModItems.IMPRINT_VILLAGE.get()), 0, 0.22, 0);
        item.setUnlimitedLifetime();
        item.setGlowingTag(true);
        level.addFreshEntity(item);
        Vec3 c = Vec3.atCenterOf(bell);
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, c.x, c.y, c.z, 40, 0.4, 0.4, 0.4, 0.05);
        for (ServerPlayer p : playersNear(level, c, 64)) {
            Scenes.sound(p, ModSounds.STORY_IMPRINT, c, 1.2F, 1.0F);
        }
    }

    // ------------------------------------------------------------------ le Disparu
    public static boolean wantsDisparu(ServerPlayer player) {
        StoryData data = StoryData.get(player.getServer());
        if (!data.setupDone || data.cabin == null || data.cabinVisited) {
            return false;
        }
        double d = player.position().distanceTo(Vec3.atCenterOf(Places.cabinCenter(data.cabin)));
        return d > 48 && d < 700;
    }

    /** Un « Leo » apparaît au loin et vous fait signe de le suivre... vers sa cabane. */
    public static boolean disparuLure(ServerLevel level, ServerPlayer player, boolean forced) {
        StoryData data = StoryData.get(player.getServer());
        if (data.cabin == null || (!forced && (!wantsDisparu(player) || Scenes.hasActive(player)))) {
            return false;
        }
        Vec3 cabin = Vec3.atBottomCenterOf(Places.cabinCenter(data.cabin));
        Vec3 dir = cabin.subtract(player.position()).multiply(1, 0, 1);
        if (dir.lengthSqr() < 1.0) {
            return false;
        }
        dir = dir.normalize();
        // Un endroit sur le chemin de la cabane, de préférence bien en vue (pas derrière une colline).
        BlockPos ground = null;
        for (int i = 0; i < 16; i++) {
            Vec3 d = dir.yRot((float) Math.toRadians((RANDOM.nextFloat() - 0.5F) * 70.0F));
            BlockPos p = SpawnFinder.groundNear(level, BlockPos.containing(player.position().add(d.scale(14 + RANDOM.nextInt(11)))), player);
            if (p == null) {
                continue;
            }
            if (ground == null) {
                ground = p;
            }
            if (SpawnFinder.visible(level, player, p)) {
                ground = p;
                break;
            }
        }
        if (ground == null) {
            return false;
        }
        Vec3 start = Vec3.atBottomCenterOf(ground);
        BlockPos goalGround = SpawnFinder.groundNear(level, BlockPos.containing(start.add(dir.scale(26))), player);
        Vec3 goal = goalGround != null ? Vec3.atBottomCenterOf(goalGround) : start.add(dir.scale(26));
        ImitatorEntity e = Scenes.spawn(level, player, start, true, ImitatorEntity.Mode.LURE, 1800,
                im -> im.disguiseAsPlayer(DISPARU, DISPARU_NAME, false));
        if (e == null) {
            return false;
        }
        e.setGoal(goal);
        player.sendSystemMessage(Component.translatable("chat.type.text", Component.literal(e.getCopyName()),
                Component.translatable("copieconforme.chat.disparu." + (1 + RANDOM.nextInt(3)))));
        return true;
    }

    // ------------------------------------------------------------------ la finale de l'étape 2
    /** Les trois Empreintes sont sur l'autel : il s'allume, le monde tremble... et quelque chose remercie. */
    public static void onAltarComplete(ServerLevel level, BlockPos altar) {
        StoryData data = StoryData.get(level.getServer());
        if (data.finale) {
            return;
        }
        data.finale = true;
        data.raisePhase(3);
        data.setDirty();
        MinecraftServer server = level.getServer();
        Vec3 a = Vec3.atCenterOf(altar);
        for (ServerPlayer p : level.players()) {
            Scenes.sound(p, ModSounds.STORY_RUMBLE, p.position(), 1.0F, 1.0F);
            ModNetwork.scare(p, "shake", 120, p.distanceToSqr(a) < 48 * 48 ? 1.0F : 0.5F);
        }
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, a.x, a.y + 0.8, a.z, 80, 0.4, 0.6, 0.4, 0.05);
        Director.schedule(server, 40, () -> {
            for (ServerPlayer p : level.players()) {
                Vec3 at = p.distanceToSqr(a) < 32 * 32 ? a : behind(p, 1.5);
                Scenes.sound(p, Scenes.french(p) ? ModSounds.VOICE_ALTAR_FR : ModSounds.VOICE_ALTAR_EN, at, 1.3F, 1.0F);
            }
        });
        // La nuit tombe d'un coup.
        Director.schedule(server, 100, () -> {
            long t = level.getDayTime();
            long inDay = Math.floorMod(t, 24000L);
            level.setDayTime(t - inDay + (inDay < 18000L ? 18000L : 42000L));
            server.getPlayerList().broadcastAll(new ClientboundSetTimePacket(level.getGameTime(), level.getDayTime(),
                    level.getGameRules().getBoolean(GameRules.RULE_DAYLIGHT)), level.dimension());
            for (ServerPlayer p : level.players()) {
                ModNetwork.scare(p, "glitch", 12, 1.0F);
            }
        });
        // Un cadre de portail sort de terre, à côté de la cabane. Il ne s'ouvre pas... pas encore.
        if (data.cabin != null) {
            BlockPos portal = Places.portal(data.cabin);
            List<BlockPos> frame = Places.portalFrame(portal);
            for (int i = 0; i < frame.size(); i++) {
                BlockPos pos = frame.get(i);
                Director.schedule(server, 110 + i * 4, () -> {
                    level.setBlock(pos, Blocks.CRYING_OBSIDIAN.defaultBlockState(), 3);
                    level.playSound(null, pos, SoundEvents.RESPAWN_ANCHOR_CHARGE, SoundSource.BLOCKS, 1.0F, 0.5F);
                    level.sendParticles(ParticleTypes.LARGE_SMOKE, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 6, 0.3, 0.3, 0.3, 0.01);
                });
            }
            Director.schedule(server, 110 + frame.size() * 4 + 6, () -> {
                LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
                if (bolt != null) {
                    bolt.moveTo(Vec3.atBottomCenterOf(portal.offset(2, 0, 0)));
                    bolt.setVisualOnly(true);
                    level.addFreshEntity(bolt);
                }
                corrupt(level, portal);
            });
            // On frappe à la porte de la cabane.
            Director.schedule(server, 150, () -> {
                Vec3 door = Vec3.atCenterOf(Places.door(data.cabin));
                for (ServerPlayer p : playersNear(level, door, 24)) {
                    Scenes.sound(p, ModSounds.KNOCK, door, 1.4F, 0.85F);
                }
            });
        }
        // Puis la traque, pour tout le monde (elle attend que chacun sorte de la cave).
        Director.schedule(server, 190, () -> {
            for (ServerPlayer p : level.players()) {
                if (huntable(p)) {
                    PENDING_HUNT.add(p.getUUID());
                }
            }
        });
    }

    /** Le sol pourrit autour du portail. */
    private static void corrupt(ServerLevel level, BlockPos portal) {
        for (int i = 0; i < 22; i++) {
            BlockPos p = portal.offset(RANDOM.nextInt(10) - 3, -1, RANDOM.nextInt(7) - 3);
            BlockState s = level.getBlockState(p);
            if (s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.DIRT) || s.is(Blocks.COARSE_DIRT) || s.is(Blocks.PODZOL)) {
                level.setBlock(p, Blocks.SCULK.defaultBlockState(), 3);
            }
        }
    }

    // ------------------------------------------------------------------ outils
    private static boolean huntable(ServerPlayer p) {
        return !p.isSpectator() && p.isAlive() && p.level().dimension() == net.minecraft.world.level.Level.OVERWORLD
                && (!p.isCreative() || CCConfig.COMMON.hauntCreative.get());
    }

    private static boolean anyInside(List<ServerPlayer> players, AABB box) {
        for (ServerPlayer p : players) {
            if (box.contains(p.position())) {
                return true;
            }
        }
        return false;
    }

    private static double nearest(List<ServerPlayer> players, Vec3 pos) {
        double best = Double.MAX_VALUE;
        for (ServerPlayer p : players) {
            best = Math.min(best, p.position().distanceTo(pos));
        }
        return best;
    }

    private static List<ServerPlayer> playersNear(ServerLevel level, Vec3 pos, double radius) {
        return level.players().stream().filter(p -> !p.isSpectator() && p.position().distanceTo(pos) < radius).toList();
    }

    private static List<ServerPlayer> playersIn(ServerLevel level, AABB box) {
        return level.players().stream().filter(p -> !p.isSpectator() && box.contains(p.position())).toList();
    }

    private static Vec3 behind(ServerPlayer player, double dist) {
        Vec3 look = player.getViewVector(1.0F);
        Vec3 back = new Vec3(-look.x, 0, -look.z);
        back = back.lengthSqr() < 1.0E-4 ? new Vec3(1, 0, 0) : back.normalize();
        return player.position().add(back.scale(dist)).add(0, 1.4, 0);
    }

    private static boolean looksAt(Player player, Entity target, double threshold) {
        Vec3 to = target.getEyePosition().subtract(player.getEyePosition());
        double len = to.length();
        if (len < 0.01) {
            return true;
        }
        return player.getViewVector(1.0F).normalize().dot(to.scale(1.0 / len)) > threshold && player.hasLineOfSight(target);
    }

    private static float yawTo(Entity from, Entity to) {
        return (float) (Mth.atan2(to.getZ() - from.getZ(), to.getX() - from.getX()) * Mth.RAD_TO_DEG) - 90.0F;
    }

    private static void face(Entity e, Entity target) {
        float yaw = yawTo(e, target);
        e.setYRot(yaw);
        e.setYHeadRot(yaw);
        if (e instanceof net.minecraft.world.entity.LivingEntity living) {
            living.setYBodyRot(yaw);
        }
    }
}
