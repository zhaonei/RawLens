// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Joins the clip written by [MotionPhotoRing] to the still saved just before it.
 *
 * Two artifacts are produced so the clip leaves the app in every form the user
 * needs: a sibling MP4 next to the still (every social app accepts a video
 * upload; neither Google Motion Photo nor Apple Live Photo survives WeChat or
 * Xiaohongshu) and, for JPEG, the same clip appended behind an XMP block so
 * Google Photos and other motion-aware galleries read one moving still.
 *
 * Everything here is best-effort: a missing clip must never fail the still.
 */
internal object MotionPhotoSaver {
    private const val LOG_TAG = "RawLensMotion"

    /** Clip write may outlive the still save by the ring's post-window. */
    private const val CLIP_TIMEOUT_MS = 8_000L

    fun publish(
        context: Context,
        still: Uri,
        clip: Future<File>,
        captureTimeMillis: Long,
        embedJpeg: Boolean,
    ) {
        val file = clip.await() ?: return
        try {
            if (embedJpeg) embedJpeg(context, still, file)
            publishVideo(context, still, file, captureTimeMillis)
        } finally {
            file.delete()
        }
    }

    private fun embedJpeg(context: Context, still: Uri, clip: File) {
        runCatching {
            val resolver = context.contentResolver
            val jpeg = resolver.openInputStream(still)?.use { it.readBytes() } ?: return
            if (jpeg.size < 2 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return
            val embedded = MotionPhotoJpeg.embed(jpeg, clip.readBytes(), presentationTimestampUs = 0L)
            resolver.openOutputStream(still, "wt")?.use { it.write(embedded) } ?: return
            resolver.update(
                still,
                ContentValues().apply { put(MediaStore.MediaColumns.SIZE, embedded.size) },
                null, null
            )
            Log.i(LOG_TAG, "Motion photo embedded in ${still.lastPathSegment} clip=${clip.length()}B")
        }.onFailure { Log.w(LOG_TAG, "Motion photo embed failed", it) }
    }

    private fun publishVideo(context: Context, still: Uri, clip: File, captureTimeMillis: Long) {
        runCatching {
            val resolver = context.contentResolver
            var displayName: String? = null
            var relativePath: String? = null
            resolver.query(
                still,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    displayName = cursor.getString(0)
                    relativePath = cursor.getString(1)
                }
            }
            val name = displayName ?: return
            val path = relativePath ?: "DCIM/RawLens/"
            val videoName = name.substringBeforeLast('.') + ".mp4"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, videoName)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.DATE_TAKEN, captureTimeMillis)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val target = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return
            try {
                resolver.openOutputStream(target, "w")?.use { output ->
                    clip.inputStream().use { it.copyTo(output) }
                } ?: error("Could not open motion video output")
                resolver.update(
                    target,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null, null
                )
                Log.i(LOG_TAG, "Motion photo video $path$videoName clip=${clip.length()}B")
            } catch (failure: Exception) {
                runCatching { resolver.delete(target, null, null) }
                throw failure
            }
        }.onFailure { Log.w(LOG_TAG, "Motion photo video save failed", it) }
    }

    private fun Future<File>.await(): File? = try {
        get(CLIP_TIMEOUT_MS, TimeUnit.MILLISECONDS)?.takeIf { it.isFile && it.length() > 0 }
    } catch (_: Exception) {
        null
    }
}
