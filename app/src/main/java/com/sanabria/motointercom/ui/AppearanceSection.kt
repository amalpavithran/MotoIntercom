package com.sanabria.motointercom.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sanabria.motointercom.R
import com.sanabria.motointercom.engine.IntercomSettings
import com.sanabria.motointercom.engine.ThemeMode
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private enum class ColourTarget(@StringRes val label: Int, @StringRes val resetLabel: Int) {
    ACCENT(R.string.theme_pick_accent, R.string.theme_reset_accent),
    BACKGROUND(R.string.theme_pick_background, R.string.theme_reset_background),
}

@Composable
internal fun AppearanceSection(settings: IntercomSettings, actions: ScreenActions) {
    var target by rememberSaveable { mutableStateOf<ColourTarget?>(null) }
    val colors = MaterialTheme.colorScheme
    Section(stringResource(R.string.section_appearance)) {
        Choice(ThemeMode.entries, settings.themeMode, label = {
            stringResource(when (it) {
                ThemeMode.SYSTEM -> R.string.theme_system
                ThemeMode.LIGHT -> R.string.theme_light
                ThemeMode.DARK -> R.string.theme_dark
            })
        }, onSelect = { mode -> actions.update { it.copy(themeMode = mode) } })
        ColourControl(ColourTarget.ACCENT, settings.accentRgb, colors.primary, { target = ColourTarget.ACCENT }) {
            actions.update { it.copy(accentRgb = null) }
        }
        ColourControl(ColourTarget.BACKGROUND, settings.backgroundRgb, colors.background, { target = ColourTarget.BACKGROUND }) {
            actions.update { it.copy(backgroundRgb = null) }
        }
    }
    target?.let { selected ->
        val initial = when (selected) {
            ColourTarget.ACCENT -> settings.accentRgb ?: (colors.primary.toArgb() and 0xFFFFFF)
            ColourTarget.BACKGROUND -> settings.backgroundRgb ?: (colors.background.toArgb() and 0xFFFFFF)
        }
        ColourPicker(selected.label, initial, onDismiss = { target = null }) { rgb ->
            actions.update {
                when (selected) {
                    ColourTarget.ACCENT -> it.copy(accentRgb = rgb)
                    ColourTarget.BACKGROUND -> it.copy(backgroundRgb = rgb)
                }
            }
            target = null
        }
    }
}

@Composable
private fun ColourControl(
    target: ColourTarget,
    rgb: Int?,
    fallback: Color,
    open: () -> Unit,
    reset: () -> Unit,
) {
    OutlinedButton(onClick = open, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Swatch(rgb?.let(::opaque) ?: fallback)
            Text(stringResource(target.label))
        }
    }
    if (rgb != null) {
        TextButton(onClick = reset) { Text(stringResource(target.resetLabel)) }
    }
}

@Composable
private fun ColourPicker(@StringRes title: Int, initial: Int, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    val initialHsv = FloatArray(3).also { android.graphics.Color.colorToHSV(opaque(initial).toArgb(), it) }
    var hue by rememberSaveable { mutableFloatStateOf(initialHsv[0]) }
    var saturation by rememberSaveable { mutableFloatStateOf(initialHsv[1]) }
    var brightness by rememberSaveable { mutableFloatStateOf(initialHsv[2]) }
    var hex by rememberSaveable { mutableStateOf(formatHex(initial)) }
    val picked = parseHex(hex)
    fun updateHex() {
        hex = formatHex(Color.hsv(hue, saturation, brightness).toArgb() and 0xFFFFFF)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Wheel(hue, saturation) { angle, distance ->
                    hue = angle
                    saturation = distance
                    updateHex()
                }
                val brightnessLabel = stringResource(R.string.theme_brightness)
                Text(brightnessLabel, style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = brightness,
                    onValueChange = { brightness = it; updateHex() },
                    modifier = Modifier.semantics { contentDescription = brightnessLabel },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Swatch(Color.hsv(hue, saturation, brightness))
                    OutlinedTextField(
                        value = hex,
                        onValueChange = { input ->
                            hex = input.take(7)
                            parseHex(hex)?.let {
                                val hsv = FloatArray(3)
                                android.graphics.Color.colorToHSV(opaque(it).toArgb(), hsv)
                                hue = hsv[0]
                                saturation = hsv[1]
                                brightness = hsv[2]
                            }
                        },
                        label = { Text(stringResource(R.string.theme_accent_hex)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        isError = hex.length >= 6 && picked == null,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = picked != null, onClick = { picked?.let(onApply) }) { Text(stringResource(R.string.theme_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private val wheelColors = (0..6).map { Color.hsv((it * 60f) % 360f, 1f, 1f) }

@Composable
private fun Wheel(hue: Float, saturation: Float, onPick: (Float, Float) -> Unit) {
    val pick by rememberUpdatedState(onPick)
    val description = stringResource(R.string.theme_wheel)
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier.size(minOf(maxWidth, 210.dp)).semantics { contentDescription = description }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val radius = size.width / 2f - 10.dp.toPx()
                        val center = Offset(size.width / 2f, size.height / 2f)
                        if (radius <= 0f || (down.position - center).getDistance() > radius + 10.dp.toPx()) return@awaitEachGesture
                        fun select(position: Offset) {
                            val v = position - center
                            val angle = ((atan2(v.y, v.x) * 180f / Math.PI.toFloat()) + 360f) % 360f
                            pick(angle, (v.getDistance() / radius).coerceAtMost(1f))
                        }
                        select(down.position)
                        down.consume()
                        do {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.pressed) {
                                select(change.position)
                                change.consume()
                            }
                        } while (change.pressed)
                    }
                },
        ) {
            val radius = size.minDimension / 2f - 10.dp.toPx()
            if (radius <= 0f) return@Canvas
            drawCircle(Brush.sweepGradient(wheelColors, center), radius)
            drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent), center, radius), radius)
            val angle = hue * Math.PI.toFloat() / 180f
            val marker = center + Offset(cos(angle), sin(angle)) * (saturation * radius)
            drawCircle(Color.Black, 9.dp.toPx(), marker)
            drawCircle(Color.White, 7.dp.toPx(), marker)
            drawCircle(Color.hsv(hue, saturation, 1f), 5.dp.toPx(), marker)
        }
    }
}

@Composable
private fun Swatch(colour: Color) {
    Box(Modifier.size(24.dp).background(colour, CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
}

private fun opaque(rgb: Int) = Color(rgb or 0xFF000000.toInt())
private fun formatHex(rgb: Int) = "#${rgb.toString(16).padStart(6, '0').uppercase()}"
private val HexColour = Regex("#?[0-9A-Fa-f]{6}")
private fun parseHex(text: String): Int? = text.takeIf(HexColour::matches)?.removePrefix("#")?.toInt(16)
