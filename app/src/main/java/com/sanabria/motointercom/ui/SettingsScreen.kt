package com.sanabria.motointercom.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.PersistableBundle
import android.os.PowerManager
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import com.sanabria.motointercom.crypto.AndroidCrypto
import com.sanabria.motointercom.internet.hybridRoomToken
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.sanabria.motointercom.R
import com.sanabria.motointercom.audio.HelmetCompat
import com.sanabria.motointercom.core.audio.BitrateController
import com.sanabria.motointercom.engine.AudioMode
import com.sanabria.motointercom.engine.RideDiagnostics
import com.sanabria.motointercom.engine.EngineState
import com.sanabria.motointercom.engine.IntercomSettings
import com.sanabria.motointercom.engine.PhyPreference
import com.sanabria.motointercom.engine.VoiceOutput
import kotlin.math.roundToInt

/** Ajustes: identidad, grupo, audio, casco, radio, batería e información del móvil. */
@Composable
fun SettingsScreen(
    state: EngineState,
    settings: IntercomSettings,
    helmets: List<HelmetCompat.Record>,
    actions: ScreenActions,
    openHelmetTest: () -> Unit,
    back: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = back) {
                        Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.action_back))
                    }
                    Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                }
                SignalingSection(state, settings, actions)
                AppearanceSection(settings, actions)
                IdentitySection(state, settings, actions)
                GroupSection(state, settings, actions)
                AudioSection(settings, actions)
                HelmetSection(state, settings, helmets, actions, openHelmetTest)
                RadioSection(state, settings, actions)
                RideDiagnosticsSection(settings, actions)
                BatterySection(actions)
                InfoSection(state, settings)
            }
        }
    }
}

internal fun validSignalingUrl(value: String): Boolean {
    val uri = Uri.parse(value.trim())
    return uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null &&
        uri.query == null && uri.fragment == null && value.trim().none(Char::isWhitespace)
}

