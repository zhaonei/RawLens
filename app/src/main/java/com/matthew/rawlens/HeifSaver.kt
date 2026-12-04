// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CaptureResult
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import java.io.IOException

/**
 * Pending-MediaStore HEIF writer. Mirrors [JxlSaver]: the developed 16-bit
 * frame keeps the same tone map and metadata contract, only the container
 * changes (HEVC Main10 in HEIF, Display P3, sRGB transfer).
 */
class HeifSaver(private val context: Context) {
    @Throws(IOException::class)
    fun save(
        developed: DevelopedJxl,
        metadata: RawFrameMetadata,
        result: CaptureResult?,
        captureTimeMillis: Long = System.currentTimeMillis(),
        typeSuffix: String? = null,
        gps: GpsLocation? = null,
        subfolder: String? = null,
        sourceCamera: Pair<String?, String?>? = null,
        quality: Int = 90,
        displayP3: Boolean = false,
        onPublished: ((Uri) -> Unit)? = null,
    ): String = developed.use {
        val startedAt = SystemClock.elapsedRealtime()
        val displayName = CaptureFileNames.fileName(captureTimeMillis, typeSuffix, EXTENSION)
        if (subfolder != null) BurstSidecar.requireSubfolder(subfolder)
        val relativePath = if (subfolder != null) "DCIM/RawLens/$subfolder" else "DCIM/RawLens"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, MIME_TYPE)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.DATE_TAKEN, captureTimeMillis)
            put(MediaStore.Images.Media.ORIENTATION, JxlSaver.exifOrientationDegrees(metadata.exifOrientation))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = insertPendingOutput(values, subfolder)
        try {
            val boxes = JxlMetadataBoxes.build(
                metadata = metadata,
                awbAuto = result?.get(CaptureResult.CONTROL_AWB_MODE)?.let {
                    it == CaptureResult.CONTROL_AWB_MODE_AUTO
                },
                captureTimeMillis = captureTimeMillis,
                displayP3 = displayP3,
                gps = gps,
                make = if (sourceCamera == null) Build.MANUFACTURER else sourceCamera.first.orEmpty(),
                model = if (sourceCamera == null) Build.MODEL else sourceCamera.second.orEmpty(),
                hdrPq = false,
                outputWidth = developed.width,
                outputHeight = developed.height,
            )
            resolver.openFileDescriptor(uri, "rw")?.use { descriptor ->
                NativeHeifEncoder.encode(
                    developed.halfRgba, developed.width, developed.height,
                    quality.coerceIn(1, 100), boxes.exif, descriptor,
                    displayP3, metadata.exifOrientation
                )
            } ?: throw IOException("Could not open HEIF output descriptor")
            val encodedAt = SystemClock.elapsedRealtime()

            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) != 1) {
                throw IOException("Could not publish pending HEIF media entry")
            }
            onPublished?.invoke(uri)
            Log.i(
                LOG_TAG,
                "HEIF save ${developed.width}x${developed.height} q=$quality " +
                    "encode=${encodedAt - startedAt}ms publish=${SystemClock.elapsedRealtime() - encodedAt}ms"
            )
            removeSiblingJpeg(displayName, relativePath)
            return displayName
        } catch (failure: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw failure
        }
    }

    /**
     * HEIF capture writes exactly one still. Some gallery/tooling paths still
     * materialise a same-named JPEG next to it (legacy thumbnail/preview file);
     * drop that sibling so one press never leaves two images. Only an exact
     * display-name match in the same folder is removed.
     */
    private fun removeSiblingJpeg(displayName: String, relativePath: String) {
        val jpegName = displayName.substringBeforeLast('.') + ".jpg"
        runCatching {
            val resolver = context.contentResolver
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(jpegName, relativePath.ensureTrailingSlash()),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    resolver.delete(
                        android.content.ContentUris.withAppendedId(collection, id), null, null
                    )
                    Log.i(LOG_TAG, "Removed sibling JPEG $jpegName in $relativePath")
                }
            }
        }
    }

    private fun String.ensureTrailingSlash(): String = if (endsWith("/")) this else "$this/"

    private fun insertPendingOutput(values: ContentValues, subfolder: String?): Uri {
        val resolver = context.contentResolver
        val uri = try {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        } catch (failure: IllegalArgumentException) {
            if (failure.message != "Unsupported MIME type $MIME_TYPE") throw failure
            val relativePath = if (subfolder != null) "Download/RawLens/$subfolder" else "Download/RawLens"
            val downloadValues = ContentValues(values).apply {
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                remove(MediaStore.Images.Media.ORIENTATION)
            }
            Log.i(LOG_TAG, "MediaStore Images rejected $MIME_TYPE; saving to $relativePath")
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, downloadValues)
        }
        return uri ?: throw IOException("Could not create pending HEIF media entry")
    }

    companion object {
        private const val LOG_TAG = "HeifSaver"
        private const val EXTENSION = "heic"
        private const val MIME_TYPE = "image/heic"
    }
}
