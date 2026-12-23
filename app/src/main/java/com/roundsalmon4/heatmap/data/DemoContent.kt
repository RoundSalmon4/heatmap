package com.roundsalmon4.heatmap.data

import com.roundsalmon4.heatmap.model.Band
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.FloorData
import com.roundsalmon4.heatmap.model.FloorPlan
import com.roundsalmon4.heatmap.model.Observation
import com.roundsalmon4.heatmap.model.SamplePoint
import com.roundsalmon4.heatmap.model.Survey
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin

object DemoContent {
    const val DEMO_FILE_NAME = "demo_floorplan.png"
    const val HOME_SSID = "HomeNet"
    const val NEIGHBOR_SSID = "Oak-Street-5G"

    private const val PLAN_ASPECT = 0.625f
    private const val PLAN_WIDTH_METERS = 14f
    private const val AP_X = 0.20f
    private const val AP_Y = 0.36f

    private val walk: List<Pair<Float, Float>> = listOf(
        0.22f to 0.34f,
        0.14f to 0.28f,
        0.12f to 0.42f,
        0.30f to 0.30f,
        0.36f to 0.44f,
        0.15f to 0.62f,
        0.30f to 0.60f,
        0.36f to 0.76f,
        0.15f to 0.84f,
        0.32f to 0.86f,
        0.44f to 0.66f,
        0.46f to 0.34f,
        0.52f to 0.20f,
        0.62f to 0.18f,
        0.66f to 0.38f,
        0.50f to 0.48f,
        0.52f to 0.68f,
        0.66f to 0.80f,
        0.50f to 0.86f,
        0.76f to 0.24f,
        0.88f to 0.20f,
        0.92f to 0.40f,
        0.76f to 0.42f,
        0.74f to 0.62f,
        0.90f to 0.68f,
        0.88f to 0.86f
    )

    fun demoSurvey(): Survey {
        val baseTimeMs = 1_767_225_600_000L
        val points = walk.mapIndexed { index, (x, y) ->
            val dx = x - AP_X
            val dy = (y - AP_Y) * PLAN_ASPECT
            val distanceMeters = maxOf(0.6f, hypot(dx, dy) * PLAN_WIDTH_METERS).toDouble()
            val wobble24 = sin(index * 1.7f) * 1.2
            val wobble5 = cos(index * 1.3f) * 1.2
            val wobbleGuest = sin(index * 0.9f + 0.7f) * 1.5
            val rssi24 = (-36.0 - 36.0 * log10(distanceMeters) + wobble24)
                .roundToInt().coerceIn(-88, -34)
            val rssi5 = (-40.0 - 40.0 * log10(distanceMeters) + wobble5)
                .roundToInt().coerceIn(-90, -36)
            val guestRssi = (rssi5 - 14.0 + wobbleGuest)
                .roundToInt().coerceIn(-92, -48)

            SamplePoint(
                id = "demo-${(index + 1).toString().padStart(2, '0')}",
                order = index + 1,
                x = x,
                y = y,
                timestampMs = baseTimeMs + index * 45_000L,
                observations = listOf(
                    Observation(
                        bssid = "A4:2B:8C:10:20:30",
                        ssid = HOME_SSID,
                        frequencyMhz = 2437,
                        channel = 6,
                        band = Band.GHz24,
                        rssiDbm = rssi24,
                        channelWidthMhz = 20,
                        wifiStandard = "Wi-Fi 4",
                        security = "WPA2/WPA3"
                    ),
                    Observation(
                        bssid = "A4:2B:8C:10:20:31",
                        ssid = HOME_SSID,
                        frequencyMhz = 5220,
                        channel = 44,
                        band = Band.GHz5,
                        rssiDbm = rssi5,
                        channelWidthMhz = 80,
                        wifiStandard = "Wi-Fi 6",
                        security = "WPA2/WPA3"
                    ),
                    Observation(
                        bssid = "D8:3A:DD:55:10:99",
                        ssid = NEIGHBOR_SSID,
                        frequencyMhz = 5745,
                        channel = 149,
                        band = Band.GHz5,
                        rssiDbm = guestRssi,
                        channelWidthMhz = 80,
                        wifiStandard = "Wi-Fi 5",
                        security = "WPA2"
                    )
                )
            )
        }
        val floor = FloorData(
            id = "floor-ground",
            name = "Ground Floor",
            floorPlan = FloorPlan(
                fileName = DEMO_FILE_NAME,
                sourceName = "Built-in demo floor plan",
                widthPx = 1600,
                heightPx = 1000,
                widthMeters = PLAN_WIDTH_METERS,
                isDemo = true
            ),
            points = points,
            wallStrokes = emptyList(),
            radiusFraction = null
        )
        return Survey(
            version = 2,
            name = "Demo residence",
            floors = listOf(floor),
            selectedFloorId = floor.id,
            selectedSsid = HOME_SSID,
            bandFilter = BandFilter.All
        )
    }
}
