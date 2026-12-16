package com.photoslim.convert

/**
 * Cheap byte-level checks on a source JPEG before any decode.
 *
 * Cameras often append data after the primary image's EOI marker: Vivo writes a
 * proprietary "streaminfo" trailer, Ultra HDR appends a gain-map JPEG, motion photos
 * append an MP4. So completeness is judged by parsing the primary image up to its own
 * EOI, never by looking at the last bytes of the file.
 */
object JpegInspector {

    data class Report(
        val isJpeg: Boolean,
        /** The primary JPEG image is fully present (its EOI marker was found). */
        val complete: Boolean,
        /** Bytes after the primary image (camera trailer, gain map, video). Not carried into HEIC. */
        val trailerBytes: Long,
        /** Ultra HDR / gain-map JPEG (the HDR part is lost in HEIC). */
        val ultraHdr: Boolean,
        /** Motion / live photo with an embedded video (the video is lost in HEIC). */
        val motionPhoto: Boolean,
    )

    fun inspect(bytes: ByteArray): Report {
        val isJpeg = bytes.size > 4 && u8(bytes, 0) == 0xFF && u8(bytes, 1) == 0xD8
        val xmp = headerText(bytes)
        val ultraHdr = xmp.contains("hdrgm:") || xmp.contains("GainMap")
        val end = if (isJpeg) primaryImageEnd(bytes) else null
        val trailer = if (end != null) (bytes.size - end).toLong() else 0L
        val mp4Trailer = end != null && trailer > 8 && containsFtyp(bytes, end)
        return Report(
            isJpeg = isJpeg,
            complete = end != null,
            trailerBytes = trailer,
            ultraHdr = ultraHdr,
            motionPhoto = xmp.contains("MotionPhoto") || xmp.contains("MicroVideo") || mp4Trailer,
        )
    }

    /**
     * Walks the primary JPEG: marker segments, then entropy-coded scan data (where FF00
     * is a stuffed byte and FFD0–FFD7 are restart markers), handling the extra
     * DHT/SOS segments of progressive JPEGs. Returns the offset just after the primary
     * EOI, or null if the image is truncated or malformed.
     */
    fun primaryImageEnd(bytes: ByteArray): Int? {
        if (bytes.size < 4 || u8(bytes, 0) != 0xFF || u8(bytes, 1) != 0xD8) return null
        var pos = 2
        var inScan = false
        while (pos < bytes.size) {
            if (inScan) {
                // Skip entropy-coded data up to the next real marker.
                while (pos + 1 < bytes.size) {
                    if (u8(bytes, pos) == 0xFF) {
                        val n = u8(bytes, pos + 1)
                        if (n != 0x00 && n !in 0xD0..0xD7 && n != 0xFF) break
                    }
                    pos++
                }
                if (pos + 1 >= bytes.size) return null
                inScan = false
            }
            if (pos + 1 >= bytes.size || u8(bytes, pos) != 0xFF) return null
            val marker = u8(bytes, pos + 1)
            when {
                marker == 0xFF -> { pos++; continue } // fill byte
                marker == 0xD9 -> return pos + 2
                marker in 0xD0..0xD7 || marker == 0x01 -> { pos += 2; continue }
            }
            if (pos + 4 > bytes.size) return null
            val len = (u8(bytes, pos + 2) shl 8) or u8(bytes, pos + 3)
            if (len < 2 || pos + 2 + len > bytes.size) return null
            pos += 2 + len
            if (marker == 0xDA) inScan = true
        }
        return null
    }

    private val STREAMINFO = "streaminfo".toByteArray(Charsets.US_ASCII)

    /**
     * Vivo's processed photos end with a proprietary trailer containing "streaminfo"; the
     * quick JPEG it saves first (and replaces later) has none. Not every final photo has it
     * (some camera modes don't), so this only decides whether to wait briefly.
     * @param tail the last bytes of the file (a few hundred KB is enough)
     */
    fun hasVivoStreamInfo(tail: ByteArray): Boolean {
        outer@ for (i in 0..tail.size - STREAMINFO.size) {
            for (j in STREAMINFO.indices) if (tail[i + j] != STREAMINFO[j]) continue@outer
            return true
        }
        return false
    }

    private fun containsFtyp(bytes: ByteArray, from: Int): Boolean {
        var i = from
        while (i <= bytes.size - 4) {
            if (bytes[i] == 0x66.toByte() && bytes[i + 1] == 0x74.toByte() &&
                bytes[i + 2] == 0x79.toByte() && bytes[i + 3] == 0x70.toByte()
            ) return true
            i++
        }
        return false
    }

    /** Text of the APPn segments before the image data (where XMP lives). */
    private fun headerText(bytes: ByteArray): String {
        if (bytes.size < 4) return ""
        val sb = StringBuilder()
        var pos = 2
        while (pos + 4 <= bytes.size) {
            if (u8(bytes, pos) != 0xFF) break
            val marker = u8(bytes, pos + 1)
            if (marker == 0xDA || marker == 0xD9) break
            val len = (u8(bytes, pos + 2) shl 8) or u8(bytes, pos + 3)
            if (len < 2 || pos + 2 + len > bytes.size) break
            if (marker in 0xE1..0xEF) sb.append(String(bytes, pos + 4, len - 2, Charsets.ISO_8859_1))
            pos += 2 + len
        }
        return sb.toString()
    }

    private fun u8(a: ByteArray, i: Int) = a[i].toInt() and 0xFF
}
