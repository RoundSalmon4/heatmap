@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.roundsalmon4.heatmap.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roundsalmon4.heatmap.AppTab
import com.roundsalmon4.heatmap.CalibrationStep
import com.roundsalmon4.heatmap.CalibrationWizardState
import com.roundsalmon4.heatmap.GpsCountdownState
import com.roundsalmon4.heatmap.MainUiState
import com.roundsalmon4.heatmap.MainViewModel
import com.roundsalmon4.heatmap.heatmap.HeatmapEngine
import com.roundsalmon4.heatmap.heatmap.HeatmapPalette
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.FloorData
import com.roundsalmon4.heatmap.model.NormalizedPoint
import com.roundsalmon4.heatmap.model.PlanObjectType
import com.roundsalmon4.heatmap.model.activeFloor
import com.roundsalmon4.heatmap.model.hasBand
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeatmapApp(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val logLines by viewModel.logLines.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showLogs by remember { mutableStateOf(false) }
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
            viewModel.measureAtPending()
        } else {
            viewModel.onPermissionDenied()
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importFloorPlan(uri)
    }

    val gpsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.startGpsAssist()
        } else {
            viewModel.onGpsPermissionDenied()
        }
    }

    val onGpsClick: () -> Unit = {
        if (state.gpsEnabled) {
            viewModel.stopGpsAssist()
        } else {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                viewModel.startGpsAssist()
            } else {
                gpsPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        }
    }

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
                    TextButton(
                        onClick = viewModel::startBlankPlan,
                        contentPadding = actionPadding
                    ) {
                        Text("New")
                    }
                    TextButton(
                        onClick = {
                            importLauncher.launch(arrayOf("image/*", "application/pdf"))
                        },
                        contentPadding = actionPadding
                    ) {
                        Text("Import")
                    }
                    TextButton(
                        onClick = viewModel::loadDemo,
                        contentPadding = actionPadding
                    ) {
                        Text("Demo")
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
            TabRow(selectedTabIndex = if (state.selectedTab == AppTab.Heatmap) 0 else 1) {
                Tab(
                    selected = state.selectedTab == AppTab.Heatmap,
                    onClick = { viewModel.selectTab(AppTab.Heatmap) },
                    text = { Text("Heatmap") }
                )
                Tab(
                    selected = state.selectedTab == AppTab.Survey,
                    onClick = { viewModel.selectTab(AppTab.Survey) },
                    text = { Text("Survey") }
                )
            }
            Box(modifier = Modifier.fillMaxSize()) {
                MapCanvas(
                    floorPlan = state.floorPlanImage,
                    heatmap = state.heatmapImage,
                    survey = state.survey,
                    pendingPoint = state.pendingPoint,
                    tab = state.selectedTab,
                    isBusy = state.isBusy,
                    wallDrawingEnabled = state.selectedTab == AppTab.Survey && state.wallDrawingEnabled,
                    objectTool = if (state.selectedTab == AppTab.Survey) state.objectTool else null,
                    selectedObjectId = if (state.selectedTab == AppTab.Survey) state.selectedObjectId else null,
                    gpsEnabled = state.selectedTab == AppTab.Survey && state.gpsEnabled,
                    gpsFix = state.gpsFix,
                    gpsTrail = state.gpsTrail,
                    calibrationTarget = if (state.selectedTab == AppTab.Survey) state.calibrationWizard?.targetPoint else null,
                    calibrationPoints = if (state.selectedTab == AppTab.Survey) {
                        state.calibrationWizard?.references?.map { NormalizedPoint(it.planX, it.planY) } ?: emptyList()
                    } else {
                        emptyList()
                    },
                    onTap = viewModel::onMapTap,
                    onWallStrokeFinished = viewModel::addWallStroke,
                    onObjectMoved = viewModel::moveObject,
                    modifier = Modifier.fillMaxSize()
                )

                if (state.heatmapBuilding) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                    )
                }

                SurveyBadge(
                    state = state,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                )

                if (state.selectedTab == AppTab.Survey) {
                    val countdown = state.gpsCountdown
                    if (countdown != null) {
                        GpsCountdownCard(
                            countdown = countdown,
                            onCancel = { viewModel.cancelGpsPlacementCountdown() },
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 74.dp, start = 12.dp, end = 12.dp)
                        )
                    }
                }

                if (state.calibrationWizard != null) {
                    CalibrationWizardPanel(
                        state = state,
                        viewModel = viewModel,
                        onGpsClick = onGpsClick,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                    )
                } else {
                    ControlsPanel(
                        state = state,
                        viewModel = viewModel,
                        onMeasureClick = {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.ACCESS_FINE_LOCATION
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                viewModel.measureAtPending()
                            } else {
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            }
                        },
                        onGpsClick = onGpsClick,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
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
}

