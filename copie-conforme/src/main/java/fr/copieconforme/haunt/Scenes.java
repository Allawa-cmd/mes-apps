package fr.copieconforme.haunt;

import fr.copieconforme.CCConfig;
import fr.copieconforme.block.OldTvBlock;
import fr.copieconforme.block.OldTvBlockEntity;
import fr.copieconforme.entity.FailedCopyEntity;
import fr.copieconforme.entity.AffameEntity;
import fr.copieconforme.entity.DisparuEntity;
import fr.copieconforme.entity.ImitatorEntity;
import fr.copieconforme.entity.NoyeeEntity;
import fr.copieconforme.entity.ScareMob;
import fr.copieconforme.entity.TallEntity;
import fr.copieconforme.entity.TreeMimic;
import fr.copieconforme.entity.TreeShape;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModBlocks;
import fr.copieconforme.registry.ModEntities;
import fr.copieconforme.registry.ModSounds;
import fr.copieconforme.story.Story;
import fr.copieconforme.voice.Voice;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Toutes les scènes de peur. Chacune renvoie false si elle ne peut pas se jouer ici et maintenant. */
public final class Scenes {
    private static final int CHAT_LINES = 14;

    private Scenes() {
    }

    // ------------------------------------------------------------------ outils
    public static void sound(ServerPlayer player, Holder<SoundEvent> sound, Vec3 pos, float volume, float pitch) {
        player.connection.send(new ClientboundSoundPacket(sound, SoundSource.HOSTILE, pos.x, pos.y, pos.z, volume, pitch, player.getRandom().nextLong()));
    }

