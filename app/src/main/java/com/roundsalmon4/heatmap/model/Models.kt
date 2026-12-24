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

const val GPS_PLAN_WIDTH_METERS = 28f

@Serializable
enum class PlanObjectType(val label: String) {
    Room("Room"),
    Wall("Wall"),
    Door("Door"),
    Window("Window")
}

@Serializable
data class PlanObject(
    val id: String,
    val type: PlanObjectType,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float
)

@Serializable
data class FloorCalibration(
    val anchorLat: Double,
    val anchorLon: Double,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val rotationDegrees: Float = 0f,
    val scale: Float = 1f,
    val referenceCount: Int = 0,
    val residualMeters: Float = 0f,
    val updatedAtMs: Long = 0L
)

@Serializable
data class FloorData(
    val id: String = "floor-1",
    val name: String = "Floor 1",
    val floorPlan: FloorPlan? = null,
    val points: List<SamplePoint> = emptyList(),
    val wallStrokes: List<List<NormalizedPoint>> = emptyList(),
    val radiusFraction: Float? = null,
    val objects: List<PlanObject> = emptyList(),
    val calibration: FloorCalibration? = null
)

@Serializable
data class Survey(
    val version: Int = 2,
    val name: String = "Home survey",
    val floors: List<FloorData> = listOf(FloorData()),
    val selectedFloorId: String? = null,
    val selectedSsid: String? = null,
    val bandFilter: BandFilter = BandFilter.All
)

@Serializable
data class NormalizedPoint(val x: Float, val y: Float)

data class GpsFix(
    val x: Float,
    val y: Float,
    val accuracyMeters: Float = 0f
)

fun Survey.activeFloor(): FloorData =
    floors.firstOrNull { it.id == selectedFloorId } ?: floors.firstOrNull() ?: FloorData()

fun Survey.updateActiveFloor(transform: (FloorData) -> FloorData): Survey {
    val active = activeFloor()
    val updatedFloors = floors.map { floor ->
        if (floor.id == active.id) transform(floor) else floor
    }
    return copy(floors = updatedFloors, selectedFloorId = active.id)
}

fun Survey.allPoints(): List<SamplePoint> = floors.flatMap { it.points }

fun Survey.totalPointCount(): Int = floors.sumOf { it.points.size }

fun SamplePoint.bestRssiFor(ssid: String, bandFilter: BandFilter): Int? =
    observations.asSequence()
        .filter { it.ssid == ssid && bandFilter.accepts(it.band) }
        .maxOfOrNull { it.rssiDbm }

fun Survey.availableSsids(): List<String> {
    val strongest = LinkedHashMap<String, Int>()
    for (point in allPoints()) {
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
    val points = allPoints()
    if (band == BandFilter.All) return points.any { it.observations.isNotEmpty() }
    return points.any { point -> point.observations.any { band.accepts(it.band) } }
}
