/*
 * Copyright (C) 2026 BitChord Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package com.music.bitchord.playback.audio.bitperfect

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer

/** How a Direct PCM track is steered to its device. */
internal enum class DirectRouting(val requiresReportedRoute: Boolean) {
    /**
     * USB while another output competes: the DAC must accept being the
     * preferred device and be reported as the route.
     */
    PINNED(requiresReportedRoute = true),

    /**
     * USB on its own: Android routes there unasked. Forcing it leaves some DAP
     * HALs with a track that never plays, so only the reported route is checked.
     */
    USB(requiresReportedRoute = true),

    /**
     * A wired jack while a USB DAC competes for the audio: asked for, tolerated
     * if refused, and accepted only once Android reports a wired route.
     */
    REQUESTED(requiresReportedRoute = true),

    /**
     * A wired jack on its own: no preferred device, which some DAP HALs reject
     * once the track is built. Several never report a routed device either, so
     * the advancing playback head is the proof.
     */
    SYSTEM(requiresReportedRoute = false);

    companion object {
        fun of(wired: Boolean, usbAttached: Boolean, competing: Boolean = false): DirectRouting = when {
            !wired -> if (competing) PINNED else USB
            usbAttached -> REQUESTED
            else -> SYSTEM
        }
    }
}

/**
 * Exact-rate, mixer-free PCM through Android's Direct AudioTrack path
 * (`AUDIO_OUTPUT_FLAG_DIRECT`), used on Android 10+ DAPs (HiBy DTA, FiiO,
 * Shanling, iBasso, etc.) whose HAL exposes `direct_pcm` up to 384 kHz /
 * 24- or 32-bit but does not implement AAudio MMAP `SharingMode::Exclusive`.
 *
 * Regular phones without a `direct_pcm` HAL profile return false from
 * [isDirectSupported] and cleanly fall back to standard output with all
 * effects unlocked.
 */
