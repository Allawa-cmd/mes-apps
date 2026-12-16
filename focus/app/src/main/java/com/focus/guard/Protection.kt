package com.focus.guard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.PowerManager
import com.focus.guard.admin.Guardian
import com.focus.guard.admin.Lockdown
import com.focus.guard.data.PendingChange
import com.focus.guard.data.Store
import com.focus.guard.filter.Filters
import com.focus.guard.screen.ScreenGuardService
import com.focus.guard.vpn.FocusVpnService

/** Etat global de la protection et actions qui la modifient. */
object Protection {

    data class Status(
        val vpn: Boolean,
        val vpnPrepared: Boolean,
        val accessibilityEnabled: Boolean,
        val accessibilityRunning: Boolean,
        val deviceOwner: Boolean,
        val battery: Boolean,
        val modelReady: Boolean,
        /** Focus est administrateur de l'appareil (verrou moyen ; inclus dans le verrou fort). */
        val admin: Boolean = false,
    ) {
        val essentialsOk: Boolean get() = vpn && accessibilityEnabled
        val allOk: Boolean get() = essentialsOk && deviceOwner && battery
    }

    fun status(ctx: Context) = Status(
        vpn = FocusVpnService.running,
        vpnPrepared = vpnPrepared(ctx),
        accessibilityEnabled = Guardian.isAccessibilityEnabled(ctx),
        accessibilityRunning = ScreenGuardService.instance != null,
        deviceOwner = Lockdown.isDeviceOwner(ctx),
        battery = batteryExempt(ctx),
        modelReady = ScreenGuardService.instance?.modelReady == true,
        admin = Lockdown.isAdminActive(ctx),
    )

    fun vpnPrepared(ctx: Context): Boolean = try {
        VpnService.prepare(ctx) == null
    } catch (_: Throwable) {
        false
    }

    fun batteryExempt(ctx: Context): Boolean =
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

    fun isScreenOn(ctx: Context): Boolean = ctx.getSystemService(PowerManager::class.java).isInteractive

    /** Demarre le filtre reseau s'il doit tourner et qu'il est autorise. */
    fun ensureVpn(ctx: Context) {
        if (Store.protectionEnabled && !FocusVpnService.running && vpnPrepared(ctx)) FocusVpnService.start(ctx)
    }

    private val background = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Meme chose sans bloquer le fil de l'interface (appels au systeme). */
    fun ensureVpnAsync(ctx: Context) {
        val app = ctx.applicationContext
        background.execute { runCatching { ensureVpn(app) } }
    }

    /** Etat calcule hors du fil de l'interface. */
    fun statusAsync(ctx: Context, done: (Status) -> Unit) {
        val app = ctx.applicationContext
        background.execute { runCatching { status(app) }.onSuccess(done) }
    }

    /** Applique une modification en attente si ses 24 h sont passees. */
    fun applyPending(ctx: Context, shown: PendingChange): Boolean {
        // On repart de ce qui est enregistre : la demande affichee a pu expirer (48 h) ou etre annulee entre-temps.
        val change = Store.pending().firstOrNull { it.id == shown.id } ?: return false
        if (!change.isReady()) return false
        when (change.type) {
            PendingChange.REMOVE_DOMAIN -> {
                Store.customDomains = Store.customDomains - change.value
                Filters.refreshCustom()
            }
            PendingChange.REMOVE_KEYWORD -> {
                Store.customKeywords = Store.customKeywords - change.value
                Filters.refreshCustom()
            }
            PendingChange.REMOVE_APP -> {
                Store.blockedApps = Store.blockedApps - change.value
                Lockdown.enforceAsync(ctx)
            }
            PendingChange.DISABLE -> {
                Store.removePending(change.id)
                disableEverything(ctx)
                return true
            }
        }
        Store.removePending(change.id)
        return true
    }

    /**
     * Coupe tout : apres les 24 h confirmees, ou via la sortie de secours du PC.
     * `wait` : attendre la fin (sortie de secours, dont le script lit le resultat). Depuis l'interface, le travail
     * (une quinzaine d'appels au systeme) se fait hors du fil d'affichage, qui ne se fige pas.
     */
    fun disableEverything(ctx: Context, wait: Boolean = false) {
        val app = ctx.applicationContext
        Store.protectionEnabled = false
        Store.clearPending()
        val work = Runnable {
            runCatching { Lockdown.release(app) }
            runCatching { FocusVpnService.stop(app) }
            runCatching { ScreenGuardService.instance?.shutdown() }
            runCatching { Guardian.disableAccessibility(app) }
        }
        if (wait) work.run() else background.execute(work)
    }

    /**
     * Derniers arrets anormaux du processus, tels que le systeme les a notes : plantage, blocage, memoire.
     * Sur le telephone, c'est le seul moyen de savoir qu'il y en a eu (Focus redemarre tout seul).
     */
    fun recentExits(ctx: Context, max: Int = 4): List<Pair<Long, String>> = try {
        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
        am.getHistoricalProcessExitReasons(ctx.packageName, 0, 12).mapNotNull { e ->
            val why = when (e.reason) {
                android.app.ApplicationExitInfo.REASON_CRASH -> "plantage"
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "plantage de l'IA (code natif)"
                android.app.ApplicationExitInfo.REASON_ANR -> "ne répondait plus"
                android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "mémoire du téléphone insuffisante"
                android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "trop de ressources utilisées"
                android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "échec au démarrage"
                android.app.ApplicationExitInfo.REASON_SIGNALED -> "arrêté par le système"
                else -> null
            }
            why?.let { e.timestamp to it }
        }.take(max)
    } catch (_: Throwable) {
        emptyList()
    }

    /** Remet la protection en route (le verrou fort, lui, se remet depuis le PC). */
    fun reenable(ctx: Context) {
        Store.protectionEnabled = true
        ensureVpn(ctx)
        Guardian.ensureAccessibility(ctx)
        Lockdown.enforceAsync(ctx)
    }
}

/** Au demarrage du telephone (et apres une mise a jour de Focus). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!Store.protectionEnabled) return
        runCatching { Protection.ensureVpn(context) }
        runCatching { Guardian.ensureAccessibility(context) }
        runCatching { Lockdown.enforceAsync(context) }
    }
}
