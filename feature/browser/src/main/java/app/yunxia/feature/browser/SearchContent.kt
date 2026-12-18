package app.yunxia.feature.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileKinds
import app.yunxia.core.data.Location
import app.yunxia.core.data.RecentFile
import app.yunxia.core.data.VisitHistory
import app.yunxia.core.designsystem.component.*
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme

/** Local rows and the cloud page share one scroll container. No extra list request for an empty query. */
internal fun LazyListScope.searchSections(state: BrowserUiState, actions: BrowserActions) {
    if (state.selectionMode) return
    val history = state.history ?: return
    val scope = state.searchLocation
    item("scope") {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = "更改搜索目录", onClick = actions.onChooseScope)
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(YunxiaIcons.Folder, null, Modifier.size(19.dp))
            Text(scope.pathLabel(), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Icon(YunxiaIcons.ChevronDown, "更改搜索目录", Modifier.size(16.dp))
        }
    }
    if (history.saveFailed) item("save-error") {
        InfoBanner(YunxiaIcons.Warning, "本机记录未能保存，请检查设备存储空间。")
    }
    val q = searchPrefix(state.query)
    if (q.isBlank()) {
        recentSections(history, actions)
        if (state.shortcuts.isNotEmpty()) {
            item("favorites") { SearchHeading("常用") }
            items(state.shortcuts, key = { "short:${it.location.ossPath}:${it.fileKey}" }) { shortcut ->
                SearchEntry(shortcut.label, shortcut.location, shortcut.fileKey, null, actions)
            }
        }
        return
    }

    val matches = history.matches(q)
    if (!matches.isEmpty) {
        item("local") { SearchHeading("本机最近") }
        recentFiles(matches.files, actions)
        items(matches.directories, key = { "dir:${it.ossPath}" }) {
            SearchEntry(it.displayName, it, null, null, actions)
        }
    }
    item("cloud") {
        SearchHeading("当前目录") {
            Text("按路径开头匹配", style = MaterialTheme.typography.bodySmall,
                color = YunxiaTheme.colors.mutedText, modifier = Modifier.padding(end = 12.dp))
        }
    }
    when {
        state.searching -> item("loading") { SkeletonRow(count = 3) }
        state.error != null -> item("error") {
            val denied = state.error.kind == ErrorKind.AccessDenied
            val locked = state.error.kind == ErrorKind.VaultLocked
            EmptyState(
                if (denied || locked) YunxiaIcons.Lock else YunxiaIcons.Warning,
                if (denied) "没有此目录的访问权限" else if (locked) "保险箱已锁定" else "当前无法查询云端",
                if (denied) "请选择可访问的目录，或确认账号权限。" else if (locked) "请先回到保险箱文件夹解锁，再搜索里面的文件。" else state.error.message,
                action = if (denied) YxAction("更换目录", actions.onChooseScope) else YxAction("重新加载", actions.onRefresh),
            )
        }
        state.items.isEmpty() && !state.hasMore -> item("empty") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(YunxiaIcons.Search, null, Modifier.size(34.dp))
                Text("没有匹配的路径", style = MaterialTheme.typography.titleLarge)
                Text("只匹配相对于当前目录的路径开头，未遍历所有子目录。", textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
                val example = matches.pathHint(scope, q) ?: state.searchExample?.takeIf { it != q }
                if (example != null) {
                    SearchChip("试试 $example", YunxiaIcons.Search) { actions.onQuery(example) }
                } else {
                    Text("例如，输入 docs/no 可匹配 docs/notes.md", textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium)
                }
                TextButton(onClick = actions.onChooseScope) { Text("更换搜索目录") }
            }
        }
    }
}

private fun LazyListScope.recentSections(history: VisitHistory, actions: BrowserActions) {
    if (history.files.isEmpty() && history.directories.isEmpty() && history.queries.isEmpty()) item("empty-history") {
        EmptyState(
            YunxiaIcons.Clock, if (history.enabled) "还没有最近记录" else "已暂停记录",
            if (history.enabled) "在此账号打开的文件和目录将出现在这里。" else "不会新增最近记录、阅读位置和搜索历史。",
            action = YxAction("管理本机记录", actions.onManageHistory),
        )
    }
    if (history.files.isNotEmpty()) {
        item("recent") {
            SearchHeading("最近打开") {
                TextButton(onClick = actions.onManageHistory) { Text("管理", color = YunxiaTheme.colors.mutedText) }
            }
        }
        recentFiles(history.files.take(4), actions)
    }
    if (history.directories.isNotEmpty()) {
        item("dir-heading") { SearchHeading("最近访问的目录") }
        item("directory-chips") {
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(history.directories, key = { it.ossPath }) { dir ->
                    val duplicate = history.directories.count { it.displayName == dir.displayName } > 1
                    SearchChip(if (duplicate) dir.pathLabel() else dir.displayName, YunxiaIcons.Folder) { actions.onNavigate(dir) }
                }
            }
        }
    }
    if (history.queries.isNotEmpty()) {
        item("history") {
            SearchHeading("搜索历史") {
                IconButton(onClick = actions.onClearHistory) {
                    Icon(YunxiaIcons.Trash, "清空搜索历史", Modifier.size(18.dp), tint = YunxiaTheme.colors.mutedText)
                }
            }
        }
        item("search-chips") {
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(history.queries, key = { it }) { text -> SearchChip(text) { actions.onQuery(text) } }
            }
        }
    }
}

private fun LazyListScope.recentFiles(files: List<RecentFile>, actions: BrowserActions) {
    items(files, key = { "recent:${it.bucket.name}/${it.key}" }) { file ->
        SearchEntry(file.name, file.parent, file.key, file.readingLabel(), actions)
    }
}

private fun Location.pathLabel() = if (prefix.isEmpty()) bucket.name + " /" else bucket.name + " / " + prefix.trimEnd('/')

@Composable
private fun SearchHeading(title: String, action: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 12.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        action()
    }
}

@Composable
private fun SearchChip(text: String, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier.widthIn(max = 260.dp).heightIn(min = 48.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SearchEntry(label: String, location: Location, key: String?, reading: String?, actions: BrowserActions) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 68.dp)
            .clickable {
                if (key == null) actions.onNavigate(location) else actions.onOpenRecent(location, key)
            }.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        when {
            key == null -> FileTypeTile(FileTileKind.Folder, size = 40.dp)
            key.endsWith(".md", true) -> MarkdownTile()
            else -> FileTypeTile(FileKinds.of(key).toTile(), size = 40.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(location.pathLabel(), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
                    color = YunxiaTheme.colors.mutedText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (reading != null) Text("  ·  $reading", style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
            }
        }
        Icon(YunxiaIcons.ChevronRight, null, Modifier.size(16.dp), tint = YunxiaTheme.colors.mutedText)
    }
}
