package fr.copieconforme;

import net.neoforged.neoforge.common.ModConfigSpec;
import org.apache.commons.lang3.tuple.Pair;

/** Options du mod. COMMON = règles de la partie (décidées par l'hôte), CLIENT = ce que chaque joueur voit. */
public final class CCConfig {
    public static final Common COMMON;
    public static final ModConfigSpec COMMON_SPEC;
    public static final Client CLIENT;
    public static final ModConfigSpec CLIENT_SPEC;

    static {
        Pair<Common, ModConfigSpec> common = new ModConfigSpec.Builder().configure(Common::new);
        COMMON = common.getLeft();
        COMMON_SPEC = common.getRight();
        Pair<Client, ModConfigSpec> client = new ModConfigSpec.Builder().configure(Client::new);
        CLIENT = client.getLeft();
        CLIENT_SPEC = client.getRight();
    }

    private CCConfig() {
    }

    public static final class Common {
        public final ModConfigSpec.DoubleValue intensity;
        public final ModConfigSpec.DoubleValue rhythm;
        public final ModConfigSpec.IntValue firstSignMinutes;
        public final ModConfigSpec.IntValue phase1Day;
        public final ModConfigSpec.IntValue phase2Day;
        public final ModConfigSpec.IntValue phase3Day;
        public final ModConfigSpec.BooleanValue fourthWall;
        public final ModConfigSpec.BooleanValue voiceMimic;
        public final ModConfigSpec.BooleanValue jumpscares;
        public final ModConfigSpec.BooleanValue torchSnuffing;
        public final ModConfigSpec.BooleanValue heldLights;
        public final ModConfigSpec.BooleanValue hauntCreative;

        Common(ModConfigSpec.Builder b) {
            b.comment("Comment la hantise se déroule / How the haunting unfolds").push("haunting");
            intensity = b.comment("Fréquence des frayeurs (1 = normal, 2 = deux fois plus souvent, 0.5 = deux fois moins)")
                    .defineInRange("intensity", 1.0, 0.1, 5.0);
            rhythm = b.comment("Vitesse de la montée de la peur (1 = normal, 0.5 = deux fois plus rapide, 2 = deux fois plus lente)")
                    .defineInRange("rhythm", 1.0, 0.1, 5.0);
            firstSignMinutes = b.comment("Minutes de jeu avant le premier signe")
                    .defineInRange("firstSignMinutes", 5, 0, 120);
            phase1Day = b.comment("Jour où l'Imitateur commence à copier les animaux")
                    .defineInRange("phase1Day", 2, 1, 30);
            phase2Day = b.comment("Jour où il commence à copier les joueurs")
                    .defineInRange("phase2Day", 3, 1, 30);
            phase3Day = b.comment("Jour où la traque commence")
                    .defineInRange("phase3Day", 4, 1, 30);
            b.pop();

            b.comment("Ce que le mod a le droit de faire / What the mod may do").push("rules");
            fourthWall = b.comment("Briser le 4e mur : faux messages, faux joueur qui rejoint, titre de la fenêtre, fausse déconnexion")
                    .define("fourthWall", true);
            voiceMimic = b.comment("Avec Simple Voice Chat : l'Imitateur garde des bouts de vos voix en mémoire (jamais sur le disque) et les rejoue")
                    .define("voiceMimic", true);
            jumpscares = b.comment("Jumpscares (rares) quand l'Imitateur vous attrape ou se révèle juste derrière vous")
                    .define("jumpscares", true);
            torchSnuffing = b.comment("Pendant la traque, l'Imitateur peut éteindre des torches (elles tombent par terre)")
                    .define("torchSnuffing", true);
            heldLights = b.comment("Une torche ou une lanterne tenue en main éclaire autour de vous (désactivez si vous avez un mod de lumières dynamiques)")
                    .define("heldLights", true);
            hauntCreative = b.comment("Hanter aussi les joueurs en mode créatif (pratique pour filmer)")
                    .define("hauntCreative", false);
            b.pop();
        }
    }

    public enum DarknessMode { VANILLA, DARK, TOTAL }

    public static final class Client {
        public final ModConfigSpec.EnumValue<DarknessMode> darkness;
        public final ModConfigSpec.BooleanValue allowFourthWall;
        public final ModConfigSpec.BooleanValue screenEffects;

        Client(ModConfigSpec.Builder b) {
            b.push("visuals");
            darkness = b.comment("Obscurité la nuit et sous terre : VANILLA (normale), DARK (sombre), TOTAL (noir total)")
                    .defineEnum("darkness", DarknessMode.TOTAL);
            screenEffects = b.comment("Effets d'écran : tremblements, flash, vignette de peur, jumpscares")
                    .define("screenEffects", true);
            allowFourthWall = b.comment("Accepter les effets du 4e mur sur mon écran (titre de fenêtre, fausse déconnexion, faux succès)")
                    .define("allowFourthWall", true);
            b.pop();
        }
    }
}
