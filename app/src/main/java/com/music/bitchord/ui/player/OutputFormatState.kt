package com.music.bitchord.ui.player

import com.music.bitchord.playback.AudioRouting
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import com.music.bitchord.playback.audio.bitperfect.DsdTransportMode
import com.music.bitchord.playback.audio.bitperfect.UsbVolumeMode
import com.music.bitchord.playback.audio.bitperfect.VerificationTier

/** What `AudioOutputStatus` calls an output it has no name for. */
private const val UNNAMED_OUTPUT = "System default"

private val USB_NAME_PREFIX = Regex("^USB[- ]Audio\\s*-\\s*", RegexOption.IGNORE_CASE)

/** Android lists a DAC as "USB-Audio - Name"; the caption names the path itself. */
internal fun cleanUsbName(name: String): String = name.trim().replace(USB_NAME_PREFIX, "")

/**
 * Whether the output is runtime-verified bit-perfect (Direct USB passing all 8
 * checks, for PCM, Native DSD, or DoP), converted to the DAC's limit, or a USB
 * path worth naming. Platform-managed paths stay on [UsbPath.DIRECT].
 * [playingElsewhere] is a Cast receiver or the watch being the speaker.
 */
internal fun outputPathUi(
    routeKind: AudioRouting.Kind,
    routeName: String,
    status: BitPerfectOutput.Status,
    dsd: Boolean,
    playingElsewhere: Boolean,
): OutputFormatUi {
    val verification = status.verification
    val rawDsd = status.active && verification?.dsdMode.let { it != null && it != DsdTransportMode.NONE }
    val usbDirectVerified = if (verification != null) {
        verification.tier == VerificationTier.VERIFIED
    } else {
        status.dacOutputVerified
    }
    val softwareAttenuated =
        status.selectedVolumeMode == UsbVolumeMode.SOFTWARE && status.appliedGain < 1f
    val bitPerfect = status.active && usbDirectVerified && status.exact &&
        status.appliedGain > 0f && !softwareAttenuated && (!dsd || rawDsd)
    val dacLimited = status.active && status.dacLimited && (!dsd || rawDsd)
    val onUsb = routeKind == AudioRouting.Kind.USB ||
        status.dacOutputVerified ||
        status.androidMixerOutputVerified ||
        status.openingUsb
    val usb = if (!onUsb || playingElsewhere) {
        null
    } else {
        val path = when {
            bitPerfect -> UsbPath.BITPERFECT
            status.active && (
                status.dacOutputVerified || status.exclusiveOutputVerified || status.androidMixerOutputVerified
                ) -> UsbPath.DIRECT
            else -> UsbPath.AUDIO
        }
        // Direct USB hides the DAC from Android, so its own name comes first.
        val name = status.deviceName?.takeIf { it.isNotBlank() }
            ?: routeName.takeIf { routeKind == AudioRouting.Kind.USB && it != UNNAMED_OUTPUT }.orEmpty()
        UsbOutputUi(path, cleanUsbName(name))
    }
    return OutputFormatUi(bitPerfect = bitPerfect, dacLimited = dacLimited, usb = usb)
}
