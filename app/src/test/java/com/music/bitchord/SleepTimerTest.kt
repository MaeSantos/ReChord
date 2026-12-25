package com.music.bitchord

import com.music.bitchord.data.model.StopAfterTrack
import com.music.bitchord.playback.SleepTimer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SleepTimerTest {

    @Before
    fun setUp() {
        SleepTimer.cancel()
    }

    @After
    fun tearDown() {
        SleepTimer.cancel()
    }

    @Test
    fun `startAfterTrack with specific target arms stopAfterTrack and clears other modes`() {
        SleepTimer.startAfterTrack()
        assertTrue(SleepTimer.afterTrack.value)

        val target = StopAfterTrack(mediaId = "vid-2", queueEntryId = "entry-2", title = "Second Song")
        SleepTimer.startAfterTrack(target)

        assertFalse(SleepTimer.afterTrack.value)
        assertNull(SleepTimer.minutes.value)
        assertNull(SleepTimer.deadline.value)
        assertEquals(target, SleepTimer.stopAfterTrack.value)
        assertTrue(SleepTimer.hasTrackStop)
        assertTrue(SleepTimer.isRunning)
    }

    @Test
    fun `shouldStopAfter matches only the selected queue entry and disambiguates duplicates`() {
        val target = StopAfterTrack(mediaId = "dup-song", queueEntryId = "entry-b", title = "Duplicate")
        SleepTimer.startAfterTrack(target)

        assertFalse(SleepTimer.shouldStopAfter("other-song", "entry-a"))
        assertFalse(SleepTimer.shouldStopAfter("dup-song", "entry-a"))
        assertTrue(SleepTimer.shouldStopAfter("dup-song", "entry-b"))
        assertTrue(SleepTimer.matchesStopAfterTrack("dup-song", "entry-b"))
        assertFalse(SleepTimer.matchesStopAfterTrack("dup-song", "entry-a"))
    }

    @Test
    fun `matches falls back to mediaId when queueEntryId is absent`() {
        val targetWithoutEntry = StopAfterTrack(mediaId = "vid-1", queueEntryId = null, title = "Track One")
        SleepTimer.startAfterTrack(targetWithoutEntry)

        assertTrue(SleepTimer.shouldStopAfter("vid-1", "entry-any"))
        assertTrue(SleepTimer.shouldStopAfter("vid-1", null))
        assertFalse(SleepTimer.shouldStopAfter("vid-2", null))

        val targetWithEntry = StopAfterTrack(mediaId = "vid-1", queueEntryId = "entry-1", title = "Track One")
        SleepTimer.startAfterTrack(targetWithEntry)
        assertTrue(SleepTimer.shouldStopAfter("vid-1", null))
        assertFalse(SleepTimer.shouldStopAfter(null, "entry-1"))
    }

    @Test
    fun `switching to after current track or cancelling clears stopAfterTrack`() {
        val target = StopAfterTrack(mediaId = "vid-3", queueEntryId = "entry-3", title = "Third")
        SleepTimer.startAfterTrack(target)

        SleepTimer.startAfterTrack()
        assertNull(SleepTimer.stopAfterTrack.value)
        assertTrue(SleepTimer.afterTrack.value)
        assertTrue(SleepTimer.shouldStopAfter("any-song", "any-entry"))

        SleepTimer.startAfterTrack(target)
        SleepTimer.cancel()
        assertNull(SleepTimer.stopAfterTrack.value)
        assertFalse(SleepTimer.afterTrack.value)
        assertFalse(SleepTimer.hasTrackStop)
        assertFalse(SleepTimer.isRunning)
    }

    @Test
    fun `changing selected stopping track replaces previous target`() {
        val first = StopAfterTrack(mediaId = "vid-1", queueEntryId = "entry-1", title = "First")
        val second = StopAfterTrack(mediaId = "vid-2", queueEntryId = "entry-2", title = "Second")

        SleepTimer.startAfterTrack(first)
        SleepTimer.startAfterTrack(second)

        assertEquals(second, SleepTimer.stopAfterTrack.value)
        assertFalse(SleepTimer.shouldStopAfter("vid-1", "entry-1"))
        assertTrue(SleepTimer.shouldStopAfter("vid-2", "entry-2"))
    }

    @Test
    fun `reconcileQueue preserves target on reorder and clears when removed`() {
        val target = StopAfterTrack(mediaId = "vid-2", queueEntryId = "entry-2", title = "Second")
        SleepTimer.startAfterTrack(target)

        // Reordered queue still contains the target entry
        SleepTimer.reconcileQueue(sequenceOf("vid-3" to "entry-3", "vid-2" to "entry-2", "vid-1" to "entry-1"))
        assertEquals(target, SleepTimer.stopAfterTrack.value)

        // Removing the target entry clears stopAfterTrack
        SleepTimer.reconcileQueue(sequenceOf("vid-3" to "entry-3", "vid-1" to "entry-1"))
        assertNull(SleepTimer.stopAfterTrack.value)
    }

    @Test
    fun `reconcileQueue clears target when queue becomes empty`() {
        val target = StopAfterTrack(mediaId = "vid-1", queueEntryId = "entry-1", title = "Only")
        SleepTimer.startAfterTrack(target)

        SleepTimer.reconcileQueue(emptySequence())
        assertNull(SleepTimer.stopAfterTrack.value)
    }
}
