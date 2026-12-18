package com.music.bitchord.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.music.bitchord.auth.AuthStore
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.LibraryState
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.playlist.PendingPlaylistMutation
import com.music.bitchord.data.playlist.PlaylistIndexBuilder
import com.music.bitchord.data.playlist.PlaylistInsertPosition
import com.music.bitchord.data.playlist.PlaylistMetadata
import com.music.bitchord.data.playlist.ReconciledPlaylist
import com.music.bitchord.data.playlist.comparePlaylistSnapshots
import com.music.bitchord.data.playlist.isNewestFirstPlaylist
import com.music.bitchord.data.playlist.preservePlaylistAddedOrder
import com.music.bitchord.data.playlist.reconcilePlaylistWithPendingMutations
import com.music.bitchord.data.playlist.recordPendingMutation
import kotlin.math.abs
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Durable playlist-only cache. Stores track metadata, never signed streaming URLs,
 * continuation tokens or cookies. The key includes the Google account and channel.
 *
 * Network pagination is detached from the detail-screen lifecycle: dismissing a
 * playlist or starting playback cannot invalidate a completed background scan.
 */
object PlaylistSnapshotCache {
    private const val TAG = "PlaylistSnapshotCache"
    const val REVALIDATE_AFTER_MS = 6L * 60 * 60 * 1000
    private const val METADATA_PROBE_AFTER_MS = 10L * 1000
    private const val RETURN_FULL_CHECK_COOLDOWN_MS = 15L * 1000
    private const val RECENT_DAYS = 7L
    private const val MAX_IDLE_MS = 30L * 24 * 60 * 60 * 1000
    private const val MAX_CACHE_BYTES = 96L * 1024 * 1024
    private const val MAX_SNAPSHOT_BYTES = 24L * 1024 * 1024
    private const val DEFAULT_MAX_MEMORY_ENTRIES = 16
    private const val MAX_SCAN_PAGES = 200
    private const val INTER_PAGE_DELAY_MS = 150L
    private const val WORK_NAME = "youtube_playlist_snapshot_sync"
    private const val SCHEMA = 1
    private const val CHRONOLOGY_VERSION = 2
    private const val PENDING_MUTATION_TTL_MS = 5L * 60L * 1000

