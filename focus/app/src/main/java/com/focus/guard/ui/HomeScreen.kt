package com.focus.guard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.focus.guard.data.Messages
import com.focus.guard.data.PendingChange
import com.focus.guard.data.Store

@Composable
fun HomeScreen(onSos: () -> Unit, onSettings: () -> Unit, onRepair: () -> Unit, onPending: () -> Unit) {
    val refresh = rememberRefresh()
    val status = rememberStatus()
    val allOk = status?.allOk ?: true
    val days = remember(refresh) { Store.currentDays() }
    val record = remember(refresh) { Store.recordDays }
    val week = remember(refresh) { Store.weekStats() }
    val pending = remember(refresh) { Store.pending() }
    var confirmRelapse by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(Surface1).clickable(onClick = onRepair)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusDot(allOk)
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        status == null -> "Vérification…"
                        allOk -> "Protection active"
                        else -> "Protection incomplète"
                    },
                    color = if (allOk) TextMain else Warn,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onSettings) {
                Icon(Icons.Filled.Settings, contentDescription = "Réglages", tint = TextMuted)
            }
        }

        if (pending.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            val disable = pending.firstOrNull { it.type == PendingChange.DISABLE }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Surface1).clickable(onClick = onPending)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    if (disable != null) {
                        if (disable.isReady()) "Désactivation prête : touche pour confirmer ou annuler"
                        else "Désactivation demandée : prête dans ${formatRemaining(disable.readyAt - System.currentTimeMillis())}"
                    } else {
                        "${pending.size} modification${if (pending.size > 1) "s" else ""} en attente"
                    },
                    color = Warn,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        Spacer(Modifier.weight(1f))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$days", style = CounterStyle, color = TextMain)
            Text(if (days <= 1) "jour" else "jours", style = MaterialTheme.typography.titleLarge, color = TextMuted)
            Spacer(Modifier.height(10.dp))
            Text("Record : ${Messages.daysLabel(record)}", color = TextMuted, style = MaterialTheme.typography.bodyLarge)
        }
        Spacer(Modifier.height(32.dp))
        Panel {
            Text("Cette semaine", color = TextMuted, style = MaterialTheme.typography.labelLarge)
            Text(
                "${week.total} blocage${if (week.total > 1) "s" else ""}",
                color = TextMain, style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                "${week.sites} site${plural(week.sites)} · ${week.images} image${plural(week.images)} · " +
                    "${week.searches} recherche${plural(week.searches)}",
                color = TextMuted, style = MaterialTheme.typography.bodyMedium,
            )
        }
        Spacer(Modifier.weight(1f))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PrimaryButton("J'ai envie", onClick = onSos)
            TextButton(onClick = { confirmRelapse = true }, modifier = Modifier.fillMaxWidth()) {
                Text("J'ai rechuté", color = TextMuted, fontWeight = FontWeight.Medium)
            }
        }
    }

    if (confirmRelapse) {
        AlertDialog(
            onDismissRequest = { confirmRelapse = false },
            containerColor = Surface1,
            title = { Text("Remettre le compteur à zéro ?", color = TextMain) },
            text = {
                Text(
                    "Ce n'est pas un échec : ce qui compte, c'est de repartir. Ton record (${Messages.daysLabel(record)}) est gardé.",
                    color = TextMuted,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    Store.relapse()
                    confirmRelapse = false
                }) { Text("Je repars à zéro", color = Accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRelapse = false }) { Text("Annuler", color = TextMuted) }
            },
        )
    }
}

private fun plural(n: Int) = if (n > 1) "s" else ""
