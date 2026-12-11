package com.example.engine

import com.example.model.TouchActionTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Abstraction for touch / gesture dispatch with non-blocking queue throttling so
 * overlapping gestures never stall or freeze the computer vision loop.
 */
interface TouchDispatcher {
    val lastAction: StateFlow<TouchActionTelemetry?>
    val dispatchedCount: Long

    fun dispatchSwipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Int)
    fun dispatchTap(x: Int, y: Int, holdMs: Int = 35)
    fun shutdown()
}

/**
 * Google Play Creator Program compliant dispatcher: computes and queues all
 * throttled aim vectors and fire pulses for live in-app / overlay HUD telemetry
 * without declaring BIND_ACCESSIBILITY_SERVICE.
 */
class InAppVisualTouchDispatcher(
    private val onLog: (String) -> Unit
) : TouchDispatcher {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TouchDispatchWorker").apply { isDaemon = true }
    }
    private val swipeInFlight = AtomicBoolean(false)
    private val tapInFlight = AtomicBoolean(false)
    private val count = AtomicLong(0L)

    private val _lastAction = MutableStateFlow<TouchActionTelemetry?>(null)
    override val lastAction: StateFlow<TouchActionTelemetry?> = _lastAction.asStateFlow()

    override val dispatchedCount: Long
        get() = count.get()

    override fun dispatchSwipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Int) {
        if (!swipeInFlight.compareAndSet(false, true)) {
            return
        }
        val safeDuration = durationMs.coerceAtLeast(1)
        executor.execute {
            try {
                count.incrementAndGet()
                _lastAction.value = TouchActionTelemetry.SwipeVector(
                    startX = startX,
                    startY = startY,
                    endX = endX,
                    endY = endY,
                    durationMs = safeDuration
                )
            } finally {
                swipeInFlight.set(false)
            }
        }
    }

    override fun dispatchTap(x: Int, y: Int, holdMs: Int) {
        if (!tapInFlight.compareAndSet(false, true)) {
            return
        }
        val safeHold = holdMs.coerceAtLeast(15)
        executor.execute {
            try {
                val n = count.incrementAndGet()
                _lastAction.value = TouchActionTelemetry.TapPoint(
                    x = x,
                    y = y,
                    holdMs = safeHold
                )
                if (n <= 3 || n % 25 == 0L) {
                    onLog("[touch] pulse @ $x,$y (${safeHold}ms)")
                }
            } finally {
                tapInFlight.set(false)
            }
        }
    }

    override fun shutdown() {
        executor.shutdownNow()
    }
}
