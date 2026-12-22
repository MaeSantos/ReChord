package com.my.kizzy.rpc

import com.my.kizzy.gateway.entities.Properties
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.util.logging.Logger

@Serializable
private data class ExternalAssetRequest(
    val urls: List<String>,
)

@Serializable
private data class ExternalAssetResponse(
    val url: String? = null,
    @SerialName("external_asset_path")
    val externalAssetPath: String? = null,
)

private val externalAssetJson = Json { ignoreUnknownKeys = true }
private val externalAssetLogger = Logger.getLogger("DiscordExternalAssets")
private const val ATTEMPT_TIMEOUT_MS = 8_000L
private const val RETRY_DELAY_MS = 300L
private const val MAX_RETRY_AFTER_MS = 3_500L
private const val MAX_ATTEMPTS = 2
private const val MAX_EXTERNAL_ASSET_BYTES = 64L * 1024L

internal fun normalizeExternalAssetPath(rawPath: String?): String? {
    val cleaned = rawPath?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return when {
        cleaned.startsWith("mp:") -> cleaned
        cleaned.startsWith("http://") || cleaned.startsWith("https://") -> null
        else -> "mp:$cleaned"
    }
}

private fun parseRetryAfterMs(headerValue: String?, bodyText: String?): Long {
    val headerSec = headerValue?.trim()?.toDoubleOrNull()
    val bodySec = if (headerSec == null && !bodyText.isNullOrBlank()) {
        runCatching {
            (externalAssetJson.parseToJsonElement(bodyText) as? JsonObject)
                ?.get("retry_after")?.jsonPrimitive?.doubleOrNull
        }.getOrNull()
    } else {
        null
    }
    val seconds = headerSec ?: bodySec ?: return RETRY_DELAY_MS
    return (seconds * 1_000.0).toLong().coerceIn(RETRY_DELAY_MS, MAX_RETRY_AFTER_MS)
}

private fun safeHost(url: String): String =
    runCatching { URI(url).host }.getOrNull().orEmpty().ifBlank { "unknown" }

internal fun extractDiscordErrorSummary(bodyText: String?): String? {
    if (bodyText.isNullOrBlank()) return null
    val obj = runCatching { externalAssetJson.parseToJsonElement(bodyText) as? JsonObject }.getOrNull()
        ?: return null
    val code = (obj["code"] as? JsonPrimitive)?.intOrNull
    val message = (obj["message"] as? JsonPrimitive)?.contentOrNull?.take(80)
    return when {
        code != null && !message.isNullOrBlank() -> "code=$code, msg=$message"
        !message.isNullOrBlank() -> "msg=$message"
        code != null -> "code=$code"
        else -> null
    }
}

suspend fun fetchExternalAsset(
    client: HttpClient,
    applicationId: String,
    token: String,
    imageUrl: String,
    userAgent: String? = null,
    superPropertiesBase64: String? = null,
    locale: String? = null,
    timezone: String? = null,
    onRetry: (() -> Unit)? = null,
    endpointUrl: String = "https://discord.com/api/v9/applications/$applicationId/external-assets",
): String? {
    if (imageUrl.startsWith("mp:")) return imageUrl
    val payload = externalAssetJson.encodeToString(ExternalAssetRequest(urls = listOf(imageUrl)))
    val host = safeHost(imageUrl)

    for (attempt in 0 until MAX_ATTEMPTS) {
        var shouldRetry = false
        var retryDelayMs = RETRY_DELAY_MS
        var timedOut = true
        val result = withTimeoutOrNull(ATTEMPT_TIMEOUT_MS) {
            try {
                client.preparePost(endpointUrl) {
                    header("Authorization", token)
                    header("User-Agent", userAgent ?: Properties.DEFAULT_WEB_USER_AGENT)
                    header("Origin", "https://discord.com")
                    header("Referer", "https://discord.com/channels/@me")
                    if (superPropertiesBase64 != null) header("X-Super-Properties", superPropertiesBase64)
                    if (!locale.isNullOrBlank()) header("X-Discord-Locale", locale)
                    if (!timezone.isNullOrBlank()) header("X-Discord-Timezone", timezone)
                    header("Content-Type", "application/json")
                    setBody(payload)
                }.execute { response ->
                    val code = response.status.value
                    if (code !in 200..299) {
                        timedOut = false
                        val errorText = runCatching {
                            response.bodyAsChannel().readRemaining(4_096L).readByteArray().decodeToString()
                        }.getOrNull()
                        if (code == 429) {
                            shouldRetry = true
                            retryDelayMs = parseRetryAfterMs(response.headers["Retry-After"], errorText)
                        } else {
                            shouldRetry = code >= 500
                        }
                        val detail = extractDiscordErrorSummary(errorText)?.let { " ($it)" }.orEmpty()
                        externalAssetLogger.warning(
                            "external-assets HTTP $code$detail for host=$host (attempt ${attempt + 1}/$MAX_ATTEMPTS)",
                        )
                        return@execute null
                    }
                    if ((response.contentLength() ?: 0L) > MAX_EXTERNAL_ASSET_BYTES) {
                        timedOut = false
                        return@execute null
                    }
                    val packet = response.bodyAsChannel().readRemaining(MAX_EXTERNAL_ASSET_BYTES + 1L)
                    val bytes = packet.readByteArray()
                    timedOut = false
                    if (bytes.size.toLong() > MAX_EXTERNAL_ASSET_BYTES) return@execute null
                    val text = bytes.decodeToString()
                    val list = externalAssetJson.decodeFromString<List<ExternalAssetResponse>>(text)
                    val asset = normalizeExternalAssetPath(list.firstOrNull()?.externalAssetPath)
                    if (asset == null) {
                        externalAssetLogger.warning("external-assets returned empty path for host=$host")
                    }
                    asset
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                timedOut = false
                shouldRetry = true
                externalAssetLogger.warning(
                    "external-assets error for host=$host (attempt ${attempt + 1}/$MAX_ATTEMPTS): ${e.message}",
                )
                null
            }
        }
        if (result != null) return result
        if (timedOut) {
            externalAssetLogger.warning(
                "external-assets timed out after ${ATTEMPT_TIMEOUT_MS}ms for host=$host (attempt ${attempt + 1}/$MAX_ATTEMPTS)",
            )
        }
        if (attempt + 1 >= MAX_ATTEMPTS || (!timedOut && !shouldRetry)) return null
        delay(retryDelayMs)
        onRetry?.invoke()
    }
    return null
}
