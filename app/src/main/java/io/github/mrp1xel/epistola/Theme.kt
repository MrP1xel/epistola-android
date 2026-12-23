// SPDX-License-Identifier: LGPL-2.1-or-later
package io.github.mrp1xel.epistola

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density

class Palette(val id: String, val name: String, val dark: Boolean, bg: Long, surface: Long, text: Long, accent: Long, onAccent: Long) {
    val bg = Color(bg); val surface = Color(surface); val text = Color(text); val accent = Color(accent); val onAccent = Color(onAccent)
}

/** Les mêmes couleurs que les thèmes de geary-customized. */
val PALETTES = listOf(
    Palette("azure", "Azur", false, 0xFFEDF2F9, 0xFFFFFFFF, 0xFF1C2A3D, 0xFF1F6FD6, 0xFFFFFFFF),
    Palette("emerald", "Émeraude", false, 0xFFEBF5F0, 0xFFFFFFFF, 0xFF17332A, 0xFF0F7F5B, 0xFFFFFFFF),
    Palette("lavender", "Lavande", false, 0xFFF2EFFA, 0xFFFFFFFF, 0xFF2B2440, 0xFF7450C8, 0xFFFFFFFF),
    Palette("coral", "Corail", false, 0xFFFBF0EE, 0xFFFFFFFF, 0xFF3D2420, 0xFFC9473A, 0xFFFFFFFF),
    Palette("sand", "Sable", false, 0xFFF4EEE2, 0xFFFFFDF8, 0xFF3A3022, 0xFF96600F, 0xFFFFFFFF),
    Palette("graphite", "Graphite", true, 0xFF1F2023, 0xFF2A2B2F, 0xFFE6E6E8, 0xFF7DB0F5, 0xFF10192A),
    Palette("night", "Nuit", true, 0xFF141C2B, 0xFF1D2739, 0xFFDFE7F5, 0xFF5FA8FF, 0xFF0B1626),
    Palette("forest", "Forêt", true, 0xFF14211C, 0xFF1D2D26, 0xFFDEEBE4, 0xFF4CC796, 0xFF0A1F16),
    Palette("aubergine", "Aubergine", true, 0xFF211827, 0xFF2D2235, 0xFFECE2F2, 0xFFCB95EA, 0xFF25102F),
)
val SYSTEM_LIGHT = Palette("", "Thème de la tablette", false, 0xFFEBEBED, 0xFFFFFFFF, 0xFF2E3436, 0xFF3584E4, 0xFFFFFFFF)
val SYSTEM_DARK = Palette("", "Thème de la tablette", true, 0xFF2B2B2F, 0xFF3A3A40, 0xFFE8E8EC, 0xFF78AEED, 0xFF10192A)

val ACCOUNT_COLORS = listOf(0xFF1C71D8, 0xFFE66100, 0xFF26A269, 0xFF9141AC, 0xFFC01C28, 0xFF986A44, 0xFF0E7C86, 0xFFC64600).map { Color(it) }
val FOLDER_COLORS = listOf("#3584e4", "#2190a4", "#26a269", "#c88800", "#ed5b00", "#e62d42", "#d56199", "#9141ac", "#6f8396", "#986a44")
val STAR = Color(0xFFF5C211)
val IMPORTANT = Color(0xFFE01B24)
fun accountColor(a: Account?) = ACCOUNT_COLORS[(a?.color ?: 0) % ACCOUNT_COLORS.size]
fun parseColor(s: String?) = try { Color(android.graphics.Color.parseColor(s ?: "#3584e4")) } catch (e: Exception) { Color(0xFF3584E4) }

@Composable fun currentPalette(prefs: Prefs) = PALETTES.firstOrNull { it.id == prefs.theme } ?: if (isSystemInDarkTheme()) SYSTEM_DARK else SYSTEM_LIGHT

@Composable fun EpistolaTheme(prefs: Prefs, content: @Composable () -> Unit) {
    val p = currentPalette(prefs)
    fun over(a: Float, on: Color = p.surface) = p.text.copy(alpha = a).compositeOver(on)
    val soft = p.accent.copy(alpha = .28f).compositeOver(p.bg)
    val base = if (p.dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = p.accent, onPrimary = p.onAccent, primaryContainer = soft, onPrimaryContainer = p.text, secondary = p.accent, onSecondary = p.onAccent,
        secondaryContainer = soft, onSecondaryContainer = p.text, tertiary = p.accent, onTertiary = p.onAccent, tertiaryContainer = soft, onTertiaryContainer = p.text,
        background = p.bg, onBackground = p.text, surface = p.surface, onSurface = p.text, surfaceVariant = over(.06f), onSurfaceVariant = over(.72f), surfaceTint = p.surface,
        surfaceContainerLowest = p.surface, surfaceContainerLow = p.surface, surfaceContainer = p.surface, surfaceContainerHigh = p.surface, surfaceContainerHighest = over(.08f),
        surfaceBright = p.surface, surfaceDim = p.bg, outline = over(.4f), outlineVariant = over(.14f), inverseSurface = p.text, inverseOnSurface = p.bg, inversePrimary = soft,
    )
    val dir = LocalContext.current.filesDir
    val family = remember(prefs.fontFamily) {
        prefs.fontFamily.takeIf { it.isNotBlank() && Fonts.installed(dir, it) }?.let {
            try { FontFamily(Font(Fonts.file(dir, it, 400), FontWeight.Normal), Font(Fonts.file(dir, it, 700), FontWeight.Bold)) } catch (e: Exception) { null }
        } ?: FontFamily.Default
    }
    fun TextStyle.f() = copy(fontFamily = family)
    val t = Typography()
    val typo = Typography(t.displayLarge.f(), t.displayMedium.f(), t.displaySmall.f(), t.headlineLarge.f(), t.headlineMedium.f(), t.headlineSmall.f(), t.titleLarge.f(),
        t.titleMedium.f(), t.titleSmall.f(), t.bodyLarge.f(), t.bodyMedium.f(), t.bodySmall.f(), t.labelLarge.f(), t.labelMedium.f(), t.labelSmall.f())
    val d = LocalDensity.current
    val scale = if (prefs.fontSize > 0) prefs.fontSize / 14f else 1f
    MaterialTheme(scheme, typography = typo) {
        CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * scale), LocalContentColor provides p.text, content = content)
    }
}
