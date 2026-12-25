package com.music.bitchord.data.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The one open session to the configured server. Single-server, like the rest
 * of this app's remote libraries: [SmbAuth] publishes the parameters and
 * drops this pool on every edit, so a changed credential can never keep
 * reading on the old session.
 *
 * All share access funnels through [withShare], which reconnects once when
 * the wire or pooled share/handle died mid-flight (e.g. `STATUS_FILE_CLOSED`,
 * `STATUS_USER_SESSION_DELETED`, `STATUS_NETWORK_NAME_DELETED`, or transport
 * I/O errors). Auth and permission failures fail fast instead of authenticating
 * twice against a lockout counter.
 */
object SmbConnection {

    private const val STATUS_INVALID_HANDLE = 0xc0000008L

    private val RETRYABLE_STATUS_CODES: Set<Long> = setOf(
        NtStatus.STATUS_FILE_CLOSED.value,
        STATUS_INVALID_HANDLE,
        NtStatus.STATUS_USER_SESSION_DELETED.value,
        NtStatus.STATUS_NETWORK_NAME_DELETED.value,
        NtStatus.STATUS_NETWORK_SESSION_EXPIRED.value,
        NtStatus.STATUS_CONNECTION_DISCONNECTED.value,
        NtStatus.STATUS_CONNECTION_RESET.value,
        NtStatus.STATUS_CANCELLED.value,
    )

    private val SKIPPABLE_SUBDIR_STATUS_CODES: Set<Long> = setOf(
        NtStatus.STATUS_ACCESS_DENIED.value,
        NtStatus.STATUS_OBJECT_NAME_NOT_FOUND.value,
        NtStatus.STATUS_OBJECT_PATH_NOT_FOUND.value,
        NtStatus.STATUS_OBJECT_NAME_INVALID.value,
        NtStatus.STATUS_NOT_A_DIRECTORY.value,
        NtStatus.STATUS_SHARING_VIOLATION.value,
    )

    private var client: SMBClient? = null
    private var connection: Connection? = null
    private var share: DiskShare? = null

    @Synchronized
    fun invalidate() {
        runCatching { share?.close() }
        runCatching { connection?.close() }
        runCatching { client?.close() }
        share = null
        connection = null
        client = null
    }

    @Synchronized
    private fun invalidateIfSame(failed: DiskShare) {
        if (share === failed) invalidate()
    }

    /** Drops the pooled session when [t] indicates a dead share, handle, or transport. */
    fun invalidateIfRetryable(t: Throwable) {
        if (isRetryable(t)) invalidate()
    }

    /**
     * Whether [t] represents a dead handle, expired/dropped session, or transport error
     * that is safe to retry once after reconnecting. Never retries auth/lockout or
     * permanent server status errors.
     */
    internal fun isRetryable(t: Throwable): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth++ < 8) {
            when (cur) {
                is CancellationException -> return false
                is SmbException -> return false
                is SMBApiException -> return cur.statusCode in RETRYABLE_STATUS_CODES
                is IOException, is TimeoutException -> return true
            }
            val next = cur.cause
            if (next === cur) break
            cur = next
        }
        return false
    }

    /** Whether [t] is a permanent per-folder SMB status safe to skip on non-root subdirectories. */
    internal fun isSkippableSubdirError(t: Throwable): Boolean {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth++ < 8) {
            if (cur is SMBApiException) {
                return cur.statusCode in SKIPPABLE_SUBDIR_STATUS_CODES
            }
            val next = cur.cause
            if (next === cur) break
            cur = next
        }
        return false
    }

    fun <T> withShare(block: (DiskShare) -> T): T {
        var current: DiskShare? = null
        return try {
            current = open()
            block(current)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            val failed = current
            if (failed == null || !isRetryable(e)) throw e
            invalidateIfSame(failed)
            block(open())
        }
    }

    @Synchronized
    private fun open(): DiskShare {
        val live = share
        if (live != null && live.isConnected && connection?.isConnected == true) return live
        invalidate()
        val host = SmbAuth.host
        val shareName = SmbAuth.share
        require(host.isNotBlank() && shareName.isNotBlank()) { "SMB is not configured" }
        val config = SmbConfig.builder()
            .withTimeout(20, TimeUnit.SECONDS)
            .withReadTimeout(30, TimeUnit.SECONDS)
            .withWriteTimeout(30, TimeUnit.SECONDS)
            .withTransactTimeout(30, TimeUnit.SECONDS)
            .build()
        val newClient = SMBClient(config)
        try {
            val newConnection = newClient.connect(host, SmbAuth.port)
            val session: Session = newConnection.authenticate(authFor(SmbAuth.username, SmbAuth.password))
            val diskShare = session.connectShare(shareName) as? DiskShare
                ?: throw SmbException("\"$shareName\" is not a file share")
            client = newClient
            connection = newConnection
            share = diskShare
            return diskShare
        } catch (e: Throwable) {
            runCatching { newClient.close() }
            throw e
        }
    }

    /**
     * Never anonymous(): smbj 0.15 derives SMB3 keys from a session key an
     * anonymous login has none of, and crashes on servers that do not flag
     * the session as null (Samba) - hierynomus/smbj#872. Guest sends a real
     * NTLMv2 exchange and lands on the guest path smbj handles.
     */
    internal fun authFor(username: String, password: String): AuthenticationContext =
        if (username.isBlank() && password.isBlank()) {
            AuthenticationContext.guest()
        } else {
            AuthenticationContext(username, password.toCharArray(), "")
        }

    class SmbException(message: String) : IOException(message)
}
