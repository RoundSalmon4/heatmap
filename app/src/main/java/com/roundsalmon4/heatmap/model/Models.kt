package com.roundsalmon4.heatmap.model

import kotlinx.serialization.Serializable

@Serializable
enum class Band(val label: String) {
    GHz24("2.4 GHz"),
    GHz5("5 GHz"),
    GHz6("6 GHz"),
    Unknown("Unknown")
}

@Serializable
enum class BandFilter(val label: String) {
    All("All"),
    GHz24("2.4 GHz"),
    GHz5("5 GHz"),
    GHz6("6 GHz");

    fun accepts(band: Band): Boolean = when (this) {
        All -> true
        GHz24 -> band == Band.GHz24
        GHz5 -> band == Band.GHz5
        GHz6 -> band == Band.GHz6
    }
}

@Serializable
data class Observation(
    val bssid: String,
    val ssid: String,
    val frequencyMhz: Int,
    val channel: Int,
    val band: Band,
    val rssiDbm: Int,
    val channelWidthMhz: Int = 0,
    val wifiStandard: String = "",
    val security: String = "",
    val scanTimestampMicros: Long = 0L
)

@Serializable
data class SamplePoint(
    val id: String,
    val order: Int,
    val x: Float,
    val y: Float,
    val timestampMs: Long,
    val observations: List<Observation> = emptyList(),
    val label: String = ""
)

@Serializable
data class FloorPlan(
    val fileName: String,
    val sourceName: String = "",
    val widthPx: Int,
    val heightPx: Int,
    val widthMeters: Float = 14f,
    val isDemo: Boolean = false,
    val isCustom: Boolean = false
)

@Serializable
data class Survey(
    val version: Int = 1,
    val name: String = "Home survey",
    val floorPlan: FloorPlan? = null,
    val points: List<SamplePoint> = emptyList(),
    val selectedSsid: String? = null,
    val bandFilter: BandFilter = BandFilter.All,
    val radiusFraction: Float? = null,
    val wallStrokes: List<List<NormalizedPoint>> = emptyList()
)

@Serializable
data class NormalizedPoint(val x: Float, val y: Float)

fun SamplePoint.bestRssiFor(ssid: String, bandFilter: BandFilter): Int? =
    observations.asSequence()
        .filter { it.ssid == ssid && bandFilter.accepts(it.band) }
        .maxOfOrNull { it.rssiDbm }

fun Survey.availableSsids(): List<String> {
    val strongest = LinkedHashMap<String, Int>()
    for (point in points) {
        for (observation in point.observations) {
            if (observation.ssid.isBlank()) continue
            val current = strongest[observation.ssid]
            if (current == null || observation.rssiDbm > current) {
                strongest[observation.ssid] = observation.rssiDbm
            }
        }
    }
    return strongest.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { it.key }
}

fun Survey.hasBand(band: BandFilter): Boolean {
    if (band == BandFilter.All) return points.any { it.observations.isNotEmpty() }
    return points.any { point -> point.observations.any { band.accepts(it.band) } }
}
