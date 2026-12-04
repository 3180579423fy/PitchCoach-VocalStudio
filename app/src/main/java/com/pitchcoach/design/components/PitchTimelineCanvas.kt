package com.pitchcoach.design.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.pitchcoach.core.pitch.PitchMatchStatus
import com.pitchcoach.core.pitch.TimedPitchPoint
import kotlin.math.ceil
import kotlin.math.floor

data class LiveUserPitchPoint(
    val timeMs: Long,
    val midi: Float?,
    val status: PitchMatchStatus = PitchMatchStatus.NO_REFERENCE,
    val loudnessNorm: Float = 0.5f, // 0f..1f mapped from dB for breath/loudness envelope
)

/**
 * Dual-dimension scrolling vocal pitch + loudness contour visualizer:
 * 1) Song or guided-warmup reference pitch curve (shifted by [referenceSemitoneShift]).
 * 2) Overlaid live user vocal pitch curve whose color shows intonation accuracy
 *    (green = in-tune, amber = close/sharp, rose = flat) and whose stroke thickness reflects
 *    vocal loudness / breath support.
 * 3) Synchronized bottom breath/loudness envelope wave so thin high notes or breath drops stand out.
 */
@Composable
fun PitchTimelineCanvas(
    referencePoints: List<TimedPitchPoint>,
    userPoints: List<LiveUserPitchPoint>,
    currentTimeMs: Long,
    windowDurationMs: Long = 8_000L,
    referenceSemitoneShift: Int = 0,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val bgColor = colors.surfaceVariant.copy(alpha = 0.48f)
    val gridColor = colors.outline.copy(alpha = 0.22f)
    val refColor = colors.primary
    val inTuneColor = colors.secondary
    val sharpColor = Color(0xFFF59E0B)
    val flatColor = colors.tertiary
    val neutralUserColor = colors.onBackground
    val playheadColor = colors.onBackground.copy(alpha = 0.72f)
    val labelArgb = colors.onSurfaceVariant.copy(alpha = 0.8f).toArgb()

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(224.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(bgColor),
    ) {
        val leftPad = 42.dp.toPx()
        val rightPad = 14.dp.toPx()
        val topPad = 14.dp.toPx()
        val loudnessBandH = 26.dp.toPx()
        val bottomPad = 10.dp.toPx()
        val plotW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val plotH = (size.height - topPad - loudnessBandH - bottomPad).coerceAtLeast(1f)
        val loudnessBottomY = size.height - bottomPad

        val hasReference = referencePoints.isNotEmpty()
        val playheadRatio = if (hasReference) 0.58f else 0.92f
        val startMs = currentTimeMs - (windowDurationMs * playheadRatio).toLong()
        val endMs = startMs + windowDurationMs

        val visibleRef = referencePoints.filter { it.timeMs in (startMs - 200L)..(endMs + 200L) }
        val visibleUser = userPoints.filter { it.timeMs in (startMs - 200L)..(endMs + 200L) }

        val shift = referenceSemitoneShift.toFloat()
        val allVisibleMidi = buildList {
            visibleRef.forEach { p -> p.midi?.let { add(it + shift) } }
            visibleUser.forEach { p -> p.midi?.let { add(it) } }
        }
        val minMidi = if (allVisibleMidi.isNotEmpty()) {
            (floor(allVisibleMidi.min() / 3f) * 3f - 4f).coerceIn(36f, 72f)
        } else {
            48f
        }
        val maxMidi = if (allVisibleMidi.isNotEmpty()) {
            (ceil(allVisibleMidi.max() / 3f) * 3f + 4f).coerceAtLeast(minMidi + 16f).coerceAtMost(88f)
        } else {
            72f
        }
        val midiSpan = (maxMidi - minMidi).coerceAtLeast(12f)

        fun timeToX(t: Long): Float = leftPad + ((t - startMs).toFloat() / windowDurationMs) * plotW
        fun midiToY(midi: Float): Float = topPad + (1f - ((midi - minMidi) / midiSpan).coerceIn(0f, 1f)) * plotH

        // Horizontal note grid lines
        val step = if (midiSpan > 26f) 4 else 3
        val firstGridMidi = (ceil(minMidi / step).toInt() * step)
        val textPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            color = labelArgb
            textSize = 10.5.dp.toPx()
            textAlign = android.graphics.Paint.Align.RIGHT
        }

        var gm = firstGridMidi
        while (gm <= maxMidi.toInt()) {
            val y = midiToY(gm.toFloat())
            val isC = gm % 12 == 0
            drawLine(
                color = if (isC) gridColor.copy(alpha = 0.45f) else gridColor,
                start = Offset(leftPad, y),
                end = Offset(size.width - rightPad, y),
                strokeWidth = if (isC) 1.2.dp.toPx() else 0.7.dp.toPx(),
                pathEffect = if (isC) null else PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
            )
            drawContext.canvas.nativeCanvas.drawText(
                midiToNoteLabel(gm),
                leftPad - 6.dp.toPx(),
                y + 3.5.dp.toPx(),
                textPaint,
            )
            gm += step
        }

        // Divider between pitch region & loudness/breath strip
        val dividerY = topPad + plotH + 4.dp.toPx()
        drawLine(
            color = gridColor.copy(alpha = 0.4f),
            start = Offset(leftPad, dividerY),
            end = Offset(size.width - rightPad, dividerY),
            strokeWidth = 0.8.dp.toPx(),
        )
        drawContext.canvas.nativeCanvas.drawText(
            "音量",
            leftPad - 6.dp.toPx(),
            loudnessBottomY - 4.dp.toPx(),
            textPaint,
        )

        // Playhead line
        val playheadX = leftPad + plotW * playheadRatio
        drawLine(
            color = playheadColor,
            start = Offset(playheadX, topPad),
            end = Offset(playheadX, loudnessBottomY),
            strokeWidth = 1.6.dp.toPx(),
        )

        // Reference vocal pitch ribbon (shifted by semitoneShift!)
        if (visibleRef.isNotEmpty()) {
            val refPath = Path()
            var inSegment = false
            var prevTime = Long.MIN_VALUE
            for (pt in visibleRef) {
                val m = pt.midi
                if (pt.isVoiced && m != null) {
                    val x = timeToX(pt.timeMs)
                    val y = midiToY(m + shift)
                    if (!inSegment || pt.timeMs - prevTime > 180L) {
                        refPath.moveTo(x, y)
                        inSegment = true
                    } else {
                        refPath.lineTo(x, y)
                    }
                    prevTime = pt.timeMs
                } else {
                    inSegment = false
                }
            }
            drawPath(
                path = refPath,
                color = refColor.copy(alpha = 0.18f),
                style = Stroke(width = 14.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(
                path = refPath,
                color = refColor.copy(alpha = 0.88f),
                style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        // User's live pitch curve (thickness = loudness/breath) + bottom loudness envelope bars
        if (visibleUser.isNotEmpty()) {
            var prevPt: LiveUserPitchPoint? = null
            val maxBarH = (loudnessBandH - 8.dp.toPx()).coerceAtLeast(4f)
            for (pt in visibleUser) {
                val x = timeToX(pt.timeMs)
                val norm = pt.loudnessNorm.coerceIn(0f, 1f)

                // Draw synchronized loudness/breath bar in bottom band
                if (norm > 0.04f && x in leftPad..(size.width - rightPad)) {
                    val barColor = when (pt.status) {
                        PitchMatchStatus.IN_TUNE -> inTuneColor.copy(alpha = 0.55f)
                        PitchMatchStatus.FLAT -> flatColor.copy(alpha = 0.55f)
                        PitchMatchStatus.SHARP, PitchMatchStatus.CLOSE -> sharpColor.copy(alpha = 0.55f)
                        else -> refColor.copy(alpha = 0.40f)
                    }
                    drawLine(
                        color = barColor,
                        start = Offset(x, loudnessBottomY),
                        end = Offset(x, loudnessBottomY - maxBarH * norm),
                        strokeWidth = 2.4.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                val m = pt.midi
                if (m != null) {
                    val y = midiToY(m)
                    val color = when (pt.status) {
                        PitchMatchStatus.IN_TUNE -> inTuneColor
                        PitchMatchStatus.CLOSE -> sharpColor
                        PitchMatchStatus.SHARP -> sharpColor
                        PitchMatchStatus.FLAT -> flatColor
                        PitchMatchStatus.NO_REFERENCE -> inTuneColor
                        PitchMatchStatus.SILENT -> neutralUserColor
                    }
                    // Stroke width reflects vocal loudness / breath support (2.2dp..5.8dp)
                    val dynamicStroke = (2.2f + norm * 3.6f).dp.toPx()
                    val prev = prevPt
                    if (prev != null && prev.midi != null && pt.timeMs - prev.timeMs <= 260L) {
                        drawLine(
                            color = color,
                            start = Offset(timeToX(prev.timeMs), midiToY(prev.midi)),
                            end = Offset(x, y),
                            strokeWidth = dynamicStroke,
                            cap = StrokeCap.Round,
                        )
                    } else {
                        drawCircle(color = color, radius = dynamicStroke * 0.55f, center = Offset(x, y))
                    }
                    prevPt = pt
                } else {
                    prevPt = null
                }
            }

            visibleUser.lastOrNull { it.midi != null }?.let { latest ->
                val lx = timeToX(latest.timeMs)
                val ly = midiToY(latest.midi!!)
                val dotColor = when (latest.status) {
                    PitchMatchStatus.IN_TUNE -> inTuneColor
                    PitchMatchStatus.FLAT -> flatColor
                    PitchMatchStatus.SHARP, PitchMatchStatus.CLOSE -> sharpColor
                    else -> inTuneColor
                }
                drawCircle(color = dotColor.copy(alpha = 0.25f), radius = 10.dp.toPx(), center = Offset(lx, ly))
                drawCircle(color = dotColor, radius = 5.dp.toPx(), center = Offset(lx, ly))
            }
        }
    }
}

private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

private fun midiToNoteLabel(midi: Int): String {
    val note = NOTE_NAMES[((midi % 12) + 12) % 12]
    val octave = (midi / 12) - 1
    return "$note$octave"
}
