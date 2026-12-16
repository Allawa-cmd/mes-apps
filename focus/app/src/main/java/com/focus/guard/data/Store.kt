package com.focus.guard.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class BlockKind { SITE, IMAGE, SEARCH }

/** Une modification qui assouplit la protection : elle attend 24 h, puis doit etre confirmee. */
data class PendingChange(val id: String, val type: String, val value: String, val requestedAt: Long) {
    val readyAt: Long get() = requestedAt + Store.DELAY_MS
    val expiresAt: Long get() = requestedAt + Store.DELAY_MS * 2
    fun isReady(now: Long = System.currentTimeMillis()) = now >= readyAt

    companion object {
        const val REMOVE_DOMAIN = "REMOVE_DOMAIN"
        const val REMOVE_KEYWORD = "REMOVE_KEYWORD"
        const val REMOVE_APP = "REMOVE_APP"
        const val DISABLE = "DISABLE"
    }
}

data class WeekStats(val sites: Int, val images: Int, val searches: Int) {
    val total: Int get() = sites + images + searches
}

/** Tout ce que l'app retient. Rien ne quitte le telephone. */
object Store {
    const val DELAY_MS = 24L * 60 * 60 * 1000
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private lateinit var prefs: SharedPreferences
    private val lock = Any()
    private val _version = MutableStateFlow(0)

