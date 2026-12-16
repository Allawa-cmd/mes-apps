package com.focus.guard.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.focus.guard.data.Messages
import com.focus.guard.data.Store
import kotlinx.coroutines.delay
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Durees d'animation prises telles quelles, quel que soit le reglage "animations" du telephone. */
private object FullSpeed : MotionDurationScale {
    override val scaleFactor: Float get() = 1f
}

/** "J'ai envie" : 2 minutes de respiration guidee, tes raisons et ton record. */
@Composable
fun SosScreen(onDone: () -> Unit) {
    val refresh = rememberRefresh()
    val reasons = remember(refresh) { Store.reasons }
    val days = remember(refresh) { Store.currentDays() }
    val record = remember(refresh) { Store.recordDays }
    val total = 120_000L
    var remaining by remember { mutableLongStateOf(total) }
    var phase by remember { mutableStateOf("Inspire") }
    val scale = remember { Animatable(0.55f) }
    val finished = remaining <= 0L

    LaunchedEffect(Unit) {
        val start = SystemClock.elapsedRealtime()
        launch {
            while (true) {
                remaining = (total - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(0L)
                if (remaining == 0L) break
                delay(250)
            }
        }
        // Avec les animations du telephone coupees ("Supprimer les animations"), le cercle sauterait d'un coup et
        // le guide resterait sur "Bloque" : ici, les durees sont toujours respectees.
        withContext(FullSpeed) {
            while (remaining > 0L) {
                phase = "Inspire"
                scale.animateTo(1f, tween(4000, easing = LinearEasing))
                if (remaining <= 0L) break
                phase = "Bloque"
                delay(4000)
                if (remaining <= 0L) break
                phase = "Expire"
                scale.animateTo(0.55f, tween(6000, easing = LinearEasing))
            }
            phase = "C'est passé"
            scale.animateTo(0.8f, tween(800))
        }
    }

    Column(
        Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (finished) "Bravo. Tu as tenu." else "Respire avec le cercle",
            style = MaterialTheme.typography.titleLarge, color = TextMain,
        )
        Spacer(Modifier.height(24.dp))
        Box(Modifier.size(250.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                    }
                    .clip(CircleShape)
                    .background(Accent.copy(alpha = 0.16f))
                    .border(2.dp, Accent.copy(alpha = 0.7f), CircleShape),
            )
            Text(phase, style = MaterialTheme.typography.headlineMedium, color = TextMain)
        }
        Spacer(Modifier.height(12.dp))
        val sec = (remaining + 999) / 1000
        Text("${sec / 60}:${(sec % 60).toString().padStart(2, '0')}", color = TextMuted, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(20.dp))
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (reasons.isNotEmpty()) {
                Text("Tes raisons", color = TextMuted, style = MaterialTheme.typography.labelLarge)
                reasons.forEach { Panel { Text("« $it »", color = TextMain, style = MaterialTheme.typography.bodyLarge) } }
            }
            Text(
                if (days >= 1) "Tu tiens depuis ${Messages.daysLabel(days)}. Ton record : ${Messages.daysLabel(record)}."
                else "Chaque heure compte. Ton record : ${Messages.daysLabel(record)}.",
                color = TextMuted, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        PrimaryButton(if (finished) "Retour" else "J'ai tenu, je sors", onClick = onDone)
    }
}
