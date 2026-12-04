// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import java.io.File
import java.io.OutputStream
import java.util.Arrays

/**
 * Animated GIF writer for motion photos. Galleries that ignore Google Motion
 * Photo or Apple Live Photo still play a GIF (vivo/Xiaomi galleries treat it as
 * 动图), so a small indexed clip is published beside the still.
 *
 * Frames arrive already quantised to the fixed 6×6×6 palette [paletteIndex]:
 * per-frame colour reduction would cost more than the LZW pass itself.
 */
internal object MotionPhotoGif {
    private const val LEVELS = 6
    const val PALETTE_SIZE = LEVELS * LEVELS * LEVELS

    /** Maps an 8-bit RGB triple into the fixed palette index. */
    fun paletteIndex(r: Int, g: Int, b: Int): Int {
        val rl = (r * (LEVELS - 1) + 127) / 255
        val gl = (g * (LEVELS - 1) + 127) / 255
        val bl = (b * (LEVELS - 1) + 127) / 255
        return (rl * LEVELS + gl) * LEVELS + bl
    }

    fun encode(frames: List<ByteArray>, width: Int, height: Int, delayCentis: Int, target: File) {
        require(frames.isNotEmpty()) { "No GIF frames" }
        require(width > 0 && height > 0) { "Bad GIF size" }
        target.outputStream().buffered(64 * 1024).use { out ->
            out.write("GIF89a".toByteArray(Charsets.US_ASCII))
            writeShort(out, width)
            writeShort(out, height)
            out.write(0xF7) // global colour table, 8-bit colour resolution, 256 entries
            out.write(0)
            out.write(0)
            writePalette(out)
            // Loop forever.
            out.write(0x21); out.write(0xFF); out.write(0x0B)
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(0x03); out.write(0x01); out.write(0x00); out.write(0x00); out.write(0x00)
            val writer = LzwWriter(out)
            for (frame in frames) {
                val delayLo = delayCentis and 0xFF
                val delayHi = (delayCentis shr 8) and 0xFF
                out.write(0x21); out.write(0xF9); out.write(0x04); out.write(0x00)
                out.write(delayLo); out.write(delayHi); out.write(0x00); out.write(0x00)
                out.write(0x2C)
                writeShort(out, 0); writeShort(out, 0)
                writeShort(out, width); writeShort(out, height)
                out.write(0x00) // no local colour table, not interlaced
                out.write(0x08) // LZW minimum code size
                writer.writeFrame(frame)
                out.write(0x00) // block terminator
            }
            out.write(0x3B)
        }
    }

    private fun writePalette(out: OutputStream) {
        val step = 255 / (LEVELS - 1)
        for (r in 0 until LEVELS) for (g in 0 until LEVELS) for (b in 0 until LEVELS) {
            out.write(r * step); out.write(g * step); out.write(b * step)
        }
        repeat((256 - PALETTE_SIZE) * 3) { out.write(0) }
    }

    private fun writeShort(out: OutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
    }

    /** GIF LZW: clear/end codes, 9→12-bit codes, one dictionary reset per frame. */
    private class LzwWriter(private val out: OutputStream) {
        private var accumulator = 0
        private var bitCount = 0
        private val block = ByteArray(255)
        private var blockSize = 0
        private val dictionary = IntArray(1 shl 20)

        fun writeFrame(data: ByteArray) {
            Arrays.fill(dictionary, -1)
            var codeSize = 9
            var nextCode = 258
            emit(256, codeSize)
            if (data.isEmpty()) {
                emit(257, codeSize)
                flushBits()
                return
            }
            var prefix = data[0].toInt() and 0xFF
            for (i in 1 until data.size) {
                val current = data[i].toInt() and 0xFF
                val key = (prefix shl 8) or current
                val mapped = dictionary[key]
                if (mapped >= 0) {
                    prefix = mapped
                    continue
                }
                emit(prefix, codeSize)
                if (nextCode < 4096) {
                    dictionary[key] = nextCode++
                    if (nextCode > (1 shl codeSize) && codeSize < 12) codeSize++
                } else {
                    emit(256, codeSize)
                    Arrays.fill(dictionary, -1)
                    nextCode = 258
                    codeSize = 9
                }
                prefix = current
            }
            emit(prefix, codeSize)
            emit(257, codeSize)
            flushBits()
        }

        private fun emit(code: Int, size: Int) {
            accumulator = accumulator or (code shl bitCount)
            bitCount += size
            while (bitCount >= 8) {
                put(accumulator and 0xFF)
                accumulator = accumulator ushr 8
                bitCount -= 8
            }
        }

        private fun put(value: Int) {
            block[blockSize++] = value.toByte()
            if (blockSize == 255) flushBlock()
        }

        private fun flushBlock() {
            if (blockSize == 0) return
            out.write(blockSize)
            out.write(block, 0, blockSize)
            blockSize = 0
        }

        private fun flushBits() {
            if (bitCount > 0) {
                put(accumulator and 0xFF)
                accumulator = 0
                bitCount = 0
            }
            flushBlock()
        }
    }
}
