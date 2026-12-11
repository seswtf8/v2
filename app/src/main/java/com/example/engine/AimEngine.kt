package com.example.engine

import com.example.data.ConfigRepository
import com.example.model.AssistConfig
import com.example.model.EngineTelemetry
import com.example.model.FovMode
import com.example.model.ScreenBox
import com.example.model.Target
import com.example.vision.TargetDetector
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Faithful Kotlin port of Python AimEngine:
 * - matchOrientation()
 * - frameToScreenCoords()
 * - inFov()
 * - pick()
 * - nudge() with vector magnitude clamping
 * - maybeFire() with lock timer and cooldown
 */
class AimEngine(
    private val repo: ConfigRepository,
    private val detector: TargetDetector,
    private val dispatcher: TouchDispatcher
) {
    private var lastBotNs: Long = 0L
    private var lastFireNs: Long = 0L
    private var lockSinceNs: Long? = null
    private var lastTargetKey: Pair<Int, Int>? = null

    private var frameCounter = 0
    private var fpsWindowStartNs = System.nanoTime()
    private var currentFps = 0f

    fun resetLockState() {
        lockSinceNs = null
        lastTargetKey = null
    }

    fun processFrame(frameBgr: Mat, screenW: Int, screenH: Int): EngineTelemetry {
        val cfg = repo.snapshot()
        val fw = frameBgr.cols()
        val fh = frameBgr.rows()
        if (fw <= 0 || fh <= 0) {
            return repo.telemetry.value
        }

        val (sw, sh) = matchOrientation(screenW to screenH, fw to fh)
        val crosshairX = sw / 2f + cfg.crosshairOffX
        val crosshairY = sh / 2f + cfg.crosshairOffY

        val scale = cfg.detectScale.coerceIn(0.15f, 1.0f)
        val small = if (scale < 1.0f) {
            Mat().also { dst ->
                Imgproc.resize(
                    frameBgr,
                    dst,
                    Size(max(1.0, (fw * scale).toDouble()), max(1.0, (fh * scale).toDouble())),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA
                )
            }
        } else {
            frameBgr
        }

        val targets = try {
            detector.detect(small, cfg)
        } finally {
            if (small !== frameBgr) {
                small.release()
            }
        }

        val picked = pick(
            targets = targets,
            detScale = scale,
            frameWh = fw to fh,
            screenWh = sw to sh,
            crosshair = crosshairX to crosshairY,
            cfg = cfg
        )

        var aimPointX: Float? = null
        var aimPointY: Float? = null

        val armed = repo.armed.value
        val touchEnabled = repo.touchEnabled.value

        if (!armed || picked == null || !touchEnabled) {
            lockSinceNs = null
        } else {
            val (chosen, sxCenter, syCenter, _) = picked
            val boxHFrame = max(1.0f, (chosen.y2 - chosen.y1).toFloat()) / scale
            val boxHScreen = boxHFrame * (sh / max(1.0f, fh.toFloat()))

            val targetAimX = sxCenter
            val targetAimY = syCenter + boxHScreen * cfg.headOffset
            aimPointX = targetAimX
            aimPointY = targetAimY

            val dx = targetAimX - crosshairX
            val dy = targetAimY - crosshairY
            val aimDist = hypot(dx, dy)

            val targetKey = (sxCenter / 25f).toInt() to (syCenter / 25f).toInt()
            lastTargetKey = targetKey

            if (aimDist > cfg.deadzone) {
                val maxStep = max(1, cfg.maxStep).toFloat()
                if (cfg.aimlockEnabled) {
                    val k = cfg.smooth.coerceIn(0.05f, 1.0f)
                    val stepX = (dx * k).coerceIn(-maxStep, maxStep)
                    val stepY = (dy * k).coerceIn(-maxStep, maxStep)
                    nudge(stepX, stepY, cfg.aimDurationMs, crosshairX to crosshairY, sw to sh, cfg)
                } else if (cfg.aimbotEnabled) {
                    val nowNs = System.nanoTime()
                    val elapsedMs = (nowNs - lastBotNs) / 1_000_000.0
                    if (elapsedMs >= cfg.botCooldownMs) {
                        lastBotNs = nowNs
                        val stepX = dx.coerceIn(-maxStep, maxStep)
                        val stepY = dy.coerceIn(-maxStep, maxStep)
                        nudge(stepX, stepY, cfg.aimDurationMs, crosshairX to crosshairY, sw to sh, cfg)
                    }
                }
            }

            maybeFire(aimDist, targetKey, cfg)
        }

        frameCounter++
        val nowNs = System.nanoTime()
        val dtSec = (nowNs - fpsWindowStartNs) / 1_000_000_000.0
        if (dtSec >= 1.0) {
            currentFps = (frameCounter / dtSec).toFloat()
            frameCounter = 0
            fpsWindowStartNs = nowNs
        }

        val screenBoxes = targets.map { t ->
            val (sx1, sy1) = frameToScreenCoords(t.x1.toFloat(), t.y1.toFloat(), scale, fw to fh, sw to sh)
            val (sx2, sy2) = frameToScreenCoords(t.x2.toFloat(), t.y2.toFloat(), scale, fw to fh, sw to sh)
            ScreenBox(
                x1 = sx1.coerceIn(0f, sw.toFloat()),
                y1 = sy1.coerceIn(0f, sh.toFloat()),
                x2 = sx2.coerceIn(0f, sw.toFloat()),
                y2 = sy2.coerceIn(0f, sh.toFloat()),
                label = t.label,
                score = t.score,
                isLocked = picked?.target == t
            )
        }

        val telemetry = EngineTelemetry(
            fps = currentFps,
            targetCount = targets.size,
            locked = picked != null,
            armed = armed,
            touchEnabled = touchEnabled,
            screenW = sw,
            screenH = sh,
            frameW = fw,
            frameH = fh,
            crosshairX = crosshairX,
            crosshairY = crosshairY,
            aimPointX = aimPointX,
            aimPointY = aimPointY,
            boxes = screenBoxes,
            lastAction = dispatcher.lastAction.value,
            totalDispatchedActions = dispatcher.dispatchedCount
        )
        repo.publishTelemetry(telemetry)
        return telemetry
    }

    private fun nudge(
        dx: Float,
        dy: Float,
        durationMs: Int,
        crosshair: Pair<Float, Float>,
        screenWh: Pair<Int, Int>,
        cfg: AssistConfig
    ) {
        val (w, h) = screenWh
        if (w <= 0 || h <= 0) return

        val (cx, cy) = crosshair
        var moveX = dx * cfg.sensX
        var moveY = dy * cfg.sensY

        // Clamp movement vector magnitude rather than clipping to screen edges
        val mag = hypot(moveX, moveY)
        val maxDrag = min(w, h) * 0.35f
        if (mag > maxDrag && mag > 1e-6f) {
            val ratio = maxDrag / mag
            moveX *= ratio
            moveY *= ratio
        }

        val anchorX = cx.coerceIn(w * 0.25f, w * 0.85f).roundToInt()
        val anchorY = cy.coerceIn(h * 0.15f, h * 0.85f).roundToInt()
        val tx = (anchorX + moveX).coerceIn(2f, (w - 2).toFloat()).roundToInt()
        val ty = (anchorY + moveY).coerceIn(2f, (h - 2).toFloat()).roundToInt()

        if (tx == anchorX && ty == anchorY) return

        dispatcher.dispatchSwipe(anchorX, anchorY, tx, ty, max(1, durationMs))
    }

    private fun maybeFire(dist: Float, targetKey: Pair<Int, Int>, cfg: AssistConfig) {
        if (!cfg.fireEnabled) {
            lockSinceNs = null
            return
        }
        val bx = cfg.fireButtonX
        val by = cfg.fireButtonY
        if (bx <= 0 || by <= 0) return

        val lockThresholdPx = 45.0f
        val nowNs = System.nanoTime()

        if (dist > lockThresholdPx || lastTargetKey != targetKey) {
            lockSinceNs = nowNs
            return
        }

        val lockStart = lockSinceNs ?: run {
            lockSinceNs = nowNs
            return
        }

        val elapsedAfterMs = (nowNs - lockStart) / 1_000_000.0
        if (elapsedAfterMs < cfg.fireAfterMs) return

        val minIntervalMs = max(20, cfg.fireHoldMs) + 60
        if ((nowNs - lastFireNs) / 1_000_000.0 < minIntervalMs) return

        lastFireNs = nowNs
        val hold = max(15, cfg.fireHoldMs)
        if (hold <= 60) {
            dispatcher.dispatchTap(bx, by, hold)
        } else {
            dispatcher.dispatchSwipe(bx, by, bx, by, hold)
        }
    }

    data class PickedTarget(
        val target: Target,
        val sx: Float,
        val sy: Float,
        val dist: Float
    )

    companion object {
        fun matchOrientation(screenWh: Pair<Int, Int>, frameWh: Pair<Int, Int>): Pair<Int, Int> {
            val (sw, sh) = screenWh
            val (fw, fh) = frameWh
            if (sw <= 0 || sh <= 0) return fw to fh
            if (fw > 0 && fh > 0 && (fw > fh) != (sw > sh)) {
                return sh to sw
            }
            return sw to sh
        }

        fun frameToScreenCoords(
            xDet: Float,
            yDet: Float,
            detScale: Float,
            frameWh: Pair<Int, Int>,
            screenWh: Pair<Int, Int>
        ): Pair<Float, Float> {
            val (fw, fh) = frameWh
            val (sw, sh) = screenWh
            val xFrame = xDet / detScale
            val yFrame = yDet / detScale
            if (fw <= 0 || fh <= 0 || sw <= 0 || sh <= 0) return xFrame to yFrame
            val sx = (xFrame / fw.toFloat()) * sw.toFloat()
            val sy = (yFrame / fh.toFloat()) * sh.toFloat()
            return sx to sy
        }

        fun inFov(sx: Float, sy: Float, crosshair: Pair<Float, Float>, cfg: AssistConfig): Boolean {
            val (cx, cy) = crosshair
            val r = max(1, cfg.fovRadius).toFloat()
            return if (cfg.fovMode == FovMode.BOX) {
                abs(sx - cx) <= r && abs(sy - cy) <= r
            } else {
                val dx = sx - cx
                val dy = sy - cy
                (dx * dx + dy * dy) <= r * r
            }
        }

        fun pick(
            targets: List<Target>,
            detScale: Float,
            frameWh: Pair<Int, Int>,
            screenWh: Pair<Int, Int>,
            crosshair: Pair<Float, Float>,
            cfg: AssistConfig
        ): PickedTarget? {
            val (cx, cy) = crosshair
            var best: PickedTarget? = null
            var bestScore = Float.NEGATIVE_INFINITY
            for (t in targets) {
                val (sx, sy) = frameToScreenCoords(t.cx, t.cy, detScale, frameWh, screenWh)
                if (!inFov(sx, sy, crosshair, cfg)) continue
                val dist = hypot(sx - cx, sy - cy)
                val screenArea = (t.area / (detScale * detScale)) *
                    (screenWh.first / max(1f, frameWh.first.toFloat())) *
                    (screenWh.second / max(1f, frameWh.second.toFloat()))
                val score = -dist + min(screenArea, 6000.0f) * 0.012f
                if (score > bestScore) {
                    bestScore = score
                    best = PickedTarget(t, sx, sy, dist)
                }
            }
            return best
        }
    }
}
