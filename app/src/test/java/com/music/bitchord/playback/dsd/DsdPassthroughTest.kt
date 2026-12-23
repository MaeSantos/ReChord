/*
 * Copyright (C) 2026 ReChord Project
 *
 * Licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.music.bitchord.playback.dsd

import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.music.bitchord.playback.audio.bitperfect.BitPerfectAudioSink
import com.music.bitchord.playback.audio.bitperfect.BitPerfectDriver
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutputs
import com.music.bitchord.playback.audio.bitperfect.BitPerfectTransport
import com.music.bitchord.playback.audio.bitperfect.DsdTransportMode
import com.music.bitchord.playback.audio.bitperfect.HealthSnapshot
import com.music.bitchord.playback.audio.bitperfect.TransportState
import com.music.bitchord.playback.audio.bitperfect.TransportVerification
import com.music.bitchord.playback.audio.bitperfect.VerificationTier
import com.music.bitchord.playback.audio.bitperfect.WriteResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

@androidx.annotation.OptIn(UnstableApi::class)
class DsdPassthroughTest {

    @Test
    fun rawDsdBitRateParsesFormatMimeAndSampleRate() {
        val rawDsd64 = Format.Builder()
            .setSampleMimeType(DsdFormat.RAW_DSD_MIME)
            .setCodecs("dsd64")
            .setChannelCount(2)
            .setSampleRate(2_822_400 / 8)
            .build()
        assertEquals(2_822_400, DsdFormat.rawDsdBitRate(rawDsd64.sampleMimeType, rawDsd64.codecs, rawDsd64.sampleRate))

        val pcm = Format.Builder()
            .setSampleMimeType("audio/raw")
            .setSampleRate(176_400)
            .build()
        assertNull(DsdFormat.rawDsdBitRate(pcm.sampleMimeType, pcm.codecs, pcm.sampleRate))
    }

    @Test
    fun bitPerfectAudioSinkFillsDsdLeadInWith0x69IdleBytesAndSkipsPcmGain() {
        val written = mutableListOf<Byte>()
        val transport = object : BitPerfectTransport {
            override val driver = BitPerfectDriver.USB_DIRECT
            override val deviceName = "Test DSD DAC"
            override val sampleRate = 2_822_400 / 8
            override val channelCount = 2
            override val outputBits = 8
            override val validBits = 1
            override val dsdMode = DsdTransportMode.NATIVE_DSD
            override val verification = TransportVerification(
                tier = VerificationTier.VERIFIED,
                dsdMode = DsdTransportMode.NATIVE_DSD,
                dsdBitRate = 2_822_400,
            )
            override val bufferSizeFrames = 4096L
            override val generation = 1L
            private var confirmed = 0L

            override fun write(buffer: ByteBuffer, generation: Long, startFrame: Long): WriteResult {
                val slice = buffer.duplicate()
                val bytes = ByteArray(slice.remaining())
                slice.get(bytes)
                for (b in bytes) written += b
                val frames = bytes.size / channelCount
                confirmed = startFrame + frames
                return WriteResult.Accepted(frames)
            }

            override fun play() = Unit
            override fun pause() = Unit
            override fun flush() = Unit
            override fun requestDrain(finalFrame: Long) = Unit
            override fun healthCheck() = HealthSnapshot(generation, TransportState.RUNNING, confirmed, verification = verification)
            override fun close() = Unit
        }

        val outputs = object : BitPerfectOutputs {
            override fun canOpen(sampleRate: Int, channels: Int, sourceBits: Int, requester: Any) = true
            override fun canOpenRawDsd(dsdBitRate: Int, channels: Int, requester: Any) = true
            override fun open(sampleRate: Int, channels: Int, sourceBits: Int, requester: Any) = transport
            override fun openRawDsd(dsdBitRate: Int, channels: Int, requester: Any) = transport
            override fun release(requester: Any) = Unit
            override fun publish(status: BitPerfectOutput.Status, requester: Any) = Unit
            override fun publishIdle(requester: Any) = Unit
            override fun normalOutputPending() = false
            override fun leadInMs(transport: BitPerfectTransport) = 1 // 352 frames of lead-in
            override fun softwareLevel(transport: BitPerfectTransport) = 0.25f // Must be ignored for raw DSD!
        }

        val sink = BitPerfectAudioSink(outputs) { 10_000L }
        val rawDsdFormat = Format.Builder()
            .setSampleMimeType(DsdFormat.RAW_DSD_MIME)
            .setCodecs("dsd64")
            .setChannelCount(2)
            .setSampleRate(2_822_400 / 8)
            .build()
        assertTrue(sink.supportsFormat(rawDsdFormat))
        sink.configure(AudioSink.AudioSinkConfig.Builder(rawDsdFormat).build())
        sink.play()

        // Send 16 stereo DSD byte-frames of recognizable non-0x69 payload (0xAA).
        val payload = ByteBuffer.wrap(ByteArray(32) { 0xAA.toByte() })
        assertTrue(sink.handleBuffer(payload, 0L, 1))

        val leadInFrames = (transport.sampleRate * 1L / 1000L).toInt()
        val leadInBytes = leadInFrames * 2
        assertTrue("expected lead-in + payload bytes", written.size >= leadInBytes + 32)
        // Every lead-in byte must be 0x69 (DSD idle), never 0x00 (DC rail)!
        for (i in 0 until leadInBytes) {
            assertEquals("lead-in byte $i must be 0x69", 0x69.toByte(), written[i])
        }
        // Payload bytes must arrive intact (no PCM gain scaling applied).
        for (i in leadInBytes until leadInBytes + 32) {
            assertEquals("payload byte $i must remain 0xAA", 0xAA.toByte(), written[i])
        }
    }

    @Test
    fun extractorProbeAllowsRawDsdWhileCurrentSinkOwnsDac() {
        // Extractor probes pass requester = null so gapless queued DSD tracks stay raw DSD.
        assertTrue(BitPerfectOutput.allowsRawDsdForOwnership(requester = null))
        assertTrue(BitPerfectOutput.allowsRawDsdForOwnership(requester = Any()))
    }
}
