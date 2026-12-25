# 开发指南

## 环境要求

| 工具 | 版本 |
|---|---|
| JDK | 21 |
| Android SDK | Platform `android-37.1`（compileSdk 37.1）、Build-Tools 37 |
| Gradle | 9.9.4（通过仓库自带的 Wrapper，无需单独安装） |
| Android Studio | 支持 AGP 9.5 的版本 |

在仓库根目录创建 `local.properties`（已被 git 忽略），写入你本机的 SDK 路径：

```properties
sdk.dir=/path/to/Android/Sdk
```

SDK 已接受许可时，AGP 会自动下载缺少的 Platform 和 Build-Tools。

## 常用命令

```bash
./gradlew :app:assembleDebug        # 调试包
./gradlew :app:assembleBeta         # 测试包，默认不混淆，有发布密钥时使用固定签名
./gradlew testDebugUnitTest         # 全部单元测试
./gradlew :app:connectedDebugAndroidTest  # 在测试设备上检查预览和升级交互
./gradlew :core:oss:testDebugUnitTest   # 单个模块的测试
./gradlew :app:installDebug         # 安装到已连接的设备
```

开发时尽量只编译你改动的模块，例如 `./gradlew :feature:browser:compileDebugKotlin`。

### 表格预览回归

`./gradlew :feature:preview:testDebugUnitTest` 覆盖工作簿关系、单元格格式、公式缓存、隐藏区域、冻结坐标、读取限额和损坏文件。单独验证 Android 上的双指缩放、查找、切表与空表，可以在测试设备上运行以下命令。

```bash
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=app.yunxia.preview.SpreadsheetPreviewTest
```

测试会在调试应用的私有缓存生成样表，结束后清除，无需 OSS 账号。验证发布版时，另用覆盖多张可见表、合并单元格、冻结行列和长备注的文件，检查大字号窄屏、横屏、深色模式和无法预览时的外部打开入口。

## 依赖镜像

默认从 Google Maven、Maven Central 和 Gradle Plugin Portal 解析依赖。
如果你所在的网络访问 Maven Central 较慢或无法访问，可以改走阿里云公共镜像，二选一：

```bash
./gradlew assembleDebug -Pyunxia.mirror=aliyun
# 或者写进 ~/.gradle/gradle.properties，长期生效：
# yunxia.mirror=aliyun
```

镜像偶尔会出现 TLS 握手失败，重试即可；也可以加 `--max-workers=2` 降低并发。

## 技术栈

Kotlin 2.5（使用 AGP 9.5 内置的 Kotlin 支持，**不要**再应用 `org.jetbrains.kotlin.android` 插件）、
Jetpack Compose（BOM 2026.12.00，Material 3）、Coroutines/Flow、Room 2.8（KSP）、DataStore、
WorkManager 2.12、Coil 3、Media3 1.11、OkHttp 5、阿里云 `oss-android-sdk` 2.9.21、zxing。
minSdk 26，targetSdk 36。

所有依赖版本都集中在 [`gradle/libs.versions.toml`](../gradle/libs.versions.toml)，新增库只在这里声明。

## 界面渲染测试

`testDebugUnitTest` 用 Robolectric 在本机渲染真实页面，不需要模拟器。首次运行会下载约 200 MB 的 Android 运行库。设置下面两个环境变量，可以导出每个页面的截图，并用自己的照片填充文件夹：

```bash
YUNXIA_SHOTS=/tmp/shots YUNXIA_SHOT_PHOTOS=/path/to/jpgs ./gradlew --no-daemon :app:testDebugUnitTest --tests '*AppPagesTest*'
```

照片文件名见 `AppPagesTest`。没有提供照片时，测试会生成纯色图片，不访问网络。

## 代码约定

- **语言**：代码、注释、标识符用英文；界面文案用简体中文（见下文“文案”）。
- **格式**：遵循 Kotlin 官方代码风格（`kotlin.code.style=official`），由 [`.editorconfig`](../.editorconfig) 约束缩进和行宽。
- **模块边界**：feature 之间不互相依赖。feature 只通过 `:core:data` 的公开接口访问数据，
  实现细节放在 `internal` 包里。
- **公共契约**：以下文件是模块之间的契约，修改要谨慎，并在 PR 中说明原因：
  `core/oss/.../OssGateway.kt`、`OssModels.kt`、`OssException.kt`，
  `core/data/.../Models.kt`、`Repositories.kt`、`DataGraph.kt`，以及各 feature 的 `*Entry.kt`。
- **依赖获取**：界面通过 `LocalDataGraph.current` 取依赖，用 `viewModel { … }` 创建 ViewModel。
  ViewModel 暴露 `StateFlow<UiState>`，界面写成接收状态和回调的无状态 Composable，并附带使用假数据的 `@Preview`。
- **错误**：仓库层抛出 `AppException(UiError)`，界面显示 `title` 和 `message`，错误码用小字显示；
  可重试时提供“重试”，有建议策略时提供“复制权限策略”。
- **网络**　文件操作走 `:core:oss`，Coil 可加载预签名链接。应用更新由 `:app` 中的独立客户端访问 GitHub，不共享 OSS 请求头或账号数据。
- **隐私**：不加统计、埋点或崩溃上报；任何日志都不得包含密钥、Token 或签名。
- **无障碍**：纯图标按钮必须有 `contentDescription`；触控区域不小于 48dp；进度同时用文字表达。

## 文案

- 说“文件夹”，不说“前缀”；说“链接”，不说“签名 URL”。
- 错误要写清原因和下一步，错误码放在小字里。
- 用具体数字，不写“大量”。
- 大小按 1024 进制：`1.8 MB`、`248 MB`、`1.2 GB`（小于 100 时保留一位小数）。
- 日期：今天显示“今天 21:14”，今年显示“12-08 21:14”，更早显示“2025-12-31”。

完整的视觉和交互规范见 [DESIGN_SPEC.md](DESIGN_SPEC.md)，组件 API 见 [DESIGNSYSTEM.md](DESIGNSYSTEM.md)。

## 发布构建

- 将 `versionCode` 递增并更新 `versionName`。推送 `v<版本>-beta` 标签后，CI 构建并测试 Debug 和 Beta，发布 Beta APK 到 GitHub Releases。
- CI 从 Secrets 读取 keystore 和签名参数，标签构建缺少签名会直接失败。仅本地或普通分支构建在未配置时回退到调试证书。该调试包无法覆盖正式签名的测试包。
- 发布后用 `apksigner verify --print-certs` 对比前后版本签名，在测试设备上先装旧版，再执行 `adb install -r` 核对升级、账号和传输记录。
- 更新客户端按 `vX.Y.Z-beta` 或 `vX.Y.Z` 识别发布。保留 `yunxia-<版本>.apk` 和同名的 `.apk.sha256` 附件。测试应用内升级时，先安装版本更低、包名和证书相同的构建。
- 此更新流程用于 GitHub 分发。如果引入 Google Play 构建，应使用单独的分发配置，移除自更新入口及安装权限。

- `release` 构建开启了 R8 混淆和资源压缩，但 OSS SDK、Room、OkHttp 等库的 keep 规则尚未在真机上验证。
  在补齐规则并完成真机测试之前，对外分发请使用 `beta` 构建。
- 正式签名请使用你自己的证书，并通过不入库的 `keystore.properties` 或 CI Secret 注入。
  `*.jks`、`*.keystore` 已被 git 忽略。
