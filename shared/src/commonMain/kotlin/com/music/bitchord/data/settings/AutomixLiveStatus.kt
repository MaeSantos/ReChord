package com.music.bitchord.data.settings

import com.music.bitchord.playback.smart.TransitionStyle
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Distinct live phases AutoMix moves through during an audible transition.
 *
 * Published only when the phase or active technique flags change (typically 3–4 emissions
 * per transition), so UI observers never recompose on every audio tick.
 */
enum class AutomixLivePhase {
    LOOPING_BEAT,
    RAMPING_TEMPO,
    BEATMATCHING,
    FILTER_SWEEP,
    SWAPPING_BASS,
    CLEARING_VOCALS,
    LEVELING_VOLUME,
    BLENDING,
    HANDING_OVER,
}

/**
 * Lightweight, immutable snapshot of what AutoMix is actively doing right now.
 */
data class AutomixLiveStatus(
    val phase: AutomixLivePhase,
    val outgoingBpm: Int = 0,
    val incomingBpm: Int = 0,
    val beatmatched: Boolean = false,
    val bassSwapActive: Boolean = false,
    val filterActive: Boolean = false,
    val loudnessActive: Boolean = false,
    val harmonicMatch: Boolean = false,
) {
    /** True when both BPMs are known and differ by at least 1 BPM. */
    val hasTempoRamp: Boolean
        get() = outgoingBpm > 0 && incomingBpm > 0 && abs(outgoingBpm - incomingBpm) >= 1
}

/**
 * Resolves the live status for a standard/DJ crossfade blend at normalized [progress] (`0..1`).
 */
fun resolveFadeLiveStatus(
    progress: Float,
    style: TransitionStyle,
    preset: AutomixStylePreset,
    bassSwap: Boolean,
    bassSwapFraction: Float,
    filterActive: Boolean,
    vocalClash: Double,
    loudnessActive: Boolean,
    outgoingBpm: Double,
    incomingBpm: Double,
    harmonicMatch: Boolean,
): AutomixLiveStatus {
    val p = progress.coerceIn(0f, 1f)
    val inBassSwap = bassSwap && abs(p - bassSwapFraction.coerceIn(0.15f, 0.85f)) <= 0.14f
    val beatmatched = style == TransitionStyle.DJ_BLEND
    val phase = when {
        inBassSwap -> AutomixLivePhase.SWAPPING_BASS
        p >= 0.72f -> AutomixLivePhase.HANDING_OVER
        vocalClash >= 0.35 && p in 0.2f..0.72f -> AutomixLivePhase.CLEARING_VOCALS
        style == TransitionStyle.DJ_FILTER || preset == AutomixStylePreset.RISE -> AutomixLivePhase.FILTER_SWEEP
        beatmatched -> AutomixLivePhase.BEATMATCHING
        loudnessActive && p < 0.45f -> AutomixLivePhase.LEVELING_VOLUME
        else -> AutomixLivePhase.BLENDING
    }
    return AutomixLiveStatus(
        phase = phase,
        outgoingBpm = outgoingBpm.takeIf { it > 0.0 }?.roundToInt() ?: 0,
        incomingBpm = incomingBpm.takeIf { it > 0.0 }?.roundToInt() ?: 0,
        beatmatched = beatmatched,
        bassSwapActive = inBassSwap,
        filterActive = filterActive || phase == AutomixLivePhase.FILTER_SWEEP,
        loudnessActive = loudnessActive,
        harmonicMatch = harmonicMatch,
    )
}

/**
 * Resolves the live status for a beat-locked [com.music.bitchord.playback.smart.LoopMix] using
 * its exact clock timestamps (in mix seconds).
 */
fun resolveLoopLiveStatus(
    mixSeconds: Double,
    rampStartSec: Double,
    swapSec: Double,
    exitStartSec: Double,
    releaseSec: Double,
    outgoingBpm: Double,
    incomingBpm: Double,
    harmonicMatch: Boolean,
): AutomixLiveStatus {
    val swapWindow = ((releaseSec - rampStartSec) * 0.12).coerceIn(0.6, 1.8)
    val inBassSwap = abs(mixSeconds - swapSec) <= swapWindow
    val phase = when {
        inBassSwap -> AutomixLivePhase.SWAPPING_BASS
        mixSeconds >= exitStartSec -> AutomixLivePhase.FILTER_SWEEP
        mixSeconds >= rampStartSec -> AutomixLivePhase.RAMPING_TEMPO
        else -> AutomixLivePhase.LOOPING_BEAT
    }
    return AutomixLiveStatus(
        phase = phase,
        outgoingBpm = outgoingBpm.takeIf { it > 0.0 }?.roundToInt() ?: 0,
        incomingBpm = incomingBpm.takeIf { it > 0.0 }?.roundToInt() ?: 0,
        beatmatched = true,
        bassSwapActive = inBassSwap,
        filterActive = phase == AutomixLivePhase.FILTER_SWEEP,
        loudnessActive = false,
        harmonicMatch = harmonicMatch,
    )
}
