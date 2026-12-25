package com.music.bitchord.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.data.settings.AutomixPerformanceMode
import com.music.bitchord.data.settings.AutomixStylePreset
import com.music.bitchord.ui.icons.SfIcons
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow

private const val STATIC_PREVIEW_PHASE = 0.52f
private val PREVIEW_CORNER = RoundedCornerShape(12.dp)

// Airy musical bar heights (0.42..1.0) matching ReChord's rounded capsule EQ/waveform language.
private val CAPSULE_SAMPLES = floatArrayOf(
    0.58f, 0.86f, 0.72f, 0.96f, 0.52f, 0.82f, 0.98f, 0.66f,
    0.84f, 0.48f, 0.92f, 0.76f, 0.62f, 0.95f, 0.70f, 0.88f,
    0.56f, 0.80f, 0.94f, 0.64f, 0.78f, 0.96f, 0.58f, 0.85f,
    0.72f, 0.90f, 0.54f, 0.82f,
)

/**
 * Single shared 0..1 animation clock for visible AutoMix Settings previews.
 * Returns a constant mid-transition phase (0 Hz) when [active] is false (AutoMix OFF,
 * Bit-Perfect active, or Reduce animation enabled).
 */
@Composable
internal fun rememberAutomixPreviewPhase(active: Boolean): () -> Float {
    if (!active) return { STATIC_PREVIEW_PHASE }
    val transition = rememberInfiniteTransition(label = "automixSettingsPreview")
    val value by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "automixPreviewPhase",
    )
    return { value }
}

/**
 * Soft frosted tonal well that blends seamlessly into ReChord's grouped Settings cards
 * across Dark (#1C1C1E), AMOLED (#000000), and Light (#F2F2F7) themes.
 */
@Composable
private fun AutomixPreviewCard(
    compact: Boolean = false,
    height: Dp = 56.dp,
    enabled: Boolean = true,
    forceLtrChart: Boolean = false,
    growWithFont: Boolean = false,
    accessibilityLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val onSurface = MaterialTheme.colorScheme.onSurface
    val fillAlpha = when {
        !enabled -> if (darkTheme) 0.035f else 0.025f
        darkTheme -> 0.06f
        else -> 0.045f
    }
    val rimAlpha = when {
        !enabled -> 0.05f
        darkTheme -> 0.09f
        else -> 0.08f
    }
    val startPad = if (compact) 0.dp else TEXT_INSET
    val endPad = if (compact) 0.dp else ROW_INSET
    val topPad = if (compact) 8.dp else 0.dp
    val bottomPad = if (compact) 2.dp else 10.dp
    val baseModifier = Modifier
        .fillMaxWidth()
        .padding(start = startPad, end = endPad, top = topPad, bottom = bottomPad)
        .then(if (growWithFont) Modifier.heightIn(min = height) else Modifier.height(height))
        .clip(PREVIEW_CORNER)
        .background(onSurface.copy(alpha = fillAlpha))
        .border(width = 0.5.dp, color = onSurface.copy(alpha = rimAlpha), shape = PREVIEW_CORNER)
        .alpha(if (enabled) 1f else 0.62f)
        .then(
            if (accessibilityLabel != null) {
                Modifier.semantics { contentDescription = accessibilityLabel }
            } else Modifier,
        )
        .padding(horizontal = 12.dp, vertical = 8.dp)

    Box(modifier = baseModifier, contentAlignment = Alignment.Center) {
        if (forceLtrChart) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                content()
            }
        } else {
            content()
        }
    }
}