    public static void sound(ServerPlayer player, SoundEvent sound, Vec3 pos, float volume, float pitch) {
        sound(player, BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound), pos, volume, pitch);
    }

    /** Les voix (chuchotements, appels, Leo, l'autel, le boss) sont toujours en français, quelle que soit la langue du jeu. */
    public static boolean french(ServerPlayer player) {
        return true;
    }

    public static Holder<SoundEvent> whisperFor(ServerPlayer player) {
        return french(player) ? ModSounds.WHISPER_FR : ModSounds.WHISPER_EN;
    }

    public static Holder<SoundEvent> callFor(ServerPlayer player) {
        return french(player) ? ModSounds.CALL_FR : ModSounds.CALL_EN;
    }

    public static boolean isNight(ServerLevel level) {
        long t = level.getDayTime() % 24000L;
        return t > 13000L && t < 23000L;
    }

    public static boolean isDark(ServerLevel level, ServerPlayer player) {
        return level.getMaxLocalRawBrightness(player.blockPosition()) < 5;
    }

    private static Vec3 behind(ServerPlayer player) {
        Vec3 look = player.getViewVector(1.0F);
        Vec3 back = new Vec3(-look.x, 0, -look.z);
        return back.lengthSqr() < 1.0E-4 ? new Vec3(1, 0, 0) : back.normalize();
    }

    private static boolean inView(ServerPlayer player, Vec3 pos) {
        Vec3 to = pos.subtract(player.getEyePosition()).normalize();
        return player.getViewVector(1.0F).normalize().dot(to) > 0.5;
    }

    private static int rand(ServerPlayer player, int bound) {
        return player.getRandom().nextInt(bound);
    }

    /** Le joueur dont l'Imitateur va prendre l'apparence. */
    public record CopyTarget(UUID uuid, String name, boolean perfect, ServerPlayer player) {
        public String shownName(RandomSource random) {
            return this.perfect ? this.name : ImitatorEntity.misspell(this.name, random);
        }
    }

    @Nullable
    private static CopyTarget copyTarget(ServerPlayer target, boolean allowSelf, boolean preferFar) {
        List<ServerPlayer> others = target.getServer().getPlayerList().getPlayers().stream()
                .filter(o -> o != target && !o.isSpectator()).toList();
        ServerPlayer chosen = null;
        if (!others.isEmpty()) {
            chosen = preferFar
                    ? others.stream().max(Comparator.comparingDouble(o -> o.level() == target.level() ? o.distanceToSqr(target) : 1.0E12)).orElse(null)
                    : others.get(rand(target, others.size()));
        }
        if (chosen == null) {
            if (!allowSelf) {
                return null;
            }
            chosen = target;
        }
        return of(chosen);
    }

    private static CopyTarget of(ServerPlayer who) {
        boolean perfect = HauntingData.get(who.getServer()).perfectCopies.contains(who.getUUID());
        return new CopyTarget(who.getUUID(), who.getGameProfile().getName(), perfect, who);
    }

    public static boolean hasActive(ServerPlayer player) {
        UUID id = Director.memory(player).activeImitator;
        if (id == null) {
            return false;
        }
        net.minecraft.world.entity.Entity e = player.serverLevel().getEntity(id);
        return (e instanceof ImitatorEntity || e instanceof ScareMob) && e.isAlive();
    }

    /** Fait apparaître un des monstres des frayeurs, tourné vers sa cible. */
    @Nullable
    public static <T extends ScareMob> T spawnMob(EntityType<T> type, ServerLevel level, ServerPlayer target, Vec3 pos, boolean targetOnly,
                                                  int life, Consumer<T> setup) {
        T e = type.create(level);
        if (e == null) {
            return null;
        }
        float yaw = (float) (Mth.atan2(target.getZ() - pos.z, target.getX() - pos.x) * Mth.RAD_TO_DEG) - 90.0F;
        e.moveTo(pos.x, pos.y, pos.z, yaw, 0.0F);
        e.setYHeadRot(yaw);
        e.setYBodyRot(yaw);
        e.setup(target, targetOnly, life);
        setup.accept(e);
        level.addFreshEntity(e);
        Director.memory(target).activeImitator = e.getUUID();
        return e;
    }

    @Nullable
    public static ImitatorEntity spawn(ServerLevel level, ServerPlayer target, Vec3 pos, boolean targetOnly,
                                       ImitatorEntity.Mode mode, int life, Consumer<ImitatorEntity> setup) {
        ImitatorEntity e = ModEntities.IMITATOR.get().create(level);
        if (e == null) {
            return null;
        }
        float yaw = (float) (Mth.atan2(target.getZ() - pos.z, target.getX() - pos.x) * Mth.RAD_TO_DEG) - 90.0F;
        e.moveTo(pos.x, pos.y, pos.z, yaw, 0.0F);
        e.setYHeadRot(yaw);
        e.setYBodyRot(yaw);
        setup.accept(e);
        e.setupScene(target, targetOnly, mode, life);
        level.addFreshEntity(e);
        Director.memory(target).activeImitator = e.getUUID();
        return e;
    }

    @Nullable
    private static Vec3 spot(ServerLevel level, ServerPlayer player, double min, double max, SpawnFinder.Pref pref) {
        Vec3 pos = SpawnFinder.find(level, player, min, max, pref, pref == SpawnFinder.Pref.IN_VIEW ? 40 : 24);
        if (pos == null && pref != SpawnFinder.Pref.ANY) {
            pos = SpawnFinder.find(level, player, min * 0.7, max, SpawnFinder.Pref.ANY, 24);
        }
        return pos;
    }

    @Nullable
    private static BlockPos findBlock(ServerLevel level, BlockPos center, int radius, Predicate<BlockState> match, Predicate<BlockPos> extra, RandomSource random) {
        List<BlockPos> found = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-radius, -4, -radius), center.offset(radius, 4, radius))) {
            if (match.test(level.getBlockState(pos)) && extra.test(pos)) {
                found.add(pos.immutable());
            }
        }
        return found.isEmpty() ? null : found.get(random.nextInt(found.size()));
    }

    private static boolean isTorch(BlockState s) {
        return s.is(Blocks.TORCH) || s.is(Blocks.WALL_TORCH) || s.is(Blocks.SOUL_TORCH) || s.is(Blocks.SOUL_WALL_TORCH);
    }

    // ------------------------------------------------------------------ aiguillage
    public static boolean run(SceneType type, ServerPlayer player, boolean forced) {
        ServerLevel level = player.serverLevel();
        return switch (type) {
            case STARE -> stare(level, player);
            case MINING_ECHO -> miningEcho(level, player, forced);
            case FOOTSTEPS -> footsteps(level, player, forced);
            case DOOR -> door(level, player);
            case DRONE -> {
                sound(player, ModSounds.DRONE, player.position(), 0.5F, 0.85F + player.getRandom().nextFloat() * 0.2F);
                yield true;
            }
            case WHISPER -> {
                sound(player, whisperFor(player), player.position().add(behind(player).scale(2.5)).add(0, 1.4, 0), 0.55F, 1.0F);
                yield true;
            }
            case DISPARU -> Story.disparuLure(level, player, forced);
            case FAILED_COPY -> failedCopy(level, player, forced);
            case MOB_COPY -> mobCopy(level, player, forced);
            case KNOCK -> knock(level, player, forced);
            case FAKE_FRIEND -> fakeFriend(level, player, forced, false);
            case DOUBLE -> fakeFriend(level, player, forced, true);
            case FAKE_CHAT -> fakeChat(player);
            case LURE -> lure(level, player, forced);
            case PATH_REPLAY -> pathReplay(level, player, forced);
            case VOICE -> voice(level, player, forced);
            case FAKE_JOIN -> fakeJoin(player, forced);
            case TITLE -> {
                if (!forced && !CCConfig.COMMON.fourthWall.get()) {
                    yield false;
                }
                ModNetwork.scare(player, "title", 160, 0.0F, "copieconforme.title." + (1 + rand(player, 4)));
                yield true;
            }
            case STALK -> stalk(level, player, forced);
            case HUNT -> hunt(level, player, forced);
            case SNUFF -> snuff(level, player, forced);
            case REVEAL_CLOSE -> revealClose(level, player, forced);
            case DISCONNECT -> {
                if (!forced && !CCConfig.COMMON.fourthWall.get()) {
                    yield false;
                }
                ModNetwork.scare(player, "disconnect", 160, 0.0F, "copieconforme.disconnect." + (1 + rand(player, 3)));
                yield true;
            }
            case SHOWCASE -> showcase(level, player, false);
            case SHOWCASE_RAW -> showcase(level, player, true);
            case JUMPSCARE -> {
                ModNetwork.scare(player, "jumpscare", 22, 1.0F);
                yield true;
            }
            case GLITCH -> {
                ModNetwork.scare(player, "glitch", 12, 1.0F);
                yield true;
            }
            case TOAST -> {
                ModNetwork.scare(player, "toast", 0, 0.0F, "copieconforme.toast." + (1 + rand(player, 2)));
                yield true;
            }
            case TREE -> tree(level, player, forced);
            case TALL -> tall(level, player, forced);
            case LEO_DOOR -> leo(level, player, forced);
            case PUPPET -> puppet(level, player, forced);
            case INVENTORY -> {
                ModNetwork.scare(player, "inventory", forced ? 2400 : 6000, 0.0F);
                yield true;
            }
            case TV -> tv(level, player, forced);
            case FAKE_DEATH -> fakeDeath(player, forced);
            case TRAITOR -> traitor(level, player, forced);
            case ICE -> underIce(level, player, forced);
            case WELL -> {
                BlockPos water = wellUnderLook(level, player);
                if (water == null && forced) {
                    water = nearestWell(level, player);
                }
                yield water != null && wellFace(level, player, water);
            }
            case GRAB -> grab(level, player);
            case AFFAME -> affame(level, player, forced);
            case SCREENSHOT -> {
                ModNetwork.scare(player, "screenshot", 2400, 0.0F);
                yield true;
            }
        };
    }

    // ------------------------------------------------------------------ phase 0
    /** Tous les animaux autour se mettent à vous fixer. */
    private static boolean stare(ServerLevel level, ServerPlayer player) {
        List<Animal> animals = level.getEntitiesOfClass(Animal.class, player.getBoundingBox().inflate(28),
                a -> a.isAlive() && !(a instanceof TamableAnimal t && t.isTame()));
        if (animals.isEmpty()) {
            return false;
        }
        animals.sort(Comparator.comparingDouble(a -> a.distanceToSqr(player)));
        long until = level.getServer().getTickCount() + 600 + rand(player, 400);
        for (int i = 0; i < Math.min(6, animals.size()); i++) {
            Director.addStarer(animals.get(i), player, until);
        }
        return true;
    }

    /** Une pioche répond à la vôtre, au loin. */
    private static boolean miningEcho(ServerLevel level, ServerPlayer player, boolean forced) {
        long now = level.getServer().getTickCount();
        boolean underground = !level.canSeeSky(player.blockPosition().above());
        if (!forced && !underground && !Director.memory(player).recentlyMined(now)) {
            return false;
        }
        double angle = player.getRandom().nextDouble() * Math.PI * 2;
        double dist = 16 + player.getRandom().nextDouble() * 10;
        Vec3 pos = player.position().add(Math.cos(angle) * dist, underground ? player.getRandom().nextDouble() * 8 - 4 : -6, Math.sin(angle) * dist);
        SoundType type = pos.y < 0 ? SoundType.DEEPSLATE : SoundType.STONE;
        int strikes = 4 + rand(player, 4);
        int delay = 30;
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < strikes; i++) {
                Director.schedule(level.getServer(), delay + i * 6, () -> sound(player, type.getHitSound(), pos, 2.0F, 0.75F));
            }
            int breakAt = delay + strikes * 6 + 2;
            Director.schedule(level.getServer(), breakAt, () -> sound(player, type.getBreakSound(), pos, 2.2F, 0.8F));
            delay = breakAt + 25;
        }
        return true;
    }

    /** Des pas s'approchent dans votre dos quand vous êtes immobile. */
    private static boolean footsteps(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && player.getDeltaMovement().horizontalDistanceSqr() > 0.002) {
            return false;
        }
        Vec3 back = behind(player);
        SoundType type = level.getBlockState(player.blockPosition().below()).getSoundType();
        for (int i = 0; i < 5; i++) {
            final int step = i;
            Vec3 pos = player.position().add(back.scale(7 - i * 1.2));
            Director.schedule(level.getServer(), i * 9, () -> sound(player, type.getStepSound(), pos, 0.35F + step * 0.06F, type.getPitch() * 0.9F));
        }
        return true;
    }

    /** Une porte s'ouvre et se referme, hors de votre vue. */
    private static boolean door(ServerLevel level, ServerPlayer player) {
        BlockPos door = findBlock(level, player.blockPosition(), 14,
                s -> s.getBlock() instanceof DoorBlock && s.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER,
                p -> !inView(player, Vec3.atCenterOf(p)), player.getRandom());
        if (door == null) {
            return false;
        }
        BlockState state = level.getBlockState(door);
        if (state.getBlock() instanceof DoorBlock block && !state.getValue(DoorBlock.OPEN)) {
            block.setOpen(null, level, state, door, true);
            Director.schedule(level.getServer(), 30 + rand(player, 30), () -> {
                BlockState now = level.getBlockState(door);
                if (now.getBlock() instanceof DoorBlock b && now.getValue(DoorBlock.OPEN)) {
                    b.setOpen(null, level, now, door, false);
                }
            });
        } else {
            Vec3 c = Vec3.atCenterOf(door);
            sound(player, SoundEvents.WOODEN_DOOR_CLOSE, c, 1.0F, 0.8F);
        }
        return true;
    }

    // ------------------------------------------------------------------ phase 1
    private static boolean failedCopy(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && level.getEntitiesOfClass(FailedCopyEntity.class, player.getBoundingBox().inflate(64)).size() >= 3) {
            return false;
        }
        Vec3 pos = spot(level, player, 18, 30, SpawnFinder.Pref.IN_VIEW);
        if (pos == null) {
            return false;
        }
        int pick = rand(player, 3);
        EntityType<FailedCopyEntity> type = pick == 0 ? ModEntities.FAILED_COW.get() : pick == 1 ? ModEntities.FAILED_PIG.get() : ModEntities.FAILED_VILLAGER.get();
        FailedCopyEntity copy = type.create(level);
        if (copy == null) {
            return false;
        }
        float yaw = (float) (Mth.atan2(player.getZ() - pos.z, player.getX() - pos.x) * Mth.RAD_TO_DEG) - 90.0F;
        copy.moveTo(pos.x, pos.y, pos.z, yaw, 0.0F);
        level.addFreshEntity(copy);
        return true;
    }

    /** L'Imitateur déguisé en animal : il refait vos gestes. */
    private static boolean mobCopy(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && hasActive(player)) {
            return false;
        }
        EntityType<?> type = pickMobType(level, player);
        Vec3 pos = spot(level, player, 14, 24, SpawnFinder.Pref.IN_VIEW);
        if (pos == null) {
            return false;
        }
        return spawn(level, player, pos, false, ImitatorEntity.Mode.MIRROR, 1200, e -> e.disguiseAsMob(type)) != null;
    }

    private static EntityType<?> pickMobType(ServerLevel level, ServerPlayer player) {
        AABB box = player.getBoundingBox().inflate(40);
        List<Animal> near = level.getEntitiesOfClass(Animal.class, box,
                a -> a instanceof Cow || a instanceof Pig || a instanceof Sheep || a instanceof Chicken);
        if (!near.isEmpty()) {
            return near.get(rand(player, near.size())).getType();
        }
        if (!level.getEntitiesOfClass(Villager.class, box).isEmpty()) {
            return EntityType.VILLAGER;
        }
        return EntityType.COW;
    }

    /** On frappe à la porte, la nuit. Le son vient de l'autre côté. */
    private static boolean knock(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && !isNight(level)) {
            return false;
        }
        BlockPos door = findBlock(level, player.blockPosition(), 12,
                s -> s.getBlock() instanceof DoorBlock && s.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER, p -> true, player.getRandom());
        if (door == null) {
            return false;
        }
        Vec3 center = Vec3.atCenterOf(door);
        Vec3 dir = center.subtract(player.position()).multiply(1, 0, 1);
        Vec3 pos = center.add(dir.lengthSqr() < 0.01 ? Vec3.ZERO : dir.normalize().scale(0.8));
        sound(player, ModSounds.KNOCK, pos, 1.2F, 1.0F);
        Director.schedule(level.getServer(), 70, () -> sound(player, ModSounds.KNOCK, pos, 1.3F, 0.9F));
        return true;
    }

    // ------------------------------------------------------------------ phase 2
    /** Un « pote » vous fixe au loin. Votre vrai pote est peut-être juste à côté de vous. */
    private static boolean fakeFriend(ServerLevel level, ServerPlayer player, boolean forced, boolean selfOnly) {
        if (!forced && hasActive(player)) {
            return false;
        }
        CopyTarget copy = selfOnly ? of(player) : copyTarget(player, true, true);
        Vec3 pos = spot(level, player, 24, 40, SpawnFinder.Pref.IN_VIEW);
        if (copy == null || pos == null) {
            return false;
        }
        return spawn(level, player, pos, true, ImitatorEntity.Mode.WATCH, 900,
                e -> e.disguiseAsPlayer(copy.uuid(), copy.name(), copy.perfect())) != null;
    }

    /** Un faux message d'un pote (ou de vous-même en solo). Parfois, une vraie phrase qu'il a dite plus tôt. */
    private static boolean fakeChat(ServerPlayer player) {
        CopyTarget copy = copyTarget(player, true, false);
        if (copy == null) {
            return false;
        }
        Component message;
        PlayerMemory mem = Director.memory(copy.player());
        if (!mem.chat.isEmpty() && player.getRandom().nextFloat() < 0.4F) {
            List<String> lines = new ArrayList<>(mem.chat);
            message = Component.literal(lines.get(rand(player, lines.size())));
        } else {
            message = Component.translatable("copieconforme.chat." + (1 + rand(player, CHAT_LINES)));
        }
        player.sendSystemMessage(Component.translatable("chat.type.text", Component.literal(copy.shownName(player.getRandom())), message));
        return true;
    }

    /** Un « pote » vous appelle et s'éloigne vers un coin sombre en vous attendant. */
    private static boolean lure(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && hasActive(player)) {
            return false;
        }
        CopyTarget copy = copyTarget(player, true, true);
        Vec3 pos = spot(level, player, 14, 22, SpawnFinder.Pref.IN_VIEW);
        if (copy == null || pos == null) {
            return false;
        }
        ImitatorEntity e = spawn(level, player, pos, true, ImitatorEntity.Mode.LURE, 1800,
                im -> im.disguiseAsPlayer(copy.uuid(), copy.name(), copy.perfect()));
        if (e == null) {
            return false;
        }
        player.sendSystemMessage(Component.translatable("chat.type.text", Component.literal(copy.shownName(player.getRandom())),
                Component.translatable("copieconforme.chat.lure")));
        return true;
    }

    /** Quelqu'un refait exactement le chemin qu'un joueur a pris il y a quelques minutes. */
    private static boolean pathReplay(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && hasActive(player)) {
            return false;
        }
        CopyTarget copy = copyTarget(player, true, false);
        if (copy == null) {
            return false;
        }
        long now = level.getServer().getTickCount();
        List<Vec3> all = Director.memory(copy.player()).pathBetween(now, 9600, 2400, level.dimension(), 600);
        int start = -1;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).distanceTo(player.position()) < 48 && SpawnFinder.standable(level, BlockPos.containing(all.get(i)))) {
                start = i;
                break;
            }
        }
        if (start < 0 || all.size() - start < 6) {
            return false;
        }
        List<Vec3> path = all.subList(start + 1, Math.min(all.size(), start + 61));
        ImitatorEntity e = spawn(level, player, all.get(start), true, ImitatorEntity.Mode.WALK_PATH, 1600,
                im -> im.disguiseAsPlayer(copy.uuid(), copy.name(), copy.perfect()));
        if (e == null) {
            return false;
        }
        e.setPath(new ArrayList<>(path));
        return true;
    }

    /** La voix d'un pote (enregistrée plus tôt avec Simple Voice Chat) vous appelle depuis derrière un mur. */
    private static boolean voice(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!Voice.available() || (!forced && hasActive(player))) {
            return false;
        }
        ServerPlayer speaker = null;
        for (ServerPlayer other : level.getServer().getPlayerList().getPlayers()) {
            if (other != player && Voice.hasSnippet(other.getUUID())) {
                speaker = other;
                break;
            }
        }
        if (speaker == null && Voice.hasSnippet(player.getUUID())) {
            speaker = player;
        }
        if (speaker == null) {
            return false;
        }
        CopyTarget copy = of(speaker);
        Vec3 pos = spot(level, player, 8, 14, SpawnFinder.Pref.BEHIND);
        if (pos == null) {
            return false;
        }
        ImitatorEntity e = spawn(level, player, pos, true, ImitatorEntity.Mode.WATCH, 400,
                im -> im.disguiseAsPlayer(copy.uuid(), copy.name(), copy.perfect()));
        if (e == null) {
            return false;
        }
        Director.schedule(level.getServer(), 10, () -> Voice.play(copy.uuid(), e, player, copy.perfect() ? 1.0F : 0.94F));
        return true;
    }

    /** « X a rejoint la partie »… alors que X est déjà là. Ou vous-même. */
    private static boolean fakeJoin(ServerPlayer player, boolean forced) {
        if (!forced && !CCConfig.COMMON.fourthWall.get()) {
            return false;
        }
        CopyTarget copy = copyTarget(player, true, false);
        if (copy == null) {
            return false;
        }
        String name = copy.name();
        player.sendSystemMessage(Component.translatable("multiplayer.player.joined", name).withStyle(ChatFormatting.YELLOW));
        Director.schedule(player.getServer(), 600 + rand(player, 600),
                () -> player.sendSystemMessage(Component.translatable("multiplayer.player.left", name).withStyle(ChatFormatting.YELLOW)));
        return true;
    }

    // ------------------------------------------------------------------ phase 3
    /** Il avance seulement quand vous ne le regardez pas. */
    private static boolean stalk(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && hasActive(player)) {
            return false;
        }
        CopyTarget copy = copyTarget(player, true, false);
        Vec3 pos = spot(level, player, 14, 20, isNight(level) ? SpawnFinder.Pref.DARK : SpawnFinder.Pref.BEHIND);
        if (copy == null || pos == null) {
            return false;
        }
        boolean asFriend = player.getRandom().nextBoolean();
        return spawn(level, player, pos, true, ImitatorEntity.Mode.STALK, 1200, e -> {
            if (asFriend) {
                e.disguiseAsPlayer(copy.uuid(), copy.name(), copy.perfect());
            } else {
                e.setCopiedPlayerForSkin(copy.uuid(), copy.name());
                e.trueForm(true);
            }
        }) != null;
    }

    /** La traque : sa vraie forme vous poursuit dans le noir. */
    private static boolean hunt(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && (hasActive(player) || !(isNight(level) || isDark(level, player)))) {
            return false;
        }
        Vec3 pos = spot(level, player, 18, 28, SpawnFinder.Pref.DARK);
        CopyTarget copy = copyTarget(player, true, false);
        if (pos == null || copy == null) {
            return false;
        }
        ImitatorEntity e = spawn(level, player, pos, false, ImitatorEntity.Mode.CHASE, 900, im -> {
            im.setCopiedPlayerForSkin(copy.uuid(), copy.name());
            im.trueForm(true);
        });
        if (e == null) {
            return false;
        }
        e.playToViewers(ModSounds.FAR_SCREAM, 2.5F, 1.0F, 64);
        ModNetwork.scare(player, "heartbeat", 400, 1.0F);
        return true;
    }

    /** Des torches s'éteignent autour de vous, une par une. */
    private static boolean snuff(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && !CCConfig.COMMON.torchSnuffing.get()) {
            return false;
        }
        List<BlockPos> torches = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(player.blockPosition().offset(-14, -4, -14), player.blockPosition().offset(14, 4, 14))) {
            if (isTorch(level.getBlockState(pos)) && !inView(player, Vec3.atCenterOf(pos))) {
                torches.add(pos.immutable());
            }
        }
        if (torches.isEmpty()) {
            return false;
        }
        torches.sort(Comparator.comparingDouble(p -> p.distSqr(player.blockPosition())));
        for (int i = 0; i < Math.min(3, torches.size()); i++) {
            BlockPos pos = torches.get(i);
            Director.schedule(level.getServer(), 10 + i * 18, () -> snuffAt(level, pos));
        }
        return true;
    }

    public static void snuffTorchNear(ServerLevel level, BlockPos center, int radius) {
        BlockPos torch = findBlock(level, center, radius, Scenes::isTorch, p -> true, level.getRandom());
        if (torch != null) {
            snuffAt(level, torch);
        }
    }

    private static void snuffAt(ServerLevel level, BlockPos pos) {
        snuffTorch(level, pos, true);
    }

    /** Éteint une torche : elle tombe par terre (drop) ou disparaît pour de bon. */
    public static void snuffTorch(ServerLevel level, BlockPos pos, boolean drop) {
        if (!isTorch(level.getBlockState(pos))) {
            return;
        }
        if (drop) {
            level.destroyBlock(pos, true);
        } else {
            level.removeBlock(pos, false);
        }
        level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.6F, 1.4F);
        level.sendParticles(ParticleTypes.SMOKE, pos.getX() + 0.5, pos.getY() + 0.6, pos.getZ() + 0.5, 8, 0.1, 0.1, 0.1, 0.01);
    }

    /** Un « pote » juste derrière vous. Retournez-vous… */
    private static boolean revealClose(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && (!CCConfig.COMMON.jumpscares.get() || hasActive(player))) {
            return false;
        }
        CopyTarget copy = copyTarget(player, true, false);
        if (copy == null) {
            return false;
        }
        Vec3 pos = player.position().add(behind(player).scale(2.5));
        if (!SpawnFinder.standable(level, BlockPos.containing(pos))) {
            pos = spot(level, player, 2, 4, SpawnFinder.Pref.BEHIND);
        }
        if (pos == null) {
            return false;
        }
        return spawn(level, player, pos, true, ImitatorEntity.Mode.AMBUSH, 500,
                e -> e.disguiseAsPlayer(copy.uuid(), copy.name(), copy.perfect())) != null;
    }

    // ------------------------------------------------------------------ tournage
    /** Fait apparaître la vraie forme devant vous, immobile (pour filmer). */
    private static boolean showcase(ServerLevel level, ServerPlayer player, boolean raw) {
        Vec3 look = player.getViewVector(1.0F).multiply(1, 0, 1);
        look = look.lengthSqr() < 1.0E-4 ? new Vec3(0, 0, 1) : look.normalize();
        BlockPos approx = BlockPos.containing(player.position().add(look.scale(5)));
        BlockPos ground = SpawnFinder.groundNear(level, approx, player);
        Vec3 pos = ground != null ? Vec3.atBottomCenterOf(ground) : player.position().add(look.scale(5));
        CopyTarget copy = copyTarget(player, true, false);
        return spawn(level, player, pos, false, ImitatorEntity.Mode.SHOWCASE, 600, e -> {
            if (!raw && copy != null) {
                e.setCopiedPlayerForSkin(copy.uuid(), copy.name());
                e.trueForm(true);
            } else {
                e.trueForm(false);
            }
        }) != null;
    }

    // ------------------------------------------------------------------ les 12 frayeurs
    public static Holder<SoundEvent> leoLine(ServerPlayer player, String line) {
        boolean fr = french(player);
        return switch (line) {
            case "open" -> fr ? ModSounds.LEO_OPEN_FR : ModSounds.LEO_OPEN_EN;
            case "coming" -> fr ? ModSounds.LEO_COMING_FR : ModSounds.LEO_COMING_EN;
            case "beg" -> fr ? ModSounds.LEO_BEG_FR : ModSounds.LEO_BEG_EN;
            default -> fr ? ModSounds.LEO_THANKS_FR : ModSounds.LEO_THANKS_EN;
        };
    }

    /** L'Arbre qui sourit : un vrai arbre près de vous (ou un chêne de plus) qui n'en est pas un. */
    private static boolean tree(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!level.getEntitiesOfClass(TreeMimic.class, player.getBoundingBox().inflate(64)).isEmpty()) {
            return false;
        }
        BlockPos base = findTree(level, player, forced);
        TreeShape shape = base != null ? TreeShape.capture(level, base) : null;
        boolean fromWorld = shape != null;
        if (shape == null) {
            if (!forced) {
                return false;
            }
            Vec3 pos = spot(level, player, 8, 11, SpawnFinder.Pref.IN_VIEW);
            if (pos == null) {
                return false;
            }
            base = BlockPos.containing(pos);
            shape = TreeShape.synthetic(Blocks.OAK_LOG.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState());
        }
        TreeMimic tree = ModEntities.TREE_MIMIC.get().create(level);
        if (tree == null) {
            return false;
        }
        tree.setup(player, shape, base, fromWorld);
        if (fromWorld) {
            for (BlockPos p : shape.absolute(base)) {
                level.setBlock(p, Blocks.AIR.defaultBlockState(), 2 | 16 | 32);
            }
        }
        level.addFreshEntity(tree);
        return true;
    }

    public static boolean treeAvailable(ServerPlayer player) {
        return findTree(player.serverLevel(), player, false) != null;
    }

    /** Un arbre naturel à 8–22 blocs, de préférence hors de votre vue (il « était déjà là »). */
    @Nullable
    private static BlockPos findTree(ServerLevel level, ServerPlayer player, boolean forced) {
        BlockPos c = player.blockPosition();
        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-22, -6, -22), c.offset(22, 8, 22))) {
            if (level.getBlockState(p).is(BlockTags.LOGS) && level.getBlockState(p.below()).is(BlockTags.DIRT)) {
                double d = Math.sqrt(p.distSqr(c));
                if (d >= 8 && d <= 22) {
                    candidates.add(p.immutable());
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(p -> {
            double d = Math.sqrt(p.distSqr(c));
            boolean seen = inView(player, Vec3.atCenterOf(p));
            return Math.abs(d - 12) + (seen == forced ? 0 : 6);
        }));
        for (int i = 0; i < Math.min(10, candidates.size()); i++) {
            if (TreeShape.capture(level, candidates.get(i)) != null) {
                return candidates.get(i);
            }
        }
        return null;
    }

    /** Le Grand Mince : deux fois au bord du brouillard, la troisième à votre fenêtre. */
    private static boolean tall(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!level.getEntitiesOfClass(TallEntity.class, player.getBoundingBox().inflate(200)).isEmpty()) {
            return false;
        }
        PlayerMemory mem = Director.memory(player);
        if (mem.tallSightings >= 2 || (forced && !level.canSeeSky(player.blockPosition().above()))) {
            Window window = findWindow(level, player);
            if (window != null) {
                Vec3 glass = Vec3.atCenterOf(window.glass());
                Vec3 out = new Vec3(window.out().getStepX(), 0, window.out().getStepZ());
                Vec3 pos = glass.add(out.scale(2.75)).add(0, -1.95, 0);
                TallEntity tall = ModEntities.TALL.get().create(level);
                if (tall == null) {
                    return false;
                }
                float yaw = window.out().getOpposite().toYRot();
                tall.moveTo(pos.x, pos.y, pos.z, yaw, 0.0F);
                tall.setYHeadRot(yaw);
                tall.setYBodyRot(yaw);
                tall.setup(player, true);
                level.addFreshEntity(tall);
                mem.tallSightings = 0;
                return true;
            }
            if (!forced) {
                return false;
            }
        }
        if (!forced && !level.canSeeSky(player.blockPosition().above())) {
            return false;
        }
        Vec3 pos = tallSpot(level, player);
        if (pos == null) {
            return false;
        }
        TallEntity tall = ModEntities.TALL.get().create(level);
        if (tall == null) {
            return false;
        }
        float yaw = (float) (Mth.atan2(player.getZ() - pos.z, player.getX() - pos.x) * Mth.RAD_TO_DEG) - 90.0F;
        tall.moveTo(pos.x, pos.y, pos.z, yaw, 0.0F);
        tall.setYHeadRot(yaw);
        tall.setYBodyRot(yaw);
        tall.setup(player, false);
        level.addFreshEntity(tall);
        mem.tallSightings++;
        return true;
    }

    /** Au bord du brouillard, dans votre champ de vision, là où sa tête dépasse du relief. */
    @Nullable
    private static Vec3 tallSpot(ServerLevel level, ServerPlayer player) {
        int view = Math.min(player.requestedViewDistance(), level.getServer().getPlayerList().getViewDistance());
        int sim = level.getServer().getPlayerList().getSimulationDistance();
        double far = Math.max(34, Math.min(Math.min(view * 16 * 0.7, sim * 16 - 14), 96));
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getViewVector(1.0F);
        double base = Math.atan2(look.z, look.x);
        RandomSource random = player.getRandom();
        Vec3 fallback = null;
        for (int i = 0; i < 120; i++) {
            double angle = i < 50 ? base + (random.nextDouble() - 0.5) * Math.toRadians(70) : random.nextDouble() * Math.PI * 2;
            double dist = far * (0.6 + random.nextDouble() * 0.4);
            int x = Mth.floor(player.getX() + Math.cos(angle) * dist);
            int z = Mth.floor(player.getZ() + Math.sin(angle) * dist);
            if (!level.isLoaded(new BlockPos(x, 0, z))) {
                continue;
            }
            int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos ground = new BlockPos(x, y, z);
            if (Math.abs(y - player.getY()) > 40 || !SpawnFinder.standable(level, ground)) {
                continue;
            }
            Vec3 head = new Vec3(x + 0.5, y + 5.2, z + 0.5);
            BlockHitResult hit = level.clip(new ClipContext(eye, head, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player));
            if (hit.getType() == HitResult.Type.MISS) {
                return Vec3.atBottomCenterOf(ground);
            }
            if (fallback == null) {
                fallback = Vec3.atBottomCenterOf(ground);
            }
        }
        return fallback;
    }

    public static boolean tallAvailable(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        if (Director.memory(player).tallSightings >= 2) {
            return findWindow(level, player) != null;
        }
        return level.canSeeSky(player.blockPosition().above());
    }

    private record Window(BlockPos glass, Direction out) {
    }

    /** Dehors : le ciel se voit depuis cette case ou une des trois suivantes en s'éloignant de la maison. */
    private static boolean outdoors(ServerLevel level, BlockPos from, Direction away) {
        for (int i = 0; i < 4; i++) {
            if (level.canSeeSky(from.relative(away, i))) {
                return true;
            }
        }
        return false;
    }

    /** Une vitre de la maison où vous êtes, avec le dehors de l'autre côté. */
    @Nullable
    private static Window findWindow(ServerLevel level, ServerPlayer player) {
        if (level.canSeeSky(player.blockPosition().above())) {
            return null;
        }
        BlockPos c = player.blockPosition();
        Window best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-7, -1, -7), c.offset(7, 3, 7))) {
            BlockState s = level.getBlockState(p);
            if (!(s.getBlock() instanceof TransparentBlock) && !(s.getBlock() instanceof IronBarsBlock)) {
                continue;
            }
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos outside = p.relative(d);
                BlockPos inside = p.relative(d.getOpposite());
                if (!level.getBlockState(outside).isAir() || !outdoors(level, outside, d)
                        || !level.getBlockState(inside).getCollisionShape(level, inside).isEmpty()) {
                    continue;
                }
                Vec3 toPlayer = player.position().subtract(Vec3.atCenterOf(p));
                if (toPlayer.x * d.getStepX() + toPlayer.z * d.getStepZ() > -0.5) {
                    continue;
                }
                double dist = p.distSqr(c);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = new Window(p.immutable(), d);
                }
            }
        }
        return best;
    }

    /** Le puits qui regarde : la Noyée apparaît sous l'eau, juste sous votre regard. */
    public static boolean wellFace(ServerLevel level, ServerPlayer player, BlockPos water) {
        // La case d'eau du puits la plus éloignée du joueur : celle qu'on voit sans que la margelle la cache.
        BlockPos best = water;
        for (BlockPos p : BlockPos.betweenClosed(water.offset(-1, 0, -1), water.offset(1, 0, 1))) {
            if (level.getFluidState(p).is(FluidTags.WATER) && level.getFluidState(p.above()).isEmpty()
                    && p.distToCenterSqr(player.getX(), p.getY(), player.getZ()) > best.distToCenterSqr(player.getX(), best.getY(), player.getZ())) {
                best = p.immutable();
            }
        }
        double surface = best.getY() + 0.9;
        Vec3 pos = new Vec3(best.getX() + 0.5, surface - NoyeeEntity.EYES - 0.55, best.getZ() + 0.5);
        NoyeeEntity e = spawnMob(ModEntities.NOYEE.get(), level, player, pos, true, 600, n -> {
            n.setSurface(surface);
            n.setXRot(-70.0F);
        });
        if (e != null) {
            sound(player, SoundEvents.BUBBLE_COLUMN_UPWARDS_INSIDE, Vec3.atCenterOf(best), 0.8F, 0.7F);
        }
        return e != null;
    }

    /** Le joueur regarde-t-il dans un puits (une eau étroite et profonde, entourée de pierre) ? */
    @Nullable
    public static BlockPos wellUnderLook(ServerLevel level, ServerPlayer player) {
        if (player.getXRot() < 40.0F) {
            return null;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getViewVector(1.0F).scale(5.0));
        BlockHitResult hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player));
        return hit.getType() == HitResult.Type.BLOCK && isWell(level, hit.getBlockPos()) ? hit.getBlockPos() : null;
    }

    private static boolean isWell(ServerLevel level, BlockPos w) {
        if (!level.getFluidState(w).is(FluidTags.WATER) || !level.getFluidState(w.above()).isEmpty() || !level.getFluidState(w.below()).is(FluidTags.WATER)) {
            return false;
        }
        int water = 0;
        int solid = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos p = w.offset(dx, 0, dz);
                if (level.getFluidState(p).is(FluidTags.WATER)) {
                    water++;
                } else if (!level.getBlockState(p).getCollisionShape(level, p).isEmpty()) {
                    solid++;
                }
            }
        }
        return water <= 6 && solid >= 10;
    }

    @Nullable
    private static BlockPos nearestWell(ServerLevel level, ServerPlayer player) {
        BlockPos c = player.blockPosition();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-8, -5, -8), c.offset(8, 2, 8))) {
            if (isWell(level, p) && p.distSqr(c) < bestDist) {
                bestDist = p.distSqr(c);
                best = p.immutable();
            }
        }
        return best;
    }

    public static boolean isIce(BlockState state) {
        return state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE);
    }

    /** Sur un lac gelé, loin du bord ? */
    public static boolean onFrozenLake(ServerLevel level, ServerPlayer player) {
        BlockPos under = BlockPos.containing(player.getX(), player.getY() - 0.2, player.getZ());
        if (!isIce(level.getBlockState(under)) || !level.getFluidState(under.below()).is(FluidTags.WATER)) {
            return false;
        }
        int ice = 0;
        for (BlockPos p : BlockPos.betweenClosed(under.offset(-3, 0, -3), under.offset(3, 0, 3))) {
            if (isIce(level.getBlockState(p))) {
                ice++;
            }
        }
        return ice >= 25;
    }

    /** La chose sous la glace : le Gelé. */
    public static boolean underIce(ServerLevel level, ServerPlayer player, boolean forced) {
        BlockPos under = BlockPos.containing(player.getX(), player.getY() - 0.2, player.getZ());
        if (!isIce(level.getBlockState(under)) || !level.getFluidState(under.below()).is(FluidTags.WATER)) {
            return false;
        }
        if (!forced && hasActive(player)) {
            return false;
        }
        Vec3 pos = new Vec3(player.getX(), under.getY() - 1.0, player.getZ()).add(behind(player).scale(4.0));
        return spawnMob(ModEntities.GELE.get(), level, player, pos, true, 900, g -> g.setIce(under.getY())) != null;
    }

    /** La Marionnette : le Marionnettiste se tient derrière vous ; ses fils vont tourner votre tête vers lui. */
    private static boolean puppet(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && (hasActive(player) || !CCConfig.COMMON.jumpscares.get())) {
            return false;
        }
        Vec3 pos = player.position().add(behind(player).scale(4.0));
        if (!SpawnFinder.standable(level, BlockPos.containing(pos))) {
            pos = spot(level, player, 3, 5, SpawnFinder.Pref.BEHIND);
        }
        if (pos == null) {
            return false;
        }
        return spawnMob(ModEntities.PUPPETEER.get(), level, player, pos, true, 300, p -> {
        }) != null;
    }

    /** Pour filmer la prise au visage : l'Affamé juste devant vous, qui vous attrape tout de suite. */
    private static boolean grab(ServerLevel level, ServerPlayer player) {
        Vec3 look = player.getViewVector(1.0F).multiply(1, 0, 1);
        look = look.lengthSqr() < 1.0E-4 ? new Vec3(0, 0, 1) : look.normalize();
        BlockPos ground = SpawnFinder.groundNear(level, BlockPos.containing(player.position().add(look.scale(1.7))), player);
        Vec3 pos = ground != null ? Vec3.atBottomCenterOf(ground) : player.position().add(look.scale(1.7));
        return spawnMob(ModEntities.AFFAME.get(), level, player, pos, false, 400, AffameEntity::grabImmediately) != null;
    }

    /** L'Affamé surgit du noir et vous court dessus. */
    private static boolean affame(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && (hasActive(player) || !(isNight(level) || isDark(level, player)))) {
            return false;
        }
        Vec3 pos = spot(level, player, 18, 28, SpawnFinder.Pref.DARK);
        if (pos == null) {
            return false;
        }
        return spawnMob(ModEntities.AFFAME.get(), level, player, pos, false, 800, a -> {
        }) != null;
    }

    /** La fausse mort : « X a été copié ». Personne d'autre ne le voit. */
    private static boolean fakeDeath(ServerPlayer player, boolean forced) {
        if (!forced && !CCConfig.COMMON.fourthWall.get()) {
            return false;
        }
        String name = player.getGameProfile().getName();
        player.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 700, 4, false, false, false));
        player.sendSystemMessage(Component.translatable("copieconforme.fakedeath.message", name));
        ModNetwork.scare(player, "fakedeath", 0, 0.0F, name);
        PlayerMemory mem = Director.memory(player);
        mem.nextScare = Math.max(mem.nextScare, player.getServer().getTickCount() + 2400);
        return true;
    }

    /** Le traître : 30 secondes à voir tous les autres sous la vraie forme de l'Imitateur. */
    private static boolean traitor(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && !traitorAvailable(player)) {
            return false;
        }
        ModNetwork.scare(player, "traitor", 600, 0.0F);
        sound(player, whisperFor(player), player.position().add(behind(player).scale(1.5)).add(0, 1.6, 0), 0.6F, 0.9F);
        return true;
    }

    public static boolean traitorAvailable(ServerPlayer player) {
        for (ServerPlayer other : player.serverLevel().players()) {
            if (other != player && !other.isSpectator() && other.distanceTo(player) < 64) {
                return true;
            }
        }
        return false;
    }

    private record DoorSpot(BlockPos door, Vec3 outside, Vec3 side, Direction out) {
    }

    /** Une porte fermée de la maison où vous êtes, avec le dehors de l'autre côté. */
    @Nullable
    private static DoorSpot leoDoor(ServerLevel level, ServerPlayer player) {
        if (level.canSeeSky(player.blockPosition().above())) {
            return null;
        }
        BlockPos c = player.blockPosition();
        DoorSpot best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-10, -3, -10), c.offset(10, 3, 10))) {
            BlockState s = level.getBlockState(p);
            if (!(s.getBlock() instanceof DoorBlock) || s.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER || s.getValue(DoorBlock.OPEN)) {
                continue;
            }
            Direction f = s.getValue(DoorBlock.FACING);
            for (Direction out : new Direction[]{f, f.getOpposite()}) {
                BlockPos o = p.relative(out);
                if (!outdoors(level, o, out) || !SpawnFinder.standable(level, o)) {
                    continue;
                }
                Vec3 toPlayer = player.position().subtract(Vec3.atCenterOf(p));
                if (toPlayer.x * out.getStepX() + toPlayer.z * out.getStepZ() > -0.3) {
                    continue;
                }
                BlockPos side = o.relative(out.getClockWise());
                if (!SpawnFinder.standable(level, side)) {
                    side = o.relative(out.getCounterClockWise());
                }
                if (!SpawnFinder.standable(level, side)) {
                    side = o;
                }
                double dist = p.distSqr(c);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = new DoorSpot(p.immutable(), Vec3.atBottomCenterOf(o), Vec3.atBottomCenterOf(side), out);
                }
            }
        }
        return best;
    }

    public static boolean leoAvailable(ServerPlayer player) {
        return leoDoor(player.serverLevel(), player) != null;
    }

    /** Leo frappe à la porte, la nuit, et supplie qu'on lui ouvre. C'est le Disparu. */
    private static boolean leo(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && (hasActive(player) || !isNight(level))) {
            return false;
        }
        DoorSpot spot = leoDoor(level, player);
        if (spot == null) {
            return false;
        }
        boolean twist = player.getRandom().nextBoolean();
        Vec3 pos = twist ? spot.outside() : spot.side();
        return spawnMob(ModEntities.DISPARU.get(), level, player, pos, true, 640, e -> {
            e.setRole(twist ? DisparuEntity.Role.DOOR_TWIST : DisparuEntity.Role.DOOR, spot.door());
            if (twist) {
                // Il attend dos tourné à la porte.
                float away = spot.out().toYRot();
                e.setYRot(away);
                e.setYBodyRot(away);
                e.setYHeadRot(away);
            }
        }) != null;
    }

    /** « Merci quand même. » — il est déjà derrière vous, dans la maison. */
    public static void leoInside(ServerLevel level, ServerPlayer player) {
        if (!player.isAlive() || player.level() != level) {
            return;
        }
        Vec3 pos = player.position().add(behind(player).scale(2.2));
        if (!SpawnFinder.standable(level, BlockPos.containing(pos))) {
            pos = spot(level, player, 1.5, 3.5, SpawnFinder.Pref.BEHIND);
        }
        if (pos == null) {
            return;
        }
        spawnMob(ModEntities.DISPARU.get(), level, player, pos, true, 420, e -> e.setRole(DisparuEntity.Role.INSIDE, null));
    }

    /** La vidéo trouvée : une vieille télé qui n'était pas là, et qui repasse votre propre vidéo. */
    private static boolean tv(ServerLevel level, ServerPlayer player, boolean forced) {
        if (!forced && (hasActive(player) || Director.memory(player).positions.size() < 360)) {
            return false;
        }
        Vec3 pos = spot(level, player, 3, 5, forced ? SpawnFinder.Pref.IN_VIEW : SpawnFinder.Pref.BEHIND);
        if (pos == null) {
            return false;
        }
        BlockPos at = BlockPos.containing(pos);
        if (!level.getBlockState(at).isAir()) {
            return false;
        }
        Vec3 to = player.position().subtract(Vec3.atCenterOf(at));
        Direction facing = Direction.getNearest(to.x, 0.0, to.z);
        level.setBlock(at, ModBlocks.OLD_TV.get().defaultBlockState().setValue(OldTvBlock.FACING, facing).setValue(OldTvBlock.ON, true), 3);
        if (level.getBlockEntity(at) instanceof OldTvBlockEntity tv) {
            tv.begin(level.getGameTime() + 10);
        }
        return true;
    }

    // ------------------------------------------------------------------ lanterne
    /** Appelé quand un joueur tient la Lanterne de vérité allumée : tout ce qui est dans le faisceau est révélé. */
    public static void lanternSweep(ServerPlayer player) {
        fr.copieconforme.story.Finale.onLanternSweep(player);
        ServerLevel level = player.serverLevel();
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getViewVector(1.0F).normalize();
        AABB box = player.getBoundingBox().inflate(24);
        for (ImitatorEntity im : level.getEntitiesOfClass(ImitatorEntity.class, box)) {
            if ((!im.isTargetOnly() || im.getScareTarget() == player) && inBeam(player, eye, look, im.getBoundingBox().getCenter(), im)) {
                im.onLanternLight(player);
            }
        }
        for (fr.copieconforme.boss.MereBoss mere : level.getEntitiesOfClass(fr.copieconforme.boss.MereBoss.class, box.inflate(10))) {
            if (inBeam(player, eye, look, mere.position().add(0, 1.8, 0), mere) || mere.distanceTo(player) < 8) {
                mere.onLantern();
            }
        }
        for (TreeMimic tree : level.getEntitiesOfClass(TreeMimic.class, box)) {
            if (inBeam(player, eye, look, tree.position().add(0, 2.5, 0), tree)) {
                tree.onLanternLight(player);
            }
        }
        for (FailedCopyEntity copy : level.getEntitiesOfClass(FailedCopyEntity.class, box)) {
            if (inBeam(player, eye, look, copy.getBoundingBox().getCenter(), copy)) {
                copy.screamAndVanish();
            }
        }
    }

    private static boolean inBeam(ServerPlayer player, Vec3 eye, Vec3 look, Vec3 target, net.minecraft.world.entity.Entity entity) {
        Vec3 to = target.subtract(eye);
        double dist = to.length();
        return dist < 24 && dist > 0.01 && look.dot(to.scale(1.0 / dist)) > 0.9 && player.hasLineOfSight(entity);
    }
}
