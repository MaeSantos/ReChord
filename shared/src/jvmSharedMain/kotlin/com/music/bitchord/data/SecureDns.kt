package com.music.bitchord.data

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Built-in DNS-over-HTTPS (DoH) provider options.
 *
 * Built-in providers carry bootstrap IP literals so DoH still resolves even on
 * networks that block or hijack port-53 DNS. [CUSTOM] resolves its own host
 * via the system resolver through a dedicated bootstrap client.
 */
enum class SecureDnsMode(
    val endpointUrl: String?,
    val bootstrapIps: List<String>,
) {
    OFF(
        endpointUrl = null,
        bootstrapIps = emptyList(),
    ),
    CLOUDFLARE(
        endpointUrl = "https://cloudflare-dns.com/dns-query",
        bootstrapIps = listOf(
            "1.1.1.1",
            "1.0.0.1",
            "2606:4700:4700::1111",
            "2606:4700:4700::1001",
        ),
    ),
    GOOGLE(
        endpointUrl = "https://dns.google/dns-query",
        bootstrapIps = listOf(
            "8.8.8.8",
            "8.8.4.4",
            "2001:4860:4860::8888",
            "2001:4860:4860::8844",
        ),
    ),
    QUAD9(
        endpointUrl = "https://dns.quad9.net/dns-query",
        bootstrapIps = listOf(
            "9.9.9.9",
            "149.112.112.112",
            "2620:fe::fe",
            "2620:fe::9",
        ),
    ),
    ADGUARD(
        endpointUrl = "https://dns.adguard-dns.com/dns-query",
        bootstrapIps = listOf(
            "94.140.14.14",
            "94.140.15.15",
            "2a10:50c0::ad1:ff",
            "2a10:50c0::ad2:ff",
        ),
    ),
    CUSTOM(
        endpointUrl = null,
        bootstrapIps = emptyList(),
    ),
    ;

    companion object {
        fun fromStored(raw: String?): SecureDnsMode =
            raw?.let { name -> entries.firstOrNull { it.name == name } } ?: OFF
    }
}

/**
 * Dynamic DNS-over-HTTPS resolver wired into ReChord's OkHttp and Ktor clients.
 *
 * Held outside `SharedPreferences` so the shared network layer never touches
 * Android storage: `AppSettings` publishes here on init, reload, and user edit.
 */
object SecureDns : Dns {
    private val resolver = SecureDnsResolver(
        onConfigChanged = { Http.evictConnections() },
    )

    val mode: SecureDnsMode
        get() = resolver.mode

    val customUrl: String
        get() = resolver.customUrl

    fun configure(mode: SecureDnsMode, customUrl: String = "") {
        resolver.configure(mode, customUrl)
    }

    override fun lookup(hostname: String): List<InetAddress> = resolver.lookup(hostname)

    /**
     * Validates and normalizes a user-provided DoH endpoint URL.
     *
     * Requires `https://`, a non-blank host, and no embedded credentials.
     * Returns `null` when invalid.
     */
    fun normalizeCustomUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps) return null
        if (parsed.host.isBlank()) return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        return parsed.toString()
    }

    /**
     * Returns true when [hostname] should bypass DoH and resolve via system DNS:
     * IP literals, loopback/local/LAN suffixes, single-label LAN names, or the
     * custom DoH server's own hostname (preventing recursive lookups).
     */
    fun shouldBypassDoH(hostname: String, customDoHHost: String? = null): Boolean {
        val normalized = hostname.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return true
        if (isIpLiteral(normalized)) return true
        if (normalized == "localhost") return true
        if (LOCAL_SUFFIXES.any { normalized.endsWith(it) }) return true
        if (!normalized.contains('.')) return true
        val normalizedCustomHost = customDoHHost?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)
        if (!normalizedCustomHost.isNullOrEmpty() && normalized == normalizedCustomHost) return true
        return false
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) && (part.toIntOrNull() ?: 256) in 0..255
        }
    }

    private val LOCAL_SUFFIXES = listOf(
        ".localhost",
        ".local",
        ".lan",
        ".home",
        ".home.arpa",
        ".internal",
        ".localdomain",
    )
}

