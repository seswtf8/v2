package com.example.model

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

enum class DetMode(val wireName: String, val label: String) {
    NAMETAG("nametag", "Nametag HSV"),
    TEMPLATE("template", "Template"),
    YOLO("yolo", "ONNX / YOLO"),
    HYBRID("hybrid", "Hybrid");

    companion object {
        fun fromWire(raw: String?): DetMode =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: NAMETAG
    }
}

enum class FovMode(val wireName: String, val label: String) {
    CIRCLE("circle", "Circle"),
    BOX("box", "Box");

    companion object {
        fun fromWire(raw: String?): FovMode =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) } ?: CIRCLE
    }
}

data class HsvTriple(
    val h: Int,
    val s: Int,
    val v: Int
) {
    fun formatted(): String = "$h,$s,$v"

    companion object {
        fun parse(raw: String, fallback: HsvTriple): HsvTriple {
            return try {
                val parts = raw.split(",").map { it.trim().toInt() }
                if (parts.size != 3) return fallback
                HsvTriple(
                    h = parts[0].coerceIn(0, 180),
                    s = parts[1].coerceIn(0, 255),
                    v = parts[2].coerceIn(0, 255)
                )
            } catch (_: Exception) {
                fallback
            }
        }

        fun fromJsonArray(arr: JSONArray?, fallback: HsvTriple): HsvTriple {
            if (arr == null || arr.length() != 3) return fallback
            return HsvTriple(
                h = arr.optInt(0, fallback.h).coerceIn(0, 180),
                s = arr.optInt(1, fallback.s).coerceIn(0, 255),
                v = arr.optInt(2, fallback.v).coerceIn(0, 255)
            )
        }
    }
}

data class AssistConfig(
    // Android launcher / overlay extras
    val targetPackage: String = "com.activision.callofduty.shooter",
    val showDebugOverlay: Boolean = true,

    // Capture
    val targetFps: Int = 30,
    val detectScale: Float = 0.45f,

    // Injection timing
    val aimDurationMs: Int = 45,

    // Detection
    val detMode: DetMode = DetMode.NAMETAG,
    val hsvLow1: HsvTriple = HsvTriple(0, 120, 80),
    val hsvHigh1: HsvTriple = HsvTriple(10, 255, 255),
    val hsvLow2: HsvTriple = HsvTriple(170, 120, 80),
    val hsvHigh2: HsvTriple = HsvTriple(180, 255, 255),
    val minArea: Int = 55,
    val maxArea: Int = 45000,
    val maxBoxHRatio: Float = 0.30f,
    val templatePath: String = "",
    val templateThresh: Float = 0.62f,
    val yoloModel: String = "",
    val yoloConf: Float = 0.35f,

    // Aim
    val aimbotEnabled: Boolean = false,
    val aimlockEnabled: Boolean = false,
    val fovMode: FovMode = FovMode.CIRCLE,
    val fovRadius: Int = 420,
    val sensX: Float = 1.0f,
    val sensY: Float = 1.0f,
    val smooth: Float = 0.40f,
    val maxStep: Int = 200,
    val headOffset: Float = -0.35f,
    val crosshairOffX: Int = 0,
    val crosshairOffY: Int = 0,
    val deadzone: Int = 5,
    val botCooldownMs: Int = 130,

    // Fire
    val fireEnabled: Boolean = false,
    val fireButtonX: Int = 0,
    val fireButtonY: Int = 0,
    val fireAfterMs: Int = 40,
    val fireHoldMs: Int = 60
)

data class Target(
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
    val score: Float,
    val label: String = "enemy"
) {
    val cx: Float get() = (x1 + x2) / 2.0f
    val cy: Float get() = (y1 + y2) / 2.0f
    val area: Int get() = ((x2 - x1) * (y2 - y1)).coerceAtLeast(1)
}

data class ScreenBox(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val label: String,
    val score: Float,
    val isLocked: Boolean = false
)

sealed interface TouchActionTelemetry {
    val timestampMs: Long

