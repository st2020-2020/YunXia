package app.yunxia.feature.browser

import android.content.res.Configuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import app.yunxia.core.data.Account
import app.yunxia.core.data.BucketSummary
import app.yunxia.core.data.CredentialType
import app.yunxia.core.data.DeleteEstimate
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Favorite
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind
import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.Location
import app.yunxia.core.data.ShareLink
import app.yunxia.core.data.SortField
import app.yunxia.core.data.SortOrder
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.TransferTask
import app.yunxia.core.data.UiError
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.BucketStat
import app.yunxia.core.oss.EndpointMode
import app.yunxia.core.oss.StorageClass

/** Fake data shared by the @Preview functions. */
internal object Fake {
    val bucket = BucketRef("my-photos", "cn-hangzhou")
    val location = Location(bucket, "2026/旅行/")
    private const val DAY = 86_400_000L
    private val now = System.currentTimeMillis()

    private fun file(name: String, size: Long, ago: Long, kind: FileKind = app.yunxia.core.data.FileKinds.of(name), sc: StorageClass = StorageClass.Standard) =
        FileItem.File(name, bucket, location.prefix + name, size, now - ago, "ABC123", sc, kind)

    val items: List<FileItem> = listOf(
        FileItem.Folder("云南", location.child("云南")),
        FileItem.Folder("大理", location.child("大理")),
        file("IMG_2041.heic", 1_887_436, 3_600_000),
        file("IMG_2042.jpg", 2_411_724, 3_700_000),
        file("行程安排.pdf", 482_000, DAY),
        file("日志.txt", 12_400, DAY * 2),
        file("旧相册.zip", 248_000_000, DAY * 40, sc = StorageClass.Archive),
        file("视频-洱海.mp4", 120_400_000, DAY * 3),
        file("低频备份.tar.gz", 5_400_000_000, DAY * 90, sc = StorageClass.IA),
    )

    val state = BrowserUiState(
        location = location, items = items, loadedCount = items.size, initialLoading = false,
        sort = SortOrder(SortField.Name), gridColumns = 3,
    )

    val upload = TransferTask(
        "t1", TransferDirection.Upload, "DSC_0099.jpg", bucket, location.prefix + "DSC_0099.jpg", null,
        3_400_000, 2_100_000, 1_200_000, null, null, TransferStatus.Running, null, null, now, null,
    )

    val accessDenied = UiError(
        ErrorKind.AccessDenied, "没有读取这个目录的权限",
        "当前子账号缺少 oss:ListObjects 权限，请在 RAM 控制台为它授权。", "AccessDenied", "6573A1B2C3D4E5F6", false,
        "{\n  \"Action\": [\"oss:ListObjects\"],\n  \"Effect\": \"Allow\",\n  \"Resource\": [\"acs:oss:*:*:my-photos\"]\n}",
    )

    val accounts = listOf(
        Account("a1", "个人博客", CredentialType.AccessKey, "LTAI5t••••Kp3", null, EndpointMode.Public, null, 0, now),
        Account("a2", "公司测试", CredentialType.Sts, "STS.NU••••9xQ", null, EndpointMode.Public, now + 5 * 3_600_000L, 2, now),
    )

    val buckets = listOf(
        BucketSummary(bucket, StorageClass.Standard, Acl.Private, BucketStat(52_200_000_000, 12_904)),
        BucketSummary(BucketRef("blog-assets", "cn-hangzhou"), StorageClass.Standard, Acl.PublicRead, BucketStat(1_200_000_000, 2_310)),
        BucketSummary(BucketRef("cold-backup", "cn-shanghai"), StorageClass.Archive, Acl.Private, BucketStat(820_000_000_000, 480_000)),
        BucketSummary(BucketRef("tmp-upload", "cn-beijing"), StorageClass.IA, Acl.PublicReadWrite, null),
    )

    val link = ShareLink(
        url = "https://my-photos.oss-cn-hangzhou.aliyuncs.com/2026/IMG_2041.heic?x-oss-expires=1765000000&x-oss-signature=abc123",
        formatted = "https://my-photos.oss-cn-hangzhou.aliyuncs.com/2026/IMG_2041.heic?x-oss-expires=1765000000&x-oss-signature=abc123",
        expiresAtMillis = now + DAY, maxExpirySeconds = 604_800,
    )
}

