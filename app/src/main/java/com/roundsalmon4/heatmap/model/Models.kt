package com.roundsalmon4.heatmap.model

import kotlinx.serialization.Serializable
import kotlin.math.hypot
import kotlin.math.sqrt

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
const val CUSTOM_PLAN_GRID_CELL_PX = 40
const val METERS_TO_FEET = 3.2808399f
const val MIN_ROOM_SAMPLE_POINTS = 3

fun FloorPlan.planHeightMeters(): Float =
    widthMeters * heightPx.toFloat() / widthPx.coerceAtLeast(1).toFloat()

fun FloorPlan.distanceMeters(a: NormalizedPoint, b: NormalizedPoint): Float {
    val width = widthMeters.coerceAtLeast(0.01f)
    val height = width * heightPx.toFloat() / widthPx.coerceAtLeast(1).toFloat()
    val dx = (a.x - b.x) * width
    val dy = (a.y - b.y) * height
    return hypot(dx, dy)
}

fun FloorPlan.gridSquareFeet(): Float {
    val cellMeters = widthMeters * CUSTOM_PLAN_GRID_CELL_PX / widthPx.coerceAtLeast(1).toFloat()
    val cellFeet = cellMeters * METERS_TO_FEET
    return cellFeet * cellFeet
}

fun FloorPlan.withGridSquareFeet(squareFeet: Float): FloorPlan {
    val sideMeters = sqrt(squareFeet) / METERS_TO_FEET
    val widthMeters = sideMeters * widthPx.coerceAtLeast(1).toFloat() / CUSTOM_PLAN_GRID_CELL_PX
    return copy(widthMeters = widthMeters)
}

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
    val height: Float,
    val name: String = ""
)

fun PlanObject.displayName(): String = name.trim().ifBlank { type.label }

fun PlanObject.containsPoint(x: Float, y: Float): Boolean {
    val halfWidth = width / 2f
    val halfHeight = height / 2f
    return x >= this.x - halfWidth && x <= this.x + halfWidth &&
        y >= this.y - halfHeight && y <= this.y + halfHeight
}

fun PlanObject.pointCount(points: List<SamplePoint>): Int =
    points.count { containsPoint(it.x, it.y) }

fun PlanObject.areaSquareFeet(plan: FloorPlan): Float {
    val widthFeet = width * plan.widthMeters * METERS_TO_FEET
    val heightFeet = height * plan.planHeightMeters() * METERS_TO_FEET
    return widthFeet * heightFeet
}

@Serializable
data class FloorData(
    val id: String = "floor-1",
    val name: String = "Floor 1",
    val floorPlan: FloorPlan? = null,
    val points: List<SamplePoint> = emptyList(),
    val wallStrokes: List<List<NormalizedPoint>> = emptyList(),
    val radiusFraction: Float? = null,
    val objects: List<PlanObject> = emptyList()
)

@Serializable
enum class SurveyMode {
    FloorPlan,
    RoomReport
}

@Serializable
enum class HeatmapStyle {
    Points,
    RoomEstimate
}

@Serializable
data class Survey(
    val version: Int = 2,
    val name: String = "Home survey",
    val floors: List<FloorData> = listOf(FloorData()),
    val selectedFloorId: String? = null,
    val selectedSsid: String? = null,
    val bandFilter: BandFilter = BandFilter.All,
    val mode: SurveyMode = SurveyMode.FloorPlan,
    val heatmapStyle: HeatmapStyle = HeatmapStyle.Points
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
