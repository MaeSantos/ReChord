package com.music.bitchord.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.ConcertTuning
import com.music.bitchord.playback.PlaybackTuning
import com.music.bitchord.playback.audio.bitperfect.BitPerfectOutput
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Monochrome dialog for independent playback speed (tempo), pitch shift (semitones),
 * and concert-pitch A=432 Hz tuning. Automatically bypassed in Direct USB Bit-Perfect mode.
 */
@Composable
fun SpeedPitchDialog(
    onDismiss: () -> Unit,
) {
    val speed by AppSettings.playbackSpeed.collectAsStateWithLifecycle()
    val pitchSemitones by AppSettings.playbackPitchSemitones.collectAsStateWithLifecycle()
    val concertTuning by AppSettings.concertTuning.collectAsStateWithLifecycle()
    val bitPerfect by BitPerfectOutput.status.collectAsStateWithLifecycle()
    val isDefault = PlaybackTuning.isDefault(speed, pitchSemitones, concertTuning)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.speed_pitch_title),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (bitPerfect.active) {
                    Text(
                        text = stringResource(R.string.speed_pitch_bit_perfect_bypassed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Speed (Tempo)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.playback_speed),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = PlaybackTuning.formatSpeed(speed),
                            style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Slider(
                        value = speed.coerceIn(PlaybackTuning.SPEED_MIN, PlaybackTuning.SPEED_MAX),
                        onValueChange = { raw ->
                            val snapped = (raw * 20f).roundToInt() / 20f
                            AppSettings.setPlaybackSpeed(snapped)
                        },
                        valueRange = PlaybackTuning.SPEED_MIN..PlaybackTuning.SPEED_MAX,
                        steps = 29,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PlaybackTuning.SPEED_PRESETS.forEach { preset ->
                            val selected = abs(speed - preset) < 0.01f
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                        shape = RoundedCornerShape(8.dp),
                                    )
                                    .clickable { AppSettings.setPlaybackSpeed(preset) }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = PlaybackTuning.formatSpeed(preset),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                // Pitch (Semitones)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.playback_pitch),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = PlaybackTuning.formatSemitones(pitchSemitones),
                            style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Slider(
                        value = pitchSemitones.coerceIn(
                            PlaybackTuning.PITCH_SEMITONES_MIN,
                            PlaybackTuning.PITCH_SEMITONES_MAX,
                        ),
                        onValueChange = { raw ->
                            val snapped = (raw * 2f).roundToInt() / 2f
                            AppSettings.setPlaybackPitchSemitones(snapped)
                        },
                        valueRange = PlaybackTuning.PITCH_SEMITONES_MIN..PlaybackTuning.PITCH_SEMITONES_MAX,
                        steps = 47,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                // Concert pitch tuning selector (mutually exclusive: 440 Hz / A4 432 Hz / C5 528 Hz)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.concert_tuning_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val options = listOf(
                            ConcertTuning.STANDARD_440 to stringResource(R.string.concert_tuning_440),
                            ConcertTuning.A4_432 to stringResource(R.string.concert_tuning_432),
                            ConcertTuning.C5_528 to stringResource(R.string.concert_tuning_528),
                        )
                        options.forEach { (option, label) ->
                            val selected = concertTuning == option
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                        shape = RoundedCornerShape(8.dp),
                                    )
                                    .clickable { AppSettings.setConcertTuning(option) }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(
                            when (concertTuning) {
                                ConcertTuning.STANDARD_440 -> R.string.concert_tuning_440_subtitle
                                ConcertTuning.A4_432 -> R.string.tuning_432hz_subtitle
                                ConcertTuning.C5_528 -> R.string.concert_tuning_528_subtitle
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        dismissButton = {
            if (!isDefault) {
                TextButton(onClick = { AppSettings.resetPlaybackTuning() }) {
                    Text(stringResource(R.string.speed_pitch_reset), maxLines = 1, softWrap = false)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.done), maxLines = 1, softWrap = false)
            }
        },
    )
}
