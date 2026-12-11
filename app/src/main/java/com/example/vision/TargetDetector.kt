package com.example.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.example.model.AssistConfig
import com.example.model.DetMode
import com.example.model.Target
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Native Android CV detector backed by OpenCV 4.10.0 and ONNX Runtime 1.20.0.
 * Mirrors the Python Detector (nametag HSV, scaled grayscale template matching,
 * local ONNX YOLO inference, and hybrid IoU NMS).
 */
class TargetDetector(private val log: (String) -> Unit) {

    @Volatile
    private var openCvReady = false

    private var cachedTemplatePath: String = ""
    private val scaledTemplates = mutableListOf<Mat>()

    private var cachedModelPath: String = ""
    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var modelInputW: Int = 640
    private var modelInputH: Int = 640

    fun ensureOpenCv(): Boolean {
        if (openCvReady) return true
        openCvReady = try {
            OpenCVLoader.initLocal()
        } catch (t: Throwable) {
            log("[detect] OpenCV init error: ${t.message}")
            false
        }
        if (openCvReady) {
            log("[detect] OpenCV initialized")
        }
        return openCvReady
    }

    @Synchronized
    private fun ensureAssets(cfg: AssistConfig) {
        val mode = cfg.detMode

        if (mode == DetMode.YOLO || mode == DetMode.HYBRID) {
            if (cfg.yoloModel != cachedModelPath) {
                cachedModelPath = cfg.yoloModel
                closeOnnxSession()
                if (cfg.yoloModel.isNotBlank() && File(cfg.yoloModel).isFile) {
                    try {
                        val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
                        val opts = OrtSession.SessionOptions().apply {
                            setIntraOpNumThreads(2)
                        }
                        val session = env.createSession(cfg.yoloModel, opts)
                        ortSession = session
                        val info = session.inputInfo.values.firstOrNull()?.info as? ai.onnxruntime.TensorInfo
                        val shape = info?.shape
                        if (shape != null && shape.size >= 4) {
                            val h = shape[2].toInt()
                            val w = shape[3].toInt()
                            modelInputH = if (h in 64..2048) h else 640
                            modelInputW = if (w in 64..2048) w else 640
                        } else {
                            modelInputH = 640
                            modelInputW = 640
                        }
                        log("[detect] ONNX loaded: ${File(cfg.yoloModel).name} (${modelInputW}x${modelInputH})")
                    } catch (e: Throwable) {
                        log("[detect] ONNX load failed: ${e.message}")
                        closeOnnxSession()
                    }
                }
            }
        } else if (ortSession != null || cachedModelPath.isNotEmpty()) {
            cachedModelPath = ""
            closeOnnxSession()
        }

        if (mode == DetMode.TEMPLATE || mode == DetMode.HYBRID) {
            if (cfg.templatePath != cachedTemplatePath) {
                cachedTemplatePath = cfg.templatePath
                releaseScaledTemplates()
                if (cfg.templatePath.isNotBlank() && File(cfg.templatePath).isFile) {
                    var tpl: Mat? = null
                    var tGray: Mat? = null
                    try {
                        tpl = Imgcodecs.imread(cfg.templatePath, Imgcodecs.IMREAD_COLOR)
                        if (tpl != null && !tpl.empty()) {
                            tGray = Mat()
                            Imgproc.cvtColor(tpl, tGray, Imgproc.COLOR_BGR2GRAY)
                            // linspace(0.55, 1.6, 7)
                            val scales = FloatArray(7) { i -> 0.55f + (1.60f - 0.55f) * (i / 6f) }
                            for (scale in scales) {
                                val tw = (tGray.cols() * scale).toInt()
                                val th = (tGray.rows() * scale).toInt()
                                if (tw >= 8 && th >= 8) {
                                    val resized = Mat()
                                    Imgproc.resize(tGray, resized, Size(tw.toDouble(), th.toDouble()))
                                    scaledTemplates.add(resized)
                                }
                            }
                            log("[detect] template loaded: ${tpl.cols()}x${tpl.rows()}")
                        }
                    } catch (e: Throwable) {
                        log("[detect] template load failed: ${e.message}")
                        releaseScaledTemplates()
                    } finally {
                        tpl?.release()
                        tGray?.release()
                    }
                }
            }
        } else if (scaledTemplates.isNotEmpty() || cachedTemplatePath.isNotEmpty()) {
            cachedTemplatePath = ""
            releaseScaledTemplates()
        }
    }

