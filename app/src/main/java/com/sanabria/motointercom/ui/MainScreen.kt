package com.sanabria.motointercom.ui

import android.view.KeyEvent
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sanabria.motointercom.IntercomViewModel
import com.sanabria.motointercom.R
import com.sanabria.motointercom.audio.HelmetCompat
import com.sanabria.motointercom.ble.BleMesh
import com.sanabria.motointercom.engine.AudioMode
import com.sanabria.motointercom.engine.Diagnostics
import com.sanabria.motointercom.engine.EngineError
import com.sanabria.motointercom.engine.EngineState
import com.sanabria.motointercom.engine.IntercomSettings
import com.sanabria.motointercom.engine.TalkMode
import com.sanabria.motointercom.engine.VoiceOutput
import com.sanabria.motointercom.engine.VoiceTransport
import kotlin.math.roundToInt

/** Pantalla de uso: conectar, hablar, volúmenes y música, y quién hay en el grupo. Los ajustes van aparte. */
@Composable
fun MainScreen(
    state: EngineState,
    settings: IntercomSettings,
    permissionsDenied: Boolean,
    helmetHint: IntercomViewModel.HelmetHint?,
    actions: ScreenActions,
    openSettings: () -> Unit,
) {
    val deviceId = remember(settings.nodeId) { Diagnostics.deviceId(settings.nodeId) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalIconButton(onClick = openSettings) {
                        Icon(painterResource(R.drawable.ic_settings), contentDescription = stringResource(R.string.action_settings))
                    }
                }
                ConnectionSection(state, settings, permissionsDenied, actions, openSettings)
                TalkSection(state, settings, actions)
                VolumeSection(state, settings, actions)
                helmetHint?.let { HelmetHintCard(it, actions) }
                GroupSection(state)
                HorizontalDivider()
                var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }
                TextButton(onClick = { diagnosticsExpanded = !diagnosticsExpanded }) {
                    Text(stringResource(if (diagnosticsExpanded) R.string.diagnostics_hide else R.string.diagnostics_show))
                }
                if (diagnosticsExpanded) DiagnosticsSection(state, deviceId)
                SendDiagnostics(deviceId)
            }
        }
    }
}

// --- Conexión ---

