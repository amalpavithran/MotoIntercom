package com.sanabria.motointercom.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import com.sanabria.motointercom.core.mesh.LinkSession
import com.sanabria.motointercom.core.mesh.VoiceWindow
import com.sanabria.motointercom.core.protocol.Frame
import com.sanabria.motointercom.core.protocol.FrameAssembler
import com.sanabria.motointercom.core.protocol.FrameCodec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Cliente GATT sobre la misma conexión que el canal L2CAP. No se usa para datos: solo da el RSSI del enlace, el PHY y la
 * prioridad de conexión (intervalo corto = menos latencia). En el que inicia, además, abre la conexión pidiendo también
 * Coded PHY, cosa que el socket L2CAP solo no permite.
 */
@SuppressLint("MissingPermission")
class GattHandle : BluetoothGattCallback() {
    @Volatile var gatt: BluetoothGatt? = null
    @Volatile var connected = false
        private set
    @Volatile var rssi: Int? = null
        private set
    @Volatile var txPhy = 0
        private set
    @Volatile var rxPhy = 0
        private set

    /** Se libera al conectar o al fallar. */
    val settled = CountDownLatch(1)

    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
        connected = newState == BluetoothProfile.STATE_CONNECTED
        if (connected) g.readPhy()
        settled.countDown()
    }

    override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) this.rssi = rssi
    }

    override fun onPhyUpdate(g: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) = onPhy(txPhy, rxPhy, status)

    override fun onPhyRead(g: BluetoothGatt, txPhy: Int, rxPhy: Int, status: Int) = onPhy(txPhy, rxPhy, status)

    private fun onPhy(tx: Int, rx: Int, status: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS) {
            txPhy = tx
            rxPhy = rx
        }
    }

    fun close() {
        gatt?.let {
            it.disconnect()
            it.close()
        }
        gatt = null
        connected = false
    }
}

/**
 * Un enlace L2CAP con otro móvil: un hilo lee y reconstruye tramas, otro escribe desde una cola.
 *
 * El saludo y el cifrado los lleva [session]: el Hello sale en claro y todo lo demás se cifra en el hilo de escritura,
 * justo antes de enviarlo (así el contador del cifrado sigue el orden real del cable). La voz que no sale a tiempo se
 * descarta de la cola antes de cifrarla (mejor perder 20 ms viejos que acumular retardo); el control nunca se descarta.
 */