@Composable
private fun SurveyBadge(state: MainUiState, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text = state.survey.name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val activeFloor = state.survey.activeFloor()
            Text(
                text = "${activeFloor.name}: ${activeFloor.points.size} points",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun GpsCountdownCard(
    countdown: GpsCountdownState,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Stand still",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Text(
                text = countdown.remainingSeconds.toString(),
                style = MaterialTheme.typography.displayMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Text(
                text = countdown.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                textAlign = TextAlign.Center
            )
            TextButton(onClick = onCancel) {
                Text("Cancel")
            }
        }
    }
}

@Composable
private fun CalibrationWizardPanel(
    state: MainUiState,
    viewModel: MainViewModel,
    onGpsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val wizard = state.calibrationWizard ?: return
    Surface(
        modifier = modifier.padding(8.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
        tonalElevation = 4.dp,
        shadowElevation = 6.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "GPS calibration wizard",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (wizard.step != CalibrationStep.Complete) {
                    TextButton(onClick = viewModel::closeCalibrationWizard) {
                        Text("Cancel")
                    }
                }
            }
            when (wizard.step) {
                CalibrationStep.Intro -> CalibrationIntroContent(state, viewModel, onGpsClick)
                CalibrationStep.PickPoint -> CalibrationPickPointContent(wizard)
                CalibrationStep.Capturing -> CalibrationCapturingContent(wizard)
                CalibrationStep.PointCaptured -> CalibrationPointCapturedContent(wizard, viewModel)
                CalibrationStep.Complete -> CalibrationCompleteContent(wizard, viewModel)
            }
        }
    }
}

