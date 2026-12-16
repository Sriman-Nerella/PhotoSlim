package com.photoslim.convert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs on a device: real HeifWriter encode, then Android decoder + ExifInterface read-back. */
@RunWith(AndroidJUnit4::class)
class HeicEncodeInstrumentedTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun encodesFullSizeWithExif() {
        assumeTrue("No HEIC/HEVC encoder", HeicCapability.detect().supported)

        // Odd dimensions on purpose: we never resize.
        val w = 1201; val h = 901
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until h step 50) for (x in 0 until w) setPixel(x, y, Color.RED)
        }
        val jpeg = File(ctx.cacheDir, "sample.jpg")
        jpeg.outputStream().use { src.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(jpeg.absolutePath).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:12:16 10:10:10")
            setAttribute(ExifInterface.TAG_MAKE, "vivo")
            setAttribute(ExifInterface.TAG_MODEL, "iQOO Neo 10")
            setLatLong(12.9716, 77.5946)
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            saveAttributes()
        }

        val bytes = jpeg.readBytes()
        val exif = ExifBlock.extractFromJpeg(bytes)
        assertNotNull(exif)
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val out = File(ctx.cacheDir, "sample.heic")
        HeicEncoder.encode(decoded, exif, 90, out)

        val v = OutputVerifier.verify(out, w, h, expectDateTimeOriginal = true)
        assertTrue(v.reason ?: "", v.ok)
        assertEquals(w, v.width); assertEquals(h, v.height)
        assertEquals("2026:12:16 10:10:10", v.dateTimeOriginal)
        assertEquals("vivo", v.make)
        assertTrue("GPS kept", v.hasGps)
        assertTrue(out.length() > 0)
    }
}
