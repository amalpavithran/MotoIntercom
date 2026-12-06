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
    primary = Color(0xFFFF9A2E),
    onPrimary = Color(0xFF2B1600),
    primaryContainer = Color(0xFF5C3300),
    onPrimaryContainer = Color(0xFFFFDCBE),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFFA35100),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDCBE),
    onPrimaryContainer = Color(0xFF331A00),
)

@Composable
fun MotoTheme(mode: ThemeMode, accentRgb: Int?, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colors = remember(dark, accentRgb) {
        val base = if (dark) DarkColors else LightColors
        if (accentRgb == null) base else base.withAccent(accentRgb or 0xFF000000.toInt(), dark)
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

private fun ColorScheme.withAccent(seed: Int, dark: Boolean): ColorScheme {
    val black = Color.Black.toArgb()
    val white = Color.White.toArgb()
    val backgrounds = listOf(background, surfaceContainerHighest, surfaceVariant).map { it.toArgb() }
    val tone = (0..100).asSequence()
        .map { ColorUtils.blendARGB(seed, if (dark) white else black, it / 100f) }
        .first { candidate -> backgrounds.all { ColorUtils.calculateContrast(candidate, it) >= 4.5 } }
    val ink = if (ColorUtils.calculateContrast(black, tone) >= ColorUtils.calculateContrast(white, tone)) black else white
    val container = ColorUtils.blendARGB(surface.toArgb(), tone, 0.18f)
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
