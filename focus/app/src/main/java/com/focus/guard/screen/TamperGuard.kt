package com.focus.guard.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.focus.core.TamperRules
import com.focus.guard.Protection
import com.focus.guard.data.Store
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Verrou moyen : referme les pages qui servent a couper Focus (voir [TamperRules]).
 *
 * Batterie : [onEvent] est appele sur le fil principal pour chaque evenement ; hors des quelques paquets regardes
 * (reglages, installateur, fenetres VPN, menu d'arret), il repart aussitot sans rien lire. Dans ces paquets, au plus
 * une lecture de la fenetre toutes les [THROTTLE_MS], plafonnee en nombre d'elements et en temps.
 */
class TamperGuard(
    private val service: AccessibilityService,
    /** Fil dedie au verrou (focus-lock) : tout l'etat de cette classe y vit. */
    private val ctl: Handler,
    /** Page d'explication par-dessus l'ecran (un Toast ne s'affiche pas si les notifications de Focus sont coupees). */
    private val onBlocked: () -> Unit,
) {
    private companion object {
        const val TAG = "FocusTamper"
        /** Contenu qui change dans une page : relue au plus toutes les 300 ms juste apres son ouverture, puis 1 s. */
        const val THROTTLE_MS = 300L
        const val SETTLED_THROTTLE_MS = 1_000L
        const val SETTLE_MS = 3_000L
        const val MAX_NODES = 400
        const val WALK_MS = 200L
        /** Apres avoir referme une page, on regarde si elle est vraiment partie. */
        const val RECHECK_MS = 700L
        /** Le menu d'arret est surveille un moment apres son ouverture (le "mode sans echec" s'y affiche ensuite). */
        const val POWER_MENU_WATCH_MS = 15_000L
        /**
         * Une page qui vient de s'ouvrir n'a pas toujours fini de s'afficher (les Reglages en Compose ne previennent
         * pas quand leur contenu arrive) : on la relit apres ces delais si rien n'a ete trouve.
         */
        val FOLLOW_UPS_MS = longArrayOf(500L, 1_200L, 2_500L)
        val POWER_WORDS = listOf("eteindre", "redemarrer", "power off", "restart", "mode sans echec", "safe mode")
    }

    private val pending = AtomicBoolean(false)
    @Volatile private var nextPkg: String? = null
    @Volatile private var nextWindowId = -1
    @Volatile private var powerMenuUntil = 0L
    @Volatile private var lastWindowAt = 0L
    /** Ecrit sur focus-lock, lu sur le fil principal. */
    @Volatile private var lastCheckAt = 0L

    // Fil focus-lock uniquement.
    private var lastBlock: TamperRules.Reason? = null
    private var lastBlockAt = 0L
    private var followUpsLeft = 0

    /** Fil principal. `stateChange` : nouvelle fenetre (sinon : contenu qui change dans la fenetre). */
    fun onEvent(pkg: String, windowId: Int, stateChange: Boolean) {
        if (!TamperRules.watches(pkg)) return
        // Le volet de notifications et la barre d'etat changent sans arret : on ne les lit que menu d'arret ouvert.
        if (pkg in TamperRules.POWER_MENU && !stateChange && SystemClock.uptimeMillis() > powerMenuUntil) return
        val now = SystemClock.uptimeMillis()
        if (stateChange) lastWindowAt = now
        nextPkg = pkg
        nextWindowId = windowId
        if (stateChange) {
            // Nouvelle fenetre : lue tout de suite, meme si une relecture etait prevue plus tard.
            ctl.removeCallbacks(checkNow)
            pending.set(true)
            ctl.post { followUpsLeft = FOLLOW_UPS_MS.size }
            ctl.post(checkNow)
            return
        }
        if (!pending.compareAndSet(false, true)) return
        val gap = if (now - lastWindowAt < SETTLE_MS) THROTTLE_MS else SETTLED_THROTTLE_MS
        val wait = (gap - (now - lastCheckAt)).coerceAtLeast(0L)
        ctl.postDelayed(checkNow, wait)
    }

    private val checkNow = Runnable {
        pending.set(false)
        val pkg = nextPkg ?: return@Runnable
        try {
            check(pkg, nextWindowId, recheck = false)
        } catch (t: Throwable) {
            Log.w(TAG, "check", t)
        }
    }

    private fun check(pkg: String, windowId: Int, recheck: Boolean) {
        if (!Store.protectionEnabled) return
        lastCheckAt = SystemClock.uptimeMillis()
        val root = rootOf(pkg, windowId) ?: return
        val nodes = collect(root)
        if (pkg in TamperRules.POWER_MENU) {
            val texts = nodes.map { TamperRules.normalize(it.text ?: it.desc) }
            if (texts.any { t -> POWER_WORDS.any { t.contains(it) } }) powerMenuUntil = SystemClock.uptimeMillis() + POWER_MENU_WATCH_MS
        }
        val vpnPrepared = pkg != TamperRules.VPN_DIALOGS || Protection.vpnPrepared(service)
        val reason = TamperRules.check(pkg, nodes, vpnPrepared)
        Log.d(TAG, "Lu $pkg : ${nodes.size} textes en ${SystemClock.uptimeMillis() - lastCheckAt} ms -> ${reason ?: "rien"}")
        if (reason == null) {
            if (!recheck && followUpsLeft > 0) {
                val delay = FOLLOW_UPS_MS[FOLLOW_UPS_MS.size - followUpsLeft]
                followUpsLeft--
                ctl.removeCallbacks(followUp)
                ctl.postDelayed(followUp, delay)
            }
            return
        }
        followUpsLeft = 0
        ctl.removeCallbacks(followUp)
        // (Pour regler les regles sur un nouveau telephone : adb logcat -s FocusTamper.)
        Log.d(TAG, "Textes : " + nodes.joinToString(" | ") { (it.text ?: it.desc).orEmpty().take(60) })
        block(reason, recheck)
    }

    private val followUp = Runnable {
        val pkg = nextPkg ?: return@Runnable
        try {
            check(pkg, nextWindowId, recheck = false)
        } catch (t: Throwable) {
            Log.w(TAG, "followUp", t)
        }
    }

    private fun block(reason: TamperRules.Reason, recheck: Boolean) {
        val now = SystemClock.uptimeMillis()
        // La meme page encore la juste apres l'avoir refermee : retour a l'accueil, plus sur.
        val again = recheck || (reason == lastBlock && now - lastBlockAt < 3_000)
        Log.i(TAG, "Page refermee : ${reason.label}${if (again) " (accueil)" else ""}")
        if (reason.dialog && !again) {
            service.performGlobalAction(GLOBAL_ACTION_BACK)
        } else {
            if (reason.dialog) service.performGlobalAction(GLOBAL_ACTION_BACK)
            service.performGlobalAction(GLOBAL_ACTION_HOME)
        }
        if (reason != lastBlock || now - lastBlockAt > 60_000) Store.recordTamper(reason.label)
        lastBlock = reason
        lastBlockAt = now
        try {
            onBlocked()
        } catch (t: Throwable) {
            Log.w(TAG, "onBlocked", t)
        }
        if (!recheck) ctl.postDelayed({ recheckFront() }, RECHECK_MS)
    }

    /** La page refermee est-elle partie ? Sinon (appli qui ignore le retour), on recommence avec l'accueil. */
    private fun recheckFront() {
        try {
            val root = service.rootInActiveWindow ?: return
            val pkg = root.packageName?.toString() ?: return
            if (!TamperRules.watches(pkg)) return
            check(pkg, root.windowId, recheck = true)
        } catch (t: Throwable) {
            Log.w(TAG, "recheck", t)
        }
    }

    private fun rootOf(pkg: String, windowId: Int): AccessibilityNodeInfo? {
        val ws = try {
            service.windows
        } catch (_: Throwable) {
            emptyList()
        }
        ws.firstOrNull { it.id == windowId }?.let { w ->
            try {
                w.root
            } catch (_: Throwable) {
                null
            }?.let { return it }
        }
        val active = service.rootInActiveWindow
        if (active?.packageName?.toString() == pkg) return active
        // Dialogue (desinstallation, VPN) qui n'a pas le focus : on le cherche parmi les fenetres.
        for (w in ws) {
            val r = try {
                w.root
            } catch (_: Throwable) {
                null
            } ?: continue
            if (r.packageName?.toString() == pkg) return r
        }
        return null
    }

    /** Textes visibles de la fenetre, en largeur, plafonnes (une appli figee met des secondes a repondre). */
    private fun collect(root: AccessibilityNodeInfo): List<TamperRules.Node> {
        val out = ArrayList<TamperRules.Node>(64)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        val deadline = SystemClock.uptimeMillis() + WALK_MS
        while (queue.isNotEmpty() && visited < MAX_NODES && SystemClock.uptimeMillis() < deadline) {
            val n = queue.removeFirst()
            visited++
            try {
                val text = n.text?.toString()
                val desc = n.contentDescription?.toString()
                if ((text != null || desc != null) && n.isVisibleToUser) {
                    out += TamperRules.Node(text?.take(300), desc?.take(300), n.viewIdResourceName)
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            } catch (_: Throwable) {
            }
        }
        return out
    }
}
