package com.music.bitchord.playback.output

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * Holds a temporary [AudioManager.AUDIOFOCUS_GAIN] bridge while [PlayerRebuilder]
 * detaches a playing [androidx.media3.exoplayer.ExoPlayer] and starts its replacement.
 *
 * Without this bridge, detaching the old player abandons system audio focus before the
 * replacement calls `requestAudioFocus()`, which can fail or pause playback when a
 * rebuild runs in the background on Android 15+.
 */
internal class RebuildAudioFocusBridge(
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val requestFocus: (AudioManager) -> Any? = ::defaultRequestFocus,
    private val abandonFocus: (AudioManager, Any) -> Unit = ::defaultAbandonFocus,
) {
    private var activeToken: Any? = null

    val isHeld: Boolean
        get() = activeToken != null

    fun acquire(audioManager: AudioManager?) {
        if (audioManager == null || sdkInt < Build.VERSION_CODES.O || activeToken != null) return
        activeToken = runCatching { requestFocus(audioManager) }.getOrNull()
    }

    fun release(audioManager: AudioManager?) {
        val current = activeToken ?: return
        activeToken = null
        if (audioManager != null && sdkInt >= Build.VERSION_CODES.O) {
            runCatching { abandonFocus(audioManager, current) }
        }
    }

    private companion object {
        fun defaultRequestFocus(audioManager: AudioManager): Any? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setOnAudioFocusChangeListener { }
                .build()
            return if (audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                request
            } else {
                null
            }
        }

        fun defaultAbandonFocus(audioManager: AudioManager, token: Any) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && token is AudioFocusRequest) {
                audioManager.abandonAudioFocusRequest(token)
            }
        }
    }
}
