package com.roundsalmon4.heatmap

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.roundsalmon4.heatmap.data.SurveyStore
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.MAX_ROOM_NAME_LENGTH
import com.roundsalmon4.heatmap.model.MAX_WEAK_SPOT_NOTE_LENGTH
import com.roundsalmon4.heatmap.model.MIN_ROOM_SAMPLE_POINTS
import com.roundsalmon4.heatmap.model.RoomReading
import com.roundsalmon4.heatmap.model.RoomRecord
import com.roundsalmon4.heatmap.model.Survey
import com.roundsalmon4.heatmap.model.WeakSpot
import com.roundsalmon4.heatmap.model.availableSsids
import com.roundsalmon4.heatmap.model.cleanRoomName
import com.roundsalmon4.heatmap.model.existingRoomName
import com.roundsalmon4.heatmap.model.roomKey
import com.roundsalmon4.heatmap.model.totalReadingCount
import com.roundsalmon4.heatmap.model.totalWeakSpotCount
import com.roundsalmon4.heatmap.wifi.AndroidWifiScanner
import com.roundsalmon4.heatmap.wifi.ConnectedWifiMonitor
import com.roundsalmon4.heatmap.wifi.ConnectedWifiState
import com.roundsalmon4.heatmap.wifi.ScanFailureCode
import com.roundsalmon4.heatmap.wifi.ScanOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

enum class MainTab {
    RoomReport,
    LiveWalk
}

enum class PermissionPurpose {
    RoomReading,
    LiveWalk
}