@RequiresApi(29)
internal class DirectAudioTrackTransport private constructor(
    private val device: AudioDeviceInfo,
    track: AudioTrack,
    override val sampleRate: Int,
    override val channelCount: Int,
    override val outputBits: Int,
    override val validBits: Int,
    override val wireIsFloat: Boolean,
    override val bufferSizeFrames: Long,
    routing: DirectRouting,
    progressTimeoutMs: Long,
) : BitPerfectTransport {

    override val driver = BitPerfectDriver.DIRECT_PCM
    override val verification = TransportVerification(tier = VerificationTier.DIRECT_REQUESTED)
    override val startHeadroomFrames: Int get() = bufferSizeFrames.toInt()
    override val deviceName: String =
        device.productName?.toString().orEmpty().ifBlank { "Wired Hi-Res DAC" }

    private val session = AudioTrackTransportSession(
        track, device, sampleRate, channelCount, outputBits,
        requireReportedRoute = routing.requiresReportedRoute,
        acceptsRoute = { routed ->
            when (routing) {
                DirectRouting.PINNED -> routed.id == device.id
                DirectRouting.USB -> routed.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    routed.type == AudioDeviceInfo.TYPE_USB_HEADSET
                DirectRouting.REQUESTED, DirectRouting.SYSTEM -> ExclusiveTransport.isWiredHiResDevice(routed)
            }
        },
        progressTimeoutMs = progressTimeoutMs,
        driverName = BitPerfectDriver.DIRECT_PCM.name,
        bits = outputBits,
    )
    override val generation: Long get() = session.generation
    val routeVerified: Boolean get() = session.routeVerified

    override fun write(buffer: ByteBuffer, generation: Long, startFrame: Long) =
        session.write(buffer, generation, startFrame)

    override fun play() = session.play()
    override fun pause() = session.pause()
    override fun flush() = session.flush()
    override fun requestDrain(finalFrame: Long) = session.requestDrain(finalFrame)
    override fun healthCheck() = session.healthCheck()
    override fun close() = session.close()

    companion object {
        private const val TAG = "DirectAudioTrack"

        val ATTRIBUTES: AudioAttributes by lazy {
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        }

        /**
         * Probes every standard PCM rate up to 384 kHz for Direct AudioTrack support
         * without opening any hardware stream. Called once per wired device and persisted.
         */
        fun probeCapabilities(channels: Int = 2): Map<Int, Set<Int>> {
            val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val candidateDepths = candidateDepths()
            val result = LinkedHashMap<Int, Set<Int>>()
            for (rate in BitPerfectPcm.STANDARD_RATES.filter { it <= 384_000 }) {
                val supported = candidateDepths.filterTo(LinkedHashSet()) { bits ->
                    resolveSupportedAudioFormat(rate, mask, bits) != null
                }
                if (supported.isNotEmpty()) result[rate] = supported
            }
            return result
        }

        /**
         * Depths this build of Android can express for Direct PCM capability queries.
         *
         * On Android 12+ (API 31+), integer 24-bit packed and 32-bit encodings are used.
         * On Android 10-11 (API 29-30), 24-bit integer encodings do not exist in the SDK,
         * so `24` maps to `ENCODING_PCM_FLOAT` (32-bit IEEE float, carrying 24-bit integer
         * precision losslessly on LG Quad DAC and FiiO Android 10-11 `direct_pcm` HALs).
         */
        fun candidateDepths(sdkInt: Int = Build.VERSION.SDK_INT): List<Int> =
            if (sdkInt >= 31) listOf(16, 24, 32) else listOf(16, 24)

        fun supports(rate: Int, channels: Int, bits: Int): Boolean =
            resolveSupportedAudioFormat(rate, channelMask(channels), bits) != null

        /**
         * Opens exactly [rate] and [bits] on [device], or throws; the route
         * planner owns every retry. [routing] says how hard to steer the track
         * there and what proves it arrived.
         */
        fun open(
            device: AudioDeviceInfo,
            rate: Int,
            channels: Int,
            bits: Int,
            routing: DirectRouting,
            progressTimeoutMs: Long,
        ): DirectAudioTrackTransport {
            val mask = channelMask(channels)
            val resolved = resolveSupportedAudioFormat(rate, mask, bits)
                ?: candidateEncodingsForBits(bits).firstOrNull()?.let { enc ->
                    buildAudioFormatForEncoding(rate, mask, enc)?.let { enc to it }
                }
                ?: throw rejected()
            val (encoding, audioFormat) = resolved
            var track: AudioTrack? = null
            try {
                val isFloat = encoding == AudioFormat.ENCODING_PCM_FLOAT
                val containerBits = if (isFloat) 32 else bits
                val minimum = AudioTrack.getMinBufferSize(rate, mask, encoding)
                if (minimum <= 0) throw rejected()
                val frameBytes = channels * (containerBits / 8)
                val bufferBytes = maxOf(minimum * 2, (rate / 2) * frameBytes)
                    .let { (it / frameBytes) * frameBytes }
                    .coerceAtLeast(frameBytes)
                val built = AudioTrack.Builder()
                    .setAudioAttributes(ATTRIBUTES)
                    .setAudioFormat(audioFormat)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
                track = built
                val forced = routing == DirectRouting.PINNED || routing == DirectRouting.REQUESTED
                if (forced && !built.setPreferredDevice(device) && routing == DirectRouting.PINNED) {
                    throw BitPerfectTransportException("exclusive_unavailable")
                }
                // A preferred device can make Android replace the track underneath.
                // Reading the position completes that now: left to the first writes,
                // the replacement discards them and a HiBy never starts.
                if (forced) built.playbackHeadPosition
                if (built.state != AudioTrack.STATE_INITIALIZED ||
                    built.sampleRate != rate ||
                    built.audioFormat != encoding ||
                    built.channelCount != channels
                ) {
                    throw rejected()
                }
                built.setVolume(1f)
                val transport = DirectAudioTrackTransport(
                    device = device,
                    track = built,
                    sampleRate = rate,
                    channelCount = channels,
                    outputBits = containerBits,
                    validBits = bits,
                    wireIsFloat = isFloat,
                    bufferSizeFrames = built.bufferSizeInFrames.toLong(),
                    routing = routing,
                    progressTimeoutMs = progressTimeoutMs,
                )
                Log.i(
                    TAG,
                    "Opened Direct Hi-Res PCM on ${device.productName}: ${rate}Hz/" +
                        if (isFloat) "32-bit float (24-bit)" else "$bits-bit",
                )
                track = null
                return transport
            } catch (error: BitPerfectTransportException) {
                throw error
            } catch (error: UnsupportedOperationException) {
                throw BitPerfectTransportException("exclusive_unavailable", error, FailureKind.FORMAT_REJECTED)
            } catch (error: Exception) {
                throw BitPerfectTransportException("exclusive_unavailable", error)
            } finally {
                track?.let { unused -> runCatching { unused.release() } }
            }
        }

        private fun rejected() =
            BitPerfectTransportException("exclusive_unavailable", kind = FailureKind.FORMAT_REJECTED)

        private fun channelMask(channels: Int): Int =
            if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO

        internal fun candidateEncodingsForBits(bits: Int, sdkInt: Int = Build.VERSION.SDK_INT): List<Int> = when (bits) {
            16 -> listOf(AudioFormat.ENCODING_PCM_16BIT)
            24 -> if (sdkInt >= 31) {
                listOf(AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_FLOAT)
            } else {
                listOf(AudioFormat.ENCODING_PCM_FLOAT)
            }
            32 -> if (sdkInt >= 31) listOf(AudioFormat.ENCODING_PCM_32BIT) else emptyList()
            else -> emptyList()
        }

        private fun buildAudioFormatForEncoding(rate: Int, mask: Int, encoding: Int): AudioFormat? =
            runCatching {
                AudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(rate)
                    .setChannelMask(mask)
                    .build()
            }.getOrNull()

        private fun resolveSupportedAudioFormat(rate: Int, mask: Int, bits: Int): Pair<Int, AudioFormat>? {
            for (encoding in candidateEncodingsForBits(bits)) {
                val format = buildAudioFormatForEncoding(rate, mask, encoding) ?: continue
                if (isDirectSupported(format)) return encoding to format
            }
            return null
        }

        private fun isDirectSupported(format: AudioFormat): Boolean =
            runCatching { queryDirectSupport(format) }.getOrDefault(false)

        private fun queryDirectSupport(format: AudioFormat): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                AudioManager.getDirectPlaybackSupport(format, ATTRIBUTES) !=
                    AudioManager.DIRECT_PLAYBACK_NOT_SUPPORTED
            } else {
                @Suppress("DEPRECATION")
                AudioTrack.isDirectPlaybackSupported(format, ATTRIBUTES)
            }
    }
}
