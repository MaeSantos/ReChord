/*
 * Copyright (C) 2026 ReChord Project
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.music.bitchord.playback.audio.bitperfect.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.os.Looper
import android.os.SystemClock
import com.music.bitchord.BuildConfig
import com.music.bitchord.data.AppDiagnostics
import com.music.bitchord.data.settings.UsbBufferProfile
import com.music.bitchord.data.settings.UsbCompatibilityMode
import com.music.bitchord.data.settings.UsbDsdMode
import com.music.bitchord.playback.audio.bitperfect.BitPerfectTransportException
import com.music.bitchord.playback.audio.bitperfect.DsdTransportMode
import com.music.bitchord.playback.audio.bitperfect.FailureKind
import com.music.bitchord.playback.audio.bitperfect.HardwareVolumeSnapshot
import com.music.bitchord.playback.audio.bitperfect.OutputDiagnostics
import dev.usbdac.AltFormat
import dev.usbdac.AsyncFallbackPolicy
import dev.usbdac.ClockReadbackPolicy
import dev.usbdac.DacCapabilities
import dev.usbdac.DacConfig
import dev.usbdac.DacDeviceInfo
import dev.usbdac.DacErrorCode
import dev.usbdac.DacException
import dev.usbdac.DacPlaybackOpenException
import dev.usbdac.DacPlaybackPreparation
import dev.usbdac.DacQuirk
import dev.usbdac.DacSession
import dev.usbdac.HandBack
import dev.usbdac.PendingUsbConfigurationRestore
import dev.usbdac.PlaybackConfigurationFallback
import dev.usbdac.QuirkOverride
import dev.usbdac.QuirkPolicy
import dev.usbdac.RateRange
import dev.usbdac.StartupVolume
import dev.usbdac.StreamRequest
import dev.usbdac.UacVersion
import dev.usbdac.UsbDac
import dev.usbdac.UsbHostHandBack
import dev.usbdac.UsbQueueProfile
import dev.usbdac.DacVolume as UsbdacVolume
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
    val compatibilityMode: UsbCompatibilityMode = UsbCompatibilityMode.STANDARD,
    val explicitDop: Boolean = false,
) {
    fun encode(): String = buildString {
        append("ch=").append(channels.sorted().joinToString(","))
        append(";native=").append(nativeDsdBitRates.sorted().joinToString(","))
        dopMaxDsdBitRate?.takeIf { it > 0 }?.let { append(";dop=").append(it) }
        append(";compat=").append(compatibilityMode.name)
        if (explicitDop) append(";edop=1")
    }

    companion object {
        fun from(
            capabilities: DacCapabilities,
            compatibilityMode: UsbCompatibilityMode = UsbCompatibilityMode.STANDARD,
        ): PersistedDsdCapabilities = PersistedDsdCapabilities(
            channels = capabilities.channelCounts.filter { it in 1..2 }.toSet(),
            nativeDsdBitRates = if (capabilities.supportsNativeDsd) {
                capabilities.nativeDsdBitRates.filter { it > 0 }.toSet()
            } else {
                emptySet()
            },
            dopMaxDsdBitRate = capabilities.dopMaxDsdBitRate?.takeIf { capabilities.supportsDop && it > 0 },
            compatibilityMode = compatibilityMode,
            explicitDop = capabilities.altSettings.any { it.format == dev.usbdac.AltFormat.DOP },
        )

        fun decode(encoded: String?): PersistedDsdCapabilities? {
            if (encoded.isNullOrBlank()) return null
            var channels: Set<Int> = emptySet()
            var nativeRates: Set<Int> = emptySet()
            var dopMax: Int? = null
            var compat = UsbCompatibilityMode.STANDARD
            var explicitDop = false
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
                    part.startsWith("compat=") -> {
                        val parsed = UsbCompatibilityMode.entries
                            .firstOrNull { it.name == part.substringAfter("compat=") }
                        if (parsed != null) compat = parsed
                    }
                    part == "edop=1" -> explicitDop = true
                }
            }
            if (!sawChannels) return null
            return PersistedDsdCapabilities(channels, nativeRates, dopMax, compat, explicitDop)
        }
    }
}

/** Compact PCM alternate setting summary persisted across cold attaches and restarts. */
internal data class PersistedPcmAlt(
    val channels: Int,
    val validBits: Int,
    val sampleRates: Set<Int>,
    val rateRanges: List<RateRange>,
)

/**
 * Positive-only per-DAC PCM capability summary persisted across cold attaches and restarts.
 * Never stores failures or rate refusals; invalidated automatically on compatibility mode,
 * app version, or USB interface descriptor changes.
 */
