package com.roundsalmon4.heatmap.data

import android.content.Context
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.Observation
import com.roundsalmon4.heatmap.model.RoomReading
import com.roundsalmon4.heatmap.model.RoomRecord
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.roomKey
import com.roundsalmon4.heatmap.model.totalReadingCount
import com.roundsalmon4.heatmap.model.totalWeakSpotCount
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File

private const val CURRENT_SURVEY_VERSION = 3

@Serializable
private data class LegacyV2Survey(
    val version: Int = 2,
    val name: String = "Home survey",
    val floors: List<LegacyV2Floor> = emptyList(),
    val selectedSsid: String? = null,
    val bandFilter: BandFilter = BandFilter.All,
    val mode: String = "FloorPlan"
)

@Serializable
private data class LegacyV2Floor(
    val name: String = "Floor 1",
    val points: List<LegacyV2Point> = emptyList()
)

@Serializable
private data class LegacyV2Point(
    val id: String = "",
    val order: Int = 0,
    val x: Float = 0f,
    val y: Float = 0f,
    val timestampMs: Long = 0L,
    val observations: List<Observation> = emptyList(),
    val label: String = ""
)

class SurveyStore(context: Context) {
    private val appContext = context.applicationContext
    private val surveyFile = File(appContext.filesDir, "survey.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadSurvey(): Survey? {
        cleanupLegacyFloorPlanFiles()
        if (!surveyFile.isFile) {
            AppLog.i("SurveyStore", "No saved survey found at ${surveyFile.absolutePath}")
            return null
        }
        return try {
            val root = json.parseToJsonElement(surveyFile.readText()).jsonObject
            val loaded = when {
                "rooms" in root -> json.decodeFromJsonElement(Survey.serializer(), root)
                "floors" in root -> migrateLegacyFloors(root)
                else -> {
                    AppLog.i("SurveyStore", "Dropping legacy floor plan survey version 1")
                    null
                }
            }
            if (loaded == null) {
                AppLog.i("SurveyStore", "Saved floor plan or demo survey discarded; starting fresh")
                return null
            }
            val normalized = normalizeSurvey(loaded)
            AppLog.i(
                "SurveyStore",
                "Loaded survey version=${normalized.version} rooms=${normalized.rooms.size} readings=${normalized.totalReadingCount()} weakSpots=${normalized.totalWeakSpotCount()} selectedSsid=${normalized.selectedSsid} band=${normalized.bandFilter}"
            )
            normalized
        } catch (t: Throwable) {
            AppLog.e("SurveyStore", "Could not load saved survey", t)
            null
        }
    }

    private fun migrateLegacyFloors(root: kotlinx.serialization.json.JsonObject): Survey? {
        val legacy = json.decodeFromJsonElement(LegacyV2Survey.serializer(), root)
        if (legacy.mode != "RoomReport") {
            AppLog.i(
                "SurveyStore",
                "Dropping legacy floor plan survey name=${legacy.name} mode=${legacy.mode}"
            )
            return null
        }
        val points = legacy.floors.flatMap { it.points }.sortedBy { it.order }
        val roomNames = LinkedHashMap<String, String>()
        val roomReadings = LinkedHashMap<String, MutableList<RoomReading>>()
        for (point in points) {
            val display = point.label.trim().ifBlank { "Unnamed room" }
            val key = roomKey(display)
            if (key !in roomNames) {
                roomNames[key] = display
                roomReadings[key] = mutableListOf()
            }
            roomReadings[key]?.add(
                RoomReading(
                    id = point.id.ifBlank { "legacy-${point.order}" },
                    timestampMs = point.timestampMs,
                    observations = point.observations
                )
            )
        }
        val rooms = roomNames.map { (key, name) ->
            RoomRecord(name = name, readings = roomReadings[key].orEmpty())
        }
        AppLog.i(
            "SurveyStore",
            "Migrated room report survey name=${legacy.name} rooms=${rooms.size} readings=${rooms.sumOf { it.readings.size }} droppedFloorPlanData=true"
        )
        return Survey(
            version = CURRENT_SURVEY_VERSION,
            name = legacy.name,
            rooms = rooms,
            selectedSsid = legacy.selectedSsid,
            bandFilter = legacy.bandFilter
        )
    }

    private fun normalizeSurvey(survey: Survey): Survey {
        val rooms = survey.rooms.map { room ->
            val cleaned = room.name.trim().ifBlank { "Unnamed room" }
            if (cleaned == room.name) room else room.copy(name = cleaned)
        }
        return survey.copy(version = CURRENT_SURVEY_VERSION, rooms = rooms)
    }

    private fun cleanupLegacyFloorPlanFiles() {
        val dir = File(appContext.filesDir, "floorplans")
        if (!dir.isDirectory) return
        val removed = dir.listFiles().orEmpty().count { it.isFile && it.delete() }
        if (dir.listFiles().orEmpty().isEmpty()) dir.delete()
        if (removed > 0) {
            AppLog.i("SurveyStore", "Removed $removed legacy floor plan files")
        }
    }

    fun saveSurvey(survey: Survey): Boolean {
        return try {
            val normalized = normalizeSurvey(survey)
            val temp = File(appContext.filesDir, "survey.json.tmp")
            val payload = json.encodeToString(normalized)
            temp.writeText(payload)
            if (surveyFile.exists()) surveyFile.delete()
            if (!temp.renameTo(surveyFile)) {
                temp.copyTo(surveyFile, overwrite = true)
                temp.delete()
            }
            AppLog.i(
                "SurveyStore",
                "Saved survey rooms=${normalized.rooms.size} readings=${normalized.totalReadingCount()} weakSpots=${normalized.totalWeakSpotCount()} selectedSsid=${normalized.selectedSsid} band=${normalized.bandFilter} bytes=${payload.length}"
            )
            true
        } catch (t: Throwable) {
            AppLog.e("SurveyStore", "Could not save survey", t)
            false
        }
    }
}
