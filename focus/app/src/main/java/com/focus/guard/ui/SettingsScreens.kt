package com.focus.guard.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.focus.core.DomainMatcher
import com.focus.core.KeywordFilter
import com.focus.guard.BuildConfig
import com.focus.guard.Protection
import com.focus.guard.admin.Guardian
import com.focus.guard.admin.Lockdown
import com.focus.guard.data.PendingChange
import com.focus.guard.data.Store
import com.focus.guard.filter.BlockLog
import com.focus.guard.filter.Filters
import com.focus.guard.vpn.FocusVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// ---------- Reglages ----------

@Composable
fun SettingsScreen(onBack: () -> Unit, onOpen: (Screen) -> Unit) {
    val refresh = rememberRefresh()
    val sites = remember(refresh) { Store.customDomains.size }
    val words = remember(refresh) { Store.customKeywords.size }
    val apps = remember(refresh) { Store.blockedApps.size }
    val pending = remember(refresh) { Store.pending() }
    val status = rememberStatus()
    val owner = status?.deviceOwner ?: false
    val admin = status?.admin ?: false
    val guard = status?.accessibilityRunning ?: false
    val ctx = LocalContext.current
    var confirmDisable by remember { mutableStateOf(false) }
    val disableRequested = pending.any { it.type == PendingChange.DISABLE }

    ScreenScaffold("Réglages", onBack) {
        NavRow("Mes raisons", "Affichées quand c'est dur") { onOpen(Screen.REASONS) }
        NavRow("Sites bloqués", if (sites == 0) "Ajoute tes propres sites" else "$sites ajouté${if (sites > 1) "s" else ""} par toi") { onOpen(Screen.SITES) }
        NavRow("Mots bloqués", if (words == 0) "Ajoute tes propres déclencheurs" else "$words ajouté${if (words > 1) "s" else ""} par toi") { onOpen(Screen.WORDS) }
        NavRow("Applications bloquées", if (apps == 0) "Bloque une appli entière" else "$apps bloquée${if (apps > 1) "s" else ""} par toi") { onOpen(Screen.APPS) }
        NavRow("Modifications en attente", if (pending.isEmpty()) "Aucune" else "${pending.size} en attente") { onOpen(Screen.PENDING) }
        NavRow("Diagnostic", "État de chaque protection") { onOpen(Screen.DIAGNOSTIC) }
        Panel {
            if (owner) {
                StatusLine("Verrou fort", true, okText = "Actif", koText = "Inactif")
                Text(
                    "Désinstallation, mode sécurisé, réinitialisation, changement d'heure et autres VPN sont bloqués.",
                    color = TextMuted, style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                StatusLine("Verrou", admin && guard, okText = "Moyen", koText = "Incomplet")
                Text(
                    when {
                        !guard -> "La lecture de l'écran doit être active pour que Focus se défende."
                        !admin -> "Il manque la protection contre la désinstallation."
                        else -> "Les pages pour désinstaller Focus, l'arrêter, lui retirer l'administrateur ou couper sa " +
                            "lecture d'écran et son VPN se referment. L'heure automatique et le DNS privé sont imposés."
                    },
                    color = TextMuted, style = MaterialTheme.typography.bodyMedium,
                )
                if (!admin) {
                    SecondaryButton("Empêcher la désinstallation", onClick = {
                        runCatching { ctx.startActivity(Lockdown.requestAdminIntent(ctx)) }
                    })
                }
                Text(
                    "Verrou fort (bloque aussi le mode sécurisé et la réinitialisation) : depuis ton PC, téléphone sans comptes.",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        SecondaryButton(
            if (disableRequested) "Désactivation déjà demandée" else "Désactiver la protection",
            onClick = { confirmDisable = true },
            enabled = !disableRequested,
            color = Warn,
        )
        Text(
            "Désactiver demande 24 h d'attente, puis une confirmation. Sortie de secours : uniquement depuis ton PC.",
            color = TextMuted, style = MaterialTheme.typography.bodySmall,
        )
    }

    if (confirmDisable) {
        AlertDialog(
            onDismissRequest = { confirmDisable = false },
            containerColor = Surface1,
            title = { Text("Désactiver la protection ?", color = TextMain) },
            text = {
                Text(
                    "Ta demande sera prête dans 24 h. Tu devras alors revenir la confirmer.\n\nSouvent, l'envie est passée avant.",
                    color = TextMuted,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    Store.addPending(PendingChange.DISABLE, "all")
                    confirmDisable = false
                }) { Text("Lancer les 24 h", color = Warn) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisable = false }) { Text("Annuler", color = Accent, fontWeight = FontWeight.Bold) }
            },
        )
    }
}

// ---------- Raisons ----------

@Composable
fun ReasonsScreen(onBack: () -> Unit) {
    val saved = remember { Store.reasons }
    var r1 by rememberSaveable { mutableStateOf(saved.getOrElse(0) { "" }) }
    var r2 by rememberSaveable { mutableStateOf(saved.getOrElse(1) { "" }) }
    var r3 by rememberSaveable { mutableStateOf(saved.getOrElse(2) { "" }) }
    ScreenScaffold("Mes raisons", onBack) {
        Text("Elles s'affichent dans « J'ai envie » et parfois sur les images floutées.", color = TextMuted)
        listOf(Triple(r1, "Raison 1", 0), Triple(r2, "Raison 2", 1), Triple(r3, "Raison 3", 2)).forEach { (value, label, i) ->
            OutlinedTextField(
                value = value,
                onValueChange = { v ->
                    if (v.length <= 120) when (i) {
                        0 -> r1 = v
                        1 -> r2 = v
                        else -> r3 = v
                    }
                },
                label = { Text(label) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            )
        }
        PrimaryButton("Enregistrer", enabled = listOf(r1, r2, r3).any { it.isNotBlank() }, onClick = {
            Store.reasons = listOf(r1, r2, r3)
            onBack()
        })
    }
}

// ---------- Sites ----------

@Composable
fun SitesScreen(onBack: () -> Unit) {
    val refresh = rememberRefresh()
    val domains = remember(refresh) { Store.customDomains.sorted() }
    val pending = remember(refresh) { Store.pending().filter { it.type == PendingChange.REMOVE_DOMAIN }.associateBy { it.value } }
    var input by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    ScreenScaffold("Sites bloqués", onBack) {
        Text(
            "Les sites porno connus sont déjà bloqués. Ajoute ici d'autres sites : ils sont bloqués tout de suite. En retirer un prend 24 h.",
            color = TextMuted,
        )
        OutlinedTextField(
            value = input,
            onValueChange = {
                input = it
                error = null
            },
            label = { Text("ex. reddit.com") },
            singleLine = true,
            isError = error != null,
            supportingText = error?.let { e -> { Text(e) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
        )
        PrimaryButton("Ajouter", enabled = input.isNotBlank(), onClick = {
            val d = DomainMatcher.normalize(input)
            if (d == null || !d.contains('.')) {
                error = "Adresse invalide"
            } else {
                Store.customDomains = Store.customDomains + d
                Filters.refreshCustom()
                input = ""
            }
        })
        domains.forEach { d ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Surface1).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(d, color = TextMain, modifier = Modifier.weight(1f))
                val p = pending[d]
                if (p != null) {
                    Text(
                        if (p.isReady()) "Prêt à retirer" else "Retrait dans ${formatRemaining(p.readyAt - System.currentTimeMillis())}",
                        color = Warn, style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    TextButton(onClick = { Store.addPending(PendingChange.REMOVE_DOMAIN, d) }) {
                        Text("Retirer (24 h)", color = TextMuted)
                    }
                }
            }
        }
    }
}

// ---------- Mots ----------

@Composable
fun WordsScreen(onBack: () -> Unit) {
    val refresh = rememberRefresh()
    val words = remember(refresh) { Store.customKeywords.sorted() }
    val pending = remember(refresh) { Store.pending().filter { it.type == PendingChange.REMOVE_KEYWORD }.associateBy { it.value } }
    var input by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    ScreenScaffold("Mots bloqués", onBack) {
        Text(
            "Les recherches porno connues sont déjà bloquées. Ajoute ici ce qui te déclenche, toi : un nom, un pseudo, " +
                "un hashtag, une expression. Une recherche qui le contient est bloquée tout de suite, dans les " +
                "navigateurs et dans les champs de recherche des applis. En retirer un prend 24 h.",
            color = TextMuted,
        )
        OutlinedTextField(
            value = input,
            onValueChange = {
                input = it
                error = null
            },
            label = { Text("Mot ou expression") },
            singleLine = true,
            isError = error != null,
            supportingText = error?.let { e -> { Text(e) } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
        )
        PrimaryButton("Ajouter", enabled = input.isNotBlank(), onClick = {
            val w = KeywordFilter.normalizeCustom(input)
            if (w == null) {
                error = "3 lettres au minimum"
            } else {
                Store.customKeywords = Store.customKeywords + w
                Filters.refreshCustom()
                input = ""
            }
        })
        Text("Le mot entier est bloqué, pas les mots qui le contiennent.", color = TextMuted, style = MaterialTheme.typography.bodySmall)
        words.forEach { w ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Surface1).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(w, color = TextMain, modifier = Modifier.weight(1f))
                val p = pending[w]
                if (p != null) {
                    Text(
                        if (p.isReady()) "Prêt à retirer" else "Retrait dans ${formatRemaining(p.readyAt - System.currentTimeMillis())}",
                        color = Warn, style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    TextButton(onClick = { Store.addPending(PendingChange.REMOVE_KEYWORD, w) }) {
                        Text("Retirer (24 h)", color = TextMuted)
                    }
                }
            }
        }
    }
}

// ---------- Applications ----------

class AppEntry(val pkg: String, val label: String, val icon: ImageBitmap?)

private val NEVER_BLOCK = setOf(
    "com.android.settings", "com.sec.android.app.launcher", "com.samsung.android.dialer",
    "com.google.android.dialer", "com.android.phone", "com.android.vending",
)

private fun loadApps(ctx: Context): List<AppEntry> {
    val pm = ctx.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(launcher, 0)
        .map { it.activityInfo.packageName }
        .distinct()
        .filter { it != ctx.packageName && it !in NEVER_BLOCK }
        .mapNotNull { pkg ->
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                val icon = runCatching { pm.getApplicationIcon(ai).toBitmap(96, 96).asImageBitmap() }.getOrNull()
                AppEntry(pkg, pm.getApplicationLabel(ai).toString(), icon)
            } catch (_: Throwable) {
                null
            }
        }
        .sortedBy { it.label.lowercase() }
}

fun appLabel(ctx: Context, pkg: String): String = try {
    val pm = ctx.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
} catch (_: Throwable) {
    pkg
}

@Composable
fun AppsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val refresh = rememberRefresh()
    val apps by produceState<List<AppEntry>?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { loadApps(ctx) }
    }
    val blocked = remember(refresh) { Store.blockedApps }
    val pending = remember(refresh) { Store.pending().filter { it.type == PendingChange.REMOVE_APP }.associateBy { it.value } }
    val auto by produceState(initialValue = emptyList<String>(), refresh) {
        value = withContext(Dispatchers.IO) { (Lockdown.bypassCache - blocked).map { appLabel(ctx, it) }.sorted() }
    }
    var query by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour", tint = TextMain) }
            Text("Applications bloquées", style = MaterialTheme.typography.titleLarge, color = TextMain)
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text("Bloquer une appli est immédiat. La débloquer prend 24 h.", color = TextMuted)
            }
            if (auto.isNotEmpty()) {
                item {
                    Panel {
                        Text("Bloquées automatiquement", color = TextMain, fontWeight = FontWeight.SemiBold)
                        Text(auto.joinToString(", "), color = TextMuted, style = MaterialTheme.typography.bodyMedium)
                        Text("Navigateurs autres que Chrome et Samsung Internet, VPN et outils de contournement.", color = TextMuted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Rechercher une appli") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                )
            }
            val list = apps
            if (list == null) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Accent)
                    }
                }
            } else {
                val shown = list.filter { query.isBlank() || it.label.contains(query, ignoreCase = true) }
                    .sortedByDescending { it.pkg in blocked }
                items(shown, key = { it.pkg }) { app ->
                    val isBlocked = app.pkg in blocked
                    val p = pending[app.pkg]
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Surface1).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (app.icon != null) {
                            Image(app.icon, contentDescription = null, modifier = Modifier.size(36.dp))
                        } else {
                            Spacer(Modifier.size(36.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(app.label, color = TextMain)
                            if (p != null) {
                                Text(
                                    if (p.isReady()) "Déblocage prêt (Modifications en attente)" else "Déblocage dans ${formatRemaining(p.readyAt - System.currentTimeMillis())}",
                                    color = Warn, style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        Switch(
                            checked = isBlocked,
                            onCheckedChange = { on ->
                                if (on) {
                                    Store.blockedApps = Store.blockedApps + app.pkg
                                    Lockdown.enforceAsync(ctx)
                                } else if (p == null) {
                                    Store.addPending(PendingChange.REMOVE_APP, app.pkg)
                                }
                            },
                            colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = OnAccent),
                        )
                    }
                }
            }
        }
    }
}