    /** Change a chaque ecriture : l'interface se met a jour. */
    val version: StateFlow<Int> = _version

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("focus", Context.MODE_PRIVATE)
    }

    private fun changed() = _version.update { it + 1 }

    private fun now() = System.currentTimeMillis()

    // Une valeur illisible (ecriture interrompue par une coupure) ne doit pas empecher Focus de s'ouvrir : c'est
    // dans son interface que se trouvent la desactivation et le diagnostic.
    private fun array(key: String): JSONArray =
        runCatching { JSONArray(prefs.getString(key, "[]")) }.getOrElse { JSONArray() }

    private fun obj(key: String): JSONObject =
        runCatching { JSONObject(prefs.getString(key, "{}") ?: "{}") }.getOrElse { JSONObject() }

    // --- Etat general ---

    var onboardingDone: Boolean
        get() = prefs.getBoolean("onboarding_done", false)
        set(v) {
            prefs.edit().putBoolean("onboarding_done", v).apply(); changed()
        }

    var protectionEnabled: Boolean
        get() = prefs.getBoolean("protection_enabled", true)
        set(v) {
            prefs.edit().putBoolean("protection_enabled", v).apply(); changed()
        }

    // --- Compteur de jours ---

    val streakStart: Long get() = prefs.getLong("streak_start", 0L)

    fun startStreakIfNeeded() {
        if (streakStart == 0L) {
            prefs.edit().putLong("streak_start", now()).apply(); changed()
        }
    }

    fun currentDays(now: Long = now()): Int {
        val start = streakStart
        if (start <= 0L) return 0
        return ((now - start) / DAY_MS).toInt().coerceAtLeast(0)
    }

    val recordDays: Int get() = maxOf(prefs.getInt("record_days", 0), currentDays())

    val relapseCount: Int get() = array("relapses").length()

    /** "J'ai rechute" : compteur a zero, record et historique gardes. */
    fun relapse() {
        synchronized(lock) {
            val record = maxOf(prefs.getInt("record_days", 0), currentDays())
            val history = array("relapses").put(now())
            prefs.edit()
                .putInt("record_days", record)
                .putLong("streak_start", now())
                .putString("relapses", history.toString())
                .apply()
        }
        changed()
    }

    // --- Raisons ---

    var reasons: List<String>
        get() {
            val arr = array("reasons")
            return (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
        }
        set(v) {
            val arr = JSONArray()
            v.map { it.trim() }.filter { it.isNotEmpty() }.take(3).forEach { arr.put(it) }
            prefs.edit().putString("reasons", arr.toString()).apply(); changed()
        }

    // --- Listes perso ---

    var customDomains: Set<String>
        get() = prefs.getStringSet("custom_domains", emptySet())!!.toSet()
        set(v) {
            prefs.edit().putStringSet("custom_domains", v.toSet()).apply(); changed()
        }

    /** Mots et expressions bloques par l'utilisateur dans les recherches (ses propres declencheurs). */
    var customKeywords: Set<String>
        get() = prefs.getStringSet("custom_keywords", emptySet())!!.toSet()
        set(v) {
            prefs.edit().putStringSet("custom_keywords", v.toSet()).apply(); changed()
        }

    var blockedApps: Set<String>
        get() = prefs.getStringSet("blocked_apps", emptySet())!!.toSet()
        set(v) {
            prefs.edit().putStringSet("blocked_apps", v.toSet()).apply(); changed()
        }

    /** Applis mises en pause par Focus (pour pouvoir les relacher ensuite). */
    var suspendedByUs: Set<String>
        get() = prefs.getStringSet("suspended_by_us", emptySet())!!.toSet()
        set(v) {
            prefs.edit().putStringSet("suspended_by_us", v.toSet()).apply()
        }

    // --- Modifications en attente (24 h) ---

    fun pending(): List<PendingChange> {
        synchronized(lock) {
            val arr = array("pending")
            val all = (0 until arr.length()).mapNotNull {
                runCatching {
                    val o = arr.getJSONObject(it)
                    PendingChange(o.getString("id"), o.getString("type"), o.getString("value"), o.getLong("at"))
                }.getOrNull()
            }
            val alive = all.filter { now() < it.expiresAt }
            if (alive.size != all.size) savePending(alive)
            return alive
        }
    }

    fun addPending(type: String, value: String) {
        synchronized(lock) {
            val list = pending()
            if (list.any { it.type == type && it.value == value }) return
            savePending(list + PendingChange(UUID.randomUUID().toString(), type, value, now()))
        }
        changed()
    }

    fun removePending(id: String) {
        synchronized(lock) { savePending(pending().filter { it.id != id }) }
        changed()
    }

    fun clearPending() {
        synchronized(lock) { savePending(emptyList()) }
        changed()
    }

    private fun savePending(list: List<PendingChange>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("type", it.type).put("value", it.value).put("at", it.requestedAt))
        }
        prefs.edit().putString("pending", arr.toString()).apply()
    }

    // --- Statistiques ---

    fun addBlock(kind: BlockKind) {
        synchronized(lock) {
            val stats = obj("stats")
            val key = dayKey(now())
            val day = stats.optJSONObject(key) ?: JSONObject()
            val field = when (kind) {
                BlockKind.SITE -> "s"
                BlockKind.IMAGE -> "i"
                BlockKind.SEARCH -> "r"
            }
            day.put(field, day.optInt(field) + 1)
            stats.put(key, day)
            // On garde 60 jours.
            val oldest = dayKey(now() - 60 * DAY_MS)
            stats.keys().asSequence().toList().filter { it < oldest }.forEach { stats.remove(it) }
            prefs.edit().putString("stats", stats.toString()).apply()
        }
        changed()
    }

    fun weekStats(): WeekStats {
        val stats = obj("stats")
        var s = 0
        var i = 0
        var r = 0
        for (d in 0 until 7) {
            val day = stats.optJSONObject(dayKey(now() - d * DAY_MS)) ?: continue
            s += day.optInt("s")
            i += day.optInt("i")
            r += day.optInt("r")
        }
        return WeekStats(s, i, r)
    }

    private fun dayKey(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))

    // --- Plantages (pour l'ecran Diagnostic) ---

    /** Dernier plantage note par Focus lui-meme : "date|fil|erreur|endroit", ou null. */
    val lastCrash: String? get() = prefs.getString("last_crash", null)

    /** Appele juste avant que le processus ne meure : ecriture immediate, sans rien qui puisse echouer a son tour. */
    fun recordCrash(thread: String, error: Throwable) {
        if (!::prefs.isInitialized) return
        val where = error.stackTrace.firstOrNull { it.className.startsWith("com.focus") } ?: error.stackTrace.firstOrNull()
        // Classe et fonction plutot que fichier : depuis la 1.8 (R8), tous les fichiers s'appellent "SourceFile" dans
        // les erreurs ; les noms de classes et de fonctions et les numeros de ligne, eux, restent les vrais.
        val text = listOf(
            now().toString(), thread, error.javaClass.simpleName + (error.message?.let { " : " + it.take(120) } ?: ""),
            where?.let { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } ?: "?",
        ).joinToString("|") { it.replace('|', '/').replace('\n', ' ') }
        prefs.edit().putString("last_crash", text).commit()
    }

    // --- Verrou moyen ---

    /** Pages refermees par le verrou moyen (ecran Diagnostic). */
    val tamperCount: Int get() = prefs.getInt("tamper_count", 0)

    /** Derniere page refermee : "date|raison", ou null. */
    val lastTamper: String? get() = prefs.getString("tamper_last", null)

    fun recordTamper(reason: String) {
        if (!::prefs.isInitialized) return
        prefs.edit().putInt("tamper_count", tamperCount + 1).putString("tamper_last", "${now()}|$reason").apply()
        changed()
    }

    // --- Diagnostic (en memoire seulement) ---

    @Volatile var analysesCount = 0L
    /** Detections ecartees par la double verification (faux positifs evites). */
    @Volatile var rejectedCount = 0L
    @Volatile var avgInferenceMs = 0f
    @Volatile var lastAnalysisAt = 0L
    @Volatile var lastDetection: String? = null
    @Volatile var lastDetectionAt = 0L
    @Volatile var modelError: String? = null
    /** Captures d'ecran refusees par Android plusieurs fois de suite (texte a afficher), sinon null. */
    @Volatile var captureError: String? = null
    @Volatile var faceModelReady = false
    /** Passages de l'IA vraiment calcules / evites parce que la zone n'avait pas change (batterie). */
    @Volatile var computedRegions = 0L
    @Volatile var reusedRegions = 0L
}
