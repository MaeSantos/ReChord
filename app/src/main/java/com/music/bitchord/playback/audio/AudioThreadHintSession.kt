package com.music.bitchord.playback.audio

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import androidx.annotation.RequiresApi

/**
 * Best-effort Android 12+ (API 31+) ADPF [PerformanceHintManager.Session] for the
 * ExoPlayer audio playback thread.
 *
 * Keeps OEM PowerHAL / screen-off CPU frequency schedulers (notably MediaTek and
 * Android 14 background quotas) from starving the audio playback thread when the
 * screen locks, which otherwise causes `AudioTrack` ring-buffer underrun loops.
 *
 * Owned by [PrecisionAudioSink]: called on the playback thread during active buffer
 * writes and closed on pause/reset/release. Allocates nothing in steady state.
 */
internal class AudioThreadHintSession(
    private val appContext: Context,
) {
    private val lock = Any()
    private var session: PerformanceHintManager.Session? = null
    private var activeTid: Int = 0
    private var lastBufferNs: Long = 0L
    private var lastPulseNs: Long = 0L
    private var unsupported: Boolean = false

    fun onAudioBuffer(nowNs: Long = System.nanoTime()) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || unsupported) return
        val tid = Process.myTid()
        if (tid <= 0) return

        synchronized(lock) {
            if (unsupported) return
            val prevBufferNs = lastBufferNs
            lastBufferNs = nowNs
            val gapNs = if (prevBufferNs > 0L && nowNs >= prevBufferNs) nowNs - prevBufferNs else 0L

            if (session == null || activeTid != tid) {
                closeLocked()
                val created = runCatching {
                    val mgr = appContext.getSystemService(PerformanceHintManager::class.java) ?: return@runCatching null
                    mgr.createHintSession(intArrayOf(tid), TARGET_WORK_NS)
                }.getOrNull()
                if (created == null) {
                    unsupported = true
                    return
                }
                session = created
                activeTid = tid
                lastPulseNs = 0L
            }

            val active = session ?: return
            val stalled = gapNs > STALL_GAP_NS
            if (!stalled && lastPulseNs > 0L && nowNs - lastPulseNs < PULSE_INTERVAL_NS) return
            lastPulseNs = nowNs
            runCatching { active.reportActualWorkDuration(computeWorkNs(gapNs)) }
        }
    }

    fun close() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        synchronized(lock) {
            closeLocked()
            lastBufferNs = 0L
            lastPulseNs = 0L
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun closeLocked() {
        val current = session ?: return
        session = null
        activeTid = 0
        runCatching { current.close() }
    }

    companion object {
        internal const val TARGET_WORK_NS = 10_000_000L
        internal const val STEADY_WORK_NS = 8_500_000L
        internal const val BOOST_WORK_NS = 14_000_000L
        internal const val STALL_GAP_NS = 80_000_000L
        private const val PULSE_INTERVAL_NS = 250_000_000L

        /**
         * Reports healthy sub-target work during steady playback so clocks stay
         * efficient, and over-target work when a buffer gap exceeds [STALL_GAP_NS]
         * so PowerHAL lifts the audio thread out of screen-off throttling.
         */
        internal fun computeWorkNs(gapNs: Long): Long =
            if (gapNs > STALL_GAP_NS) BOOST_WORK_NS else STEADY_WORK_NS
    }
}
