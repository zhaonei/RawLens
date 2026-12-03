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
) {
    fun bounded(): MotionPhotoSettings = copy(seconds = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS))

    fun save(editor: SharedPreferences.Editor): SharedPreferences.Editor = bounded().let {
        editor.putBoolean(KEY_ENABLED, it.enabled).putInt(KEY_SECONDS, it.seconds)
    }

    companion object {
        const val KEY_ENABLED = "motion_photo_enabled"
        const val KEY_SECONDS = "motion_photo_seconds"
        const val MIN_SECONDS = 4
        const val MAX_SECONDS = 6
        const val DEFAULT_SECONDS = 4
        val DURATIONS = (MIN_SECONDS..MAX_SECONDS).toList()

        fun read(prefs: SharedPreferences): MotionPhotoSettings = MotionPhotoSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            seconds = prefs.getInt(KEY_SECONDS, DEFAULT_SECONDS),
        ).bounded()
    }
}
