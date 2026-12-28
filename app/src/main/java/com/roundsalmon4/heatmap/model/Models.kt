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
data class RoomReading(
    val id: String,
    val timestampMs: Long,
    val observations: List<Observation> = emptyList()
)

@Serializable
data class WeakSpot(
    val id: String,
    val ssid: String,
    val bssid: String = "",
    val rssiDbm: Int,
    val timestampMs: Long,
    val note: String = "",
    val automatic: Boolean = false
)

@Serializable
data class RoomRecord(
    val name: String,
    val readings: List<RoomReading> = emptyList(),
    val weakSpots: List<WeakSpot> = emptyList()
)

@Serializable
data class Survey(
    val version: Int = 3,
    val name: String = "My home",
    val rooms: List<RoomRecord> = emptyList(),
    val selectedSsid: String? = null,
    val bandFilter: BandFilter = BandFilter.All
)

const val MIN_ROOM_SAMPLE_POINTS = 3
const val MAX_ROOM_NAME_LENGTH = 40
const val MAX_WEAK_SPOT_NOTE_LENGTH = 80

fun List<Observation>.bestRssiFor(ssid: String, bandFilter: BandFilter): Int? =
    asSequence()
        .filter { it.ssid == ssid && bandFilter.accepts(it.band) }
        .maxOfOrNull { it.rssiDbm }

fun RoomReading.bestRssiFor(ssid: String, bandFilter: BandFilter): Int? =
    observations.bestRssiFor(ssid, bandFilter)

fun roomKey(name: String): String = name.trim().lowercase()

fun Survey.allReadings(): List<RoomReading> = rooms.flatMap { it.readings }

fun Survey.totalReadingCount(): Int = rooms.sumOf { it.readings.size }

fun Survey.totalWeakSpotCount(): Int = rooms.sumOf { it.weakSpots.size }

fun Survey.availableSsids(): List<String> {
    val strongest = LinkedHashMap<String, Int>()
    for (reading in allReadings()) {
        for (observation in reading.observations) {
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
    val readings = allReadings()
    if (band == BandFilter.All) return readings.any { it.observations.isNotEmpty() }
    return readings.any { reading -> reading.observations.any { band.accepts(it.band) } }
}
