package app.yunxia.core.data.fake

import app.yunxia.core.data.VaultRepository
import app.yunxia.core.data.Account
import app.yunxia.core.data.AccountInput
import app.yunxia.core.data.AccountRepository
import app.yunxia.core.data.AppLock
import app.yunxia.core.data.AppSettings
import app.yunxia.core.data.BackupRepository
import app.yunxia.core.data.BucketRepository
import app.yunxia.core.data.BucketSummary
import app.yunxia.core.data.ConnectionTestResult
import app.yunxia.core.data.CredentialType
import app.yunxia.core.data.DataGraph
import app.yunxia.core.data.DeleteEstimate
import app.yunxia.core.data.Favorite
import app.yunxia.core.data.FileDetails
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKinds
import app.yunxia.core.data.FilePage
import app.yunxia.core.data.HistoryRepository
import app.yunxia.core.data.LinkFormatter
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.RenameResult
import app.yunxia.core.data.SettingsRepository
import app.yunxia.core.data.ShareLink
import app.yunxia.core.data.ShareRequest
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferRepository
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.TransferTask
import app.yunxia.core.data.UiError
import app.yunxia.core.data.UploadItem
import app.yunxia.core.data.UploadOptions
import app.yunxia.core.data.internal.bucket.isPublic
import app.yunxia.core.data.withFileFavorite
import app.yunxia.core.data.SecurityRepository
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.BucketStat
import app.yunxia.core.oss.EndpointMode
import app.yunxia.core.oss.StorageClass
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Sample data shared by the fakes; handy for @Preview state too. */
object FakeData {
    private const val NOW = 1_796_900_000_000L // 2026-12-10

    val bucket = BucketRef("photos-prod", "cn-hangzhou")
    val blogBucket = BucketRef("blog-assets", "cn-shanghai")

    val account = Account(
        id = "fake-1", name = "个人博客", type = CredentialType.AccessKey, accessKeyIdMasked = "LTAI5t••••Kp3",
        manualBuckets = null, endpointMode = EndpointMode.Public, stsExpiresAtMillis = null, colorIndex = 0,
        createdAtMillis = NOW,
    )

    val buckets = listOf(
        BucketSummary(bucket, StorageClass.Standard, Acl.Private, BucketStat(52_183_000_000, 12_904)),
        BucketSummary(blogBucket, StorageClass.Standard, Acl.PublicRead, BucketStat(1_288_000_000, 842)),
        BucketSummary(BucketRef("backup-cold", "cn-beijing"), StorageClass.Archive, null, null),
    )

    fun file(name: String, size: Long, prefix: String = "2026/", bucketRef: BucketRef = bucket) = FileItem.File(
        name = name, bucket = bucketRef, key = prefix + name, size = size, lastModifiedMillis = NOW - 3_600_000,
        eTag = "\"9b2cf535f27731c974343645a3985328\"", storageClass = StorageClass.Standard, kind = FileKinds.of(name),
    )

    val root = Location(bucket, "2026/")

    val page = FilePage(
        listOf(
            FileItem.Folder("12月", root.child("12月")),
            FileItem.Folder("截图", root.child("截图")),
            file("IMG_2041.jpg", 1_887_436),
            file("trip.mp4", 248_000_000),
            file("notes.md", 4_096),
            file("report.pdf", 3_400_000),
        ),
        nextToken = null,
    )

    val transfers = listOf(
        TransferTask(
            "t1", TransferDirection.Upload, "IMG_2041.jpg", bucket, "2026/IMG_2041.jpg", null, 3_565_158, 2_202_009,
            1_258_291, null, null, TransferStatus.Running, null, null, NOW, null,
        ),
        TransferTask(
            "t2", TransferDirection.Download, "trip.mp4", bucket, "2026/trip.mp4", null, 248_000_000, 0, 0, null, null,
            TransferStatus.WaitingForWifi, null, null, NOW - 1000, null,
        ),
        TransferTask(
            "t3", TransferDirection.Upload, "draft.docx", bucket, "docs/draft.docx", null, 120_000, 0, 0, null, null,
            TransferStatus.Failed, accessDenied, null, NOW - 2000, NOW - 1500,
        ),
    )

    val accessDenied: UiError
        get() = UiError(
            kind = app.yunxia.core.data.ErrorKind.AccessDenied,
            title = "没有写入这个目录的权限",
            message = "当前 AccessKey 所属的 RAM 账号缺少 oss:PutObject 权限。请在 RAM 控制台为它添加下面的权限策略，然后重试。",
            code = "AccessDenied",
            requestId = "6756A1B2C3D4E5F601234567",
            suggestedPolicy = "{\n  \"Version\": \"1\",\n  \"Statement\": [\n    {\n      \"Effect\": \"Allow\",\n      \"Action\": [\n        \"oss:PutObject\"\n      ],\n      \"Resource\": [\n        \"acs:oss:*:*:photos-prod/docs/*\"\n      ]\n    }\n  ]\n}",
        )
}

