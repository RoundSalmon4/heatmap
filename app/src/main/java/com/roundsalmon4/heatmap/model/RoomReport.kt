package com.roundsalmon4.heatmap.model

import kotlin.math.roundToInt

data class RoomSignalSummary(
    val roomName: String,
    val readingCount: Int,
    val matchedCount: Int,
    val averageDbm: Float?,
    val strongestDbm: Int?,
    val weakestDbm: Int?
) {
    val hasSignalData: Boolean get() = averageDbm != null
    val hasEnoughReadings: Boolean get() = readingCount >= MIN_ROOM_SAMPLE_POINTS
}

data class RoomReportSummary(
    val rooms: List<RoomSignalSummary>,
    val totalReadings: Int,
    val strongestRoom: RoomSignalSummary?,
    val weakestRoom: RoomSignalSummary?,
    val underSampledRooms: List<RoomSignalSummary>,
    val recommendation: String
)

fun roomDisplayName(sample: SamplePoint): String =
    sample.label.trim().ifBlank { "Unnamed room" }

fun roomNamesFromPoints(points: List<SamplePoint>): List<String> {
    val seen = LinkedHashMap<String, String>()
    for (point in points.sortedBy { it.order }) {
        val name = roomDisplayName(point)
        val key = name.lowercase()
        if (key !in seen) seen[key] = name
    }
    return seen.values.toList()
}

fun existingRoomName(points: List<SamplePoint>, candidate: String): String? {
    val trimmed = candidate.trim()
    if (trimmed.isEmpty()) return null
    return roomNamesFromPoints(points).firstOrNull { it.equals(trimmed, ignoreCase = true) }
}

fun roomEstimatesFor(
    rooms: List<PlanObject>,
    points: List<SamplePoint>,
    selectedSsid: String?,
    bandFilter: BandFilter
): Map<String, RoomSignalSummary> {
    val summaries = buildRoomReport(points, selectedSsid, bandFilter).rooms
        .associateBy { it.roomName.trim().lowercase() }
    return rooms.filter { it.type == PlanObjectType.Room }.associate { room ->
        val name = room.displayName()
        val summary = summaries[name.trim().lowercase()] ?: RoomSignalSummary(
            roomName = name,
            readingCount = 0,
            matchedCount = 0,
            averageDbm = null,
            strongestDbm = null,
            weakestDbm = null
        )
        room.id to summary
    }
}

fun buildRoomReport(
    points: List<SamplePoint>,
    selectedSsid: String?,
    bandFilter: BandFilter
): RoomReportSummary {
    val roomOrder = LinkedHashMap<String, String>()
    val roomSamples = LinkedHashMap<String, MutableList<SamplePoint>>()
    for (point in points.sortedBy { it.order }) {
        val name = roomDisplayName(point)
        val key = name.lowercase()
        if (key !in roomOrder) roomOrder[key] = name
        roomSamples.getOrPut(key) { mutableListOf() }.add(point)
    }
    val rooms = roomOrder.map { (key, roomName) ->
        val samples = roomSamples[key].orEmpty()
        val matches = if (selectedSsid.isNullOrBlank()) {
            emptyList()
        } else {
            samples.mapNotNull { it.bestRssiFor(selectedSsid, bandFilter) }
        }
        val average = if (matches.isEmpty()) null else matches.average().toFloat()
        RoomSignalSummary(
            roomName = roomName,
            readingCount = samples.size,
            matchedCount = matches.size,
            averageDbm = average,
            strongestDbm = matches.maxOrNull(),
            weakestDbm = matches.minOrNull()
        )
    }.sortedWith(compareBy<RoomSignalSummary> { it.averageDbm == null }.thenBy { it.averageDbm ?: 0f })
    val withSignal = rooms.filter { it.averageDbm != null }
    val wellSampled = withSignal.filter { it.matchedCount >= MIN_ROOM_SAMPLE_POINTS }
    val comparisonBasis = wellSampled.ifEmpty { withSignal }
    val strongest = comparisonBasis.maxByOrNull { it.averageDbm ?: Float.NEGATIVE_INFINITY }
    val weakest = comparisonBasis.minByOrNull { it.averageDbm ?: Float.POSITIVE_INFINITY }
    val underSampled = rooms.filter { it.readingCount < MIN_ROOM_SAMPLE_POINTS }
    return RoomReportSummary(
        rooms = rooms,
        totalReadings = points.size,
        strongestRoom = strongest,
        weakestRoom = weakest,
        underSampledRooms = underSampled,
        recommendation = roomReportRecommendation(weakest, selectedSsid, bandFilter)
    )
}

fun signalQualityLabel(averageDbm: Float): String = when {
    averageDbm >= -50f -> "Excellent"
    averageDbm >= -60f -> "Good"
    averageDbm >= -70f -> "Fair"
    averageDbm >= -80f -> "Weak"
    else -> "Poor"
}

private fun roomReportRecommendation(
    weakest: RoomSignalSummary?,
    selectedSsid: String?,
    bandFilter: BandFilter
): String {
    val noDataMessage = if (selectedSsid.isNullOrBlank()) {
        "Take 2 or 3 readings in each room to see which room is weakest."
    } else {
        "No $selectedSsid readings for ${bandFilter.label} yet. Take more readings or pick another network."
    }
    if (weakest == null) return noDataMessage
    val average = weakest.averageDbm ?: return noDataMessage
    val room = weakest.roomName
    val base = when {
        average >= -60f ->
            "Signal looks good across the rooms sampled. The weakest is $room at ${average.roundToInt()} dBm, which is still usable."
        average >= -70f ->
            "$room is the weakest room at ${average.roundToInt()} dBm. If devices drop there, add a mesh node or extender between the router and $room."
        else ->
            "$room is the weakest room at ${average.roundToInt()} dBm. Add a mesh node or extender in or near $room, or move the router closer to it."
    }
    val matched = weakest.matchedCount
    val sampleNote = if (matched < MIN_ROOM_SAMPLE_POINTS) {
        val readingWord = if (matched == 1) "reading" else "readings"
        " $room has $matched matching $readingWord, so add a couple more to confirm."
    } else {
        ""
    }
    return base + sampleNote
}
