package com.example.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.TacticalVisionApp
import com.example.data.ConfigRepository
import com.example.engine.AimEngine
import com.example.engine.TouchDispatcher
import com.example.overlay.DebugOverlayCanvas
import com.example.overlay.FirePointPickerOverlay
import com.example.overlay.FloatingControlPanel
import com.example.overlay.FloatingHamburgerBubble
import com.example.overlay.OverlayLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class VisionOverlayService : Service() {

    private lateinit var repo: ConfigRepository
    private lateinit var aimEngine: AimEngine
    private lateinit var dispatcher: TouchDispatcher
    private lateinit var windowManager: WindowManager
    private lateinit var projectionManager: MediaProjectionManager

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val isProcessingFrame = AtomicBoolean(false)
    private var lastFrameProcessNs = 0L

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDensity = 420

    // Reusable OpenCV Mats on capture worker thread
    private var rgbaMat: Mat? = null
    private var bgrMat: Mat? = null
    private var rowScratch: ByteArray = ByteArray(0)

    // Overlay views + lifecycle owners
    private var debugView: ComposeView? = null
    private var debugOwner: OverlayLifecycleOwner? = null

    private var bubbleView: ComposeView? = null
    private var bubbleOwner: OverlayLifecycleOwner? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    private var panelView: ComposeView? = null
    private var panelOwner: OverlayLifecycleOwner? = null

    private var pickerView: ComposeView? = null
    private var pickerOwner: OverlayLifecycleOwner? = null

    private var debugVisibilityJob: Job? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            repo.log("[capture] MediaProjection stopped by system")
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as TacticalVisionApp
        repo = app.configRepository
        aimEngine = app.aimEngine
        dispatcher = app.touchDispatcher
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        createNotificationChannel()
        measureDisplay()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundCompat()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            repo.log("[service] Missing MediaProjection permission token")
            stopSelf()
            return START_NOT_STICKY
        }

        startCapture(resultCode, resultData)
        setupOverlays()
        repo.setServiceRunning(true)
        repo.log("[service] Screen capture & floating HUD active (${screenWidth}x${screenHeight})")

        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val oldW = screenWidth
        val oldH = screenHeight
        measureDisplay()
        if (oldW != screenWidth || oldH != screenHeight) {
            repo.log("[display] orientation changed -> ${screenWidth}x${screenHeight}")
            recreateVirtualDisplay()
        }
    }

    override fun onDestroy() {
        repo.setServiceRunning(false)
        debugVisibilityJob?.cancel()
        teardownOverlays()
        stopCapture()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, VisionOverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Screen capture & floating HUD active")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPi)
            .build()
    }

    private fun measureDisplay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenWidth = bounds.width().coerceAtLeast(1)
            screenHeight = bounds.height().coerceAtLeast(1)
            screenDensity = resources.configuration.densityDpi.coerceAtLeast(160)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            screenWidth = dm.widthPixels.coerceAtLeast(1)
            screenHeight = dm.heightPixels.coerceAtLeast(1)
            screenDensity = dm.densityDpi.coerceAtLeast(160)
        }
    }

    private fun startCapture(resultCode: Int, resultData: Intent) {
        stopCapture()
        val thread = HandlerThread("CaptureWorker").apply { start() }
        captureThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler

        val projection = projectionManager.getMediaProjection(resultCode, resultData)
        mediaProjection = projection
        projection?.registerCallback(projectionCallback, mainHandler)

        createVirtualDisplay(projection, handler)
    }

    private fun recreateVirtualDisplay() {
        val projection = mediaProjection ?: return
        val handler = captureHandler ?: return
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        createVirtualDisplay(projection, handler)
    }

    private fun createVirtualDisplay(projection: MediaProjection?, handler: Handler) {
        if (projection == null) return
        val reader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            var img: Image? = null
            try {
                img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                val cfg = repo.snapshot()
                val minPeriodNs = 1_000_000_000L / cfg.targetFps.coerceIn(5, 60)
                val nowNs = System.nanoTime()
                if (nowNs - lastFrameProcessNs < minPeriodNs) {
                    return@setOnImageAvailableListener
                }
                if (!isProcessingFrame.compareAndSet(false, true)) {
                    return@setOnImageAvailableListener
                }
                lastFrameProcessNs = nowNs
                try {
                    processImage(img)
                } finally {
                    isProcessingFrame.set(false)
                }
            } catch (t: Throwable) {
                repo.log("[capture] frame error: ${t.message}")
            } finally {
                img?.close()
            }
        }, handler)

        virtualDisplay = projection.createVirtualDisplay(
            "TacticalVisionCapture",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    private fun processImage(image: Image) {
        val plane = image.planes.firstOrNull() ?: return
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0) return

        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val buffer: ByteBuffer = plane.buffer

        val rgba = ensureMat(rgbaMat, h, w, CvType.CV_8UC4).also { rgbaMat = it }
        val bgr = ensureMat(bgrMat, h, w, CvType.CV_8UC3).also { bgrMat = it }

        val needed = w * h * 4
        if (rowScratch.size != needed) {
            rowScratch = ByteArray(needed)
        }

        if (rowStride == w * pixelStride && pixelStride == 4) {
            buffer.rewind()
            buffer.get(rowScratch, 0, needed)
        } else {
            val rowBytes = w * 4
            for (y in 0 until h) {
                buffer.position(y * rowStride)
                buffer.get(rowScratch, y * rowBytes, rowBytes)
            }
        }
        rgba.put(0, 0, rowScratch)
        Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)

        aimEngine.processFrame(bgr, screenWidth, screenHeight)
    }

    private fun ensureMat(existing: Mat?, rows: Int, cols: Int, type: Int): Mat {
        if (existing != null && existing.rows() == rows && existing.cols() == cols && existing.type() == type) {
            return existing
        }
        existing?.release()
        return Mat(rows, cols, type)
    }

    private fun stopCapture() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.unregisterCallback(projectionCallback)
        mediaProjection?.stop()
        mediaProjection = null
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        rgbaMat?.release()
        rgbaMat = null
        bgrMat?.release()
        bgrMat = null
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun setupOverlays() {
        teardownOverlays()

        debugVisibilityJob = serviceScope.launch {
            repo.configFlow
                .map { it.showDebugOverlay }
                .distinctUntilChanged()
                .collect { show ->
                    if (show) showDebugOverlay() else hideDebugOverlay()
                }
        }

        showHamburgerBubble()
    }

    private fun showDebugOverlay() {
        if (debugView != null) return
        val owner = OverlayLifecycleOwner().also { debugOwner = it }
        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            owner.attachToView(this)
            owner.onCreate()
            owner.onStart()
            owner.onResume()
            setContent {
                DebugOverlayCanvas(repo = repo)
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        windowManager.addView(view, params)
        debugView = view
    }

    private fun hideDebugOverlay() {
        debugView?.let { v ->
            try {
                windowManager.removeView(v)
            } catch (_: Throwable) {
            }
        }
        debugOwner?.onDestroy()
        debugView = null
        debugOwner = null
    }

    private fun showHamburgerBubble() {
        if (bubbleView != null) return
        val owner = OverlayLifecycleOwner().also { bubbleOwner = it }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 32
            y = 180
        }
        bubbleParams = params

        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            owner.attachToView(this)
            owner.onCreate()
            owner.onStart()
            owner.onResume()
            setContent {
                FloatingHamburgerBubble(
                    repo = repo,
                    onDragDelta = { dx, dy ->
                        params.x = (params.x + dx.roundToInt()).coerceIn(0, (screenWidth - 120).coerceAtLeast(0))
                        params.y = (params.y + dy.roundToInt()).coerceIn(0, (screenHeight - 120).coerceAtLeast(0))
                        try {
                            windowManager.updateViewLayout(this, params)
                        } catch (_: Throwable) {
                        }
                    },
                    onTogglePanel = {
                        if (panelView == null) showControlPanel() else hideControlPanel()
                    }
                )
            }
        }
        windowManager.addView(view, params)
        bubbleView = view
    }

    private fun showControlPanel() {
        if (panelView != null) return
        val owner = OverlayLifecycleOwner().also { panelOwner = it }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            owner.attachToView(this)
            owner.onCreate()
            owner.onStart()
            owner.onResume()
            setContent {
                FloatingControlPanel(
                    repo = repo,
                    dispatcher = dispatcher,
                    onCollapse = { hideControlPanel() },
                    onPickFirePoint = {
                        hideControlPanel()
                        showFirePickerOverlay()
                    },
                    onStopService = { stopSelf() }
                )
            }
        }
        windowManager.addView(view, params)
        panelView = view
    }

    private fun hideControlPanel() {
        panelView?.let { v ->
            try {
                windowManager.removeView(v)
            } catch (_: Throwable) {
            }
        }
        panelOwner?.onDestroy()
        panelView = null
        panelOwner = null
    }

    private fun showFirePickerOverlay() {
        if (pickerView != null) return
        repo.setPickingFirePoint(true)
        val owner = OverlayLifecycleOwner().also { pickerOwner = it }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            owner.attachToView(this)
            owner.onCreate()
            owner.onStart()
            owner.onResume()
            setContent {
                FirePointPickerOverlay(
                    onPointPicked = { x, y ->
                        repo.update { it.copy(fireButtonX = x, fireButtonY = y) }
                        repo.log("[fire] picked fire button @ $x,$y")
                        Toast.makeText(
                            this@VisionOverlayService,
                            "Saved Fire Button @ ($x, $y)",
                            Toast.LENGTH_SHORT
                        ).show()
                        hideFirePickerOverlay()
                        showControlPanel()
                    },
                    onCancel = {
                        hideFirePickerOverlay()
                        showControlPanel()
                    }
                )
            }
        }
        windowManager.addView(view, params)
        pickerView = view
    }

    private fun hideFirePickerOverlay() {
        repo.setPickingFirePoint(false)
        pickerView?.let { v ->
            try {
                windowManager.removeView(v)
            } catch (_: Throwable) {
            }
        }
        pickerOwner?.onDestroy()
        pickerView = null
        pickerOwner = null
    }

    private fun teardownOverlays() {
        hideFirePickerOverlay()
        hideControlPanel()
        hideDebugOverlay()
        bubbleView?.let { v ->
            try {
                windowManager.removeView(v)
            } catch (_: Throwable) {
            }
        }
        bubbleOwner?.onDestroy()
        bubbleView = null
        bubbleOwner = null
    }

    companion object {
        const val CHANNEL_ID = "tactical_vision_capture"
        const val NOTIFICATION_ID = 4102
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val ACTION_STOP = "com.example.action.STOP_VISION_OVERLAY"

        fun start(context: Context, resultCode: Int, resultData: Intent) {
            val intent = Intent(context, VisionOverlayService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, VisionOverlayService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
