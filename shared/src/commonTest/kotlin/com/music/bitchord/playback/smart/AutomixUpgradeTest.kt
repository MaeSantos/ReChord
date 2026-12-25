package com.music.bitchord.playback.smart

import com.music.bitchord.data.settings.AutomixStylePreset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutomixUpgradeTest {

    private fun track(id: String, bpm: Double, key: String, level: Float = 0.7f): TrackAnalysis {
        val beatInterval = 60.0 / bpm
        val downbeats = (0 until 60).map { it * 4.0 * beatInterval }
        val levelValues = FloatArray(200) { level }
        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = id,
            duration = 200.0,
            bpm = bpm,
            beatInterval = beatInterval,
            beatConfidence = 0.85,
            downbeats = downbeats,
            firstBeat = 0.0,
            key = key,
            keyConfidence = 0.8,
            contentEndTime = 198.0,
            outroStartTime = 175.0,
            mixInTime = 4.0,
            mixOutTime = 185.0,
            levelWindows = listOf(CurveWindow(startTime = 0.0, frameRate = 1.0, values = levelValues)),
        )
    }

    @Test
    fun fadePresetDisablesTimeStretchAndFilters() {
        val out = track("a", bpm = 120.0, key = "C major")
        val inn = track("b", bpm = 122.0, key = "C major")
        val plan = planTransition(
            analysis = out,
            nextAnalysis = inn,
            currentTrack = TransitionTrackInfo("a", 200_000L),
            nextTrack = TransitionTrackInfo("b", 200_000L),
            currentTime = 180.0,
            duration = 200.0,
            mode = CrossfadeMode.SMART,
            advanced = true,
            options = AutomixOptions(preset = AutomixStylePreset.FADE),
        )
        assertEquals(TransitionStyle.EQUAL_POWER, plan.transitionStyle)
        assertEquals(1.0, plan.incomingPlaybackRate)
        assertEquals(1.0, plan.outgoingPlaybackRate)
        assertFalse(plan.bassSwap)
        assertEquals(0.0, plan.filterSweep)
        assertFalse(AutomixStylePreset.FADE.allowsLoopMix)
    }

    @Test
    fun risePresetUsesFilterSweep() {
        val out = track("a", bpm = 120.0, key = "C major")
        val inn = track("b", bpm = 120.0, key = "C major")
        val plan = planTransition(
            analysis = out,
            nextAnalysis = inn,
            currentTrack = TransitionTrackInfo("a", 200_000L),
            nextTrack = TransitionTrackInfo("b", 200_000L),
            currentTime = 180.0,
            duration = 200.0,
            mode = CrossfadeMode.SMART,
            advanced = true,
            options = AutomixOptions(preset = AutomixStylePreset.RISE),
        )
        assertEquals(TransitionStyle.DJ_FILTER, plan.transitionStyle)
        assertEquals(FilterTransitionVariant.SWEEP, plan.filterVariant)
        assertTrue(plan.filterSweep > 0.0)
        assertFalse(plan.bassSwap)
    }

    @Test
    fun loudnessMatchAttenuatesOnlyLouderSideWithinSixDb() {
        val loudOut = track("a", bpm = 120.0, key = "C major", level = 0.9f)
        val quietIn = track("b", bpm = 120.0, key = "C major", level = 0.6f)
        val (outDb, inDb) = computeTransitionLoudnessMatchDb(
            outgoing = loudOut,
            incoming = quietIn,
            transitionStart = 175.0,
            transitionEnd = 185.0,
            incomingCueTime = 4.0,
        )
        assertTrue(outDb in -6.0..-0.5, "Expected outgoing attenuation in [-6, -0.5], got $outDb")
        assertEquals(0.0, inDb)

        // Missing loudness evidence returns neutral 0/0.
        val empty = TrackAnalysis(status = TrackAnalysis.STATUS_READY, trackId = "c", bpm = 120.0)
        assertEquals(0.0 to 0.0, computeTransitionLoudnessMatchDb(empty, quietIn, 10.0, 20.0, 0.0))
    }

    @Test
    fun harmonicCompatibilityScoreOrdersKeysCorrectly() {
        assertEquals(1.0, harmonicCompatibilityScore("C major", "C major"))
        assertEquals(0.85, harmonicCompatibilityScore("C major", "G major"))
        assertEquals(0.1, harmonicCompatibilityScore("C major", "F♯ major"))
        assertEquals(0.5, harmonicCompatibilityScore("", "C major"))
    }

    @Test
    fun smartQueueOrdererFlowsByBpmAndKeyAndPreservesUnanalyzed() {
        val anchor = track("0", bpm = 120.0, key = "C major")
        val far = SmartQueueOrderer.Entry("far", track("1", bpm = 92.0, key = "F♯ major"))
        val close = SmartQueueOrderer.Entry("close", track("2", bpm = 121.0, key = "G major"))
        val unanalyzed = SmartQueueOrderer.Entry("raw", null)

        val ordered = SmartQueueOrderer.order(anchor, listOf(far, unanalyzed, close))
        assertEquals(listOf("close", "far", "raw"), ordered)
    }
}
