package com.music.bitchord.playback.audio.bitperfect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaVolumeTest {
    @Test
    fun directHandbackTargetIndexOnlyLowersWhenAndroidIsLouderThanDirectUsb() {
        // Android at 100% (150/150) when Direct USB was at 40% lowers once to 60/150.
        assertEquals(
            60,
            BitPerfectOutput.resolveDirectHandbackTargetIndex(
                currentIndex = 150,
                maxIndex = 150,
                directLevel = 0.4f,
                isVolumeFixed = false,
            ),
        )
        // Strictly lower-only: Android already quieter (30%) is never raised.
        assertNull(
            BitPerfectOutput.resolveDirectHandbackTargetIndex(
                currentIndex = 45,
                maxIndex = 150,
                directLevel = 0.4f,
                isVolumeFixed = false,
            ),
        )
        // Direct USB already at 100% leaves Android untouched.
        assertNull(
            BitPerfectOutput.resolveDirectHandbackTargetIndex(
                currentIndex = 150,
                maxIndex = 150,
                directLevel = 1f,
                isVolumeFixed = false,
            ),
        )
        // Fixed-volume Android endpoints are never touched.
        assertNull(
            BitPerfectOutput.resolveDirectHandbackTargetIndex(
                currentIndex = 150,
                maxIndex = 150,
                directLevel = 0.4f,
                isVolumeFixed = true,
            ),
        )
        // Muted Direct USB (0%) softens Android from 100% down to 0.
        assertEquals(
            0,
            BitPerfectOutput.resolveDirectHandbackTargetIndex(
                currentIndex = 150,
                maxIndex = 150,
                directLevel = 0f,
                isVolumeFixed = false,
            ),
        )
    }

    @Test
    fun androidMixerInitialLevelFollowsLiveStreamAndOneTimeDirectHandbackCap() {
        // Fresh Android 14+ USB at 100% opens at true unity (1.0f), never 60%.
        assertEquals(
            1f,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = false,
                currentStreamVolume = 150,
                maxStreamVolume = 150,
                isStreamMuted = false,
                directHandbackCap = null,
                sessionLevel = null,
                sessionMatchesStream = false,
            ),
            1e-6f,
        )
        // Live Android volume (e.g. 80%) is matched directly.
        assertEquals(
            0.8f,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = false,
                currentStreamVolume = 120,
                maxStreamVolume = 150,
                isStreamMuted = false,
                directHandbackCap = null,
                sessionLevel = null,
                sessionMatchesStream = false,
            ),
            1e-6f,
        )
        // Muted Android stream stays muted (0f), never blasting at a default level.
        assertEquals(
            0f,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = false,
                currentStreamVolume = 90,
                maxStreamVolume = 150,
                isStreamMuted = true,
                directHandbackCap = null,
                sessionLevel = null,
                sessionMatchesStream = false,
            ),
            1e-6f,
        )
        // Fixed-volume Android endpoints stay unity bit-exact (1.0f).
        assertEquals(
            1f,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = true,
                currentStreamVolume = 60,
                maxStreamVolume = 150,
                isStreamMuted = false,
                directHandbackCap = 0.4f,
                sessionLevel = 0.5f,
                sessionMatchesStream = true,
            ),
            1e-6f,
        )
        // Switching from Direct USB (40%) -> ANDROID_MIXER while Android is at 100% caps down once to 40%.
        assertEquals(
            0.4f,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = false,
                currentStreamVolume = 150,
                maxStreamVolume = 150,
                isStreamMuted = false,
                directHandbackCap = 0.4f,
                sessionLevel = null,
                sessionMatchesStream = false,
            ),
            1e-6f,
        )
        // Direct USB handoff cap is strictly lower-only (never raises Android's 25% up to 40%).
        assertEquals(
            0.25f,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = false,
                currentStreamVolume = 25,
                maxStreamVolume = 100,
                isStreamMuted = false,
                directHandbackCap = 0.4f,
                sessionLevel = null,
                sessionMatchesStream = false,
            ),
            1e-6f,
        )
        // Explicit in-session ANDROID_MIXER drag persists across rate-change reopens while STREAM_MUSIC is unchanged.
        assertEquals(
            0.72f,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = false,
                currentStreamVolume = 150,
                maxStreamVolume = 150,
                isStreamMuted = false,
                directHandbackCap = null,
                sessionLevel = 0.72f,
                sessionMatchesStream = true,
            ),
            1e-6f,
        )
        // External STREAM_MUSIC move overrides stale in-session level immediately.
        assertEquals(
            1f,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = false,
                currentStreamVolume = 150,
                maxStreamVolume = 150,
                isStreamMuted = false,
                directHandbackCap = null,
                sessionLevel = 0.72f,
                sessionMatchesStream = false,
            ),
            1e-6f,
        )
        // Transient unsettled route (live stream unreadable) preserves in-session drag instead of jumping.
        assertEquals(
            0.72f,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = false,
                currentStreamVolume = null,
                maxStreamVolume = null,
                isStreamMuted = false,
                directHandbackCap = null,
                sessionLevel = 0.72f,
                sessionMatchesStream = true,
            ),
            1e-6f,
        )
        // Unreadable live stream with no session or handoff fails safe at MEDIA_DEFAULT instead of 100%.
        assertEquals(
            DacMemory.MEDIA_DEFAULT,
            BitPerfectOutput.resolveAndroidMixerInitialLevel(
                isVolumeFixed = false,
                currentStreamVolume = null,
                maxStreamVolume = null,
                isStreamMuted = false,
                directHandbackCap = null,
                sessionLevel = null,
                sessionMatchesStream = false,
            ),
            1e-6f,
        )
    }

    @Test
    fun directHandbackCapPreservesAcrossAbortedReopenAndClearsOnDetachOrConsume() {
        val cap = DirectHandbackCap()
        assertTrue(!cap.isPending)
        cap.arm(deviceId = 7, directLevel = 0.4f)
        assertTrue(cap.isPending)
        // Aborted/failed Direct USB reopen on the same attached DAC preserves the armed cap.
        cap.preserveIfAttached(attachedDeviceId = 7)
        assertTrue(cap.isPending)
        // Fixed-volume release on the same device does not erase an armed cap, while a different device clears it.
        cap.arm(deviceId = 7, directLevel = null)
        assertTrue(cap.isPending)
        assertEquals(0.4f, cap.consume(attachedDeviceId = 7)!!, 1e-6f)
        assertTrue(!cap.isPending)
        assertNull(cap.consume(attachedDeviceId = 7))

        // Detach or device swap clears the cap cleanly.
        cap.arm(deviceId = 7, directLevel = 0.35f)
        cap.preserveIfAttached(attachedDeviceId = null)
        assertTrue(!cap.isPending)
        cap.arm(deviceId = 7, directLevel = 0.35f)
        assertNull(cap.consume(attachedDeviceId = 9))
        assertTrue(!cap.isPending)
    }

    @Test
    fun theReductionFollowsAndroidsDecibelsElseTheAppsCurve() {
        assertEquals(0.1f, MediaVolumeGuard.gainFor(150, 90, 150, currentDb = 0f, targetDb = -20f), 1e-6f)
        val curve = MediaVolumeGuard.gainFor(150, 90, 150, currentDb = null, targetDb = null)
        assertEquals(BitPerfectPcm.softwareGain(0.6f).toFloat(), curve, 1e-4f)
        // Decibels that say nothing are not trusted.
        assertEquals(curve, MediaVolumeGuard.gainFor(150, 90, 150, 0f, 0f))
        assertEquals(curve, MediaVolumeGuard.gainFor(150, 90, 150, 0f, Float.NEGATIVE_INFINITY * 1f))
    }

    @Test
    fun mixerVolumeCurveMatchesAndroidDecibelsAndStaysExactAtBounds() {
        // 10-step curve: step 0 is -Inf, steps 1..10 rise linearly from -36 dB to 0 dB (4 dB/step).
        val steps = floatArrayOf(
            Float.NEGATIVE_INFINITY, -36f, -32f, -28f, -24f, -20f, -16f, -12f, -8f, -4f, 0f,
        )
        assertEquals(0.0, MediaVolumeCurve.gainFor(0f, 10) { steps[it] }, 0.0)
        assertEquals(1.0, MediaVolumeCurve.gainFor(1f, 10) { steps[it] }, 0.0)
        // Exact step 5 (-20 dB = 0.1 linear gain).
        assertEquals(0.1, MediaVolumeCurve.gainFor(0.5f, 10) { steps[it] }, 1e-6)
        // Midpoint between step 5 (-20 dB) and step 6 (-16 dB) = -18 dB.
        assertEquals(Math.pow(10.0, -18.0 / 20.0), MediaVolumeCurve.gainFor(0.55f, 10) { steps[it] }, 1e-6)
        // Halfway between silence (step 0) and step 1 (-36 dB) ramps linearly in gain without NaN.
        val step1Gain = Math.pow(10.0, -36.0 / 20.0)
        assertEquals(step1Gain * 0.5, MediaVolumeCurve.gainFor(0.05f, 10) { steps[it] }, 1e-6)
        // Non-zero maxDb (shifted by -3 dB) still yields exact relative attenuation.
        val shifted = FloatArray(steps.size) { if (steps[it].isFinite()) steps[it] - 3f else steps[it] }
        assertEquals(0.1, MediaVolumeCurve.gainFor(0.5f, 10) { shifted[it] }, 1e-6)
        // Flat or unusable curves fall back to ReChord's software curve.
        assertEquals(
            BitPerfectPcm.softwareGain(0.6f),
            MediaVolumeCurve.gainFor(0.6f, 10) { 0f },
            1e-6,
        )
        assertEquals(
            BitPerfectPcm.softwareGain(0.6f),
            MediaVolumeCurve.gainFor(0.6f, 10) { null },
            1e-6,
        )
        // Flat top (steps 9 and 10 both 0 dB) remains monotonic instead of dropping mid-slider.
        val flatTop = floatArrayOf(Float.NEGATIVE_INFINITY, -32f, -28f, -24f, -20f, -16f, -12f, -8f, -4f, 0f, 0f)
        val validatedFlatTop = MediaVolumeCurve.validate(flatTop)
        assertTrue(validatedFlatTop != null)
        assertEquals(1.0, MediaVolumeCurve.gainForTable(0.95f, validatedFlatTop), 1e-6)
        // Single NaN step rejects the whole table so no segment switches curves mid-slider.
        val brokenStep = steps.copyOf().apply { this[4] = Float.NaN }
        assertEquals(null, MediaVolumeCurve.validate(brokenStep))
    }
}
