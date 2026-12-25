package com.roundsalmon4.heatmap.data

import android.content.Context
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.FloorData
import com.roundsalmon4.heatmap.model.FloorPlan
import com.roundsalmon4.heatmap.model.NormalizedPoint
import com.roundsalmon4.heatmap.model.PlanObjectType
import com.roundsalmon4.heatmap.model.SamplePoint
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.activeFloor
import com.roundsalmon4.heatmap.model.totalPointCount
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File

private const val CURRENT_SURVEY_VERSION = 2

@Serializable
private data class LegacySurvey(
    val version: Int = 1,
    val name: String = "Home survey",
    val floorPlan: FloorPlan? = null,
    val points: List<SamplePoint> = emptyList(),
    val selectedSsid: String? = null,
    val bandFilter: BandFilter = BandFilter.All,
    val radiusFraction: Float? = null,
    val wallStrokes: List<List<NormalizedPoint>> = emptyList()
)

class SurveyStore(context: Context) {
    private val appContext = context.applicationContext
    private val surveyFile = File(appContext.filesDir, "survey.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun floorPlanDir(): File {
        val dir = File(appContext.filesDir, "floorplans")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun floorPlanFile(fileName: String): File = File(floorPlanDir(), File(fileName).name)

    fun loadSurvey(): Survey? {
        if (!surveyFile.isFile) {
            AppLog.i("SurveyStore", "No saved survey found at ${surveyFile.absolutePath}")
            return null
        }
        return try {
            val root = json.parseToJsonElement(surveyFile.readText()).jsonObject
            val survey = if ("floors" in root) {
                json.decodeFromJsonElement(Survey.serializer(), root)
            } else {
                val legacy = json.decodeFromJsonElement(LegacySurvey.serializer(), root)
                migrateLegacy(legacy)
            }
            val normalized = normalizeSurvey(survey)
            AppLog.i(
                "SurveyStore",
                "Loaded survey name=${normalized.name} mode=${normalized.mode} style=${normalized.heatmapStyle} floors=${normalized.floors.size} selectedFloorId=${normalized.selectedFloorId} activeFloor=${normalized.activeFloor().name} totalPoints=${normalized.totalPointCount()} selectedSsid=${normalized.selectedSsid} band=${normalized.bandFilter}"
            )
            normalized
        } catch (t: Throwable) {
            AppLog.e("SurveyStore", "Could not load saved survey", t)
            null
        }
    }

    private fun migrateLegacy(legacy: LegacySurvey): Survey {
        val floor = FloorData(
            id = "floor-1",
            name = "Floor 1",
            floorPlan = legacy.floorPlan,
            points = legacy.points,
            wallStrokes = legacy.wallStrokes,
            radiusFraction = legacy.radiusFraction
        )
        AppLog.i(
            "SurveyStore",
            "Migrating legacy survey version=${legacy.version} points=${legacy.points.size} walls=${legacy.wallStrokes.size} floorPlan=${legacy.floorPlan?.fileName}"
        )
        return Survey(
            version = CURRENT_SURVEY_VERSION,
            name = legacy.name,
            floors = listOf(floor),
            selectedFloorId = floor.id,
            selectedSsid = legacy.selectedSsid,
            bandFilter = legacy.bandFilter
        )
    }

    private fun normalizeSurvey(survey: Survey): Survey {
        val floors = survey.floors.ifEmpty { listOf(FloorData()) }.map { floor ->
            val rooms = floor.objects.filter { it.type == PlanObjectType.Room }
            if (rooms.size == floor.objects.size) floor else floor.copy(objects = rooms)
        }
        val selectedId = survey.selectedFloorId?.takeIf { id -> floors.any { it.id == id } }
            ?: floors.first().id
        return survey.copy(
            version = CURRENT_SURVEY_VERSION,
            floors = floors,
            selectedFloorId = selectedId
        )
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
                "Saved survey mode=${normalized.mode} style=${normalized.heatmapStyle} floors=${normalized.floors.size} activeFloor=${normalized.activeFloor().name} totalPoints=${normalized.totalPointCount()} selectedSsid=${normalized.selectedSsid} band=${normalized.bandFilter} bytes=${payload.length}"
            )
            true
        } catch (t: Throwable) {
            AppLog.e("SurveyStore", "Could not save survey", t)
            false
        }
    }

    fun deleteFloorPlan(fileName: String?) {
        if (fileName.isNullOrBlank()) return
        val file = floorPlanFile(fileName)
        if (file.exists() && file.delete()) {
            AppLog.i("SurveyStore", "Deleted old floor plan $fileName")
        }
    }
}
