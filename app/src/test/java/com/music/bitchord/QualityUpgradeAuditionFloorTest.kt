package com.music.bitchord

import com.music.bitchord.playback.upgrade.QualityUpgradeController
import org.junit.Assert.assertEquals
import org.junit.Test

class QualityUpgradeAuditionFloorTest {

    @Test
    fun `partial buffer requires full 1 MiB proven load floor`() {
        assertEquals(
            QualityUpgradeController.MIN_PROVEN_LOAD_BYTES,
            QualityUpgradeController.provenLoadFloorBytes(
                bufferedPercentage = 99,
                durationMs = 30_000L,
                positionMs = 0L,
            ),
        )
    }

    @Test
    fun `unknown duration requires full 1 MiB proven load floor`() {
        assertEquals(
            QualityUpgradeController.MIN_PROVEN_LOAD_BYTES,
            QualityUpgradeController.provenLoadFloorBytes(
                bufferedPercentage = 100,
                durationMs = 0L,
                positionMs = 0L,
            ),
        )
    }

    @Test
    fun `fully buffered short interlude scales floor to 32 kbps remaining audio`() {
        assertEquals(
            112_000L,
            QualityUpgradeController.provenLoadFloorBytes(
                bufferedPercentage = 100,
                durationMs = 30_000L,
                positionMs = 2_000L,
            ),
        )
    }

    @Test
    fun `fully buffered long track caps floor at 1 MiB`() {
        assertEquals(
            QualityUpgradeController.MIN_PROVEN_LOAD_BYTES,
            QualityUpgradeController.provenLoadFloorBytes(
                bufferedPercentage = 100,
                durationMs = 300_000L,
                positionMs = 0L,
            ),
        )
    }

    @Test
    fun `fully buffered end-of-track tail clamps floor at 16 KiB`() {
        assertEquals(
            QualityUpgradeController.MIN_FULLY_BUFFERED_LOAD_BYTES,
            QualityUpgradeController.provenLoadFloorBytes(
                bufferedPercentage = 100,
                durationMs = 200_000L,
                positionMs = 198_000L,
            ),
        )
    }
}
