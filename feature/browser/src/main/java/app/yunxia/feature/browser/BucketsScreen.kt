package app.yunxia.feature.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import app.yunxia.core.data.backupCardOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.Account
import app.yunxia.core.data.BucketSummary
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Favorite
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.designsystem.component.AvatarInitial
import app.yunxia.core.designsystem.component.BadgeTone
import app.yunxia.core.designsystem.component.EmptyState
import app.yunxia.core.designsystem.component.ErrorPanel
import app.yunxia.core.designsystem.component.InfoBanner
import app.yunxia.core.designsystem.component.RegionHeader
import app.yunxia.core.designsystem.component.SectionHeader
import app.yunxia.core.designsystem.component.SkeletonRow
import app.yunxia.core.designsystem.component.StatusBadge
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.component.YxSearchBar
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.format.formatCount
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.StorageClass

class BucketsActions(
    val onOpenLocation: (Location) -> Unit = {},
    val onAddAccount: () -> Unit = {},
    val onManageAccounts: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onQuery: (String) -> Unit = {},
    val onSearching: (Boolean) -> Unit = {},
    val onSort: (BucketSort) -> Unit = {},
    val onToggleEditing: () -> Unit = {},
    val onRemoveFavorite: (Location) -> Unit = {},
    val onAccountSheet: (Boolean) -> Unit = {},
    val onSwitchAccount: (String) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BucketsRoute(
    onOpenLocation: (Location) -> Unit,
    onAddAccount: () -> Unit,
    onManageAccounts: () -> Unit,
    onOpenPreview: (BucketRef, String) -> Unit,
    onShareLink: (BucketRef, String) -> Unit,
    onUpload: (Location) -> Unit,
    onSearch: (Location) -> Unit,
    chooseSpace: Boolean,
    onCreateVault: ((parent: Location, existingFolder: Location?) -> Unit)? = null,
    onOpenBackup: () -> Unit = {},
) {
    val graph = LocalDataGraph.current
    val vm: BucketsViewModel = viewModel { BucketsViewModel(graph.accounts, graph.buckets) }
    val state by vm.uiState.collectAsStateWithLifecycle()
    val account = state.current
    val id = account?.id ?: graph.accounts.current.value?.id ?: return
    val visits = remember(id) { graph.history.observe(id) }
    val history by visits.collectAsStateWithLifecycle()
    val selected = history.selectedSpace?.name
    var restored by rememberSaveable(id) { mutableStateOf(chooseSpace) }
    var choosing by rememberSaveable(id) { mutableStateOf(chooseSpace) }
    var slideLeft by remember(id) { mutableStateOf<Boolean?>(null) }
    fun choose(target: Location, resume: Boolean, left: Boolean? = null) {
        slideLeft = left
        graph.history.selectSpace(id, target.bucket)
        val destination = if (resume) visits.value.lastLocation(target.bucket) else target
        if (destination.prefix.isNotEmpty()) onOpenLocation(destination)
    }
    fun dismiss() {
        choosing = false
        vm.setSearching(false)
        if (state.editingFavorites) vm.toggleEditing()
    }
    val actions = BucketsActions(
        onOpenLocation = {
            dismiss()
            choose(it, resume = it.prefix.isEmpty())
        },
        onAddAccount = { vm.setAccountSheet(false); onAddAccount() },
        onManageAccounts = { vm.setAccountSheet(false); onManageAccounts() },
        onRefresh = vm::refresh,
        onQuery = vm::setQuery,
        onSearching = vm::setSearching,
        onSort = vm::setSort,
        onToggleEditing = vm::toggleEditing,
        onRemoveFavorite = vm::removeFavorite,
        onAccountSheet = vm::setAccountSheet,
        onSwitchAccount = { dismiss(); vm.switchAccount(it) },
    )
    val spaces = state.spaces
    if (spaces.isEmpty() || account == null) {
        BucketsContent(state, actions)
        return
    }
    val index = spaceIndex(spaces, selected)
    val bucket = spaces[index].ref
    // A new account also creates its home entry during a cross-account upload. Only restore
    // a folder once the entry actually owns the foreground, never over the transfers page.
    LifecycleResumeEffect(id, bucket) {
        if (!restored) {
            restored = true
            val last = visits.value.lastLocation(bucket)
            if (last.prefix.isNotEmpty()) onOpenLocation(last)
        } else {
            graph.history.openDirectory(id, Location(bucket))
        }
        onPauseOrDispose {}
    }
    val backup by graph.backup.status.collectAsStateWithLifecycle()
    val home = StorageHome(
        spaces, index, state.shortcuts.filter { it.location.bucket == bucket },
        onSwitch = { next, left -> choose(Location(spaces[next].ref), resume = true, left = left) },
        onChoose = { choosing = true },
        onRefresh = vm::refresh,
        error = state.error?.title,
        backup = backupCardOf(backup),
        onOpenBackup = onOpenBackup,
    )
    key(account.id) {
        AnimatedContent(
            targetState = bucket,
            transitionSpec = {
                // Use the actual drag direction even when wrapping from the last space to the first.
                when (slideLeft) {
                    true -> slidePanes(SlideDirection.Left)
                    false -> slidePanes(SlideDirection.Right)
                    null -> changeLayout()
                }
            },
            label = "Storage space",
        ) { shown ->
            // Only the bucket identity drives the transition. Keep its most recent header and
            // favorites while it slides out, even if the space list has already changed.
            var lastHome by remember(shown) { mutableStateOf(home) }
            if (shown == bucket) SideEffect { lastHome = home }
            CompositionLocalProvider(LocalViewModelStoreOwner provides rememberViewModelStoreOwner()) {
                BrowserRoute(
                    Location(shown), onOpenLocation, {}, onOpenPreview, onShareLink, onUpload, onSearch,
                    home = if (shown == bucket) home else lastHome,
                    onCreateVault = onCreateVault,
                )
            }
        }
    }
    if (choosing) {
        ModalBottomSheet(
            onDismissRequest = { dismiss() },
            sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Box(Modifier.fillMaxHeight(.78f)) {
                BucketsContent(state, actions, inSheet = true, selected = bucket)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BucketsContent(state: BucketsUiState, actions: BucketsActions, modifier: Modifier = Modifier, inSheet: Boolean = false, selected: BucketRef? = null) {
    val refreshing = state.loading && state.totalBuckets > 0
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = actions.onRefresh,
        modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).then(if (inSheet) Modifier else Modifier.windowInsetsPadding(WindowInsets.statusBars)),
    ) {
        val noBuckets = state.totalBuckets == 0
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "heading") {
                Text(
                    if (inSheet) "切换空间" else "存储空间",
                    style = MaterialTheme.typography.titleLarge, fontSize = 20.sp,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            item(key = "search") {
                val avatar: @Composable () -> Unit = { AccountButton(state.current, onClick = { actions.onAccountSheet(true) }) }
                Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    if (state.searching) {
                        PillSearchField(
                            value = state.query, onValueChange = actions.onQuery,
                            placeholder = "搜索 Bucket 或常用位置",
                            onClose = { actions.onSearching(false) },
                            trailing = { avatar() },
                        )
                    } else {
                        YxSearchBar("搜索 Bucket 或常用位置", onClick = { actions.onSearching(true) }, trailing = { avatar() })
                    }
                }
            }
            if (state.error != null && !noBuckets) {
                item(key = "error") {
                    InfoBanner(
                        icon = YunxiaIcons.Warning,
                        text = "${state.error.title}：${state.error.message}",
                        tone = BadgeTone.Error,
                        action = YxAction("重试") { actions.onRefresh() },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
            when {
                state.loading && noBuckets -> item(key = "skeleton") { SkeletonRow(count = 6) }
                noBuckets -> item(key = "empty") { NoBucketsState(state, actions) }
                else -> {
                    if (state.favorites.isNotEmpty()) {
                        item(key = "fav-header") {
                            SectionHeader(
                                "常用位置",
                                action = YxAction(if (state.editingFavorites) "完成" else "编辑") { actions.onToggleEditing() },
                            )
                        }
                        item(key = "fav-row") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(state.favorites, key = { it.location.ossPath }) { fav ->
                                    FavoriteCard(
                                        fav, state.editingFavorites,
                                        onClick = { actions.onOpenLocation(fav.location) },
                                        onRemove = { actions.onRemoveFavorite(fav.location) },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "all-header") { AllBucketsHeader(state, actions) }
                    if (state.matchedBuckets == 0) {
                        item(key = "no-match") {
                            EmptyState(YunxiaIcons.Search, "没有找到「${state.query.trim()}」", "换个关键词试试，只匹配 Bucket 名称。")
                        }
                    }
                    state.groups.forEach { group ->
                        item(key = "region-" + group.region) { RegionHeader(group.title) }
                        items(group.buckets, key = { it.ref.region + "/" + it.ref.name }) { bucket ->
                            BucketRow(bucket, onClick = { actions.onOpenLocation(Location(bucket.ref)) }, selected = bucket.ref == selected)
                        }
                    }
                }
            }
        }
    }
    if (state.accountSheetOpen) AccountSheet(state, actions)
}

@Composable
private fun NoBucketsState(state: BucketsUiState, actions: BucketsActions) {
    val e = state.error
    when {
        e == null -> EmptyState(
            YunxiaIcons.Bucket, "这个账号下还没有 Bucket",
            "可以先在阿里云控制台创建 Bucket；如果已有 Bucket 却没有列出，请在「管理账号」里编辑这个账号，手动填写 Bucket 名称和地域。",
            action = YxAction("管理账号") { actions.onManageAccounts() },
        )
        e.kind == ErrorKind.AccessDenied -> EmptyState(
            YunxiaIcons.Lock, "没有列出 Bucket 的权限",
            "当前子账号缺少 oss:ListBuckets 权限，所以看不到 Bucket 列表。在「管理账号」里编辑这个账号，手动填写 Bucket 名称和地域，就可以直接访问。",
            action = YxAction("添加 Bucket") { actions.onManageAccounts() },
        )
        else -> ErrorPanel(
            title = e.title, message = e.message, code = e.code, requestId = e.requestId,
            icon = YunxiaIcons.Warning,
            primaryAction = YxAction("重试") { actions.onRefresh() },
            secondaryAction = YxAction("管理账号") { actions.onManageAccounts() },
        )
    }
}

@Composable
private fun AccountButton(account: Account?, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            .semantics { contentDescription = "当前账号：${account?.name ?: "未登录"}，点按切换账号" }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        AvatarInitial(account?.name ?: "云", account?.colorIndex ?: 0, 36.dp)
    }
}

@Composable
private fun AllBucketsHeader(state: BucketsUiState, actions: BucketsActions) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "全部 Bucket ${state.matchedBuckets}", style = MaterialTheme.typography.titleSmall,
            color = YunxiaTheme.colors.mutedText, modifier = Modifier.weight(1f),
        )
        Box {
            TextButton(onClick = { menu = true }) {
                Icon(YunxiaIcons.Sort, null, Modifier.size(18.dp))
                Text(state.sort.label, Modifier.padding(start = 6.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                BucketSort.entries.forEach { s ->
                    DropdownMenuItem(
                        text = { Text(s.label) },
                        leadingIcon = { if (s == state.sort) Icon(YunxiaIcons.Check, null, tint = MaterialTheme.colorScheme.primary) else Box(Modifier.size(24.dp)) },
                        onClick = { menu = false; actions.onSort(s) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun BucketRow(bucket: BucketSummary, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 68.dp).clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(YunxiaIcons.Bucket, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(24.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(bucket.ref.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                bucket.stat?.let {
                    Text(
                        "${formatBytes(it.storageBytes)} · ${formatCount(it.objectCount)} 个文件",
                        style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
                        maxLines = 1, modifier = Modifier.weight(1f, fill = false),
                    )
                }
                when (bucket.storageClass) {
                    StorageClass.IA -> StatusBadge("低频", BadgeTone.Neutral)
                    StorageClass.Archive, StorageClass.ColdArchive, StorageClass.DeepColdArchive -> StatusBadge("归档", BadgeTone.Archive)
                    else -> Unit
                }
                when (bucket.acl) {
                    Acl.PublicRead -> StatusBadge("公共读", BadgeTone.Warning)
                    Acl.PublicReadWrite -> StatusBadge("公共读写", BadgeTone.Error)
                    else -> Unit
                }
            }
        }
        if (selected) Icon(YunxiaIcons.Check, "当前空间", tint = MaterialTheme.colorScheme.primary)
        else Icon(YunxiaIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavoriteCard(fav: Favorite, editing: Boolean, onClick: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.width(184.dp).heightIn(min = 64.dp).clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .combinedClickable(
                    onClick = { if (editing) onRemove() else onClick() },
                    onLongClick = { menu = true },
                    onClickLabel = if (editing) "取消常用" else "打开",
                    onLongClickLabel = "取消常用",
                )
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(YunxiaTheme.colors.tileFolderBg),
                contentAlignment = Alignment.Center,
            ) { Icon(YunxiaIcons.Folder, null, tint = YunxiaTheme.colors.tileFolderFg, modifier = Modifier.size(22.dp)) }
            Column(Modifier.weight(1f)) {
                Text(fav.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(fav.location.bucket.name, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (editing) {
                Icon(YunxiaIcons.Close, "取消常用：${fav.label}", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text("取消常用") },
                leadingIcon = { Icon(YunxiaIcons.Star, null) },
                onClick = { menu = false; onRemove() },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountSheet(state: BucketsUiState, actions: BucketsActions) {
    val now = remember { System.currentTimeMillis() }
    ModalBottomSheet(onDismissRequest = { actions.onAccountSheet(false) }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text("账号", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            state.accounts.forEach { account ->
                val current = account.id == state.current?.id
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp)
                        .clickable(onClickLabel = "切换到${account.name}") { actions.onSwitchAccount(account.id) }
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    AvatarInitial(account.name, account.colorIndex, 40.dp)
                    Column(Modifier.weight(1f)) {
                        Text(account.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sts = stsExpiryText(account.stsExpiresAtMillis, now)
                        Text(
                            if (sts != null) "$sts · ${account.accessKeyIdMasked}" else account.accessKeyIdMasked,
                            style = YunxiaTheme.mono, color = YunxiaTheme.colors.mutedText, maxLines = 1,
                        )
                    }
                    if (current) Icon(YunxiaIcons.Check, "当前账号", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = YunxiaTheme.colors.divider)
            SheetRow(YunxiaIcons.UserPlus, "添加账号") { actions.onAddAccount() }
            SheetRow(YunxiaIcons.Settings, "管理账号") { actions.onManageAccounts() }
        }
    }
}

@Composable
internal fun SheetRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
