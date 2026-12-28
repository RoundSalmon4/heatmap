package com.roundsalmon4.heatmap.model

import kotlin.math.roundToInt

data class RoomSignalSummary(
    val roomName: String,
    val readingCount: Int,
    val matchedCount: Int,
    val averageDbm: Float?,
    val strongestDbm: Int?,
    val weakestDbm: Int?,
    val rssiValues: List<Int> = emptyList()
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

data class RoomWeakSpotGroup(
    val roomName: String,
    val spots: List<WeakSpot>,
    val worstRssiDbm: Int
)

fun cleanRoomName(raw: String): String =
    raw.trim().replace(Regex("\\s+"), " ").take(MAX_ROOM_NAME_LENGTH)

fun existingRoomName(rooms: List<RoomRecord>, candidate: String): String? {
    val key = roomKey(candidate)
    if (key.isEmpty()) return null
    return rooms.firstOrNull { roomKey(it.name) == key }?.name
}

fun weakSpotGroups(rooms: List<RoomRecord>): List<RoomWeakSpotGroup> =
    rooms.filter { it.weakSpots.isNotEmpty() }
        .map { room ->
            RoomWeakSpotGroup(
                roomName = room.name,
                spots = room.weakSpots.sortedWith(
                    compareBy<WeakSpot> { it.rssiDbm }.thenByDescending { it.timestampMs }
                ),
                worstRssiDbm = room.weakSpots.minOf { it.rssiDbm }
            )
        }
        .sortedBy { it.worstRssiDbm }

fun buildRoomReport(
    rooms: List<RoomRecord>,
    selectedSsid: String?,
    bandFilter: BandFilter
): RoomReportSummary {
    val summaries = rooms.map { room ->
        val readings = room.readings.sortedBy { it.timestampMs }
        val matches = if (selectedSsid.isNullOrBlank()) {
            emptyList()
        } else {
            readings.mapNotNull { it.bestRssiFor(selectedSsid, bandFilter) }
        }
        val average = if (matches.isEmpty()) null else matches.average().toFloat()
        RoomSignalSummary(
            roomName = room.name,
            readingCount = readings.size,
            matchedCount = matches.size,
            averageDbm = average,
            strongestDbm = matches.maxOrNull(),
            weakestDbm = matches.minOrNull(),
            rssiValues = matches
        )
    }.sortedWith(compareBy<RoomSignalSummary> { it.averageDbm == null }.thenBy { it.averageDbm ?: 0f })
    val withSignal = summaries.filter { it.averageDbm != null }
    val strongest = withSignal.maxByOrNull { it.averageDbm ?: Float.NEGATIVE_INFINITY }
    val weakest = withSignal.minByOrNull { it.averageDbm ?: Float.POSITIVE_INFINITY }
    val underSampled = summaries.filter { it.readingCount < MIN_ROOM_SAMPLE_POINTS }
    return RoomReportSummary(
        rooms = summaries,
        totalReadings = rooms.sumOf { it.readings.size },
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
