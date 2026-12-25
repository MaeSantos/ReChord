package com.music.bitchord.playback

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import com.music.bitchord.data.settings.OutputPcmMode

/**
 * Decides whether Media3 may open a PCM-float AudioTrack.
 *
 * Float output is not a quality switch that is safe on every Android route.
 * Some OEM speaker paths accept the AudioTrack and then convert it to PCM16 in
 * AudioFlinger; on affected Samsung FLAC decoders that combination can also
 * produce timestamp discontinuities and severely distorted output. Only an
 * explicitly selected external route that advertises PCM float is allowed.
 */
internal object AudioOutputPolicy {
    /** Backwards-compatible USB-specific check. */
    fun shouldUseFloatOutput(
        requestedMode: OutputPcmMode,
        isPreferredUsbRoute: Boolean,
        advertisesPcmFloat: Boolean,
    ): Boolean = requestedMode == OutputPcmMode.FLOAT_32 &&
        isPreferredUsbRoute &&
        advertisesPcmFloat

    /**
     * Route-aware float output decision.
     *
     * - Built-in phone speaker (PHONE) must remain capped at 16-bit to prevent OEM mixer
     *   issues and distortion on affected device paths.
     * - External routes (USB, Bluetooth, Wired, HDMI) are allowed to use Float32 output
     *   if requested and actively advertised by the route's AudioDeviceInfo encodings.
     * - A Bluetooth route whose negotiated A2DP codec carries more than 16 bits
     *   (LDAC / aptX HD at 24 or 32 bits) uses float regardless of the requested mode.
     *   A2DP devices almost never list PCM_FLOAT in their encodings, and without a
     *   float track Media3 truncates a hi-res source to 16 bits before the codec
     *   ever sees it. [bluetoothCodecBitDepth] must come from authoritative telemetry.
     */
    fun shouldUseFloatOutput(
        requestedMode: OutputPcmMode,
        routeKind: AudioRouting.Kind,
        advertisesPcmFloat: Boolean,
        bluetoothCodecBitDepth: Int? = null,
    ): Boolean {
        if (routeKind == AudioRouting.Kind.PHONE) return false
        if (routeKind == AudioRouting.Kind.BLUETOOTH && (bluetoothCodecBitDepth ?: 0) > 16) return true
        if (requestedMode == OutputPcmMode.PCM_16) return false
        return advertisesPcmFloat
    }

    /** Samsung's vendor FLAC decoder emits invalid timestamps with PCM float. */
    fun isUnsafeFloatFlacDecoder(name: String): Boolean {
        val normalized = name.lowercase()
        return normalized == "c2.sec.flac.decoder" ||
            (normalized.startsWith("omx.sec.") && normalized.contains("flac"))
    }

    /**
     * Spatialization behavior for standard Media3 `AudioTrack` playback.
     *
     * Defaults to [C.SPATIALIZATION_BEHAVIOR_AUTO] (matching stock Media3 and
     * mainstream players) so Android's `Spatializer`, multichannel Dolby Atmos
     * streams, and OEM dual-speaker audio engines (e.g., HyperOS Dolby Atmos)
     * are not opted out. Opts out with [C.SPATIALIZATION_BEHAVIOR_NEVER] when
     * ReChord's in-app Spatial Audio setting is on and the Dolby Atmos setting
     * is off (following the user preference rather than per-track MIME so
     * track boundaries never flush `AudioTrack`).
     *
     * Exclusive / bit-perfect transports bypass `DefaultAudioSink` and do not
     * use these attributes.
     */
    fun spatializationBehavior(
        inAppSpatialEnabled: Boolean,
        dolbyAtmosEnabled: Boolean,
    ): Int = if (inAppSpatialEnabled && !dolbyAtmosEnabled) {
        C.SPATIALIZATION_BEHAVIOR_NEVER
    } else {
        C.SPATIALIZATION_BEHAVIOR_AUTO
    }

    fun playbackAudioAttributes(
        inAppSpatialEnabled: Boolean,
        dolbyAtmosEnabled: Boolean,
    ): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .setSpatializationBehavior(spatializationBehavior(inAppSpatialEnabled, dolbyAtmosEnabled))
        .build()

    /**
     * Attributes to pass when moving audio focus between players. Reuses [current]
     * while any blend/fade transition is active so moving focus never flushes an
     * audible `AudioTrack` mid-transition; deferred updates apply once settled.
     */
    fun sessionOwnerAudioAttributes(
        isSettled: Boolean,
        desired: AudioAttributes,
        current: AudioAttributes,
    ): AudioAttributes = if (isSettled) desired else current

    /** True when a settled player's attributes differ from [desired] and should be updated. */
    fun shouldSyncAudioAttributes(
        isSettled: Boolean,
        desired: AudioAttributes,
        current: AudioAttributes,
    ): Boolean = isSettled && current != desired
}