data class MainUiState(
    val hasSurvey: Boolean = false,
    val survey: Survey = Survey(),
    val selectedTab: MainTab = MainTab.RoomReport,
    val availableSsids: List<String> = emptyList(),
    val effectiveBandFilter: BandFilter = BandFilter.All,
    val roomNameDraft: String = "",
    val liveRoomDraft: String = "",
    val liveNoteDraft: String = "",
    val isScanning: Boolean = false,
    val scanCooldownSeconds: Int = 0,
    val statusMessage: String = "Loading...",
    val snackbarMessage: String? = null,
    val liveSessionActive: Boolean = false,
    val liveRssiDbm: Int? = null,
    val liveSsid: String? = null,
    val liveBssid: String? = null,
    val liveFrequencyMhz: Int = 0,
    val liveUnavailableReason: String = "",
    val liveSamples: List<Int> = emptyList(),
    val liveMarkMessage: String = ""
) {
    val isBusy: Boolean get() = isScanning
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SurveyStore(application)
    private val scanner = AndroidWifiScanner(application)
    private val connectedWifi = ConnectedWifiMonitor(application)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()
    val logLines: StateFlow<List<String>> = AppLog.lines

    private var scanCooldownJob: Job? = null
    private var scanCooldownUntilMs: Long = 0L
    private var liveJob: Job? = null
    private var appInForeground = true
    private var permissionPurpose: PermissionPurpose? = null

    init {
        AppLog.i("MainViewModel", "ViewModel created")
        viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            val saved = withContext(Dispatchers.IO) { store.loadSurvey() }
            if (saved != null) {
                val resolved = surveyWithResolvedSelection(saved)
                val hasReadings = resolved.totalReadingCount() > 0
                val hasWeakSpots = resolved.totalWeakSpotCount() > 0
                val tab = if (!hasReadings && hasWeakSpots) MainTab.LiveWalk else MainTab.RoomReport
                val firstRoom = resolved.rooms.firstOrNull()?.name.orEmpty()
                _uiState.update {
                    it.copy(
                        hasSurvey = true,
                        survey = resolved,
                        selectedTab = tab,
                        availableSsids = resolved.availableSsids(),
                        effectiveBandFilter = resolved.bandFilter,
                        roomNameDraft = "",
                        liveRoomDraft = firstRoom,
                        liveNoteDraft = "",
                        liveUnavailableReason = "",
                        statusMessage = when {
                            hasReadings -> "Loaded ${resolved.rooms.size} rooms with ${resolved.totalReadingCount()} readings."
                            hasWeakSpots -> "Loaded live walk with ${resolved.totalWeakSpotCount()} weak spots."
                            else -> "Survey ready. Type a room name to begin."
                        },
                        liveMarkMessage = if (hasWeakSpots) {
                            "${resolved.totalWeakSpotCount()} weak spots saved. Tap Start walk to keep going."
                        } else {
                            ""
                        }
                    )
                }
                AppLog.i(
                    "MainViewModel",
                    "Restored survey rooms=${resolved.rooms.size} readings=${resolved.totalReadingCount()} weakSpots=${resolved.totalWeakSpotCount()} tab=$tab selectedSsid=${resolved.selectedSsid} elapsedMs=${SystemClock.elapsedRealtime() - started}"
                )
            } else {
                _uiState.update {
                    it.copy(
                        hasSurvey = false,
                        statusMessage = "Start a room-by-room survey or a live walk."
                    )
                }
                AppLog.i("MainViewModel", "No saved survey; showing start screen")
            }
        }
    }

    fun startRoomReportSurvey() = startNewSurvey(MainTab.RoomReport)

    fun startLiveWalkSurvey() = startNewSurvey(MainTab.LiveWalk)

    private fun startNewSurvey(tab: MainTab) {
        val state = _uiState.value
        if (state.isScanning) {
            _uiState.update { it.copy(snackbarMessage = "Wait for the current scan to finish.") }
            return
        }
        val fresh = Survey(version = 3, name = "My home")
        liveJob?.cancel()
        liveJob = null
        _uiState.update {
            it.copy(
                hasSurvey = true,
                survey = fresh,
                selectedTab = tab,
                availableSsids = emptyList(),
                effectiveBandFilter = BandFilter.All,
                roomNameDraft = "",
                liveRoomDraft = "",
                liveNoteDraft = "",
                statusMessage = if (tab == MainTab.RoomReport) {
                    "Type a room name, then tap Measure here. Take 2 or 3 readings per room."
                } else {
                    "Type or pick a room name, then walk slowly. Weak spots at -70 dBm for 3 seconds are marked automatically."
                },
                liveSessionActive = tab == MainTab.LiveWalk,
                liveRssiDbm = null,
                liveSsid = null,
                liveBssid = null,
                liveFrequencyMhz = 0,
                liveUnavailableReason = "",
                liveSamples = emptyList(),
                liveMarkMessage = if (tab == MainTab.LiveWalk) {
                    "Live walk ready. Enter a room name and walk slowly."
                } else {
                    ""
                },
                snackbarMessage = if (tab == MainTab.RoomReport) {
                    "Room-by-room survey started"
                } else {
                    "Live walk started"
                }
            )
        }
        AppLog.i("MainViewModel", "New survey started tab=$tab")
        persistSurvey(fresh)
        syncLiveMonitoring()
    }

    fun selectTab(tab: MainTab) {
        val state = _uiState.value
        if (!state.hasSurvey || state.selectedTab == tab) return
        _uiState.update {
            it.copy(
                selectedTab = tab,
                liveRoomDraft = if (tab == MainTab.LiveWalk && it.liveRoomDraft.isBlank()) {
                    it.survey.rooms.firstOrNull()?.name.orEmpty()
                } else {
                    it.liveRoomDraft
                }
            )
        }
        AppLog.i("MainViewModel", "Tab selected: $tab")
        syncLiveMonitoring()
    }

    fun setRoomNameDraft(name: String) {
        if (name.length > MAX_ROOM_NAME_LENGTH) return
        _uiState.update { it.copy(roomNameDraft = name) }
    }

    fun setLiveRoomDraft(name: String) {
        if (name.length > MAX_ROOM_NAME_LENGTH) return
        _uiState.update { it.copy(liveRoomDraft = name) }
    }

    fun setLiveNoteDraft(note: String) {
        if (note.length > MAX_WEAK_SPOT_NOTE_LENGTH) return
        _uiState.update { it.copy(liveNoteDraft = note) }
    }

    fun setSelectedSsid(ssid: String) {
        val state = _uiState.value
        if (!state.hasSurvey || state.survey.selectedSsid == ssid) return
        AppLog.i("MainViewModel", "Selected SSID changed from ${state.survey.selectedSsid} to $ssid")
        applySurveyUpdate(state.survey.copy(selectedSsid = ssid), "Showing network $ssid.")
    }

    fun setBandFilter(filter: BandFilter) {
        val state = _uiState.value
        if (!state.hasSurvey || state.survey.bandFilter == filter) return
        AppLog.i("MainViewModel", "Band filter changed from ${state.survey.bandFilter} to $filter")
        applySurveyUpdate(state.survey.copy(bandFilter = filter), "Band filter set to ${filter.label}.")
    }

    private fun applySurveyUpdate(updated: Survey, status: String) {
        val resolved = surveyWithResolvedSelection(updated)
        _uiState.update {
            it.copy(
                survey = resolved,
                availableSsids = resolved.availableSsids(),
                effectiveBandFilter = resolved.bandFilter,
                statusMessage = status
            )
        }
        persistSurvey(resolved)
    }

    fun preparePermission(purpose: PermissionPurpose) {
        permissionPurpose = purpose
    }

    fun onLocationPermissionGranted() {
        val purpose = permissionPurpose
        permissionPurpose = null
        AppLog.i("MainViewModel", "Location permission granted purpose=$purpose")
        when (purpose) {
            PermissionPurpose.RoomReading -> measureRoomReading()
            PermissionPurpose.LiveWalk -> syncLiveMonitoring()
            null -> syncLiveMonitoring()
        }
    }

    fun onPermissionDenied() {
        permissionPurpose = null
        val message = "Location permission is required to read Wi-Fi scan results and signal strength."
        AppLog.w("MainViewModel", "Location permission denied by user")
        _uiState.update {
            it.copy(
                isScanning = false,
                statusMessage = if (it.selectedTab == MainTab.RoomReport) message else it.statusMessage,
                liveUnavailableReason = if (it.selectedTab == MainTab.LiveWalk) message else it.liveUnavailableReason,
                snackbarMessage = message
            )
        }
    }

    fun measureRoomReading() {
        val state = _uiState.value
        if (!state.hasSurvey || state.isScanning || state.scanCooldownSeconds > 0) return
        val cleaned = cleanRoomName(state.roomNameDraft)
        if (cleaned.isBlank()) {
            _uiState.update {
                it.copy(statusMessage = "Enter a room name first, then tap Measure here.")
            }
            return
        }
        val roomName = existingRoomName(state.survey.rooms, cleaned) ?: cleaned
        AppLog.i(
            "MainViewModel",
            "Room reading requested room=$roomName totalReadings=${state.survey.totalReadingCount()}"
        )
        _uiState.update {
            it.copy(
                isScanning = true,
                roomNameDraft = roomName,
                statusMessage = "Scanning in $roomName. Hold still."
            )
        }
        viewModelScope.launch {
            when (val outcome = scanner.scanOnce()) {
                is ScanOutcome.Success -> {
                    val now = System.currentTimeMillis()
                    val currentState = _uiState.value
                    val currentSurvey = currentState.survey
                    val latestRoom = existingRoomName(currentSurvey.rooms, roomName) ?: roomName
                    val reading = RoomReading(
                        id = "reading-$now",
                        timestampMs = now,
                        observations = outcome.observations
                    )
                    val existingIndex = currentSurvey.rooms.indexOfFirst {
                        roomKey(it.name) == roomKey(latestRoom)
                    }
                    val updatedRooms = if (existingIndex >= 0) {
                        currentSurvey.rooms.mapIndexed { index, room ->
                            if (index == existingIndex) {
                                room.copy(readings = room.readings + reading)
                            } else {
                                room
                            }
                        }
                    } else {
                        currentSurvey.rooms + RoomRecord(name = latestRoom, readings = listOf(reading))
                    }
                    val updated = surveyWithResolvedSelection(currentSurvey.copy(rooms = updatedRooms))
                    val roomReadings = updated.rooms.firstOrNull {
                        roomKey(it.name) == roomKey(latestRoom)
                    }?.readings?.size ?: 0
                    val roomHint = if (roomReadings < MIN_ROOM_SAMPLE_POINTS) {
                        "Add ${MIN_ROOM_SAMPLE_POINTS - roomReadings} more for a reliable room average."
                    } else {
                        "This room has enough readings."
                    }
                    _uiState.update {
                        it.copy(
                            survey = updated,
                            isScanning = false,
                            roomNameDraft = latestRoom,
                            availableSsids = updated.availableSsids(),
                            effectiveBandFilter = updated.bandFilter,
                            statusMessage = "Saved $roomReadings ${if (roomReadings == 1) "reading" else "readings"} in $latestRoom with ${outcome.observations.size} networks (${outcome.elapsedMs} ms). $roomHint",
                            snackbarMessage = "Reading saved in $latestRoom"
                        )
                    }
                    AppLog.i(
                        "MainViewModel",
                        "Room reading saved room=$latestRoom roomReadings=$roomReadings totalReadings=${updated.totalReadingCount()} observations=${outcome.observations.size} selectedSsid=${updated.selectedSsid} triggered=${outcome.triggered} elapsedMs=${outcome.elapsedMs} raw=${outcome.rawCount}"
                    )
                    persistSurvey(updated)
                }

                is ScanOutcome.Failure -> {
                    handleScanFailure(outcome, "Room reading failed room=$roomName")
                }
            }
        }
    }

    fun removeLastReading() {
        val state = _uiState.value
        if (!state.hasSurvey || state.isScanning) return
        val candidates = state.survey.rooms.flatMap { room ->
            room.readings.map { reading -> room to reading }
        }
        val (room, reading) = candidates.maxByOrNull { it.second.timestampMs } ?: return
        val updatedRooms = state.survey.rooms.mapNotNull { record ->
            if (roomKey(record.name) != roomKey(room.name)) {
                record
            } else {
                val remaining = record.readings.filterNot { it.id == reading.id }
                if (remaining.isEmpty() && record.weakSpots.isEmpty()) {
                    null
                } else {
                    record.copy(readings = remaining)
                }
            }
        }
        val updated = surveyWithResolvedSelection(state.survey.copy(rooms = updatedRooms))
        val total = updated.totalReadingCount()
        val status = if (total == 0) {
            "All room readings removed."
        } else {
            "Removed last reading in ${room.name}. $total readings remain."
        }
        AppLog.i(
            "MainViewModel",
            "Removed last room reading room=${room.name} totalReadings=$total"
        )
        _uiState.update {
            it.copy(
                survey = updated,
                availableSsids = updated.availableSsids(),
                effectiveBandFilter = updated.bandFilter,
                statusMessage = status
            )
        }
        persistSurvey(updated)
    }

    private fun handleScanFailure(outcome: ScanOutcome.Failure, context: String) {
        val throttled = outcome.code == ScanFailureCode.Throttled
        val retrySeconds = if (throttled) {
            ((outcome.retryAfterMs + 999L) / 1000L).toInt().coerceAtLeast(1)
        } else {
            0
        }
        AppLog.w(
            "MainViewModel",
            "$context code=${outcome.code} message=${outcome.message} retryAfterMs=${outcome.retryAfterMs}"
        )
        _uiState.update {
            it.copy(
                isScanning = false,
                scanCooldownSeconds = if (throttled) retrySeconds else it.scanCooldownSeconds,
                statusMessage = outcome.message,
                snackbarMessage = outcome.message
            )
        }
        if (throttled) {
            beginScanCooldown(outcome.retryAfterMs)
        }
    }

    private fun beginScanCooldown(retryAfterMs: Long) {
        scanCooldownJob?.cancel()
        scanCooldownUntilMs = SystemClock.elapsedRealtime() + retryAfterMs
        scanCooldownJob = viewModelScope.launch {
            while (true) {
                val remainingMs = scanCooldownUntilMs - SystemClock.elapsedRealtime()
                val seconds = if (remainingMs > 0L) {
                    ((remainingMs + 999L) / 1000L).toInt()
                } else {
                    0
                }
                _uiState.update { state ->
                    val showsThrottleMessage = state.statusMessage.startsWith(SCAN_THROTTLE_PREFIX)
                    state.copy(
                        scanCooldownSeconds = seconds,
                        statusMessage = when {
                            seconds > 0 && showsThrottleMessage ->
                                "$SCAN_THROTTLE_PREFIX to 4 every 2 minutes. Next reading can start in about $seconds seconds."
                            seconds == 0 && showsThrottleMessage ->
                                "Scan limit cleared. Tap Measure here to try again."
                            else -> state.statusMessage
                        }
                    )
                }
                if (seconds == 0) break
                delay(500L)
            }
        }
    }

    fun startLiveWalkSession() {
        val state = _uiState.value
        if (!state.hasSurvey || state.isScanning) return
        liveJob?.cancel()
        liveJob = null
        _uiState.update {
            it.copy(
                selectedTab = MainTab.LiveWalk,
                liveSessionActive = true,
                liveRssiDbm = null,
                liveSsid = null,
                liveBssid = null,
                liveFrequencyMhz = 0,
                liveUnavailableReason = "",
                liveSamples = emptyList(),
                liveRoomDraft = if (it.liveRoomDraft.isBlank()) {
                    it.survey.rooms.firstOrNull()?.name.orEmpty()
                } else {
                    it.liveRoomDraft
                },
                liveMarkMessage = "Live walk started. Walk slowly and watch the signal."
            )
        }
        AppLog.i(
            "MainViewModel",
            "Live walk session started room=${_uiState.value.liveRoomDraft} rooms=${state.survey.rooms.size}"
        )
        syncLiveMonitoring()
    }

    fun endLiveWalkSession() {
        val state = _uiState.value
        if (!state.liveSessionActive) return
        _uiState.update {
            it.copy(
                liveSessionActive = false,
                liveRssiDbm = null,
                liveSsid = null,
                liveBssid = null,
                liveFrequencyMhz = 0,
                liveUnavailableReason = "",
                liveSamples = emptyList(),
                liveMarkMessage = "Walk ended. ${it.survey.totalWeakSpotCount()} weak spots saved."
            )
        }
        AppLog.i(
            "MainViewModel",
            "Live walk session ended weakSpots=${state.survey.totalWeakSpotCount()} rooms=${state.survey.rooms.size}"
        )
        syncLiveMonitoring()
    }

    fun markLiveWeakSpot() {
        val state = _uiState.value
        if (!state.hasSurvey || !state.liveSessionActive) return
        val roomName = cleanRoomName(state.liveRoomDraft)
        if (roomName.isBlank()) {
            _uiState.update { it.copy(liveMarkMessage = "Type or pick a room name first.") }
            return
        }
        val rssi = state.liveRssiDbm
        val ssid = state.liveSsid
        if (rssi == null || ssid.isNullOrBlank()) {
            _uiState.update {
                it.copy(
                    liveMarkMessage = state.liveUnavailableReason.ifBlank {
                        "Waiting for a live Wi-Fi reading."
                    }
                )
            }
            return
        }
        val note = state.liveNoteDraft.trim().take(MAX_WEAK_SPOT_NOTE_LENGTH)
        addWeakSpot(roomName, ssid, state.liveBssid.orEmpty(), rssi, note, automatic = false)
        _uiState.update {
            it.copy(
                liveNoteDraft = "",
                liveMarkMessage = "Marked weak spot in $roomName at $rssi dBm."
            )
        }
        AppLog.i(
            "MainViewModel",
            "Live weak spot marked room=$roomName rssi=$rssi ssid=$ssid note=${note.ifBlank { "none" }}"
        )
    }

    fun removeLastWeakSpot() {
        val state = _uiState.value
        if (!state.hasSurvey) return
        val candidates = state.survey.rooms.flatMap { room ->
            room.weakSpots.map { spot -> room to spot }
        }
        val (room, spot) = candidates.maxByOrNull { it.second.timestampMs } ?: return
        val updatedRooms = state.survey.rooms.mapNotNull { record ->
            if (roomKey(record.name) != roomKey(room.name)) {
                record
            } else {
                val remaining = record.weakSpots.filterNot { it.id == spot.id }
                if (remaining.isEmpty() && record.readings.isEmpty()) {
                    null
                } else {
                    record.copy(weakSpots = remaining)
                }
            }
        }
        val updated = surveyWithResolvedSelection(state.survey.copy(rooms = updatedRooms))
        val remaining = updated.totalWeakSpotCount()
        _uiState.update {
            it.copy(
                survey = updated,
                availableSsids = updated.availableSsids(),
                effectiveBandFilter = updated.bandFilter,
                liveMarkMessage = "Removed last weak spot in ${room.name}. $remaining remain."
            )
        }
        AppLog.i(
            "MainViewModel",
            "Removed last weak spot room=${room.name} remaining=$remaining"
        )
        persistSurvey(updated)
    }

    private fun addWeakSpot(
        roomNameInput: String,
        ssid: String,
        bssid: String,
        rssiDbm: Int,
        note: String,
        automatic: Boolean
    ) {
        val state = _uiState.value
        if (!state.hasSurvey) return
        val roomName = existingRoomName(state.survey.rooms, roomNameInput) ?: roomNameInput
        val now = System.currentTimeMillis()
        val spot = WeakSpot(
            id = "weak-$now-${if (automatic) "a" else "m"}",
            ssid = ssid,
            bssid = bssid,
            rssiDbm = rssiDbm,
            timestampMs = now,
            note = note,
            automatic = automatic
        )
        val existingIndex = state.survey.rooms.indexOfFirst { roomKey(it.name) == roomKey(roomName) }
        val rooms = if (existingIndex >= 0) {
            state.survey.rooms.mapIndexed { index, room ->
                if (index == existingIndex) {
                    room.copy(weakSpots = room.weakSpots + spot)
                } else {
                    room
                }
            }
        } else {
            state.survey.rooms + RoomRecord(name = roomName, weakSpots = listOf(spot))
        }
        val updated = surveyWithResolvedSelection(state.survey.copy(rooms = rooms))
        _uiState.update {
            it.copy(
                survey = updated,
                liveRoomDraft = roomName,
                availableSsids = updated.availableSsids(),
                effectiveBandFilter = updated.bandFilter
            )
        }
        persistSurvey(updated)
    }

    fun onAppForeground() {
        appInForeground = true
        AppLog.i("MainViewModel", "App foreground")
        syncLiveMonitoring()
    }

    fun onAppBackground() {
        appInForeground = false
        AppLog.i("MainViewModel", "App background")
        syncLiveMonitoring()
    }

    private fun syncLiveMonitoring() {
        val state = _uiState.value
        val shouldRun = state.hasSurvey &&
            state.liveSessionActive &&
            state.selectedTab == MainTab.LiveWalk &&
            appInForeground
        if (shouldRun) {
            if (liveJob?.isActive == true) return
            AppLog.i("MainViewModel", "Live monitoring starting room=${state.liveRoomDraft}")
            liveJob = viewModelScope.launch { liveMonitoringLoop() }
        } else if (liveJob != null) {
            liveJob?.cancel()
            liveJob = null
            AppLog.i(
                "MainViewModel",
                "Live monitoring paused active=${state.liveSessionActive} tab=${state.selectedTab} foreground=$appInForeground"
            )
        }
    }

    private suspend fun liveMonitoringLoop() {
        var belowSinceMs: Long? = null
        var lastAutoMarkAtMs = 0L
        var autoMarkArmed = true
        var lastLogMs = 0L
        var lastLoggedRssi: Int? = null
        var lastRoomKey: String? = null
        while (currentCoroutineContext().isActive) {
            when (val result = connectedWifi.read()) {
                is ConnectedWifiState.Unavailable -> {
                    belowSinceMs = null
                    autoMarkArmed = true
                    _uiState.update { state ->
                        if (!state.liveSessionActive || state.selectedTab != MainTab.LiveWalk) {
                            state
                        } else {
                            state.copy(
                                liveRssiDbm = null,
                                liveSsid = null,
                                liveBssid = null,
                                liveFrequencyMhz = 0,
                                liveSamples = emptyList(),
                                liveUnavailableReason = result.reason
                            )
                        }
                    }
                }

                is ConnectedWifiState.Available -> {
                    val reading = result.reading
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val nowWall = System.currentTimeMillis()
                    val state = _uiState.value
                    val roomName = cleanRoomName(state.liveRoomDraft)
                    val currentRoomKey = roomKey(roomName)
                    if (currentRoomKey != lastRoomKey) {
                        lastRoomKey = currentRoomKey
                        belowSinceMs = null
                    }
                    if (!autoMarkArmed &&
                        (reading.rssiDbm > AUTO_REARM_RISE_DBM || nowElapsed - lastAutoMarkAtMs >= AUTO_REARM_MS)
                    ) {
                        autoMarkArmed = true
                    }
                    if (reading.rssiDbm <= AUTO_WEAK_THRESHOLD_DBM && roomName.isNotBlank()) {
                        if (belowSinceMs == null) belowSinceMs = nowElapsed
                    } else {
                        belowSinceMs = null
                    }
                    var autoMarkedMessage: String? = null
                    val since = belowSinceMs
                    if (autoMarkArmed && since != null &&
                        nowElapsed - since >= AUTO_WEAK_HOLD_MS && roomName.isNotBlank()
                    ) {
                        addWeakSpot(
                            roomNameInput = roomName,
                            ssid = reading.ssid,
                            bssid = reading.bssid,
                            rssiDbm = reading.rssiDbm,
                            note = "",
                            automatic = true
                        )
                        autoMarkArmed = false
                        lastAutoMarkAtMs = nowElapsed
                        autoMarkedMessage = "Auto-marked weak spot in $roomName at ${reading.rssiDbm} dBm."
                        AppLog.i(
                            "MainViewModel",
                            "Live weak spot auto room=$roomName rssi=${reading.rssiDbm} ssid=${reading.ssid}"
                        )
                    }
                    _uiState.update { current ->
                        if (!current.liveSessionActive || current.selectedTab != MainTab.LiveWalk) {
                            current
                        } else {
                            current.copy(
                                liveRssiDbm = reading.rssiDbm,
                                liveSsid = reading.ssid,
                                liveBssid = reading.bssid,
                                liveFrequencyMhz = reading.frequencyMhz,
                                liveSamples = (current.liveSamples + reading.rssiDbm).takeLast(LIVE_SAMPLE_WINDOW),
                                liveUnavailableReason = "",
                                liveMarkMessage = autoMarkedMessage ?: current.liveMarkMessage
                            )
                        }
                    }
                    val previousRssi = lastLoggedRssi
                    if (nowWall - lastLogMs >= LIVE_LOG_INTERVAL_MS ||
                        (previousRssi != null && abs(reading.rssiDbm - previousRssi) >= 8)
                    ) {
                        lastLogMs = nowWall
                        lastLoggedRssi = reading.rssiDbm
                        AppLog.i(
                            "MainViewModel",
                            "Live reading ssid=${reading.ssid} rssi=${reading.rssiDbm} room=${roomName.ifBlank { "none" }} autoMarkArmed=$autoMarkArmed samples=${_uiState.value.liveSamples.size}"
                        )
                    }
                }
            }
            delay(LIVE_POLL_INTERVAL_MS)
        }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private fun surveyWithResolvedSelection(survey: Survey): Survey {
        val available = survey.availableSsids()
        val selected = survey.selectedSsid?.takeIf { it in available } ?: available.firstOrNull()
        return survey.copy(selectedSsid = selected)
    }

    private fun persistSurvey(survey: Survey) {
        viewModelScope.launch(Dispatchers.IO) {
            store.saveSurvey(survey)
        }
    }

    companion object {
        private const val SCAN_THROTTLE_PREFIX = "Android limits Wi-Fi scans"
        private const val LIVE_POLL_INTERVAL_MS = 1_000L
        private const val LIVE_SAMPLE_WINDOW = 60
        private const val LIVE_LOG_INTERVAL_MS = 5_000L
        private const val AUTO_WEAK_THRESHOLD_DBM = -70
        private const val AUTO_REARM_RISE_DBM = -65
        private const val AUTO_WEAK_HOLD_MS = 3_000L
        private const val AUTO_REARM_MS = 30_000L
    }
}