/** 1. Loudness matching: soft rounded capsule EQ bars leveled to -11 dB vs. unaligned volume drop. */
@Composable
internal fun AutomixLoudnessMatchPreview(enabled: Boolean) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AutomixPreviewCard(enabled = enabled, height = 54.dp, forceLtrChart = true) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PreviewTag(if (enabled) "-11 dB" else "-8 dB", emphasized = enabled)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .drawWithCache {
                        val w = size.width
                        val h = size.height
                        val midY = h / 2f
                        val maxHalf = (h * 0.44f).coerceAtLeast(4f)
                        val barCount = 20
                        val barStroke = 2.4.dp.toPx()
                        val lineStroke = 1.dp.toPx()
                        val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))
                        val targetHalf = maxHalf * 0.60f

                        val xs = FloatArray(barCount)
                        val rawHalves = FloatArray(barCount)
                        val shownHalves = FloatArray(barCount)
                        for (i in 0 until barCount) {
                            val t = (i + 0.5f) / barCount
                            xs[i] = w * t
                            val isOutgoing = i < barCount / 2
                            val rawAmp = CAPSULE_SAMPLES[i % CAPSULE_SAMPLES.size] * if (isOutgoing) 0.98f else 0.58f
                            val shownAmp = if (enabled && isOutgoing) rawAmp.coerceAtMost(0.60f) else rawAmp
                            rawHalves[i] = (maxHalf * rawAmp).coerceAtLeast(2.5f)
                            shownHalves[i] = (maxHalf * shownAmp).coerceAtLeast(2.5f)
                        }

                        onDrawBehind {
                            if (enabled) {
                                drawLine(onSurface.copy(alpha = 0.35f), Offset(0f, midY - targetHalf), Offset(w, midY - targetHalf), lineStroke, pathEffect = dash)
                                drawLine(onSurface.copy(alpha = 0.35f), Offset(0f, midY + targetHalf), Offset(w, midY + targetHalf), lineStroke, pathEffect = dash)
                            }
                            for (i in 0 until barCount) {
                                val x = xs[i]
                                val isOutgoing = i < barCount / 2
                                val rawH = rawHalves[i]
                                val barH = shownHalves[i]
                                if (enabled && isOutgoing && rawH > barH + 1f) {
                                    drawLine(muted.copy(alpha = 0.22f), Offset(x, midY - rawH), Offset(x, midY - barH), barStroke, StrokeCap.Round)
                                    drawLine(muted.copy(alpha = 0.22f), Offset(x, midY + barH), Offset(x, midY + rawH), barStroke, StrokeCap.Round)
                                }
                                val barColor = when {
                                    !enabled && isOutgoing -> muted.copy(alpha = 0.60f)
                                    !enabled -> muted.copy(alpha = 0.30f)
                                    isOutgoing -> muted.copy(alpha = 0.62f)
                                    else -> onSurface.copy(alpha = 0.90f)
                                }
                                drawLine(barColor, Offset(x, midY - barH), Offset(x, midY + barH), barStroke, StrokeCap.Round)
                            }
                        }
                    },
            )
            PreviewTag(
                text = if (enabled) stringResource(R.string.automix_preview_matched) else "-11 dB",
                emphasized = enabled,
            )
        }
    }
}

/** 2. Harmonic key matching: soft frosted monochrome key pills joined by a clean arc. */
@Composable
internal fun AutomixHarmonicKeyPreview(enabled: Boolean) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AutomixPreviewCard(enabled = enabled, height = 52.dp, forceLtrChart = true) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KeyChip("8A", highlighted = true)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .drawWithCache {
                        val w = size.width
                        val h = size.height
                        val midY = h * 0.56f
                        val arcPath = Path().apply {
                            moveTo(2f, midY)
                            quadraticTo(w * 0.5f, h * 0.12f, w - 3f, midY)
                        }
                        val arcBrush = Brush.horizontalGradient(
                            listOf(muted.copy(alpha = 0.55f), onSurface.copy(alpha = 0.92f)),
                        )
                        val activeStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                        val idleDash = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
                        val dotR = 3.dp.toPx()
                        onDrawBehind {
                            if (enabled) {
                                drawPath(arcPath, arcBrush, style = activeStroke)
                                drawCircle(onSurface.copy(alpha = 0.92f), radius = dotR, center = Offset(w - 3f, midY))
                            } else {
                                drawLine(muted.copy(alpha = 0.42f), Offset(2f, midY), Offset(w - 2f, midY), 1.5.dp.toPx(), StrokeCap.Round, pathEffect = idleDash)
                            }
                        }
                    },
            )
            if (enabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    KeyChip("9A", highlighted = true)
                    KeyChip("8B", highlighted = true)
                }
            } else {
                KeyChip("3B", highlighted = false)
            }
        }
    }
}

