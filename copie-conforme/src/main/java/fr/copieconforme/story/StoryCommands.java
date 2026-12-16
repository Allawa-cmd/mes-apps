package fr.copieconforme.story;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import fr.copieconforme.block.AltarBlock;
import fr.copieconforme.block.CopyPortalBlock;
import fr.copieconforme.entity.ImitatorBoss;
import fr.copieconforme.haunt.Director;
import fr.copieconforme.haunt.SpawnFinder;
import fr.copieconforme.item.ImprintItem;
import fr.copieconforme.net.ModNetwork;
import fr.copieconforme.registry.ModBlocks;
import fr.copieconforme.registry.ModItems;
import fr.copieconforme.world.CopieChunkGenerator;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * /copie story ... : pour l'hôte qui filme ou qui teste.
 * status, tp &lt;lieu&gt;, ring, altar fill, give &lt;quoi&gt;, reset ;
 * étape 3 : portal, boss [phase 2|3|kill], collapse, end, credits, twist &lt;joueur|clear&gt;.
 */
public final class StoryCommands {
    private static final List<String> PLACES = List.of("cabin", "cabin_inside", "cellar", "imprint_cabin", "village", "bell",
            "mine", "mine_chamber", "imprint_mine", "portal", "copie", "copie_inside", "arena", "copie_edge", "collapse_view");
    private static final List<String> GIVES = List.of("cabin", "village", "mine", "all", "note", "journal");

    private record Target(ServerLevel level, Vec3 pos, float yaw, float pitch) {
    }