@Composable
private fun SignalingSection(state: EngineState, settings: IntercomSettings, actions: ScreenActions) {
    val context = LocalContext.current
    var copied by rememberSaveable(settings.activeGroup) { mutableStateOf(false) }
    val invalid = settings.signalingUrl.isNotBlank() && !validSignalingUrl(settings.signalingUrl)
    Section(stringResource(R.string.transport_hybrid)) {
        OutlinedTextField(
            value = settings.signalingUrl,
            onValueChange = { url -> actions.update { it.copy(signalingUrl = url.take(2048)) } },
            label = { Text(stringResource(R.string.hybrid_server)) },
            singleLine = true,
            enabled = !state.running,
            isError = invalid,
            supportingText = {
                Text(stringResource(when {
                    invalid -> R.string.hybrid_invalid_url
                    state.running -> R.string.group_locked_hint
                    else -> R.string.hybrid_settings_hint
                }))
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(onClick = {
            val token = hybridRoomToken(AndroidCrypto, settings.groupKey)
            val clip = ClipData.newPlainText(context.getString(R.string.hybrid_room_token), token)
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            copied = true
        }) { Text(stringResource(if (copied) R.string.hybrid_room_copied else R.string.hybrid_room_token)) }
    }
}

@Composable
private fun RideDiagnosticsSection(settings: IntercomSettings, actions: ScreenActions) {
    val invalid = settings.rideDiagnosticsUrl.isNotBlank() && RideDiagnostics.endpoint(settings.rideDiagnosticsUrl) == null
    Section(stringResource(R.string.ride_diagnostics)) {
        SwitchRow(stringResource(R.string.ride_diagnostics_allow), settings.rideDiagnosticsEnabled) { enabled ->
            actions.update { it.copy(rideDiagnosticsEnabled = enabled) }
        }
        OutlinedTextField(
            value = settings.rideDiagnosticsUrl,
            onValueChange = { url -> actions.update { it.copy(rideDiagnosticsUrl = url.take(2048)) } },
            label = { Text(stringResource(R.string.diagnostics_link)) },
            supportingText = {
                Text(stringResource(if (invalid) R.string.ride_diagnostics_invalid else R.string.ride_diagnostics_hint))
            },
            singleLine = true,
            isError = invalid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun IdentitySection(state: EngineState, settings: IntercomSettings, actions: ScreenActions) {
    Section(stringResource(R.string.section_identity)) {
        OutlinedTextField(
            value = settings.name,
            onValueChange = { v -> actions.update { it.copy(name = v.take(MAX_NAME_CHARS)) } },
            label = { Text(stringResource(R.string.field_name)) },
            singleLine = true,
            enabled = !state.running,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.radio_restart_hint), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun GroupSection(state: EngineState, settings: IntercomSettings, actions: ScreenActions) {
    var showQr by rememberSaveable { mutableStateOf(false) }
    var newGroup by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val free = !state.running
    Section(stringResource(R.string.section_group)) {
        // Grupos guardados: el que está en uso y el de por defecto (el de la autoconexión)
        for (g in settings.groups) {
            val active = g.keyText == settings.activeGroup
            val isDefault = g.keyText == settings.defaultGroup
            Column {
                Text(
                    stringResource(R.string.group_current, g.name, g.code),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                val tags = listOfNotNull(
                    if (active) stringResource(R.string.group_active) else null,
                    if (isDefault) stringResource(R.string.group_default) else null,
                )
                if (tags.isNotEmpty()) Text(tags.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!active) TextButton(onClick = { actions.activateGroup(g.keyText) }, enabled = free) { Text(stringResource(R.string.action_use)) }
                    if (!isDefault) TextButton(onClick = { actions.makeDefaultGroup(g.keyText) }) { Text(stringResource(R.string.action_make_default)) }
                    if (settings.groups.size > 1) {
                        TextButton(onClick = { deleting = g.keyText }, enabled = free || !active) { Text(stringResource(R.string.action_delete)) }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showQr = true }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.group_show_qr)) }
            OutlinedButton(onClick = actions.scanInvite, enabled = free, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.group_scan_qr))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = actions.pasteInvite, enabled = free, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.group_paste))
            }
            OutlinedButton(onClick = { newGroup = true }, enabled = free, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.group_new))
            }
        }
        Text(
            stringResource(if (free) R.string.group_hint else R.string.group_locked_hint),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (showQr) QrDialog(settings.group, onShare = actions.shareInvite, onDismiss = { showQr = false })
    deleting?.let { key ->
        val g = settings.groups.firstOrNull { it.keyText == key }
        if (g == null) {
            deleting = null
        } else {
            DeleteGroupDialog(
                g.name,
                onDelete = {
                    actions.deleteGroup(key)
                    deleting = null
                },
                onDismiss = { deleting = null },
            )
        }
    }
    if (newGroup) {
        NewGroupDialog(
            onCreate = {
                actions.newGroup(it)
                newGroup = false
            },
            onDismiss = { newGroup = false },
        )
    }
}

@Composable
private fun AudioSection(settings: IntercomSettings, actions: ScreenActions) {
    Section(stringResource(R.string.section_audio)) {
        Text(stringResource(R.string.volume_hint), style = MaterialTheme.typography.bodySmall)
        Choice(AudioMode.entries, settings.audioMode, { stringResource(audioModeLabel(it)) }) { m ->
            actions.update { it.copy(audioMode = m) }
        }
        Text(
            stringResource(if (settings.audioMode == AudioMode.HELMET) R.string.mode_helmet_hint else R.string.mode_mix_hint),
            style = MaterialTheme.typography.bodySmall,
        )
        LabeledSlider(stringResource(R.string.vad_sensitivity, percent(settings.vadSensitivity)), settings.vadSensitivity) { v ->
            actions.update { it.copy(vadSensitivity = v) }
        }
        Text(stringResource(R.string.voice_output_label), style = MaterialTheme.typography.bodyMedium)
        Choice(VoiceOutput.entries, settings.voiceOutput, {
            stringResource(if (it == VoiceOutput.MEDIA) R.string.voice_output_media else R.string.voice_output_call)
        }) { o -> actions.update { it.copy(voiceOutput = o) } }
    }
}

@StringRes
fun audioModeLabel(m: AudioMode) = when (m) {
    AudioMode.HELMET -> R.string.mode_helmet
    AudioMode.MIX -> R.string.mode_mix
}

@Composable
private fun HelmetSection(
    state: EngineState,
    settings: IntercomSettings,
    helmets: List<HelmetCompat.Record>,
    actions: ScreenActions,
    openHelmetTest: () -> Unit,
) {
    Section(stringResource(R.string.section_helmet)) {
        // Autoconexión: al conectarse este casco al móvil, la app se abre y conecta con el grupo por defecto
        Text(
            if (settings.helmetAddress.isEmpty()) stringResource(R.string.helmet_none) else stringResource(R.string.helmet_selected, settings.helmetName),
            style = MaterialTheme.typography.bodyLarge,
        )
        OutlinedButton(onClick = actions.pickHelmet, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.helmet_choose)) }
        if (settings.helmetAddress.isNotEmpty()) {
            SwitchRow(stringResource(R.string.auto_connect), settings.autoConnect) { v -> actions.update { it.copy(autoConnect = v) } }
        }
        Text(stringResource(R.string.auto_connect_hint), style = MaterialTheme.typography.bodySmall)
        SwitchRow(stringResource(R.string.helmet_button), settings.helmetButton) { v -> actions.update { it.copy(helmetButton = v) } }
        Text(stringResource(R.string.helmet_button_hint), style = MaterialTheme.typography.bodySmall)
        SwitchRow(stringResource(R.string.earcons_label), settings.earcons) { v -> actions.update { it.copy(earcons = v) } }
        Text(stringResource(R.string.earcons_hint), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = openHelmetTest, enabled = !state.running, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.helmet_test_open))
        }
        if (state.running) Text(stringResource(R.string.helmet_test_locked), style = MaterialTheme.typography.bodySmall)
        if (helmets.isNotEmpty()) {
            Text(stringResource(R.string.helmets_tested), style = MaterialTheme.typography.labelLarge)
            for (h in helmets) {
                Text(
                    stringResource(R.string.helmet_record, h.name, resultText(h.helmet), resultText(h.mix)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedButton(onClick = actions.shareHelmetResults, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.helmets_share))
            }
            Text(stringResource(R.string.helmets_share_hint), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun resultText(ok: Boolean?) = stringResource(
    when (ok) {
        true -> R.string.result_ok
        false -> R.string.result_bad
        null -> R.string.result_untested
    },
)

@Composable
private fun RadioSection(state: EngineState, settings: IntercomSettings, actions: ScreenActions) {
    Section(stringResource(R.string.section_radio)) {
        Text(stringResource(R.string.phy_label), style = MaterialTheme.typography.bodyMedium)
        Choice(PhyPreference.entries, settings.phy, { phyPreferenceLabel(it) }) { p -> actions.update { it.copy(phy = p) } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.long_range), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(
                checked = settings.longRange,
                onCheckedChange = { v -> actions.update { it.copy(longRange = v) } },
                enabled = !state.running,
            )
        }
        // Por escalones de la calidad adaptativa (8 … 48 kbps)
        val ladder = BitrateController.LADDER
        val step = ladder.indexOfLast { it <= settings.bitrate }.coerceAtLeast(0)
        LabeledSlider(stringResource(R.string.bitrate_label, settings.bitrate / 1000), step.toFloat(), 0f..ladder.lastIndex.toFloat(), steps = ladder.size - 2) { v ->
            actions.update { it.copy(bitrate = ladder[v.roundToInt()]) }
        }
        Text(stringResource(R.string.bitrate_hint), style = MaterialTheme.typography.bodySmall)
        LabeledSlider(stringResource(R.string.max_links, settings.maxLinks), settings.maxLinks.toFloat(), 1f..7f, steps = 5) { v ->
            actions.update { it.copy(maxLinks = v.roundToInt()) }
        }
        if (settings.learnedLinkLimit > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.learned_limit, settings.learnedLinkLimit),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = actions.forgetLinkLimit) { Text(stringResource(R.string.action_forget)) }
            }
        }
    }
}

