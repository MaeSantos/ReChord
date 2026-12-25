package com.music.bitchord.playback

import android.os.SystemClock
import com.music.bitchord.data.model.StopAfterTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

/**
 * Sleep timer. Holds a deadline; [PlaybackService] watches it and pauses
 * playback once it passes.
 *
 * A deadline rather than a countdown: nothing has to tick for the timer to
 * stay accurate, so it survives the player UI being dismissed, and any
 * observer can work out how long is left for itself. elapsedRealtime, not
 * wall clock, so changing the system time can't cut a timer short.
 */
object SleepTimer {

    /** Deadline on [SystemClock.elapsedRealtime], or null when no timer is set. */
    val deadline = MutableStateFlow<Long?>(null)

    /** The preset that was chosen, so the picker can tick it. Null when off. */
    val minutes = MutableStateFlow<Int?>(null)

    /**
     * Pause when the current track ends instead of after a fixed wait.
     *
     * Deliberately not expressed as a deadline of "duration minus position":
     * seeking, crossfade and a queue that reorders itself would all leave that
     * number wrong, whereas the track ending is an event the player reports.
     */
    val afterTrack = MutableStateFlow(false)

    /**
     * Pause once a specific queue track finishes instead of the current track
     * or a fixed duration. Mutually exclusive with [deadline] and [afterTrack].
     */
    val stopAfterTrack = MutableStateFlow<StopAfterTrack?>(null)

    /** Durations offered in the picker. */
    val PRESETS = listOf(15, 30, 45, 60)

    /** The custom picker moves in steps this size, from one step up to [MAX_MINUTES]. */
    const val STEP_MINUTES = 5

    /** Longest custom duration: twelve hours. */
    const val MAX_MINUTES = 720

    /** The custom duration a slider at [fraction] (0..1) of its travel stands for. */
    fun minutesAt(fraction: Float): Int {
        val raw = STEP_MINUTES + fraction.coerceIn(0f, 1f) * (MAX_MINUTES - STEP_MINUTES)
        return (raw / STEP_MINUTES).roundToInt() * STEP_MINUTES
    }

    /** Where [minutes] sits along the custom slider, the inverse of [minutesAt]. */
    fun fractionOf(minutes: Int): Float =
        (minutes - STEP_MINUTES).toFloat() / (MAX_MINUTES - STEP_MINUTES)

    /** True when either "after current track" or a specific queue track stop is armed. */
    val hasTrackStop: Boolean get() = afterTrack.value || stopAfterTrack.value != null

    /** Whether any kind of timer is currently armed. */
    val isRunning: Boolean get() = deadline.value != null || hasTrackStop

    fun start(minutes: Int) {
        afterTrack.value = false
        stopAfterTrack.value = null
        this.minutes.value = minutes
        deadline.value = SystemClock.elapsedRealtime() + minutes * 60_000L
    }

    /** Pause once the track playing right now finishes. */
    fun startAfterTrack() {
        minutes.value = null
        deadline.value = null
        stopAfterTrack.value = null
        afterTrack.value = true
    }

    /** Pause once [target] finishes playing. */
    fun startAfterTrack(target: StopAfterTrack) {
        minutes.value = null
        deadline.value = null
        afterTrack.value = false
        stopAfterTrack.value = target
    }

    /** Whether [mediaId]/[queueEntryId] is the currently selected queue stopping point. */
    fun matchesStopAfterTrack(mediaId: String?, queueEntryId: String?): Boolean =
        stopAfterTrack.value?.matches(mediaId, queueEntryId) == true

    /** Whether playback should stop once the track identified by [mediaId]/[queueEntryId] finishes. */
    fun shouldStopAfter(mediaId: String?, queueEntryId: String?): Boolean =
        afterTrack.value || matchesStopAfterTrack(mediaId, queueEntryId)

    /** Clears [stopAfterTrack] if the selected entry is no longer present in the live queue. */
    fun reconcileQueue(entries: Sequence<Pair<String, String?>>) {
        val target = stopAfterTrack.value ?: return
        if (entries.none { (mediaId, entryId) -> target.matches(mediaId, entryId) }) {
            stopAfterTrack.value = null
        }
    }

    fun cancel() {
        minutes.value = null
        deadline.value = null
        afterTrack.value = false
        stopAfterTrack.value = null
    }

    /** How long is left, or null when no timer is running. */
    fun remainingMs(): Long? =
        deadline.value?.let { (it - SystemClock.elapsedRealtime()).coerceAtLeast(0L) }

    /** Duration of the volume fade-out before playback stops (30 seconds). */
    const val FADE_OUT_DURATION_MS = 30_000L

    /**
     * Volume multiplier (0.0f..1.0f) for [remainingMs] milliseconds before deadline.
     * When fade is active and under [fadeDurationMs], volume decreases linearly to 0.
     */
    fun calculateFadeVolume(
        remainingMs: Long,
        fadeDurationMs: Long = FADE_OUT_DURATION_MS,
        fadeOutEnabled: Boolean = true,
    ): Float {
        if (!fadeOutEnabled || remainingMs >= fadeDurationMs) return 1f
        if (remainingMs <= 0L || fadeDurationMs <= 0L) return 0f
        return (remainingMs.toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)
    }
}
