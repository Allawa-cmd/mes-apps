package fr.copieconforme.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import fr.copieconforme.haunt.Director;
import fr.copieconforme.haunt.HauntingData;
import fr.copieconforme.haunt.SceneType;
import fr.copieconforme.haunt.Scenes;
import fr.copieconforme.story.StoryCommands;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * /copieconforme (alias /copie) — réservé à l'hôte ou aux opérateurs, invisible pour les autres joueurs.
 * scene &lt;type&gt; [joueurs] : déclenche une scène (pratique pour filmer)
 * phase [0-3|auto], pause, resume, reset, status
 */
public final class CCCommands {
    private CCCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralCommandNode<CommandSourceStack> root = dispatcher.register(Commands.literal("copieconforme")
                .requires(CCCommands::allowed)
                .then(Commands.literal("scene")
                        .then(Commands.argument("type", StringArgumentType.word())
                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(SceneType.ids(), builder))
                                .executes(ctx -> scene(ctx, List.of(ctx.getSource().getPlayerOrException())))
                                .then(Commands.argument("targets", EntityArgument.players())
                                        .executes(ctx -> scene(ctx, EntityArgument.getPlayers(ctx, "targets"))))))
                .then(Commands.literal("phase")
                        .executes(CCCommands::status)
                        .then(Commands.literal("auto").executes(ctx -> setPhase(ctx, -1)))
                        .then(Commands.argument("value", IntegerArgumentType.integer(0, 3))
                                .executes(ctx -> setPhase(ctx, IntegerArgumentType.getInteger(ctx, "value")))))
                .then(Commands.literal("pause").executes(ctx -> pause(ctx, true)))
                .then(Commands.literal("resume").executes(ctx -> pause(ctx, false)))
                .then(Commands.literal("reset").executes(CCCommands::reset))
                .then(Commands.literal("status").executes(CCCommands::status))
                .then(Commands.literal("boss")
                        .then(Commands.literal("mere").executes(ctx -> boss(ctx, "mere")))
                        .then(Commands.literal("roi").executes(ctx -> boss(ctx, "roi")))
                        .then(Commands.literal("marionnettiste").executes(ctx -> boss(ctx, "marionnettiste"))))
                .then(Commands.literal("sanity")
                        .then(Commands.argument("targets", EntityArgument.players())
                                .executes(ctx -> {
                                    for (ServerPlayer p : EntityArgument.getPlayers(ctx, "targets")) {
                                        float v = fr.copieconforme.haunt.Sanity.get(p);
                                        ctx.getSource().sendSuccess(() -> Component.literal(p.getGameProfile().getName() + " : " + Math.round(v) + " / 100"), false);
                                    }
                                    return 1;
                                })
                                .then(Commands.argument("value", IntegerArgumentType.integer(0, 100))
                                        .executes(ctx -> {
                                            int v = IntegerArgumentType.getInteger(ctx, "value");
                                            for (ServerPlayer p : EntityArgument.getPlayers(ctx, "targets")) {
                                                fr.copieconforme.haunt.Sanity.set(p, v);
                                                fr.copieconforme.haunt.Sanity.sync(p);
                                            }
                                            return 1;
                                        }))))
                .then(StoryCommands.node()));
        dispatcher.register(Commands.literal("copie").requires(CCCommands::allowed).redirect(root));
    }

    private static boolean allowed(CommandSourceStack source) {
        if (source.hasPermission(2)) {
            return true;
        }
        return source.getEntity() instanceof ServerPlayer player && source.getServer().isSingleplayerOwner(player.getGameProfile());
    }

    private static int scene(CommandContext<CommandSourceStack> ctx, Collection<ServerPlayer> targets) {
        String id = StringArgumentType.getString(ctx, "type");
        Optional<SceneType> type = SceneType.byId(id);
        if (type.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("copieconforme.command.unknown_scene", id));
            return 0;
        }
        int ok = 0;
        for (ServerPlayer player : targets) {
            if (Scenes.run(type.get(), player, true)) {
                ok++;
            }
        }
        int done = ok;
        if (done > 0) {
            ctx.getSource().sendSuccess(() -> Component.translatable("copieconforme.command.scene_ok", id, done), false);
        } else {
            ctx.getSource().sendFailure(Component.translatable("copieconforme.command.scene_fail", id));
        }
        return done;
    }

    /** Ouvre l'arène d'un boss au-dessus du joueur (dans le ciel) et l'y fait apparaître. */
    private static int boss(CommandContext<CommandSourceStack> ctx, String which) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        if (fr.copieconforme.boss.BossArena.summon(player, which) == null) {
            ctx.getSource().sendFailure(net.minecraft.network.chat.Component.translatable("item.copieconforme.boss_summon.sky"));
            return 0;
        }
        return 1;
    }

    private static int setPhase(CommandContext<CommandSourceStack> ctx, int phase) {
        HauntingData data = HauntingData.get(ctx.getSource().getServer());
        data.forcedPhase = phase;
        data.setDirty();
        ctx.getSource().sendSuccess(() -> phase < 0
                ? Component.translatable("copieconforme.command.phase_auto", Director.phase(ctx.getSource().getServer()))
                : Component.translatable("copieconforme.command.phase_set", phase), false);
        return 1;
    }

    private static int pause(CommandContext<CommandSourceStack> ctx, boolean paused) {
        HauntingData data = HauntingData.get(ctx.getSource().getServer());
        data.paused = paused;
        data.setDirty();
        ctx.getSource().sendSuccess(() -> Component.translatable(paused ? "copieconforme.command.paused" : "copieconforme.command.resumed"), false);
        return 1;
    }

    private static int reset(CommandContext<CommandSourceStack> ctx) {
        HauntingData data = HauntingData.get(ctx.getSource().getServer());
        data.startGameTime = -1;
        data.forcedPhase = -1;
        data.paused = false;
        data.perfectCopies.clear();
        data.setDirty();
        Director.reset();
        ctx.getSource().sendSuccess(() -> Component.translatable("copieconforme.command.reset"), false);
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> ctx) {
        HauntingData data = HauntingData.get(ctx.getSource().getServer());
        int phase = Director.phase(ctx.getSource().getServer());
        ctx.getSource().sendSuccess(() -> Component.translatable("copieconforme.command.status", phase,
                data.forcedPhase >= 0 ? "forcée" : "auto", data.paused ? "oui" : "non", data.perfectCopies.size()), false);
        return phase;
    }
}
