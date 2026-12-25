package com.music.bitchord.ui.player

import com.music.bitchord.data.settings.NowPlayingLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PosterAutoMixBehaviorTest {

    @Test
    fun posterSuppressesOriginalTransitionOnlyWhenPosterAndAutoMixEnabled() {
        assertTrue(posterSuppressesOriginalTransition(NowPlayingLayout.POSTER, smartFadeEnabled = true))
        assertFalse(posterSuppressesOriginalTransition(NowPlayingLayout.POSTER, smartFadeEnabled = false))
        assertFalse(
            posterSuppressesOriginalTransition(
                NowPlayingLayout.POSTER,
                smartFadeEnabled = true,
                bitPerfectActive = true,
            ),
        )
        assertFalse(posterSuppressesOriginalTransition(NowPlayingLayout.DEFAULT, smartFadeEnabled = true))
        assertFalse(posterSuppressesOriginalTransition(NowPlayingLayout.VINYL, smartFadeEnabled = true))
        assertFalse(posterSuppressesOriginalTransition(NowPlayingLayout.TAPE_DECK, smartFadeEnabled = true))
        assertFalse(posterSuppressesOriginalTransition(NowPlayingLayout.SPEAKER, smartFadeEnabled = true))
    }

    @Test
    fun posterTransitionWindowSegmentMapsValidWindow() {
        val segment = assertNotNull(posterTransitionWindowSegment(totalLength = 400f, window = 0.75f..0.90f))
        assertEquals(300f, segment.first, absoluteTolerance = 0.001f)
        assertEquals(360f, segment.second, absoluteTolerance = 0.001f)
    }

    @Test
    fun posterTransitionWindowSegmentClampsOutOfRangeBounds() {
        val segment = assertNotNull(posterTransitionWindowSegment(totalLength = 200f, window = -0.2f..1.4f))
        assertEquals(0f, segment.first, absoluteTolerance = 0.001f)
        assertEquals(200f, segment.second, absoluteTolerance = 0.001f)
    }

    @Test
    fun posterTransitionWindowSegmentRejectsInvalidInputs() {
        assertNull(posterTransitionWindowSegment(totalLength = 0f, window = 0.5f..0.8f))
        assertNull(posterTransitionWindowSegment(totalLength = -10f, window = 0.5f..0.8f))
        assertNull(posterTransitionWindowSegment(totalLength = 200f, window = null))
        assertNull(posterTransitionWindowSegment(totalLength = 200f, window = 0.8f..0.8f))
        assertNull(posterTransitionWindowSegment(totalLength = 200f, window = 0.9f..0.7f))
    }

    @Test
    fun shouldCrossfadeAutoMixSongInfoGatesOnAutoMixDragAndReduceAnimation() {
        assertTrue(
            shouldCrossfadeAutoMixSongInfo(
                mixing = true,
                visualActive = false,
                reduceAnimation = false,
                dragLayersCount = 1,
            ),
        )
        assertTrue(
            shouldCrossfadeAutoMixSongInfo(
                mixing = false,
                visualActive = true,
                reduceAnimation = false,
                dragLayersCount = 1,
            ),
        )
        assertFalse(
            shouldCrossfadeAutoMixSongInfo(
                mixing = false,
                visualActive = false,
                reduceAnimation = false,
                dragLayersCount = 1,
            ),
        )
        assertFalse(
            shouldCrossfadeAutoMixSongInfo(
                mixing = true,
                visualActive = true,
                reduceAnimation = true,
                dragLayersCount = 1,
            ),
        )
        assertFalse(
            shouldCrossfadeAutoMixSongInfo(
                mixing = true,
                visualActive = true,
                reduceAnimation = false,
                dragLayersCount = 2,
            ),
        )
    }
}
