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
}
