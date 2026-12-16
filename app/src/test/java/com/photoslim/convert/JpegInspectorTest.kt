package com.photoslim.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JpegInspectorTest {

    @Test fun completeJpeg() {
        val r = JpegInspector.inspect(TestJpeg.jpegWith(TestJpeg.exifBlock(true)))
        assertTrue(r.isJpeg); assertTrue(r.complete); assertEquals(0L, r.trailerBytes)
        assertFalse(r.ultraHdr); assertFalse(r.motionPhoto)
    }

    @Test fun truncatedJpegIsIncomplete() {
        val r = JpegInspector.inspect(TestJpeg.jpegWith(null, endWithEoi = false))
        assertTrue(r.isJpeg); assertFalse(r.complete)
    }

    @Test fun cutMidHeaderIsIncomplete() {
        val full = TestJpeg.jpegWith(TestJpeg.exifBlock(true))
        assertNull(JpegInspector.primaryImageEnd(full.copyOf(40)))
    }

    /** Real case: Vivo/iQOO camera appends a proprietary "streaminfo" trailer after EOI. */
    @Test fun vivoTrailerAfterEoiIsComplete() {
        val jpeg = TestJpeg.jpegWith(TestJpeg.exifBlock(true))
        val trailer = "\u0000\u0002streaminfo\u0000\u0002\u0000\u0001Ctstreamcount\u0000\u0005".toByteArray(Charsets.ISO_8859_1) +
            ByteArray(40) + byteArrayOf(0x07, 0xD1.toByte(), 0, 0, 0, 0, 0x1B, 0x2A, 0x39)
        val r = JpegInspector.inspect(jpeg + trailer)
        assertTrue(r.complete)
        assertEquals(trailer.size.toLong(), r.trailerBytes)
        assertFalse(r.motionPhoto)
    }

    @Test fun stuffedBytesAndRestartMarkersInScanAreSkipped() {
        // SOI, SOS(len 4), scan data containing FF00 and FFD0, EOI, then junk containing FFD9 later.
        val bytes = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x04, 0x01, 0x02,
            0x11, 0xFF.toByte(), 0x00, 0x22, 0xFF.toByte(), 0xD0.toByte(), 0x33,
            0xFF.toByte(), 0xD9.toByte(),
            0x55, 0xFF.toByte(), 0xD9.toByte(),
        )
        assertEquals(17, JpegInspector.primaryImageEnd(bytes))
    }

    @Test fun progressiveMultipleScans() {
        val bytes = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x03, 0x01, 0x10, 0x20,
            0xFF.toByte(), 0xC4.toByte(), 0x00, 0x03, 0x00, // DHT between scans
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x03, 0x01, 0x30,
            0xFF.toByte(), 0xD9.toByte(),
        )
        assertEquals(bytes.size, JpegInspector.primaryImageEnd(bytes))
    }

    @Test fun vivoStreamInfoMarksFinalVersion() {
        val final = TestJpeg.jpegWith(null) + "\u0000\u0002streaminfo\u0000".toByteArray(Charsets.ISO_8859_1)
        assertTrue(JpegInspector.hasVivoStreamInfo(final))
        assertFalse(JpegInspector.hasVivoStreamInfo(TestJpeg.jpegWith(null)))
        assertFalse(JpegInspector.hasVivoStreamInfo(ByteArray(0)))
    }

    @Test fun notJpeg() {
        val r = JpegInspector.inspect("hello".toByteArray())
        assertFalse(r.isJpeg); assertFalse(r.complete)
    }

    @Test fun detectsUltraHdrXmp() {
        val xmp = "http://ns.adobe.com/xap/1.0/\u0000<rdf:Description hdrgm:Version=\"1.0\"/>".toByteArray(Charsets.ISO_8859_1)
        assertTrue(JpegInspector.inspect(TestJpeg.jpegWith(xmp)).ultraHdr)
    }

    @Test fun detectsMotionPhotoXmpAndTrailer() {
        val xmp = "http://ns.adobe.com/xap/1.0/\u0000<x GCamera:MotionPhoto=\"1\"/>".toByteArray(Charsets.ISO_8859_1)
        assertTrue(JpegInspector.inspect(TestJpeg.jpegWith(xmp)).motionPhoto)

        val mp4 = byteArrayOf(0, 0, 0, 0x18) + "ftypmp42".toByteArray() + ByteArray(32) { 7 }
        val r = JpegInspector.inspect(TestJpeg.jpegWith(null) + mp4)
        assertTrue(r.motionPhoto); assertTrue(r.complete)
    }
}
