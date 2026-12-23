/*
 * Copyright (C) 2026 ReChord Project
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.music.bitchord.playback.audio.bitperfect.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import com.music.bitchord.data.settings.UsbBufferProfile
import com.music.bitchord.data.settings.UsbCompatibilityMode
import com.music.bitchord.data.settings.UsbDsdMode
import com.music.bitchord.playback.audio.bitperfect.BitPerfectTransportException
import com.music.bitchord.playback.audio.bitperfect.DsdTransportMode
import com.music.bitchord.playback.audio.bitperfect.FailureKind
import com.music.bitchord.playback.audio.bitperfect.HardwareVolumeSnapshot
import dev.usbdac.AsyncFallbackPolicy
import dev.usbdac.ClockReadbackPolicy
import dev.usbdac.DacCapabilities
import dev.usbdac.DacConfig
import dev.usbdac.DacDeviceInfo
import dev.usbdac.DacErrorCode
import dev.usbdac.DacException
import dev.usbdac.DacSession
import dev.usbdac.HandBack
import dev.usbdac.QuirkPolicy
import dev.usbdac.StartupVolume
import dev.usbdac.UsbDac
import dev.usbdac.DacVolume as UsbdacVolume
import java.util.concurrent.ConcurrentHashMap

/**
 * Guards loading `libusbdac.so` against missing/corrupt native libraries so
 * startup and fallback playback never crash with `UnsatisfiedLinkError`.
 */
internal object UsbdacNativeGuard {
    val available: Boolean by lazy {
        runCatching { System.loadLibrary("usbdac") }.isSuccess
    }
}

/** Lightweight per-DAC DSD summary persisted across cold attaches and restarts. */
internal data class PersistedDsdCapabilities(
    val channels: Set<Int>,
    val nativeDsdBitRates: Set<Int>,
    val dopMaxDsdBitRate: Int?,
) {
    fun encode(): String = buildString {
        append("ch=").append(channels.sorted().joinToString(","))
        append(";native=").append(nativeDsdBitRates.sorted().joinToString(","))
        dopMaxDsdBitRate?.takeIf { it > 0 }?.let { append(";dop=").append(it) }
    }

    companion object {
        fun from(capabilities: DacCapabilities): PersistedDsdCapabilities = PersistedDsdCapabilities(
            channels = capabilities.channelCounts.filter { it in 1..2 }.toSet(),
            nativeDsdBitRates = if (capabilities.supportsNativeDsd) {
                capabilities.nativeDsdBitRates.filter { it > 0 }.toSet()
            } else {
                emptySet()
            },
            dopMaxDsdBitRate = capabilities.dopMaxDsdBitRate?.takeIf { capabilities.supportsDop && it > 0 },
        )

        fun decode(encoded: String?): PersistedDsdCapabilities? {
            if (encoded.isNullOrBlank()) return null
            var channels: Set<Int> = emptySet()
            var nativeRates: Set<Int> = emptySet()
            var dopMax: Int? = null
            var sawChannels = false
            for (part in encoded.split(';')) {
                when {
                    part.startsWith("ch=") -> {
                        sawChannels = true
                        channels = part.substringAfter("ch=")
                            .split(',')
                            .mapNotNullTo(LinkedHashSet()) { it.toIntOrNull()?.takeIf { ch -> ch in 1..2 } }
                    }
                    part.startsWith("native=") -> {
                        nativeRates = part.substringAfter("native=")
                            .split(',')
                            .mapNotNullTo(LinkedHashSet()) { it.toIntOrNull()?.takeIf { rate -> rate > 0 } }
                    }
                    part.startsWith("dop=") -> {
                        dopMax = part.substringAfter("dop=").toIntOrNull()?.takeIf { it > 0 }
                    }
                }
            }
            if (!sawChannels) return null
            return PersistedDsdCapabilities(channels, nativeRates, dopMax)
        }
    }
}

/** Pure session tuning resolved per USB DAC attachment. */
internal data class UsbdacSessionOptions(
    val dsdMode: UsbDsdMode = UsbDsdMode.AUTO,
    val compatibilityMode: UsbCompatibilityMode = UsbCompatibilityMode.STANDARD,
    val strictClockVerification: Boolean = false,
    val bufferProfile: UsbBufferProfile = UsbBufferProfile.BALANCED,
    val requireHardwareVolume: Boolean = true,
)

