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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roundsalmon4.heatmap.AppTab
import com.roundsalmon4.heatmap.heatmap.HeatmapPalette
import com.roundsalmon4.heatmap.model.GPS_PLAN_WIDTH_METERS
import com.roundsalmon4.heatmap.model.GpsFix
import com.roundsalmon4.heatmap.model.HeatmapStyle
import com.roundsalmon4.heatmap.model.MIN_ROOM_SAMPLE_POINTS
import com.roundsalmon4.heatmap.model.NormalizedPoint
import com.roundsalmon4.heatmap.model.PlanObject
import com.roundsalmon4.heatmap.model.PlanObjectType
import com.roundsalmon4.heatmap.model.RoomSignalSummary
import com.roundsalmon4.heatmap.model.SamplePoint
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.activeFloor
import com.roundsalmon4.heatmap.model.bestRssiFor
import com.roundsalmon4.heatmap.model.displayName
import com.roundsalmon4.heatmap.model.pointCount
import kotlin.math.roundToInt

private const val MIN_ROOM_DIMENSION = 0.04f
private const val MAX_ROOM_DIMENSION = 0.95f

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
    objectTool: PlanObjectType?,
    selectedObjectId: String?,
    gpsEnabled: Boolean,
    gpsFix: GpsFix?,
    gpsTrail: List<NormalizedPoint>,
    radiusFraction: Float,
    scalePointA: NormalizedPoint?,
    scalePointB: NormalizedPoint?,
    showPlacementCrosshair: Boolean,
    roomEstimates: Map<String, RoomSignalSummary>,
    showRoomEstimates: Boolean,
    onTap: (NormalizedPoint) -> Unit,
    onObjectMoved: (String, NormalizedPoint) -> Unit,
    onObjectResized: (String, Float, Float, Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var draggingObjectId by remember { mutableStateOf<String?>(null) }
    var dragPreviewPoint by remember { mutableStateOf<NormalizedPoint?>(null) }
    var resizingObjectId by remember { mutableStateOf<String?>(null) }
    var resizePreviewObject by remember { mutableStateOf<PlanObject?>(null) }
    val cornerGripRadiusPx = with(LocalDensity.current) { 28.dp.toPx() }

    val activeFloor = survey.activeFloor()
    val plan = activeFloor.floorPlan
    val planKey = "${survey.selectedFloorId}:${plan?.fileName}:${plan?.widthPx}x${plan?.heightPx}:${plan?.widthMeters}"
    val planWidth = floorPlan?.width ?: 1
    val planHeight = floorPlan?.height ?: 1
    LaunchedEffect(planKey) {
        zoom = 1f
        pan = Offset.Zero
        draggingObjectId = null
        dragPreviewPoint = null
        resizingObjectId = null
        resizePreviewObject = null
    }
    LaunchedEffect(objectTool, selectedObjectId) {
        if (objectTool == null) {
            draggingObjectId = null
            dragPreviewPoint = null
            resizingObjectId = null
            resizePreviewObject = null
        }
    }

    val geometry = remember(canvasSize, planWidth, planHeight, zoom, pan) {
        computeMapGeometry(canvasSize, planWidth, planHeight, zoom, pan)
    }
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnObjectMoved by rememberUpdatedState(onObjectMoved)
    val currentOnObjectResized by rememberUpdatedState(onObjectResized)
    val currentTab by rememberUpdatedState(tab)
    val currentBusy by rememberUpdatedState(isBusy)

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        zoom = (zoom * zoomChange).coerceIn(1f, 5f)
        pan += panChange
    }

    val editingObjects = tab == AppTab.Survey && objectTool != null
    val gestureModifier = when {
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
                    selectedObjectId,
                    activeFloor.objects,
                    cornerGripRadiusPx
                ) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            if (currentTab == AppTab.Survey && !currentBusy) {
                                val geom = geometry
                                val selected = selectedObjectId?.let { id ->
                                    activeFloor.objects.firstOrNull {
                                        it.id == id && it.type == PlanObjectType.Room
                                    }
                                }
                                val handleCenter = if (selected != null && geom != null) {
                                    geom.screen(
                                        selected.x + selected.width / 2f,
                                        selected.y + selected.height / 2f
                                    )
                                } else {
                                    null
                                }
                                if (selected != null && handleCenter != null &&
                                    (offset - handleCenter).getDistance() <= cornerGripRadiusPx
                                ) {
                                    resizingObjectId = selected.id
                                    resizePreviewObject = selected
                                } else {
                                    val norm = geom?.normalized(offset)
                                    val hit = norm?.let { planObjectAtPoint(activeFloor.objects, it) }
                                    if (hit != null) {
                                        draggingObjectId = hit.id
                                        dragPreviewPoint = NormalizedPoint(hit.x, hit.y)
                                    }
                                }
                            }
                        },
                        onDrag = { change, dragAmount ->
                            val geom = geometry
                            val resizeId = resizingObjectId
                            val moveId = draggingObjectId
                            if (geom != null) {
                                if (resizeId != null) {
                                    val original = activeFloor.objects.firstOrNull { it.id == resizeId }
                                    if (original != null) {
                                        change.consume()
                                        val pointerX = ((change.position.x - geom.left) / geom.width).coerceIn(0f, 1f)
                                        val pointerY = ((change.position.y - geom.top) / geom.height).coerceIn(0f, 1f)
                                        val left = original.x - original.width / 2f
                                        val top = original.y - original.height / 2f
                                        val maxWidth = minOf(MAX_ROOM_DIMENSION, 1f - left)
                                            .coerceAtLeast(MIN_ROOM_DIMENSION)
                                        val maxHeight = minOf(MAX_ROOM_DIMENSION, 1f - top)
                                            .coerceAtLeast(MIN_ROOM_DIMENSION)
                                        val newWidth = (pointerX - left).coerceIn(MIN_ROOM_DIMENSION, maxWidth)
                                        val newHeight = (pointerY - top).coerceIn(MIN_ROOM_DIMENSION, maxHeight)
                                        resizePreviewObject = original.copy(
                                            x = (left + newWidth / 2f).coerceIn(newWidth / 2f, 1f - newWidth / 2f),
                                            y = (top + newHeight / 2f).coerceIn(newHeight / 2f, 1f - newHeight / 2f),
                                            width = newWidth,
                                            height = newHeight
                                        )
                                    }
                                } else if (moveId != null) {
                                    val obj = activeFloor.objects.firstOrNull { it.id == moveId }
                                    if (obj != null) {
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
                                }
                            }
                        },
                        onDragEnd = {
                            val resizeId = resizingObjectId
                            val resized = resizePreviewObject
                            val moveId = draggingObjectId
                            val point = dragPreviewPoint
                            resizingObjectId = null
                            resizePreviewObject = null
                            draggingObjectId = null
                            dragPreviewPoint = null
                            if (resizeId != null && resized != null) {
                                currentOnObjectResized(
                                    resizeId,
                                    resized.x,
                                    resized.y,
                                    resized.width,
                                    resized.height
                                )
                            } else if (moveId != null && point != null) {
                                currentOnObjectMoved(moveId, point)
                            }
                        },
                        onDragCancel = {
                            resizingObjectId = null
                            resizePreviewObject = null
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

            val ordered = if (survey.heatmapStyle == HeatmapStyle.RoomEstimate) {
                emptyList()
            } else {
                activeFloor.points.sortedBy { it.order }
            }
            val screenPoints = ordered.map { currentGeometry.screen(it.x, it.y) }
            if (tab == AppTab.Survey && screenPoints.isNotEmpty()) {
                val ringRadius = (radiusFraction * currentGeometry.width).coerceAtLeast(4.dp.toPx())
                for (point in screenPoints) {
                    drawCircle(
                        color = Color(0xFF1E6EF5).copy(alpha = 0.05f),
                        radius = ringRadius,
                        center = point
                    )
                    drawCircle(
                        color = Color(0xFF1E6EF5).copy(alpha = 0.32f),
                        radius = ringRadius,
                        center = point,
                        style = Stroke(
                            width = 1.2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(
                                floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                                0f
                            )
                        )
                    )
                }
            }

            val resizePreview = resizePreviewObject
            val resizingId = resizingObjectId
            val previewPoint = dragPreviewPoint
            val previewId = draggingObjectId
            val displayObjects = when {
                resizingId != null && resizePreview != null -> activeFloor.objects.map { obj ->
                    if (obj.id == resizingId) resizePreview else obj
                }
                previewId != null && previewPoint != null -> activeFloor.objects.map { obj ->
                    if (obj.id == previewId) {
                        obj.copy(x = previewPoint.x, y = previewPoint.y)
                    } else {
                        obj
                    }
                }
                else -> activeFloor.objects
            }
            drawPlanObjects(
                objects = displayObjects,
                selectedObjectId = if (tab == AppTab.Survey) selectedObjectId else null,
                points = activeFloor.points,
                geometry = currentGeometry,
                roomEstimates = roomEstimates,
                showRoomEstimates = showRoomEstimates && tab == AppTab.Heatmap
            )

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

            if (tab == AppTab.Survey && (scalePointA != null || scalePointB != null)) {
                drawPlanScaleOverlay(
                    first = scalePointA,
                    second = scalePointB,
                    geometry = currentGeometry
                )
            }

            if (tab == AppTab.Survey && pendingPoint != null) {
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

            if (showPlacementCrosshair && tab == AppTab.Survey) {
                drawPlacementCrosshair()
            }
        }

        if (floorPlan == null) {
            Text(
                text = "Loading floor plan...",
                color = Color(0xFF42505C),
                modifier = Modifier.align(Alignment.Center)
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            FilledTonalButton(
                onClick = { zoom = (zoom * 1.25f).coerceIn(1f, 5f) },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.size(42.dp)
            ) {
                Text("+")
            }
            FilledTonalButton(
                onClick = {
                    zoom = (zoom / 1.25f).coerceIn(1f, 5f)
                    if (zoom <= 1.001f) pan = Offset.Zero
                },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.size(42.dp)
            ) {
                Text("-")
            }
            FilledTonalButton(
                onClick = {
                    zoom = 1f
                    pan = Offset.Zero
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Reset")
            }
        }

        if (showPlacementCrosshair && tab == AppTab.Survey) {
            val centerOffset = Offset(canvasSize.width / 2f, canvasSize.height / 2f)
            val centerPoint = geometry?.normalized(centerOffset)
            FilledTonalButton(
                onClick = {
                    if (!currentBusy) {
                        val currentGeometry = computeMapGeometry(
                            canvasSize,
                            planWidth,
                            planHeight,
                            zoom,
                            pan
                        )
                        currentGeometry?.normalized(centerOffset)?.let { currentOnTap(it) }
                    }
                },
                enabled = centerPoint != null && !isBusy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 54.dp)
            ) {
                Text("Place at crosshair")
            }
        }
    }
}

private fun DrawScope.drawPlanObjects(
    objects: List<PlanObject>,
    selectedObjectId: String?,
    points: List<SamplePoint>,
    geometry: MapGeometry,
    roomEstimates: Map<String, RoomSignalSummary>,
    showRoomEstimates: Boolean
) {
    if (objects.isEmpty()) return
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = android.graphics.Color.rgb(38, 50, 56)
    }
    val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    for (obj in objects) {
        if (obj.type != PlanObjectType.Room) continue
        val center = geometry.screen(obj.x, obj.y)
        val width = (obj.width * geometry.width).coerceAtLeast(2f)
        val height = (obj.height * geometry.height).coerceAtLeast(2f)
        val topLeft = Offset(center.x - width / 2f, center.y - height / 2f)
        val size = Size(width, height)
        val selected = obj.id == selectedObjectId
        val estimate = roomEstimates[obj.id]
        val estimateMode = roomEstimates.isNotEmpty()
        val estimateAverage = estimate?.averageDbm
        val fillColor = if (showRoomEstimates) {
            if (estimateAverage != null) {
                Color(HeatmapPalette.colorFor(estimateAverage)).copy(alpha = 0.62f)
            } else {
                Color(0xFFE6E9EC).copy(alpha = 0.82f)
            }
        } else {
            Color(0xFFEDF3F8).copy(alpha = 0.78f)
        }
        drawRect(
            color = fillColor,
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
                color = Color(0xFFF7F4EE).copy(alpha = if (showRoomEstimates) 0.35f else 0.9f),
                topLeft = Offset(topLeft.x + inset, topLeft.y + inset),
                size = Size(width - inset * 2f, height - inset * 2f),
                style = Stroke(width = 1.1.dp.toPx())
            )
        }
        val roomPointCount = if (estimateMode) {
            estimate?.readingCount ?: 0
        } else {
            obj.pointCount(points)
        }
        var label = obj.displayName()
        textPaint.textSize = 10.sp.toPx()
        hintPaint.textSize = 8.sp.toPx()
        val maxTextWidth = (width - 10.dp.toPx()).coerceAtLeast(0f)
        if (maxTextWidth > 0f) {
            while (label.length > 3 && textPaint.measureText(label) > maxTextWidth) {
                label = label.dropLast(4).trimEnd() + "..."
            }
            val nameFits = textPaint.measureText(label) <= maxTextWidth
            val nameHeight = textPaint.textSize + 4.dp.toPx()
            val hintHeight = hintPaint.textSize + 4.dp.toPx()
            if (nameFits && height >= nameHeight + hintHeight + 4.dp.toPx()) {
                val nameBaseline = center.y - hintPaint.textSize * 0.35f
                val hintBaseline = center.y + textPaint.textSize * 0.75f
                drawContext.canvas.nativeCanvas.drawText(label, center.x, nameBaseline, textPaint)
                val hint = when {
                    showRoomEstimates -> {
                        if (estimateAverage != null) {
                            "${estimateAverage.roundToInt()} dBm"
                        } else {
                            "No readings"
                        }
                    }
                    roomPointCount < MIN_ROOM_SAMPLE_POINTS -> "$roomPointCount/$MIN_ROOM_SAMPLE_POINTS pts"
                    else -> "$roomPointCount pts"
                }
                hintPaint.color = when {
                    showRoomEstimates && estimateAverage == null -> android.graphics.Color.rgb(90, 99, 107)
                    showRoomEstimates -> android.graphics.Color.rgb(20, 28, 34)
                    roomPointCount < MIN_ROOM_SAMPLE_POINTS -> android.graphics.Color.rgb(198, 40, 40)
                    else -> android.graphics.Color.rgb(46, 125, 50)
                }
                if (hintPaint.measureText(hint) <= maxTextWidth) {
                    drawContext.canvas.nativeCanvas.drawText(hint, center.x, hintBaseline, hintPaint)
                }
            } else if (nameFits && height >= textPaint.textSize + 7.dp.toPx()) {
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
            val handleCenter = Offset(topLeft.x + width, topLeft.y + height)
            drawCircle(
                color = Color.White,
                radius = 10.dp.toPx(),
                center = handleCenter
            )
            drawCircle(
                color = Color(0xFF1565C0),
                radius = 10.dp.toPx(),
                center = handleCenter,
                style = Stroke(width = 2.5.dp.toPx())
            )
            drawCircle(
                color = Color(0xFF1565C0),
                radius = 4.dp.toPx(),
                center = handleCenter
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

private fun DrawScope.drawPlanScaleOverlay(
    first: NormalizedPoint?,
    second: NormalizedPoint?,
    geometry: MapGeometry
) {
    val firstScreen = first?.let { geometry.screen(it.x, it.y) }
    val secondScreen = second?.let { geometry.screen(it.x, it.y) }
    if (firstScreen != null && secondScreen != null) {
        drawLine(
            color = Color.White.copy(alpha = 0.92f),
            start = firstScreen,
            end = secondScreen,
            strokeWidth = 5.dp.toPx(),
            cap = StrokeCap.Round
        )
        drawLine(
            color = Color(0xFFE65100),
            start = firstScreen,
            end = secondScreen,
            strokeWidth = 2.5.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = android.graphics.Color.WHITE
        textSize = 10.sp.toPx()
    }
    val endpoints = listOfNotNull(
        firstScreen?.let { it to "1" },
        secondScreen?.let { it to "2" }
    )
    for ((center, label) in endpoints) {
        drawCircle(color = Color.White, radius = 11.dp.toPx(), center = center)
        drawCircle(color = Color(0xFFE65100), radius = 9.dp.toPx(), center = center)
        val baseline = center.y - (textPaint.ascent() + textPaint.descent()) / 2f
        drawContext.canvas.nativeCanvas.drawText(label, center.x, baseline, textPaint)
    }
}

private fun DrawScope.drawPlacementCrosshair() {
    val center = Offset(size.width / 2f, size.height / 2f)
    val gap = 4.dp.toPx()
    val arm = 12.dp.toPx()
    val segments = listOf(
        Offset(center.x - gap - arm, center.y) to Offset(center.x - gap, center.y),
        Offset(center.x + gap, center.y) to Offset(center.x + gap + arm, center.y),
        Offset(center.x, center.y - gap - arm) to Offset(center.x, center.y - gap),
        Offset(center.x, center.y + gap) to Offset(center.x, center.y + gap + arm)
    )
    for ((start, end) in segments) {
        drawLine(
            color = Color.White,
            start = start,
            end = end,
            strokeWidth = 4.dp.toPx(),
            cap = StrokeCap.Round
        )
        drawLine(
            color = Color(0xFF1565C0),
            start = start,
            end = end,
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
    drawCircle(
        color = Color.White,
        radius = 6.dp.toPx(),
        center = center,
        style = Stroke(width = 3.5.dp.toPx())
    )
    drawCircle(
        color = Color(0xFF1565C0),
        radius = 5.dp.toPx(),
        center = center,
        style = Stroke(width = 1.6.dp.toPx())
    )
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
