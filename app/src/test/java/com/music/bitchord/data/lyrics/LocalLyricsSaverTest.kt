package com.music.bitchord.data.lyrics

import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalLyricsSaverTest {

    @Test
    fun `formats synced lrc and plain text cleanly`() {
        val syncedLines = listOf(
            LyricLine(timeMs = 12_500L, text = "First line"),
            LyricLine(timeMs = 25_000L, text = "Second line"),
        )
        val lrc = LocalLyricsSaver.formatSyncedLrc(syncedLines)
        assertNotNull(lrc)
        assertTrue(lrc!!.contains("[00:12.50]First line"))
        assertTrue(lrc.contains("[00:25.00]Second line"))

        val plain = LocalLyricsSaver.formatPlainText(syncedLines)
        assertEquals("First line\nSecond line", plain)
    }

    @Test
    fun `unsynced lines return null for synced lrc and clean plain text`() {
        val plainLines = listOf(
            LyricLine(timeMs = 0L, text = "Line one"),
            LyricLine(timeMs = 0L, text = "Line two"),
        )
        assertNull(LocalLyricsSaver.formatSyncedLrc(plainLines))
        assertEquals("Line one\nLine two", LocalLyricsSaver.formatPlainText(plainLines))
    }

    @Test
    fun `detects split cue slices and builds clean sidecar filenames`() {
        val normalSong = Song(
            videoId = "file:///storage/emulated/0/Music/01 Track.flac",
            title = "Track",
            artist = "Artist",
            thumbnailUrl = "",
            fromAutoplay = false,
            localPath = "/storage/emulated/0/Music/01 Track.flac",
            localUri = "file:///storage/emulated/0/Music/01 Track.flac",
        )
        assertFalse(LocalLyricsSaver.isCueVirtualSlice(normalSong))
        assertEquals("01 Track.lrc", LocalLyricsSaver.sidecarFilename(normalSong, "lrc"))
        assertEquals("01 Track.txt", LocalLyricsSaver.sidecarFilename(normalSong, "txt"))

        val cueSong = normalSong.copy(
            videoId = "file:///storage/emulated/0/Music/Album.flac#cue:1",
            title = "02 Second Song",
            localUri = "file:///storage/emulated/0/Music/Album.flac#cue:1",
        )
        assertTrue(LocalLyricsSaver.isCueVirtualSlice(cueSong))
        assertEquals("02 Second Song.lrc", LocalLyricsSaver.sidecarFilename(cueSong, "lrc"))
    }

    @Test
    fun `direct sidecar write is immediately readable by EmbeddedLyrics sidecar`() {
        val dir = kotlin.io.path.createTempDirectory("rechord-lyrics-test").toFile()
        try {
            val audio = File(dir, "01 Song.flac").apply { writeBytes(ByteArray(16)) }
            val song = Song(
                videoId = audio.toURI().toString(),
                title = "Song",
                artist = "Artist",
                thumbnailUrl = "",
                fromAutoplay = false,
                localPath = audio.absolutePath,
                localUri = audio.toURI().toString(),
            )
            val lrcText = "[00:05.00]Hello world"
            val written = LocalLyricsSaver.writeSidecarDirect(song, "lrc", lrcText)
            assertNotNull(written)
            assertEquals("01 Song.lrc", written!!.name)
            assertEquals(lrcText, EmbeddedLyrics.sidecar(audio.absolutePath))

            // Overwriting an existing sidecar with different content must preserve non-clobbering .bak copies.
            val updatedLrc = "[00:05.00]Updated line"
            val overwritten = LocalLyricsSaver.writeSidecarDirect(song, "lrc", updatedLrc)
            assertNotNull(overwritten)
            assertEquals(updatedLrc, overwritten!!.readText())
            val backup = File(dir, "01 Song.lrc.bak")
            assertTrue(backup.exists())
            assertEquals(lrcText, backup.readText())

            // A second overwrite must keep the original .bak intact and write .bak1.
            val thirdLrc = "[00:05.00]Third version"
            assertNotNull(LocalLyricsSaver.writeSidecarDirect(song, "lrc", thirdLrc))
            assertEquals(lrcText, backup.readText())
            val backup1 = File(dir, "01 Song.lrc.bak1")
            assertTrue(backup1.exists())
            assertEquals(updatedLrc, backup1.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `non-utf8 sidecar bytes survive unchanged in backup`() {
        val dir = kotlin.io.path.createTempDirectory("rechord-lyrics-latin1-test").toFile()
        try {
            val audio = File(dir, "02 Track.flac").apply { writeBytes(ByteArray(16)) }
            val song = Song(
                videoId = audio.toURI().toString(),
                title = "Track",
                artist = "Artist",
                thumbnailUrl = "",
                fromAutoplay = false,
                localPath = audio.absolutePath,
                localUri = audio.toURI().toString(),
            )
            // Latin-1 encoded "Café" (0xE9 is invalid standalone UTF-8)
            val latin1Bytes = "[00:01.00]Caf\u00e9".toByteArray(Charsets.ISO_8859_1)
            val sidecar = File(dir, "02 Track.lrc").apply { writeBytes(latin1Bytes) }
            assertNotNull(LocalLyricsSaver.writeSidecarDirect(song, "lrc", "[00:01.00]Cafe"))
            val backup = File(dir, "02 Track.lrc.bak")
            assertTrue(backup.exists())
            assertTrue(backup.readBytes().contentEquals(latin1Bytes))
            assertEquals("[00:01.00]Cafe", sidecar.readText(Charsets.UTF_8))
        } finally {
            dir.deleteRecursively()
        }
    }
}