// ---------- Modifications en attente ----------

@Composable
fun PendingScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val refresh = rememberRefresh()
    val list = remember(refresh) { Store.pending() }
    var confirm by remember { mutableStateOf<PendingChange?>(null) }

    ScreenScaffold("Modifications en attente", onBack) {
        Text(
            "Chaque assouplissement attend 24 h. Ensuite, tu as 24 h pour le confirmer, sinon il est annulé.",
            color = TextMuted,
        )
        if (list.isEmpty()) Text("Aucune modification en attente.", color = TextMain)
        list.forEach { c ->
            Panel {
                Text(describe(ctx, c), color = TextMain, style = MaterialTheme.typography.titleMedium)
                val now = System.currentTimeMillis()
                if (c.isReady(now)) {
                    Text("Prêt. Expire dans ${formatRemaining(c.expiresAt - now)}.", color = Accent)
                    PrimaryButton(if (c.type == PendingChange.DISABLE) "Désactiver maintenant" else "Appliquer", onClick = {
                        if (c.type == PendingChange.DISABLE) confirm = c else Protection.applyPending(ctx, c)
                    })
                } else {
                    Text("Disponible dans ${formatRemaining(c.readyAt - now)}.", color = Warn)
                }
                SecondaryButton("Annuler la demande", onClick = { Store.removePending(c.id) })
            }
        }
    }

    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            containerColor = Surface1,
            title = { Text("Dernière étape", color = TextMain) },
            text = { Text("Focus va arrêter de bloquer les sites et les images. Tu es sûr ?", color = TextMuted) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    Protection.applyPending(ctx, c)
                }) { Text("Oui, désactiver", color = Warn) }
            },
            dismissButton = {
                TextButton(onClick = {
                    confirm = null
                    Store.removePending(c.id)
                }) { Text("Non, je garde Focus", color = Accent, fontWeight = FontWeight.Bold) }
            },
        )
    }
}