    data class SwipeVector(
        val startX: Int,
        val startY: Int,
        val endX: Int,
        val endY: Int,
        val durationMs: Int,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : TouchActionTelemetry

    data class TapPoint(
        val x: Int,
        val y: Int,
        val holdMs: Int,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : TouchActionTelemetry
}

data class EngineTelemetry(
    val fps: Float = 0f,
    val targetCount: Int = 0,
    val locked: Boolean = false,
    val armed: Boolean = false,
    val touchEnabled: Boolean = true,
    val screenW: Int = 1080,
    val screenH: Int = 2400,
    val frameW: Int = 1080,
    val frameH: Int = 2400,
    val crosshairX: Float = 540f,
    val crosshairY: Float = 1200f,
    val aimPointX: Float? = null,
    val aimPointY: Float? = null,
    val boxes: List<ScreenBox> = emptyList(),
    val lastAction: TouchActionTelemetry? = null,
    val totalDispatchedActions: Long = 0L
)

object ConfigJsonCodec {
    fun toJson(cfg: AssistConfig): JSONObject {
        return JSONObject().apply {
            put("target_package", cfg.targetPackage)
            put("show_debug_overlay", cfg.showDebugOverlay)
            put("target_fps", cfg.targetFps)
            put("detect_scale", cfg.detectScale.toDouble())
            put("aim_duration_ms", cfg.aimDurationMs)
            put("det_mode", cfg.detMode.wireName)
            put("hsv_low1", JSONArray(listOf(cfg.hsvLow1.h, cfg.hsvLow1.s, cfg.hsvLow1.v)))
            put("hsv_high1", JSONArray(listOf(cfg.hsvHigh1.h, cfg.hsvHigh1.s, cfg.hsvHigh1.v)))
            put("hsv_low2", JSONArray(listOf(cfg.hsvLow2.h, cfg.hsvLow2.s, cfg.hsvLow2.v)))
            put("hsv_high2", JSONArray(listOf(cfg.hsvHigh2.h, cfg.hsvHigh2.s, cfg.hsvHigh2.v)))
            put("min_area", cfg.minArea)
            put("max_area", cfg.maxArea)
            put("max_box_h_ratio", cfg.maxBoxHRatio.toDouble())
            put("template_path", cfg.templatePath)
            put("template_thresh", cfg.templateThresh.toDouble())
            put("yolo_model", cfg.yoloModel)
            put("yolo_conf", cfg.yoloConf.toDouble())
            put("aimbot_enabled", cfg.aimbotEnabled)
            put("aimlock_enabled", cfg.aimlockEnabled)
            put("fov_mode", cfg.fovMode.wireName)
            put("fov_radius", cfg.fovRadius)
            put("sens_x", cfg.sensX.toDouble())
            put("sens_y", cfg.sensY.toDouble())
            put("smooth", cfg.smooth.toDouble())
            put("max_step", cfg.maxStep)
            put("head_offset", cfg.headOffset.toDouble())
            put("crosshair_off_x", cfg.crosshairOffX)
            put("crosshair_off_y", cfg.crosshairOffY)
            put("deadzone", cfg.deadzone)
            put("bot_cooldown_ms", cfg.botCooldownMs)
            put("fire_enabled", cfg.fireEnabled)
            put("fire_button", JSONArray(listOf(cfg.fireButtonX, cfg.fireButtonY)))
            put("fire_after_ms", cfg.fireAfterMs)
            put("fire_hold_ms", cfg.fireHoldMs)
        }
    }

    fun fromJson(jsonStr: String, base: AssistConfig = AssistConfig()): AssistConfig {
        val obj = JSONObject(jsonStr)
        val fireArr = obj.optJSONArray("fire_button")
        val fireX = if (fireArr != null && fireArr.length() >= 2) fireArr.optInt(0, base.fireButtonX) else base.fireButtonX
        val fireY = if (fireArr != null && fireArr.length() >= 2) fireArr.optInt(1, base.fireButtonY) else base.fireButtonY

        return base.copy(
            targetPackage = obj.optString("target_package", base.targetPackage).ifBlank { base.targetPackage },
            showDebugOverlay = obj.optBoolean("show_debug_overlay", base.showDebugOverlay),
            targetFps = obj.optInt("target_fps", base.targetFps).coerceIn(5, 60),
            detectScale = obj.optDouble("detect_scale", base.detectScale.toDouble()).toFloat().coerceIn(0.15f, 1.0f),
            aimDurationMs = obj.optInt("aim_duration_ms", base.aimDurationMs).coerceIn(10, 400),
            detMode = DetMode.fromWire(obj.optString("det_mode", base.detMode.wireName)),
            hsvLow1 = HsvTriple.fromJsonArray(obj.optJSONArray("hsv_low1"), base.hsvLow1),
            hsvHigh1 = HsvTriple.fromJsonArray(obj.optJSONArray("hsv_high1"), base.hsvHigh1),
            hsvLow2 = HsvTriple.fromJsonArray(obj.optJSONArray("hsv_low2"), base.hsvLow2),
            hsvHigh2 = HsvTriple.fromJsonArray(obj.optJSONArray("hsv_high2"), base.hsvHigh2),
            minArea = obj.optInt("min_area", base.minArea).coerceIn(10, 50000),
            maxArea = obj.optInt("max_area", base.maxArea).coerceIn(100, 1000000),
            maxBoxHRatio = obj.optDouble("max_box_h_ratio", base.maxBoxHRatio.toDouble()).toFloat().coerceIn(0.05f, 1.0f),
            templatePath = obj.optString("template_path", base.templatePath),
            templateThresh = obj.optDouble("template_thresh", base.templateThresh.toDouble()).toFloat().coerceIn(0.2f, 0.99f),
            yoloModel = obj.optString("yolo_model", base.yoloModel),
            yoloConf = obj.optDouble("yolo_conf", base.yoloConf.toDouble()).toFloat().coerceIn(0.05f, 0.95f),
            aimbotEnabled = obj.optBoolean("aimbot_enabled", base.aimbotEnabled),
            aimlockEnabled = obj.optBoolean("aimlock_enabled", base.aimlockEnabled),
            fovMode = FovMode.fromWire(obj.optString("fov_mode", base.fovMode.wireName)),
            fovRadius = obj.optInt("fov_radius", base.fovRadius).coerceIn(40, 2000),
            sensX = obj.optDouble("sens_x", base.sensX.toDouble()).toFloat().coerceIn(0.1f, 5.0f),
            sensY = obj.optDouble("sens_y", base.sensY.toDouble()).toFloat().coerceIn(0.1f, 5.0f),
            smooth = obj.optDouble("smooth", base.smooth.toDouble()).toFloat().coerceIn(0.05f, 1.0f),
            maxStep = obj.optInt("max_step", base.maxStep).coerceIn(10, 1200),
            headOffset = obj.optDouble("head_offset", base.headOffset.toDouble()).toFloat().coerceIn(-1.0f, 1.0f),
            crosshairOffX = obj.optInt("crosshair_off_x", base.crosshairOffX).coerceIn(-600, 600),
            crosshairOffY = obj.optInt("crosshair_off_y", base.crosshairOffY).coerceIn(-600, 600),
            deadzone = obj.optInt("deadzone", base.deadzone).coerceIn(0, 100),
            botCooldownMs = obj.optInt("bot_cooldown_ms", base.botCooldownMs).coerceIn(20, 2000),
            fireEnabled = obj.optBoolean("fire_enabled", base.fireEnabled),
            fireButtonX = fireX.coerceAtLeast(0),
            fireButtonY = fireY.coerceAtLeast(0),
            fireAfterMs = obj.optInt("fire_after_ms", base.fireAfterMs).coerceIn(0, 2000),
            fireHoldMs = obj.optInt("fire_hold_ms", base.fireHoldMs).coerceIn(15, 1000)
        )
    }
}

fun Float.format1(): String = ((this * 10f).roundToInt() / 10f).toString()
fun Float.format2(): String = ((this * 100f).roundToInt() / 100f).toString()