/** 3. Live mixing indicator: calm frosted well showcasing ReChord's miniature Now Playing live pill. */
@Composable
internal fun AutomixLiveBadgePreview(enabled: Boolean, phase: () -> Float) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AutomixPreviewCard(enabled = enabled, height = 52.dp, growWithFont = true) {
        if (enabled) {
            val pillShape = RoundedCornerShape(999.dp)
            Row(
                modifier = Modifier
                    .clip(pillShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(0.5.dp, onSurface.copy(alpha = 0.14f), pillShape)
                    .drawWithContent {
                        val sweep = phase().coerceIn(0f, 1f) * size.width
                        val left = if (layoutDirection == LayoutDirection.Rtl) size.width - sweep else 0f
                        drawRect(
                            color = onSurface.copy(alpha = 0.14f),
                            topLeft = Offset(left, 0f),
                            size = Size(sweep, size.height),
                        )
                        drawContent()
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = SfIcons.AutoAwesome,
                    contentDescription = null,
                    tint = onSurface,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = stringResource(R.string.automix_preview_live_sample),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .border(0.5.dp, muted.copy(alpha = 0.30f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Text(
                    text = stringResource(R.string.automix_preview_hidden),
                    style = MaterialTheme.typography.labelSmall,
                    color = muted,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 4. Smart queue ordering: four centered BPM labels aligned under a smooth monochrome curve. */
@Composable
internal fun AutomixSmartQueuePreview(enabled: Boolean) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val bpms = if (enabled) listOf("118", "120", "122", "124") else listOf("118", "92", "124", "104")
    val heights = if (enabled) listOf(0.24f, 0.48f, 0.72f, 0.92f) else listOf(0.62f, 0.16f, 0.88f, 0.30f)
    AutomixPreviewCard(enabled = enabled, height = 58.dp, forceLtrChart = true, growWithFont = true) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
                    .drawWithCache {
                        val padY = 4.dp.toPx()
                        val usableH = (size.height - padY * 2).coerceAtLeast(1f)
                        val count = heights.size
                        val points = heights.mapIndexed { idx, norm ->
                            // Center each dot directly over its equal-width 1/count label column
                            val x = size.width * ((idx + 0.5f) / count)
                            val y = padY + usableH * (1f - norm)
                            Offset(x, y)
                        }
                        val path = Path().apply {
                            points.forEachIndexed { idx, pt ->
                                if (idx == 0) moveTo(pt.x, pt.y) else lineTo(pt.x, pt.y)
                            }
                        }
                        val lineBrush = Brush.horizontalGradient(
                            listOf(muted.copy(alpha = 0.55f), onSurface.copy(alpha = 0.92f)),
                        )
                        val activeStroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        val idleStroke = Stroke(
                            width = 1.4.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f)),
                        )
                        val dotR = 3.dp.toPx()
                        onDrawBehind {
                            if (enabled) {
                                drawPath(path, lineBrush, style = activeStroke)
                                points.forEach { pt -> drawCircle(onSurface.copy(alpha = 0.92f), dotR, pt) }
                            } else {
                                drawPath(path, muted.copy(alpha = 0.48f), style = idleStroke)
                                points.forEach { pt -> drawCircle(muted.copy(alpha = 0.65f), dotR, pt) }
                            }
                        }
                    },
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                bpms.forEach { bpm ->
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        PreviewTag(bpm, emphasized = enabled)
                    }
                }
            }
        }
    }
}

/** 5. Artwork transition: soft rounded album tiles morphing smoothly with AccentRed crossfade ribbon. */
@Composable
internal fun AutomixArtTransitionPreview(enabled: Boolean, phase: () -> Float) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AutomixPreviewCard(enabled = enabled, height = 54.dp, forceLtrChart = true) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(modifier = Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Brush.linearGradient(listOf(onSurface.copy(alpha = 0.24f), onSurface.copy(alpha = 0.12f)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("A", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = onSurface)
                }
                if (enabled) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = smoothFadeWave(phase()) }
                            .clip(RoundedCornerShape(8.dp))
                            .background(onSurface.copy(alpha = 0.88f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("B", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.surface)
                    }
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(20.dp)
                    .drawWithCache {
                        val w = size.width
                        val cy = size.height / 2f
                        val grad = Brush.horizontalGradient(listOf(muted.copy(alpha = 0.42f), onSurface.copy(alpha = 0.90f)))
                        val lineW = 3.dp.toPx()
                        val dotR = 4.dp.toPx()
                        onDrawBehind {
                            if (enabled) {
                                drawLine(grad, Offset(0f, cy), Offset(w, cy), lineW, StrokeCap.Round)
                                val px = w * smoothFadeWave(phase())
                                drawCircle(onSurface.copy(alpha = 0.95f), dotR, Offset(px, cy))
                            } else {
                                val mid = w / 2f
                                drawLine(onSurface.copy(alpha = 0.38f), Offset(0f, cy), Offset(mid - 4f, cy), 2.5.dp.toPx(), StrokeCap.Round)
                                drawLine(muted.copy(alpha = 0.35f), Offset(mid + 4f, cy), Offset(w, cy), 2.5.dp.toPx(), StrokeCap.Round)
                                drawLine(muted.copy(alpha = 0.65f), Offset(mid, 2f), Offset(mid, size.height - 2f), 1.5.dp.toPx(), StrokeCap.Round)
                            }
                        }
                    },
            )
            PreviewTag(
                text = stringResource(if (enabled) R.string.automix_preview_blend else R.string.automix_preview_cut),
                emphasized = enabled,
            )
        }
    }
}

