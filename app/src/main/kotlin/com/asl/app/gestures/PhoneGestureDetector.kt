package com.asl.app.gestures

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

enum class PhoneGestureAction {
    INSERT_SPACE,
    DELETE_LAST,
    CLEAR,
}

class PhoneGestureDetector(
    private val orientationThreshold: Float = 7.5f,
    private val orientationDwellMs: Long = 350,
    private val shakeThreshold: Float = 12f,
    private val shakePairWindowMs: Long = 900,
    private val shakeCooldownMs: Long = 1_500,
) {
    private enum class Orientation {
        UNKNOWN,
        NEUTRAL,
        FACE_UP,
        FACE_DOWN,
    }

    private data class ShakePeak(val axis: Int, val sign: Int, val timestampMs: Long)

    private var gravity = FloatArray(3)
    private var hasGravity = false
    private var lastTimestampMs: Long? = null
    private var candidateOrientation = Orientation.UNKNOWN
    private var candidateSinceMs = 0L
    private var stableOrientation = Orientation.UNKNOWN
    private var shakeArmed = true
    private var previousShakePeak: ShakePeak? = null
    private var lastShakeMs = Long.MIN_VALUE

    fun onAcceleration(x: Float, y: Float, z: Float, timestampMs: Long): PhoneGestureAction? {
        val sample = floatArrayOf(x, y, z)
        if (!hasGravity) {
            gravity = sample.copyOf()
            hasGravity = true
            lastTimestampMs = timestampMs
            candidateOrientation = orientationFor(z)
            candidateSinceMs = timestampMs
            stableOrientation = candidateOrientation
            return null
        }

        val elapsedMs = (timestampMs - (lastTimestampMs ?: timestampMs)).coerceAtLeast(0L)
        lastTimestampMs = timestampMs
        val alpha = exp(-elapsedMs.toFloat() / GRAVITY_TIME_CONSTANT_MS)
        val linear = FloatArray(3)
        for (axis in 0..2) {
            gravity[axis] = alpha * gravity[axis] + (1f - alpha) * sample[axis]
            linear[axis] = sample[axis] - gravity[axis]
        }

        val orientationAction = updateOrientation(orientationFor(gravity[2]), timestampMs)
        return orientationAction ?: detectShake(linear, timestampMs)
    }

    private fun updateOrientation(
        observed: Orientation,
        timestampMs: Long,
    ): PhoneGestureAction? {
        if (observed != candidateOrientation) {
            candidateOrientation = observed
            candidateSinceMs = timestampMs
        }
        if (observed == stableOrientation || timestampMs - candidateSinceMs < orientationDwellMs) {
            return null
        }

        stableOrientation = observed
        return when (observed) {
            Orientation.FACE_UP -> PhoneGestureAction.INSERT_SPACE
            Orientation.FACE_DOWN -> PhoneGestureAction.DELETE_LAST
            Orientation.UNKNOWN, Orientation.NEUTRAL -> null
        }
    }

    private fun detectShake(linear: FloatArray, timestampMs: Long): PhoneGestureAction? {
        val magnitude =
            sqrt(linear[0] * linear[0] + linear[1] * linear[1] + linear[2] * linear[2])
        if (magnitude < shakeThreshold * SHAKE_REARM_RATIO) {
            shakeArmed = true
        }
        if (!shakeArmed || magnitude < shakeThreshold) return null
        shakeArmed = false

        val axis = (0..2).maxByOrNull { abs(linear[it]) } ?: return null
        val peak = ShakePeak(axis, if (linear[axis] >= 0f) 1 else -1, timestampMs)
        val previous = previousShakePeak
        previousShakePeak = peak

        val isOppositePair =
            previous != null &&
                previous.axis == peak.axis &&
                previous.sign != peak.sign &&
                timestampMs - previous.timestampMs in MIN_SHAKE_PAIR_GAP_MS..shakePairWindowMs
        if (
            isOppositePair &&
                (lastShakeMs == Long.MIN_VALUE || timestampMs - lastShakeMs >= shakeCooldownMs)
        ) {
            lastShakeMs = timestampMs
            previousShakePeak = null
            return PhoneGestureAction.CLEAR
        }
        return null
    }

    private fun orientationFor(gravityZ: Float): Orientation =
        when {
            gravityZ >= orientationThreshold -> Orientation.FACE_UP
            gravityZ <= -orientationThreshold -> Orientation.FACE_DOWN
            else -> Orientation.NEUTRAL
        }

    private companion object {
        const val GRAVITY_TIME_CONSTANT_MS = 250f
        const val SHAKE_REARM_RATIO = 0.5f
        const val MIN_SHAKE_PAIR_GAP_MS = 80L
    }
}
