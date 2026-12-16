package fr.copieconforme.haunt;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Toutes les scènes. minPhase = phase à partir de laquelle le directeur peut la choisir seul,
 * weight = poids du tirage (0 = jamais choisie automatiquement), cooldown = délai (ticks) avant de la rejouer.
 */
public enum SceneType {
    // Phase 0 : des signes
    STARE("stare", 0, 3, 2400),
    MINING_ECHO("mining", 0, 3, 3600),
    FOOTSTEPS("footsteps", 0, 2, 3000),
    DOOR("door", 0, 2, 3600),
    DRONE("drone", 0, 2, 4800),
    WHISPER("whisper", 0, 1, 4800),
    /** Un « Leo » vous fait signe de le suivre vers sa cabane (seulement tant qu'on ne l'a pas trouvée). */
    DISPARU("disparu", 0, 3, 4800),
    // Phase 1 : il copie les animaux
    FAILED_COPY("failed_copy", 1, 3, 3600),
    MOB_COPY("mob_copy", 1, 3, 3000),
    KNOCK("knock", 1, 2, 6000),
    // Phase 2 : il copie les joueurs
    FAKE_FRIEND("fake_friend", 2, 3, 3000),
    DOUBLE("double", 2, 2, 4800),
    FAKE_CHAT("fake_chat", 2, 3, 2400),
    LURE("lure", 2, 2, 4800),
    PATH_REPLAY("path", 2, 2, 4800),
    VOICE("voice", 2, 3, 3000),
    FAKE_JOIN("fake_join", 2, 1, 24000),
    TITLE("title", 2, 1, 18000),
    // Phase 3 : la traque
    STALK("stalk", 3, 3, 3600),
    SNUFF("snuff", 3, 2, 4800),
    REVEAL_CLOSE("reveal_close", 3, 1, 9600),
    DISCONNECT("disconnect", 3, 1, 48000),
    HUNT("hunt", 3, 0, 0),
    // Les 12 frayeurs
    TREE("tree", 1, 2, 9600),
    TALL("tall", 1, 2, 7200),
    LEO_DOOR("leo", 1, 2, 9600),
    PUPPET("puppet", 2, 2, 6000),
    INVENTORY("inventory", 2, 2, 18000),
    TV("tv", 2, 1, 14400),
    FAKE_DEATH("fake_death", 2, 1, 36000),
    TRAITOR("traitor", 2, 2, 12000),
    AFFAME("affame", 2, 2, 7200),
    /** Déclenchées par l'endroit (lac gelé, puits), jamais tirées au sort. */
    ICE("ice", 1, 0, 6000),
    WELL("well", 1, 0, 6000),
    // Commandes seulement (tournage, tests)
    SHOWCASE("showcase", 99, 0, 0),
    SHOWCASE_RAW("showcase_raw", 99, 0, 0),
    JUMPSCARE("jumpscare", 99, 0, 0),
    GLITCH("glitch", 99, 0, 0),
    TOAST("toast", 99, 0, 0),
    GRAB("grab", 99, 0, 0),
    SCREENSHOT("screenshot", 99, 0, 0);

    public final String id;
    public final int minPhase;
    public final int weight;
    public final int cooldown;

    SceneType(String id, int minPhase, int weight, int cooldown) {
        this.id = id;
        this.minPhase = minPhase;
        this.weight = weight;
        this.cooldown = cooldown;
    }

    public static Optional<SceneType> byId(String id) {
        return Arrays.stream(values()).filter(t -> t.id.equals(id)).findFirst();
    }

    public static List<String> ids() {
        return Arrays.stream(values()).map(t -> t.id).toList();
    }
}
