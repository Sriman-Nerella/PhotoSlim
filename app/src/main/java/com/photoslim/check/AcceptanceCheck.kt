package com.photoslim.check

import android.content.ContentUris
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.photoslim.data.AppDatabase
import com.photoslim.data.ConversionRecord
import com.photoslim.data.Settings
import com.photoslim.media.CameraSource
import com.photoslim.media.CollisionNamer
import com.photoslim.media.OutputPublisher
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Phase 6 acceptance check. Compares every camera photo taken since auto-convert was turned on
 * with its HEIC: nothing missed, no duplicates, originals untouched, same resolution and metadata.
 * The report is also written to files/acceptance.txt (readable with `adb shell run-as`).
 */
class AcceptanceCheck(context: Context) {

    private val app = context.applicationContext
    private val resolver = app.contentResolver

    data class Report(val passed: Boolean, val summary: List<String>, val problems: List<String>, val notes: List<String>) {
        fun text(): String = buildString {
            appendLine(if (passed) "PASS" else "FAIL")
            summary.forEach { appendLine(it) }
            if (problems.isNotEmpty()) { appendLine(); appendLine("Problems:"); problems.forEach { appendLine("✗ $it") } }
            if (notes.isNotEmpty()) { appendLine(); appendLine("Notes:"); notes.forEach { appendLine("• $it") } }
        }
    }

    private class Meta(val width: Int, val height: Int, val orientation: Int, val date: String?, val make: String?, val model: String?, val latLong: DoubleArray?)

    suspend fun run(): Report {
        val settings = Settings(app)
        val dao = AppDatabase.get(app).conversions()
        val records = dao.all().associateBy { it.sourceId }
        val now = System.currentTimeMillis()
        val problems = ArrayList<String>()
        val notes = ArrayList<String>()

        // 1. Every camera JPEG since the start has exactly one finished conversion.
        val photos = if (settings.watermarkSec > 0) CameraSource.since(resolver, settings.watermarkSec) else emptyList()
        var inFlight = 0
        var checked = 0
        var dimsOk = 0
        var metaOk = 0
        for (p in photos) {
            val r = records[p.id]
            if (r == null || r.status != ConversionRecord.DONE) {
                if (now / 1000 - p.dateAddedSec < IN_FLIGHT_SEC) { inFlight++; continue }
                problems += "${p.displayName}: " + when (r?.status) {
                    null -> "never converted"
                    ConversionRecord.FAILED -> "failed: ${r.error}"
                    else -> "still ${r.status} (attempt ${r.attempts})"
                }
                continue
            }
            checked++
            val issues = compare(p, r)
            if (issues.none { it.startsWith("size") }) dimsOk++
            if (issues.none { !it.startsWith("size") }) metaOk++
            issues.forEach { problems += "${p.displayName}: $it" }
            if (r.notes?.contains("HDR") == true) notes += "${p.displayName}: HDR not kept (flagged in History)"
            if (r.notes?.contains("Motion photo") == true) notes += "${p.displayName}: motion video not kept (flagged in History)"
        }

        // 2. No duplicate HEICs: one output per photo, no "_1" copies of our own files.
        val outputs = outputFiles()
        val ourUris = records.values.mapNotNull { it.outputUri }.toSet()
        val byUri = records.values.filter { it.outputUri != null }.groupBy { it.outputUri }
        byUri.filter { it.value.size > 1 }.forEach { (uri, rs) -> problems += "Same HEIC used for ${rs.joinToString { it.sourceName }} ($uri)" }
        val names = outputs.map { it.second.lowercase() }.toSet()
        for ((uri, name) in outputs) {
            val m = SUFFIX.matchEntire(name) ?: continue
            if ("${m.groupValues[1]}.heic".lowercase() in names && uri.toString() in ourUris) {
                problems += "Possible duplicate: $name next to ${m.groupValues[1]}.heic"
            }
        }
        val orphans = outputs.count { it.first.toString() !in ourUris }
        if (orphans > 0) notes += "$orphans HEIC file(s) in DCIM/PhotoSlim not in history (from before history existed, or added by hand)"
        val missingOutputs = records.values.count { it.status == ConversionRecord.DONE && it.outputUri != null && !exists(Uri.parse(it.outputUri)) }
        if (missingOutputs > 0) notes += "$missingOutputs HEIC(s) in history were deleted from the phone"

        val summary = listOf(
            "Checked ${formatTime(now)} · quality ${settings.quality} · GPS ${if (settings.preserveGps) "kept" else "removed"}",
            "Camera photos since ${formatTime(settings.watermarkSec * 1000)}: ${photos.size}" +
                if (inFlight > 0) " ($inFlight taken in the last ${IN_FLIGHT_SEC / 60} min, not judged yet)" else "",
            "Converted and compared: $checked",
            "Same resolution: $dimsOk / $checked · same date, camera and location: $metaOk / $checked",
            "HEICs in DCIM/PhotoSlim: ${outputs.size}",
        )
        val report = Report(problems.isEmpty(), summary, problems, notes)
        runCatching { File(app.filesDir, "acceptance.txt").writeText(report.text()) }
        return report
    }