    fun detect(frameBgr: Mat, cfg: AssistConfig): List<Target> {
        if (!ensureOpenCv() || frameBgr.empty()) return emptyList()
        ensureAssets(cfg)

        return when (cfg.detMode) {
            DetMode.NAMETAG -> detectNametag(frameBgr, cfg)
            DetMode.TEMPLATE -> detectTemplate(frameBgr, cfg)
            DetMode.YOLO -> detectOnnx(frameBgr, cfg)
            DetMode.HYBRID -> {
                val combined = detectNametag(frameBgr, cfg) +
                    detectTemplate(frameBgr, cfg) +
                    detectOnnx(frameBgr, cfg)
                nms(combined)
            }
        }
    }

    private fun detectNametag(frameBgr: Mat, cfg: AssistConfig): List<Target> {
        val hsv = Mat()
        val m1 = Mat()
        val m2 = Mat()
        val mask = Mat()
        val dilated = Mat()
        val kernel = Mat.ones(3, 9, CvType.CV_8U)
        val hierarchy = Mat()
        val contours = mutableListOf<MatOfPoint>()
        try {
            Imgproc.cvtColor(frameBgr, hsv, Imgproc.COLOR_BGR2HSV)
            Core.inRange(
                hsv,
                Scalar(cfg.hsvLow1.h.toDouble(), cfg.hsvLow1.s.toDouble(), cfg.hsvLow1.v.toDouble()),
                Scalar(cfg.hsvHigh1.h.toDouble(), cfg.hsvHigh1.s.toDouble(), cfg.hsvHigh1.v.toDouble()),
                m1
            )
            Core.inRange(
                hsv,
                Scalar(cfg.hsvLow2.h.toDouble(), cfg.hsvLow2.s.toDouble(), cfg.hsvLow2.v.toDouble()),
                Scalar(cfg.hsvHigh2.h.toDouble(), cfg.hsvHigh2.s.toDouble(), cfg.hsvHigh2.v.toDouble()),
                m2
            )
            Core.bitwise_or(m1, m2, mask)
            Imgproc.dilate(mask, dilated, kernel, org.opencv.core.Point(-1.0, -1.0), 2)

            Imgproc.findContours(
                dilated,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE
            )

            val fh = frameBgr.rows()
            val out = mutableListOf<Target>()
            for (cnt in contours) {
                val rect = Imgproc.boundingRect(cnt)
                val area = rect.width * rect.height
                if (area < cfg.minArea || area > cfg.maxArea) continue
                if (rect.height <= 0 || rect.height > fh * cfg.maxBoxHRatio) continue
                val ratio = rect.width.toFloat() / rect.height.toFloat()
                if (ratio < 1.3f || ratio > 14.0f) continue
                val score = min(1.0f, area / 1200.0f) * 0.7f + min(1.0f, ratio / 8.0f) * 0.3f
                out.add(
                    Target(
                        x1 = rect.x,
                        y1 = rect.y,
                        x2 = rect.x + rect.width,
                        y2 = rect.y + rect.height,
                        score = score,
                        label = "nametag"
                    )
                )
            }
            return out
        } finally {
            hsv.release()
            m1.release()
            m2.release()
            mask.release()
            dilated.release()
            kernel.release()
            hierarchy.release()
            contours.forEach { it.release() }
        }
    }

