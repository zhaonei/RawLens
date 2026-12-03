// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

/**
 * Google Motion Photo container for JPEG: an XMP `GCamera` block names the
 * appended MP4 and its duration, and the MP4 is appended verbatim after the
 * JPEG bitstream (Google Photos / Android gallery read it back).
 *
 * The still keeps its full resolution and tone mapping; only a metadata segment
 * and a trailing payload are added, so nothing re-encodes.
 */
object MotionPhotoJpeg {
    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"

    fun embed(jpeg: ByteArray, clip: ByteArray, presentationTimestampUs: Long): ByteArray {
        require(jpeg.size > 2 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) {
            "Motion photo still is not a JPEG"
        }
        require(clip.isNotEmpty()) { "Motion photo clip is empty" }
        val xmp = xmp(presentationTimestampUs = presentationTimestampUs, videoLength = clip.size)
        val segment = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 0) + XMP_HEADER.toByteArray(Charsets.US_ASCII) + xmp
        val length = segment.size - 2
        require(length <= 0xFFFF) { "Motion photo XMP segment is too large" }
        segment[2] = ((length shr 8) and 0xFF).toByte()
        segment[3] = (length and 0xFF).toByte()

        val output = ByteArray(2 + segment.size + (jpeg.size - 2) + clip.size)
        var at = 0
        output[at++] = jpeg[0]
        output[at++] = jpeg[1]
        segment.copyInto(output, at); at += segment.size
        jpeg.copyInto(output, at, 2, jpeg.size); at += jpeg.size - 2
        clip.copyInto(output, at)
        return output
    }

    /** Offset is measured from the end of the file to the first byte of the MP4. */
    private fun xmp(presentationTimestampUs: Long, videoLength: Int): ByteArray {
        val xml = """
            <?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?>
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
             <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
              <rdf:Description rdf:about=""
                xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
                xmlns:Container="http://ns.google.com/photos/1.0/container/"
                xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
                GCamera:MicroVideo="1"
                GCamera:MicroVideoVersion="1"
                GCamera:MicroVideoOffset="$videoLength"
                GCamera:MicroVideoPresentationTimestampUs="$presentationTimestampUs">
               <Container:Directory>
                <rdf:Seq>
                 <rdf:li rdf:parseType="Resource">
                  <Container:Item Item:Semantic="Primary" Item:Mime="image/jpeg" Item:Length="0"/>
                 </rdf:li>
                 <rdf:li rdf:parseType="Resource">
                  <Container:Item Item:Semantic="MotionPhoto" Item:Mime="video/mp4" Item:Length="$videoLength"/>
                 </rdf:li>
                </rdf:Seq>
               </Container:Directory>
              </rdf:Description>
             </rdf:RDF>
            </x:xmpmeta>
            <?xpacket end="w"?>
        """.trimIndent()
        return xml.toByteArray(Charsets.UTF_8)
    }
}
