package io.androidasaagent.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import io.androidasaagent.app.core.AccentTheme
import io.androidasaagent.app.core.ThemeMode

private data class AccentPalette(
    val darkPrimary: Color,
    val darkOnPrimary: Color,
    val darkContainer: Color,
    val darkOnContainer: Color,
    val darkSecondary: Color,
    val lightPrimary: Color,
    val lightContainer: Color,
    val lightOnContainer: Color,
    val lightSecondary: Color
)

private fun paletteFor(accent: AccentTheme): AccentPalette = when (accent) {
    AccentTheme.CYAN -> AccentPalette(
        darkPrimary = Color(0xFF38BDF8),
        darkOnPrimary = Color(0xFF082F49),
        darkContainer = Color(0xFF0C4A6E),
        darkOnContainer = Color(0xFFE0F2FE),
        darkSecondary = Color(0xFFA78BFA),
        lightPrimary = Color(0xFF0284C7),
        lightContainer = Color(0xFFE0F2FE),
        lightOnContainer = Color(0xFF0C4A6E),
        lightSecondary = Color(0xFF6D28D9)
    )
    AccentTheme.INDIGO -> AccentPalette(
        darkPrimary = Color(0xFF818CF8),
        darkOnPrimary = Color(0xFF1E1B4B),
        darkContainer = Color(0xFF312E81),
        darkOnContainer = Color(0xFFE0E7FF),
        darkSecondary = Color(0xFF38BDF8),
        lightPrimary = Color(0xFF4F46E5),
        lightContainer = Color(0xFFE0E7FF),
        lightOnContainer = Color(0xFF1E1B4B),
        lightSecondary = Color(0xFF0284C7)
    )
    AccentTheme.EMERALD -> AccentPalette(
        darkPrimary = Color(0xFF34D399),
        darkOnPrimary = Color(0xFF022C22),
        darkContainer = Color(0xFF065F46),
        darkOnContainer = Color(0xFFD1FAE5),
        darkSecondary = Color(0xFF38BDF8),
        lightPrimary = Color(0xFF059669),
        lightContainer = Color(0xFFD1FAE5),
        lightOnContainer = Color(0xFF064E3B),
        lightSecondary = Color(0xFF0284C7)
    )
    AccentTheme.AMBER -> AccentPalette(
        darkPrimary = Color(0xFFFBBF24),
        darkOnPrimary = Color(0xFF451A03),
        darkContainer = Color(0xFF78350F),
        darkOnContainer = Color(0xFFFEF3C7),
        darkSecondary = Color(0xFFFB7185),
        lightPrimary = Color(0xFFD97706),
        lightContainer = Color(0xFFFEF3C7),
        lightOnContainer = Color(0xFF78350F),
        lightSecondary = Color(0xFFE11D48)
    )
}

@Composable
fun AgentTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    accentTheme: AccentTheme = AccentTheme.CYAN,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    val amoled = themeMode == ThemeMode.AMOLED
    val p = paletteFor(accentTheme)

    val colors = if (useDark) {
        darkColorScheme(
            primary = p.darkPrimary,
            onPrimary = p.darkOnPrimary,
            primaryContainer = p.darkContainer,
            onPrimaryContainer = p.darkOnContainer,
            secondary = p.darkSecondary,
            background = if (amoled) Color(0xFF000000) else Color(0xFF0B0F17),
            surface = if (amoled) Color(0xFF080A0F) else Color(0xFF111827),
            surfaceVariant = if (amoled) Color(0xFF131722) else Color(0xFF1E293B),
            onSurface = Color(0xFFF1F5F9),
            onSurfaceVariant = Color(0xFF94A3B8),
            outline = Color(0xFF334155)
        )
    } else {
        lightColorScheme(
            primary = p.lightPrimary,
            onPrimary = Color.White,
            primaryContainer = p.lightContainer,
            onPrimaryContainer = p.lightOnContainer,
            secondary = p.lightSecondary,
            background = Color(0xFFF8FAFC),
            surface = Color.White,
            surfaceVariant = Color(0xFFF1F5F9),
            onSurface = Color(0xFF0F172A),
            onSurfaceVariant = Color(0xFF475569),
            outline = Color(0xFFCBD5E1)
        )
    }

    MaterialTheme(colorScheme = colors, content = content)
}
