package app.yunxia.feature.browser

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind
import app.yunxia.core.designsystem.component.FolderLabel
import app.yunxia.core.designsystem.component.FolderTab
import app.yunxia.core.designsystem.component.FrostedFolder
import app.yunxia.core.designsystem.component.VaultDial
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.sharedFront
import app.yunxia.core.designsystem.sharedPhoto
import app.yunxia.core.designsystem.theme.FolderTint
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.designsystem.theme.tint
import app.yunxia.core.oss.StorageClass

/** Encrypted folders are smoked glass; every other folder has the colour of its name. */
@Composable
internal fun folderTint(folder: FileItem.Folder, vaultRoot: Boolean = false): FolderTint =
    if (folder.encrypted || vaultRoot) TintRole.Vault.tint else YunxiaTheme.tints.of(folder.name)

internal fun folderCaption(folder: FileItem.Folder, vaultRoot: Boolean, unlocked: Boolean, plain: Boolean, peek: FolderPeek?): String = when {
    vaultRoot -> if (unlocked) "保险箱已解锁" else "保险箱已锁"
    folder.encrypted -> "已加密"
    plain -> PLAIN_TAG
    else -> peek?.caption ?: "文件夹"
}

@Composable
internal fun FolderCard(
    folder: FileItem.Folder,
    index: Int,
    peek: FolderPeek?,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    vaultRoot: Boolean = false,
    unlocked: Boolean = false,
    plain: Boolean = false,
    more: @Composable () -> Unit = {},
) {
    val tint = folderTint(folder, vaultRoot)
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val lean by animateFloatAsState(if (pressed) 22f else 0f, spring(.52f, Spring.StiffnessMediumLow), label = "Folder front")
    val pick by animateFloatAsState(if (selected) .92f else 1f, spring(.7f, Spring.StiffnessMedium), label = "Folder selected")
    // Photos that arrive after the folder rise out of it. Known ones are simply there.
    val rise = remember(folder.location) { Animatable(if (peek == null) 1f else 0f) }
    val filled = peek != null && (peek.covers.isNotEmpty() || peek.papers > 0)
    LaunchedEffect(filled) { if (filled) rise.animateTo(0f, spring(.62f, Spring.StiffnessLow)) }
    val covers = peek?.covers.orEmpty()
    val caption = folderCaption(folder, vaultRoot, unlocked, plain, peek)
    FrostedFolder(
        tint, modifier.graphicsLayer { scaleX = pick; scaleY = pick }
            .semantics(mergeDescendants = true) {
                this.selected = selected
                contentDescription = "${folder.name}，$caption"
            }
            .clickable(source, null, role = Role.Button, onClick = onClick),
        covers = covers, papers = peek?.papers ?: 0, tab = FolderTab.entries[index % FolderTab.entries.size],
        lean = { lean },
        printModifier = { i, turn ->
            Modifier.graphicsLayer {
                translationY = 40.dp.toPx() * rise.value - lean / 22f * 9.dp.toPx()
                alpha = 1f - rise.value.coerceIn(0f, 1f)
            }.sharedPhoto(covers.getOrNull(i)?.id, rest = turn, away = 0f)
        },
        frontModifier = Modifier.sharedFront(folder.location.ossPath),
        front = { if (vaultRoot) VaultDial(Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 14.dp), 56.dp) },
    ) {
        FolderLabel(folder.name, caption, tint, if (vaultRoot || selectionMode) Modifier else Modifier.padding(end = 30.dp))
        if (selectionMode) SelectMark(selected, Modifier.align(Alignment.TopEnd).padding(12.dp))
        else Box(Modifier.align(Alignment.BottomEnd)) { more() }
    }
}

@Composable
internal fun FileCell(
    file: FileItem.File,
    size: CellSize,
    thumbnails: ThumbnailSource?,
    thumbPx: Int,
    selected: Boolean,
    selectionMode: Boolean,
    plain: Boolean,
    onClick: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    turn: Float = 0f,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (selected) .88f else if (pressed) .96f else 1f, spring(.7f, Spring.StiffnessMedium), label = "File cell",
    )
    val photo = file.kind == FileKind.Image && thumbnails != null
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .then(if (photo) Modifier.sharedPhoto(photoKey(file).takeIf { turn != 0f }, rest = 0f, away = turn) else Modifier)
            .clip(shape)
            .semantics(mergeDescendants = true) {
                this.selected = selected
                contentDescription = "${file.name}，${formatBytes(file.size)}"
            }
            .clickable(source, null, role = Role.Button, onClick = onClick),
    ) {
        if (photo) {
            FileThumb(file, thumbnails, thumbPx, Modifier.fillMaxSize(), corner = 0.dp)
            CornerNote(file, plain)
        } else FileCard(file, plain, selectionMode, onMore)
        if (selectionMode) SelectMark(selected, Modifier.align(Alignment.TopEnd).padding(8.dp))
    }
}

/** Exceptions only: archived objects need restoring, plain files in a vault are not protected. */
@Composable
private fun BoxScope.CornerNote(file: FileItem.File, plain: Boolean) {
    val note = when {
        plain -> PLAIN_TAG
        file.storageClass == StorageClass.IA -> "低频"
        file.storageClass != StorageClass.Standard -> "需解冻"
        else -> return
    }
    Text(
        note, Modifier.align(Alignment.BottomStart).padding(7.dp).background(Color(0xB31B1E27), CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall, color = Color.White,
    )
}

/** Files without a picture: the glyph of their kind and up to two lines of name. */
@Composable
private fun BoxScope.FileCard(file: FileItem.File, plain: Boolean, selectionMode: Boolean, onMore: () -> Unit) {
    val card = YunxiaTheme.colors.card
    val tint = kindTint(file.kind)
    Column(
        Modifier.fillMaxSize().background(card)
            .background(Brush.verticalGradient(listOf(tint.base.copy(alpha = .38f), tint.base.copy(alpha = .06f))))
            .border(1.dp, Color.White.copy(alpha = if (card.red > .5f) .8f else .06f), RoundedCornerShape(18.dp))
            .padding(start = 11.dp, end = 9.dp, top = 11.dp, bottom = 9.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        if (file.name.endsWith(".md", true) || file.name.endsWith(".markdown", true)) {
            app.yunxia.core.designsystem.component.MarkdownTile(size = 34.dp)
        } else app.yunxia.core.designsystem.component.FileTypeTile(file.kind.toTile(), size = 34.dp, cornerRadius = 11.dp)
        Column {
            Text(
                file.name, style = MaterialTheme.typography.labelLarge.copy(lineHeight = MaterialTheme.typography.bodySmall.lineHeight),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (plain) PLAIN_TAG else formatBytes(file.size), style = MaterialTheme.typography.labelSmall,
                color = YunxiaTheme.colors.mutedText, maxLines = 1,
            )
        }
    }
    if (!selectionMode) Box(
        Modifier.align(Alignment.TopEnd).size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onMore),
        contentAlignment = Alignment.Center,
    ) { Icon(YunxiaIcons.More, "更多操作：${file.name}", Modifier.size(17.dp), YunxiaTheme.colors.mutedText) }
}

@Composable
internal fun kindTint(kind: FileKind): FolderTint = when (kind) {
    FileKind.Pdf -> TintRole.Alert
    FileKind.Spreadsheet -> TintRole.Backup
    FileKind.Text -> TintRole.Docs
    FileKind.Image, FileKind.Audio -> TintRole.Travel
    else -> TintRole.Family
}.tint
