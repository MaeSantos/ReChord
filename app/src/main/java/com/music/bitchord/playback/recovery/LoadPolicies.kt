package com.music.bitchord.playback.recovery

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.music.bitchord.data.innertube.StreamResolver
import com.music.bitchord.playback.QualityUpgrade
import com.music.bitchord.playback.StreamContainer
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * Raised when a progressive Media3 source opens a virtual `bitchord://` URI
 * that resolved to a DASH or HLS manifest. Handled immediately by
 * [PlaybackErrorRecovery] before any manifest bytes are read or cached.
 */
internal class ManifestSourceRequired : IOException("Playback requires a manifest source")

internal fun Throwable?.isManifestSourceRequired(): Boolean {
    var cause = this
    var depth = 0
    while (cause != null && depth++ < 8) {
        if (cause is ManifestSourceRequired) return true
        cause = cause.cause?.takeIf { it !== cause }
    }
    return false
}

/**
 * Pure-JVM predicate for [checkDirectManifestReopen]: returns true when a
 * direct playback open on a virtual `bitchord://` URI resolved to a DASH/HLS
 * manifest before it has been marked for manifest reopen or forced via upgrade.
 */
internal fun shouldReopenManifestBeforeRead(
    uriString: String,
    scheme: String?,
    resolvedUrl: String,
    reopenManifests: Boolean,
    hasForcedStream: Boolean,
): Boolean =
    reopenManifests &&
        scheme == "bitchord" &&
        StreamContainer.isManifest(resolvedUrl) &&
        !StreamContainer.hasManifestReopenMarker(uriString) &&
        !hasForcedStream

/**
 * Signals [PlaybackErrorRecovery] to reopen as `DashMediaSource`/`HlsMediaSource`
 * before fetching bytes when a direct playback source resolves to a manifest.
 */
internal fun checkDirectManifestReopen(uri: Uri, resolvedUrl: String, reopenManifests: Boolean) {
    if (shouldReopenManifestBeforeRead(
            uriString = uri.toString(),
            scheme = uri.scheme,
            resolvedUrl = resolvedUrl,
            reopenManifests = reopenManifests,
            hasForcedStream = QualityUpgrade.forcedStream(uri) != null,
        )
    ) {
        throw ManifestSourceRequired()
    }
}

/**
 * Media3's retry budget, with one thing added: a load error that cannot
 * succeed on a second attempt does not get one.
 *
 * There was no policy here at all, which meant
 * [DefaultLoadErrorHandlingPolicy] — three tries at a 1s/2s/3s backoff,
 * against *any* IOException. Stacked on top of this service's own
 * [MAX_RECOVERIES] counter and read-ahead's independent resolves, that is
 * where the "infinite loading" came from: the app logged
 * "leaving it alone" after its third attempt, and then Media3 quietly
 * started a fourth on its own schedule — visible in the report as a full
 * resolve walk beginning with no track selection before it, forty seconds
 * after the app had given up. Nothing in the log named it, because nothing
 * in the app had asked for it.
 *
 * Only [StreamResolver.PermanentlyUnplayableException] is refused, and it is
 * refused rather than delayed because the resolver has already established
 * the answer cannot change — it is the type it uses to say exactly that.
 * Everything else keeps the default behaviour, which is right: a shaped
 * response or a dropped connection is worth another go.
 */
internal class PermanentAwareLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        if (isPermanent(loadErrorInfo.exception)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }

    internal fun isPermanent(error: Throwable?): Boolean {
        var cause = error
        var depth = 0
        while (cause != null && depth++ < CAUSE_DEPTH) {
            if (cause is StreamResolver.PermanentlyUnplayableException || cause is ManifestSourceRequired) return true
            cause = cause.cause?.takeIf { it !== cause }
        }
        return false
    }

    private companion object {
        /** Media3 and the coroutine machinery both wrap; nothing nests deeper than this. */
        const val CAUSE_DEPTH = 8
    }
}

/** Counts every byte a player reads, cache or network, progressive or DASH. */
internal class CountingBandwidthMeter(private val delegate: BandwidthMeter) : BandwidthMeter by delegate {
    val bytes = AtomicLong()

    private val counter = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            delegate.transferListener?.onTransferInitializing(source, dataSpec, isNetwork)
        }

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            delegate.transferListener?.onTransferStart(source, dataSpec, isNetwork)
        }

        override fun onBytesTransferred(
            source: DataSource,
            dataSpec: DataSpec,
            isNetwork: Boolean,
            bytesTransferred: Int,
        ) {
            bytes.addAndGet(bytesTransferred.toLong())
            delegate.transferListener?.onBytesTransferred(source, dataSpec, isNetwork, bytesTransferred)
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            delegate.transferListener?.onTransferEnd(source, dataSpec, isNetwork)
        }
    }

    override fun getTransferListener(): TransferListener = counter
}
