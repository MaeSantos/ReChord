/*
 * Copyright (C) 2026 ReChord Project
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.music.bitchord.playback.audio.bitperfect.usb

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.PerformanceHintManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import com.music.bitchord.data.AppDiagnostics
import com.music.bitchord.playback.audio.bitperfect.OutputDiagnostics
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Keeps Android 14-17 (API 34+) App Freezer and OEM background cgroup schedulers
 * aware that media playback is active while Direct USB bypasses AudioFlinger.
 *
 * Plays a zero-volume static looping [AudioTrack] pinned strictly to the built-in
 * speaker so it never contends with the USB DAC and never emits audible sound.
 * Scoped by transport [ownerGeneration] so a closing/pausing transport never
 * tears down a newly retuned stream's keep-alive.
 */
internal object UsbdacSilentKeepAlive {
    private const val TAG = "UsbdacKeepAlive"
    internal const val STOP_GRACE_MS = 500L

    private val executor = Executors.newSingleThreadExecutor {
        Thread(it, "ReChord-usb-keepalive").apply { isDaemon = true }
    }

    private val commandSeq = AtomicLong(0L)
    @Volatile private var ownerGeneration: Long = 0L
    @Volatile private var active: Boolean = false
    @Volatile private var lastStoppedAtMs: Long = 0L
    @Volatile private var unsupported: Boolean = false
    @Volatile private var stallDetected: Boolean = false
    private var track: AudioTrack? = null

    /**
     * Android 14+ (API 34+) App Freezer / background cgroup throttling can stall
     * Direct USB workers when AudioFlinger sees no active AudioTrack during app
     * switches or screen-off transitions; start proactively on API 34+ and on
     * vivo/iQOO devices instead of waiting for the first multi-second stall.
     */
    internal fun shouldStartProactively(sdkInt: Int, manufacturer: String): Boolean =
        sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            manufacturer.equals("vivo", ignoreCase = true) ||
            manufacturer.equals("iqoo", ignoreCase = true)

    internal fun isActiveOrRecentlyStopped(
        active: Boolean,
        lastStoppedAtMs: Long,
        nowMs: Long,
        graceMs: Long = STOP_GRACE_MS,
    ): Boolean = active || (lastStoppedAtMs > 0L && nowMs >= lastStoppedAtMs && nowMs - lastStoppedAtMs < graceMs)

    /** True while keep-alive is playing or paused recently enough that AudioFlinger may still report it active. */
    fun isActiveOrRecentlyStopped(nowMs: Long = SystemClock.elapsedRealtime()): Boolean =
        isActiveOrRecentlyStopped(active, lastStoppedAtMs, nowMs)

    fun enableOnSchedulerStall(generation: Long, speaker: AudioDeviceInfo?) {
        if (stallDetected) return
        stallDetected = true
        start(generation, speaker)
    }

    fun start(generation: Long, speaker: AudioDeviceInfo?) {
        if (!shouldStartProactively(Build.VERSION.SDK_INT, Build.MANUFACTURER.orEmpty()) && !stallDetected) return
        if (unsupported || speaker == null) return
        val seq = commandSeq.incrementAndGet()
        ownerGeneration = generation
        active = true
        executor.execute {
            runCatching {
                if (unsupported || commandSeq.get() != seq) return@execute
                val t = track ?: createTrack(speaker)?.also { track = it } ?: run {
                    unsupported = true
                    if (commandSeq.get() == seq) markStopped()
                    return@execute
                }
                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    t.play()
                    if (t.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        runCatching { t.release() }
                        track = null
                        unsupported = true
                        if (commandSeq.get() == seq) markStopped()
                        AppDiagnostics.recordUsb("USB keep-alive track did not enter PLAYING state; disabling")
                    }
                }
            }.onFailure { error ->
                runCatching { track?.release() }
                track = null
                unsupported = true
                if (commandSeq.get() == seq) markStopped()
                Log.w(TAG, "SilentKeepAlive start failed; disabling", error)
                AppDiagnostics.recordUsb(
                    "USB keep-alive start failed: ${OutputDiagnostics.sanitize(error.message ?: error.javaClass.simpleName, 120)}",
                )
            }
        }
    }

    fun pause(generation: Long) {
        if (ownerGeneration > generation) return
        val seq = commandSeq.incrementAndGet()
        executor.execute {
            if (commandSeq.get() != seq) return@execute
            runCatching {
                track?.takeIf { it.playState == AudioTrack.PLAYSTATE_PLAYING }?.pause()
            }
            markStopped()
        }
    }

    /** Releases the native AudioTrack when Direct USB closes so no AudioFlinger slot stays pinned. */
    fun release(generation: Long) {
        if (ownerGeneration > generation) return
        val seq = commandSeq.incrementAndGet()
        executor.execute {
            if (commandSeq.get() != seq) return@execute
            val current = track
            track = null
            if (current != null) {
                runCatching {
                    if (current.playState == AudioTrack.PLAYSTATE_PLAYING) current.pause()
                }
                runCatching { current.release() }
            }
            markStopped()
        }
    }

    private fun markStopped() {
        lastStoppedAtMs = SystemClock.elapsedRealtime()
        active = false
    }

    private fun createTrack(speaker: AudioDeviceInfo): AudioTrack? {
        val sampleRate = 48_000
        val minBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(0)
        val rawBytes = maxOf(minBytes, (sampleRate / 5) * 2)
        val bytes = (rawBytes + 1) and 1.inv()
        val frames = bytes / 2
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        return try {
            if (t.state == AudioTrack.STATE_UNINITIALIZED) {
                Log.w(TAG, "SilentKeepAlive track uninitialized (bytes=$bytes)")
                t.release()
                return null
            }
            val written = t.write(ByteArray(bytes), 0, bytes)
            if (written != bytes || t.state != AudioTrack.STATE_INITIALIZED) {
                Log.w(TAG, "SilentKeepAlive track failed after write (written=$written/$bytes, state=${t.state})")
                t.release()
                return null
            }
            if (!t.setPreferredDevice(speaker)) {
                Log.w(TAG, "SilentKeepAlive failed to pin built-in speaker; skipping")
                t.release()
                return null
            }
            val loopStatus = t.setLoopPoints(0, frames, -1)
            if (loopStatus != AudioTrack.SUCCESS) {
                Log.w(TAG, "SilentKeepAlive setLoopPoints failed: $loopStatus")
                t.release()
                return null
            }
            t.setVolume(0f)
            Log.i(TAG, "SilentKeepAlive pinned to built-in speaker (frames=$frames, bytes=$bytes)")
            t
        } catch (error: Throwable) {
            runCatching { t.release() }
            throw error
        }
    }
}

