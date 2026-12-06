package com.sanabria.motointercom.ble

data class LinkStats(
        val peer: Int,
        val initiator: Boolean,
        val rssi: Int?,
        val txPhy: Int,
        val rxPhy: Int,
        val rttMs: Int?,
        val txBytes: Long,
        val rxBytes: Long,
        val sentFrames: Long,
        val dropped: Long,
        val queued: Int,
        val backlogMs: Int,
        val expiredAudio: Long,
        val overflowAudio: Long,
        val pingQueueMs: Int?,
        val writePendingMs: Long,
        val slowWrites: Long,
        val voicePaused: Boolean,
        val voiceInFlight: Int,
        val pausedDrops: Long,
    )