@Composable
private fun phyPreferenceLabel(p: PhyPreference) = when (p) {
    PhyPreference.AUTO -> stringResource(R.string.phy_auto)
    PhyPreference.LE_1M -> "1M"
    PhyPreference.LE_2M -> "2M"
    PhyPreference.CODED_S2 -> "S2"
    PhyPreference.CODED_S8 -> "S8"
}

@Composable
private fun BatterySection(actions: ScreenActions) {
    val context = LocalContext.current
    var unrestricted by remember { mutableStateOf(true) }
    // Se vuelve a mirar al volver de los ajustes del sistema
    LifecycleResumeEffect(Unit) {
        unrestricted = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose { }
    }
    Section(stringResource(R.string.section_battery)) {
        Text(
            stringResource(if (unrestricted) R.string.battery_ok else R.string.battery_restricted),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!unrestricted) {
            OutlinedButton(onClick = actions.openBatterySettings, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.battery_open))
            }
        }
    }
}

@Composable
private fun InfoSection(state: EngineState, settings: IntercomSettings) {
    Section(stringResource(R.string.section_info)) {
        state.caps?.let { c ->
            val yes = stringResource(R.string.yes)
            val no = stringResource(R.string.no)
            Text(
                stringResource(R.string.caps, if (c.codedPhy) yes else no, if (c.le2M) yes else no, if (c.extendedAdvertising) yes else no),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(stringResource(R.string.node_id, "%08X".format(settings.nodeId)), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private const val MAX_NAME_CHARS = 20
