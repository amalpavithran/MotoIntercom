package com.sanabria.motointercom.wifi

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.sanabria.motointercom.ble.LinkSocket
import com.sanabria.motointercom.ble.LinkStats
import com.sanabria.motointercom.ble.SocketLink
import com.sanabria.motointercom.core.crypto.CryptoProvider
import com.sanabria.motointercom.core.crypto.GroupKeys
import com.sanabria.motointercom.core.mesh.LinkSession
import com.sanabria.motointercom.core.mesh.LinkTransport
import com.sanabria.motointercom.core.protocol.AdvInfo
import com.sanabria.motointercom.core.protocol.Frame
import com.sanabria.motointercom.core.protocol.FrameCodec
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread

/** Local IPv4 discovery, followed by the same authenticated ordered streams used over Bluetooth. */
@SuppressLint("MissingPermission")
internal class WifiMesh(
    context: Context,
    private val selfId: Int,
    private val crypto: CryptoProvider,
    private val keys: GroupKeys,
    private val listener: LinkTransport.Listener,
    private val clock: () -> Long,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val multicast = context.getSystemService(WifiManager::class.java)
        .createMulticastLock("MotoIntercom:hotspot").apply { setReferenceCounted(false) }

    private data class LocalAddress(val address: Inet4Address, val broadcast: Inet4Address, val prefix: Int, val network: Network?) {
        fun contains(other: Inet4Address): Boolean {
            val whole = prefix / 8
            val mask = 0xFF shl (8 - prefix % 8)
            val a = address.address
            val b = other.address
            return (0 until whole).all { a[it] == b[it] } &&
                (prefix % 8 == 0 || ((a[whole].toInt() xor b[whole].toInt()) and mask) == 0)
        }
    }

    private data class Peer(val address: Inet4Address, val port: Int, val seenAt: Long)
    private val lock = Any()
    private val links = HashMap<SocketLink, Pair<Socket, Int?>>()
    private val peers = LinkedHashMap<Int, Peer>()
    private val pending = HashMap<Int, Socket>()
    private val lastAttempt = HashMap<Int, Long>()
    @Volatile private var running = false
    @Volatile private var local = emptyList<LocalAddress>()
    private var server: ServerSocket? = null
    private var discovery: DatagramSocket? = null
    private var lastPingAt = 0L
    private val discovered = LinkedHashMap<String, NsdServiceInfo>()
    private val resolveAttempt = HashMap<String, Long>()
    private var resolving = false
    private val servicePrefix = "relay-${FrameCodec.PROTOCOL}-${keys.advId.toUInt().toString(16)}-"

    val networkReady: Boolean get() = local.isNotEmpty()
    fun snapshot(): List<LinkStats> = synchronized(lock) { links.keys.filter { it.ready }.map { it.stats() } }

    fun start() {
        val srv = ServerSocket()
        server = srv
        srv.bind(InetSocketAddress(0))
        val udp = DatagramSocket(null)
        discovery = udp
        udp.broadcast = true
        udp.bind(InetSocketAddress(DISCOVERY_PORT))
        udp.soTimeout = 250
        multicast.acquire()
        running = true
        advertiseService(srv.localPort)
        thread(name = "wifi-accept") { accept(srv) }
        thread(name = "wifi-discovery") { discover(udp, srv.localPort) }
    }

    fun send(peer: Int, content: ByteArray, audio: Boolean) {
        val link = synchronized(lock) { links.keys.firstOrNull { it.ready && it.peer == peer } }
        link?.send(content, audio)
    }

    fun stop() {
        val (connected, connecting) = synchronized(lock) {
            running = false
            val result = links.keys.toList() to pending.values.toList()
            links.clear()
            pending.clear()
            peers.clear()
            lastAttempt.clear()
            discovered.clear()
            resolveAttempt.clear()
            result
        }
        local = emptyList()
        runCatching { nsd.stopServiceDiscovery(serviceDiscovery) }
        runCatching { nsd.unregisterService(registration) }
        runCatching { discovery?.close() }
        runCatching { server?.close() }
        connecting.forEach { runCatching { it.close() } }
        connected.forEach { it.close() }
        if (multicast.isHeld) multicast.release()
    }

    private fun accept(server: ServerSocket) {
        while (running) {
            val socket = try { server.accept() } catch (_: IOException) { return }
            val sender = socket.inetAddress as? Inet4Address
            val address = socket.localAddress
            if (sender == null || local.none { it.address == address && it.contains(sender) }) {
                socket.close()
                continue
            }
            attach(socket, null)
        }
    }

    private fun discover(udp: DatagramSocket, port: Int) {
        val message = SIGNATURE + AdvInfo(FrameCodec.PROTOCOL, keys.advId, selfId, port).encode()
        val packet = DatagramPacket(ByteArray(message.size + 1), message.size + 1)
        var lastBeacon = Long.MIN_VALUE / 2
        while (running) {
            val now = clock()
            if (now - lastBeacon >= BEACON_MS) {
                lastBeacon = now
                local = wifiAddresses()
                for (address in local) runCatching {
                    DatagramSocket(null).use { out ->
                        address.network?.bindSocket(out)
                        out.bind(InetSocketAddress(address.address, 0))
                        out.broadcast = true
                        out.send(DatagramPacket(message, message.size, address.broadcast, DISCOVERY_PORT))
                    }
                }
            }
            try {
                packet.length = packet.data.size
                udp.receive(packet)
                if (packet.length == message.size) onBeacon(packet, now)
            } catch (_: SocketTimeoutException) {
                // Still check liveness when no peer is broadcasting.
            } catch (_: IOException) {
                return
            }
            tick(now)
        }
    }

    private fun onBeacon(packet: DatagramPacket, now: Long) {
        if (SIGNATURE.indices.any { packet.data[it] != SIGNATURE[it] }) return
        val address = packet.address as? Inet4Address ?: return
        if (local.none { it.contains(address) } || local.any { it.address == address }) return
        val info = AdvInfo.decode(packet.data.copyOfRange(SIGNATURE.size, packet.length)) ?: return
        if (info.protocol != FrameCodec.PROTOCOL || info.groupId != keys.advId ||
            info.nodeId == selfId || info.psm == 0) return
        rememberPeer(info.nodeId, address, info.psm, now)
    }

    private fun rememberPeer(id: Int, address: Inet4Address, port: Int, now: Long) = synchronized(lock) {
        if (!running || (id !in peers && peers.size >= MAX_PEERS * 2)) return@synchronized
        peers[id] = Peer(address, port, now)
    }

    private fun advertiseService(port: Int) {
        val service = NsdServiceInfo().apply {
            serviceName = servicePrefix + selfId.toUInt().toString(16)
            serviceType = SERVICE_TYPE
            this.port = port
        }
        runCatching { nsd.registerService(service, NsdManager.PROTOCOL_DNS_SD, registration) }
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, serviceDiscovery) }
    }

    private val registration = object : NsdManager.RegistrationListener {
        override fun onRegistrationFailed(service: NsdServiceInfo, error: Int) = Unit
        override fun onUnregistrationFailed(service: NsdServiceInfo, error: Int) = Unit
        override fun onServiceRegistered(service: NsdServiceInfo) = Unit
        override fun onServiceUnregistered(service: NsdServiceInfo) = Unit
    }

    private fun servicePeer(name: String): Int? {
        if (!name.startsWith(servicePrefix)) return null
        return name.removePrefix(servicePrefix).substringBefore(" (").toUIntOrNull(16)?.toInt()
            ?.takeIf { it != selfId }
    }

    private val serviceDiscovery = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
        override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit

        override fun onServiceFound(service: NsdServiceInfo) {
            val name = service.serviceName
            if (servicePeer(name) == null) return
            synchronized(lock) {
                if (running && (name in discovered || discovered.size < MAX_PEERS * 2)) {
                    discovered[name] = service
                }
            }
        }

        override fun onServiceLost(service: NsdServiceInfo) {
            synchronized(lock) {
                discovered.remove(service.serviceName)
                resolveAttempt.remove(service.serviceName)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNext(now: Long) {
        if (local.isEmpty()) return
        val service = synchronized(lock) {
            if (!running || resolving) return
            val next = discovered.values.firstOrNull {
                now - (resolveAttempt[it.serviceName] ?: Long.MIN_VALUE / 2) >= RESOLVE_MS
            } ?: return
            resolveAttempt[next.serviceName] = now
            resolving = true
            next
        }
        val result = runCatching {
            nsd.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    synchronized(lock) { resolving = false }
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val id = servicePeer(serviceInfo.serviceName)
                    val hosts = if (Build.VERSION.SDK_INT >= 34) serviceInfo.hostAddresses else listOfNotNull(serviceInfo.host)
                    val address = hosts.filterIsInstance<Inet4Address>().firstOrNull { host ->
                        local.any { it.contains(host) } && local.none { it.address == host }
                    }
                    if (id != null && address != null && serviceInfo.port in 1..65535) {
                        rememberPeer(id, address, serviceInfo.port, clock())
                    }
                    synchronized(lock) { resolving = false }
                }
            })
        }
        if (result.isFailure) synchronized(lock) { resolving = false }
    }

    private fun tick(now: Long) {
        resolveNext(now)
        val pingDue = now - lastPingAt >= 500L
        if (pingDue) lastPingAt = now
        val open = synchronized(lock) {
            peers.entries.removeAll { now - it.value.seenAt > PEER_TTL_MS }
            lastAttempt.keys.retainAll(peers.keys)
            links.toMap()
        }
        for ((link, entry) in open) {
            val socket = entry.first
            val reason = when {
                local.none { it.address == socket.localAddress } -> "wifi_interface_changed"
                !link.ready && now - link.createdAt > TIMEOUT_MS -> "handshake_timeout"
                link.probeAgeMs > TIMEOUT_MS || link.writePendingMs > TIMEOUT_MS -> "send_timeout"
                link.ready && now - link.lastRxAt > TIMEOUT_MS -> "receive_timeout"
                else -> null
            }
            if (reason != null) link.close(reason) else if (link.ready) {
                link.checkVoiceHealth()
                if (pingDue) link.ping()
            }
        }
        val candidates = synchronized(lock) { peers.toMap() }
        for ((id, peer) in candidates) if (selfId < id) connect(id, peer, now)
    }

    private fun connect(id: Int, peer: Peer, now: Long) {
        val source = local.firstOrNull { it.contains(peer.address) } ?: return
        val socket = synchronized(lock) {
            if (!running || pending.size + links.size >= MAX_PEERS ||
                id in pending || links.any { (link, entry) -> entry.second == id || link.peer == id } ||
                now - (lastAttempt[id] ?: Long.MIN_VALUE / 2) < RETRY_MS) return
            lastAttempt[id] = now
            Socket().also { pending[id] = it }
        }
        thread(name = "wifi-connect") {
            try {
                source.network?.bindSocket(socket)
                socket.bind(InetSocketAddress(source.address, 0))
                socket.connect(InetSocketAddress(peer.address, peer.port), 1500)
                attach(socket, id)
            } catch (_: IOException) {
                runCatching { socket.close() }
            } finally {
                synchronized(lock) { pending.remove(id, socket) }
            }
        }
    }

    private fun attach(socket: Socket, expected: Int?) {
        val initiator = expected != null
        try {
            socket.tcpNoDelay = true
            socket.sendBufferSize = 4096
        } catch (_: IOException) {
            runCatching { socket.close() }
            return
        }
        val transport = object : LinkSocket {
            override val inputStream get() = socket.getInputStream()
            override val outputStream get() = socket.getOutputStream()
            override val readSize = 2048
            override fun close() = socket.close()
        }
        val link = SocketLink(transport, initiator, session = LinkSession(crypto, keys, selfId, initiator),
            clock = clock, events = events)
        val registered = synchronized(lock) {
            if (!running || links.size >= MAX_PEERS) false else {
                links[link] = socket to expected
                true
            }
        }
        if (registered) link.start() else runCatching { socket.close() }
    }

    private val events = object : SocketLink.Events {
        override fun onPeerHello(link: SocketLink, nodeId: Int): Boolean = synchronized(lock) {
            val entry = links[link] ?: return false
            val expected = entry.second
            running && (expected == nodeId || (expected == null && nodeId < selfId)) &&
                links.keys.none { it !== link && it.peer == nodeId }
        }

        override fun onUp(link: SocketLink) {
            if (synchronized(lock) { running && link in links }) listener.onLinkUp(link.peer)
        }

        override fun onFrame(link: SocketLink, frame: Frame) {
            if (running) listener.onFrame(link.peer, frame)
        }

        override fun onClosed(link: SocketLink) {
            val down = synchronized(lock) { links.remove(link) != null && running && link.ready }
            if (down) listener.onLinkDown(link.peer)
        }
    }

    @Suppress("DEPRECATION")
    private fun wifiAddresses(): List<LocalAddress> = runCatching {
        val clientInterfaces = connectivity.allNetworks.mapNotNull { network ->
            if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                connectivity.getLinkProperties(network)?.interfaceName?.let { it to network }
            } else null
        }.toMap()
        NetworkInterface.getNetworkInterfaces().toList().flatMap { nic ->
            // A phone hosting a hotspot has a downstream Wi-Fi interface outside ConnectivityManager's client networks.
            if (!nic.isUp || (nic.name !in clientInterfaces && HOTSPOT_PREFIXES.none { nic.name.startsWith(it) })) {
                emptyList()
            } else nic.interfaceAddresses.mapNotNull { link ->
                val address = link.address as? Inet4Address ?: return@mapNotNull null
                val broadcast = link.broadcast as? Inet4Address ?: return@mapNotNull null
                val prefix = link.networkPrefixLength.toInt()
                if (prefix !in 1..30 || address.isLoopbackAddress) null else LocalAddress(address, broadcast, prefix, clientInterfaces[nic.name])
            }
        }
    }.getOrDefault(emptyList())

    companion object {
        private val SIGNATURE = "MOTO-WIFI".encodeToByteArray()
        private val HOTSPOT_PREFIXES = listOf("wlan", "ap", "softap", "swlan")
        private const val SERVICE_TYPE = "_moto-relay._tcp."
        private const val RESOLVE_MS = 3000L
        private const val DISCOVERY_PORT = 42953
        private const val BEACON_MS = 1000L
        private const val PEER_TTL_MS = 6000L
        private const val TIMEOUT_MS = 6000L
        private const val RETRY_MS = 2500L
        private const val MAX_PEERS = 16
    }
}