class FakeAccountRepository(accounts: List<Account> = listOf(FakeData.account)) : AccountRepository {
    private val _accounts = MutableStateFlow(accounts)
    private val _current = MutableStateFlow(accounts.firstOrNull())
    override val accounts: StateFlow<List<Account>> = _accounts.asStateFlow()
    override val current: StateFlow<Account?> = _current.asStateFlow()
    var nextTestResult = ConnectionTestResult(ok = true, bucketCount = 3, regionCount = 2, canListBuckets = true, canReadObjects = true, clockSkewSeconds = 2)

    override suspend fun testConnection(input: AccountInput) = nextTestResult

    override suspend fun add(input: AccountInput): Account {
        val a = FakeData.account.copy(
            id = "fake-${_accounts.value.size + 1}", name = input.name.ifBlank { "阿里云账号" },
            type = if (input.securityToken.isNullOrBlank()) CredentialType.AccessKey else CredentialType.Sts,
            colorIndex = _accounts.value.size % 6,
        )
        _accounts.update { it + a }
        _current.value = a
        return a
    }

    override suspend fun update(id: String, input: AccountInput): Account {
        val a = _accounts.value.first { it.id == id }.let { it.copy(name = input.name.ifBlank { it.name }) }
        _accounts.update { list -> list.map { if (it.id == id) a else it } }
        if (_current.value?.id == id) _current.value = a
        return a
    }

    override suspend fun remove(id: String) {
        _accounts.update { list -> list.filterNot { it.id == id } }
        if (_current.value?.id == id) _current.value = _accounts.value.firstOrNull()
    }

    override suspend fun switchTo(id: String) {
        _current.value = _accounts.value.firstOrNull { it.id == id } ?: _current.value
    }
}

class FakeBucketRepository(buckets: List<BucketSummary> = FakeData.buckets) : BucketRepository {
    override val buckets = MutableStateFlow(buckets)
    override val loading = MutableStateFlow(false)
    override val error = MutableStateFlow<UiError?>(null)
    override val favorites = MutableStateFlow(listOf(Favorite(FakeData.root, "照片 2026")))
    override suspend fun refresh() {}
    override suspend fun spacesForUpload(accountId: String) = buckets.value
    override suspend fun addFavorite(location: Location, label: String) {
        favorites.update { list -> list.filterNot { it.fileKey == null && it.location == location } + Favorite(location, label) }
    }
    override suspend fun setFileFavorite(bucket: BucketRef, key: String, enabled: Boolean) {
        favorites.update { it.withFileFavorite(bucket, key, enabled) }
    }

    override suspend fun removeFavorite(location: Location) {
        favorites.update { list -> list.filterNot { it.fileKey == null && it.location == location } }
    }
}

class FakeObjectRepository(
    private val page: FilePage = FakeData.page,
    var fileAcl: Acl? = Acl.Private,
) : ObjectRepository {
    override suspend fun effectiveAcl(bucket: BucketRef, key: String): Acl? = fileAcl
    override suspend fun cachedPage(location: Location) = page
    override suspend fun listPage(location: Location, token: String?, pageSize: Int) = page
    override suspend fun uploadPage(accountId: String, location: Location, token: String?) = listPage(location, token)
    override suspend fun search(location: Location, query: String, token: String?) =
        FilePage(page.items.filter {
            val key = when (it) {
                is FileItem.Folder -> it.location.prefix
                is FileItem.File -> it.key
            }
            val q = query.trim().trimStart('/')
            q.isNotEmpty() && key.startsWith(location.prefix + q)
        }, null)

    override suspend fun details(bucket: BucketRef, key: String): FileDetails {
        val file = page.items.filterIsInstance<FileItem.File>().firstOrNull { it.key == key } ?: FakeData.file(key.substringAfterLast('/'), 1_887_436)
        val publicUrl = if (fileAcl.isPublic()) previewUrl(bucket, key).substringBefore('?') else null
        return FileDetails(file, "image/jpeg", "1234567890", emptyMap(), fileAcl, publicUrl, 2560 to 1440)
    }

    override suspend fun createFolder(parent: Location, name: String) = parent.child(name)
    override suspend fun estimateDelete(bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>) =
        DeleteEstimate(keys.size + folderPrefixes.size * 10L, 12_582_912, null)
    override suspend fun delete(bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>): String? = null
    override suspend fun rename(bucket: BucketRef, key: String, newName: String): RenameResult {
        val path = key.trimEnd('/')
        return RenameResult(path.take(path.lastIndexOf('/') + 1) + newName + if (key.endsWith('/')) "/" else "")
    }
    override suspend fun move(bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>, target: Location): String? = null
    override suspend fun copy(bucket: BucketRef, keys: List<String>, target: Location): String? = null
    override fun thumbnailUrl(file: FileItem.File, sizePx: Int): String? = null
    override fun thumbnailCacheKey(file: FileItem.File, sizePx: Int) = "${file.bucket.name}/${file.key}@${file.eTag.orEmpty()}#$sizePx"
    override fun previewUrl(bucket: BucketRef, key: String, process: String?) = "https://${bucket.name}.oss-${bucket.region}.aliyuncs.com/$key?x-oss-signature=fake"
    override suspend fun shareLink(bucket: BucketRef, key: String, request: ShareRequest): ShareLink {
        val url = if (request.expirySeconds == null) {
            check(fileAcl.isPublic())
            previewUrl(bucket, key).substringBefore('?')
        } else previewUrl(bucket, key)
        return ShareLink(url, LinkFormatter.format(url, key.substringAfterLast('/'), request.format),
            request.expirySeconds?.let { System.currentTimeMillis() + it * 1000 }, maxShareExpirySeconds())
    }
    override fun maxShareExpirySeconds() = 604_800L
    override suspend fun readText(bucket: BucketRef, key: String, maxBytes: Long) = "# notes\n\nHello from 云匣."
}

