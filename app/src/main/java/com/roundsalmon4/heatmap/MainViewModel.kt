package com.roundsalmon4.heatmap

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.roundsalmon4.heatmap.data.DemoContent
import com.roundsalmon4.heatmap.data.FloorPlanImportResult
import com.roundsalmon4.heatmap.data.FloorPlanImporter
import com.roundsalmon4.heatmap.data.SurveyStore
import com.roundsalmon4.heatmap.heatmap.HeatmapEngine
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.FloorPlan
import com.roundsalmon4.heatmap.model.NormalizedPoint
import com.roundsalmon4.heatmap.model.SamplePoint
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.availableSsids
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

enum class AppTab {
    Heatmap,
    Survey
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
    val statusMessage: String = "Loading survey...",
    val snackbarMessage: String? = null,
    val availableSsids: List<String> = emptyList(),
    val radiusFraction: Float = 0.16f,
    val effectiveBandFilter: BandFilter = BandFilter.All
) {
    val isBusy: Boolean get() = isScanning || isImporting
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SurveyStore(application)
    private val importer = FloorPlanImporter(application, store)
    private val scanner = AndroidWifiScanner(application)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()
    val logLines: StateFlow<List<String>> = AppLog.lines

    private var heatmapJob: Job? = null
    private var radiusPreviewJob: Job? = null
    private var heatmapRequestId = 0L

    init {
        AppLog.i("MainViewModel", "ViewModel created")
        viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            val saved = withContext(Dispatchers.IO) { store.loadSurvey() }
            if (saved != null && saved.floorPlan != null) {
                AppLog.i(
                    "MainViewModel",
                    "Restoring saved survey name=${saved.name} points=${saved.points.size} floorPlan=${saved.floorPlan.fileName}"
                )
                val image = loadFloorPlanBitmap(saved.floorPlan)
                val resolved = surveyWithResolvedSelection(saved)
                val available = resolved.availableSsids()
                val radius = resolved.radiusFraction
                    ?: HeatmapEngine.recommendedRadius(resolved.points.size)
                _uiState.update {
                    it.copy(
                        survey = resolved,
                        selectedTab = if (resolved.points.isEmpty()) AppTab.Survey else AppTab.Heatmap,
                        floorPlanImage = image,
                        availableSsids = available,
                        effectiveBandFilter = resolved.bandFilter,
                        radiusFraction = radius,
                        statusMessage = if (image == null) {
                            "Floor plan image is missing. Import a plan or load Demo."
                        } else if (resolved.points.isEmpty()) {
                            "Tap the plan to place a marker, then measure."
                        } else {
                            "Loaded saved survey with ${resolved.points.size} points."
                        }
                    )
                }
                AppLog.i(
                    "MainViewModel",
                    "Saved survey restored points=${resolved.points.size} ssids=${available.size} floorPlanImage=${image != null} elapsedMs=${SystemClock.elapsedRealtime() - started}"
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
        val oldFileName = _uiState.value.survey.floorPlan?.fileName
        val bitmap = withContext(Dispatchers.IO) { importer.prepareDemoFloorPlan() }
        val survey = DemoContent.demoSurvey()
        val available = survey.availableSsids()
        val resolved = survey.copy(selectedSsid = available.firstOrNull())
        if (!oldFileName.isNullOrBlank() && oldFileName != resolved.floorPlan?.fileName) {
            withContext(Dispatchers.IO) { store.deleteFloorPlan(oldFileName) }
        }
        _uiState.update {
            it.copy(
                survey = resolved,
                selectedTab = AppTab.Heatmap,
                floorPlanImage = bitmap?.asImageBitmap(),
                pendingPoint = null,
                isScanning = false,
                isImporting = false,
                wallDrawingEnabled = false,
                availableSsids = available,
                effectiveBandFilter = resolved.bandFilter,
                radiusFraction = HeatmapEngine.recommendedRadius(resolved.points.size),
                statusMessage = "Demo survey loaded with ${resolved.points.size} sample points."
            )
        }
        rebuildHeatmap()
        if (persist) {
            withContext(Dispatchers.IO) { store.saveSurvey(resolved) }
        }
        AppLog.i(
            "MainViewModel",
            "Demo survey ready points=${resolved.points.size} ssids=$available floorPlanImage=${bitmap != null}"
        )
    }

    fun importFloorPlan(uri: Uri) {
        if (_uiState.value.isImporting) return
        AppLog.i("MainViewModel", "Import floor plan requested uri=$uri")
        viewModelScope.launch {
            val oldFileName = _uiState.value.survey.floorPlan?.fileName
            _uiState.update {
                it.copy(
                    isImporting = true,
                    statusMessage = "Importing floor plan..."
                )
            }
            when (val result = importer.importFloorPlan(uri)) {
                is FloorPlanImportResult.Success -> {
                    val floorPlan = FloorPlan(
                        fileName = result.fileName,
                        sourceName = result.displayName,
                        widthPx = result.bitmap.width,
                        heightPx = result.bitmap.height,
                        widthMeters = 14f,
                        isDemo = false
                    )
                    val fresh = Survey(
                        name = result.displayName.substringBeforeLast('.').ifBlank { "Home survey" },
                        floorPlan = floorPlan,
                        points = emptyList(),
                        selectedSsid = null,
                        bandFilter = BandFilter.All,
                        radiusFraction = null
                    )
                    if (!oldFileName.isNullOrBlank() && oldFileName != result.fileName) {
                        withContext(Dispatchers.IO) { store.deleteFloorPlan(oldFileName) }
                    }
                    heatmapJob?.cancel()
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
                            availableSsids = emptyList(),
                            effectiveBandFilter = BandFilter.All,
                            radiusFraction = HeatmapEngine.recommendedRadius(0),
                            statusMessage = "Floor plan imported. Tap the plan, then Measure here.",
                            snackbarMessage = if (result.pageCount > 1) {
                                "Imported page 1 of ${result.pageCount} from the PDF."
                            } else {
                                "Floor plan imported."
                            }
                        )
                    }
                    withContext(Dispatchers.IO) { store.saveSurvey(fresh) }
                    AppLog.i(
                        "MainViewModel",
                        "Floor plan import applied file=${result.fileName} size=${result.bitmap.width}x${result.bitmap.height} pages=${result.pageCount} kind=${result.sourceKind}"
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
            val oldFileName = _uiState.value.survey.floorPlan?.fileName
            val bitmap = withContext(Dispatchers.IO) { importer.prepareCustomFloorPlan() }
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
            val floorPlan = FloorPlan(
                fileName = FloorPlanImporter.CUSTOM_PLAN_FILE_NAME,
                sourceName = "Sketched on device",
                widthPx = 1600,
                heightPx = 1000,
                widthMeters = 14f,
                isCustom = true
            )
            val fresh = Survey(
                name = "My home",
                floorPlan = floorPlan,
                points = emptyList(),
                selectedSsid = null,
                bandFilter = BandFilter.All,
                radiusFraction = null,
                wallStrokes = emptyList()
            )
            if (!oldFileName.isNullOrBlank() && oldFileName != floorPlan.fileName) {
                withContext(Dispatchers.IO) { store.deleteFloorPlan(oldFileName) }
            }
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
                    availableSsids = emptyList(),
                    effectiveBandFilter = BandFilter.All,
                    radiusFraction = HeatmapEngine.recommendedRadius(0),
                    statusMessage = "Blank plan ready. Drag on the sheet to sketch walls and room outlines.",
                    snackbarMessage = "Blank floor plan ready"
                )
            }
            withContext(Dispatchers.IO) { store.saveSurvey(fresh) }
            AppLog.i("MainViewModel", "Blank custom plan ready floorPlanImage=${bitmap != null}")
        }
    }

    fun setWallDrawing(enabled: Boolean) {
        val state = _uiState.value
        if (state.survey.floorPlan?.isCustom != true || state.isBusy) return
        if (state.wallDrawingEnabled == enabled) return
        AppLog.i("MainViewModel", "Wall drawing mode enabled=$enabled strokes=${state.survey.wallStrokes.size}")
        _uiState.update {
            it.copy(
                wallDrawingEnabled = enabled,
                pendingPoint = if (enabled) null else it.pendingPoint,
                statusMessage = if (enabled) {
                    "Drag on the sheet to draw walls. Switch to Place points when done."
                } else {
                    "Tap the plan to place a marker, then tap Measure here."
                }
            )
        }
    }

    fun addWallStroke(points: List<NormalizedPoint>) {
        val state = _uiState.value
        if (state.survey.floorPlan?.isCustom != true || points.size < 2) return
        val updated = state.survey.copy(wallStrokes = state.survey.wallStrokes + listOf(points))
        AppLog.i(
            "MainViewModel",
            "Wall stroke added points=${points.size} strokes=${updated.wallStrokes.size}"
        )
        _uiState.update {
            it.copy(
                survey = updated,
                statusMessage = "Wall stroke added. ${updated.wallStrokes.size} strokes on the plan."
            )
        }
        persistSurvey(updated)
    }

    fun undoLastWallStroke() {
        val state = _uiState.value
        if (state.survey.floorPlan?.isCustom != true || state.survey.wallStrokes.isEmpty()) return
        val updated = state.survey.copy(wallStrokes = state.survey.wallStrokes.dropLast(1))
        AppLog.i("MainViewModel", "Wall stroke removed remaining=${updated.wallStrokes.size}")
        _uiState.update {
            it.copy(
                survey = updated,
                statusMessage = "Removed last wall stroke. ${updated.wallStrokes.size} remaining."
            )
        }
        persistSurvey(updated)
    }

    fun clearWallStrokes() {
        val state = _uiState.value
        if (state.survey.floorPlan?.isCustom != true || state.survey.wallStrokes.isEmpty()) return
        val updated = state.survey.copy(wallStrokes = emptyList())
        AppLog.i("MainViewModel", "Wall strokes cleared count=${state.survey.wallStrokes.size}")
        _uiState.update {
            it.copy(
                survey = updated,
                statusMessage = "All wall strokes cleared."
            )
        }
        persistSurvey(updated)
    }

    fun onMapTap(point: NormalizedPoint) {
        if (_uiState.value.isBusy || _uiState.value.wallDrawingEnabled) return
        AppLog.i("MainViewModel", "Map tap placed pending marker x=${point.x} y=${point.y}")
        _uiState.update {
            it.copy(
                pendingPoint = point,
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
        AppLog.i("MainViewModel", "Measurement requested x=${pending.x} y=${pending.y} points=${state.survey.points.size}")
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
                    val nextOrder = (state.survey.points.maxOfOrNull { it.order } ?: 0) + 1
                    val point = SamplePoint(
                        id = "point-$now",
                        order = nextOrder,
                        x = pending.x,
                        y = pending.y,
                        timestampMs = now,
                        observations = outcome.observations
                    )
                    val updated = _uiState.value.survey.let { current ->
                        val withPoint = current.copy(points = current.points + point)
                        surveyWithResolvedSelection(withPoint)
                    }
                    val available = updated.availableSsids()
                    val radius = updated.radiusFraction
                        ?: HeatmapEngine.recommendedRadius(updated.points.size)
                    _uiState.update {
                        it.copy(
                            survey = updated,
                            pendingPoint = null,
                            isScanning = false,
                            availableSsids = available,
                            effectiveBandFilter = updated.bandFilter,
                            radiusFraction = radius,
                            statusMessage = "Saved point ${updated.points.size} with ${outcome.observations.size} networks (${outcome.elapsedMs} ms).",
                            snackbarMessage = "Point ${updated.points.size} saved"
                        )
                    }
                    AppLog.i(
                        "MainViewModel",
                        "Measurement saved order=$nextOrder points=${updated.points.size} observations=${outcome.observations.size} triggered=${outcome.triggered} elapsedMs=${outcome.elapsedMs} raw=${outcome.rawCount} selectedSsid=${updated.selectedSsid}"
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
        if (state.isBusy || state.survey.points.isEmpty()) return
        val remaining = state.survey.points.sortedBy { it.order }.dropLast(1)
        AppLog.i("MainViewModel", "Removing last point: ${state.survey.points.size} -> ${remaining.size}")
        val updated = surveyWithResolvedSelection(state.survey.copy(points = remaining))
        val available = updated.availableSsids()
        val radius = updated.radiusFraction ?: HeatmapEngine.recommendedRadius(updated.points.size)
        _uiState.update {
            it.copy(
                survey = updated,
                pendingPoint = null,
                availableSsids = available,
                effectiveBandFilter = updated.bandFilter,
                radiusFraction = radius,
                statusMessage = if (remaining.isEmpty()) {
                    "All points removed. Tap the plan to start a new survey."
                } else {
                    "Removed last point. ${remaining.size} points remain."
                }
            )
        }
        rebuildHeatmap()
        persistSurvey(updated)
    }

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
                survey = it.survey.copy(radiusFraction = clamped)
            )
        }
        radiusPreviewJob?.cancel()
        radiusPreviewJob = viewModelScope.launch {
            delay(RADIUS_PREVIEW_DEBOUNCE_MS)
            val current = _uiState.value
            AppLog.i(
                "MainViewModel",
                "Radius preview render value=${current.radiusFraction} points=${current.survey.points.size}"
            )
            rebuildHeatmap()
        }
    }

    fun commitRadius() {
        val state = _uiState.value
        radiusPreviewJob?.cancel()
        radiusPreviewJob = null
        AppLog.i("MainViewModel", "Radius committed value=${state.radiusFraction} points=${state.survey.points.size}")
        rebuildHeatmap()
        persistSurvey(state.survey.copy(radiusFraction = state.radiusFraction))
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun logManualCheckpoint() {
        AppLog.i("MainViewModel", "Manual checkpoint requested by user")
    }

    private fun applySurveyUpdate(updated: Survey, status: String) {
        val resolved = surveyWithResolvedSelection(updated)
        val available = resolved.availableSsids()
        val radius = resolved.radiusFraction ?: HeatmapEngine.recommendedRadius(resolved.points.size)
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
        val available = survey.availableSsids()
        val selected = survey.selectedSsid?.takeIf { it in available } ?: available.firstOrNull()
        return survey.copy(selectedSsid = selected)
    }

    private fun rebuildHeatmap() {
        heatmapJob?.cancel()
        val requestId = ++heatmapRequestId
        val state = _uiState.value
        val plan = state.survey.floorPlan
        val ssid = state.survey.selectedSsid
        val band = state.effectiveBandFilter
        val radius = state.radiusFraction
        val samples = HeatmapEngine.samplesFor(state.survey, ssid, band)
        if (plan == null || samples.isEmpty()) {
            _uiState.update { it.copy(heatmapImage = null, heatmapBuilding = false) }
            AppLog.i(
                "MainViewModel",
                "Heatmap cleared request=$requestId plan=${plan != null} samples=${samples.size} ssid=$ssid band=$band"
            )
            return
        }
        AppLog.i(
            "MainViewModel",
            "Heatmap requested request=$requestId ssid=$ssid band=$band samples=${samples.size} radius=$radius"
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
                    "Heatmap updated request=$requestId ssid=$ssid band=$band samples=${samples.size} radius=$radius bitmap=${bitmap?.width}x${bitmap?.height} elapsedMs=${SystemClock.elapsedRealtime() - started}"
                )
            } catch (cancelled: CancellationException) {
                AppLog.i(
                    "MainViewModel",
                    "Heatmap render superseded request=$requestId afterMs=${SystemClock.elapsedRealtime() - started}"
                )
                throw cancelled
            }
        }
    }

    private suspend fun loadFloorPlanBitmap(floorPlan: FloorPlan?): ImageBitmap? {
        if (floorPlan == null) return null
        val bitmap = withContext(Dispatchers.IO) {
            if (floorPlan.isCustom || floorPlan.fileName == FloorPlanImporter.CUSTOM_PLAN_FILE_NAME) {
                importer.prepareCustomFloorPlan()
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
    }
}
