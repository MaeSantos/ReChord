package com.music.bitchord.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PeqProfileParserTest {

    @Test
    fun parsesAutoEqAndSquigLinkTxt() {
        val raw = """
            # AutoEQ preset for Demo IEM
            Preamp: -6.2 dB
            Filter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.71
            Filter 2: ON PK Fc 250 Hz Gain -2.1 dB Q 1.41
            Filter 3: OFF PK Fc 500 Hz Gain 8.0 dB Q 2.0
            Filter 4: ON PEQ Fc 3.2 kHz Gain 3.4 dB Q 2.50
            Filter 5: ON HSC Fc 10000 Hz Gain -1.5 dB Q 0.70
        """.trimIndent()

        val result = PeqProfileParser.parse("\uFEFF$raw", fallbackName = "Demo IEM")
        val success = assertIs<PeqParseResult.Success>(result)
        assertEquals(1, success.profiles.size)
        val profile = success.profiles.single()
        assertEquals("Demo IEM", profile.name)
        assertEquals(-6.2f, profile.preampDb, 0.01f)
        assertEquals(4, profile.bands.size)

        assertEquals(FilterKind.LOW_SHELF, profile.bands[0].kind)
        assertEquals(105f, profile.bands[0].frequencyHz, 0.01f)
        assertEquals(5.5f, profile.bands[0].gainDb, 0.01f)
        assertEquals(0.71f, profile.bands[0].q, 0.01f)

        assertEquals(FilterKind.BELL, profile.bands[1].kind)
        assertEquals(250f, profile.bands[1].frequencyHz, 0.01f)
        assertEquals(-2.1f, profile.bands[1].gainDb, 0.01f)

        assertEquals(FilterKind.BELL, profile.bands[2].kind)
        assertEquals(3200f, profile.bands[2].frequencyHz, 0.01f)
        assertEquals(3.4f, profile.bands[2].gainDb, 0.01f)

        assertEquals(FilterKind.HIGH_SHELF, profile.bands[3].kind)
        assertEquals(10_000f, profile.bands[3].frequencyHz, 0.01f)
        assertEquals(-1.5f, profile.bands[3].gainDb, 0.01f)
    }

    @Test
    fun parsesPowerampJsonArrayAndSingleObject() {
        val json = """
            [
              {
                "name": "Harman Target",
                "preamp": -4.5,
                "bands": [
                  { "type": 4, "frequency": 90, "q": 0.71, "gain": 4.0 },
                  { "type": 3, "frequency": 1500, "q": 1.8, "gain": -1.5 },
                  { "type": 5, "frequency": 8000, "q": 0.7, "gain": 2.0 },
                  { "type": 0, "frequency": 12000, "q": 0.7, "gain": 0.0 }
                ]
              }
            ]
        """.trimIndent()

        val result = PeqProfileParser.parse(json, fallbackName = "Fallback")
        val success = assertIs<PeqParseResult.Success>(result)
        assertEquals(1, success.profiles.size)
        val profile = success.profiles.single()
        assertEquals("Harman Target", profile.name)
        assertEquals(-4.5f, profile.preampDb, 0.01f)
        assertEquals(3, profile.bands.size)
        assertEquals(FilterKind.LOW_SHELF, profile.bands[0].kind)
        assertEquals(FilterKind.BELL, profile.bands[1].kind)
        assertEquals(FilterKind.HIGH_SHELF, profile.bands[2].kind)
    }

    @Test
    fun clampsExtremeValuesAndCapsAt20Bands() {
        val lines = buildString {
            appendLine("Preamp: -99 dB")
            for (i in 1..25) {
                appendLine("Filter $i: ON PK Fc ${i * 1000} Hz Gain 50 dB Q 0.01")
            }
        }
        val result = PeqProfileParser.parse(lines, fallbackName = "Huge")
        val success = assertIs<PeqParseResult.Success>(result)
        val profile = success.profiles.single()
        assertEquals(-24f, profile.preampDb, 0.01f)
        assertEquals(MAX_PARAMETRIC_BANDS, profile.bands.size)
        assertTrue(profile.bands.all { it.frequencyHz in 20f..20_000f })
        assertTrue(profile.bands.all { it.gainDb == 24f })
        assertTrue(profile.bands.all { it.q == 0.1f })
    }

    @Test
    fun rejectsEmptyOrMalformedInput() {
        assertIs<PeqParseResult.Failure>(PeqProfileParser.parse("   "))
        assertIs<PeqParseResult.Failure>(PeqProfileParser.parse("just random text with no filters"))
        assertIs<PeqParseResult.Failure>(PeqProfileParser.parse("{ broken json"))
    }
}