    private fun detectTemplate(frameBgr: Mat, cfg: AssistConfig): List<Target> {
        if (scaledTemplates.isEmpty()) return emptyList()
        val gray = Mat()
        val candidates = mutableListOf<Target>()
        try {
            Imgproc.cvtColor(frameBgr, gray, Imgproc.COLOR_BGR2GRAY)
            val cols = gray.cols()
            val rows = gray.rows()
            val thresh = cfg.templateThresh

            for (resized in scaledTemplates) {
                val tw = resized.cols()
                val th = resized.rows()
                if (tw >= cols || th >= rows) continue
                val res = Mat()
                try {
                    Imgproc.matchTemplate(gray, resized, res, Imgproc.TM_CCOEFF_NORMED)
                    val resRows = res.rows()
                    val resCols = res.cols()
                    val rowBuf = FloatArray(resCols)
                    for (y in 0 until resRows) {
                        res.get(y, 0, rowBuf)
                        for (x in 0 until resCols) {
                            val score = rowBuf[x]
                            if (score >= thresh) {
                                candidates.add(
                                    Target(
                                        x1 = x,
                                        y1 = y,
                                        x2 = x + tw,
                                        y2 = y + th,
                                        score = score,
                                        label = "tpl"
                                    )
                                )
                            }
                        }
                    }
                } finally {
                    res.release()
                }
            }

            candidates.sortByDescending { it.score }
            val kept = mutableListOf<Target>()
            for (t in candidates) {
                if (kept.all { k -> abs(t.cx - k.cx) > 14f || abs(t.cy - k.cy) > 14f }) {
                    kept.add(t)
                }
                if (kept.size >= 24) break
            }
            return kept
        } finally {
            gray.release()
        }
    }

    @Synchronized
    private fun detectOnnx(frameBgr: Mat, cfg: AssistConfig): List<Target> {
        val env = ortEnv ?: return emptyList()
        val session = ortSession ?: return emptyList()

        val rgb = Mat()
        val resized = Mat()
        try {
            Imgproc.cvtColor(frameBgr, rgb, Imgproc.COLOR_BGR2RGB)
            Imgproc.resize(rgb, resized, Size(modelInputW.toDouble(), modelInputH.toDouble()))

            val pixelCount = modelInputW * modelInputH
            val byteBuf = ByteArray(pixelCount * 3)
            resized.get(0, 0, byteBuf)

            val floatBuf = FloatBuffer.allocate(3 * pixelCount)
            val planeSize = pixelCount
            val arr = floatBuf.array()
            for (i in 0 until pixelCount) {
                val base = i * 3
                arr[i] = (byteBuf[base].toInt() and 0xFF) / 255.0f
                arr[planeSize + i] = (byteBuf[base + 1].toInt() and 0xFF) / 255.0f
                arr[planeSize * 2 + i] = (byteBuf[base + 2].toInt() and 0xFF) / 255.0f
            }

            val inputName = session.inputNames.firstOrNull() ?: return emptyList()
            val shape = longArrayOf(1L, 3L, modelInputH.toLong(), modelInputW.toLong())
            OnnxTensor.createTensor(env, floatBuf, shape).use { inputTensor ->
                session.run(mapOf(inputName to inputTensor)).use { outputs ->
                    val outTensor = outputs.firstOrNull()?.value as? OnnxTensor ?: return emptyList()
                    val outShape = outTensor.info.shape
                    val raw = outTensor.floatBuffer
                    val rawList = parseYoloOutput(
                        buf = raw,
                        shape = outShape,
                        confThresh = cfg.yoloConf,
                        frameW = frameBgr.cols(),
                        frameH = frameBgr.rows(),
                        inW = modelInputW,
                        inH = modelInputH
                    )
                    return nms(rawList)
                }
            }
        } catch (e: Throwable) {
            log("[detect] ONNX inference: ${e.message}")
            return emptyList()
        } finally {
            rgb.release()
            resized.release()
        }
    }

