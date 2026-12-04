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
 * Joins the clip written by [MotionPhotoRing] to the still that was saved just
 * before it. The JPEG keeps Google's motion-photo convention (MP4 appended
 * behind an XMP block, one MediaStore item). HEIF has no such convention the
 * gallery reads, so its clip is published as a sibling video with the still's
 * stem — the same pairing iOS Live Photos use on disk.
 *
 * Everything here is best-effort: a missing clip must never fail the still.
 */
internal object MotionPhotoSaver {
    private const val LOG_TAG = "RawLensMotion"

    /** Clip write may outlive the still save by the ring's post-window. */
    private const val CLIP_TIMEOUT_MS = 8_000L

    fun attachJpeg(context: Context, still: Uri, clip: Future<File>) {
        val file = clip.await() ?: return
        runCatching {
            val resolver = context.contentResolver
            val jpeg = resolver.openInputStream(still)?.use { it.readBytes() } ?: return
            if (jpeg.size < 2 || jpeg[0] != 0xFF.toByte() || jpeg[1] != 0xD8.toByte()) return
            val embedded = MotionPhotoJpeg.embed(jpeg, file.readBytes(), presentationTimestampUs = 0L)
            resolver.openOutputStream(still, "wt")?.use { it.write(embedded) } ?: return
            resolver.update(
                still,
                ContentValues().apply { put(MediaStore.MediaColumns.SIZE, embedded.size) },
                null, null
            )
            Log.i(LOG_TAG, "Motion photo embedded in ${still.lastPathSegment} clip=${file.length()}B")
            file.delete()
        }.onFailure { Log.w(LOG_TAG, "Motion photo embed failed", it) }
    }

    fun publishPairedVideo(context: Context, still: Uri, clip: Future<File>, captureTimeMillis: Long) {
        val file = clip.await() ?: return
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
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name.substringBeforeLast('.') + ".mp4")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.DATE_TAKEN, captureTimeMillis)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val target = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return
            try {
                resolver.openOutputStream(target, "w")?.use { output ->
                    file.inputStream().use { it.copyTo(output) }
                } ?: error("Could not open paired video output")
                resolver.update(
                    target,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null, null
                )
                Log.i(LOG_TAG, "Motion photo paired video $path${name.substringBeforeLast('.')}.mp4 clip=${file.length()}B")
                file.delete()
            } catch (failure: Exception) {
                runCatching { resolver.delete(target, null, null) }
                throw failure
            }
        }.onFailure { Log.w(LOG_TAG, "Motion photo pairing failed", it) }
    }

    private fun Future<File>.await(): File? = try {
        get(CLIP_TIMEOUT_MS, TimeUnit.MILLISECONDS)?.takeIf { it.isFile && it.length() > 0 }
    } catch (_: Exception) {
        null
    }
}
