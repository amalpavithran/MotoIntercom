package com.sanabria.motointercom.core

import com.sanabria.motointercom.core.mesh.VoiceWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceWindowTest {
    @Test
    fun receiptOnlyReleasesVoiceWrittenBeforeItsProbe() {
        val window = VoiceWindow()
        repeat(6) { window.reserve() }
        assertTrue(window.needsProbe)
        window.markProbe(100)
        repeat(VoiceWindow.MAX_IN_FLIGHT - 6) { window.reserve() }
        assertFalse(window.canWrite)
        assertNull(window.acknowledge(99, 160))
        assertFalse(window.canWrite)
        assertEquals(60, window.acknowledge(100, 160))
        assertEquals(VoiceWindow.MAX_IN_FLIGHT - 6, window.inFlight)
        assertTrue(window.canWrite)
    }

    @Test
    fun aStalledLinkNeedsThreeConsecutiveFastReceiptsToResume() {
        val window = VoiceWindow()
        window.reserve()
        window.markProbe(100)
        window.checkStall(1_350, 0)
        assertTrue(window.paused)
        assertEquals(1_300, window.acknowledge(100, 1_400))
        assertEquals(0, window.inFlight)
        window.markProbe(1_500)
        window.acknowledge(1_500, 1_550)
        window.markProbe(2_000)
        window.acknowledge(2_000, 2_500)
        repeat(3) {
            val start = 3_000L + it * 500
            assertFalse(window.canWrite)
            window.markProbe(start)
            window.acknowledge(start.toInt(), start + 50)
        }
        assertTrue(window.canWrite)
    }

    @Test
    fun blockedWritePausesWithoutWaitingForPing() {
        val window = VoiceWindow()
        window.checkStall(2_000, 1_200)
        assertTrue(window.paused)
    }
}
