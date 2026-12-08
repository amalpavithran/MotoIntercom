package com.sanabria.motointercom.engine

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.net.URI

internal object RideDiagnostics {
    private const val POLL_MS = 30_000L
    private const val UPLOAD_MS = 300_000L
    private val commandId = Regex("[a-f0-9]{32}")

    fun endpoint(value: String): URI? = Diagnostics.endpoint(value)?.takeIf {
        it.rawQuery == null && it.rawPath.matches(Regex("/diagnostics/[a-f0-9]{32,64}"))
    }

    /** Called on the IO dispatcher for an opted-in foreground intercom session. */
    suspend fun collect(endpoint: URI, version: String, deviceId: String, rideStarted: Long) {
        var nextUpload = 0L
        var activeRide: String? = null
        var handledCapture: String? = null
        var since = rideStarted
        while (true) {
            currentCoroutineContext().ensureActive()
            val control = runCatching { Diagnostics.rideControl(endpoint) }.getOrNull()
            val now = Diagnostics.elapsedMs()
            if (control != null) {
                val ride = control.optString("ride").takeIf(commandId::matches)
                val capture = control.optString("capture").takeIf(commandId::matches)
                    ?.takeIf { it != handledCapture }
                if (ride != activeRide) {
                    activeRide = ride
                    nextUpload = now
                }
                val command = capture ?: ride?.takeIf { now >= nextUpload }
                if (command != null) {
                    currentCoroutineContext().ensureActive()
                    if (ride != null) nextUpload = now + UPLOAD_MS
                    if (runCatching { Diagnostics.send(endpoint, version, deviceId, command, since) }.isSuccess) {
                        // Events at the boundary may overlap. Keep events created during the request for next time.
                        since = now
                        if (capture != null) handledCapture = capture
                    }
                }
            }
            val untilUpload = nextUpload - Diagnostics.elapsedMs()
            delay(if (activeRide != null && untilUpload > 0) minOf(POLL_MS, untilUpload) else POLL_MS)
        }
    }
}
