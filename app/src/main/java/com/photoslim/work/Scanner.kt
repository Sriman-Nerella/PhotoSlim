package com.photoslim.work

import com.photoslim.util.TAG
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import com.photoslim.convert.JpegInspector
import android.util.Log
import com.photoslim.convert.Converter
import com.photoslim.convert.HeicCapability
import com.photoslim.data.AppDatabase
import com.photoslim.data.ConversionRecord
import com.photoslim.data.Settings
import com.photoslim.media.CameraSource
import com.photoslim.util.Permissions
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The scan itself, shared by [ScanWorker] (WorkManager) and the Reliable-mode WatchService.
 * Finds camera JPEGs added since the watermark with no finished record, checks each is
 * fully written, and converts them one by one. Scans never overlap within the process.
 */
object Scanner {

    private const val MAX_ROUNDS = 10
    private const val STABILITY_WINDOW_MS = 1_500L
    private const val TAIL_BYTES = 512 * 1024
    /** Scan reason used by the "Check now" button: ignores pause and screen-off. */
    const val MANUAL_REASON = "manual"

    /** [retryInMs] is set when some photo should be looked at again later. */
    data class Result(val converted: Int, val failed: Int, val retryInMs: Long?)

    private val lock = Mutex()
    @Volatile private var capability: HeicCapability.Info? = null

    suspend fun scan(context: Context, reason: String): Result = lock.withLock {
        val ctx = context.applicationContext
        val settings = Settings(ctx)
        if (!settings.autoConvert) return@withLock Result(0, 0, null)
        if (!Permissions.hasFullImageAccess(ctx)) {
            finish(settings, "Skipped ($reason): no full photo access")
            return@withLock Result(0, 0, null)
        }
        val cap = capability ?: HeicCapability.detect().also { capability = it }
        if (!cap.supported) {
            // Report the limitation; never mark photos failed or fall back to another format.
            finish(settings, "Skipped ($reason): ${cap.kind}")
            return@withLock Result(0, 0, null)
        }
        if (settings.watermarkSec == 0L) settings.watermarkSec = System.currentTimeMillis() / 1000

        val dao = AppDatabase.get(ctx).conversions()
        val runner = ConversionRunner(ctx)
        val options = Converter.Options(quality = settings.quality, preserveGps = settings.preserveGps)
        var converted = 0
        var failed = 0
        var waitMs = Long.MAX_VALUE
        val manual = reason == MANUAL_REASON
        var waiting = 0
        var blocked: ScanPolicy.Gate? = null

        // Repeat while work is found: more photos may arrive during a batch.
        for (round in 0 until MAX_ROUNDS) {
            val now = System.currentTimeMillis()
            val photos = CameraSource.since(ctx.contentResolver, maxOf(settings.watermarkSec, settings.scanFromSec))
            if (photos.isEmpty()) break
            // Chunked: SQLite limits the number of variables in one IN (...) list.
            val records = photos.map { it.id }.chunked(500).flatMap { dao.getAll(it) }.associateBy { it.sourceId }
            if (round == 0) advanceScanWindow(settings, photos, records, now)

            val ready = ArrayList<Pair<CameraSource.Photo, ConversionRunner.Mode>>()
            for (p in photos) {
                val rec = records[p.id]
                when (ScanPolicy.decide(p.dateAddedSec, p.size, p.dateModifiedSec, rec, now)) {
                    ScanPolicy.Decision.PROCESS -> {
                        // Vivo saves a quick JPEG first and replaces it with the processed one
                        // later; give the final version a short chance to arrive first.
                        val hold = rec?.outputUri == null && ScanPolicy.holdQuickVersion(looksQuick(ctx, p), p.dateAddedSec, now)
                        if (hold) {
                            waitMs = minOf(waitMs, (p.dateAddedSec + ScanPolicy.QUICK_VERSION_HOLD_SEC) * 1000 - now)
                        } else {
                            ready += p to ConversionRunner.Mode.NEW
                        }
                    }
                    ScanPolicy.Decision.REDO -> {
                        Log.i(TAG, "${p.displayName}: replaced by the camera (${rec?.seenSize} -> ${p.size} bytes), redoing HEIC")
                        ready += p to ConversionRunner.Mode.REDO
                    }
                    ScanPolicy.Decision.WAIT -> waitMs = minOf(waitMs, retryDelay(p, rec, now))
                    ScanPolicy.Decision.SKIP -> Unit
                }
            }
            if (ready.isEmpty()) break

            gate(ctx, settings, manual).let { g ->
                if (g != ScanPolicy.Gate.RUN) { blocked = g; waiting = ready.size }
            }
            if (blocked != null) break

            // Size must be stable across a short interval (camera may still be writing), and
            // MediaStore must have caught up, since its SIZE is the fingerprint we record.
            val before = ready.associate { (p, _) -> p.id to CameraSource.fileSize(ctx.contentResolver, p.uri) }
            delay(STABILITY_WINDOW_MS)
            for ((index, item) in ready.withIndex()) {
                val (p, mode) = item
                val g = gate(ctx, settings, manual)
                if (g != ScanPolicy.Gate.RUN) { blocked = g; waiting = ready.size - index; break }
                val size = CameraSource.fileSize(ctx.contentResolver, p.uri)
                if (size == null || size == 0L || size != before[p.id] || size != p.size) {
                    waitMs = minOf(waitMs, 5_000)
                    continue
                }
                when (val outcome = runner.run(p, options, mode)) {
                    is Converter.Outcome.Success -> converted++
                    is Converter.Outcome.Failure -> {
                        failed++
                        val rec = dao.get(p.id)
                        if (rec?.status == ConversionRecord.PENDING) {
                            waitMs = minOf(waitMs, rec.nextAttemptAt - System.currentTimeMillis())
                        }
                        Log.w(TAG, "${p.displayName}: ${outcome.reason}")
                    }
                    null -> Unit // claimed elsewhere
                }
            }
            if (blocked != null) break
        }

        when (blocked) {
            // Pause ends with its own resume job; the screen-off broadcast (Reliable mode) or this
            // recheck picks up photos held for the screen.
            ScanPolicy.Gate.PAUSED -> waitMs = Long.MAX_VALUE
            ScanPolicy.Gate.SCREEN_ON -> waitMs = minOf(waitMs, ScanPolicy.SCREEN_ON_RECHECK_MS)
            else -> Unit
        }
        settings.waitingCount = waiting
        val retry = if (waitMs == Long.MAX_VALUE) null else waitMs.coerceAtLeast(5_000)
        val held = when (blocked) {
            ScanPolicy.Gate.PAUSED -> ", $waiting waiting (paused)"
            ScanPolicy.Gate.SCREEN_ON -> ", $waiting waiting for screen off"
            else -> ""
        }
        finish(settings, "Scan ($reason): $converted converted, $failed failed$held" +
            (retry?.let { ", retry in ${it / 1000}s" } ?: ""))
        Result(converted, failed, retry)
    }

