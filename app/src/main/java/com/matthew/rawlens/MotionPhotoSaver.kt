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

/** Files a press produced: the HEVC clip and its indexed GIF companion. */
internal data class MotionPhotoClip(val video: File, val gif: File?)

/**
 * Joins the clip written by [MotionPhotoRing] to the still saved just before it.
 *
 * Three artifacts leave the app, because no single one is read everywhere:
 * a sibling MP4 (every social app accepts a video), a GIF beside the still
 * (gallery 动图, e.g. vivo/Xiaomi, and chat apps), and — for JPEG — the MP4
 * appended behind an XMP block so motion-aware galleries read one moving still.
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
        clip: Future<MotionPhotoClip>,
        captureTimeMillis: Long,
        embedJpeg: Boolean,
    ) {
        val motion = clip.await() ?: return
        try {
            if (embedJpeg) embedJpeg(context, still, motion.video)
            val (name, path) = targetInfo(context, still) ?: return
            publishVideo(context, motion.video, name, path, captureTimeMillis)
            motion.gif?.let { publishGif(context, it, name, path, captureTimeMillis) }
        } finally {
            motion.video.delete()
            motion.gif?.delete()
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

    private fun publishVideo(
        context: Context,
        clip: File,
        stillName: String,
        path: String,
        captureTimeMillis: Long,
    ) {
        runCatching {
            val resolver = context.contentResolver
            val videoName = stillName.substringBeforeLast('.') + ".mp4"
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

    private fun publishGif(
        context: Context,
        gif: File,
        stillName: String,
        path: String,
        captureTimeMillis: Long,
    ) {
        runCatching {
            val resolver = context.contentResolver
            val gifName = stillName.substringBeforeLast('.') + ".gif"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, gifName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/gif")
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.DATE_TAKEN, captureTimeMillis)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val target = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
            try {
                resolver.openOutputStream(target, "w")?.use { output ->
                    gif.inputStream().use { it.copyTo(output) }
                } ?: error("Could not open motion GIF output")
                resolver.update(
                    target,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null, null
                )
                Log.i(LOG_TAG, "Motion photo gif $path$gifName clip=${gif.length()}B")
            } catch (failure: Exception) {
                runCatching { resolver.delete(target, null, null) }
                throw failure
            }
        }.onFailure { Log.w(LOG_TAG, "Motion photo gif save failed", it) }
    }

    private fun targetInfo(context: Context, still: Uri): Pair<String, String>? {
        var displayName: String? = null
        var relativePath: String? = null
        context.contentResolver.query(
            still,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                displayName = cursor.getString(0)
                relativePath = cursor.getString(1)
            }
        }
        val name = displayName ?: return null
        return name to (relativePath ?: "DCIM/RawLens/")
    }

    private fun Future<MotionPhotoClip>.await(): MotionPhotoClip? = try {
        get(CLIP_TIMEOUT_MS, TimeUnit.MILLISECONDS)?.takeIf { it.video.isFile && it.video.length() > 0 }
    } catch (_: Exception) {
        null
    }
}
