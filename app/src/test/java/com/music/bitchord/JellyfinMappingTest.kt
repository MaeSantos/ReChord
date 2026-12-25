package com.music.bitchord

import com.music.bitchord.data.jellyfin.JellyfinClient
import com.music.bitchord.data.jellyfin.JellyfinConfig
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfinMappingTest {

    @Test
    fun mapItemToSong_populatesMetadataAndDirectPlayFlags() {
        val item = JellyfinClient.AudioItem(
            id = "track-99",
            name = "Blue in Green",
            artists = listOf("Miles Davis", "Bill Evans"),
            albumArtist = "Miles Davis",
            album = "Kind of Blue",
            albumId = "album-1",
            albumPrimaryImageTag = "tag-alb",
            runTimeTicks = 327L * 10_000_000L,
            productionYear = 1959,
            genres = listOf("Jazz", "Modal Jazz"),
            parentIndexNumber = 1,
            indexNumber = 3,
            mediaSources = listOf(
                JellyfinClient.MediaSource(
                    container = "flac",
                    size = 42_000_000L,
                    mediaStreams = listOf(
                        JellyfinClient.MediaStream(
                            type = "Audio",
                            sampleRate = 96_000,
                            bitDepth = 24,
                            channels = 2,
                        ),
                    ),
                ),
            ),
        )

        val song = JellyfinClient.mapItemToSong("https://jf.example.com", item)!!
        assertEquals("jellyfin:track-99", song.videoId)
        assertTrue(song.isDirectFilePlayback)
        assertEquals("Blue in Green", song.title)
        assertEquals("Miles Davis, Bill Evans", song.artist)
        assertEquals("Kind of Blue", song.albumName)
        assertEquals("5:27", song.durationText)
        assertEquals("FLAC", song.localFormat)
        assertEquals(96_000, song.localSampleRateHz)
        assertEquals(24, song.localBitsPerSample)
        assertEquals(2, song.localChannels)
        assertEquals(42_000_000L, song.localFileSizeBytes)
        assertEquals(1959, song.localYear)
        assertEquals("Jazz, Modal Jazz", song.localGenre)
        assertEquals(1, song.localDiscNumber)
        assertEquals(3, song.trackNumber)
        assertEquals(JellyfinConfig.BROWSE_ID, song.playbackSourceId)
        assertTrue(song.localUri!!.endsWith("/Audio/track-99/stream?static=true&container=flac"))
        assertTrue(song.thumbnailUrl!!.contains("/Items/album-1/Images/Primary"))
    }

    @Test
    fun mapItemToSong_handlesMissingOptionalFields() {
        val item = JellyfinClient.AudioItem(id = "minimal-1")
        val song = JellyfinClient.mapItemToSong("http://192.168.1.5:8096", item)!!
        assertEquals("Untitled", song.title)
        assertEquals("Unknown Artist", song.artist)
        assertNull(song.durationText)
        assertNull(song.thumbnailUrl)
        assertEquals("http://192.168.1.5:8096/Audio/minimal-1/stream?static=true", song.localUri)
    }

    @Test
    fun mapItemToSong_skipsItemsWithoutId() {
        assertNull(JellyfinClient.mapItemToSong("https://jf.example.com", JellyfinClient.AudioItem(id = "")))
        assertNull(JellyfinClient.mapItemToSong("https://jf.example.com", JellyfinClient.AudioItem(id = null)))
    }

    @Test
    fun listAudioSongs_retriesTransient503OnSecondPageAndFailsFastOn401And403() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val baseUrl = server.url("").toString().trimEnd('/')
            val page1Items = (0 until 500).joinToString(",") { """{"Id":"p1-$it","Name":"Track $it"}""" }
            val page2Items = """{"Id":"p2-0","Name":"Final A"},{"Id":"p2-1","Name":"Final B"}"""

            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"Items":[$page1Items],"TotalRecordCount":502}"""))
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"Items":[$page2Items],"TotalRecordCount":502}"""))

            val result = JellyfinClient.listAudioSongs(baseUrl, "user-1", "tok-1", "dev-1").getOrThrow()
            assertEquals(502, result.size)
            assertEquals("Final B", result.last().title)
            assertEquals(3, server.requestCount)

            server.enqueue(MockResponse().setResponseCode(401))
            val expired = JellyfinClient.listAudioSongs(baseUrl, "user-1", "tok-1", "dev-1")
            assertTrue(expired.exceptionOrNull() is JellyfinClient.SessionExpiredException)
            assertEquals(4, server.requestCount)

            server.enqueue(MockResponse().setResponseCode(403))
            val denied = JellyfinClient.listAudioSongs(baseUrl, "user-1", "tok-1", "dev-1")
            assertTrue(denied.isFailure)
            assertEquals(5, server.requestCount)
        }
    }
}
