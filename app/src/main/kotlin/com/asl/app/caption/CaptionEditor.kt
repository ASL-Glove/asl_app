package com.asl.app.caption

import com.asl.app.gestures.PhoneGestureAction

object CaptionEditor {
    const val MAX_CAPTION_CHARS = 400

    fun append(caption: String, text: String): String = limit(caption + text)

    fun limit(caption: String): String = caption.takeLast(MAX_CAPTION_CHARS)

    fun insertSpace(caption: String): String =
        if (caption.isEmpty() || caption.endsWith(' ')) caption else append(caption, " ")

    fun deleteLast(caption: String): String =
        if (caption.isEmpty()) caption else caption.dropLast(1)

    fun clear(): String = ""

    fun applyGesture(caption: String, action: PhoneGestureAction): String =
        when (action) {
            PhoneGestureAction.INSERT_SPACE -> insertSpace(caption)
            PhoneGestureAction.DELETE_LAST -> deleteLast(caption)
            PhoneGestureAction.CLEAR -> clear()
        }
}