/** El casco conectado tiene un modo recomendado (por la prueba de este móvil o por la lista de cascos) distinto del puesto. */
@Composable
private fun HelmetHintCard(hint: IntercomViewModel.HelmetHint, actions: ScreenActions) {
    val mode = hint.recommendation.mode
    Section(stringResource(R.string.section_helmet)) {
        Text(
            stringResource(
                R.string.helmet_hint,
                hint.headset,
                stringResource(audioModeLabel(mode)),
                stringResource(
                    if (hint.recommendation.source == HelmetCompat.Source.TESTED) R.string.hint_tested else R.string.hint_list,
                ),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = { actions.update { it.copy(audioMode = mode) } }) { Text(stringResource(R.string.test_use_mode)) }
    }
}

@Composable
private fun ConnectionSection(
    state: EngineState,
    settings: IntercomSettings,
    permissionsDenied: Boolean,
    actions: ScreenActions,
    openSettings: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val selected = if (state.running) state.transport else settings.transport
    val needsServer = !state.running && selected == VoiceTransport.HYBRID &&
        !validSignalingUrl(settings.signalingUrl)
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(settings.groupName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(settings.name, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                Text(
                    stringResource(if (state.running) R.string.status_session_active else R.string.status_stopped),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (state.running) colors.primary else colors.onSurfaceVariant,
                )
            }
            if (settings.groups.size > 1 && !state.running) {
                Choice(settings.groups, settings.active, { it.name }) { actions.activateGroup(it.keyText) }
            }
            if (state.running) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(transportIcon(selected)), contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(transportLabel(selected), style = MaterialTheme.typography.labelLarge)
                }
            } else {
                IconChoices(VoiceTransport.entries, selected, { transportLabel(it) }, ::transportIcon) { mode ->
                    actions.update { it.copy(transport = mode) }
                }
            }
            if (needsServer) {
                Text(stringResource(R.string.hybrid_setup_required), style = MaterialTheme.typography.bodySmall)
            } else if (!state.running && selected == VoiceTransport.WIFI) {
                Text(stringResource(R.string.wifi_hotspot_hint), style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = when {
                    state.running -> actions.stop
                    needsServer -> openSettings
                    else -> actions.start
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                shape = RoundedCornerShape(12.dp),
                colors = if (state.running) ButtonDefaults.buttonColors(
                    containerColor = colors.errorContainer, contentColor = colors.onErrorContainer,
                ) else ButtonDefaults.buttonColors(),
            ) {
                Text(stringResource(when {
                    state.running -> R.string.action_stop
                    needsServer -> R.string.hybrid_open_settings
                    else -> R.string.action_start
                }), style = MaterialTheme.typography.titleMedium)
            }
            if (state.running) Text(statusLine(state), style = MaterialTheme.typography.bodySmall)
            problemText(state)?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
            if (permissionsDenied) {
                Text(stringResource(R.string.permissions_denied), color = colors.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@DrawableRes
private fun transportIcon(transport: VoiceTransport) = when (transport) {
    VoiceTransport.BLUETOOTH -> R.drawable.ic_bluetooth
    VoiceTransport.WIFI -> R.drawable.ic_wifi
    VoiceTransport.HYBRID -> R.drawable.ic_hybrid
}

@Composable
private fun <T> IconChoices(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    icon: (T) -> Int,
    onSelect: (T) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in options) {
                val active = option == selected
                val description = label(option)
                Box(
                    Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (active) colors.primaryContainer else colors.surfaceContainerHighest)
                        .selectable(selected = active, role = Role.RadioButton, onClick = { onSelect(option) })
                        .semantics { contentDescription = description },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(icon(option)), null, tint = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant)
                }
            }
        }
        Text(label(selected), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun transportLabel(transport: VoiceTransport): String = stringResource(
    when (transport) {
        VoiceTransport.WIFI -> R.string.transport_wifi
        VoiceTransport.HYBRID -> R.string.transport_hybrid
        VoiceTransport.BLUETOOTH -> R.string.transport_bluetooth
    },
)

@Composable
private fun statusLine(state: EngineState): String {
    if (state.running && state.transport == VoiceTransport.HYBRID) {
        return stringResource(R.string.hybrid_status, state.internetPeers, state.mesh?.links?.size ?: 0) +
            if (state.internetStatus == "unavailable") " · " + stringResource(R.string.hybrid_unavailable) else ""
    }
    if (state.running && state.transport == VoiceTransport.WIFI) {
        return when {
            !state.wifiOnLan -> stringResource(R.string.wifi_waiting_network)
            state.links.isEmpty() -> stringResource(R.string.wifi_searching_peers)
            else -> pluralStringResource(R.plurals.wifi_connected_peers, state.links.size, state.links.size)
        }
    }
    if (state.running && state.bluetoothOff) return stringResource(R.string.status_bt_off)
    val m = state.mesh ?: return stringResource(R.string.status_stopped)
    val parts = mutableListOf<String>()
    parts += stringResource(
        when {
            m.codedAdvertising -> R.string.status_advertising_coded
            m.advertising -> R.string.status_advertising
            else -> R.string.status_not_advertising
        },
    )
    if (m.scanning) parts += stringResource(R.string.status_scanning)
    parts += stringResource(R.string.status_psm, m.psm)
    parts += pluralStringResource(R.plurals.status_seen, m.seen, m.seen)
    return parts.joinToString(" · ")
}

@Composable
private fun problemText(state: EngineState): String? {
    when (state.error) {
        EngineError.BLUETOOTH_OFF -> return stringResource(R.string.error_bluetooth_off)
        EngineError.PERMISSIONS -> return stringResource(R.string.permissions_denied)
        EngineError.CHANNEL -> return stringResource(R.string.error_channel, state.errorDetail)
        EngineError.WIFI -> return stringResource(R.string.error_wifi_hotspot)
        EngineError.AUDIO -> return stringResource(R.string.error_audio, state.errorDetail)
        null -> Unit
    }
    val m = state.mesh ?: return null
    return when (m.problem) {
        BleMesh.Problem.NO_ADVERTISER -> stringResource(R.string.problem_no_advertiser)
        BleMesh.Problem.ADVERTISE_FAILED -> stringResource(R.string.problem_advertise, m.problemCode)
        BleMesh.Problem.CODED_ADVERTISE_FAILED -> stringResource(R.string.problem_coded, m.problemCode)
        BleMesh.Problem.SCAN_FAILED -> stringResource(R.string.problem_scan, m.problemCode)
        null -> null
    }
}

// --- Hablar ---

@Composable
private fun TalkSection(state: EngineState, settings: IntercomSettings, actions: ScreenActions) {
    val talk = settings.talkMode
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.section_talk), style = MaterialTheme.typography.titleMedium)
        IconChoices(TalkMode.entries, talk, { stringResource(talkModeLabel(it)) }, ::talkIcon) { t ->
            actions.update { it.copy(talkMode = t) }
        }
        // Sin micro del casco solo se escucha: es lo que pasa con un casco clásico en música primero
        if (state.running && talk != TalkMode.MUTE && !state.micMuted && !state.helmetMic) {
            Text(
                stringResource(if (settings.audioMode == AudioMode.MIX) R.string.no_mic_classic else R.string.no_helmet_mic),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (state.running && settings.audioMode == AudioMode.MIX && state.leAudio) {
            Text(stringResource(R.string.le_audio_on), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
        }
        // Micro silenciado con el botón del casco o la notificación
        if (talk != TalkMode.MUTE && state.micMuted) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.mic_muted),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = actions.toggleMic) { Text(stringResource(R.string.action_unmute)) }
            }
        }
        MicMeter(state)
    }
}

