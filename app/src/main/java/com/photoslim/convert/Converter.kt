package com.photoslim.convert

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import android.os.StatFs
import android.provider.MediaStore
import android.util.Log
import com.photoslim.media.CameraSource
import com.photoslim.media.OutputPublisher
import java.io.File
import java.nio.ByteBuffer

/**
 * One JPEG -> one published HEIC. The source is only read, never written.
 * Steps: space check, read bytes, inspect, EXIF, decode, encode to temp, verify, publish.
 */
class Converter(private val context: Context) {

    data class Options(val quality: Int = 90, val preserveGps: Boolean = true, val publish: Boolean = true)

    sealed interface Outcome {
        val sourceName: String

        data class Success(
            override val sourceName: String,
            val outputName: String?,
            val outputUri: String?,
            val sourceBytes: Long,
            val outputBytes: Long,
            val width: Int,
            val height: Int,
            val encodeMs: Long,
            val totalMs: Long,
            val sourceColorSpace: String,
            val notes: List<String>,
            val verify: OutputVerifier.Result,
        ) : Outcome

        /** [retryable]: the file may still be in progress; try again later rather than fail. */
        data class Failure(override val sourceName: String, val reason: String, val retryable: Boolean) : Outcome
    }

    /**
     * @param replaceUri an earlier HEIC of this photo to overwrite in place (the camera
     *   replaced the source after the first conversion). Null publishes a new file.
     */
    fun convert(photo: CameraSource.Photo, options: Options, replaceUri: android.net.Uri? = null): Outcome {
        val started = System.nanoTime()
        val name = photo.displayName
        val notes = ArrayList<String>()
        val tempDir = File(context.cacheDir, "encode").apply { mkdirs() }
        val temp = File(tempDir, "${photo.id}.heic.tmp")
        var bitmap: Bitmap? = null
        try {
            // 1. Space: temp file + published copy, with headroom.
            val needed = photo.size * 3
            if (StatFs(context.cacheDir.path).availableBytes < needed) {
                return Outcome.Failure(name, "Insufficient storage (need ~${needed / 1_048_576} MB free)", retryable = true)
            }

            // 2. Read the original. setRequireOriginal keeps GPS when ACCESS_MEDIA_LOCATION is granted.
            val hasLocationAccess = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val readUri = if (hasLocationAccess) MediaStore.setRequireOriginal(photo.uri) else photo.uri
            if (!hasLocationAccess) notes += "No media-location access: GPS is redacted by Android"
            val bytes = context.contentResolver.openInputStream(readUri)?.use { it.readBytes() }
                ?: return Outcome.Failure(name, "Cannot open source", retryable = true)

            // 3. Inspect.
            val report = JpegInspector.inspect(bytes)
            if (!report.isJpeg) return Outcome.Failure(name, "Not a JPEG", retryable = false)
            if (!report.complete) return Outcome.Failure(name, "JPEG looks incomplete (no end marker)", retryable = true)
            if (report.ultraHdr) notes += "Ultra HDR: HDR gain map not kept in HEIC"
            if (report.motionPhoto) notes += "Motion photo: video not kept in HEIC"
            if (report.trailerBytes >= 1024 && !report.motionPhoto && !report.ultraHdr) {
                notes += "Camera data after image (${report.trailerBytes / 1024} KB) not kept in HEIC"
            }

            // 4. EXIF: copy the raw block, reset orientation (pixels are decoded upright), drop GPS if asked.
            val exif = ExifBlock.extractFromJpeg(bytes)
            if (exif == null) notes += "Source has no EXIF"
            exif?.let {
                ExifBlock.setOrientation(it, 1)
                if (!options.preserveGps && ExifBlock.stripGps(it)) notes += "GPS removed (setting)"
            }

            // 5. Decode at full resolution. ImageDecoder applies EXIF rotation.
            var srcColorSpace = "unknown"
            val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                srcColorSpace = info.colorSpace?.name ?: "none"
                // HeifWriter's bitmap path treats pixels as sRGB. Convert wide-gamut sources
                // (e.g. Display P3) so colours keep their appearance instead of being mis-tagged.
                val cs = info.colorSpace
                if (cs != null && cs != ColorSpace.get(ColorSpace.Named.SRGB)) {
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                }
            }
            bitmap = decoded
            if (srcColorSpace != ColorSpace.get(ColorSpace.Named.SRGB).name) {
                notes += "Colour space $srcColorSpace converted to sRGB"
            }
            if (Build.VERSION.SDK_INT >= 34 && decoded.hasGainmap() && !report.ultraHdr) {
                notes += "Gain map detected: HDR not kept in HEIC"
            }

            // 6. Encode to a private temp file.
            val encStart = System.nanoTime()
            try {
                HeicEncoder.encode(decoded, exif, options.quality, temp)
            } catch (t: Throwable) {
                Log.e(TAG, "HEIC encode failed for $name", t)
                return Outcome.Failure(name, "HEIC encoder error: ${t.javaClass.simpleName}: ${t.message}", retryable = false)
            }
            val encodeMs = (System.nanoTime() - encStart) / 1_000_000
            val width = decoded.width
            val height = decoded.height
            decoded.recycle()
            bitmap = null

            // 7. Verify with Android's decoder before anything becomes visible.
            val expectDate = exif?.let { ExifBlock.readDateTimeOriginal(it) } != null
            val verify = OutputVerifier.verify(temp, width, height, expectDate)
            if (!verify.ok) return Outcome.Failure(name, "Verification failed: ${verify.reason}", retryable = false)

            // 8. Publish.
            val outputBytes = temp.length()
            val published = if (options.publish) {
                replaceUri?.let { OutputPublisher.replace(context.contentResolver, it, temp, photo.dateTakenMs) }
                    ?: OutputPublisher.publish(context.contentResolver, temp, name, photo.dateTakenMs)
            } else null

            return Outcome.Success(
                sourceName = name,
                outputName = published?.displayName,
                outputUri = published?.uri?.toString(),
                sourceBytes = bytes.size.toLong(),
                outputBytes = outputBytes,
                width = width,
                height = height,
                encodeMs = encodeMs,
                totalMs = (System.nanoTime() - started) / 1_000_000,
                sourceColorSpace = srcColorSpace,
                notes = notes,
                verify = verify,
            )
        } catch (oom: OutOfMemoryError) {
            Log.e(TAG, "Out of memory converting $name", oom)
            return Outcome.Failure(name, "Out of memory", retryable = true)
        } catch (t: Throwable) {
            Log.e(TAG, "Conversion failed for $name", t)
            return Outcome.Failure(name, "${t.javaClass.simpleName}: ${t.message}", retryable = true)
        } finally {
            bitmap?.recycle()
            temp.delete()
        }
    }

    companion object {
        const val TAG = "PhotoSlim"
    }
}