class FakeTransferRepository(tasks: List<TransferTask> = FakeData.transfers) : TransferRepository {
    private val state = MutableStateFlow(tasks)
    override val tasks: Flow<List<TransferTask>> = state.asStateFlow()
    override suspend fun enqueueUploads(items: List<UploadItem>, target: Location, options: UploadOptions, expectedAccountId: String?) = items.map { it.uri }
    override suspend fun enqueueDownload(file: FileItem.File) = file.key
    override suspend fun enqueueQuickUpload(items: List<UploadItem>) = items.map { it.uri }
    override fun shouldConfirmDownload(bytes: Long) = bytes >= 500L * 1024 * 1024
    private fun set(id: String, status: TransferStatus) = state.update { list -> list.map { if (it.id == id) it.copy(status = status) else it } }
    override suspend fun pause(id: String) = set(id, TransferStatus.Paused)
    override suspend fun resume(id: String) = set(id, TransferStatus.Queued)
    override suspend fun retry(id: String) = set(id, TransferStatus.Queued)
    override suspend fun retrySourceDelete(id: String) = set(id, TransferStatus.Queued)
    override suspend fun keepBoth(id: String) = state.update { list ->
        list.map { if (it.id == id) it.copy(status = TransferStatus.Completed, pendingSourceDelete = false, keptBoth = true, error = null) else it }
    }
    override suspend fun cancel(id: String) = set(id, TransferStatus.Cancelled)
    override suspend fun pauseAll() = state.update { l -> l.map { if (it.status == TransferStatus.Running) it.copy(status = TransferStatus.Paused) else it } }
    override suspend fun resumeAll() = state.update { l -> l.map { if (it.status == TransferStatus.Paused) it.copy(status = TransferStatus.Queued) else it } }
    override suspend fun clearFinished() = state.update { l -> l.filterNot { it.status == TransferStatus.Completed || it.status == TransferStatus.Cancelled } }
}

class FakeSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
    private val state = MutableStateFlow(initial)
    override val settings: StateFlow<AppSettings> = state.asStateFlow()
    override suspend fun update(transform: (AppSettings) -> AppSettings) = state.update(transform)
}

class FakeAppLock(locked: Boolean = false) : AppLock {
    private val state = MutableStateFlow(locked)
    override val locked: StateFlow<Boolean> = state.asStateFlow()
    override fun unlock() { state.value = false }
}

/** In-memory [DataGraph] for previews and tests. */
class FakeDataGraph(
    override val accounts: AccountRepository = FakeAccountRepository(),
    override val buckets: BucketRepository = FakeBucketRepository(),
    override val objects: ObjectRepository = FakeObjectRepository(),
    override val transfers: TransferRepository = FakeTransferRepository(),
    override val settings: SettingsRepository = FakeSettingsRepository(),
    override val appLock: AppLock = FakeAppLock(),
    override val history: HistoryRepository = HistoryRepository(),
    override val security: SecurityRepository = FakeSecurityRepository(),
    override val backup: BackupRepository = FakeBackupRepository(),
    override val vaults: VaultRepository = FakeVaultRepository(),
) : DataGraph
