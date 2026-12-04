// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.content.SharedPreferences

/**
 * Motion photo (live picture): a full-resolution still plus a short 10-bit HEVC
 * clip captured from the viewfinder ring buffer around the shutter.
 *
 * The window is deliberately long (4-6 s) because the fork's ring is written by
 * the same preview pass that draws the viewfinder; a longer window costs only
 * encoder output memory, not extra capture work.
 */
data class MotionPhotoSettings(
    val enabled: Boolean = false,
    /** Window length in seconds, clamped to [MIN_SECONDS]..[MAX_SECONDS]. */
    val seconds: Int = DEFAULT_SECONDS,
    /** Clip long edge: 1920 (1080p), 2560 (1440p) or 3840 (4K). */
    val longEdge: Int = 2560,
    /** 30 or 60. The encoder falls back to the highest rate it advertises. */
    val fps: Int = 60,
) {
    fun bounded(): MotionPhotoSettings = copy(
        seconds = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS),
        longEdge = when {
            longEdge >= 3840 -> 3840
            longEdge >= 2560 -> 2560
            else -> 1920
        },
        fps = if (fps == 60) 60 else 30,
    )

    fun save(editor: SharedPreferences.Editor): SharedPreferences.Editor = bounded().let {
        editor.putBoolean(KEY_ENABLED, it.enabled).putInt(KEY_SECONDS, it.seconds)
            .putInt(KEY_LONG_EDGE, it.longEdge).putInt(KEY_FPS, it.fps)
    }

    /** Encoding resolution for a 4:3 clip: 1920x1440, 2560x1920 or 3840x2880. */
    val clipSize: Pair<Int, Int>
        get() = when {
            longEdge >= 3840 -> 3840 to 2880
            longEdge >= 2560 -> 2560 to 1920
            else -> 1920 to 1440
        }

    companion object {
        const val KEY_ENABLED = "motion_photo_enabled"
        const val KEY_SECONDS = "motion_photo_seconds"
        const val KEY_LONG_EDGE = "motion_photo_long_edge"
        const val KEY_FPS = "motion_photo_fps"
        const val MIN_SECONDS = 3
        const val MAX_SECONDS = 6
        const val DEFAULT_SECONDS = 3
        val DURATIONS = (MIN_SECONDS..MAX_SECONDS).toList()

        fun read(prefs: SharedPreferences): MotionPhotoSettings = MotionPhotoSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            seconds = prefs.getInt(KEY_SECONDS, DEFAULT_SECONDS),
            longEdge = prefs.getInt(KEY_LONG_EDGE, 2560),
            fps = prefs.getInt(KEY_FPS, 60),
        ).bounded()
    }
}
