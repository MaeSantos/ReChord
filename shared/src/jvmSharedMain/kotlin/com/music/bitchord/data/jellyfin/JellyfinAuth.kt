package com.music.bitchord.data.jellyfin

/**
 * In-memory credentials for [com.music.bitchord.data.Http]'s interceptor and
 * Coil cover loads.
 *
 * Held outside SharedPreferences so the network layer never touches storage:
 * [com.music.bitchord.data.settings.AppSettings] publishes here on init and
 * on every Jellyfin edit. Stored as a single immutable snapshot so concurrent
 * server switches can never pair one server's host/port with another's token.
 */
object JellyfinAuth {

    private data class Credentials(
        val isHttps: Boolean,
        val host: String,
        val port: Int,
        val token: String,
        val userId: String?,
    )

    @Volatile private var state: Credentials? = null

    val isHttps: Boolean? get() = state?.isHttps
    val host: String? get() = state?.host
    val port: Int? get() = state?.port
    val token: String? get() = state?.token
    val userId: String? get() = state?.userId

    fun update(host: String?, port: Int?, isHttps: Boolean = true, token: String?, userId: String?) {
        state = if (host != null && port != null && !token.isNullOrBlank()) {
            Credentials(isHttps = isHttps, host = host, port = port, token = token, userId = userId)
        } else {
            null
        }
    }

    /** Atomically checks scheme+host+port and returns the matching session token, or null. */
    fun tokenFor(requestHost: String, requestPort: Int, requestIsHttps: Boolean): String? {
        val current = state ?: return null
        if (current.isHttps != requestIsHttps) return null
        val normalizedHost = requestHost.removePrefix("[").removeSuffix("]")
        return if (normalizedHost.equals(current.host, ignoreCase = true) && requestPort == current.port) {
            current.token
        } else {
            null
        }
    }

    fun shouldAuthorize(requestHost: String, requestPort: Int, requestIsHttps: Boolean): Boolean =
        tokenFor(requestHost, requestPort, requestIsHttps) != null
}
