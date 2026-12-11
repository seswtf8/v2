package com.example

import com.example.engine.AimEngine
import com.example.model.AssistConfig
import com.example.model.FovMode
import com.example.model.Target
import com.example.vision.TargetDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun aimEngine_orientationAndFovAndPickWorkCorrectly() {
        assertEquals(2400 to 1080, AimEngine.matchOrientation(1080 to 2400, 1280 to 720))
        assertEquals(1080 to 2400, AimEngine.matchOrientation(1080 to 2400, 720 to 1280))

        val cfg = AssistConfig(fovMode = FovMode.CIRCLE, fovRadius = 200)
        val crosshair = 1200f to 540f
        assertTrue(AimEngine.inFov(1250f, 560f, crosshair, cfg))
        assertFalse(AimEngine.inFov(1500f, 540f, crosshair, cfg))

        val targets = listOf(
            Target(590, 260, 620, 280, 0.9f, "nametag"),
            Target(50, 50, 90, 90, 0.95f, "nametag")
        )
        val picked = AimEngine.pick(
            targets = targets,
            detScale = 0.5f,
            frameWh = 2400 to 1080,
            screenWh = 2400 to 1080,
            crosshair = crosshair,
            cfg = cfg
        )
        assertNotNull(picked)
        assertEquals(targets[0], picked!!.target)
    }

    @Test
    fun nms_suppressesOverlappingBoxes() {
        val a = Target(100, 100, 200, 200, 0.9f, "yolo")
        val b = Target(105, 105, 205, 205, 0.7f, "nametag")
        val c = Target(400, 400, 460, 440, 0.8f, "tpl")
        val kept = TargetDetector.nms(listOf(a, b, c), iouThresh = 0.45f)
        assertEquals(2, kept.size)
        assertEquals(a, kept[0])
        assertEquals(c, kept[1])
    }
}
