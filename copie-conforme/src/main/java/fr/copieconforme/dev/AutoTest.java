package fr.copieconforme.dev;

import fr.copieconforme.CopieConforme;
import fr.copieconforme.client.ClientScares;
import fr.copieconforme.client.Footage;
import fr.copieconforme.client.HauntedScreenshot;
import fr.copieconforme.client.ScreenFx;
import fr.copieconforme.client.TraitorVision;
import fr.copieconforme.entity.FailedCopyEntity;
import fr.copieconforme.entity.ImitatorEntity;
import fr.copieconforme.entity.ScareMob;
import fr.copieconforme.entity.TallEntity;
import fr.copieconforme.entity.TreeMimic;
import fr.copieconforme.haunt.Director;
import fr.copieconforme.registry.ModBlocks;
import fr.copieconforme.story.StoryData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.BookViewScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Test automatique en développement seulement (activé par -Dcopieconforme.autotest=solo|host|join).
 * Crée un monde, déclenche les scènes, prend des captures dans run/screenshots et écrit run/autotest.log.
 */
public final class AutoTest {
    private static final String MODE = System.getProperty("copieconforme.autotest", "");
    private static final String WORLD = "cc_autotest";
    private static final List<Step> STEPS = new ArrayList<>();
    private static boolean worldRequested;
    private static boolean joinedOnce;
    private static int connectAttempts;
    private static int connectCooldown = 60;
    private static int tick = -1;
    @Nullable
    private static PrintWriter log;

    private record Step(int at, String name, @Nullable Predicate<Minecraft> gate, Consumer<Minecraft> action) {
    }

    private AutoTest() {
    }

    public static void init(IEventBus bus) {
        if (MODE.isEmpty()) {
            return;
        }
        bus.addListener(AutoTest::onScreen);
        bus.addListener(AutoTest::onTick);
        CopieConforme.LOGGER.info("[autotest] mode={}", MODE);
    }

    private static void onScreen(ScreenEvent.Init.Post event) {
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        Screen screen = event.getScreen();
        if (screen instanceof AccessibilityOnboardingScreen) {
            mc.options.onboardAccessibility = false;
            mc.options.save();
            mc.tell(() -> mc.setScreen(new TitleScreen()));
        } else if (screen instanceof TitleScreen && !MODE.equals("join") && !worldRequested) {
            worldRequested = true;
            mc.tell(() -> createWorld(mc));
        }
    }

    private static void createWorld(Minecraft mc) {
        try {
            Path dir = mc.gameDirectory.toPath().resolve("saves").resolve(WORLD);
            if (Files.exists(dir)) {
                try (Stream<Path> walk = Files.walk(dir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                }
            }
        } catch (IOException e) {
            CopieConforme.LOGGER.warn("[autotest] impossible de supprimer l'ancien monde", e);
        }
        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        LevelSettings settings = new LevelSettings(WORLD, GameType.SURVIVAL, false, Difficulty.NORMAL, true, rules, WorldDataConfiguration.DEFAULT);
        WorldOptions options = new WorldOptions(20261108L, true, false);
        mc.createWorldOpenFlows().createFreshLevel(WORLD, settings, options,
                registries -> registries.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.NORMAL).value().createWorldDimensions(),
                new TitleScreen());
    }

