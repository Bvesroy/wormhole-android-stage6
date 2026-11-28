package io.wormhole.android.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.wormhole.android.core.api.FailureCategory
import io.wormhole.android.core.api.TransferDirection
import io.wormhole.android.core.api.TransferStatus
import kotlinx.coroutines.flow.Flow

/**
 * History DAO. Every operation touches only the `transfer_records` table.
 *
 * There is deliberately no file, path, URI, stream, or `ContentResolver`
 * operation anywhere here: [deleteById] and [deleteAllHistory] remove database
 * rows only and can never delete a user file (CONTRACTS.md §2 line 52, §7).
 * No SQL statement or argument is ever logged.
 */
@Dao
interface TransferDao {

    /**
     * Insert a new history row. Conflict aborts rather than silently replacing
     * an existing row, so callers must use [upsert] for idempotent progress.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(record: TransferRecordEntity)

    /**
     * Idempotent upsert by primary key: safe for repeated progress writes.
     * Replaces only the metadata row, never any user file.
     */
    @Upsert
    suspend fun upsert(record: TransferRecordEntity)

    /**
     * Atomic status transition. [completedAt] is set in the same statement so a
     * terminal state and its timestamp cannot be observed out of sync.
     * [failureCategory] is updated together with the status to keep the pair
     * (e.g. BLOCKED_ENGINE_UNAVAILABLE / ENGINE_UNAVAILABLE) consistent.
     */
    @Query(
        """
        UPDATE transfer_records
        SET status = :status,
            failureCategory = :failureCategory,
            completedAt = :completedAt
        WHERE id = :id
        """,
    )
    suspend fun updateStatus(
        id: String,
        status: TransferStatus,
        failureCategory: FailureCategory,
        completedAt: Long? = null,
    ): Int

    /** Returns one history row by id, or null. */
    @Query("SELECT * FROM transfer_records WHERE id = :id")
    suspend fun getById(id: String): TransferRecordEntity?

    /**
     * Observable history query with all three optional filters combined:
     *  - [search]: case-insensitive substring match on the safe display name
     *    and opaque destination label only. Never matches paths or secrets
     *    because those are never stored.
     *  - [status]: exact status equality, or all statuses when null.
     *  - [direction]: exact direction equality, or both when null.
     *
     * Results are always sorted by `startedAt DESC` (newest first). Bindings
     * are parameters, never string concatenation, so a search string cannot
     * alter the query.
     */
    @Query(
        """
        SELECT * FROM transfer_records
        WHERE (:search IS NULL OR :search = ''
               OR lower(displayName) LIKE '%' || lower(:search) || '%'
               OR lower(destinationLabel) LIKE '%' || lower(:search) || '%')
          AND (:status IS NULL OR status = :status)
          AND (:direction IS NULL OR direction = :direction)
        ORDER BY startedAt DESC
        """,
    )
    fun query(
        search: String? = null,
        status: TransferStatus? = null,
        direction: TransferDirection? = null,
    ): Flow<List<TransferRecordEntity>>

    /**
     * Delete one history row. Row-only: the transferred file, if any, is not
     * touched. Returns the number of rows removed (0 or 1).
     */
    @Query("DELETE FROM transfer_records WHERE id = :id")
    suspend fun deleteById(id: String): Int

    /**
     * Delete all history rows. File contents, SAF URIs and user files are never
     * enumerated, opened or deleted by this statement.
     */
    @Query("DELETE FROM transfer_records")
    suspend fun deleteAllHistory(): Int

    /** Count rows; useful for tests and integrity checks, never logged with values. */
    @Query("SELECT COUNT(*) FROM transfer_records")
    suspend fun count(): Int

    /** Example of an atomic multi-step transition, kept for repository use. */
    @Transaction
    suspend fun upsertThenSetStatus(
        record: TransferRecordEntity,
        status: TransferStatus,
        failureCategory: FailureCategory,
        completedAt: Long? = null,
    ) {
        upsert(record)
        updateStatus(record.id, status, failureCategory, completedAt)
    }
}
