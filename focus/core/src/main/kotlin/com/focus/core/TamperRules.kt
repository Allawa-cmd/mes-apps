package com.focus.core

import java.text.Normalizer

/**
 * Verrou moyen : reconnait, a partir des textes d'une fenetre, les pages qui servent a couper Focus
 * (desinstaller, forcer l'arret, retirer l'administrateur, couper la lecture d'ecran ou le VPN, mode sans echec,
 * reinitialisation). La lecture d'ecran referme alors la page. Marche sans "proprietaire de l'appareil", donc sans
 * retirer les comptes du telephone.
 *
 * Tout est fait pour ne rien couter quand on n'est pas dans ces pages : seuls quelques paquets sont regardes
 * (voir [watches]), et la decision ne lit que des textes deja recuperes.
 */
object TamperRules {

    enum class Reason(val label: String, val dialog: Boolean) {
        UNINSTALL("désinstallation de Focus", dialog = true),
        APP_PAGE("page de Focus dans les réglages", dialog = false),
        ADMIN("administrateur de l'appareil", dialog = false),
        ACCESSIBILITY("lecture de l'écran", dialog = false),
        VPN("VPN de Focus", dialog = false),
        VPN_DIALOG("VPN de Focus", dialog = true),
        RESET("réinitialisation", dialog = false),
        SAFE_MODE("mode sans échec", dialog = true),
    }

    /** Un element de la fenetre : texte affiche, description (boutons a icone), identifiant. */
    class Node(val text: String?, val desc: String? = null, val viewId: String? = null)

    const val FOCUS_PACKAGE = "com.focus.guard"
    private const val LABEL = "focus"

    val SETTINGS = setOf(
        "com.android.settings", "com.samsung.android.settings", "com.samsung.accessibility",
        "com.google.android.settings", "com.samsung.android.lool",
    )
    val INSTALLERS = setOf(
        "com.google.android.packageinstaller", "com.android.packageinstaller", "com.samsung.android.packageinstaller",
    )
    const val VPN_DIALOGS = "com.android.vpndialogs"
    val POWER_MENU = setOf("com.android.systemui", "com.samsung.android.globalactions")

    /** Seuls ces paquets sont regardes : partout ailleurs, le verrou ne coute rien. */
    fun watches(pkg: String): Boolean = pkg in SETTINGS || pkg in INSTALLERS || pkg == VPN_DIALOGS || pkg in POWER_MENU

    /**
     * Debuts des textes de description que Focus declare au systeme (strings.xml) : la page de la lecture d'ecran
     * et celle de l'administrateur les affichent, quelle que soit la langue du telephone.
     */
    private val OWN_DESCRIPTIONS = listOf(
        "focus analyse l'ecran pour masquer",
        "empeche la desinstallation et le contournement de focus",
    )
    private const val ADMIN_DESCRIPTION = "empeche la desinstallation et le contournement de focus"

    /** Boutons d'une page d'appli qui coupent Focus (debut du texte, sans accents ni majuscules). */
    private val DANGER_BUTTONS = listOf(
        "desinstaller", "uninstall", "forcer l'arret", "force stop", "desactiver", "deactivate", "disable",
        "effacer les donnees", "effacer le stockage", "vider le stockage", "clear data", "clear storage",
        "restreinte", "restricted", "mettre en veille", "put to sleep",
    )

    private val UNINSTALL_WORDS = listOf("desinstall", "uninstall", "supprimer", "delete")
    private val DISCONNECT_WORDS = listOf("deconnecter", "disconnect", "oublier", "forget")
    private val RESET_WORDS = listOf(
        "reinitialiser toutes les donnees", "reinitialisation des donnees d'usine", "reinitialiser le telephone",
        "factory data reset", "erase all data", "reset phone", "effacer toutes les donnees",
    )
    private val SAFE_MODE_WORDS = listOf("mode sans echec", "safe mode")
    private val ADMIN_WORDS = listOf("device admin", "administration de l'appareil", "administrateur de l'appareil")
    private val SLEEP_WORDS = listOf("veille", "sleep")

