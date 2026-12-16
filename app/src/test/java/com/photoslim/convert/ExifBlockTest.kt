package com.photoslim.convert

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExifBlockTest {

    private val orders = listOf(true, false)

    @Test fun extractsExifPayloadStartingWithHeader() = orders.forEach { le ->
        val block = TestJpeg.exifBlock(le)
        val extracted = ExifBlock.extractFromJpeg(TestJpeg.jpegWith(block))
        assertArrayEquals(block, extracted)
        assertTrue(ExifBlock.isValid(extracted!!))
    }

    @Test fun skipsXmpApp1AndFindsExif() {
        val xmp = "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta/>".toByteArray(Charsets.ISO_8859_1)
        val block = TestJpeg.exifBlock(true)
        val jpeg = TestJpeg.jpegWith(app1Payload = xmp, extraApp1 = block)
        assertArrayEquals(block, ExifBlock.extractFromJpeg(jpeg))
    }

    @Test fun returnsNullWithoutExif() {
        assertNull(ExifBlock.extractFromJpeg(TestJpeg.jpegWith(null)))
        assertNull(ExifBlock.extractFromJpeg(byteArrayOf(1, 2, 3)))
    }

    @Test fun readsFields() = orders.forEach { le ->
        val block = TestJpeg.exifBlock(le, orientation = 6)
        assertEquals(6, ExifBlock.readOrientation(block))
        assertEquals("2026:12:16 10:10:10", ExifBlock.readDateTimeOriginal(block))
        assertTrue(ExifBlock.hasGps(block))
    }

    @Test fun setsOrientationInPlaceWithoutChangingSize() = orders.forEach { le ->
        val block = TestJpeg.exifBlock(le, orientation = 8)
        val size = block.size
        assertTrue(ExifBlock.setOrientation(block, 1))
        assertEquals(1, ExifBlock.readOrientation(block))
        assertEquals(size, block.size)
        assertEquals("2026:12:16 10:10:10", ExifBlock.readDateTimeOriginal(block))
    }

    @Test fun stripGpsRemovesPointerAndZeroesData() = orders.forEach { le ->
        val block = TestJpeg.exifBlock(le)
        assertTrue(ExifBlock.stripGps(block))
        assertFalse(ExifBlock.hasGps(block))
        // Other fields still readable after the IFD0 entry shift.
        assertEquals(6, ExifBlock.readOrientation(block))
        assertEquals("2026:12:16 10:10:10", ExifBlock.readDateTimeOriginal(block))
        // GPS IFD (TIFF offset 100..154) is all zeros now.
        val gpsStart = ExifBlock.HEADER_SIZE + 100
        val gpsEnd = ExifBlock.HEADER_SIZE + 154
        assertTrue((gpsStart until gpsEnd).all { block[it] == 0.toByte() })
        assertTrue(ExifBlock.isValid(block))
    }

    @Test fun stripGpsIsNoOpWhenAbsent() {
        val block = TestJpeg.exifBlock(true, withGps = false)
        val copy = block.copyOf()
        assertFalse(ExifBlock.stripGps(block))
        assertArrayEquals(copy, block)
    }

    @Test fun rejectsBadTiffHeader() {
        val block = TestJpeg.exifBlock(true)
        block[ExifBlock.HEADER_SIZE] = 0x58
        assertFalse(ExifBlock.isValid(block))
        assertFalse(ExifBlock.setOrientation(block, 1))
    }
}
