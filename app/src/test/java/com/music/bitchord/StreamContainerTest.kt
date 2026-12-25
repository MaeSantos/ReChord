package com.music.bitchord

import com.music.bitchord.playback.StreamContainer
import com.music.bitchord.playback.recovery.ManifestSourceRequired
import com.music.bitchord.playback.recovery.PermanentAwareLoadErrorPolicy
import com.music.bitchord.playback.recovery.isManifestSourceRequired
import com.music.bitchord.playback.recovery.shouldReopenManifestBeforeRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class StreamContainerTest {

    @Test
    fun `dash reopen changes virtual uri while preserving playback identity`() {
        val original = "bitchord://watch?v=iQnRCdtECl8&n=Wait&a=M83&d=344"

        val reopened = StreamContainer.markedForManifestReopen(
            original,
            "application/dash+xml",
        )

        assertNotEquals(original, reopened)
        assertEquals("$original&manifest_reopen=dash", reopened)
    }

    @Test
    fun `hls source-track reopen preserves source parameters and fragment`() {
        val original = "bitchord://source?s=addon-1&t=track-2&n=Wait#part"

        assertEquals(
            "bitchord://source?s=addon-1&t=track-2&n=Wait&manifest_reopen=hls#part",
            StreamContainer.markedForManifestReopen(
                original,
                "application/x-mpegURL",
            ),
        )
    }

    @Test
    fun `non-manifest mime does not force a source rebuild`() {
        val original = "bitchord://watch?v=iQnRCdtECl8"

        assertEquals(
            original,
            StreamContainer.markedForManifestReopen(original, "audio/flac"),
        )
    }

    @Test
    fun `hasManifestReopenMarker matches only dash or hls query parameters`() {
        assertTrue(StreamContainer.hasManifestReopenMarker("bitchord://watch?v=abc&manifest_reopen=dash"))
        assertTrue(StreamContainer.hasManifestReopenMarker("bitchord://source?s=a&t=1&manifest_reopen=hls#part"))
        assertTrue(StreamContainer.hasManifestReopenMarker("bitchord://watch?manifest_reopen=dash"))

        assertFalse(StreamContainer.hasManifestReopenMarker("bitchord://watch?v=abc"))
        assertFalse(StreamContainer.hasManifestReopenMarker("bitchord://watch?v=abc#manifest_reopen=dash"))
        assertFalse(StreamContainer.hasManifestReopenMarker("bitchord://watch?v=abc&manifest_reopen=mp3"))
        assertFalse(StreamContainer.hasManifestReopenMarker("bitchord://watch?v=abc&xmanifest_reopen=dash"))
        assertFalse(StreamContainer.hasManifestReopenMarker("bitchord://watch?v=abc&manifest_reopen=dash2"))
    }

    @Test
    fun `shouldReopenManifestBeforeRead gates only unmarked direct manifest opens`() {
        val mpd = "https://cdn.example.com/audio/stream.mpd"
        val flac = "https://cdn.example.com/audio/stream.flac"
        assertTrue(
            shouldReopenManifestBeforeRead(
                uriString = "bitchord://watch?v=abc",
                scheme = "bitchord",
                resolvedUrl = mpd,
                reopenManifests = true,
                hasForcedStream = false,
            ),
        )
        assertFalse(
            shouldReopenManifestBeforeRead(
                uriString = "bitchord://watch?v=abc",
                scheme = "bitchord",
                resolvedUrl = mpd,
                reopenManifests = false,
                hasForcedStream = false,
            ),
        )
        assertFalse(
            shouldReopenManifestBeforeRead(
                uriString = "bitchord://watch?v=abc&manifest_reopen=dash",
                scheme = "bitchord",
                resolvedUrl = mpd,
                reopenManifests = true,
                hasForcedStream = false,
            ),
        )
        assertFalse(
            shouldReopenManifestBeforeRead(
                uriString = "bitchord://watch?v=abc&q=hifi-1",
                scheme = "bitchord",
                resolvedUrl = mpd,
                reopenManifests = true,
                hasForcedStream = true,
            ),
        )
        assertFalse(
            shouldReopenManifestBeforeRead(
                uriString = "bitchord://watch?v=abc",
                scheme = "bitchord",
                resolvedUrl = flac,
                reopenManifests = true,
                hasForcedStream = false,
            ),
        )
    }

    @Test
    fun `ManifestSourceRequired is detected through nested causes and never retried by policy`() {
        val wrapped = RuntimeException("wrapper", IOException("outer", ManifestSourceRequired()))
        assertTrue(wrapped.isManifestSourceRequired())
        assertFalse(IOException("ordinary").isManifestSourceRequired())

        val policy = PermanentAwareLoadErrorPolicy()
        assertTrue(policy.isPermanent(IOException("loader", ManifestSourceRequired())))
        assertFalse(policy.isPermanent(IOException("transient")))
    }
}
