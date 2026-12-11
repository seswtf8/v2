package com.example.overlay

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.MainActivity
import com.example.data.ConfigRepository
import com.example.engine.TouchDispatcher
import com.example.model.AssistConfig
import com.example.model.DetMode
import com.example.model.FovMode
import com.example.model.HsvTriple
import com.example.model.format1
import com.example.model.format2
import com.example.ui.theme.AmberAccent
import com.example.ui.theme.CrimsonDanger
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.TacticalBg
import com.example.ui.theme.TacticalCardBorder
import com.example.ui.theme.TacticalSurface
import com.example.ui.theme.TacticalSurfaceVariant
import com.example.ui.theme.TacticalVisionTheme
import com.example.ui.theme.TextSecondary
import java.io.File
import kotlin.math.roundToInt

@Composable
fun FloatingHamburgerBubble(
    repo: ConfigRepository,
    onDragDelta: (dx: Float, dy: Float) -> Unit,
    onTogglePanel: () -> Unit
) {
    val armed by repo.armed.collectAsStateWithLifecycle()
    val telemetry by repo.telemetry.collectAsStateWithLifecycle()

    TacticalVisionTheme(darkTheme = true) {
        val ringColor = when {
            telemetry.locked && armed -> CrimsonDanger
            armed -> CyanAccent
            else -> TacticalCardBorder
        }
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(TacticalSurface.copy(alpha = 0.88f))
                .border(2.dp, ringColor, CircleShape)
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onTogglePanel() })
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDragDelta(dragAmount.x, dragAmount.y)
                    }
                }
                .testTag("floating_hamburger_button"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Filled.Menu,
                contentDescription = "Open Tactical HUD Menu",
                tint = if (armed) CyanAccent else Color.White,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Composable
fun FloatingControlPanel(
    repo: ConfigRepository,
    dispatcher: TouchDispatcher,
    onCollapse: () -> Unit,
    onPickFirePoint: () -> Unit,
    onStopService: () -> Unit
) {
    val cfg by repo.configFlow.collectAsStateWithLifecycle()
    val armed by repo.armed.collectAsStateWithLifecycle()
    val touchEnabled by repo.touchEnabled.collectAsStateWithLifecycle()
    val telemetry by repo.telemetry.collectAsStateWithLifecycle()
    val profiles by repo.profilesFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var selectedTab by remember { mutableIntStateOf(0) }
    val tabTitles = listOf("Detection", "Aim", "Fire", "Profiles")

    TacticalVisionTheme(darkTheme = true) {
        Surface(
            modifier = Modifier
                .width(356.dp)
                .heightIn(max = 520.dp),
            shape = RoundedCornerShape(18.dp),
            color = TacticalBg.copy(alpha = 0.93f),
            tonalElevation = 8.dp,
            border = androidx.compose.foundation.BorderStroke(1.dp, TacticalCardBorder)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                // Header + Live Telemetry Badge
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "TACTICAL HUD",
                            style = MaterialTheme.typography.titleMedium,
                            color = CyanAccent
                        )
                        Text(
                            text = "FPS ${telemetry.fps.format1()} | TGT ${telemetry.targetCount} | ${if (telemetry.locked) "LOCKED" else "SCAN"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (telemetry.locked) CrimsonDanger else TextSecondary
                        )
                    }
                    IconButton(
                        onClick = onStopService,
                        modifier = Modifier.testTag("overlay_stop_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PowerSettingsNew,
                            contentDescription = "Stop Overlay Service",
                            tint = CrimsonDanger
                        )
                    }
                    IconButton(
                        onClick = onCollapse,
                        modifier = Modifier.testTag("overlay_collapse_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Collapse Panel",
                            tint = Color.White
                        )
                    }
                }

                // Quick Actions: ARM & Pause Touch
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { repo.toggleArmed() },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("overlay_arm_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (armed) CrimsonDanger else EmeraldSuccess,
                            contentColor = if (armed) Color.White else Color.Black
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(
                            imageVector = if (armed) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (armed) "DISARM" else "ARM",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    Button(
                        onClick = { repo.toggleTouchEnabled() },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("overlay_touch_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (touchEnabled) AmberAccent else TacticalSurfaceVariant,
                            contentColor = if (touchEnabled) Color.Black else Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.TouchApp,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (touchEnabled) "PAUSE TOUCH" else "RESUME TOUCH",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Quick Mode Switches
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    CompactToggle("Aimbot", cfg.aimbotEnabled) { v ->
                        repo.update { it.copy(aimbotEnabled = v) }
                    }
                    CompactToggle("Aimlock", cfg.aimlockEnabled) { v ->
                        repo.update { it.copy(aimlockEnabled = v) }
                    }
                    CompactToggle("Auto-Fire", cfg.fireEnabled) { v ->
                        repo.update { it.copy(fireEnabled = v) }
                    }
                    CompactToggle("Debug HUD", cfg.showDebugOverlay) { v ->
                        repo.update { it.copy(showDebugOverlay = v) }
                    }
                }

                Spacer(Modifier.height(6.dp))

                TabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = TacticalSurface,
                    contentColor = CyanAccent
                ) {
                    tabTitles.forEachIndexed { idx, title ->
                        Tab(
                            selected = selectedTab == idx,
                            onClick = { selectedTab = idx },
                            text = {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                        )
                    }
                }

                HorizontalDivider(color = TacticalCardBorder)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when (selectedTab) {
                        0 -> DetectionSettingsSection(
                            cfg = cfg,
                            onUpdate = { fn -> repo.update(fn) },
                            onOpenAppPicker = {
                                val intent = Intent(context, MainActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                }
                                context.startActivity(intent)
                                onCollapse()
                            }
                        )
                        1 -> AimSettingsSection(
                            cfg = cfg,
                            onUpdate = { fn -> repo.update(fn) }
                        )
                        2 -> FireSettingsSection(
                            cfg = cfg,
                            onUpdate = { fn -> repo.update(fn) },
                            onPickOnScreen = onPickFirePoint,
                            onTestFire = {
                                if (cfg.fireButtonX > 0 && cfg.fireButtonY > 0) {
                                    dispatcher.dispatchTap(cfg.fireButtonX, cfg.fireButtonY, cfg.fireHoldMs)
                                    Toast.makeText(
                                        context,
                                        "Test fire pulse @ ${cfg.fireButtonX},${cfg.fireButtonY}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    Toast.makeText(
                                        context,
                                        "Pick fire coordinates first",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        )
                        3 -> ProfilesSettingsSection(
                            profiles = profiles,
                            onSaveProfile = { name ->
                                repo.saveProfile(name).onFailure {
                                    Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onLoadProfile = { name ->
                                repo.loadProfile(name).onSuccess {
                                    Toast.makeText(context, "Loaded $name", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onDeleteProfile = { name -> repo.deleteProfile(name) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun FirePointPickerOverlay(
    onPointPicked: (x: Int, y: Int) -> Unit,
    onCancel: () -> Unit
) {
    TacticalVisionTheme(darkTheme = true) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.42f))
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        onPointPicked(offset.x.roundToInt(), offset.y.roundToInt())
                    }
                }
                .testTag("fire_picker_overlay"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .background(TacticalSurface.copy(alpha = 0.92f), RoundedCornerShape(16.dp))
                    .border(1.dp, CyanAccent, RoundedCornerShape(16.dp))
                    .padding(20.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.MyLocation,
                    contentDescription = null,
                    tint = AmberAccent,
                    modifier = Modifier.size(36.dp)
                )
                Text(
                    text = "Tap directly on your Fire Button",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White
                )
                Text(
                    text = "Screen coordinates will be saved automatically",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
                OutlinedButton(onClick = onCancel) {
                    Text("Cancel")
                }
            }
        }
    }
}

@Composable
private fun CompactToggle(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (checked) CyanAccent else TextSecondary
        )
    }
}

@Composable
fun DetectionSettingsSection(
    cfg: AssistConfig,
    onUpdate: ((AssistConfig) -> AssistConfig) -> Unit,
    onPickTemplate: (() -> Unit)? = null,
    onPickModel: (() -> Unit)? = null,
    onOpenAppPicker: (() -> Unit)? = null
) {
    Text("Detection Mode", style = MaterialTheme.typography.labelMedium, color = CyanAccent)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        DetMode.entries.forEach { mode ->
            FilterChip(
                selected = cfg.detMode == mode,
                onClick = { onUpdate { it.copy(detMode = mode) } },
                label = { Text(mode.wireName, style = MaterialTheme.typography.labelSmall) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = CyanAccent.copy(alpha = 0.22f),
                    selectedLabelColor = CyanAccent
                ),
                modifier = Modifier.weight(1f)
            )
        }
    }

    SliderParamRow(
        label = "Detect Scale",
        value = cfg.detectScale,
        range = 0.15f..1.0f,
        valueText = cfg.detectScale.format2(),
        onChange = { v -> onUpdate { it.copy(detectScale = v) } }
    )
    SliderParamRow(
        label = "Target FPS",
        value = cfg.targetFps.toFloat(),
        range = 5f..60f,
        valueText = "${cfg.targetFps}",
        onChange = { v -> onUpdate { it.copy(targetFps = v.roundToInt()) } }
    )
    SliderParamRow(
        label = "Min Area",
        value = cfg.minArea.toFloat(),
        range = 10f..5000f,
        valueText = "${cfg.minArea}",
        onChange = { v -> onUpdate { it.copy(minArea = v.roundToInt()) } }
    )
    SliderParamRow(
        label = "Max Area",
        value = cfg.maxArea.toFloat(),
        range = 500f..250000f,
        valueText = "${cfg.maxArea}",
        onChange = { v -> onUpdate { it.copy(maxArea = v.roundToInt()) } }
    )
    SliderParamRow(
        label = "Max Box H Ratio",
        value = cfg.maxBoxHRatio,
        range = 0.05f..0.80f,
        valueText = cfg.maxBoxHRatio.format2(),
        onChange = { v -> onUpdate { it.copy(maxBoxHRatio = v) } }
    )

    // HSV Ranges
    HsvFieldRow("HSV1 Low (H,S,V)", cfg.hsvLow1) { h -> onUpdate { it.copy(hsvLow1 = h) } }
    HsvFieldRow("HSV1 High (H,S,V)", cfg.hsvHigh1) { h -> onUpdate { it.copy(hsvHigh1 = h) } }
    HsvFieldRow("HSV2 Low (H,S,V)", cfg.hsvLow2) { h -> onUpdate { it.copy(hsvLow2 = h) } }
    HsvFieldRow("HSV2 High (H,S,V)", cfg.hsvHigh2) { h -> onUpdate { it.copy(hsvHigh2 = h) } }

    // Template & ONNX Model controls
    val tplLabel = if (cfg.templatePath.isBlank()) "None selected" else File(cfg.templatePath).name
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Template Image", style = MaterialTheme.typography.labelMedium)
            Text(tplLabel, style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(onClick = { onPickTemplate?.invoke() ?: onOpenAppPicker?.invoke() }) {
            Text(if (onPickTemplate != null) "Pick Image" else "Select in App")
        }
    }

    SliderParamRow(
        label = "Template Thresh",
        value = cfg.templateThresh,
        range = 0.30f..0.95f,
        valueText = cfg.templateThresh.format2(),
        onChange = { v -> onUpdate { it.copy(templateThresh = v) } }
    )

    val modelLabel = if (cfg.yoloModel.isBlank()) "None selected (.onnx)" else File(cfg.yoloModel).name
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("ONNX Model", style = MaterialTheme.typography.labelMedium)
            Text(modelLabel, style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(onClick = { onPickModel?.invoke() ?: onOpenAppPicker?.invoke() }) {
            Text(if (onPickModel != null) "Pick .onnx" else "Select in App")
        }
    }

    SliderParamRow(
        label = "YOLO Confidence",
        value = cfg.yoloConf,
        range = 0.10f..0.90f,
        valueText = cfg.yoloConf.format2(),
        onChange = { v -> onUpdate { it.copy(yoloConf = v) } }
    )
}

@Composable
fun AimSettingsSection(
    cfg: AssistConfig,
    onUpdate: ((AssistConfig) -> AssistConfig) -> Unit
) {
    Text("FOV Mode", style = MaterialTheme.typography.labelMedium, color = CyanAccent)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FovMode.entries.forEach { mode ->
            FilterChip(
                selected = cfg.fovMode == mode,
                onClick = { onUpdate { it.copy(fovMode = mode) } },
                label = { Text(mode.label) }
            )
        }
    }

    SliderParamRow("FOV Radius", cfg.fovRadius.toFloat(), 60f..1400f, "${cfg.fovRadius}px") { v ->
        onUpdate { it.copy(fovRadius = v.roundToInt()) }
    }
    SliderParamRow("Sensitivity X", cfg.sensX, 0.2f..3.0f, cfg.sensX.format2()) { v ->
        onUpdate { it.copy(sensX = v) }
    }
    SliderParamRow("Sensitivity Y", cfg.sensY, 0.2f..3.0f, cfg.sensY.format2()) { v ->
        onUpdate { it.copy(sensY = v) }
    }
    SliderParamRow("Smoothing (Lock)", cfg.smooth, 0.05f..1.0f, cfg.smooth.format2()) { v ->
        onUpdate { it.copy(smooth = v) }
    }
    SliderParamRow("Max Step", cfg.maxStep.toFloat(), 20f..800f, "${cfg.maxStep}px") { v ->
        onUpdate { it.copy(maxStep = v.roundToInt()) }
    }
    SliderParamRow("Head Offset", cfg.headOffset, -1.0f..1.0f, cfg.headOffset.format2()) { v ->
        onUpdate { it.copy(headOffset = v) }
    }
    SliderParamRow("Deadzone", cfg.deadzone.toFloat(), 0f..60f, "${cfg.deadzone}px") { v ->
        onUpdate { it.copy(deadzone = v.roundToInt()) }
    }
    SliderParamRow("Bot Cooldown", cfg.botCooldownMs.toFloat(), 30f..1000f, "${cfg.botCooldownMs}ms") { v ->
        onUpdate { it.copy(botCooldownMs = v.roundToInt()) }
    }
    SliderParamRow("Aim Drag Duration", cfg.aimDurationMs.toFloat(), 10f..400f, "${cfg.aimDurationMs}ms") { v ->
        onUpdate { it.copy(aimDurationMs = v.roundToInt()) }
    }
    SliderParamRow("Crosshair Offset X", cfg.crosshairOffX.toFloat(), -400f..400f, "${cfg.crosshairOffX}px") { v ->
        onUpdate { it.copy(crosshairOffX = v.roundToInt()) }
    }
    SliderParamRow("Crosshair Offset Y", cfg.crosshairOffY.toFloat(), -400f..400f, "${cfg.crosshairOffY}px") { v ->
        onUpdate { it.copy(crosshairOffY = v.roundToInt()) }
    }
}

@Composable
fun FireSettingsSection(
    cfg: AssistConfig,
    onUpdate: ((AssistConfig) -> AssistConfig) -> Unit,
    onPickOnScreen: (() -> Unit)?,
    onTestFire: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("Auto-Fire Enabled", style = MaterialTheme.typography.bodyLarge)
        Switch(
            checked = cfg.fireEnabled,
            onCheckedChange = { v -> onUpdate { it.copy(fireEnabled = v) } }
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IntFieldBox(
            label = "Fire X",
            value = cfg.fireButtonX,
            modifier = Modifier.weight(1f),
            onValueChange = { x -> onUpdate { it.copy(fireButtonX = x.coerceAtLeast(0)) } }
        )
        IntFieldBox(
            label = "Fire Y",
            value = cfg.fireButtonY,
            modifier = Modifier.weight(1f),
            onValueChange = { y -> onUpdate { it.copy(fireButtonY = y.coerceAtLeast(0)) } }
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (onPickOnScreen != null) {
            Button(
                onClick = onPickOnScreen,
                modifier = Modifier
                    .weight(1f)
                    .testTag("pick_on_screen_button"),
                colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = Color.Black)
            ) {
                Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Pick on Screen", maxLines = 1)
            }
        }
        OutlinedButton(
            onClick = onTestFire,
            modifier = Modifier
                .weight(1f)
                .testTag("test_fire_button")
        ) {
            Text("Test Fire Tap", maxLines = 1)
        }
    }

    SliderParamRow("Fire After Lock", cfg.fireAfterMs.toFloat(), 0f..1000f, "${cfg.fireAfterMs}ms") { v ->
        onUpdate { it.copy(fireAfterMs = v.roundToInt()) }
    }
    SliderParamRow("Fire Hold", cfg.fireHoldMs.toFloat(), 20f..500f, "${cfg.fireHoldMs}ms") { v ->
        onUpdate { it.copy(fireHoldMs = v.roundToInt()) }
    }
}

@Composable
fun ProfilesSettingsSection(
    profiles: List<String>,
    onSaveProfile: (String) -> Unit,
    onLoadProfile: (String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onImportJson: (() -> Unit)? = null,
    onExportJson: (() -> Unit)? = null
) {
    var profileName by remember { mutableStateOf("codm_default") }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = profileName,
            onValueChange = { profileName = it },
            label = { Text("Profile Name") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        Button(
            onClick = { onSaveProfile(profileName) },
            modifier = Modifier.testTag("save_profile_button")
        ) {
            Text("Save")
        }
    }

    if (onImportJson != null && onExportJson != null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(onClick = onImportJson, modifier = Modifier.weight(1f)) {
                Text("Import JSON")
            }
            OutlinedButton(onClick = onExportJson, modifier = Modifier.weight(1f)) {
                Text("Export JSON")
            }
        }
    }

    if (profiles.isEmpty()) {
        Text(
            text = "No saved profiles yet. Save your current config above.",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary
        )
    } else {
        profiles.forEach { name ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(TacticalSurfaceVariant)
                    .clickable { onLoadProfile(name) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "$name.json",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { onDeleteProfile(name) }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete $name", tint = CrimsonDanger)
                }
            }
        }
    }
}

@Composable
private fun SliderParamRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = CyanAccent)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range
        )
    }
}

@Composable
private fun HsvFieldRow(
    label: String,
    hsv: HsvTriple,
    onCommit: (HsvTriple) -> Unit
) {
    var text by remember(hsv) { mutableStateOf(hsv.formatted()) }
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            text = raw
            val parts = raw.split(",").mapNotNull { it.trim().toIntOrNull() }
            if (parts.size == 3) {
                onCommit(HsvTriple.parse(raw, hsv))
            }
        },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun IntFieldBox(
    label: String,
    value: Int,
    modifier: Modifier = Modifier,
    onValueChange: (Int) -> Unit
) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { raw ->
            text = raw.filter { it.isDigit() }
            text.toIntOrNull()?.let(onValueChange)
        },
        label = { Text(label) },
        singleLine = true,
        modifier = modifier
    )
}
