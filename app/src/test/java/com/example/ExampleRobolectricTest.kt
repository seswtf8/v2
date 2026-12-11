package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.model.ConfigJsonCodec
import com.example.model.DetMode
import com.example.model.FovMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Tactical Vision", appName)
    }

    @Test
    fun `configJsonCodec round-trips Python Config schema`() {
        val pythonJson = """
            {
              "target_fps": 45,
              "detect_scale": 0.5,
              "aim_duration_ms": 35,
              "det_mode": "hybrid",
              "hsv_low1": [0, 120, 80],
              "hsv_high1": [10, 255, 255],
              "hsv_low2": [170, 120, 80],
              "hsv_high2": [180, 255, 255],
              "min_area": 60,
              "max_area": 40000,
              "max_box_h_ratio": 0.28,
              "template_thresh": 0.65,
              "yolo_conf": 0.4,
              "aimbot_enabled": true,
              "aimlock_enabled": false,
              "fov_mode": "box",
              "fov_radius": 380,
              "sens_x": 1.25,
              "sens_y": 0.9,
              "smooth": 0.55,
              "max_step": 220,
              "head_offset": -0.35,
              "crosshair_off_x": 12,
              "crosshair_off_y": -8,
              "deadzone": 6,
              "bot_cooldown_ms": 110,
              "fire_enabled": true,
              "fire_button": [1850, 820],
              "fire_after_ms": 40,
              "fire_hold_ms": 75
            }
        """.trimIndent()

        val parsed = ConfigJsonCodec.fromJson(pythonJson)
        assertEquals(45, parsed.targetFps)
        assertEquals(DetMode.HYBRID, parsed.detMode)
        assertEquals(FovMode.BOX, parsed.fovMode)
        assertEquals(1850, parsed.fireButtonX)
        assertEquals(820, parsed.fireButtonY)
        assertTrue(parsed.aimbotEnabled)
        assertTrue(parsed.fireEnabled)

        val reEncoded = ConfigJsonCodec.fromJson(ConfigJsonCodec.toJson(parsed).toString())
        assertEquals(parsed, reEncoded)
    }
}
