package com.photoslim.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One row per source photo (MediaStore _ID). The primary key is what prevents a photo
 * from ever being converted twice by the background pipeline.
 */
@Entity(tableName = "conversions", indices = [Index("status"), Index("updatedAt")])
data class ConversionRecord(
    @PrimaryKey val sourceId: Long,
    val sourceName: String,
    val sourceSize: Long,
    val sourceDateAddedSec: Long,
    val status: String,
    val attempts: Int = 0,
    /** Earliest time a PENDING row may be retried (epoch ms). */
    val nextAttemptAt: Long = 0,
    val outputName: String? = null,
    val outputUri: String? = null,
    val outputSize: Long? = null,
    val notes: String? = null,
    val error: String? = null,
    val detectedAt: Long,
    val updatedAt: Long,
    /**
     * Fingerprint of the source as MediaStore reported it when it was converted (SIZE and
     * DATE_MODIFIED). The camera may replace a photo after saving it (Vivo writes a quick
     * version first and the processed one later), so a different fingerprint means the
     * HEIC must be redone. 0 = unknown (rows from before v2: compare size only).
     */
    @ColumnInfo(defaultValue = "0") val seenSize: Long = 0,
    @ColumnInfo(defaultValue = "0") val seenModifiedSec: Long = 0,
    /** How many times the HEIC was redone because the camera replaced the source. */
    @ColumnInfo(defaultValue = "0") val revisions: Int = 0,
) {
    companion object {
        const val PENDING = "PENDING"
        const val IN_PROGRESS = "IN_PROGRESS"
        const val DONE = "DONE"
        const val FAILED = "FAILED"
    }
}

data class StatusCount(val status: String, val count: Int, val sourceBytes: Long, val outputBytes: Long)