    /** Compares one source JPEG with its HEIC; returns the differences found. */
    private fun compare(p: CameraSource.Photo, r: ConversionRecord): List<String> {
        val issues = ArrayList<String>()
        val seen = if (r.seenSize != 0L) r.seenSize else r.sourceSize
        if (p.size != seen) issues += "original changed after conversion ($seen → ${p.size} bytes) and was not redone yet"
        val out = Uri.parse(r.outputUri ?: return listOf("no output recorded"))
        val outInfo = resolver.query(
            out, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DISPLAY_NAME),
            null, null, null,
        )?.use { c -> if (c.moveToFirst()) Triple(c.getString(0), c.getString(1), c.getString(2)) else null }
            ?: return listOf("HEIC missing (${r.outputName})")
        if (outInfo.first != OutputPublisher.OUTPUT_RELATIVE_PATH) issues += "HEIC in ${outInfo.first}, expected ${OutputPublisher.OUTPUT_RELATIVE_PATH}"
        if (outInfo.second != OutputPublisher.HEIC_MIME) issues += "HEIC has type ${outInfo.second}"
        if (!outInfo.third.startsWith(CollisionNamer.heicName(p.displayName).removeSuffix(".heic"))) issues += "HEIC named ${outInfo.third}"

        val src = meta(p.uri) ?: return issues + "original cannot be read"
        val heic = meta(out) ?: return issues + "HEIC cannot be read"
        val (ew, eh) = if (src.orientation in ROTATED) src.height to src.width else src.width to src.height
        if (heic.width != ew || heic.height != eh) issues += "size ${ew}x$eh → ${heic.width}x${heic.height}"
        if (heic.orientation > 1) issues += "HEIC orientation tag ${heic.orientation} (pixels are already upright)"
        if (src.date != heic.date) issues += "capture date ${src.date} → ${heic.date}"
        if (src.make != heic.make || src.model != heic.model) issues += "camera ${src.make} ${src.model} → ${heic.make} ${heic.model}"
        val gpsRemoved = r.notes?.contains("GPS removed") == true
        val sl = src.latLong
        val hl = heic.latLong
        when {
            sl != null && hl == null && !gpsRemoved -> issues += "location lost"
            sl != null && hl != null && (abs(sl[0] - hl[0]) > 1e-4 || abs(sl[1] - hl[1]) > 1e-4) -> issues += "location moved"
            sl == null && hl != null -> issues += "location added"
        }
        return issues
    }

    private fun meta(uri: Uri): Meta? = runCatching {
        val original = MediaStore.setRequireOriginal(uri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(original)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        resolver.openFileDescriptor(original, "r")?.use { pfd ->
            val e = ExifInterface(pfd.fileDescriptor)
            Meta(
                bounds.outWidth, bounds.outHeight,
                e.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0),
                e.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                e.getAttribute(ExifInterface.TAG_MAKE),
                e.getAttribute(ExifInterface.TAG_MODEL),
                e.latLong,
            )
        }
    }.getOrNull()

    private fun outputFiles(): List<Pair<Uri, String>> {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        return resolver.query(
            collection, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(OutputPublisher.OUTPUT_RELATIVE_PATH), null,
        )?.use { c ->
            buildList { while (c.moveToNext()) add(ContentUris.withAppendedId(collection, c.getLong(0)) to c.getString(1)) }
        } ?: emptyList()
    }

    private fun exists(uri: Uri) =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count > 0 } ?: false

    private fun formatTime(ms: Long) = SimpleDateFormat("d MMM HH:mm", Locale.US).format(Date(ms))

    private companion object {
        /** Photos younger than this may legitimately still be waiting for Vivo's processing. */
        const val IN_FLIGHT_SEC = 180L
        val ROTATED = setOf(ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE)
        val SUFFIX = Regex("(.+)_\\d+\\.heic", RegexOption.IGNORE_CASE)
    }
}