/** 6. Mini player transition: miniature ReChord frosted mini-player bar with smooth crossfade. */
@Composable
internal fun AutomixMiniArtTransitionPreview(enabled: Boolean, phase: () -> Float) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AutomixPreviewCard(enabled = enabled, height = 54.dp, forceLtrChart = true) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(0.5.dp, onSurface.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(modifier = Modifier.size(22.dp)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(6.dp))
                        .background(onSurface.copy(alpha = 0.24f)),
                )
                if (enabled) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = smoothFadeWave(phase()) }
                            .clip(RoundedCornerShape(6.dp))
                            .background(onSurface.copy(alpha = 0.85f)),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(0.52f)
                        .height(4.5.dp)
                        .clip(CircleShape)
                        .background(onSurface.copy(alpha = 0.42f)),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .drawWithCache {
                            val cy = size.height / 2f
                            onDrawBehind {
                                drawLine(muted.copy(alpha = 0.22f), Offset(0f, cy), Offset(size.width, cy), size.height, StrokeCap.Round)
                                val p = if (enabled) 0.25f + 0.65f * smoothFadeWave(phase()) else 0.5f
                                drawLine(
                                    color = if (enabled) onSurface.copy(alpha = 0.88f) else muted.copy(alpha = 0.50f),
                                    start = Offset(0f, cy),
                                    end = Offset(size.width * p, cy),
                                    strokeWidth = size.height,
                                    cap = StrokeCap.Round,
                                )
                            }
                        },
                )
            }
            PreviewTag(
                text = stringResource(if (enabled) R.string.automix_preview_fade else R.string.automix_preview_snap),
                emphasized = enabled,
            )
        }
    }
}

/**
 * 7. Transition style: ReChord-native airy rounded capsule waveform crossfade
 * (soft monochrome outgoing Track A blending into AccentRed incoming Track B).
 * Zero text or CPU badges on the visual; curve type is exposed via TalkBack semantics.
 */