    private fun parseYoloOutput(
        buf: FloatBuffer,
        shape: LongArray,
        confThresh: Float,
        frameW: Int,
        frameH: Int,
        inW: Int,
        inH: Int
    ): List<Target> {
        val sx = frameW.toFloat() / inW.toFloat()
        val sy = frameH.toFloat() / inH.toFloat()
        val out = mutableListOf<Target>()

        if (shape.size == 3 && shape[2] == 6L) {
            // Post-NMS YOLO export: [1, N, 6] -> x1, y1, x2, y2, conf, cls
            val n = shape[1].toInt()
            for (i in 0 until n) {
                val base = i * 6
                val conf = buf.get(base + 4)
                if (conf < confThresh) continue
                val x1 = (buf.get(base) * sx).roundToInt().coerceIn(0, frameW)
                val y1 = (buf.get(base + 1) * sy).roundToInt().coerceIn(0, frameH)
                val x2 = (buf.get(base + 2) * sx).roundToInt().coerceIn(0, frameW)
                val y2 = (buf.get(base + 3) * sy).roundToInt().coerceIn(0, frameH)
                if (x2 > x1 && y2 > y1) {
                    out.add(Target(x1, y1, x2, y2, conf, "yolo"))
                }
            }
            return out
        }

        if (shape.size == 3) {
            val d1 = shape[1].toInt()
            val d2 = shape[2].toInt()
            if (d1 in 5..256 && d2 > d1) {
                // YOLOv8/v11 format: [1, 4+C, N]
                val numClasses = d1 - 4
                for (i in 0 until d2) {
                    var bestConf = 0f
                    for (c in 0 until numClasses) {
                        val score = buf.get((4 + c) * d2 + i)
                        if (score > bestConf) bestConf = score
                    }
                    if (bestConf < confThresh) continue
                    val cx = buf.get(0 * d2 + i)
                    val cy = buf.get(1 * d2 + i)
                    val w = buf.get(2 * d2 + i)
                    val h = buf.get(3 * d2 + i)
                    val x1 = ((cx - w / 2f) * sx).roundToInt().coerceIn(0, frameW)
                    val y1 = ((cy - h / 2f) * sy).roundToInt().coerceIn(0, frameH)
                    val x2 = ((cx + w / 2f) * sx).roundToInt().coerceIn(0, frameW)
                    val y2 = ((cy + h / 2f) * sy).roundToInt().coerceIn(0, frameH)
                    if (x2 > x1 && y2 > y1) {
                        out.add(Target(x1, y1, x2, y2, bestConf, "yolo"))
                    }
                }
            } else if (d2 >= 6) {
                // YOLOv5 format: [1, N, 5+C]
                val numClasses = d2 - 5
                for (i in 0 until d1) {
                    val base = i * d2
                    val objConf = buf.get(base + 4)
                    if (objConf < confThresh) continue
                    var bestCls = 1f
                    if (numClasses > 0) {
                        bestCls = 0f
                        for (c in 0 until numClasses) {
                            val sc = buf.get(base + 5 + c)
                            if (sc > bestCls) bestCls = sc
                        }
                    }
                    val conf = objConf * bestCls
                    if (conf < confThresh) continue
                    val cx = buf.get(base)
                    val cy = buf.get(base + 1)
                    val w = buf.get(base + 2)
                    val h = buf.get(base + 3)
                    val x1 = ((cx - w / 2f) * sx).roundToInt().coerceIn(0, frameW)
                    val y1 = ((cy - h / 2f) * sy).roundToInt().coerceIn(0, frameH)
                    val x2 = ((cx + w / 2f) * sx).roundToInt().coerceIn(0, frameW)
                    val y2 = ((cy + h / 2f) * sy).roundToInt().coerceIn(0, frameH)
                    if (x2 > x1 && y2 > y1) {
                        out.add(Target(x1, y1, x2, y2, conf, "yolo"))
                    }
                }
            }
        }
        return out
    }

    private fun releaseScaledTemplates() {
        scaledTemplates.forEach { it.release() }
        scaledTemplates.clear()
    }

    private fun closeOnnxSession() {
        try {
            ortSession?.close()
        } catch (_: Throwable) {
        }
        ortSession = null
    }

    @Synchronized
    fun release() {
        releaseScaledTemplates()
        closeOnnxSession()
        try {
            ortEnv?.close()
        } catch (_: Throwable) {
        }
        ortEnv = null
    }

    companion object {
        fun nms(targets: List<Target>, iouThresh: Float = 0.45f): List<Target> {
            if (targets.size <= 1) return targets
            val ordered = targets.sortedByDescending { it.score }
            val kept = mutableListOf<Target>()
            for (t in ordered) {
                var overlap = false
                for (k in kept) {
                    val ix1 = max(t.x1, k.x1)
                    val iy1 = max(t.y1, k.y1)
                    val ix2 = min(t.x2, k.x2)
                    val iy2 = min(t.y2, k.y2)
                    val iw = max(0, ix2 - ix1)
                    val ih = max(0, iy2 - iy1)
                    val inter = iw * ih
                    if (inter > 0) {
                        val union = t.area + k.area - inter
                        if (union > 0 && inter.toFloat() / union.toFloat() > iouThresh) {
                            overlap = true
                            break
                        }
                    }
                }
                if (!overlap) kept.add(t)
            }
            return kept
        }
    }
}
