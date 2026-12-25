# :core:designsystem API reference (package `app.yunxia.core.designsystem`)
No dependency on :core:data / :core:oss — pass plain values in. All composables take `modifier` unless noted.

## Theme (`.theme`)
- `YunxiaTheme(darkTheme=false, dynamicColor=false, content)` — palette from [DESIGN_SPEC.md](DESIGN_SPEC.md), Inter with tabular figures and system fallback. Folder title 40sp, headline 34sp, title 21sp, body 16sp, metadata 14/13/12sp. Shapes 8/12/16/20/28dp. Optional dynamic colour on Android 12+.
- `YunxiaTheme.colors: YunxiaColors` — `mutedText, divider, warning(+Container/onWarningContainer), success(+Container/on), archiveContainer/onArchiveContainer, tileFolder/Doc/Text/Archive/Video Bg+Fg, avatars[6], avatarOn, riskHigh/Medium/Ok, accent/onAccent, card, glow`.
- `YunxiaTheme.tints: FolderTints` — `of(name)` gives a folder its colour, `role(TintRole)` a fixed one. `TintRole.X.tint` is the shorthand. A `FolderTint` holds the front, back board, shadow, page wash, text colours and edge light.
- `YunxiaTheme.mono: TextStyle` / `YunxiaMono` — monospace 13sp for paths, keys, ETags.

## Chrome
- `AppChrome` / `LocalAppChrome` — `bottomBarHidden` is set during multi-select. `dockInset` is the height the floating dock covers; lists end above it. `onAdd` is what the round add button does on the page in front.
- `LocalSharedPage`, `Modifier.sharedPhoto(key, rest, away)`, `Modifier.sharedFront(key)` — carry a folder's photos and front to the page it opens. Without a provider they do nothing.

## Icons (`.icon`)
- `YunxiaIcons.<Name>` (use with `Icon(…, tint)`): Bucket Transfer Settings Back Close Search More Folder FolderPlus FolderMove Image Video Audio Doc Pdf Code Archive File Upload Download Link Share Copy Trash Edit Check CheckCircle ChevronRight ChevronDown Sort Grid List Filter Camera Photo Shield Key Eye EyeOff Paste Info Warning Lock Fingerprint Wifi Pause Play Refresh Clock Globe Star Pin Qr ExternalLink UserPlus SelectAll Snowflake.
- `strokeIcon(name, vararg svgPaths, strokeWidth=1.8f)` / `fillIcon(name, vararg svgPaths)` — build new icons (no rect/circle; use path arcs).

## Components (`.component`)
- `class YxAction(label, onClick)` — action descriptor used below.
- `FrostedFolder(tint, modifier, covers, papers, wide, tab, lean, printModifier, frontModifier, falling, front, label)` — the folder. The height follows the width. `lean` is read while drawing.
- `FolderCover.of(bitmap, id)` — a photo plus the tiny blurred copy that shines through the front. Call off the main thread with a software bitmap.
- `FolderLabel`, `VaultDial`, `FolderGlyph` (list icon), `Pocket` (sheet in a small pocket), `FrostedBar` (an opened folder's front as a toolbar).
- `BackupFolder(title, state, progress, running, photos, onClick, …)` and `rememberDevicePhotos()` — photos fall in while the backup runs.
- `SettingsGroup(title, tint) { rows }` — rows on one raised card; the tint colours their icons.
- `Modifier.pageGlow(color)`, `GlassButton(label, onClick)` — page background with a soft light, and a quiet header button.
- `FileTypeTile(kind: FileTileKind, modifier, size=44.dp, cornerRadius=10.dp)` — the glyph of a file kind on its tint, or a small folder.
- `GalleryTab(label, selected, onClick)` — a 16sp section label with a single short underline on the selected item.
- `StatusBadge(text, tone: BadgeTone = Neutral)`; `enum BadgeTone {Neutral, Warning, Archive, Success, Error}` — exceptions only.
- `SectionHeader(text, modifier, action: YxAction?)` — 48dp muted title with optional text button.
- `RegionHeader(text)` — primary 13sp 32dp group header.
- `YxSearchBar(placeholder, onClick, modifier, trailing: (@Composable () -> Unit)?)` — 56dp pill, tap-only.
- `Breadcrumbs(items: List<String>, onClick(index), modifier, onLongClick(index))` — scrolls to end; item 0 has bucket glyph; last highlighted.
- `ChoiceChipRow(options: List<String>, selected: Int, onSelect(Int), modifier, contentPadding)` — scrollable pill options with 48dp minimum height.
- `SegmentedChoice(options, selected, onSelect, modifier)` — 48dp minimum height. Measures labels and wraps options across rows when needed.
- `TransferProgressBar(fraction, modifier, color=primary, track)` — 6dp.
- `AvatarInitial(text, colorIndex, size=40.dp, modifier)` — initial on one of six tints.
- `SettingsRow(icon, title, onClick, modifier, subtitle?, value?)` — chevron row with a stacked value on narrow windows and at large font scales.
- `SwitchRow(icon, title, checked, onCheckedChange, modifier, subtitle?)` — whole row toggles (Role.Switch).
- `KeyValueRow(label, value, modifier, mono=false, onCopy: (() -> Unit)?)`.
- `SkeletonRow(modifier, count=1)` — shimmering placeholder rows.
- `EmptyState(icon, title, message, modifier, action: YxAction?)`.
- `ErrorPanel(title, message, modifier, icon=Lock, code?, requestId?, codeBlock?, primaryAction?, secondaryAction?)` — AccessDenied layout; policy card and request id are copyable.
- `InfoBanner(icon, text, modifier, tone=Warning, action: YxAction?)`.
- `ConfirmDialog(title, message, confirmText, onConfirm, onDismiss, icon?, dismissText="取消", destructive=false, confirmEnabled=true, content?)`.
- `rememberCopier(label="text"): (String) -> Unit` — copy to clipboard.

## Formatters (`.format`, pure Kotlin, unit-tested)
- `formatBytes(Long)` "4 KB" / "1.8 MB" / "248 MB" / "1.2 GB" (1024-based).
- `formatShortDate(epochMillis, now=currentTimeMillis, zone=systemDefault)` 今天 21:14 / 12-08 21:14 / 2025-12-31.
- `formatSpeed(bytesPerSecond)` "1.2 MB/s"; `formatEta(seconds)` 还剩 3 秒 / 还剩约 9 分钟 / 还剩约 2 小时 (/ 天).
- `formatCount(Long)` "12,904" below 50,000, then "8.4 万" / "210 万" / "1.2 亿".
- `regionDisplayName(regionId)` e.g. cn-hangzhou → 华东1（杭州）; unknown → id.
