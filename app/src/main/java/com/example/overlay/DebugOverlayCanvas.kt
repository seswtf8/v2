package com.example.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.ConfigRepository
import com.example.model.FovMode
import com.example.model.TouchActionTelemetry
import com.example.ui.theme.AmberAccent
import com.example.ui.theme.CrimsonDanger
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldSuccess
import kotlin.math.max

@Composable
fun DebugOverlayCanvas(
    repo: ConfigRepository,
    modifier: Modifier = Modifier
) {
    val cfg by repo.configFlow.collectAsStateWithLifecycle()
    val telemetry by repo.telemetry.collectAsStateWithLifecycle()

    Canvas(modifier = modifier.fillMaxSize()) {
        val sw = max(1f, telemetry.screenW.toFloat())
        val sh = max(1f, telemetry.screenH.toFloat())
        val scaleX = size.width / sw
        val scaleY = size.height / sh

        val cx = telemetry.crosshairX * scaleX
        val cy = telemetry.crosshairY * scaleY
        val fovR = cfg.fovRadius * scaleX

        // FOV Ring / Box
        val fovColor = when {
            telemetry.locked && telemetry.armed -> CrimsonDanger.copy(alpha = 0.85f)
            telemetry.armed -> CyanAccent.copy(alpha = 0.70f)
            else -> Color(0xFF5C7CFF).copy(alpha = 0.55f)
        }
        val fovStroke = Stroke(
            width = 2.5f,
            pathEffect = if (telemetry.armed) null else PathEffect.dashPathEffect(floatArrayOf(14f, 10f))
        )
        if (cfg.fovMode == FovMode.BOX) {
            drawRect(
                color = fovColor,
                topLeft = Offset(cx - fovR, cy - fovR),
                size = Size(fovR * 2f, fovR * 2f),
                style = fovStroke
            )
        } else {
            drawCircle(
                color = fovColor,
                radius = fovR,
                center = Offset(cx, cy),
                style = fovStroke
            )
        }

        // Crosshair Marker
        val arm = 18f
        drawLine(CyanAccent, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = 2.5f)
        drawLine(CyanAccent, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = 2.5f)

        // Fire Button Target Marker (if configured)
        if (cfg.fireButtonX > 0 && cfg.fireButtonY > 0) {
            val fx = cfg.fireButtonX * scaleX
            val fy = cfg.fireButtonY * scaleY
            drawCircle(
                color = AmberAccent.copy(alpha = 0.65f),
                radius = 22f,
                center = Offset(fx, fy),
                style = Stroke(width = 2f)
            )
        }

        // Detected Target Bounding Boxes
        for (box in telemetry.boxes) {
            val boxColor = when {
                box.isLocked -> CrimsonDanger
                box.label == "nametag" -> EmeraldSuccess
                box.label == "yolo" -> CyanAccent
                else -> AmberAccent
            }
            val x1 = box.x1 * scaleX
            val y1 = box.y1 * scaleY
            val w = max(2f, (box.x2 - box.x1) * scaleX)
            val h = max(2f, (box.y2 - box.y1) * scaleY)
            drawRect(
                color = boxColor,
                topLeft = Offset(x1, y1),
                size = Size(w, h),
                style = Stroke(width = if (box.isLocked) 3.5f else 2f)
            )
        }

        // Aim Point Lead Line
        val ax = telemetry.aimPointX
        val ay = telemetry.aimPointY
        if (ax != null && ay != null && telemetry.armed) {
            val targetPt = Offset(ax * scaleX, ay * scaleY)
            drawLine(
                color = CrimsonDanger.copy(alpha = 0.85f),
                start = Offset(cx, cy),
                end = targetPt,
                strokeWidth = 2.5f
            )
            drawCircle(
                color = CrimsonDanger,
                radius = 7f,
                center = targetPt
            )
        }

        // Recent Simulated Touch Action Vector / Pulse (fades out after 350ms)
        val action = telemetry.lastAction
        if (action != null && (System.currentTimeMillis() - action.timestampMs) <= 350L) {
            when (action) {
                is TouchActionTelemetry.SwipeVector -> {
                    val p1 = Offset(action.startX * scaleX, action.startY * scaleY)
                    val p2 = Offset(action.endX * scaleX, action.endY * scaleY)
                    drawLine(
                        color = AmberAccent.copy(alpha = 0.9f),
                        start = p1,
                        end = p2,
                        strokeWidth = 4f
                    )
                    drawCircle(AmberAccent, radius = 8f, center = p2)
                }
                is TouchActionTelemetry.TapPoint -> {
                    val pt = Offset(action.x * scaleX, action.y * scaleY)
                    drawCircle(
                        color = CrimsonDanger.copy(alpha = 0.55f),
                        radius = 30f,
                        center = pt
                    )
                }
            }
        }
    }
}
