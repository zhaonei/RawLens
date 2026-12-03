// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package com.matthew.rawlens

/**
 * Developed-still container selected for capture output. JPEG is the legacy
 * 8-bit path (libjpeg-turbo / platform Ultra HDR); JXL encodes the same
 * AgX develop through [NativeJxlEncoder] at up to 16-bit integer (plus
 * 16/32-bit float) honoring [JxlOutputSettings].
 *
 * Orthogonal to [CaptureFormat], which pairs "a developed still" with DNG:
 * `includesJpeg` still means "save a developed still", whichever container
 * holds it. Frozen with the shutter press like every other output choice.
 */
enum class DevelopedFormat(
    val label: String,
    /** Short status/badge token. */
    val token: String,
    val extension: String
) {
    JPEG("JPEG", "JPG", "jpg"),
    JXL("JXL", "JXL", "jxl"),
    /** 10-bit HEVC in HEIF: Display P3, sRGB transfer, EXIF included. */
    HEIF("HEIF", "HEIF", "heic");

    fun next(): DevelopedFormat = entries[(ordinal + 1) % entries.size]

    /** False when this container's native encoder is not bundled (F-Droid builds). */
    val isAvailable: Boolean
        get() = when (this) {
            JPEG -> true
            JXL -> NativeJxlEncoder.isAvailable()
            HEIF -> NativeHeifEncoder.isAvailable()
        }

    /** Badge pairing with DNG, mirroring the CaptureFormat badge contract. */
    fun badgeLabel(includesDng: Boolean): String =
        if (includesDng) "$label + DNG" else label

    companion object {
        fun fromPreference(value: String?): DevelopedFormat =
            entries.firstOrNull { it.name == value } ?: JPEG
    }
}
