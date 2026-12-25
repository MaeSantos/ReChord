package com.music.bitchord

import com.music.bitchord.data.FastAudioTagReader
import com.music.bitchord.data.LocalAlphabet
import com.music.bitchord.data.LocalGroup
import com.music.bitchord.data.normalizedReleaseDateKey
import com.music.bitchord.data.sortedForDetailPage
import com.music.bitchord.data.sortedForLibrary
import com.music.bitchord.data.sortedLocalGroups
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.LocalMusicSort
import com.music.bitchord.data.settings.SongSort
import com.music.bitchord.ui.app.applicableSongSortSpecs
import com.music.bitchord.ui.app.cacheFolderSortOptions
import com.music.bitchord.ui.app.filterApplicableLocalSorts
import com.music.bitchord.ui.screens.LocalFolderTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ReleaseDateSortTest {

    private val alphabet = LocalAlphabet(Locale.US, ignoreThe = false)

    private fun song(
        id: String,
        title: String = id,
        year: Int? = null,
        releaseDate: String? = null,
    ): Song = Song(
        videoId = id,
        title = title,
        artist = "Artist",
        thumbnailUrl = null,
        localYear = year,
        releaseDate = releaseDate,
    )

    @Test
    fun parseReleaseDate_handlesIsoTimestampsSlashesCompactAndFallbacks() {
        assertEquals("2024-05-17", FastAudioTagReader.parseReleaseDate("2024-05-17"))
        assertEquals("2024-05-17", FastAudioTagReader.parseReleaseDate("2024-05-17T07:00:00Z"))
        assertEquals("2024-05-07", FastAudioTagReader.parseReleaseDate("2024/5/7"))
        assertEquals("2024-05-07", FastAudioTagReader.parseReleaseDate("2024.05.07"))
        assertEquals("2024-05-17", FastAudioTagReader.parseReleaseDate("20240517"))
        assertEquals("2024-05", FastAudioTagReader.parseReleaseDate("2024-05"))
        assertEquals("2024", FastAudioTagReader.parseReleaseDate("2024"))
        // Invalid month/day falls back cleanly to 4-digit year.
        assertEquals("2024", FastAudioTagReader.parseReleaseDate("2024-13-45"))
        assertEquals("2024", FastAudioTagReader.parseReleaseDate("2024-00-00"))
        assertNull(FastAudioTagReader.parseReleaseDate("0000"))
        assertNull(FastAudioTagReader.parseReleaseDate("unknown"))
        assertNull(FastAudioTagReader.parseReleaseDate(null))
    }

    @Test
    fun resolveId3ReleaseDate_combinesTyerAndTdatDdmm() {
        assertEquals(
            "2024-05-17",
            FastAudioTagReader.resolveId3ReleaseDate(
                year = 2024,
                primaryDate = "2024",
                fallbackDate = null,
                tdatRaw = "1705",
            ),
        )
        assertEquals(
            "2024-08-03",
            FastAudioTagReader.resolveId3ReleaseDate(
                year = 2024,
                primaryDate = "2024-08-03",
                fallbackDate = "2023-01-01",
                tdatRaw = "1705",
            ),
        )
        assertEquals(
            "2024-09-10",
            FastAudioTagReader.resolveId3ReleaseDate(
                year = 2024,
                primaryDate = "2024",
                fallbackDate = "2024-09-10",
                tdatRaw = null,
            ),
        )
    }

    @Test
    fun parseVorbisReleaseDate_prefersFullDateOverYear() {
        val comments = mapOf(
            "YEAR" to "2024",
            "DATE" to "2024-11-02",
        )
        assertEquals("2024-11-02", FastAudioTagReader.parseVorbisReleaseDate(comments))
    }

    @Test
    fun normalizedReleaseDateKey_ordersSameYearChronologicallyAndUndatedLast() {
        val feb = song("feb", title = "Zeta", year = 2024, releaseDate = "2024-02-01")
        val nov = song("nov", title = "Alpha", year = 2024, releaseDate = "2024-11-15")
        val junMonth = song("jun", title = "Mid", year = 2024, releaseDate = "2024-06")
        val yearOnly = song("yr", title = "YearOnly", year = 2024, releaseDate = null)
        val older = song("old", title = "Older", year = 2023, releaseDate = "2023-12-31")
        val undated = song("none", title = "AAA Undated", year = null, releaseDate = null)

        assertEquals(20240201, feb.normalizedReleaseDateKey())
        assertEquals(20240600, junMonth.normalizedReleaseDateKey())
        assertEquals(20240000, yearOnly.normalizedReleaseDateKey())
        assertNull(undated.normalizedReleaseDateKey())

        val list = listOf(undated, feb, older, nov, yearOnly, junMonth)
        val desc = list.sortedForDetailPage(SongSort.YEAR_DESC, alphabet).map { it.videoId }
        assertEquals(listOf("nov", "jun", "feb", "yr", "old", "none"), desc)

        val asc = list.sortedForDetailPage(SongSort.YEAR_ASC, alphabet).map { it.videoId }
        assertEquals(listOf("old", "yr", "feb", "jun", "nov", "none"), asc)

        val libDesc = list.sortedForLibrary(LocalMusicSort.YEAR_DESC, alphabet).map { it.videoId }
        assertEquals(listOf("nov", "jun", "feb", "yr", "old", "none"), libDesc)
    }

    @Test
    fun sortedLocalGroups_usesFullReleaseDateForFoldersAndPlaylists() {
        val gEarly = LocalGroup(
            browseId = "folder:a",
            title = "Folder A",
            subtitle = "",
            thumbnailUrl = null,
            type = BrowseType.PLAYLIST,
            songs = listOf(song("s1", year = 2024, releaseDate = "2024-01-10")),
        )
        val gLate = LocalGroup(
            browseId = "folder:b",
            title = "Folder B",
            subtitle = "",
            thumbnailUrl = null,
            type = BrowseType.PLAYLIST,
            songs = listOf(song("s2", year = 2024, releaseDate = "2024-10-22")),
        )
        val gUndated = LocalGroup(
            browseId = "folder:c",
            title = "AAA Undated",
            subtitle = "",
            thumbnailUrl = null,
            type = BrowseType.PLAYLIST,
            songs = listOf(song("s3")),
        )

        val desc = listOf(gUndated, gEarly, gLate).sortedLocalGroups(LocalMusicSort.YEAR_DESC, alphabet)
        assertEquals(listOf("folder:b", "folder:a", "folder:c"), desc.map { it.browseId })

        val asc = listOf(gUndated, gLate, gEarly).sortedLocalGroups(LocalMusicSort.YEAR_ASC, alphabet)
        assertEquals(listOf("folder:a", "folder:b", "folder:c"), asc.map { it.browseId })
    }

    @Test
    fun foldersPlaylistsAndDownloadsOfferReleaseDateSort() {
        assertTrue(LocalMusicSort.YEAR_DESC in LocalFolderTab.FOLDERS.sortOptions)
        assertTrue(LocalMusicSort.YEAR_ASC in LocalFolderTab.FOLDERS.sortOptions)
        assertTrue(LocalMusicSort.YEAR_DESC in LocalFolderTab.PLAYLISTS.sortOptions)
        assertTrue(LocalMusicSort.YEAR_ASC in LocalFolderTab.PLAYLISTS.sortOptions)
        assertTrue(LocalMusicSort.YEAR_DESC in cacheFolderSortOptions(LocalFolderTab.SONGS))
        assertTrue(LocalMusicSort.YEAR_DESC in cacheFolderSortOptions(LocalFolderTab.ALBUMS))
        assertTrue(LocalMusicSort.YEAR_DESC in cacheFolderSortOptions(LocalFolderTab.ARTISTS))

        val dateOnlySong = song("d1", year = null, releaseDate = "2024-04-12")
        val specs = applicableSongSortSpecs(listOf(dateOnlySong), browseId = "VLtest")
        assertTrue(specs.any { it.desc == SongSort.YEAR_DESC })

        val filtered = filterApplicableLocalSorts(
            tab = LocalFolderTab.FOLDERS,
            sorts = LocalFolderTab.FOLDERS.sortOptions,
            songs = listOf(dateOnlySong),
        )
        assertTrue(LocalMusicSort.YEAR_DESC in filtered)
    }
}