/**
 * Single owner of `dev.usbdac` configuration mapping, cached per-attachment
 * [DacCapabilities], and safe `UsbDac.open` / volume snapshot translation.
 */
internal object UsbdacSessionHost {

    /** Startup attenuation cap in dB: matches usbdac default and ReChord ear-safety rule. */
    const val STARTUP_CAP_DB = -40.0

    /** Cached capabilities per physical Android UsbDevice.deviceId; cleared on detach or reset. */
    private val capabilitiesByDeviceId = ConcurrentHashMap<Int, DacCapabilities>()

    /** Highest hardware volume (dB) explicitly confirmed by the listener on this attachment. */
    private val userConfirmedDbByDeviceId = ConcurrentHashMap<Int, Double>()

    fun cachedCapabilities(deviceId: Int): DacCapabilities? = capabilitiesByDeviceId[deviceId]

    fun rememberCapabilities(deviceId: Int, capabilities: DacCapabilities) {
        capabilitiesByDeviceId[deviceId] = capabilities
    }

    fun userConfirmedVolumeDb(deviceId: Int): Double? = userConfirmedDbByDeviceId[deviceId]

    fun noteUserConfirmedVolumeDb(deviceId: Int, db: Double) {
        if (db.isFinite()) userConfirmedDbByDeviceId[deviceId] = db
    }

    fun onDetached(deviceId: Int) {
        capabilitiesByDeviceId.remove(deviceId)
        userConfirmedDbByDeviceId.remove(deviceId)
    }

    fun clearCapabilities() {
        capabilitiesByDeviceId.clear()
        userConfirmedDbByDeviceId.clear()
    }

    fun describe(device: UsbDevice): DacDeviceInfo? {
        if (!UsbdacNativeGuard.available) return null
        return runCatching { UsbDac.describe(device) }.getOrNull()
    }

    fun nativeVersion(): String? {
        if (!UsbdacNativeGuard.available) return null
        return runCatching { UsbDac.nativeVersion }.getOrNull()?.takeIf(String::isNotBlank)
    }

    /** Target in-memory ring depth in ms for [profile]; shared with [UsbdacDirectTransport]. */
    fun ringTargetMs(profile: UsbBufferProfile): Int = when (profile) {
        UsbBufferProfile.BALANCED -> 1_000
        UsbBufferProfile.LOW_LATENCY -> 400
        UsbBufferProfile.LOW_CPU -> 1_500
    }

    /**
     * Translates ReChord's safe-by-default customizable USB settings into a
     * `dev.usbdac.DacConfig`.
     *
     * Deep ring buffers (1,000-1,500 ms) and a 30 ms USB bus queue (below
     * usbdac's 256-packet high-speed ceiling) protect against Android 14-17
     * multitasking scheduling stalls from the first packet with zero bit-perfect
     * impact while keeping start threshold snappy (80-120 ms).
     *
     * When [UsbdacSessionOptions.strictClockVerification] is false (the safe default),
     * usbdac still attempts full clock readback and explicit/implicit feedback first
     * (earning `Verified` when confirmed), while permitting playback on DACs that
     * acknowledge `SET_CUR` with unreadable `GET_CUR` or lack a feedback endpoint
     * (reported honestly as `Direct Output`). Positive rate mismatches still fail.
     */
    fun buildConfig(options: UsbdacSessionOptions): DacConfig {
        val quirkPolicy = when (options.compatibilityMode) {
            UsbCompatibilityMode.STANDARD -> QuirkPolicy.VERIFIED_ONLY
            UsbCompatibilityMode.EXTENDED -> QuirkPolicy.SOURCE_BACKED
        }
        val readbackPolicy = if (options.strictClockVerification) {
            ClockReadbackPolicy.REQUIRE_VERIFIED
        } else {
            ClockReadbackPolicy.ALLOW_UNUSABLE_AFTER_SUCCESSFUL_SET
        }
        val bufferTargetMs = ringTargetMs(options.bufferProfile)
        val bufferCapacityMs: Int
        val startThresholdMs: Int
        val busQueueMs: Int
        val transfersInFlight: Int
        val transferPeriodUs: Int
        when (options.bufferProfile) {
            UsbBufferProfile.BALANCED -> {
                bufferCapacityMs = 1_500
                startThresholdMs = 100
                busQueueMs = 30
                transfersInFlight = 15
                transferPeriodUs = 2_000
            }
            UsbBufferProfile.LOW_LATENCY -> {
                bufferCapacityMs = 600
                startThresholdMs = 80
                busQueueMs = 12
                transfersInFlight = 8
                transferPeriodUs = 1_500
            }
            UsbBufferProfile.LOW_CPU -> {
                bufferCapacityMs = 2_000
                startThresholdMs = 120
                busQueueMs = 32
                transfersInFlight = 8
                transferPeriodUs = 4_000
            }
        }
        return DacConfig(
            bufferTargetMs = bufferTargetMs,
            bufferCapacityMs = bufferCapacityMs,
            startThresholdMs = startThresholdMs,
            requireVerifiedRate = options.strictClockVerification,
            allowUnsynchronizedAsync = !options.strictClockVerification,
            asyncFallbackPolicy = if (options.strictClockVerification) {
                AsyncFallbackPolicy.FORBID
            } else {
                AsyncFallbackPolicy.FULL_SPEED_UAC1
            },
            clockReadbackPolicy = readbackPolicy,
            quirkPolicy = quirkPolicy,
            busQueueMs = busQueueMs,
            transfersInFlight = transfersInFlight,
            transferPeriodUs = transferPeriodUs,
            startupVolume = StartupVolume.Attenuate(STARTUP_CAP_DB),
            requireHardwareVolume = options.requireHardwareVolume,
            handBack = HandBack.RESTORE_ORIGINAL,
            cancelInFlightOnFlush = true,
            adaptiveQueue = false,
        )
    }

