package com.music.bitchord

import com.music.bitchord.data.sources.addon.AddonClient
import com.music.bitchord.data.sources.addon.AddonUrlCodec
import com.music.bitchord.data.sources.addon.DetectedFormat
import com.music.bitchord.data.sources.addon.SourceFormats
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AddonUrlCodecTest {

    @Test
    fun `encode and decode round-trip preserves token path`() {
        val url = "https://addon.example.com/tok_123/quality"
        val blob = AddonUrlCodec.encode(url)
        assertEquals(url, AddonUrlCodec.decode(blob))
        assertEquals(url, AddonUrlCodec.resolve(blob))
    }

    @Test
    fun `decode accepts raw json with url or baseUrl`() {
        assertEquals(
            "https://addon.example.com",
            AddonUrlCodec.decode("""{"url":"https://addon.example.com"}"""),
        )
        assertEquals(
            "https://addon.example.com/v2",
            AddonUrlCodec.decode("""{"baseUrl":"https://addon.example.com/v2"}"""),
        )
    }

    @Test
    fun `decode accepts padded standard base64 with whitespace`() {
        val standard = Base64.getEncoder()
            .encodeToString("""{"url":"https://addon.example.com/a+b/c"}""".toByteArray(Charsets.UTF_8))
        val wrapped = standard.chunked(12).joinToString("\n  ")
        assertEquals("https://addon.example.com/a+b/c", AddonUrlCodec.decode(wrapped))
    }

    @Test
    fun `decode accepts rechord-addon, legacy share links, fragments, and c query params`() {
        val url = "https://addon.example.com/tok"
        val blob = AddonUrlCodec.encode(url)
        assertEquals(url, AddonUrlCodec.decode("rechord-addon://$blob"))
        assertEquals(url, AddonUrlCodec.decode("bitchord-addon://$blob"))
        assertEquals(url, AddonUrlCodec.decode("rechord-addon://install?c=$blob&ref=share"))
        assertEquals(url, AddonUrlCodec.decode("https://share.example.com/addon#$blob"))
        assertEquals(url, AddonUrlCodec.decode("https://share.example.com/addon?c=$blob&utm=1"))
        val padded = Base64.getEncoder()
            .encodeToString("""{"url":"$url"}""".toByteArray(Charsets.UTF_8))
            .replace("=", "%3D")
            .replace("+", "%2B")
            .replace("/", "%2F")
        assertEquals(url, AddonUrlCodec.decode("https://share.example.com/addon?c=$padded"))
    }

    @Test
    fun `plain urls return null from decode and pass through resolve unchanged`() {
        val plain = "https://addon.example.com/manifest.json"
        assertNull(AddonUrlCodec.decode(plain))
        assertEquals(plain, AddonUrlCodec.resolve(plain))
    }

    @Test
    fun `normalizeBase decodes share blobs and strips manifest suffix`() {
        val blob = AddonUrlCodec.encode("https://addon.example.com/tok/manifest.json")
        assertEquals("https://addon.example.com/tok", AddonClient.normalizeBase("rechord-addon://$blob"))
    }

    @Test
    fun `decode rejects non-http schemes`() {
        val jsBlob = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"url":"javascript:alert(1)"}""".toByteArray(Charsets.UTF_8))
        val fileBlob = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"url":"file:///etc/passwd"}""".toByteArray(Charsets.UTF_8))
        assertNull(AddonUrlCodec.decode(jsBlob))
        assertNull(AddonUrlCodec.decode(fileBlob))
        assertNull(AddonUrlCodec.decode("""{"url":"ftp://example.com/addon"}"""))
    }

    @Test
    fun `identify refuses encoded public cleartext http share blob when cleartext is disallowed`() = runBlocking {
        val blob = AddonUrlCodec.encode("http://public-addon.example.com")
        val result = SourceFormats.identify("rechord-addon://$blob", cleartextAllowed = { false }).getOrThrow()
        assertTrue("expected Unsupported, got $result", result is DetectedFormat.Unsupported)
        val reason = (result as DetectedFormat.Unsupported).reason
        assertTrue(reason, reason.contains("HTTPS"))
    }
}
