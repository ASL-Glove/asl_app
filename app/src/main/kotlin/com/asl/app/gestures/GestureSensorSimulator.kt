package com.asl.app.gestures

object GestureSensorSimulator {
    private const val SAMPLE_INTERVAL_MS = 50L

    fun faceUp(detector: PhoneGestureDetector, startTimeMs: Long): PhoneGestureAction? =
        simulateOrientation(detector, startTimeMs, 9.81f)

    fun faceDown(detector: PhoneGestureDetector, startTimeMs: Long): PhoneGestureAction? =
        simulateOrientation(detector, startTimeMs, -9.81f)

    fun shake(detector: PhoneGestureDetector, startTimeMs: Long): PhoneGestureAction? {
        var timestamp = startTimeMs
        repeat(24) {
            detector.onAcceleration(0f, 9.81f, 0f, timestamp)
            timestamp += SAMPLE_INTERVAL_MS
        }

        var action: PhoneGestureAction? = null
        repeat(8) {
            action = detector.onAcceleration(32f, 9.81f, 0f, timestamp) ?: action
            timestamp += SAMPLE_INTERVAL_MS
        }
        repeat(10) {
            action = detector.onAcceleration(0f, 9.81f, 0f, timestamp) ?: action
            timestamp += SAMPLE_INTERVAL_MS
        }
        repeat(8) {
            action = detector.onAcceleration(-32f, 9.81f, 0f, timestamp) ?: action
            timestamp += SAMPLE_INTERVAL_MS
        }
        return action
    }

    private fun simulateOrientation(
        detector: PhoneGestureDetector,
        startTimeMs: Long,
        gravityZ: Float,
    ): PhoneGestureAction? {
        var timestamp = startTimeMs
        var action: PhoneGestureAction? = null

        repeat(24) {
            action = detector.onAcceleration(0f, 9.81f, 0f, timestamp) ?: action
            timestamp += SAMPLE_INTERVAL_MS
        }
        repeat(40) {
            action = detector.onAcceleration(0f, 0f, gravityZ, timestamp) ?: action
            timestamp += SAMPLE_INTERVAL_MS
        }
        return action
    }
}
