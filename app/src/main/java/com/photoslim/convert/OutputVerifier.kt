package com.photoslim.convert

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import java.io.File

/** Checks an encoded HEIC with Android's own decoder before it is published. */
object OutputVerifier {

    data class Result(
        val ok: Boolean,
        val reason: String?,
        val width: Int,
        val height: Int,
        val dateTimeOriginal: String?,
        val orientation: Int?,
        val hasGps: Boolean,
        val make: String?,
        val model: String?,
    )

    fun verify(file: File, expectedWidth: Int, expectedHeight: Int, expectDateTimeOriginal: Boolean): Result {
        fun fail(reason: String) = Result(false, reason, 0, 0, null, null, false, null, null)
        if (!file.exists() || file.length() == 0L) return fail("Encoder produced no output")

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return fail("Output cannot be read by the Android decoder")

        // Full pixel decode at 1/8 scale proves the bitstream decodes without the memory cost.
        val sample = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = 8 })
            ?: return fail("Output pixel data does not decode")
        sample.recycle()

        val exif = runCatching { ExifInterface(file.absolutePath) }.getOrNull()
        val dto = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        val result = Result(
            ok = true,
            reason = null,
            width = bounds.outWidth,
            height = bounds.outHeight,
            dateTimeOriginal = dto,
            orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0),
            hasGps = exif?.latLong != null,
            make = exif?.getAttribute(ExifInterface.TAG_MAKE),
            model = exif?.getAttribute(ExifInterface.TAG_MODEL),
        )
        if (bounds.outWidth != expectedWidth || bounds.outHeight != expectedHeight) {
            return result.copy(ok = false, reason = "Size changed: ${expectedWidth}x$expectedHeight -> ${bounds.outWidth}x${bounds.outHeight}")
        }
        if (expectDateTimeOriginal && dto.isNullOrBlank()) {
            return result.copy(ok = false, reason = "Capture date missing from output EXIF")
        }
        return result
    }
}
