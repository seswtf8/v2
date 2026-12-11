package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.example.ui.MainScreen
import com.example.ui.MainViewModel
import com.example.ui.theme.TacticalVisionTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            TacticalVisionTheme(darkTheme = true) {
                val snackbarHostState = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()

                val overlaySettingsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) {
                    viewModel.refreshPermissions()
                }

                val notificationPermLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) {
                    viewModel.refreshPermissions()
                }

                val mediaProjectionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    val data = result.data
                    if (result.resultCode == Activity.RESULT_OK && data != null) {
                        viewModel.startOverlayAndLaunchGame(
                            resultCode = result.resultCode,
                            resultData = data,
                            onGameNotInstalled = {
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        getString(R.string.game_not_installed)
                                    )
                                }
                            }
                        )
                    } else {
                        scope.launch {
                            snackbarHostState.showSnackbar("Screen capture permission declined.")
                        }
                    }
                }

                val templatePickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickVisualMedia()
                ) { uri ->
                    if (uri != null) {
                        viewModel.importTemplate(uri)
                        scope.launch {
                            snackbarHostState.showSnackbar("Template image imported.")
                        }
                    }
                }

                val onnxPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        viewModel.importOnnxModel(uri)
                        scope.launch {
                            snackbarHostState.showSnackbar("ONNX model imported.")
                        }
                    }
                }

                val importProfileLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        viewModel.importProfile(uri)
                        scope.launch {
                            snackbarHostState.showSnackbar("Profile loaded.")
                        }
                    }
                }

                val exportProfileLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/json")
                ) { uri ->
                    if (uri != null) {
                        viewModel.exportProfile(uri)
                        scope.launch {
                            snackbarHostState.showSnackbar("Profile exported.")
                        }
                    }
                }

                val requestOverlayAction = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    overlaySettingsLauncher.launch(intent)
                }

                MainScreen(
                    viewModel = viewModel,
                    snackbarHostState = snackbarHostState,
                    onRequestOverlayPermission = requestOverlayAction,
                    onRequestNotificationPermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onLaunchOverlayFlow = {
                        if (!Settings.canDrawOverlays(this@MainActivity)) {
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    getString(R.string.overlay_permission_required)
                                )
                            }
                            requestOverlayAction()
                        } else {
                            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
                        }
                    },
                    onPickTemplateImage = {
                        templatePickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onPickOnnxModel = {
                        onnxPickerLauncher.launch(arrayOf("*/*"))
                    },
                    onImportProfileJson = {
                        importProfileLauncher.launch(arrayOf("application/json", "*/*"))
                    },
                    onExportProfileJson = {
                        exportProfileLauncher.launch("codm_profile.json")
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPermissions()
    }
}
