package com.music.bitchord.playback.output

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RebuildAudioFocusBridgeTest {

    private fun stubAudioManager(): AudioManager {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocate.invoke(unsafe, AudioManager::class.java) as AudioManager
    }

    @Test
    fun acquireAndReleaseTrackGrantedTokenAndStayIdempotent() {
        val manager = stubAudioManager()
        var requests = 0
        var abandons = 0
        val token = Any()
        val bridge = RebuildAudioFocusBridge(
            sdkInt = 35,
            requestFocus = {
                requests++
                token
            },
            abandonFocus = { _, released ->
                assertEquals(token, released)
                abandons++
            },
        )

        bridge.acquire(manager)
        assertTrue(bridge.isHeld)
        assertEquals(1, requests)

        // Second acquire while already held is a no-op.
        bridge.acquire(manager)
        assertEquals(1, requests)

        bridge.release(manager)
        assertFalse(bridge.isHeld)
        assertEquals(1, abandons)

        // Second release is a no-op.
        bridge.release(manager)
        assertEquals(1, abandons)
    }

    @Test
    fun deniedFocusDoesNotHoldOrAbandon() {
        val manager = stubAudioManager()
        var abandons = 0
        val bridge = RebuildAudioFocusBridge(
            sdkInt = 35,
            requestFocus = { null },
            abandonFocus = { _, _ -> abandons++ },
        )

        bridge.acquire(manager)
        assertFalse(bridge.isHeld)
        bridge.release(manager)
        assertEquals(0, abandons)
    }

    @Test
    fun nullManagerAndPreOreoAreSafeNoOps() {
        var requests = 0
        val preOreo = RebuildAudioFocusBridge(sdkInt = 25, requestFocus = { requests++; Any() })
        preOreo.acquire(stubAudioManager())
        assertFalse(preOreo.isHeld)
        assertEquals(0, requests)

        val api35 = RebuildAudioFocusBridge(sdkInt = 35, requestFocus = { requests++; Any() })
        api35.acquire(null)
        assertFalse(api35.isHeld)
        assertEquals(0, requests)
    }
}
