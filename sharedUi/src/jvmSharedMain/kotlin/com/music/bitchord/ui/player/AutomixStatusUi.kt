package com.music.bitchord.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.data.settings.AutomixLivePhase
import com.music.bitchord.data.settings.AutomixLiveStatus
import com.music.bitchord.data.settings.MixTransitionView
import com.music.bitchord.playback.smart.harmonicCompatibilityScore
import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/** Human-readable localized text describing what AutoMix is actively doing right now. */
@Composable
internal fun automixPhaseText(status: AutomixLiveStatus): String = when (status.phase) {
    AutomixLivePhase.LOOPING_BEAT -> stringResource(Res.string.automix_phase_looping_beat)
    AutomixLivePhase.RAMPING_TEMPO -> if (status.hasTempoRamp) {
        stringResource(Res.string.automix_phase_ramping_tempo_bpm, status.outgoingBpm, status.incomingBpm)
    } else {
        stringResource(Res.string.automix_phase_ramping_tempo)
    }
    AutomixLivePhase.BEATMATCHING -> stringResource(Res.string.automix_phase_beatmatching)
    AutomixLivePhase.FILTER_SWEEP -> stringResource(Res.string.automix_phase_filter_sweep)
    AutomixLivePhase.SWAPPING_BASS -> stringResource(Res.string.automix_phase_swapping_bass)
    AutomixLivePhase.CLEARING_VOCALS -> stringResource(Res.string.automix_phase_clearing_vocals)
    AutomixLivePhase.LEVELING_VOLUME -> stringResource(Res.string.automix_phase_leveling_volume)
    AutomixLivePhase.BLENDING -> stringResource(Res.string.automix_phase_blending)
    AutomixLivePhase.HANDING_OVER -> stringResource(Res.string.automix_phase_handing_over)
}

/**
 * Compact live/preview AutoMix status banner and technique chips for [MixViewPopup].
 *
 * Kept to a single compact headline + single scrollable row of chips (~44 dp total) so
 * compact phones, landscape viewports, and DAP screens never clip the dual-deck popup.
 */
@Composable
internal fun AutomixStatusBanner(
    view: MixTransitionView,
    status: AutomixLiveStatus?,
    live: Boolean,
    modifier: Modifier = Modifier,
) {
    val analysing = view.outgoing.analysing || view.incoming.analysing
    val outBpm = status?.outgoingBpm?.takeIf { it > 0 } ?: view.outgoing.bpm.takeIf { it > 0 }?.roundToInt() ?: 0
    val inBpm = status?.incomingBpm?.takeIf { it > 0 } ?: view.incoming.bpm.takeIf { it > 0 }?.roundToInt() ?: 0
    val keyMatch = status?.harmonicMatch ?: (
        view.outgoing.key.isNotBlank() && view.incoming.key.isNotBlank() &&
            harmonicCompatibilityScore(view.outgoing.key, view.incoming.key) >= 0.65
        )
    val hasLiveStatus = status != null
    val headline = when {
        status != null -> automixPhaseText(status)
        analysing -> stringResource(Res.string.automix_status_analyzing)
        !live && outBpm > 0 && inBpm > 0 -> stringResource(Res.string.automix_status_next_bpm, outBpm, inBpm)
        !live -> stringResource(Res.string.automix_status_next)
        else -> stringResource(Res.string.mixing)
    }

    val chips = buildList {
        if (status?.beatmatched == true || (!hasLiveStatus && view.beats > 0)) {
            add(stringResource(Res.string.automix_chip_beatmatch) to (status?.beatmatched == true))
        }
        if (status?.bassSwapActive == true || view.bassSwapAt >= 0f) {
            add(stringResource(Res.string.automix_chip_bass_swap) to (status?.bassSwapActive == true))
        }
        if (status?.filterActive == true) {
            add(stringResource(Res.string.automix_chip_filter) to true)
        }
        if (status?.loudnessActive == true) {
            add(stringResource(Res.string.automix_chip_loudness) to true)
        }
        if (keyMatch) {
            add(stringResource(Res.string.automix_chip_key_match) to hasLiveStatus)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = headline,
            color = if (hasLiveStatus) Color.White else Color.White.copy(alpha = 0.78f),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (chips.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((label, active) in chips) {
                    Text(
                        text = label,
                        color = if (active) Color.White else Color.White.copy(alpha = 0.72f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (active) Color(0xFF2E45E6).copy(alpha = 0.55f)
                                else Color.White.copy(alpha = 0.10f),
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}
