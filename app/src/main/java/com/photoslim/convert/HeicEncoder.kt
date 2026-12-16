/*
 * The HeifWriter call sequence follows ImageRepository.encodeHeif in
 * MarvinDi/media-optimizer (Apache License 2.0). Unlike that code, a failure here is
 * never turned into a JPEG: it is reported as an error.
 */
package com.photoslim.convert

import android.graphics.Bitmap
import androidx.heifwriter.HeifWriter
import java.io.File

object HeicEncoder {

    private const val STOP_TIMEOUT_MS = 120_000L

    /**
     * Encodes [bitmap] at full size into [out] (a private temp file). [exif] must start with
     * "Exif\0\0"; pass null to write no EXIF.
     * @throws Exception from HeifWriter (no codec, codec error, timeout).
     */
    fun encode(bitmap: Bitmap, exif: ByteArray?, quality: Int, out: File) {
        require(quality in 0..100)
        out.delete()
        val writer = HeifWriter.Builder(out.absolutePath, bitmap.width, bitmap.height, HeifWriter.INPUT_MODE_BITMAP)
            .setQuality(quality)
            .setGridEnabled(true) // tiles large frames; needed for 50 MP on most HEVC encoders
            .setMaxImages(1)
            .build()
        try {
            writer.start()
            writer.addBitmap(bitmap)
            if (exif != null && ExifBlock.isValid(exif)) {
                writer.addExifData(0, exif, 0, exif.size)
            }
            writer.stop(STOP_TIMEOUT_MS)
        } finally {
            writer.close()
        }
    }
}
