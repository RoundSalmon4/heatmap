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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.roundsalmon4.heatmap.MainUiState
import com.roundsalmon4.heatmap.MainViewModel
import com.roundsalmon4.heatmap.PlanScaleStep
import com.roundsalmon4.heatmap.heatmap.HeatmapEngine
import com.roundsalmon4.heatmap.heatmap.HeatmapPalette
import com.roundsalmon4.heatmap.model.BandFilter
import com.roundsalmon4.heatmap.model.FloorData
import com.roundsalmon4.heatmap.model.FloorPlan
import com.roundsalmon4.heatmap.model.METERS_TO_FEET
import com.roundsalmon4.heatmap.model.NormalizedPoint
import com.roundsalmon4.heatmap.model.MIN_ROOM_SAMPLE_POINTS
import com.roundsalmon4.heatmap.model.PlanObjectType
import com.roundsalmon4.heatmap.model.activeFloor
import com.roundsalmon4.heatmap.model.areaSquareFeet
import com.roundsalmon4.heatmap.model.distanceMeters
import com.roundsalmon4.heatmap.model.displayName
import com.roundsalmon4.heatmap.model.gridSquareFeet
import com.roundsalmon4.heatmap.model.hasBand
import com.roundsalmon4.heatmap.model.planHeightMeters
import com.roundsalmon4.heatmap.model.pointCount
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
                    radiusFraction = state.radiusFraction,
                    scalePointA = if (state.selectedTab == AppTab.Survey) state.planScale?.firstPoint else null,
                    scalePointB = if (state.selectedTab == AppTab.Survey) state.planScale?.secondPoint else null,
                    showPlacementCrosshair = state.selectedTab == AppTab.Survey &&
                        !state.wallDrawingEnabled &&
                        state.objectTool == null &&
                        state.planScale == null,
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

                if (state.selectedTab == AppTab.Survey && state.planScale != null) {
                    ScalePlanPanel(
                        state = state,
                        viewModel = viewModel,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                    )
                    val scaleState = state.planScale
                    val activeFloor = state.survey.activeFloor()
                    val plan = activeFloor.floorPlan
                    val first = scaleState?.firstPoint
                    val second = scaleState?.secondPoint
                    if (scaleState?.step == PlanScaleStep.EnterDistance &&
                        plan != null &&
                        first != null &&
                        second != null
                    ) {
                        PlanScaleDistanceDialog(
                            plan = plan,
                            firstPoint = first,
                            secondPoint = second,
                            verifyOnly = scaleState.verifyOnly,
                            onDismiss = viewModel::cancelPlanScale,
                            onSave = { meters -> viewModel.applyPlanScale(meters) }
                        )
                    }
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
private fun ScalePlanPanel(
    state: MainUiState,
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val scaleState = state.planScale ?: return
    val activeFloor = state.survey.activeFloor()
    val plan = activeFloor.floorPlan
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
                    text = if (scaleState.verifyOnly) "Check scale" else "Scale floor plan",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = viewModel::cancelPlanScale) {
                    Text("Cancel")
                }
            }
            Text(
                text = when (scaleState.step) {
                    PlanScaleStep.PickFirst -> if (scaleState.verifyOnly) {
                        "Tap both ends of a different known distance, such as another wall. The plan will not change."
                    } else {
                        "Tap the first end of a known distance on the plan. A long wall or hallway gives the best result."
                    }
                    PlanScaleStep.PickSecond -> "Tap the other end of the same distance."
                    PlanScaleStep.EnterDistance -> "Enter the real distance between the two points."
                },
                style = MaterialTheme.typography.bodyMedium
            )
            if (plan != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Current plan size: ${formatOneDecimal(plan.widthMeters * METERS_TO_FEET)} x ${formatOneDecimal(plan.planHeightMeters() * METERS_TO_FEET)} ft",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (scaleState.step != PlanScaleStep.EnterDistance) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "You can zoom and pan the plan while picking points.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun PlanScaleDistanceDialog(
    plan: FloorPlan,
    firstPoint: NormalizedPoint,
    secondPoint: NormalizedPoint,
    verifyOnly: Boolean,
    onDismiss: () -> Unit,
    onSave: (Float) -> Boolean
) {
    var text by remember { mutableStateOf("") }
    var useFeet by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    val currentDistanceMeters = plan.distanceMeters(firstPoint, secondPoint)
    val pointsTooClose = currentDistanceMeters < 0.25f
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (verifyOnly) "Check distance" else "Known distance") },
        text = {
            Column {
                Text(
                    text = if (verifyOnly) {
                        "Enter the real distance for this second line. The plan is not changed, and the app reports how far off the current scale is."
                    } else {
                        "Enter the real-world distance between the two points you tapped. A longer wall or hallway gives a better result."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = useFeet,
                        onClick = {
                            useFeet = true
                            error = null
                        },
                        label = { Text("Feet") }
                    )
                    FilterChip(
                        selected = !useFeet,
                        onClick = {
                            useFeet = false
                            error = null
                        },
                        label = { Text("Meters") }
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text(if (useFeet) "Real distance in feet" else "Real distance in meters") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "The current scale treats this line as ${formatOneDecimal(currentDistanceMeters)} m (${formatOneDecimal(currentDistanceMeters * METERS_TO_FEET)} ft).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (pointsTooClose) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "These points are too close together. Cancel and tap two points farther apart.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                error?.let { message ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !pointsTooClose,
                onClick = {
                    val value = text.trim().toFloatOrNull()
                    if (value == null || !value.isFinite() || value <= 0f) {
                        error = "Enter a number greater than 0."
                    } else {
                        val meters = if (useFeet) value / METERS_TO_FEET else value
                        if (!onSave(meters)) {
                            error = "Could not apply that scale. Check the value and the points."
                        }
                    }
                }
            ) {
                Text(if (verifyOnly) "Check" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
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
    var showGridScaleDialog by remember { mutableStateOf(false) }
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
            FilterChip(
                selected = state.objectTool == PlanObjectType.Room,
                onClick = { viewModel.setObjectTool(PlanObjectType.Room) },
                enabled = !state.isBusy,
                label = { Text("Room") }
            )
        }
        if (state.objectTool != null) {
            Spacer(modifier = Modifier.height(4.dp))
            ObjectControls(state = state, viewModel = viewModel, activeFloor = activeFloor)
        }
        Spacer(modifier = Modifier.height(4.dp))
        GpsControls(state = state, viewModel = viewModel, onGpsClick = onGpsClick)
        Spacer(modifier = Modifier.height(6.dp))
    }
    val planInfo = activeFloor.floorPlan
    if (planInfo != null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isCustomPlan) {
                    "Grid square: ${formatOneDecimal(planInfo.gridSquareFeet())} sq ft"
                } else {
                    "Plan: ${formatOneDecimal(planInfo.widthMeters * METERS_TO_FEET)} x ${formatOneDecimal(planInfo.planHeightMeters() * METERS_TO_FEET)} ft"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (isCustomPlan) {
                TextButton(
                    onClick = { showGridScaleDialog = true },
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("Set grid size")
                }
            }
            TextButton(
                onClick = viewModel::startPlanScale,
                enabled = !state.isBusy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text("Scale plan")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = viewModel::startScaleCheck,
                enabled = !state.isBusy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text("Check scale with another distance")
            }
        }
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
    val planForDialog = activeFloor.floorPlan
    if (showGridScaleDialog && isCustomPlan && planForDialog != null) {
        GridScaleDialog(
            currentSquareFeet = planForDialog.gridSquareFeet(),
            onDismiss = { showGridScaleDialog = false },
            onSave = { squareFeet ->
                viewModel.setGridSquareFeet(squareFeet)
                showGridScaleDialog = false
            }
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
    var showRenameDialog by remember { mutableStateOf(false) }
    var showSizeDialog by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (selected != null) {
                val area = activeFloor.floorPlan?.let { selected.areaSquareFeet(it).roundToInt() }
                val areaText = if (area != null) " (about $area sq ft)" else ""
                "${selected.displayName()} selected on ${activeFloor.name}$areaText. Drag to move, or use Smaller, Larger, Rename, or Remove."
            } else {
                "Tap the plan to place a room. Tap or drag an existing room to select and move it."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (selected != null) {
            val roomPointCount = selected.pointCount(activeFloor.points)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (roomPointCount < MIN_ROOM_SAMPLE_POINTS) {
                    "Points in this room: $roomPointCount. Add ${MIN_ROOM_SAMPLE_POINTS - roomPointCount} more for better coverage."
                } else {
                    "Points in this room: $roomPointCount."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (roomPointCount < MIN_ROOM_SAMPLE_POINTS) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OutlinedButton(
                    onClick = { showSizeDialog = true },
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("Size")
                }
                OutlinedButton(
                    onClick = { viewModel.resizeSelectedObject(0.8f) },
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("Smaller")
                }
                OutlinedButton(
                    onClick = { viewModel.resizeSelectedObject(1.25f) },
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("Larger")
                }
                OutlinedButton(
                    onClick = { showRenameDialog = true },
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("Rename")
                }
                OutlinedButton(
                    onClick = viewModel::removeSelectedObject,
                    enabled = !state.isBusy,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("Remove")
                }
            }
        }
    }
    if (showRenameDialog && selected != null) {
        RoomNameDialog(
            currentName = selected.name,
            onDismiss = { showRenameDialog = false },
            onSave = { name ->
                viewModel.renameObject(selected.id, name)
                showRenameDialog = false
            }
        )
    }
    val plan = activeFloor.floorPlan
    if (showSizeDialog && selected != null && plan != null) {
        RoomSizeDialog(
            plan = plan,
            currentWidthMeters = selected.width * plan.widthMeters,
            currentHeightMeters = selected.height * plan.planHeightMeters(),
            onDismiss = { showSizeDialog = false },
            onSave = { widthMeters, heightMeters ->
                val saved = viewModel.setRoomSize(selected.id, widthMeters, heightMeters)
                if (saved) showSizeDialog = false
                saved
            }
        )
    }
}

private fun convertSizeText(text: String, factor: Float): String {
    val value = text.trim().toFloatOrNull() ?: return text
    return formatOneDecimal(value * factor)
}

@Composable
private fun RoomSizeDialog(
    plan: FloorPlan,
    currentWidthMeters: Float,
    currentHeightMeters: Float,
    onDismiss: () -> Unit,
    onSave: (Float, Float) -> Boolean
) {
    var widthText by remember(currentWidthMeters) {
        mutableStateOf(formatOneDecimal(currentWidthMeters * METERS_TO_FEET))
    }
    var heightText by remember(currentHeightMeters) {
        mutableStateOf(formatOneDecimal(currentHeightMeters * METERS_TO_FEET))
    }
    var useFeet by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Room size") },
        text = {
            Column {
                Text(
                    text = "Enter the room's inside width and length from your measurement. The room is resized around its center.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = useFeet,
                        onClick = {
                            if (!useFeet) {
                                widthText = convertSizeText(widthText, METERS_TO_FEET)
                                heightText = convertSizeText(heightText, METERS_TO_FEET)
                            }
                            useFeet = true
                            error = null
                        },
                        label = { Text("Feet") }
                    )
                    FilterChip(
                        selected = !useFeet,
                        onClick = {
                            if (useFeet) {
                                widthText = convertSizeText(widthText, 1f / METERS_TO_FEET)
                                heightText = convertSizeText(heightText, 1f / METERS_TO_FEET)
                            }
                            useFeet = false
                            error = null
                        },
                        label = { Text("Meters") }
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = widthText,
                    onValueChange = {
                        widthText = it
                        error = null
                    },
                    label = { Text(if (useFeet) "Width in feet" else "Width in meters") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = heightText,
                    onValueChange = {
                        heightText = it
                        error = null
                    },
                    label = { Text(if (useFeet) "Length in feet" else "Length in meters") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let { message ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val width = widthText.trim().toFloatOrNull()
                    val height = heightText.trim().toFloatOrNull()
                    if (width == null || height == null || !width.isFinite() || !height.isFinite() ||
                        width <= 0f || height <= 0f
                    ) {
                        error = "Enter both sizes as numbers greater than 0."
                    } else {
                        val divisor = if (useFeet) METERS_TO_FEET else 1f
                        val widthMeters = width / divisor
                        val heightMeters = height / divisor
                        if (widthMeters > plan.widthMeters || heightMeters > plan.planHeightMeters()) {
                            error = "That is larger than the whole plan. Check the sizes or scale the plan first."
                        } else if (!onSave(widthMeters, heightMeters)) {
                            error = "Could not set that size."
                        }
                    }
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun GridScaleDialog(
    currentSquareFeet: Float,
    onDismiss: () -> Unit,
    onSave: (Float) -> Unit
) {
    var text by remember(currentSquareFeet) { mutableStateOf(formatOneDecimal(currentSquareFeet)) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Grid square size") },
        text = {
            Column {
                Text(
                    text = "Enter how many square feet one small grid square represents. Dark lines mark every 5 squares. Changing this rescales the whole plan and room sizes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (preset in listOf(1f, 4f, 9f, 16f)) {
                        FilterChip(
                            selected = text.toFloatOrNull() == preset,
                            onClick = {
                                text = preset.roundToInt().toString()
                                error = null
                            },
                            label = { Text("${preset.roundToInt()} sq ft") }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text("Square feet per grid square") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let { message ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val value = text.trim().toFloatOrNull()
                    if (value == null || !value.isFinite() || value <= 0f) {
                        error = "Enter a number greater than 0."
                    } else {
                        onSave(value)
                    }
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun RoomNameDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var text by remember(currentName) { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Name this room") },
        text = {
            Column {
                Text(
                    text = "Give the room a short name such as Kitchen, Bedroom, or Office. Leave it blank to show Room.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { value ->
                        if (value.length <= 40) text = value
                    },
                    label = { Text("Room name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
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
            }
        }
        if (state.gpsEnabled) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "GPS is a rough guide only. Tap the plan to place points.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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

private fun formatOneDecimal(value: Float): String =
    ((value * 10f).roundToInt() / 10f).toString()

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
