package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure KMP math and bounds for independent playback speed (tempo), pitch shift (semitones),
 * and concert-pitch A=432 Hz tuning.
 */
object PlaybackTuning {
    const val SPEED_MIN = 0.50f
    const val SPEED_MAX = 2.00f
    const val SPEED_DEFAULT = 1.00f

    const val PITCH_SEMITONES_MIN = -12f
    const val PITCH_SEMITONES_MAX = 12f
    const val PITCH_SEMITONES_DEFAULT = 0f

    /** Concert pitch A=432 Hz relative to standard A=440 Hz (~ -31.77 cents). */
    const val A432_RATIO = 432f / 440f

    const val PITCH_FACTOR_MIN = 0.50f
    const val PITCH_FACTOR_MAX = 2.00f

    val SPEED_PRESETS = listOf(0.75f, 1.0f, 1.25f, 1.5f)

    fun clampSpeed(speed: Float): Float =
        if (!speed.isFinite()) SPEED_DEFAULT else speed.coerceIn(SPEED_MIN, SPEED_MAX)

    fun clampSemitones(semitones: Float): Float =
        if (!semitones.isFinite()) PITCH_SEMITONES_DEFAULT
        else semitones.coerceIn(PITCH_SEMITONES_MIN, PITCH_SEMITONES_MAX)

    /**
     * Converts semitone offset + optional A=432 Hz tuning into a linear pitch multiplier
     * for Media3 `PlaybackParameters(speed, pitch)`.
     */
    fun effectivePitch(semitones: Float, tuning432Hz: Boolean): Float {
        val clampedSt = clampSemitones(semitones)
        val semitoneFactor = 2.0.pow(clampedSt / 12.0).toFloat()
        val combined = if (tuning432Hz) semitoneFactor * A432_RATIO else semitoneFactor
        return if (!combined.isFinite()) 1f else combined.coerceIn(PITCH_FACTOR_MIN, PITCH_FACTOR_MAX)
    }

    fun isDefault(speed: Float, semitones: Float, tuning432Hz: Boolean): Boolean =
        abs(clampSpeed(speed) - SPEED_DEFAULT) < 0.005f &&
            abs(clampSemitones(semitones)) < 0.05f &&
            !tuning432Hz

    fun formatSpeed(speed: Float): String {
        val s = clampSpeed(speed)
        val hundredths = (s * 100f).roundToInt()
        return when {
            hundredths % 100 == 0 -> "${hundredths / 100}.0×"
            hundredths % 10 == 0 -> "${hundredths / 100}.${(hundredths / 10) % 10}×"
            else -> "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}×"
        }
    }

    fun formatSemitones(semitones: Float): String {
        val st = clampSemitones(semitones)
        if (abs(st) < 0.05f) return "0 st"
        val sign = if (st > 0f) "+" else "-"
        val tenths = (abs(st) * 10f).roundToInt()
        return if (tenths % 10 == 0) {
            "$sign${tenths / 10} st"
        } else {
            "$sign${tenths / 10}.${tenths % 10} st"
        }
    }

    /** Compact status summary for Settings row and Now Playing menu. */
    fun formatSummary(speed: Float, semitones: Float, tuning432Hz: Boolean): String {
        val parts = mutableListOf<String>()
        val s = clampSpeed(speed)
        val st = clampSemitones(semitones)
        if (abs(s - SPEED_DEFAULT) >= 0.005f || (abs(st) < 0.05f && !tuning432Hz)) {
            parts.add(formatSpeed(s))
        }
        if (abs(st) >= 0.05f) {
            parts.add(formatSemitones(st))
        }
        if (tuning432Hz) {
            parts.add("432 Hz")
        }
        return parts.joinToString(" · ")
    }
}
