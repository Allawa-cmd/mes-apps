package fr.copieconforme.haunt;

import fr.copieconforme.CCConfig;
import fr.copieconforme.entity.ImitatorEntity;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.story.Story;
import fr.copieconforme.story.StoryData;
import fr.copieconforme.voice.Voice;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Le metteur en scène de la peur : il calcule la phase, choisit quand et quelle scène jouer pour chaque joueur,
 * fait fixer les animaux et exécute les actions différées.
 */
public final class Director {
    private static final Map<UUID, PlayerMemory> MEMORY = new HashMap<>();
    private static final Map<UUID, Starer> STARERS = new HashMap<>();
    private static final List<Task> TASKS = new ArrayList<>();
    private static final RandomSource RANDOM = RandomSource.create();
    private static final int[][] INTERVALS = {{3600, 6000}, {2400, 4800}, {1800, 3600}, {1600, 3000}};

    private record Starer(UUID player, ResourceKey<Level> dim, long until) {
    }

    private record Task(long at, Runnable action) {
    }

    private Director() {
    }

    public static PlayerMemory memory(ServerPlayer player) {
        return MEMORY.computeIfAbsent(player.getUUID(), k -> new PlayerMemory());
    }

    public static void schedule(MinecraftServer server, int delayTicks, Runnable action) {
        TASKS.add(new Task(server.getTickCount() + delayTicks, action));
    }

    public static void addStarer(Mob mob, ServerPlayer player, long until) {
        STARERS.put(mob.getUUID(), new Starer(player.getUUID(), mob.level().dimension(), until));
    }

    /** Une copie ratée vous a vu : l'Imitateur arrive plus vite. */
    public static void alert(ServerPlayer player) {
        PlayerMemory mem = memory(player);
        long now = player.getServer().getTickCount();
        mem.alerts++;
        mem.nextScare = Math.min(mem.nextScare, now + 200);
        if (mem.alerts % 3 == 0 && mem.nextHunt > 0) {
            mem.nextHunt = Math.min(mem.nextHunt, now + 400);
        }
    }

    public static void reset() {
        MEMORY.clear();
        STARERS.clear();
        TASKS.clear();
    }

    /** Phase actuelle : -1 = rien encore, 0 = signes, 1 = animaux copiés, 2 = joueurs copiés, 3 = traque. */
    public static int phase(MinecraftServer server) {
        HauntingData data = HauntingData.get(server);
        if (data.forcedPhase >= 0) {
            return data.forcedPhase;
        }
        // L'histoire peut faire monter la peur plus vite que le calendrier (Empreintes ramassées, autel rempli).
        StoryData story = StoryData.get(server);
        if (story.ended) {
            return 0;
        }
        if (story.finale) {
            return 3;
        }
        return Math.max(timePhase(server, data), story.minPhase);
    }

    private static int timePhase(MinecraftServer server, HauntingData data) {
        if (data.startGameTime < 0) {
            return -1;
        }
        ServerLevel overworld = server.overworld();
        double rhythm = CCConfig.COMMON.rhythm.get();
        long elapsed = overworld.getGameTime() - data.startGameTime;
        double day = overworld.getDayTime() / 24000.0 - data.startDay;
        int phase = -1;
        if (elapsed >= (long) (CCConfig.COMMON.firstSignMinutes.get() * 1200L * rhythm)) {
            phase = 0;
        }
        if (day >= (CCConfig.COMMON.phase1Day.get() - 1) * rhythm) {
            phase = Math.max(phase, 1);
        }
        if (day >= (CCConfig.COMMON.phase2Day.get() - 1) * rhythm) {
            phase = Math.max(phase, 2);
        }
        if (day >= (CCConfig.COMMON.phase3Day.get() - 1) * rhythm) {
            phase = Math.max(phase, 3);
        }
        return phase;
    }

