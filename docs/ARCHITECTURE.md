# 架构说明

云匣是一个纯客户端应用：手机直接与阿里云 OSS 通信，没有自建服务器，也不收集任何数据。
本文说明模块划分、依赖方向、关键数据流和几个重要的设计取舍。

## 模块与依赖

```
                         :app
        ┌──────────┬──────┼───────┬──────────┬───────────┐
:feature:onboarding  browser  upload  preview  transfer  settings
        └──────────┴──────┬───────┴──────────┴───────────┘
                 :core:data  ──────►  :core:oss
                     │  └──────────►  :core:crypto
                     │
           :core:designsystem（被 app 与所有 feature 使用，不依赖 data / oss）
```

| 模块 | 职责 |
|---|---|
| `:core:oss` | `OssGateway`：封装阿里云官方 `oss-android-sdk`，统一 Signature V4 签名、错误、预签名链接、分片上传与断点续传、时钟偏差校正 |
| `:core:crypto` | 纯 JVM 的客户端加密：与 rclone crypt 字节级兼容的内容加密（XSalsa20-Poly1305，64 KiB 分块）、文件名加密（EME + base32）、scrypt 密钥派生、密码生成与强度评估 |
| `:core:data` | 仓库层（账号、Bucket、对象、传输、设置）、Room、DataStore、Keystore 加密、WorkManager 传输引擎、错误到界面文案的映射、依赖装配 `DataGraph` |
| `:core:designsystem` | 主题（浅色/深色/动态取色）、扩展色板、字体、`YunxiaIcons` 图标、通用组件、格式化工具 |
| `:feature:onboarding` | 欢迎页、添加/编辑账号 |
| `:feature:browser` | Bucket 列表、文件浏览、详情、多选操作、分享链接、目录选择器 |
| `:feature:upload` | 上传面板（相册、文件、拍照、新建文件夹、命名规则） |
| `:feature:preview` | 图片、视频、音频、文本、PDF 与 XLSX 只读预览 |
| `:feature:transfer` | 传输列表（进行中 / 已完成 / 失败） |
| `:feature:settings` | 设置、账号管理 |
| `:feature:security` | 存储安全体检 |
| `:feature:backup` | 相册自动备份 |
| `:feature:vault` | 加密保险箱：新建、解锁、打开已有 rclone 文件夹、恢复信息、保险箱设置 |
| `:app` | `Application`、`MainActivity`、导航与底部栏、应用锁、外部分享入口、运行时权限、应用更新 |

依赖规则：

- feature 模块之间互不依赖，跨页面跳转由 `:app` 的导航层通过回调完成。
- feature 只依赖 `:core:data` 暴露的接口（`Repositories.kt`、`Models.kt`），不直接接触 `:core:oss`。
- `internal` 包里的实现不对外暴露，模块边界由 Kotlin 可见性保证。

## 页面导航

- `PageNavigation` 管理目录、搜索、预览和其他独立页面。每个带主导航的目录通过自己的 `NavBackStackEntry.savedStateHandle` 记住已选标签，切换存储、传输和设置时无需重建目录返回栈。
- `TabPager` 使用 Compose `HorizontalPager` 布局实际页面。`TabSwipe` 优先让子组件与系统手势处理输入，并在横滑成立后驱动分页。拖动中间位置只存在于当前窗口，重建时恢复已选标签。
- 正在预览的相邻页最多进入 `STARTED` 状态。只有真正选中的页面可以恢复目录并写入访问记录。传输和设置的 ViewModel 按账号复用。

## 依赖装配

不使用 Hilt/Dagger，而是一个手写的对象图 `DataGraph`：

- `DataGraphs.create(context)` 在 `YunxiaApp` 中创建唯一实例。
- Compose 界面通过 `LocalDataGraph.current` 取得依赖，再用 `viewModel { XViewModel(graph.objects, …) }` 创建 ViewModel。
- 预览和测试使用 `fake/FakeDataGraph`，界面在没有网络和账号时也能渲染。

## 界面层约定

- ViewModel 暴露 `StateFlow<UiState>`，界面是无状态的 Composable：只接收状态和回调，便于 `@Preview` 和测试。
- 仓库调用失败时抛出 `AppException(UiError)`。`UiError` 已经是给用户看的中文：原因、下一步、错误码，
  以及可选的“重试”或“复制权限策略”动作。

## 关键数据流

### 账号与密钥

