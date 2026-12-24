package com.roundsalmon4.heatmap

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.roundsalmon4.heatmap.data.DemoContent
import com.roundsalmon4.heatmap.data.FloorPlanImportResult
import com.roundsalmon4.heatmap.data.FloorPlanImporter
import com.roundsalmon4.heatmap.data.SurveyStore
import com.roundsalmon4.heatmap.heatmap.HeatmapEngine
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.FloorCalibration
import com.roundsalmon4.heatmap.model.FloorData
import com.roundsalmon4.heatmap.model.FloorPlan
import com.roundsalmon4.heatmap.model.GPS_PLAN_WIDTH_METERS
import com.roundsalmon4.heatmap.model.GpsFix
import com.roundsalmon4.heatmap.model.NormalizedPoint
import com.roundsalmon4.heatmap.model.PlanObject
import com.roundsalmon4.heatmap.model.PlanObjectType
import com.roundsalmon4.heatmap.model.SamplePoint
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.activeFloor
import com.roundsalmon4.heatmap.model.allPoints
import com.roundsalmon4.heatmap.model.availableSsids
import com.roundsalmon4.heatmap.model.updateActiveFloor
import com.roundsalmon4.heatmap.wifi.AndroidWifiScanner
import com.roundsalmon4.heatmap.wifi.ScanOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class AppTab {
    Heatmap,
    Survey
}

data class GpsCountdownState(
    val remainingSeconds: Int,
    val totalSeconds: Int,
    val stable: Boolean,
    val detail: String
)

enum class CalibrationStep {
    Intro,
    PickPoint,
    Capturing,
    PointCaptured,
    Complete
}

data class CalibrationReferencePoint(
    val planX: Float,
    val planY: Float,
    val gpsEastMeters: Float,
    val gpsNorthMeters: Float,
    val accuracyMeters: Float
)

data class CalibrationWizardState(
    val step: CalibrationStep = CalibrationStep.Intro,
    val targetPoint: NormalizedPoint? = null,
    val references: List<CalibrationReferencePoint> = emptyList(),
    val captureRemainingSeconds: Int = 0,
    val captureStable: Boolean = false,
    val message: String = "",
    val resultSummary: String = ""
)

private data class GpsSample(
    val elapsedMs: Long,
    val eastMeters: Double,
    val northMeters: Double,
    val accuracyMeters: Float
)

private data class GpsStabilitySnapshot(
    val stable: Boolean,
    val driftMeters: Float,
    val limitMeters: Float,
    val sampleCount: Int,
    val accuracyMeters: Float,
    val centerEastMeters: Double,
    val centerNorthMeters: Double
)

private data class PlanGrowth(
    val floorPlan: FloorPlan,
    val bitmap: ImageBitmap,
    val survey: Survey,
    val scaleX: Float,
    val scaleY: Float
) {
    fun scale(point: NormalizedPoint): NormalizedPoint = NormalizedPoint(
        0.5f + (point.x - 0.5f) * scaleX,
        0.5f + (point.y - 0.5f) * scaleY
    )
}

