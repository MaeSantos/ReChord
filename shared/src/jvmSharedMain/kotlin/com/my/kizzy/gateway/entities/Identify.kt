package com.my.kizzy.gateway.entities

import com.my.kizzy.gateway.entities.presence.Presence
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Identify(
    @SerialName("capabilities")
    val capabilities: Int,
    @SerialName("compress")
    val compress: Boolean,
    @SerialName("properties")
    val properties: Properties,
    @SerialName("client_state")
    val clientState: ClientState = ClientState(),
    @SerialName("presence")
    val presence: Presence? = null,
    @SerialName("token")
    val token: String,
) {
    companion object {
        const val DEFAULT_CAPABILITIES = 30717

        fun String.toIdentifyPayload(
            properties: Properties,
            status: String = "online",
        ) = Identify(
            capabilities = DEFAULT_CAPABILITIES,
            compress = false,
            properties = properties,
            presence = Presence(
                status = status,
                since = 0,
                activities = emptyList(),
                afk = false,
            ),
            token = this,
        )

        fun String.toIdentifyPayload(
            os: String = "Android",
            browser: String = "Chrome",
            device: String = "",
            status: String = "online",
        ) = toIdentifyPayload(
            properties = Properties(
                os = os,
                browser = browser,
                device = device,
            ),
            status = status,
        )
    }
}

@Serializable
data class ClientState(
    @SerialName("guild_versions")
    val guildVersions: Map<String, String> = emptyMap(),
    @SerialName("highest_last_message_id")
    val highestLastMessageId: String = "0",
    @SerialName("read_state_version")
    val readStateVersion: Int = 0,
    @SerialName("user_guild_settings_version")
    val userGuildSettingsVersion: Int = -1,
    @SerialName("user_settings_version")
    val userSettingsVersion: Int = -1,
    @SerialName("private_channels_version")
    val privateChannelsVersion: String = "0",
    @SerialName("api_code_version")
    val apiCodeVersion: Int = 0,
)

@Serializable
data class Properties(
    @SerialName("os")
    val os: String,
    @SerialName("browser")
    val browser: String,
    @SerialName("device")
    val device: String = "",
    @SerialName("system_locale")
    val systemLocale: String = "en-US",
    @SerialName("browser_user_agent")
    val browserUserAgent: String = DEFAULT_WEB_USER_AGENT,
    @SerialName("browser_version")
    val browserVersion: String = DEFAULT_CHROME_VERSION,
    @SerialName("os_version")
    val osVersion: String = "",
    @SerialName("referrer")
    val referrer: String = "",
    @SerialName("referring_domain")
    val referringDomain: String = "",
    @SerialName("referrer_current")
    val referrerCurrent: String = "",
    @SerialName("referring_domain_current")
    val referringDomainCurrent: String = "",
    @SerialName("release_channel")
    val releaseChannel: String = "stable",
    @SerialName("client_build_number")
    val clientBuildNumber: Int = DEFAULT_WEB_CLIENT_BUILD_NUMBER,
    @SerialName("client_event_source")
    val clientEventSource: String? = null,
) {
    companion object {
        const val DEFAULT_CHROME_VERSION = "134.0.0.0"
        const val DEFAULT_WEB_CLIENT_BUILD_NUMBER = 383610
        const val DEFAULT_WEB_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/$DEFAULT_CHROME_VERSION Mobile Safari/537.36"
    }
}