class BleLink(
    private val socket: BluetoothSocket,
    val initiator: Boolean,
    val gatt: GattHandle,
    private val session: LinkSession,
    private val clock: () -> Long,
    private val events: Events,
) {
    interface Events {
        /** El otro es del grupo (Hello válido). Devuelve false para rechazar el enlace (hay otro mejor con ese nodo). */
        fun onPeerHello(link: BleLink, nodeId: Int): Boolean

        /** El otro ha demostrado tener la clave: el enlace ya vale. */
        fun onUp(link: BleLink)

        fun onFrame(link: BleLink, frame: Frame)

        fun onClosed(link: BleLink)
    }

    /** [bytes] es una trama ya lista (Hello en claro) o un contenido que hay que cifrar al enviarlo. */
    private class Item(
        val bytes: ByteArray,
        val raw: Boolean = false,
        val queuedAt: Long = 0,
        val ping: Boolean = false,
    )

    val createdAt = clock()

    /** Id del otro extremo (desde su Hello). */
    @Volatile var peer = 0
        private set

    /** Saludo completo: se le puede mandar voz. */
    @Volatile var ready = false
        private set

    @Volatile var rttMs: Int? = null
        private set

    @Volatile var txBytes = 0L
        private set
    @Volatile var rxBytes = 0L
        private set
    @Volatile var dropped = 0L
        private set

    @Volatile var expiredAudio = 0L
        private set

    @Volatile var overflowAudio = 0L
        private set

    @Volatile var pingQueueMs: Int? = null
        private set

    @Volatile private var writeStartedAt = 0L
    val writePendingMs: Long
        get() = writeStartedAt.let { if (it == 0L) 0L else clock() - it }

    @Volatile var slowWrites = 0L
        private set

    /** Tramas de voz que han salido de verdad (no descartadas). */
    @Volatile var sentAudio = 0L
        private set

    /** Última vez que llegó algo válido del otro (con el ping, al menos una vez por segundo). */
    @Volatile var lastRxAt = clock()
        private set

    private val closed = AtomicBoolean(false)
    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val controlQueue = ArrayDeque<Item>()
    private val audioQueue = ArrayDeque<Item>()
    private var pingQueued = false
    private val voiceWindow = VoiceWindow()

    @Volatile var voicePaused = false
        private set
    @Volatile var pausedDrops = 0L
        private set
    val voiceInFlight: Int get() = lock.withLock { voiceWindow.inFlight }
    val probeAgeMs: Long get() = lock.withLock { voiceWindow.probeAt?.let { clock() - it } ?: 0L }

    fun checkVoiceHealth() = lock.withLock {
        voiceWindow.checkStall(clock(), writePendingMs)
        syncVoiceHealth()
    }

    private fun syncVoiceHealth() {
        voicePaused = voiceWindow.paused
        if (voicePaused && audioQueue.isNotEmpty()) {
            pausedDrops += audioQueue.size
            dropped += audioQueue.size
            audioQueue.clear()
        }
    }

    val queued: Int get() = lock.withLock { controlQueue.size + audioQueue.size }

    fun start() {
        enqueueControl(Item(session.hello(), raw = true))
        thread(name = "l2cap-read") { readLoop() }
        thread(name = "l2cap-write") { writeLoop() }
    }

    /**
     * Retardo que llevan ahora los datos dentro del enlace: el mayor entre el último RTT y la edad del ping que sigue sin
     * volver. El ping va por el mismo canal que la voz, así que mide también lo que la pila Bluetooth tiene retenido.
     */
    val backlogMs: Int
        get() = maxOf(rttMs ?: 0, probeAgeMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())

    /** Contenido (tipo + cuerpo) para este enlace; se cifra al enviarlo. */
    fun send(content: ByteArray, audio: Boolean) {
        if (!ready) return
        if (!audio) {
            enqueueControl(Item(content))
            return
        }
        lock.withLock {
            if (closed.get()) return
            if (voiceWindow.paused) {
                pausedDrops++
                dropped++
                return
            }
            if (audioQueue.size == MAX_QUEUED_AUDIO) {
                audioQueue.removeFirst()
                overflowAudio++
                dropped++
            }
            audioQueue.addLast(Item(content, queuedAt = clock()))
            notEmpty.signal()
        }
    }

    /** Timestamp pings in the writer, after they clear the application queue. */
    fun ping(): Unit = lock.withLock {
        if (!ready || closed.get() || pingQueued || voiceWindow.probeAt != null ||
            controlQueue.size >= MAX_QUEUED_CONTROL
        ) return
        pingQueued = true
        controlQueue.addLast(Item(ByteArray(0), queuedAt = clock(), ping = true))
        notEmpty.signal()
    }

    fun close(reason: String = "local") {
        if (!closed.compareAndSet(false, true)) return
        com.sanabria.motointercom.engine.Diagnostics.linkClosed(peer, reason, dropped, expiredAudio, overflowAudio)
        lock.withLock { notEmpty.signalAll() }
        runCatching { socket.close() }
        gatt.close()
        events.onClosed(this)
    }

    private fun enqueueControl(item: Item): Unit = lock.withLock {
        if (closed.get() || controlQueue.size >= MAX_QUEUED_CONTROL) return
        controlQueue.addLast(item)
        notEmpty.signal()
    }

    private fun readLoop() {
        val buf = ByteArray(maxOf(socket.maxReceivePacketSize, 1024))
        val assembler = FrameAssembler { b, off, len -> onContent(b, off, len) }
        try {
            val input = socket.inputStream
            while (!closed.get()) {
                val n = input.read(buf)
                if (n < 0) break
                rxBytes += n
                assembler.feed(buf, 0, n)
            }
        } catch (_: Exception) {
            // Enlace caído o trama corrupta: se cierra igual
        } finally {
            close("socket_read")
        }
    }

    private fun onContent(b: ByteArray, off: Int, len: Int) {
        val e = session.onContent(b, off, len)
        if (e != null && e !is LinkSession.Event.Failed) lastRxAt = clock()
        when (e) {
            is LinkSession.Event.PeerHello -> {
                peer = e.nodeId
                if (events.onPeerHello(this, e.nodeId)) {
                    enqueueControl(Item(FrameCodec.encodeBody(Frame.Ready)))
                } else {
                    close()
                }
            }
            LinkSession.Event.Up -> {
                ready = true
                events.onUp(this)
            }
            is LinkSession.Event.Received -> when (val f = e.frame) {
                is Frame.Ping -> lock.withLock {
                    if (!closed.get() && ready) {
                        // Receipts unblock the opposite writer. Reserve room ahead of routing announcements.
                        if (controlQueue.size >= MAX_QUEUED_CONTROL) {
                            val last = controlQueue.last()
                            if (last.ping) pingQueued = false
                            controlQueue.removeLast()
                        }
                        controlQueue.addFirst(Item(FrameCodec.encodeBody(Frame.Pong(f.time))))
                        notEmpty.signal()
                    }
                }
                is Frame.Pong -> lock.withLock {
                    voiceWindow.acknowledge(f.time, clock())?.let {
                        rttMs = it
                        syncVoiceHealth()
                        notEmpty.signal()
                    }
                }
                else -> events.onFrame(this, f)
            }
            is LinkSession.Event.Failed -> close("session_rejected")
            null -> Unit
        }
    }

    private fun writeLoop() {
        try {
            val out = socket.outputStream
            while (true) {
                var voice = false
                val item = lock.withLock {
                    while (controlQueue.isEmpty() && !voiceWindow.needsProbe &&
                        (audioQueue.isEmpty() || !voiceWindow.canWrite) && !closed.get()
                    ) notEmpty.await()
                    if (closed.get()) return
                    val control = controlQueue.removeFirstOrNull()
                    when {
                        control?.ping == true || (control == null && voiceWindow.needsProbe) -> {
                            val now = clock()
                            pingQueueMs = control?.let { (now - it.queuedAt).toInt() } ?: 0
                            voiceWindow.markProbe(now)
                            pingQueued = false
                            Item(FrameCodec.encodeBody(Frame.Ping(now.toInt())))
                        }
                        control != null -> control
                        else -> {
                            val next = audioQueue.removeFirst()
                            if (clock() - next.queuedAt > MAX_AUDIO_AGE_MS) {
                                dropped++
                                expiredAudio++
                                null
                            } else {
                                voiceWindow.reserve()
                                voice = true
                                next
                            }
                        }
                    }
                } ?: continue
                val bytes = if (item.raw) item.bytes else session.seal(item.bytes)
                val started = clock()
                writeStartedAt = started
                try {
                    out.write(bytes)
                    out.flush()
                } finally {
                    if (clock() - started >= SLOW_WRITE_MS) slowWrites++
                    writeStartedAt = 0L
                }
                txBytes += bytes.size
                if (voice) sentAudio++
            }
        } catch (_: Exception) {
            close("socket_write")
        }
    }

    private companion object {
        /** 100 ms de voz por enlace; más es retardo que nadie quiere oír. */
        const val MAX_QUEUED_AUDIO = 5
        const val MAX_QUEUED_CONTROL = 64

        const val MAX_AUDIO_AGE_MS = 120L
        const val SLOW_WRITE_MS = 100L
    }
}
