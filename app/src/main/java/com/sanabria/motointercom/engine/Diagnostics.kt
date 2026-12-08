package com.sanabria.motointercom.engine

import android.os.Build
import android.os.SystemClock
import com.sanabria.motointercom.audio.AudioIo
import com.sanabria.motointercom.core.mesh.Router
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal object Diagnostics {
    private const val MAX_EVENTS = 150
    private const val MAX_EVENT_BYTES = 1_900_000
    private val events = ArrayDeque<JSONObject>()
    private val started = SystemClock.elapsedRealtime()

    @Synchronized
    private fun record(event: JSONObject) {
        if (events.size >= MAX_EVENTS) events.removeFirst()
        events.addLast(event.put("elapsedMs", SystemClock.elapsedRealtime() - started))
    }

    fun deviceId(id: Int): String = MessageDigest.getInstance("SHA-256")
        .digest("MotoIntercom Relay peer:$id".encodeToByteArray())
        .take(8).joinToString("") { "%02x".format(it) }

    fun linkClosed(id: Int, reason: String, drops: Long, expired: Long, overflow: Long) {
        record(JSONObject().put("event", "link_closed").put("peer", deviceId(id))
            .put("reason", reason).put("dropped", drops).put("expired", expired).put("overflow", overflow))
    }

    fun sample(
        self: Int,
        state: EngineState,
        forwarded: Long,
        duplicates: Long,
        routes: Map<Int, Int>,
        paths: Map<Int, Router.VoicePath>,
        audio: AudioIo.Health,
    ) {
        val links = JSONArray()
        for (link in state.links.take(32)) {
            val l = link.info
            links.put(JSONObject().put("peer", deviceId(l.peer)).put("rssi", l.rssi)
                .put("rttMs", l.rttMs).put("backlogMs", l.backlogMs).put("queued", l.queued)
                .put("sent", l.sentFrames).put("dropped", l.dropped).put("expired", l.expiredAudio)
                .put("overflow", l.overflowAudio).put("cost", link.cost)
                .put("pingQueueMs", l.pingQueueMs).put("writePendingMs", l.writePendingMs)
                .put("slowWrites", l.slowWrites).put("voicePaused", l.voicePaused)
                .put("voiceInFlight", l.voiceInFlight).put("pausedDrops", l.pausedDrops))
        }
        val voices = JSONArray()
        for (v in state.nodes.take(32)) {
            voices.put(JSONObject().put("peer", deviceId(v.id)).put("hops", v.hops)
                .put("speaking", v.speaking).put("received", v.received).put("underruns", v.underruns)
                .put("lost", v.lost).put("late", v.late).put("depthMs", v.depthMs))
        }
        val tree = JSONArray()
        for ((child, parent) in routes.entries.take(32)) {
            tree.put(JSONObject().put("child", deviceId(child)).put("parent", deviceId(parent)))
        }
        val forwarding = JSONArray()
        for ((origin, path) in paths) {
            forwarding.put(JSONObject().put("origin", deviceId(origin)).put("counter", path.counter.toUInt().toLong())
                .put("from", deviceId(path.from)).put("targets", JSONArray(path.targets.take(32).map(::deviceId)))
                .put("repair", path.repair))
        }
        record(JSONObject().put("event", "mesh_sample").put("self", deviceId(self))
            .put("transport", state.transport.name).put("wifiOnLan", state.wifiOnLan)
            .put("internetPeers", state.internetPeers).put("internetStatus", state.internetStatus)
            .put("bitrate", state.bitrate).put("sending", state.sending).put("micMuted", state.micMuted)
            .put("inputType", state.route?.inputType).put("outputType", state.route?.outputType)
            .put("audio", JSONObject()
                .put("captureFrames", audio.captureFrames).put("micPeakDbfs", audio.micPeakDbfs)
                .put("voiceDetectedFrames", audio.voiceDetectedFrames).put("transmitOpenFrames", audio.transmitOpenFrames)
                .put("playbackFrames", audio.playbackFrames).put("playbackPeakPcm", audio.playbackPeakPcm)
                .put("trackUnderruns", audio.trackUnderruns).put("readError", audio.readError)
                .put("writeError", audio.writeError).put("voiceGain", state.volumes.voice.toDouble()))
            .put("forwarded", forwarded).put("duplicates", duplicates)
            .put("links", links).put("voices", voices).put("sourceTree", tree).put("voicePaths", forwarding))
    }

    @Synchronized
    private fun payload(version: String, deviceId: String, sinceMs: Long?): ByteArray {
        val selected = ArrayDeque<JSONObject>()
        var size = 0
        for (index in events.indices.reversed()) {
            val event = events[index]
            if (sinceMs != null && event.getLong("elapsedMs") < sinceMs) break
            size += event.toString().encodeToByteArray().size + 1
            if (size > MAX_EVENT_BYTES) break
            selected.addFirst(event)
        }
        return JSONObject().put("schema", 1).put("appVersion", version).put("deviceId", deviceId)
            .put("androidApi", Build.VERSION.SDK_INT)
            .put("events", JSONArray(selected.toList())).toString().encodeToByteArray()
    }

    fun endpoint(value: String): URI? = runCatching { URI(value.trim()) }.getOrNull()
        ?.takeIf { it.scheme.equals("https", true) && it.host != null &&
            it.userInfo == null && it.fragment == null }

    fun elapsedMs(): Long = SystemClock.elapsedRealtime() - started

    fun send(
        endpoint: URI,
        version: String,
        deviceId: String,
        collectionId: String? = null,
        sinceMs: Long? = null,
    ): String {
        val data = payload(version, deviceId, sinceMs)
        val connection = endpoint.toURL().openConnection() as HttpsURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 12_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (collectionId != null) connection.setRequestProperty("X-Relay-Collection", collectionId)
            connection.setFixedLengthStreamingMode(data.size)
            connection.outputStream.use { it.write(data) }
            check(connection.responseCode == 201)
            val reply = readReply(connection)
            val id = JSONObject(reply).getString("reportId")
            check(id.matches(Regex("[a-f0-9]{32}")))
            return id
        } finally {
            connection.disconnect()
        }
    }

    fun rideControl(endpoint: URI): JSONObject {
        val connection = URI(endpoint.toString().trimEnd('/') + "/control").toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            check(connection.responseCode == 200)
            return JSONObject(readReply(connection))
        } finally {
            connection.disconnect()
        }
    }

    private fun readReply(connection: HttpsURLConnection): String = connection.inputStream.use { input ->
        val buffer = ByteArray(512)
        var count = 0
        while (count < buffer.size) {
            val read = input.read(buffer, count, buffer.size - count)
            if (read < 0) break
            count += read
        }
        check(count < buffer.size)
        buffer.decodeToString(0, count)
    }
}
