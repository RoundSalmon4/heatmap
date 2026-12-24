@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.roundsalmon4.heatmap.ui

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roundsalmon4.heatmap.AppTab
import com.roundsalmon4.heatmap.model.GPS_PLAN_WIDTH_METERS
import com.roundsalmon4.heatmap.model.GpsFix
import com.roundsalmon4.heatmap.model.NormalizedPoint
import com.roundsalmon4.heatmap.model.PlanObject
import com.roundsalmon4.heatmap.model.PlanObjectType
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.activeFloor
import com.roundsalmon4.heatmap.model.bestRssiFor

private const val WALL_POINT_MIN_DISTANCE = 0.006f

data class MapGeometry(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float
) {
    fun screen(nx: Float, ny: Float): Offset = Offset(left + nx * width, top + ny * height)

    fun normalized(offset: Offset): NormalizedPoint? {
        if (width <= 0f || height <= 0f) return null
        val nx = (offset.x - left) / width
        val ny = (offset.y - top) / height
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null
        return NormalizedPoint(nx, ny)
    }
}

fun computeMapGeometry(
    canvasSize: IntSize,
    planWidth: Int,
    planHeight: Int,
    zoom: Float,
    pan: Offset
): MapGeometry? {
    if (canvasSize.width <= 0 || canvasSize.height <= 0 || planWidth <= 0 || planHeight <= 0) {
        return null
    }
    val canvasWidth = canvasSize.width.toFloat()
    val canvasHeight = canvasSize.height.toFloat()
    val margin = minOf(canvasWidth, canvasHeight) * 0.05f
    val availableWidth = (canvasWidth - margin * 2f).coerceAtLeast(1f)
    val availableHeight = (canvasHeight - margin * 2f).coerceAtLeast(1f)
    val baseScale = minOf(availableWidth / planWidth, availableHeight / planHeight)
    val width = planWidth * baseScale * zoom
    val height = planHeight * baseScale * zoom
    val left = (canvasWidth - width) / 2f + pan.x
    val top = (canvasHeight - height) / 2f + pan.y
    return MapGeometry(left = left, top = top, width = width, height = height)
}

