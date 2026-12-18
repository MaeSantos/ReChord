package com.music.bitchord.ui.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.LocalGroups
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.LibrarySort
import com.music.bitchord.data.settings.LibraryViewType
import com.music.bitchord.data.settings.LocalMusicLayout
import com.music.bitchord.data.settings.LocalMusicScanMode
import com.music.bitchord.data.settings.LocalMusicSort
import com.music.bitchord.data.settings.LocalMusicViewPrefs
import com.music.bitchord.data.settings.SongSort
import com.music.bitchord.ui.MainViewModel
import com.music.bitchord.ui.components.optimizedHazeEffect
import com.music.bitchord.ui.icons.BitChordIcons
import com.music.bitchord.ui.screens.LocalFolderState
import com.music.bitchord.ui.screens.LocalFolderTab
import com.music.bitchord.ui.screens.LocalMusicDialogRequests
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials

@Composable
internal fun FrostedLibrarySortMenu(
    hazeState: HazeState,
    selected: LibrarySort,
    onSelect: (LibrarySort, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(hazeState = hazeState, onDismiss = onDismiss) {
        FrostedMenuRow(
            label = stringResource(R.string.sort_default),
            checked = selected == LibrarySort.DEFAULT,
            onClick = { onSelect(LibrarySort.DEFAULT, true) },
        )
        val titleActive = selected == LibrarySort.TITLE_ASC || selected == LibrarySort.TITLE_DESC
        FrostedSortRow(
            label = stringResource(R.string.sort_title),
            active = titleActive,
            ascending = selected != LibrarySort.TITLE_DESC,
            onClick = {
                val next = if (selected == LibrarySort.TITLE_ASC) LibrarySort.TITLE_DESC else LibrarySort.TITLE_ASC
                onSelect(next, false)
            },
        )
    }
}

/**
 * The track-list sort menu, styled after the account switcher: a full-screen
 * scrim to catch the dismissal tap, and the options on a frosted panel that
 * blurs the page behind it. Composed here in the main hierarchy rather than
 * as a popup window — which is exactly what lets the haze see the content it
 * is blurring.
 */
@Composable
internal fun FrostedSortMenu(
    hazeState: HazeState,
    selected: SongSort,
    isLocalRelease: Boolean,
    isAlbum: Boolean,
    isLocalArtist: Boolean = false,
    isLocalAlbumArtist: Boolean = false,
    isLocalArtistAlbumsShelf: Boolean = false,
    isCacheRelease: Boolean = false,
    offerTrackNumber: Boolean,
    onSelect: (SongSort, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val baseSpecs = when {
        isLocalArtistAlbumsShelf -> LOCAL_ARTIST_ALBUMS_SORT_SPECS
        isCacheRelease -> CACHE_DETAIL_SORT_SPECS
        isLocalAlbumArtist -> LOCAL_ALBUM_ARTIST_SORT_SPECS
        isLocalArtist -> LOCAL_ARTIST_SORT_SPECS
        isLocalRelease && isAlbum -> LOCAL_ALBUM_SORT_SPECS
        isLocalRelease -> LOCAL_PLAYLIST_SORT_SPECS
        isAlbum -> ONLINE_ALBUM_SORT_SPECS
        else -> ONLINE_PLAYLIST_SORT_SPECS
    }
    // Preserve visibility of any previously saved sort option that is outside this page's default set.
    val extraSpec = if (isLocalArtistAlbumsShelf) null else ALL_SONG_SORT_SPECS.firstOrNull { spec ->
        (selected == spec.asc || selected == spec.desc) && spec !in baseSpecs
    }
    val specs = if (extraSpec != null) baseSpecs + extraSpec else baseSpecs
    FrostedMenuPanel(hazeState = hazeState, onDismiss = onDismiss) {
        FrostedMenuRow(
            label = stringResource(R.string.sort_default),
            checked = selected == SongSort.DEFAULT,
            onClick = { onSelect(SongSort.DEFAULT, true) },
        )
        if (offerTrackNumber) {
            val trackActive = selected == SongSort.TRACK_NUMBER || selected == SongSort.TRACK_NUMBER_DESC
            val trackAsc = if (trackActive) selected == SongSort.TRACK_NUMBER else true
            FrostedSortRow(
                label = stringResource(R.string.sort_track_number),
                active = trackActive,
                ascending = trackAsc,
                onClick = {
                    val next = if (!trackActive) {
                        SongSort.TRACK_NUMBER
                    } else if (trackAsc) {
                        SongSort.TRACK_NUMBER_DESC
                    } else {
                        SongSort.TRACK_NUMBER
                    }
                    onSelect(next, false)
                },
            )
        }
        specs.forEach { row ->
            val isActive = selected == row.asc || selected == row.desc
            val isAsc = if (isActive) selected == row.asc else row.defaultOption == row.asc
            FrostedSortRow(
                label = stringResource(row.labelRes),
                active = isActive,
                ascending = isAsc,
                onClick = {
                    val next = if (!isActive) {
                        row.defaultOption
                    } else if (isAsc) {
                        row.desc
                    } else {
                        row.asc
                    }
                    onSelect(next, false)
                },
            )
        }
    }
}

/**
 * A device folder's menu, off the same button: list or grid for its tabs, then
 * its sort orders — the Files app's arrangement, view first and order under it.
 */
@Composable
internal fun FolderMenuOverlay(
    menuFolder: String,
    hazeState: HazeState,
    viewType: LibraryViewType,
    folderSort: LocalMusicSort,
    folderState: LocalFolderState?,
    localMusicScanMode: LocalMusicScanMode,
    viewModel: MainViewModel,
    onOpenFolderPicker: () -> Unit,
    onOpenClearConfirm: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onImportPlaylist: () -> Unit,
    onSortApplied: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val localMusicLayout by AppSettings.localMusicLayout.collectAsStateWithLifecycle()
    BackHandler { onDismiss() }
    val downloadsFolder = menuFolder == "local:downloads"
    val isLocalRoot = menuFolder == "local:all"
    val isHub = isLocalRoot && localMusicLayout == LocalMusicLayout.HUB
    val catTab = LocalFolderTab.fromCategoryBrowseId(menuFolder)
    val tab = catTab ?: folderState?.tab ?: LocalFolderTab.SONGS
    val isConfiguredLocal = isLocalRoot && localMusicScanMode != LocalMusicScanMode.NOT_CONFIGURED
    val canFilterHiRes = !isHub && folderState != null &&
        tab != LocalFolderTab.HI_RES && tab != LocalFolderTab.PLAYLISTS &&
        (isLocalRoot || catTab != null || LocalGroups.folderOf(menuFolder) == "local:all")
    val isCacheFolder = menuFolder == com.music.bitchord.ui.screens.CACHE_FOLDER_BROWSE_ID
    val activeSorts = when {
        isHub -> emptyList()
        isCacheFolder -> cacheFolderSortOptions(tab)
        else -> tab.sortOptions
    }
    FrostedFolderMenu(
        hazeState = hazeState,
        sort = folderState?.sortFor(tab, folderSort) ?: folderSort,
        sorts = activeSorts,
        hiResOnly = folderState?.hiResOnly == true,
        onToggleHiResOnly = if (canFilterHiRes) ({
            val next = !folderState.hiResOnly
            folderState.hiResOnly = next
            LocalMusicViewPrefs.setHiResOnly(context, menuFolder, next)
            onDismiss()
        }) else null,
        onCustomizeCategories = if (isLocalRoot) ({
            onDismiss()
            LocalMusicDialogRequests.customizeHubCategories.value = true
        }) else null,
        onCreatePlaylist = if (catTab == LocalFolderTab.PLAYLISTS || (isLocalRoot && !isHub && tab == LocalFolderTab.PLAYLISTS)) ({
            onDismiss()
            onCreatePlaylist()
        }) else null,
        onImportPlaylist = if (catTab == LocalFolderTab.PLAYLISTS || (isLocalRoot && !isHub && tab == LocalFolderTab.PLAYLISTS)) ({
            onDismiss()
            onImportPlaylist()
        }) else null,
        onRefresh = if (isConfiguredLocal) ({
            onDismiss()
            viewModel.refreshLocalLibrary()
        }) else null,
        onFullRescan = if (isConfiguredLocal) ({
            onDismiss()
            viewModel.forceFullLocalRescan()
        }) else null,
        onManageFolders = if (isLocalRoot || catTab == LocalFolderTab.FOLDERS) ({
            onDismiss()
            onOpenFolderPicker()
        }) else null,
        onClearLibrary = if (isConfiguredLocal) ({
            onDismiss()
            onOpenClearConfirm()
        }) else null,
        viewType = viewType,
        onSort = { option ->
            if (folderState != null) {
                folderState.groupSorts = folderState.groupSorts + (tab to option)
                folderState.savedScrollByTab = folderState.savedScrollByTab - tab
                LocalMusicViewPrefs.setTabSort(context, menuFolder, tab.name, option)
            } else if (downloadsFolder) AppSettings.setDownloadedMusicSort(option)
            else AppSettings.setLocalMusicSort(option)
            onSortApplied()
        },
        isHubLayout = isHub,
        onToggleLocalLayout = if (isLocalRoot) ({
            AppSettings.setLocalMusicLayout(
                if (isHub) LocalMusicLayout.TABS else LocalMusicLayout.HUB,
            )
            onDismiss()
        }) else null,
        onToggleViewType = if (isHub) null else ({
            val next = if (viewType == LibraryViewType.GRID) LibraryViewType.LIST else LibraryViewType.GRID
            if (folderState != null) {
                folderState.viewTypes = folderState.viewTypes + (tab to next)
                LocalMusicViewPrefs.setTabViewType(context, menuFolder, tab.name, next)
            } else if (downloadsFolder) AppSettings.setDownloadedMusicViewType(next)
            else AppSettings.setLocalMusicViewType(next)
            onDismiss()
        }),
        onDismiss = onDismiss,
    )
}

@Composable
private fun FrostedFolderMenu(
    hazeState: HazeState,
    sort: LocalMusicSort,
    viewType: LibraryViewType,
    sorts: List<LocalMusicSort>,
    hiResOnly: Boolean = false,
    onToggleHiResOnly: (() -> Unit)? = null,
    onCustomizeCategories: (() -> Unit)? = null,
    onCreatePlaylist: (() -> Unit)? = null,
    onImportPlaylist: (() -> Unit)? = null,
    onRefresh: (() -> Unit)?,
    onFullRescan: (() -> Unit)? = null,
    onManageFolders: (() -> Unit)? = null,
    onClearLibrary: (() -> Unit)? = null,
    onSort: (LocalMusicSort) -> Unit,
    isHubLayout: Boolean = false,
    onToggleLocalLayout: (() -> Unit)? = null,
    onToggleViewType: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    FrostedMenuPanel(hazeState = hazeState, onDismiss = onDismiss) {
        val grid = viewType == LibraryViewType.GRID
        val hasViewSection = onToggleLocalLayout != null || onToggleViewType != null || onToggleHiResOnly != null
        val hasSortSection = sorts.isNotEmpty()
        val hasActionsSection = onCustomizeCategories != null || onCreatePlaylist != null || onImportPlaylist != null ||
            onRefresh != null || onFullRescan != null || onManageFolders != null || onClearLibrary != null
        onToggleLocalLayout?.let { toggleLayout ->
            FrostedMenuRow(
                label = stringResource(if (isHubLayout) R.string.local_switch_to_tabs else R.string.local_switch_to_hub),
                checked = false,
                onClick = toggleLayout,
                icon = if (isHubLayout) BitChordIcons.ListView else BitChordIcons.GridView,
            )
        }
        onToggleViewType?.let { toggleView ->
            FrostedMenuRow(
                label = stringResource(if (grid) R.string.switch_to_list_view else R.string.switch_to_grid_view),
                checked = false,
                onClick = toggleView,
                icon = if (grid) BitChordIcons.ListView else BitChordIcons.GridView,
            )
        }
        onToggleHiResOnly?.let { toggleHiRes ->
            FrostedMenuRow(
                label = stringResource(R.string.local_filter_hi_res_only),
                checked = hiResOnly,
                onClick = toggleHiRes,
            )
        }
        if (hasViewSection && hasSortSection) {
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
        compactLocalSortRows(sorts).forEach { row ->
            val isActive = sort == row.asc || sort == row.desc
            val isAsc = if (isActive) sort == row.asc else row.defaultOption == row.asc
            FrostedSortRow(
                label = stringResource(row.labelRes),
                active = isActive,
                ascending = isAsc,
                onClick = {
                    val next = if (!isActive) {
                        row.defaultOption
                    } else if (isAsc) {
                        row.desc
                    } else {
                        row.asc
                    }
                    onSort(next)
                },
            )
        }
        if (hasActionsSection) {
            if (hasViewSection || hasSortSection) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
            onCustomizeCategories?.let { customize ->
                FrostedMenuRow(
                    label = stringResource(R.string.local_customize_categories),
                    checked = false,
                    onClick = customize,
                )
            }
            onCreatePlaylist?.let { create ->
                FrostedMenuRow(
                    label = stringResource(R.string.new_playlist),
                    checked = false,
                    onClick = create,
                )
            }
            onImportPlaylist?.let { importFile ->
                FrostedMenuRow(
                    label = stringResource(R.string.import_playlist),
                    checked = false,
                    onClick = importFile,
                )
            }
            onRefresh?.let { refresh ->
                FrostedMenuRow(
                    label = stringResource(R.string.local_refresh_index),
                    checked = false,
                    onClick = refresh,
                )
            }
            onFullRescan?.let { rescan ->
                FrostedMenuRow(
                    label = stringResource(R.string.local_full_rescan),
                    checked = false,
                    onClick = rescan,
                )
            }
            onManageFolders?.let { manage ->
                FrostedMenuRow(
                    label = stringResource(R.string.local_manage_folders),
                    checked = false,
                    onClick = manage,
                )
            }
            onClearLibrary?.let { clear ->
                FrostedMenuRow(
                    label = stringResource(R.string.local_clear_library),
                    checked = false,
                    onClick = clear,
                )
            }
        }
    }
}

/** The scrim and frosted panel both top-bar menus are drawn on. */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
private fun FrostedMenuPanel(
    hazeState: HazeState,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val shape = MaterialTheme.shapes.extraLarge
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = .48f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.TopEnd,
    ) {
        Surface(
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shape = shape,
            modifier = Modifier
                .windowInsetsPadding(
                    WindowInsets.statusBars.union(WindowInsets.navigationBars).union(WindowInsets.displayCutout),
                )
                .padding(top = 56.dp, end = 20.dp, bottom = 12.dp)
                .width(IntrinsicSize.Max)
                .widthIn(max = 280.dp)
                .clip(shape)
                .then(
                    if (reduceDynamicBlur) {
                        Modifier.background(MaterialTheme.colorScheme.surface)
                    } else {
                        Modifier.optimizedHazeEffect(
                            state = hazeState,
                            style = HazeMaterials.thin(MaterialTheme.colorScheme.surface),
                        )
                    },
                )
                .clickable(onClick = {}),
        ) {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                content = content,
            )
        }
    }
}

private data class CompactLocalSortSpec(
    val labelRes: Int,
    val asc: LocalMusicSort,
    val desc: LocalMusicSort,
    val defaultOption: LocalMusicSort,
)

private data class CompactSongSortSpec(
    val labelRes: Int,
    val asc: SongSort,
    val desc: SongSort,
    val defaultOption: SongSort,
)

private val SONG_SORT_TITLE = CompactSongSortSpec(R.string.sort_title, SongSort.TITLE_ASC, SongSort.TITLE_DESC, SongSort.TITLE_ASC)
private val SONG_SORT_ARTIST = CompactSongSortSpec(R.string.sort_artist, SongSort.ARTIST_ASC, SongSort.ARTIST_DESC, SongSort.ARTIST_ASC)
private val SONG_SORT_ALBUM = CompactSongSortSpec(R.string.sort_album, SongSort.ALBUM_ASC, SongSort.ALBUM_DESC, SongSort.ALBUM_ASC)
private val SONG_SORT_GENRE = CompactSongSortSpec(R.string.sort_genre, SongSort.GENRE_ASC, SongSort.GENRE_DESC, SongSort.GENRE_ASC)
private val SONG_SORT_YEAR = CompactSongSortSpec(R.string.sort_year, SongSort.YEAR_ASC, SongSort.YEAR_DESC, SongSort.YEAR_DESC)
private val SONG_SORT_DATE_ADDED = CompactSongSortSpec(R.string.sort_date_added_toggle, SongSort.DATE_ADDED_ASC, SongSort.DATE_ADDED_DESC, SongSort.DATE_ADDED_DESC)
private val SONG_SORT_DATE_MODIFIED = CompactSongSortSpec(R.string.sort_date_modified_toggle, SongSort.DATE_MODIFIED_ASC, SongSort.DATE_MODIFIED_DESC, SongSort.DATE_MODIFIED_DESC)
private val SONG_SORT_DURATION = CompactSongSortSpec(R.string.sort_duration, SongSort.DURATION_ASC, SongSort.DURATION_DESC, SongSort.DURATION_DESC)
private val SONG_SORT_FILENAME = CompactSongSortSpec(R.string.sort_filename, SongSort.FILENAME_ASC, SongSort.FILENAME_DESC, SongSort.FILENAME_ASC)
private val SONG_SORT_FOLDER_PATH = CompactSongSortSpec(R.string.sort_folder_path, SongSort.FOLDER_PATH_ASC, SongSort.FOLDER_PATH_DESC, SongSort.FOLDER_PATH_ASC)
private val SONG_SORT_FILE_SIZE = CompactSongSortSpec(R.string.sort_file_size, SongSort.FILE_SIZE_ASC, SongSort.FILE_SIZE_DESC, SongSort.FILE_SIZE_DESC)
private val SONG_SORT_SAMPLE_RATE = CompactSongSortSpec(R.string.sort_sample_rate_label, SongSort.SAMPLE_RATE_ASC, SongSort.SAMPLE_RATE_DESC, SongSort.SAMPLE_RATE_DESC)

private val ALL_SONG_SORT_SPECS = listOf(
    SONG_SORT_TITLE,
    SONG_SORT_ARTIST,
    SONG_SORT_ALBUM,
    SONG_SORT_GENRE,
    SONG_SORT_YEAR,
    SONG_SORT_DATE_ADDED,
    SONG_SORT_DATE_MODIFIED,
    SONG_SORT_DURATION,
    SONG_SORT_FILENAME,
    SONG_SORT_FOLDER_PATH,
    SONG_SORT_FILE_SIZE,
    SONG_SORT_SAMPLE_RATE,
)
private val LOCAL_ARTIST_ALBUMS_SORT_SPECS = listOf(
    SONG_SORT_TITLE,
    SONG_SORT_YEAR,
    SONG_SORT_DATE_ADDED,
    SONG_SORT_DATE_MODIFIED,
)
private val LOCAL_ARTIST_SORT_SPECS = listOf(
    SONG_SORT_TITLE,
    SONG_SORT_ALBUM,
    SONG_SORT_GENRE,
    SONG_SORT_YEAR,
    SONG_SORT_DATE_ADDED,
    SONG_SORT_DATE_MODIFIED,
    SONG_SORT_DURATION,
    SONG_SORT_FILENAME,
    SONG_SORT_FOLDER_PATH,
    SONG_SORT_FILE_SIZE,
    SONG_SORT_SAMPLE_RATE,
)
private val LOCAL_ALBUM_ARTIST_SORT_SPECS = listOf(
    SONG_SORT_TITLE,
    SONG_SORT_ARTIST,
    SONG_SORT_ALBUM,
    SONG_SORT_GENRE,
    SONG_SORT_YEAR,
    SONG_SORT_DATE_ADDED,
    SONG_SORT_DATE_MODIFIED,
    SONG_SORT_DURATION,
    SONG_SORT_FILENAME,
    SONG_SORT_FOLDER_PATH,
    SONG_SORT_FILE_SIZE,
    SONG_SORT_SAMPLE_RATE,
)
private val LOCAL_ALBUM_SORT_SPECS = listOf(
    SONG_SORT_TITLE,
    SONG_SORT_ARTIST,
    SONG_SORT_GENRE,
    SONG_SORT_YEAR,
    SONG_SORT_DATE_ADDED,
    SONG_SORT_DATE_MODIFIED,
    SONG_SORT_DURATION,
    SONG_SORT_FILENAME,
    SONG_SORT_FILE_SIZE,
    SONG_SORT_SAMPLE_RATE,
)
private val CACHE_DETAIL_SORT_SPECS = listOf(
    SONG_SORT_TITLE,
    SONG_SORT_ARTIST,
    SONG_SORT_ALBUM,
    SONG_SORT_DATE_ADDED,
    SONG_SORT_DURATION,
    SONG_SORT_SAMPLE_RATE,
)

internal fun cacheFolderSortOptions(tab: LocalFolderTab): List<LocalMusicSort> = when (tab) {
    LocalFolderTab.SONGS -> listOf(
        LocalMusicSort.TITLE_ASC,
        LocalMusicSort.TITLE_DESC,
        LocalMusicSort.ARTIST_ASC,
        LocalMusicSort.ARTIST_DESC,
        LocalMusicSort.ALBUM_ASC,
        LocalMusicSort.ALBUM_DESC,
        LocalMusicSort.DATE_ADDED,
        LocalMusicSort.DATE_ADDED_OLDEST,
        LocalMusicSort.DURATION_DESC,
        LocalMusicSort.DURATION_ASC,
        LocalMusicSort.SAMPLE_RATE_DESC,
        LocalMusicSort.SAMPLE_RATE_ASC,
    )
    LocalFolderTab.ALBUMS -> listOf(
        LocalMusicSort.TITLE_ASC,
        LocalMusicSort.TITLE_DESC,
        LocalMusicSort.ARTIST_ASC,
        LocalMusicSort.ARTIST_DESC,
        LocalMusicSort.DATE_ADDED,
        LocalMusicSort.DATE_ADDED_OLDEST,
        LocalMusicSort.TRACK_COUNT_DESC,
        LocalMusicSort.TRACK_COUNT_ASC,
    )
    else -> listOf(
        LocalMusicSort.TITLE_ASC,
        LocalMusicSort.TITLE_DESC,
        LocalMusicSort.DATE_ADDED,
        LocalMusicSort.DATE_ADDED_OLDEST,
        LocalMusicSort.TRACK_COUNT_DESC,
        LocalMusicSort.TRACK_COUNT_ASC,
    )
}
private val LOCAL_PLAYLIST_SORT_SPECS = listOf(
    SONG_SORT_TITLE,
    SONG_SORT_ARTIST,
    SONG_SORT_ALBUM,
    SONG_SORT_GENRE,
    SONG_SORT_YEAR,
    SONG_SORT_DATE_ADDED,
    SONG_SORT_DATE_MODIFIED,
    SONG_SORT_DURATION,
    SONG_SORT_FILENAME,
    SONG_SORT_FOLDER_PATH,
    SONG_SORT_FILE_SIZE,
    SONG_SORT_SAMPLE_RATE,
)
private val ONLINE_ALBUM_SORT_SPECS = listOf(
    SONG_SORT_TITLE,
    SONG_SORT_DURATION,
)
private val ONLINE_PLAYLIST_SORT_SPECS = listOf(
    SONG_SORT_TITLE,
    SONG_SORT_ARTIST,
    SONG_SORT_ALBUM,
    SONG_SORT_DATE_ADDED,
    SONG_SORT_DURATION,
)

private val LOCAL_SORT_SPECS = listOf(
    CompactLocalSortSpec(R.string.sort_title, LocalMusicSort.TITLE_ASC, LocalMusicSort.TITLE_DESC, LocalMusicSort.TITLE_ASC),
    CompactLocalSortSpec(R.string.sort_artist, LocalMusicSort.ARTIST_ASC, LocalMusicSort.ARTIST_DESC, LocalMusicSort.ARTIST_ASC),
    CompactLocalSortSpec(R.string.sort_album, LocalMusicSort.ALBUM_ASC, LocalMusicSort.ALBUM_DESC, LocalMusicSort.ALBUM_ASC),
    CompactLocalSortSpec(R.string.sort_genre, LocalMusicSort.GENRE_ASC, LocalMusicSort.GENRE_DESC, LocalMusicSort.GENRE_ASC),
    CompactLocalSortSpec(R.string.sort_year, LocalMusicSort.YEAR_ASC, LocalMusicSort.YEAR_DESC, LocalMusicSort.YEAR_DESC),
    CompactLocalSortSpec(R.string.sort_date_added_toggle, LocalMusicSort.DATE_ADDED_OLDEST, LocalMusicSort.DATE_ADDED, LocalMusicSort.DATE_ADDED),
    CompactLocalSortSpec(R.string.sort_date_modified_toggle, LocalMusicSort.DATE_MODIFIED_OLDEST, LocalMusicSort.DATE_MODIFIED, LocalMusicSort.DATE_MODIFIED),
    CompactLocalSortSpec(R.string.sort_duration, LocalMusicSort.DURATION_ASC, LocalMusicSort.DURATION_DESC, LocalMusicSort.DURATION_DESC),
    CompactLocalSortSpec(R.string.sort_filename, LocalMusicSort.FILENAME_ASC, LocalMusicSort.FILENAME_DESC, LocalMusicSort.FILENAME_ASC),
    CompactLocalSortSpec(R.string.sort_folder_path, LocalMusicSort.FOLDER_PATH_ASC, LocalMusicSort.FOLDER_PATH_DESC, LocalMusicSort.FOLDER_PATH_ASC),
    CompactLocalSortSpec(R.string.sort_file_size, LocalMusicSort.FILE_SIZE_ASC, LocalMusicSort.FILE_SIZE_DESC, LocalMusicSort.FILE_SIZE_DESC),
    CompactLocalSortSpec(R.string.sort_sample_rate_label, LocalMusicSort.SAMPLE_RATE_ASC, LocalMusicSort.SAMPLE_RATE_DESC, LocalMusicSort.SAMPLE_RATE_DESC),
    CompactLocalSortSpec(R.string.sort_track_number, LocalMusicSort.TRACK_NUMBER_ASC, LocalMusicSort.TRACK_NUMBER_DESC, LocalMusicSort.TRACK_NUMBER_ASC),
    CompactLocalSortSpec(R.string.sort_track_count, LocalMusicSort.TRACK_COUNT_ASC, LocalMusicSort.TRACK_COUNT_DESC, LocalMusicSort.TRACK_COUNT_DESC),
)

/** Collapses ascending/descending [LocalMusicSort] pairs into one compact row per field. */
private fun compactLocalSortRows(sorts: List<LocalMusicSort>): List<CompactLocalSortSpec> {
    if (sorts.isEmpty()) return emptyList()
    val seen = LinkedHashSet<CompactLocalSortSpec>()
    for (option in sorts) {
        val spec = LOCAL_SORT_SPECS.firstOrNull { option == it.asc || option == it.desc }
        if (spec != null) seen += spec
    }
    return seen.toList()
}

/** One compact toggleable sort row: field label plus an animated up/down arrow when active. */
@Composable
private fun FrostedSortRow(
    label: String,
    active: Boolean,
    ascending: Boolean,
    onClick: () -> Unit,
) {
    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val arrowRotation by animateFloatAsState(
        targetValue = if (ascending) 180f else 0f,
        animationSpec = tween<Float>(durationMillis = if (reduceAnimation) 0 else 200),
        label = "sortDirectionArrow",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .semantics { selected = active }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        // Always reserve the arrow slot so activating the widest row never shifts the panel width.
        Spacer(Modifier.width(16.dp))
        Icon(
            Icons.Rounded.ArrowDownward,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .size(20.dp)
                .alpha(if (active) 1f else 0f)
                .rotate(arrowRotation),
        )
    }
}

/** One option on a frosted menu: its label, and a tick or [icon] at the end. */
@Composable
private fun FrostedMenuRow(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        if (checked) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        } else if (icon != null) {
            Spacer(Modifier.width(16.dp))
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
