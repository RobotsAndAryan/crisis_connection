package com.crisisconnection.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crisisconnection.android.AidCampRecord
import com.crisisconnection.android.RankedCampRoute
import com.crisisconnection.android.RoadCondition
import com.crisisconnection.android.SafePathRouter
import com.crisisconnection.android.SectorMapPoint
import com.crisisconnection.android.theme.LocalCrisisColors
import kotlin.math.hypot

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
 * Compact, interactive Sector Meridian tactical mini-map card rendered with Compose Canvas.
 * Mirrors the 1000x580 coordinate space: road corridors, 3 default hazard zones,
 * live safest evacuation route polyline from movable worker pin, and 5 live camp pins.
 */
@Composable
fun SectorMiniMapCard(
    camps: List<AidCampRecord>,
    optimalRoute: RankedCampRoute?,
    selectedCampId: String,
    dangerWeight: Double,
    onSelectCamp: (String) -> Unit,
    workerX: Double = SafePathRouter.WORKER_X,
    workerY: Double = SafePathRouter.WORKER_Y,
    onMoveWorker: (Double, Double) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val semantic = LocalCrisisColors.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 16)
    val currentCamps by rememberUpdatedState(camps)
    val currentOnSelectCamp by rememberUpdatedState(onSelectCamp)
    val currentOnMoveWorker by rememberUpdatedState(onMoveWorker)

    val nodeById = remember { SafePathRouter.roadNodes.associateBy { it.id } }
    val optimalWaypoints = remember(optimalRoute?.camp?.id, workerX, workerY, dangerWeight) {
        val camp = optimalRoute?.camp ?: return@remember emptyList()
        SafePathRouter.safestRouteWaypoints(
            workerX = workerX,
            workerY = workerY,
            targetCampId = camp.id,
            dangerWeight = dangerWeight
        ).ifEmpty {
            listOf(
                SectorMapPoint(workerX.toFloat(), workerY.toFloat()),
                SectorMapPoint(camp.x.toFloat(), camp.y.toFloat())
            )
        }
    }

    // Map canvas is always recessed dark graphite (#0E100F), so keep foreground ink crisp in both themes
    val mapBackground = Color(0xFF0E100F)
    val darkPalette = semantic.recessed.luminance() < 0.5f
    val mapSafe = if (darkPalette) semantic.safe else Color(0xFF4CC38A)
    val mapCaution = if (darkPalette) semantic.caution else Color(0xFFE2A43B)
    val mapHazard = if (darkPalette) semantic.hazard else Color(0xFFE5484D)
    val mapAccent = if (darkPalette) MaterialTheme.colorScheme.secondary else Color(0xFF4EA1F3)
    val mapInk = Color(0xFFEDEDEB)
    val mapMutedInk = Color(0xFFC2C5C0)

    val labelStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            fontSize = 9.sp,
            lineHeight = 11.sp
        )
    }
    val workerLabelStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            fontSize = 8.5.sp,
            lineHeight = 10.sp
        )
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, semantic.hairline)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Sector Meridian · drag pin or tap camp",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (optimalRoute != null) {
                    Surface(
                        color = semantic.safeContainer,
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, semantic.safe.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(semantic.safe)
                            )
                            Text(
                                text = "${optimalRoute.camp.code} · ${optimalRoute.etaMinutes}m",
                                style = MaterialTheme.typography.labelSmall,
                                color = semantic.safe
                            )
                        }
                    }
                } else {
                    Text(
                        text = "No open route",
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.hazard
                    )
                }
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val mapHeight = (maxWidth * (SafePathRouter.MAP_HEIGHT / SafePathRouter.MAP_WIDTH))
                    .coerceIn(152.dp, 200.dp)
                val mapShape = MaterialTheme.shapes.medium
                val activeCount = camps.count { it.status != "DESTROYED" }
                val mapDescription = buildString {
                    append("Sector Meridian tactical mini-map showing $activeCount of ${camps.size} active camps. ")
                    if (optimalRoute != null) {
                        append("Safest route leads to ${optimalRoute.camp.name} in ${optimalRoute.etaMinutes} minutes. ")
                    }
                    append("Tap any camp pin to select it, or tap and drag on open space to move your position.")
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(mapHeight)
                        .clip(mapShape)
                        .background(mapBackground)
                        .border(1.dp, Color(0x1FEDEDEB), mapShape)
                        .semantics { contentDescription = mapDescription }
                        .pointerInput(Unit) {
                            detectTapGestures { tapOffset ->
                                val padPx = with(density) { 10.dp.toPx() }
                                val availW = (size.width.toFloat() - padPx * 2f).coerceAtLeast(1f)
                                val availH = (size.height.toFloat() - padPx * 2f).coerceAtLeast(1f)
                                val scale = minOf(
                                    availW / SafePathRouter.MAP_WIDTH,
                                    availH / SafePathRouter.MAP_HEIGHT
                                ).coerceAtLeast(0.0001f)
                                val originX = (size.width.toFloat() - SafePathRouter.MAP_WIDTH * scale) / 2f
                                val originY = (size.height.toFloat() - SafePathRouter.MAP_HEIGHT * scale) / 2f
                                val hitRadiusPx = with(density) { 32.dp.toPx() }

                                val hitCamp = currentCamps
                                    .map { camp ->
                                        val cx = originX + camp.x.toFloat() * scale
                                        val cy = originY + camp.y.toFloat() * scale
                                        camp to hypot(tapOffset.x - cx, tapOffset.y - cy)
                                    }
                                    .filter { (_, dist) -> dist <= hitRadiusPx }
                                    .minByOrNull { (_, dist) -> dist }
                                    ?.first

                                if (hitCamp != null) {
                                    currentOnSelectCamp(hitCamp.id)
                                } else {
                                    val mapX = ((tapOffset.x - originX) / scale).coerceIn(24f, 976f)
                                    val mapY = ((tapOffset.y - originY) / scale).coerceIn(24f, 556f)
                                    currentOnMoveWorker(mapX.toDouble(), mapY.toDouble())
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            fun updateWorkerFromOffset(offset: Offset) {
                                val padPx = with(density) { 10.dp.toPx() }
                                val availW = (size.width.toFloat() - padPx * 2f).coerceAtLeast(1f)
                                val availH = (size.height.toFloat() - padPx * 2f).coerceAtLeast(1f)
                                val scale = minOf(
                                    availW / SafePathRouter.MAP_WIDTH,
                                    availH / SafePathRouter.MAP_HEIGHT
                                ).coerceAtLeast(0.0001f)
                                val originX = (size.width.toFloat() - SafePathRouter.MAP_WIDTH * scale) / 2f
                                val originY = (size.height.toFloat() - SafePathRouter.MAP_HEIGHT * scale) / 2f
                                val mapX = ((offset.x - originX) / scale).coerceIn(24f, 976f)
                                val mapY = ((offset.y - originY) / scale).coerceIn(24f, 556f)
                                currentOnMoveWorker(mapX.toDouble(), mapY.toDouble())
                            }
                            detectDragGestures(
                                onDragStart = { startOffset ->
                                    updateWorkerFromOffset(startOffset)
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    updateWorkerFromOffset(change.position)
                                }
                            )
                        }
                ) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val padPx = 10.dp.toPx()
                        val availW = (size.width - padPx * 2f).coerceAtLeast(1f)
                        val availH = (size.height - padPx * 2f).coerceAtLeast(1f)
                        val scale = minOf(
                            availW / SafePathRouter.MAP_WIDTH,
                            availH / SafePathRouter.MAP_HEIGHT
                        )
                        val originX = (size.width - SafePathRouter.MAP_WIDTH * scale) / 2f
                        val originY = (size.height - SafePathRouter.MAP_HEIGHT * scale) / 2f

                        fun project(mx: Float, my: Float): Offset =
                            Offset(originX + mx * scale, originY + my * scale)

                        // Subtle background grid
                        val gridColor = Color(0x0AEDEDEB)
                        for (i in 1..5) {
                            val gx = size.width * (i / 6f)
                            drawLine(gridColor, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                        }
                        for (j in 1..3) {
                            val gy = size.height * (j / 4f)
                            drawLine(gridColor, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                        }

                        // Road network corridors
                        val roadDash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()), 0f)
                        SafePathRouter.roadEdges.forEach { edge ->
                            val a = nodeById[edge.from] ?: return@forEach
                            val b = nodeById[edge.to] ?: return@forEach
                            val strokeColor = when (edge.roadCondition) {
                                RoadCondition.CLEAR -> Color(0xFF3D413D)
                                RoadCondition.DEBRIS -> Color(0xFF806433)
                                RoadCondition.FLOODED -> Color(0xFF2E5D78)
                                RoadCondition.COMPROMISED -> Color(0xFF843438)
                            }
                            drawLine(
                                color = strokeColor,
                                start = project(a.x.toFloat(), a.y.toFloat()),
                                end = project(b.x.toFloat(), b.y.toFloat()),
                                strokeWidth = if (edge.roadCondition == RoadCondition.CLEAR) 1.5.dp.toPx() else 1.25.dp.toPx(),
                                cap = StrokeCap.Round,
                                pathEffect = if (edge.roadCondition == RoadCondition.CLEAR) null else roadDash
                            )
                        }

                        // Subtle non-camp road junction dots
                        SafePathRouter.roadNodes.forEach { node ->
                            if (node.campId == null) {
                                val pt = project(node.x.toFloat(), node.y.toFloat())
                                drawCircle(color = Color(0xFF4C504C), radius = 1.75.dp.toPx(), center = pt)
                            }
                        }

                        // Active hazard exclusion zones
                        val hazardDash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 3.dp.toPx()), 0f)
                        val hazardCross = 4.5.dp.toPx()
                        SafePathRouter.defaultHazards.forEach { hz ->
                            val center = project(hz.x.toFloat(), hz.y.toFloat())
                            val radiusPx = hz.radius.toFloat() * scale
                            drawCircle(
                                color = mapHazard.copy(alpha = 0.14f),
                                radius = radiusPx,
                                center = center
                            )
                            drawCircle(
                                color = mapHazard.copy(alpha = 0.65f),
                                radius = radiusPx,
                                center = center,
                                style = Stroke(width = 1.25.dp.toPx(), pathEffect = hazardDash)
                            )
                            drawLine(
                                color = mapHazard,
                                start = Offset(center.x - hazardCross, center.y - hazardCross),
                                end = Offset(center.x + hazardCross, center.y + hazardCross),
                                strokeWidth = 1.75.dp.toPx(),
                                cap = StrokeCap.Square
                            )
                            drawLine(
                                color = mapHazard,
                                start = Offset(center.x + hazardCross, center.y - hazardCross),
                                end = Offset(center.x - hazardCross, center.y + hazardCross),
                                strokeWidth = 1.75.dp.toPx(),
                                cap = StrokeCap.Square
                            )
                        }

                        // Safest evacuation route polyline from live worker position to optimal camp
                        if (optimalWaypoints.size >= 2) {
                            val routePath = Path().apply {
                                val first = project(optimalWaypoints.first().x, optimalWaypoints.first().y)
                                moveTo(first.x, first.y)
                                for (idx in 1 until optimalWaypoints.size) {
                                    val pt = project(optimalWaypoints[idx].x, optimalWaypoints[idx].y)
                                    lineTo(pt.x, pt.y)
                                }
                            }
                            drawPath(
                                path = routePath,
                                color = mapSafe.copy(alpha = 0.22f),
                                style = Stroke(
                                    width = 6.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                            drawPath(
                                path = routePath,
                                color = mapSafe,
                                style = Stroke(
                                    width = 2.75.dp.toPx(),
                                    cap = StrokeCap.Round,
                                    join = StrokeJoin.Round
                                )
                            )
                            if (optimalWaypoints.size > 2) {
                                for (idx in 1 until optimalWaypoints.lastIndex) {
                                    val wp = project(optimalWaypoints[idx].x, optimalWaypoints[idx].y)
                                    drawCircle(color = mapBackground, radius = 2.5.dp.toPx(), center = wp)
                                    drawCircle(
                                        color = mapSafe,
                                        radius = 2.5.dp.toPx(),
                                        center = wp,
                                        style = Stroke(width = 1.5.dp.toPx())
                                    )
                                }
                            }
                        }

                        // Live worker position marker
                        val workerPt = project(
                            workerX.toFloat(),
                            workerY.toFloat()
                        )
                        drawCircle(color = mapAccent.copy(alpha = 0.22f), radius = 10.dp.toPx(), center = workerPt)
                        drawCircle(color = mapBackground, radius = 5.5.dp.toPx(), center = workerPt)
                        drawCircle(color = mapAccent, radius = 4.dp.toPx(), center = workerPt)

                        val youLayout = textMeasurer.measure(text = "YOU", style = workerLabelStyle)
                        val youPadH = 3.5.dp.toPx()
                        val youPadV = 1.dp.toPx()
                        val youW = youLayout.size.width + youPadH * 2f
                        val youH = youLayout.size.height + youPadV * 2f
                        val youLeft = (workerPt.x - youW / 2f)
                            .coerceIn(2f, maxOf(2f, size.width - youW - 2f))
                        val youTop = (workerPt.y + 8.dp.toPx())
                            .coerceIn(2f, maxOf(2f, size.height - youH - 2f))
                        drawRoundRect(
                            color = Color(0xE60E100F),
                            topLeft = Offset(youLeft, youTop),
                            size = Size(youW, youH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                        drawRoundRect(
                            color = mapAccent.copy(alpha = 0.55f),
                            topLeft = Offset(youLeft, youTop),
                            size = Size(youW, youH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                            style = Stroke(width = 1.dp.toPx())
                        )
                        drawText(
                            textLayoutResult = youLayout,
                            color = mapAccent,
                            topLeft = Offset(youLeft + youPadH, youTop + youPadV)
                        )

                        // 5 Live camp pins with status coloring, selection ring, and compact labels
                        val pinSize = 15.dp.toPx()
                        val pinHalf = pinSize / 2f
                        val pinCorner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                        val pillPadH = 4.dp.toPx()
                        val pillPadV = 1.5.dp.toPx()
                        val pillCorner = CornerRadius(3.5.dp.toPx(), 3.5.dp.toPx())

                        camps.forEach { camp ->
                            val pt = project(camp.x.toFloat(), camp.y.toFloat())
                            val isSelected = camp.id == selectedCampId
                            val isOptimal = camp.id == optimalRoute?.camp?.id
                            val (pinStroke, pinFill) = when (camp.status) {
                                "DESTROYED" -> mapHazard to Color(0xFF2B1416)
                                "OVERCROWDED", "DAMAGED" -> mapCaution to Color(0xFF261E12)
                                else -> mapSafe to Color(0xFF14241C)
                            }

                            if (isSelected) {
                                val ringPad = 3.5.dp.toPx()
                                drawRoundRect(
                                    color = mapAccent,
                                    topLeft = Offset(pt.x - pinHalf - ringPad, pt.y - pinHalf - ringPad),
                                    size = Size(pinSize + ringPad * 2f, pinSize + ringPad * 2f),
                                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                                    style = Stroke(width = 2.dp.toPx())
                                )
                            } else if (isOptimal) {
                                val ringPad = 3.dp.toPx()
                                drawRoundRect(
                                    color = mapSafe.copy(alpha = 0.55f),
                                    topLeft = Offset(pt.x - pinHalf - ringPad, pt.y - pinHalf - ringPad),
                                    size = Size(pinSize + ringPad * 2f, pinSize + ringPad * 2f),
                                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                                    style = Stroke(width = 1.25.dp.toPx())
                                )
                            }

                            drawRoundRect(
                                color = pinFill,
                                topLeft = Offset(pt.x - pinHalf, pt.y - pinHalf),
                                size = Size(pinSize, pinSize),
                                cornerRadius = pinCorner
                            )
                            drawRoundRect(
                                color = pinStroke,
                                topLeft = Offset(pt.x - pinHalf, pt.y - pinHalf),
                                size = Size(pinSize, pinSize),
                                cornerRadius = pinCorner,
                                style = Stroke(width = 1.75.dp.toPx())
                            )

                            if (camp.status == "DESTROYED") {
                                val arm = 3.5.dp.toPx()
                                drawLine(
                                    color = mapHazard,
                                    start = Offset(pt.x - arm, pt.y - arm),
                                    end = Offset(pt.x + arm, pt.y + arm),
                                    strokeWidth = 1.75.dp.toPx(),
                                    cap = StrokeCap.Square
                                )
                                drawLine(
                                    color = mapHazard,
                                    start = Offset(pt.x + arm, pt.y - arm),
                                    end = Offset(pt.x - arm, pt.y + arm),
                                    strokeWidth = 1.75.dp.toPx(),
                                    cap = StrokeCap.Square
                                )
                            } else {
                                drawCircle(color = pinStroke, radius = 2.5.dp.toPx(), center = pt)
                            }

                            val bedTag = if (camp.status == "DESTROYED") "X" else "${camp.availableBeds}"
                            val layout = textMeasurer.measure(
                                text = "${camp.code} · $bedTag",
                                style = labelStyle
                            )
                            val pillW = layout.size.width + pillPadH * 2f
                            val pillH = layout.size.height + pillPadV * 2f
                            val placeBelow = camp.y >= 430.0
                            val rawTop = if (placeBelow) {
                                pt.y + pinHalf + 4.dp.toPx()
                            } else {
                                pt.y - pinHalf - 4.dp.toPx() - pillH
                            }
                            val pillLeft = (pt.x - pillW / 2f)
                                .coerceIn(2f, maxOf(2f, size.width - pillW - 2f))
                            val pillTop = rawTop
                                .coerceIn(2f, maxOf(2f, size.height - pillH - 2f))

                            val pillBorder = when {
                                isSelected -> mapAccent
                                camp.status == "DESTROYED" -> mapHazard.copy(alpha = 0.55f)
                                else -> Color(0x2EEDEDEB)
                            }
                            val pillTextColor = when {
                                camp.status == "DESTROYED" -> Color(0xFFF3A6A8)
                                isSelected -> mapInk
                                else -> mapMutedInk
                            }

                            drawRoundRect(
                                color = Color(0xE60E100F),
                                topLeft = Offset(pillLeft, pillTop),
                                size = Size(pillW, pillH),
                                cornerRadius = pillCorner
                            )
                            drawRoundRect(
                                color = pillBorder,
                                topLeft = Offset(pillLeft, pillTop),
                                size = Size(pillW, pillH),
                                cornerRadius = pillCorner,
                                style = Stroke(width = 1.dp.toPx())
                            )
                            drawText(
                                textLayoutResult = layout,
                                color = pillTextColor,
                                topLeft = Offset(pillLeft + pillPadH, pillTop + pillPadV)
                            )
                        }
                    }
                }
            }
        }
    }
}
