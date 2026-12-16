package com.focus.core

import com.focus.core.TamperRules.Node
import com.focus.core.TamperRules.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TamperRulesTest {
    private fun n(vararg texts: String) = texts.map { Node(it) }
    private val settings = "com.android.settings"

    /** Page "Informations sur l'application" de Focus, relevee sur le Galaxy S23+ (One UI 9, novembre 2026). */
    private val samsungAppInfo = listOf(
        Node(null, "Naviguer vers le haut"), Node("Informations sur l'application"), Node(null, "Options supplémentaires"),
        Node("Focus", viewId = "com.android.settings:id/entity_header_title"), Node("Installée"), Node("Confidentialité"),
        Node("Notifications"), Node("Bloqué"), Node("Autorisations"), Node("Appareils à proximité"), Node("Temps d'écran"),
        Node("Gérer l'appli si inutilisée"), Node("Stockage"), Node("65,12 Mo utilisé(s) dans Stockage interne"),
        Node(null, "Ouvrir"), Node("Ouvrir"), Node(null, "Désinstaller"), Node("Désinstaller"),
        Node(null, "Forcer l'arrêt"), Node("Forcer l'arrêt"),
    )

    @Test fun samsungAppInfoOfFocusIsClosed() {
        assertEquals(Reason.APP_PAGE, TamperRules.check(settings, samsungAppInfo))
    }

    @Test fun appInfoOfAnotherAppIsLeftAlone() {
        val other = samsungAppInfo.map { if (it.text == "Focus") Node("Instagram") else it }
        assertNull(TamperRules.check(settings, other))
    }

    @Test fun appListShowingFocusIsLeftAlone() {
        assertNull(TamperRules.check(settings, n("Applications", "Chrome", "Désactivé", "Focus", "Instagram", "Rechercher")))
    }

    @Test fun englishAppInfo() {
        assertEquals(Reason.APP_PAGE, TamperRules.check(settings, n("App info", "Focus", "Open", "Uninstall", "Force stop")))
    }

    @Test fun disabledSummaryIsNotADisableButton() {
        assertNull(TamperRules.check(settings, n("Focus", "Disabled", "Notifications")))
    }

    @Test fun storagePageWithClearData() {
        assertEquals(Reason.APP_PAGE, TamperRules.check(settings, n("Stockage", "Focus", "Effacer les données", "Vider le cache")))
    }

    @Test fun accessibilityPageShowsOwnDescription() {
        val page = n(
            "Focus", "Activé",
            "Focus analyse l'écran pour masquer automatiquement les contenus inappropriés. Les images sont analysées sur le téléphone et n'en sortent jamais.",
        )
        assertEquals(Reason.ACCESSIBILITY, TamperRules.check(settings, page))
        assertEquals(Reason.ACCESSIBILITY, TamperRules.check("com.samsung.accessibility", page))
    }

    @Test fun adminPageOnlyWhenItOffersToRemoveFocus() {
        val desc = "Empêche la désinstallation et le contournement de Focus."
        val remove = n("Focus", desc, "Désactiver cette application d'administration de l'appareil", "Annuler")
        assertEquals(Reason.ADMIN, TamperRules.check(settings, remove))
        // Focus demande a devenir administrateur : la page doit rester ouverte.
        val add = n("Activer l'application d'administration de l'appareil ?", "Focus", desc, "Activer cette application d'administration de l'appareil", "Annuler")
        assertNull(TamperRules.check(settings, add))
        // Variante avec un bouton Desinstaller sur la page d'ajout : toujours a laisser.
        assertNull(TamperRules.check(settings, add + n("Désinstaller l'application")))
        // Liste des administrateurs : Focus coche, rien a fermer tant qu'on ne l'ouvre pas.
        assertNull(TamperRules.check(settings, n("Applis d'administration de l'appareil", "Focus", desc, "Localiser mon appareil")))
    }

    /** Pages relevees sur l'emulateur (Android 15, anglais) : la description n'y apparait pas. */
    @Test fun android15AdminPages() {
        val add = n(
            "Activate device admin app?", "Navigate up", "com.focus.guard.admin.AdminReceiver",
            "Activating this admin app will allow the app com.focus.guard", "Cancel", "Uninstall app",
            "Activate this device admin app", "Lock the screen",
        )
        assertNull(TamperRules.check(settings, add))
        val remove = n(
            "Device admin app", "Navigate up", "com.focus.guard.admin.AdminReceiver", "This admin app is active and allows the app com.focus.guard",
            "Cancel", "Uninstall app", "Deactivate this device admin app", "Lock the screen",
        )
        assertEquals(Reason.ADMIN, TamperRules.check(settings, remove))
    }

    @Test fun vpnSettingsListingFocus() {
        assertEquals(Reason.VPN, TamperRules.check(settings, n("VPN", "Focus", "Connecté", "Ajouter un profil VPN")))
        assertNull(TamperRules.check(settings, n("VPN", "Ajouter un profil VPN")))
    }

    @Test fun uninstallDialog() {
        val inst = "com.google.android.packageinstaller"
        assertEquals(Reason.UNINSTALL, TamperRules.check(inst, n("Focus", "Voulez-vous désinstaller cette application ?", "Annuler", "OK")))
        assertEquals(Reason.UNINSTALL, TamperRules.check(inst, n("Désinstaller Focus ?", "Annuler", "Désinstaller")))
        assertNull(TamperRules.check(inst, n("Instagram", "Voulez-vous désinstaller cette application ?", "Annuler", "OK")))
        // Mise a jour de Focus par un fichier : pas une desinstallation.
        assertNull(TamperRules.check(inst, n("Focus", "Voulez-vous installer une mise à jour de cette application ?", "Installer")))
    }

    @Test fun vpnDialogs() {
        val p = TamperRules.VPN_DIALOGS
        assertEquals(Reason.VPN_DIALOG, TamperRules.check(p, n("Focus", "VPN connecté", "Configurer", "Déconnecter")))
        // Premiere demande d'autorisation de Focus : a laisser, sinon le filtre ne demarre jamais.
        assertNull(TamperRules.check(p, n("Demande de connexion", "Focus souhaite configurer une connexion VPN…", "Annuler", "OK"), focusVpnPrepared = false))
        assertNull(TamperRules.check(p, n("Demande de connexion", "Focus souhaite configurer une connexion VPN…", "Annuler", "OK")))
        // Un autre VPN voudrait remplacer celui de Focus.
        assertEquals(Reason.VPN_DIALOG, TamperRules.check(p, n("Demande de connexion", "Proton VPN souhaite configurer une connexion VPN…", "OK")))
    }

    @Test fun safeModeInPowerMenu() {
        assertEquals(Reason.SAFE_MODE, TamperRules.check("com.android.systemui", n("Mode sans échec", "Annuler")))
        assertNull(TamperRules.check("com.android.systemui", n("Éteindre", "Redémarrer", "Mode Urgence")))
    }

    @Test fun factoryReset() {
        assertEquals(Reason.RESET, TamperRules.check(settings, n("Réinitialiser", "Réinitialiser toutes les données", "Réinitialiser les paramètres réseau")))
        assertNull(TamperRules.check(settings, n("Gestion globale", "Date et heure", "Réinitialiser")))
    }

    @Test fun deepSleepInDeviceCare() {
        assertEquals(Reason.APP_PAGE, TamperRules.check("com.samsung.android.lool", n("Applis en veille profonde", "Focus", "Instagram")))
        assertNull(TamperRules.check("com.samsung.android.lool", n("Batterie", "Focus")))
    }

    @Test fun otherPackagesAreNeverRead() {
        assertFalse(TamperRules.watches("com.zhiliaoapp.musically"))
        assertFalse(TamperRules.watches("com.android.chrome"))
        assertTrue(TamperRules.watches(settings))
        assertNull(TamperRules.check("com.android.chrome", n("Focus", "Désinstaller")))
    }

    @Test fun focusWordNotInsideOtherWords() {
        val inst = "com.google.android.packageinstaller"
        assertNull(TamperRules.check(inst, n("Refocus Camera", "Voulez-vous désinstaller cette application ?")))
    }
}
