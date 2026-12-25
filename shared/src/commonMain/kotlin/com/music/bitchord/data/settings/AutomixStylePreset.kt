package com.music.bitchord.data.settings

/**
 * User-selectable AutoMix transition character, inspired by Spotify Mix and Apple Music AutoMix.
 *
 * Each preset maps to transition timing, filter/EQ behavior, and whether CPU-intensive
 * time-stretching (`LoopMix`) is permitted. [FADE] disables time-stretching completely so
 * lower-end devices stay responsive.
 */
enum class AutomixStylePreset {
    /** Adapts per track pair using beat confidence, tempo, and musical key. */
    AUTO,

    /** Longer, gentle equal-power blend with a soft bass handoff (Apple Music style). */
    SMOOTH,

    /** Rising filter sweep into the incoming track's entry (Spotify "Rise" style). */
    RISE,

    /** Tight beat-locked DJ blend with a punchy bass swap and loop-mix support. */
    CLUB_BLEND,

    /** Low-CPU equal-power crossfade without time-stretching (best for low-end devices). */
    FADE,
    ;

    /** Whether this preset allows native time-stretched loop mixing. */
    val allowsLoopMix: Boolean get() = this != FADE && this != RISE
}
