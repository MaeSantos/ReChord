package com.music.bitchord.playback

import com.music.bitchord.data.settings.NowPlayingLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeControllerArmingTest {

    @Test
    fun `remote arm lead applies only when AutoMix is on and incoming URI is remote`() {
        assertEquals(REMOTE_ARM_LEAD_MS, armLeadMsForScheme("bitchord", smart = true))
        assertEquals(REMOTE_ARM_LEAD_MS, armLeadMsForScheme("https", smart = true))
        assertEquals(REMOTE_ARM_LEAD_MS, armLeadMsForScheme("http", smart = true))
        assertEquals(REMOTE_ARM_LEAD_MS, armLeadMsForScheme("smb", smart = true))
        assertEquals(REMOTE_ARM_LEAD_MS, armLeadMsForScheme("webdav", smart = true))

        // Local/downloaded files keep the short lead even with AutoMix on.
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme("file", smart = true))
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme("content", smart = true))
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme("FILE", smart = true))
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme(null, smart = true))

        // When AutoMix is off (manual crossfade), all URIs stay on the default 4s lead.
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme("bitchord", smart = false))
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme("https", smart = false))
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme("file", smart = false))

        // Direct Source Stream widens remote arm lead when AutoMix is on, keeping local short.
        assertEquals(DIRECT_STREAM_ARM_LEAD_MS, armLeadMsForScheme("bitchord", smart = true, directStream = true))
        assertEquals(DIRECT_STREAM_ARM_LEAD_MS, armLeadMsForScheme("https", smart = true, directStream = true))
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme("file", smart = true, directStream = true))
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme("content", smart = true, directStream = true))
        assertEquals(ARM_LEAD_MS, armLeadMsForScheme("bitchord", smart = false, directStream = true))
    }

    @Test
    fun `directPreloadBytes uses wider AutoMix prefix only on unmetered connections`() {
        assertEquals(AUTOMIX_DIRECT_PRELOAD_BYTES, directPreloadBytes(automixEnabled = true, metered = false))
        assertEquals(AUTOMIX_DIRECT_PRELOAD_BYTES, directPreloadBytes(automixEnabled = true, metered = null))
        assertEquals(DIRECT_PRELOAD_BASE_BYTES, directPreloadBytes(automixEnabled = true, metered = true))
        assertEquals(DIRECT_PRELOAD_BASE_BYTES, directPreloadBytes(automixEnabled = false, metered = false))
    }

    @Test
    fun `arm deadline always exceeds arm lead plus margin and ramp`() {
        assertEquals(
            ARM_TIMEOUT_MS,
            armDeadlineOffsetMs(ARM_LEAD_MS, rampMs = 0L),
        )
        assertEquals(
            REMOTE_ARM_LEAD_MS + ARM_TIMEOUT_MARGIN_MS + 2_000L,
            armDeadlineOffsetMs(REMOTE_ARM_LEAD_MS, rampMs = 2_000L),
        )
    }

    @Test
    fun `autoMix artwork layout gate allows Classic and Poster only`() {
        assertTrue(allowsAutoMixArtworkForLayout(NowPlayingLayout.DEFAULT))
        assertTrue(allowsAutoMixArtworkForLayout(NowPlayingLayout.POSTER))
        assertFalse(allowsAutoMixArtworkForLayout(NowPlayingLayout.VINYL))
        assertFalse(allowsAutoMixArtworkForLayout(NowPlayingLayout.TAPE_DECK))
        assertFalse(allowsAutoMixArtworkForLayout(NowPlayingLayout.SPEAKER))
    }

    @Test
    fun `canAttemptArm enforces bounded retries and cooldown`() {
        assertTrue(canAttemptArm(attempts = 0, nowMs = 1_000L, retryAfterMs = 0L))
        assertFalse(canAttemptArm(attempts = 1, nowMs = 2_000L, retryAfterMs = 2_500L))
        assertTrue(canAttemptArm(attempts = 1, nowMs = 2_500L, retryAfterMs = 2_500L))
        assertTrue(canAttemptArm(attempts = MAX_ARM_RETRIES - 1, nowMs = 5_000L, retryAfterMs = 4_000L))
        assertFalse(canAttemptArm(attempts = MAX_ARM_RETRIES, nowMs = 10_000L, retryAfterMs = 4_000L))
    }

    @Test
    fun `effectiveArmCueMs falls back to zero on remote retries only`() {
        assertEquals(15_000L, effectiveArmCueMs(15_000L, "bitchord", attemptIndex = 0))
        assertEquals(0L, effectiveArmCueMs(15_000L, "bitchord", attemptIndex = 1))
        assertEquals(0L, effectiveArmCueMs(15_000L, "https", attemptIndex = 2))
        assertEquals(0L, effectiveArmCueMs(15_000L, "smb", attemptIndex = 1))
        assertEquals(0L, effectiveArmCueMs(15_000L, "webdav", attemptIndex = 1))

        // Local tracks keep their planned cue even on retries.
        assertEquals(15_000L, effectiveArmCueMs(15_000L, "file", attemptIndex = 1))
        assertEquals(15_000L, effectiveArmCueMs(15_000L, "content", attemptIndex = 2))
        assertEquals(0L, effectiveArmCueMs(0L, "https", attemptIndex = 0))
    }

    @Test
    fun `shouldTimeoutArming protects active buffering before fade point and during grace`() {
        // Before deadline: never times out.
        assertFalse(
            shouldTimeoutArming(
                nowMs = 10_000L,
                armDeadlineMs = 12_000L,
                atFadePoint = true,
                fadePointReachedAtMs = 10_000L,
                isBuffering = false,
                outRemainingMs = 20_000L,
            ),
        )
        // Past deadline while actively buffering before fade point: keep waiting.
        assertFalse(
            shouldTimeoutArming(
                nowMs = 15_000L,
                armDeadlineMs = 12_000L,
                atFadePoint = false,
                fadePointReachedAtMs = 0L,
                isBuffering = true,
                outRemainingMs = 25_000L,
            ),
        )
        // Fade point reached after armDeadline (e.g. outgoing rebuffered): still gets full grace from fadePointReachedAtMs.
        assertFalse(
            shouldTimeoutArming(
                nowMs = 25_000L,
                armDeadlineMs = 12_000L,
                atFadePoint = true,
                fadePointReachedAtMs = 20_000L,
                isBuffering = true,
                outRemainingMs = 10_000L,
            ),
        )
        // Past grace window measured from fadePointReachedAtMs: time out.
        assertTrue(
            shouldTimeoutArming(
                nowMs = 20_000L + LATE_BUFFER_GRACE_MS + 1L,
                armDeadlineMs = 12_000L,
                atFadePoint = true,
                fadePointReachedAtMs = 20_000L,
                isBuffering = true,
                outRemainingMs = 10_000L,
            ),
        )
        // Not buffering past deadline: time out immediately.
        assertTrue(
            shouldTimeoutArming(
                nowMs = 12_001L,
                armDeadlineMs = 12_000L,
                atFadePoint = false,
                fadePointReachedAtMs = 0L,
                isBuffering = false,
                outRemainingMs = 20_000L,
            ),
        )
        // Outgoing track almost finished past deadline at fade point: time out.
        assertTrue(
            shouldTimeoutArming(
                nowMs = 12_500L,
                armDeadlineMs = 12_000L,
                atFadePoint = true,
                fadePointReachedAtMs = 12_000L,
                isBuffering = true,
                outRemainingMs = MIN_LATE_FADE_MS,
            ),
        )
    }

    @Test
    fun `resolveEffectiveSmartWindow preserves normal and short windows and re-anchors late windows`() {
        // Normal window ahead of playhead stays unchanged.
        assertEquals(
            SmartArmWindow(startMs = 170_000L, endMs = 180_000L, fadeMs = 10_000L, reanchored = false),
            resolveEffectiveSmartWindow(
                currentPosMs = 160_000L,
                durationMs = 200_000L,
                plannedStartMs = 170_000L,
                plannedEndMs = 180_000L,
                plannedFadeMs = 10_000L,
            ),
        )
        // Short planned fade (e.g. same-album gapless 120ms) is preserved when still ahead.
        assertEquals(
            SmartArmWindow(startMs = 199_550L, endMs = 200_000L, fadeMs = 120L, reanchored = false),
            resolveEffectiveSmartWindow(
                currentPosMs = 199_550L,
                durationMs = 200_000L,
                plannedStartMs = 199_550L,
                plannedEndMs = 200_000L,
                plannedFadeMs = 120L,
            ),
        )
        // Passed interior anchor re-anchors cleanly to track duration.
        assertEquals(
            SmartArmWindow(startMs = 190_000L, endMs = 200_000L, fadeMs = 10_000L, reanchored = true),
            resolveEffectiveSmartWindow(
                currentPosMs = 179_500L,
                durationMs = 200_000L,
                plannedStartMs = 170_000L,
                plannedEndMs = 180_000L,
                plannedFadeMs = 10_000L,
            ),
        )
        // Late playhead near duration clamps fade to remaining track length (>= MIN_LATE_FADE_MS).
        assertEquals(
            SmartArmWindow(startMs = 195_000L, endMs = 200_000L, fadeMs = 5_000L, reanchored = true),
            resolveEffectiveSmartWindow(
                currentPosMs = 195_000L,
                durationMs = 200_000L,
                plannedStartMs = 170_000L,
                plannedEndMs = 180_000L,
                plannedFadeMs = 10_000L,
            ),
        )
        // Less than MIN_LATE_FADE_MS remaining before duration returns null.
        assertEquals(
            null,
            resolveEffectiveSmartWindow(
                currentPosMs = 198_500L,
                durationMs = 200_000L,
                plannedStartMs = 170_000L,
                plannedEndMs = 180_000L,
                plannedFadeMs = 10_000L,
            ),
        )
    }
}
