package com.roundsalmon4.heatmap.heatmap

import android.graphics.Bitmap
import android.os.SystemClock
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.bestRssiFor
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
    const val GRID_MAX_DIMENSION = 640

    fun samplesFor(survey: Survey, ssid: String?, bandFilter: BandFilter): List<HeatSample> {
        if (ssid.isNullOrBlank() || survey.points.isEmpty()) return emptyList()
        val hasMatchingObservation = survey.points.any { point ->
            point.observations.any { it.ssid == ssid && bandFilter.accepts(it.band) }
        }
        if (!hasMatchingObservation) return emptyList()
        return survey.points.map { point ->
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

    fun render(
        samples: List<HeatSample>,
        planAspect: Float,
        radiusFraction: Float
    ): Bitmap? {
        if (samples.isEmpty() || planAspect <= 0f || radiusFraction <= 0f) return null
        val gridWidth = GRID_MAX_DIMENSION
        val gridHeight = (GRID_MAX_DIMENSION * planAspect).roundToInt().coerceAtLeast(1)
        val radius = radiusFraction.coerceIn(0.03f, 0.45f)
        val startNs = SystemClock.elapsedRealtimeNanos()
        AppLog.i(
            "HeatmapEngine",
            "render start samples=${samples.size} grid=${gridWidth}x$gridHeight radius=$radius aspect=$planAspect"
        )

        val pixels = IntArray(gridWidth * gridHeight)
        var colored = 0
        val fadeStart = radius * 0.58f

        for (row in 0 until gridHeight) {
            val ny = (row + 0.5f) / gridHeight
            for (col in 0 until gridWidth) {
                val nx = (col + 0.5f) / gridWidth
                var sumWeight = 0f
                var sumWeightedValue = 0f
                var nearest = Float.MAX_VALUE
                var exact = false
                var exactValue = DETECTION_FLOOR_DBM

                for (sample in samples) {
                    val dx = nx - sample.x
                    val dy = (ny - sample.y) * planAspect
                    if (dx > radius || dx < -radius || dy > radius || dy < -radius) continue
                    val distance = sqrt(dx * dx + dy * dy)
                    if (distance >= radius) continue
                    if (distance < 0.002f) {
                        exact = true
                        exactValue = sample.rssiDbm
                        nearest = 0f
                        break
                    }
                    if (distance < nearest) nearest = distance
                    val u = distance / radius
                    val window = 1f - u * u
                    val weight = (window * window) / (distance * distance + 0.0004f)
                    sumWeight += weight
                    sumWeightedValue += weight * sample.rssiDbm
                }

                if (nearest == Float.MAX_VALUE) continue
                if (sumWeight <= 0f && !exact) continue
                val value = if (exact) exactValue else sumWeightedValue / sumWeight

                val fade = ((radius - nearest) / (radius - fadeStart)).coerceIn(0f, 1f)
                val smooth = fade * fade * (3f - 2f * fade)
                val alpha = (smooth * 0.74f * 255f).roundToInt().coerceIn(0, 255)
                if (alpha <= 0) continue

                val color = HeatmapPalette.colorFor(value)
                pixels[row * gridWidth + col] = (alpha shl 24) or (color and 0x00FFFFFF)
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
