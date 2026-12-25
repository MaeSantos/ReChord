package com.music.bitchord.playback

import androidx.media3.common.C
import com.music.bitchord.data.settings.OutputPcmMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputPolicyTest {
    @Test
    fun floatRequiresPreferredUsbRouteAndAdvertisedSupport() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                isPreferredUsbRoute = true,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun floatFallsBackOnSpeakerEvenWhenRequested() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                isPreferredUsbRoute = false,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun floatFallsBackWhenUsbDoesNotAdvertiseIt() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                isPreferredUsbRoute = true,
                advertisesPcmFloat = false,
            ),
        )
    }

    @Test
    fun pcm16NeverRequestsFloat() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                isPreferredUsbRoute = true,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun routeAwarePhoneIsAlwaysCappedAt16Bit() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.PHONE,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun routeAwareUsbAllowsFloatWhenAdvertised() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = false,
            ),
        )
    }

    @Test
    fun routeAwareBluetoothAllowsFloatOnlyWhenAdvertised() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = false,
            ),
        )
    }

    @Test
    fun bluetoothHiResCodecEnablesFloatRegardlessOfRequestedMode() {
        assertTrue(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = false,
                bluetoothCodecBitDepth = 24,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = false,
                bluetoothCodecBitDepth = 16,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.FLOAT_32,
                routeKind = AudioRouting.Kind.PHONE,
                advertisesPcmFloat = true,
                bluetoothCodecBitDepth = 24,
            ),
        )
    }

    @Test
    fun routeAwarePcm16AlwaysReturnsFalse() {
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.BLUETOOTH,
                advertisesPcmFloat = true,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldUseFloatOutput(
                OutputPcmMode.PCM_16,
                routeKind = AudioRouting.Kind.USB,
                advertisesPcmFloat = true,
            ),
        )
    }

    @Test
    fun samsungVendorFlacDecoderIsBlockedForFloatOutput() {
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.sec.flac.decoder"))
        assertTrue(AudioOutputPolicy.isUnsafeFloatFlacDecoder("OMX.SEC.FLAC.Decoder"))
        assertFalse(AudioOutputPolicy.isUnsafeFloatFlacDecoder("c2.android.flac.decoder"))
    }

    @Test
    fun spatializationBehaviorDefaultsToAutoAndOnlyOptsOutForInAppSpatial() {
        assertEquals(
            C.SPATIALIZATION_BEHAVIOR_AUTO,
            AudioOutputPolicy.spatializationBehavior(inAppSpatialEnabled = false, dolbyAtmosEnabled = false),
        )
        assertEquals(
            C.SPATIALIZATION_BEHAVIOR_AUTO,
            AudioOutputPolicy.spatializationBehavior(inAppSpatialEnabled = false, dolbyAtmosEnabled = true),
        )
        assertEquals(
            C.SPATIALIZATION_BEHAVIOR_AUTO,
            AudioOutputPolicy.spatializationBehavior(inAppSpatialEnabled = true, dolbyAtmosEnabled = true),
        )
        assertEquals(
            C.SPATIALIZATION_BEHAVIOR_NEVER,
            AudioOutputPolicy.spatializationBehavior(inAppSpatialEnabled = true, dolbyAtmosEnabled = false),
        )
    }

    @Test
    fun playbackAudioAttributesKeepMediaMusicUsageAndResolvedSpatialization() {
        val defaultAttrs = AudioOutputPolicy.playbackAudioAttributes(
            inAppSpatialEnabled = false,
            dolbyAtmosEnabled = false,
        )
        assertEquals(C.USAGE_MEDIA, defaultAttrs.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, defaultAttrs.contentType)
        assertEquals(C.SPATIALIZATION_BEHAVIOR_AUTO, defaultAttrs.spatializationBehavior)

        val spatialAttrs = AudioOutputPolicy.playbackAudioAttributes(
            inAppSpatialEnabled = true,
            dolbyAtmosEnabled = false,
        )
        assertEquals(C.USAGE_MEDIA, spatialAttrs.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, spatialAttrs.contentType)
        assertEquals(C.SPATIALIZATION_BEHAVIOR_NEVER, spatialAttrs.spatializationBehavior)
    }

    @Test
    fun midTransitionHandoffReusesCurrentAttributesAndDefersSyncUntilSettled() {
        val autoAttrs = AudioOutputPolicy.playbackAudioAttributes(
            inAppSpatialEnabled = false,
            dolbyAtmosEnabled = false,
        )
        val neverAttrs = AudioOutputPolicy.playbackAudioAttributes(
            inAppSpatialEnabled = true,
            dolbyAtmosEnabled = false,
        )

        // During a crossfade / upgrade / version-swap transition, focus handoff keeps current
        // attributes (no mid-blend AudioTrack flush) and live sync is deferred.
        assertEquals(
            autoAttrs,
            AudioOutputPolicy.sessionOwnerAudioAttributes(
                isSettled = false,
                desired = neverAttrs,
                current = autoAttrs,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldSyncAudioAttributes(
                isSettled = false,
                desired = neverAttrs,
                current = autoAttrs,
            ),
        )

        // Once settled, both handoff and deferred sync apply the updated attributes only if changed.
        assertEquals(
            neverAttrs,
            AudioOutputPolicy.sessionOwnerAudioAttributes(
                isSettled = true,
                desired = neverAttrs,
                current = autoAttrs,
            ),
        )
        assertTrue(
            AudioOutputPolicy.shouldSyncAudioAttributes(
                isSettled = true,
                desired = neverAttrs,
                current = autoAttrs,
            ),
        )
        assertFalse(
            AudioOutputPolicy.shouldSyncAudioAttributes(
                isSettled = true,
                desired = neverAttrs,
                current = neverAttrs,
            ),
        )
    }
}