    private static void onTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (MODE.equals("join") && mc.level == null) {
            if (joinedOnce) {
                log(mc, "join: déconnecté, fin");
                mc.stop();
                return;
            }
            if ((mc.screen instanceof TitleScreen || mc.screen instanceof DisconnectedScreen) && --connectCooldown <= 0) {
                if (connectAttempts++ > 40) {
                    log(mc, "join: abandon");
                    mc.stop();
                    return;
                }
                connectCooldown = 100;
                ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("localhost:25565"),
                        new ServerData("cc", "localhost:25565", ServerData.Type.OTHER), false, null);
            }
            return;
        }
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (mc.screen instanceof ReceivingLevelScreen || mc.screen instanceof LevelLoadingScreen) {
            return;
        }
        if (tick < 0) {
            tick = 0;
            joinedOnce = true;
            openLog(mc);
            switch (MODE) {
                case "host" -> buildHost();
                case "join" -> buildJoin();
                case "story" -> buildStory();
                case "finale" -> buildFinale();
                case "frights" -> buildFrights();
                case "mobs" -> buildMobs();
                case "sanity" -> buildSanity();
                case "boss" -> buildBoss();
                case "survie" -> buildSurvie();
                default -> buildSolo();
            }
        }
        if (!STEPS.isEmpty() && STEPS.get(0).gate() != null) {
            Step gate = STEPS.get(0);
            if (gate.gate().test(mc)) {
                STEPS.remove(0);
                run(mc, gate);
            }
            return;
        }
        tick++;
        while (!STEPS.isEmpty() && STEPS.get(0).gate() == null && STEPS.get(0).at() <= tick) {
            run(mc, STEPS.remove(0));
        }
    }

    private static void run(Minecraft mc, Step step) {
        try {
            step.action().accept(mc);
        } catch (RuntimeException e) {
            log(mc, "ERREUR " + step.name() + " : " + e);
        }
    }

    // ------------------------------------------------------------------ scénarios
    private static void buildSolo() {
        at(10, "réglages", mc -> setup(mc));
        at(70, "jour", mc -> shot(mc, "01_jour"));
        at(80, "nuit", mc -> cmd(mc, "time set 18000"));
        at(130, "nuit noire", mc -> shot(mc, "02_nuit_noir_total"));
        at(135, "torche", mc -> cmd(mc, "item replace entity @s weapon.mainhand with minecraft:torch"));
        at(175, "torche en main", mc -> shot(mc, "03_torche_en_main"));
        at(180, "retour au jour", mc -> {
            cmd(mc, "item replace entity @s weapon.mainhand with minecraft:air");
            cmd(mc, "time set 6000");
        });
        at(190, "vraie forme", mc -> cmd(mc, "copieconforme scene showcase_raw"));
        at(230, "regarder", AutoTest::lookAtNearest);
        at(245, "capture vraie forme", mc -> {
            shot(mc, "04_vraie_forme");
            logEntities(mc, "showcase_raw");
        });
        at(250, "nettoyer", AutoTest::killAll);
        at(260, "vraie forme skin", mc -> cmd(mc, "copieconforme scene showcase"));
        at(300, "regarder", AutoTest::lookAtNearest);
        at(315, "capture skin", mc -> shot(mc, "05_vraie_forme_skin"));
        at(320, "nettoyer", AutoTest::killAll);
        at(330, "double", mc -> cmd(mc, "copieconforme scene double"));
        at(370, "regarder", AutoTest::lookAtNearest);
        at(385, "capture double", mc -> {
            shot(mc, "06_double");
            logEntities(mc, "double");
        });
        at(390, "nettoyer", AutoTest::killAll);
        at(400, "copie animal", mc -> cmd(mc, "copieconforme scene mob_copy"));
        at(440, "regarder", AutoTest::lookAtNearest);
        at(455, "capture copie animal", mc -> {
            shot(mc, "07_copie_animal");
            logEntities(mc, "mob_copy");
        });
        at(460, "nettoyer", AutoTest::killAll);
        at(470, "copies ratées", mc -> {
            cmd(mc, "copieconforme scene failed_copy");
            cmd(mc, "copieconforme scene failed_copy");
            cmd(mc, "copieconforme scene failed_copy");
        });
        at(490, "regarder", AutoTest::lookAtNearest);
        at(505, "capture copies ratées", mc -> {
            shot(mc, "08_copies_ratees");
            logEntities(mc, "failed");
        });
        at(510, "nettoyer", AutoTest::killAll);
        at(515, "interface visible", mc -> mc.options.hideGui = false);
        at(520, "faux messages", mc -> {
            cmd(mc, "copieconforme scene fake_chat");
            cmd(mc, "copieconforme scene fake_join");
        });
        at(540, "capture chat", mc -> shot(mc, "09_faux_messages"));
        at(550, "titre", mc -> cmd(mc, "copieconforme scene title"));
        at(565, "titre lu", mc -> log(mc, "titre de fenêtre = " + ClientScares.lastTitle));
        at(570, "glitch", mc -> cmd(mc, "copieconforme scene glitch"));
        at(574, "capture glitch", mc -> shot(mc, "10_glitch"));
        at(600, "jumpscare", mc -> cmd(mc, "copieconforme scene jumpscare"));
        at(603, "capture jumpscare début", mc -> shot(mc, "11a_jumpscare"));
        at(608, "capture jumpscare milieu", mc -> shot(mc, "11b_jumpscare"));
        at(614, "capture jumpscare fin", mc -> shot(mc, "11c_jumpscare"));
        at(640, "fausse déconnexion", mc -> cmd(mc, "copieconforme scene disconnect"));
        at(660, "capture déconnexion", mc -> {
            shot(mc, "12_fausse_deconnexion");
            log(mc, "écran = " + (mc.screen == null ? "aucun" : mc.screen.getClass().getSimpleName()));
        });
        at(840, "lanterne", mc -> {
            log(mc, "écran après 180 ticks = " + (mc.screen == null ? "aucun (refermé)" : mc.screen.getClass().getSimpleName()));
            cmd(mc, "time set 18000");
            cmd(mc, "item replace entity @s weapon.mainhand with copieconforme:truth_lantern");
        });
        at(860, "allumer", mc -> mc.options.keyUse.setDown(true));
        at(900, "capture lanterne", mc -> {
            shot(mc, "13_lanterne_allumee");
            log(mc, "utilise la lanterne = " + mc.player.isUsingItem());
        });
        at(905, "éteindre", mc -> mc.options.keyUse.setDown(false));
        at(915, "traque", mc -> cmd(mc, "copieconforme scene hunt"));
        at(960, "regarder", AutoTest::lookAtNearest);
        at(970, "capture traque", mc -> {
            shot(mc, "14_traque");
            logEntities(mc, "hunt");
        });
        at(1000, "regarder", AutoTest::lookAtNearest);
        at(1006, "capture traque proche", mc -> {
            shot(mc, "15_traque_proche");
            logEntities(mc, "hunt proche");
        });
        at(1100, "après traque", mc -> {
            logEntities(mc, "après traque");
            log(mc, "vie = " + mc.player.getHealth());
            killAll(mc);
            cmd(mc, "time set 6000");
        });
        at(1120, "pote derrière", mc -> cmd(mc, "copieconforme scene reveal_close"));
        at(1135, "se retourner", AutoTest::lookAtNearest);
        int[] frames = {1137, 1142, 1147, 1152, 1158, 1164, 1170};
        for (int i = 0; i < frames.length; i++) {
            final int n = i;
            at(frames[i], "transformation " + i, mc -> {
                shot(mc, "16_transfo_" + n);
                logEntities(mc, "transformation " + n);
            });
        }
        at(1185, "fin", mc -> {
            log(mc, "FIN DU TEST SOLO");
            closeLog();
            mc.stop();
        });
    }

    /** L'histoire de l'étape 2, d'un bout à l'autre : note, cabane, cave, village, cloche, mine, autel, portail. */
    private static void buildStory() {
        at(10, "réglages", mc -> setup(mc));
        at(30, "départ", mc -> {
            logStory(mc, "départ");
            log(mc, "note dans l'inventaire = " + mc.player.getInventory().hasAnyMatching(s -> s.is(Items.WRITTEN_BOOK)));
            cmd(mc, "copieconforme story give journal");
        });
        at(36, "lire la note", mc -> mc.setScreen(new BookViewScreen(BookViewScreen.BookAccess.fromItem(mc.player.getMainHandItem()))));
        at(44, "capture note", mc -> shot(mc, "s00a_note"));
        at(48, "lire le journal", mc -> {
            ItemStack journal = ItemStack.EMPTY;
            for (int i = 1; i < mc.player.getInventory().getContainerSize(); i++) {
                if (mc.player.getInventory().getItem(i).is(Items.WRITTEN_BOOK)) {
                    journal = mc.player.getInventory().getItem(i);
                }
            }
            BookViewScreen screen = new BookViewScreen(BookViewScreen.BookAccess.fromItem(journal));
            mc.setScreen(screen);
            screen.setPage(6);
        });
        at(56, "capture journal", mc -> shot(mc, "s00b_journal_page7"));
        at(60, "fermer", mc -> mc.setScreen(null));
        at(66, "faux Leo", mc -> {
            mc.options.hideGui = false;
            cmd(mc, "copieconforme scene disparu");
        });
        at(105, "regarder Leo", AutoTest::lookAtNearest);
        at(112, "capture Leo", mc -> {
            shot(mc, "s00c_faux_leo");
            logEntities(mc, "faux Leo");
            mc.options.hideGui = true;
            killAll(mc);
        });
        at(120, "vers la cabane", mc -> cmd(mc, "copieconforme story tp cabin"));
        buildStoryPlaces(80);
    }

    /** Suite du test de l'histoire, décalée de offset ticks. */
    private static void buildStoryPlaces(int o) {
        at(o + 150, "capture cabane", mc -> shot(mc, "s01_cabane"));
        at(o + 160, "intérieur", mc -> {
            cmd(mc, "copieconforme story tp cabin_inside");
            cmd(mc, "item replace entity @s weapon.mainhand with minecraft:lantern");
        });
        at(o + 230, "capture intérieur", mc -> {
            shot(mc, "s02_interieur");
            logStory(mc, "dans la cabane");
        });
        at(o + 240, "cave", mc -> cmd(mc, "copieconforme story tp cellar"));
        at(o + 300, "capture cave", mc -> shot(mc, "s03_cave_autel"));
        at(o + 310, "prendre l'Empreinte", mc -> cmd(mc, "copieconforme story tp imprint_cabin"));
        at(o + 350, "Empreinte de la cabane ?", mc -> logStory(mc, "après la cave"));
        at(o + 360, "village", mc -> cmd(mc, "copieconforme story tp village"));
        at(o + 520, "regarder", mc -> lookAtNearest(mc, e -> e instanceof Villager));
        at(o + 530, "capture village", mc -> {
            shot(mc, "s04_village_copies");
            logStory(mc, "au village");
            log(mc, "villageois proches = " + mc.level.getEntitiesOfClass(Villager.class, mc.player.getBoundingBox().inflate(48)).size());
        });
        at(o + 540, "sonner", mc -> cmd(mc, "copieconforme story ring"));
        at(o + 572, "capture cloche", mc -> shot(mc, "s05_cloche"));
        at(o + 585, "capture dissolution", mc -> shot(mc, "s06_dissolution"));
        at(o + 700, "vers l'Empreinte", mc -> cmd(mc, "copieconforme story tp bell"));
        at(o + 740, "Empreinte du village ?", mc -> logStory(mc, "après la cloche"));
        at(o + 750, "mine", mc -> cmd(mc, "copieconforme story tp mine"));
        at(o + 850, "capture mine", mc -> shot(mc, "s07_mine_entree"));
        at(o + 860, "salle", mc -> cmd(mc, "copieconforme story tp mine_chamber"));
        at(o + 930, "capture salle", mc -> shot(mc, "s08_mine_salle"));
        at(o + 940, "prendre l'Empreinte", mc -> {
            cmd(mc, "item replace entity @s weapon.mainhand with minecraft:torch");
            cmd(mc, "copieconforme story tp imprint_mine");
        });
        at(o + 1010, "capture noir", mc -> shot(mc, "s09_mine_noir"));
        at(o + 1050, "regarder", AutoTest::lookAtNearest);
        at(o + 1058, "capture traque", mc -> {
            shot(mc, "s10_mine_traque");
            logEntities(mc, "traque dans la mine");
            logStory(mc, "après la mine");
        });
        at(o + 1100, "retour à l'autel", mc -> {
            killAll(mc);
            cmd(mc, "copieconforme story tp cellar");
            cmd(mc, "item replace entity @s weapon.mainhand with minecraft:lantern");
        });
        at(o + 1160, "remplir l'autel", mc -> cmd(mc, "copieconforme story altar fill"));
        at(o + 1178, "capture autel", mc -> shot(mc, "s11_autel_allume"));
        at(o + 1240, "portail", mc -> cmd(mc, "copieconforme story tp portal"));
        at(o + 1300, "capture portail en construction", mc -> shot(mc, "s12a_portail"));
        at(o + 1345, "capture portail", mc -> {
            shot(mc, "s12b_portail");
            logStory(mc, "finale");
        });
        at(o + 1400, "regarder", AutoTest::lookAtNearest);
        at(o + 1405, "capture traque finale", mc -> {
            shot(mc, "s13_traque_finale");
            logEntities(mc, "traque finale");
        });
        at(o + 1430, "fin", mc -> {
            log(mc, "FIN DU TEST HISTOIRE");
            closeLog();
            mc.stop();
        });
    }

    /** L'étape 3 : la Lanterne ouvre le portail, la Copie, le combat, l'effondrement, le retour, le générique et le twist. */
    private static void buildFinale() {
        at(10, "réglages", mc -> setup(mc));
        at(30, "cave", mc -> {
            cmd(mc, "gamemode creative");
            cmd(mc, "copieconforme story tp cellar");
        });
        at(50, "autel rempli", mc -> cmd(mc, "copieconforme story altar fill"));
        at(270, "devant le cadre", mc -> {
            cmd(mc, "gamemode survival");
            cmd(mc, "copieconforme story tp portal");
            cmd(mc, "item replace entity @s weapon.mainhand with copieconforme:truth_lantern");
        });
        at(300, "allumer la Lanterne", mc -> mc.options.keyUse.setDown(true));
        at(330, "capture portail qui s'éveille", mc -> shot(mc, "f00_cadre_lanterne"));
        at(420, "éteindre", mc -> {
            mc.options.keyUse.setDown(false);
            logFinale(mc, "après la Lanterne");
        });
        at(560, "capture portail ouvert", mc -> {
            shot(mc, "f01_portail_ouvert");
            logFinale(mc, "portail");
        });
        at(570, "entrer dans le portail", mc -> tpIntoPortal(mc));
        at(700, "capture arrivée", mc -> {
            shot(mc, "f02_arrivee_copie");
            logFinale(mc, "arrivée");
            logEntities(mc, "copies immobiles");
        });
        at(710, "cabane copiée", mc -> {
            cmd(mc, "copieconforme story tp copie_inside");
            cmd(mc, "item replace entity @s weapon.mainhand with minecraft:lantern");
        });
        at(780, "capture cabane miroir", mc -> shot(mc, "f03_cabane_miroir"));
        at(790, "bord de la Copie", mc -> cmd(mc, "copieconforme story tp copie_edge"));
        at(900, "capture pas fini", mc -> shot(mc, "f04_pas_fini_de_copier"));
        at(910, "arène", mc -> cmd(mc, "copieconforme story tp arena"));
        at(990, "regarder", AutoTest::lookAtNearest);
        at(995, "capture arène", mc -> {
            shot(mc, "f05_arene_de_dos");
            logEntities(mc, "arène");
        });
        at(1000, "s'approcher", mc -> cmd(mc, "tp @s ^ ^ ^9"));
        at(1004, "regarder", AutoTest::lookAtNearest);
        at(1016, "capture il se retourne", mc -> shot(mc, "f05b_il_se_retourne"));
        at(1060, "regarder", AutoTest::lookAtNearest);
        at(1066, "capture phase 1", mc -> {
            shot(mc, "f06_boss_phase1");
            logEntities(mc, "phase 1");
        });
        at(1070, "phase 2", mc -> cmd(mc, "copieconforme story boss phase 2"));
        at(1100, "regarder", AutoTest::lookAtNearest);
        at(1104, "capture doubles", mc -> {
            shot(mc, "f07_doubles");
            logEntities(mc, "phase 2");
        });
        at(1110, "phase 3", mc -> cmd(mc, "copieconforme story boss phase 3"));
        at(1150, "regarder", AutoTest::lookAtNearest);
        at(1154, "capture vraie forme", mc -> {
            shot(mc, "f08_vraie_forme");
            logEntities(mc, "phase 3");
        });
        at(1160, "le tuer", mc -> cmd(mc, "copieconforme story boss kill"));
        at(1185, "capture mort", mc -> shot(mc, "f09_mort"));
        at(1240, "reculer", mc -> cmd(mc, "copieconforme story tp collapse_view"));
        at(1400, "capture effondrement", mc -> {
            shot(mc, "f10_effondrement");
            logFinale(mc, "effondrement");
        });
        at(1410, "retour au portail", mc -> {
            cmd(mc, "copieconforme story tp copie");
            tpIntoPortal(mc);
        });
        at(1500, "capture retour", mc -> {
            shot(mc, "f11_retour_aube");
            logFinale(mc, "retour");
        });
        at(1580, "capture générique", mc -> {
            shot(mc, "f12_generique");
            log(mc, "écran = " + (mc.screen == null ? "aucun" : mc.screen.getClass().getSimpleName()));
        });
        at(1800, "capture générique 2", mc -> shot(mc, "f12b_generique"));
        at(1820, "fermer le générique", mc -> {
            mc.setScreen(null);
            mc.options.hideGui = false;
            if (mc.player != null) {
                mc.player.connection.sendChat("c'est moi");
            }
        });
        at(1860, "capture twist", mc -> {
            shot(mc, "f13_twist");
            logFinale(mc, "twist");
            if (mc.player != null && mc.getConnection() != null) {
                net.minecraft.client.multiplayer.PlayerInfo info = mc.getConnection().getPlayerInfo(mc.player.getUUID());
                log(mc, "nom affiché = " + mc.player.getDisplayName().getString() + ", liste des joueurs = "
                        + (info == null || info.getTabListDisplayName() == null ? "(aucun)" : info.getTabListDisplayName().getString()));
            }
        });
        at(1890, "fin", mc -> {
            log(mc, "FIN DU TEST FINALE");
            closeLog();
            mc.stop();
        });
    }

    private static void tpIntoPortal(Minecraft mc) {
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }
        StoryData d = StoryData.get(server);
        if (d.cabin == null) {
            return;
        }
        net.minecraft.core.BlockPos portal = fr.copieconforme.story.Places.portal(d.cabin);
        cmd(mc, "tp @s " + (portal.getX() + 2.0) + " " + (portal.getY() + 1) + " " + (portal.getZ() + 0.5) + " 180 0");
    }

    private static void logFinale(Minecraft mc, String label) {
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) {
            return;
        }
        StoryData d = StoryData.get(server);
        log(mc, label + " -> portail " + d.portalOpen + ", boss vaincu " + d.bossDefeated + ", effondrement " + d.collapsing()
                + ", fin " + d.ended + ", twist " + d.twistName + ", participants " + d.participants.values()
                + " | dimension " + mc.player.level().dimension().location() + " " + mc.player.blockPosition()
                + ", vie " + mc.player.getHealth() + ", phase " + Director.phase(server));
    }

    private static void logStory(Minecraft mc, String label) {
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }
        StoryData d = StoryData.get(server);
        log(mc, label + " -> cabane " + d.cabin + ", village " + d.village + (d.hamlet ? " (hameau)" : " (vrai)") + " cloche " + d.bell
                + ", mine " + d.mine + " | visitée " + d.cabinVisited + ", E.cabane " + d.cabinTaken + ", infecté " + d.villageInfected
                + ", cloche " + d.villageRevealed + ", E.village " + d.villageTaken + ", E.mine " + d.mineTaken + ", finale " + d.finale
                + ", phase " + Director.phase(server) + " | position " + mc.player.blockPosition());
    }

    /** Les 12 frayeurs, une par une, dans une arène construite dans le ciel (arbre, lac gelé, puits, cabane). */
    private static void buildFrights() {
        at(10, "réglages", mc -> setup(mc));
        // Le Grand Mince, au bord du brouillard (terrain naturel)
        at(40, "grand mince 1", mc -> cmd(mc, "copieconforme scene tall"));
        at(52, "le regarder", mc -> lookAtNearest(mc, e -> e instanceof TallEntity));
        at(55, "capture grand mince", mc -> {
            shot(mc, "g01_grand_mince_loin");
            logEntities(mc, "grand mince 1");
        });
        at(85, "a-t-il disparu", mc -> logEntities(mc, "grand mince 1 après regard"));
        at(100, "grand mince 2", mc -> {
            cmd(mc, "kill @e[type=copieconforme:tall]");
            cmd(mc, "copieconforme scene tall");
        });
        at(112, "le regarder", mc -> lookAtNearest(mc, e -> e instanceof TallEntity));
        at(140, "a-t-il disparu", mc -> logEntities(mc, "grand mince 2 après regard"));
        // L'arène
        at(160, "arène", mc -> {
            cmd(mc, "fill -24 119 -24 24 119 24 minecraft:grass_block");
            cmd(mc, "fill -24 120 -24 24 134 24 minecraft:air");
            cmd(mc, "fill -24 118 -24 24 118 24 minecraft:dirt");
            cmd(mc, "tp @s 0 120 -6 0 0");
        });
        at(175, "cabane", mc -> {
            cmd(mc, "fill 12 120 12 16 123 16 minecraft:oak_planks");
            cmd(mc, "fill 13 120 13 15 123 15 minecraft:air");
            cmd(mc, "fill 11 124 11 17 124 17 minecraft:oak_slab");
            cmd(mc, "setblock 14 120 12 minecraft:oak_door[half=lower,facing=south,hinge=left,open=false]");
            cmd(mc, "setblock 14 121 12 minecraft:oak_door[half=upper,facing=south,hinge=left,open=false]");
            cmd(mc, "setblock 16 121 14 minecraft:glass_pane");
            cmd(mc, "setblock 14 123 14 minecraft:lantern[hanging=true]");
        });
        at(185, "lac gelé et puits", mc -> {
            cmd(mc, "fill -18 114 -6 -10 118 2 minecraft:stone");
            cmd(mc, "fill -18 115 -6 -10 118 2 minecraft:water");
            cmd(mc, "fill -18 119 -6 -10 119 2 minecraft:ice");
            cmd(mc, "fill -6 112 12 -3 120 15 minecraft:cobblestone");
            cmd(mc, "fill -5 113 13 -4 119 14 minecraft:water");
            cmd(mc, "fill -5 120 13 -4 120 14 minecraft:air");
        });
        // 1. L'Arbre qui sourit
        at(200, "un vrai chêne", mc -> cmd(mc, "place feature minecraft:oak 0 120 8"));
        at(230, "l'arbre qui sourit", mc -> cmd(mc, "copieconforme scene tree"));
        at(250, "capture arbre caché", mc -> {
            lookAt(mc, 0.5, 123.0, 8.5);
            shot(mc, "t01_arbre_normal");
            logEntities(mc, "arbre caché");
        });
        at(270, "s'approcher", mc -> cmd(mc, "tp @s 0.5 120 4.6 0 -4"));
        int[] tree = {284, 298, 312, 330, 345, 360, 372, 384, 396, 408, 420, 432};
        for (int i = 0; i < tree.length; i++) {
            final int n = i;
            at(tree[i], "arbre " + i, mc -> {
                shot(mc, String.format("t%02d_arbre", n + 2));
                logEntities(mc, "arbre " + n);
                log(mc, "joueur y=" + String.format("%.2f", mc.player.getY()) + " vie=" + mc.player.getHealth());
            });
        }
        at(470, "nettoyer l'arbre", mc -> {
            logEntities(mc, "arbre fin");
            cmd(mc, "kill @e[type=copieconforme:tree_mimic]");
            cmd(mc, "effect give @s minecraft:instant_health 1 5 true");
        });
        // 2. La Marionnette
        at(490, "marionnette", mc -> {
            cmd(mc, "tp @s 0 120 -10 0 0");
            log(mc, "yaw avant = " + (int) mc.player.getYRot());
        });
        at(500, "elle est derrière", mc -> cmd(mc, "copieconforme scene puppet"));
        int[] puppet = {520, 545, 570, 595, 620, 650};
        for (int i = 0; i < puppet.length; i++) {
            final int n = i;
            at(puppet[i], "marionnette " + i, mc -> {
                shot(mc, "m0" + n + "_marionnette");
                log(mc, "marionnette " + n + " : yaw=" + (int) mc.player.getYRot() + " pitch=" + (int) mc.player.getXRot());
                logEntities(mc, "marionnette " + n);
            });
        }
        // 3. La prise au visage
        at(720, "prise au visage", mc -> {
            cmd(mc, "kill @e[type=copieconforme:imitator]");
            cmd(mc, "tp @s 0 120 -10 0 0");
        });
        at(730, "il attrape", mc -> cmd(mc, "copieconforme scene grab"));
        int[] grab = {738, 750, 762, 772, 781, 790};
        for (int i = 0; i < grab.length; i++) {
            final int n = i;
            at(grab[i], "prise " + i, mc -> {
                shot(mc, "p0" + n + "_prise");
                log(mc, "prise " + n + " : y=" + String.format("%.2f", mc.player.getY()) + " pitch=" + (int) mc.player.getXRot() + " vie=" + mc.player.getHealth());
            });
        }
        // 4. La chose sous la glace
        at(840, "lac gelé", mc -> {
            cmd(mc, "kill @e[type=copieconforme:imitator]");
            cmd(mc, "effect give @s minecraft:instant_health 1 5 true");
            cmd(mc, "tp @s -14 120 -2 0 70");
        });
        at(850, "sous la glace", mc -> cmd(mc, "copieconforme scene ice"));
        int[] ice = {880, 900, 935, 975, 1000, 1016, 1030, 1050, 1070};
        for (int i = 0; i < ice.length; i++) {
            final int n = i;
            at(ice[i], "glace " + i, mc -> {
                if (n == 0) {
                    lookAtNearest(mc);
                }
                shot(mc, "i0" + n + "_glace");
                logEntities(mc, "glace " + n);
                log(mc, "glace " + n + " : y=" + String.format("%.2f", mc.player.getY()) + " air=" + mc.player.getAirSupply());
            });
        }
        // 5. Le puits qui regarde
        at(1120, "puits", mc -> {
            cmd(mc, "kill @e[type=copieconforme:imitator]");
            cmd(mc, "effect give @s minecraft:instant_health 1 5 true");
            cmd(mc, "tp @s -5.2 121 14 0 0");
        });
        at(1130, "regarder au fond", mc -> {
            lookAt(mc, -4.0, 118.0, 14.0);
            cmd(mc, "copieconforme scene well");
        });
        at(1140, "fixer le visage", mc -> lookAtNearest(mc));
        int[] well = {1145, 1175, 1200, 1212, 1222, 1232, 1245};
        for (int i = 0; i < well.length; i++) {
            final int n = i;
            at(well[i], "puits " + i, mc -> {
                if (n < 3) {
                    lookAtNearest(mc);
                }
                shot(mc, "w0" + n + "_puits");
                logEntities(mc, "puits " + n);
            });
        }
        // 6. L'inventaire vivant
        at(1300, "inventaire", mc -> {
            cmd(mc, "kill @e[type=copieconforme:imitator]");
            cmd(mc, "effect give @s minecraft:instant_health 1 5 true");
            cmd(mc, "tp @s 0 120 -10 0 0");
            cmd(mc, "give @s minecraft:oak_log 12");
            cmd(mc, "give @s minecraft:torch 20");
            cmd(mc, "copieconforme scene inventory");
        });
        at(1312, "ouvrir l'inventaire", mc -> mc.setScreen(new InventoryScreen(mc.player)));
        int[] inv = {1320, 1338, 1345, 1355, 1365, 1378, 1386, 1391};
        for (int i = 0; i < inv.length; i++) {
            final int n = i;
            at(inv[i], "inventaire " + i, mc -> {
                shot(mc, "v0" + n + "_inventaire");
                log(mc, "inventaire " + n + " : écran=" + (mc.screen == null ? "aucun" : mc.screen.getClass().getSimpleName()));
            });
        }
        at(1410, "après l'inventaire", mc -> log(mc, "écran après = " + (mc.screen == null ? "aucun" : mc.screen.getClass().getSimpleName())));
        // 7. La capture hantée
        at(1440, "capture hantée", mc -> cmd(mc, "copieconforme scene screenshot"));
        at(1450, "prendre la photo", mc -> shot(mc, "h01_capture_hantee"));
        at(1456, "résultat", mc -> log(mc, "capture hantée 1 = " + HauntedScreenshot.lastResult));
        at(1460, "encore", mc -> cmd(mc, "copieconforme scene screenshot"));
        at(1470, "prendre la photo", mc -> shot(mc, "h02_capture_hantee"));
        at(1476, "résultat", mc -> log(mc, "capture hantée 2 = " + HauntedScreenshot.lastResult));
        // 9. Leo frappe à la porte
        at(1640, "nuit dans la cabane", mc -> {
            cmd(mc, "time set 18000");
            cmd(mc, "tp @s 14.5 120 14.5 180 0");
        });
        at(1650, "Leo", mc -> {
            cmd(mc, "copieconforme scene leo");
            logEntities(mc, "Leo arrive");
        });
        at(1780, "Leo supplie", mc -> logEntities(mc, "Leo supplie"));
        at(1800, "ouvrir la porte", mc -> openDoor(mc, 14, 120, 12));
        int[] leo = {1803, 1815, 1828, 1840, 1852, 1866, 1880};
        for (int i = 0; i < leo.length; i++) {
            final int n = i;
            at(leo[i], "porte " + i, mc -> {
                if (n == 3) {
                    lookAtNearest(mc);
                }
                shot(mc, "l0" + n + "_leo");
                logEntities(mc, "porte " + n);
            });
        }
        // 10. Le Grand Mince à la fenêtre (troisième fois)
        at(1960, "fenêtre", mc -> {
            cmd(mc, "kill @e[type=copieconforme:imitator]");
            cmd(mc, "effect give @s minecraft:instant_health 1 5 true");
            cmd(mc, "tp @s 14.5 120 14.5 -90 0");
        });
        at(1970, "grand mince 3", mc -> {
            cmd(mc, "copieconforme scene tall");
            logEntities(mc, "grand mince fenêtre");
        });
        at(1990, "capture fenêtre", mc -> {
            lookAt(mc, 16.5, 121.5, 14.5);
            shot(mc, "g02_grand_mince_fenetre");
        });
        at(2010, "capture fenêtre 2", mc -> {
            shot(mc, "g03_grand_mince_fenetre");
            logEntities(mc, "grand mince fenêtre après");
        });
        // 11. La vidéo trouvée
        at(2060, "télé", mc -> {
            cmd(mc, "time set 6000");
            cmd(mc, "tp @s 0 120 -10 0 0");
            log(mc, "images enregistrées = " + Footage.frameCount());
        });
        at(2070, "la télé apparaît", mc -> cmd(mc, "copieconforme scene tv"));
        int[] tv = {2082, 2125, 2200, 2300, 2420, 2500, 2560, 2600};
        for (int i = 0; i < tv.length; i++) {
            final int n = i;
            at(tv[i], "télé " + i, mc -> {
                lookAtBlock(mc, b -> b.is(ModBlocks.OLD_TV.get()));
                shot(mc, "x0" + n + "_tele");
            });
        }
        // 12. L'Affamé surgit du noir
        at(2610, "nuit noire", mc -> {
            cmd(mc, "kill @e[type=copieconforme:old_tv]");
            cmd(mc, "time set 18000");
            cmd(mc, "tp @s 0 120 -10 0 0");
        });
        at(2620, "l'Affamé", mc -> cmd(mc, "copieconforme scene affame"));
        int[] starved = {2635, 2650, 2665, 2680, 2695, 2710, 2725, 2740};
        for (int i = 0; i < starved.length; i++) {
            final int n = i;
            at(starved[i], "affamé " + i, mc -> {
                if (n < 4) {
                    lookAtNearest(mc);
                }
                shot(mc, "a0" + n + "_affame");
                logEntities(mc, "affamé " + n);
                log(mc, "affamé " + n + " : y=" + String.format("%.2f", mc.player.getY()) + " vie=" + mc.player.getHealth());
            });
        }
        // 13. Le traître (en solo, on vérifie seulement que l'effet se lance)
        at(2760, "traître", mc -> {
            killAll(mc);
            cmd(mc, "time set 6000");
            cmd(mc, "copieconforme scene traitor");
        });
        at(2770, "traître actif", mc -> log(mc, "vision du traître = " + TraitorVision.active()));
        // 8. La fausse mort
        at(2800, "avant la mort", mc -> {
            cmd(mc, "tp @s 0 120 -10 20 0");
        });
        at(2810, "capture avant", mc -> shot(mc, "d01_avant"));
        at(2815, "fausse mort", mc -> cmd(mc, "copieconforme scene fake_death"));
        at(2845, "capture écran de mort", mc -> {
            shot(mc, "d02_fausse_mort");
            log(mc, "écran = " + (mc.screen == null ? "aucun" : mc.screen.getClass().getSimpleName()) + ", vie=" + mc.player.getHealth());
        });
        at(2860, "réapparaître", mc -> {
            if (mc.screen != null) {
                mc.screen.mouseClicked(mc.screen.width / 2.0, mc.screen.height / 4.0 + 82, 0);
            }
        });
        at(2870, "capture miroir", mc -> {
            shot(mc, "d03_monde_miroir");
            log(mc, "écran = " + (mc.screen == null ? "aucun" : mc.screen.getClass().getSimpleName()) + ", miroir=" + ScreenFx.mirrored());
        });
        at(2900, "fin", mc -> {
            log(mc, "FIN DU TEST DES FRAYEURS");
            closeLog();
            mc.stop();
        });
    }

    private static void lookAt(Minecraft mc, double x, double y, double z) {
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        double dx = x - player.getX();
        double dz = z - player.getZ();
        double dy = y - player.getEyeY();
        float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        float pitch = (float) -(Mth.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * Mth.RAD_TO_DEG);
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = yaw;
        player.xRotO = pitch;
        player.setYHeadRot(yaw);
    }

    private static void lookAtBlock(Minecraft mc, Predicate<net.minecraft.world.level.block.state.BlockState> match) {
        if (mc.player == null || mc.level == null) {
            return;
        }
        BlockPos c = mc.player.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-7, -3, -7), c.offset(7, 3, 7))) {
            if (match.test(mc.level.getBlockState(p))) {
                lookAt(mc, p.getX() + 0.5, p.getY() + 0.55, p.getZ() + 0.5);
                return;
            }
        }
        log(mc, "regarder : aucun bloc trouvé");
    }

    /** Ouvre une porte comme le ferait un joueur (côté serveur). */
    private static void openDoor(Minecraft mc, int x, int y, int z) {
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) {
            return;
        }
        server.execute(() -> {
            net.minecraft.server.level.ServerLevel level = server.overworld();
            BlockPos pos = new BlockPos(x, y, z);
            net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock door) {
                door.setOpen(null, level, state, pos, true);
            }
        });
    }

    /** La vitrine des monstres : chacun, de face et de trois-quarts, dans chacune de ses animations. */
    private static void buildMobs() {
        at(10, "réglages", mc -> setup(mc));
        at(30, "vitrine", mc -> {
            cmd(mc, "fill -12 150 -12 12 150 12 minecraft:smooth_stone");
            cmd(mc, "fill -12 151 -12 12 160 12 minecraft:air");
            cmd(mc, "tp @s 0.5 151 -3.6 0 -6");
        });
        String[] mobs = {"noyee", "gele", "marionnettiste", "disparu", "affame", "creux"};
        int[] anims = {5, 4, 5, 5, 4, 4};
        int t = 60;
        for (int m = 0; m < mobs.length; m++) {
            final String mob = mobs[m];
            final int mi = m;
            at(t, "montrer " + mob, mc -> showMob(mc, mob, 0, 180.0F));
            t += 30;
            at(t, mob + " trois-quarts", mc -> shot(mc, "z" + mi + "_" + mob + "_0_trois_quarts"));
            for (int a = 0; a < anims[m]; a++) {
                final int ai = a;
                at(t + 2, mob + " anim " + a, mc -> showMob(mc, mob, ai, 180.0F));
                t += 34;
                at(t, mob + " capture " + a, mc -> shot(mc, "z" + mi + "_" + mob + "_" + ai));
            }
            t += 6;
            at(t, "retirer " + mob, mc -> cmd(mc, "kill @e[type=copieconforme:" + mob + "]"));
            t += 10;
        }
        at(t + 10, "fin", mc -> {
            log(mc, "FIN DE LA VITRINE");
            closeLog();
            mc.stop();
        });
    }

    /** Pose (ou repose) le monstre de la vitrine devant la caméra, dans l'animation voulue. */
    private static void showMob(Minecraft mc, String name, int anim, float yaw) {
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) {
            return;
        }
        server.execute(() -> {
            net.minecraft.server.level.ServerLevel level = server.overworld();
            net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(-3, 148, -3, 3, 158, 3);
            ScareMob mob = level.getEntitiesOfClass(ScareMob.class, box).stream().findFirst().orElse(null);
            if (mob == null) {
                net.minecraft.world.entity.EntityType<?> type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                        .get(fr.copieconforme.CopieConforme.id(name));
                if (!(type.create(level) instanceof ScareMob created)) {
                    return;
                }
                mob = created;
                // De trois-quarts pour la première image, puis de face.
                float first = yaw - 35.0F;
                mob.moveTo(0.5, 151, 0.5, first, 0.0F);
                mob.setYHeadRot(first);
                mob.setYBodyRot(first);
                if (mob instanceof fr.copieconforme.entity.GeleEntity gele) {
                    gele.setFlat(false);
                }
                if (mob instanceof fr.copieconforme.entity.DisparuEntity disparu) {
                    disparu.forceReveal();
                }
                mob.setDisplay(anim);
                level.addFreshEntity(mob);
                return;
            }
            mob.setYRot(yaw);
            mob.setYHeadRot(yaw);
            mob.setYBodyRot(yaw);
            mob.setDisplay(anim);
        });
    }

    /** La jauge de santé mentale à différents niveaux. */
    private static void buildSanity() {
        at(10, "réglages", mc -> setup(mc));
        at(20, "interface", mc -> mc.options.hideGui = false);
        int[] values = {100, 60, 35, 10};
        for (int i = 0; i < values.length; i++) {
            final int v = values[i];
            at(40 + i * 80, "santé " + v, mc -> cmd(mc, "copieconforme sanity @s " + v));
            at(100 + i * 80, "capture " + v, mc -> shot(mc, "s_sante_" + v));
        }
        at(440, "fin", mc -> {
            log(mc, "FIN SANTÉ");
            closeLog();
            mc.stop();
        });
    }

    /** Les trois boss : arène, apparition, attaques, mort, retour. */
    private static void buildBoss() {
        at(10, "réglages", mc -> setup(mc));
        String[] bosses = {"mere", "roi", "marionnettiste"};
        String[] types = {"mere", "roi_arbre", "marionnettiste_geant"};
        int t = 40;
        for (int b = 0; b < 3; b++) {
            final String boss = bosses[b];
            final String type = types[b];
            final int bi = b;
            at(t, "boss " + boss, mc -> {
                cmd(mc, "copieconforme sanity @s 100");
                cmd(mc, "copieconforme boss " + boss);
            });
            for (int i = 0; i < 8; i++) {
                final int n = i;
                at(t + 40 + i * 45, boss + " " + i, mc -> {
                    lookAtNearest(mc, e -> e instanceof fr.copieconforme.boss.HorrorBoss);
                    shot(mc, "b" + bi + "_" + boss + "_" + n);
                    log(mc, boss + " " + n + " : y=" + String.format("%.1f", mc.player.getY()) + " vie=" + mc.player.getHealth());
                });
                if (i == 3) {
                    at(t + 40 + i * 45 + 5, boss + " phase 3", mc -> cmd(mc, "damage @e[type=copieconforme:" + type + ",limit=1] 230 minecraft:arrow"));
                }
            }
            at(t + 420, boss + " meurt", mc -> cmd(mc, "kill @e[type=copieconforme:" + type + "]"));
            at(t + 450, boss + " mort", mc -> shot(mc, "b" + bi + "_" + boss + "_mort"));
            at(t + 640, boss + " retour", mc -> log(mc, boss + " retour : y=" + String.format("%.1f", mc.player.getY())));
            t += 660;
        }
        at(t + 20, "fin", mc -> {
            log(mc, "FIN BOSS");
            closeLog();
            mc.stop();
        });
    }

    private static net.minecraft.server.level.ServerPlayer sp(Minecraft mc) {
        return mc.getSingleplayerServer().getPlayerList().getPlayer(mc.player.getUUID());
    }

    private static int count(Minecraft mc, net.minecraft.world.item.Item item) {
        return sp(mc).getInventory().countItem(item);
    }

    /** Tout en survie, sans commande de boss : recettes connues, invocation par l'objet, butin, tisane. */
    private static void buildSurvie() {
        at(10, "réglages", mc -> {
            setup(mc);
            cmd(mc, "gamemode survival");
            cmd(mc, "clear @s");
        });
        at(40, "recettes", mc -> {
            StringBuilder b = new StringBuilder("recettes connues :");
            for (String r : new String[]{"mother_eye", "rotten_acorn", "puppet_cross", "calm_tea", "truth_lantern"}) {
                b.append(' ').append(r).append('=').append(sp(mc).getRecipeBook().contains(
                        net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("copieconforme", r)));
            }
            log(mc, b.toString());
            cmd(mc, "give @s copieconforme:mother_eye");
            cmd(mc, "give @s copieconforme:rotten_acorn");
        });
        at(60, "en plein jour", mc -> {
            mc.player.getInventory().selected = 0;
            mc.gameMode.useItem(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND);
        });
        at(70, "refus", mc -> {
            log(mc, "jour : oeil restant=" + count(mc, fr.copieconforme.registry.ModItems.MOTHER_EYE.get()) + " y=" + String.format("%.1f", mc.player.getY()));
            shot(mc, "s0_refus_jour");
            cmd(mc, "time set 18000");
        });
        at(90, "la nuit", mc -> mc.gameMode.useItem(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND));
        at(160, "arène", mc -> {
            log(mc, "nuit : oeil restant=" + count(mc, fr.copieconforme.registry.ModItems.MOTHER_EYE.get()) + " y=" + String.format("%.1f", mc.player.getY()));
            lookAtNearest(mc, e -> e instanceof fr.copieconforme.boss.HorrorBoss);
            shot(mc, "s1_mere_invoquee");
            mc.player.getInventory().selected = 1;
            mc.gameMode.useItem(mc.player, net.minecraft.world.InteractionHand.MAIN_HAND);
        });
        at(170, "second boss refusé", mc -> log(mc, "pendant le combat : gland restant=" + count(mc, fr.copieconforme.registry.ModItems.ROTTEN_ACORN.get())));
        at(200, "tuer", mc -> cmd(mc, "kill @e[type=copieconforme:mere]"));
        at(290, "butin", mc -> {
            log(mc, "butin : diamants=" + count(mc, net.minecraft.world.item.Items.DIAMOND) + " totem=" + count(mc, net.minecraft.world.item.Items.TOTEM_OF_UNDYING)
                    + " tisanes=" + count(mc, fr.copieconforme.registry.ModItems.CALM_TEA.get()) + " sante=" + fr.copieconforme.haunt.Sanity.get(sp(mc)));
            shot(mc, "s2_butin");
        });
        at(420, "retour", mc -> log(mc, "retour : y=" + String.format("%.1f", mc.player.getY())));
        at(430, "boire", mc -> {
            fr.copieconforme.haunt.Sanity.set(sp(mc), 20.0F);
            int slot = mc.player.getInventory().findSlotMatchingItem(new net.minecraft.world.item.ItemStack(fr.copieconforme.registry.ModItems.CALM_TEA.get()));
            mc.player.getInventory().selected = Math.max(0, Math.min(8, slot));
            log(mc, "tisane slot=" + slot);
            net.minecraft.client.KeyMapping.set(mc.options.keyUse.getKey(), true);
        });
        at(480, "bu", mc -> {
            net.minecraft.client.KeyMapping.set(mc.options.keyUse.getKey(), false);
            log(mc, "après tisane : sante=" + fr.copieconforme.haunt.Sanity.get(sp(mc)) + " bols=" + count(mc, net.minecraft.world.item.Items.BOWL));
            shot(mc, "s3_tisane");
        });
        at(500, "fin", mc -> {
            log(mc, "FIN SURVIE");
            closeLog();
            mc.stop();
        });
    }

    private static void buildHost() {
        at(10, "réglages", mc -> setup(mc));
        at(20, "ouvrir en LAN", mc -> {
            IntegratedServer server = mc.getSingleplayerServer();
            if (server != null) {
                server.setUsesAuthentication(false);
                log(mc, "LAN ouvert = " + server.publishServer(GameType.SURVIVAL, true, 25565));
            }
        });
        gate("attendre Dev2", mc -> mc.getConnection() != null && mc.getConnection().getOnlinePlayers().size() >= 2,
                mc -> log(mc, "Dev2 a rejoint"));
        at(60, "rapprocher", mc -> cmd(mc, "tp Dev2 ~3 ~ ~"));
        at(80, "faux pote", mc -> cmd(mc, "copieconforme scene fake_friend Dev"));
        at(120, "regarder", AutoTest::lookAtNearest);
        at(135, "capture faux pote", mc -> {
            shot(mc, "mp_01_faux_pote");
            logEntities(mc, "fake_friend (hôte)");
        });
        at(140, "nettoyer", AutoTest::killAll);
        at(150, "faux chat", mc -> cmd(mc, "copieconforme scene fake_chat Dev"));
        at(165, "capture chat", mc -> shot(mc, "mp_02_faux_chat"));
        at(175, "vraie forme du pote", mc -> cmd(mc, "copieconforme scene showcase Dev"));
        at(215, "regarder", AutoTest::lookAtNearest);
        at(230, "capture", mc -> shot(mc, "mp_03_vraie_forme_pote"));
        at(240, "nettoyer", AutoTest::killAll);
        at(250, "double pour Dev2", mc -> cmd(mc, "copieconforme scene double Dev2"));
        at(300, "visible par l'hôte ?", mc -> logEntities(mc, "double de Dev2 vu par l'hôte (doit être 0)"));
        at(330, "traître", mc -> {
            killAll(mc);
            cmd(mc, "copieconforme scene traitor Dev");
        });
        at(345, "regarder Dev2", mc -> lookAtNearest(mc, e -> e instanceof net.minecraft.world.entity.player.Player p && p != mc.player));
        at(352, "capture traître", mc -> {
            shot(mc, "mp_06_traitre");
            log(mc, "vision du traître = " + TraitorVision.active());
        });
        at(440, "fin", mc -> {
            log(mc, "FIN DU TEST HÔTE");
            closeLog();
            mc.stop();
        });
    }

    private static void buildJoin() {
        at(20, "arrivée", mc -> log(mc, "Dev2 connecté"));
        at(270, "vue de Dev2", mc -> {
            logEntities(mc, "vu par Dev2");
            shot(mc, "mp_04_vue_dev2");
        });
        at(330, "double", AutoTest::lookAtNearest);
        at(345, "capture double", mc -> {
            shot(mc, "mp_05_double_dev2");
            logEntities(mc, "double vu par Dev2 (doit être 1)");
        });
        at(600, "fin", mc -> {
            log(mc, "FIN DU TEST DEV2");
            closeLog();
            mc.stop();
        });
    }

    private static void setup(Minecraft mc) {
        cmd(mc, "gamerule sendCommandFeedback false");
        if ("solo".equals(MODE) || "story".equals(MODE) || "finale".equals(MODE) || "frights".equals(MODE) || "mobs".equals(MODE)) {
            mc.options.hideGui = true;
        }
        cmd(mc, "gamerule doMobSpawning false");
        cmd(mc, "effect give @s minecraft:resistance infinite 4 true");
        cmd(mc, "effect give @s minecraft:saturation infinite 0 true");
        cmd(mc, "copieconforme pause");
        if (!"story".equals(MODE) && !"finale".equals(MODE)) {
            cmd(mc, "copieconforme phase 2");
        }
        cmd(mc, "time set 6000");
        cmd(mc, "weather clear");
        if (mc.player != null) {
            mc.player.setXRot(5.0F);
        }
    }

    // ------------------------------------------------------------------ outils
    private static void at(int when, String name, Consumer<Minecraft> action) {
        STEPS.add(new Step(when, name, null, action));
    }

    private static void gate(String name, Predicate<Minecraft> condition, Consumer<Minecraft> action) {
        STEPS.add(new Step(0, name, condition, action));
    }

    private static void cmd(Minecraft mc, String command) {
        if (mc.player != null) {
            mc.player.connection.sendCommand(command);
        }
    }

    private static void killAll(Minecraft mc) {
        cmd(mc, "kill @e[type=copieconforme:imitator]");
        cmd(mc, "kill @e[type=copieconforme:failed_cow]");
        cmd(mc, "kill @e[type=copieconforme:failed_pig]");
        cmd(mc, "kill @e[type=copieconforme:failed_villager]");
        for (String mob : new String[]{"noyee", "gele", "marionnettiste", "disparu", "affame", "creux", "tall", "tree_mimic"}) {
            cmd(mc, "kill @e[type=copieconforme:" + mob + "]");
        }
    }

    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, "cc_" + name + ".png", mc.getMainRenderTarget(), message -> log(mc, "capture " + name));
    }

    private static void lookAtNearest(Minecraft mc) {
        lookAtNearest(mc, e -> e instanceof ImitatorEntity || e instanceof FailedCopyEntity || e instanceof ScareMob);
    }

    private static void lookAtNearest(Minecraft mc, Predicate<Entity> filter) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            return;
        }
        Entity best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (filter.test(e)) {
                double d = e.distanceToSqr(player);
                if (d < bestDist) {
                    bestDist = d;
                    best = e;
                }
            }
        }
        if (best == null) {
            log(mc, "regarder : rien à regarder");
            return;
        }
        double dx = best.getX() - player.getX();
        double dz = best.getZ() - player.getZ();
        double aim = best instanceof ImitatorEntity im && im.getForm() == ImitatorEntity.Form.TRUE ? 2.4 : best.getBbHeight() * 0.6;
        double dy = best.getY() + aim - player.getEyeY();
        float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
        float pitch = (float) -(Mth.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * Mth.RAD_TO_DEG);
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = yaw;
        player.xRotO = pitch;
        player.setYHeadRot(yaw);
    }

    private static void logEntities(Minecraft mc, String label) {
        if (mc.player == null || mc.level == null) {
            return;
        }
        List<String> seen = new ArrayList<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof ImitatorEntity im) {
                String extra = switch (im.getForm()) {
                    case MOB -> String.valueOf(im.getMobType());
                    case PLAYER -> im.getCopyName();
                    case TRUE -> im.usesCopiedSkin() ? "skin " + im.getCopyName() : "peau grise";
                };
                seen.add("Imitateur " + im.getForm() + " (" + extra + ") à " + (int) im.distanceTo(mc.player) + " blocs, anim " + im.getAnim()
                        + String.format(", y=%.1f", im.getY()));
            } else if (e instanceof ScareMob mob) {
                seen.add(mob.getType().getDescriptionId().replace("entity.copieconforme.", "") + " (anim " + mob.getAnim() + ") à "
                        + (int) mob.distanceTo(mc.player) + " blocs" + String.format(", y=%.1f", mob.getY()));
            } else if (e instanceof TreeMimic tree) {
                seen.add("Arbre (état " + tree.getState() + ") à " + (int) tree.distanceTo(mc.player) + " blocs");
            } else if (e instanceof TallEntity tall) {
                seen.add("Grand Mince" + (tall.isLeaning() ? " (fenêtre)" : "") + " à " + (int) tall.distanceTo(mc.player) + " blocs");
            } else if (e instanceof FailedCopyEntity f) {
                seen.add(f.getType().getDescriptionId() + " à " + (int) f.distanceTo(mc.player) + " blocs");
            }
        }
        log(mc, label + " -> " + seen.size() + " : " + seen);
    }

    private static void openLog(Minecraft mc) {
        try {
            log = new PrintWriter(Files.newBufferedWriter(mc.gameDirectory.toPath().resolve("autotest.log"), StandardCharsets.UTF_8));
        } catch (IOException e) {
            CopieConforme.LOGGER.warn("[autotest] journal impossible", e);
        }
        log(mc, "autotest " + MODE + " démarré");
    }

    private static void log(Minecraft mc, String line) {
        CopieConforme.LOGGER.info("[autotest] {}", line);
        if (log != null) {
            log.println("[" + tick + "] " + line);
            log.flush();
        }
    }

    private static void closeLog() {
        if (log != null) {
            log.close();
            log = null;
        }
    }
}