data class MainUiState(
    val survey: Survey = Survey(),
    val selectedTab: AppTab = AppTab.Heatmap,
    val floorPlanImage: ImageBitmap? = null,
    val heatmapImage: ImageBitmap? = null,
    val heatmapBuilding: Boolean = false,
    val pendingPoint: NormalizedPoint? = null,
    val isScanning: Boolean = false,
    val isImporting: Boolean = false,
    val wallDrawingEnabled: Boolean = false,
    val objectTool: PlanObjectType? = null,
    val selectedObjectId: String? = null,
    val gpsEnabled: Boolean = false,
    val gpsFix: GpsFix? = null,
    val gpsTrail: List<NormalizedPoint> = emptyList(),
    val gpsStatus: String = "",
    val gpsCountdown: GpsCountdownState? = null,
    val gpsNetworkAccuracy: Float? = null,
    val calibrationWizard: CalibrationWizardState? = null,
    val statusMessage: String = "Loading survey...",
    val snackbarMessage: String? = null,
    val availableSsids: List<String> = emptyList(),
    val radiusFraction: Float = 0.16f,
    val effectiveBandFilter: BandFilter = BandFilter.All
) {
    val isBusy: Boolean get() = isScanning || isImporting
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val store = SurveyStore(application)
    private val importer = FloorPlanImporter(application, store)
    private val scanner = AndroidWifiScanner(application)
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()
    val logLines: StateFlow<List<String>> = AppLog.lines

    private var heatmapJob: Job? = null
    private var radiusPreviewJob: Job? = null
    private var heatmapRequestId = 0L

    private var gpsListener: LocationListener? = null
    private val gpsActiveProviders = mutableSetOf<String>()
    private var gpsAnchorLat: Double? = null
    private var gpsAnchorLon: Double? = null
    private var gpsLastLocation: Location? = null
    private var gpsLastLogMs = 0L
    private var gpsLastJumpLogMs = 0L
    private var gpsLastNetworkLogMs = 0L
    private var gpsLastGpsAccuracyMeters = 5f
    private var gpsCalOriginEastMeters = 0.0
    private var gpsCalOriginNorthMeters = 0.0
    private var gpsFilteredEastMeters = 0.0
    private var gpsFilteredNorthMeters = 0.0
    private var gpsLastRawEastMeters = 0.0
    private var gpsLastRawNorthMeters = 0.0
    private var gpsLastFixTimeMs = 0L
    private var gpsConsecutiveJumpCount = 0
    private var gpsConsecutiveMoveFixes = 0
    private var gpsFollowingMovement = false
    private var gpsCountdownJob: Job? = null
    private var calibrationJob: Job? = null
    private val gpsStabilitySamples = ArrayDeque<GpsSample>()

    init {
        AppLog.i("MainViewModel", "ViewModel created")
        viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            val saved = withContext(Dispatchers.IO) { store.loadSurvey() }
            if (saved != null && saved.floors.any { it.floorPlan != null }) {
                val resolved = surveyWithResolvedSelection(saved)
                val active = resolved.activeFloor()
                AppLog.i(
                    "MainViewModel",
                    "Restoring saved survey name=${resolved.name} floors=${resolved.floors.size} activeFloor=${active.name} points=${active.points.size}"
                )
                val image = loadFloorPlanBitmap(active.floorPlan)
                val available = resolved.availableSsids()
                val radius = active.radiusFraction
                    ?: HeatmapEngine.recommendedRadius(active.points.size)
                _uiState.update {
                    it.copy(
                        survey = resolved,
                        selectedTab = if (active.points.isEmpty()) AppTab.Survey else AppTab.Heatmap,
                        floorPlanImage = image,
                        availableSsids = available,
                        effectiveBandFilter = resolved.bandFilter,
                        radiusFraction = radius,
                        statusMessage = when {
                            image == null -> "Floor plan image is missing. Import a plan or load Demo."
                            active.points.isEmpty() -> "Tap the plan to place a marker, then measure."
                            else -> "Loaded ${active.points.size} saved points on ${active.name}."
                        }
                    )
                }
                AppLog.i(
                    "MainViewModel",
                    "Saved survey restored floors=${resolved.floors.size} activeFloor=${active.name} points=${active.points.size} ssids=${available.size} floorPlanImage=${image != null} elapsedMs=${SystemClock.elapsedRealtime() - started}"
                )
                rebuildHeatmap()
            } else {
                AppLog.i("MainViewModel", "No usable saved survey, loading demo")
                loadDemoInternal(persist = true)
            }
        }
    }

    fun selectTab(tab: AppTab) {
        if (_uiState.value.selectedTab == tab) return
        if (tab != AppTab.Survey) stopGpsAssist()
        AppLog.i("MainViewModel", "Tab selected: $tab")
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun loadDemo() {
        AppLog.i("MainViewModel", "Load demo requested")
        viewModelScope.launch {
            loadDemoInternal(persist = true)
            _uiState.update { it.copy(snackbarMessage = "Demo survey loaded") }
        }
    }

    private suspend fun loadDemoInternal(persist: Boolean) {
        stopGpsAssist()
        val oldSurvey = _uiState.value.survey
        val bitmap = withContext(Dispatchers.IO) { importer.prepareDemoFloorPlan() }
        val survey = surveyWithResolvedSelection(DemoContent.demoSurvey())
        val active = survey.activeFloor()
        val available = survey.availableSsids()
        val radius = active.radiusFraction ?: HeatmapEngine.recommendedRadius(active.points.size)
        _uiState.update {
            it.copy(
                survey = survey,
                selectedTab = AppTab.Heatmap,
                floorPlanImage = bitmap?.asImageBitmap(),
                pendingPoint = null,
                isScanning = false,
                isImporting = false,
                wallDrawingEnabled = false,
                objectTool = null,
                selectedObjectId = null,
                gpsEnabled = false,
                gpsFix = null,
                gpsTrail = emptyList(),
                gpsStatus = "",
                gpsCountdown = null,
                calibrationWizard = null,
                availableSsids = available,
                effectiveBandFilter = survey.bandFilter,
                radiusFraction = radius,
                statusMessage = "Demo survey loaded with ${active.points.size} sample points on ${active.name}."
            )
        }
        rebuildHeatmap()
        if (persist) {
            withContext(Dispatchers.IO) { store.saveSurvey(survey) }
        }
        deleteUnusedFloorPlanFiles(oldSurvey, survey)
        AppLog.i(
            "MainViewModel",
            "Demo survey ready floors=${survey.floors.size} activeFloor=${active.name} points=${active.points.size} ssids=$available floorPlanImage=${bitmap != null}"
        )
    }

    fun importFloorPlan(uri: Uri) {
        if (_uiState.value.isImporting) return
        AppLog.i("MainViewModel", "Import floor plan requested uri=$uri")
        viewModelScope.launch {
            val oldSurvey = _uiState.value.survey
            _uiState.update {
                it.copy(
                    isImporting = true,
                    statusMessage = "Importing floor plan..."
                )
            }
            when (val result = importer.importFloorPlan(uri)) {
                is FloorPlanImportResult.Success -> {
                    stopGpsAssist()
                    val importedName = result.displayName.substringBeforeLast('.').ifBlank { "Imported floor" }
                    val floorPlan = FloorPlan(
                        fileName = result.fileName,
                        sourceName = result.displayName,
                        widthPx = result.bitmap.width,
                        heightPx = result.bitmap.height,
                        widthMeters = 14f,
                        isDemo = false,
                        isCustom = false
                    )
                    val activeBefore = oldSurvey.activeFloor()
                    val replacedFloor = activeBefore.copy(
                        name = importedName,
                        floorPlan = floorPlan,
                        points = emptyList(),
                        wallStrokes = emptyList(),
                        radiusFraction = null,
                        objects = emptyList(),
                        calibration = null
                    )
                    val floors = oldSurvey.floors.map { floor ->
                        if (floor.id == activeBefore.id) replacedFloor else floor
                    }
                    val surveyName = if (
                        oldSurvey.floors.size == 1 &&
                        (activeBefore.floorPlan?.isDemo == true || activeBefore.floorPlan == null)
                    ) {
                        importedName
                    } else {
                        oldSurvey.name
                    }
                    val fresh = surveyWithResolvedSelection(
                        oldSurvey.copy(
                            name = surveyName,
                            floors = floors,
                            selectedFloorId = activeBefore.id
                        )
                    )
                    val active = fresh.activeFloor()
                    heatmapJob?.cancel()
                    radiusPreviewJob?.cancel()
                    _uiState.update {
                        it.copy(
                            survey = fresh,
                            selectedTab = AppTab.Survey,
                            floorPlanImage = result.bitmap.asImageBitmap(),
                            heatmapImage = null,
                            heatmapBuilding = false,
                            pendingPoint = null,
                            isImporting = false,
                            wallDrawingEnabled = false,
                            objectTool = null,
                            selectedObjectId = null,
                            gpsEnabled = false,
                            gpsFix = null,
                            gpsTrail = emptyList(),
                            gpsStatus = "",
                            gpsCountdown = null,
                            calibrationWizard = null,
                            availableSsids = fresh.availableSsids(),
                            effectiveBandFilter = fresh.bandFilter,
                            radiusFraction = HeatmapEngine.recommendedRadius(active.points.size),
                            statusMessage = "Imported ${result.displayName} as ${active.name}. Tap the plan, then Measure here.",
                            snackbarMessage = if (result.pageCount > 1) {
                                "Imported page 1 of ${result.pageCount} from the PDF."
                            } else {
                                "Floor plan imported."
                            }
                        )
                    }
                    withContext(Dispatchers.IO) { store.saveSurvey(fresh) }
                    deleteUnusedFloorPlanFiles(oldSurvey, fresh)
                    AppLog.i(
                        "MainViewModel",
                        "Floor plan import applied floor=${active.name} floorId=${active.id} floors=${fresh.floors.size} file=${result.fileName} size=${result.bitmap.width}x${result.bitmap.height} pages=${result.pageCount} kind=${result.sourceKind}"
                    )
                }

                is FloorPlanImportResult.Failure -> {
                    AppLog.w("MainViewModel", "Floor plan import failed: ${result.message}")
                    _uiState.update {
                        it.copy(
                            isImporting = false,
                            statusMessage = result.message,
                            snackbarMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun startBlankPlan() {
        if (_uiState.value.isImporting) return
        AppLog.i("MainViewModel", "Start blank plan requested")
        viewModelScope.launch {
            val oldSurvey = _uiState.value.survey
            val floorId = newFloorId()
            val floorPlan = customFloorPlan(floorId)
            val bitmap = withContext(Dispatchers.IO) {
                importer.prepareCustomFloorPlan(floorPlan.fileName, floorPlan.widthPx, floorPlan.heightPx)
            }
            if (bitmap == null) {
                AppLog.e("MainViewModel", "Blank custom plan image could not be created")
                _uiState.update {
                    it.copy(
                        statusMessage = "Could not create a blank floor plan. Try again.",
                        snackbarMessage = "Could not create blank floor plan"
                    )
                }
                return@launch
            }
            stopGpsAssist()
            val floor = FloorData(
                id = floorId,
                name = "Floor 1",
                floorPlan = floorPlan,
                points = emptyList(),
                wallStrokes = emptyList(),
                radiusFraction = null
            )
            val fresh = Survey(
                version = 2,
                name = "My home",
                floors = listOf(floor),
                selectedFloorId = floorId,
                selectedSsid = null,
                bandFilter = BandFilter.All
            )
            heatmapJob?.cancel()
            radiusPreviewJob?.cancel()
            _uiState.update {
                it.copy(
                    survey = fresh,
                    selectedTab = AppTab.Survey,
                    floorPlanImage = bitmap.asImageBitmap(),
                    heatmapImage = null,
                    heatmapBuilding = false,
                    pendingPoint = null,
                    isScanning = false,
                    isImporting = false,
                    wallDrawingEnabled = true,
                    objectTool = null,
                    selectedObjectId = null,
                    gpsCountdown = null,
                    calibrationWizard = null,
                    availableSsids = emptyList(),
                    effectiveBandFilter = BandFilter.All,
                    radiusFraction = HeatmapEngine.recommendedRadius(0),
                    statusMessage = "Floor 1 is ready. Drag on the sheet to sketch walls, or use GPS as a guide.",
                    snackbarMessage = "Blank floor plan ready"
                )
            }
            withContext(Dispatchers.IO) { store.saveSurvey(fresh) }
            deleteUnusedFloorPlanFiles(oldSurvey, fresh)
            AppLog.i("MainViewModel", "Blank custom plan ready floors=${fresh.floors.size} activeFloor=${floor.name} floorPlanImage=true")
        }
    }

    fun addFloor() {
        val state = _uiState.value
        if (state.isImporting) return
        AppLog.i("MainViewModel", "Add floor requested floors=${state.survey.floors.size}")
        viewModelScope.launch {
            val floorId = newFloorId()
            val floorPlan = customFloorPlan(floorId)
            val bitmap = withContext(Dispatchers.IO) {
                importer.prepareCustomFloorPlan(floorPlan.fileName, floorPlan.widthPx, floorPlan.heightPx)
            }
            if (bitmap == null) {
                AppLog.e("MainViewModel", "Could not create blank floor plan image for new floor")
                _uiState.update {
                    it.copy(
                        statusMessage = "Could not create a blank floor plan. Try again.",
                        snackbarMessage = "Could not add floor"
                    )
                }
                return@launch
            }
            stopGpsAssist()
            val floorName = nextFloorName(state.survey.floors)
            val floor = FloorData(
                id = floorId,
                name = floorName,
                floorPlan = floorPlan,
                points = emptyList(),
                wallStrokes = emptyList(),
                radiusFraction = null
            )
            val updated = surveyWithResolvedSelection(
                state.survey.copy(
                    floors = state.survey.floors + floor,
                    selectedFloorId = floorId
                )
            )
            heatmapJob?.cancel()
            radiusPreviewJob?.cancel()
            _uiState.update {
                it.copy(
                    survey = updated,
                    selectedTab = AppTab.Survey,
                    floorPlanImage = bitmap.asImageBitmap(),
                    heatmapImage = null,
                    heatmapBuilding = false,
                    pendingPoint = null,
                    isScanning = false,
                    isImporting = false,
                    wallDrawingEnabled = true,
                    objectTool = null,
                    selectedObjectId = null,
                    gpsCountdown = null,
                    calibrationWizard = null,
                    availableSsids = updated.availableSsids(),
                    effectiveBandFilter = updated.bandFilter,
                    radiusFraction = HeatmapEngine.recommendedRadius(0),
                    statusMessage = "$floorName is ready. Drag on the sheet to sketch walls, or use GPS as a guide.",
                    snackbarMessage = "$floorName added"
                )
            }
            withContext(Dispatchers.IO) { store.saveSurvey(updated) }
            AppLog.i("MainViewModel", "Added floor id=$floorId name=$floorName totalFloors=${updated.floors.size}")
        }
    }

    fun selectFloor(floorId: String) {
        val state = _uiState.value
        if (state.isBusy) return
        val target = state.survey.floors.firstOrNull { it.id == floorId } ?: return
        if (state.survey.selectedFloorId == target.id) return
        AppLog.i("MainViewModel", "Select floor id=${target.id} name=${target.name} floors=${state.survey.floors.size} points=${target.points.size}")
        stopGpsAssist()
        radiusPreviewJob?.cancel()
        heatmapJob?.cancel()
        viewModelScope.launch {
            val updated = surveyWithResolvedSelection(state.survey.copy(selectedFloorId = target.id))
            val active = updated.activeFloor()
            val bitmap = loadFloorPlanBitmap(active.floorPlan)
            val available = updated.availableSsids()
            val radius = active.radiusFraction ?: HeatmapEngine.recommendedRadius(active.points.size)
            _uiState.update {
                it.copy(
                    survey = updated,
                    floorPlanImage = bitmap,
                    pendingPoint = null,
                    wallDrawingEnabled = false,
                    objectTool = null,
                    selectedObjectId = null,
                    gpsCountdown = null,
                    calibrationWizard = null,
                    availableSsids = available,
                    effectiveBandFilter = updated.bandFilter,
                    radiusFraction = radius,
                    heatmapImage = null,
                    heatmapBuilding = false,
                    statusMessage = "Switched to ${active.name}. ${active.points.size} points.",
                    snackbarMessage = null
                )
            }
            AppLog.i("MainViewModel", "Floor switched id=${active.id} name=${active.name} points=${active.points.size} image=${bitmap != null}")
            rebuildHeatmap()
            persistSurvey(updated)
        }
    }

    fun setPointMode() {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || state.isBusy) return
        if (!state.wallDrawingEnabled && state.objectTool == null && state.gpsCountdown == null) {
            return
        }
        cancelGpsCountdownJob()
        AppLog.i(
            "MainViewModel",
            "Point placement mode enabled floor=${active.name} points=${active.points.size}"
        )
        _uiState.update {
            it.copy(
                wallDrawingEnabled = false,
                objectTool = null,
                selectedObjectId = null,
                pendingPoint = null,
                gpsCountdown = null,
                statusMessage = "Tap the plan to place a marker, then tap Measure here."
            )
        }
    }

    fun setWallDrawing(enabled: Boolean) {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || state.isBusy) return
        if (state.wallDrawingEnabled == enabled && !enabled) return
        cancelGpsCountdownJob()
        AppLog.i(
            "MainViewModel",
            "Wall drawing mode enabled=$enabled floor=${active.name} strokes=${active.wallStrokes.size}"
        )
        _uiState.update {
            it.copy(
                wallDrawingEnabled = enabled,
                objectTool = null,
                selectedObjectId = null,
                gpsCountdown = null,
                pendingPoint = if (enabled) null else it.pendingPoint,
                statusMessage = if (enabled) {
                    "Drag on the sheet to draw walls. Switch to Place points when done."
                } else {
                    "Tap the plan to place a marker, then tap Measure here."
                }
            )
        }
    }

    fun setObjectTool(type: PlanObjectType?) {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || state.isBusy) return
        cancelGpsCountdownJob()
        val nextType = if (type != null && state.objectTool == type) null else type
        AppLog.i(
            "MainViewModel",
            "Plan object tool selected type=${nextType?.label ?: "None"} floor=${active.name} objects=${active.objects.size}"
        )
        _uiState.update {
            it.copy(
                wallDrawingEnabled = false,
                objectTool = nextType,
                selectedObjectId = null,
                pendingPoint = null,
                gpsCountdown = null,
                statusMessage = if (nextType == null) {
                    "Tap the plan to place a marker, then tap Measure here."
                } else {
                    "Tap the plan to place a ${nextType.label}. Tap an existing object to select it."
                }
            )
        }
    }

    private fun handleObjectTap(point: NormalizedPoint, type: PlanObjectType) {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        val hit = planObjectAt(active.objects, point)
        if (hit != null) {
            AppLog.i(
                "MainViewModel",
                "Plan object selected type=${hit.type.label} id=${hit.id} floor=${active.name} x=${hit.x} y=${hit.y} width=${hit.width} height=${hit.height}"
            )
            _uiState.update {
                it.copy(
                    selectedObjectId = hit.id,
                    statusMessage = "${hit.type.label} selected on ${active.name}. Use Smaller or Larger to resize it."
                )
            }
            return
        }
        val (defaultWidth, defaultHeight) = defaultObjectSize(type)
        val width = defaultWidth.coerceIn(MIN_OBJECT_DIMENSION, MAX_OBJECT_DIMENSION)
        val height = defaultHeight.coerceIn(MIN_OBJECT_DIMENSION, MAX_OBJECT_DIMENSION)
        val halfWidth = width / 2f
        val halfHeight = height / 2f
        val placed = PlanObject(
            id = "obj-${System.currentTimeMillis()}-${active.objects.size + 1}",
            type = type,
            x = point.x.coerceIn(halfWidth, 1f - halfWidth),
            y = point.y.coerceIn(halfHeight, 1f - halfHeight),
            width = width,
            height = height
        )
        val updated = state.survey.updateActiveFloor { floor ->
            floor.copy(objects = floor.objects + placed)
        }
        val updatedFloor = updated.activeFloor()
        AppLog.i(
            "MainViewModel",
            "Plan object placed type=${placed.type.label} id=${placed.id} floor=${updatedFloor.name} x=${placed.x} y=${placed.y} width=${placed.width} height=${placed.height} objects=${updatedFloor.objects.size}"
        )
        _uiState.update {
            it.copy(
                survey = updated,
                selectedObjectId = placed.id,
                pendingPoint = null,
                statusMessage = "Placed ${placed.type.label} on ${updatedFloor.name}. Use Smaller or Larger to resize it."
            )
        }
        persistSurvey(updated)
    }

    fun resizeSelectedObject(scale: Float) {
        val state = _uiState.value
        val selectedId = state.selectedObjectId ?: return
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || state.isBusy) return
        val target = active.objects.firstOrNull { it.id == selectedId } ?: return
        val minDimension = minObjectDimension(target.type)
        val width = (target.width * scale).coerceIn(minDimension, MAX_OBJECT_DIMENSION)
        val height = (target.height * scale).coerceIn(minDimension, MAX_OBJECT_DIMENSION)
        val halfWidth = width / 2f
        val halfHeight = height / 2f
        val resized = target.copy(
            x = target.x.coerceIn(halfWidth, 1f - halfWidth),
            y = target.y.coerceIn(halfHeight, 1f - halfHeight),
            width = width,
            height = height
        )
        val updated = state.survey.updateActiveFloor { floor ->
            floor.copy(objects = floor.objects.map { if (it.id == resized.id) resized else it })
        }
        AppLog.i(
            "MainViewModel",
            "Plan object resized type=${resized.type.label} id=${resized.id} floor=${active.name} scale=$scale width=${resized.width} height=${resized.height}"
        )
        _uiState.update {
            it.copy(
                survey = updated,
                statusMessage = "${resized.type.label} resized on ${active.name}."
            )
        }
        persistSurvey(updated)
    }

    fun moveObject(objectId: String, point: NormalizedPoint) {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || state.isBusy) return
        val target = active.objects.firstOrNull { it.id == objectId } ?: return
        val halfWidth = target.width / 2f
        val halfHeight = target.height / 2f
        val x = point.x.coerceIn(halfWidth, 1f - halfWidth)
        val y = point.y.coerceIn(halfHeight, 1f - halfHeight)
        if (abs(x - target.x) < 0.0005f && abs(y - target.y) < 0.0005f) return
        val moved = target.copy(x = x, y = y)
        val updated = state.survey.updateActiveFloor { floor ->
            floor.copy(objects = floor.objects.map { if (it.id == moved.id) moved else it })
        }
        AppLog.i(
            "MainViewModel",
            "Plan object moved type=${moved.type.label} id=${moved.id} floor=${active.name} x=${moved.x} y=${moved.y}"
        )
        _uiState.update {
            it.copy(
                survey = updated,
                selectedObjectId = moved.id,
                statusMessage = "${moved.type.label} moved on ${active.name}."
            )
        }
        persistSurvey(updated)
    }

    fun removeSelectedObject() {
        val state = _uiState.value
        val selectedId = state.selectedObjectId ?: return
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || state.isBusy) return
        val target = active.objects.firstOrNull { it.id == selectedId } ?: return
        val updated = state.survey.updateActiveFloor { floor ->
            floor.copy(objects = floor.objects.filterNot { it.id == selectedId })
        }
        val remaining = updated.activeFloor().objects.size
        AppLog.i(
            "MainViewModel",
            "Plan object removed type=${target.type.label} id=${target.id} floor=${active.name} remaining=$remaining"
        )
        _uiState.update {
            it.copy(
                survey = updated,
                selectedObjectId = null,
                statusMessage = "Removed ${target.type.label} from ${active.name}. $remaining objects remain."
            )
        }
        persistSurvey(updated)
    }

    private fun planObjectAt(objects: List<PlanObject>, point: NormalizedPoint): PlanObject? {
        val padX = OBJECT_TOUCH_PADDING_X
        val padY = OBJECT_TOUCH_PADDING_Y
        return objects.asReversed().firstOrNull { obj ->
            val halfWidth = obj.width / 2f
            val halfHeight = obj.height / 2f
            point.x >= obj.x - halfWidth - padX &&
                point.x <= obj.x + halfWidth + padX &&
                point.y >= obj.y - halfHeight - padY &&
                point.y <= obj.y + halfHeight + padY
        }
    }

    private fun defaultObjectSize(type: PlanObjectType): Pair<Float, Float> = when (type) {
        PlanObjectType.Room -> 0.20f to 0.16f
        PlanObjectType.Wall -> 0.22f to 0.022f
        PlanObjectType.Door -> 0.045f to 0.072f
        PlanObjectType.Window -> 0.10f to 0.022f
    }

    private fun minObjectDimension(type: PlanObjectType): Float = when (type) {
        PlanObjectType.Room -> 0.04f
        PlanObjectType.Wall, PlanObjectType.Door, PlanObjectType.Window -> 0.02f
    }

    fun addWallStroke(points: List<NormalizedPoint>) {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || points.size < 2) return
        val updated = state.survey.updateActiveFloor { floor ->
            floor.copy(wallStrokes = floor.wallStrokes + listOf(points))
        }
        val activeUpdated = updated.activeFloor()
        AppLog.i(
            "MainViewModel",
            "Wall stroke added floor=${activeUpdated.name} points=${points.size} strokes=${activeUpdated.wallStrokes.size}"
        )
        _uiState.update {
            it.copy(
                survey = updated,
                statusMessage = "Wall stroke added on ${activeUpdated.name}. ${activeUpdated.wallStrokes.size} strokes on the plan."
            )
        }
        persistSurvey(updated)
    }

    fun undoLastWallStroke() {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || active.wallStrokes.isEmpty()) return
        val updated = state.survey.updateActiveFloor { floor ->
            floor.copy(wallStrokes = floor.wallStrokes.dropLast(1))
        }
        val remaining = updated.activeFloor().wallStrokes.size
        AppLog.i("MainViewModel", "Wall stroke removed floor=${active.name} remaining=$remaining")
        _uiState.update {
            it.copy(
                survey = updated,
                statusMessage = "Removed last wall stroke on ${active.name}. $remaining remaining."
            )
        }
        persistSurvey(updated)
    }

    fun clearWallStrokes() {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || active.wallStrokes.isEmpty()) return
        val updated = state.survey.updateActiveFloor { floor -> floor.copy(wallStrokes = emptyList()) }
        AppLog.i("MainViewModel", "Wall strokes cleared floor=${active.name} count=${active.wallStrokes.size}")
        _uiState.update {
            it.copy(
                survey = updated,
                statusMessage = "All wall strokes cleared on ${active.name}."
            )
        }
        persistSurvey(updated)
    }

    fun onMapTap(point: NormalizedPoint) {
        val state = _uiState.value
        if (state.calibrationWizard != null) {
            handleCalibrationPlanTap(point)
            return
        }
        if (state.isBusy || state.wallDrawingEnabled) return
        val active = state.survey.activeFloor()
        val objectTool = state.objectTool
        if (objectTool != null) {
            handleObjectTap(point, objectTool)
            return
        }
        cancelGpsCountdownJob()
        AppLog.i(
            "MainViewModel",
            "Map tap placed pending marker floor=${active.name} x=${point.x} y=${point.y}"
        )
        _uiState.update {
            it.copy(
                pendingPoint = point,
                selectedObjectId = null,
                gpsCountdown = null,
                statusMessage = "Marker placed. Tap Measure here and hold still for a fresh scan."
            )
        }
    }

    fun onPermissionDenied() {
        val message = "Location permission is required to read Wi-Fi scan results."
        AppLog.w("MainViewModel", "Location permission denied by user")
        _uiState.update {
            it.copy(
                isScanning = false,
                statusMessage = message,
                snackbarMessage = message
            )
        }
    }

    fun measureAtPending() {
        val state = _uiState.value
        val pending = state.pendingPoint
        if (state.wallDrawingEnabled) return
        if (pending == null) {
            _uiState.update {
                it.copy(statusMessage = "Tap the plan first to place the marker for this measurement.")
            }
            return
        }
        if (state.isScanning || state.isImporting) return
        val activeBefore = state.survey.activeFloor()
        AppLog.i(
            "MainViewModel",
            "Measurement requested floor=${activeBefore.name} x=${pending.x} y=${pending.y} floorPoints=${activeBefore.points.size}"
        )
        _uiState.update {
            it.copy(
                isScanning = true,
                statusMessage = "Waiting for a fresh Wi-Fi scan. Hold still near the marker."
            )
        }
        viewModelScope.launch {
            when (val outcome = scanner.scanOnce()) {
                is ScanOutcome.Success -> {
                    val now = System.currentTimeMillis()
                    val currentState = _uiState.value
                    val currentSurvey = currentState.survey
                    val currentFloor = currentSurvey.activeFloor()
                    val savedPending = currentState.pendingPoint ?: pending
                    val nextOrder = (currentFloor.points.maxOfOrNull { it.order } ?: 0) + 1
                    val point = SamplePoint(
                        id = "point-$now",
                        order = nextOrder,
                        x = savedPending.x,
                        y = savedPending.y,
                        timestampMs = now,
                        observations = outcome.observations
                    )
                    val updated = surveyWithResolvedSelection(
                        currentSurvey.updateActiveFloor { floor ->
                            floor.copy(points = floor.points + point)
                        }
                    )
                    val active = updated.activeFloor()
                    val available = updated.availableSsids()
                    val radius = active.radiusFraction
                        ?: HeatmapEngine.recommendedRadius(active.points.size)
                    _uiState.update {
                        it.copy(
                            survey = updated,
                            pendingPoint = null,
                            isScanning = false,
                            availableSsids = available,
                            effectiveBandFilter = updated.bandFilter,
                            radiusFraction = radius,
                            statusMessage = "Saved point ${active.points.size} on ${active.name} with ${outcome.observations.size} networks (${outcome.elapsedMs} ms).",
                            snackbarMessage = "Point ${active.points.size} saved on ${active.name}"
                        )
                    }
                    AppLog.i(
                        "MainViewModel",
                        "Measurement saved floor=${active.name} floorId=${active.id} order=$nextOrder floorPoints=${active.points.size} totalPoints=${updated.allPoints().size} observations=${outcome.observations.size} triggered=${outcome.triggered} elapsedMs=${outcome.elapsedMs} raw=${outcome.rawCount} selectedSsid=${updated.selectedSsid} planX=${(savedPending.x * 1000).roundToInt() / 1000f} planY=${(savedPending.y * 1000).roundToInt() / 1000f} pendingRescaled=${savedPending != pending}"
                    )
                    rebuildHeatmap()
                    withContext(Dispatchers.IO) { store.saveSurvey(updated) }
                }

                is ScanOutcome.Failure -> {
                    AppLog.w(
                        "MainViewModel",
                        "Measurement failed code=${outcome.code} message=${outcome.message}"
                    )
                    _uiState.update {
                        it.copy(
                            isScanning = false,
                            statusMessage = outcome.message,
                            snackbarMessage = outcome.message
                        )
                    }
                }
            }
        }
    }

    fun removeLastPoint() {
        val state = _uiState.value
        val activeBefore = state.survey.activeFloor()
        if (state.isBusy || activeBefore.points.isEmpty()) return
        val updated = surveyWithResolvedSelection(
            state.survey.updateActiveFloor { floor ->
                floor.copy(points = floor.points.sortedBy { it.order }.dropLast(1))
            }
        )
        val active = updated.activeFloor()
        val available = updated.availableSsids()
        val radius = active.radiusFraction ?: HeatmapEngine.recommendedRadius(active.points.size)
        AppLog.i(
            "MainViewModel",
            "Removing last point floor=${active.name} ${activeBefore.points.size} -> ${active.points.size}"
        )
        _uiState.update {
            it.copy(
                survey = updated,
                pendingPoint = null,
                availableSsids = available,
                effectiveBandFilter = updated.bandFilter,
                radiusFraction = radius,
                statusMessage = if (active.points.isEmpty()) {
                    "All points on ${active.name} removed. Tap the plan to start a new survey."
                } else {
                    "Removed last point on ${active.name}. ${active.points.size} points remain."
                }
            )
        }
        rebuildHeatmap()
        persistSurvey(updated)
    }

    @SuppressLint("MissingPermission")
    fun startGpsAssist() {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true) {
            _uiState.update { it.copy(gpsStatus = "GPS guide is available on blank floor plans.") }
            return
        }
        if (state.gpsEnabled) return
        val granted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            AppLog.w("GpsAssist", "Missing location permission for GPS guide")
            _uiState.update { it.copy(gpsStatus = "Location permission is needed for the GPS guide.") }
            return
        }
        val manager = locationManager
        if (manager == null) {
            AppLog.e("GpsAssist", "LocationManager unavailable")
            _uiState.update { it.copy(gpsStatus = "GPS is not available on this device.") }
            return
        }
        val providers = buildList {
            if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                add(LocationManager.GPS_PROVIDER)
            }
            if (manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                add(LocationManager.NETWORK_PROVIDER)
            }
        }
        if (providers.isEmpty()) {
            AppLog.w("GpsAssist", "No location provider enabled")
            _uiState.update {
                it.copy(
                    gpsEnabled = false,
                    gpsFix = null,
                    gpsTrail = emptyList(),
                    gpsCountdown = null,
                    gpsNetworkAccuracy = null,
                    gpsStatus = "Turn on Location and GPS to use the GPS guide."
                )
            }
            return
        }
        stopGpsListenerOnly()
        cancelGpsCountdownJob()
        gpsActiveProviders.clear()
        gpsAnchorLat = null
        gpsAnchorLon = null
        gpsLastLocation = null
        gpsCalOriginEastMeters = 0.0
        gpsCalOriginNorthMeters = 0.0
        gpsLastLogMs = 0L
        gpsLastJumpLogMs = 0L
        gpsLastNetworkLogMs = 0L
        gpsLastGpsAccuracyMeters = GPS_DEFAULT_ACCURACY_METERS
        gpsFilteredEastMeters = 0.0
        gpsFilteredNorthMeters = 0.0
        gpsLastRawEastMeters = 0.0
        gpsLastRawNorthMeters = 0.0
        gpsLastFixTimeMs = 0L
        gpsConsecutiveMoveFixes = 0
        gpsFollowingMovement = false
        gpsStabilitySamples.clear()
        gpsActiveProviders.addAll(providers)
        AppLog.i(
            "GpsAssist",
            "Starting GPS guide providers=${providers.joinToString(",")} floor=${active.name}"
        )
        _uiState.update {
            it.copy(
                gpsEnabled = true,
                gpsFix = null,
                gpsTrail = emptyList(),
                gpsCountdown = null,
                gpsNetworkAccuracy = null,
                gpsStatus = "Waiting for a GPS fix. Near a window or outside works best."
            )
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                handleGpsLocation(location)
            }

            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
            }

            override fun onProviderEnabled(provider: String) {
            }

            override fun onProviderDisabled(provider: String) {
                if (gpsActiveProviders.remove(provider)) {
                    AppLog.w(
                        "GpsAssist",
                        "Location provider disabled provider=$provider remaining=${gpsActiveProviders.joinToString(",")}"
                    )
                    if (gpsActiveProviders.isEmpty()) {
                        cancelGpsCountdownJob()
                        cancelCalibrationJob()
                        gpsCalOriginEastMeters = 0.0
                        gpsCalOriginNorthMeters = 0.0
                        AppLog.w("GpsAssist", "All location providers disabled; closing GPS tools")
                        _uiState.update {
                            it.copy(
                                gpsEnabled = false,
                                gpsFix = null,
                                gpsTrail = emptyList(),
                                gpsCountdown = null,
                                gpsNetworkAccuracy = null,
                                calibrationWizard = null,
                                gpsStatus = "Location was turned off. Turn on Location and try Use GPS again."
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                gpsStatus = "Provider $provider turned off. Using ${gpsActiveProviders.joinToString(", ")}."
                            )
                        }
                    }
                }
            }
        }
        gpsListener = listener
        try {
            val lastKnownProvider = if (gpsActiveProviders.contains(LocationManager.GPS_PROVIDER)) {
                LocationManager.GPS_PROVIDER
            } else {
                LocationManager.NETWORK_PROVIDER
            }
            val lastKnown = manager.getLastKnownLocation(lastKnownProvider)
            if (lastKnown != null && System.currentTimeMillis() - lastKnown.time <= GPS_LAST_KNOWN_MAX_AGE_MS) {
                handleGpsLocation(lastKnown)
            }
            for (provider in providers) {
                if (!gpsActiveProviders.contains(provider)) continue
                val interval = if (provider == LocationManager.NETWORK_PROVIDER) {
                    GPS_NETWORK_UPDATE_INTERVAL_MS
                } else {
                    GPS_UPDATE_INTERVAL_MS
                }
                try {
                    manager.requestLocationUpdates(
                        provider,
                        interval,
                        0f,
                        listener,
                        Looper.getMainLooper()
                    )
                } catch (t: SecurityException) {
                    throw t
                } catch (t: Throwable) {
                    AppLog.w("GpsAssist", "Could not request updates provider=$provider", t)
                    gpsActiveProviders.remove(provider)
                }
            }
            if (gpsActiveProviders.isEmpty()) {
                throw IllegalStateException("No location provider accepted updates")
            }
        } catch (t: SecurityException) {
            AppLog.e("GpsAssist", "Location permission denied while starting GPS guide", t)
            stopGpsListenerOnly()
            _uiState.update {
                it.copy(
                    gpsEnabled = false,
                    gpsFix = null,
                    gpsTrail = emptyList(),
                    gpsCountdown = null,
                    gpsNetworkAccuracy = null,
                    gpsStatus = "Location permission is needed for the GPS guide."
                )
            }
        } catch (t: Throwable) {
            AppLog.e("GpsAssist", "Could not start GPS updates", t)
            stopGpsListenerOnly()
            _uiState.update {
                it.copy(
                    gpsEnabled = false,
                    gpsFix = null,
                    gpsTrail = emptyList(),
                    gpsCountdown = null,
                    gpsNetworkAccuracy = null,
                    gpsStatus = "Could not start GPS: ${t.message ?: "unknown error"}"
                )
            }
        }
    }

    fun reanchorGps() {
        val state = _uiState.value
        if (!state.gpsEnabled) return
        val location = gpsLastLocation
        if (location == null) {
            _uiState.update { it.copy(gpsStatus = "Waiting for a GPS fix before re-anchoring.") }
            return
        }
        cancelGpsCountdownJob()
        val active = state.survey.activeFloor()
        val floorPlan = active.floorPlan
        gpsAnchorLat = location.latitude
        gpsAnchorLon = location.longitude
        updateCalibrationOrigin(active.calibration, location.latitude, location.longitude)
        val accuracy = if (location.hasAccuracy()) location.accuracy else 0f
        resetGpsFilter(if (location.time > 0L) location.time else System.currentTimeMillis())
        recordGpsStabilitySample(0.0, 0.0, accuracy)
        gpsLastLogMs = System.currentTimeMillis()
        gpsLastJumpLogMs = 0L
        gpsLastGpsAccuracyMeters = accuracy
        val projected = if (floorPlan != null) {
            projectMetersToPlan(
                eastMeters = 0.0,
                northMeters = 0.0,
                floorPlan = floorPlan,
                calibration = active.calibration,
                originEastMeters = gpsCalOriginEastMeters,
                originNorthMeters = gpsCalOriginNorthMeters
            )
        } else {
            NormalizedPoint(0.5f, 0.5f)
        }
        AppLog.i(
            "GpsAssist",
            "GPS re-anchored floor=${active.name} accuracyMeters=${accuracy.roundToInt()} provider=${location.provider} calibrated=${active.calibration != null} planX=${(projected.x * 1000).roundToInt() / 1000f} planY=${(projected.y * 1000).roundToInt() / 1000f}"
        )
        _uiState.update {
            it.copy(
                gpsFix = GpsFix(projected.x, projected.y, accuracy),
                gpsTrail = listOf(projected),
                gpsCountdown = null,
                gpsStatus = if (active.calibration != null) {
                    "GPS re-anchored with saved floor calibration. Accuracy +/-${accuracy.roundToInt()} m."
                } else {
                    "GPS re-anchored at sheet center. Accuracy +/-${accuracy.roundToInt()} m."
                }
            )
        }
    }

    fun startGpsPlacementCountdown() {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (!state.gpsEnabled) {
            _uiState.update { it.copy(statusMessage = "Turn on Use GPS before placing a point with GPS.") }
            return
        }
        if (state.isBusy || state.wallDrawingEnabled || state.objectTool != null) return
        if (gpsAnchorLat == null || gpsAnchorLon == null || state.gpsFix == null) {
            _uiState.update { it.copy(statusMessage = "Waiting for a GPS anchor before placing a point.") }
            return
        }
        cancelGpsCountdownJob()
        gpsStabilitySamples.clear()
        state.gpsFix?.let { fix ->
            recordGpsStabilitySample(
                eastMeters = gpsLastRawEastMeters,
                northMeters = gpsLastRawNorthMeters,
                accuracyMeters = fix.accuracyMeters
            )
        }
        val total = GPS_PLACE_COUNTDOWN_SECONDS
        AppLog.i(
            "GpsAssist",
            "GPS placement countdown started floor=${active.name} seconds=$total accuracyMeters=${state.gpsFix?.accuracyMeters?.roundToInt()}"
        )
        _uiState.update {
            it.copy(
                pendingPoint = null,
                selectedObjectId = null,
                gpsCountdown = GpsCountdownState(
                    remainingSeconds = total,
                    totalSeconds = total,
                    stable = false,
                    detail = "Checking GPS drift. Stand still and hold your phone steady."
                ),
                statusMessage = "Stand still while I check GPS drift, then I will place the marker at your GPS dot."
            )
        }
        gpsCountdownJob = viewModelScope.launch {
            var remaining = total
            var wasStable = false
            while (remaining > 0) {
                delay(GPS_COUNTDOWN_TICK_MS)
                val current = _uiState.value
                if (!current.gpsEnabled) return@launch
                val snapshot = gpsStabilitySnapshot()
                if (snapshot.stable) {
                    remaining -= 1
                } else {
                    if (remaining != total || wasStable) {
                        AppLog.i(
                            "GpsAssist",
                            "GPS placement countdown reset driftMeters=${round1(snapshot.driftMeters)} limitMeters=${round1(snapshot.limitMeters)} samples=${snapshot.sampleCount} accuracyMeters=${snapshot.accuracyMeters.roundToInt()}"
                        )
                    }
                    remaining = total
                }
                wasStable = snapshot.stable
                AppLog.i(
                    "GpsAssist",
                    "GPS placement countdown tick remainingSeconds=$remaining stable=${snapshot.stable} driftMeters=${round1(snapshot.driftMeters)} limitMeters=${round1(snapshot.limitMeters)} samples=${snapshot.sampleCount} accuracyMeters=${snapshot.accuracyMeters.roundToInt()}"
                )
                if (remaining <= 0) {
                    val currentFloor = _uiState.value.survey.activeFloor()
                    val targetPlan = currentFloor.floorPlan
                    val projectedMean = targetPlan?.let {
                        projectMetersToPlan(
                            eastMeters = snapshot.centerEastMeters,
                            northMeters = snapshot.centerNorthMeters,
                            floorPlan = it,
                            calibration = currentFloor.calibration,
                            originEastMeters = gpsCalOriginEastMeters,
                            originNorthMeters = gpsCalOriginNorthMeters
                        )
                    }
                    if (projectedMean != null) {
                        gpsFilteredEastMeters = snapshot.centerEastMeters
                        gpsFilteredNorthMeters = snapshot.centerNorthMeters
                        gpsLastGpsAccuracyMeters = snapshot.accuracyMeters
                        gpsFollowingMovement = false
                        gpsConsecutiveMoveFixes = 0
                        val existingTrail = _uiState.value.gpsTrail
                        val updatedTrail = if (existingTrail.isEmpty()) {
                            listOf(projectedMean)
                        } else {
                            val last = existingTrail.last()
                            val dx = projectedMean.x - last.x
                            val dy = projectedMean.y - last.y
                            if (dx * dx + dy * dy >= GPS_MIN_TRAIL_STEP * GPS_MIN_TRAIL_STEP) {
                                (existingTrail + projectedMean).takeLast(GPS_MAX_TRAIL_POINTS)
                            } else {
                                existingTrail
                            }
                        }
                        _uiState.update {
                            it.copy(
                                pendingPoint = projectedMean,
                                gpsFix = GpsFix(
                                    projectedMean.x,
                                    projectedMean.y,
                                    snapshot.accuracyMeters
                                ),
                                gpsTrail = updatedTrail,
                                gpsCountdown = null,
                                statusMessage = "Steady. Marker placed at your averaged GPS position on ${currentFloor.name}. Tap Measure here to scan.",
                                gpsStatus = "GPS steady. Marker placed at your GPS dot."
                            )
                        }
                        AppLog.i(
                            "GpsAssist",
                            "GPS placement countdown complete floor=${currentFloor.name} planX=${(projectedMean.x * 1000).roundToInt() / 1000f} planY=${(projectedMean.y * 1000).roundToInt() / 1000f} accuracyMeters=${snapshot.accuracyMeters.roundToInt()} driftMeters=${round1(snapshot.driftMeters)} samples=${snapshot.sampleCount}"
                        )
                    }
                    return@launch
                }
                val collecting = snapshot.sampleCount < GPS_PLACE_MIN_SAMPLES ||
                    snapshot.accuracyMeters > GPS_PLACE_MAX_ACCURACY_METERS
                _uiState.update {
                    it.copy(
                        gpsCountdown = GpsCountdownState(
                            remainingSeconds = remaining,
                            totalSeconds = total,
                            stable = snapshot.stable,
                            detail = when {
                                snapshot.stable -> "Steady. Keep standing still and watch the countdown."
                                collecting -> "Waiting for a steady GPS signal. Stand still and hold your phone steady."
                                else -> "Drift detected. Hold still until the countdown moves."
                            }
                        )
                    )
                }
            }
        }
    }

    fun cancelGpsPlacementCountdown() {
        val hadCountdown = _uiState.value.gpsCountdown != null
        cancelGpsCountdownJob()
        if (hadCountdown) {
            AppLog.i("GpsAssist", "GPS placement countdown cancelled")
        }
        _uiState.update {
            it.copy(
                gpsCountdown = null,
                statusMessage = if (it.pendingPoint == null) {
                    "Tap the plan to place a marker, or use Place point with GPS."
                } else {
                    it.statusMessage
                }
            )
        }
    }

    private fun cancelGpsCountdownJob() {
        gpsCountdownJob?.cancel()
        gpsCountdownJob = null
    }

    fun openCalibrationWizard() {
        val state = _uiState.value
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true || state.isBusy) return
        cancelGpsCountdownJob()
        cancelCalibrationJob()
        gpsStabilitySamples.clear()
        AppLog.i(
            "GpsCalibration",
            "Wizard opened floor=${active.name} gpsEnabled=${state.gpsEnabled} existingCalibration=${active.calibration != null}"
        )
        _uiState.update {
            it.copy(
                wallDrawingEnabled = false,
                objectTool = null,
                selectedObjectId = null,
                pendingPoint = null,
                gpsCountdown = null,
                calibrationWizard = CalibrationWizardState(
                    step = CalibrationStep.Intro,
                    message = "I will help GPS line up with this floor plan."
                ),
                statusMessage = "GPS calibration wizard open."
            )
        }
    }

    fun calibrationStart() {
        val state = _uiState.value
        val wizard = state.calibrationWizard ?: return
        if (wizard.step != CalibrationStep.Intro) return
        val active = state.survey.activeFloor()
        if (active.floorPlan?.isCustom != true) return
        if (!state.gpsEnabled || gpsAnchorLat == null || gpsAnchorLon == null || state.gpsFix == null) {
            _uiState.update {
                val currentWizard = it.calibrationWizard ?: return@update it
                it.copy(
                    calibrationWizard = currentWizard.copy(
                        message = "GPS is not ready yet. Turn on GPS and wait for the blue dot."
                    )
                )
            }
            return
        }
        val firstMessage = "Point 1: Stand at a corner or landmark, then tap the exact same spot on the floor plan."
        AppLog.i(
            "GpsCalibration",
            "Wizard started floor=${active.name} gpsAccuracyMeters=${state.gpsFix.accuracyMeters.roundToInt()}"
        )
        _uiState.update {
            val currentWizard = it.calibrationWizard ?: return@update it
            it.copy(
                calibrationWizard = currentWizard.copy(
                    step = CalibrationStep.PickPoint,
                    targetPoint = null,
                    references = emptyList(),
                    captureRemainingSeconds = 0,
                    captureStable = false,
                    message = firstMessage,
                    resultSummary = ""
                )
            )
        }
    }

    private fun handleCalibrationPlanTap(point: NormalizedPoint) {
        val state = _uiState.value
        val wizard = state.calibrationWizard ?: return
        if (wizard.step != CalibrationStep.PickPoint) return
        val active = state.survey.activeFloor()
        val plan = active.floorPlan ?: return
        if (!plan.isCustom) return
        if (!state.gpsEnabled || gpsAnchorLat == null || gpsAnchorLon == null || state.gpsFix == null) {
            _uiState.update {
                val currentWizard = it.calibrationWizard ?: return@update it
                it.copy(
                    calibrationWizard = currentWizard.copy(
                        message = "GPS is not ready yet. Close calibration, turn on GPS, and wait for the blue dot."
                    )
                )
            }
            return
        }
        for ((index, ref) in wizard.references.withIndex()) {
            val distance = planDistanceMeters(plan, point, NormalizedPoint(ref.planX, ref.planY))
            if (distance < CALIBRATION_MIN_POINT_SEPARATION_METERS) {
                val message = "That spot is only ${formatOneDecimal(distance)} m from point ${index + 1}. Pick a spot at least ${CALIBRATION_MIN_POINT_SEPARATION_METERS.roundToInt()} m away."
                AppLog.i(
                    "GpsCalibration",
                    "Reference rejected floor=${active.name} distanceMeters=${round1(distance.toFloat())} existingPoint=${index + 1}"
                )
                _uiState.update {
                    val currentWizard = it.calibrationWizard ?: return@update it
                    it.copy(
                        calibrationWizard = currentWizard.copy(
                            targetPoint = null,
                            message = message
                        )
                    )
                }
                return
            }
        }
        startCalibrationCapture(point)
    }

    private fun startCalibrationCapture(point: NormalizedPoint) {
        val state = _uiState.value
        val wizard = state.calibrationWizard ?: return
        val active = state.survey.activeFloor()
        val plan = active.floorPlan ?: return
        val gpsFix = state.gpsFix ?: return
        cancelCalibrationJob()
        gpsStabilitySamples.clear()
        recordGpsStabilitySample(
            eastMeters = gpsLastRawEastMeters,
            northMeters = gpsLastRawNorthMeters,
            accuracyMeters = gpsFix.accuracyMeters
        )
        val pointNumber = wizard.references.size + 1
        val total = CALIBRATION_CAPTURE_SECONDS
        AppLog.i(
            "GpsCalibration",
            "Capturing reference floor=${active.name} point=$pointNumber planX=${(point.x * 1000).roundToInt() / 1000f} planY=${(point.y * 1000).roundToInt() / 1000f} planWidthMeters=${round1(plan.widthMeters)}"
        )
        _uiState.update {
            val currentWizard = it.calibrationWizard ?: return@update it
            it.copy(
                calibrationWizard = currentWizard.copy(
                    step = CalibrationStep.Capturing,
                    targetPoint = point,
                    captureRemainingSeconds = total,
                    captureStable = false,
                    message = "Stay standing on the spot you tapped. Hold still while I collect GPS."
                ),
                statusMessage = "Calibration: hold still while GPS settles."
            )
        }
        calibrationJob = viewModelScope.launch {
            var remaining = total
            var wasStable = false
            while (remaining > 0) {
                delay(GPS_COUNTDOWN_TICK_MS)
                val currentState = _uiState.value
                val wiz = currentState.calibrationWizard ?: return@launch
                if (wiz.step != CalibrationStep.Capturing || !currentState.gpsEnabled) return@launch
                val snapshot = gpsStabilitySnapshot()
                if (snapshot.stable) {
                    remaining -= 1
                } else {
                    if (remaining != total || wasStable) {
                        AppLog.i(
                            "GpsCalibration",
                            "Capture reset point=$pointNumber driftMeters=${round1(snapshot.driftMeters)} limitMeters=${round1(snapshot.limitMeters)} samples=${snapshot.sampleCount} accuracyMeters=${snapshot.accuracyMeters.roundToInt()}"
                        )
                    }
                    remaining = total
                }
                wasStable = snapshot.stable
                AppLog.i(
                    "GpsCalibration",
                    "Capture tick point=$pointNumber remainingSeconds=$remaining stable=${snapshot.stable} driftMeters=${round1(snapshot.driftMeters)} limitMeters=${round1(snapshot.limitMeters)} samples=${snapshot.sampleCount} accuracyMeters=${snapshot.accuracyMeters.roundToInt()}"
                )
                if (remaining <= 0) {
                    val target = wiz.targetPoint
                    if (target != null) {
                        val reference = CalibrationReferencePoint(
                            planX = target.x,
                            planY = target.y,
                            gpsEastMeters = snapshot.centerEastMeters.toFloat(),
                            gpsNorthMeters = snapshot.centerNorthMeters.toFloat(),
                            accuracyMeters = snapshot.accuracyMeters
                        )
                        val updatedReferences = wiz.references + reference
                        val nextMessage = if (updatedReferences.size < CALIBRATION_MIN_REFERENCES) {
                            "Point ${updatedReferences.size} captured. Add another point a few meters away so I can correct rotation and size."
                        } else {
                            "Point ${updatedReferences.size} captured. Add another point for a better average, or finish calibration."
                        }
                        _uiState.update {
                            val latest = it.calibrationWizard ?: return@update it
                            it.copy(
                                calibrationWizard = latest.copy(
                                    step = CalibrationStep.PointCaptured,
                                    targetPoint = null,
                                    references = updatedReferences,
                                    captureRemainingSeconds = 0,
                                    captureStable = true,
                                    message = nextMessage
                                ),
                                statusMessage = "Calibration point ${updatedReferences.size} captured on ${active.name}."
                            )
                        }
                        AppLog.i(
                            "GpsCalibration",
                            "Reference captured floor=${active.name} point=${updatedReferences.size} planX=${(target.x * 1000).roundToInt() / 1000f} planY=${(target.y * 1000).roundToInt() / 1000f} gpsEastMeters=${round1(reference.gpsEastMeters)} gpsNorthMeters=${round1(reference.gpsNorthMeters)} accuracyMeters=${reference.accuracyMeters.roundToInt()} driftMeters=${round1(snapshot.driftMeters)} samples=${snapshot.sampleCount}"
                        )
                    }
                    return@launch
                }
                val collecting = snapshot.sampleCount < GPS_PLACE_MIN_SAMPLES ||
                    snapshot.accuracyMeters > GPS_PLACE_MAX_ACCURACY_METERS
                _uiState.update {
                    val latest = it.calibrationWizard ?: return@update it
                    it.copy(
                        calibrationWizard = latest.copy(
                            captureRemainingSeconds = remaining,
                            captureStable = snapshot.stable,
                            message = when {
                                snapshot.stable -> "Steady. Keep standing still."
                                collecting -> "Waiting for a steady GPS signal. Stand still and hold your phone steady."
                                else -> "Drift detected. Hold still until the countdown moves."
                            }
                        )
                    )
                }
            }
        }
    }

    fun calibrationAddAnotherPoint() {
        val state = _uiState.value
        val wizard = state.calibrationWizard ?: return
        if (wizard.step != CalibrationStep.PointCaptured) return
        val nextNumber = wizard.references.size + 1
        AppLog.i(
            "GpsCalibration",
            "Add another point requested floor=${state.survey.activeFloor().name} nextPoint=$nextNumber"
        )
        _uiState.update {
            val currentWizard = it.calibrationWizard ?: return@update it
            it.copy(
                calibrationWizard = currentWizard.copy(
                    step = CalibrationStep.PickPoint,
                    targetPoint = null,
                    captureRemainingSeconds = 0,
                    captureStable = false,
                    message = "Point $nextNumber: Stand at another spot at least ${CALIBRATION_MIN_POINT_SEPARATION_METERS.roundToInt()} m from the others, then tap that exact spot on the floor plan."
                ),
                statusMessage = "Calibration: pick point $nextNumber on the floor plan."
            )
        }
    }

    fun calibrationFinish() {
        val state = _uiState.value
        val wizard = state.calibrationWizard ?: return
        if (wizard.step != CalibrationStep.PointCaptured) return
        val references = wizard.references
        if (references.size < CALIBRATION_MIN_REFERENCES) {
            _uiState.update {
                val currentWizard = it.calibrationWizard ?: return@update it
                it.copy(
                    calibrationWizard = currentWizard.copy(
                        message = "I need at least $CALIBRATION_MIN_REFERENCES points before I can calibrate this floor."
                    )
                )
            }
            return
        }
        val active = state.survey.activeFloor()
        val plan = active.floorPlan ?: return
        val anchorLat = gpsAnchorLat
        val anchorLon = gpsAnchorLon
        if (anchorLat == null || anchorLon == null) {
            _uiState.update {
                val currentWizard = it.calibrationWizard ?: return@update it
                it.copy(
                    calibrationWizard = currentWizard.copy(
                        message = "GPS is not anchored right now. Close calibration, turn on GPS, and try again."
                    )
                )
            }
            return
        }
        val widthMeters = plan.widthMeters.coerceAtLeast(1f).toDouble()
        val heightMeters = widthMeters * plan.heightPx.toDouble() / plan.widthPx.coerceAtLeast(1).toDouble()
        val planPoints = references.map { ref ->
            ((ref.planX - 0.5f) * widthMeters) to ((0.5f - ref.planY) * heightMeters)
        }
        val gpsPoints = references.map { it.gpsEastMeters.toDouble() to it.gpsNorthMeters.toDouble() }
        val count = references.size.toDouble()
        val gpsMeanX = gpsPoints.sumOf { it.first } / count
        val gpsMeanY = gpsPoints.sumOf { it.second } / count
        val planMeanX = planPoints.sumOf { it.first } / count
        val planMeanY = planPoints.sumOf { it.second } / count
        var real = 0.0
        var imag = 0.0
        var denom = 0.0
        for (index in references.indices) {
            val gx = gpsPoints[index].first - gpsMeanX
            val gy = gpsPoints[index].second - gpsMeanY
            val px = planPoints[index].first - planMeanX
            val py = planPoints[index].second - planMeanY
            real += px * gx + py * gy
            imag += py * gx - px * gy
            denom += gx * gx + gy * gy
        }
        if (denom < CALIBRATION_MIN_GPS_VARIANCE) {
            _uiState.update {
                val currentWizard = it.calibrationWizard ?: return@update it
                it.copy(
                    calibrationWizard = currentWizard.copy(
                        message = "The GPS points are too close together for a reliable calibration. Add a point a few meters farther away."
                    )
                )
            }
            return
        }
        val scale = hypot(real, imag) / denom
        val theta = atan2(imag, real)
        if (!scale.isFinite() || scale !in CALIBRATION_MIN_SCALE..CALIBRATION_MAX_SCALE) {
            _uiState.update {
                val currentWizard = it.calibrationWizard ?: return@update it
                it.copy(
                    calibrationWizard = currentWizard.copy(
                        message = "Those points gave an unrealistic scale. Add another point farther away or cancel and try again."
                    )
                )
            }
            return
        }
        val cosTheta = cos(theta)
        val sinTheta = sin(theta)
        val offsetX = planMeanX - scale * (cosTheta * gpsMeanX - sinTheta * gpsMeanY)
        val offsetY = planMeanY - scale * (sinTheta * gpsMeanX + cosTheta * gpsMeanY)
        var squaredResidual = 0.0
        for (index in references.indices) {
            val gx = gpsPoints[index].first
            val gy = gpsPoints[index].second
            val predictedX = scale * (cosTheta * gx - sinTheta * gy) + offsetX
            val predictedY = scale * (sinTheta * gx + cosTheta * gy) + offsetY
            val dx = predictedX - planPoints[index].first
            val dy = predictedY - planPoints[index].second
            squaredResidual += dx * dx + dy * dy
        }
        val residualMeters = sqrt(squaredResidual / count)
        val rotationDegrees = Math.toDegrees(theta)
        val calibration = FloorCalibration(
            anchorLat = anchorLat,
            anchorLon = anchorLon,
            offsetX = offsetX.toFloat(),
            offsetY = offsetY.toFloat(),
            rotationDegrees = rotationDegrees.toFloat(),
            scale = scale.toFloat(),
            referenceCount = references.size,
            residualMeters = residualMeters.toFloat(),
            updatedAtMs = System.currentTimeMillis()
        )
        val updated = state.survey.updateActiveFloor { floor -> floor.copy(calibration = calibration) }
        gpsCalOriginEastMeters = 0.0
        gpsCalOriginNorthMeters = 0.0
        val projectedNow = projectMetersToPlan(
            eastMeters = gpsFilteredEastMeters,
            northMeters = gpsFilteredNorthMeters,
            floorPlan = plan,
            calibration = calibration,
            originEastMeters = 0.0,
            originNorthMeters = 0.0
        )
        val existingTrail = _uiState.value.gpsTrail
        val updatedTrail = if (existingTrail.isEmpty()) {
            listOf(projectedNow)
        } else {
            val last = existingTrail.last()
            val dx = projectedNow.x - last.x
            val dy = projectedNow.y - last.y
            if (dx * dx + dy * dy >= GPS_MIN_TRAIL_STEP * GPS_MIN_TRAIL_STEP) {
                (existingTrail + projectedNow).takeLast(GPS_MAX_TRAIL_POINTS)
            } else {
                existingTrail
            }
        }
        val rotationRounded = rotationDegrees.roundToInt()
        val scalePercent = (scale * 100.0).roundToInt()
        val resultSummary = "Saved for ${active.name}. I will shift GPS by ${formatOneDecimal(offsetX)} m east and ${formatOneDecimal(offsetY)} m north, rotate it by $rotationRounded degrees, and scale it to $scalePercent% to match your floor plan. Reference points: ${references.size}. Fit error: ${formatOneDecimal(residualMeters)} m."
        AppLog.i(
            "GpsCalibration",
            "Calibration saved floor=${active.name} references=${references.size} scale=${round2(scale.toFloat())} rotationDegrees=${round1(rotationDegrees.toFloat())} offsetX=${round1(offsetX.toFloat())} offsetY=${round1(offsetY.toFloat())} residualMeters=${round1(residualMeters.toFloat())} planX=${(projectedNow.x * 1000).roundToInt() / 1000f} planY=${(projectedNow.y * 1000).roundToInt() / 1000f}"
        )
        _uiState.update {
            val currentWizard = it.calibrationWizard ?: return@update it
            it.copy(
                survey = updated,
                gpsFix = GpsFix(
                    projectedNow.x,
                    projectedNow.y,
                    it.gpsFix?.accuracyMeters ?: gpsLastGpsAccuracyMeters
                ),
                gpsTrail = updatedTrail,
                calibrationWizard = currentWizard.copy(
                    step = CalibrationStep.Complete,
                    targetPoint = null,
                    captureRemainingSeconds = 0,
                    captureStable = true,
                    message = "Calibration saved for ${active.name}.",
                    resultSummary = resultSummary
                ),
                statusMessage = "Calibration saved for ${active.name}."
            )
        }
        persistSurvey(updated)
    }

    fun closeCalibrationWizard() {
        val state = _uiState.value
        val wizard = state.calibrationWizard ?: return
        cancelCalibrationJob()
        gpsStabilitySamples.clear()
        val floorName = state.survey.activeFloor().name
        val message = if (wizard.step == CalibrationStep.Complete) {
            "Calibration saved for $floorName."
        } else {
            "Calibration closed. Nothing changed on $floorName."
        }
        AppLog.i(
            "GpsCalibration",
            "Wizard closed floor=$floorName step=${wizard.step} references=${wizard.references.size}"
        )
        _uiState.update {
            it.copy(
                calibrationWizard = null,
                statusMessage = message
            )
        }
    }

    private fun cancelCalibrationJob() {
        calibrationJob?.cancel()
        calibrationJob = null
    }

    private fun planDistanceMeters(plan: FloorPlan, a: NormalizedPoint, b: NormalizedPoint): Double {
        val widthMeters = plan.widthMeters.coerceAtLeast(1f).toDouble()
        val heightMeters = widthMeters * plan.heightPx.toDouble() / plan.widthPx.coerceAtLeast(1).toDouble()
        val dx = (a.x - b.x) * widthMeters
        val dy = (a.y - b.y) * heightMeters
        return hypot(dx, dy)
    }

    private fun formatOneDecimal(value: Double): String =
        ((value * 10.0).roundToInt() / 10.0).toString()

    private fun resetGpsFilter(fixTimeMs: Long) {
        gpsFilteredEastMeters = 0.0
        gpsFilteredNorthMeters = 0.0
        gpsLastRawEastMeters = 0.0
        gpsLastRawNorthMeters = 0.0
        gpsLastFixTimeMs = fixTimeMs
        gpsConsecutiveJumpCount = 0
        gpsConsecutiveMoveFixes = 0
        gpsFollowingMovement = false
        gpsStabilitySamples.clear()
    }

    private fun recordGpsStabilitySample(eastMeters: Double, northMeters: Double, accuracyMeters: Float) {
        val now = SystemClock.elapsedRealtime()
        gpsStabilitySamples.addLast(
            GpsSample(
                elapsedMs = now,
                eastMeters = eastMeters,
                northMeters = northMeters,
                accuracyMeters = accuracyMeters
            )
        )
        while (gpsStabilitySamples.isNotEmpty() && now - gpsStabilitySamples.first().elapsedMs > GPS_PLACE_WINDOW_MS) {
            gpsStabilitySamples.removeFirst()
        }
    }

    private fun gpsStabilitySnapshot(): GpsStabilitySnapshot {
        val now = SystemClock.elapsedRealtime()
        while (gpsStabilitySamples.isNotEmpty() && now - gpsStabilitySamples.first().elapsedMs > GPS_PLACE_WINDOW_MS) {
            gpsStabilitySamples.removeFirst()
        }
        val samples = gpsStabilitySamples.toList()
        val accuracy = samples.lastOrNull()?.accuracyMeters ?: Float.MAX_VALUE
        val limit = maxOf(
            GPS_PLACE_MIN_DRIFT_METERS,
            accuracy * GPS_PLACE_DRIFT_ACCURACY_FACTOR
        ).coerceAtMost(GPS_PLACE_MAX_DRIFT_METERS)
        if (samples.size < GPS_PLACE_MIN_SAMPLES) {
            return GpsStabilitySnapshot(
                stable = false,
                driftMeters = 0f,
                limitMeters = limit,
                sampleCount = samples.size,
                accuracyMeters = accuracy,
                centerEastMeters = gpsFilteredEastMeters,
                centerNorthMeters = gpsFilteredNorthMeters
            )
        }
        var sumEast = 0.0
        var sumNorth = 0.0
        for (sample in samples) {
            sumEast += sample.eastMeters
            sumNorth += sample.northMeters
        }
        val centerEast = sumEast / samples.size
        val centerNorth = sumNorth / samples.size
        val spanMs = samples.last().elapsedMs - samples.first().elapsedMs
        var maxDrift = 0.0
        for (i in samples.indices) {
            for (j in i + 1 until samples.size) {
                val drift = hypot(
                    samples[i].eastMeters - samples[j].eastMeters,
                    samples[i].northMeters - samples[j].northMeters
                )
                if (drift > maxDrift) maxDrift = drift
            }
        }
        val stable = spanMs >= GPS_PLACE_MIN_SPAN_MS &&
            accuracy <= GPS_PLACE_MAX_ACCURACY_METERS &&
            maxDrift <= limit
        return GpsStabilitySnapshot(
            stable = stable,
            driftMeters = maxDrift.toFloat(),
            limitMeters = limit,
            sampleCount = samples.size,
            accuracyMeters = accuracy,
            centerEastMeters = centerEast,
            centerNorthMeters = centerNorth
        )
    }

    fun onGpsPermissionDenied() {
        AppLog.w("GpsAssist", "Location permission denied for GPS guide")
        cancelGpsCountdownJob()
        gpsActiveProviders.clear()
        gpsCalOriginEastMeters = 0.0
        gpsCalOriginNorthMeters = 0.0
        _uiState.update {
            it.copy(
                gpsEnabled = false,
                gpsFix = null,
                gpsTrail = emptyList(),
                gpsCountdown = null,
                gpsNetworkAccuracy = null,
                gpsStatus = "Location permission is needed for the GPS guide."
            )
        }
    }

    fun stopGpsAssist() {
        val state = _uiState.value
        if (!state.gpsEnabled && gpsListener == null && state.calibrationWizard == null) return
        stopGpsListenerOnly()
        cancelGpsCountdownJob()
        cancelCalibrationJob()
        if (state.calibrationWizard != null) {
            AppLog.i(
                "GpsCalibration",
                "Calibration wizard closed because GPS stopped floor=${state.survey.activeFloor().name}"
            )
        }
        gpsAnchorLat = null
        gpsAnchorLon = null
        gpsLastLocation = null
        gpsActiveProviders.clear()
        gpsCalOriginEastMeters = 0.0
        gpsCalOriginNorthMeters = 0.0
        gpsLastLogMs = 0L
        gpsLastJumpLogMs = 0L
        gpsLastNetworkLogMs = 0L
        gpsLastGpsAccuracyMeters = GPS_DEFAULT_ACCURACY_METERS
        resetGpsFilter(0L)
        AppLog.i("GpsAssist", "GPS guide stopped")
        _uiState.update {
            it.copy(
                gpsEnabled = false,
                gpsFix = null,
                gpsTrail = emptyList(),
                gpsCountdown = null,
                gpsNetworkAccuracy = null,
                calibrationWizard = null,
                gpsStatus = ""
            )
        }
    }

    private fun stopGpsListenerOnly() {
        val listener = gpsListener
        if (listener != null) {
            try {
                locationManager?.removeUpdates(listener)
            } catch (t: Throwable) {
                AppLog.w("GpsAssist", "removeUpdates failed", t)
            }
        }
        gpsListener = null
        gpsActiveProviders.clear()
    }

    private fun handleNetworkAssistLocation(location: Location, accuracy: Float) {
        val state = _uiState.value
        if (!state.gpsEnabled) return
        val active = state.survey.activeFloor()
        val floorPlan = active.floorPlan ?: return
        val nowMs = System.currentTimeMillis()
        val accuracyValue = if (accuracy > 0f) accuracy else Float.MAX_VALUE
        if (gpsAnchorLat == null || gpsAnchorLon == null) {
            val networkState = if (accuracyValue == Float.MAX_VALUE) null else accuracyValue
            _uiState.update { it.copy(gpsNetworkAccuracy = networkState) }
            if (nowMs - gpsLastNetworkLogMs >= GPS_NETWORK_LOG_INTERVAL_MS) {
                gpsLastNetworkLogMs = nowMs
                AppLog.i(
                    "GpsAssist",
                    "Network fix waiting for GPS anchor provider=${location.provider} accuracyMeters=${accuracy.roundToInt()}"
                )
            }
            return
        }
        val anchorLat = gpsAnchorLat ?: return
        val anchorLon = gpsAnchorLon ?: return
        val rawEast = (location.longitude - anchorLon) * cos(Math.toRadians(anchorLat)) * 111_320.0
        val rawNorth = (location.latitude - anchorLat) * 110_540.0
        val offsetMeters = hypot(rawEast - gpsFilteredEastMeters, rawNorth - gpsFilteredNorthMeters)
        var weight = 0f
        var correctionMeters = 0.0
        var applied = false
        var projected: NormalizedPoint? = null
        if (accuracyValue <= GPS_NETWORK_MAX_ACCURACY_METERS &&
            offsetMeters <= GPS_NETWORK_MAX_OFFSET_METERS
        ) {
            val gpsAcc = gpsLastGpsAccuracyMeters.coerceAtLeast(1f)
            val inverseVarianceWeight =
                (gpsAcc * gpsAcc) / (gpsAcc * gpsAcc + accuracyValue * accuracyValue)
            weight = inverseVarianceWeight.coerceAtMost(GPS_NETWORK_MAX_WEIGHT)
            if (weight > 0f) {
                val deltaEast = (rawEast - gpsFilteredEastMeters) * weight
                val deltaNorth = (rawNorth - gpsFilteredNorthMeters) * weight
                correctionMeters = hypot(deltaEast, deltaNorth)
                if (correctionMeters >= GPS_NETWORK_MIN_CORRECTION_METERS) {
                    gpsFilteredEastMeters += deltaEast
                    gpsFilteredNorthMeters += deltaNorth
                    applied = true
                    projected = projectMetersToPlan(
                        eastMeters = gpsFilteredEastMeters,
                        northMeters = gpsFilteredNorthMeters,
                        floorPlan = floorPlan,
                        calibration = active.calibration,
                        originEastMeters = gpsCalOriginEastMeters,
                        originNorthMeters = gpsCalOriginNorthMeters
                    )
                }
            }
        }
        val networkState = if (accuracyValue == Float.MAX_VALUE) null else accuracyValue
        if (projected != null) {
            val currentState = _uiState.value
            val existingTrail = currentState.gpsTrail
            val updatedTrail = if (existingTrail.isEmpty()) {
                listOf(projected)
            } else {
                val last = existingTrail.last()
                val dx = projected.x - last.x
                val dy = projected.y - last.y
                if (dx * dx + dy * dy >= GPS_MIN_TRAIL_STEP * GPS_MIN_TRAIL_STEP) {
                    (existingTrail + projected).takeLast(GPS_MAX_TRAIL_POINTS)
                } else {
                    existingTrail
                }
            }
            _uiState.update {
                it.copy(
                    gpsFix = GpsFix(
                        projected.x,
                        projected.y,
                        currentState.gpsFix?.accuracyMeters ?: accuracyValue
                    ),
                    gpsTrail = updatedTrail,
                    gpsNetworkAccuracy = networkState,
                    gpsStatus = if (currentState.gpsCountdown != null) {
                        "Stand still. Checking GPS drift for placement..."
                    } else {
                        "GPS + network assist. Accuracy +/-${(currentState.gpsFix?.accuracyMeters ?: accuracyValue).roundToInt()} m."
                    }
                )
            }
        } else {
            _uiState.update { it.copy(gpsNetworkAccuracy = networkState) }
        }
        if (nowMs - gpsLastNetworkLogMs >= GPS_NETWORK_LOG_INTERVAL_MS) {
            gpsLastNetworkLogMs = nowMs
            AppLog.i(
                "GpsAssist",
                "Network fix provider=${location.provider} accuracyMeters=${if (accuracyValue == Float.MAX_VALUE) -1 else accuracy.roundToInt()} offsetMeters=${round1(offsetMeters.toFloat())} weight=${round2(weight)} correctionMeters=${round1(correctionMeters.toFloat())} applied=$applied planX=${projected?.let { (it.x * 1000).roundToInt() / 1000f }} planY=${projected?.let { (it.y * 1000).roundToInt() / 1000f }}"
            )
        }
    }

    private fun handleGpsLocation(location: Location) {
        val state = _uiState.value
        if (!state.gpsEnabled) return
        val accuracy = if (location.hasAccuracy()) location.accuracy else 0f
        if (location.provider == LocationManager.NETWORK_PROVIDER &&
            gpsActiveProviders.contains(LocationManager.GPS_PROVIDER)
        ) {
            handleNetworkAssistLocation(location, accuracy)
            return
        }
        if (accuracy > GPS_MAX_ACCURACY_METERS) {
            AppLog.w(
                "GpsAssist",
                "Ignoring coarse GPS fix provider=${location.provider} accuracyMeters=${accuracy.roundToInt()}"
            )
            gpsStabilitySamples.clear()
            _uiState.update {
                it.copy(gpsStatus = "GPS fix is too rough right now (+/-${accuracy.roundToInt()} m). Move near a window.")
            }
            return
        }
        val active = state.survey.activeFloor()
        val floorPlan = active.floorPlan ?: return
        val fixTimeMs = if (location.time > 0L) location.time else System.currentTimeMillis()

        if (gpsAnchorLat == null || gpsAnchorLon == null) {
            val anchorLimit = if (location.provider == LocationManager.GPS_PROVIDER) {
                GPS_ANCHOR_MAX_ACCURACY_GPS_METERS
            } else {
                GPS_ANCHOR_MAX_ACCURACY_NETWORK_METERS
            }
            if (accuracy > anchorLimit) {
                AppLog.i(
                    "GpsAssist",
                    "Waiting for accurate anchor fix provider=${location.provider} accuracyMeters=${accuracy.roundToInt()} limitMeters=${anchorLimit.roundToInt()}"
                )
                _uiState.update {
                    it.copy(gpsStatus = "Waiting for a better GPS fix (+/-${accuracy.roundToInt()} m). Near a window or outside works best.")
                }
                return
            }
            gpsLastLocation = location
            gpsAnchorLat = location.latitude
            gpsAnchorLon = location.longitude
            updateCalibrationOrigin(active.calibration, location.latitude, location.longitude)
            resetGpsFilter(fixTimeMs)
            recordGpsStabilitySample(0.0, 0.0, accuracy)
            gpsLastLogMs = System.currentTimeMillis()
            gpsLastJumpLogMs = 0L
            gpsLastGpsAccuracyMeters = accuracy
            val projectedAnchor = projectMetersToPlan(
                eastMeters = 0.0,
                northMeters = 0.0,
                floorPlan = floorPlan,
                calibration = active.calibration,
                originEastMeters = gpsCalOriginEastMeters,
                originNorthMeters = gpsCalOriginNorthMeters
            )
            AppLog.i(
                "GpsAssist",
                "GPS anchored floor=${active.name} provider=${location.provider} accuracyMeters=${accuracy.roundToInt()} limitMeters=${anchorLimit.roundToInt()} calibrated=${active.calibration != null} planX=${(projectedAnchor.x * 1000).roundToInt() / 1000f} planY=${(projectedAnchor.y * 1000).roundToInt() / 1000f}"
            )
            _uiState.update {
                it.copy(
                    gpsFix = GpsFix(projectedAnchor.x, projectedAnchor.y, accuracy),
                    gpsTrail = listOf(projectedAnchor),
                    gpsStatus = if (active.calibration != null) {
                        "GPS anchored with saved floor calibration. Accuracy +/-${accuracy.roundToInt()} m."
                    } else {
                        "GPS anchored at sheet center. Accuracy +/-${accuracy.roundToInt()} m. Hold still briefly or walk slowly."
                    }
                )
            }
            return
        }

        gpsLastLocation = location
        val anchorLat = gpsAnchorLat ?: return
        val anchorLon = gpsAnchorLon ?: return
        val rawEast = (location.longitude - anchorLon) * cos(Math.toRadians(anchorLat)) * 111_320.0
        val rawNorth = (location.latitude - anchorLat) * 110_540.0
        val dtSeconds = ((fixTimeMs - gpsLastFixTimeMs).coerceIn(200L, 5000L)) / 1000.0
        val rawStepMeters = hypot(rawEast - gpsLastRawEastMeters, rawNorth - gpsLastRawNorthMeters)
        val maxPlausibleMeters = GPS_JUMP_MARGIN_METERS + GPS_MAX_WALKING_SPEED_MPS * dtSeconds
        var snapToRaw = false
        if (rawStepMeters > maxPlausibleMeters) {
            gpsConsecutiveJumpCount += 1
            if (gpsConsecutiveJumpCount < GPS_JUMP_CONFIRM_COUNT) {
                val nowElapsed = SystemClock.elapsedRealtime()
                if (nowElapsed - gpsLastJumpLogMs >= GPS_JUMP_LOG_INTERVAL_MS) {
                    gpsLastJumpLogMs = nowElapsed
                    AppLog.w(
                        "GpsAssist",
                        "Ignoring GPS jump count=${gpsConsecutiveJumpCount} rawStepMeters=${round1(rawStepMeters.toFloat())} maxPlausibleMeters=${round1(maxPlausibleMeters.toFloat())} accuracyMeters=${accuracy.roundToInt()}"
                    )
                }
                recordGpsStabilitySample(rawEast, rawNorth, accuracy)
                _uiState.update {
                    it.copy(gpsStatus = "Ignoring a GPS jump. Hold still or walk slowly. Accuracy +/-${accuracy.roundToInt()} m.")
                }
                return
            }
            AppLog.w(
                "GpsAssist",
                "GPS jump persisted count=${gpsConsecutiveJumpCount}; snapping to new position"
            )
            snapToRaw = true
            gpsConsecutiveJumpCount = 0
        } else {
            gpsConsecutiveJumpCount = 0
        }
        gpsLastRawEastMeters = rawEast
        gpsLastRawNorthMeters = rawNorth
        gpsLastFixTimeMs = fixTimeMs

        val offsetMeters = if (snapToRaw) {
            gpsFilteredEastMeters = rawEast
            gpsFilteredNorthMeters = rawNorth
            gpsFollowingMovement = false
            gpsConsecutiveMoveFixes = 0
            0.0
        } else {
            hypot(rawEast - gpsFilteredEastMeters, rawNorth - gpsFilteredNorthMeters)
        }
        val deadbandMeters = maxOf(
            GPS_STATIONARY_DEADBAND_MIN_METERS,
            accuracy * GPS_STATIONARY_DEADBAND_ACCURACY_FACTOR
        )
        val moving = !snapToRaw && offsetMeters >= deadbandMeters
        if (!snapToRaw) {
            if (offsetMeters < GPS_TRACK_STOP_METERS) {
                gpsFollowingMovement = false
                gpsConsecutiveMoveFixes = 0
            } else if (moving) {
                gpsConsecutiveMoveFixes += 1
                if (gpsConsecutiveMoveFixes >= GPS_MOVE_CONFIRM_FIXES) {
                    gpsFollowingMovement = true
                }
            } else if (!gpsFollowingMovement) {
                gpsConsecutiveMoveFixes = 0
            }
        }
        val following = gpsFollowingMovement
        if (following) {
            gpsFilteredEastMeters += (rawEast - gpsFilteredEastMeters) * GPS_MOVING_SMOOTHING_ALPHA
            gpsFilteredNorthMeters += (rawNorth - gpsFilteredNorthMeters) * GPS_MOVING_SMOOTHING_ALPHA
        }
        gpsLastGpsAccuracyMeters = accuracy
        recordGpsStabilitySample(rawEast, rawNorth, accuracy)

        val planMeters = metersToPlanMeters(
            gpsFilteredEastMeters,
            gpsFilteredNorthMeters,
            state.survey.activeFloor().calibration,
            gpsCalOriginEastMeters,
            gpsCalOriginNorthMeters
        )
        val growth = maybeExpandCustomPlan(planMeters.first, planMeters.second, state)
        val effectivePlan = growth?.floorPlan ?: floorPlan
        val effectiveCalibration = (growth?.survey ?: state.survey).activeFloor().calibration
        val projected = projectMetersToPlan(
            eastMeters = gpsFilteredEastMeters,
            northMeters = gpsFilteredNorthMeters,
            floorPlan = effectivePlan,
            calibration = effectiveCalibration,
            originEastMeters = gpsCalOriginEastMeters,
            originNorthMeters = gpsCalOriginNorthMeters
        ) ?: return
        val currentState = _uiState.value
        val existingTrail = if (growth != null) {
            currentState.gpsTrail.map { growth.scale(it) }
        } else {
            currentState.gpsTrail
        }
        val updatedTrail = if (existingTrail.isEmpty()) {
            listOf(projected)
        } else {
            val last = existingTrail.last()
            val dx = projected.x - last.x
            val dy = projected.y - last.y
            if (dx * dx + dy * dy >= GPS_MIN_TRAIL_STEP * GPS_MIN_TRAIL_STEP) {
                (existingTrail + projected).takeLast(GPS_MAX_TRAIL_POINTS)
            } else {
                existingTrail
            }
        }
        val updatedPending = if (growth != null) {
            currentState.pendingPoint?.let { growth.scale(it) }
        } else {
            currentState.pendingPoint
        }
        val updatedWizard = if (growth != null) {
            currentState.calibrationWizard?.let { wizard ->
                wizard.copy(
                    targetPoint = wizard.targetPoint?.let { growth.scale(it) },
                    references = wizard.references.map { reference ->
                        val scaled = growth.scale(NormalizedPoint(reference.planX, reference.planY))
                        reference.copy(planX = scaled.x, planY = scaled.y)
                    }
                )
            }
        } else {
            currentState.calibrationWizard
        }
        val countdownActive = currentState.gpsCountdown != null
        val wizardCapturing = currentState.calibrationWizard?.step == CalibrationStep.Capturing
        _uiState.update {
            it.copy(
                survey = growth?.survey ?: it.survey,
                floorPlanImage = growth?.bitmap ?: it.floorPlanImage,
                pendingPoint = updatedPending,
                calibrationWizard = updatedWizard,
                gpsFix = GpsFix(projected.x, projected.y, accuracy),
                gpsTrail = updatedTrail,
                gpsStatus = when {
                    wizardCapturing -> "Calibration: stand still while I collect GPS..."
                    countdownActive -> "Stand still. Checking GPS drift for placement..."
                    snapToRaw -> "GPS re-acquired position. Accuracy +/-${accuracy.roundToInt()} m."
                    following -> "GPS guide active. Accuracy +/-${accuracy.roundToInt()} m. Jitter filter on."
                    else -> "GPS guide holding steady. Accuracy +/-${accuracy.roundToInt()} m."
                }
            )
        }
        if (growth != null) {
            persistSurvey(growth.survey)
            if (growth.survey.activeFloor().points.isNotEmpty()) {
                rebuildHeatmap()
            }
        }
        val now = System.currentTimeMillis()
        if (now - gpsLastLogMs >= GPS_LOG_INTERVAL_MS) {
            gpsLastLogMs = now
            AppLog.i(
                "GpsAssist",
                "GPS fix provider=${location.provider} accuracyMeters=${accuracy.roundToInt()} rawStepMeters=${round1(rawStepMeters.toFloat())} offsetMeters=${round1(offsetMeters.toFloat())} moving=$moving following=$following moveFixes=$gpsConsecutiveMoveFixes snap=$snapToRaw planX=${(projected.x * 1000).roundToInt() / 1000f} planY=${(projected.y * 1000).roundToInt() / 1000f} calibrated=${effectiveCalibration != null} trailPoints=${updatedTrail.size}"
            )
        }
    }

    private fun maybeExpandCustomPlan(eastMeters: Double, northMeters: Double, state: MainUiState): PlanGrowth? {
        val active = state.survey.activeFloor()
        val plan = active.floorPlan ?: return null
        if (!plan.isCustom) return null
        val oldWidthMeters = plan.widthMeters.coerceAtLeast(1f)
        val oldHeightMeters = oldWidthMeters * plan.heightPx.toFloat() / plan.widthPx.coerceAtLeast(1).toFloat()
        val safeHalfWidth = oldWidthMeters / 2.0 - PLAN_GROW_MARGIN_METERS
        val safeHalfHeight = oldHeightMeters / 2.0 - PLAN_GROW_MARGIN_METERS
        if (abs(eastMeters) <= safeHalfWidth && abs(northMeters) <= safeHalfHeight) return null

        val neededWidth = maxOf(oldWidthMeters.toDouble(), 2.0 * (abs(eastMeters) + PLAN_GROW_BUFFER_METERS))
        val neededHeight = maxOf(oldHeightMeters.toDouble(), 2.0 * (abs(northMeters) + PLAN_GROW_BUFFER_METERS))
        val pxPerMeter = minOf(
            CUSTOM_PLAN_BASE_PX_PER_METER,
            PLAN_GROW_MAX_SIDE_PX.toDouble() / maxOf(neededWidth, neededHeight)
        )
        val newWidthPx = (neededWidth * pxPerMeter).roundToInt().coerceAtLeast(200)
        val newHeightPx = (neededHeight * pxPerMeter).roundToInt().coerceAtLeast(200)
        val sharedWithOtherFloor = state.survey.floors.any { floor ->
            floor.id != active.id && floor.floorPlan?.fileName == plan.fileName
        }
        val targetFileName = if (sharedWithOtherFloor) {
            customFloorPlanFileName(active.id)
        } else {
            plan.fileName
        }
        val bitmap = importer.rebuildCustomFloorPlan(targetFileName, newWidthPx, newHeightPx) ?: return null
        val newPlan = plan.copy(
            fileName = targetFileName,
            widthPx = newWidthPx,
            heightPx = newHeightPx,
            widthMeters = neededWidth.toFloat()
        )
        val newHeightMeters = newPlan.widthMeters * newHeightPx.toFloat() / newWidthPx.toFloat()
        val scaleX = oldWidthMeters / newPlan.widthMeters
        val scaleY = oldHeightMeters / newHeightMeters
        val updatedSurvey = surveyWithResolvedSelection(
            state.survey.updateActiveFloor { floor ->
                floor.copy(
                    floorPlan = newPlan,
                    points = floor.points.map { point ->
                        point.copy(
                            x = 0.5f + (point.x - 0.5f) * scaleX,
                            y = 0.5f + (point.y - 0.5f) * scaleY
                        )
                    },
                    wallStrokes = floor.wallStrokes.map { stroke ->
                        stroke.map { point ->
                            NormalizedPoint(
                                0.5f + (point.x - 0.5f) * scaleX,
                                0.5f + (point.y - 0.5f) * scaleY
                            )
                        }
                    },
                    objects = floor.objects.map { obj ->
                        obj.copy(
                            x = 0.5f + (obj.x - 0.5f) * scaleX,
                            y = 0.5f + (obj.y - 0.5f) * scaleY,
                            width = obj.width * scaleX,
                            height = obj.height * scaleY
                        )
                    }
                )
            }
        )
        AppLog.i(
            "GpsAssist",
            "Blank plan auto-expanded floor=${active.name} widthMeters=${round1(oldWidthMeters)}->${round1(newPlan.widthMeters)} heightMeters=${round1(oldHeightMeters.toFloat())}->${round1(newHeightMeters)} pixels=${plan.widthPx}x${plan.heightPx}->${newWidthPx}x${newHeightPx} points=${active.points.size} walls=${active.wallStrokes.size} objects=${active.objects.size} calibrated=${active.calibration != null}"
        )
        return PlanGrowth(
            floorPlan = newPlan,
            bitmap = bitmap.asImageBitmap(),
            survey = updatedSurvey,
            scaleX = scaleX,
            scaleY = scaleY
        )
    }

    private fun updateCalibrationOrigin(calibration: FloorCalibration?, anchorLat: Double, anchorLon: Double) {
        if (calibration == null) {
            gpsCalOriginEastMeters = 0.0
            gpsCalOriginNorthMeters = 0.0
            return
        }
        gpsCalOriginEastMeters =
            (anchorLon - calibration.anchorLon) * cos(Math.toRadians(calibration.anchorLat)) * 111_320.0
        gpsCalOriginNorthMeters = (anchorLat - calibration.anchorLat) * 110_540.0
    }

    private fun metersToPlanMeters(
        eastMeters: Double,
        northMeters: Double,
        calibration: FloorCalibration?,
        originEastMeters: Double,
        originNorthMeters: Double
    ): Pair<Double, Double> {
        if (calibration == null) return eastMeters to northMeters
        val calEast = eastMeters + originEastMeters
        val calNorth = northMeters + originNorthMeters
        val angle = Math.toRadians(calibration.rotationDegrees.toDouble())
        val cosAngle = cos(angle)
        val sinAngle = sin(angle)
        val scale = calibration.scale.toDouble()
        val planEast = scale * (cosAngle * calEast - sinAngle * calNorth) + calibration.offsetX
        val planNorth = scale * (sinAngle * calEast + cosAngle * calNorth) + calibration.offsetY
        return planEast to planNorth
    }

    private fun projectMetersToPlan(
        eastMeters: Double,
        northMeters: Double,
        floorPlan: FloorPlan,
        calibration: FloorCalibration? = null,
        originEastMeters: Double = 0.0,
        originNorthMeters: Double = 0.0
    ): NormalizedPoint {
        val planMeters = metersToPlanMeters(eastMeters, northMeters, calibration, originEastMeters, originNorthMeters)
        val widthMeters = floorPlan.widthMeters.coerceAtLeast(1f)
        val heightMeters = widthMeters * (floorPlan.heightPx.toFloat() / floorPlan.widthPx.coerceAtLeast(1).toFloat())
        val x = 0.5f + (planMeters.first / widthMeters).toFloat()
        val y = 0.5f - (planMeters.second / heightMeters).toFloat()
        return NormalizedPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
    }

    private fun round1(value: Float): Float = (value * 10f).roundToInt() / 10f

    private fun round2(value: Float): Float = (value * 100f).roundToInt() / 100f

    fun setSelectedSsid(ssid: String) {
        val current = _uiState.value.survey
        if (current.selectedSsid == ssid) return
        AppLog.i("MainViewModel", "Selected SSID changed from ${current.selectedSsid} to $ssid")
        applySurveyUpdate(current.copy(selectedSsid = ssid), "Showing network $ssid.")
    }

    fun setBandFilter(filter: BandFilter) {
        val current = _uiState.value.survey
        if (current.bandFilter == filter) return
        AppLog.i("MainViewModel", "Band filter changed from ${current.bandFilter} to $filter")
        applySurveyUpdate(current.copy(bandFilter = filter), "Band filter set to ${filter.label}.")
    }

    fun setRadiusFraction(value: Float) {
        val clamped = value.coerceIn(MIN_RADIUS, MAX_RADIUS)
        val state = _uiState.value
        if (abs(clamped - state.radiusFraction) < 0.001f) return
        _uiState.update {
            it.copy(
                radiusFraction = clamped,
                survey = it.survey.updateActiveFloor { floor -> floor.copy(radiusFraction = clamped) }
            )
        }
        radiusPreviewJob?.cancel()
        radiusPreviewJob = viewModelScope.launch {
            delay(RADIUS_PREVIEW_DEBOUNCE_MS)
            val current = _uiState.value
            val active = current.survey.activeFloor()
            AppLog.i(
                "MainViewModel",
                "Radius preview render floor=${active.name} value=${current.radiusFraction} points=${active.points.size}"
            )
            rebuildHeatmap()
        }
    }

    fun commitRadius() {
        val state = _uiState.value
        radiusPreviewJob?.cancel()
        radiusPreviewJob = null
        val active = state.survey.activeFloor()
        val updated = state.survey.updateActiveFloor { floor ->
            floor.copy(radiusFraction = state.radiusFraction)
        }
        AppLog.i(
            "MainViewModel",
            "Radius committed floor=${active.name} value=${state.radiusFraction} points=${active.points.size}"
        )
        _uiState.update { it.copy(survey = updated) }
        rebuildHeatmap()
        persistSurvey(updated)
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun logManualCheckpoint() {
        AppLog.i("MainViewModel", "Manual checkpoint requested by user")
    }

    private fun applySurveyUpdate(updated: Survey, status: String) {
        val resolved = surveyWithResolvedSelection(updated)
        val active = resolved.activeFloor()
        val available = resolved.availableSsids()
        val radius = active.radiusFraction ?: HeatmapEngine.recommendedRadius(active.points.size)
        _uiState.update {
            it.copy(
                survey = resolved,
                availableSsids = available,
                effectiveBandFilter = resolved.bandFilter,
                radiusFraction = radius,
                statusMessage = status
            )
        }
        rebuildHeatmap()
        persistSurvey(resolved)
    }

    private fun surveyWithResolvedSelection(survey: Survey): Survey {
        val floors = survey.floors.ifEmpty { listOf(FloorData()) }
        val selectedFloorId = survey.selectedFloorId?.takeIf { id -> floors.any { it.id == id } }
            ?: floors.first().id
        val working = survey.copy(floors = floors, selectedFloorId = selectedFloorId)
        val available = working.availableSsids()
        val selected = working.selectedSsid?.takeIf { it in available } ?: available.firstOrNull()
        return working.copy(selectedSsid = selected)
    }

    private suspend fun deleteUnusedFloorPlanFiles(oldSurvey: Survey, newSurvey: Survey) {
        val oldFiles = oldSurvey.floors.mapNotNull { it.floorPlan?.fileName }.filter { it.isNotBlank() }.toSet()
        val newFiles = newSurvey.floors.mapNotNull { it.floorPlan?.fileName }.filter { it.isNotBlank() }.toSet()
        for (file in oldFiles - newFiles) {
            withContext(Dispatchers.IO) { store.deleteFloorPlan(file) }
        }
    }

    private fun newFloorId(): String = "floor-${System.currentTimeMillis()}"

    private fun nextFloorName(floors: List<FloorData>): String {
        val used = floors.map { it.name.trim().lowercase() }.toSet()
        var index = 1
        while (used.contains("floor $index")) index++
        return "Floor $index"
    }

    private fun customFloorPlanFileName(floorId: String): String = "custom_$floorId.png"

    private fun customFloorPlan(floorId: String): FloorPlan = FloorPlan(
        fileName = customFloorPlanFileName(floorId),
        sourceName = "Sketched on device",
        widthPx = 1600,
        heightPx = 1000,
        widthMeters = GPS_PLAN_WIDTH_METERS,
        isCustom = true
    )

    private fun rebuildHeatmap() {
        heatmapJob?.cancel()
        val requestId = ++heatmapRequestId
        val state = _uiState.value
        val active = state.survey.activeFloor()
        val plan = active.floorPlan
        val ssid = state.survey.selectedSsid
        val band = state.effectiveBandFilter
        val radius = state.radiusFraction
        val samples = HeatmapEngine.samplesFor(state.survey, ssid, band)
        if (plan == null || samples.isEmpty()) {
            _uiState.update { it.copy(heatmapImage = null, heatmapBuilding = false) }
            AppLog.i(
                "MainViewModel",
                "Heatmap cleared request=$requestId floor=${active.name} plan=${plan != null} samples=${samples.size} ssid=$ssid band=$band"
            )
            return
        }
        AppLog.i(
            "MainViewModel",
            "Heatmap requested request=$requestId floor=${active.name} ssid=$ssid band=$band samples=${samples.size} radius=$radius"
        )
        _uiState.update { it.copy(heatmapBuilding = true) }
        heatmapJob = viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            try {
                val bitmap = withContext(Dispatchers.Default) {
                    HeatmapEngine.render(
                        samples = samples,
                        planAspect = plan.heightPx.toFloat() / plan.widthPx.coerceAtLeast(1).toFloat(),
                        radiusFraction = radius
                    )
                }
                _uiState.update {
                    it.copy(
                        heatmapImage = bitmap?.asImageBitmap(),
                        heatmapBuilding = false
                    )
                }
                AppLog.i(
                    "MainViewModel",
                    "Heatmap updated request=$requestId floor=${active.name} ssid=$ssid band=$band samples=${samples.size} radius=$radius bitmap=${bitmap?.width}x${bitmap?.height} elapsedMs=${SystemClock.elapsedRealtime() - started}"
                )
            } catch (cancelled: CancellationException) {
                AppLog.i(
                    "MainViewModel",
                    "Heatmap render superseded request=$requestId floor=${active.name} afterMs=${SystemClock.elapsedRealtime() - started}"
                )
                throw cancelled
            }
        }
    }

    private suspend fun loadFloorPlanBitmap(floorPlan: FloorPlan?): ImageBitmap? {
        if (floorPlan == null) return null
        val bitmap = withContext(Dispatchers.IO) {
            if (floorPlan.isCustom || floorPlan.fileName == FloorPlanImporter.CUSTOM_PLAN_FILE_NAME) {
                importer.prepareCustomFloorPlan(floorPlan.fileName, floorPlan.widthPx, floorPlan.heightPx)
            } else if (floorPlan.isDemo || floorPlan.fileName == DemoContent.DEMO_FILE_NAME) {
                importer.prepareDemoFloorPlan()
            } else {
                importer.loadBitmap(floorPlan.fileName)
            }
        }
        return bitmap?.asImageBitmap()
    }

    private fun persistSurvey(survey: Survey) {
        viewModelScope.launch(Dispatchers.IO) {
            store.saveSurvey(survey)
        }
    }

    companion object {
        const val MIN_RADIUS = 0.05f
        const val MAX_RADIUS = 0.32f
        private const val RADIUS_PREVIEW_DEBOUNCE_MS = 140L
        private const val GPS_UPDATE_INTERVAL_MS = 1000L
        private const val GPS_NETWORK_UPDATE_INTERVAL_MS = 2000L
        private const val GPS_LAST_KNOWN_MAX_AGE_MS = 120_000L
        private const val GPS_MAX_ACCURACY_METERS = 50f
        private const val GPS_DEFAULT_ACCURACY_METERS = 5f
        private const val GPS_ANCHOR_MAX_ACCURACY_GPS_METERS = 8f
        private const val GPS_ANCHOR_MAX_ACCURACY_NETWORK_METERS = 50f
        private const val GPS_STATIONARY_DEADBAND_MIN_METERS = 2.5
        private const val GPS_STATIONARY_DEADBAND_ACCURACY_FACTOR = 0.8
        private const val GPS_MOVING_SMOOTHING_ALPHA = 0.6f
        private const val GPS_MOVE_CONFIRM_FIXES = 2
        private const val GPS_TRACK_STOP_METERS = 0.8
        private const val GPS_NETWORK_MAX_ACCURACY_METERS = 25f
        private const val GPS_NETWORK_MAX_OFFSET_METERS = 8.0
        private const val GPS_NETWORK_MAX_WEIGHT = 0.05f
        private const val GPS_NETWORK_MIN_CORRECTION_METERS = 0.02
        private const val GPS_NETWORK_LOG_INTERVAL_MS = 5_000L
        private const val GPS_MAX_WALKING_SPEED_MPS = 2.5
        private const val GPS_JUMP_MARGIN_METERS = 3.0
        private const val GPS_JUMP_CONFIRM_COUNT = 3
        private const val GPS_MIN_TRAIL_STEP = 0.006f
        private const val GPS_MAX_TRAIL_POINTS = 600
        private const val GPS_LOG_INTERVAL_MS = 5_000L
        private const val GPS_JUMP_LOG_INTERVAL_MS = 3_000L
        private const val GPS_PLACE_COUNTDOWN_SECONDS = 5
        private const val GPS_COUNTDOWN_TICK_MS = 1000L
        private const val GPS_PLACE_WINDOW_MS = 6_000L
        private const val GPS_PLACE_MIN_SAMPLES = 3
        private const val GPS_PLACE_MIN_SPAN_MS = 2_000L
        private const val GPS_PLACE_MAX_ACCURACY_METERS = 8f
        private const val GPS_PLACE_MIN_DRIFT_METERS = 1.0f
        private const val GPS_PLACE_DRIFT_ACCURACY_FACTOR = 0.45f
        private const val GPS_PLACE_MAX_DRIFT_METERS = 2.0f
        private const val PLAN_GROW_MARGIN_METERS = 3.0
        private const val PLAN_GROW_BUFFER_METERS = 6.0
        private const val CUSTOM_PLAN_BASE_PX_PER_METER = 1600.0 / GPS_PLAN_WIDTH_METERS
        private const val PLAN_GROW_MAX_SIDE_PX = 2400
        private const val MIN_OBJECT_DIMENSION = 0.02f
        private const val MAX_OBJECT_DIMENSION = 0.95f
        private const val OBJECT_TOUCH_PADDING_X = 0.016f
        private const val OBJECT_TOUCH_PADDING_Y = 0.03f
        private const val CALIBRATION_CAPTURE_SECONDS = 5
        private const val CALIBRATION_MIN_REFERENCES = 2
        private const val CALIBRATION_MIN_POINT_SEPARATION_METERS = 2.0
        private const val CALIBRATION_MIN_GPS_VARIANCE = 0.25
        private const val CALIBRATION_MIN_SCALE = 0.5
        private const val CALIBRATION_MAX_SCALE = 2.0
    }
}
