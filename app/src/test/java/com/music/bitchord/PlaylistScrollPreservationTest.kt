package com.music.bitchord

import androidx.compose.foundation.lazy.grid.LazyGridState
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.data.settings.SongSort
import com.music.bitchord.ui.screens.shouldResetScrollOnCriteriaChange
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistScrollPreservationTest {

    @Test
    fun shouldResetScrollOnCriteriaChange_falseOnBackReEntryTrueOnRealChange() {
        // Re-entering LibraryGridPage on Back with unchanged query & sort must NOT reset scroll.
        assertFalse(shouldResetScrollOnCriteriaChange("" to LibrarySort.DEFAULT, "" to LibrarySort.DEFAULT))
        assertFalse(shouldResetScrollOnCriteriaChange("jazz" to LibrarySort.TITLE_ASC, "jazz" to LibrarySort.TITLE_ASC))

        // Active query or sort change MUST reset scroll to top.
        assertTrue(shouldResetScrollOnCriteriaChange("" to LibrarySort.DEFAULT, "j" to LibrarySort.DEFAULT))
        assertTrue(shouldResetScrollOnCriteriaChange("" to LibrarySort.DEFAULT, "" to LibrarySort.TITLE_ASC))

        // Sibling ArtistShelfGridPage (query, SongSort) and ArtistAllSongsPage (query).
        assertFalse(shouldResetScrollOnCriteriaChange("" to SongSort.DEFAULT, "" to SongSort.DEFAULT))
        assertTrue(shouldResetScrollOnCriteriaChange("" to SongSort.DEFAULT, "" to SongSort.YEAR_DESC))
        assertFalse(shouldResetScrollOnCriteriaChange("live", "live"))
        assertTrue(shouldResetScrollOnCriteriaChange("live", "live 2024"))
    }

    @Test
    fun perShelfGridStateMap_preservesSameShelfAndIsolatesDifferentShelves() {
        val map = mutableMapOf<String, LazyGridState>()
        fun gridStateFor(title: String?): LazyGridState {
            val key = title?.trim().orEmpty()
            return map.getOrPut(key) { LazyGridState() }
        }

        val playlistsFirst = gridStateFor("Playlists")
        val playlistsOnBack = gridStateFor(" Playlists ")
        val albums = gridStateFor("Albums")

        assertSame(playlistsFirst, playlistsOnBack)
        assertNotSame(playlistsFirst, albums)
    }
}
