package com.tonnamstudio.golauncher.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val GoDarkBg = Color(0xFF090B10)
val GoSidebarBg = Color(0xFF0D1017)
val GoCardBg = Color(0xFF101521)
val GoCardBorder = Color(0xFF1E293B)
val GoEmerald = Color(0xFF10B981)
val GoCyan = Color(0xFF06B6D4)
val GoAmber = Color(0xFFF59E0B)
val GoRose = Color(0xFFF43F5E)

private val GoColorScheme = darkColorScheme(
    primary = GoEmerald,
    onPrimary = Color(0xFF04130E),
    secondary = GoCyan,
    onSecondary = Color(0xFF03151A),
    background = GoDarkBg,
    onBackground = Color(0xFFF1F5F9),
    surface = GoCardBg,
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF151C2C),
    outline = GoCardBorder,
    error = GoRose
)

@Composable
fun GoLauncherTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = GoColorScheme,
        content = content
    )
}
