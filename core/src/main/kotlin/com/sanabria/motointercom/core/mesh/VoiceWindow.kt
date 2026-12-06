package com.sanabria.motointercom.core.mesh

/**
 * A pong is a cumulative receipt for voice written before its ping on the ordered link.
 * The caller serializes access and reserves a voice slot before writing it.
 */
class VoiceWindow {
    var inFlight = 0
        private set
    var paused = false
        private set
    var probeAt: Long? = null
        private set
    private var coveredByProbe = 0
    private var healthyProbes = 0

    val canWrite: Boolean get() = !paused && inFlight < MAX_IN_FLIGHT
    val needsProbe: Boolean get() = probeAt == null && inFlight >= PROBE_INTERVAL

    fun reserve() {
        check(canWrite)
        inFlight++
    }

    fun markProbe(now: Long) {
        check(probeAt == null)
        probeAt = now
        coveredByProbe = inFlight
    }

    fun acknowledge(timestamp: Int, now: Long): Int? {
        val sent = probeAt ?: return null
        if (sent.toInt() != timestamp) return null
        probeAt = null
        inFlight -= coveredByProbe
        val rtt = (now - sent).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        if (rtt >= STALL_MS) pause()
        if (paused) {
            healthyProbes = if (rtt <= RECOVERY_MS) healthyProbes + 1 else 0
            if (healthyProbes >= REQUIRED_HEALTHY_PROBES) {
                paused = false
                healthyProbes = 0
            }
        }
        return rtt
    }

    fun checkStall(now: Long, writePendingMs: Long) {
        val probeAge = probeAt?.let { now - it } ?: 0L
        if (maxOf(probeAge, writePendingMs) >= STALL_MS) pause()
    }

    private fun pause() {
        paused = true
        healthyProbes = 0
    }

    companion object {
        const val MAX_IN_FLIGHT = 16
        private const val PROBE_INTERVAL = 6
        private const val STALL_MS = 1_200L
        private const val RECOVERY_MS = 350
        private const val REQUIRED_HEALTHY_PROBES = 3
    }
}