@Composable
private fun CalibrationIntroContent(
    state: MainUiState,
    viewModel: MainViewModel,
    onGpsClick: () -> Unit
) {
    val wizard = state.calibrationWizard ?: return
    Text(
        text = "I will help GPS line up with this floor plan. You will stand at 2 or more known spots, tap the same spot on the plan, and hold still while I collect GPS. This fixes GPS offset, rotation, and size for this floor.",
        style = MaterialTheme.typography.bodyMedium
    )
    Spacer(modifier = Modifier.height(6.dp))
    when {
        !state.gpsEnabled -> {
            Text(
                text = "Step 1: turn on GPS. Tap the button below, allow location access, and wait for the blue dot or accuracy readout.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Button(onClick = onGpsClick) {
                Text("Turn on GPS")
            }
        }
        state.gpsFix == null -> {
            Text(
                text = "Waiting for a GPS location. Stand near a window or outside until a blue dot appears on the plan.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        else -> {
            val existing = state.survey.activeFloor().calibration
            if (existing != null) {
                Text(
                    text = "This floor already has a saved calibration. Continuing will replace it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
            }
            Text(
                text = "GPS is ready. Next, I will ask you to pick two or more spots on the plan.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Button(onClick = viewModel::calibrationStart) {
                Text("Start calibration")
            }
        }
    }
    if (wizard.message.isNotBlank() &&
        wizard.message != "I will help GPS line up with this floor plan."
    ) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = wizard.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
    if (!state.gpsEnabled && state.gpsStatus.isNotBlank()) {
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = state.gpsStatus,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun CalibrationPickPointContent(wizard: CalibrationWizardState) {
    Text(
        text = wizard.message,
        style = MaterialTheme.typography.bodyMedium
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
        text = "Saved points: ${wizard.references.size}. Use the map above, zoom with two fingers if needed, then tap the exact spot where you are standing.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun CalibrationCapturingContent(wizard: CalibrationWizardState) {
    Text(
        text = wizard.message,
        style = MaterialTheme.typography.bodyMedium
    )
    Text(
        text = wizard.captureRemainingSeconds.toString(),
        style = MaterialTheme.typography.displayMedium,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
    Text(
        text = "Stay standing on the spot you tapped on the plan. Hold still until the countdown reaches zero.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun CalibrationPointCapturedContent(
    wizard: CalibrationWizardState,
    viewModel: MainViewModel
) {
    Text(
        text = wizard.message,
        style = MaterialTheme.typography.bodyMedium
    )
    Spacer(modifier = Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedButton(
            onClick = viewModel::calibrationAddAnotherPoint,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text("Add another point")
        }
        Button(
            onClick = viewModel::calibrationFinish,
            enabled = wizard.references.size >= 2,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text("Finish calibration")
        }
    }
    Spacer(modifier = Modifier.height(6.dp))
    Text(
        text = if (wizard.references.size < 2) {
            "I need at least 2 points. Add another point a few meters away from point 1."
        } else {
            "Two points correct shift, rotation, and size. More points help average out GPS noise."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun CalibrationCompleteContent(
    wizard: CalibrationWizardState,
    viewModel: MainViewModel
) {
    Text(
        text = wizard.message,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
        text = wizard.resultSummary,
        style = MaterialTheme.typography.bodyMedium
    )
    Spacer(modifier = Modifier.height(10.dp))
    Button(onClick = viewModel::closeCalibrationWizard) {
        Text("Done")
    }
}

@Composable
private fun ControlsPanel(
    state: MainUiState,
    viewModel: MainViewModel,
    onMeasureClick: () -> Unit,
    onGpsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.padding(8.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
        tonalElevation = 4.dp,
        shadowElevation = 6.dp
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            FloorSwitcher(state = state, viewModel = viewModel)
            Spacer(modifier = Modifier.height(4.dp))
            if (state.selectedTab == AppTab.Heatmap) {
                HeatmapControls(state = state, viewModel = viewModel)
            } else {
                SurveyControls(
                    state = state,
                    viewModel = viewModel,
                    onMeasureClick = onMeasureClick,
                    onGpsClick = onGpsClick
                )
            }
        }
    }
}

@Composable
private fun FloorSwitcher(state: MainUiState, viewModel: MainViewModel) {
    val activeFloorId = state.survey.activeFloor().id
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (floor in state.survey.floors) {
            FilterChip(
                selected = floor.id == activeFloorId,
                onClick = { viewModel.selectFloor(floor.id) },
                enabled = !state.isBusy,
                label = {
                    Text(
                        text = "${floor.name} (${floor.points.size})",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
        TextButton(
            onClick = viewModel::addFloor,
            enabled = !state.isBusy,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text("+ Floor")
        }
    }
}

@Composable
private fun HeatmapControls(state: MainUiState, viewModel: MainViewModel) {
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

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ControlLabel("Radius")
        Slider(
            value = state.radiusFraction,
            onValueChange = viewModel::setRadiusFraction,
            onValueChangeFinished = viewModel::commitRadius,
            valueRange = MainViewModel.MIN_RADIUS..MainViewModel.MAX_RADIUS,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 6.dp)
        )
        Text(
            text = "${(state.radiusFraction * 100f).roundToInt()}%",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(38.dp),
            textAlign = TextAlign.End
        )
    }

    val ssid = state.survey.selectedSsid
    val sampleCount = HeatmapEngine.samplesFor(
        state.survey,
        ssid,
        state.effectiveBandFilter
    ).size
    if (ssid == null || sampleCount == 0) {
        Text(
            text = "No heatmap data for this selection. Capture points in Survey, load Demo, or change the band filter.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp)
        )
    } else {
        LegendBar(sampleCount = sampleCount)
    }
}

@Composable
private fun SurveyControls(
    state: MainUiState,
    viewModel: MainViewModel,
    onMeasureClick: () -> Unit,
    onGpsClick: () -> Unit
) {
    val activeFloor = state.survey.activeFloor()
    val isCustomPlan = activeFloor.floorPlan?.isCustom == true
    if (isCustomPlan) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = !state.wallDrawingEnabled && state.objectTool == null,
                onClick = viewModel::setPointMode,
                enabled = !state.isBusy,
                label = { Text("Place points") }
            )
            FilterChip(
                selected = state.wallDrawingEnabled,
                onClick = { viewModel.setWallDrawing(true) },
                enabled = !state.isBusy,
                label = { Text("Draw walls") }
            )
            for (type in PlanObjectType.values()) {
                FilterChip(
                    selected = state.objectTool == type,
                    onClick = { viewModel.setObjectTool(type) },
                    enabled = !state.isBusy,
                    label = { Text(type.label) }
                )
            }
        }
        if (state.objectTool != null) {
            Spacer(modifier = Modifier.height(4.dp))
            ObjectControls(state = state, viewModel = viewModel, activeFloor = activeFloor)
        }
        Spacer(modifier = Modifier.height(4.dp))
        GpsControls(state = state, viewModel = viewModel, onGpsClick = onGpsClick)
        Spacer(modifier = Modifier.height(6.dp))
    }
    Text(
        text = state.statusMessage,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis
    )
    if (isCustomPlan && state.wallDrawingEnabled) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Drag on the sheet to sketch walls. ${activeFloor.wallStrokes.size} strokes on ${activeFloor.name}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = viewModel::undoLastWallStroke,
                enabled = activeFloor.wallStrokes.isNotEmpty() && !state.isBusy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Undo wall")
            }
            TextButton(
                onClick = viewModel::clearWallStrokes,
                enabled = activeFloor.wallStrokes.isNotEmpty() && !state.isBusy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Clear walls")
            }
        }
    } else {
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onMeasureClick,
                enabled = state.pendingPoint != null && !state.isBusy,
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
                Text(if (state.isScanning) "Scanning..." else "Measure here")
            }
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
                onClick = viewModel::removeLastPoint,
                enabled = activeFloor.points.isNotEmpty() && !state.isBusy
            ) {
                Text("Remove last")
            }
        }
        Text(
            text = "Tap the plan to place the orange marker. Double-tap the plan to reset zoom. Real captures need Wi-Fi on, Location on, and location permission.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun ObjectControls(
    state: MainUiState,
    viewModel: MainViewModel,
    activeFloor: FloorData
) {
    val selected = activeFloor.objects.firstOrNull { it.id == state.selectedObjectId }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (selected != null) {
                "${selected.type.label} selected on ${activeFloor.name}. Drag it to move, or use Smaller and Larger."
            } else {
                "Tap the plan to place a ${state.objectTool?.label ?: "object"}. Tap or drag an existing object to select and move it."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (selected != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.resizeSelectedObject(0.8f) },
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("Smaller")
                }
                OutlinedButton(
                    onClick = { viewModel.resizeSelectedObject(1.25f) },
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("Larger")
                }
                OutlinedButton(
                    onClick = viewModel::removeSelectedObject,
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("Remove")
                }
            }
        }
    }
}

