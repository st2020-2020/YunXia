package app.yunxia.feature.preview

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.yunxia.core.designsystem.component.ErrorPanel
import app.yunxia.core.designsystem.component.GalleryEase
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.component.rememberCopier
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.feature.preview.xlsx.Address
import app.yunxia.feature.preview.xlsx.Cell
import app.yunxia.feature.preview.xlsx.GridColors
import app.yunxia.feature.preview.xlsx.SheetGrid
import app.yunxia.feature.preview.xlsx.SheetPosition
import app.yunxia.feature.preview.xlsx.Workbook
import app.yunxia.feature.preview.xlsx.WorkbookProblem
import app.yunxia.feature.preview.xlsx.Worksheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private sealed interface SheetLoad {
    data object Loading : SheetLoad
    class Loaded(val sheet: Worksheet) : SheetLoad
    class Failed(val message: String) : SheetLoad
}

private enum class SheetDialog { List, Find, Value }

@Composable
internal fun SpreadsheetPane(book: Workbook, state: PreviewUiState, cb: PreviewCallbacks) {
    var index by rememberSaveable { mutableIntStateOf(book.active) }
    val current = index.coerceIn(book.sheets.indices)
    var dialog by rememberSaveable { mutableStateOf<SheetDialog?>(null) }
    val saved = rememberSaveableStateHolder()
    fun choose(item: Int) {
        dialog = null
        index = item
    }

    saved.SaveableStateProvider(current) {
        val position = rememberSaveable(saver = SheetPosition.Saver) { SheetPosition() }
        val load by produceState<SheetLoad>(SheetLoad.Loading, book, current) {
            value = try {
                SheetLoad.Loaded(withContext(Dispatchers.IO) { book.readSheet(current) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SheetLoad.Failed((e as? WorkbookProblem)?.message ?: "文件可能已损坏或本地缓存已清理。")
            }
        }
        val sheet = (load as? SheetLoad.Loaded)?.sheet
        val active = position.selected?.takeIf { sheet?.cells?.containsKey(it) == true }
        val cell = active?.let { sheet?.cells?.get(it) }
        var grid by remember(sheet) { mutableStateOf<SheetGrid?>(null) }
        val opened by rememberUpdatedState(cb.onOpened)
        LaunchedEffect(sheet) { if (sheet != null) state.current?.key?.let(opened) }
        BackHandler(enabled = active != null && dialog == null) { position.selected = null }

        ReaderFrame(
            state = state, cb = cb, chromeVisible = true, onRestart = {}, onKeep = {}, opened = false,
            navigate = { dialog = SheetDialog.List }, navigateLabel = "切换工作表",
            headerAction = {
                IconButton({ dialog = SheetDialog.Find }, enabled = sheet?.cells?.isNotEmpty() == true) {
                    Icon(YunxiaIcons.Search, "查找单元格", Modifier.size(22.dp))
                }
            },
            footer = {
                Column {
                    HorizontalDivider(color = YunxiaTheme.colors.divider)
                    AnimatedVisibility(
                        visible = active != null,
                        enter = expandVertically(tween(190, easing = GalleryEase)),
                        exit = shrinkVertically(tween(150, easing = GalleryEase)),
                    ) {
                        if (cell != null) {
                            CellStrip(active, cell, onExpand = { dialog = SheetDialog.Value }, onClose = { position.selected = null })
                        }
                    }
                    if (sheet?.partial == true) PartialNotice(sheet.cells.size, cb.onOpenExternal.takeIf { !cb.encrypted })
                    SheetControls(book, current, position, grid, ::choose) { dialog = SheetDialog.List }
                }
            },
        ) {
            Box(Modifier.fillMaxSize()) {
                when (val result = load) {
                    SheetLoad.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), strokeWidth = 2.dp)
                    is SheetLoad.Failed -> ErrorPanel(
                        "无法读取这张工作表", result.message, Modifier.align(Alignment.Center), YunxiaIcons.Spreadsheet,
                        primaryAction = YxAction("重新加载", cb.onRetryContent),
                        secondaryAction = if (cb.encrypted) null else YxAction("用其他应用打开", cb.onOpenExternal),
                    )
                    is SheetLoad.Loaded -> SheetBody(result.sheet, position) { grid = it }
                }
            }
        }
        val dismiss = { dialog = null }
        when (dialog) {
            SheetDialog.List -> SheetList(book, current, ::choose, dismiss)
            SheetDialog.Find -> if (sheet != null) FindCell(sheet, dismiss) { match ->
                position.selected = match
                grid?.reveal(match)
                dismiss()
            }
            SheetDialog.Value -> if (cell != null) CellDetails(active, cell, dismiss)
            null -> Unit
        }
    }
}

