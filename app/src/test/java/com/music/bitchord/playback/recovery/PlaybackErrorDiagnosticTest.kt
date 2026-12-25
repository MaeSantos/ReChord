package com.music.bitchord.playback.recovery

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackErrorDiagnosticTest {
    @Test
    fun manifestReopenUsesConciseLabelWithoutStackTrace() {
        val outcome = PlaybackErrorRecovery.DiagnosticOutcome.MANIFEST_REOPEN
        assertFalse(PlaybackErrorRecovery.shouldAttachStackTrace(outcome))
        assertEquals(
            "Playback reopened as application/dash+xml (error 3003)",
            PlaybackErrorRecovery.formatDiagnosticLabel(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                outcome,
                detail = MimeTypes.APPLICATION_MPD,
            ),
        )
        assertEquals(
            "Playback reopened as manifest (error 3003)",
            PlaybackErrorRecovery.formatDiagnosticLabel(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                outcome,
                detail = null,
            ),
        )
    }

    @Test
    fun youtubeFallbackUsesConciseLabelWithoutStackTrace() {
        val outcome = PlaybackErrorRecovery.DiagnosticOutcome.YOUTUBE_FALLBACK
        assertFalse(PlaybackErrorRecovery.shouldAttachStackTrace(outcome))
        assertEquals(
            "Playback switched to YouTube fallback (error 3003)",
            PlaybackErrorRecovery.formatDiagnosticLabel(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                outcome,
            ),
        )
    }

    @Test
    fun realPlaybackErrorPreservesLabelAndStackTrace() {
        val outcome = PlaybackErrorRecovery.DiagnosticOutcome.REAL_ERROR
        assertTrue(PlaybackErrorRecovery.shouldAttachStackTrace(outcome))
        assertEquals(
            "Playback error 3003",
            PlaybackErrorRecovery.formatDiagnosticLabel(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                outcome,
            ),
        )
    }
}