    public static void tick(MinecraftServer server) {
        long now = server.getTickCount();
        runTasks(now);
        HauntingData data = HauntingData.get(server);
        if (data.startGameTime < 0 && !server.getPlayerList().getPlayers().isEmpty()) {
            data.startGameTime = server.overworld().getGameTime();
            data.startDay = server.overworld().getDayTime() / 24000L;
            data.setDirty();
        }
        int currentPhase = now % 20 == 0 ? phase(server) : 0;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            PlayerMemory mem = memory(player);
            if (now % 20 == 0) {
                mem.recordPosition(player, now);
                Sanity.tick(player);
                if (mem.sentPhase != currentPhase) {
                    mem.sentPhase = currentPhase;
                    fr.copieconforme.net.ModNetwork.scare(player, "phase", currentPhase, 0.0F);
                }
            }
            if (now % 2 == 0) {
                HeldLights.tick(player, mem);
            }
        }
        tickStarers(server, now);
        if (data.paused) {
            return;
        }
        if (now % 5 == 0 && !StoryData.get(server).ended) {
            Specials.tick(server, now);
        }
        if (now % 20 != 0) {
            return;
        }
        if (StoryData.get(server).ended) {
            tickAfterEnd(server, now);
            return;
        }
        int phase = phase(server);
        if (phase < 0) {
            return;
        }
        double intensity = CCConfig.COMMON.intensity.get();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!eligible(player)) {
                continue;
            }
            PlayerMemory mem = memory(player);
            if (phase >= 3) {
                if (mem.nextHunt == 0) {
                    mem.nextHunt = now + 1200 + RANDOM.nextInt(2400);
                }
                if (now >= mem.nextHunt && RANDOM.nextFloat() < 0.2F && Scenes.run(SceneType.HUNT, player, false)) {
                    mem.nextHunt = now + (long) ((4800 + RANDOM.nextInt(4800)) / intensity);
                    mem.nextScare = Math.max(mem.nextScare, now + 900);
                    continue;
                }
            }
            if (now < mem.nextScare) {
                continue;
            }
            SceneType type = pick(player, mem, phase, now);
            if (type != null && Scenes.run(type, player, false)) {
                mem.used(type, now);
            }
            int[] range = INTERVALS[Math.min(phase, 3)];
            mem.nextScare = now + (long) ((range[0] + RANDOM.nextInt(range[1] - range[0])) / (intensity * Sanity.scareBoost(player)));
        }
    }

    /** Après la fin : c'est calme… presque. Un signe très rare, toutes les 30 à 60 minutes, rien de plus. */
    private static void tickAfterEnd(MinecraftServer server, long now) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!eligible(player)) {
                continue;
            }
            PlayerMemory mem = memory(player);
            if (mem.nextScare == 0 || mem.nextScare > now + 72000) {
                mem.nextScare = now + 24000 + RANDOM.nextInt(24000);
                continue;
            }
            if (now < mem.nextScare) {
                continue;
            }
            SceneType[] rare = {SceneType.STARE, SceneType.MINING_ECHO, SceneType.FOOTSTEPS, SceneType.DOOR};
            Scenes.run(rare[RANDOM.nextInt(rare.length)], player, false);
            mem.nextScare = now + 36000 + RANDOM.nextInt(36000);
        }
    }

    public static boolean eligible(ServerPlayer player) {
        if (player.isSpectator() || !player.isAlive()) {
            return false;
        }
        if (player.isCreative() && !CCConfig.COMMON.hauntCreative.get()) {
            return false;
        }
        return player.level().dimension() == Level.OVERWORLD;
    }

    private static SceneType pick(ServerPlayer player, PlayerMemory mem, int phase, long now) {
        ServerLevel level = player.serverLevel();
        boolean night = Scenes.isNight(level);
        boolean dark = night || Scenes.isDark(level, player);
        boolean busy = Scenes.hasActive(player);
        List<SceneType> pool = new ArrayList<>();
        List<Integer> weights = new ArrayList<>();
        int total = 0;
        for (SceneType type : SceneType.values()) {
            if (type.weight <= 0 || type.minPhase > phase || type == mem.lastScene || mem.onCooldown(type, now)) {
                continue;
            }
            boolean ok = switch (type) {
                case FAKE_JOIN, TITLE, DISCONNECT -> CCConfig.COMMON.fourthWall.get();
                case REVEAL_CLOSE -> CCConfig.COMMON.jumpscares.get() && !busy;
                case SNUFF -> CCConfig.COMMON.torchSnuffing.get() && dark;
                case VOICE -> Voice.available() && !busy;
                case KNOCK -> night;
                case DISPARU -> !busy && Story.wantsDisparu(player);
                case MOB_COPY, FAKE_FRIEND, DOUBLE, LURE, PATH_REPLAY, STALK -> !busy;
                case TREE -> !busy && Scenes.treeAvailable(player);
                case TALL -> !busy && Scenes.tallAvailable(player);
                case LEO_DOOR -> night && !busy && Scenes.leoAvailable(player);
                case PUPPET -> !busy && CCConfig.COMMON.jumpscares.get();
                case AFFAME -> !busy && dark;
                case FAKE_DEATH -> !busy && CCConfig.COMMON.fourthWall.get();
                case TRAITOR -> Scenes.traitorAvailable(player);
                case TV -> !busy && mem.positions.size() >= 360;
                default -> true;
            };
            if (!ok) {
                continue;
            }
            int weight = phase - type.minPhase >= 2 ? Math.max(1, type.weight / 2) : type.weight;
            pool.add(type);
            weights.add(weight);
            total += weight;
        }
        if (total <= 0) {
            return null;
        }
        int roll = RANDOM.nextInt(total);
        for (int i = 0; i < pool.size(); i++) {
            roll -= weights.get(i);
            if (roll < 0) {
                return pool.get(i);
            }
        }
        return null;
    }

    private static void runTasks(long now) {
        if (TASKS.isEmpty()) {
            return;
        }
        List<Task> due = new ArrayList<>();
        Iterator<Task> it = TASKS.iterator();
        while (it.hasNext()) {
            Task task = it.next();
            if (task.at() <= now) {
                due.add(task);
                it.remove();
            }
        }
        for (Task task : due) {
            try {
                task.action().run();
            } catch (RuntimeException e) {
                fr.copieconforme.CopieConforme.LOGGER.warn("Copie Conforme : action différée en échec", e);
            }
        }
    }

    private static void tickStarers(MinecraftServer server, long now) {
        Iterator<Map.Entry<UUID, Starer>> it = STARERS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Starer> entry = it.next();
            Starer starer = entry.getValue();
            ServerLevel level = server.getLevel(starer.dim());
            if (now > starer.until() || level == null) {
                it.remove();
                continue;
            }
            Entity entity = level.getEntity(entry.getKey());
            Player player = level.getPlayerByUUID(starer.player());
            if (!(entity instanceof Mob mob) || !mob.isAlive() || player == null) {
                it.remove();
                continue;
            }
            mob.getNavigation().stop();
            double dx = player.getX() - mob.getX();
            double dz = player.getZ() - mob.getZ();
            double dy = player.getEyeY() - mob.getEyeY();
            float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
            float pitch = (float) -(Mth.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * Mth.RAD_TO_DEG);
            mob.setYRot(yaw);
            mob.setYHeadRot(yaw);
            mob.setYBodyRot(yaw);
            mob.setXRot(pitch);
            mob.getLookControl().setLookAt(player, 180.0F, 180.0F);
        }
    }

    /** Un joueur meurt : l'Imitateur garde sa copie parfaite, et « il » reste un moment là où il est tombé. */
    public static void onPlayerDeath(ServerPlayer dead) {
        MinecraftServer server = dead.getServer();
        HauntingData data = HauntingData.get(server);
        if (data.perfectCopies.add(dead.getUUID())) {
            data.setDirty();
        }
        if (phase(server) < 1) {
            return;
        }
        ServerLevel level = dead.serverLevel();
        Vec3 where = dead.position();
        String name = dead.getGameProfile().getName();
        UUID uuid = dead.getUUID();
        schedule(server, 100, () -> {
            ServerPlayer witness = null;
            double best = 64 * 64;
            for (ServerPlayer p : level.players()) {
                double d = p.distanceToSqr(where);
                if (!p.getUUID().equals(uuid) && !p.isSpectator() && d < best) {
                    best = d;
                    witness = p;
                }
            }
            if (witness == null) {
                return;
            }
            ImitatorEntity copy = ModEntities.IMITATOR.get().create(level);
            if (copy == null) {
                return;
            }
            BlockPos ground = SpawnFinder.groundNear(level, BlockPos.containing(where), witness);
            Vec3 pos = ground != null ? Vec3.atBottomCenterOf(ground) : where;
            copy.moveTo(pos.x, pos.y, pos.z, 0.0F, 0.0F);
            copy.disguiseAsPlayer(uuid, name, true);
            copy.setupScene(witness, false, ImitatorEntity.Mode.WATCH, 400);
            level.addFreshEntity(copy);
        });
    }
}
