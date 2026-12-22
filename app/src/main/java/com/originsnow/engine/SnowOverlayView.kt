package com.originsnow.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import com.originsnow.config.SnowConfig
import com.originsnow.shelf.DetectedShelf

/**
 * Hardware-accelerated, non-interactive full-screen snow overlay attached to the launcher DecorView.
 *
 * Guarantees:
 * - Touch passthrough: onTouchEvent() unconditionally returns false.
 * - Zero object allocation inside onDraw().
 * - Choreographer frame pacing honoring config.fpsCap (30/60/90/120/144 Hz LTPO friendly).
 * - Completely halts Choreographer callbacks whenever paused, unfocused, screen-off, or detached.
 */
@SuppressLint("ViewConstructor")
class SnowOverlayView(
    context: Context,
    initialConfig: SnowConfig
) : View(context) {

    private var config: SnowConfig = initialConfig
    private val density: Float = resources.displayMetrics.density
    private val physicsEngine = SnowPhysicsEngine(density, initialConfig)
    private val choreographer: Choreographer = Choreographer.getInstance()

    private val overlayScreenLoc = IntArray(2)

    private var isSimulationActive = false
    private var frameCallbackPosted = false
    private var lastFrameNanos = 0L
    private var lastDrawNanos = 0L
    private var minFrameIntervalNanos: Long = computeFrameIntervalNanos(initialConfig.fpsCap)

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameCallbackPosted = false
            if (!isSimulationActive || !isAttachedToWindow || visibility != VISIBLE) {
                lastFrameNanos = 0L
                lastDrawNanos = 0L
                return
            }

            // Re-arm Choreographer for continuous pacing while active
            choreographer.postFrameCallback(this)
            frameCallbackPosted = true

            // Skip work on intermediate vsyncs when running below panel's native 144 Hz rate
            if (lastDrawNanos != 0L && (frameTimeNanos - lastDrawNanos) < (minFrameIntervalNanos - FRAME_SLOP_NS)) {
                return
            }

            val dt = if (lastFrameNanos == 0L) {
                (minFrameIntervalNanos / 1_000_000_000f).coerceIn(0.006f, 0.033f)
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, MAX_DT_SEC)
            }

            lastFrameNanos = frameTimeNanos
            lastDrawNanos = frameTimeNanos

            getLocationOnScreen(overlayScreenLoc)
            physicsEngine.step(
                dt = dt,
                overlayScreenX = overlayScreenLoc[0].toFloat(),
                overlayScreenY = overlayScreenLoc[1].toFloat()
            )
            invalidate()
        }
    }

    init {
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_NONE, null)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun updateConfig(newConfig: SnowConfig) {
        config = newConfig
        minFrameIntervalNanos = computeFrameIntervalNanos(newConfig.fpsCap)
        physicsEngine.updateConfig(newConfig)
        if (isSimulationActive) {
            invalidate()
        }
    }

    fun setSimulationActive(active: Boolean) {
        if (isSimulationActive == active) {
            if (active && !frameCallbackPosted && isAttachedToWindow) {
                startFrameLoop()
            }
            return
        }
        isSimulationActive = active
        if (active && isAttachedToWindow) {
            startFrameLoop()
        } else {
            stopFrameLoop()
        }
    }

    fun updateDetectedShelves(shelves: List<DetectedShelf>) {
        getLocationOnScreen(overlayScreenLoc)
        physicsEngine.updateDetectedShelves(
            detected = shelves,
            overlayScreenX = overlayScreenLoc[0].toFloat(),
            overlayScreenY = overlayScreenLoc[1].toFloat()
        )
        if (isSimulationActive) {
            invalidate()
        }
    }

    fun onHorizontalSwipeImpulse(velPxPerSec: Float) {
        physicsEngine.applyHorizontalSwipeImpulse(velPxPerSec)
    }

    fun onUserTapAt(rawX: Float, rawY: Float, isLongPress: Boolean) {
        getLocationOnScreen(overlayScreenLoc)
        val localX = rawX - overlayScreenLoc[0]
        val localY = rawY - overlayScreenLoc[1]
        physicsEngine.handleTapAt(localX, localY, isLongPress)
    }

    fun onTiltUpdate(tiltX: Float) {
        physicsEngine.updateTilt(tiltX)
    }

    fun burstAllShelves() {
        physicsEngine.burstAllShelves()
    }

    fun clearAllSnow() {
        physicsEngine.clearAllSnow()
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        physicsEngine.setViewportSize(w, h)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isSimulationActive) {
            startFrameLoop()
        }
    }

    override fun onDetachedFromWindow() {
        stopFrameLoop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        physicsEngine.draw(canvas)
    }

    private fun startFrameLoop() {
        if (frameCallbackPosted) return
        lastFrameNanos = 0L
        lastDrawNanos = 0L
        choreographer.postFrameCallback(frameCallback)
        frameCallbackPosted = true
    }

    private fun stopFrameLoop() {
        if (frameCallbackPosted) {
            choreographer.removeFrameCallback(frameCallback)
            frameCallbackPosted = false
        }
        lastFrameNanos = 0L
        lastDrawNanos = 0L
    }

    private fun computeFrameIntervalNanos(fpsCap: Int): Long {
        val safeFps = fpsCap.coerceIn(30, 144)
        return 1_000_000_000L / safeFps.toLong()
    }

    companion object {
        // 1.5 ms tolerance avoids missing every second 120/144 Hz vsync due to minor jitter
        private const val FRAME_SLOP_NS = 1_500_000L
        private const val MAX_DT_SEC = 0.050f
    }
}