@DrawableRes
private fun talkIcon(mode: TalkMode) = when (mode) {
    TalkMode.OPEN -> R.drawable.ic_microphone
    TalkMode.AUTO -> R.drawable.ic_waveform
    TalkMode.MUTE -> R.drawable.ic_listen
}

@StringRes
private fun talkModeLabel(t: TalkMode) = when (t) {
    TalkMode.OPEN -> R.string.talk_open
    TalkMode.AUTO -> R.string.talk_auto
    TalkMode.MUTE -> R.string.talk_mute
}

@Composable
private fun MicMeter(state: EngineState) {
    val level = ((state.micLevelDb + 60f) / 60f).coerceIn(0f, 1f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        LinearProgressIndicator(
            progress = { level },
            modifier = Modifier
                .weight(1f)
                .height(8.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            stringResource(if (state.sending) R.string.mic_sending else R.string.mic_idle),
            color = if (state.sending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelLarge,
        )
    }
    Text(stringResource(R.string.mic_level, state.micLevelDb.roundToInt()), style = MaterialTheme.typography.bodySmall)
}

// --- Volumen y música ---

@Composable
private fun VolumeSection(state: EngineState, settings: IntercomSettings, actions: ScreenActions) {
    val v = state.volumes
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        Text(stringResource(R.string.section_volume), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                VolumeFader(R.drawable.ic_volume, R.string.volume_master, v.master, actions.masterVolume)
            }
            Box(Modifier.weight(1f)) {
                VolumeFader(R.drawable.ic_voice, R.string.volume_voices, v.voice, actions.voiceVolume)
            }
            Box(Modifier.weight(1f)) {
                VolumeFader(R.drawable.ic_music, R.string.volume_music, v.media, actions.mediaVolume)
            }
        }
        if (settings.audioMode == AudioMode.MIX && settings.voiceOutput == VoiceOutput.MEDIA) {
            Text(stringResource(R.string.mix_voice_limit), style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            MediaButton(R.drawable.ic_skip_previous, R.string.media_previous) { actions.mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
            MediaButton(R.drawable.ic_play_pause, R.string.media_play_pause) { actions.mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
            MediaButton(R.drawable.ic_skip_next, R.string.media_next) { actions.mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) }
        }
    }
}

@Composable
private fun VolumeFader(@DrawableRes icon: Int, @StringRes label: Int, value: Float, onChange: (Float) -> Unit) {
    val description = stringResource(label, percent(value))
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Slider(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.width(48.dp).height(108.dp)
                .semantics { contentDescription = description }
                .layout { measurable, constraints ->
                    // Keep Material's slider gestures and semantics while laying out a vertical track.
                    val width = constraints.maxWidth
                    val height = constraints.maxHeight
                    val slider = measurable.measure(Constraints.fixed(height, width))
                    layout(width, height) {
                        slider.placeWithLayer((width - height) / 2, (height - width) / 2) { rotationZ = -90f }
                    }
                },
        )
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MediaButton(@DrawableRes icon: Int, @StringRes description: Int, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(64.dp)) {
        Icon(painterResource(icon), contentDescription = stringResource(description), modifier = Modifier.size(32.dp))
    }
}

// --- Grupo y diagnóstico ---

@Composable
private fun GroupSection(state: EngineState) {
    Section(stringResource(R.string.section_group)) {
        if (state.nodes.isEmpty()) Text(stringResource(R.string.group_empty), style = MaterialTheme.typography.bodySmall)
        for (n in state.nodes) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(if (n.speaking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(n.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val hops = when {
                        n.hops < 0 -> stringResource(R.string.hops_none)
                        n.hops == 1 -> stringResource(R.string.hops_direct)
                        else -> pluralStringResource(R.plurals.hops_many, n.hops, n.hops)
                    }
                    val speaking = if (n.speaking) " · " + stringResource(R.string.node_speaking) else ""
                    Text(hops + speaking, style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.node_stats, n.depthMs, n.targetMs, n.lost, n.late), style = MaterialTheme.typography.bodySmall)
                    n.latencyMs?.let { Text(stringResource(R.string.node_latency, it), style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsSection(state: EngineState, deviceId: String) {
    Section(stringResource(R.string.section_diagnostics)) {
        SelectionContainer {
            Text(stringResource(R.string.diagnostics_device_id, deviceId), style = MaterialTheme.typography.bodySmall)
        }
        state.route?.let { r ->
            Text(stringResource(R.string.route_input, deviceLabel(r.inputType, r.inputName)), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.route_output, deviceLabel(r.outputType, r.outputName)), style = MaterialTheme.typography.bodySmall)
        }
        val unknown = stringResource(R.string.unknown)
        if (state.running) {
            val input = state.inputLatencyMs?.let { stringResource(R.string.link_rtt_ms, it) } ?: unknown
            val output = state.outputLatencyMs?.let { stringResource(R.string.link_rtt_ms, it) } ?: unknown
            Text(stringResource(R.string.latency_line, input, output), style = MaterialTheme.typography.bodySmall)
        }
        state.mesh?.let { m ->
            Text(
                stringResource(if (m.scanMode == BleMesh.ScanMode.FAST) R.string.scan_mode_fast else R.string.scan_mode_saving),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(stringResource(R.string.bitrate_now, state.bitrate / 1000), style = MaterialTheme.typography.bodySmall)
            val count = stringResource(R.string.links_count, state.links.size, m.maxLinks)
            Text(
                if (m.learnedLimit > 0) count + " · " + stringResource(R.string.chip_limit, m.learnedLimit) else count,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(stringResource(R.string.section_links), style = MaterialTheme.typography.labelLarge)
        if (state.links.isEmpty()) Text(stringResource(R.string.links_empty), style = MaterialTheme.typography.bodySmall)
        for (l in state.links) {
            val i = l.info
            Column {
                Text(
                    l.name + " · " + stringResource(if (i.initiator) R.string.link_out else R.string.link_in),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val rssi = i.rssi?.let { stringResource(R.string.link_rssi, it) } ?: unknown
                val rtt = i.rttMs?.let { stringResource(R.string.link_rtt_ms, it) } ?: unknown
                val cost = l.cost?.toString() ?: unknown
                val detail = if (state.transport == VoiceTransport.WIFI) {
                    stringResource(R.string.wifi_link_detail, rtt, cost)
                } else {
                    stringResource(R.string.link_line1, rssi, phyName(i.txPhy), phyName(i.rxPhy), rtt, cost)
                }
                Text(detail, style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.link_line2, l.txKbps, l.rxKbps, i.queued, i.dropped), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
