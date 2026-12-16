package com.photoslim.convert

import java.io.ByteArrayOutputStream

/** Builds tiny synthetic JPEG byte streams with a hand-written EXIF APP1 segment. */
object TestJpeg {

    /**
     * TIFF layout (offsets from TIFF start):
     *  8: IFD0 with Make, Orientation, ExifIFD ptr, GPS ptr (4 entries) + next=0
     *  IFD0 = 2 + 48 + 4 = 54 bytes -> ends at 62
     *  62: Exif IFD: DateTimeOriginal (ASCII 20 @ 80) + next=0 -> 18 bytes -> ends 80
     *  80: "2026:12:16 10:10:10\0" (20)
     *  100: GPS IFD: LatitudeRef (ASCII 2 inline "N\0"), Latitude (RATIONAL x3 @ 130) + next=0 -> 30 bytes -> 130
     *  130: 24 bytes rational lat data -> ends 154
     *  154: "Make" ASCII "vivo\0" inline? 5 bytes > 4, so stored @154 -> ends 159
     */
    fun exifBlock(littleEndian: Boolean, orientation: Int = 6, withGps: Boolean = true): ByteArray {
        val t = Writer(littleEndian)
        t.bytes(if (littleEndian) "II" else "MM"); t.u16(42); t.u32(8)
        val entries = if (withGps) 4 else 3
        t.u16(entries)
        t.entry(0x010F, 2, 5, 154)               // Make -> "vivo\0"
        t.entryShort(0x0112, orientation)        // Orientation
        t.entry(0x8769, 4, 1, 62)                // Exif IFD
        if (withGps) t.entry(0x8825, 4, 1, 100)  // GPS IFD
        t.u32(0)
        if (!withGps) t.pad(12)                  // keep the fixed layout
        // Exif IFD @62
        t.u16(1); t.entry(0x9003, 2, 20, 80); t.u32(0)
        // @80
        t.bytes("2026:12:16 10:10:10"); t.raw(0)
        // GPS IFD @100
        t.u16(2)
        t.u16(0x0001); t.u16(2); t.u32(2); t.raw('N'.code); t.raw(0); t.raw(0); t.raw(0)
        t.entry(0x0002, 5, 3, 130)
        t.u32(0)
        // @130 lat 12/1 58/1 3000/100
        listOf(12L to 1L, 58L to 1L, 3000L to 100L).forEach { (n, d) -> t.u32(n); t.u32(d) }
        // @154
        t.bytes("vivo"); t.raw(0)
        check(t.size == 159) { "layout drift: ${t.size}" }
        return "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + t.toByteArray()
    }

    fun jpegWith(app1Payload: ByteArray?, extraApp1: ByteArray? = null, endWithEoi: Boolean = true): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(0xFF); o.write(0xD8)
        // APP0 JFIF first, like many cameras
        val jfif = "JFIF\u0000\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
        segment(o, 0xE0, jfif)
        app1Payload?.let { segment(o, 0xE1, it) }
        extraApp1?.let { segment(o, 0xE1, it) }
        // SOS with a few fake scan bytes
        segment(o, 0xDA, byteArrayOf(1, 2, 3, 4))
        o.write(byteArrayOf(0x12, 0x34, 0x56))
        if (endWithEoi) { o.write(0xFF); o.write(0xD9) }
        return o.toByteArray()
    }

    private fun segment(o: ByteArrayOutputStream, marker: Int, payload: ByteArray) {
        o.write(0xFF); o.write(marker)
        val len = payload.size + 2
        o.write(len shr 8); o.write(len and 0xFF)
        o.write(payload)
    }

    private class Writer(val le: Boolean) {
        private val o = ByteArrayOutputStream()
        val size get() = o.size()
        fun raw(b: Int) = o.write(b)
        fun bytes(s: String) = o.write(s.toByteArray(Charsets.US_ASCII))
        fun pad(n: Int) = repeat(n) { o.write(0) }
        fun u16(v: Int) { if (le) { raw(v and 0xFF); raw(v shr 8 and 0xFF) } else { raw(v shr 8 and 0xFF); raw(v and 0xFF) } }
        fun u32(v: Long) { if (le) { u16((v and 0xFFFF).toInt()); u16((v shr 16).toInt()) } else { u16((v shr 16).toInt()); u16((v and 0xFFFF).toInt()) } }
        fun u32(v: Int) = u32(v.toLong())
        fun entry(tag: Int, type: Int, count: Int, value: Int) { u16(tag); u16(type); u32(count); u32(value) }
        fun entryShort(tag: Int, value: Int) { u16(tag); u16(3); u32(1); u16(value); u16(0) }
        fun toByteArray(): ByteArray = o.toByteArray()
    }
}
