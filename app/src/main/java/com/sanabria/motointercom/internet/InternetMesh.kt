package com.sanabria.motointercom.internet

import android.content.Context
import android.util.Base64
import com.sanabria.motointercom.ble.LinkSocket
import com.sanabria.motointercom.ble.SocketLink
import com.sanabria.motointercom.core.crypto.CryptoProvider
import com.sanabria.motointercom.core.crypto.GroupKeys
import com.sanabria.motointercom.core.mesh.LinkSession
import com.sanabria.motointercom.core.mesh.LinkTransport
import com.sanabria.motointercom.core.protocol.Frame
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.*
import java.io.InputStream
import java.io.OutputStream
import java.io.IOException
import java.io.ByteArrayInputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class InternetMesh(
    context: Context,
    endpoint: String,
    private val self: Int,
    groupKey: ByteArray,
    private val crypto: CryptoProvider,
    private val keys: GroupKeys,
    private val listener: LinkTransport.Listener,
    private val clock: () -> Long,
) {
    private val app = context.applicationContext
    private val url = URL(endpoint.trim().trimEnd('/') + "/v1/hybrid").also {
        require(it.protocol == "https" && it.userInfo == null && it.query == null && it.ref == null)
    }
    private val room = hybridRoomToken(crypto, groupKey)
    private val id = newId()
    private val rtc = Executors.newSingleThreadScheduledExecutor()
    private val poll = Executors.newSingleThreadScheduledExecutor()
    private val outgoing = ConcurrentLinkedQueue<JSONObject>()
    private val calls = ConcurrentHashMap<String, Call>()
    private var factory: PeerConnectionFactory? = null
    private var servers = emptyList<PeerConnection.IceServer>()
    @Volatile private var stopped = false
    @Volatile var status = "connecting"
        private set

    fun start() {
        rtc.execute {
            try {
                initialize(app)
                factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
                poll.scheduleWithFixedDelay(::exchange, 0, 750, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                status = "unavailable"
            } catch (_: LinkageError) {
                status = "unavailable"
            }
        }
        rtc.scheduleWithFixedDelay(::health, 500, 500, TimeUnit.MILLISECONDS)
    }

    fun snapshot() = calls.values.mapNotNull { it.link?.takeIf { link -> link.ready }?.stats() }
    fun send(peer: Int, content: ByteArray, audio: Boolean) {
        calls.values.firstOrNull { it.node == peer }?.link?.send(content, audio)
    }

    fun stop() {
        stopped = true
        poll.shutdownNow()
        dispatch {
            calls.values.toList().forEach { it.close() }
            factory?.dispose()
            rtc.shutdown()
        }
    }

    private fun dispatch(action: () -> Unit) {
        if (!rtc.isShutdown) runCatching { rtc.execute(action) }
    }

    private var nextIceAt = 0L
    private fun exchange() {
        val batch = JSONArray()
        repeat(16) { outgoing.poll()?.let(batch::put) }
        val requestIce = clock() >= nextIceAt
        try {
            val response = (url.openConnection() as HttpsURLConnection).let { connection ->
                try {
                    connection.connectTimeout = 2500
                    connection.readTimeout = 5500
                    connection.instanceFollowRedirects = false
                    connection.requestMethod = "POST"
                    connection.setRequestProperty("Authorization", "Bearer " + room)
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.doOutput = true
                    val body = JSONObject().put("id", id).put("node", self)
                        .put("signals", batch).put("ice", requestIce).toString().encodeToByteArray()
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                    JSONObject(connection.inputStream.use { stream ->
                        ByteArray(262145).let { bytes ->
                            var size = 0
                            while (size < bytes.size) {
                                val count = stream.read(bytes, size, bytes.size - size)
                                if (count < 0) break
                                size += count
                            }
                            check(size < bytes.size)
                            String(bytes, 0, size, Charsets.UTF_8)
                        }
                    })
                } finally {
                    connection.disconnect()
                }
            }
            if (requestIce) nextIceAt = clock() + 30 * 60_000L
            status = "online"
            dispatch { if (!stopped) runCatching { reconcile(response) } }
        } catch (_: Exception) {
            status = "unavailable"
            // Negotiation is retried with a new call ID if either SDP was lost.
        }
    }

    private fun reconcile(response: JSONObject) {
        response.optJSONArray("ice")?.let { ice ->
            servers = (0 until ice.length()).map { i ->
                val item = ice.getJSONObject(i)
                val urls = item.optJSONArray("urls")?.let { list ->
                    (0 until list.length()).map(list::getString)
                } ?: listOf(item.getString("urls"))
                PeerConnection.IceServer.builder(urls)
                    .setUsername(item.optString("username"))
                    .setPassword(item.optString("credential")).createIceServer()
            }
        }
        val roster = response.getJSONArray("peers")
        val peers = (0 until roster.length()).associate {
            val peer = roster.getJSONObject(it)
            peer.getString("id") to peer.getInt("node")
        }
        calls.values.filter { peers[it.remote] != it.node && it.link?.ready != true }.forEach { it.close() }
        val signals = response.getJSONArray("signals")
        for (i in 0 until signals.length()) {
            val signal = signals.getJSONObject(i)
            val remote = signal.getString("from")
            val node = peers[remote] ?: continue
            if (node == self) continue
            val callId = signal.getString("call")
            val sdp = signal.getString("sdp")
            when (signal.getString("type")) {
                "offer" -> if (remote < id) {
                    calls[remote]?.close()
                    create(remote, node, callId, false)?.remoteDescription(SessionDescription.Type.OFFER, sdp)
                }
                "answer" -> calls[remote]?.takeIf { it.callId == callId && it.initiator }
                    ?.remoteDescription(SessionDescription.Type.ANSWER, sdp)
            }
        }
        val known = calls.values.map { it.node }.toMutableSet()
        for ((remote, node) in peers.toSortedMap()) {
            if (id < remote && node != self && known.add(node)) {
                create(remote, node, newId(), true)?.offer()
            }
        }
    }

    private fun create(remote: String, node: Int, callId: String, initiator: Boolean): Call? {
        val call = Call(remote, node, callId, initiator)
        val config = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            // Advertise cellular and other internet-capable paths without binding the whole app.
            candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.ALL
        }
        call.pc = factory?.createPeerConnection(config, call) ?: return null
        calls[remote] = call
        return call
    }

    private fun health() {
        if (stopped) return
        val now = clock()
        calls.values.toList().forEach { call ->
            val link = call.link
            when {
                link?.ready != true && now - call.started > 16_000 -> call.close()
                link != null && (now - link.lastRxAt > 6_000 || link.probeAgeMs > 6_000) -> call.close()
                link != null -> {
                    link.checkVoiceHealth()
                    link.ping()
                }
            }
        }
    }

    private inner class Call(
        val remote: String,
        val node: Int,
        val callId: String,
        val initiator: Boolean,
    ) : PeerConnection.Observer {
        lateinit var pc: PeerConnection
        val started = clock()
        @Volatile var link: SocketLink? = null
        private var channel: DataChannel? = null
        private var sentSdp = false
        @Volatile private var closed = false

        fun offer() {
            attach(pc.createDataChannel("relay-v4", DataChannel.Init()))
            pc.createOffer(Description(onCreate = { if (!closed) setLocal(it) }), MediaConstraints())
        }

        fun remoteDescription(type: SessionDescription.Type, text: String) {
            pc.setRemoteDescription(Description(onSet = {
                if (!closed && type == SessionDescription.Type.OFFER) {
                    pc.createAnswer(Description(onCreate = { if (!closed) setLocal(it) }), MediaConstraints())
                }
            }), SessionDescription(type, text))
        }

        private fun setLocal(sdp: SessionDescription) {
            pc.setLocalDescription(Description(onSet = { signalWhenReady() }), sdp)
        }

        private fun signalWhenReady() {
            if (closed || sentSdp || pc.iceGatheringState() != PeerConnection.IceGatheringState.COMPLETE) return
            val sdp = pc.localDescription ?: return
            sentSdp = true
            outgoing.add(JSONObject().put("to", remote).put("call", callId)
                .put("type", sdp.type.canonicalForm()).put("sdp", sdp.description))
        }

        private fun attach(dc: DataChannel) {
            if (closed || channel != null || dc.label() != "relay-v4") {
                dc.dispose()
                return
            }
            channel = dc
            val transport = ChannelSocket(dc) { dispatch { close() } }
            fun open() {
                if (closed || link != null || dc.state() != DataChannel.State.OPEN) return
                val created = SocketLink(transport, initiator, session = LinkSession(crypto, keys, self, initiator),
                    clock = clock, events = object : SocketLink.Events {
                        override fun onPeerHello(link: SocketLink, nodeId: Int) = node == nodeId && !closed
                        override fun onUp(link: SocketLink) {
                            if (!closed) listener.onLinkUp(node)
                        }
                        override fun onFrame(link: SocketLink, frame: Frame) {
                            if (!closed) listener.onFrame(node, frame)
                        }
                        override fun onClosed(link: SocketLink) {
                            dispatch { close() }
                        }
                    })
                link = created
                created.start()
            }
            dc.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) = Unit
                override fun onStateChange() = dispatch {
                    if (!closed) when (dc.state()) {
                        DataChannel.State.OPEN -> open()
                        DataChannel.State.CLOSED -> close()
                        else -> Unit
                    }
                }
                override fun onMessage(buffer: DataChannel.Buffer) {
                    if (buffer.binary) transport.accept(buffer.data)
                }
            })
            open()
        }

        fun close() {
            if (closed) return
            closed = true
            calls.remove(remote, this)
            link?.let {
                it.close("internet_closed")
                if (it.ready && !stopped) listener.onLinkDown(node)
            }
            channel?.unregisterObserver()
            // PeerConnection owns its remotely created channel; dispose the Java handle first.
            channel?.dispose()
            pc.dispose()
        }

        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = dispatch { signalWhenReady() }
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            if (state == PeerConnection.IceConnectionState.FAILED) dispatch { close() }
        }
        override fun onDataChannel(dc: DataChannel) = dispatch { attach(dc) }
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceCandidate(candidate: IceCandidate) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onRenegotiationNeeded() = Unit
    }

    private class ChannelSocket(private val channel: DataChannel, private val onClose: () -> Unit) : LinkSocket {
        private val queue = ArrayBlockingQueue<ByteArray>(64)
        @Volatile private var stopped = false
        fun accept(bytes: ByteBuffer) {
            if (stopped) return
            if (bytes.remaining() !in 1..4096 || !queue.offer(ByteArray(bytes.remaining()).also { bytes.get(it) })) onClose()
        }
        override val readSize = 4096
        override val inputStream = object : InputStream() {
            private var current = ByteArrayInputStream(byteArrayOf())
            override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                while (!stopped) {
                    val count = current.read(b, off, len)
                    if (count > 0) return count
                    current = ByteArrayInputStream(queue.take())
                }
                return -1
            }
        }
        override val outputStream = object : OutputStream() {
            override fun write(value: Int) = write(byteArrayOf(value.toByte()))
            @Synchronized
            override fun write(bytes: ByteArray, off: Int, len: Int) {
                if (stopped || channel.bufferedAmount() > 4096 ||
                    !channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes, off, len), true))) {
                    throw IOException("WebRTC data channel unavailable")
                }
            }
        }
        override fun close() {
            if (stopped) return
            synchronized(outputStream) { stopped = true }
            queue.clear()
            queue.offer(byteArrayOf())
            onClose()
        }
    }

    private inner class Description(
        val onSet: () -> Unit = {},
        val onCreate: (SessionDescription) -> Unit = {},
    ) : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) = dispatch { if (!stopped) onCreate(sdp) }
        override fun onSetSuccess() = dispatch { if (!stopped) onSet() }
        override fun onCreateFailure(error: String) = Unit
        override fun onSetFailure(error: String) = Unit
    }

    companion object {
        private var initialized = false
        @Synchronized private fun initialize(context: Context) {
            if (!initialized) {
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
                initialized = true
            }
        }
        private fun newId() = UUID.randomUUID().toString().replace("-", "")
    }
}

internal fun hybridRoomToken(crypto: CryptoProvider, groupKey: ByteArray): String = Base64.encodeToString(
    crypto.hmacSha256(groupKey, "motointercom/hybrid-room/v1".encodeToByteArray()),
    Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
)
