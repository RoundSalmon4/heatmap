package com.roundsalmon4.heatmap.heatmap

import android.graphics.Bitmap
import android.os.SystemClock
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.activeFloor
import com.roundsalmon4.heatmap.model.bestRssiFor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class HeatSample(val x: Float, val y: Float, val rssiDbm: Float)

data class HeatStop(val dbm: Float, val color: Int)

object HeatmapPalette {
    val stops: List<HeatStop> = listOf(
        HeatStop(-80f, 0xFF1E88E5.toInt()),
        HeatStop(-73f, 0xFF00ACC1.toInt()),
        HeatStop(-67f, 0xFF43A047.toInt()),
        HeatStop(-60f, 0xFFAFB42B.toInt()),
        HeatStop(-52f, 0xFFF9A825.toInt()),
        HeatStop(-45f, 0xFFE64A19.toInt()),
        HeatStop(-35f, 0xFFC62828.toInt())
    )

    val minDbm: Float = stops.first().dbm
    val maxDbm: Float = stops.last().dbm

    fun colorFor(dbm: Float): Int {
        if (dbm <= stops.first().dbm) return stops.first().color
        if (dbm >= stops.last().dbm) return stops.last().color
        for (index in 0 until stops.lastIndex) {
            val left = stops[index]
            val right = stops[index + 1]
            if (dbm <= right.dbm) {
                val fraction = (dbm - left.dbm) / (right.dbm - left.dbm)
                return blend(left.color, right.color, fraction)
            }
        }
        return stops.last().color
    }

    fun legendArgb(): List<Int> = stops.map { it.color }