private const val NIGHT = Configuration.UI_MODE_NIGHT_YES

@Preview(name = "browser list", showBackground = true, widthDp = 380, heightDp = 780)
@Preview(name = "browser list dark", showBackground = true, widthDp = 380, heightDp = 780, uiMode = NIGHT)
@Composable
private fun BrowserListPreview() = PreviewTheme {
    BrowserContent(Fake.state.copy(uploads = listOf(Fake.upload)), BrowserActions(), null, remember { SnackbarHostState() })
}

@Preview(name = "vault unlocked", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BrowserVaultPreview() = PreviewTheme {
    val vault = app.yunxia.core.data.fake.FakeVaults.unlocked
    val inside = Fake.items.map {
        when (it) {
            is FileItem.Folder -> it.copy(encrypted = true)
            is FileItem.File -> it.copy(encrypted = true)
        }
    }
    BrowserContent(
        Fake.state.copy(
            location = vault.root, items = inside, vault = vault, undecryptableCount = 2,
            vaultRoots = setOf(vault.root),
        ),
        BrowserActions(), null, remember { SnackbarHostState() },
    )
}

@Preview(name = "vault locked", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BrowserLockedVaultPreview() = PreviewTheme {
    val vault = app.yunxia.core.data.fake.FakeVaults.locked
    BrowserContent(
        Fake.state.copy(location = vault.root, items = emptyList(), vault = vault, lockedVault = vault),
        BrowserActions(), null, remember { SnackbarHostState() },
    )
}

@Preview(name = "vault root in list", showBackground = true, widthDp = 380, heightDp = 300)
@Composable
private fun VaultRootRowPreview() = PreviewTheme {
    val vault = app.yunxia.core.data.fake.FakeVaults.locked
    androidx.compose.foundation.layout.Column {
        FolderRow(FileItem.Folder("私密", vault.root, encrypted = true), false, false, {}, vaultRoot = true)
        FolderRow(FileItem.Folder("子文件夹", vault.root.child("子文件夹"), encrypted = true), false, false, {})
    }
}

@Preview(name = "browser grid", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BrowserGridPreview() = PreviewTheme {
    BrowserContent(
        Fake.state.copy(viewMode = ViewMode.Grid, sort = SortOrder(SortField.Modified, false), hasMore = true, loadedCount = 200),
        BrowserActions(), null, remember { SnackbarHostState() },
    )
}

@Preview(name = "browser selection", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BrowserSelectionPreview() = PreviewTheme {
    val keys = Fake.items.drop(2).take(3).map { it.selectionKey() }.toSet()
    BrowserContent(
        Fake.state.copy(selection = keys, selectedBytes = selectedBytes(Fake.items, keys)),
        BrowserActions(), null, remember { SnackbarHostState() },
    )
}

@Preview(name = "browser empty", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BrowserEmptyPreview() = PreviewTheme {
    BrowserContent(Fake.state.copy(items = emptyList(), loadedCount = 0), BrowserActions(), null, remember { SnackbarHostState() })
}

@Preview(name = "browser access denied", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BrowserErrorPreview() = PreviewTheme {
    BrowserContent(Fake.state.copy(items = emptyList(), error = Fake.accessDenied), BrowserActions(), null, remember { SnackbarHostState() })
}

@Preview(name = "browser loading", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BrowserLoadingPreview() = PreviewTheme {
    BrowserContent(Fake.state.copy(items = emptyList(), initialLoading = true), BrowserActions(), null, remember { SnackbarHostState() })
}

@Preview(name = "detail sheet", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun DetailSheetPreview() = PreviewTheme {
    val file = Fake.items[2] as FileItem.File
    val details = app.yunxia.core.data.FileDetails(
        file, "image/heic", "123456789", mapOf("author" to "me"), Acl.PublicRead,
        "https://my-photos.oss-cn-hangzhou.aliyuncs.com/${file.key}", 2560 to 1440,
    )
    DetailSheet(DetailState(file, details, false), null, BrowserActions())
}

@Preview(name = "delete dialog", showBackground = true, widthDp = 380, heightDp = 600)
@Composable
private fun DeleteDialogPreview() = PreviewTheme {
    DeleteDialog(BrowserDialog.Delete(Fake.items.take(3), DeleteEstimate(1_240, 5_400_000_000, true)), BrowserActions())
}

@Preview(name = "buckets", showBackground = true, widthDp = 380, heightDp = 780)
@Preview(name = "buckets dark", showBackground = true, widthDp = 380, heightDp = 780, uiMode = NIGHT)
@Composable
private fun BucketsPreview() = PreviewTheme {
    BucketsContent(
        BucketsUiState(
            accounts = Fake.accounts, current = Fake.accounts[0], loading = false, totalBuckets = 4,
            groups = groupBuckets(Fake.buckets, BucketSort.Name), matchedBuckets = 4,
            favorites = listOf(Favorite(Fake.location, "旅行照片"), Favorite(Location(Fake.bucket, "docs/"), "文档")),
        ),
        BucketsActions(),
    )
}

@Preview(name = "buckets account sheet", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BucketsAccountSheetPreview() = PreviewTheme {
    BucketsContent(
        BucketsUiState(
            accounts = Fake.accounts, current = Fake.accounts[1], loading = false, totalBuckets = 4,
            groups = groupBuckets(Fake.buckets, BucketSort.Name), matchedBuckets = 4, accountSheetOpen = true,
        ),
        BucketsActions(),
    )
}

@Preview(name = "buckets no permission", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BucketsNoPermissionPreview() = PreviewTheme {
    BucketsContent(
        BucketsUiState(accounts = Fake.accounts, current = Fake.accounts[0], loading = false, error = Fake.accessDenied),
        BucketsActions(),
    )
}

@Preview(name = "buckets loading", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun BucketsLoadingPreview() = PreviewTheme {
    BucketsContent(BucketsUiState(accounts = Fake.accounts, current = Fake.accounts[0]), BucketsActions())
}

@Preview(name = "folder picker", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun FolderPickerPreview() = PreviewTheme {
    FolderPickerContent(
        title = "移动到",
        state = PickerUiState(
            location = Fake.location, loading = false,
            folders = Fake.items.filterIsInstance<FileItem.Folder>(),
        ),
    )
}

@Preview(name = "folder picker buckets", showBackground = true, widthDp = 380, heightDp = 780)
@Composable
private fun FolderPickerBucketsPreview() = PreviewTheme {
    FolderPickerContent(title = "上传到", state = PickerUiState(buckets = Fake.buckets))
}

@Preview(name = "share signed", showBackground = true, widthDp = 380, heightDp = 900)
@Preview(name = "share signed dark", showBackground = true, widthDp = 380, heightDp = 900, uiMode = NIGHT)
@Composable
private fun ShareSignedPreview() = PreviewTheme {
    ShareLinkContent(
        ShareUiState("IMG_2041.heic", "my-photos", acl = Acl.PublicRead, link = Fake.link, loading = false, customDomain = "cdn.example.com"),
        ShareActions(),
    )
}

@Preview(name = "share public + sts cap", showBackground = true, widthDp = 380, heightDp = 900)
@Composable
private fun SharePublicPreview() = PreviewTheme {
    ShareLinkContent(
        ShareUiState(
            "IMG_2041.heic", "blog-assets", acl = Acl.PublicRead, mode = ShareMode.Public, format = LinkFormat.Markdown,
            maxExpirySeconds = 5_400, expirySeconds = 3_600,
            link = Fake.link.copy(url = "https://blog-assets.oss-cn-hangzhou.aliyuncs.com/2026/IMG_2041.heic", expiresAtMillis = null, formatted = "![IMG_2041](https://blog-assets.oss-cn-hangzhou.aliyuncs.com/2026/IMG_2041.heic)"),
            loading = false,
        ),
        ShareActions(),
    )
}