    /** `t` commence par le mot (ou groupe de mots) `w` : "disable" vaut pour "disable app", pas pour "disabled". */
    private fun startsWithWord(t: String, w: String): Boolean =
        t.startsWith(w) && (t.length == w.length || !t[w.length].isLetterOrDigit())

    /** Minuscules, sans accents, apostrophes et espaces uniformes. */
    fun normalize(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        val lower = s.lowercase().replace('’', '\'').replace(' ', ' ')
        val stripped = Normalizer.normalize(lower, Normalizer.Form.NFD).replace(MARKS, "")
        return stripped.replace(SPACES, " ").trim()
    }

    private val MARKS = Regex("\\p{Mn}+")
    private val SPACES = Regex("\\s+")
    private val FOCUS_WORD = Regex("(^|[^a-z0-9])focus([^a-z0-9]|$)")

    /**
     * Que faire de cette fenetre ? null : rien. `focusVpnPrepared` : le VPN de Focus est deja autorise
     * (sinon la demande d'autorisation de Focus lui-meme doit pouvoir s'afficher).
     */
    fun check(pkg: String, nodes: List<Node>, focusVpnPrepared: Boolean = true): Reason? {
        if (!watches(pkg)) return null
        val texts = ArrayList<String>(nodes.size * 2)
        for (n in nodes) {
            normalize(n.text).takeIf { it.isNotEmpty() }?.let { texts += it }
            normalize(n.desc).takeIf { it.isNotEmpty() }?.let { texts += it }
        }
        if (texts.isEmpty()) return null
        val namesFocus = texts.any { it == LABEL } || texts.any { it.contains(FOCUS_PACKAGE) }
        val mentionsFocus = namesFocus || texts.any { FOCUS_WORD.containsMatchIn(it) }

        if (pkg in INSTALLERS) {
            return if (mentionsFocus && texts.any { t -> UNINSTALL_WORDS.any { t.contains(it) } }) Reason.UNINSTALL else null
        }
        if (pkg == VPN_DIALOGS) {
            // Fenetre "VPN connecte" de Focus (bouton Deconnecter), ou demande d'un autre VPN qui le remplacerait.
            if (texts.any { t -> DISCONNECT_WORDS.any { t.startsWith(it) } }) return Reason.VPN_DIALOG
            if (!mentionsFocus && focusVpnPrepared) return Reason.VPN_DIALOG
            return null
        }
        if (pkg in POWER_MENU) {
            return if (texts.any { t -> SAFE_MODE_WORDS.any { t.contains(it) } }) Reason.SAFE_MODE else null
        }
        // Reglages (et Entretien de l'appareil chez Samsung).
        if (texts.any { t -> RESET_WORDS.any { t.startsWith(it) } }) return Reason.RESET
        // Page d'ajout / de retrait de l'administrateur Focus. La description n'y est pas toujours visible (relevé sur
        // Android 15 : seul le nom du recepteur "com.focus.guard.admin.AdminReceiver" s'affiche).
        val admin = texts.any { t -> t.startsWith(ADMIN_DESCRIPTION) || t.contains("$FOCUS_PACKAGE.admin") } ||
            (namesFocus && texts.any { t -> ADMIN_WORDS.any { t.contains(it) } })
        // Page de l'administrateur : seulement quand elle propose de le retirer (pas quand Focus demande a l'etre).
        if (admin) {
            val remove = texts.any { t -> t.length < 80 && (t.startsWith("desactiver") || t.startsWith("deactivate")) }
            return if (remove) Reason.ADMIN else null
        }
        if (texts.any { t -> OWN_DESCRIPTIONS.any { t.startsWith(it) } }) return Reason.ACCESSIBILITY
        if (!namesFocus) return null
        if (pkg == "com.samsung.android.lool") {
            // Entretien de l'appareil : "applis en veille profonde" tuerait Focus en arriere-plan.
            return if (texts.any { t -> SLEEP_WORDS.any { t.contains(it) } }) Reason.APP_PAGE else null
        }
        if (texts.any { t -> t.length < 60 && DANGER_BUTTONS.any { startsWithWord(t, it) } }) return Reason.APP_PAGE
        if (texts.any { it == "vpn" || it.startsWith("vpn ") || it.endsWith(" vpn") }) return Reason.VPN
        return null
    }
}
