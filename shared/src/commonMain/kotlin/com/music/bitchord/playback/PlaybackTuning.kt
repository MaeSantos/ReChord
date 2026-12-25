package com.music.bitchord.playback

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Mutually exclusive concert-pitch tuning standards relative to modern 12-TET A4 = 440 Hz.
 */
enum class ConcertTuning(val pitchRatio: Float) {
    /** Standard modern concert pitch: A4 = 440.00 Hz (C5 = 523.25 Hz). */
    STANDARD_440(1.0f),

    /** Verdi / A4 = 432 Hz tuning: shifts pitch down 31.77 cents (432 / 440). */
    A4_432(432f / 440f),

    /** Solfeggio C5 = 528 Hz tuning: shifts pitch up 15.64 cents (528 / 523.2511 Hz, A4 ≈ 444.0 Hz). */
    C5_528((528.0 / (440.0 * 2.0.pow(3.0 / 12.0))).toFloat()),
}

/**
 * Pure KMP math and bounds for independent playback speed (tempo), pitch shift (semitones),
 * and concert-pitch tuning (Standard 440 Hz, A4 = 432 Hz, or C5 = 528 Hz).
 */
object PlaybackTuning {
    const val SPEED_MIN = 0.50f
    const val SPEED_MAX = 2.00f
    const val SPEED_DEFAULT = 1.00f

    const val PITCH_SEMITONES_MIN = -12f
    const val PITCH_SEMITONES_MAX = 12f
    const val PITCH_SEMITONES_DEFAULT = 0f

    const val PITCH_FACTOR_MIN = 0.50f
    const val PITCH_FACTOR_MAX = 2.00f

    val SPEED_PRESETS = listOf(0.75f, 1.0f, 1.25f, 1.5f)

    fun clampSpeed(speed: Float): Float =
        if (!speed.isFinite()) SPEED_DEFAULT else speed.coerceIn(SPEED_MIN, SPEED_MAX)

    fun clampSemitones(semitones: Float): Float =
        if (!semitones.isFinite()) PITCH_SEMITONES_DEFAULT
        else semitones.coerceIn(PITCH_SEMITONES_MIN, PITCH_SEMITONES_MAX)

    /**
     * Converts semitone offset + concert tuning into a linear pitch multiplier
     * for Media3 `PlaybackParameters(speed, pitch)`.
     */
    fun effectivePitch(semitones: Float, tuning: ConcertTuning): Float {
        val clampedSt = clampSemitones(semitones)
        val semitoneFactor = 2.0.pow(clampedSt / 12.0).toFloat()
        val combined = semitoneFactor * tuning.pitchRatio
        return if (!combined.isFinite()) 1f else combined.coerceIn(PITCH_FACTOR_MIN, PITCH_FACTOR_MAX)
    }

    fun isDefault(speed: Float, semitones: Float, tuning: ConcertTuning): Boolean =
        abs(clampSpeed(speed) - SPEED_DEFAULT) < 0.005f &&
            abs(clampSemitones(semitones)) < 0.05f &&
            tuning == ConcertTuning.STANDARD_440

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
    fun formatSummary(speed: Float, semitones: Float, tuning: ConcertTuning): String {
        val parts = mutableListOf<String>()
        val s = clampSpeed(speed)
        val st = clampSemitones(semitones)
        if (abs(s - SPEED_DEFAULT) >= 0.005f || (abs(st) < 0.05f && tuning == ConcertTuning.STANDARD_440)) {
            parts.add(formatSpeed(s))
        }
        if (abs(st) >= 0.05f) {
            parts.add(formatSemitones(st))
        }
        when (tuning) {
            ConcertTuning.STANDARD_440 -> Unit
            ConcertTuning.A4_432 -> parts.add("432 Hz")
            ConcertTuning.C5_528 -> parts.add("528 Hz")
        }
        return parts.joinToString(" · ")
    }
}
