package com.originsnow.xposed

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import com.originsnow.config.ConfigKeys
import com.originsnow.config.SnowConfig
import com.originsnow.engine.MotionSensorBridge
import com.originsnow.engine.SnowOverlayView
import com.originsnow.shelf.ShelfDetector
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.hypot

class LauncherHookController(
    initialConfig: SnowConfig,
    @Suppress("unused")
    private val originInvoker: (Method, Any?, Array<Any?>) -> Any?
) {
    @Volatile
    private var config: SnowConfig = initialConfig

    private val mainHandler = Handler(Looper.getMainLooper())
    private val shelfDetector = ShelfDetector()

    private var trackedActivityRef: WeakReference<Activity>? = null
    private var trackedDecorRef: WeakReference<ViewGroup>? = null
    private var overlayView: SnowOverlayView? = null
    private var sensorBridge: MotionSensorBridge? = null
    private var debugReceiver: DebugCommandReceiver? = null
    private var screenReceiver: BroadcastReceiver? = null

    private var isResumed = false
    private var hasWindowFocus = false
    private var isScreenInteractive = true

    // Layout / scroll observer throttling
    private var layoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var scrollListener: ViewTreeObserver.OnScrollChangedListener? = null
    private var scanPending = false

    // Non-invasive gesture tracking (zero allocation)
    private var touchSlopPx = 24f
    private var longPressTimeoutMs = 420L
    private var downRawX = 0f
    private var downRawY = 0f
    private var downTimeMs = 0L
    private var lastRawX = 0f
    private var lastMoveTimeMs = 0L
    private var pointerMovedBeyondSlop = false
    private var smoothedSwipeVelPxPerSec = 0f
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    private val periodicScanRunnable = object : Runnable {
        override fun run() {
            if (!shouldRenderActive()) return
            performShelfScan()
            mainHandler.postDelayed(this, PERIODIC_SCAN_INTERVAL_MS)
        }
    }

    private val throttledScanRunnable = Runnable {
        scanPending = false
        if (shouldRenderActive()) {
            performShelfScan()
        }
    }

    fun updateConfig(newConfig: SnowConfig) {
        config = newConfig
        mainHandler.post {
            val activity = trackedActivityRef?.get()
            if (activity != null && isExcludedActivity(activity, newConfig)) {
                detachFromCurrentActivity()
                return@post
            }
            overlayView?.updateConfig(newConfig)
            syncActiveState()
            if (shouldRenderActive()) {
                scheduleThrottledScan(immediate = true)
            }
        }
    }

    fun onActivityResumed(activity: Activity) {
        if (isExcludedActivity(activity, config)) {
            Log.i(ConfigKeys.LOG_TAG, "Skipping excluded activity: ${activity.javaClass.name}")
            if (trackedActivityRef?.get() === activity) {
                detachFromCurrentActivity()
            } else {
                // Another non-desktop activity took foreground; pause desktop snow
                isResumed = false
                syncActiveState()
            }
            return
        }

        val currentTracked = trackedActivityRef?.get()
        if (currentTracked !== activity) {
            detachFromCurrentActivity()
            attachToActivity(activity)
        }

        isResumed = true
        hasWindowFocus = activity.hasWindowFocus()
        syncActiveState()
        scheduleThrottledScan(immediate = true)
    }

    fun onActivityPaused(activity: Activity) {
        if (trackedActivityRef?.get() !== activity) return
        isResumed = false
        syncActiveState()
    }

    fun onActivityWindowFocusChanged(activity: Activity, focused: Boolean) {
        if (trackedActivityRef?.get() !== activity) return
        hasWindowFocus = focused
        syncActiveState()
        if (focused && shouldRenderActive()) {
            scheduleThrottledScan(immediate = false)
        }
    }

    fun onActivityDestroyed(activity: Activity) {
        if (trackedActivityRef?.get() !== activity) return
        detachFromCurrentActivity()
    }

    /**
     * Called from Activity.dispatchTouchEvent hook. Strictly filters to the tracked
     * launcher Activity so the interceptor fires once per MotionEvent without modifying it.
     */
    fun onActivityTouchObserved(activity: Activity, event: MotionEvent) {
        if (trackedActivityRef?.get() !== activity) return
        val overlay = overlayView ?: return
        if (!shouldRenderActive()) return

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = downRawX
                downTimeMs = SystemClock.uptimeMillis()
                lastMoveTimeMs = downTimeMs
                pointerMovedBeyondSlop = false
                smoothedSwipeVelPxPerSec = 0f
            }

            MotionEvent.ACTION_MOVE -> {
                if (activePointerId == MotionEvent.INVALID_POINTER_ID) return
                val now = SystemClock.uptimeMillis()
                val rawX = event.rawX
                val rawY = event.rawY
                if (!pointerMovedBeyondSlop) {
                    val dist = hypot((rawX - downRawX).toDouble(), (rawY - downRawY).toDouble()).toFloat()
                    if (dist > touchSlopPx) {
                        pointerMovedBeyondSlop = true
                    }
                }

                val dtMs = now - lastMoveTimeMs
                if (dtMs in 2L..120L) {
                    val dx = rawX - lastRawX
                    val instantVel = (dx / dtMs.toFloat()) * 1000f
                    smoothedSwipeVelPxPerSec = smoothedSwipeVelPxPerSec * 0.65f + instantVel * 0.35f
                    if (config.swipeWind && abs(smoothedSwipeVelPxPerSec) > 180f) {
                        overlay.onHorizontalSwipeImpulse(smoothedSwipeVelPxPerSec)
                    }
                }
                lastRawX = rawX
                lastMoveTimeMs = now
            }

            MotionEvent.ACTION_UP -> {
                val now = SystemClock.uptimeMillis()
                val holdDuration = now - downTimeMs
                if (!pointerMovedBeyondSlop) {
                    val isLongPress = holdDuration >= longPressTimeoutMs
                    overlay.onUserTapAt(event.rawX, event.rawY, isLongPress)
                } else if (config.swipeWind && abs(smoothedSwipeVelPxPerSec) > 300f) {
                    overlay.onHorizontalSwipeImpulse(smoothedSwipeVelPxPerSec * 1.15f)
                    scheduleThrottledScan(immediate = false)
                }
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }

            MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
    }

    private fun attachToActivity(activity: Activity) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        val vc = ViewConfiguration.get(activity)
        touchSlopPx = vc.scaledTouchSlop.toFloat().coerceAtLeast(16f)
        longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong().coerceAtLeast(350L)

        // Reuse or remove any stale overlay instance from the DecorView
        for (i in decor.childCount - 1 downTo 0) {
            val child = decor.getChildAt(i)
            if (child.tag == OVERLAY_VIEW_TAG) {
                decor.removeViewAt(i)
            }
        }

        val snowView = SnowOverlayView(activity, config).apply {
            tag = OVERLAY_VIEW_TAG
            clipChildren = false
            clipToPadding = false
            isClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        decor.clipChildren = false
        decor.clipToPadding = false
        decor.addView(snowView, lp)

        trackedActivityRef = WeakReference(activity)
        trackedDecorRef = WeakReference(decor)
        overlayView = snowView

        sensorBridge = MotionSensorBridge(
            context = activity.applicationContext,
            onTiltChanged = { tiltX -> snowView.onTiltUpdate(tiltX) },
            onShakeDetected = {
                if (config.shakeToClear) {
                    snowView.burstAllShelves()
                }
            }
        )

        installViewTreeObservers(decor)
        registerReceivers(activity)

        Log.i(ConfigKeys.LOG_TAG, "Attached SnowOverlayView to ${activity.javaClass.name}")
    }

    private fun detachFromCurrentActivity() {
        mainHandler.removeCallbacks(periodicScanRunnable)
        mainHandler.removeCallbacks(throttledScanRunnable)
        scanPending = false

        isResumed = false
        hasWindowFocus = false

        sensorBridge?.stop()
        sensorBridge = null

        val decor = trackedDecorRef?.get()
        removeViewTreeObservers(decor)

        val snowView = overlayView
        if (snowView != null) {
            snowView.setSimulationActive(false)
            (snowView.parent as? ViewGroup)?.removeView(snowView)
        }
        overlayView = null

        val activity = trackedActivityRef?.get()
        unregisterReceivers(activity)

        trackedActivityRef = null
        trackedDecorRef = null
    }

    private fun installViewTreeObservers(decor: ViewGroup) {
        val vto = decor.viewTreeObserver
        if (!vto.isAlive) return

        val gl = ViewTreeObserver.OnGlobalLayoutListener {
            if (shouldRenderActive()) {
                scheduleThrottledScan(immediate = false)
            }
        }
        val sl = ViewTreeObserver.OnScrollChangedListener {
            if (shouldRenderActive()) {
                scheduleThrottledScan(immediate = false)
            }
        }
        layoutListener = gl
        scrollListener = sl
        vto.addOnGlobalLayoutListener(gl)
        vto.addOnScrollChangedListener(sl)
    }

    private fun removeViewTreeObservers(decor: ViewGroup?) {
        val vto = decor?.viewTreeObserver
        if (vto != null && vto.isAlive) {
            layoutListener?.let { vto.removeOnGlobalLayoutListener(it) }
            scrollListener?.let { vto.removeOnScrollChangedListener(it) }
        }
        layoutListener = null
        scrollListener = null
    }

    private fun registerReceivers(activity: Activity) {
        val appCtx = activity.applicationContext

        val cmdReceiver = DebugCommandReceiver(
            onDumpTree = {
                mainHandler.post {
                    val decor = trackedDecorRef?.get()
                    if (decor != null) {
                        ViewTreeDumper.dumpDecorHierarchy(appCtx, decor, overlayView)
                    } else {
                        Log.w(ConfigKeys.DUMP_LOG_TAG, "No active launcher DecorView to dump.")
                    }
                }
            },
            onRefreshShelves = {
                mainHandler.post {
                    performShelfScan()
                    Log.i(ConfigKeys.LOG_TAG, "Forced shelf refresh via broadcast.")
                }
            },
            onClearSnow = {
                mainHandler.post {
                    overlayView?.clearAllSnow()
                    Log.i(ConfigKeys.LOG_TAG, "Cleared all snow via broadcast.")
                }
            }
        )
        debugReceiver = cmdReceiver
        val debugFilter = IntentFilter().apply {
            addAction(ConfigKeys.ACTION_DUMP_VIEW_TREE)
            addAction(ConfigKeys.ACTION_REFRESH_SHELVES)
            addAction(ConfigKeys.ACTION_CLEAR_SNOW)
        }
        try {
            appCtx.registerReceiver(cmdReceiver, debugFilter, Context.RECEIVER_EXPORTED)
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "Failed to register DebugCommandReceiver", t)
        }

        val scrReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        isScreenInteractive = false
                        syncActiveState()
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                        isScreenInteractive = true
                        syncActiveState()
                    }
                }
            }
        }
        screenReceiver = scrReceiver
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            appCtx.registerReceiver(scrReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED)
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "Failed to register screen state receiver", t)
        }
    }

    private fun unregisterReceivers(activity: Activity?) {
        val appCtx = activity?.applicationContext ?: return
        debugReceiver?.let {
            runCatching { appCtx.unregisterReceiver(it) }
        }
        screenReceiver?.let {
            runCatching { appCtx.unregisterReceiver(it) }
        }
        debugReceiver = null
        screenReceiver = null
    }

    private fun shouldRenderActive(): Boolean {
        return config.enabled && isResumed && hasWindowFocus && isScreenInteractive && overlayView != null
    }

    private fun syncActiveState() {
        val active = shouldRenderActive()
        val overlay = overlayView
        if (overlay != null) {
            overlay.visibility = if (config.enabled) View.VISIBLE else View.GONE
            overlay.setSimulationActive(active)
        }

        if (active) {
            sensorBridge?.start()
            mainHandler.removeCallbacks(periodicScanRunnable)
            mainHandler.postDelayed(periodicScanRunnable, PERIODIC_SCAN_INTERVAL_MS)
        } else {
            sensorBridge?.stop()
            mainHandler.removeCallbacks(periodicScanRunnable)
            mainHandler.removeCallbacks(throttledScanRunnable)
            scanPending = false
        }
    }

    private fun scheduleThrottledScan(immediate: Boolean) {
        if (immediate) {
            mainHandler.removeCallbacks(throttledScanRunnable)
            scanPending = false
            performShelfScan()
            return
        }
        if (scanPending) return
        scanPending = true
        mainHandler.postDelayed(throttledScanRunnable, THROTTLED_SCAN_DEBOUNCE_MS)
    }

    private fun performShelfScan() {
        val decor = trackedDecorRef?.get() ?: return
        val overlay = overlayView ?: return
        if (!decor.isAttachedToWindow || decor.width <= 0 || decor.height <= 0) return

        // Keep SnowOverlayView on top of dynamically added launcher overlays if needed
        if (decor.indexOfChild(overlay) != decor.childCount - 1) {
            overlay.bringToFront()
        }

        val shelves = shelfDetector.detectShelves(decor, overlay, config)
        overlay.updateDetectedShelves(shelves)
    }

    private fun isExcludedActivity(activity: Activity, cfg: SnowConfig): Boolean {
        val nameLower = activity.javaClass.name.lowercase()
        for (token in cfg.excludedActivityTokens) {
            if (token.isNotEmpty() && nameLower.contains(token)) {
                return true
            }
        }
        return false
    }

    companion object {
        private const val OVERLAY_VIEW_TAG = "OriginSnowOverlayViewTag"
        private const val PERIODIC_SCAN_INTERVAL_MS = 750L
        private const val THROTTLED_SCAN_DEBOUNCE_MS = 120L
    }
}
