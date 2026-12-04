// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.os.ParcelFileDescriptor
import java.io.IOException
import java.nio.ByteBuffer

/**
 * 10-bit HEIF (HEVC Main10) writer for a developed still, backed by the bundled
 * libheif + libx265 bridge. Input is [DevelopedJxl.halfRgba]: display-referred
 * RGBA half floats, so the JPEG XL develop is reused unchanged for the pixels
 * and the HEIF container only differs at the file stage.
 */
object NativeHeifEncoder {
    private val loaded: Boolean by lazy {
        runCatching { System.loadLibrary("rawLensHeif") }.isSuccess
    }

    fun isAvailable(): Boolean = loaded

    /**
     * Writes one HEIC image into [output]. [exif] is the raw little-endian TIFF
     * blob (the same one the JXL path boxes); libheif stores it as the Exif item.
     */
    @Throws(IOException::class)
    fun encode(
        rgbaHalf: ByteBuffer,
        width: Int,
        height: Int,
        quality: Int,
        exif: ByteArray,
        output: ParcelFileDescriptor,
        displayP3: Boolean,
        orientation: Int,
    ) {
        if (!loaded) throw IOException("HEIF encoder is not bundled in this build")
        val error = nativeEncode(
            rgbaHalf, width, height, quality.coerceIn(1, 100), exif, output.fd,
            displayP3, orientation
        )
        if (error != null) throw IOException(error)
    }

    private external fun nativeEncode(
        rgbaHalf: ByteBuffer,
        width: Int,
        height: Int,
        quality: Int,
        exif: ByteArray,
        fd: Int,
        displayP3: Boolean,
        orientation: Int,
    ): String?
}