/**
 * Best-effort Android ADPF (API 31+) [PerformanceHintManager.Session] for the
 * Direct USB audio feeder thread. Helps Android 14-17 schedulers keep the feeder
 * thread out of starved background CPU quotas while multitasking.
 *
 * All API 31+ `PerformanceHintManager` references are isolated inside [Api31Delegate]
 * so ART never verifies or loads them on Android 8-11 (API 26-30).
 */
internal object UsbdacHintSession {
    internal const val TARGET_WORK_NS = 4_000_000L
    private const val PULSE_INTERVAL_NS = 200_000_000L
    private const val MIN_REPORT_NS = 1_000_000L
    private const val STEADY_DEFAULT_NS = 3_500_000L
    internal const val BOOST_REPORT_NS = TARGET_WORK_NS + 1_500_000L

    private val delegate: Api31Delegate? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Api31Delegate() else null

    /**
     * Computes ADPF actual work duration without pinning CPU clocks on a lifetime peak:
     * reports over-target only when underruns, lost frames, or >50 ms stalls actually grew,
     * and stays at or below [TARGET_WORK_NS] during healthy steady streaming.
     */
    internal fun computeReportWorkNs(faultGrew: Boolean, lastTurnaroundUs: Long): Long =
        if (faultGrew) {
            BOOST_REPORT_NS
        } else if (lastTurnaroundUs > 0L) {
            (lastTurnaroundUs * 1_000L).coerceIn(MIN_REPORT_NS, TARGET_WORK_NS)
        } else {
            STEADY_DEFAULT_NS
        }

    fun start(generation: Long, feederTid: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || feederTid <= 0) return
        delegate?.start(generation, feederTid)
    }

    fun pulse(
        generation: Long,
        nowNs: Long,
        lastTurnaroundUs: Long,
        underruns: Long,
        lostFrames: Long,
        workerGapOver50ms: Long,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        delegate?.pulse(generation, nowNs, lastTurnaroundUs, underruns, lostFrames, workerGapOver50ms)
    }

    fun stop(generation: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        delegate?.stop(generation)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private class Api31Delegate {
        private val lock = Any()
        private var session: PerformanceHintManager.Session? = null
        private var ownerGeneration: Long = 0L
        private var activeTid: Int = 0
        private var lastPulseNs: Long = 0L
        private var lastUnderruns: Long = 0L
        private var lastLostFrames: Long = 0L
        private var lastStalls: Long = 0L

        fun start(generation: Long, feederTid: Int) {
            val context = UsbDirectDevices.applicationContext() ?: return
            synchronized(lock) {
                if (session != null && ownerGeneration == generation && activeTid == feederTid) return
                closeLocked()
                runCatching {
                    val mgr = context.getSystemService(PerformanceHintManager::class.java) ?: return@runCatching
                    session = mgr.createHintSession(intArrayOf(feederTid), TARGET_WORK_NS)
                    ownerGeneration = generation
                    activeTid = feederTid
                    lastPulseNs = 0L
                    lastUnderruns = 0L
                    lastLostFrames = 0L
                    lastStalls = 0L
                }
            }
        }

        fun pulse(
            generation: Long,
            nowNs: Long,
            lastTurnaroundUs: Long,
            underruns: Long,
            lostFrames: Long,
            workerGapOver50ms: Long,
        ) {
            synchronized(lock) {
                val active = session ?: return
                if (ownerGeneration != generation) return
                val faultGrew = underruns > lastUnderruns ||
                    lostFrames > lastLostFrames ||
                    workerGapOver50ms > lastStalls
                if (!faultGrew && nowNs - lastPulseNs < PULSE_INTERVAL_NS) return
                lastPulseNs = nowNs
                lastUnderruns = underruns
                lastLostFrames = lostFrames
                lastStalls = workerGapOver50ms
                val reportNs = computeReportWorkNs(faultGrew, lastTurnaroundUs)
                runCatching { active.reportActualWorkDuration(reportNs) }
            }
        }

        fun stop(generation: Long) {
            synchronized(lock) {
                if (ownerGeneration <= generation) closeLocked()
            }
        }

        private fun closeLocked() {
            val current = session ?: return
            session = null
            ownerGeneration = 0L
            activeTid = 0
            runCatching { current.close() }
        }
    }
}
