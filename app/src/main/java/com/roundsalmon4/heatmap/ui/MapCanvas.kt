@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.roundsalmon4.heatmap.ui

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.geometry.Offset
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
import com.roundsalmon4.heatmap.model.NormalizedPoint
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.bestRssiFor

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
    onTap: (NormalizedPoint) -> Unit,
    modifier: Modifier = Modifier
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    val plan = survey.floorPlan
    val planKey = plan?.fileName ?: "none"
    val planWidth = floorPlan?.width ?: 1
    val planHeight = floorPlan?.height ?: 1
    LaunchedEffect(planKey) {
        zoom = 1f
        pan = Offset.Zero
    }

    val geometry = remember(canvasSize, planWidth, planHeight, zoom, pan) {
        computeMapGeometry(canvasSize, planWidth, planHeight, zoom, pan)
    }
    val currentOnTap by rememberUpdatedState(onTap)
    val currentTab by rememberUpdatedState(tab)
    val currentBusy by rememberUpdatedState(isBusy)

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        zoom = (zoom * zoomChange).coerceIn(1f, 5f)
        pan += panChange
    }

    Box(
        modifier = modifier
            .background(Color(0xFFDCE2E8))
            .onSizeChanged { canvasSize = it }
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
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

            val ordered = survey.points.sortedBy { it.order }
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
            for (point in screenPoints) {
                drawCircle(color = Color.White, radius = 7.5.dp.toPx(), center = point)
                drawCircle(color = Color(0xFF1E6EF5), radius = 4.8.dp.toPx(), center = point)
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
