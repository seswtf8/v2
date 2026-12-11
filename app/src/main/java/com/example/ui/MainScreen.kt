package com.example.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.model.FovMode
import com.example.model.TouchActionTelemetry
import com.example.model.format1
import com.example.overlay.AimSettingsSection
import com.example.overlay.DetectionSettingsSection
import com.example.overlay.FireSettingsSection
import com.example.overlay.ProfilesSettingsSection
import com.example.ui.theme.AmberAccent
import com.example.ui.theme.CrimsonDanger
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.TacticalBg
import com.example.ui.theme.TacticalCardBorder
import com.example.ui.theme.TacticalSurface
import com.example.ui.theme.TacticalSurfaceVariant
import com.example.ui.theme.TextSecondary
import kotlin.math.max

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    snackbarHostState: SnackbarHostState,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onLaunchOverlayFlow: () -> Unit,
    onPickTemplateImage: () -> Unit,
    onPickOnnxModel: () -> Unit,
    onImportProfileJson: () -> Unit,
    onExportProfileJson: () -> Unit
) {
    val cfg by viewModel.configFlow.collectAsStateWithLifecycle()
    val perms by viewModel.permissions.collectAsStateWithLifecycle()
    val armed by viewModel.armedFlow.collectAsStateWithLifecycle()
    val touchEnabled by viewModel.touchEnabledFlow.collectAsStateWithLifecycle()
    val serviceRunning by viewModel.serviceRunningFlow.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetryFlow.collectAsStateWithLifecycle()
    val profiles by viewModel.profilesFlow.collectAsStateWithLifecycle()
    val logs by viewModel.logsFlow.collectAsStateWithLifecycle()
    val calRunning by viewModel.calibrationRunning.collectAsStateWithLifecycle()
    val calBitmap by viewModel.calibrationBitmap.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var selectedNav by remember { mutableIntStateOf(0) }

    Scaffold(
        containerColor = TacticalBg,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            color = Color.White
                        )
                        Text(
                            text = if (serviceRunning) "OVERLAY ACTIVE • FPS ${telemetry.fps.format1()}" else "NATIVE CV HUD • READY",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (serviceRunning) EmeraldSuccess else CyanAccent
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = TacticalSurface)
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = TacticalSurface,
                modifier = Modifier.navigationBarsPadding()
            ) {
                NavigationBarItem(
                    selected = selectedNav == 0,
                    onClick = { selectedNav = 0 },
                    icon = { Icon(Icons.Filled.RocketLaunch, contentDescription = "Launch Setup") },
                    label = { Text("Setup") }
                )
                NavigationBarItem(
                    selected = selectedNav == 1,
                    onClick = { selectedNav = 1 },
                    icon = { Icon(Icons.Filled.ScreenShare, contentDescription = "Calibration Arena") },
                    label = { Text("Arena") }
                )
                NavigationBarItem(
                    selected = selectedNav == 2,
                    onClick = { selectedNav = 2 },
                    icon = { Icon(Icons.Filled.Tune, contentDescription = "Engine Config") },
                    label = { Text("Settings") }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(TacticalBg, Color(0xFF0E1521), TacticalBg)
                    )
                )
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            when (selectedNav) {
                0 -> SetupTabContent(
                    cfg = cfg,
                    perms = perms,
                    serviceRunning = serviceRunning,
                    onTargetPkgChange = { pkg ->
                        viewModel.updateConfig { it.copy(targetPackage = pkg) }
                    },
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onLaunchOverlayFlow = onLaunchOverlayFlow,
                    onStopOverlay = { viewModel.stopOverlayService() },
                    modifier = Modifier.widthIn(max = 620.dp)
                )

                1 -> ArenaTabContent(
                    cfg = cfg,
                    armed = armed,
                    touchEnabled = touchEnabled,
                    calRunning = calRunning,
                    calBitmap = calBitmap,
                    telemetry = telemetry,
                    logs = logs,
                    onToggleCalibration = { viewModel.toggleCalibrationPreview() },
                    onToggleArm = { viewModel.repo.toggleArmed() },
                    onToggleTouch = { viewModel.repo.toggleTouchEnabled() },
                    onClearLogs = { viewModel.repo.clearLogs() },
                    modifier = Modifier.widthIn(max = 620.dp)
                )

                else -> SettingsTabContent(
                    viewModel = viewModel,
                    profiles = profiles,
                    onPickTemplateImage = onPickTemplateImage,
                    onPickOnnxModel = onPickOnnxModel,
                    onImportProfileJson = onImportProfileJson,
                    onExportProfileJson = onExportProfileJson,
                    onTestFire = {
                        if (cfg.fireButtonX > 0 && cfg.fireButtonY > 0) {
                            viewModel.dispatcher.dispatchTap(cfg.fireButtonX, cfg.fireButtonY, cfg.fireHoldMs)
                            Toast.makeText(
                                context,
                                "Test fire pulse @ ${cfg.fireButtonX},${cfg.fireButtonY}",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(
                                context,
                                "Set Fire X / Y or use Pick on Screen in overlay",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    modifier = Modifier.widthIn(max = 620.dp)
                )
            }
        }
    }
}

@Composable
private fun SetupTabContent(
    cfg: com.example.model.AssistConfig,
    perms: PermissionSnapshot,
    serviceRunning: Boolean,
    onTargetPkgChange: (String) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onLaunchOverlayFlow: () -> Unit,
    onStopOverlay: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            PermissionStatusCard(
                icon = Icons.Filled.Layers,
                title = "Display Over Other Apps",
                subtitle = if (perms.overlayGranted) {
                    "Granted — floating hamburger menu & debug HUD ready."
                } else {
                    "Required to draw the floating ☰ menu and FOV overlay over games."
                },
                granted = perms.overlayGranted,
                buttonLabel = if (perms.overlayGranted) "Granted" else "Grant Overlay",
                testTag = "grant_overlay_button",
                onAction = onRequestOverlayPermission
            )
        }

        item {
            PermissionStatusCard(
                icon = Icons.Filled.ScreenShare,
                title = "Screen Capture (MediaProjection)",
                subtitle = if (serviceRunning) {
                    "Active — VirtualDisplay streaming frames to OpenCV/ONNX."
                } else {
                    "System capture prompt opens automatically when you tap Launch."
                },
                granted = serviceRunning,
                buttonLabel = if (serviceRunning) "Streaming" else "Prompt on Start",
                testTag = "capture_status_button",
                onAction = onLaunchOverlayFlow
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            item {
                PermissionStatusCard(
                    icon = Icons.Filled.Notifications,
                    title = "Foreground Service Notification",
                    subtitle = if (perms.notificationsGranted) {
                        "Granted — persistent capture controls enabled."
                    } else {
                        "Recommended on Android 13+ to display active capture notification."
                    },
                    granted = perms.notificationsGranted,
                    buttonLabel = if (perms.notificationsGranted) "Granted" else "Allow Alerts",
                    testTag = "grant_notifications_button",
                    onAction = onRequestNotificationPermission
                )
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = TacticalSurface),
                border = androidx.compose.foundation.BorderStroke(1.dp, TacticalCardBorder),
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = CyanAccent,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Touch Output: Creator-Compliant Telemetry Mode",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White
                        )
                        Text(
                            text = "Computes throttled aim vectors, head offsets, and fire-lock pulses inside the HUD & Arena without requiring AccessibilityService.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = TacticalSurface),
                border = androidx.compose.foundation.BorderStroke(1.dp, TacticalCardBorder),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Target Game Package",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White
                        )
                        Text(
                            text = if (perms.targetPackageInstalled) "INSTALLED" else "NOT INSTALLED",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (perms.targetPackageInstalled) EmeraldSuccess else AmberAccent
                        )
                    }

                    OutlinedTextField(
                        value = cfg.targetPackage,
                        onValueChange = onTargetPkgChange,
                        label = { Text("Android Package Name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("target_package_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onLaunchOverlayFlow,
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .testTag("launch_overlay_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CyanAccent,
                                contentColor = Color(0xFF001C22)
                            )
                        ) {
                            Icon(Icons.Filled.RocketLaunch, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.launch_and_start),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }

                        if (serviceRunning) {
                            OutlinedButton(
                                onClick = onStopOverlay,
                                modifier = Modifier
                                    .height(52.dp)
                                    .testTag("stop_overlay_button")
                            ) {
                                Icon(Icons.Filled.Stop, contentDescription = "Stop", tint = CrimsonDanger)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    buttonLabel: String,
    testTag: String,
    onAction: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = TacticalSurface),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            if (granted) EmeraldSuccess.copy(alpha = 0.45f) else TacticalCardBorder
        ),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (granted) EmeraldSuccess else AmberAccent,
                modifier = Modifier.size(26.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
                    Icon(
                        imageVector = if (granted) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber,
                        contentDescription = null,
                        tint = if (granted) EmeraldSuccess else AmberAccent,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            }
            OutlinedButton(
                onClick = onAction,
                modifier = Modifier.testTag(testTag)
            ) {
                Text(buttonLabel, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun ArenaTabContent(
    cfg: com.example.model.AssistConfig,
    armed: Boolean,
    touchEnabled: Boolean,
    calRunning: Boolean,
    calBitmap: android.graphics.Bitmap?,
    telemetry: com.example.model.EngineTelemetry,
    logs: List<String>,
    onToggleCalibration: () -> Unit,
    onToggleArm: () -> Unit,
    onToggleTouch: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = TacticalSurface),
                border = androidx.compose.foundation.BorderStroke(1.dp, TacticalCardBorder),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("In-App Calibration Arena", style = MaterialTheme.typography.titleMedium, color = Color.White)
                            Text(
                                text = "FPS ${telemetry.fps.format1()} | Targets ${telemetry.targetCount} | ${if (telemetry.locked) "LOCKED" else "SCAN"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (telemetry.locked) CrimsonDanger else CyanAccent
                            )
                        }
                        Button(
                            onClick = onToggleCalibration,
                            modifier = Modifier.testTag("toggle_arena_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (calRunning) CrimsonDanger else CyanAccent,
                                contentColor = if (calRunning) Color.White else Color.Black
                            )
                        ) {
                            Text(if (calRunning) "Stop Test" else "Run Test")
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(720f / 420f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF0E141D))
                            .border(1.dp, TacticalCardBorder, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (calBitmap != null) {
                            Image(
                                bitmap = calBitmap.asImageBitmap(),
                                contentDescription = "Synthetic Calibration Frame",
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.fillMaxSize()
                            )
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val sw = max(1f, telemetry.screenW.toFloat())
                                val sh = max(1f, telemetry.screenH.toFloat())
                                val sx = size.width / sw
                                val sy = size.height / sh
                                val cx = telemetry.crosshairX * sx
                                val cy = telemetry.crosshairY * sy
                                val r = cfg.fovRadius * sx

                                val fovColor = if (telemetry.locked && armed) CrimsonDanger else CyanAccent
                                if (cfg.fovMode == FovMode.BOX) {
                                    drawRect(fovColor, Offset(cx - r, cy - r), Size(r * 2f, r * 2f), style = Stroke(2f))
                                } else {
                                    drawCircle(
                                        fovColor,
                                        radius = r,
                                        center = Offset(cx, cy),
                                        style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
                                    )
                                }

                                drawLine(CyanAccent, Offset(cx - 14f, cy), Offset(cx + 14f, cy), strokeWidth = 2f)
                                drawLine(CyanAccent, Offset(cx, cy - 14f), Offset(cx, cy + 14f), strokeWidth = 2f)

                                for (b in telemetry.boxes) {
                                    val c = if (b.isLocked) CrimsonDanger else EmeraldSuccess
                                    drawRect(
                                        color = c,
                                        topLeft = Offset(b.x1 * sx, b.y1 * sy),
                                        size = Size(max(2f, (b.x2 - b.x1) * sx), max(2f, (b.y2 - b.y1) * sy)),
                                        style = Stroke(if (b.isLocked) 3f else 2f)
                                    )
                                }

                                val action = telemetry.lastAction
                                if (action is TouchActionTelemetry.SwipeVector &&
                                    (System.currentTimeMillis() - action.timestampMs) <= 350L
                                ) {
                                    drawLine(
                                        AmberAccent,
                                        Offset(action.startX * sx, action.startY * sy),
                                        Offset(action.endX * sx, action.endY * sy),
                                        strokeWidth = 3.5f
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = "Tap 'Run Test' to test OpenCV Nametag & AimEngine live",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onToggleArm,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("arena_arm_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (armed) CrimsonDanger else EmeraldSuccess,
                                contentColor = if (armed) Color.White else Color.Black
                            )
                        ) {
                            Icon(if (armed) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (armed) "DISARM" else "ARM")
                        }
                        OutlinedButton(
                            onClick = onToggleTouch,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("arena_touch_button")
                        ) {
                            Icon(Icons.Filled.TouchApp, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (touchEnabled) "Pause Touch" else "Resume Touch")
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = TacticalSurface),
                border = androidx.compose.foundation.BorderStroke(1.dp, TacticalCardBorder),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Engine Telemetry Log", style = MaterialTheme.typography.titleMedium, color = Color.White)
                        OutlinedButton(onClick = onClearLogs) {
                            Text("Clear")
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF070A0F))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = if (logs.isEmpty()) "No log events yet." else logs.takeLast(14).joinToString("\n"),
                            style = MaterialTheme.typography.labelSmall,
                            color = EmeraldSuccess
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTabContent(
    viewModel: MainViewModel,
    profiles: List<String>,
    onPickTemplateImage: () -> Unit,
    onPickOnnxModel: () -> Unit,
    onImportProfileJson: () -> Unit,
    onExportProfileJson: () -> Unit,
    onTestFire: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cfg by viewModel.configFlow.collectAsStateWithLifecycle()
    var subTab by remember { mutableIntStateOf(0) }
    val subTabs = listOf("Detection", "Aim", "Fire", "Profiles")

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                subTabs.forEachIndexed { idx, title ->
                    val selected = subTab == idx
                    Button(
                        onClick = { subTab = idx },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selected) CyanAccent else TacticalSurfaceVariant,
                            contentColor = if (selected) Color.Black else Color.White
                        )
                    ) {
                        Text(title, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = TacticalSurface),
                border = androidx.compose.foundation.BorderStroke(1.dp, TacticalCardBorder),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (subTab) {
                        0 -> DetectionSettingsSection(
                            cfg = cfg,
                            onUpdate = { fn -> viewModel.updateConfig(fn) },
                            onPickTemplate = onPickTemplateImage,
                            onPickModel = onPickOnnxModel
                        )
                        1 -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Aimbot (Flick Snap)", style = MaterialTheme.typography.bodyLarge)
                                Switch(
                                    checked = cfg.aimbotEnabled,
                                    onCheckedChange = { v -> viewModel.updateConfig { it.copy(aimbotEnabled = v) } }
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Aimlock (Continuous Track)", style = MaterialTheme.typography.bodyLarge)
                                Switch(
                                    checked = cfg.aimlockEnabled,
                                    onCheckedChange = { v -> viewModel.updateConfig { it.copy(aimlockEnabled = v) } }
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Debug FOV/Boxes Overlay", style = MaterialTheme.typography.bodyLarge)
                                Switch(
                                    checked = cfg.showDebugOverlay,
                                    onCheckedChange = { v -> viewModel.updateConfig { it.copy(showDebugOverlay = v) } }
                                )
                            }
                            AimSettingsSection(
                                cfg = cfg,
                                onUpdate = { fn -> viewModel.updateConfig(fn) }
                            )
                        }
                        2 -> FireSettingsSection(
                            cfg = cfg,
                            onUpdate = { fn -> viewModel.updateConfig(fn) },
                            onPickOnScreen = null,
                            onTestFire = onTestFire
                        )
                        3 -> ProfilesSettingsSection(
                            profiles = profiles,
                            onSaveProfile = { name -> viewModel.repo.saveProfile(name) },
                            onLoadProfile = { name -> viewModel.repo.loadProfile(name) },
                            onDeleteProfile = { name -> viewModel.repo.deleteProfile(name) },
                            onImportJson = onImportProfileJson,
                            onExportJson = onExportProfileJson
                        )
                    }
                }
            }
        }
    }
}
