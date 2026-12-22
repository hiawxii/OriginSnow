package com.originsnow.engine

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.util.Log
import com.originsnow.config.ConfigKeys
import kotlin.math.sqrt

/**
 * Hardware-friendly tilt and shake listener using fused TYPE_GRAVITY and TYPE_LINEAR_ACCELERATION
 * sensors (with automatic TYPE_ACCELEROMETER fallback when either virtual sensor is unavailable).
 * Registered strictly while the launcher is resumed and focused; unregistered immediately on pause.
 */
class MotionSensorBridge(
    context: Context,
    private val onTiltChanged: (Float) -> Unit,
    private val onShakeDetected: () -> Unit
) : SensorEventListener {

    private val sensorManager: SensorManager? =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private val gravitySensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val linearAccelSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val fallbackAccelSensor: Sensor? =
        if (gravitySensor == null || linearAccelSensor == null) {
            sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        } else {
            null
        }

    private var isRunning = false
    private var smoothedTiltX = 0f

    // Low-pass gravity estimate when falling back to raw accelerometer
    private var estGravX = 0f
    private var estGravY = 0f
    private var estGravZ = SensorManager.GRAVITY_EARTH

    // Shake detection state (zero-allocation)
    private var lastShakeTriggerMs = 0L
    private var lastPeakMs = 0L
    private var peakCount = 0

    fun start() {
        if (isRunning) return
        val sm = sensorManager ?: return

        try {
            var registeredAny = false
            if (gravitySensor != null) {
                registeredAny = sm.registerListener(
                    this,
                    gravitySensor,
                    SensorManager.SENSOR_DELAY_GAME
                ) || registeredAny
            }
            if (linearAccelSensor != null) {
                registeredAny = sm.registerListener(
                    this,
                    linearAccelSensor,
                    SensorManager.SENSOR_DELAY_GAME
                ) || registeredAny
            }
            if ((gravitySensor == null || linearAccelSensor == null) && fallbackAccelSensor != null) {
                registeredAny = sm.registerListener(
                    this,
                    fallbackAccelSensor,
                    SensorManager.SENSOR_DELAY_GAME
                ) || registeredAny
            }
            isRunning = registeredAny
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "Failed to start MotionSensorBridge", t)
            isRunning = false
        }
    }

    fun stop() {
        if (!isRunning) return
        try {
            sensorManager?.unregisterListener(this)
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "Failed to stop MotionSensorBridge", t)
        } finally {
            isRunning = false
            smoothedTiltX = 0f
            peakCount = 0
            onTiltChanged(0f)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || !isRunning) return
        val values = event.values
        if (values.size < 3) return

        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                updateTiltFromGravityX(values[0])
            }

            Sensor.TYPE_LINEAR_ACCELERATION -> {
                evaluateLinearShake(values[0], values[1], values[2])
            }

            Sensor.TYPE_ACCELEROMETER -> {
                val ax = values[0]
                val ay = values[1]
                val az = values[2]
                estGravX = GRAVITY_LPF_ALPHA * estGravX + (1f - GRAVITY_LPF_ALPHA) * ax
                estGravY = GRAVITY_LPF_ALPHA * estGravY + (1f - GRAVITY_LPF_ALPHA) * ay
                estGravZ = GRAVITY_LPF_ALPHA * estGravZ + (1f - GRAVITY_LPF_ALPHA) * az

                if (gravitySensor == null) {
                    updateTiltFromGravityX(estGravX)
                }
                if (linearAccelSensor == null) {
                    evaluateLinearShake(ax - estGravX, ay - estGravY, az - estGravZ)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }

    private fun updateTiltFromGravityX(gravityX: Float) {
        // Tilting phone right yields negative gravityX in portrait -> positive screen rightward drift
        val rawNorm = (-gravityX / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f)
        smoothedTiltX = smoothedTiltX * 0.82f + rawNorm * 0.18f
        onTiltChanged(smoothedTiltX)
    }

    private fun evaluateLinearShake(lx: Float, ly: Float, lz: Float) {
        val magnitude = sqrt(lx * lx + ly * ly + lz * lz)
        if (magnitude < SHAKE_THRESHOLD_MPS2) return

        val now = SystemClock.uptimeMillis()
        if (now - lastShakeTriggerMs < SHAKE_COOLDOWN_MS) return

        if (now - lastPeakMs <= SHAKE_PEAK_WINDOW_MS) {
            peakCount++
        } else {
            peakCount = 1
        }
        lastPeakMs = now

        if (peakCount >= REQUIRED_SHAKE_PEAKS || magnitude >= STRONG_SINGLE_SHAKE_MPS2) {
            peakCount = 0
            lastShakeTriggerMs = now
            onShakeDetected()
        }
    }

    companion object {
        private const val GRAVITY_LPF_ALPHA = 0.84f
        private const val SHAKE_THRESHOLD_MPS2 = 12.5f
        private const val STRONG_SINGLE_SHAKE_MPS2 = 21.0f
        private const val SHAKE_PEAK_WINDOW_MS = 450L
        private const val SHAKE_COOLDOWN_MS = 1200L
        private const val REQUIRED_SHAKE_PEAKS = 2
    }
}
