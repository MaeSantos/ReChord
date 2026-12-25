package com.music.bitchord.playback.smart

import kotlin.math.abs
import kotlin.math.min

/**
 * Pure KMP Spotify-Mix-style queue orderer over already-cached [TrackAnalysis] entries.
 *
 * Uses greedy nearest-neighbor selection scored by:
 * 1. Octave-folded BPM proximity (using [alignTempoOctave])
 * 2. Harmonic key compatibility (using [harmonicCompatibilityScore])
 * 3. Energy continuity
 *
 * Low-end device guardrails:
 * - Never triggers audio decoding or ONNX inference; only reads pre-cached analyses.
 * - Unanalyzed tracks (or tracks with `bpm <= 0`) stay in their original relative order after
 *   analyzed neighbors.
 * - Lookahead window is capped at [MAX_WINDOW] tracks so runtime is strictly < 1 ms.
 */
object SmartQueueOrderer {

    const val MAX_WINDOW = 50

    data class Entry<T>(
        val item: T,
        val analysis: TrackAnalysis?,
    )

    /**
     * Reorders [upcoming] to flow smoothly after [anchor].
     *
     * Items beyond [MAX_WINDOW] are appended untouched. If fewer than 2 items in the window have
     * usable analysis, returns [upcoming] unchanged.
     */
    fun <T> order(anchor: TrackAnalysis?, upcoming: List<Entry<T>>): List<T> {
        if (upcoming.size < 2) return upcoming.map { it.item }
        val windowSize = min(upcoming.size, MAX_WINDOW)
        val window = upcoming.subList(0, windowSize)
        val tail = upcoming.subList(windowSize, upcoming.size)

        val analyzed = window.filter { it.analysis?.isUsable == true }.toMutableList()
        if (analyzed.size < 2) return upcoming.map { it.item }
        val unanalyzed = window.filter { it.analysis?.isUsable != true }

        val ordered = ArrayList<T>(upcoming.size)
        var current = anchor?.takeIf { it.isUsable }
        if (current == null) {
            val first = analyzed.removeAt(0)
            ordered += first.item
            current = first.analysis
        }

        while (analyzed.isNotEmpty()) {
            val ref = current
            var bestIdx = 0
            var bestScore = Double.NEGATIVE_INFINITY
            for (i in analyzed.indices) {
                val cand = analyzed[i].analysis ?: continue
                val score = if (ref != null) transitionFlowScore(ref, cand) else 0.0
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = i
                }
            }
            val chosen = analyzed.removeAt(bestIdx)
            ordered += chosen.item
            current = chosen.analysis
        }

        for (entry in unanalyzed) ordered += entry.item
        for (entry in tail) ordered += entry.item
        return ordered
    }

    /**
     * Higher is smoother (`0.0..1.0`). Combines octave-folded BPM proximity (55%),
     * harmonic compatibility (35%), and energy continuity (10%).
     */
    fun transitionFlowScore(outgoing: TrackAnalysis, incoming: TrackAnalysis): Double {
        val outBpm = outgoing.bpm
        val inBpm = incoming.bpm
        val bpmScore = if (outBpm > 0 && inBpm > 0) {
            val folded = alignTempoOctave(outBpm, inBpm)
            val relDiff = abs(folded - outBpm) / outBpm
            (1.0 - (relDiff / 0.25)).coerceIn(0.0, 1.0)
        } else {
            0.5
        }

        val outKey = if (outgoing.keyConfidence >= 0.25) outgoing.key else ""
        val inKey = if (incoming.keyConfidence >= 0.25) incoming.key else ""
        val keyScore = harmonicCompatibilityScore(outKey, inKey)

        val outEnergy = outgoing.energyCurve.lastOrNull()?.energy
        val inEnergy = incoming.energyCurve.firstOrNull()?.energy
        val energyScore = if (outEnergy != null && inEnergy != null && outEnergy.isFinite() && inEnergy.isFinite()) {
            (1.0 - abs(outEnergy - inEnergy).coerceIn(0.0, 1.0))
        } else {
            0.5
        }

        return bpmScore * 0.55 + keyScore * 0.35 + energyScore * 0.10
    }
}