    /** Opens a `dev.usbdac.DacSession` off the main thread and caches its capabilities. */
    fun openSession(
        context: Context,
        device: UsbDevice,
        options: UsbdacSessionOptions,
    ): DacSession {
        if (!UsbdacNativeGuard.available) {
            throw BitPerfectTransportException("unsupported", kind = FailureKind.FORMAT_REJECTED)
        }
        val info = UsbDac.describe(device)
            ?: throw BitPerfectTransportException("no_usb", kind = FailureKind.ROUTE_CHANGED)
        val config = buildConfig(options)
        return try {
            val session = UsbDac.open(context.applicationContext, info, config)
            rememberCapabilities(device.deviceId, session.capabilities)
            session
        } catch (error: DacException) {
            throw mapException(error, claimed = error.code != DacErrorCode.PERMISSION_DENIED && error.code != DacErrorCode.BUSY)
        } catch (error: Throwable) {
            throw BitPerfectTransportException(
                error.message ?: "usb_open_failed",
                error,
                kind = FailureKind.IO,
                awaitsHandback = true,
            )
        }
    }

    /**
     * Resolves which raw DSD wire transport mode (if any) should be attempted
     * for [dsdBitRate] and [channels] given the DAC's cached capabilities and
     * the listener's [UsbdacSessionOptions.dsdMode] choice.
     */
    fun resolveDsdMode(
        capabilities: DacCapabilities?,
        dsdBitRate: Int,
        channels: Int,
        mode: UsbDsdMode,
    ): DsdTransportMode {
        val caps = capabilities ?: return DsdTransportMode.NONE
        return resolveDsdMode(
            channelsAvailable = caps.channelCounts,
            nativeDsdBitRates = if (caps.supportsNativeDsd) caps.nativeDsdBitRates else emptyList(),
            dopMaxDsdBitRate = caps.dopMaxDsdBitRate?.takeIf { caps.supportsDop },
            dsdBitRate = dsdBitRate,
            channels = channels,
            mode = mode,
        )
    }

    fun resolveDsdMode(
        capabilities: PersistedDsdCapabilities?,
        dsdBitRate: Int,
        channels: Int,
        mode: UsbDsdMode,
    ): DsdTransportMode {
        val caps = capabilities ?: return DsdTransportMode.NONE
        return resolveDsdMode(
            channelsAvailable = caps.channels,
            nativeDsdBitRates = caps.nativeDsdBitRates,
            dopMaxDsdBitRate = caps.dopMaxDsdBitRate,
            dsdBitRate = dsdBitRate,
            channels = channels,
            mode = mode,
        )
    }

