package app.yunxia.quick

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.feature.upload.Screenshot
import app.yunxia.feature.upload.formatRelativeTime
import coil3.compose.AsyncImage

/** Stateless content of [ScreenshotUploadActivity]; tapping the dim area closes it unless an upload is starting. */
@Composable
internal fun ScreenshotDialog(
    state: ScreenshotDialogState,
    nowMillis: Long,
    onUpload: () -> Unit,
    onGrant: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).safeDrawingPadding()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                if (state !is ScreenshotDialogState.Uploading) onClose()
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            Modifier.padding(24.dp).widthIn(max = 360.dp).fillMaxWidth()
                // Swallow taps so touching the card does not dismiss it.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (state) {
                    ScreenshotDialogState.Loading, ScreenshotDialogState.Uploading -> Box(
                        Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator() }

                    is ScreenshotDialogState.Ready -> Ready(state.screenshot, nowMillis, onUpload, onClose)

                    is ScreenshotDialogState.NotConfigured -> Message(
                        title = if (state.noAccount) "还没有账号" else "还没有设置上传位置",
                        body = if (state.noAccount) "请先打开云匣添加账号，再使用截图上传。"
                        else "先选好截图要传到哪里。设置好后，请再点一次「上传截图」。",
                        action = if (state.noAccount) "打开云匣" else "去设置", onAction = onOpenSettings, onClose = onClose,
                    )

                    is ScreenshotDialogState.NeedPermission -> Message(
                        title = "需要读取照片",
                        body = "云匣要先找到最新的一张截图，才能让你确认。只会查找截图，不会上传其他照片。",
                        action = if (state.askedBefore) "去快速上传设置" else "允许读取照片",
                        onAction = if (state.askedBefore) onOpenSettings else onGrant, onClose = onClose,
                    )

                    is ScreenshotDialogState.NoScreenshot -> Message(
                        title = "没有找到截图",
                        body = if (state.partialAccess) "目前只允许了部分照片，可能找不到最新截图。可以在快速上传设置里允许全部照片。"
                        else "手机里还没有截图。先截一张图，再点「上传截图」。",
                        action = if (state.partialAccess) "去快速上传设置" else null, onAction = onOpenSettings, onClose = onClose,
                    )
                }
            }
        }
    }
}

@Composable
private fun Ready(shot: Screenshot, nowMillis: Long, onUpload: () -> Unit, onClose: () -> Unit) {
    val stale = isStaleScreenshot(shot.addedAtMillis, nowMillis)
    Text("上传这张截图？", style = MaterialTheme.typography.titleLarge)
    AsyncImage(
        model = shot.uri, contentDescription = "最新截图的缩略图", contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
    val age = formatRelativeTime(shot.addedAtMillis, nowMillis)
    Text(
        if (stale) "这是 $age 的截图，不是刚截的" else "截图时间：$age",
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = if (stale) YunxiaTheme.colors.warning else MaterialTheme.colorScheme.onSurface,
    )
    Text(
        "${shot.name} · ${formatBytes(shot.size)}", style = MaterialTheme.typography.bodySmall,
        color = YunxiaTheme.colors.mutedText, maxLines = 1,
    )
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClose, Modifier.weight(1f)) { Text("取消") }
        Button(onUpload, Modifier.weight(1f)) { Text("上传") }
    }
}

@Composable
private fun Message(title: String, body: String, action: String?, onAction: () -> Unit, onClose: () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleLarge)
    Text(body, style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText, textAlign = TextAlign.Start)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClose, Modifier.weight(1f)) { Text(if (action == null) "关闭" else "取消") }
        if (action != null) Button(onAction, Modifier.weight(1f)) { Text(action) }
    }
}

private val PreviewShot = Screenshot("content://media/external/images/media/1", "Screenshot_20261216-211403.png", 1_887_436, "image/png", 1_797_455_000_000)

@Preview(showBackground = true, heightDp = 640)
@Composable
private fun ScreenshotReadyPreview() = YunxiaTheme {
    ScreenshotDialog(ScreenshotDialogState.Ready(PreviewShot), 1_797_455_120_000, {}, {}, {}, {})
}

@Preview(showBackground = true, heightDp = 640)
@Composable
private fun ScreenshotStaleDarkPreview() = YunxiaTheme(darkTheme = true) {
    ScreenshotDialog(ScreenshotDialogState.Ready(PreviewShot), 1_797_455_000_000 + 3 * 3_600_000, {}, {}, {}, {})
}

@Preview(showBackground = true, heightDp = 640)
@Composable
private fun ScreenshotPermissionPreview() = YunxiaTheme {
    ScreenshotDialog(ScreenshotDialogState.NeedPermission(false), 0, {}, {}, {}, {})
}