    /**
     * True when every changed URI is one of our own published HEICs. Publishing output
     * fires the same MediaStore notifications as a new camera photo; those need no scan.
     */
    suspend fun onlyOwnOutput(context: Context, uris: Collection<Uri>): Boolean {
        if (uris.isEmpty()) return false
        val strings = uris.map { it.toString() }
        if (strings.any { it.substringAfterLast('/').toLongOrNull() == null }) return false
        return AppDatabase.get(context).conversions().countByOutputUri(strings) == strings.toSet().size
    }

    /**
     * Moves the start of future scans past photos that need no more attention: finished more
     * than [ScanPolicy.REDO_WINDOW_SEC] ago. Keeps scans small however large the library grows.
     * Never passes an unfinished photo, so nothing taken while paused or failing is skipped.
     */
    private fun advanceScanWindow(settings: Settings, photos: List<CameraSource.Photo>, records: Map<Long, ConversionRecord>, now: Long) {
        val from = ScanPolicy.scanFrom(photos.map { it.dateAddedSec to records[it.id]?.status }, now)
        if (from > settings.scanFromSec) settings.scanFromSec = from
    }

    private fun gate(ctx: Context, settings: Settings, manual: Boolean): ScanPolicy.Gate = ScanPolicy.gate(
        System.currentTimeMillis(), settings.pausedUntil, settings.screenOffOnly,
        ctx.getSystemService(PowerManager::class.java).isInteractive, manual,
    )

    private val isVivo = Build.MANUFACTURER.lowercase().let { it.contains("vivo") || it.contains("iqoo") } ||
        Build.BRAND.lowercase().let { it.contains("vivo") || it.contains("iqoo") }

    /** On Vivo/iQOO: a JPEG without Vivo's "streaminfo" trailer is probably the quick version. */
    private fun looksQuick(ctx: Context, p: CameraSource.Photo): Boolean {
        if (!isVivo) return false
        val tail = CameraSource.readTail(ctx.contentResolver, p.uri, TAIL_BYTES) ?: return false
        return !JpegInspector.hasVivoStreamInfo(tail)
    }

    private fun retryDelay(p: CameraSource.Photo, rec: ConversionRecord?, now: Long): Long =
        if (rec?.status == ConversionRecord.PENDING && rec.nextAttemptAt > now) rec.nextAttemptAt - now
        else (p.dateAddedSec + ScanPolicy.MIN_AGE_SEC) * 1000 - now

    private fun finish(settings: Settings, summary: String) {
        Log.i(TAG, summary)
        settings.lastScanAt = System.currentTimeMillis()
        settings.lastScanSummary = summary
    }
}
