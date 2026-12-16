package com.photoslim.convert

/**
 * Cheap byte-level checks on a source JPEG before any decode.
 */
object JpegInspector {

    data class Report(
        val isJpeg: Boolean,
        /** The file ends with the EOI marker (FFD9), possibly followed by a known trailer. */
        val complete: Boolean,
        /** Ultra HDR / gain-map JPEG (the HDR part is lost in HEIC). */
        val ultraHdr: Boolean,
        /** Motion / live photo with an embedded video (the video is lost in HEIC). */
        val motionPhoto: Boolean,
    )

    fun inspect(bytes: ByteArray): Report {
        val isJpeg = bytes.size > 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
        val xmp = headerText(bytes)
        val ultraHdr = xmp.contains("hdrgm:") || xmp.contains("GainMap") ||
            (xmp.contains("GContainer") && xmp.contains("Item:Semantic=\"GainMap\""))
        val eoi = endsWithEoi(bytes)
        val mp4Trailer = !eoi && hasMp4Trailer(bytes)
        val motion = xmp.contains("MotionPhoto") || xmp.contains("MicroVideo") || mp4Trailer
        return Report(
            isJpeg = isJpeg,
            // Size-stability checks in the scanner (Phase 3) back this up for motion photos.
            complete = isJpeg && (eoi || mp4Trailer),
            ultraHdr = ultraHdr,
            motionPhoto = motion,
        )
    }

    /**
     * A finished JPEG ends with FFD9. Some writers pad with zeros, so trailing zero bytes
     * are skipped. Motion photos end in MP4 data instead, which [inspect] accounts for.
     */
    fun endsWithEoi(bytes: ByteArray): Boolean {
        var end = bytes.size - 1
        val stop = maxOf(1, bytes.size - 4096)
        while (end > stop && bytes[end] == 0.toByte()) end--
        return end >= 1 && bytes[end] == 0xD9.toByte() && bytes[end - 1] == 0xFF.toByte()
    }

    /** Looks for an MP4 "ftyp" box in the last part of the file (embedded motion video). */
    private fun hasMp4Trailer(bytes: ByteArray): Boolean {
        val from = maxOf(0, bytes.size - 64 * 1024 * 1024)
        val ftyp = byteArrayOf(0x66, 0x74, 0x79, 0x70)
        var i = from
        while (i <= bytes.size - 4) {
            if (bytes[i] == ftyp[0] && bytes[i + 1] == ftyp[1] && bytes[i + 2] == ftyp[2] && bytes[i + 3] == ftyp[3]) {
                return true
            }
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
            if (bytes[pos] != 0xFF.toByte()) break
            val marker = bytes[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val len = ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
            if (len < 2 || pos + 2 + len > bytes.size) break
            if (marker in 0xE1..0xEF) {
                sb.append(String(bytes, pos + 4, len - 2, Charsets.ISO_8859_1))
            }
            pos += 2 + len
        }
        return sb.toString()
    }
}
