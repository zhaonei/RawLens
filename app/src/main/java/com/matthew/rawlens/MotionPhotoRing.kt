// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import android.view.Surface
import java.io.File
import java.util.ArrayDeque

/**
 * Viewfinder-tap HEVC Main10 ring buffer for motion photos.
 *
 * The viewfinder renders each preview frame into [inputSurface]; the encoder
 * keeps the last [windowUs] of encoded packets in memory, so a shutter can keep
 * roughly half the window before the press and half after without touching the
 * stills session. Only encoded packets are retained: the ring costs a few MB at
 * 1080p30, not decoded frames.
 *
 * Feed and drain happen on different threads; all packet state is guarded.
 */
class MotionPhotoRing(
    requestedWidth: Int,
    requestedHeight: Int,
    private val windowUs: Long,
    private val requestedFps: Int = 60,
) : AutoCloseable {
    /** Size/rate actually configured after the encoder probe (may be lower). */
    @Volatile
    var width: Int = requestedWidth
        private set

    @Volatile
    var height: Int = requestedHeight
        private set

    @Volatile
    var fps: Int = requestedFps
        private set
    private class Packet(val data: ByteArray, val presentationTimeUs: Long, val flags: Int)

    private val lock = Any()
    private val packets = ArrayDeque<Packet>()
    private var codec: MediaCodec? = null
    private var format: MediaFormat? = null
    private var frozenAtUs = -1L
    private var postWindowUs = 0L
    private var closed = false

    /** Encoder input; the viewfinder blits every preview frame here. */
    var inputSurface: Surface? = null
        private set

    /**
     * Starts the ring, probing down from the request until the device's HEVC encoder
     * accepts the configuration: 2K60 -> 2K30 -> 1080p60 -> 1080p30. Hardware encoders
     * commonly advertise Main10 only at 4K30, so the fallback is the norm, not an error.
     */
    fun start() {
        synchronized(lock) {
            if (codec != null || closed) return
            val attempts = buildList {
                add(width to height to fps)
                if (fps == 60) add(width to height to 30)
                if (width > 1920) add(1920 to (height * 1920 / width) to fps)
                if (width > 1920 && fps == 60) add(1920 to (height * 1920 / width) to 30)
            }.distinct()
            var started: MediaCodec? = null
            var startedSurface: Surface? = null
            for ((size, rate) in attempts) {
                val candidate = runCatching {
                    val format = MediaFormat.createVideoFormat(
                        MediaFormat.MIMETYPE_VIDEO_HEVC, size.first, size.second
                    ).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrateFor(size.first, size.second, rate))
                        setInteger(MediaFormat.KEY_FRAME_RATE, rate)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                        setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
                    }
                    val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                    encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    val surface = encoder.createInputSurface()
                    encoder.start()
                    width = size.first
                    height = size.second
                    fps = rate
                    encoder to surface
                }.getOrNull()
                if (candidate != null) {
                    started = candidate.first
                    startedSurface = candidate.second
                    break
                }
            }
            val encoder = started ?: return
            inputSurface = startedSurface
            codec = encoder
            Thread({ drain(encoder) }, "MotionPhotoDrain").apply { isDaemon = true }.start()
        }
    }

    /** Marks the shutter instant; packets stop being trimmed and the ring keeps [postUs]. */
    fun freeze(postUs: Long = windowUs / 2) {
        synchronized(lock) {
            if (frozenAtUs >= 0) return
            frozenAtUs = SystemClock.elapsedRealtimeNanos() / 1_000
            postWindowUs = postUs.coerceIn(0, windowUs)
        }
    }

    /** True once the post-shutter half of the window has been encoded. */
    fun isReady(): Boolean = synchronized(lock) {
        if (frozenAtUs < 0) return false
        val newest = packets.peekLast()?.presentationTimeUs ?: return false
        newest - frozenAtUs >= postWindowUs
    }

    /** Writes the retained packets to [target] as an MP4 (HEVC Main10, no audio). */
    fun writeClip(target: File) {
        val (format, snapshot) = synchronized(lock) {
            val trackFormat = format ?: error("Motion photo encoder produced no format")
            trackFormat to packets.toList()
        }
        if (snapshot.isEmpty()) error("Motion photo ring is empty")
        val muxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val track = muxer.addTrack(format)
            muxer.start()
            val buffer = MediaCodec.BufferInfo()
            for (packet in snapshot) {
                buffer.set(0, packet.data.size, packet.presentationTimeUs, packet.flags)
                muxer.writeSampleData(track, java.nio.ByteBuffer.wrap(packet.data), buffer)
            }
            muxer.stop()
        } finally {
            runCatching { muxer.release() }
        }
    }

    private fun drain(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val index = encoder.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized(lock) {
                        format = encoder.outputFormat
                        trim()
                    }
                    continue
                }
                if (index < 0) continue
                if (info.size > 0) {
                    val buffer = encoder.getOutputBuffer(index) ?: continue
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val data = ByteArray(info.size)
                    buffer.get(data)
                    synchronized(lock) {
                        packets.addLast(Packet(data, info.presentationTimeUs, info.flags))
                        trim()
                    }
                }
                encoder.releaseOutputBuffer(index, false)
            }
        } catch (_: IllegalStateException) {
            // stop()/close() released the codec under the drain thread.
        }
    }

    private fun trim() {
        if (frozenAtUs < 0) {
            val cutoff = (packets.peekLast()?.presentationTimeUs ?: return) - windowUs
            while (packets.isNotEmpty() && packets.peekFirst().presentationTimeUs < cutoff) {
                packets.removeFirst()
            }
        } else {
            val cutoff = frozenAtUs - (windowUs - postWindowUs)
            while (packets.isNotEmpty() && packets.peekFirst().presentationTimeUs < cutoff) {
                packets.removeFirst()
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        val encoder = codec
        codec = null
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        runCatching { inputSurface?.release() }
        inputSurface = null
        synchronized(lock) { packets.clear() }
    }

    companion object {

        fun bitrateFor(width: Int, height: Int, fps: Int = 60): Int =
            (width.toLong() * height * fps * 0.12).toInt().coerceIn(8_000_000, 160_000_000)
    }
}