    data class Snapshot(
        val songs: List<Song>,
        val checkedAt: Long,
        val title: String? = null,
        val subtitle: String? = null,
        val thumbnailUrl: String? = null,
        val owned: Boolean? = null,
        val library: LibraryState? = null,
    )
    data class Update(
        val listener: String,
        val browseId: String,
        val songs: List<Song>,
        val continuation: String?,
        val complete: Boolean,
        val owned: Boolean?,
        // Metadata is only authoritative after a complete successful scan.
        val title: String? = null,
        val subtitle: String? = null,
        val thumbnailUrl: String? = null,
        val library: LibraryState? = null,
        val addedVideoIds: Set<String> = emptySet(),
        val removedVideoIds: Set<String> = emptySet(),
        /** True only for server-fetched syncs (never local optimistic/confirmed edits). */
        val isExternalSync: Boolean = false,
    )
    private data class Key(val listener: String, val browseId: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var maxMemoryEntries = DEFAULT_MAX_MEMORY_ENTRIES
    private val memoryLock = Any()
    private val memory = object : LinkedHashMap<Key, Snapshot>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Snapshot>): Boolean =
            size > maxMemoryEntries
    }
    private val locks = ConcurrentHashMap<Key, Any>()
    /**
     * Pending optimistic/confirmed library-state overrides per playlist so toggling +/✓
     * during an active multi-page sync never discards the sync or flickers back to stale state.
     */
    private val libraryOverrides = ConcurrentHashMap<Key, LibraryState>()
    /**
     * Confirmed local playlist mutations (Like/Unlike on VLLM, Add/Remove on user playlists)
     * kept for [PENDING_MUTATION_TTL_MS] so YouTube Music's eventually-consistent Page-1
     * probes and Library refreshes never drop newly added tracks or resurrect removed ones.
     */
    private val pendingLock = Any()
    private val pendingMutations = HashMap<Key, Map<String, PendingPlaylistMutation>>()

    private fun nowMonoMs(): Long = System.nanoTime() / 1_000_000L

    fun pendingAdded(song: Song, position: PlaylistInsertPosition): PendingPlaylistMutation.Added =
        PendingPlaylistMutation.Added(song = song, confirmedAtMs = nowMonoMs(), position = position)

    fun pendingRemoved(videoId: String, setVideoId: String? = null): PendingPlaylistMutation.Removed =
        PendingPlaylistMutation.Removed(videoId = videoId, setVideoId = setVideoId, confirmedAtMs = nowMonoMs())

    private fun pruneExpiredPendingLocked(nowMs: Long) {
        val iter = pendingMutations.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val live = entry.value.filterValues { (nowMs - it.confirmedAtMs) in 0L..PENDING_MUTATION_TTL_MS }
            if (live.isEmpty()) iter.remove()
            else if (live.size != entry.value.size) entry.setValue(live)
        }
    }

    private fun recordPending(key: Key, mutation: PendingPlaylistMutation) {
        synchronized(pendingLock) {
            pruneExpiredPendingLocked(nowMonoMs())
            val current = pendingMutations[key].orEmpty()
            pendingMutations[key] = recordPendingMutation(current, mutation)
        }
    }

    /** Records a pending mutation into the in-memory ledger without waiting for disk I/O. */
    fun recordPendingOnly(listener: String, browseId: String, mutation: PendingPlaylistMutation) {
        recordPending(Key(listener, browseId), mutation)
    }

    /** Removes any pending mutations for [videoId] (e.g., when an optimistic like fails and rolls back). */
    fun clearPendingForVideo(listener: String, browseId: String, videoId: String) {
        val key = Key(listener, browseId)
        synchronized(pendingLock) {
            val current = pendingMutations[key] ?: return
            val updated = current.filterValues { it.videoId != videoId }
            if (updated.isEmpty()) pendingMutations.remove(key) else pendingMutations[key] = updated
        }
    }

    private fun reconcilePending(
        key: Key,
        mergedSongs: List<Song>,
        fetchedServerSongs: List<Song>,
        serverIsComplete: Boolean,
    ): ReconciledPlaylist = synchronized(pendingLock) {
        val current = pendingMutations[key] ?: return ReconciledPlaylist(mergedSongs, emptyMap())
        val reconciled = reconcilePlaylistWithPendingMutations(
            mergedSongs = mergedSongs,
            pending = current,
            nowMs = nowMonoMs(),
            ttlMs = PENDING_MUTATION_TTL_MS,
            serverIsComplete = serverIsComplete,
            fetchedServerSongs = fetchedServerSongs,
        )
        if (reconciled.remainingPending.isEmpty()) pendingMutations.remove(key)
        else pendingMutations[key] = reconciled.remainingPending
        reconciled
    }

    /**
     * Reconciles server-fetched playlist rows (Library preview, uncached first open,
     * reorder fallback) against confirmed local edits for [listener]/[browseId].
     */
    fun reconcileSongs(
        listener: String?,
        browseId: String,
        serverSongs: List<Song>,
        serverIsComplete: Boolean = false,
    ): List<Song> {
        if (listener == null) return serverSongs
        return reconcilePending(
            key = Key(listener, browseId),
            mergedSongs = serverSongs,
            fetchedServerSongs = serverSongs,
            serverIsComplete = serverIsComplete,
        ).songs
    }

    /** Clears pending local mutations for [listener] (or all listeners when null, e.g. sign-out). */
    fun clearPendingMutations(listener: String? = null) {
        synchronized(pendingLock) {
            if (listener == null) {
                pendingMutations.clear()
            } else {
                pendingMutations.entries.removeIf { it.key.listener == listener }
            }
        }
    }

    /** Records an optimistic library toggle immediately before the network call starts. */
    fun setPendingLibraryState(listener: String, browseId: String, library: LibraryState) {
        libraryOverrides[Key(listener, browseId)] = library
    }

    /** Clears an optimistic library toggle if the network call fails and matches [expected]. */
    fun clearPendingLibraryState(listener: String, browseId: String, expected: LibraryState) {
        libraryOverrides.remove(Key(listener, browseId), expected)
    }

    internal fun effectiveLibraryState(
        listener: String,
        browseId: String,
        serverLibrary: LibraryState?,
        cachedLibrary: LibraryState?,
    ): LibraryState? = libraryOverrides[Key(listener, browseId)] ?: serverLibrary ?: cachedLibrary

    fun configureMemoryLimit(maxEntries: Int) {
        val cap = maxEntries.coerceAtLeast(1)
        maxMemoryEntries = cap
        synchronized(memoryLock) {
            val iter = memory.entries.iterator()
            while (memory.size > cap && iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
    }

    /** Clears in-memory playlist snapshots under memory pressure; disk cache and live pending mutations stay intact. */
    fun trimMemory() {
        synchronized(memoryLock) { memory.clear() }
        synchronized(pendingLock) { pruneExpiredPendingLocked(nowMonoMs()) }
    }

    private fun memoryGet(key: Key): Snapshot? = synchronized(memoryLock) { memory[key] }
    private fun memoryPut(key: Key, snapshot: Snapshot) {
        synchronized(memoryLock) { memory[key] = snapshot }
    }
    private fun memoryRemove(key: Key) {
        synchronized(memoryLock) { memory.remove(key) }
    }
    private val revisions = ConcurrentHashMap<Key, AtomicLong>()
    private val jobs = ConcurrentHashMap<Key, Job>()
    private val mutationQueueLock = Any()
    private val keyMutationTails = HashMap<Key, Job>()
    private val _mutationEpoch = AtomicLong(0L)
    /** Monotonic counter bumped whenever any local playlist/like edit or deletion lands. */
    val mutationEpoch: Long get() = _mutationEpoch.get()
    @Volatile internal var activeListenerProvider: (Context) -> String? = ::defaultActiveListener
    @Volatile internal var diskIoEnabled: Boolean = true

    fun notifyExternalPlaylistChange() {
        _mutationEpoch.incrementAndGet()
    }

    /**
     * Enqueues a write operation for [key] strictly in FIFO submission order so
     * rapid Like -> Unlike or Add -> Remove edits never execute out of order on
     * [Dispatchers.IO]. Different playlists remain independent and parallel.
     */
    private fun enqueueMutation(key: Key, block: suspend () -> Unit): Job {
        synchronized(mutationQueueLock) {
            val previous = keyMutationTails[key]
            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    previous?.join()
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw cancel
                    // Prior mutation cancelled; this newer mutation still runs.
                }
                block()
            }
            keyMutationTails[key] = job
            job.invokeOnCompletion {
                synchronized(mutationQueueLock) {
                    if (keyMutationTails[key] === job) keyMutationTails.remove(key)
                }
            }
            job.start()
            return job
        }
    }
    private val lastMetadataProbe = ConcurrentHashMap<Key, Long>()
    private val lastReturnFullCheck = ConcurrentHashMap<Key, Long>()
    private val updatesFlow = MutableSharedFlow<Update>(
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val updates = updatesFlow.asSharedFlow()
    private val syncingLock = Any()
    private val syncingCounts = HashMap<String, Int>()
    private val _syncing = MutableStateFlow<Set<String>>(emptySet())
    val syncingBrowseIds: StateFlow<Set<String>> = _syncing.asStateFlow()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun isPlaylist(browseId: String): Boolean = browseId.startsWith("VL")

    private fun beginSyncing(browseId: String) {
        synchronized(syncingLock) {
            val count = (syncingCounts[browseId] ?: 0) + 1
            syncingCounts[browseId] = count
            if (count == 1) _syncing.value = _syncing.value + browseId
        }
    }

    private fun endSyncing(browseId: String) {
        synchronized(syncingLock) {
            val next = (syncingCounts[browseId] ?: 1) - 1
            if (next <= 0) {
                syncingCounts.remove(browseId)
                _syncing.value = _syncing.value - browseId
            } else {
                syncingCounts[browseId] = next
            }
        }
    }

    /** Clears probe cooldowns when returning from another app (e.g., YouTube Music). */
    fun onAppForegroundReturn() {
        lastMetadataProbe.clear()
    }

    fun schedule(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .build()
        val work = PeriodicWorkRequestBuilder<PlaylistSnapshotWorker>(12, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, work,
        )
    }

    suspend fun read(context: Context, listener: String, browseId: String): Snapshot? =
        withContext(Dispatchers.IO) {
            val key = Key(listener, browseId)
            synchronized(lock(key)) { readLocked(context, key) }
        }

    /**
     * Only one continuation walk per account/profile/playlist. Cached pages
     * remain visible until the entire replacement snapshot has succeeded.
     */
    fun requestSync(
        context: Context,
        listener: String,
        browseId: String,
        firstPage: YtMusicRepository.SongPage? = null,
        force: Boolean = false,
        checkOnReturn: Boolean = false,
        bypassProbeCooldown: Boolean = false,
    ): Job {
        val key = Key(listener, browseId)
        synchronized(jobs) {
            jobs[key]?.takeIf { it.isActive }?.let { return it }
            val appContext = context.applicationContext ?: context
            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    sync(appContext, key, firstPage, force, checkOnReturn, bypassProbeCooldown)
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel // Cancellation is cooperative, never an error to swallow.
                } catch (error: Exception) {
                    // Keep the last complete snapshot and avoid an uncaught
                    // exception from a fire-and-forget synchronization job.
                    Log.w(TAG, "Playlist sync failed; keeping existing cache", error)
                }
            }
            jobs[key] = job
            job.invokeOnCompletion { jobs.remove(key, job) }
            job.start()
            return job
        }
    }

    private suspend fun sync(
        context: Context,
        key: Key,
        firstPage: YtMusicRepository.SongPage?,
        force: Boolean,
        checkOnReturn: Boolean,
        bypassProbeCooldown: Boolean,
    ) {
        if (activeListener(context) != key.listener) return
        val cached = read(context, key.listener, key.browseId)
        // Only throttle the costly app-return full scan. The Library feed,
        // ordinary metadata probes, manual refresh and six-hour verification
        // remain independent. Same-playlist active jobs already deduplicate.
        val now = System.currentTimeMillis()
        if (checkOnReturn && !force && cached != null &&
            now - cached.checkedAt in 0L until REVALIDATE_AFTER_MS
        ) {
            if (!PlaylistMetadata.shouldRunReturnCheck(
                    now, lastReturnFullCheck[key], RETURN_FULL_CHECK_COOLDOWN_MS
                )
            ) return
            lastReturnFullCheck[key] = now
        }
        val startedRevision = revision(key).get()
        // Short-circuit before marking syncing when probe cooldown hasn't elapsed.
        val probeEligible = !force && firstPage == null && cached != null &&
            System.currentTimeMillis() - cached.checkedAt < REVALIDATE_AFTER_MS
        if (probeEligible) {
            val probeNow = System.currentTimeMillis()
            val last = lastMetadataProbe[key] ?: 0L
            if (!checkOnReturn && !bypassProbeCooldown && probeNow - last < METADATA_PROBE_AFTER_MS) return
            // Record the attempt before calling the network. A failed request
            // must not cause another request on every rapid re-open.
            lastMetadataProbe[key] = probeNow
        }
        beginSyncing(key.browseId)
        try {
            syncNetwork(context, key, cached, startedRevision, firstPage, probeEligible, checkOnReturn)
        } finally {
            endSyncing(key.browseId)
        }
    }

    private suspend fun syncNetwork(
        context: Context,
        key: Key,
        cached: Snapshot?,
        startedRevision: Long,
        firstPage: YtMusicRepository.SongPage?,
        probeEligible: Boolean,
        checkOnReturn: Boolean,
    ) {
        var firstPageToScan = firstPage
        val newestFirst = isNewestFirstPlaylist(key.browseId)
        if (probeEligible && cached != null) {
            val probe = YtMusicRepository.browseSongs(key.browseId).getOrNull()
            if (probe == null) {
                Log.d(TAG, "Playlist metadata probe failed; keeping complete cached songs")
                return
            }
            val metadataChanged = PlaylistMetadata.hasChanged(cached.songs, probe.header?.subtitle)
            val firstPageChanged = PlaylistMetadata.firstPageChanged(
                cached.songs, probe.songs, hasContinuation = probe.continuation != null,
            )
            val headerArtChanged = probe.header?.thumbnailUrl?.takeIf(String::isNotBlank)
                ?.let { it != cached.thumbnailUrl } == true
            val headerTitleChanged = probe.header?.title?.takeIf(String::isNotBlank)
                ?.let { it != cached.title } == true
            val headerSubtitleChanged = probe.header?.subtitle?.takeIf(String::isNotBlank)
                ?.let { it != cached.subtitle } == true
            val headerLibrary = effectiveLibraryState(key.listener, key.browseId, probe.library, cached.library)
            val headerLibraryChanged = headerLibrary != cached.library

            if (!checkOnReturn && !metadataChanged && !firstPageChanged) {
                // Allow any pending local mutation already reflected on Page 1 to settle cleanly.
                reconcilePending(
                    key = key,
                    mergedSongs = cached.songs,
                    fetchedServerSongs = probe.songs,
                    serverIsComplete = probe.continuation == null,
                )
                // Even if track list is unchanged, apply refreshed collage art / title / subtitle / library from Page 1.
                if (headerArtChanged || headerTitleChanged || headerSubtitleChanged || headerLibraryChanged) {
                    val refreshed = withContext(Dispatchers.IO) {
                        synchronized(lock(key)) {
                            if (startedRevision != revision(key).get() ||
                                activeListener(context) != key.listener) null
                            else {
                                // Re-read latest snapshot under lock(key) so a concurrent recordLocalEdit
                                // that landed during the Page-1 probe is never overwritten by stale cached.songs.
                                val latest = readLocked(context, key) ?: cached
                                val updated = latest.copy(
                                    title = probe.header?.title?.takeIf(String::isNotBlank) ?: latest.title,
                                    subtitle = probe.header?.subtitle?.takeIf(String::isNotBlank) ?: latest.subtitle,
                                    thumbnailUrl = probe.header?.thumbnailUrl?.takeIf(String::isNotBlank) ?: latest.thumbnailUrl,
                                    owned = probe.owned ?: latest.owned,
                                    library = effectiveLibraryState(key.listener, key.browseId, probe.library, latest.library),
                                )
                                writeLocked(context, key, updated)
                                updated
                            }
                        }
                    }
                    if (refreshed != null) {
                        updatesFlow.emit(Update(
                            key.listener, key.browseId, refreshed.songs, continuation = null,
                            complete = true, owned = refreshed.owned,
                            title = refreshed.title, subtitle = refreshed.subtitle,
                            thumbnailUrl = refreshed.thumbnailUrl,
                            library = refreshed.library,
                            isExternalSync = true,
                        ))
                    }
                }
                Log.d(TAG, "Playlist unchanged on Page 1; retaining cache")
                return
            }

            // Fast path: merge Page 1 onto the existing cached tail immediately so newly
            // liked/added/removed songs appear in < 0.5 s without waiting for all pages.
            if (firstPageChanged || metadataChanged) {
                val headMerge = PlaylistMetadata.mergeFirstPage(
                    cached = cached.songs,
                    fetchedFirstPage = probe.songs,
                    hasContinuation = probe.continuation != null,
                )
                if (headMerge.anchored) {
                    val reconciled = reconcilePending(
                        key = key,
                        mergedSongs = headMerge.merged,
                        fetchedServerSongs = probe.songs,
                        serverIsComplete = headMerge.complete,
                    )
                    val headDated = if (newestFirst) {
                        // VLLM (Liked Music) is server-ordered newest-first and cannot be
                        // remotely reordered; derive ordinals directly from server position so
                        // old tail tracks uncovered later never jump above newly liked songs.
                        preservePlaylistAddedOrder(
                            null,
                            reconciled.songs.map { it.copy(playlistAddedOrdinal = null) },
                            newestFirst = true,
                        )
                    } else {
                        preservePlaylistAddedOrder(
                            cached.songs,
                            reconciled.songs,
                            newestFirst = false,
                        )
                    }
                    val headSnapshot = Snapshot(
                        songs = headDated,
                        checkedAt = if (headMerge.complete) System.currentTimeMillis() else cached.checkedAt,
                        title = probe.header?.title?.takeIf(String::isNotBlank) ?: cached.title,
                        subtitle = probe.header?.subtitle?.takeIf(String::isNotBlank) ?: cached.subtitle,
                        thumbnailUrl = probe.header?.thumbnailUrl?.takeIf(String::isNotBlank) ?: cached.thumbnailUrl,
                        owned = probe.owned ?: cached.owned,
                        library = effectiveLibraryState(key.listener, key.browseId, probe.library, cached.library),
                    )
                    val headDelta = withContext(Dispatchers.IO) {
                        synchronized(lock(key)) {
                            if (startedRevision != revision(key).get() ||
                                activeListener(context) != key.listener) null
                            else {
                                // Re-reconcile under lock(key) so any local add/remove that landed
                                // after the probe started is never overwritten.
                                val finalReconciled = reconcilePending(
                                    key = key,
                                    mergedSongs = headSnapshot.songs,
                                    fetchedServerSongs = probe.songs,
                                    serverIsComplete = headMerge.complete,
                                )
                                val finalSongs = if (finalReconciled.songs === headSnapshot.songs) {
                                    headSnapshot.songs
                                } else if (newestFirst) {
                                    preservePlaylistAddedOrder(
                                        null,
                                        finalReconciled.songs.map { it.copy(playlistAddedOrdinal = null) },
                                        newestFirst = true,
                                    )
                                } else {
                                    preservePlaylistAddedOrder(
                                        headSnapshot.songs,
                                        finalReconciled.songs,
                                        newestFirst = false,
                                    )
                                }
                                val committedSnapshot = if (finalSongs === headSnapshot.songs) headSnapshot
                                else headSnapshot.copy(songs = finalSongs)
                                val previous = readLocked(context, key)
                                val prevIds = previous?.songs?.mapTo(HashSet()) { it.videoId }.orEmpty()
                                val nextIds = committedSnapshot.songs.mapTo(HashSet()) { it.videoId }
                                val visibleChange = previous == null ||
                                    comparePlaylistSnapshots(previous.songs, committedSnapshot.songs).changed ||
                                    previous.owned != committedSnapshot.owned ||
                                    previous.title != committedSnapshot.title ||
                                    previous.subtitle != committedSnapshot.subtitle ||
                                    previous.thumbnailUrl != committedSnapshot.thumbnailUrl ||
                                    previous.library != committedSnapshot.library
                                writeLocked(context, key, committedSnapshot)
                                Quad(visibleChange, nextIds - prevIds, prevIds - nextIds, committedSnapshot)
                            }
                        }
                    }
                    if (headDelta != null && headDelta.visibleChange) {
                        val committed = headDelta.snapshot
                        Log.d(TAG, "Fast Page-1 head-merge updated visible playlist")
                        updatesFlow.emit(Update(
                            key.listener, key.browseId, committed.songs, continuation = null,
                            complete = true, owned = committed.owned,
                            title = committed.title,
                            subtitle = committed.subtitle,
                            thumbnailUrl = committed.thumbnailUrl,
                            library = committed.library,
                            addedVideoIds = headDelta.added,
                            removedVideoIds = headDelta.removed,
                            isExternalSync = true,
                        ))
                    }
                    val summary = PlaylistMetadata.fromHeader(probe.header?.subtitle)
                    val headerCount = summary.count
                    val pendingCount = reconciled.remainingPending.size
                    val countMatches = headerCount == null ||
                        headerCount == headDated.size ||
                        (pendingCount > 0 && abs(headerCount - headDated.size) <= pendingCount)
                    if (headMerge.complete || (!checkOnReturn && countMatches)) {
                        if (headMerge.complete && checkOnReturn) {
                            lastReturnFullCheck[key] = System.currentTimeMillis()
                        }
                        return
                    }
                }
            }

            if (checkOnReturn && !metadataChanged && !firstPageChanged) {
                Log.d(TAG, "External return: verifying complete playlist for deeper edits")
            } else {
                Log.d(TAG, "Playlist change detected; continuing complete background refresh")
            }
            firstPageToScan = probe // Reuse the first page; never fetch it twice.
        }
        val first = firstPageToScan ?: YtMusicRepository.browseSongs(key.browseId).getOrNull() ?: return
        val builder = PlaylistIndexBuilder()
        if (!builder.addPage(first.songs, first.continuation)) return

        // Only first-time loads stream partial rows to the UI; an existing full
        // cache must never be replaced by a partial refresh or a failed scan.
        val progressive = cached == null
        if (progressive) {
            val rawProgress = builder.progress()
            val reconciledProgress = reconcilePending(
                key = key,
                mergedSongs = rawProgress,
                fetchedServerSongs = rawProgress,
                serverIsComplete = first.continuation == null,
            ).songs
            val datedProgress = preservePlaylistAddedOrder(null, reconciledProgress, newestFirst = newestFirst)
            updatesFlow.emit(Update(
                key.listener, key.browseId, datedProgress, first.continuation,
                complete = false, owned = first.owned,
            ))
        }
        var token = first.continuation
        var pages = 1
        while (token != null) {
            if (activeListener(context) != key.listener) return
            if (pages++ >= MAX_SCAN_PAGES) return
            delay(INTER_PAGE_DELAY_MS)
            val page = YtMusicRepository.moreSongs(token).getOrNull() ?: return
            if (!builder.addPage(page.songs, page.continuation)) return
            token = page.continuation
            if (progressive) {
                val rawProgress = builder.progress()
                val reconciledProgress = reconcilePending(
                    key = key,
                    mergedSongs = rawProgress,
                    fetchedServerSongs = rawProgress,
                    serverIsComplete = token == null,
                ).songs
                val datedProgress = preservePlaylistAddedOrder(null, reconciledProgress, newestFirst = newestFirst)
                updatesFlow.emit(Update(
                    key.listener, key.browseId, datedProgress, token,
                    complete = false, owned = first.owned,
                ))
            }
        }
        val complete = builder.completeSnapshot() ?: return
        val reconciledComplete = reconcilePending(
            key = key,
            mergedSongs = complete,
            fetchedServerSongs = complete,
            serverIsComplete = true,
        ).songs
        val dated = if (newestFirst) {
            preservePlaylistAddedOrder(
                null,
                reconciledComplete.map { it.copy(playlistAddedOrdinal = null) },
                newestFirst = true,
            )
        } else {
            preservePlaylistAddedOrder(cached?.songs, reconciledComplete, newestFirst = false)
        }
        val newSnapshot = Snapshot(
            songs = dated,
            checkedAt = System.currentTimeMillis(),
            title = first.header?.title ?: cached?.title,
            subtitle = first.header?.subtitle ?: cached?.subtitle,
            thumbnailUrl = first.header?.thumbnailUrl ?: cached?.thumbnailUrl,
            owned = first.owned ?: cached?.owned,
            library = effectiveLibraryState(key.listener, key.browseId, first.library, cached?.library),
        )
        val changeResult = withContext(Dispatchers.IO) {
            synchronized(lock(key)) {
                if (startedRevision != revision(key).get() ||
                    activeListener(context) != key.listener) null
                else {
                    // Re-reconcile under lock(key) against live pending mutations so any
                    // local like/add/remove that occurred mid-scan is preserved cleanly.
                    val lockedReconciled = reconcilePending(
                        key = key,
                        mergedSongs = complete,
                        fetchedServerSongs = complete,
                        serverIsComplete = true,
                    ).songs
                    val finalDated = if (newestFirst) {
                        preservePlaylistAddedOrder(
                            null,
                            lockedReconciled.map { it.copy(playlistAddedOrdinal = null) },
                            newestFirst = true,
                        )
                    } else {
                        preservePlaylistAddedOrder(cached?.songs, lockedReconciled, newestFirst = false)
                    }
                    val committedSnapshot = newSnapshot.copy(songs = finalDated)
                    // Persist the successful check time, but don't ask the UI to
                    // rebuild the full playlist when nothing visible changed.
                    val previous = readLocked(context, key)
                    val prevIds = previous?.songs?.mapTo(HashSet()) { it.videoId }.orEmpty()
                    val nextIds = finalDated.mapTo(HashSet()) { it.videoId }
                    val visibleChange = previous == null ||
                        comparePlaylistSnapshots(previous.songs, finalDated).changed ||
                        previous.owned != committedSnapshot.owned ||
                        previous.title != committedSnapshot.title ||
                        previous.subtitle != committedSnapshot.subtitle ||
                        previous.thumbnailUrl != committedSnapshot.thumbnailUrl ||
                        previous.library != committedSnapshot.library
                    writeLocked(context, key, committedSnapshot)
                    Quad(visibleChange, nextIds - prevIds, prevIds - nextIds, committedSnapshot)
                }
            }
        }
        // Use the time of successful verification, not only its start:
        // long playlists should not trigger another full scan immediately.
        if (changeResult != null && checkOnReturn) lastReturnFullCheck[key] = System.currentTimeMillis()
        if (changeResult != null && changeResult.visibleChange) {
            val committed = changeResult.snapshot
            Log.d(TAG, "Complete playlist refresh changed visible content")
            updatesFlow.emit(Update(
                key.listener, key.browseId, committed.songs, continuation = null,
                complete = true, owned = committed.owned,
                title = committed.title,
                subtitle = committed.subtitle,
                thumbnailUrl = committed.thumbnailUrl,
                library = committed.library,
                addedVideoIds = changeResult.added,
                removedVideoIds = changeResult.removed,
                isExternalSync = true,
            ))
        } else if (changeResult != null) {
            Log.d(TAG, "Complete playlist verified; no visible changes")
        }
    }

    /**
     * Records a confirmed local add/remove mutation in the pending ledger AND updates
     * memory + disk snapshots immediately. Preserves the probe cooldown so navigating
     * straight to the playlist does not fire a stale Page-1 check while YouTube propagates.
     */
    fun recordLocalEdit(
        context: Context,
        listener: String,
        browseId: String,
        mutation: PendingPlaylistMutation,
        forceFullRecheck: Boolean = false,
        transform: (List<Song>) -> List<Song>,
    ): Job {
        val key = Key(listener, browseId)
        recordPending(key, mutation)
        notifyExternalPlaylistChange()
        // Do NOT bump discard revision: an in-flight multi-page scan reconciles
        // against [pendingMutations] under lock(key) instead of discarding its work.
        return mutateInternal(
            context = context,
            key = key,
            forceFullRecheck = forceFullRecheck,
            resetProbeCooldown = forceFullRecheck,
            bumpDiscardRevision = false,
            transform = transform,
        )
    }

    /** Convenience local-edit recorder for background services (e.g. PlaybackService). */
    fun recordLocalEditActive(
        context: Context,
        browseId: String,
        mutation: PendingPlaylistMutation,
        transform: (List<Song>) -> List<Song>,
    ): Job? {
        val listener = activeListener(context) ?: return null
        return recordLocalEdit(context, listener, browseId, mutation, forceFullRecheck = false, transform = transform)
    }

    /**
     * Applies a confirmed local edit immediately to memory + disk without forcing a
     * full 200-page reload on next open.
     */
    fun mutate(
        context: Context,
        listener: String,
        browseId: String,
        forceFullRecheck: Boolean = false,
        transform: (List<Song>) -> List<Song>,
    ): Job {
        notifyExternalPlaylistChange()
        return mutateInternal(
            context = context,
            key = Key(listener, browseId),
            forceFullRecheck = forceFullRecheck,
            resetProbeCooldown = forceFullRecheck,
            bumpDiscardRevision = true,
            transform = transform,
        )
    }

    private fun mutateInternal(
        context: Context,
        key: Key,
        forceFullRecheck: Boolean,
        resetProbeCooldown: Boolean,
        bumpDiscardRevision: Boolean,
        transform: (List<Song>) -> List<Song>,
    ): Job {
        if (bumpDiscardRevision) revision(key).incrementAndGet()
        if (resetProbeCooldown) {
            lastMetadataProbe.remove(key)
        } else {
            lastMetadataProbe[key] = System.currentTimeMillis()
        }
        val newestFirst = isNewestFirstPlaylist(key.browseId)
        val appContext = context.applicationContext ?: context
        return enqueueMutation(key) {
            if (activeListener(appContext) != key.listener) return@enqueueMutation
            val current: Snapshot
            val updated: Snapshot
            val addedIds: Set<String>
            val removedIds: Set<String>
            synchronized(lock(key)) {
                current = readLocked(appContext, key) ?: return@enqueueMutation
                val nextSongs = preservePlaylistAddedOrder(
                    current.songs,
                    transform(current.songs),
                    newestFirst = newestFirst,
                )
                val prevIds = current.songs.mapTo(HashSet()) { it.videoId }
                val nextIds = nextSongs.mapTo(HashSet()) { it.videoId }
                addedIds = nextIds - prevIds
                removedIds = prevIds - nextIds
                updated = current.copy(
                    songs = nextSongs,
                    checkedAt = if (forceFullRecheck) 0L else current.checkedAt,
                )
                writeLocked(appContext, key, updated)
            }
            updatesFlow.emit(Update(
                listener = key.listener,
                browseId = key.browseId,
                songs = updated.songs,
                continuation = null,
                complete = true,
                owned = updated.owned,
                title = updated.title,
                subtitle = updated.subtitle,
                thumbnailUrl = updated.thumbnailUrl,
                library = updated.library,
                addedVideoIds = addedIds,
                removedVideoIds = removedIds,
                isExternalSync = false,
            ))
        }
    }

    /** Convenience mutator for background services (e.g. PlaybackService) using the active account. */
    fun mutateActive(
        context: Context,
        browseId: String,
        transform: (List<Song>) -> List<Song>,
    ): Job? {
        val listener = activeListener(context) ?: return null
        return mutate(context, listener, browseId, forceFullRecheck = false, transform = transform)
    }

    /** Updates cached playlist header metadata (e.g. rename) without reloading songs. */
    fun updateMetadata(
        context: Context,
        listener: String,
        browseId: String,
        title: String? = null,
        subtitle: String? = null,
        thumbnailUrl: String? = null,
    ): Job {
        val key = Key(listener, browseId)
        revision(key).incrementAndGet()
        notifyExternalPlaylistChange()
        val appContext = context.applicationContext ?: context
        return enqueueMutation(key) {
            if (activeListener(appContext) != key.listener) return@enqueueMutation
            val updated: Snapshot
            synchronized(lock(key)) {
                val current = readLocked(appContext, key) ?: return@enqueueMutation
                updated = current.copy(
                    title = title ?: current.title,
                    subtitle = subtitle ?: current.subtitle,
                    thumbnailUrl = thumbnailUrl ?: current.thumbnailUrl,
                )
                writeLocked(appContext, key, updated)
            }
            updatesFlow.emit(Update(
                listener = listener,
                browseId = browseId,
                songs = updated.songs,
                continuation = null,
                complete = true,
                owned = updated.owned,
                title = updated.title,
                subtitle = updated.subtitle,
                thumbnailUrl = updated.thumbnailUrl,
                library = updated.library,
                isExternalSync = false,
            ))
        }
    }

    /**
     * Persists a confirmed Add/Remove Library toggle immediately into the cached snapshot
     * without bumping the sync revision, so an in-flight multi-page load is never discarded.
     */
    fun updateLibraryState(
        context: Context,
        listener: String,
        browseId: String,
        library: LibraryState,
    ): Job {
        val key = Key(listener, browseId)
        libraryOverrides[key] = library
        notifyExternalPlaylistChange()
        val appContext = context.applicationContext ?: context
        return enqueueMutation(key) {
            if (activeListener(appContext) != key.listener) return@enqueueMutation
            val updated: Snapshot
            synchronized(lock(key)) {
                val current = readLocked(appContext, key)
                if (current == null) {
                    // First-load sync has not finished writing yet; leave libraryOverrides intact
                    // so the completing sync persists this confirmed state automatically.
                    return@enqueueMutation
                }
                if (current.library == library) {
                    libraryOverrides.remove(key, library)
                    return@enqueueMutation
                }
                updated = current.copy(library = library)
                writeLocked(appContext, key, updated)
                libraryOverrides.remove(key, library)
            }
            updatesFlow.emit(Update(
                listener = listener,
                browseId = browseId,
                songs = updated.songs,
                continuation = null,
                complete = true,
                owned = updated.owned,
                title = updated.title,
                subtitle = updated.subtitle,
                thumbnailUrl = updated.thumbnailUrl,
                library = updated.library,
                isExternalSync = false,
            ))
        }
    }

    /** Seeds a newly created playlist directly into cache so its first open is instant. */
    fun seed(
        context: Context,
        listener: String,
        browseId: String,
        songs: List<Song>,
        title: String? = null,
        subtitle: String? = null,
        thumbnailUrl: String? = null,
        owned: Boolean = true,
    ): Job {
        val key = Key(listener, browseId)
        revision(key).incrementAndGet()
        notifyExternalPlaylistChange()
        val newestFirst = isNewestFirstPlaylist(browseId)
        val appContext = context.applicationContext ?: context
        return enqueueMutation(key) {
            if (activeListener(appContext) != key.listener) return@enqueueMutation
            val dated = preservePlaylistAddedOrder(null, songs, newestFirst = newestFirst)
            val snapshot = Snapshot(
                songs = dated,
                checkedAt = System.currentTimeMillis(),
                title = title,
                subtitle = subtitle,
                thumbnailUrl = thumbnailUrl,
                owned = owned,
            )
            synchronized(lock(key)) {
                writeLocked(appContext, key, snapshot)
            }
            updatesFlow.emit(Update(
                listener = listener,
                browseId = browseId,
                songs = snapshot.songs,
                continuation = null,
                complete = true,
                owned = snapshot.owned,
                title = snapshot.title,
                subtitle = snapshot.subtitle,
                thumbnailUrl = snapshot.thumbnailUrl,
                isExternalSync = false,
            ))
        }
    }

    fun remove(context: Context, listener: String, browseId: String): Job {
        val key = Key(listener, browseId)
        revision(key).incrementAndGet()
        notifyExternalPlaylistChange()
        lastMetadataProbe.remove(key)
        lastReturnFullCheck.remove(key)
        synchronized(pendingLock) { pendingMutations.remove(key) }
        val appContext = context.applicationContext ?: context
        return enqueueMutation(key) {
            synchronized(lock(key)) {
                memoryRemove(key)
                AtomicFile(fileFor(appContext, key)).delete()
            }
        }
    }

    suspend fun recentlyOpened(context: Context, listener: String): List<String> =
        withContext(Dispatchers.IO) {
            val dir = cacheDirectory(context)
            val now = System.currentTimeMillis()
            dir.listFiles().orEmpty()
                .filter { it.isFile && now - it.lastModified() <= RECENT_DAYS * 24 * 60 * 60 * 1000 }
                .sortedByDescending(File::lastModified)
                .mapNotNull { file ->
                    runCatching {
                        if (file.length() > MAX_SNAPSHOT_BYTES) return@runCatching null
                        val parsed = json.decodeFromString<StoredSnapshot>(
                            AtomicFile(file).openRead().bufferedReader().use { it.readText() },
                        )
                        parsed.browseId.takeIf { parsed.schema == SCHEMA && parsed.listener == listener }
                    }.getOrNull()
                }
                .distinct().take(2)
        }

    private data class Quad(
        val visibleChange: Boolean,
        val added: Set<String>,
        val removed: Set<String>,
        val snapshot: Snapshot,
    )

    private fun activeListener(context: Context): String? = activeListenerProvider(context)

    private fun defaultActiveListener(context: Context): String? {
        val auth = AuthStore(context.applicationContext ?: context)
        val account = auth.activeSession?.accountId ?: return "anonymous"
        val profile = auth.resolvedActiveProfileId ?: return null
        return "$account:$profile"
    }

    private fun lock(key: Key): Any = locks.computeIfAbsent(key) { Any() }
    private fun revision(key: Key) = revisions.computeIfAbsent(key) { AtomicLong() }

    internal fun encodeSnapshotJson(listener: String, browseId: String, snapshot: Snapshot): String =
        json.encodeToString(
            StoredSnapshot(
                chronologyVersion = CHRONOLOGY_VERSION,
                listener = listener,
                browseId = browseId,
                checkedAt = snapshot.checkedAt,
                title = snapshot.title,
                subtitle = snapshot.subtitle,
                thumbnailUrl = snapshot.thumbnailUrl,
                owned = snapshot.owned,
                libraryPlaylistId = snapshot.library?.playlistId,
                librarySaved = snapshot.library?.saved,
                songs = snapshot.songs.map(StoredSong::from),
            ),
        )

    internal fun decodeSnapshotJson(raw: String, expectedListener: String, expectedBrowseId: String): Snapshot? {
        val stored = json.decodeFromString<StoredSnapshot>(raw)
        if (stored.schema != SCHEMA || stored.listener != expectedListener ||
            stored.browseId != expectedBrowseId
        ) return null
        val newestFirst = isNewestFirstPlaylist(expectedBrowseId)
        val decoded = stored.songs.map { it.toSong() }
        val ordered = when {
            stored.chronologyVersion < CHRONOLOGY_VERSION ->
                preservePlaylistAddedOrder(
                    null,
                    decoded.map { it.copy(playlistAddedOrdinal = null) },
                    newestFirst = newestFirst,
                )
            decoded.any { it.playlistAddedOrdinal == null } ->
                preservePlaylistAddedOrder(decoded, decoded, newestFirst = newestFirst)
            else -> decoded
        }
        val library = stored.libraryPlaylistId?.takeIf(String::isNotBlank)?.let { id ->
            stored.librarySaved?.let { saved -> LibraryState(id, saved) }
        }
        return Snapshot(
            songs = ordered,
            checkedAt = stored.checkedAt,
            title = stored.title,
            subtitle = stored.subtitle,
            thumbnailUrl = stored.thumbnailUrl,
            owned = stored.owned,
            library = library,
        )
    }

    private fun readLocked(context: Context, key: Key): Snapshot? {
        memoryGet(key)?.let { return it }
        if (!diskIoEnabled) return null
        val file = fileFor(context, key)
        if (!file.exists() || (file.length() <= 0L || file.length() > MAX_SNAPSHOT_BYTES)) return null
        return runCatching {
            val raw = AtomicFile(file).openRead().bufferedReader().use { it.readText() }
            val snapshot = decodeSnapshotJson(raw, key.listener, key.browseId) ?: return null
            memoryPut(key, snapshot)
            file.setLastModified(System.currentTimeMillis())
            snapshot
        }.getOrNull()
    }

    private fun writeLocked(context: Context, key: Key, snapshot: Snapshot) {
        val raw = encodeSnapshotJson(key.listener, key.browseId, snapshot)
        val bytes = raw.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_SNAPSHOT_BYTES) return
        if (!diskIoEnabled) {
            memoryPut(key, snapshot)
            return
        }
        val atomic = AtomicFile(fileFor(context, key))
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
            memoryPut(key, snapshot)
        } catch (e: Exception) {
            atomic.failWrite(output)
            throw e
        }
        prune(context)
    }

    private fun fileFor(context: Context, key: Key): File {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest((key.listener + "\u0000" + key.browseId).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(cacheDirectory(context), "$hash.json")
    }
    private fun cacheDirectory(context: Context) =
        File(context.filesDir, "playlist-snapshots").apply { mkdirs() }

    private fun prune(context: Context) {
        val files = cacheDirectory(context).listFiles().orEmpty()
            .filter { it.isFile }.sortedByDescending(File::lastModified)
        val now = System.currentTimeMillis()
        var size = 0L
        files.forEach { file ->
            size += file.length()
            if (now - file.lastModified() > MAX_IDLE_MS || size > MAX_CACHE_BYTES) {
                file.delete()
            }
        }
    }

    @Serializable
    private data class StoredSnapshot(
        val schema: Int = SCHEMA,
        val chronologyVersion: Int = 1,
        val listener: String,
        val browseId: String,
        val checkedAt: Long,
        val title: String? = null,
        val subtitle: String? = null,
        val thumbnailUrl: String? = null,
        val owned: Boolean? = null,
        val libraryPlaylistId: String? = null,
        val librarySaved: Boolean? = null,
        val songs: List<StoredSong>,
    )
    @Serializable
    private data class StoredArtist(val name: String, val browseId: String? = null)

    @Serializable
    private data class StoredSong(
        val videoId: String,
        val title: String,
        val artist: String,
        val thumbnailUrl: String? = null,
        val durationText: String? = null,
        val artistId: String? = null,
        val artists: List<StoredArtist> = emptyList(),
        val albumId: String? = null,
        val albumName: String? = null,
        val isVideo: Boolean = false,
        val isVideoOrigin: Boolean = false,
        val setVideoId: String? = null,
        val playlistAddedOrdinal: Long? = null,
        val trackNumber: Int? = null,
        val sourceQuality: String? = null,
        val sourceHiRes: Boolean = false,
        val isExplicit: Boolean? = null,
        val playbackSource: String? = null,
        val playbackSourceType: String? = null,
        val playbackSourceId: String? = null,
    ) {
        fun toSong(): Song = Song(
            videoId = videoId, title = title, artist = artist, thumbnailUrl = thumbnailUrl,
            durationText = durationText, artistId = artistId,
            artists = artists.map { ArtistRef(it.name, it.browseId) },
            albumId = albumId, albumName = albumName, isVideo = isVideo,
            isVideoOrigin = isVideoOrigin, setVideoId = setVideoId,
            playlistAddedOrdinal = playlistAddedOrdinal,
            trackNumber = trackNumber, sourceQuality = sourceQuality, sourceHiRes = sourceHiRes,
            isExplicit = isExplicit, playbackSource = playbackSource,
            playbackSourceType = playbackSourceType?.let {
                runCatching { PlaybackSourceType.valueOf(it) }.getOrNull()
            },
            playbackSourceId = playbackSourceId,
        )
        companion object {
            fun from(song: Song): StoredSong = StoredSong(
                videoId = song.videoId, title = song.title, artist = song.artist,
                thumbnailUrl = song.thumbnailUrl, durationText = song.durationText,
                artistId = song.artistId,
                artists = song.artists.map { StoredArtist(it.name, it.browseId) },
                albumId = song.albumId, albumName = song.albumName, isVideo = song.isVideo,
                isVideoOrigin = song.isVideoOrigin, setVideoId = song.setVideoId,
                playlistAddedOrdinal = song.playlistAddedOrdinal,
                trackNumber = song.trackNumber, sourceQuality = song.sourceQuality,
                sourceHiRes = song.sourceHiRes, isExplicit = song.isExplicit,
                playbackSource = song.playbackSource,
                playbackSourceType = song.playbackSourceType?.name,
                playbackSourceId = song.playbackSourceId,
            )
        }
    }
}

/** Limited, Wi-Fi-only revalidation of recently visited playlists. No audio downloads. */
class PlaylistSnapshotWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val auth = AuthStore(applicationContext)
        val account = auth.activeSession?.accountId ?: return Result.success()
        val profile = auth.resolvedActiveProfileId ?: return Result.success()
        val listener = "$account:$profile"
        PlaylistSnapshotCache.recentlyOpened(applicationContext, listener).forEach { browseId ->
            PlaylistSnapshotCache.requestSync(applicationContext, listener, browseId).join()
        }
        return Result.success()
    }
}
