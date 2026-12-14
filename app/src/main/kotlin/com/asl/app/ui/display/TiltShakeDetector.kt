package com.asl.app.ui.display

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import kotlin.math.asin
import kotlin.math.sqrt
import kotlin.math.abs

/**
 * Phone-side caption gestures:
 *  - quick tilt up (top edge up) and back  -> space
 *  - quick tilt down and back              -> delete last character
 *  - shake                                 -> clear
 *
 * Tilt is the elevation of the screen normal (world-up component along the device Z axis),
 * so it is independent of yaw and of which way round the phone is held. A slow-moving
 * baseline absorbs however the user normally holds the phone, and gestures are detected
 * relative to it — so it's always "tilts up 18° from your grip", not an absolute angle.
 */
class TiltShakeDetector(
    context: Context,
    private val onSpace: () -> Unit,
    private val onDelete: () -> Unit,
    private val onClear: () -> Unit,
) : SensorEventListener {

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val gravity = FloatArray(3)
    private var hasGravity = false

    /** Slow average of the resting tilt, in degrees. */
    private var baseline = Float.NaN

    private var upArmed = false
    private var downArmed = false
    private var armedAt = 0L
    private var cooldownUntil = 0L

    private var shakePeaks = 0
    private var lastPeakAt = 0L

    fun start() {
        accelerometer?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val a = event.values
        val now = event.timestamp / 1_000_000L   // ns -> ms

        if (!hasGravity) {
            gravity[0] = a[0]
            gravity[1] = a[1]
            gravity[2] = a[2]
            hasGravity = true
        } else {
            for (i in 0..2) gravity[i] += (a[i] - gravity[i]) * GRAVITY_ALPHA
        }

        detectShake(a, now)

        val norm = sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2])
        if (norm < 0.1f) return

        // +90 = screen facing the ceiling, 0 = vertical, -90 = facing the floor.
        val tiltDeg =
            Math.toDegrees(asin((gravity[2] / norm).coerceIn(-1f, 1f).toDouble())).toFloat()

        if (baseline.isNaN()) baseline = tiltDeg
        else baseline += (tiltDeg - baseline) * BASELINE_ALPHA

        detectTilt(tiltDeg - baseline, now)
    }

    private fun detectShake(a: FloatArray, now: Long) {
        // Raw magnitude, no gravity subtraction: a shake pushes ‖a‖ far from 1 g,
        // while tilting the phone leaves ‖a‖ ≈ g.
        val magnitude = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        val deviation = abs(magnitude - SensorManager.GRAVITY_EARTH)

        if (deviation < SHAKE_THRESHOLD) return
        if (now - lastPeakAt < PEAK_GAP_MS) return

        shakePeaks = if (now - lastPeakAt <= SHAKE_BURST_MS) shakePeaks + 1 else 1
        lastPeakAt = now

        if (shakePeaks >= SHAKE_PEAKS) {
            shakePeaks = 0
            upArmed = false
            downArmed = false
            cooldownUntil = now + COOLDOWN_MS
            Log.d(TAG, "gesture: clear")
            onClear()
        }
    }

    private fun detectTilt(deviation: Float, now: Long) {
        if (now < cooldownUntil) return
        if (now - lastPeakAt < SHAKE_QUIET_MS) return

        when {
            deviation > TILT_TRIGGER_DEG && !upArmed && !downArmed -> {
                upArmed = true
                armedAt = now
            }

            deviation < -TILT_TRIGGER_DEG && !upArmed && !downArmed -> {
                downArmed = true
                armedAt = now
            }
        }

        if (upArmed && deviation < TILT_RETURN_DEG) {
            upArmed = false
            if (now - armedAt <= GESTURE_WINDOW_MS) {
                cooldownUntil = now + COOLDOWN_MS
                Log.d(TAG, "gesture: space")
                onSpace()
            }
        }

        if (downArmed && deviation > -TILT_RETURN_DEG) {
            downArmed = false
            if (now - armedAt <= GESTURE_WINDOW_MS) {
                cooldownUntil = now + COOLDOWN_MS
                Log.d(TAG, "gesture: delete")
                onDelete()
            }
        }

        if ((upArmed || downArmed) && now - armedAt > GESTURE_TIMEOUT_MS) {
            upArmed = false
            downArmed = false
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val TAG = "TiltShake"
        const val GRAVITY_ALPHA = 0.85f      // ~0.1 s gravity tracking
        const val BASELINE_ALPHA = 0.01f     // ~2 s: how the phone is normally held
        const val TILT_TRIGGER_DEG = 18f     // how far a tilt must go to count
        const val TILT_RETURN_DEG = 8f       // coming back past this fires the gesture
        const val GESTURE_WINDOW_MS = 900L   // tilt-and-return must happen within this
        const val GESTURE_TIMEOUT_MS = 1_500L
        const val COOLDOWN_MS = 600L
        const val SHAKE_THRESHOLD = 12f      // |‖a‖ − g| in m/s² — a real flick is 15–40
        const val SHAKE_PEAKS = 2
        const val PEAK_GAP_MS = 80L
        const val SHAKE_BURST_MS = 800L
        const val SHAKE_QUIET_MS = 250L
    }

}
