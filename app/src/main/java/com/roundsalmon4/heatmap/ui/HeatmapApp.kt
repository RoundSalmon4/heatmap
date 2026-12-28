@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.roundsalmon4.heatmap.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roundsalmon4.heatmap.MainTab
import com.roundsalmon4.heatmap.MainUiState
import com.roundsalmon4.heatmap.MainViewModel
import com.roundsalmon4.heatmap.PermissionPurpose
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.MIN_ROOM_SAMPLE_POINTS
import com.roundsalmon4.heatmap.model.RoomReportSummary
import com.roundsalmon4.heatmap.model.RoomSignalSummary
import com.roundsalmon4.heatmap.model.WeakSpot
import com.roundsalmon4.heatmap.model.buildRoomReport
import com.roundsalmon4.heatmap.model.hasBand
import com.roundsalmon4.heatmap.model.roomKey
import com.roundsalmon4.heatmap.model.signalQualityLabel
import com.roundsalmon4.heatmap.model.totalWeakSpotCount
import com.roundsalmon4.heatmap.model.weakSpotGroups
import com.roundsalmon4.heatmap.wifi.AndroidWifiScanner
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun HeatmapApp(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val logLines by viewModel.logLines.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showLogs by remember { mutableStateOf(false) }
    var showNewSurveyDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.onLocationPermissionGranted()
        } else {
            viewModel.onPermissionDenied()
        }
    }

    val requestLocationPermission: (PermissionPurpose) -> Unit = { purpose ->
        viewModel.preparePermission(purpose)
        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    val hasLocationPermission = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    LaunchedEffect(state.snackbarMessage) {
        val message = state.snackbarMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.consumeSnackbar()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Heatmap",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    val actionPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    if (state.hasSurvey) {
                        TextButton(
                            onClick = { showNewSurveyDialog = true },
                            contentPadding = actionPadding
                        ) {
                            Text("New")
                        }
                    }
                    TextButton(
                        onClick = { showLogs = true },
                        contentPadding = actionPadding
                    ) {
                        Text("Logs")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!state.hasSurvey) {
                StartScreen(
                    onStartRoomReport = viewModel::startRoomReportSurvey,
                    onStartLiveWalk = viewModel::startLiveWalkSurvey,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                TabRow(selectedTabIndex = state.selectedTab.ordinal) {
                    Tab(
                        selected = state.selectedTab == MainTab.RoomReport,
                        onClick = { viewModel.selectTab(MainTab.RoomReport) },
                        text = { Text("Room report") }
                    )
                    Tab(
                        selected = state.selectedTab == MainTab.LiveWalk,
                        onClick = { viewModel.selectTab(MainTab.LiveWalk) },
                        text = { Text("Live walk") }
                    )
                }
                when (state.selectedTab) {
                    MainTab.RoomReport -> RoomReportScreen(
                        state = state,
                        viewModel = viewModel,
                        hasLocationPermission = hasLocationPermission,
                        onRequestPermission = requestLocationPermission,
                        modifier = Modifier.fillMaxSize()
                    )
                    MainTab.LiveWalk -> LiveWalkScreen(
                        state = state,
                        viewModel = viewModel,
                        hasLocationPermission = hasLocationPermission,
                        onRequestPermission = requestLocationPermission,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }

    if (showLogs) {
        LogViewerDialog(
            lines = logLines,
            onDismiss = { showLogs = false }
        )
    }

    if (showNewSurveyDialog) {
        NewSurveyDialog(
            onDismiss = { showNewSurveyDialog = false },
            onRoomReport = {
                showNewSurveyDialog = false
                viewModel.startRoomReportSurvey()
            },
            onLiveWalk = {
                showNewSurveyDialog = false
                viewModel.startLiveWalkSurvey()
            }
        )
    }
}

@Composable
private fun StartScreen(
    onStartRoomReport: () -> Unit,
    onStartLiveWalk: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Text(
            text = "Wi-Fi signal survey",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "No floor plan or GPS needed. Pick how you want to check Wi-Fi around your home.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(18.dp))
        StartModeCard(
            title = "Room by room",
            description = "Stand in each room and take 2 or 3 readings. The report compares signal between rooms and highlights the weakest ones.",
            buttonLabel = "Start room by room",
            onClick = onStartRoomReport
        )
        Spacer(modifier = Modifier.height(12.dp))
        StartModeCard(
            title = "Live walk",
            description = "Connect to your Wi-Fi and walk slowly. Watch the live signal, and let the app mark weak spots below -70 dBm or mark them yourself.",
            buttonLabel = "Start live walk",
            onClick = onStartLiveWalk
        )
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "Location permission is needed to read Wi-Fi, but GPS is not used. A live reading can take a few seconds to appear after starting.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StartModeCard(
    title: String,
    description: String,
    buttonLabel: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))
            Button(onClick = onClick) {
                Text(buttonLabel)
            }
        }
    }
}

