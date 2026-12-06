package com.sanabria.motointercom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sanabria.motointercom.R
import com.sanabria.motointercom.engine.IntercomSettings
import com.sanabria.motointercom.engine.ThemeMode
import kotlin.math.roundToInt

@Composable
internal fun AppearanceSection(settings: IntercomSettings, actions: ScreenActions) {
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    Section(stringResource(R.string.section_appearance)) {
        Choice(ThemeMode.entries, settings.themeMode, label = {
            stringResource(when (it) {
                ThemeMode.SYSTEM -> R.string.theme_system
                ThemeMode.LIGHT -> R.string.theme_light
                ThemeMode.DARK -> R.string.theme_dark
            })
        }, onSelect = { mode -> actions.update { it.copy(themeMode = mode) } })
        OutlinedButton(onClick = { pickerOpen = true }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AccentSwatch(settings.accentRgb?.let(::opaque) ?: MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.theme_pick_accent))
            }
        }
        if (settings.accentRgb != null) {
            TextButton(onClick = { actions.update { it.copy(accentRgb = null) } }) {
                Text(stringResource(R.string.theme_reset_accent))
            }
        }
    }
    if (pickerOpen) {
        AccentPicker(settings.accentRgb ?: (MaterialTheme.colorScheme.primary.toArgb() and 0xFFFFFF), onDismiss = { pickerOpen = false }) { rgb ->
            actions.update { it.copy(accentRgb = rgb) }
            pickerOpen = false
        }
    }
}

@Composable
private fun AccentPicker(initial: Int, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    var hex by rememberSaveable { mutableStateOf(formatHex(initial)) }
    var rgb by rememberSaveable { mutableStateOf(initial) }
    val picked = parseHex(hex)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.theme_pick_accent)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AccentSwatch(opaque(rgb))
                    OutlinedTextField(
                        value = hex,
                        onValueChange = { input ->
                            hex = input.take(7)
                            parseHex(hex)?.let { rgb = it }
                        },
                        label = { Text(stringResource(R.string.theme_accent_hex)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        isError = hex.length >= 6 && picked == null,
                    )
                }
                for ((label, shift) in listOf(R.string.theme_red to 16, R.string.theme_green to 8, R.string.theme_blue to 0)) {
                    val channel = (rgb shr shift) and 0xFF
                    LabeledSlider(stringResource(label, channel), channel / 255f) { value ->
                        rgb = (rgb and (0xFF shl shift).inv()) or ((value * 255).roundToInt() shl shift)
                        hex = formatHex(rgb)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = picked != null, onClick = { picked?.let(onApply) }) { Text(stringResource(R.string.theme_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun AccentSwatch(colour: Color) {
    Box(Modifier.size(20.dp).background(colour, CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
}

private fun opaque(rgb: Int) = Color(rgb or 0xFF000000.toInt())
private fun formatHex(rgb: Int) = "#${rgb.toString(16).padStart(6, '0').uppercase()}"
private val HexColour = Regex("#?[0-9A-Fa-f]{6}")
private fun parseHex(text: String): Int? = text.takeIf(HexColour::matches)?.removePrefix("#")?.toInt(16)
