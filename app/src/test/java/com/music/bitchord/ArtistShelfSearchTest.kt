package com.music.bitchord

import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.ui.screens.filterArtistShelfItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistShelfSearchTest {

    private val albums = listOf(
        ShelfItem(
            title = "Random Access Memories",
            subtitle = "2013",
            thumbnailUrl = null,
            videoId = null,
            browseId = "localgroup:local:all:album:ram",
        ),
        ShelfItem(
            title = "Discovery",
            subtitle = "2001",
            thumbnailUrl = null,
            videoId = null,
            browseId = "localgroup:local:all:album:discovery",
        ),
        ShelfItem(
            title = "Alive 2007 (Deluxe)",
            subtitle = "2007 • Live",
            thumbnailUrl = null,
            videoId = null,
            browseId = "localgroup:local:all:album:alive2007",
        ),
    )

    @Test
    fun blankOrWhitespaceQuery_returnsAllItemsUnchanged() {
        assertEquals(albums, filterArtistShelfItems(albums, ""))
        assertEquals(albums, filterArtistShelfItems(albums, "   "))
    }

    @Test
    fun queryMatchesTitleAndSubtitleCaseInsensitively() {
        val byTitle = filterArtistShelfItems(albums, "discov")
        assertEquals(listOf("Discovery"), byTitle.map { it.title })

        val byYear = filterArtistShelfItems(albums, "2013")
        assertEquals(listOf("Random Access Memories"), byYear.map { it.title })

        val byMultiWord = filterArtistShelfItems(albums, "alive deluxe")
        assertEquals(listOf("Alive 2007 (Deluxe)"), byMultiWord.map { it.title })
    }

    @Test
    fun nonMatchingQuery_returnsEmptyList() {
        assertTrue(filterArtistShelfItems(albums, "Homework").isEmpty())
    }
}