@Composable
private fun NewSurveyDialog(
    onDismiss: () -> Unit,
    onRoomReport: () -> Unit,
    onLiveWalk: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New survey") },
        text = {
            Column {
                Text(
                    text = "Room by room",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Take 2 or 3 readings in each room and compare room averages.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Live walk",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Walk with live signal and mark weak spots in each room.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Starting a new survey replaces the current rooms, readings and weak spots.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onRoomReport) {
                Text("Room by room")
            }
        },
        dismissButton = {
            TextButton(onClick = onLiveWalk) {
                Text("Live walk")
            }
        }
    )
}

@Composable
private fun RoomReportScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    hasLocationPermission: Boolean,
    onRequestPermission: (PermissionPurpose) -> Unit,
    modifier: Modifier = Modifier
) {
    val rooms = state.survey.rooms
    val report = buildRoomReport(rooms, state.survey.selectedSsid, state.effectiveBandFilter)
    val roomsByKey = rooms.associateBy { roomKey(it.name) }
    val totalWeakSpots = state.survey.totalWeakSpotCount()
    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = "Room-by-room report",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Signal is measured in dBm. Values closer to 0 are stronger, for example -50 dBm is strong and -80 dBm is weak.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Stand in a room, take 2 or 3 readings, then switch rooms. Use a different name for each room, such as Bedroom 1 and Bedroom 2.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (report.totalReadings == 0) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    tonalElevation = 2.dp
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "No room readings yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Type a room name in the panel below and tap Measure here. Take 2 or 3 readings in each room, moving a few steps between them.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (totalWeakSpots > 0) {
                                "You have $totalWeakSpots weak spots saved from a live walk. Open the Live walk tab to review them."
                            } else {
                                "You can also use the Live walk tab to monitor connected Wi-Fi while walking and mark weak spots."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                RoomReportSelectors(state = state, viewModel = viewModel)
                Spacer(modifier = Modifier.height(8.dp))
                RoomReportSummaryCard(
                    report = report,
                    selectedSsid = state.survey.selectedSsid,
                    bandLabel = state.effectiveBandFilter.label
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Rooms (weakest first)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(2.dp))
                for (room in report.rooms) {
                    RoomReportCard(
                        room = room,
                        weakSpots = roomsByKey[roomKey(room.roomName)]?.weakSpots.orEmpty(),
                        selectedSsid = state.survey.selectedSsid,
                        bandLabel = state.effectiveBandFilter.label
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        RoomReadingControls(
            state = state,
            viewModel = viewModel,
            hasLocationPermission = hasLocationPermission,
            onRequestPermission = onRequestPermission
        )
    }
}

@Composable
private fun RoomReportSelectors(state: MainUiState, viewModel: MainViewModel) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ControlLabel("Network")
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (state.availableSsids.isEmpty()) {
                Text(
                    text = "No networks yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for (ssid in state.availableSsids) {
                    FilterChip(
                        selected = ssid == state.survey.selectedSsid,
                        onClick = { viewModel.setSelectedSsid(ssid) },
                        label = {
                            Text(
                                text = ssid,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ControlLabel("Band")
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (filter in BandFilter.values()) {
                val selected = state.survey.bandFilter == filter
                val hasData = filter == BandFilter.All || state.survey.hasBand(filter)
                FilterChip(
                    selected = selected,
                    onClick = { viewModel.setBandFilter(filter) },
                    label = { Text(filter.label) },
                    enabled = hasData || selected
                )
            }
        }
    }
}

@Composable
private fun RoomReportSummaryCard(
    report: RoomReportSummary,
    selectedSsid: String?,
    bandLabel: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Summary",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                val roomCountLabel = if (report.rooms.size == 1) "1 room" else "${report.rooms.size} rooms"
                val readingCountLabel = if (report.totalReadings == 1) "1 reading" else "${report.totalReadings} readings"
                Text(
                    text = "$roomCountLabel, $readingCountLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val strongest = report.strongestRoom
            val weakest = report.weakestRoom
            val strongestAverage = strongest?.averageDbm
            val weakestAverage = weakest?.averageDbm
            val roomsWithData = report.rooms.filter { it.averageDbm != null }
            if (strongest == null || weakest == null || strongestAverage == null || weakestAverage == null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "No ${selectedSsid ?: "network"} readings for $bandLabel yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (roomsWithData.size == 1) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Only one room has ${selectedSsid ?: "network"} readings for $bandLabel: " +
                        "${strongest.roomName} at ${formatOneDecimal(strongestAverage)} dBm average " +
                        "(${signalQualityLabel(strongestAverage)}${matchingNote(strongest)}). " +
                        "Add readings in another room to compare.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = signalColor(strongestAverage)
                )
            } else {
                Spacer(modifier = Modifier.height(4.dp))
                val strongestText = formatOneDecimal(strongestAverage)
                val weakestText = formatOneDecimal(weakestAverage)
                if (strongestText == weakestText) {
                    Text(
                        text = "All ${roomsWithData.size} rooms with $bandLabel readings average about " +
                            "$strongestText dBm (${signalQualityLabel(strongestAverage)}).",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = signalColor(strongestAverage)
                    )
                } else {
                    Text(
                        text = "Strongest room: ${strongest.roomName} at $strongestText dBm average " +
                            "(${signalQualityLabel(strongestAverage)}${matchingNote(strongest)}).",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = signalColor(strongestAverage)
                    )
                    Text(
                        text = "Weakest room: ${weakest.roomName} at $weakestText dBm average " +
                            "(${signalQualityLabel(weakestAverage)}${matchingNote(weakest)}).",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = signalColor(weakestAverage)
                    )
                }
            }
            if (roomsWithData.size > 1) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Averages use only readings that saw the selected network and band.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = report.recommendation,
                style = MaterialTheme.typography.bodyMedium
            )
            if (report.underSampledRooms.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                val underSampledText = report.underSampledRooms.joinToString { room ->
                    "${room.roomName} (${room.readingCount}/$MIN_ROOM_SAMPLE_POINTS)"
                }
                Text(
                    text = "Add readings: $underSampledText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun RoomReportCard(
    room: RoomSignalSummary,
    weakSpots: List<WeakSpot>,
    selectedSsid: String?,
    bandLabel: String
) {
    val average = room.averageDbm
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .width(5.dp)
                        .height(38.dp)
                        .background(
                            color = signalColor(average),
                            shape = RoundedCornerShape(3.dp)
                        )
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = room.roomName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (room.readingCount == 1) "1 reading" else "${room.readingCount} readings",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    if (average != null) {
                        Text(
                            text = "${formatOneDecimal(average)} dBm avg",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = signalColor(average)
                        )
                        Text(
                            text = "${signalQualityLabel(average)} signal",
                            style = MaterialTheme.typography.labelSmall,
                            color = signalColor(average)
                        )
                    } else {
                        Text(
                            text = "No data",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            val low = room.weakestDbm
            val high = room.strongestDbm
            if (average != null && low != null && high != null) {
                Text(
                    text = "Range $low to $high dBm across ${room.matchedCount} of ${room.readingCount} readings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (room.rssiValues.isNotEmpty()) {
                    val shownValues = if (room.rssiValues.size > 8) room.rssiValues.take(8) else room.rssiValues
                    val suffix = if (room.rssiValues.size > 8) ", ..." else ""
                    Text(
                        text = "Readings: ${shownValues.joinToString(", ")}$suffix dBm",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Text(
                    text = "No ${selectedSsid ?: "network"} readings in this room for $bandLabel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (weakSpots.isNotEmpty()) {
                val worst = weakSpots.minOf { it.rssiDbm }
                Text(
                    text = "Live walk: ${weakSpots.size} weak ${if (weakSpots.size == 1) "spot" else "spots"}, worst $worst dBm.",
                    style = MaterialTheme.typography.bodySmall,
                    color = signalColorForInt(worst),
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            if (!room.hasEnoughReadings) {
                val remaining = MIN_ROOM_SAMPLE_POINTS - room.readingCount
                Text(
                    text = "Add $remaining more ${if (remaining == 1) "reading" else "readings"} for a reliable average.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun RoomReadingControls(
    state: MainUiState,
    viewModel: MainViewModel,
    hasLocationPermission: Boolean,
    onRequestPermission: (PermissionPurpose) -> Unit
) {
    val rooms = state.survey.rooms
    val roomNames = rooms.map { it.name }
    val draft = state.roomNameDraft.trim()
    val draftMatchesExisting = roomNames.any { it.equals(draft, ignoreCase = true) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
        tonalElevation = 4.dp,
        shadowElevation = 6.dp
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            OutlinedTextField(
                value = state.roomNameDraft,
                onValueChange = viewModel::setRoomNameDraft,
                label = { Text("Room name") },
                placeholder = { Text("For example Kitchen") },
                singleLine = true,
                enabled = !state.isScanning,
                modifier = Modifier.fillMaxWidth()
            )
            if (draft.isNotBlank() && draftMatchesExisting) {
                Text(
                    text = "Adding to existing room. Tap New room to start a different room.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            if (roomNames.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = !draftMatchesExisting,
                        onClick = { viewModel.setRoomNameDraft("") },
                        enabled = !state.isScanning,
                        label = { Text("New room") }
                    )
                    for (name in roomNames) {
                        val count = rooms.firstOrNull { it.name.equals(name, ignoreCase = true) }?.readings?.size ?: 0
                        FilterChip(
                            selected = draft.equals(name, ignoreCase = true),
                            onClick = { viewModel.setRoomNameDraft(name) },
                            enabled = !state.isScanning,
                            label = { Text("$name ($count)") }
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val coolingDown = state.scanCooldownSeconds > 0
                Button(
                    onClick = {
                        if (hasLocationPermission) {
                            viewModel.measureRoomReading()
                        } else {
                            onRequestPermission(PermissionPurpose.RoomReading)
                        }
                    },
                    enabled = draft.isNotBlank() && !state.isScanning && !coolingDown,
                    modifier = Modifier.weight(1f)
                ) {
                    if (state.isScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        when {
                            state.isScanning -> "Scanning..."
                            coolingDown -> "Wait ${state.scanCooldownSeconds}s"
                            else -> "Measure here"
                        }
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(
                    onClick = viewModel::removeLastReading,
                    enabled = rooms.any { it.readings.isNotEmpty() } && !state.isScanning
                ) {
                    Text("Remove last")
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = state.statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!hasLocationPermission) {
                Text(
                    text = "Location permission is needed to read Wi-Fi scans.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun LiveWalkScreen(
    state: MainUiState,
    viewModel: MainViewModel,
    hasLocationPermission: Boolean,
    onRequestPermission: (PermissionPurpose) -> Unit,
    modifier: Modifier = Modifier
) {
    val rooms = state.survey.rooms
    val roomNames = rooms.map { it.name }
    val draft = state.liveRoomDraft.trim()
    val draftMatchesExisting = roomNames.any { it.equals(draft, ignoreCase = true) }
    val groups = weakSpotGroups(rooms)
    val totalWeak = state.survey.totalWeakSpotCount()
    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = "Live walk",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Connect to the Wi-Fi you want to test and walk slowly. Readings use the connected network without triggering scans. Weak spots at -70 dBm for 3 seconds are marked automatically, or tap Mark weak spot yourself.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            LiveMeterCard(
                state = state,
                hasLocationPermission = hasLocationPermission,
                onRequestPermission = onRequestPermission
            )
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                tonalElevation = 2.dp
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "Current room",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    OutlinedTextField(
                        value = state.liveRoomDraft,
                        onValueChange = viewModel::setLiveRoomDraft,
                        label = { Text("Room name") },
                        placeholder = { Text("For example Kitchen") },
                        singleLine = true,
                        enabled = !state.isScanning,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (draft.isNotBlank() && draftMatchesExisting) {
                        Text(
                            text = "Marking weak spots in an existing room.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    if (draft.isBlank()) {
                        Text(
                            text = "Type or pick a room so weak spots are saved to the right room.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    if (roomNames.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = !draftMatchesExisting,
                                onClick = { viewModel.setLiveRoomDraft("") },
                                enabled = !state.isScanning,
                                label = { Text("New room") }
                            )
                            for (name in roomNames) {
                                val weakCount = rooms.firstOrNull {
                                    it.name.equals(name, ignoreCase = true)
                                }?.weakSpots?.size ?: 0
                                FilterChip(
                                    selected = draft.equals(name, ignoreCase = true),
                                    onClick = { viewModel.setLiveRoomDraft(name) },
                                    enabled = !state.isScanning,
                                    label = {
                                        Text(if (weakCount > 0) "$name ($weakCount weak)" else name)
                                    }
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Weak spots",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (totalWeak > 0) {
                    TextButton(
                        onClick = viewModel::removeLastWeakSpot,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("Remove last mark")
                    }
                }
                Text(
                    text = "$totalWeak marked",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            if (groups.isEmpty()) {
                Text(
                    text = "No weak spots marked yet. Walk with weak signal for 3 seconds, or tap Mark weak spot when you find one.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for (group in groups) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        shape = RoundedCornerShape(14.dp),
                        tonalElevation = 2.dp
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = group.roomName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "Worst ${group.worstRssiDbm} dBm",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = signalColorForInt(group.worstRssiDbm)
                                )
                            }
                            for (spot in group.spots) {
                                WeakSpotRow(spot)
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
        Spacer(modifier = Modifier.height(8.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            tonalElevation = 4.dp,
            shadowElevation = 6.dp
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                OutlinedTextField(
                    value = state.liveNoteDraft,
                    onValueChange = viewModel::setLiveNoteDraft,
                    label = { Text("Note for next weak spot (optional)") },
                    placeholder = { Text("For example far corner or behind TV") },
                    singleLine = true,
                    enabled = state.liveSessionActive,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val canMark = state.liveSessionActive &&
                        draft.isNotBlank() &&
                        state.liveRssiDbm != null &&
                        !state.isScanning
                    Button(
                        onClick = viewModel::markLiveWeakSpot,
                        enabled = canMark,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Mark weak spot")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (state.liveSessionActive) {
                        OutlinedButton(
                            onClick = viewModel::endLiveWalkSession,
                            enabled = !state.isScanning
                        ) {
                            Text("End walk")
                        }
                    } else {
                        Button(
                            onClick = viewModel::startLiveWalkSession,
                            enabled = !state.isScanning
                        ) {
                            Text("Start walk")
                        }
                    }
                }
                if (state.liveMarkMessage.isNotBlank()) {
                    Text(
                        text = state.liveMarkMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveMeterCard(
    state: MainUiState,
    hasLocationPermission: Boolean,
    onRequestPermission: (PermissionPurpose) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        tonalElevation = 3.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when {
                        state.liveRssiDbm != null -> state.liveSsid ?: "Connected Wi-Fi"
                        !state.liveSessionActive -> "Live walk stopped"
                        else -> "Waiting for Wi-Fi"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (state.liveRssiDbm != null && state.liveSessionActive) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(Color(0xFF2E7D32), RoundedCornerShape(50))
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Live",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF2E7D32),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            val rssi = state.liveRssiDbm
            if (rssi != null) {
                val color = signalColorForInt(rssi)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "$rssi",
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Bold,
                        color = color
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "dBm",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = color,
                        modifier = Modifier.padding(bottom = 5.dp)
                    )
                }
                val band = if (state.liveFrequencyMhz > 0) {
                    AndroidWifiScanner.bandForFrequency(state.liveFrequencyMhz).label
                } else {
                    ""
                }
                val quality = "${signalQualityLabel(rssi.toFloat())} signal"
                Text(
                    text = if (band.isNotBlank() && band != "Unknown") "$quality  -  $band" else quality,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = color
                )
                Spacer(modifier = Modifier.height(8.dp))
                LiveSparkline(
                    samples = state.liveSamples,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Closer to 0 dBm is stronger. Auto marks weak spots at -70 dBm for 3 seconds.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (!state.liveSessionActive) {
                Text(
                    text = "Start a live walk to see live signal and mark weak spots.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (state.liveUnavailableReason.isNotBlank()) {
                Text(
                    text = state.liveUnavailableReason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = "Reading the connected Wi-Fi signal...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (state.liveSessionActive && !hasLocationPermission) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onRequestPermission(PermissionPurpose.LiveWalk) }
                ) {
                    Text("Allow location")
                }
            }
        }
    }
}

@Composable
private fun LiveSparkline(samples: List<Int>, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 6.dp)
        ) {
            val width = size.width
            val height = size.height
            if (width <= 0f || height <= 0f) return@Canvas
            val thresholdY = height * 0.6f
            drawLine(
                color = Color(0xFFC62828).copy(alpha = 0.35f),
                start = Offset(0f, thresholdY),
                end = Offset(width, thresholdY),
                strokeWidth = 1.dp.toPx()
            )
            if (samples.size < 2) return@Canvas
            val path = Path()
            samples.forEachIndexed { index, dbm ->
                val x = index.toFloat() * width / (samples.size - 1).toFloat()
                val clamped = dbm.coerceIn(-90, -40)
                val y = height - ((clamped + 90).toFloat() / 50f) * height
                if (index == 0) {
                    path.moveTo(x, y)
                } else {
                    path.lineTo(x, y)
                }
            }
            drawPath(
                path = path,
                color = Color(0xFF1565C0),
                style = Stroke(
                    width = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
    }
}

@Composable
private fun WeakSpotRow(spot: WeakSpot) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${spot.rssiDbm} dBm",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = signalColorForInt(spot.rssiDbm)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = signalQualityLabel(spot.rssiDbm.toFloat()),
                    style = MaterialTheme.typography.bodySmall,
                    color = signalColorForInt(spot.rssiDbm)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (spot.automatic) "Auto" else "Manual",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (spot.automatic) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            }
            if (spot.note.isNotBlank()) {
                Text(
                    text = "Note: ${spot.note}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = spot.ssid,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = formatSpotTime(spot.timestampMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

@Composable
private fun ControlLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.width(58.dp)
    )
}

private fun matchingNote(room: RoomSignalSummary): String =
    if (room.matchedCount in 1 until MIN_ROOM_SAMPLE_POINTS) {
        val readingWord = if (room.matchedCount == 1) "reading" else "readings"
        ", ${room.matchedCount} matching $readingWord"
    } else {
        ""
    }

private fun signalColor(averageDbm: Float?): Color = when {
    averageDbm == null -> Color(0xFF607D8B)
    averageDbm >= -60f -> Color(0xFF2E7D32)
    averageDbm >= -70f -> Color(0xFFEF6C00)
    else -> Color(0xFFC62828)
}

private fun signalColorForInt(rssiDbm: Int): Color = signalColor(rssiDbm.toFloat())

private fun formatOneDecimal(value: Float): String =
    ((value * 10f).roundToInt() / 10f).toString()

private fun formatSpotTime(timestampMs: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestampMs))
