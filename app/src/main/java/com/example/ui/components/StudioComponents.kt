package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.VioletSecondary
import java.util.Locale

@Composable
fun StudioAmbientBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianVoid)
            .drawBehind {
                // Subtle top-left electric cyan glow
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            CyanPrimary.copy(alpha = 0.12f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.18f, size.height * 0.08f),
                        radius = size.maxDimension * 0.45f,
                    ),
                    center = Offset(size.width * 0.18f, size.height * 0.08f),
                    radius = size.maxDimension * 0.45f,
                )
                // Subtle bottom-right violet ambient glow
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            VioletSecondary.copy(alpha = 0.11f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.88f, size.height * 0.82f),
                        radius = size.maxDimension * 0.48f,
                    ),
                    center = Offset(size.width * 0.88f, size.height * 0.82f),
                    radius = size.maxDimension * 0.48f,
                )
            },
        content = content,
    )
}

@Composable
fun WaveformDownloadEmblem(
    size: Dp = 56.dp,
    modifier: Modifier = Modifier,
) {
    val cyan = MaterialTheme.colorScheme.primary
    val violet = MaterialTheme.colorScheme.secondary
    val surface = MaterialTheme.colorScheme.surface
    val border = MaterialTheme.colorScheme.outline

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        surface.copy(alpha = 0.96f),
                        violet.copy(alpha = 0.18f),
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        cyan.copy(alpha = 0.45f),
                        border,
                        violet.copy(alpha = 0.45f),
                    )
                ),
                shape = RoundedCornerShape(16.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.62f)) {
            val w = this.size.width
            val h = this.size.height
            val gradient = Brush.verticalGradient(
                colors = listOf(cyan, violet),
                startY = 0f,
                endY = h,
            )

            // Symmetric waveform bars
            val barWidth = w * 0.11f
            val corner = CornerRadius(barWidth / 2f, barWidth / 2f)
            val barSpecs = listOf(
                0.08f to (0.34f to 0.64f),
                0.26f to (0.20f to 0.72f),
                0.63f to (0.20f to 0.72f),
                0.81f to (0.34f to 0.64f),
            )
            barSpecs.forEach { (xFraction, yRange) ->
                val top = h * yRange.first
                val barHeight = h * (yRange.second - yRange.first)
                drawRoundRect(
                    brush = gradient,
                    topLeft = Offset(w * xFraction, top),
                    size = Size(barWidth, barHeight),
                    cornerRadius = corner,
                )
            }

            // Center downward arrow stem
            val stemWidth = w * 0.13f
            drawRoundRect(
                brush = gradient,
                topLeft = Offset((w - stemWidth) / 2f, h * 0.08f),
                size = Size(stemWidth, h * 0.68f),
                cornerRadius = CornerRadius(stemWidth / 2f, stemWidth / 2f),
            )

            // Arrow chevron
            val chevron = Path().apply {
                moveTo(w * 0.27f, h * 0.64f)
                lineTo(w * 0.50f, h * 0.90f)
                lineTo(w * 0.73f, h * 0.64f)
            }
            drawPath(
                path = chevron,
                brush = gradient,
                style = Stroke(
                    width = w * 0.11f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

@Composable
fun QualityBadgePill(
    label: String,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accentColor.copy(alpha = 0.14f))
            .border(1.dp, accentColor.copy(alpha = 0.30f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = accentColor,
            maxLines = 1,
        )
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.1f MB", mb)
}

fun formatRelativeTimestamp(timestampMillis: Long): String {
    val diffMs = (System.currentTimeMillis() - timestampMillis).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    return when {
        minutes < 1L -> "Just now"
        minutes < 60L -> "${minutes}m ago"
        minutes < 24L * 60L -> "${minutes / 60L}h ago"
        else -> "${minutes / (24L * 60L)}d ago"
    }
}