    private fun resolveDsdMode(
        channelsAvailable: Collection<Int>,
        nativeDsdBitRates: Collection<Int>,
        dopMaxDsdBitRate: Int?,
        dsdBitRate: Int,
        channels: Int,
        mode: UsbDsdMode,
    ): DsdTransportMode {
        if (mode == UsbDsdMode.PCM || dsdBitRate <= 0 || channels !in 1..2) return DsdTransportMode.NONE
        // Raw DSD streams require an exact channel match (no mono-to-stereo DSD expansion).
        if (channels !in channelsAvailable) {
            return DsdTransportMode.NONE
        }
        val nativeOk = dsdBitRate in nativeDsdBitRates
        val dopOk = (dopMaxDsdBitRate ?: 0) >= dsdBitRate
        return when (mode) {
            UsbDsdMode.AUTO, UsbDsdMode.NATIVE -> if (nativeOk) DsdTransportMode.NATIVE_DSD else DsdTransportMode.NONE
            UsbDsdMode.DOP -> if (dopOk) DsdTransportMode.DOP else DsdTransportMode.NONE
            UsbDsdMode.PCM -> DsdTransportMode.NONE
        }
    }

    /** Whether [capabilities] advertises an exact PCM alternate for ([rate], [channels], [sourceBits]). */
    fun supportsExactPcm(capabilities: DacCapabilities, rate: Int, channels: Int, sourceBits: Int): Boolean {
        if (!capabilities.supportsPcm || channels !in 1..2) return false
        return capabilities.altSettings.any { alt ->
            (alt.format == dev.usbdac.AltFormat.PCM || alt.format == dev.usbdac.AltFormat.PCM_FLOAT32) &&
                (alt.channels == channels || (channels == 1 && alt.channels == 2)) &&
                alt.validBits >= sourceBits &&
                (rate in alt.sampleRates || alt.rateRanges.any { r ->
                    rate in r.minHz..r.maxHz && (r.stepHz <= 0 || (rate - r.minHz) % r.stepHz == 0)
                })
        }
    }

    internal fun resolveRestoreLimitDb(limitDb: Double, minDb: Double, maxDb: Double): Double {
        val safe = if (limitDb.isFinite()) limitDb else STARTUP_CAP_DB
        return safe.coerceIn(minDb, maxDb)
    }

    /** Converts a `dev.usbdac.DacVolume` into ReChord's immutable [HardwareVolumeSnapshot]. */
    fun snapshotOf(volume: UsbdacVolume?): HardwareVolumeSnapshot? {
        if (volume == null || !volume.available) return null
        val range = volume.range
        val state = volume.knownState.value ?: volume.state.value
        val currentDb = if (state.db.isFinite()) state.db else range.minDb
        val limitDb = resolveRestoreLimitDb(volume.startup.limitDb, range.minDb, range.maxDb)
        return HardwareVolumeSnapshot(
            available = true,
            minDb = range.minDb,
            maxDb = range.maxDb,
            stepDb = range.resDb.coerceAtLeast(0.0),
            currentDb = currentDb.coerceIn(range.minDb, range.maxDb),
            restoreLimitDb = limitDb,
        )
    }

    fun mapException(error: DacException, claimed: Boolean): BitPerfectTransportException {
        val kind = when (error.code) {
            DacErrorCode.UNSUPPORTED,
            DacErrorCode.IMPLICIT_FEEDBACK_UNSUPPORTED,
            DacErrorCode.CLOCK_UNVERIFIED,
            DacErrorCode.INVALID_ARGUMENT,
            -> FailureKind.FORMAT_REJECTED
            DacErrorCode.DEVICE_LOST,
            DacErrorCode.PERMISSION_DENIED,
            -> FailureKind.ROUTE_CHANGED
            DacErrorCode.RECONFIGURE_DRAIN_TIMEOUT -> FailureKind.TIMEOUT
            else -> FailureKind.IO
        }
        val codeMessage = when (error.code) {
            DacErrorCode.VOLUME_UNAVAILABLE -> "volume_unavailable"
            DacErrorCode.BUSY -> UsbdacDirectTransport.CLOSING_MESSAGE
            DacErrorCode.OPEN_FAILED, DacErrorCode.CLAIM -> UsbdacDirectTransport.CANNOT_OPEN_MESSAGE
            DacErrorCode.UNSUPPORTED -> UsbdacDirectTransport.RATE_NOT_OFFERED
            else -> error.code.name.lowercase()
        }
        return BitPerfectTransportException(
            message = codeMessage,
            cause = error,
            kind = kind,
            awaitsHandback = claimed,
            retrySame = error.code == DacErrorCode.BUSY,
        )
    }
}
