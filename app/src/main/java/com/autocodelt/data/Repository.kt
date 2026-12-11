package com.autocodelt.data

import android.content.Context
import androidx.room.withTransaction

/** Result of checking a fresh list of codes against history before creating a batch. */
data class PrepareResult(
    val toRun: List<String>,
    val alreadySucceeded: List<String>,
    val alreadyUncertain: List<String>
)

class Repository(context: Context) {
    val db = AppDatabase.get(context)
    val dao = db.dao()

    /** Splits [codes] into runnable ones and ones that history says must not be re-run blindly. */
    suspend fun prepare(codes: List<String>): PrepareResult {
        if (codes.isEmpty()) return PrepareResult(emptyList(), emptyList(), emptyList())
        val done = HashSet<String>()
        val uncertain = HashSet<String>()
        // SQLite variable limit: query in chunks
        codes.chunked(500).forEach { chunk ->
            done += dao.alreadySucceeded(chunk)
            uncertain += dao.alreadyUncertain(chunk)
        }
        val run = codes.filter { it !in done && it !in uncertain }
        return PrepareResult(run, codes.filter { it in done }, codes.filter { it in uncertain })
    }

    suspend fun createBatch(codes: List<String>): Long = db.withTransaction {
        val now = System.currentTimeMillis()
        val id = dao.insertBatch(BatchEntity(createdAt = now))
        dao.insertCodes(codes.mapIndexed { i, c ->
            CodeEntity(batchId = id, position = i, code = c, updatedAt = now)
        })
        id
    }
}
