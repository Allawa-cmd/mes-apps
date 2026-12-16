package fr.copieconforme.haunt;

import fr.copieconforme.command.CCCommands;
import fr.copieconforme.story.Finale;
import fr.copieconforme.story.Story;
import fr.copieconforme.story.TwistNames;
import fr.copieconforme.voice.Voice;
import fr.copieconforme.world.ModDimensions;
import net.neoforged.neoforge.event.PlayLevelSoundEvent;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Branche le mod sur les événements du jeu (côté serveur). */
public final class GameEvents {
    private GameEvents() {
    }

    public static void register(IEventBus bus) {
        bus.addListener(GameEvents::onServerTick);
        bus.addListener(GameEvents::onLogin);
        bus.addListener(GameEvents::onLogout);
        bus.addListener(GameEvents::onChangeDimension);
        bus.addListener(GameEvents::onDeath);
        bus.addListener(GameEvents::onChat);
        bus.addListener(GameEvents::onBreak);
        bus.addListener(GameEvents::onRightClickBlock);
        bus.addListener(GameEvents::onEntityInteract);
        bus.addListener(GameEvents::onCommands);
        bus.addListener(GameEvents::onStarted);
        bus.addListener(GameEvents::onStopping);
        bus.addListener(Finale::onEntityJoin);
        bus.addListener(Finale::onFinalizeSpawn);
        bus.addListener(TwistNames::onNameFormat);
        bus.addListener(TwistNames::onTabListName);
        bus.addListener(GameEvents::onSound);
        bus.addListener(Sanity::onEat);
        bus.addListener(GameEvents::onRespawn);
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        Director.tick(event.getServer());
        Story.tick(event.getServer());
        Finale.tick(event.getServer());
    }

    private static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            Director.memory(player).sentPhase = -99;
            Sanity.sync(player);
            fr.copieconforme.item.BossSummonItem.teachRecipes(player);
            Story.onLogin(player);
            Finale.onLogin(player);
        }
    }

    private static void onSound(PlayLevelSoundEvent.AtPosition event) {
        if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
            TwistNames.onSound(event, level.getServer());
        }
    }

    private static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            Sanity.set(player, Math.max(60.0F, Sanity.get(player)));
            Sanity.sync(player);
        }
    }

    private static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            HeldLights.remove(player.getServer(), Director.memory(player));
        }
    }

    private static void onChangeDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            HeldLights.remove(player.getServer(), Director.memory(player));
            if (event.getTo() == ModDimensions.LA_COPIE) {
                Finale.onEnterCopie(player);
            }
        }
    }

    private static void onDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            HeldLights.remove(player.getServer(), Director.memory(player));
            Director.onPlayerDeath(player);
        }
    }

    private static void onChat(ServerChatEvent event) {
        Director.memory(event.getPlayer()).recordChat(event.getRawText());
    }

    private static void onBreak(BlockEvent.BreakEvent event) {
        if (event.getPlayer() instanceof ServerPlayer player) {
            Director.memory(player).recordBreak(player.getServer().getTickCount());
            Story.onBreak(player, event.getPos());
        }
    }

    private static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        Story.onRightClickBlock(event);
    }

    private static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        Story.onEntityInteract(event);
    }

    private static void onCommands(RegisterCommandsEvent event) {
        CCCommands.register(event.getDispatcher());
    }

    private static void onStarted(ServerStartedEvent event) {
        HeldLights.cleanupLeftovers(event.getServer());
        Story.setup(event.getServer());
        Finale.onServerStarted(event.getServer());
    }

    private static void onStopping(ServerStoppingEvent event) {
        fr.copieconforme.boss.BossArena.closeAll(event.getServer());
        for (ServerPlayer player : event.getServer().getPlayerList().getPlayers()) {
            HeldLights.remove(event.getServer(), Director.memory(player));
        }
        Director.reset();
        Story.reset();
        Finale.reset();
        TwistNames.set(null, "");
        Voice.clear();
    }
}