    private StoryCommands() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("story")
                .then(Commands.literal("status").executes(StoryCommands::status))
                .then(Commands.literal("tp").then(Commands.argument("place", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(PLACES, builder))
                        .executes(StoryCommands::tp)))
                .then(Commands.literal("ring").executes(StoryCommands::ring))
                .then(Commands.literal("altar").then(Commands.literal("fill").executes(StoryCommands::altarFill)))
                .then(Commands.literal("give").then(Commands.argument("what", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(GIVES, builder))
                        .executes(StoryCommands::give)))
                .then(Commands.literal("portal").executes(StoryCommands::portal))
                .then(Commands.literal("boss").executes(StoryCommands::boss)
                        .then(Commands.literal("phase").then(Commands.argument("n", IntegerArgumentType.integer(2, 3))
                                .executes(ctx -> bossPhase(ctx, IntegerArgumentType.getInteger(ctx, "n")))))
                        .then(Commands.literal("kill").executes(StoryCommands::bossKill)))
                .then(Commands.literal("collapse").executes(StoryCommands::collapse))
                .then(Commands.literal("end").executes(StoryCommands::end))
                .then(Commands.literal("credits").executes(StoryCommands::credits))
                .then(Commands.literal("twist")
                        .then(Commands.literal("clear").executes(ctx -> twist(ctx, null)))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> twist(ctx, EntityArgument.getPlayer(ctx, "player")))))
                .then(Commands.literal("reset").executes(StoryCommands::reset));
    }

    @Nullable
    private static StoryData ready(CommandContext<CommandSourceStack> ctx) {
        StoryData data = StoryData.get(ctx.getSource().getServer());
        if (!data.setupDone || data.cabin == null) {
            ctx.getSource().sendFailure(Component.translatable("copieconforme.story.not_ready"));
            return null;
        }
        return data;
    }

    private static int ok(CommandContext<CommandSourceStack> ctx, String key, Object... args) {
        ctx.getSource().sendSuccess(() -> Component.translatable(key, args), false);
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> ctx) {
        StoryData d = ready(ctx);
        if (d == null) {
            return 0;
        }
        BlockPos c = Places.cabinCenter(d.cabin);
        ctx.getSource().sendSuccess(() -> Component.translatable("copieconforme.story.places", xz(c), xz(d.village),
                Component.translatable(d.hamlet ? "copieconforme.story.hamlet" : "copieconforme.story.real_village"), xz(d.mine)), false);
        ctx.getSource().sendSuccess(() -> Component.translatable("copieconforme.story.flags", yes(d.cabinVisited), yes(d.cabinTaken),
                yes(d.villageInfected), yes(d.villageRevealed), yes(d.villageTaken), yes(d.mineTaken), yes(d.finale),
                Director.phase(ctx.getSource().getServer())), false);
        ctx.getSource().sendSuccess(() -> Component.translatable("copieconforme.story.flags3", yes(d.portalOpen), yes(d.bossDefeated),
                yes(d.collapsing()), yes(d.ended), d.twistName.isEmpty() ? "-" : d.twistName), false);
        return 1;
    }

    // ------------------------------------------------------------------ téléportation
    private static int tp(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        StoryData d = ready(ctx);
        if (d == null) {
            return 0;
        }
        String place = StringArgumentType.getString(ctx, "place");
        Target t = target(ctx.getSource().getServer(), d, place);
        if (t == null) {
            ctx.getSource().sendFailure(Component.translatable("copieconforme.story.unknown_place", place));
            return 0;
        }
        player.teleportTo(t.level(), t.pos().x, t.pos().y, t.pos().z, t.yaw(), t.pitch());
        return ok(ctx, "copieconforme.story.tp", place);
    }

    @Nullable
    private static Target target(MinecraftServer server, StoryData d, String place) {
        ServerLevel level = server.overworld();
        ServerLevel copie = Finale.copie(server);
        BlockPos c = d.cabin;
        BlockPos m = d.mine;
        BlockPos spawn = level.getSharedSpawnPos();
        int depth = Places.MINE_DEPTH;
        return switch (place) {
            case "cabin" -> surface(level, c.offset(4, 0, 13), 180.0F, 0.0F);
            case "cabin_inside" -> at(level, c.offset(4, 0, 4), 180.0F, 20.0F);
            case "cellar" -> at(level, c.offset(4, -5, 5), 180.0F, 15.0F);
            case "imprint_cabin" -> at(level, c.offset(4, -5, 1), 180.0F, 0.0F);
            case "village" -> d.village == null ? null : surface(level, d.village.offset(8, 0, 8), 135.0F, 8.0F);
            case "bell" -> d.bell == null ? null : bell(level, d.bell);
            case "mine" -> m == null ? null : surface(level, m.offset(0, 0, 6), 180.0F, 10.0F);
            case "mine_chamber" -> m == null ? null : at(level, m.offset(0, -depth, Places.TUNNEL + 1), 0.0F, 2.0F);
            case "imprint_mine" -> m == null ? null : at(level, m.offset(0, -depth, Places.TUNNEL + 3), 0.0F, 25.0F);
            case "portal" -> surface(level, Places.portal(c).offset(2, 0, 7), 180.0F, -8.0F);
            case "copie" -> copie == null ? null : at(copie, Places.portal(c).offset(2, 0, 2), 90.0F, 5.0F);
            case "copie_inside" -> copie == null ? null : at(copie, c.offset(4, 0, 4), 180.0F, 20.0F);
            case "arena" -> copie == null ? null : surface(copie, spawn.offset(0, 0, 16), 180.0F, 5.0F);
            case "copie_edge" -> copie == null ? null : edge(copie, d);
            case "collapse_view" -> copie == null ? null
                    : surface(copie, (d.collapseCenter != null ? d.collapseCenter : spawn).offset(0, 0, 34), 180.0F, 25.0F);
            default -> null;
        };
    }

    private static Target at(ServerLevel level, BlockPos pos, float yaw, float pitch) {
        return new Target(level, Vec3.atBottomCenterOf(pos), yaw, pitch);
    }

    private static Target surface(ServerLevel level, BlockPos pos, float yaw, float pitch) {
        level.getChunkAt(pos);
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos.getX(), pos.getZ());
        return new Target(level, new Vec3(pos.getX() + 0.5, y, pos.getZ() + 0.5), yaw, pitch);
    }

    /** Là où la Copie n'est « pas finie » : on regarde vers le gris, puis le vide. */
    private static Target edge(ServerLevel copie, StoryData d) {
        BlockPos center = Places.cabinCenter(d.cabin);
        double bestScore = -1;
        BlockPos best = center.offset(CopieChunkGenerator.COPY_RADIUS + 30, 0, 0);
        float bestYaw = -90.0F;
        for (int i = 0; i < 16; i++) {
            double a = i * Math.PI / 8;
            BlockPos p = center.offset((int) (Math.cos(a) * (CopieChunkGenerator.COPY_RADIUS + 30)), 0, (int) (Math.sin(a) * (CopieChunkGenerator.COPY_RADIUS + 30)));
            double score = CopieChunkGenerator.distance(p.getX(), p.getZ());
            if (score > bestScore) {
                bestScore = score;
                best = p;
                bestYaw = (float) Math.toDegrees(a) - 90.0F;
            }
        }
        return surface(copie, best, bestYaw, 10.0F);
    }

    /** Sur l'Empreinte du village si elle est tombée, sinon juste à côté de la cloche. */
    private static Target bell(ServerLevel level, BlockPos bell) {
        level.getChunkAt(bell);
        List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, new AABB(bell).inflate(12),
                e -> e.getItem().getItem() instanceof ImprintItem im && im.getKind() == ImprintItem.Kind.VILLAGE);
        if (!items.isEmpty()) {
            return new Target(level, items.get(0).position(), 0.0F, 30.0F);
        }
        for (int r = 1; r <= 4; r++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        BlockPos p = bell.offset(dx, dy, dz);
                        if (SpawnFinder.standable(level, p)) {
                            return at(level, p, 0.0F, 20.0F);
                        }
                    }
                }
            }
        }
        return surface(level, bell.offset(2, 0, 0), 0.0F, 20.0F);
    }

    // ------------------------------------------------------------------ étape 2
    private static int ring(CommandContext<CommandSourceStack> ctx) {
        StoryData d = ready(ctx);
        if (d == null) {
            return 0;
        }
        Story.revealVillage(ctx.getSource().getServer().overworld(), ctx.getSource().getPlayer());
        return ok(ctx, "copieconforme.story.ring");
    }

    private static int altarFill(CommandContext<CommandSourceStack> ctx) {
        StoryData d = ready(ctx);
        if (d == null) {
            return 0;
        }
        ServerLevel level = ctx.getSource().getServer().overworld();
        BlockPos altar = Places.altar(d.cabin);
        level.setBlock(altar, ModBlocks.ALTAR.get().defaultBlockState()
                .setValue(AltarBlock.CABIN, true).setValue(AltarBlock.VILLAGE, true).setValue(AltarBlock.MINE, true), 3);
        Story.onAltarComplete(level, altar);
        return ok(ctx, "copieconforme.story.altar");
    }

    private static int give(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        StoryData d = ready(ctx);
        if (d == null) {
            return 0;
        }
        String what = StringArgumentType.getString(ctx, "what");
        List<ItemStack> stacks = switch (what) {
            case "cabin" -> List.of(new ItemStack(ModItems.IMPRINT_CABIN.get()));
            case "village" -> List.of(new ItemStack(ModItems.IMPRINT_VILLAGE.get()));
            case "mine" -> List.of(new ItemStack(ModItems.IMPRINT_MINE.get()));
            case "all" -> List.of(new ItemStack(ModItems.IMPRINT_CABIN.get()), new ItemStack(ModItems.IMPRINT_VILLAGE.get()),
                    new ItemStack(ModItems.IMPRINT_MINE.get()));
            case "note" -> List.of(StoryBooks.note(d.cabin));
            case "journal" -> List.of(StoryBooks.journal(d.village != null ? d.village : d.cabin, d.mine != null ? d.mine : d.cabin));
            default -> List.of();
        };
        if (stacks.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("copieconforme.story.unknown_place", what));
            return 0;
        }
        for (ItemStack stack : stacks) {
            if (!player.getInventory().add(stack)) {
                player.drop(stack, false);
            }
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("copieconforme.story.give", what), false);
        return stacks.size();
    }

    // ------------------------------------------------------------------ étape 3
    private static int portal(CommandContext<CommandSourceStack> ctx) {
        StoryData d = ready(ctx);
        if (d == null) {
            return 0;
        }
        if (!Finale.openPortal(ctx.getSource().getServer().overworld(), ctx.getSource().getPlayer())) {
            ctx.getSource().sendFailure(Component.translatable("copieconforme.story.portal_fail"));
            return 0;
        }
        return ok(ctx, "copieconforme.story.portal");
    }

    private static int boss(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        StoryData d = ready(ctx);
        ServerLevel copie = Finale.copie(ctx.getSource().getServer());
        if (d == null || copie == null) {
            return 0;
        }
        ImitatorBoss boss = Finale.spawnBoss(copie, ctx.getSource().getServer().overworld().getSharedSpawnPos(), player);
        return boss == null ? 0 : ok(ctx, "copieconforme.story.boss");
    }

    private static int bossPhase(CommandContext<CommandSourceStack> ctx, int phase) {
        ServerLevel copie = Finale.copie(ctx.getSource().getServer());
        ImitatorBoss boss = copie == null ? null : Finale.boss(copie);
        if (boss == null) {
            ctx.getSource().sendFailure(Component.translatable("copieconforme.story.no_boss"));
            return 0;
        }
        boss.forcePhase(phase);
        return ok(ctx, "copieconforme.story.boss");
    }

    private static int bossKill(CommandContext<CommandSourceStack> ctx) {
        ServerLevel copie = Finale.copie(ctx.getSource().getServer());
        ImitatorBoss boss = copie == null ? null : Finale.boss(copie);
        if (boss == null) {
            ctx.getSource().sendFailure(Component.translatable("copieconforme.story.no_boss"));
            return 0;
        }
        boss.startDeath();
        return ok(ctx, "copieconforme.story.boss");
    }

    private static int collapse(CommandContext<CommandSourceStack> ctx) {
        ServerLevel copie = Finale.copie(ctx.getSource().getServer());
        if (ready(ctx) == null || copie == null) {
            return 0;
        }
        Finale.onBossDefeated(copie, ctx.getSource().getServer().overworld().getSharedSpawnPos());
        return ok(ctx, "copieconforme.story.collapse");
    }

    private static int end(CommandContext<CommandSourceStack> ctx) {
        if (ready(ctx) == null) {
            return 0;
        }
        Finale.startEnding(ctx.getSource().getServer());
        return ok(ctx, "copieconforme.story.end");
    }

    private static int credits(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        StoryData d = StoryData.get(ctx.getSource().getServer());
        List<String> names = new ArrayList<>(d.participants.values());
        if (names.isEmpty()) {
            names.add(player.getGameProfile().getName());
        }
        ModNetwork.scare(player, "credits", 0, 0.0F, String.join(", ", names));
        return 1;
    }

    private static int twist(CommandContext<CommandSourceStack> ctx, @Nullable ServerPlayer target) {
        Finale.setTwist(ctx.getSource().getServer(), target);
        return ok(ctx, "copieconforme.story.twist", target == null ? "-" : target.getGameProfile().getName());
    }

    private static int reset(CommandContext<CommandSourceStack> ctx) {
        StoryData d = ready(ctx);
        if (d == null) {
            return 0;
        }
        MinecraftServer server = ctx.getSource().getServer();
        ServerLevel level = server.overworld();
        d.cabinVisited = false;
        d.cabinTaken = false;
        d.villageInfected = false;
        d.villageRevealed = false;
        d.villageTaken = false;
        d.mineTaken = false;
        d.finale = false;
        d.minPhase = -1;
        d.notesGiven.clear();
        if (d.hamlet) {
            d.hamletVillagers = false;
        }
        d.portalOpen = false;
        d.bossDefeated = false;
        d.collapseStart = -1L;
        d.collapseCenter = null;
        d.ended = false;
        d.participants.clear();
        level.setBlock(Places.altar(d.cabin), ModBlocks.ALTAR.get().defaultBlockState(), 3);
        BlockPos portal = Places.portal(d.cabin);
        ServerLevel copie = Finale.copie(server);
        for (ServerLevel l : copie == null ? List.of(level) : List.of(level, copie)) {
            for (BlockPos p : Places.portalFrame(portal)) {
                if (l.getBlockState(p).is(Blocks.CRYING_OBSIDIAN)) {
                    l.setBlock(p, Blocks.AIR.defaultBlockState(), 3);
                }
            }
            for (int x = 1; x <= 2; x++) {
                for (int y = 1; y <= 3; y++) {
                    if (l.getBlockState(portal.offset(x, y, 0)).getBlock() instanceof CopyPortalBlock) {
                        l.setBlock(portal.offset(x, y, 0), Blocks.AIR.defaultBlockState(), 3);
                    }
                }
            }
        }
        d.setDirty();
        Story.reset();
        Finale.reset();
        Finale.setTwist(server, null);
        return ok(ctx, "copieconforme.story.reset");
    }

    private static String xz(@Nullable BlockPos p) {
        return p == null ? "?" : p.getX() + " / " + p.getZ();
    }

    private static String yes(boolean b) {
        return b ? "✔" : "✘";
    }
}
