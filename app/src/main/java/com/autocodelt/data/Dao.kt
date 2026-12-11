package com.autocodelt.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AppDao {

    // ---- batches ----
    @Insert
    suspend fun insertBatch(batch: BatchEntity): Long

    @Insert
    suspend fun insertCodes(codes: List<CodeEntity>)

    @Query("SELECT * FROM batches ORDER BY id DESC")
    suspend fun allBatches(): List<BatchEntity>

    @Query("SELECT * FROM batches WHERE id = :id")
    suspend fun batch(id: Long): BatchEntity?

    @Query("SELECT id FROM batches WHERE status = 'OPEN' ORDER BY id DESC LIMIT 1")
    suspend fun latestOpenBatchId(): Long?

    @Query("UPDATE batches SET status = :status, note = :note WHERE id = :id")
    suspend fun updateBatch(id: Long, status: String, note: String)

    @Query("DELETE FROM batches WHERE id = :id")
    suspend fun deleteBatch(id: Long)

    // ---- codes ----
    @Query("SELECT * FROM codes WHERE batch_id = :batchId ORDER BY position")
    fun observeCodes(batchId: Long): Flow<List<CodeEntity>>

    @Query("SELECT * FROM codes WHERE batch_id = :batchId ORDER BY position")
    suspend fun codes(batchId: Long): List<CodeEntity>

    @Query("SELECT * FROM codes WHERE batch_id = :batchId AND status = 'PENDING' ORDER BY position LIMIT 1")
    suspend fun nextPending(batchId: Long): CodeEntity?

    @Query("SELECT * FROM codes WHERE batch_id = :batchId AND status IN ('PROCESSING','UNCERTAIN') ORDER BY position")
    suspend fun unresolved(batchId: Long): List<CodeEntity>

    @Query("SELECT COUNT(*) FROM codes WHERE batch_id = :batchId AND status = 'PENDING'")
    suspend fun pendingCount(batchId: Long): Int

    @Query("UPDATE codes SET status = :status, result = :result, raw_text = :raw, updated_at = :now WHERE id = :id")
    suspend fun setStatus(id: Long, status: String, result: String, raw: String, now: Long)

    /** Codes already confirmed successful anywhere in history (to avoid re-running them). */
    @Query("SELECT DISTINCT code FROM codes WHERE status = 'SUCCESS' AND code IN (:codes)")
    suspend fun alreadySucceeded(codes: List<String>): List<String>

    /** Same, but also including codes that may have been consumed (uncertain / processing). */
    @Query("SELECT DISTINCT code FROM codes WHERE status IN ('PROCESSING','UNCERTAIN') AND code IN (:codes)")
    suspend fun alreadyUncertain(codes: List<String>): List<String>

    /** Crash recovery: anything left as PROCESSING when the app died is "uncertain". */
    @Query("UPDATE codes SET status = 'UNCERTAIN', result = :msg, updated_at = :now WHERE batch_id = :batchId AND status = 'PROCESSING'")
    suspend fun markProcessingAsUncertain(batchId: Long, msg: String, now: Long)
}
