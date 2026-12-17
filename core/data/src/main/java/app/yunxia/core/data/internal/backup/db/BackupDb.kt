package app.yunxia.core.data.internal.backup.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import app.yunxia.core.data.internal.backup.IndexedRow
import app.yunxia.core.data.internal.backup.ItemStatus
import app.yunxia.core.data.internal.backup.MediaItem
import app.yunxia.core.data.internal.backup.MediaKind
import app.yunxia.core.data.internal.backup.SyncPlan
import kotlinx.coroutines.flow.Flow

/**
 * One row per media item that was ever in the backup scope. Identity = [mediaId] + [dateModified] + [size];
 * enums are stored by name.
 */
@Entity(tableName = "backup_items", indices = [Index("status"), Index("bucketId")])
internal data class BackupItemEntity(
    @PrimaryKey val mediaId: Long,
    val kind: MediaKind,
    val bucketId: String,
    val displayName: String,
    val mimeType: String?,
    val size: Long,
    val dateAddedMillis: Long,
    val dateTakenMillis: Long?,
    /** MediaStore DATE_MODIFIED, seconds. */
    val dateModified: Long,
    /** Object key once backed up (or found in the cloud). */
    val targetKey: String?,
    val status: ItemStatus,
    val attempts: Int,
    /** JSON UiErrorDto of the last failed attempt. */
    val lastError: String?,
    val updatedAt: Long,
) {
    fun toMediaItem() = MediaItem(mediaId, kind, bucketId, displayName, size, dateAddedMillis, dateTakenMillis, dateModified, mimeType)

    companion object {
        fun pending(item: MediaItem, now: Long) = BackupItemEntity(
            mediaId = item.id, kind = item.kind, bucketId = item.bucketId, displayName = item.displayName,
            mimeType = item.mimeType, size = item.size, dateAddedMillis = item.dateAddedMillis,
            dateTakenMillis = item.dateTakenMillis, dateModified = item.dateModified, targetKey = null,
            status = ItemStatus.Pending, attempts = 0, lastError = null, updatedAt = now,
        )
    }
}

internal data class CountsRow(val done: Int, val pending: Int, val pendingBytes: Long, val failed: Int)

internal data class IdentityRow(val mediaId: Long, val dateModified: Long, val size: Long)

@Dao
internal abstract class BackupItemDao {

    @Query(
        "SELECT mediaId, kind, bucketId, displayName, size, dateModified, dateAddedMillis, dateTakenMillis, mimeType, status " +
            "FROM backup_items",
    )
    abstract suspend fun index(): List<IndexedRow>

    @Query("SELECT * FROM backup_items WHERE mediaId = :id")
    abstract suspend fun get(id: Long): BackupItemEntity?

    /** Newest first: recent photos are the ones most worth protecting while a backlog uploads. */
    @Query(
        "SELECT * FROM backup_items WHERE status = 'Pending' AND bucketId IN (:albums) AND kind IN (:kinds) " +
            "AND dateAddedMillis >= :minAdded ORDER BY dateAddedMillis DESC, mediaId DESC",
    )
    abstract suspend fun pending(albums: List<String>, kinds: List<String>, minAdded: Long): List<BackupItemEntity>

    /** Done counts every kind and date of the selected albums: those files are in the cloud either way. */
    @Query(
        "SELECT " +
            "COALESCE(SUM(status = 'Done'), 0) AS done, " +
            "COALESCE(SUM(status = 'Pending' AND kind IN (:kinds) AND dateAddedMillis >= :minAdded), 0) AS pending, " +
            "COALESCE(SUM(CASE WHEN status = 'Pending' AND kind IN (:kinds) AND dateAddedMillis >= :minAdded THEN size ELSE 0 END), 0) AS pendingBytes, " +
            "COALESCE(SUM(status = 'Failed' AND kind IN (:kinds) AND dateAddedMillis >= :minAdded), 0) AS failed " +
            "FROM backup_items WHERE bucketId IN (:albums)",
    )
    abstract fun observeCounts(albums: List<String>, kinds: List<String>, minAdded: Long): Flow<CountsRow>

    /** Permanent failures and items waiting for an automatic retry. */
    @Query(
        "SELECT * FROM backup_items WHERE (status = 'Failed' OR (status = 'Pending' AND attempts > 0)) " +
            "AND bucketId IN (:albums) AND kind IN (:kinds) AND dateAddedMillis >= :minAdded ORDER BY updatedAt DESC",
    )
    abstract fun observeFailures(albums: List<String>, kinds: List<String>, minAdded: Long): Flow<List<BackupItemEntity>>

    @Query("SELECT mediaId, dateModified, size FROM backup_items WHERE status = 'Done'")
    abstract suspend fun doneIdentities(): List<IdentityRow>

    @Upsert
    abstract suspend fun upsert(items: List<BackupItemEntity>)

    @Query(
        "UPDATE backup_items SET bucketId = :bucketId, displayName = :displayName, mimeType = :mimeType, " +
            "dateAddedMillis = :dateAddedMillis, dateTakenMillis = :dateTakenMillis WHERE mediaId = :id",
    )
    abstract suspend fun updateMetadata(
        id: Long, bucketId: String, displayName: String, mimeType: String?, dateAddedMillis: Long, dateTakenMillis: Long?,
    )

    @Query("DELETE FROM backup_items WHERE mediaId IN (:ids)")
    abstract suspend fun delete(ids: List<Long>)

    @Query("UPDATE backup_items SET status = 'Done', targetKey = :key, attempts = 0, lastError = NULL, updatedAt = :now WHERE mediaId = :id")
    abstract suspend fun markDone(id: Long, key: String, now: Long)

    @Query("UPDATE backup_items SET status = :status, attempts = :attempts, lastError = :error, updatedAt = :now WHERE mediaId = :id")
    abstract suspend fun markAttempt(id: Long, status: ItemStatus, attempts: Int, error: String?, now: Long)

    /** Failed items and those waiting for an automatic retry start over with a fresh attempt budget. */
    @Query(
        "UPDATE backup_items SET status = 'Pending', attempts = 0, lastError = NULL, updatedAt = :now " +
            "WHERE status = 'Failed' OR (status = 'Pending' AND attempts > 0)",
    )
    abstract suspend fun resetFailed(now: Long): Int

    /** The destination changed: whatever is recorded as done refers to the old one. HEAD dedupe re-confirms quickly. */
    @Query("UPDATE backup_items SET status = 'Pending', targetKey = NULL, attempts = 0, lastError = NULL, updatedAt = :now")
    abstract suspend fun resetAll(now: Long)

    @Transaction
    open suspend fun apply(plan: SyncPlan, now: Long) {
        val fresh = plan.inserts + plan.resets
        if (fresh.isNotEmpty()) fresh.chunked(500).forEach { chunk -> upsert(chunk.map { BackupItemEntity.pending(it, now) }) }
        plan.updates.forEach { updateMetadata(it.id, it.bucketId, it.displayName, it.mimeType, it.dateAddedMillis, it.dateTakenMillis) }
        plan.deletes.chunked(500).forEach { delete(it) }
    }
}

@Database(entities = [BackupItemEntity::class], version = 1, exportSchema = true)
internal abstract class BackupDatabase : RoomDatabase() {
    abstract fun items(): BackupItemDao
}
