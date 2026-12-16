package com.focus.guard.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.focus.guard.Protection
import com.focus.guard.admin.Guardian
import com.focus.guard.data.Store
import com.focus.guard.vpn.FocusVpnService
import kotlinx.coroutines.delay

private const val STEPS = 6

/** Premier lancement : une etape par autorisation, avec une coche verte quand c'est fait. */
@Composable
fun OnboardingScreen(onFinished: () -> Unit) {
    val ctx = LocalContext.current
    var step by rememberSaveable { mutableIntStateOf(0) }
    var poll by remember { mutableIntStateOf(0) }
    // Etat calcule hors du fil de l'interface ; "faux" tant qu'il n'est pas connu.
    val status = rememberStatus(poll to step)
        ?: Protection.Status(false, false, false, false, false, false, false)
    LaunchedEffect(step) {
        while (true) {
            delay(1000)
            poll++
        }
    }
    BackHandler(enabled = step > 0) { step-- }

    val saved = remember { Store.reasons }
    var r1 by rememberSaveable { mutableStateOf(saved.getOrElse(0) { "" }) }
    var r2 by rememberSaveable { mutableStateOf(saved.getOrElse(1) { "" }) }
    var r3 by rememberSaveable { mutableStateOf(saved.getOrElse(2) { "" }) }

    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) FocusVpnService.start(ctx)
    }

    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding().imePadding().padding(24.dp)) {
        LinearProgressIndicator(
            progress = { (step + 1f) / STEPS },
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
            color = Accent,
            trackColor = Surface2,
        )
        Spacer(Modifier.height(32.dp))
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (step) {
                0 -> StepText(
                    "Bienvenue sur Focus",
                    "Focus bloque les sites porno, floute les images et t'aide à tenir quand c'est dur.\n\n" +
                        "Tout se passe sur ton téléphone : aucune image, aucun site visité n'est envoyé en ligne.",
                )
                1 -> {
                    StepText("Pourquoi tu arrêtes ?", "Écris 1 à 3 raisons. Elles reviendront quand ce sera dur.")
                    ReasonField(r1, { r1 = it }, "Raison 1")
                    ReasonField(r2, { r2 = it }, "Raison 2 (facultatif)")
                    ReasonField(r3, { r3 = it }, "Raison 3 (facultatif)")
                }
                2 -> {
                    StepText(
                        "Filtre réseau",
                        "Bloque les sites porno sur tout le téléphone et force le mode sûr de Google et YouTube.\n\n" +
                            "Android va te demander d'autoriser une « connexion VPN » : c'est un filtre local. " +
                            "Ta navigation ne passe par aucun serveur de Focus.",
                    )
                    Panel { StatusLine("Filtre réseau", status.vpn || status.vpnPrepared) }
                }
                3 -> {
                    StepText(
                        "Lecture de l'écran",
                        "Permet de flouter les images, d'afficher la page de blocage et de bloquer les recherches.\n\n" +
                            "Dans les réglages : Applications installées → Focus → Activer.\n" +
                            "Si l'option est grisée : Paramètres → Applications → Focus → ⋮ → Autoriser les paramètres restreints.",
                    )
                    Panel { StatusLine("Lecture de l'écran", status.accessibilityEnabled) }
                }
                4 -> {
                    StepText(
                        "Batterie",
                        "Empêche Samsung de mettre Focus en veille.\n\n" +
                            "Ensuite, par sécurité : Paramètres → Batterie → Limites d'utilisation en arrière-plan → " +
                            "Applications jamais en veille → ajoute Focus.",
                    )
                    Panel { StatusLine("Batterie sans restriction", status.battery, okText = "OK", koText = "À régler") }
                }
                else -> {
                    StepText(
                        "Verrou fort",
                        "Empêche la désinstallation, le mode sécurisé, la réinitialisation et le changement d'heure. " +
                            "Il s'active depuis ton PC avec le script installer-focus.ps1 (voir le guide).",
                    )
                    Panel { StatusLine("Verrou fort", status.deviceOwner, okText = "Actif", koText = "Inactif") }
                    if (!status.deviceOwner) {
                        Text(
                            "Sans verrou fort, Focus peut être désinstallé. Tu pourras l'activer plus tard.",
                            color = Warn, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (step) {
                0 -> PrimaryButton("Commencer", onClick = { step = 1 })
                1 -> PrimaryButton(
                    "Continuer",
                    enabled = listOf(r1, r2, r3).any { it.isNotBlank() },
                    onClick = {
                        Store.reasons = listOf(r1, r2, r3)
                        step = 2
                    },
                )
                2 -> {
                    if (!status.vpn) {
                        SecondaryButton("Activer le filtre", onClick = {
                            val i = VpnService.prepare(ctx)
                            if (i != null) vpnLauncher.launch(i) else FocusVpnService.start(ctx)
                        })
                    }
                    PrimaryButton("Continuer", enabled = status.vpn || status.vpnPrepared, onClick = { step = 3 })
                }
                3 -> {
                    if (!status.accessibilityEnabled) {
                        if (Guardian.canWriteSecureSettings(ctx)) {
                            SecondaryButton("Activer", onClick = { Guardian.ensureAccessibility(ctx) })
                        } else {
                            SecondaryButton("Ouvrir les réglages", onClick = {
                                ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            })
                        }
                    }
                    PrimaryButton("Continuer", enabled = status.accessibilityEnabled, onClick = { step = 4 })
                }
                4 -> {
                    if (!status.battery) {
                        SecondaryButton("Autoriser", onClick = { requestBatteryExemption(ctx) })
                    }
                    PrimaryButton(if (status.battery) "Continuer" else "Passer pour l'instant", onClick = { step = 5 })
                }
                else -> PrimaryButton("Terminer", onClick = onFinished)
            }
        }
    }
}

@Composable
private fun StepText(title: String, body: String) {
    Text(title, style = MaterialTheme.typography.headlineMedium, color = TextMain)
    Text(body, style = MaterialTheme.typography.bodyLarge, color = TextMuted)
}

@Composable
private fun ReasonField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 120) onChange(it) },
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
    )
}

fun requestBatteryExemption(ctx: android.content.Context) {
    try {
        @Suppress("BatteryLife")
        ctx.startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: Throwable) {
        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
