package com.music.bitchord.playback.queue

import androidx.media3.common.MediaItem
import com.music.bitchord.playback.smart.SmartQueueOrderer
import com.music.bitchord.playback.smart.TrackAnalysis

/**
 * Reorders upcoming items in [SessionQueue] by BPM and musical key using [SmartQueueOrderer],
 * keeping [PlaybackService] under its line budget and routing all mutations through the active
 * player's single main-thread queue owner.
 *
 * Guardrails:
 * - Never reorders intact single-album queues (preserving gapless album playback).
 * - Never touches the currently playing track or history before it.
 * - Uses only already-cached [TrackAnalysis] entries (zero decoding / zero CPU spike).
 */
internal object SmartQueueOrderingHelper {

    /**
     * Reorders upcoming items after `player.currentMediaItemIndex` when [sessionQueue] holds a
     * non-album queue with at least 2 analyzed upcoming tracks. Returns `true` if any item moved.
     */
    fun reorderUpcoming(
        sessionQueue: SessionQueue,
        analysisFor: (String) -> TrackAnalysis?,
    ): Boolean {
        val player = sessionQueue.player ?: return false
        val count = player.mediaItemCount
        val currentIdx = player.currentMediaItemIndex
        val startIdx = currentIdx + 1
        if (currentIdx < 0 || startIdx >= count - 1) return false

        val currentItem = player.getMediaItemAt(currentIdx)
        val upcomingItems = ArrayList<MediaItem>(count - startIdx)
        for (i in startIdx until count) {
            upcomingItems += player.getMediaItemAt(i)
        }

        if (isIntactSingleAlbum(currentItem, upcomingItems)) return false

        val anchorAnalysis = analysisFor(currentItem.mediaId)
        val entries = upcomingItems.map { item ->
            SmartQueueOrderer.Entry(item = item, analysis = analysisFor(item.mediaId))
        }
        val desired = SmartQueueOrderer.order(anchorAnalysis, entries)
        if (desired.size != upcomingItems.size) return false

        var moved = false
        for (targetOffset in desired.indices) {
            val wanted = desired[targetOffset]
            val targetIdx = startIdx + targetOffset
            if (player.getMediaItemAt(targetIdx) === wanted) continue
            var foundIdx = -1
            for (scan in (targetIdx + 1) until count) {
                if (player.getMediaItemAt(scan) === wanted) {
                    foundIdx = scan
                    break
                }
            }
            if (foundIdx > targetIdx) {
                player.moveMediaItem(foundIdx, targetIdx)
                moved = true
            }
        }
        return moved
    }

    /**
     * Returns true when the current track and all upcoming tracks share the exact same non-blank
     * album title — protecting gapless album playback from being scrambled.
     */
    internal fun isIntactSingleAlbum(current: MediaItem, upcoming: List<MediaItem>): Boolean {
        val album = current.mediaMetadata.albumTitle?.toString()?.trim().orEmpty()
        if (album.isBlank()) return false
        return upcoming.all { it.mediaMetadata.albumTitle?.toString()?.trim() == album }
    }
}