@Composable
private fun BoxScope.SheetBody(sheet: Worksheet, position: SheetPosition, setGrid: (SheetGrid) -> Unit) {
    if (sheet.cells.isEmpty()) {
        Column(
            Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(YunxiaIcons.Spreadsheet, null, Modifier.size(32.dp), tint = PreviewColors.Muted)
            Text("这张工作表没有内容", style = MaterialTheme.typography.bodyLarge)
        }
        return
    }
    val colors = GridColors(
        PreviewColors.Background.toArgb(), MaterialTheme.colorScheme.surfaceContainer.toArgb(),
        PreviewColors.OnBackground.toArgb(), PreviewColors.Muted.toArgb(),
        YunxiaTheme.colors.divider.toArgb(), MaterialTheme.colorScheme.primary.toArgb(),
    )
    val selection = position.selected
    key(sheet) {
        AndroidView(
            factory = { context -> SheetGrid(context, sheet, position, colors).also(setGrid) },
            update = { it.refresh(colors, selection) },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun SheetControls(
    book: Workbook,
    current: Int,
    position: SheetPosition,
    grid: SheetGrid?,
    choose: (Int) -> Unit,
    showList: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 350.dp || maxWidth < 350.dp * LocalDensity.current.fontScale
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (compact) {
                Row(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button, onClickLabel = "切换工作表", onClick = showList)
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(YunxiaIcons.List, "工作表列表", Modifier.size(21.dp))
                    Text(
                        book.sheets[current].title, Modifier.weight(1f, fill = false),
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Icon(YunxiaIcons.ChevronDown, null, Modifier.size(16.dp))
                }
            } else {
                IconButton(onClick = showList) {
                    Icon(YunxiaIcons.List, "工作表列表", Modifier.size(21.dp))
                }
                val tabList = rememberLazyListState()
                LaunchedEffect(current) {
                    val layout = tabList.layoutInfo
                    val tab = layout.visibleItemsInfo.firstOrNull { it.index == current }
                    if (tab == null || tab.offset < 0 || tab.offset + tab.size > layout.viewportEndOffset) {
                        tabList.animateScrollToItem(current)
                    }
                }
                LazyRow(Modifier.weight(1f), state = tabList, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(book.sheets.size) { i ->
                        SheetTab(book.sheets[i].title, current == i) { choose(i) }
                    }
                }
            }
            ZoomMenu(position.zoom, grid)
        }
    }
}

@Composable
private fun SheetTab(title: String, active: Boolean, select: () -> Unit) {
    val primary = MaterialTheme.colorScheme.primary
    val shade by animateColorAsState(
        primary.copy(alpha = if (active) .10f else 0f),
        animationSpec = tween(200, easing = GalleryEase), label = "sheet",
    )
    Box(
        Modifier.heightIn(min = 48.dp).widthIn(max = 176.dp)
            .selectable(selected = active, role = Role.Tab, onClick = select),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            title, Modifier.background(shade, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
            color = if (active) primary else PreviewColors.OnBackground,
            style = MaterialTheme.typography.labelLarge, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ZoomMenu(scale: Float, grid: SheetGrid?) {
    var show by remember { mutableStateOf(false) }
    if (grid == null) return
    Box {
        TextButton({ show = true }) {
            Text("${(scale * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = PreviewColors.OnBackground)
        }
        DropdownMenu(expanded = show, onDismissRequest = { show = false }) {
            for (percent in listOf(0, 75, 100, 125, 150, 200)) {
                DropdownMenuItem(
                    text = { Text(if (percent == 0) "适合宽度" else "$percent%") },
                    onClick = {
                        show = false
                        grid.zoomTo(if (percent == 0) null else percent / 100f)
                    },
                )
            }
        }
    }
}

@Composable
private fun CellStrip(at: Address, cell: Cell, onExpand: () -> Unit, onClose: () -> Unit) {
    val copy = rememberCopier("单元格内容")
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = "查看完整内容", onClick = onExpand)
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(at.label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                Text(
                    cell.text.ifEmpty { "空文本" }.take(500), Modifier.weight(1f), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                )
                Icon(YunxiaIcons.ChevronRight, "查看完整内容", Modifier.size(16.dp), tint = PreviewColors.Muted)
            }
            IconButton({ copy(cell.text) }) { Icon(YunxiaIcons.Copy, "复制单元格", Modifier.size(19.dp)) }
            IconButton(onClose) { Icon(YunxiaIcons.Close, "取消选择", Modifier.size(19.dp)) }
        }
        HorizontalDivider(color = YunxiaTheme.colors.divider)
    }
}

@Composable
private fun PartialNotice(count: Int, onOpen: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("仅预览前 $count 个非空单元格", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        if (onOpen != null) TextButton(onOpen) { Text("外部打开") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CellDetails(at: Address, cell: Cell, dismiss: () -> Unit) {
    val copy = rememberCopier("单元格内容")
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = PreviewColors.Background) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(at.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton({ copy(cell.text) }) { Text("复制内容") }
            }
            if (cell.formula != null) {
                Text(
                    if (cell.hasResult) "文件保存的计算结果" else "文件未保存计算结果",
                    color = PreviewColors.Muted, style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (cell.hasResult) SelectionContainer {
                Text(cell.text.ifEmpty { "空文本" }, style = MaterialTheme.typography.bodyLarge)
            }
            if (!cell.formula.isNullOrBlank()) {
                HorizontalDivider(color = YunxiaTheme.colors.divider)
                Text("公式", color = PreviewColors.Muted, style = MaterialTheme.typography.bodyMedium)
                SelectionContainer { Text("=${cell.formula}", style = YunxiaTheme.mono) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetList(book: Workbook, index: Int, choose: (Int) -> Unit, dismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = PreviewColors.Background) {
        Text("工作表", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp), state = rememberLazyListState(index)) {
            items(book.sheets.size) { i ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 54.dp)
                        .selectable(i == index, role = Role.Tab, onClick = { choose(i) }).padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(book.sheets[i].title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    if (i == index) Icon(YunxiaIcons.Check, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FindCell(sheet: Worksheet, dismiss: () -> Unit, choose: (Address) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val needle = query.trim()
    val results by produceState<List<Address>?>(null, needle, sheet) {
        value = null
        if (needle.isEmpty()) return@produceState
        delay(130)
        value = withContext(Dispatchers.Default) {
            val hits = ArrayList<Address>()
            val address = Address.parse(needle)?.let(sheet::anchor)?.takeIf { it in sheet.cells }
            if (address != null) hits += address
            for ((key, cell) in sheet.cells) {
                if (cell.id % 512 == 0) currentCoroutineContext().ensureActive()
                if (key != address && cell.text.contains(needle, ignoreCase = true)) {
                    hits += key
                    if (hits.size > 200) break
                }
            }
            hits
        }
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = PreviewColors.Background) {
        OutlinedTextField(
            value = query, onValueChange = { query = it.take(128) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).focusRequester(focus),
            placeholder = { Text("查找当前表的内容或坐标") },
            leadingIcon = { Icon(YunxiaIcons.Search, null, Modifier.size(20.dp)) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(YunxiaIcons.Close, "清除") } },
            singleLine = true, shape = RoundedCornerShape(16.dp),
        )
        val matches = results
        when {
            needle.isEmpty() -> Box(Modifier.size(24.dp))
            matches == null -> CircularProgressIndicator(Modifier.padding(24.dp).size(20.dp), strokeWidth = 2.dp)
            matches.isEmpty() -> Text("当前工作表没有匹配的内容", Modifier.padding(24.dp), color = PreviewColors.Muted)
            else -> key(needle) {
                LazyColumn(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    items(matches.take(200)) { at ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                .clickable(role = Role.Button) { choose(at) }.padding(horizontal = 24.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(at.label, Modifier.widthIn(min = 44.dp), color = MaterialTheme.colorScheme.primary)
                            Text(sheet.cells.getValue(at).text.take(250), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (matches.size > 200) item { Text("仅显示前 200 项", Modifier.padding(24.dp), color = PreviewColors.Muted) }
                }
            }
        }
        LaunchedEffect(focus) { focus.requestFocus() }
    }
}
