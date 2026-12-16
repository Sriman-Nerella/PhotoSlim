package com.photoslim.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversionDao {

    @Query("SELECT * FROM conversions WHERE sourceId = :id")
    suspend fun get(id: Long): ConversionRecord?

    @Query("SELECT * FROM conversions WHERE sourceId IN (:ids)")
    suspend fun getAll(ids: List<Long>): List<ConversionRecord>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: ConversionRecord)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(record: ConversionRecord): Long

    @Update
    suspend fun update(record: ConversionRecord)

    /**
     * Atomically takes ownership of a photo. Returns the claimed row, or null if another
     * run already finished it or is working on it right now.
     */
    @Transaction
    suspend fun claim(candidate: ConversionRecord, now: Long, staleBefore: Long, force: Boolean): ConversionRecord? {
        val existing = get(candidate.sourceId)
        if (existing != null && !force) {
            when (existing.status) {
                ConversionRecord.DONE, ConversionRecord.FAILED -> return null
                ConversionRecord.IN_PROGRESS -> if (existing.updatedAt > staleBefore) return null
            }
        }
        // A finished row being redone (camera replaced the photo, or a manual run) starts a
        // fresh attempt count; an unfinished one continues counting towards MAX_ATTEMPTS.
        val finished = existing?.status == ConversionRecord.DONE || existing?.status == ConversionRecord.FAILED
        val claimed = (existing ?: candidate).copy(
            status = ConversionRecord.IN_PROGRESS,
            attempts = if (existing == null || finished) 1 else existing.attempts + 1,
            error = null,
            updatedAt = now,
        )
        upsert(claimed)
        return claimed
    }

    @Query(
        "SELECT status, COUNT(*) AS count, COALESCE(SUM(sourceSize),0) AS sourceBytes, " +
            "COALESCE(SUM(outputSize),0) AS outputBytes FROM conversions GROUP BY status",
    )
    fun counts(): Flow<List<StatusCount>>

    @Query("SELECT COUNT(DISTINCT outputUri) FROM conversions WHERE outputUri IN (:uris)")
    suspend fun countByOutputUri(uris: List<String>): Int

    @Query("SELECT COUNT(*) FROM conversions WHERE status = 'DONE' AND updatedAt >= :since")
    suspend fun doneSince(since: Long): Int

    @Query("SELECT * FROM conversions")
    suspend fun all(): List<ConversionRecord>

    @Query("SELECT * FROM conversions ORDER BY updatedAt DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<ConversionRecord>>

    /** History list. [statuses] empty = all. Newest first by detection time (stable when redone). */
    @Query(
        "SELECT * FROM conversions WHERE (:all OR status IN (:statuses)) " +
            "ORDER BY sourceDateAddedSec DESC, sourceId DESC LIMIT :limit",
    )
    fun history(all: Boolean, statuses: List<String>, limit: Int): Flow<List<ConversionRecord>>

    @Query("SELECT COUNT(*) FROM conversions WHERE status = 'DONE' AND updatedAt >= :since")
    fun doneSinceFlow(since: Long): Flow<Int>

    @Query("SELECT * FROM conversions WHERE status = 'DONE' ORDER BY updatedAt DESC LIMIT 1")
    fun lastDone(): Flow<ConversionRecord?>

    /** Puts a FAILED photo back in the queue with a fresh attempt count. */
    @Query(
        "UPDATE conversions SET status = 'PENDING', attempts = 0, nextAttemptAt = 0, error = NULL, " +
            "updatedAt = :now WHERE sourceId = :id AND status = 'FAILED'",
    )
    suspend fun retry(id: Long, now: Long): Int
}
