package com.music.bitchord.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackTuningTest {

    @Test
    fun effectivePitchHandlesSemitonesAndConcertTunings() {
        assertEquals(1.0f, PlaybackTuning.effectivePitch(0f, ConcertTuning.STANDARD_440), 0.0001f)
        assertEquals(432f / 440f, PlaybackTuning.effectivePitch(0f, ConcertTuning.A4_432), 0.0001f)
        // C5 = 528 Hz relative to C5 = 440 * 2^(3/12) ≈ 523.25113 Hz -> 1.0090757
        assertEquals(1.0090757f, PlaybackTuning.effectivePitch(0f, ConcertTuning.C5_528), 0.0001f)
        assertEquals(2.0f, PlaybackTuning.effectivePitch(12f, ConcertTuning.STANDARD_440), 0.0001f)
        assertEquals(0.5f, PlaybackTuning.effectivePitch(-12f, ConcertTuning.STANDARD_440), 0.0001f)
        // Clamped at bounds when combined with extreme semitones
        assertEquals(0.5f, PlaybackTuning.effectivePitch(-12f, ConcertTuning.A4_432), 0.0001f)
        assertEquals(2.0f, PlaybackTuning.effectivePitch(12f, ConcertTuning.C5_528), 0.0001f)
        // Sanitizes NaN
        assertEquals(1.0f, PlaybackTuning.effectivePitch(Float.NaN, ConcertTuning.STANDARD_440), 0.0001f)
    }

    @Test
    fun isDefaultAndFormatSummary() {
        assertTrue(PlaybackTuning.isDefault(1.0f, 0f, ConcertTuning.STANDARD_440))
        assertFalse(PlaybackTuning.isDefault(1.25f, 0f, ConcertTuning.STANDARD_440))
        assertFalse(PlaybackTuning.isDefault(1.0f, 1f, ConcertTuning.STANDARD_440))
        assertFalse(PlaybackTuning.isDefault(1.0f, 0f, ConcertTuning.A4_432))
        assertFalse(PlaybackTuning.isDefault(1.0f, 0f, ConcertTuning.C5_528))

        assertEquals("1.0×", PlaybackTuning.formatSummary(1.0f, 0f, ConcertTuning.STANDARD_440))
        assertEquals("1.25× · 432 Hz", PlaybackTuning.formatSummary(1.25f, 0f, ConcertTuning.A4_432))
        assertEquals("528 Hz", PlaybackTuning.formatSummary(1.0f, 0f, ConcertTuning.C5_528))
        assertEquals("+2 st", PlaybackTuning.formatSummary(1.0f, 2f, ConcertTuning.STANDARD_440))
        assertEquals("0.75× · -1.5 st · 432 Hz", PlaybackTuning.formatSummary(0.75f, -1.5f, ConcertTuning.A4_432))
    }
}
