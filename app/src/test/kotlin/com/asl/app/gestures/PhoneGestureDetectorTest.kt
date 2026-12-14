package com.asl.app.gestures

import com.asl.app.caption.CaptionEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneGestureDetectorTest {
    @Test
    fun faceUpAndFaceDownRequireStableOrientation() {
        val detector = PhoneGestureDetector()
        var timestamp = 0L

        assertNull(detector.onAcceleration(0f, 9.81f, 0f, timestamp))
        repeat(10) {
            timestamp += 50
            assertNull(detector.onAcceleration(0f, 9.81f, 0f, timestamp))
        }
        var action: PhoneGestureAction? = null
        repeat(20) {
            timestamp += 50
            action = detector.onAcceleration(0f, 0f, 9.81f, timestamp) ?: action
        }
        assertEquals(PhoneGestureAction.INSERT_SPACE, action)

        action = null
        repeat(30) {
            timestamp += 50
            action = detector.onAcceleration(0f, 0f, -9.81f, timestamp) ?: action
        }
        assertEquals(PhoneGestureAction.DELETE_LAST, action)
    }

    @Test
    fun startingFaceUpDoesNotInsertSpaceUntilPhoneMovesAndReturns() {
        val detector = PhoneGestureDetector()
        var timestamp = 0L

        assertNull(detector.onAcceleration(0f, 0f, 9.81f, timestamp))
        repeat(20) {
            timestamp += 50
            assertNull(detector.onAcceleration(0f, 0f, 9.81f, timestamp))
        }
    }

    @Test
    fun simulatorUsesTheSameDetectorForAllThreeActions() {
        val detector = PhoneGestureDetector()

        assertEquals(
            PhoneGestureAction.INSERT_SPACE,
            GestureSensorSimulator.faceUp(detector, 0),
        )
        assertEquals(
            PhoneGestureAction.DELETE_LAST,
            GestureSensorSimulator.faceDown(detector, 5_000),
        )
        assertEquals(
            PhoneGestureAction.CLEAR,
            GestureSensorSimulator.shake(detector, 10_000),
        )
    }

    @Test
    fun oneShakePeakDoesNotClearCaption() {
        val detector = PhoneGestureDetector()
        var timestamp = 0L

        repeat(24) {
            detector.onAcceleration(0f, 9.81f, 0f, timestamp)
            timestamp += 50
        }
        repeat(8) {
            assertNull(detector.onAcceleration(32f, 9.81f, 0f, timestamp))
            timestamp += 50
        }
        repeat(10) {
            assertNull(detector.onAcceleration(0f, 9.81f, 0f, timestamp))
            timestamp += 50
        }
    }

    @Test
    fun captionEditorAppliesSpaceDeleteClearAndLengthLimit() {
        assertEquals("", CaptionEditor.insertSpace(""))
        assertEquals("HI ", CaptionEditor.insertSpace("HI"))
        assertEquals("HI ", CaptionEditor.insertSpace("HI "))
        assertEquals("HI", CaptionEditor.deleteLast("HI "))
        assertEquals("", CaptionEditor.deleteLast(""))
        assertEquals("", CaptionEditor.clear())
        assertEquals(
            "HI ",
            CaptionEditor.applyGesture("HI", PhoneGestureAction.INSERT_SPACE),
        )
        assertEquals(
            "HI",
            CaptionEditor.applyGesture("HI ", PhoneGestureAction.DELETE_LAST),
        )
        assertEquals("", CaptionEditor.applyGesture("HI", PhoneGestureAction.CLEAR))
        assertEquals(400, CaptionEditor.append("", "A".repeat(450)).length)
    }
}