internal class SecureDnsResolver(
    private val systemDns: Dns = Dns.SYSTEM,
    private val bootstrapClientFactory: () -> OkHttpClient = ::defaultBootstrapClient,
    private val resolvePrivateAddresses: Boolean = false,
    private val onConfigChanged: () -> Unit = {},
) : Dns {

    private data class ConfigState(
        val mode: SecureDnsMode,
        val customUrl: String,
        val customHost: String?,
        val redactedProvider: String,
        val delegate: Dns?,
    )

    @Volatile
    private var state = ConfigState(
        mode = SecureDnsMode.OFF,
        customUrl = "",
        customHost = null,
        redactedProvider = SecureDnsMode.OFF.name,
        delegate = null,
    )

    private val bootstrapClient: OkHttpClient by lazy(bootstrapClientFactory)

    val mode: SecureDnsMode
        get() = state.mode

    val customUrl: String
        get() = state.customUrl

    fun configure(mode: SecureDnsMode, customUrl: String = "") {
        val normalizedCustom = if (mode == SecureDnsMode.CUSTOM) {
            SecureDns.normalizeCustomUrl(customUrl).orEmpty()
        } else {
            customUrl.trim()
        }
        val current = state
        if (current.mode == mode && current.customUrl == normalizedCustom) return

        val next = buildState(mode, normalizedCustom)
        state = next
        onConfigChanged()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val current = state
        val delegate = current.delegate ?: return systemDns.lookup(hostname)
        if (SecureDns.shouldBypassDoH(hostname, current.customHost)) {
            return systemDns.lookup(hostname)
        }
        return try {
            delegate.lookup(hostname)
        } catch (_: UnknownHostException) {
            DebugLog.w(
                TAG,
                "DoH lookup failed for provider=${current.redactedProvider}; falling back to system DNS",
            )
            systemDns.lookup(hostname)
        }
    }

    private fun buildState(mode: SecureDnsMode, customUrl: String): ConfigState {
        if (mode == SecureDnsMode.OFF) {
            return ConfigState(
                mode = mode,
                customUrl = customUrl,
                customHost = null,
                redactedProvider = mode.name,
                delegate = null,
            )
        }

        val resolvedUrl: HttpUrl? = when (mode) {
            SecureDnsMode.CUSTOM -> customUrl.toHttpUrlOrNull()
            else -> mode.endpointUrl?.toHttpUrlOrNull()
        }
        if (resolvedUrl == null) {
            return ConfigState(
                mode = mode,
                customUrl = customUrl,
                customHost = null,
                redactedProvider = mode.name,
                delegate = null,
            )
        }

        val bootstrapHosts = mode.bootstrapIps.mapNotNull { ip ->
            runCatching { InetAddress.getByName(ip) }.getOrNull()
        }
        val builder = DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url(resolvedUrl)
            .includeIPv6(true)
            .resolvePrivateAddresses(resolvePrivateAddresses)
            .resolvePublicAddresses(true)
        if (bootstrapHosts.isNotEmpty()) {
            builder.bootstrapDnsHosts(bootstrapHosts)
        }

        val redactedProvider = if (mode == SecureDnsMode.CUSTOM) {
            "CUSTOM(${resolvedUrl.host})"
        } else {
            mode.name
        }

        return ConfigState(
            mode = mode,
            customUrl = customUrl,
            customHost = if (mode == SecureDnsMode.CUSTOM) resolvedUrl.host else null,
            redactedProvider = redactedProvider,
            delegate = builder.build(),
        )
    }

    companion object {
        private const val TAG = "SecureDns"

        private fun defaultBootstrapClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(Dns.SYSTEM)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
            .build()
    }
}
