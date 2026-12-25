package com.music.bitchord.ui.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VolumeFollowsRouteTest {
    @Test
    fun aRouteChangeReadsTheVolumeNowAndAgainAsItSettles() {
        val scope = TestScope(StandardTestDispatcher())
        val route = MutableStateFlow(0)
        var reads = 0
        VolumeFollowsRoute(scope, route, { reads++ })
        scope.runCurrent()
        assertEquals(1, reads)
        scope.advanceTimeBy(300)
        scope.runCurrent()
        assertEquals(2, reads)
        scope.advanceTimeBy(900)
        scope.runCurrent()
        assertEquals(3, reads)
        scope.advanceTimeBy(10_000)
        scope.runCurrent()
        assertEquals(3, reads)
    }

    @Test
    fun aNewerChangeStartsTheReadsOver() {
        val scope = TestScope(StandardTestDispatcher())
        val route = MutableStateFlow(0)
        var reads = 0
        VolumeFollowsRoute(scope, route, { reads++ })
        scope.runCurrent()
        scope.advanceTimeBy(100)
        route.value = 1
        scope.runCurrent()
        assertEquals(2, reads)
        scope.advanceTimeBy(1_300)
        scope.runCurrent()
        assertEquals(4, reads)
    }

    @Test
    fun musicStreamLevelHonorsMuteAndBounds() {
        assertEquals(0.5f, resolveMusicStreamLevel(volume = 10, maxVolume = 20, isMuted = false), 0.0001f)
        assertEquals(0f, resolveMusicStreamLevel(volume = 10, maxVolume = 20, isMuted = true), 0.0001f)
        assertEquals(1f, resolveMusicStreamLevel(volume = 25, maxVolume = 15, isMuted = false), 0.0001f)
        assertEquals(0f, resolveMusicStreamLevel(volume = -2, maxVolume = 15, isMuted = false), 0.0001f)
    }

    @Test
    fun musicStreamWriteIndexDeduplicatesSameStepAndUnmutes() {
        // Same step while unmuted -> null (avoids flooding Bluetooth AVRCP during slider drags)
        assertNull(resolveMusicStreamWriteIndex(level = 0.50f, maxVolume = 15, currentVolume = 8, isMuted = false))
        assertNull(resolveMusicStreamWriteIndex(level = 0.51f, maxVolume = 15, currentVolume = 8, isMuted = false))
        // Different step -> returns target index
        assertEquals(12, resolveMusicStreamWriteIndex(level = 0.80f, maxVolume = 15, currentVolume = 8, isMuted = false))
        // Same step while muted with non-zero target -> writes to unmute
        assertEquals(8, resolveMusicStreamWriteIndex(level = 0.50f, maxVolume = 15, currentVolume = 8, isMuted = true))
        // Zero target while muted at 0 -> no-op
        assertNull(resolveMusicStreamWriteIndex(level = 0f, maxVolume = 15, currentVolume = 0, isMuted = true))
        // Non-finite level clamps safely to 0
        assertEquals(0, resolveMusicStreamWriteIndex(level = Float.NaN, maxVolume = 15, currentVolume = 5, isMuted = false))
    }
}