@Composable
internal fun AutomixStylePreview(
    preset: AutomixStylePreset,
    phase: () -> Float,
    compact: Boolean = false,
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val a11yDescription = stringResource(
        when (preset) {
            AutomixStylePreset.AUTO -> R.string.automix_style_auto
            AutomixStylePreset.SMOOTH -> R.string.automix_preview_curve_scurve
            AutomixStylePreset.RISE -> R.string.automix_preview_curve_filter
            AutomixStylePreset.CLUB_BLEND -> R.string.automix_preview_curve_bass_swap
            AutomixStylePreset.FADE -> R.string.automix_preview_fade
        },
    )
    AutomixPreviewCard(
        compact = compact,
        height = if (compact) 60.dp else 66.dp,
        forceLtrChart = true,
        accessibilityLabel = a11yDescription,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val midY = h / 2f
                    val maxHalf = (h * 0.44f).coerceAtLeast(4f)
                    val barStroke = 2.6.dp.toPx()
                    val curveStroke = 1.4.dp.toPx()

                    val outTop = Path()
                    val inTop = Path()
                    val steps = 36
                    for (i in 0..steps) {
                        val t = i.toFloat() / steps
                        val x = w * t
                        val (outEnv, inEnv) = styleEnvelopePair(preset, t)
                        val yOut = midY - maxHalf * outEnv
                        val yIn = midY - maxHalf * inEnv
                        if (i == 0) {
                            outTop.moveTo(x, yOut)
                            inTop.moveTo(x, yIn)
                        } else {
                            outTop.lineTo(x, yOut)
                            inTop.lineTo(x, yIn)
                        }
                    }
                    val curveStyle = Stroke(width = curveStroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val barCount = CAPSULE_SAMPLES.size
                    val barXs = FloatArray(barCount)
                    val barOutEnvs = FloatArray(barCount)
                    val barInEnvs = FloatArray(barCount)
                    val barOutHalves = FloatArray(barCount)
                    val barInHalves = FloatArray(barCount)
                    for (i in 0 until barCount) {
                        val t = (i + 0.5f) / barCount
                        barXs[i] = w * t
                        val (outEnv, inEnv) = styleEnvelopePair(preset, t)
                        barOutEnvs[i] = outEnv
                        barInEnvs[i] = inEnv
                        barOutHalves[i] = (maxHalf * outEnv * CAPSULE_SAMPLES[i]).coerceAtLeast(2f)
                        barInHalves[i] = (maxHalf * inEnv * CAPSULE_SAMPLES[(barCount - 1 - i + 5) % barCount]).coerceAtLeast(2f)
                    }

                    onDrawBehind {
                        val sweepX = w * phase().coerceIn(0f, 1f)
                        val glowRadius = (w * 0.14f).coerceAtLeast(16f)

                        for (i in 0 until barCount) {
                            val x = barXs[i]
                            val outEnv = barOutEnvs[i]
                            val inEnv = barInEnvs[i]
                            val boost = (1f - (abs(x - sweepX) / glowRadius).coerceIn(0f, 1f)) * 0.16f

                            if (outEnv > 0.05f) {
                                val bh = barOutHalves[i]
                                drawLine(
                                    color = muted.copy(alpha = (0.20f + 0.42f * outEnv + boost).coerceAtMost(0.75f)),
                                    start = Offset(x, midY - bh),
                                    end = Offset(x, midY + bh),
                                    strokeWidth = barStroke,
                                    cap = StrokeCap.Round,
                                )
                            }
                            if (inEnv > 0.05f) {
                                val bh = barInHalves[i]
                                drawLine(
                                    color = onSurface.copy(alpha = (0.24f + 0.64f * inEnv + boost).coerceAtMost(0.96f)),
                                    start = Offset(x, midY - bh),
                                    end = Offset(x, midY + bh),
                                    strokeWidth = barStroke,
                                    cap = StrokeCap.Round,
                                )
                            }
                        }

                        // Soft upper contour curves showing the exact crossfade geometry
                        drawPath(outTop, muted.copy(alpha = 0.45f), style = curveStyle)
                        drawPath(inTop, onSurface.copy(alpha = 0.72f), style = curveStyle)
                    }
                },
        )
    }
}

