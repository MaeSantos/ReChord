package com.music.bitchord.data.settings

import com.music.bitchord.playback.smart.TransitionStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutomixLiveStatusTest {

    @Test
    fun fadeTransitionsThroughBeatmatchBassSwapAndHandoff() {
        val early = resolveFadeLiveStatus(
            progress = 0.2f,
            style = TransitionStyle.DJ_BLEND,
            preset = AutomixStylePreset.CLUB_BLEND,
            bassSwap = true,
            bassSwapFraction = 0.55f,
            filterActive = false,
            vocalClash = 0.0,
            loudnessActive = true,
            outgoingBpm = 120.0,
            incomingBpm = 124.0,
            harmonicMatch = true,
        )
        assertEquals(AutomixLivePhase.BEATMATCHING, early.phase)
        assertTrue(early.beatmatched)
        assertTrue(early.loudnessActive)
        assertTrue(early.harmonicMatch)
        assertFalse(early.bassSwapActive)

        val swap = resolveFadeLiveStatus(
            progress = 0.55f,
            style = TransitionStyle.DJ_BLEND,
            preset = AutomixStylePreset.CLUB_BLEND,
            bassSwap = true,
            bassSwapFraction = 0.55f,
            filterActive = false,
            vocalClash = 0.0,
            loudnessActive = true,
            outgoingBpm = 120.0,
            incomingBpm = 124.0,
            harmonicMatch = true,
        )
        assertEquals(AutomixLivePhase.SWAPPING_BASS, swap.phase)
        assertTrue(swap.bassSwapActive)

        val late = resolveFadeLiveStatus(
            progress = 0.85f,
            style = TransitionStyle.DJ_BLEND,
            preset = AutomixStylePreset.CLUB_BLEND,
            bassSwap = true,
            bassSwapFraction = 0.55f,
            filterActive = false,
            vocalClash = 0.0,
            loudnessActive = false,
            outgoingBpm = 120.0,
            incomingBpm = 124.0,
            harmonicMatch = true,
        )
        assertEquals(AutomixLivePhase.HANDING_OVER, late.phase)
    }

    @Test
    fun loopMixTransitionsOnExactClockBoundaries() {
        val enter = resolveLoopLiveStatus(
            mixSeconds = 2.0,
            rampStartSec = 8.0,
            swapSec = 14.0,
            exitStartSec = 20.0,
            releaseSec = 24.0,
            outgoingBpm = 118.0,
            incomingBpm = 126.0,
            harmonicMatch = true,
        )
        assertEquals(AutomixLivePhase.LOOPING_BEAT, enter.phase)
        assertTrue(enter.hasTempoRamp)

        val ramp = resolveLoopLiveStatus(
            mixSeconds = 10.0,
            rampStartSec = 8.0,
            swapSec = 14.0,
            exitStartSec = 20.0,
            releaseSec = 24.0,
            outgoingBpm = 118.0,
            incomingBpm = 126.0,
            harmonicMatch = true,
        )
        assertEquals(AutomixLivePhase.RAMPING_TEMPO, ramp.phase)

        val swap = resolveLoopLiveStatus(
            mixSeconds = 14.2,
            rampStartSec = 8.0,
            swapSec = 14.0,
            exitStartSec = 20.0,
            releaseSec = 24.0,
            outgoingBpm = 118.0,
            incomingBpm = 126.0,
            harmonicMatch = true,
        )
        assertEquals(AutomixLivePhase.SWAPPING_BASS, swap.phase)
        assertTrue(swap.bassSwapActive)

        val exit = resolveLoopLiveStatus(
            mixSeconds = 21.0,
            rampStartSec = 8.0,
            swapSec = 14.0,
            exitStartSec = 20.0,
            releaseSec = 24.0,
            outgoingBpm = 118.0,
            incomingBpm = 126.0,
            harmonicMatch = true,
        )
        assertEquals(AutomixLivePhase.FILTER_SWEEP, exit.phase)
        assertTrue(exit.filterActive)
    }

    @Test
    fun fadePresetWithLoudnessShowsLevelingThenBlending() {
        val early = resolveFadeLiveStatus(
            progress = 0.2f,
            style = TransitionStyle.EQUAL_POWER,
            preset = AutomixStylePreset.FADE,
            bassSwap = false,
            bassSwapFraction = 0.5f,
            filterActive = false,
            vocalClash = 0.0,
            loudnessActive = true,
            outgoingBpm = 0.0,
            incomingBpm = 0.0,
            harmonicMatch = false,
        )
        assertEquals(AutomixLivePhase.LEVELING_VOLUME, early.phase)
        assertFalse(early.hasTempoRamp)

        val mid = resolveFadeLiveStatus(
            progress = 0.55f,
            style = TransitionStyle.EQUAL_POWER,
            preset = AutomixStylePreset.FADE,
            bassSwap = false,
            bassSwapFraction = 0.5f,
            filterActive = false,
            vocalClash = 0.0,
            loudnessActive = true,
            outgoingBpm = 0.0,
            incomingBpm = 0.0,
            harmonicMatch = false,
        )
        assertEquals(AutomixLivePhase.BLENDING, mid.phase)
    }
}