    private fun blend(start: Int, end: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        val r = (((start ushr 16) and 0xFF) * (1f - f) + ((end ushr 16) and 0xFF) * f).roundToInt()
        val g = (((start ushr 8) and 0xFF) * (1f - f) + ((end ushr 8) and 0xFF) * f).roundToInt()
        val b = ((start and 0xFF) * (1f - f) + (end and 0xFF) * f).roundToInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

object HeatmapEngine {
    const val DETECTION_FLOOR_DBM = -95f
    const val GRID_MAX_DIMENSION = 448

    private const val COLOR_LUT_MIN_DBM = -100f
    private const val COLOR_LUT_MAX_DBM = -30f
    private const val COLOR_LUT_SCALE = 511f / 70f
    private const val ALPHA_LUT_MAX_INDEX = 511
    private const val COLOR_LUT_MAX_INDEX = 511

    private val COLOR_LUT: IntArray = IntArray(COLOR_LUT_MAX_INDEX + 1) { index ->
        val dbm = COLOR_LUT_MIN_DBM + (COLOR_LUT_MAX_DBM - COLOR_LUT_MIN_DBM) * index / COLOR_LUT_MAX_INDEX
        HeatmapPalette.colorFor(dbm)
    }

    private val ALPHA_LUT: IntArray = IntArray(ALPHA_LUT_MAX_INDEX + 1) { index ->
        val normalizedDistance = sqrt(index.toFloat() / ALPHA_LUT_MAX_INDEX)
        val fade = ((1f - normalizedDistance) / 0.42f).coerceIn(0f, 1f)
        val smooth = fade * fade * (3f - 2f * fade)
        (smooth * 0.74f * 255f).roundToInt().coerceIn(0, 255)
    }

    fun samplesFor(survey: Survey, ssid: String?, bandFilter: BandFilter): List<HeatSample> {
        val floor = survey.activeFloor()
        if (ssid.isNullOrBlank() || floor.points.isEmpty()) return emptyList()
        val hasMatchingObservation = floor.points.any { point ->
            point.observations.any { it.ssid == ssid && bandFilter.accepts(it.band) }
        }
        if (!hasMatchingObservation) return emptyList()
        return floor.points.map { point ->
            val best = point.bestRssiFor(ssid, bandFilter)
            HeatSample(
                x = point.x,
                y = point.y,
                rssiDbm = (best ?: DETECTION_FLOOR_DBM).toFloat()
            )
        }
    }

    fun recommendedRadius(pointCount: Int): Float {
        if (pointCount <= 0) return 0.16f
        return (0.85f * sqrt(1.0 / pointCount)).toFloat().coerceIn(0.07f, 0.24f)
    }

    suspend fun render(
        samples: List<HeatSample>,
        planAspect: Float,
        radiusFraction: Float
    ): Bitmap? {
        if (samples.isEmpty() || planAspect <= 0f || radiusFraction <= 0f) return null
        val gridWidth = GRID_MAX_DIMENSION
        val gridHeight = (GRID_MAX_DIMENSION * planAspect).roundToInt().coerceAtLeast(1)
        val radius = radiusFraction.coerceIn(0.03f, 0.4f)
        val radiusSq = radius * radius
        val exactSq = 0.002f * 0.002f
        val yReach = radius / planAspect
        val startNs = SystemClock.elapsedRealtimeNanos()
        AppLog.i(
            "HeatmapEngine",
            "render start samples=${samples.size} grid=${gridWidth}x$gridHeight radius=$radius aspect=$planAspect"
        )

        val cellCount = gridWidth * gridHeight
        val sumWeights = FloatArray(cellCount)
        val sumValues = FloatArray(cellCount)
        val nearestSq = FloatArray(cellCount) { Float.MAX_VALUE }
        val exactValues = FloatArray(cellCount) { Float.NaN }

        for (sample in samples) {
            currentCoroutineContext().ensureActive()
            val minCol = ((sample.x - radius) * gridWidth).toInt().coerceIn(0, gridWidth - 1)
            val maxCol = ((sample.x + radius) * gridWidth).toInt().coerceIn(0, gridWidth - 1)
            val minRow = ((sample.y - yReach) * gridHeight).toInt().coerceIn(0, gridHeight - 1)
            val maxRow = ((sample.y + yReach) * gridHeight).toInt().coerceIn(0, gridHeight - 1)
            for (row in minRow..maxRow) {
                val ny = (row + 0.5f) / gridHeight
                val dy = (ny - sample.y) * planAspect
                val dySq = dy * dy
                if (dySq >= radiusSq) continue
                val rowOffset = row * gridWidth
                for (col in minCol..maxCol) {
                    val nx = (col + 0.5f) / gridWidth
                    val dx = nx - sample.x
                    val distSq = dx * dx + dySq
                    if (distSq >= radiusSq) continue
                    val index = rowOffset + col
                    if (distSq < exactSq) {
                        exactValues[index] = sample.rssiDbm
                        nearestSq[index] = 0f
                        continue
                    }
                    if (distSq < nearestSq[index]) nearestSq[index] = distSq
                    val uSq = distSq / radiusSq
                    val window = 1f - uSq
                    val weight = (window * window) / (distSq + 0.0004f)
                    sumWeights[index] += weight
                    sumValues[index] += weight * sample.rssiDbm
                }
            }
        }

        val pixels = IntArray(cellCount)
        var colored = 0
        for (row in 0 until gridHeight) {
            if ((row and 7) == 0) currentCoroutineContext().ensureActive()
            val rowOffset = row * gridWidth
            for (col in 0 until gridWidth) {
                val index = rowOffset + col
                val nearest = nearestSq[index]
                if (nearest == Float.MAX_VALUE) continue
                val exactValue = exactValues[index]
                val value = if (!exactValue.isNaN()) {
                    exactValue
                } else {
                    val weight = sumWeights[index]
                    if (weight <= 0f) continue
                    sumValues[index] / weight
                }
                val alphaIndex = ((nearest / radiusSq).coerceIn(0f, 1f) * ALPHA_LUT_MAX_INDEX).toInt()
                val alpha = ALPHA_LUT[alphaIndex]
                if (alpha <= 0) continue
                val colorIndex = ((value.coerceIn(COLOR_LUT_MIN_DBM, COLOR_LUT_MAX_DBM) - COLOR_LUT_MIN_DBM) * COLOR_LUT_SCALE).toInt().coerceIn(0, COLOR_LUT_MAX_INDEX)
                val color = COLOR_LUT[colorIndex]
                pixels[index] = (alpha shl 24) or (color and 0x00FFFFFF)
                colored++
            }
        }

        if (colored == 0) return null
        val bitmap = Bitmap.createBitmap(pixels, gridWidth, gridHeight, Bitmap.Config.ARGB_8888)
        val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L
        AppLog.i(
            "HeatmapEngine",
            "render done grid=${gridWidth}x$gridHeight coloredCells=$colored elapsedMs=$elapsedMs"
        )
        return bitmap
    }
}