/** 8. AutoMix performance: clean 3-segment rounded pill meter matching Audio Fidelity styling. */
@Composable
internal fun AutomixPerformancePreview(
    mode: AutomixPerformanceMode,
    compact: Boolean = false,
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val (activeSegments, labelRes) = when (mode) {
        AutomixPerformanceMode.EFFICIENT -> 1 to R.string.automix_preview_perf_efficient
        AutomixPerformanceMode.BALANCED -> 2 to R.string.automix_preview_perf_balanced
        AutomixPerformanceMode.PERFORMANCE -> 3 to R.string.automix_preview_perf_performance
    }
    AutomixPreviewCard(compact = compact, height = if (compact) 42.dp else 46.dp, forceLtrChart = true) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (slot in 1..3) {
                    val lit = slot <= activeSegments
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(7.dp)
                            .clip(CircleShape)
                            .background(if (lit) onSurface.copy(alpha = 0.88f) else onSurface.copy(alpha = 0.14f)),
                    )
                }
            }
            PreviewTag(stringResource(labelRes), emphasized = true)
        }
    }
}

@Composable
private fun PreviewTag(text: String, emphasized: Boolean) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 11.sp,
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
        ),
        color = if (emphasized) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun KeyChip(text: String, highlighted: Boolean) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (highlighted) onSurface.copy(alpha = 0.12f) else onSurface.copy(alpha = 0.06f))
            .border(
                width = 0.5.dp,
                color = if (highlighted) onSurface.copy(alpha = 0.28f) else onSurface.copy(alpha = 0.12f),
                shape = shape,
            )
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 10.5.sp),
            color = if (highlighted) onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun smoothFadeWave(phase: Float): Float {
    val p = phase.coerceIn(0f, 1f)
    return (0.5f - 0.5f * cos(p * 2f * PI.toFloat())).coerceIn(0f, 1f)
}

/**
 * Returns symmetric (outgoingEnvelope, incomingEnvelope) in 0..1 across x in 0..1
 * matching each AutoMix preset's actual crossfade/EQ geometry.
 */
private fun styleEnvelopePair(preset: AutomixStylePreset, x: Float): Pair<Float, Float> {
    val t = x.coerceIn(0f, 1f)
    return when (preset) {
        AutomixStylePreset.AUTO -> {
            val u = ((t - 0.22f) / 0.56f).coerceIn(0f, 1f)
            val s = 0.5f - 0.5f * cos(u * PI.toFloat())
            (1f - s) to s
        }
        AutomixStylePreset.SMOOTH -> {
            val u = ((t - 0.12f) / 0.76f).coerceIn(0f, 1f)
            val s = u * u * (3f - 2f * u)
            (1f - s) to s
        }
        AutomixStylePreset.RISE -> {
            val uOut = ((t - 0.30f) / 0.44f).coerceIn(0f, 1f)
            val uIn = ((t - 0.20f) / 0.46f).coerceIn(0f, 1f)
            (1f - uOut.pow(2.1f)) to uIn.pow(0.55f)
        }
        AutomixStylePreset.CLUB_BLEND -> {
            val outEnv = when {
                t < 0.22f -> 1f
                t < 0.47f -> 0.90f
                t < 0.53f -> 0.90f - ((t - 0.47f) / 0.06f) * 0.38f
                t < 0.80f -> 0.52f * (1f - (t - 0.53f) / 0.27f)
                else -> 0f
            }
            val inEnv = when {
                t < 0.20f -> 0f
                t < 0.47f -> 0.52f * ((t - 0.20f) / 0.27f)
                t < 0.53f -> 0.52f + ((t - 0.47f) / 0.06f) * 0.38f
                t < 0.78f -> 0.90f
                else -> 1f
            }
            outEnv.coerceIn(0f, 1f) to inEnv.coerceIn(0f, 1f)
        }
        AutomixStylePreset.FADE -> {
            val u = ((t - 0.26f) / 0.48f).coerceIn(0f, 1f)
            (1f - u) to u
        }
    }
}
