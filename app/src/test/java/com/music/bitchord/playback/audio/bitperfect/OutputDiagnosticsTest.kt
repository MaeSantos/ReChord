package com.music.bitchord.playback.audio.bitperfect

import com.music.bitchord.data.settings.BitPerfectMode
import com.music.bitchord.playback.audio.bitperfect.route.RouteCandidate
import com.music.bitchord.playback.audio.bitperfect.route.RoutePlan
import com.music.bitchord.playback.audio.bitperfect.route.RouteSkip
import com.music.bitchord.playback.audio.bitperfect.route.RouteStep
import com.music.bitchord.playback.audio.bitperfect.route.SkipReason
import com.music.bitchord.playback.audio.bitperfect.usb.UsbdacTelemetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputDiagnosticsTest {
    @Test
    fun nativeMessageSplitsReasonFromAttempts() {
        val (reason, attempts) = OutputDiagnostics.splitNative("USB startup timed out | c0:44100/24/alt1=USB error@set-rate;")
        assertEquals("USB startup timed out", reason)
        assertEquals("c0:44100/24/alt1=USB error@set-rate;", attempts)
        assertEquals("USB rate not offered" to null, OutputDiagnostics.splitNative("USB rate not offered"))
    }

    @Test
    fun sanitizeKeepsFixedCodesAndBoundsLength() {
        assertEquals("a1:b;c", OutputDiagnostics.sanitize("a1:b;c\n?#<>"))
        assertFalse(OutputDiagnostics.sanitize("user@example <tag> \u0000 é").contains("<"))
        assertEquals(10, OutputDiagnostics.sanitize("a".repeat(100), 10).length)
    }

    @Test
    fun openFailureLineNamesCodeKindAndAttempts() {
        val cause = IllegalStateException("usb_x | c0:96000/24/alt2=USB clock rate could not be verified@clock-valid;")
        val error = BitPerfectTransportException("unsupported", cause, FailureKind.IO, awaitsHandback = true)
        val line = OutputDiagnostics.openFailureLine(BitPerfectDriver.USB_DIRECT, 96_000, 24, false, error)
        assertTrue(line.contains("USB_DIRECT 96000Hz/24bit convert=no"))
        assertTrue(line.contains("code=unsupported, kind=IO, awaitsHandback=yes"))
        assertTrue(line.contains("attempts=c0:96000/24/alt2=USB clock rate could not be verified@clock-valid;"))
    }

    @Test
    fun fallbackNoteUsesFirstFaultOrErrorClass() {
        val fault = FaultNote(1_000, "USB_DIRECT", "IO", "USB worker failed")
        val error = BitPerfectTransportException("x", kind = FailureKind.IO)
        assertEquals(
            "fell back to normal output 640 ms after the first fault: driver=USB_DIRECT, kind=IO, code=USB worker failed",
            fallbackNote(fault, error, 1_640),
        )
        assertTrue(fallbackNote(null, error, 5).contains("kind=IO"))
    }

    @Test
    fun androidUsbDetailNamesMixerStatusRatesAndVolume() {
        val line = OutputDiagnostics.androidUsbDetail(
            usbIds = "20b1:3008",
            mixerStatus = "bitperfect 0 of 2",
            mixer = null,
            encodings = listOf("float", "32"),
            profiles = listOf("32@44100,48000,88200"),
            directDepths = setOf(32, 24),
            opened = 32,
            rateListed = "yes",
            volume = "7/15",
            guardEngaged = false,
        )
        assertEquals(
            "android usb usb=20b1:3008, mixer=bitperfect 0 of 2, encodings=[float,32], " +
                "profiles=[32@44100,48000,88200], directDepths=[24,32], opened=32, rateListed=yes, volume=7/15, " +
                "mediaGuard=off",
            line,
        )
    }

    @Test
    fun underrunLinesAreReportedOnFirstAndOnGrowth() {
        assertFalse(OutputDiagnostics.shouldReportUnderruns(0, 0))
        assertTrue(OutputDiagnostics.shouldReportUnderruns(1, 0))
        assertFalse(OutputDiagnostics.shouldReportUnderruns(3, 1))
        assertTrue(OutputDiagnostics.shouldReportUnderruns(6, 1))
        assertEquals(
            "AudioTrack underruns: 2 on DIRECT_PCM 44100Hz/24bit, 120 ms after open",
            OutputDiagnostics.audioTrackUnderrunLine("DIRECT_PCM", 44_100, 24, 2, 120),
        )
    }

    @Test
    fun slowStartLineSplitsTheWait() {
        assertEquals(
            "slow start: USB_DIRECT took 1916 ms from open to first audio " +
                "(open to play 600 ms, play to audio 1316 ms, lead-in silence 500 ms)",
            OutputDiagnostics.slowStartLine("USB_DIRECT", 1916, 600, 1316, 500),
        )
    }

    @Test
    fun encodingNamesAreBitsOrFloat() {
        assertEquals("16", OutputDiagnostics.encodingName(android.media.AudioFormat.ENCODING_PCM_16BIT))
        assertEquals("float", OutputDiagnostics.encodingName(android.media.AudioFormat.ENCODING_PCM_FLOAT))
        assertEquals("24", OutputDiagnostics.encodingName(21))
        assertEquals("32", OutputDiagnostics.encodingName(22))
        assertEquals("x99", OutputDiagnostics.encodingName(99))
    }

    @Test
    fun snapshotIsEmptyUntilAnOpenHappens() {
        OutputDiagnostics.resetForTest()
        assertEquals("", OutputDiagnostics.snapshot())
        OutputDiagnostics.noteOpened(BitPerfectDriver.USB_DIRECT, "USB_DIRECT usb=1234:abcd")
        assertTrue(OutputDiagnostics.snapshot().contains("opens: USB_DIRECT 1"))
        assertTrue(OutputDiagnostics.snapshot().contains("last open: USB_DIRECT usb=1234:abcd"))
        OutputDiagnostics.resetForTest()
    }

    @Test
    fun usbIdsFormatAsFourDigitLowercaseHex() {
        assertEquals("0001", UsbdacTelemetry.hex4(1))
        assertEquals("152a", UsbdacTelemetry.hex4(0x152a))
        assertEquals("8750", UsbdacTelemetry.hex4(0x8750))
    }
    @Test
    fun theLadderListsEveryStepWithItsReason() {
        val plan = RoutePlan(
            BitPerfectMode.USB_DIRECT,
            listOf(
                RouteStep.Skip(RouteSkip(BitPerfectDriver.USB_DIRECT, SkipReason.PERMISSION_NEEDED)),
                RouteStep.Skip(RouteSkip(BitPerfectDriver.DIRECT_PCM, SkipReason.UNSUPPORTED, bits = 24)),
                RouteStep.Try(RouteCandidate(BitPerfectDriver.DIRECT_PCM, "android:7", 44_100, 2, 32, false)),
                RouteStep.Try(RouteCandidate(BitPerfectDriver.USB_DIRECT, "usb", 44_100, 2, 16, true)),
            ),
        )
        assertEquals(
            listOf("USB_DIRECT:PERMISSION_NEEDED", "DIRECT_PCM:UNSUPPORTED@24b", "DIRECT_PCM@44100/32", "USB_DIRECT@44100/16c"),
            OutputDiagnostics.ladder(plan),
        )
    }

    @Test
    fun normalOutputWithADacAttachedSaysWhyInFixedCodesAndIsWrittenOncePerCause() {
        OutputDiagnostics.resetForTest()
        com.music.bitchord.data.AppDiagnostics.resetUsbForTest()
        val line = OutputDiagnostics.normalWithDacLine(
            reason = "no output of the plan can open", configured = "USB_ANDROID", effective = "OFF",
            picked = "PHONE", newest = "USB", sdk = 34, androidListed = false, directPermission = null,
            ladder = listOf("ANDROID_MIXER:UNSUPPORTED", "DIRECT_PCM:FAILED@24b"),
        )
        assertEquals(
            "normal output with a DAC attached: reason=no output of the plan can open, configured=USB_ANDROID, " +
                "effective=OFF, picked=PHONE, newest=USB, sdk=34, androidUsbListed=no, directPermission=unknown, " +
                "ladder=ANDROID_MIXER:UNSUPPORTED;DIRECT_PCM:FAILED@24b",
            line,
        )
        OutputDiagnostics.recordOnce(line)
        OutputDiagnostics.recordOnce(line)
        assertEquals(1, com.music.bitchord.data.AppDiagnostics.usbSection().lines().count { it.contains("normal output with a DAC attached") })
    }

    @Test
    fun theLineSaysWhatAndroidAnsweredForTheAndroidSteps() {
        val detail = OutputDiagnostics.androidSkipDetail(
            mixerStatus = "bitperfect 0 of 3", mixerHasFormat = false,
            directProbe = linkedMapOf(16 to false, 24 to false, 32 to true), activeRoute = "PHONE",
        )
        assertEquals("mixer bitperfect 0 of 3|mixerFormat no|probe 16=no 24=no 32=yes|route PHONE", detail)
        val line = OutputDiagnostics.normalWithDacLine(
            reason = "no output of the plan can open", configured = "USB_ANDROID", effective = "USB_ANDROID",
            picked = "none", newest = "USB", sdk = 37, androidListed = true, directPermission = false,
            ladder = listOf("ANDROID_MIXER:UNSUPPORTED", "DIRECT_PCM:UNSUPPORTED"), android = detail,
        )
        assertTrue(line.endsWith(", android=$detail"))
    }

    @Test
    fun theAndroidDetailSaysUnknownWhereAndroidWasNotAsked() {
        assertEquals(
            "mixer unavailable (api)|mixerFormat unknown|probe none|route USB",
            OutputDiagnostics.androidSkipDetail("unavailable (api)", null, emptyMap(), "USB"),
        )
    }
}
