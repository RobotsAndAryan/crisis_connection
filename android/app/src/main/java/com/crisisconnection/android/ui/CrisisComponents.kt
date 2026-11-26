package com.crisisconnection.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.crisisconnection.android.AidCampRecord
import com.crisisconnection.android.theme.LocalCrisisColors

/**
 * Signature Crisis Connection calibration gauge:
 * 10 discrete 2dp ticks paired with a monospace uncertainty percentage.
 */
@Composable
fun UncertaintyMeter(
    value: Int,
    modifier: Modifier = Modifier
) {
    val semantic = LocalCrisisColors.current
    val clamped = value.coerceIn(0, 100)
    val filledTicks = ((clamped + 5) / 10).coerceIn(1, 10)
    val tone = when {
        clamped >= 50 -> semantic.hazard
        clamped >= 25 -> semantic.caution
        else -> semantic.safe
    }

    Row(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Data uncertainty $clamped percent"
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (i in 0 until 10) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(8.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(
                            if (i < filledTicks) tone else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)
                        )
                )
            }
        }
        Text(
            text = "$clamped%",
            style = MaterialTheme.typography.labelMedium,
            color = tone
        )
    }
}

@Composable
fun CampStatusIndicator(
    status: String,
    modifier: Modifier = Modifier
) {
    val semantic = LocalCrisisColors.current
    val (dotColor, label) = when (status) {
        "ACTIVE" -> semantic.safe to "Active"
        "OVERCROWDED" -> semantic.caution to "Overcrowded"
        "DAMAGED" -> semantic.caution to "Damaged"
        else -> semantic.hazard to "Destroyed"
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = dotColor
        )
    }
}

