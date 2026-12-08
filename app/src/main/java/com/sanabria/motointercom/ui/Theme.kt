package com.sanabria.motointercom.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import com.sanabria.motointercom.engine.ThemeMode

private val DarkColors = darkColorScheme(
    background = Color(0xFF131516),
    surface = Color(0xFF131516),
    onBackground = Color(0xFFF1F2F2),
    onSurface = Color(0xFFF1F2F2),
    onSurfaceVariant = Color(0xFFC0C6C8),
    surfaceVariant = Color(0xFF3A4042),
    surfaceContainer = Color(0xFF202426),
    surfaceContainerHighest = Color(0xFF303638),
    secondaryContainer = Color(0xFF343B3D),
    onSecondaryContainer = Color(0xFFE9EFF0),
    outlineVariant = Color(0xFF41494C),
    primary = Color(0xFFFF9A2E),
    onPrimary = Color(0xFF2B1600),
    primaryContainer = Color(0xFF5C3300),
    onPrimaryContainer = Color(0xFFFFDCBE),
)

private val LightColors = lightColorScheme(
    background = Color(0xFFF8FAFA),
    surface = Color(0xFFF8FAFA),
    onBackground = Color(0xFF182022),
    onSurface = Color(0xFF182022),
    onSurfaceVariant = Color(0xFF485255),
    surfaceVariant = Color(0xFFDCE4E5),
    surfaceContainer = Color(0xFFEDF1F1),
    surfaceContainerHighest = Color(0xFFE0E6E7),
    secondaryContainer = Color(0xFFE1E8E9),
    onSecondaryContainer = Color(0xFF273335),
    outlineVariant = Color(0xFFCCD5D6),
    primary = Color(0xFFA35100),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDCBE),
    onPrimaryContainer = Color(0xFF331A00),
)

@Composable
fun MotoTheme(mode: ThemeMode, accentRgb: Int?, backgroundRgb: Int?, content: @Composable () -> Unit) {
    val background = backgroundRgb?.let { it or 0xFF000000.toInt() }
    val dark = background?.let { preferredInk(it) == Color.White.toArgb() } ?: when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colors = remember(dark, accentRgb, background) {
        val base = if (dark) DarkColors else LightColors
        val surfaces = background?.let { base.withBackground(it) } ?: base
        if (accentRgb == null && background == null) surfaces else {
            val accent = accentRgb?.let { it or 0xFF000000.toInt() } ?: base.primary.toArgb()
            surfaces.withAccent(accent, dark)
        }
    }
    val view = LocalView.current
    // De borde a borde sin las API de color de barra (obsoletas): las barras son transparentes por el tema y aquí solo se
    // eligen los iconos claros u oscuros según el modo
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(colorScheme = colors, content = content)
}

private fun blendOpaque(start: Int, end: Int, fraction: Float): Int =
    ColorUtils.blendARGB(start, end, fraction) or 0xFF000000.toInt()

private fun preferredInk(color: Int): Int {
    val black = Color.Black.toArgb()
    val white = Color.White.toArgb()
    return if (ColorUtils.calculateContrast(black, color) >= ColorUtils.calculateContrast(white, color)) black else white
}

private fun ColorScheme.withBackground(seed: Int): ColorScheme {
    val ink = preferredInk(seed)
    // Move derived surfaces away from the ink so foreground contrast never drops below the base.
    val opposite = if (ink == Color.White.toArgb()) Color.Black.toArgb() else Color.White.toArgb()
    fun surfaceAt(fraction: Float) = Color(blendOpaque(seed, opposite, fraction))
    fun readable(color: Color) = Color((0..100).asSequence()
        .map { blendOpaque(color.toArgb(), ink, it / 100f) }
        .first { ColorUtils.calculateContrast(it, seed) >= 4.5 })
    return copy(
        background = Color(seed),
        surface = Color(seed),
        surfaceDim = surfaceAt(0.08f),
        surfaceBright = surfaceAt(0.04f),
        surfaceContainerLowest = Color(seed),
        surfaceContainerLow = surfaceAt(0.06f),
        surfaceContainer = surfaceAt(0.13f),
        surfaceContainerHigh = surfaceAt(0.20f),
        surfaceContainerHighest = surfaceAt(0.27f),
        surfaceVariant = surfaceAt(0.22f),
        onBackground = Color(ink),
        onSurface = Color(ink),
        onSurfaceVariant = readable(onSurfaceVariant),
        outline = readable(outline),
        outlineVariant = Color(blendOpaque(seed, ink, 0.25f)),
        error = readable(error),
    )
}

private fun ColorScheme.withAccent(seed: Int, dark: Boolean): ColorScheme {
    val black = Color.Black.toArgb()
    val white = Color.White.toArgb()
    val backgrounds = listOf(background, surfaceContainer, surfaceContainerHighest, surfaceVariant).map { it.toArgb() }
    val tone = (0..100).asSequence()
        .map { blendOpaque(seed, if (dark) white else black, it / 100f) }
        .first { candidate -> backgrounds.all { ColorUtils.calculateContrast(candidate, it) >= 4.5 } }
    val ink = if (ColorUtils.calculateContrast(black, tone) >= ColorUtils.calculateContrast(white, tone)) black else white
    val container = blendOpaque(surface.toArgb(), tone, 0.18f)
    val containerInk = if (ColorUtils.calculateContrast(black, container) >= ColorUtils.calculateContrast(white, container)) black else white
    return copy(
        primary = Color(tone),
        onPrimary = Color(ink),
        primaryContainer = Color(container),
        onPrimaryContainer = Color(containerInk),
        surfaceTint = Color(tone),
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
