package com.roundsalmon4.heatmap.data

import android.content.Context
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.Survey
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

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
            val survey = json.decodeFromString<Survey>(surveyFile.readText())
            AppLog.i(
                "SurveyStore",
                "Loaded survey name=${survey.name} points=${survey.points.size} selectedSsid=${survey.selectedSsid} band=${survey.bandFilter} floorPlan=${survey.floorPlan?.fileName}"
            )
            survey
        } catch (t: Throwable) {
            AppLog.e("SurveyStore", "Could not load saved survey", t)
            null
        }
    }

    fun saveSurvey(survey: Survey): Boolean {
        return try {
            val temp = File(appContext.filesDir, "survey.json.tmp")
            val payload = json.encodeToString(survey)
            temp.writeText(payload)
            if (surveyFile.exists()) surveyFile.delete()
            if (!temp.renameTo(surveyFile)) {
                temp.copyTo(surveyFile, overwrite = true)
                temp.delete()
            }
            AppLog.i(
                "SurveyStore",
                "Saved survey points=${survey.points.size} selectedSsid=${survey.selectedSsid} band=${survey.bandFilter} radius=${survey.radiusFraction} bytes=${payload.length}"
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
