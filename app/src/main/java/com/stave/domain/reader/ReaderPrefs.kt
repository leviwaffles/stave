package com.stave.domain.reader

import android.view.KeyEvent

enum class TurnStyle(val label: String) { SLIDE("Slide"), FADE("Fade"), CURL("Curl"), INSTANT("Instant") }

/** One page or two side by side. AUTO shows two in landscape. */
enum class SpreadMode(val label: String) { AUTO("Auto"), SINGLE("One page"), DOUBLE("Two pages") }

/** How pages are tinted: as printed, inverted for dark stages, or warm paper. */
enum class DisplayMode(val label: String) { NORMAL("Normal"), DARK("Dark"), SEPIA("Sepia") }

/** What the front camera watches for in hands-free mode. */
enum class FaceGesture(val label: String) { TILT("Head tilt"), WINK("Wink") }

data class ReaderPrefs(
    val turnStyle: TurnStyle = TurnStyle.SLIDE,
    val spreadMode: SpreadMode = SpreadMode.AUTO,
    val halfPageTurns: Boolean = false,
    val tapToTurn: Boolean = true,
    val volumeKeysTurn: Boolean = false,
    val nextKeys: Set<Int> = DefaultNextKeys,
    val prevKeys: Set<Int> = DefaultPrevKeys,
    val displayMode: DisplayMode = DisplayMode.NORMAL,
    val handsFree: Boolean = false,
    val faceGesture: FaceGesture = FaceGesture.TILT,
    /** 0 = needs a big, deliberate gesture; 1 = reacts to small movements. */
    val faceSensitivity: Float = 0.5f,
) {
    companion object {
        /** What page-turner pedals send: most act as a keyboard with arrows or page keys. */
        val DefaultNextKeys = setOf(
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_NEXT,
        )
        val DefaultPrevKeys = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        )
    }
}

/** Readable key names for the pedal settings ("Right arrow", "Page down"). */
fun keyName(code: Int): String = when (code) {
    KeyEvent.KEYCODE_DPAD_RIGHT -> "Right arrow"
    KeyEvent.KEYCODE_DPAD_LEFT -> "Left arrow"
    KeyEvent.KEYCODE_DPAD_UP -> "Up arrow"
    KeyEvent.KEYCODE_DPAD_DOWN -> "Down arrow"
    KeyEvent.KEYCODE_PAGE_DOWN -> "Page down"
    KeyEvent.KEYCODE_PAGE_UP -> "Page up"
    KeyEvent.KEYCODE_SPACE -> "Space"
    KeyEvent.KEYCODE_ENTER -> "Enter"
    KeyEvent.KEYCODE_DEL -> "Backspace"
    KeyEvent.KEYCODE_MEDIA_NEXT -> "Media next"
    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "Media previous"
    KeyEvent.KEYCODE_VOLUME_UP -> "Volume up"
    KeyEvent.KEYCODE_VOLUME_DOWN -> "Volume down"
    else -> KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}
