package app.yunxia.feature.security

import android.content.res.Configuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.tooling.preview.Preview
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.BucketSecurity
import app.yunxia.core.data.UiError
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.RefererConfig

private val Blog = BucketRef("blog-assets", "cn-hangzhou")
private val Backup = BucketRef("photo-backup", "cn-shanghai")

private fun finding(
    check: SecurityCheck, bucket: BucketRef?, level: RiskLevel, title: String,
    detail: String = "", advice: String? = null, fix: SecurityFix? = null, confirm: String? = null,
    console: String? = null, error: UiError? = null,
) = SecurityFinding(check, bucket, level, title, detail, advice, fix, confirm, console, error)

internal fun sampleReport(): SecurityReport = SecurityReport(
    accountId = "preview",
    checkedAtMillis = System.currentTimeMillis(),
    identity = finding(
        SecurityCheck.Identity, null, RiskLevel.High, "正在使用主账号的 AccessKey",
        "主账号拥有账号下的全部权限，密钥一旦泄露，所有文件和费用都会受影响。",
        "在 RAM 控制台创建子账号，只授予 OSS 所需的最小权限，再换用子账号的 AccessKey。",
        console = "https://ram.console.aliyun.com/users",
    ),
    buckets = listOf(
        BucketSecurity(
            Blog,
            listOf(
                finding(
                    SecurityCheck.BucketAcl, Blog, RiskLevel.High, "任何人都能写入和删除文件",
                    "这个 Bucket 是公共读写，陌生人可以上传内容甚至删除你的文件，还会产生流量费用。",
                    "改为私有，需要公开的文件用限时链接分享。", SecurityFix.MakePrivate,
                    "已发出的公开地址和外链图片将无法访问，限时链接不受影响。",
                ),
                finding(
                    SecurityCheck.Referer, Blog, RiskLevel.Medium, "没有设置防盗链",
                    "其他网站可以直接引用你的图片和文件，消耗你的流量。",
                    "添加允许引用的网站，其余全部拒绝。", SecurityFix.EditReferer(RefererConfig()),
                ),
                finding(SecurityCheck.IncompleteUploads, Blog, RiskLevel.Low, "有 12 个未完成的上传"),
                finding(
                    SecurityCheck.Logging, Blog, RiskLevel.Info, "没有开启访问日志",
                    "开启后可以查看谁在访问你的文件，排查异常流量。需要选择存放日志的 Bucket，请在控制台操作。",
                    console = "https://oss.console.aliyun.com/bucket",
                ),
                finding(SecurityCheck.Versioning, Blog, RiskLevel.Passed, "已开启版本控制"),
                finding(SecurityCheck.Encryption, Blog, RiskLevel.Passed, "已开启服务端加密"),
            ),
        ),
        BucketSecurity(
            Backup,
            listOf(
                finding(
                    SecurityCheck.BucketAcl, Backup, RiskLevel.Unknown, "无法检查访问权限",
                    "当前账号没有读取这项设置的权限。",
                    error = UiError(
                        ErrorKind.AccessDenied, "没有权限", "缺少 oss:GetBucketAcl 权限。", "AccessDenied",
                        suggestedPolicy = "{\"Action\":[\"oss:GetBucketAcl\"],\"Effect\":\"Allow\",\"Resource\":\"*\"}",
                    ),
                ),
                finding(SecurityCheck.BucketAcl, Backup, RiskLevel.Passed, "已设为私有"),
            ),
        ),
    ),
)

private val CleanReport = SecurityReport(
    "preview", System.currentTimeMillis(),
    finding(SecurityCheck.Identity, null, RiskLevel.Passed, "使用的是 RAM 子账号"),
    listOf(BucketSecurity(Blog, listOf(finding(SecurityCheck.BucketAcl, Blog, RiskLevel.Passed, "已设为私有")))),
)

private const val Dark = Configuration.UI_MODE_NIGHT_YES

@Composable
private fun Page(state: SecurityUiState) = YunxiaTheme(androidx.compose.foundation.isSystemInDarkTheme()) {
    SecurityContent(state, SecurityActions(), remember { SnackbarHostState() })
}

@Preview(name = "report light", showBackground = true, heightDp = 900)
@Preview(name = "report dark", showBackground = true, heightDp = 900, uiMode = Dark)
@Composable
private fun ReportPreview() = Page(SecurityUiState(report = sampleReport()))

@Preview(name = "clean light", showBackground = true)
@Preview(name = "clean dark", showBackground = true, uiMode = Dark)
@Composable
private fun CleanPreview() = Page(SecurityUiState(report = CleanReport))

@Preview(name = "running light", showBackground = true)
@Preview(name = "running dark", showBackground = true, uiMode = Dark)
@Composable
private fun RunningPreview() = Page(SecurityUiState(running = true, progress = 0.37f))

@Preview(name = "rerun light", showBackground = true, heightDp = 700)
@Composable
private fun RerunPreview() = Page(SecurityUiState(report = sampleReport(), running = true, progress = 0.6f))

@Preview(name = "error light", showBackground = true)
@Preview(name = "error dark", showBackground = true, uiMode = Dark)
@Composable
private fun ErrorPreview() = Page(
    SecurityUiState(error = UiError(ErrorKind.Network, "网络不可用", "无法连接到阿里云，请检查网络后重试。", "NetworkError", retryable = true)),
)

@Preview(name = "referer sheet light", showBackground = true)
@Composable
private fun RefererSheetPreview() = YunxiaTheme {
    RefererEditorSheet(RefererConfig(referers = listOf("*.example.com")), onSave = {}, onDismiss = {})
}
