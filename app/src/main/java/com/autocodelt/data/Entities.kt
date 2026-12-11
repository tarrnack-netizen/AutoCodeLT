package com.autocodelt.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object CodeStatus {
    const val PENDING = "PENDING"
    const val PROCESSING = "PROCESSING"   // submitted, result not yet confirmed
    const val SUCCESS = "SUCCESS"
    const val FAILED = "FAILED"
    const val UNCERTAIN = "UNCERTAIN"     // outcome unknown: needs the user's decision
}

object BatchStatus {
    const val OPEN = "OPEN"
    const val COMPLETED = "COMPLETED"
}

@Entity(tableName = "batches")
data class BatchEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val status: String = BatchStatus.OPEN,
    /** Last known stop reason / note, shown on resume. */
    val note: String = ""
)

@Entity(
    tableName = "codes",
    foreignKeys = [ForeignKey(
        entity = BatchEntity::class,
        parentColumns = ["id"],
        childColumns = ["batch_id"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("batch_id"), Index(value = ["batch_id", "position"], unique = true), Index("code")]
)
data class CodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "batch_id") val batchId: Long,
    val position: Int,
    val code: String,
    val status: String = CodeStatus.PENDING,
    /** Card number (success) or failure/unknown message. */
    val result: String = "",
    /** Raw text seen on screen, for troubleshooting. */
    @ColumnInfo(name = "raw_text") val rawText: String = "",
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0
)