1. 用户输入 AccessKey 或 STS 凭证后先“测试连接”：列出 Bucket、试读对象、检测地域并校准本机时间偏差。
2. 保存时，密钥由 `SecretVault` 使用 Android Keystore 中不可导出的 AES-256-GCM 密钥加密，只有密文落盘。
3. `GatewayPool` 负责为账号创建和回收 `OssGateway`。当前账号的网关常驻；后台传输会“借用”网关，
   即使用户已切换到别的账号，传输仍能完成，没人使用后网关会被关闭。

### 浏览

- `ObjectRepository` 按“文件夹”（以 `/` 分隔的前缀）分页列出对象。
- `PageCache` 缓存各文件夹的第一页：内存 LRU 加磁盘 JSON，再次进入时先显示缓存，再后台刷新。
- 浏览页和预览页的缩略图缓存键包含账号、空间、对象与版本信息。缩略图使用带图片处理参数的预签名链接加载。
- 搜索使用相对路径开头作为 OSS 查询前缀。新的查询、目录切换或清空输入会取消旧请求，过期的结果和分页回调不能覆盖新状态。
- `HistoryRepository` 按账号管理本机历史。最多保留 40 个最近文件、6 个目录、8 个搜索词，以及 24 个空间的最后位置。暂停时隐藏已有记录并停止新增，主动选择的空间作为偏好单独保留。
- 记录更新由应用级协程合并落盘。移除账号时，在同一次 DataStore 编辑中清理账号、收藏和最近记录。旧版无归属的上传路径通过 `DiscardUnownedUploadPath` 迁移清除。
- `UploadCoordinator` 在 Activity 内保留待确认的文件，跨账号选择时借用目标账号的网关列目录。最终确认才切换账号，提交队列前再次核对所属账号。

### XLSX 预览

- `FileKind.Spreadsheet` 仅匹配 .xlsx，沿用归档文件解冻提示。预览与 PDF 共用可取消的临时文件下载，原文件分别限制为 20 MiB 和 50 MiB。XLSX 位于 `preview-open/<hash>/document.xlsx`，按账号、空间、地域、对象路径和 ETag 隔离。仅在 ETag 非空且长度一致时复用下载缓存。
- `Workbook` 在 IO 线程用 ZipFile 和 XmlPullParser 读取工作簿关系、共享字符串和样式。仅按需打开当前可见工作表，切换时取消旧任务并关闭流。拒绝 DTD，忽略外部关系，不访问工作簿里的网址，不执行公式。按元数据与实际解压字节数分别限制各部件的大小。
- `SheetReader` 通过稀疏坐标保存非空单元格。单表达到 10 万格或 500 万字符时停止并显示部分预览提示。单个工作表 XML 上限 24 MiB，共享字符串 XML 上限 12 MiB，样式 XML 上限 4 MiB。只读结果来自文件缓存，公式缺少结果时展示原式或缺失提示。
- Compose 管理表签、查找与详情。原生 `SheetGrid` 只绘制可见网格，以 `GridAxis` 共用冻结、绘制、点击和查找坐标。冻结区超过可视区域的 45% 时临时释放该方向。每张表只保存滚动、缩放与选区，单元格内容不写入界面恢复状态。

### 传输

```
界面 ──► TransferRepository ──► Room（任务表）──► WorkManager（每个任务一个唯一 Work）
                                                       │
                                            TransferWorker / TransferEngine
                                                       │ 前台服务 + 通知
                                                       ▼
                                                   OssGateway
```

- 上传、下载、移动、重命名以及后台复制和批量删除先写入 Room，再交给 WorkManager。启动时检查上个进程中断的任务，修复提交后尚未调度的任务。
- 多文件上传按 `batchId` 分组，保留选择顺序。连接状态与数据库状态合并用于显示等待网络，WorkManager 负责约束和重试。
- 移动和重命名由 `CopyOperation` 先保存固定清单，逐项复制并写入回执。全部复制后持久化清理阶段，再逐项核对目标、原件和运行状态。重试沿用原清单。清理失败后普通重试无法触发删除，需用户显式确认。校验与删除仍是独立请求。
- 传输表保持原有结构，新操作阶段存入具备默认值的 JSON 字段。清单和回执存放在应用私有任务目录。
- “大文件只在 Wi-Fi 下载”通过 WorkManager 的网络约束（`UNMETERED`）实现。
- 小于 5 MB 的文件直接上传；更大的文件走分片上传，并在应用私有目录保存断点记录，暂停或中断后可续传。
- 1 GB 以上的复制或移动使用 `UploadPartCopy` 分片复制，在服务端完成，不经过手机流量。
- 进度回调来自任意线程，由 `ProgressSink` 每秒最多采样两次后写库，避免刷爆数据库和界面。
- 下载先写到应用缓存，完成后经 `MediaStore` 发布到公共目录 `Download/云匣`。Android 10 以上无需存储权限。