@Composable
private fun GpsControls(
    state: MainUiState,
    viewModel: MainViewModel,
    onGpsClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onGpsClick,
                enabled = !state.isBusy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(if (state.gpsEnabled) "Stop GPS" else "Use GPS")
            }
            if (state.gpsEnabled) {
                OutlinedButton(
                    onClick = viewModel::reanchorGps,
                    enabled = state.gpsFix != null && !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("Re-anchor")
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            val fix = state.gpsFix
            val netAccuracy = state.gpsNetworkAccuracy
            val floorCalibrated = state.survey.activeFloor().calibration != null
            Column(horizontalAlignment = Alignment.End) {
                if (state.gpsEnabled && fix != null) {
                    Text(
                        text = "GPS +/-${fix.accuracyMeters.roundToInt()} m",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.gpsEnabled && netAccuracy != null) {
                    Text(
                        text = "Net +/-${netAccuracy.roundToInt()} m",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (floorCalibrated) {
                    Text(
                        text = "Floor calibrated",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
        if (!state.wallDrawingEnabled && state.objectTool == null) {
            val countdown = state.gpsCountdown
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (state.gpsEnabled) {
                    Button(
                        onClick = viewModel::startGpsPlacementCountdown,
                        enabled = state.gpsFix != null && !state.isBusy && countdown == null,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            if (countdown != null) {
                                "Stand still ${countdown.remainingSeconds}s"
                            } else {
                                "Place point with GPS"
                            }
                        )
                    }
                }
                OutlinedButton(
                    onClick = viewModel::openCalibrationWizard,
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        if (state.survey.activeFloor().calibration != null) {
                            "Recalibrate GPS"
                        } else {
                            "Calibrate GPS"
                        }
                    )
                }
            }
        }
        if (state.gpsStatus.isNotBlank()) {
            Text(
                text = state.gpsStatus,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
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

@Composable
private fun LegendBar(sampleCount: Int) {
    val colors = HeatmapPalette.legendArgb().map { Color(it) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${HeatmapPalette.minDbm.roundToInt()} dBm",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(58.dp)
            )
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .height(12.dp)
                    .padding(horizontal = 4.dp)
            ) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(colors = colors),
                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
                )
            }
            Text(
                text = "${HeatmapPalette.maxDbm.roundToInt()} dBm",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(58.dp),
                textAlign = TextAlign.End
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Weak",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF1E88E5)
            )
            Text(
                text = "$sampleCount plotted samples",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Strong",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFC62828)
            )
        }
    }
}
