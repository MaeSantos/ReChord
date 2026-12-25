package com.music.bitchord.playback.audio.bitperfect

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow

/**
 * Pure loudness-ratio math shared by [PhoneVolume] when scaling normal Android output
 * relative to system `STREAM_MUSIC` steps.
 */
internal object MediaVolumeGuard {
    /**
     * The gain that makes step [current] sound like step [target]: from
     * Android's decibels for both steps where it gives usable ones, else from
     * ReChord's own volume curve.
     */
    fun gainFor(current: Int, target: Int, max: Int, currentDb: Float?, targetDb: Float?): Float {
        if (currentDb != null && targetDb != null) {
            val difference = targetDb - currentDb
            if (difference.isFinite() && difference < 0f) return 10f.pow(difference / 20f)
        }
        val full = max.coerceAtLeast(1).toFloat()
        val from = BitPerfectPcm.softwareGain(current / full)
        if (from <= 0.0) return 1f
        return (BitPerfectPcm.softwareGain(target / full) / from).toFloat().coerceIn(0f, 1f)
    }
}

/**
 * Tracks a one-time lower-only handoff level armed strictly when Direct USB releases a
 * still-attached USB DAC back to Android. Preserved across aborted/failed Direct USB reopens
 * and cleared on detach, reset, successful Direct USB open, or once consumed.
 */
internal class DirectHandbackCap {
    private var usbDeviceId: Int? = null
    private var level: Float? = null

    val isPending: Boolean
        @Synchronized get() = level != null

    @Synchronized
    fun arm(deviceId: Int, directLevel: Float?) {
        if (directLevel == null || !directLevel.isFinite()) {
            if (usbDeviceId != deviceId) clear()
            return
        }
        usbDeviceId = deviceId
        level = directLevel.coerceIn(0f, 1f)
    }

    /** Preserves an armed cap while the same USB DAC stays attached; clears on detach or swap. */
    @Synchronized
    fun preserveIfAttached(attachedDeviceId: Int?) {
        if (attachedDeviceId == null || usbDeviceId != attachedDeviceId) clear()
    }

    /** Consumes and returns the cap for [attachedDeviceId], or clears any mismatched stale cap. */
    @Synchronized
    fun consume(attachedDeviceId: Int): Float? {
        if (usbDeviceId != attachedDeviceId) {
            clear()
            return null
        }
        val value = level
        clear()
        return value
    }

    @Synchronized
    fun clear() {
        usbDeviceId = null
        level = null
    }
}

/**
 * Matches Android 14+ bit-perfect mixer software attenuation to Android's own
 * `STREAM_MUSIC` decibel curve for the USB DAC so the same volume percentage
 * produces the same loudness on mixer, Direct PCM, and normal output.
 */
internal object MediaVolumeCurve {
    /**
     * Validates a full `STREAM_MUSIC` decibel table once so the curve never switches
     * mid-slider between Android's decibels and [BitPerfectPcm.softwareGain].
     * Returns null if any step `1..lastIndex` is invalid, non-monotonic, or flat.
     */
    fun validate(dbSteps: FloatArray): FloatArray? {
        if (dbSteps.size < 2) return null
        val maxDb = dbSteps.last()
        if (!maxDb.isFinite()) return null
        var previous = Float.NEGATIVE_INFINITY
        var hasAttenuation = false
        for (index in 1 until dbSteps.size) {
            val db = dbSteps[index]
            if (!db.isFinite() || db > maxDb + 0.01f || db < previous - 0.01f) return null
            if (db < maxDb - 0.1f) hasAttenuation = true
            previous = db
        }
        return if (hasAttenuation) dbSteps else null
    }

    /** Linear gain for [level] using a pre-validated [dbSteps] table (or fallback when null). */
    fun gainForTable(level: Float, dbSteps: FloatArray?): Double {
        if (level <= 0f) return 0.0
        if (level >= 1f) return 1.0
        if (dbSteps == null || dbSteps.size < 2) return BitPerfectPcm.softwareGain(level)
        val maxIndex = dbSteps.lastIndex
        val maxDb = dbSteps[maxIndex]
        val pos = level.toDouble() * maxIndex
        val low = floor(pos).toInt().coerceIn(0, maxIndex)
        val high = ceil(pos).toInt().coerceIn(0, maxIndex)
        val frac = pos - low
        if (low == 0) {
            if (high == 0) return 0.0
            val highGain = 10.0.pow(((dbSteps[high] - maxDb).coerceAtMost(0f)).toDouble() / 20.0)
            return (highGain * frac).coerceIn(0.0, 1.0)
        }
        val interpDb = (dbSteps[low] + (dbSteps[high] - dbSteps[low]) * frac) - maxDb
        return 10.0.pow(interpDb.coerceAtMost(0.0) / 20.0).coerceIn(0.0, 1.0)
    }

    fun gainFor(level: Float, maxIndex: Int, dbAt: (Int) -> Float?): Double {
        if (level <= 0f) return 0.0
        if (level >= 1f) return 1.0
        if (maxIndex <= 0) return BitPerfectPcm.softwareGain(level)
        val raw = FloatArray(maxIndex + 1) { index -> dbAt(index) ?: Float.NaN }
        return gainForTable(level, validate(raw))
    }
}
