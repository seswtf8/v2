package com.example

import android.app.Application
import com.example.data.ConfigRepository
import com.example.engine.AimEngine
import com.example.engine.InAppVisualTouchDispatcher
import com.example.vision.TargetDetector

class TacticalVisionApp : Application() {

    lateinit var configRepository: ConfigRepository
        private set

    lateinit var detector: TargetDetector
        private set

    lateinit var touchDispatcher: InAppVisualTouchDispatcher
        private set

    lateinit var aimEngine: AimEngine
        private set

    override fun onCreate() {
        super.onCreate()
        configRepository = ConfigRepository(this)
        detector = TargetDetector { msg -> configRepository.log(msg) }
        touchDispatcher = InAppVisualTouchDispatcher { msg -> configRepository.log(msg) }
        aimEngine = AimEngine(configRepository, detector, touchDispatcher)
    }
}
