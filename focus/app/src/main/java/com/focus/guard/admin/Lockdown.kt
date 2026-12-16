package com.focus.guard.admin

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import com.focus.guard.data.Store
import java.util.concurrent.Executors

/**
 * Verrou fort (Focus est "proprietaire de l'appareil", active depuis le PC) :
 * desinstallation, mode securise, reinitialisation, changement d'heure, autres VPN bloques ;
 * Chrome sans navigation privee + SafeSearch ; navigateurs et VPN de contournement en pause.
 */
object Lockdown {
    private const val TAG = "FocusLock"
    const val CHROME = "com.android.chrome"
    const val SAMSUNG_INTERNET = "com.sec.android.app.sbrowser"
    private val ALLOWED_BROWSERS = setOf(CHROME, SAMSUNG_INTERNET)

    /** Jamais mis en pause (systeme, telephone, clavier...). */
    private val PROTECTED = setOf(
        "android", "com.android.settings", "com.android.systemui", "com.google.android.gms",
        "com.android.vending", "com.google.android.googlequicksearchbox", "com.sec.android.app.launcher",
        "com.samsung.android.dialer", "com.android.phone", "com.samsung.android.messaging",
        "com.google.android.apps.messaging", "com.android.providers.downloads", "com.google.android.webview",
        "com.android.webview", "com.samsung.android.honeyboard", "com.google.android.inputmethod.latin",
        "com.samsung.android.app.telephonyui", "com.google.android.dialer", "com.android.chrome",
        "com.sec.android.app.sbrowser",
    )

    /** Navigateurs, VPN et outils connus pour contourner un filtre. */
    private val KNOWN_BYPASS = setOf(
        "org.torproject.torbrowser", "org.torproject.torbrowser_alpha", "org.torproject.android",
        "info.guardianproject.orfox", "com.opera.browser", "com.opera.browser.beta", "com.opera.mini.native",
        "com.opera.gx", "com.opera.touch", "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix",
        "org.mozilla.focus", "org.mozilla.klar", "com.duckduckgo.mobile.android", "com.brave.browser",
        "com.brave.browser_beta", "com.microsoft.emmx", "com.kiwibrowser.browser", "com.vivaldi.browser",
        "com.aloha.browser", "com.UCMobile.intl", "com.uc.browser.en", "mark.via.gp", "com.yandex.browser",
        "com.chrome.beta", "com.chrome.dev", "com.chrome.canary", "com.sec.android.app.sbrowser.beta",
        "com.ecosia.android", "com.cloudflare.onedotonedotone", "com.mullvad.vpn", "net.mullvad.mullvadvpn",
    )

    /** VPN systeme a mettre en pause malgre tout (ex. Samsung Secure Wi-Fi). */
    private val SYSTEM_VPN_TO_BLOCK = setOf("com.samsung.android.fast")

    private val executor = Executors.newSingleThreadExecutor()

    /** Derniere liste calculee (sert aussi sans verrou fort : la lecture d'ecran bloque ces applis). */
    @Volatile
    var bypassCache: Set<String> = emptySet()
        private set

    /**
     * Applis installees qui contiennent un service VPN. Les chercher demande une question au systeme par
     * appli : on ne refait la liste que quand une appli est installee ou mise a jour, ou toutes les 30 minutes
     * (la surveillance, elle, passe toutes les minutes).
     */
    @Volatile
    private var vpnApps: Set<String>? = null
    private var vpnAppsAt = 0L
    private const val VPN_SCAN_MAX_AGE_MS = 30 * 60_000L

    /**
     * "Bloquer les connexions sans VPN" doit rester desactive : le tunnel de Focus ne transporte que les
     * questions DNS, et ce reglage d'Android coupe tout ce qui ne passe pas par le tunnel. Essaye sur l'emulateur
     * (novembre 2026) : plus aucune page ne se charge (ERR_NETWORK_ACCESS_DENIED), filtre en marche ou non.
     * Consequence assumee : si le processus de Focus est tue, les sites ne sont plus filtres jusqu'a son
     * redemarrage par le systeme (1 a 2 s d'ordinaire).
     */
    private const val VPN_LOCKDOWN = false

    /** Une appli vient d'etre installee ou mise a jour : la liste des applis VPN est a refaire. */
    fun packagesChanged() {
        vpnApps = null
    }

    fun admin(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)

    private fun dpm(ctx: Context) = ctx.getSystemService(DevicePolicyManager::class.java)

    /**
     * Focus est "administrateur de l'appareil" (verrou moyen, active depuis le PC ou dans Focus) : Android refuse
     * de le desinstaller tant que ce droit n'est pas retire, et la page qui le retire est refermee par la lecture
     * d'ecran. Le verrou fort l'inclut.
     */
    fun isAdminActive(ctx: Context): Boolean =
        try {
            dpm(ctx).isAdminActive(admin(ctx))
        } catch (_: Throwable) {
            false
        }