### 应用更新

- `AppUpdates` 统一处理手动检查、首次进入和 WorkManager 任务。更新模式、最近检查时间和已校验版本按设备保存在应用的私有偏好中，不绑定 OSS 账号。
- `GitHub` 只读取 `st2020-2020/YunXia` 的公开 Releases 列表，按版本号筛选可用的包。Beta 客户端包含预发布版，正式版排除预发布。下载地址由校验过的标签和文件名构造，跳转需为 HTTPS 且命中 GitHub 分发域名。
- 安装包先写入私有临时文件，对照发布摘要和可用的校验附件。包名、签名证书、版本名、递增的 versionCode 和最低系统版本均通过检查后，才移入 FileProvider 的更新目录。安装前再次校验，升级后清理旧缓存。
- 两类唯一工作分别负责每天检查和非计费网络下的自动下载。自动安装需单独开启，在 Android 12 及以上交给 PackageInstaller。提交前再次检查后台状态、授权和所有账号的传输任务。系统要求用户操作时改为提醒，用户可在更新页发起系统安装。

### 存储安全体检

- `:core:oss` 的 `BucketSecurityOperations` 读写 Bucket 配置（ACL、防盗链、版本控制、加密、日志、生命周期、分片上传），一律走地域公网域名，因为传输加速域名不提供管理接口。
  `StsClient` 用 RPC V1 签名调用 STS `GetCallerIdentity`，判断凭证属于主账号、RAM 用户还是 STS 角色。
- `:core:data` 的 `SecurityProber` 对每个 Bucket 并发（最多 4 个）读取配置，每项读取结果都保留为“值或异常”；
  `SecurityRules` 是纯函数，把读取结果转换成带中文说明的 `SecurityFinding`。任何读取失败都只会是「无法检查」，不会算作正常。
- 一键修复先写入，再只复查受影响的那一项。生命周期规则通过在原 XML 末尾插入新规则来追加，已有规则逐字节保留；防盗链写回时保留黑名单等未编辑的字段。
- 体检结果按账号保存为 `filesDir/yunxia/security/<accountId>.json`，不含密钥；删除账号时一并删除。

### 快速上传

- 设置中的 `QuickUploadSettings` 保存目标账号、位置和选项。`enqueueQuickUpload` 与普通上传共用入队逻辑（包括把临时授权的 `content://` 复制为持久文件），但使用目标账号，即使它不是当前账号。
- 入口都在 `:app` 的 `quick` 包：分享目标 `QuickShareActivity`（无界面）、快捷设置开关 `ScreenshotTileService` 与确认窗 `ScreenshotUploadActivity`、照片快捷方式 `QuickPhotoActivity`，以及只检查类型描述、点按后才读取内容的剪贴板提示。
- `QuickUploadAnnouncer` 在一批任务全部结束后一次性复制所有链接（每行一个）并发通知，引擎不再逐个复制。

### 相册自动备份

- 配置保存在独立的 DataStore（`backup`），每个媒体文件的备份状态保存在独立的 Room 数据库 `backup.db`，与传输数据库互不影响。
  文件身份 = 媒体 ID + 修改时间 + 大小，编辑过的照片会作为新文件备份。
- 触发：监听媒体库内容变化的一次性 Work（每次运行结束后重新注册）、每 6 小时的周期兜底，以及用户操作。它们都只把唯一的 `backup-run` 排队，
  由它带上 Wi-Fi / 充电 / 电量约束，以前台数据同步服务逐个上传。
- 上传前先 HEAD 目标名：同大小视为已备份，不同大小依次尝试 `名称 (2).ext`；上传始终禁止覆盖。有位置权限时通过 `setRequireOriginal` 读取原图以保留 EXIF 位置。
- 可重试错误最多 5 次，之后记为失败；凭证、权限或 Bucket 问题会停止整个备份并显示原因。备份不会删除任何本地或云端文件。

### 加密保险箱

需求见 [0.7 需求](specs/0.7-encrypted-vault.md)。

