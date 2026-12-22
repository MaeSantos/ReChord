package com.music.bitchord.data.discord

import android.os.Build
import com.my.kizzy.gateway.entities.Properties
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.TimeZone

/**
 * Single unified Chrome Mobile Web client identity shared by the in-app Discord
 * login WebView, REST requests (`/users/@me`, `/external-assets`), and the
 * Discord Gateway (`OP 2 IDENTIFY`).
 *
 * Logging in through the Chromium WebView mints a web session token. Replaying
 * that token milliseconds later under a spoofed native `Discord Android` APK
 * fingerprint (with rotating random device UUIDs and raw `Build.DEVICE`) causes
 * Discord's session-consistency checks to revoke the token immediately. Keeping
 * one consistent Chrome Mobile Web identity across login, REST, and Gateway
 * eliminates that client-type jump while matching Chromium's standard Android
 * Reduced User-Agent.
 */
object SuperProperties {
    private const val CLIENT_BUILD_NUMBER = Properties.DEFAULT_WEB_CLIENT_BUILD_NUMBER
    private const val RELEASE_CHANNEL = "stable"
    private val CHROME_VERSION_REGEX = Regex("""Chrome/(\d+(?:\.\d+){1,3})""")

    @Volatile
    private var detectedChromeVersion: String = Properties.DEFAULT_CHROME_VERSION

    /** Captures the device's real Chromium WebView version when available. */
    fun syncFromWebViewUserAgent(platformUserAgent: String?) {
        val version = platformUserAgent
            ?.let { CHROME_VERSION_REGEX.find(it)?.groupValues?.getOrNull(1) }
            ?.takeIf { it.isNotBlank() }
            ?: return
        detectedChromeVersion = version
    }

    val chromeVersion: String
        get() = detectedChromeVersion

    val userAgent: String
        get() = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/$chromeVersion Mobile Safari/537.36"

    val locale: String
        get() = Locale.getDefault().toLanguageTag().ifBlank { "en-US" }

    val timezone: String
        get() = TimeZone.getDefault().id.ifBlank { "UTC" }

    val gatewayProperties: Properties
        get() = Properties(
            os = "Android",
            browser = "Chrome",
            device = "",
            systemLocale = locale,
            browserUserAgent = userAgent,
            browserVersion = chromeVersion,
            osVersion = Build.VERSION.RELEASE.orEmpty(),
            referrer = "",
            referringDomain = "",
            referrerCurrent = "",
            referringDomainCurrent = "",
            releaseChannel = RELEASE_CHANNEL,
            clientBuildNumber = CLIENT_BUILD_NUMBER,
            clientEventSource = null,
        )

    val superProperties: JSONObject
        get() {
            val props = gatewayProperties
            return JSONObject().apply {
                put("os", props.os)
                put("browser", props.browser)
                put("device", props.device)
                put("system_locale", props.systemLocale)
                put("browser_user_agent", props.browserUserAgent)
                put("browser_version", props.browserVersion)
                put("os_version", props.osVersion)
                put("referrer", props.referrer)
                put("referring_domain", props.referringDomain)
                put("referrer_current", props.referrerCurrent)
                put("referring_domain_current", props.referringDomainCurrent)
                put("release_channel", props.releaseChannel)
                put("client_build_number", props.clientBuildNumber)
                put("client_event_source", JSONObject.NULL)
            }
        }

    val superPropertiesBase64: String
        get() = Base64.getEncoder().encodeToString(
            superProperties.toString().toByteArray(StandardCharsets.UTF_8),
        )

    internal fun resetForTest() {
        detectedChromeVersion = Properties.DEFAULT_CHROME_VERSION
    }
}
