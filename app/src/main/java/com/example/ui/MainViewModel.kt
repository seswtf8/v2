package com.example.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.TacticalVisionApp
import com.example.data.ConfigRepository
import com.example.engine.AimEngine
import com.example.engine.TouchDispatcher
import com.example.model.AssistConfig
import com.example.model.EngineTelemetry
import com.example.service.VisionOverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import kotlin.math.cos
import kotlin.math.sin

data class PermissionSnapshot(
    val overlayGranted: Boolean = false,
    val notificationsGranted: Boolean = true,
    val serviceRunning: Boolean = false,
    val targetPackageInstalled: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TacticalVisionApp
    val repo: ConfigRepository = app.configRepository
    val dispatcher: TouchDispatcher = app.touchDispatcher
    private val aimEngine: AimEngine = app.aimEngine

    val configFlow: StateFlow<AssistConfig> = repo.configFlow
    val profilesFlow: StateFlow<List<String>> = repo.profilesFlow
    val armedFlow: StateFlow<Boolean> = repo.armed
    val touchEnabledFlow: StateFlow<Boolean> = repo.touchEnabled
    val serviceRunningFlow: StateFlow<Boolean> = repo.serviceRunning
    val telemetryFlow: StateFlow<EngineTelemetry> = repo.telemetry
    val logsFlow: StateFlow<List<String>> = repo.logs

    private val _permissions = MutableStateFlow(PermissionSnapshot())
    val permissions: StateFlow<PermissionSnapshot> = _permissions.asStateFlow()

    private val _calibrationRunning = MutableStateFlow(false)
    val calibrationRunning: StateFlow<Boolean> = _calibrationRunning.asStateFlow()

    private val _calibrationBitmap = MutableStateFlow<Bitmap?>(null)
    val calibrationBitmap: StateFlow<Bitmap?> = _calibrationBitmap.asStateFlow()

    private var calibrationJob: Job? = null

    init {
        refreshPermissions()
    }

    fun refreshPermissions() {
        val ctx = getApplication<Application>()
        val overlayOk = Settings.canDrawOverlays(ctx)
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                ctx,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val pkg = repo.snapshot().targetPackage.trim()
        val installed = pkg.isNotEmpty() && ctx.packageManager.getLaunchIntentForPackage(pkg) != null

        _permissions.value = PermissionSnapshot(
            overlayGranted = overlayOk,
            notificationsGranted = notifOk,
            serviceRunning = repo.serviceRunning.value,
            targetPackageInstalled = installed
        )
    }

    fun updateConfig(transform: (AssistConfig) -> AssistConfig) {
        repo.update(transform)
        refreshPermissions()
    }

    fun startOverlayAndLaunchGame(
        resultCode: Int,
        resultData: Intent,
        onGameNotInstalled: () -> Unit
    ) {
        val ctx = getApplication<Application>()
        stopCalibrationPreview()
        VisionOverlayService.start(ctx, resultCode, resultData)
        refreshPermissions()

        val pkg = repo.snapshot().targetPackage.trim()
        val launchIntent = if (pkg.isNotEmpty()) {
            ctx.packageManager.getLaunchIntentForPackage(pkg)
        } else {
            null
        }

        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(launchIntent)
            repo.log("[launch] started $pkg")
        } else {
            repo.log("[launch] package '$pkg' not installed")
            onGameNotInstalled()
        }
    }

    fun stopOverlayService() {
        val ctx = getApplication<Application>()
        VisionOverlayService.stop(ctx)
        refreshPermissions()
    }

    fun importTemplate(uri: Uri) {
        repo.importTemplateUri(uri)
    }

    fun importOnnxModel(uri: Uri) {
        repo.importModelUri(uri)
    }

    fun importProfile(uri: Uri) {
        repo.importProfileFromUri(uri)
    }

    fun exportProfile(uri: Uri) {
        repo.exportProfileToUri(uri)
    }

    fun toggleCalibrationPreview() {
        if (_calibrationRunning.value) {
            stopCalibrationPreview()
        } else {
            startCalibrationPreview()
        }
    }

    fun startCalibrationPreview() {
        if (calibrationJob?.isActive == true) return
        _calibrationRunning.value = true
        repo.log("[arena] calibration vision loop started")

        calibrationJob = viewModelScope.launch(Dispatchers.Default) {
            val w = 720
            val h = 420
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val bgPaint = Paint().apply { color = android.graphics.Color.rgb(16, 22, 32) }
            val gridPaint = Paint().apply {
                color = android.graphics.Color.argb(38, 0, 229, 255)
                strokeWidth = 1f
            }
            val silhouettePaint = Paint().apply {
                color = android.graphics.Color.rgb(66, 78, 96)
                style = Paint.Style.FILL
            }
            val nametagPaint = Paint().apply {
                color = android.graphics.Color.rgb(235, 32, 38)
                style = Paint.Style.FILL
            }
            val headPaint = Paint().apply {
                color = android.graphics.Color.rgb(188, 200, 218)
                style = Paint.Style.FILL
            }

            val rgbaMat = Mat()
            val bgrMat = Mat()
            var phase = 0.0

            try {
                while (isActive && !repo.serviceRunning.value) {
                    val cfg = repo.snapshot()
                    val delayMs = (1000L / cfg.targetFps.coerceIn(5, 60)).coerceAtLeast(16L)

                    // Render synthetic tactical range frame with moving enemy nametags
                    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)
                    for (gx in 0 until w step 48) {
                        canvas.drawLine(gx.toFloat(), 0f, gx.toFloat(), h.toFloat(), gridPaint)
                    }
                    for (gy in 0 until h step 48) {
                        canvas.drawLine(0f, gy.toFloat(), w.toFloat(), gy.toFloat(), gridPaint)
                    }

                    val t1x = (w * 0.50 + sin(phase) * 145.0).toFloat()
                    val t1y = (h * 0.48 + cos(phase * 0.7) * 52.0).toFloat()
                    drawSyntheticTarget(canvas, t1x, t1y, silhouettePaint, headPaint, nametagPaint)

                    val t2x = (w * 0.28 + cos(phase * 0.6) * 80.0).toFloat()
                    val t2y = (h * 0.62 + sin(phase * 0.9) * 35.0).toFloat()
                    drawSyntheticTarget(canvas, t2x, t2y, silhouettePaint, headPaint, nametagPaint)

                    Utils.bitmapToMat(bmp, rgbaMat)
                    Imgproc.cvtColor(rgbaMat, bgrMat, Imgproc.COLOR_RGBA2BGR)
                    aimEngine.processFrame(bgrMat, w, h)

                    _calibrationBitmap.value = bmp.copy(Bitmap.Config.ARGB_8888, false)
                    phase += 0.07
                    delay(delayMs)
                }
            } finally {
                rgbaMat.release()
                bgrMat.release()
                _calibrationRunning.value = false
            }
        }
    }

    fun stopCalibrationPreview() {
        calibrationJob?.cancel()
        calibrationJob = null
        _calibrationRunning.value = false
    }

    private fun drawSyntheticTarget(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        bodyPaint: Paint,
        headPaint: Paint,
        tagPaint: Paint
    ) {
        // Enemy body silhouette + red nametag bar matching CODM HSV profile
        canvas.drawRoundRect(RectF(cx - 20f, cy - 10f, cx + 20f, cy + 56f), 8f, 8f, bodyPaint)
        canvas.drawCircle(cx, cy - 22f, 12f, headPaint)
        canvas.drawRoundRect(RectF(cx - 34f, cy - 52f, cx + 34f, cy - 38f), 4f, 4f, tagPaint)
    }

    override fun onCleared() {
        stopCalibrationPreview()
        super.onCleared()
    }
}
