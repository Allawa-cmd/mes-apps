package com.focus.guard.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.focus.guard.Protection
import com.focus.guard.admin.Lockdown
import com.focus.guard.data.Store
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_SOS = "sos"

        /** Incremente quand on demande l'ecran SOS (depuis une page de blocage). */
        val sosRequests = MutableStateFlow(0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Fond toujours sombre : icones de la barre d'etat toujours claires.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra(EXTRA_SOS, false) == true) sosRequests.value += 1
        setContent { FocusTheme { FocusRoot() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SOS, false)) sosRequests.value += 1
    }

    override fun onResume() {
        super.onResume()
        // Remet en route ce qui doit tourner (filtre, verrou fort), hors du fil de l'interface.
        Protection.ensureVpnAsync(this)
        Lockdown.enforceAsync(this)
    }
}

enum class Screen { HOME, SOS, SETTINGS, REASONS, SITES, WORDS, APPS, PENDING, DIAGNOSTIC }

@Composable
fun FocusRoot() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            tick++
        }
    }
    CompositionLocalProvider(LocalTick provides tick) {
        val refresh = rememberRefresh()
        val onboardingDone = remember(refresh) { Store.onboardingDone }
        val enabled = remember(refresh) { Store.protectionEnabled }
        when {
            !onboardingDone -> OnboardingScreen(onFinished = {
                Store.startStreakIfNeeded()
                Store.onboardingDone = true
            })
            !enabled -> DisabledScreen(onReenable = { Protection.reenable(ctx) })
            else -> MainNav()
        }
    }
}

@Composable
private fun MainNav() {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var openedFromHome by rememberSaveable { mutableStateOf(false) }
    var handledSos by rememberSaveable { mutableIntStateOf(0) }
    val sos by MainActivity.sosRequests.collectAsState()
    LaunchedEffect(sos) {
        if (sos > handledSos) {
            handledSos = sos
            screen = Screen.SOS
        }
    }
    val parent = when {
        screen == Screen.HOME || screen == Screen.SOS || screen == Screen.SETTINGS -> Screen.HOME
        openedFromHome -> Screen.HOME
        else -> Screen.SETTINGS
    }
    BackHandler(enabled = screen != Screen.HOME) { screen = parent }
    val back = { screen = parent }
    when (screen) {
        Screen.HOME -> HomeScreen(
            onSos = { screen = Screen.SOS },
            onSettings = { screen = Screen.SETTINGS },
            onRepair = { openedFromHome = true; screen = Screen.DIAGNOSTIC },
            onPending = { openedFromHome = true; screen = Screen.PENDING },
        )
        Screen.SOS -> SosScreen(onDone = back)
        Screen.SETTINGS -> SettingsScreen(onBack = back, onOpen = { openedFromHome = false; screen = it })
        Screen.REASONS -> ReasonsScreen(onBack = back)
        Screen.SITES -> SitesScreen(onBack = back)
        Screen.WORDS -> WordsScreen(onBack = back)
        Screen.APPS -> AppsScreen(onBack = back)
        Screen.PENDING -> PendingScreen(onBack = back)
        Screen.DIAGNOSTIC -> DiagnosticScreen(onBack = back)
    }
}