private fun describe(ctx: Context, c: PendingChange) = when (c.type) {
    PendingChange.REMOVE_DOMAIN -> "Retirer le site ${c.value}"
    PendingChange.REMOVE_KEYWORD -> "Retirer le mot « ${c.value} »"
    PendingChange.REMOVE_APP -> "Débloquer ${appLabel(ctx, c.value)}"
    else -> "Désactiver la protection"
}

// ---------- Diagnostic ----------

@Composable
fun DiagnosticScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val refresh = rememberRefresh()
    val status = rememberStatus() ?: Protection.Status(false, false, false, false, false, false, false)
    val latest = remember(refresh) { BlockLog.latest(6) }
    val time = remember { SimpleDateFormat("HH:mm", Locale.FRANCE) }
    val day = remember { SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE) }
    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) FocusVpnService.start(ctx)
    }

    ScreenScaffold("Diagnostic", onBack) {
        Panel {
            StatusLine("Filtre réseau", status.vpn)
            Text("Sites porno bloqués, Google et YouTube en mode sûr.", color = TextMuted, style = MaterialTheme.typography.bodySmall)
            FocusVpnService.lastError?.let { if (!status.vpn) Text(it, color = Warn, style = MaterialTheme.typography.bodySmall) }
            if (!status.vpn) {
                SecondaryButton("Activer le filtre", onClick = {
                    val i = VpnService.prepare(ctx)
                    if (i != null) vpnLauncher.launch(i) else FocusVpnService.start(ctx)
                })
            }
        }
        Panel {
            StatusLine(
                "Lecture de l'écran", status.accessibilityEnabled && status.accessibilityRunning,
                koText = if (status.accessibilityEnabled) "Redémarrage…" else "À activer",
            )
            Text("Floutage des images, page de blocage, recherches.", color = TextMuted, style = MaterialTheme.typography.bodySmall)
            // Lecture d'ecran "active" mais captures refusees par Android : rien n'est analyse, et rien d'autre ne le dit.
            Store.captureError?.let {
                Text("Captures d'écran refusées par Android ($it) : les images ne sont pas analysées.", color = Warn, style = MaterialTheme.typography.bodySmall)
            }
            if (!status.accessibilityEnabled) {
                SecondaryButton(if (Guardian.canWriteSecureSettings(ctx)) "Activer" else "Ouvrir les réglages", onClick = {
                    if (Guardian.canWriteSecureSettings(ctx)) {
                        Guardian.ensureAccessibility(ctx)
                    } else {
                        ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                })
            }
        }
        Panel {
            StatusLine(
                "IA de détection", status.modelReady, okText = "Prête",
                koText = if (Store.modelError != null) "Erreur" else "En attente",
            )
            Text(
                "Analyses : ${Store.analysesCount} · temps moyen : ${Store.avgInferenceMs.roundToInt()} ms",
                color = TextMuted, style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Fausses alertes évitées par la double vérification : ${Store.rejectedCount}",
                color = TextMuted, style = MaterialTheme.typography.bodySmall,
            )
            val regions = Store.computedRegions + Store.reusedRegions
            if (regions > 0) {
                Text(
                    "Calculs évités (zone d'écran inchangée) : ${(100 * Store.reusedRegions / regions).toInt()} %",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                "Reconnaissance homme / femme (physiques masculins protégés) : ${if (Store.faceModelReady) "active" else "inactive"}",
                color = TextMuted, style = MaterialTheme.typography.bodySmall,
            )
            Store.lastDetection?.let {
                val kind = if (it.contains("EXPOSED") && !it.contains("BELLY")) "nudité" else "contenu suggestif"
                Text("Dernière détection : $kind à ${time.format(Date(Store.lastDetectionAt))}", color = TextMuted, style = MaterialTheme.typography.bodySmall)
            }
            if (Store.lastAnalysisAt > 0) {
                Text("Dernière analyse : ${time.format(Date(Store.lastAnalysisAt))}", color = TextMuted, style = MaterialTheme.typography.bodySmall)
            }
            Store.modelError?.let { Text(it, color = Warn, style = MaterialTheme.typography.bodySmall) }
        }
        Panel {
            Text("Arrêts de Focus", color = TextMain, fontWeight = FontWeight.SemiBold)
            val exits = remember(refresh) { Protection.recentExits(ctx) }
            if (exits.isEmpty()) {
                Text("Aucun arrêt anormal enregistré.", color = TextMuted, style = MaterialTheme.typography.bodySmall)
            } else {
                Text(
                    "Si Focus s'arrête, le filtre et le floutage s'arrêtent avec lui jusqu'à son redémarrage (1 à 2 s d'ordinaire).",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall,
                )
                exits.forEach { (at, why) ->
                    Text("${day.format(Date(at))} · $why", color = Warn, style = MaterialTheme.typography.bodySmall)
                }
            }
            Store.lastCrash?.split('|')?.takeIf { it.size >= 4 }?.let { c ->
                val at = c[0].toLongOrNull() ?: 0L
                Text(
                    "Dernière erreur notée : ${day.format(Date(at))} · ${c[2]} (${c[3]}, fil ${c[1]})",
                    color = TextMuted, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Panel {
            StatusLine("Verrou fort", status.deviceOwner, okText = "Actif", koText = "Inactif")
            Text(
                if (status.deviceOwner) "Applis mises en pause : ${Store.suspendedByUs.size}"
                else "À activer depuis ton PC : script installer-focus.ps1.",
                color = TextMuted, style = MaterialTheme.typography.bodySmall,
            )
            StatusLine("Verrou moyen", status.admin && status.accessibilityRunning, okText = "Actif", koText = "Incomplet")
            val tampers = Store.tamperCount
            val last = Store.lastTamper?.split('|')
            Text(
                "Administrateur : ${if (status.admin) "oui" else "non"} · Pages refermées : $tampers" +
                    (if (last != null && last.size == 2) "\nDernière : ${last[1]}, ${time.format(Date(last[0].toLongOrNull() ?: 0L))}" else ""),
                color = TextMuted, style = MaterialTheme.typography.bodySmall,
            )
        }
        Panel {
            StatusLine("Batterie sans restriction", status.battery, okText = "OK", koText = "À régler")
            Text(
                "Samsung : Paramètres → Batterie → Limites d'utilisation en arrière-plan → Applications jamais en veille → ajoute Focus.",
                color = TextMuted, style = MaterialTheme.typography.bodySmall,
            )
            if (!status.battery) SecondaryButton("Autoriser", onClick = { requestBatteryExemption(ctx) })
        }
        Panel {
            Text("Derniers sites bloqués", color = TextMain, fontWeight = FontWeight.SemiBold)
            if (latest.isEmpty()) Text("Aucun pour l'instant.", color = TextMuted, style = MaterialTheme.typography.bodySmall)
            latest.forEach { (d, t) -> Text("$d · ${time.format(Date(t))}", color = TextMuted, style = MaterialTheme.typography.bodySmall) }
        }
        Text("Focus ${BuildConfig.VERSION_NAME}", color = TextMuted, style = MaterialTheme.typography.bodySmall)
    }
}

// ---------- Protection desactivee ----------

@Composable
fun DisabledScreen(onReenable: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Protection désactivée", style = MaterialTheme.typography.headlineMedium, color = TextMain)
        Spacer(Modifier.height(16.dp))
        Text(
            "Focus ne bloque plus rien. Tu peux le désinstaller depuis Paramètres → Applications → Focus.\n\n" +
                "Si tu changes d'avis, tu peux tout réactiver ici. Le verrou fort, lui, se remet depuis ton PC.",
            color = TextMuted, style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.height(32.dp))
        PrimaryButton("Réactiver la protection", onClick = onReenable)
    }
}