- **格式**：[rclone crypt](https://rclone.org/crypt/)。`:core:crypto` 用 rclone 源码中的测试向量和真实 rclone 生成的样本（`core/crypto/src/test/resources/rclone-interop/`）做逐字节校验；设置 `YUNXIA_RCLONE` 指向 rclone 可执行文件时，还会用真实 rclone 反向解密云匣生成的文件。
- **明文虚拟路径**：界面层和仓库接口始终使用明文路径。`internal/vault` 把保险箱内的明文路径逐段加密成对象键；名称加密是确定性的，因此不需要先列举。
- **标记文件**：保险箱根目录的 `.yunxia-vault` 记录格式、文件名加密方式、盐和一段密码校验密文，不含密码或密钥。浏览到含标记的文件夹时自动识别为保险箱。
- **混放的普通文件**：保险箱内文件名解不开的对象按普通文件处理（`encrypted = false`），在内存中记住其原始键；遇到未列举过的键时先找加密对象，不存在再回退到原始键，同名时加密对象优先。
- **密钥**：解锁后的密钥只在内存（`VaultSession`）。选择「记住密码」时，密钥由不绑定生物识别的 Keystore AES-GCM 密钥包装后存于 `noBackupFilesDir`，后台传输可直接使用；指纹或锁屏密码只用于界面解锁。锁定时销毁未记住的密钥、清空内存中的解密列表、作废预览令牌、按设置删除本机缩略图。
- **预览**：进程内只监听 127.0.0.1 的解密服务（`DecryptServer`）为每个文件发放随机令牌 URL，按需用带 Range 的预签名请求取回所需的 64 KiB 分块并解密，支持 Range，Coil、Media3 和 OkHttp 不需要改动。`network_security_config` 只对 127.0.0.1 放行明文 HTTP。Coil 对这些 URL 不写磁盘缓存。
- **传输**：上传先把源文件加密到应用私有目录的临时文件，再走原有的分片上传和断点续传；对象的 Content-Type 固定为 `application/octet-stream`。下载先取回密文，解密并校验长度后再保存到 `Download/云匣`。
- **限制**：分享链接、快速上传和相册备份不能指向保险箱；跨保险箱边界的移动和复制会被拒绝。

### 签名与“SDK 不支持的部分”

官方 SDK 完成大多数请求。以下几项由模块内自研的 V4 签名器（`OssV4Signer`）配合 OkHttp 实现：

- 预签名分享链接（`OssPresigner`）
- `GetBucketStat`、`GetBucketLocation`
- 带 `x-oss-forbid-overwrite` 的 `CopyObject`，以及 `UploadPartCopy`

签名结果有单元测试，覆盖阿里云文档示例和与 SDK 签名结果的交叉验证（`OssV4SignerTest`、`SdkCrossCheckTest`）。

### 错误处理

- `:core:oss` 把 SDK 异常和 HTTP 错误统一为 `OssException(kind: OssErrorKind)`，并标注是否可重试。
- `:core:data` 中的 `ErrorMapper` 是生成用户可见错误的唯一入口。它会结合“当时在做什么”，
  例如在 AccessDenied 时生成缺少权限的 RAM 策略 JSON，方便用户一键复制去授权。
- 遇到 `RequestTimeTooSkewed` 时，网关会读取服务器时间、记录偏差并自动重试一次。

## 安全设计

- 不存在任何自建服务器，也没有统计或埋点。
- 密钥只以 Keystore 加密后的形式存储；日志中不输出密钥。
- `android:allowBackup="false"` 并配置了数据提取规则，密文不会进入云备份或设备迁移。
- 账号编辑页设置 `FLAG_SECURE`（禁止截屏和录屏），粘贴密钥后会清空剪贴板。
- 可选的应用锁使用 `BiometricPrompt`（强生物识别或设备凭据）。
- 推荐使用只授权必要 Bucket 的 RAM 子账号或 STS 临时凭证。
- 加密保险箱的密码不上传、不落盘；记住的密钥由 Keystore 包装。保险箱相关页面设置 `FLAG_SECURE`，复制恢复信息时把剪贴板内容标为敏感。解密后的预览文件只放在应用私有缓存，关闭预览或锁定时删除。

## 测试

单元测试运行在 JVM 上（`testDebugUnitTest`），覆盖：

- `:core:oss`：V4 签名、预签名、REST 操作解析、错误映射、时钟偏差、分片大小计算、与 SDK 的交叉校验
- `:core:data`：错误映射、命名与冲突策略、进度采样、历史记录隔离与迁移、权限判断、复制回执与清理重试
- 各 feature：ViewModel 与纯逻辑（浏览、分享、账号表单、预览、设置、传输、上传）
