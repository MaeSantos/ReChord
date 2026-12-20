package com.music.bitchord.ui.viewmodel

import android.app.Application
import com.music.bitchord.data.LikedOrderStore
import com.music.bitchord.data.PlaylistMembershipIndex
import com.music.bitchord.data.PlaylistMutationCoordinator
import com.music.bitchord.data.PlaylistSnapshotCache
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.DetailPage
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.UiState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.playlist.dedupeSongsByVideoId
import com.music.bitchord.data.playlist.playlistEntryKey
import com.music.bitchord.data.model.hasYouTubeIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns playlist management operations (rename, reorder, custom Liked Music
 * ordering, delete, and ownership checks) for [com.music.bitchord.ui.MainViewModel].
 */
internal class PlaylistManagementViewModelDelegate(
    private val app: Application,
    private val scope: CoroutineScope,
    private val signedIn: StateFlow<Boolean>,
    private val libraryState: MutableStateFlow<UiState<LibraryPage>>,
    private val detailStack: MutableStateFlow<List<DetailPage>>,
    private val playlistsState: MutableStateFlow<List<UserPlaylist>>,
    private val playlistOwnedState: MutableStateFlow<Map<String, Boolean>>,
    private val playlistCacheListener: () -> String?,
    private val requireSignIn: () -> Boolean,
    private val markLibraryStale: () -> Unit,
    private val setPlaylistTitle: (UserPlaylist, String) -> Unit,
    private val editPlaylistShelf: ((List<ShelfItem>) -> List<ShelfItem>) -> Unit,
    private val showPlaylistEditFailure: () -> Unit,
    private val onDetailStackShrunk: (Int) -> Unit,
) {
    /** Guards against a second lookup while the first is still out. */
    private val ownershipInFlight = mutableSetOf<String>()

    fun clearOwnershipInFlight() {
        ownershipInFlight.clear()
    }

    /**
     * Renames a playlist, and says so everywhere it is named — see
     * [setPlaylistTitle]. Renaming is nearly always done from the playlist's
     * own page or its card, so there is always something on screen still
     * showing the old name.
     */
    fun renamePlaylist(playlist: UserPlaylist, title: String) {
        if (!requireSignIn()) return
        val name = title.trim()
        if (name.isBlank() || name == playlist.title) return
        scope.launch {
            YtMusicRepository.renamePlaylist(playlist.playlistId, name).fold(
                onSuccess = {
                    setPlaylistTitle(playlist, name)
                    playlistCacheListener()?.let { listener ->
                        PlaylistSnapshotCache.updateMetadata(
                            app, listener, playlist.browseId, title = name,
                        )
                    }
                    markLibraryStale()
                },
                onFailure = { showPlaylistEditFailure() },
            )
        }
    }

    fun applyLikedOrderIfNeeded(
        browseId: String,
        listener: String?,
        songs: List<Song>,
    ): List<Song> {
        if (browseId != YtMusicRepository.LIKED_MUSIC || listener == null) return songs
        return LikedOrderStore.apply(app, listener, songs)
    }

    fun hasCustomLikedOrder(): Boolean {
        val listener = playlistCacheListener() ?: return false
        return LikedOrderStore.hasCustomOrder(app, listener)
    }

    /**
     * Loads the playlist's entries for the reorder screen, cache-first so cached
     * playlists open immediately while a non-blocking background sync checks for
     * upstream YouTube Music changes.
     */
    fun loadPlaylistEntries(playlist: UserPlaylist, onResult: (Result<List<Song>>) -> Unit) {
        if (!requireSignIn()) return onResult(Result.failure(IllegalStateException("signed out")))
        scope.launch {
            val listener = playlistCacheListener()
            val isLiked = playlist.browseId == YtMusicRepository.LIKED_MUSIC

            if (isLiked) {
                val cached = listener?.let { PlaylistSnapshotCache.read(app, it, playlist.browseId)?.songs }
                val openSongs = detailStack.value
                    .firstOrNull { it.browseId == playlist.browseId }
                    ?.let { (it.songs as? UiState.Success)?.data }
                val fastSongs = cached ?: openSongs
                if (fastSongs != null) {
                    val ordered = dedupeSongsByVideoId(
                        if (cached != null) applyLikedOrderIfNeeded(playlist.browseId, listener, cached)
                        else fastSongs,
                    )
                    onResult(Result.success(ordered))
                    if (listener != null) {
                        PlaylistSnapshotCache.requestSync(app, listener, playlist.browseId, force = false)
                    }
                    return@launch
                }
                val fetched = YtMusicRepository.allSongs(playlist.browseId).map { rows ->
                    val reconciled = PlaylistSnapshotCache.reconcileSongs(
                        listener, playlist.browseId, rows, serverIsComplete = true,
                    )
                    dedupeSongsByVideoId(applyLikedOrderIfNeeded(playlist.browseId, listener, reconciled))
                }
                onResult(fetched)
                return@launch
            }

            // Real owned playlist: instant cache-first when every row already carries setVideoId.
            val cached = listener?.let { PlaylistSnapshotCache.read(app, it, playlist.browseId)?.songs }
            if (!cached.isNullOrEmpty() && cached.all { !it.setVideoId.isNullOrBlank() }) {
                onResult(Result.success(cached))
                PlaylistSnapshotCache.requestSync(app, listener, playlist.browseId, force = false)
                return@launch
            }
            onResult(YtMusicRepository.playlistEntries(playlist.browseId))
        }
    }

    /**
     * Saves a new running order for [playlist].
     * - For Liked Music (`VLLM`), persists the user's custom order locally via
     *   [LikedOrderStore] (YouTube Music does not support remote reordering of `LM`)
     *   and updates the open page + Library immediately.
     * - For real playlists, sends the fewest moves from [original] to [reordered]
     *   to YouTube Music and updates the cache + open page immediately.
     */
    fun reorderPlaylist(
        playlist: UserPlaylist,
        original: List<Song>,
        reordered: List<Song>,
        onResult: (Boolean) -> Unit = {},
    ) {
        if (!requireSignIn()) return onResult(false)
        if (playlist.browseId == YtMusicRepository.LIKED_MUSIC) {
            val listener = playlistCacheListener() ?: return onResult(false)
            scope.launch {
                withContext(Dispatchers.IO) {
                    LikedOrderStore.save(app, listener, reordered.map { it.videoId })
                }
                applyLikedSongsToUi(reordered)
                onResult(true)
            }
            return
        }
        scope.launch {
            YtMusicRepository.reorderPlaylist(
                playlist.playlistId,
                current = original.mapNotNull { it.setVideoId },
                target = reordered.mapNotNull { it.setVideoId },
            ).fold(
                onSuccess = {
                    markLibraryStale()
                    playlistCacheListener()?.let { listener ->
                        val topFourChanged = original.take(4).map(::playlistEntryKey) !=
                            reordered.take(4).map(::playlistEntryKey)
                        val mutation = PlaylistSnapshotCache.mutate(app, listener, playlist.browseId) { rows ->
                            if (rows.size == reordered.size &&
                                rows.map(::playlistEntryKey).toSet() == reordered.map(::playlistEntryKey).toSet()
                            ) reordered else rows
                        }
                        if (topFourChanged) {
                            scope.launch {
                                mutation.join()
                                PlaylistSnapshotCache.requestSync(
                                    app, listener, playlist.browseId, force = false, bypassProbeCooldown = true,
                                )
                            }
                        }
                    }
                    detailStack.value = detailStack.value.map { page ->
                        if (page.browseId != playlist.browseId || page.songs !is UiState.Success) {
                            page
                        } else {
                            page.copy(songs = UiState.Success(reordered.withArtwork(page.thumbnailUrl)))
                        }
                    }
                    onResult(true)
                },
                onFailure = {
                    // If the playlist was concurrently edited elsewhere, force a fresh sync
                    // so the cached order catches up with YouTube Music.
                    playlistCacheListener()?.let { listener ->
                        PlaylistSnapshotCache.requestSync(app, listener, playlist.browseId, force = true)
                    }
                    onResult(false)
                },
            )
        }
    }

    /** Clears the local custom order for Liked Music and restores YouTube Music's default order immediately. */
    fun resetLikedOrder(onResult: (Boolean) -> Unit = {}) {
        val listener = playlistCacheListener() ?: return onResult(false)
        scope.launch {
            val natural = withContext(Dispatchers.IO) {
                LikedOrderStore.clear(app, listener)
                PlaylistSnapshotCache.read(app, listener, YtMusicRepository.LIKED_MUSIC)?.songs
            }
            if (natural != null) {
                applyLikedSongsToUi(natural)
            } else {
                PlaylistSnapshotCache.requestSync(app, listener, YtMusicRepository.LIKED_MUSIC, force = true)
            }
            onResult(true)
        }
    }

    private fun applyLikedSongsToUi(songs: List<Song>) {
        val library = (libraryState.value as? UiState.Success)?.data
        if (library != null) {
            val updatedLiked = songs.take(100)
            if (library.likedSongs != updatedLiked) {
                libraryState.value = UiState.Success(library.copy(likedSongs = updatedLiked))
            }
        }
        detailStack.value = detailStack.value.map { page ->
            if (page.browseId != YtMusicRepository.LIKED_MUSIC || page.songs !is UiState.Success) {
                page
            } else {
                page.copy(songs = UiState.Success(songs.withArtwork(page.thumbnailUrl)))
            }
        }
    }

    fun deletePlaylist(playlist: UserPlaylist, onDeleted: () -> Unit = {}) {
        if (!requireSignIn()) return
        if (!PlaylistMutationCoordinator.tryBeginDelete(playlist.browseId)) return
        scope.launch {
            try {
                YtMusicRepository.deletePlaylist(playlist.playlistId).fold(
                    onSuccess = {
                        playlistCacheListener()?.let { listener ->
                            PlaylistSnapshotCache.remove(app, listener, playlist.browseId)
                        }
                        PlaylistMembershipIndex.onOnlinePlaylistDeleted(playlist.browseId)
                        playlistOwnedState.update { it - playlist.browseId }
                        playlistsState.value = playlistsState.value
                            .filterNot { it.playlistId == playlist.playlistId }
                        editPlaylistShelf { items ->
                            items.filterNot { it.browseId == playlist.browseId }
                        }
                        detailStack.value = detailStack.value
                            .filterNot { it.browseId == playlist.browseId }
                        onDetailStackShrunk(detailStack.value.size)
                        markLibraryStale()
                        onDeleted()
                    },
                    onFailure = { showPlaylistEditFailure() },
                )
            } finally {
                PlaylistMutationCoordinator.endDelete(playlist.browseId)
            }
        }
    }

    /**
     * Whether [browseId] is a playlist this account can be asked to edit.
     */
    fun editablePlaylist(browseId: String?): UserPlaylist? {
        if (browseId == null || playlistOwnedState.value[browseId] != true) return null
        return playlistsState.value.firstOrNull { it.browseId == browseId }
    }

    /**
     * Finds out who made the playlist at [browseId], if it isn't already known.
     */
    fun resolvePlaylistOwnership(browseId: String?, force: Boolean = false) {
        if (!signedIn.value || browseId == null) return
        if ((!force && browseId in playlistOwnedState.value) || browseId in ownershipInFlight) return
        if (playlistsState.value.none { it.browseId == browseId }) return
        ownershipInFlight += browseId
        scope.launch {
            YtMusicRepository.playlistOwned(browseId).onSuccess { owned ->
                if (owned != null) setPlaylistOwned(browseId, owned)
            }
            ownershipInFlight -= browseId
        }
    }

    fun setPlaylistOwned(browseId: String, owned: Boolean) {
        playlistOwnedState.value = playlistOwnedState.value + (browseId to owned)
    }

    /**
     * Returns the subset of [playlists] (by [UserPlaylist.playlistId]) known to already
     * contain at least one track in [songs], checking both [PlaylistMembershipIndex] and
     * any currently open playlist pages in [detailStack].
     */
    fun onlineDuplicatePlaylistIds(
        playlists: List<UserPlaylist>,
        songs: Collection<Song>,
    ): Set<String> {
        if (playlists.isEmpty() || songs.isEmpty()) return emptySet()
        val targetVideoIds = songs.mapNotNullTo(HashSet()) {
            it.videoId.takeIf { id -> id.isNotBlank() && it.hasYouTubeIdentity() }
        }
        if (targetVideoIds.isEmpty()) return emptySet()
        val byBrowseId = playlists.associateBy { it.browseId }
        val hits = HashSet<String>()
        PlaylistMembershipIndex.onlinePlaylistsContainingAny(byBrowseId.keys, targetVideoIds)
            .forEach { browseId -> byBrowseId[browseId]?.let { hits.add(it.playlistId) } }
        for (page in detailStack.value) {
            val playlist = byBrowseId[page.browseId] ?: continue
            if (playlist.playlistId in hits) continue
            val openSongs = (page.songs as? UiState.Success)?.data ?: continue
            if (openSongs.any { it.videoId in targetVideoIds }) {
                hits.add(playlist.playlistId)
            }
        }
        return hits
    }

    fun mergeOpenPlaylistAdds(
        songs: List<Song>,
        entries: List<Song>,
        newestFirst: Boolean,
        fallbackThumbnail: String?,
        allowDuplicates: Boolean,
    ): List<Song> {
        var newestRank = songs.mapIndexed { i, entry ->
            entry.playlistAddedOrdinal ?: if (newestFirst) (songs.size - i).toLong() else (i + 1).toLong()
        }.maxOrNull() ?: 0L
        val next = songs.toMutableList()
        for (entry in entries) {
            if (allowDuplicates) {
                val sameSetEntry = !entry.setVideoId.isNullOrBlank() &&
                    next.any { it.setVideoId == entry.setVideoId }
                if (!sameSetEntry) {
                    newestRank += 1L
                    next.add(entry.copy(playlistAddedOrdinal = newestRank, thumbnailUrl = entry.thumbnailUrl ?: fallbackThumbnail))
                }
            } else {
                val existingIdx = next.indexOfFirst { it.videoId == entry.videoId }
                if (existingIdx >= 0) {
                    if (next[existingIdx].setVideoId.isNullOrBlank() && !entry.setVideoId.isNullOrBlank()) {
                        next[existingIdx] = next[existingIdx].copy(setVideoId = entry.setVideoId)
                    }
                } else {
                    newestRank += 1L
                    next.add(entry.copy(playlistAddedOrdinal = newestRank, thumbnailUrl = entry.thumbnailUrl ?: fallbackThumbnail))
                }
            }
        }
        return next
    }

    fun mergeCachedPlaylistAdds(
        rows: List<Song>,
        entries: List<Song>,
        allowDuplicates: Boolean,
    ): List<Song> {
        val next = rows.toMutableList()
        for (entry in entries) {
            val already = if (allowDuplicates) {
                !entry.setVideoId.isNullOrBlank() && next.any { it.setVideoId == entry.setVideoId }
            } else {
                next.any {
                    playlistEntryKey(it) == playlistEntryKey(entry) ||
                        (it.setVideoId.isNullOrBlank() && it.videoId == entry.videoId)
                }
            }
            if (!already) next.add(entry)
        }
        return next
    }

    private fun List<Song>.withArtwork(fallback: String?): List<Song> {
        if (fallback == null) return this
        return map { if (it.thumbnailUrl == null) it.copy(thumbnailUrl = fallback) else it }
    }
}
