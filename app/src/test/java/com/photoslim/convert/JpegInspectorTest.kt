package com.photoslim.convert

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JpegInspectorTest {

    @Test fun completeJpeg() {
        val r = JpegInspector.inspect(TestJpeg.jpegWith(TestJpeg.exifBlock(true)))
        assertTrue(r.isJpeg); assertTrue(r.complete); assertFalse(r.ultraHdr); assertFalse(r.motionPhoto)
    }

    @Test fun truncatedJpegIsIncomplete() {
        val r = JpegInspector.inspect(TestJpeg.jpegWith(null, endWithEoi = false))
        assertTrue(r.isJpeg); assertFalse(r.complete)
    }

    @Test fun trailingZeroPaddingStillComplete() {
        assertTrue(JpegInspector.endsWithEoi(TestJpeg.jpegWith(null) + ByteArray(16)))
    }

    @Test fun notJpeg() {
        assertFalse(JpegInspector.inspect("hello".toByteArray()).isJpeg)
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