    /** Ecran d'Android qui demande a l'utilisateur de faire de Focus un administrateur. */
    fun requestAdminIntent(ctx: Context): Intent =
        Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin(ctx))
            .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Empêche de désinstaller Focus sans passer par le délai de 24 h.")

    fun isDeviceOwner(ctx: Context): Boolean =
        try {
            dpm(ctx).isDeviceOwnerApp(ctx.packageName)
        } catch (_: Throwable) {
            false
        }

    private fun restrictions(): List<String> {
        val list = mutableListOf(
            UserManager.DISALLOW_SAFE_BOOT,
            UserManager.DISALLOW_FACTORY_RESET,
            UserManager.DISALLOW_CONFIG_VPN,
            UserManager.DISALLOW_ADD_USER,
            UserManager.DISALLOW_ADD_MANAGED_PROFILE,
            UserManager.DISALLOW_CONFIG_DATE_TIME,
            UserManager.DISALLOW_USER_SWITCH,
            UserManager.DISALLOW_CONFIG_PRIVATE_DNS,
        )
        // Profil clone (Dual Messenger) : constante non publique dans le SDK, valeur d'Android 14.
        if (Build.VERSION.SDK_INT >= 34) list += "no_add_clone_profile"
        // "Espace prive" d'Android 15+ : un second profil ou ni le filtre ni la lecture d'ecran ne s'appliquent.
        if (Build.VERSION.SDK_INT >= 35) list += UserManager.DISALLOW_ADD_PRIVATE_PROFILE
        return list
    }

    fun enforceAsync(ctx: Context) {
        val app = ctx.applicationContext
        executor.execute {
            try {
                enforce(app)
            } catch (t: Throwable) {
                Log.w(TAG, "enforce", t)
            }
        }
    }

    /**
     * Appliquer les regles et les relacher ne se croisent jamais : sinon une passe de surveillance en cours au
     * moment ou la protection est desactivee remettrait des applis en pause juste avant que Focus ne rende la main,
     * et plus rien ne pourrait les relacher.
     */
    private val policyLock = Any()

    /** Applique toutes les regles. Sans danger si appele souvent. */
    fun enforce(ctx: Context) {
        if (!Store.protectionEnabled) return
        val bypass = computeBypass(ctx)
        synchronized(policyLock) { applyRules(ctx, bypass) }
    }

    private fun applyRules(ctx: Context, bypass: Set<String>) {
        // (La protection a pu etre desactivee pendant la recherche des applis de contournement.)
        if (!Store.protectionEnabled) return
        bypassCache = bypass
        if (!isDeviceOwner(ctx)) return
        val dpm = dpm(ctx)
        val a = admin(ctx)
        // Chaque regle n'est ecrite que si elle manque (cette fonction tourne toutes les minutes).
        runCatching { if (!dpm.isUninstallBlocked(a, ctx.packageName)) dpm.setUninstallBlocked(a, ctx.packageName, true) }
        // Le VPN de Focus devient "toujours actif", sans "bloquer les connexions sans VPN" (voir VPN_LOCKDOWN) ;
        // si ce blocage a ete active un jour, il est retire ici.
        runCatching {
            if (dpm.getAlwaysOnVpnPackage(a) != ctx.packageName || dpm.isAlwaysOnVpnLockdownEnabled(a) != VPN_LOCKDOWN) {
                dpm.setAlwaysOnVpnPackage(a, ctx.packageName, VPN_LOCKDOWN)
            }
        }
        runCatching { if (!dpm.getAutoTimeEnabled(a)) dpm.setAutoTimeEnabled(a, true) }
        runCatching {
            if (dpm.getGlobalPrivateDnsMode(a) != DevicePolicyManager.PRIVATE_DNS_MODE_OPPORTUNISTIC) {
                dpm.setGlobalPrivateDnsModeOpportunistic(a)
            }
        }
        val active = runCatching { dpm.getUserRestrictions(a) }.getOrNull()
        for (r in restrictions()) {
            if (active?.getBoolean(r) != true) runCatching { dpm.addUserRestriction(a, r) }
        }
        applyChromePolicies(ctx, dpm, a)
        suspend(ctx, dpm, a, bypass)
    }

    private fun applyChromePolicies(ctx: Context, dpm: DevicePolicyManager, a: ComponentName) {
        if (!isInstalled(ctx, CHROME)) return
        val policies = Bundle().apply {
            putInt("IncognitoModeAvailability", 1) // navigation privee desactivee
            putBoolean("ForceGoogleSafeSearch", true)
            putInt("ForceYouTubeRestrict", 2) // mode restreint strict
            putInt("SafeSitesFilterBehavior", 1) // filtre adulte de Google
            putString("DnsOverHttpsMode", "off")
        }
        val current = runCatching { dpm.getApplicationRestrictions(a, CHROME) }.getOrNull()
        val same = current != null && current.size() == policies.size() &&
            policies.keySet().all { k -> @Suppress("DEPRECATION") (current.get(k) == policies.get(k)) }
        if (!same) runCatching { dpm.setApplicationRestrictions(a, CHROME, policies) }
    }

    private fun suspend(ctx: Context, dpm: DevicePolicyManager, a: ComponentName, target: Set<String>) {
        val previous = Store.suspendedByUs
        val missing = target.filter { runCatching { !dpm.isPackageSuspended(a, it) }.getOrDefault(true) }
        val failed = if (missing.isNotEmpty()) {
            runCatching { dpm.setPackagesSuspended(a, missing.toTypedArray(), true).toSet() }.getOrElse { missing.toSet() }
        } else {
            emptySet()
        }
        val toRelease = previous - target
        if (toRelease.isNotEmpty()) {
            runCatching { dpm.setPackagesSuspended(a, toRelease.toTypedArray(), false) }
        }
        Store.suspendedByUs = target - failed
    }

    /** Navigateurs autres que Chrome / Samsung Internet, applis VPN, outils connus, et applis bloquees par l'utilisateur. */
    fun computeBypass(ctx: Context): Set<String> {
        val pm = ctx.packageManager
        val result = HashSet<String>()
        val browse = Intent(Intent.ACTION_VIEW, Uri.parse("http://www.example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        runCatching {
            pm.queryIntentActivities(browse, PackageManager.MATCH_ALL).forEach {
                val p = it.activityInfo.packageName
                if (p !in ALLOWED_BROWSERS && (!isSystem(ctx, p) || p in KNOWN_BYPASS)) result += p
            }
        }
        runCatching {
            pm.queryIntentServices(Intent(VpnService.SERVICE_INTERFACE), PackageManager.MATCH_ALL).forEach {
                val p = it.serviceInfo.packageName
                if (!isSystem(ctx, p) || p in SYSTEM_VPN_TO_BLOCK) result += p
            }
        }
        // Applis VPN qui ne declarent pas le filtre d'intention standard.
        result += vpnApps(ctx)
        KNOWN_BYPASS.filterTo(result) { isInstalled(ctx, it) }
        Store.blockedApps.filterTo(result) { isInstalled(ctx, it) }
        result.remove(ctx.packageName)
        result.removeAll(PROTECTED)
        return result
    }

    private fun vpnApps(ctx: Context): Set<String> {
        val now = SystemClock.elapsedRealtime()
        vpnApps?.let { if (now - vpnAppsAt < VPN_SCAN_MAX_AGE_MS) return it }
        val found = HashSet<String>()
        val complete = runCatching {
            ctx.packageManager.getInstalledApplications(0).filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }.forEach { ai ->
                if (hasVpnService(ctx, ai.packageName)) found += ai.packageName
            }
        }.isSuccess
        // Liste incomplete (erreur du systeme) : on ne la garde pas, elle sera refaite au prochain passage.
        if (complete) {
            vpnApps = found
            vpnAppsAt = now
        }
        return found
    }

    private fun hasVpnService(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SERVICES).services
            ?.any { it.permission == android.Manifest.permission.BIND_VPN_SERVICE } == true
    } catch (_: Throwable) {
        false
    }

    private fun isSystem(ctx: Context, pkg: String): Boolean = try {
        val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
        (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
    } catch (_: Throwable) {
        false
    }

    fun isInstalled(ctx: Context, pkg: String): Boolean = try {
        ctx.packageManager.getApplicationInfo(pkg, 0)
        true
    } catch (_: Throwable) {
        false
    }

    /** Relache tout (apres les 24 h ou par la sortie de secours) puis rend la main : Focus peut etre desinstalle. */
    fun release(ctx: Context) {
        synchronized(policyLock) { releaseLocked(ctx) }
    }

    private fun releaseLocked(ctx: Context) {
        if (!isDeviceOwner(ctx)) {
            // Verrou moyen : on rend le droit d'administrateur, Focus redevient desinstallable.
            if (isAdminActive(ctx)) runCatching { dpm(ctx).removeActiveAdmin(admin(ctx)) }
            return
        }
        val dpm = dpm(ctx)
        val a = admin(ctx)
        val suspended = Store.suspendedByUs
        if (suspended.isNotEmpty()) runCatching { dpm.setPackagesSuspended(a, suspended.toTypedArray(), false) }
        Store.suspendedByUs = emptySet()
        runCatching { dpm.setApplicationRestrictions(a, CHROME, Bundle()) }
        for (r in restrictions()) runCatching { dpm.clearUserRestriction(a, r) }
        runCatching { dpm.setAlwaysOnVpnPackage(a, null, false) }
        runCatching { dpm.setUninstallBlocked(a, ctx.packageName, false) }
        @Suppress("DEPRECATION")
        runCatching { dpm.clearDeviceOwnerApp(ctx.packageName) }
    }
}
