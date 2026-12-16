package com.focus.guard.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Bg = Color(0xFF0F1214)
val Surface1 = Color(0xFF171B1F)
val Surface2 = Color(0xFF1F252A)
val Accent = Color(0xFF3FBF7F)
val OnAccent = Color(0xFF05140C)
val TextMain = Color(0xFFE8ECEF)
val TextMuted = Color(0xFF8E989F)
val Warn = Color(0xFFF2A541)
val Line = Color(0xFF2A3238)

private val scheme = darkColorScheme(
    primary = Accent,
    onPrimary = OnAccent,
    secondary = Accent,
    onSecondary = OnAccent,
    background = Bg,
    onBackground = TextMain,
    surface = Surface1,
    onSurface = TextMain,
    surfaceVariant = Surface2,
    onSurfaceVariant = TextMuted,
    surfaceContainerHigh = Surface2,
    error = Warn,
    outline = Line,
)

private val base = Typography()
private val typography = base.copy(
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    bodyLarge = base.bodyLarge.copy(lineHeight = 24.sp),
)

val CounterStyle = TextStyle(fontSize = 112.sp, fontWeight = FontWeight.Bold, letterSpacing = (-4).sp, lineHeight = 112.sp)

@Composable
fun FocusTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
