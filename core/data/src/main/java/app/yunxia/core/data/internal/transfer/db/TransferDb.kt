package app.yunxia.core.data.internal.transfer.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Enum columns are stored as names (TransferDirection / TransferStatus). */
@Entity(tableName = "transfers", indices = [Index("status"), Index("batchId")])
internal data class TransferEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val batchId: String?,
    val direction: String,
    val displayName: String,
    val bucketName: String,
    val bucketRegion: String,
    /** Object key (single object) or prefix (folder tasks). */
    val key: String,
    /** Upload: source content:// or file:// URI. Download: saved file URI once finished. */
    val localUri: String?,
    val mimeType: String?,
    val totalBytes: Long,
    val doneBytes: Long,
    val bytesPerSecond: Long,
    val partsDone: Int?,
    val partsTotal: Int?,
    val status: String,
    /** JSON UiErrorDto. */
    val errorJson: String?,
    val copiedLink: String?,
    /** JSON payload: UploadPayload / DeletePayload / CopyPayload. */
    val payloadJson: String?,
    /** Waits for an unmetered network (big download). */
    val wifiOnly: Boolean,
    val createdAtMillis: Long,
    val finishedAtMillis: Long?,
)

@Dao
internal interface TransferDao {
    @Query("SELECT * FROM transfers WHERE accountId = :accountId ORDER BY createdAtMillis DESC")
    fun observeAccount(accountId: String): Flow<List<TransferEntity>>

    @Query("SELECT * FROM transfers WHERE accountId = :accountId")
    suspend fun forAccount(accountId: String): List<TransferEntity>

    @Query("SELECT * FROM transfers WHERE id = :id")
    suspend fun get(id: String): TransferEntity?

    @Query("SELECT * FROM transfers WHERE status IN (:statuses) ORDER BY createdAtMillis ASC")
    suspend fun withStatus(statuses: List<String>): List<TransferEntity>

    @Query("SELECT * FROM transfers WHERE batchId = :batchId ORDER BY createdAtMillis ASC")
    suspend fun batch(batchId: String): List<TransferEntity>

    @Insert
    suspend fun insertAll(entities: List<TransferEntity>)

    @Upsert
    suspend fun upsert(entity: TransferEntity)

    @Query(
        "UPDATE transfers SET doneBytes = :done, totalBytes = :total, bytesPerSecond = :bps, " +
            "partsDone = :partsDone, partsTotal = :partsTotal WHERE id = :id",
    )
    suspend fun progress(id: String, done: Long, total: Long, bps: Long, partsDone: Int?, partsTotal: Int?)

    /** Moves [id] to [to] only if it is currently in one of [from]; returns rows changed. */
    @Query("UPDATE transfers SET status = :to WHERE id = :id AND status IN (:from)")
    suspend fun transition(id: String, from: List<String>, to: String): Int

    @Query(
        "UPDATE transfers SET status = :status, errorJson = :errorJson, finishedAtMillis = :finishedAt, " +
            "bytesPerSecond = 0 WHERE id = :id",
    )
    suspend fun finish(id: String, status: String, errorJson: String?, finishedAt: Long?)

    /** Like [finish] but only when the task is still in [from] (a pause/cancel must not be overwritten). */
    @Query(
        "UPDATE transfers SET status = :status, errorJson = :errorJson, finishedAtMillis = :finishedAt, " +
            "bytesPerSecond = 0 WHERE id = :id AND status IN (:from)",
    )
    suspend fun finishIf(id: String, from: List<String>, status: String, errorJson: String?, finishedAt: Long?): Int

    @Query("UPDATE transfers SET `key` = :key, displayName = :displayName, mimeType = :mimeType, totalBytes = :totalBytes WHERE id = :id")
    suspend fun retarget(id: String, key: String, displayName: String, mimeType: String?, totalBytes: Long)

    @Query(
        "UPDATE transfers SET status = :status, wifiOnly = :wifiOnly, errorJson = NULL, " +
            "doneBytes = CASE WHEN :previous = 'Failed' AND direction = 'Upload' THEN 0 ELSE doneBytes END, " +
            "finishedAtMillis = NULL, bytesPerSecond = 0 WHERE id = :id AND status = :previous",
    )
    suspend fun restart(id: String, previous: String, status: String, wifiOnly: Boolean): Int

    @Query("UPDATE transfers SET payloadJson = :payload WHERE id = :id AND status = 'Running'")
    suspend fun prepareCleanup(id: String, payload: String): Int

    /** A running task learned more about itself (e.g. its target turned out to be inside a vault). */
    @Query("UPDATE transfers SET payloadJson = :payload WHERE id = :id AND status = 'Running'")
    suspend fun updateRunningPayload(id: String, payload: String): Int

    @Query(
        "UPDATE transfers SET payloadJson = :payload, status = 'Completed', errorJson = NULL, " +
            "finishedAtMillis = :now, bytesPerSecond = 0 WHERE id = :id AND status = 'Failed'",
    )
    suspend fun keepBoth(id: String, payload: String, now: Long): Int

    @Query("UPDATE transfers SET localUri = :localUri WHERE id = :id")
    suspend fun setLocalUri(id: String, localUri: String?)

    @Query("UPDATE transfers SET copiedLink = :link WHERE id = :id")
    suspend fun setCopiedLink(id: String, link: String?)

    @Query("UPDATE transfers SET status = :to WHERE wifiOnly = 1 AND status = :from")
    suspend fun moveWifiTasks(from: String, to: String): Int

    @Query("DELETE FROM transfers WHERE id = :id")
    suspend fun delete(id: String)

    /** A mixed batch must keep its successes while the remaining uploads can still be retried. */
    @Query(
        "DELETE FROM transfers WHERE accountId = :accountId AND status IN ('Completed', 'Cancelled') " +
            "AND (batchId IS NULL OR batchId NOT IN (SELECT batchId FROM transfers " +
            "WHERE accountId = :accountId AND batchId IS NOT NULL AND status NOT IN ('Completed', 'Cancelled')))",
    )
    suspend fun clearFinished(accountId: String)

    @Query("DELETE FROM transfers WHERE accountId = :accountId")
    suspend fun deleteForAccount(accountId: String)
}

@Database(entities = [TransferEntity::class], version = 1, exportSchema = true)
internal abstract class YunxiaDatabase : RoomDatabase() {
    abstract fun transfers(): TransferDao
}
