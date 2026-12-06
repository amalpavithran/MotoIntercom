package com.sanabria.motointercom.core.mesh

import com.sanabria.motointercom.core.protocol.Frame
import com.sanabria.motointercom.core.protocol.FrameCodec
import com.sanabria.motointercom.core.protocol.Seq
import kotlin.random.Random

/**
 * Encaminamiento de la malla: entrega la voz que llega a este nodo, la reenvía a quien le toca según [Topology] e inunda
 * los estados de enlace. No es seguro entre hilos: quien lo use lo protege con un cerrojo.
 */
class Router(private val topology: Topology, private val out: Output) {

    interface Output {
        /**
         * Encola el contenido de una trama (tipo + cuerpo, en claro) en el enlace con [peer]; el enlace lo cifra al
         * enviarlo. [audio] = se puede descartar si el enlace va atascado.
         */
        fun send(peer: Int, content: ByteArray, audio: Boolean)

        /** Voz de otro nodo para reproducir. */
        fun deliver(audio: Frame.Audio)
    }

    private val selfId get() = topology.selfId
    data class VoicePath(val counter: Int, val from: Int, val targets: List<Int>, val repair: Boolean)

    private val paths = LinkedHashMap<Int, VoicePath>()
    private val repairs = HashMap<Int, SeenWindow>()
    private val seen = HashMap<Int, SeenWindow>()
    private var linkStateVersion = Random.nextInt(0x10000)

    var duplicates = 0L
        private set
    var forwarded = 0L
        private set

    fun voicePaths(): Map<Int, VoicePath> = paths.toMap()

    private fun recordPath(origin: Int, counter: Int, from: Int, targets: List<Int>, repair: Boolean) {
        if (origin !in paths && paths.size >= FrameCodec.MAX_NEIGHBORS) {
            paths.remove(paths.keys.first())
        }
        paths[origin] = VoicePath(counter, from, targets, repair)
    }

    fun sourceTree(): Map<Int, Int> = topology.tree(selfId).orEmpty().filterKeys { it != selfId }

    /** Select the forwarding tree at the source so relays use the same plan. */
    fun sendLocalAudio(session: Int, counter: Int, flags: Int, payload: ByteArray) {
        val parents = sourceTree()
        val repair = !topology.readyForTree() || parents.size > FrameCodec.MAX_NEIGHBORS
        val targets = topology.voiceNeighbors().filter { repair || parents[it] == selfId }
        recordPath(selfId, counter, selfId, targets, repair)
        val voiceFlags = if (repair) flags or Frame.Audio.REPAIR else flags
        for (peer in targets) {
            val branch = if (repair) emptyMap() else branchFor(peer, parents)
            val frame = Frame.Audio(selfId, session, counter, voiceFlags, 0, payload, branch)
            out.send(peer, FrameCodec.encodeBody(frame), true)
        }
    }

    // Include only this destination's descendants. A direct leaf needs no node IDs in its voice header.
    private fun branchFor(peer: Int, parents: Map<Int, Int>): Map<Int, Int> {
        return parents.filter { (child, parent) ->
            if (child == peer) return@filter false
            var ancestor = parent
            repeat(parents.size) {
                if (ancestor == peer) return@filter true
                ancestor = parents[ancestor] ?: return@filter false
            }
            false
        }
    }

    fun onAudio(from: Int, f: Frame.Audio) {
        if (f.origin == selfId) return
        val window = seen[f.origin]?.takeIf { it.session == f.session } ?: SeenWindow(f.session).also { seen[f.origin] = it }
        val first = window.firstTime(f.counter)
        if (first) out.deliver(f) else duplicates++
        if (f.hops + 1 >= MAX_HOPS) {
            if (first) recordPath(f.origin, f.counter, from, emptyList(), false)
            return
        }

        val neighbors = topology.voiceNeighbors()
        val children = f.parents.filterValues { it == selfId }.keys
        val repair = f.flags and Frame.Audio.REPAIR != 0 || children.any { it !in neighbors }
        if (repair) {
            // A repair can cross nodes that already played the frame. Each node repairs it at most once.
            val window = repairs[f.origin]?.takeIf { it.session == f.session }
                ?: SeenWindow(f.session).also { repairs[f.origin] = it }
            if (!window.firstTime(f.counter)) return
        } else if (!first) {
            return
        }
        val targets = neighbors.filter { it != from && it != f.origin && (repair || it in children) }
        recordPath(f.origin, f.counter, from, targets, repair)
        for (peer in targets) {
            val branch = if (repair) emptyMap() else branchFor(peer, f.parents)
            out.send(peer, FrameCodec.encodeBody(f.nextHop(branch, repair)), true)
        }
        forwarded += targets.size
    }

    fun onLinkState(from: Int, f: Frame.LinkState, now: Long) {
        if (!topology.onLinkState(f, now)) return
        if (f.hops + 1 >= MAX_HOPS) return
        val content = FrameCodec.encodeBody(f.copy(hops = f.hops + 1))
        for (p in topology.localNeighbors) if (p != from && p != f.origin) out.send(p, content, false)
    }

    /** Anuncia los vecinos de este nodo y el coste de cada enlace. Se llama periódicamente y cada vez que cambian. */
    fun announce() {
        val local = topology.localNeighbors
        if (local.isEmpty()) return
        linkStateVersion = Seq.next(linkStateVersion)
        val ls = Frame.LinkState(selfId, linkStateVersion, 0, topology.selfName, topology.selfInputLatencyMs, topology.localLinks)
        val content = FrameCodec.encodeBody(ls)
        for (p in local) out.send(p, content, false)
    }

    /** El nodo desapareció de la malla. */
    fun forget(origin: Int) {
        seen.remove(origin)
        repairs.remove(origin)
        paths.remove(origin)
    }

    companion object {
        /** Límite de saltos: corta bucles si las vistas de la malla difieren un momento. */
        const val MAX_HOPS = 8
    }
}

/**
 * Detecta duplicados dentro de una sesión de un emisor. El contador no se repite en la sesión, así que basta con
 * recordar los últimos [SLOTS] (20 s de voz): un duplicado llega por otro camino en milisegundos.
 */
class SeenWindow(val session: Int) {
    private val counters = IntArray(SLOTS)
    private val used = BooleanArray(SLOTS)

    fun firstTime(counter: Int): Boolean {
        val i = counter and (SLOTS - 1)
        if (used[i] && counters[i] == counter) return false
        counters[i] = counter
        used[i] = true
        return true
    }

    private companion object {
        const val SLOTS = 1024
    }
}
