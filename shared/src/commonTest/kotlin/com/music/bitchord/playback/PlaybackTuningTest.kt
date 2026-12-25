package com.music.bitchord.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackTuningTest {

    @Test
    fun effectivePitchHandlesSemitonesAnd432Hz() {
        assertEquals(1.0f, PlaybackTuning.effectivePitch(0f, tuning432Hz = false), 0.0001f)
        assertEquals(432f / 440f, PlaybackTuning.effectivePitch(0f, tuning432Hz = true), 0.0001f)
        assertEquals(2.0f, PlaybackTuning.effectivePitch(12f, tuning432Hz = false), 0.0001f)
        assertEquals(0.5f, PlaybackTuning.effectivePitch(-12f, tuning432Hz = false), 0.0001f)
        // Clamped at lower bound when -12 st + 432 Hz combined
        assertEquals(0.5f, PlaybackTuning.effectivePitch(-12f, tuning432Hz = true), 0.0001f)
        // Sanitizes NaN
        assertEquals(1.0f, PlaybackTuning.effectivePitch(Float.NaN, tuning432Hz = false), 0.0001f)
    }

    @Test
    fun isDefaultAndFormatSummary() {
        assertTrue(PlaybackTuning.isDefault(1.0f, 0f, false))
        assertFalse(PlaybackTuning.isDefault(1.25f, 0f, false))
        assertFalse(PlaybackTuning.isDefault(1.0f, 1f, false))
        assertFalse(PlaybackTuning.isDefault(1.0f, 0f, true))

        assertEquals("1.0×", PlaybackTuning.formatSummary(1.0f, 0f, false))
        assertEquals("1.25× · 432 Hz", PlaybackTuning.formatSummary(1.25f, 0f, true))
        assertEquals("+2 st", PlaybackTuning.formatSummary(1.0f, 2f, false))
        assertEquals("0.75× · -1.5 st · 432 Hz", PlaybackTuning.formatSummary(0.75f, -1.5f, true))
    }
}
