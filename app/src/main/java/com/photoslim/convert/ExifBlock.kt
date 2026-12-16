/*
 * JPEG APP1 extraction follows the approach of ExifHelper.extractJpegExifBlock in
 * MarvinDi/media-optimizer (Apache License 2.0), rewritten for this project.
 * The TIFF patching (orientation reset, GPS removal) is original to PhotoSlim.
 */
package com.photoslim.convert

/**
 * Raw EXIF handling for HeifWriter.addExifData, which needs a block that starts with
 * "Exif\0\0" followed by the TIFF header.
 *
 * The block is copied from the source JPEG byte for byte, so maker notes and every
 * camera field survive. Changes are made in place, so no other offset moves.
 */
object ExifBlock {

    private val EXIF_HEADER = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0x00, 0x00) // "Exif\0\0"
    const val HEADER_SIZE = 6

    const val TAG_ORIENTATION = 0x0112
    const val TAG_GPS_IFD = 0x8825
    const val TAG_EXIF_IFD = 0x8769
    const val TAG_DATETIME_ORIGINAL = 0x9003

    /** Returns the payload of the first Exif APP1 segment ("Exif\0\0" + TIFF), or null. */
    fun extractFromJpeg(jpeg: ByteArray): ByteArray? {
        if (jpeg.size < 4 || u8(jpeg, 0) != 0xFF || u8(jpeg, 1) != 0xD8) return null
        var pos = 2
        while (pos + 4 <= jpeg.size) {
            if (u8(jpeg, pos) != 0xFF) return null
            val marker = u8(jpeg, pos + 1)
            if (marker == 0xFF) { pos++; continue } // fill byte
            if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) { pos += 2; continue }
            if (marker == 0xDA || marker == 0xD9) return null // start of scan / end: no EXIF
            val len = (u8(jpeg, pos + 2) shl 8) or u8(jpeg, pos + 3)
            if (len < 2 || pos + 2 + len > jpeg.size) return null
            val payloadStart = pos + 4
            val payloadLen = len - 2
            if (marker == 0xE1 && payloadLen > HEADER_SIZE + 8 && startsWith(jpeg, payloadStart, EXIF_HEADER)) {
                return jpeg.copyOfRange(payloadStart, payloadStart + payloadLen)
            }
            pos += 2 + len
        }
        return null
    }

    /** True if [block] starts with "Exif\0\0" and a valid TIFF header. */
    fun isValid(block: ByteArray): Boolean =
        block.size > HEADER_SIZE + 8 && startsWith(block, 0, EXIF_HEADER) && Tiff.from(block) != null

    /** Sets Orientation to [value] wherever it appears in IFD0 and IFD1. Returns true if found. */
    fun setOrientation(block: ByteArray, value: Int): Boolean {
        val tiff = Tiff.from(block) ?: return false
        var found = false
        for (ifd in listOfNotNull(tiff.ifd0Offset(), tiff.ifd1Offset())) {
            val entry = tiff.findEntry(ifd, TAG_ORIENTATION) ?: continue
            if (tiff.type(entry) == 3 /* SHORT */) {
                tiff.writeU16(entry + 8, value)
                found = true
            }
        }
        return found
    }

    /** Reads Orientation from IFD0, or null. */
    fun readOrientation(block: ByteArray): Int? {
        val tiff = Tiff.from(block) ?: return null
        val entry = tiff.findEntry(tiff.ifd0Offset() ?: return null, TAG_ORIENTATION) ?: return null
        return tiff.u16(entry + 8)
    }

    fun hasGps(block: ByteArray): Boolean {
        val tiff = Tiff.from(block) ?: return false
        return tiff.findEntry(tiff.ifd0Offset() ?: return false, TAG_GPS_IFD) != null
    }

    /** DateTimeOriginal from the Exif sub-IFD, or null. */
    fun readDateTimeOriginal(block: ByteArray): String? {
        val tiff = Tiff.from(block) ?: return null
        val ifd0 = tiff.ifd0Offset() ?: return null
        val exifPtr = tiff.findEntry(ifd0, TAG_EXIF_IFD) ?: return null
        val exifIfd = tiff.u32(exifPtr + 8).toInt()
        val entry = tiff.findEntry(exifIfd, TAG_DATETIME_ORIGINAL) ?: return null
        return tiff.readAscii(entry)
    }

    /**
     * Removes the GPS IFD: zeroes every byte of GPS data, then drops the GPS pointer entry
     * from IFD0 by shifting the later entries up. Returns true if GPS was present.
     */
    fun stripGps(block: ByteArray): Boolean {
        val tiff = Tiff.from(block) ?: return false
        val ifd0 = tiff.ifd0Offset() ?: return false
        val ptrEntry = tiff.findEntry(ifd0, TAG_GPS_IFD) ?: return false
        val gpsIfd = tiff.u32(ptrEntry + 8).toInt()

        if (tiff.inBounds(gpsIfd, 2)) {
            val count = tiff.u16(gpsIfd)
            for (i in 0 until count) {
                val e = gpsIfd + 2 + i * 12
                if (!tiff.inBounds(e, 12)) break
                val size = tiff.dataSize(e)
                if (size > 4) {
                    val off = tiff.u32(e + 8).toInt()
                    if (tiff.inBounds(off, size.toInt())) tiff.zero(off, size.toInt())
                }
            }
            val ifdBytes = 2 + count * 12 + 4
            if (tiff.inBounds(gpsIfd, ifdBytes)) tiff.zero(gpsIfd, ifdBytes)
        }

        // Remove the pointer entry: shift later entries and the next-IFD offset up by 12.
        val count0 = tiff.u16(ifd0)
        val entriesEnd = ifd0 + 2 + count0 * 12
        val tailEnd = entriesEnd + 4 // includes next-IFD offset
        if (!tiff.inBounds(ifd0, tailEnd - ifd0)) return true
        val from = ptrEntry + 12
        tiff.move(from, ptrEntry, tailEnd - from)
        tiff.zero(tailEnd - 12, 12)
        tiff.writeU16(ifd0, count0 - 1)
        return true
    }

    private fun startsWith(a: ByteArray, at: Int, prefix: ByteArray): Boolean {
        if (at + prefix.size > a.size) return false
        for (i in prefix.indices) if (a[at + i] != prefix[i]) return false
        return true
    }

    private fun u8(a: ByteArray, i: Int) = a[i].toInt() and 0xFF

    /** Minimal TIFF view over the block. Offsets in TIFF are relative to [base]. */
    private class Tiff(private val b: ByteArray, private val base: Int, private val little: Boolean) {

        companion object {
            fun from(block: ByteArray): Tiff? {
                val base = HEADER_SIZE
                if (block.size < base + 8) return null
                val little = when {
                    block[base] == 0x49.toByte() && block[base + 1] == 0x49.toByte() -> true
                    block[base] == 0x4D.toByte() && block[base + 1] == 0x4D.toByte() -> false
                    else -> return null
                }
                val t = Tiff(block, base, little)
                return if (t.u16(2) == 42) t else null
            }

            private val TYPE_SIZE = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)
        }

        fun inBounds(off: Int, len: Int) = off >= 0 && len >= 0 && base + off + len <= b.size

        fun u16(off: Int): Int {
            val i = base + off
            val x = b[i].toInt() and 0xFF
            val y = b[i + 1].toInt() and 0xFF
            return if (little) x or (y shl 8) else (x shl 8) or y
        }

        fun u32(off: Int): Long {
            val hi = u16(if (little) off + 2 else off).toLong()
            val lo = u16(if (little) off else off + 2).toLong()
            return (hi shl 16) or lo
        }

        fun writeU16(off: Int, v: Int) {
            val i = base + off
            if (little) { b[i] = v.toByte(); b[i + 1] = (v shr 8).toByte() }
            else { b[i] = (v shr 8).toByte(); b[i + 1] = v.toByte() }
        }

        fun zero(off: Int, len: Int) = b.fill(0, base + off, base + off + len)

        fun move(from: Int, to: Int, len: Int) {
            System.arraycopy(b, base + from, b, base + to, len)
        }

        fun ifd0Offset(): Int? = u32(4).toInt().takeIf { inBounds(it, 2) }

        fun ifd1Offset(): Int? {
            val ifd0 = ifd0Offset() ?: return null
            val next = ifd0 + 2 + u16(ifd0) * 12
            if (!inBounds(next, 4)) return null
            return u32(next).toInt().takeIf { it != 0 && inBounds(it, 2) }
        }

        fun findEntry(ifd: Int, tag: Int): Int? {
            if (!inBounds(ifd, 2)) return null
            val count = u16(ifd)
            for (i in 0 until count) {
                val e = ifd + 2 + i * 12
                if (!inBounds(e, 12)) return null
                if (u16(e) == tag) return e
            }
            return null
        }

        fun type(entry: Int) = u16(entry + 2)

        fun dataSize(entry: Int): Long {
            val t = type(entry)
            val unit = if (t in 1..12) TYPE_SIZE[t] else 1
            return unit * u32(entry + 4)
        }

        fun readAscii(entry: Int): String? {
            if (type(entry) != 2) return null
            val size = dataSize(entry).toInt()
            val off = if (size <= 4) entry + 8 else u32(entry + 8).toInt()
            if (!inBounds(off, size)) return null
            return String(b, base + off, size, Charsets.US_ASCII).trimEnd('\u0000', ' ')
        }
    }
}
