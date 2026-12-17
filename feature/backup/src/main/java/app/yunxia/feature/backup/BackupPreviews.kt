package app.yunxia.feature.backup

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.MediaAlbum
import app.yunxia.core.data.UiError
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.BucketRef

private const val NOW = 1_797_455_700_000L // 2026-12-16 21:15 UTC

private val SampleAlbums = listOf(
    MediaAlbum("1", "Camera", 1_204, 36, 5_600_000_000, true, null),
    MediaAlbum("2", "Screenshots", 412, 0, 380_000_000, false, null),
    MediaAlbum("3", "WeChat", 960, 12, 1_100_000_000, false, null),
)

private val SampleConfig = BackupConfig(
    enabled = true, accountId = "a",
    location = Location(BucketRef("my-photos", "oss-cn-hangzhou"), "相册备份/Pixel 8/"),
    albumIds = setOf("1", "2"),
)

private fun sample(status: BackupStatus, config: BackupConfig = SampleConfig) = BackupUiState(
    config = config, status = status, accountName = "个人博客", albums = SampleAlbums,
)

@Composable
private fun Page(state: BackupUiState, permission: PermissionUi = PermissionUi()) =
    BackupContent(state, permission, BackupActions(), remember { SnackbarHostState() }, "Pixel 8", NOW, 34)

@Preview(showBackground = true, heightDp = 1500)
@Composable
private fun BackupRunningPreview() = YunxiaTheme {
    Page(
        sample(
            BackupStatus(
                BackupState.Running, backedUpCount = 1_284, pendingCount = 97, pendingBytes = 1_300_000_000,
                runDone = 23, runTotal = 120, currentName = "IMG_20261216_204512.jpg", lastCompletedAtMillis = NOW - 3_600_000,
            ),
        ),
    )
}

@Preview(showBackground = true, heightDp = 1700)
@Composable
private fun BackupProblemsDarkPreview() = YunxiaTheme(darkTheme = true) {
    Page(
        sample(
            BackupStatus(
                BackupState.NeedsAttention, backedUpCount = 1_284, failedCount = 3, locationRedacted = true,
                error = UiError(
                    ErrorKind.AccessDenied, "没有写入权限", "这个账号不能往 my-photos 里写文件，请给它添加 oss:PutObject 权限。",
                    code = "AccessDenied", suggestedPolicy = "{}",
                ),
            ),
        ),
        PermissionUi(media = MediaAccess.Selected, locationGranted = false),
    )
}

@Preview(showBackground = true, heightDp = 1300)
@Composable
private fun BackupOffPreview() = YunxiaTheme {
    Page(BackupUiState(albums = SampleAlbums), PermissionUi())
}