@Composable
fun BedHistoryTrend(
    history: List<Int>,
    totalBeds: Int,
    latestNote: String,
    modifier: Modifier = Modifier
) {
    if (history.size < 2) return
    val semantic = LocalCrisisColors.current
    val delta = history.last() - history.first()
    val deltaColor = when {
        delta < 0 -> semantic.caution
        delta > 0 -> semantic.safe
        else -> semantic.mutedInk
    }
    val deltaPrefix = if (delta > 0) "+$delta" else "$delta"

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = semantic.recessed,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, semantic.hairline)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "6h bed availability trend",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.mutedInk
                )
                Text(
                    text = "$deltaPrefix beds vs 6h ago",
                    style = MaterialTheme.typography.labelSmall,
                    color = deltaColor
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                history.forEachIndexed { idx, beds ->
                    val fraction = (beds.toFloat() / totalBeds.coerceAtLeast(1)).coerceIn(0.08f, 1f)
                    val isLatest = idx == history.lastIndex
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(fraction)
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        if (isLatest) {
                                            if (beds <= 6) semantic.caution else semantic.safe
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                        }
                                    )
                            )
                        }
                        Text(
                            text = beds.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.mutedInk
                        )
                    }
                }
            }

            if (latestNote.isNotBlank()) {
                Text(
                    text = "Latest change: $latestNote",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Matte Graphite topographic Sector Meridian schematic rendered with native Compose Canvas:
 * grid ticks, hatched hazard zones, optimal safe route, unit reticle, and camp stations.
 */
@Composable
fun SectorMapSchematic(
    camps: List<AidCampRecord>,
    optimalCampId: String?,
    selectedCampId: String?,
    modifier: Modifier = Modifier
) {
    val semantic = LocalCrisisColors.current
    val accent = MaterialTheme.colorScheme.secondary
    val outline = semantic.hairline

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(212.dp)
            .clip(MaterialTheme.shapes.large)
            .background(semantic.recessed)
            .border(1.dp, outline, MaterialTheme.shapes.large)
            .semantics {
                contentDescription = "Sector Meridian tactical overview map showing ${camps.size} aid camps and active hazard corridors"
            }
    ) {
        Canvas(modifier = Modifier.matchParentSize().padding(12.dp)) {
            val sx = size.width / 1000f
            val sy = size.height / 580f

            // Subtle UTM grid
            val gridStepX = size.width / 8f
            val gridStepY = size.height / 5f
            for (i in 1..7) {
                drawLine(
                    color = Color(0x0DEDEDEB),
                    start = Offset(gridStepX * i, 0f),
                    end = Offset(gridStepX * i, size.height),
                    strokeWidth = 1f
                )
            }
            for (j in 1..4) {
                drawLine(
                    color = Color(0x0DEDEDEB),
                    start = Offset(0f, gridStepY * j),
                    end = Offset(size.width, gridStepY * j),
                    strokeWidth = 1f
                )
            }

            // Active hazard exclusion rings (dashed crimson)
            val hazards = listOf(
                Triple(650f, 265f, 76f),
                Triple(480f, 360f, 62f),
                Triple(750f, 425f, 58f)
            )
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
            hazards.forEach { (hx, hy, hr) ->
                val center = Offset(hx * sx, hy * sy)
                val r = hr * ((sx + sy) / 2f)
                drawCircle(
                    color = semantic.hazard.copy(alpha = 0.14f),
                    radius = r,
                    center = center
                )
                drawCircle(
                    color = semantic.hazard.copy(alpha = 0.65f),
                    radius = r,
                    center = center,
                    style = Stroke(width = 2f, pathEffect = dashEffect)
                )
                val cross = 7.dp.toPx()
                drawLine(semantic.hazard, Offset(center.x - cross, center.y - cross), Offset(center.x + cross, center.y + cross), 3f)
                drawLine(semantic.hazard, Offset(center.x + cross, center.y - cross), Offset(center.x - cross, center.y + cross), 3f)
            }

            val worker = Offset(450f * sx, 265f * sy)

            // Optimal safest route path
            val optimalCamp = camps.firstOrNull { it.id == optimalCampId }
            if (optimalCamp != null) {
                drawLine(
                    color = semantic.safe,
                    start = worker,
                    end = Offset(optimalCamp.x.toFloat() * sx, optimalCamp.y.toFloat() * sy),
                    strokeWidth = 5f
                )
            }

            // Camp stations
            camps.forEach { camp ->
                val pt = Offset(camp.x.toFloat() * sx, camp.y.toFloat() * sy)
                val strokeColor = when (camp.status) {
                    "ACTIVE" -> semantic.safe
                    "DESTROYED" -> semantic.hazard
                    else -> semantic.caution
                }
                val boxSize = 18.dp.toPx()
                if (camp.id == selectedCampId) {
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(pt.x - boxSize / 2 - 4f, pt.y - boxSize / 2 - 4f),
                        size = Size(boxSize + 8f, boxSize + 8f),
                        cornerRadius = CornerRadius(8f, 8f),
                        style = Stroke(width = 2.5f)
                    )
                }
                drawRoundRect(
                    color = strokeColor.copy(alpha = 0.2f),
                    topLeft = Offset(pt.x - boxSize / 2, pt.y - boxSize / 2),
                    size = Size(boxSize, boxSize),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                drawRoundRect(
                    color = strokeColor,
                    topLeft = Offset(pt.x - boxSize / 2, pt.y - boxSize / 2),
                    size = Size(boxSize, boxSize),
                    cornerRadius = CornerRadius(6f, 6f),
                    style = Stroke(width = 2.5f)
                )
            }

            // Field unit reticle
            drawCircle(color = accent.copy(alpha = 0.2f), radius = 14.dp.toPx(), center = worker)
            drawCircle(color = accent, radius = 5.dp.toPx(), center = worker)
        }

        // Top-left coordinate caption
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Sector Meridian",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "34.07°N 118.24°W",
                style = MaterialTheme.typography.labelSmall,
                color = semantic.mutedInk
            )
        }

        // Bottom-left compact legend
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LegendDot(color = semantic.safe, label = "Safest route")
            LegendDot(color = semantic.hazard, label = "Hazard zone")
            LegendDot(color = accent, label = "Unit")
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
