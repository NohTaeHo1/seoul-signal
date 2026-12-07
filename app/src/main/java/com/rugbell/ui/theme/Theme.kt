package com.rugbell.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object RugbellColors {
    val bg = Color(0xFF0E1116)
    val surface = Color(0xFF171B22)
    val surfaceVariant = Color(0xFF232935)
    val text = Color(0xFFE8EDF5)
    val muted = Color(0xFF9AA4B2)
    val accent = Color(0xFFFFB547)
    val alarm = Color(0xFFFF5D5D)
    val watch = Color(0xFFFFB547)
    val ok = Color(0xFF4CD6A1)
    val up = Color(0xFF4CD6A1)
    val down = Color(0xFFFF5D5D)
}

private val Scheme = darkColorScheme(
    primary = RugbellColors.accent,
    onPrimary = Color(0xFF1A1200),
    secondary = RugbellColors.ok,
    background = RugbellColors.bg,
    onBackground = RugbellColors.text,
    surface = RugbellColors.surface,
    onSurface = RugbellColors.text,
    surfaceVariant = RugbellColors.surfaceVariant,
    onSurfaceVariant = RugbellColors.muted,
    error = RugbellColors.alarm,
)

/** Always dark: an alarm app is often opened at night. */
@Composable
fun RugbellTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Typography(), content = content)
}
