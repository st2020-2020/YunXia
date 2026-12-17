package app.yunxia.core.data.internal.backup

import android.net.Uri
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.OssGateway
import app.yunxia.core.oss.StorageClass
import app.yunxia.core.oss.UploadRequest
import app.yunxia.core.oss.UploadSource
import java.io.File

/** The two cloud operations a backup needs, so the naming/dedupe algorithm can be tested without OSS. */
internal interface RemoteTarget {
    suspend fun head(key: String): HeadResult

    /** Uploads with forbid-overwrite; a taken key fails with [OssErrorKind.ObjectAlreadyExists]. */
    suspend fun upload(key: String)
}

internal data class BackupResult(val key: String, val uploaded: Boolean)

/**
 * Finds the object name for one item and uploads it:
 * HEAD `name` → same size: already backed up; different size: try `name (2)`, `name (3)`…; missing: upload.
 * The upload uses forbid-overwrite, so a file appearing between HEAD and PUT is never replaced;
 * that name is checked again instead.
 */
internal object BackupUploader {
    /** How often one name is re-checked after losing a HEAD/PUT race before moving on. */
    private const val MAX_RECHECKS = 2

    suspend fun backUp(keyFor: (Int) -> String, localSize: Long, remote: RemoteTarget): BackupResult {
        var n = 1
        var rechecks = 0
        while (n <= BackupKeys.MAX_NAME_INDEX) {
            val key = keyFor(n)
            val head = remote.head(key)
            when (BackupRules.decide(head, localSize)) {
                NameDecision.AlreadyBackedUp -> return BackupResult(key, uploaded = false)
                NameDecision.NextName -> { n++; rechecks = 0 }
                NameDecision.Upload -> try {
                    remote.upload(key)
                    return BackupResult(key, uploaded = true)
                } catch (e: OssException) {
                    if (e.kind != OssErrorKind.ObjectAlreadyExists) throw e
                    // Without HEAD we cannot compare sizes: keep both files rather than risk losing one.
                    if (head == HeadResult.Unknown || ++rechecks > MAX_RECHECKS) { n++; rechecks = 0 }
                }
            }
        }
        throw OssException(OssErrorKind.ObjectAlreadyExists, message = "目标文件夹里同名文件过多")
    }
}

/** [RemoteTarget] backed by an [OssGateway], uploading one media item's original bytes. */
internal class OssRemoteTarget(
    private val gateway: OssGateway,
    private val bucket: BucketRef,
    private val source: Uri,
    private val size: Long,
    private val contentType: String?,
    private val storageClass: StorageClass,
    /** Per-item multipart checkpoint directory; large videos resume from it after a stop. */
    private val checkpointDir: File,
    private val onProgress: (done: Long, total: Long) -> Unit,
) : RemoteTarget {

    override suspend fun head(key: String): HeadResult = try {
        HeadResult.Exists(gateway.headObject(bucket, key).size)
    } catch (e: OssException) {
        when {
            e.kind == OssErrorKind.NoSuchKey -> HeadResult.Missing
            // Missing oss:GetObject is fine for a write-only RAM policy; a wrong region is not.
            e.kind == OssErrorKind.AccessDenied && e.endpointRegionHint == null -> HeadResult.Unknown
            else -> throw e
        }
    }

    override suspend fun upload(key: String) {
        gateway.upload(
            UploadRequest(
                bucket = bucket,
                key = key,
                source = UploadSource.ContentUri(source, size),
                contentType = contentType,
                storageClass = storageClass,
                forbidOverwrite = true,
                checkpointDir = checkpointDir,
            ),
            onProgress,
        )
    }
}