@Composable
fun MapCanvas(
    floorPlan: ImageBitmap?,
    heatmap: ImageBitmap?,
    survey: Survey,
    pendingPoint: NormalizedPoint?,
    tab: AppTab,
    isBusy: Boolean,
    wallDrawingEnabled: Boolean,
    objectTool: PlanObjectType?,
    selectedObjectId: String?,
    gpsEnabled: Boolean,
    gpsFix: GpsFix?,
    gpsTrail: List<NormalizedPoint>,
    calibrationTarget: NormalizedPoint?,
    calibrationPoints: List<NormalizedPoint>,
    onTap: (NormalizedPoint) -> Unit,
    onWallStrokeFinished: (List<NormalizedPoint>) -> Unit,
    onObjectMoved: (String, NormalizedPoint) -> Unit,
    modifier: Modifier = Modifier
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var activeWallStroke by remember { mutableStateOf<List<NormalizedPoint>>(emptyList()) }
    var draggingObjectId by remember { mutableStateOf<String?>(null) }
    var dragPreviewPoint by remember { mutableStateOf<NormalizedPoint?>(null) }

    val activeFloor = survey.activeFloor()
    val plan = activeFloor.floorPlan
    val planKey = "${survey.selectedFloorId}:${plan?.fileName}:${plan?.widthPx}x${plan?.heightPx}:${plan?.widthMeters}"
    val planWidth = floorPlan?.width ?: 1
    val planHeight = floorPlan?.height ?: 1
    LaunchedEffect(planKey) {
        zoom = 1f
        pan = Offset.Zero
        activeWallStroke = emptyList()
        draggingObjectId = null
        dragPreviewPoint = null
    }
    LaunchedEffect(wallDrawingEnabled) {
        if (!wallDrawingEnabled) activeWallStroke = emptyList()
    }
    LaunchedEffect(objectTool) {
        if (objectTool == null) {
            draggingObjectId = null
            dragPreviewPoint = null
        }
    }

    val geometry = remember(canvasSize, planWidth, planHeight, zoom, pan) {
        computeMapGeometry(canvasSize, planWidth, planHeight, zoom, pan)
    }
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnWallStroke by rememberUpdatedState(onWallStrokeFinished)
    val currentOnObjectMoved by rememberUpdatedState(onObjectMoved)
    val currentTab by rememberUpdatedState(tab)
    val currentBusy by rememberUpdatedState(isBusy)

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        zoom = (zoom * zoomChange).coerceIn(1f, 5f)
        pan += panChange
    }

    val editingObjects = tab == AppTab.Survey && objectTool != null && !wallDrawingEnabled
    val gestureModifier = when {
        wallDrawingEnabled -> {
            Modifier.pointerInput(planKey, planWidth, planHeight, canvasSize, zoom, pan, wallDrawingEnabled) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val start = geometry?.normalized(offset)
                        activeWallStroke = if (start != null) listOf(start) else emptyList()
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val point = geometry?.normalized(change.position)
                        if (point != null) {
                            val last = activeWallStroke.lastOrNull()
                            if (last == null) {
                                activeWallStroke = listOf(point)
                            } else {
                                val dx = point.x - last.x
                                val dy = point.y - last.y
                                if (dx * dx + dy * dy > WALL_POINT_MIN_DISTANCE * WALL_POINT_MIN_DISTANCE) {
                                    activeWallStroke = activeWallStroke + point
                                }
                            }
                        }
                    },
                    onDragEnd = {
                        val finished = activeWallStroke
                        activeWallStroke = emptyList()
                        if (finished.size >= 2) currentOnWallStroke(finished)
                    },
                    onDragCancel = {
                        activeWallStroke = emptyList()
                    }
                )
            }
        }
        editingObjects -> {
            Modifier
                .pointerInput(planKey, planWidth, planHeight, canvasSize, zoom, pan, tab, isBusy, editingObjects) {
                    detectTapGestures(
                        onDoubleTap = {
                            zoom = 1f
                            pan = Offset.Zero
                        },
                        onTap = { offset ->
                            if (currentTab == AppTab.Survey && !currentBusy) {
                                geometry?.normalized(offset)?.let { currentOnTap(it) }
                            }
                        }
                    )
                }
                .pointerInput(
                    planKey,
                    planWidth,
                    planHeight,
                    canvasSize,
                    zoom,
                    pan,
                    editingObjects,
                    activeFloor.objects
                ) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            if (currentTab == AppTab.Survey && !currentBusy) {
                                val norm = geometry?.normalized(offset)
                                val hit = norm?.let { planObjectAtPoint(activeFloor.objects, it) }
                                if (hit != null) {
                                    draggingObjectId = hit.id
                                    dragPreviewPoint = NormalizedPoint(hit.x, hit.y)
                                }
                            }
                        },
                        onDrag = { change, dragAmount ->
                            val id = draggingObjectId
                            val obj = id?.let { objectId ->
                                activeFloor.objects.firstOrNull { it.id == objectId }
                            }
                            val geom = geometry
                            if (id != null && obj != null && geom != null) {
                                change.consume()
                                val current = dragPreviewPoint ?: NormalizedPoint(obj.x, obj.y)
                                val screen = geom.screen(current.x, current.y)
                                val nx = (screen.x + dragAmount.x - geom.left) / geom.width
                                val ny = (screen.y + dragAmount.y - geom.top) / geom.height
                                val halfWidth = obj.width / 2f
                                val halfHeight = obj.height / 2f
                                dragPreviewPoint = NormalizedPoint(
                                    nx.coerceIn(halfWidth, 1f - halfWidth),
                                    ny.coerceIn(halfHeight, 1f - halfHeight)
                                )
                            }
                        },
                        onDragEnd = {
                            val id = draggingObjectId
                            val point = dragPreviewPoint
                            draggingObjectId = null
                            dragPreviewPoint = null
                            if (id != null && point != null) currentOnObjectMoved(id, point)
                        },
                        onDragCancel = {
                            draggingObjectId = null
                            dragPreviewPoint = null
                        }
                    )
                }
        }
        else -> {
            Modifier
                .pointerInput(planKey, planWidth, planHeight, canvasSize, zoom, pan, tab, isBusy) {
                    detectTapGestures(
                        onDoubleTap = {
                            zoom = 1f
                            pan = Offset.Zero
                        },
                        onTap = { offset ->
                            if (currentTab == AppTab.Survey && !currentBusy) {
                                geometry?.normalized(offset)?.let { currentOnTap(it) }
                            }
                        }
                    )
                }
                .transformable(state = transformState)
        }
    }

    Box(
        modifier = modifier
            .background(Color(0xFFDCE2E8))
            .onSizeChanged { canvasSize = it }
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier)
        ) {
            val currentGeometry = computeMapGeometry(
                canvasSize = canvasSize,
                planWidth = planWidth,
                planHeight = planHeight,
                zoom = zoom,
                pan = pan
            ) ?: return@Canvas
            val planBitmap = floorPlan ?: return@Canvas
            val target = RectF(
                currentGeometry.left,
                currentGeometry.top,
                currentGeometry.left + currentGeometry.width,
                currentGeometry.top + currentGeometry.height
            )
            val nativeCanvas = drawContext.canvas.nativeCanvas

            val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            nativeCanvas.drawBitmap(planBitmap.asAndroidBitmap(), null, target, bitmapPaint)

            if (tab == AppTab.Heatmap && heatmap != null) {
                nativeCanvas.drawBitmap(heatmap.asAndroidBitmap(), null, target, bitmapPaint)
            }

            val previewPoint = dragPreviewPoint
            val previewId = draggingObjectId
            val displayObjects = if (previewId != null && previewPoint != null) {
                activeFloor.objects.map { obj ->
                    if (obj.id == previewId) {
                        obj.copy(x = previewPoint.x, y = previewPoint.y)
                    } else {
                        obj
                    }
                }
            } else {
                activeFloor.objects
            }
            drawPlanObjects(
                objects = displayObjects,
                selectedObjectId = if (tab == AppTab.Survey) selectedObjectId else null,
                geometry = currentGeometry
            )

            for (stroke in activeFloor.wallStrokes) {
                drawWallStroke(
                    points = stroke,
                    geometry = currentGeometry,
                    color = Color(0xFF4A4F57),
                    width = 4.5.dp.toPx()
                )
            }
            if (wallDrawingEnabled && activeWallStroke.isNotEmpty()) {
                drawWallStroke(
                    points = activeWallStroke,
                    geometry = currentGeometry,
                    color = Color(0xFF1565C0),
                    width = 4.dp.toPx()
                )
            }

            val ordered = activeFloor.points.sortedBy { it.order }
            val screenPoints = ordered.map { currentGeometry.screen(it.x, it.y) }
            if (screenPoints.size > 1) {
                val path = Path().apply {
                    moveTo(screenPoints.first().x, screenPoints.first().y)
                    for (index in 1 until screenPoints.size) {
                        lineTo(screenPoints[index].x, screenPoints[index].y)
                    }
                }
                drawPath(
                    path = path,
                    color = Color.White.copy(alpha = 0.92f),
                    style = Stroke(
                        width = 5.5.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
                drawPath(
                    path = path,
                    color = Color(0xFF1E6EF5),
                    style = Stroke(
                        width = 2.8.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            }
            val markerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                color = android.graphics.Color.WHITE
            }
            for (index in screenPoints.indices) {
                val point = screenPoints[index]
                drawCircle(color = Color.White, radius = 10.5.dp.toPx(), center = point)
                drawCircle(color = Color(0xFF1E6EF5), radius = 8.2.dp.toPx(), center = point)
                val label = ordered.getOrNull(index)?.order?.toString() ?: (index + 1).toString()
                markerTextPaint.textSize = if (label.length >= 3) 7.sp.toPx() else 10.sp.toPx()
                val baseline = point.y - (markerTextPaint.ascent() + markerTextPaint.descent()) / 2f
                nativeCanvas.drawText(label, point.x, baseline, markerTextPaint)
            }

            if (tab == AppTab.Heatmap) {
                val ssid = survey.selectedSsid
                if (!ssid.isNullOrBlank() && ordered.isNotEmpty()) {
                    val bestPoint = ordered.maxByOrNull {
                        it.bestRssiFor(ssid, survey.bandFilter) ?: Int.MIN_VALUE
                    }
                    val bestRssi = bestPoint?.bestRssiFor(ssid, survey.bandFilter)
                    if (bestPoint != null && bestRssi != null && bestRssi > -90) {
                        val anchor = currentGeometry.screen(bestPoint.x, bestPoint.y)
                        drawApBadge(
                            nativeCanvas = nativeCanvas,
                            anchor = anchor,
                            label = "AP  $ssid",
                            canvasWidth = canvasSize.width.toFloat(),
                            canvasHeight = canvasSize.height.toFloat()
                        )
                    }
                }
            }

            if (tab == AppTab.Survey && gpsEnabled) {
                drawGpsOverlay(
                    trail = gpsTrail,
                    fix = gpsFix,
                    geometry = currentGeometry,
                    planWidthMeters = plan?.widthMeters ?: GPS_PLAN_WIDTH_METERS
                )
            }

            if (tab == AppTab.Survey && (calibrationTarget != null || calibrationPoints.isNotEmpty())) {
                drawCalibrationOverlay(
                    target = calibrationTarget,
                    points = calibrationPoints,
                    geometry = currentGeometry
                )
            }

            if (tab == AppTab.Survey && !wallDrawingEnabled && pendingPoint != null) {
                val marker = currentGeometry.screen(pendingPoint.x, pendingPoint.y)
                drawCircle(color = Color.White.copy(alpha = 0.95f), radius = 12.dp.toPx(), center = marker)
                drawCircle(
                    color = Color(0xFFF57C00),
                    radius = 12.dp.toPx(),
                    center = marker,
                    style = Stroke(width = 3.dp.toPx())
                )
                drawCircle(color = Color(0xFFF57C00), radius = 5.dp.toPx(), center = marker)
            }
        }

        if (floorPlan == null) {
            Text(
                text = "Loading floor plan...",
                color = Color(0xFF42505C),
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

private fun DrawScope.drawPlanObjects(
    objects: List<PlanObject>,
    selectedObjectId: String?,
    geometry: MapGeometry
) {
    if (objects.isEmpty()) return
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = android.graphics.Color.rgb(38, 50, 56)
    }
    for (obj in objects) {
        val center = geometry.screen(obj.x, obj.y)
        val width = (obj.width * geometry.width).coerceAtLeast(2f)
        val height = (obj.height * geometry.height).coerceAtLeast(2f)
        val topLeft = Offset(center.x - width / 2f, center.y - height / 2f)
        val size = Size(width, height)
        val selected = obj.id == selectedObjectId
        val strokeWidth = (if (selected) 2.2.dp else 1.6.dp).toPx()
        when (obj.type) {
            PlanObjectType.Room -> {
                drawRect(
                    color = Color(0xFFEDF3F8).copy(alpha = 0.78f),
                    topLeft = topLeft,
                    size = size
                )
                drawRect(
                    color = Color(0xFF37474F),
                    topLeft = topLeft,
                    size = size,
                    style = Stroke(width = 3.2.dp.toPx())
                )
                val inset = 2.dp.toPx()
                if (width > inset * 2f + 2f && height > inset * 2f + 2f) {
                    drawRect(
                        color = Color(0xFFF7F4EE).copy(alpha = 0.9f),
                        topLeft = Offset(topLeft.x + inset, topLeft.y + inset),
                        size = Size(width - inset * 2f, height - inset * 2f),
                        style = Stroke(width = 1.1.dp.toPx())
                    )
                }
            }
            PlanObjectType.Wall -> {
                drawRoundRect(
                    color = Color(0xFF455A64),
                    topLeft = topLeft,
                    size = size,
                    cornerRadius = CornerRadius(
                        minOf(width, height) * 0.35f,
                        minOf(width, height) * 0.35f
                    )
                )
                if (width > 6.dp.toPx() && height > 3.dp.toPx()) {
                    drawLine(
                        color = Color(0xFF90A4AE).copy(alpha = 0.6f),
                        start = Offset(topLeft.x + 2.dp.toPx(), center.y),
                        end = Offset(topLeft.x + width - 2.dp.toPx(), center.y),
                        strokeWidth = 1.dp.toPx()
                    )
                }
            }
            PlanObjectType.Door -> {
                val ink = Color(0xFF6D4C41)
                val hinge = Offset(topLeft.x, topLeft.y + height)
                drawLine(
                    color = ink.copy(alpha = 0.35f),
                    start = hinge,
                    end = Offset(topLeft.x + width, hinge.y),
                    strokeWidth = 1.2.dp.toPx()
                )
                drawArc(
                    color = ink.copy(alpha = 0.85f),
                    startAngle = 270f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(topLeft.x - width, topLeft.y),
                    size = Size(width * 2f, height * 2f),
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
                )
                drawLine(
                    color = ink,
                    start = hinge,
                    end = Offset(topLeft.x, topLeft.y),
                    strokeWidth = 2.4.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawCircle(color = ink, radius = 2.dp.toPx(), center = hinge)
            }
            PlanObjectType.Window -> {
                drawRect(
                    color = Color(0xFFE1F5FE).copy(alpha = 0.8f),
                    topLeft = topLeft,
                    size = size
                )
                drawRect(
                    color = Color(0xFF37474F),
                    topLeft = topLeft,
                    size = size,
                    style = Stroke(width = 1.8.dp.toPx())
                )
                val innerLeft = topLeft.x + 1.8.dp.toPx()
                val innerRight = topLeft.x + width - 1.8.dp.toPx()
                if (innerRight > innerLeft) {
                    val glass = Color(0xFF0288D1)
                    val lineOneY = topLeft.y + height * 0.33f
                    val lineTwoY = topLeft.y + height * 0.67f
                    drawLine(
                        color = glass,
                        start = Offset(innerLeft, lineOneY),
                        end = Offset(innerRight, lineOneY),
                        strokeWidth = 1.4.dp.toPx()
                    )
                    drawLine(
                        color = glass,
                        start = Offset(innerLeft, lineTwoY),
                        end = Offset(innerRight, lineTwoY),
                        strokeWidth = 1.4.dp.toPx()
                    )
                }
            }
        }
        if (obj.type == PlanObjectType.Room) {
            val label = obj.type.label
            textPaint.textSize = 10.sp.toPx()
            if (width >= textPaint.measureText(label) + 10.dp.toPx() &&
                height >= textPaint.textSize + 7.dp.toPx()
            ) {
                val baseline = center.y - (textPaint.ascent() + textPaint.descent()) / 2f
                drawContext.canvas.nativeCanvas.drawText(label, center.x, baseline, textPaint)
            }
        }
        if (selected) {
            val pad = 5.dp.toPx()
            val highlightTopLeft = Offset(topLeft.x - pad, topLeft.y - pad)
            val highlightSize = Size(width + pad * 2f, height + pad * 2f)
            drawRect(
                color = Color.White,
                topLeft = highlightTopLeft,
                size = highlightSize,
                style = Stroke(width = 5.dp.toPx())
            )
            drawRect(
                color = Color(0xFF1565C0),
                topLeft = highlightTopLeft,
                size = highlightSize,
                style = Stroke(width = 2.dp.toPx())
            )
        }
    }
}

private fun planObjectAtPoint(objects: List<PlanObject>, point: NormalizedPoint): PlanObject? {
    val padX = 0.016f
    val padY = 0.03f
    return objects.asReversed().firstOrNull { obj ->
        val halfWidth = obj.width / 2f
        val halfHeight = obj.height / 2f
        point.x >= obj.x - halfWidth - padX &&
            point.x <= obj.x + halfWidth + padX &&
            point.y >= obj.y - halfHeight - padY &&
            point.y <= obj.y + halfHeight + padY
    }
}

private fun DrawScope.drawGpsOverlay(
    trail: List<NormalizedPoint>,
    fix: GpsFix?,
    geometry: MapGeometry,
    planWidthMeters: Float
) {
    if (trail.size > 1) {
        val path = Path().apply {
            val first = geometry.screen(trail[0].x, trail[0].y)
            moveTo(first.x, first.y)
            for (index in 1 until trail.size) {
                val next = geometry.screen(trail[index].x, trail[index].y)
                lineTo(next.x, next.y)
            }
        }
        drawPath(
            path = path,
            color = Color(0xFF1565C0).copy(alpha = 0.55f),
            style = Stroke(
                width = 2.5.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
    if (fix == null) return
    val center = geometry.screen(fix.x, fix.y)
    if (fix.accuracyMeters > 0f) {
        val accuracyRadius = (
            (fix.accuracyMeters / planWidthMeters.coerceAtLeast(1f)) * geometry.width
            ).coerceIn(10.dp.toPx(), geometry.width * 0.45f)
        drawCircle(
            color = Color(0xFF1565C0).copy(alpha = 0.10f),
            radius = accuracyRadius,
            center = center
        )
        drawCircle(
            color = Color(0xFF1565C0).copy(alpha = 0.35f),
            radius = accuracyRadius,
            center = center,
            style = Stroke(width = 1.5.dp.toPx())
        )
    }
    drawCircle(color = Color.White, radius = 9.dp.toPx(), center = center)
    drawCircle(color = Color(0xFF1565C0), radius = 6.dp.toPx(), center = center)
}

private fun DrawScope.drawCalibrationOverlay(
    target: NormalizedPoint?,
    points: List<NormalizedPoint>,
    geometry: MapGeometry
) {
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = android.graphics.Color.WHITE
        textSize = 9.sp.toPx()
    }
    for (index in points.indices) {
        val center = geometry.screen(points[index].x, points[index].y)
        drawCircle(color = Color.White, radius = 9.5.dp.toPx(), center = center)
        drawCircle(color = Color(0xFF2E7D32), radius = 7.5.dp.toPx(), center = center)
        val label = (index + 1).toString()
        val baseline = center.y - (textPaint.ascent() + textPaint.descent()) / 2f
        drawContext.canvas.nativeCanvas.drawText(label, center.x, baseline, textPaint)
    }
    if (target != null) {
        val center = geometry.screen(target.x, target.y)
        drawCircle(
            color = Color.White.copy(alpha = 0.85f),
            radius = 13.dp.toPx(),
            center = center
        )
        drawCircle(
            color = Color(0xFF2E7D32),
            radius = 13.dp.toPx(),
            center = center,
            style = Stroke(width = 2.5.dp.toPx())
        )
        drawLine(
            color = Color(0xFF2E7D32),
            start = Offset(center.x - 7.dp.toPx(), center.y),
            end = Offset(center.x + 7.dp.toPx(), center.y),
            strokeWidth = 1.8.dp.toPx()
        )
        drawLine(
            color = Color(0xFF2E7D32),
            start = Offset(center.x, center.y - 7.dp.toPx()),
            end = Offset(center.x, center.y + 7.dp.toPx()),
            strokeWidth = 1.8.dp.toPx()
        )
    }
}

private fun DrawScope.drawWallStroke(
    points: List<NormalizedPoint>,
    geometry: MapGeometry,
    color: Color,
    width: Float
) {
    if (points.isEmpty()) return
    if (points.size == 1) {
        drawCircle(
            color = color,
            radius = width,
            center = geometry.screen(points[0].x, points[0].y)
        )
        return
    }
    val path = Path().apply {
        val first = geometry.screen(points[0].x, points[0].y)
        moveTo(first.x, first.y)
        for (index in 1 until points.size) {
            val next = geometry.screen(points[index].x, points[index].y)
            lineTo(next.x, next.y)
        }
    }
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
}

private fun DrawScope.drawApBadge(
    nativeCanvas: android.graphics.Canvas,
    anchor: Offset,
    label: String,
    canvasWidth: Float,
    canvasHeight: Float
) {
    val labelTextSize = 12.sp.toPx()
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = labelTextSize
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = android.graphics.Color.rgb(21, 101, 192)
    }
    val shown = if (label.length > 28) label.take(25) + "..." else label
    val textWidth = textPaint.measureText(shown)
    val padH = 10.dp.toPx()
    val padV = 6.dp.toPx()
    val pillWidth = textWidth + padH * 2f
    val pillHeight = labelTextSize + padV * 2f
    val edge = 8.dp.toPx()
    val maxLeft = (canvasWidth - pillWidth - edge).coerceAtLeast(edge)
    val left = (anchor.x - pillWidth / 2f).coerceIn(edge, maxLeft)
    var top = anchor.y - 36.dp.toPx() - pillHeight
    val minTop = edge
    val maxTop = (canvasHeight - pillHeight - edge).coerceAtLeast(edge)
    if (top < minTop) {
        top = (anchor.y + 20.dp.toPx()).coerceAtMost(maxTop)
    }
    val rect = RectF(left, top, left + pillWidth, top + pillHeight)
    val backgroundColor = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(242, 255, 255, 255)
    }
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5.dp.toPx()
        color = android.graphics.Color.rgb(21, 101, 192)
    }
    nativeCanvas.drawRoundRect(rect, pillHeight / 2f, pillHeight / 2f, backgroundColor)
    nativeCanvas.drawRoundRect(rect, pillHeight / 2f, pillHeight / 2f, borderPaint)
    val baseline = top + padV + labelTextSize * 0.82f
    nativeCanvas.drawText(shown, left + padH, baseline, textPaint)
    val pointerX = anchor.x.coerceIn(rect.left + 14.dp.toPx(), rect.right - 14.dp.toPx())
    nativeCanvas.drawLine(pointerX, rect.bottom, pointerX, anchor.y - 10.dp.toPx(), borderPaint)
}
