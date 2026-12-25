package com.music.bitchord

import com.music.bitchord.data.FavoriteLocalArtist
import com.music.bitchord.data.LocalGroups
import com.music.bitchord.data.parseFavoriteLocalArtists
import com.music.bitchord.data.serializeFavoriteLocalArtists
import com.music.bitchord.data.toggleFavoriteLocalArtistList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFavoriteArtistsTest {

    @Test
    fun roundTripPreservesOrderSpecialCharsAndThumbnails() {
        val artists = listOf(
            FavoriteLocalArtist(
                browseId = LocalGroups.artistPageId("local:all", "AC:DC & Friends"),
                title = "AC:DC & Friends",
                thumbnailUrl = "content://media/external/audio/albumart/42",
            ),
            FavoriteLocalArtist(
                browseId = LocalGroups.albumArtistPageId("local:all", "宇多田ヒカル"),
                title = "宇多田ヒカル",
                thumbnailUrl = null,
            ),
            FavoriteLocalArtist(
                browseId = LocalGroups.artistPageId("local:downloads", "Daft Punk"),
                title = "Daft Punk",
                thumbnailUrl = "file:///storage/emulated/0/cover.jpg",
            ),
        )

        val encoded = serializeFavoriteLocalArtists(artists)
        val decoded = parseFavoriteLocalArtists(encoded)

        assertEquals(artists, decoded)
    }

    @Test
    fun parseHandlesBlankCorruptAndInvalidEntriesGracefully() {
        assertTrue(parseFavoriteLocalArtists(null).isEmpty())
        assertTrue(parseFavoriteLocalArtists("").isEmpty())
        assertTrue(parseFavoriteLocalArtists("   ").isEmpty())
        assertTrue(parseFavoriteLocalArtists("{not-a-list").isEmpty())

        val validId = LocalGroups.artistPageId("local:all", "Radiohead")
        val albumId = LocalGroups.albumPageId("local:all", "OK Computer")
        val raw = serializeFavoriteLocalArtists(
            listOf(
                FavoriteLocalArtist(validId, "Radiohead", "content://art/1"),
                FavoriteLocalArtist(validId, "Radiohead Duplicate", null),
                FavoriteLocalArtist(albumId, "OK Computer", null),
                FavoriteLocalArtist("local:all", "Local Music", null),
                FavoriteLocalArtist(LocalGroups.artistPageId("local:all", "Blank"), "   ", null),
            ),
        )

        val parsed = parseFavoriteLocalArtists(raw)
        assertEquals(
            listOf(FavoriteLocalArtist(validId, "Radiohead", "content://art/1")),
            parsed,
        )
    }

    @Test
    fun toggleAddsNewestFirstRemovesExistingAndIgnoresNonArtists() {
        val first = FavoriteLocalArtist(
            browseId = LocalGroups.artistPageId("local:all", "Artist One"),
            title = "Artist One",
            thumbnailUrl = "content://art/1",
        )
        val second = FavoriteLocalArtist(
            browseId = LocalGroups.albumArtistPageId("local:all", "Artist Two"),
            title = "Artist Two",
            thumbnailUrl = null,
        )

        val afterFirst = toggleFavoriteLocalArtistList(emptyList(), first)
        assertEquals(listOf(first), afterFirst)

        val afterSecond = toggleFavoriteLocalArtistList(afterFirst, second)
        assertEquals(listOf(second, first), afterSecond)

        // Removing first keeps second intact
        val afterRemovingFirst = toggleFavoriteLocalArtistList(afterSecond, first)
        assertEquals(listOf(second), afterRemovingFirst)

        // Non-artist browse IDs and blank titles are ignored without copying
        val nonArtist = FavoriteLocalArtist(
            browseId = LocalGroups.albumPageId("local:all", "Some Album"),
            title = "Some Album",
        )
        assertSame(afterRemovingFirst, toggleFavoriteLocalArtistList(afterRemovingFirst, nonArtist))

        val blankTitle = FavoriteLocalArtist(
            browseId = LocalGroups.artistPageId("local:all", "No Title"),
            title = "   ",
        )
        assertSame(afterRemovingFirst, toggleFavoriteLocalArtistList(afterRemovingFirst, blankTitle))
    }
}