internal data class PersistedPcmCapabilities(
    val uacVersion: UacVersion,
    val supportsPcm: Boolean,
    val alts: List<PersistedPcmAlt>,
    val confirmedPcm: Set<String> = emptySet(),
    val preferredWireDepths: Map<String, Int> = emptyMap(),
    val descriptorSignature: String = "",
    val compatibilityMode: UsbCompatibilityMode = UsbCompatibilityMode.STANDARD,
    val appVersionCode: Int = BuildConfig.VERSION_CODE,
) {
    fun preferredWireDepth(rate: Int, sourceBits: Int): Int? =
        preferredWireDepths["$rate:$sourceBits"]?.takeIf { it >= sourceBits }

    fun withConfirmedExactPcm(rate: Int, sourceBits: Int, negotiatedBits: Int): PersistedPcmCapabilities {
        if (rate <= 0 || sourceBits <= 0) return this
        val normalized = normalizeDepth(negotiatedBits)
        val key = "$rate:$sourceBits"
        val nextConfirmed = LinkedHashSet<String>(confirmedPcm.size + 1).apply {
            addAll(confirmedPcm)
            remove(key)
            add(key)
            while (size > MAX_REMEMBERED_ENTRIES) remove(first())
        }
        val nextPreferred = LinkedHashMap<String, Int>(preferredWireDepths.size + 1).apply {
            putAll(preferredWireDepths)
            remove(key)
            if (normalized > sourceBits) {
                put(key, normalized)
                while (size > MAX_REMEMBERED_ENTRIES) remove(keys.first())
            }
        }
        return copy(confirmedPcm = nextConfirmed, preferredWireDepths = nextPreferred)
    }

    fun withoutPreferredWireDepth(rate: Int, sourceBits: Int, matchingBits: Int? = null): PersistedPcmCapabilities {
        val key = "$rate:$sourceBits"
        val current = preferredWireDepths[key] ?: return this
        if (matchingBits != null && current != normalizeDepth(matchingBits)) return this
        val nextPreferred = LinkedHashMap(preferredWireDepths).apply { remove(key) }
        return copy(preferredWireDepths = nextPreferred)
    }

    fun encode(): String = buildString {
        append("v=").append(SCHEMA_VERSION)
        append(";app=").append(appVersionCode)
        append(";uac=").append(uacVersion.name)
        append(";pcm=").append(if (supportsPcm) '1' else '0')
        append(";compat=").append(compatibilityMode.name)
        if (descriptorSignature.isNotEmpty()) append(";sig=").append(descriptorSignature)
        if (alts.isNotEmpty()) {
            append(";alts=")
            append(
                alts.joinToString("|") { alt ->
                    val rates = alt.sampleRates.sorted().joinToString(",")
                    val ranges = alt.rateRanges.joinToString(",") { "${it.minHz}-${it.maxHz}-${it.stepHz}" }
                    "${alt.channels}:${alt.validBits}:$rates:$ranges"
                },
            )
        }
        if (confirmedPcm.isNotEmpty()) {
            // Preserve insertion/recency order so the 32-entry cap evicts oldest entries.
            append(";ok=").append(confirmedPcm.joinToString(","))
        }
        if (preferredWireDepths.isNotEmpty()) {
            append(";pref=").append(
                preferredWireDepths.entries.joinToString(",") { "${it.key}=${it.value}" },
            )
        }
    }

    companion object {
        private const val SCHEMA_VERSION = 1
        internal const val MAX_REMEMBERED_ENTRIES = 32

        private fun normalizeDepth(bits: Int): Int = when {
            bits <= 16 -> 16
            bits <= 24 -> 24
            else -> 32
        }

        fun from(
            capabilities: DacCapabilities,
            compatibilityMode: UsbCompatibilityMode = UsbCompatibilityMode.STANDARD,
            appVersionCode: Int = BuildConfig.VERSION_CODE,
            descriptorSignature: String = "",
            existing: PersistedPcmCapabilities? = null,
        ): PersistedPcmCapabilities {
            val matchingExisting = existing?.takeIf {
                it.compatibilityMode == compatibilityMode &&
                    it.appVersionCode == appVersionCode &&
                    it.descriptorSignature == descriptorSignature
            }
            val alts = capabilities.altSettings
                .filter { alt ->
                    (alt.format == AltFormat.PCM || alt.format == AltFormat.PCM_FLOAT32) &&
                        alt.channels in 1..2 &&
                        alt.validBits > 0
                }
                .map { alt ->
                    PersistedPcmAlt(
                        channels = alt.channels,
                        validBits = alt.validBits,
                        sampleRates = alt.sampleRates.filter { it > 0 }.toSet(),
                        rateRanges = alt.rateRanges.filter { it.minHz > 0 && it.maxHz >= it.minHz },
                    )
                }
                .distinct()
            return PersistedPcmCapabilities(
                uacVersion = capabilities.uacVersion,
                supportsPcm = capabilities.supportsPcm,
                alts = alts,
                confirmedPcm = matchingExisting?.confirmedPcm.orEmpty(),
                preferredWireDepths = matchingExisting?.preferredWireDepths.orEmpty(),
                descriptorSignature = descriptorSignature,
                compatibilityMode = compatibilityMode,
                appVersionCode = appVersionCode,
            )
        }

        fun decode(encoded: String?): PersistedPcmCapabilities? {
            if (encoded.isNullOrBlank()) return null
            var version = 0
            var appVersionCode = 0
            var uacVersion: UacVersion? = null
            var supportsPcm: Boolean? = null
            var compat = UsbCompatibilityMode.STANDARD
            var sig = ""
            var alts: List<PersistedPcmAlt> = emptyList()
            var confirmedPcm: Set<String> = emptySet()
            var preferredDepths: Map<String, Int> = emptyMap()
            for (part in encoded.split(';')) {
                when {
                    part.startsWith("v=") -> version = part.substringAfter("v=").toIntOrNull() ?: return null
                    part.startsWith("app=") -> appVersionCode = part.substringAfter("app=").toIntOrNull() ?: return null
                    part.startsWith("uac=") -> {
                        uacVersion = UacVersion.entries.firstOrNull { it.name == part.substringAfter("uac=") }
                            ?: return null
                    }
                    part.startsWith("pcm=") -> {
                        supportsPcm = when (part.substringAfter("pcm=")) {
                            "1" -> true
                            "0" -> false
                            else -> return null
                        }
                    }
                    part.startsWith("compat=") -> {
                        compat = UsbCompatibilityMode.entries.firstOrNull { it.name == part.substringAfter("compat=") }
                            ?: return null
                    }
                    part.startsWith("sig=") -> sig = part.substringAfter("sig=")
                    part.startsWith("alts=") -> {
                        val rawAlts = part.substringAfter("alts=")
                        if (rawAlts.isNotEmpty()) {
                            val parsed = ArrayList<PersistedPcmAlt>()
                            for (altToken in rawAlts.split('|')) {
                                val cols = altToken.split(':')
                                if (cols.size != 4) return null
                                val ch = cols[0].toIntOrNull()?.takeIf { it in 1..2 } ?: return null
                                val bits = cols[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
                                val rates = if (cols[2].isEmpty()) {
                                    emptySet()
                                } else {
                                    cols[2].split(',').mapNotNullTo(LinkedHashSet()) { it.toIntOrNull()?.takeIf { r -> r > 0 } }
                                }
                                val ranges = if (cols[3].isEmpty()) {
                                    emptyList()
                                } else {
                                    cols[3].split(',').mapNotNull { token ->
                                        val r = token.split('-')
                                        if (r.size != 3) return@mapNotNull null
                                        val minHz = r[0].toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
                                        val maxHz = r[1].toIntOrNull()?.takeIf { it >= minHz } ?: return@mapNotNull null
                                        val stepHz = r[2].toIntOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
                                        RateRange(minHz, maxHz, stepHz)
                                    }
                                }
                                parsed += PersistedPcmAlt(ch, bits, rates, ranges)
                            }
                            alts = parsed
                        }
                    }
                    part.startsWith("ok=") -> {
                        val set = LinkedHashSet<String>()
                        for (token in part.substringAfter("ok=").split(',')) {
                            val parts = token.split(':')
                            if (parts.size != 2) continue
                            val r = parts[0].toIntOrNull()?.takeIf { it > 0 } ?: continue
                            val b = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: continue
                            set += "$r:$b"
                        }
                        confirmedPcm = set
                    }
                    part.startsWith("pref=") -> {
                        val map = LinkedHashMap<String, Int>()
                        for (entry in part.substringAfter("pref=").split(',')) {
                            val eq = entry.indexOf('=')
                            if (eq <= 0) continue
                            val key = entry.substring(0, eq)
                            val keyParts = key.split(':')
                            if (keyParts.size != 2) continue
                            val rate = keyParts[0].toIntOrNull()?.takeIf { it > 0 } ?: continue
                            val srcBits = keyParts[1].toIntOrNull()?.takeIf { it > 0 } ?: continue
                            val wireBits = entry.substring(eq + 1).toIntOrNull()?.takeIf { it >= srcBits } ?: continue
                            map["$rate:$srcBits"] = normalizeDepth(wireBits)
                        }
                        preferredDepths = map
                    }
                }
            }
            if (version != SCHEMA_VERSION || uacVersion == null || supportsPcm == null) return null
            return PersistedPcmCapabilities(
                uacVersion = uacVersion,
                supportsPcm = supportsPcm,
                alts = alts,
                confirmedPcm = confirmedPcm,
                preferredWireDepths = preferredDepths,
                descriptorSignature = sig,
                compatibilityMode = compat,
                appVersionCode = appVersionCode,
            )
        }
    }
}

/** Whether cached [DacCapabilities] confirm exact PCM support, require a live probe, or rule it out. */
internal enum class ExactPcmSupport { SUPPORTED, UNCERTAIN, UNSUPPORTED }

/** Pure session tuning resolved per USB DAC attachment. */
internal data class UsbdacSessionOptions(
    val dsdMode: UsbDsdMode = UsbDsdMode.AUTO,
    val compatibilityMode: UsbCompatibilityMode = UsbCompatibilityMode.STANDARD,
    val strictClockVerification: Boolean = false,
    val bufferProfile: UsbBufferProfile = UsbBufferProfile.BALANCED,
    val requireHardwareVolume: Boolean = true,
    val preserveFixedStartupVolume: Boolean = false,
    val quirkOverrides: List<QuirkOverride> = emptyList(),
    val captureFeedbackTrace: Boolean = true,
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

    internal interface PendingCleanupHandle {
        val isReady: Boolean
        fun finish(): Boolean
    }

    private class PendingCleanupEntry(val cleanup: PendingCleanupHandle) {
        var finished: Boolean = false
    }

    /** Retained configuration hand-back handles from failed UAC3 legacy-fallback opens. */
    private val pendingCleanupsByDeviceId = ConcurrentHashMap<Int, PendingCleanupEntry>()

    /** Async USB host hand-back state tracked across `DacSession.close()` retirement threads. */
    private val pendingSessionHandBacksByDeviceId = ConcurrentHashMap<Int, StateFlow<UsbHostHandBack>>()

    /** Typed hand-back failure captured by background poller so [awaitPendingCleanup] never loses it. */
    private val lastCleanupErrorByDeviceId = ConcurrentHashMap<Int, DacException>()

    /** Format keys where UAC3 legacy-config fallback was already rejected on this attachment. */
    private val uac3LegacyRejectedByDeviceId = ConcurrentHashMap<Int, MutableSet<String>>()

    /** Per-device negative cooldown after a failed cold-start capability probe. */
    private val probeCooldownUntilByDeviceId = ConcurrentHashMap<Int, Long>()

    /** Serializes concurrent cold-start probes for the same attached UsbDevice. */
    private val probeLocksByDeviceId = ConcurrentHashMap<Int, Any>()

    internal const val PROBE_FAILURE_COOLDOWN_MS = 30_000L

    private val cleanupExecutor by lazy {
        Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "ReChord-usb-cleanup").apply { isDaemon = true }
        }
    }

    private val appliedNativeLogLevel = AtomicInteger(-1)

    internal const val LOG_LEVEL_WARN = 2
    internal const val LOG_LEVEL_DEBUG = 4

    internal fun desiredNativeLogLevel(isDebugBuild: Boolean): Int =
        if (isDebugBuild) LOG_LEVEL_DEBUG else LOG_LEVEL_WARN

    fun applyNativeLogLevel() {
        if (!UsbdacNativeGuard.available) return
        val level = desiredNativeLogLevel(BuildConfig.DEBUG)
        if (appliedNativeLogLevel.getAndSet(level) != level) {
            runCatching { UsbDac.setLogLevel(level) }
        }
    }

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
        uac3LegacyRejectedByDeviceId.remove(deviceId)
        lastCleanupErrorByDeviceId.remove(deviceId)
        pendingSessionHandBacksByDeviceId.remove(deviceId)
        probeCooldownUntilByDeviceId.remove(deviceId)
        probeLocksByDeviceId.remove(deviceId)
        pendingCleanupsByDeviceId[deviceId]?.let { entry ->
            // Run any USB hand-back finish off the BroadcastReceiver / main thread.
            cleanupExecutor.execute {
                runCatching { tryFinishEntry(deviceId, entry, recordError = false) }
                pendingCleanupsByDeviceId.remove(deviceId, entry)
            }
        }
    }

    fun forgetCapabilities(deviceId: Int) {
        capabilitiesByDeviceId.remove(deviceId)
        uac3LegacyRejectedByDeviceId.remove(deviceId)
        probeCooldownUntilByDeviceId.remove(deviceId)
    }

    fun clearCapabilities() {
        capabilitiesByDeviceId.clear()
        userConfirmedDbByDeviceId.clear()
        uac3LegacyRejectedByDeviceId.clear()
        lastCleanupErrorByDeviceId.clear()
        pendingSessionHandBacksByDeviceId.clear()
        probeCooldownUntilByDeviceId.clear()
        probeLocksByDeviceId.clear()
    }

    /**
     * Closes [session] and retains its [DacSession.usbHandBack] state whenever `usbdac` retires
     * the USB host connection asynchronously, so a subsequent open waits instead of hitting `BUSY`.
     */
    fun closeSessionTracked(
        deviceId: Int,
        session: DacSession,
        handBack: HandBack = HandBack.RESTORE_ORIGINAL,
    ) {
        val stateFlow = session.usbHandBack
        pendingSessionHandBacksByDeviceId[deviceId] = stateFlow
        try {
            session.close(handBack)
        } finally {
            if (stateFlow.value !is UsbHostHandBack.Pending) {
                pendingSessionHandBacksByDeviceId.remove(deviceId, stateFlow)
            }
        }
    }

    internal fun registerPendingSessionHandBackForTest(
        deviceId: Int,
        handBack: StateFlow<UsbHostHandBack>,
    ) {
        pendingSessionHandBacksByDeviceId[deviceId] = handBack
    }

    internal fun awaitSessionHandBack(
        deviceId: Int,
        timeoutMs: Long = 1_500L,
        pollStepMs: Long = 25L,
    ) {
        val stateFlow = pendingSessionHandBacksByDeviceId[deviceId] ?: return
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0L))
        while (stateFlow.value is UsbHostHandBack.Pending) {
            if (System.nanoTime() >= deadlineNs) {
                throw BitPerfectTransportException(
                    UsbdacDirectTransport.CLOSING_MESSAGE,
                    kind = FailureKind.IO,
                    awaitsHandback = true,
                    retrySame = true,
                )
            }
            try {
                Thread.sleep(pollStepMs.coerceAtLeast(1L))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw BitPerfectTransportException(
                    UsbdacDirectTransport.CLOSING_MESSAGE,
                    kind = FailureKind.IO,
                    awaitsHandback = true,
                    retrySame = true,
                )
            }
        }
        pendingSessionHandBacksByDeviceId.remove(deviceId, stateFlow)
    }

    internal fun isProbeCoolingDown(deviceId: Int, nowMs: Long = SystemClock.elapsedRealtime()): Boolean =
        (probeCooldownUntilByDeviceId[deviceId] ?: 0L) > nowMs

    internal fun noteProbeFailed(deviceId: Int, nowMs: Long = SystemClock.elapsedRealtime()) {
        probeCooldownUntilByDeviceId[deviceId] = nowMs + PROBE_FAILURE_COOLDOWN_MS
    }

    /**
     * One-shot off-main-thread descriptor probe for a newly attached USB DAC whose
     * capabilities have not been cached or persisted yet, so the very first DSD track
     * can negotiate Native DSD / DoP without falling back to PCM.
     */
    fun probeCapabilitiesOnce(
        context: Context,
        device: UsbDevice,
        options: UsbdacSessionOptions,
    ): DacCapabilities? {
        cachedCapabilities(device.deviceId)?.let { return it }
        if (!UsbdacNativeGuard.available) return null
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        if (isProbeCoolingDown(device.deviceId)) return null
        val lock = probeLocksByDeviceId.computeIfAbsent(device.deviceId) { Any() }
        synchronized(lock) {
            cachedCapabilities(device.deviceId)?.let { return it }
            if (isProbeCoolingDown(device.deviceId)) return null
            var session: DacSession? = null
            return try {
                session = openSession(context, device, options.copy(requireHardwareVolume = false))
                probeCooldownUntilByDeviceId.remove(device.deviceId)
                session.capabilities
            } catch (_: Throwable) {
                noteProbeFailed(device.deviceId)
                null
            } finally {
                session?.let { s ->
                    runCatching { closeSessionTracked(device.deviceId, s, HandBack.RESTORE_ORIGINAL) }
                }
            }
        }
    }

    internal fun isUac3LegacyRejected(deviceId: Int, rate: Int, channels: Int, sourceBits: Int): Boolean =
        uac3LegacyRejectedByDeviceId[deviceId]?.contains("$rate:$channels:$sourceBits") == true

    internal fun noteUac3LegacyRejected(deviceId: Int, rate: Int, channels: Int, sourceBits: Int) {
        uac3LegacyRejectedByDeviceId
            .computeIfAbsent(deviceId) { ConcurrentHashMap.newKeySet() }
            .add("$rate:$channels:$sourceBits")
    }

    internal fun hasPendingCleanup(deviceId: Int): Boolean =
        pendingCleanupsByDeviceId.containsKey(deviceId)

    internal fun registerPendingCleanup(deviceId: Int, cleanup: PendingUsbConfigurationRestore) {
        registerPendingCleanup(
            deviceId = deviceId,
            cleanup = object : PendingCleanupHandle {
                override val isReady: Boolean get() = cleanup.isReady
                override fun finish(): Boolean = cleanup.finish()
            },
        )
    }

    internal fun registerPendingCleanup(deviceId: Int, cleanup: PendingCleanupHandle) {
        val entry = PendingCleanupEntry(cleanup)
        lastCleanupErrorByDeviceId.remove(deviceId)
        pendingCleanupsByDeviceId[deviceId] = entry
        scheduleCleanupPoll(deviceId, entry, remainingAttempts = 100)
    }

    /** Serializes `isReady` + `finish()` + map removal for one cleanup handle across threads. */
    private fun tryFinishEntry(deviceId: Int, entry: PendingCleanupEntry, recordError: Boolean): Boolean {
        synchronized(entry) {
            if (entry.finished) {
                pendingCleanupsByDeviceId.remove(deviceId, entry)
                return true
            }
            if (!entry.cleanup.isReady) return false
            return try {
                if (entry.cleanup.finish()) {
                    entry.finished = true
                    pendingCleanupsByDeviceId.remove(deviceId, entry)
                    true
                } else {
                    false
                }
            } catch (error: DacException) {
                // Per usbdac contract, hand-back failures are typed and not retried automatically.
                entry.finished = true
                pendingCleanupsByDeviceId.remove(deviceId, entry)
                AppDiagnostics.recordUsb(
                    "USB config handback failed: code=${error.code.name} detail=${OutputDiagnostics.sanitize(error.detail, 80)}",
                )
                if (recordError) lastCleanupErrorByDeviceId[deviceId] = error
                throw error
            }
        }
    }

    /**
     * Waits off the main thread for a pending UAC3 fallback cleanup to retire and finishes it once ready.
     * Returns true when no cleanup remains; false if still retiring after [timeoutMs].
     * Typed [DacException] hand-back failures clear the handle (never auto-retried) and are rethrown mapped.
     */
    internal fun awaitPendingCleanup(
        deviceId: Int,
        timeoutMs: Long = 1_500L,
        pollStepMs: Long = 25L,
    ): Boolean {
        lastCleanupErrorByDeviceId.remove(deviceId)?.let { throw mapException(it, claimed = true) }
        val entry = pendingCleanupsByDeviceId[deviceId] ?: return true
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0L))
        while (true) {
            lastCleanupErrorByDeviceId.remove(deviceId)?.let { throw mapException(it, claimed = true) }
            if (pendingCleanupsByDeviceId[deviceId] !== entry) {
                lastCleanupErrorByDeviceId.remove(deviceId)?.let { throw mapException(it, claimed = true) }
                return !pendingCleanupsByDeviceId.containsKey(deviceId)
            }
            try {
                if (tryFinishEntry(deviceId, entry, recordError = false)) return true
            } catch (error: DacException) {
                throw mapException(error, claimed = true)
            }
            if (System.nanoTime() >= deadlineNs) return false
            try {
                Thread.sleep(pollStepMs.coerceAtLeast(1L))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    private fun scheduleCleanupPoll(
        deviceId: Int,
        entry: PendingCleanupEntry,
        remainingAttempts: Int,
    ) {
        if (remainingAttempts <= 0) return
        cleanupExecutor.schedule(
            {
                if (pendingCleanupsByDeviceId[deviceId] !== entry) return@schedule
                try {
                    if (!tryFinishEntry(deviceId, entry, recordError = true)) {
                        scheduleCleanupPoll(deviceId, entry, remainingAttempts - 1)
                    }
                } catch (_: DacException) {
                    // Already recorded into AppDiagnostics and lastCleanupErrorByDeviceId.
                } catch (_: Throwable) {
                    pendingCleanupsByDeviceId.remove(deviceId, entry)
                }
            },
            100L,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun ensureNoPendingCleanup(deviceId: Int) {
        lastCleanupErrorByDeviceId.remove(deviceId)?.let { throw mapException(it, claimed = true) }
        val entry = pendingCleanupsByDeviceId[deviceId] ?: return
        try {
            if (tryFinishEntry(deviceId, entry, recordError = false)) return
        } catch (error: DacException) {
            throw mapException(error, claimed = true)
        }
        throw BitPerfectTransportException(
            UsbdacDirectTransport.CLOSING_MESSAGE,
            kind = FailureKind.IO,
            awaitsHandback = true,
            retrySame = true,
        )
    }

    fun describe(device: UsbDevice): DacDeviceInfo? {
        if (!UsbdacNativeGuard.available) return null
        return runCatching { UsbDac.describe(device) }.getOrNull()
    }

    fun nativeVersion(): String? {
        if (!UsbdacNativeGuard.available) return null
        return runCatching { UsbDac.nativeVersion }.getOrNull()?.takeIf(String::isNotBlank)
    }

    /**
     * Supplies targeted [QuirkOverride] entries for USB DACs omitted from `usbdac-core`'s
     * VID/PID-only table due to manufacturer string disambiguation (e.g. `05ac:110b` shared
     * by Apple EarPods USB-C and JKY Technology Q2A dongles).
     */
    fun quirkOverridesFor(
        device: UsbDevice,
        compatibilityMode: UsbCompatibilityMode,
    ): List<QuirkOverride> = quirkOverridesFor(
        vendorId = device.vendorId,
        productId = device.productId,
        manufacturerName = runCatching { device.manufacturerName }.getOrNull(),
        compatibilityMode = compatibilityMode,
    )

    internal fun quirkOverridesFor(
        vendorId: Int,
        productId: Int,
        manufacturerName: String?,
        compatibilityMode: UsbCompatibilityMode,
    ): List<QuirkOverride> {
        if (vendorId == 0x05ac && productId == 0x110b) {
            val isJkyClone = manufacturerName?.contains("jky", ignoreCase = true) == true
            if (isJkyClone || compatibilityMode == UsbCompatibilityMode.EXTENDED) {
                return listOf(
                    QuirkOverride(
                        vendorId = 0x05ac,
                        productId = 0x110b,
                        quirks = listOf(
                            DacQuirk.InterfaceDelayMs(50L),
                            DacQuirk.ControlMessageDelayUs(5_000L),
                            DacQuirk.SetInterfaceFirst,
                        ),
                    ),
                )
            }
        }
        return emptyList()
    }

    /** Target in-memory ring depth in ms for [profile]; shared with [UsbdacDirectTransport]. */
    fun ringTargetMs(profile: UsbBufferProfile): Int = when (profile) {
        UsbBufferProfile.BALANCED -> 500
        UsbBufferProfile.LOW_LATENCY -> 250
        UsbBufferProfile.LOW_CPU -> 1_000
    }

    /**
     * Translates ReChord's safe-by-default customizable USB settings into a
     * `dev.usbdac.DacConfig`.
     *
     * Uses `usbdac`'s own [DacConfig.withUsbQueueProfile] presets so [UsbBufferProfile.BALANCED]
     * keeps the SDK's default bus-queue geometry (`16 ms`, `8` transfers, `transferPeriodUs = null`,
     * `adaptiveQueue = true`), enabling both ALSA feedback-period packet capping and automatic
     * adaptive queue growth (`16 -> 30/32 ms`) on packet loss, paired with a generous software ring
     * (`500 ms` target / `1,000 ms` capacity) to absorb Android multitasking scheduling stalls.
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
        val queueProfile: UsbQueueProfile
        val adaptiveQueue: Boolean
        when (options.bufferProfile) {
            UsbBufferProfile.BALANCED -> {
                bufferCapacityMs = 1_000
                startThresholdMs = 100
                queueProfile = UsbQueueProfile.BALANCED
                adaptiveQueue = true
            }
            UsbBufferProfile.LOW_LATENCY -> {
                bufferCapacityMs = 500
                startThresholdMs = 80
                queueProfile = UsbQueueProfile.LOW_LATENCY
                adaptiveQueue = false
            }
            UsbBufferProfile.LOW_CPU -> {
                bufferCapacityMs = 1_500
                startThresholdMs = 120
                queueProfile = UsbQueueProfile.LOW_CPU
                adaptiveQueue = false
            }
        }
        val startupVolume = if (!options.requireHardwareVolume && options.preserveFixedStartupVolume) {
            StartupVolume.Keep
        } else {
            StartupVolume.Attenuate(STARTUP_CAP_DB)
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
            quirks = options.quirkOverrides,
            realtimePriority = true,
            startupVolume = startupVolume,
            requireHardwareVolume = options.requireHardwareVolume,
            captureFeedbackTrace = options.captureFeedbackTrace,
            handBack = HandBack.RESTORE_ORIGINAL,
            cancelInFlightOnFlush = true,
            adaptiveQueue = adaptiveQueue,
        ).withUsbQueueProfile(queueProfile)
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
        applyNativeLogLevel()
        ensureNoPendingCleanup(device.deviceId)
        awaitSessionHandBack(device.deviceId)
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
     * Opens a checked playback preparation allowing UAC3 BADD devices whose active
     * configuration is incompatible with [request] (e.g. fixed-48 kHz or mic-only BADD)
     * to fall back cleanly to legacy configuration index 0.
     */
    fun openPlaybackWithLegacyFallback(
        context: Context,
        device: UsbDevice,
        request: StreamRequest,
        options: UsbdacSessionOptions,
    ): DacPlaybackPreparation {
        if (!UsbdacNativeGuard.available) {
            throw BitPerfectTransportException("unsupported", kind = FailureKind.FORMAT_REJECTED)
        }
        applyNativeLogLevel()
        ensureNoPendingCleanup(device.deviceId)
        awaitSessionHandBack(device.deviceId)
        val info = UsbDac.describe(device)
            ?: throw BitPerfectTransportException("no_usb", kind = FailureKind.ROUTE_CHANGED)
        val config = buildConfig(options)
        return try {
            val prep = UsbDac.openPlaybackForRequest(
                context = context.applicationContext,
                device = info,
                request = request,
                config = config,
                configurationId = null,
                fallback = PlaybackConfigurationFallback.LEGACY_FIRST_IF_DESCRIPTOR_INCOMPATIBLE,
            )
            rememberCapabilities(device.deviceId, prep.session.capabilities)
            prep
        } catch (error: DacPlaybackOpenException) {
            registerPendingCleanup(device.deviceId, error.pendingCleanup)
            val failure = error.failure
            if (failure is DacException) {
                throw mapException(failure, claimed = true)
            }
            throw BitPerfectTransportException(
                failure.message ?: "usb_open_failed",
                failure,
                kind = FailureKind.IO,
                awaitsHandback = true,
            )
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
            explicitDop = caps.altSettings.any { it.format == dev.usbdac.AltFormat.DOP },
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
            explicitDop = caps.explicitDop,
            dsdBitRate = dsdBitRate,
            channels = channels,
            mode = mode,
        )
    }

    private fun resolveDsdMode(
        channelsAvailable: Collection<Int>,
        nativeDsdBitRates: Collection<Int>,
        dopMaxDsdBitRate: Int?,
        explicitDop: Boolean,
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
            UsbDsdMode.AUTO -> when {
                nativeOk -> DsdTransportMode.NATIVE_DSD
                // Auto-select DoP only when the DAC explicitly advertises AltFormat.DOP so
                // PCM-only 192/384 kHz dongles are never sent DoP markers (which play as static).
                explicitDop && dopOk -> DsdTransportMode.DOP
                else -> DsdTransportMode.NONE
            }
            UsbDsdMode.NATIVE -> if (nativeOk) DsdTransportMode.NATIVE_DSD else DsdTransportMode.NONE
            UsbDsdMode.DOP -> if (dopOk) DsdTransportMode.DOP else DsdTransportMode.NONE
            UsbDsdMode.PCM -> DsdTransportMode.NONE
        }
    }

    /**
     * Evaluates whether [capabilities] explicitly support ([ExactPcmSupport.SUPPORTED]),
     * optimistically warrant trying ([ExactPcmSupport.UNCERTAIN], e.g. untried UAC3 legacy
     * fallback or unlisted UAC2/3 rates), or rule out ([ExactPcmSupport.UNSUPPORTED])
     * an exact PCM stream for ([rate], [channels], [sourceBits]).
     */
    fun supportsExactPcmState(
        capabilities: DacCapabilities,
        rate: Int,
        channels: Int,
        sourceBits: Int,
        allowUac3LegacyFallback: Boolean = false,
        confirmedPcm: Set<String> = emptySet(),
    ): ExactPcmSupport {
        val alts = capabilities.altSettings
            .filter { alt ->
                (alt.format == AltFormat.PCM || alt.format == AltFormat.PCM_FLOAT32) &&
                    alt.channels in 1..2 &&
                    alt.validBits > 0
            }
            .map { PersistedPcmAlt(it.channels, it.validBits, it.sampleRates.toSet(), it.rateRanges) }
        return supportsExactPcmState(
            uacVersion = capabilities.uacVersion,
            supportsPcm = capabilities.supportsPcm,
            alts = alts,
            confirmedPcm = confirmedPcm,
            rate = rate,
            channels = channels,
            sourceBits = sourceBits,
            allowUac3LegacyFallback = allowUac3LegacyFallback,
        )
    }

    /** Evaluates persisted positive-only PCM capabilities on cold start before a live session opens. */
    fun supportsExactPcmState(
        capabilities: PersistedPcmCapabilities,
        rate: Int,
        channels: Int,
        sourceBits: Int,
        allowUac3LegacyFallback: Boolean = false,
    ): ExactPcmSupport = supportsExactPcmState(
        uacVersion = capabilities.uacVersion,
        supportsPcm = capabilities.supportsPcm,
        alts = capabilities.alts,
        confirmedPcm = capabilities.confirmedPcm,
        rate = rate,
        channels = channels,
        sourceBits = sourceBits,
        allowUac3LegacyFallback = allowUac3LegacyFallback,
    )

    private fun supportsExactPcmState(
        uacVersion: UacVersion,
        supportsPcm: Boolean,
        alts: List<PersistedPcmAlt>,
        confirmedPcm: Set<String>,
        rate: Int,
        channels: Int,
        sourceBits: Int,
        allowUac3LegacyFallback: Boolean,
    ): ExactPcmSupport {
        if (channels !in 1..2) return ExactPcmSupport.UNSUPPORTED
        if (supportsPcm) {
            val matchingAlts = alts.filter { alt ->
                (alt.channels == channels || (channels == 1 && alt.channels == 2)) &&
                    alt.validBits >= sourceBits
            }
            if (matchingAlts.any { alt ->
                    rate in alt.sampleRates || alt.rateRanges.any { r ->
                        rate in r.minHz..r.maxHz && (r.stepHz <= 0 || (rate - r.minHz) % r.stepHz == 0)
                    }
                }
            ) {
                return ExactPcmSupport.SUPPORTED
            }
            if (matchingAlts.isNotEmpty() && confirmedPcm.any { key ->
                    val colon = key.indexOf(':')
                    if (colon <= 0) return@any false
                    val confirmedRate = key.substring(0, colon).toIntOrNull() ?: return@any false
                    val confirmedBits = key.substring(colon + 1).toIntOrNull() ?: return@any false
                    confirmedRate == rate && confirmedBits >= sourceBits
                }
            ) {
                return ExactPcmSupport.SUPPORTED
            }
            if (matchingAlts.isNotEmpty()) {
                // UAC2/3 DACs can expose additional rates via live clock-range queries or
                // alternate selectors that static descriptors omit; let live negotiation decide.
                return ExactPcmSupport.UNCERTAIN
            }
        }
        if (uacVersion == UacVersion.V3 && allowUac3LegacyFallback) {
            return ExactPcmSupport.UNCERTAIN
        }
        return ExactPcmSupport.UNSUPPORTED
    }

    /** Whether [capabilities] advertises an exact PCM alternate for ([rate], [channels], [sourceBits]). */
    fun supportsExactPcm(capabilities: DacCapabilities, rate: Int, channels: Int, sourceBits: Int): Boolean =
        supportsExactPcmState(capabilities, rate, channels, sourceBits) == ExactPcmSupport.SUPPORTED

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
            hasMute = volume.hasMute,
            muted = state.muted == true,
        )
    }

    internal fun failureKindFor(code: DacErrorCode): FailureKind = when (code) {
        DacErrorCode.UNSUPPORTED,
        DacErrorCode.IMPLICIT_FEEDBACK_UNSUPPORTED,
        DacErrorCode.INVALID_ARGUMENT,
        DacErrorCode.CONFIGURATION_UNAVAILABLE,
        DacErrorCode.CONFIGURATION_SELECTION_FAILED,
        -> FailureKind.FORMAT_REJECTED
        DacErrorCode.DEVICE_LOST,
        DacErrorCode.PERMISSION_DENIED,
        -> FailureKind.ROUTE_CHANGED
        DacErrorCode.RECONFIGURE_DRAIN_TIMEOUT -> FailureKind.TIMEOUT
        else -> FailureKind.IO
    }

    fun mapException(error: DacException, claimed: Boolean): BitPerfectTransportException {
        val kind = failureKindFor(error.code)
        val transientContention = error.code == DacErrorCode.BUSY || error.code == DacErrorCode.EXCLUSIVE_UNAVAILABLE
        val codeMessage = when (error.code) {
            DacErrorCode.VOLUME_UNAVAILABLE -> "volume_unavailable"
            DacErrorCode.BUSY, DacErrorCode.EXCLUSIVE_UNAVAILABLE -> UsbdacDirectTransport.CLOSING_MESSAGE
            DacErrorCode.OPEN_FAILED, DacErrorCode.CLAIM -> UsbdacDirectTransport.CANNOT_OPEN_MESSAGE
            DacErrorCode.UNSUPPORTED -> UsbdacDirectTransport.RATE_NOT_OFFERED
            DacErrorCode.TRANSFER -> UsbdacDirectTransport.TRANSFER_FAILED
            DacErrorCode.CLOCK_UNVERIFIED -> UsbdacDirectTransport.CLOCK_UNVERIFIED_MESSAGE
            else -> error.code.name.lowercase()
        }
        return BitPerfectTransportException(
            message = codeMessage,
            cause = error,
            kind = kind,
            awaitsHandback = claimed,
            retrySame = transientContention,
        )
    }
}
