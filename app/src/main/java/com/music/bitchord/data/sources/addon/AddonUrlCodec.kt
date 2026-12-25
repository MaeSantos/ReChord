package com.music.bitchord.data.sources.addon

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Base64

/**
 * Encodes and decodes portable addon share blobs.
 *
 * Accepts raw JSON (`{"url":"..."}` / `{"baseUrl":"..."}`), standard or
 * URL-safe base64 (padded or unpadded), and share links carrying the blob in
 * `rechord-addon://`, `bitchord-addon://`, `#<blob>`, or `?c=<blob>`. Plain
 * URLs pass through [resolve] unchanged, and non-`http(s)` decoded URLs are
 * rejected.
 */
object AddonUrlCodec {

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
    }

    private val SHARE_PREFIXES = listOf("rechord-addon://", "bitchord-addon://")
    private val BASE64_CHARS = Regex("^[A-Za-z0-9+/_-]+$")

    /** Unpadded base64url encoding of `{"url":"<trimmed>"}`. */
    fun encode(baseUrl: String): String {
        val payload = JsonObject(mapOf("url" to JsonPrimitive(baseUrl.trim()))).toString()
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(payload.toByteArray(Charsets.UTF_8))
    }

    /**
     * Decodes a share blob, share link, or JSON snippet into an `http(s)` URL,
     * or returns `null` when [raw] is a plain URL or not a valid share payload.
     */
    fun decode(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) return extractHttpUrl(trimmed)

        val candidates = extractPayloadCandidates(trimmed)
        for (candidate in candidates) {
            decodeBase64Payload(candidate)?.let { return it }
        }
        return null
    }

    /** Returns the decoded URL if [raw] is a share blob, otherwise [raw]. */
    fun resolve(raw: String): String = decode(raw) ?: raw

    private fun extractPayloadCandidates(trimmed: String): List<String> {
        val out = ArrayList<String>(3)

        val matchedPrefix = SHARE_PREFIXES.firstOrNull { trimmed.startsWith(it, ignoreCase = true) }
        if (matchedPrefix != null) {
            val rest = trimmed.substring(matchedPrefix.length).trim()
            extractQueryParamC(rest)?.let(out::add)
            val fragment = rest.substringAfter('#', "").trim()
            if (fragment.isNotEmpty()) out.add(fragment)
            val body = rest.substringBefore('?').substringBefore('#').trim().trim('/')
            if (body.isNotEmpty()) out.add(body)
            return out
        }

        if (trimmed.contains("://")) {
            extractQueryParamC(trimmed)?.let(out::add)
            val fragment = trimmed.substringAfter('#', "").trim()
            if (fragment.isNotEmpty()) out.add(fragment)
            return out
        }

        out.add(trimmed)
        return out
    }

    private fun extractQueryParamC(input: String): String? {
        val query = input.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq).equals("c", ignoreCase = true)) {
                val value = pair.substring(eq + 1).trim()
                if (value.isNotEmpty()) return value
            }
        }
        return null
    }

    private fun decodeBase64Payload(candidate: String): String? {
        val unescaped = decodePercentEscapes(candidate)
        val compact = unescaped.replace(Regex("\\s+"), "").trimEnd('=')
        if (compact.isEmpty() || compact.length % 4 == 1 || !BASE64_CHARS.matches(compact)) {
            return null
        }
        val standard = compact.replace('-', '+').replace('_', '/')
        val padded = when (standard.length % 4) {
            2 -> "$standard=="
            3 -> "$standard="
            else -> standard
        }
        val decoded = runCatching {
            String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
        }.getOrNull() ?: return null
        return extractHttpUrl(decoded)
    }

    /** Decodes `%XX` escapes without converting literal base64 `+` characters into spaces. */
    private fun decodePercentEscapes(input: String): String {
        if ('%' !in input) return input
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            if (input[i] == '%' && i + 2 < input.length) {
                val hi = Character.digit(input[i + 1], 16)
                val lo = Character.digit(input[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.append(((hi shl 4) or lo).toChar())
                    i += 3
                    continue
                }
            }
            out.append(input[i])
            i++
        }
        return out.toString()
    }

    private fun extractHttpUrl(jsonText: String): String? {
        val obj = runCatching { json.parseToJsonElement(jsonText) as? JsonObject }.getOrNull()
            ?: return null
        val candidate = ((obj["url"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["baseUrl"] as? JsonPrimitive)?.contentOrNull)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        val parsed = candidate.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        return candidate
    }
}
