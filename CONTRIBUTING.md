# 参与 EpubFlux 引擎开发

EpubFlux 的核心是 [EPUB 排版与渲染引擎](epubflux-engine)。[Compose 阅读组件](epub-compose)和[示例阅读器](composeApp)用于适配 EPUB 和验证交互。先[运行引擎示例](README.md#从源码试读)或[验证独立宿主](README.md#适配与验证)，无需准备示例阅读器的字体和外部书库。

## 反馈问题

- 记录提交号或 SDK 版本、系统与设备、阅读方式、复现步骤、预期和实际结果。排版问题请补充版心宽高、字号、字体和阅读样式。
- 翻页性能问题请注明翻页方向、是否跨章、前后章节大小，以及首次进入和再次进入的耗时。可附脱敏后的性能记录。
- 尽量用原创短文和最少的 CSS、XHTML 复现。请勿上传未经授权的整书、字体、书库、含个人路径的日志或签名文件。

## 修改与验证

| 修改范围 | 源码入口 | 建议验证 |
| --- | --- | --- |
| 解析、排版和会话 | [引擎 API](epubflux-engine/src/commonMain/kotlin/dev/epubflux/engine) · [内部实现](epubflux-engine/src/commonMain/kotlin/dev/epubflux) | `./gradlew --offline :epubflux-engine:desktopTest` 和纯引擎宿主 |
| 阅读组件和翻页交互 | [阅读组件 API](epub-compose/src/commonMain/kotlin/dev/epubflux/compose) | 含 `-PwithReader` 的宿主测试 |
| 样式适配 | [场景源文件](tools/epub_styles) | 按[样式回归说明](docs/EPUB样式回归.md#新增场景)补充场景，重新生成测试书并复查对应章节 |
| 书架、偏好和平台接入 | [示例阅读器](composeApp/src) | 按改动选择下方桌面或移动端验证 |

对外示例优先使用 `dev.epubflux.engine` 和 `dev.epubflux.compose`。改动公开接口时请检查签名和宿主源码兼容性。

提交合并请求时，说明问题、改动范围、验证命令和结果。涉及可见变化时可附同一设置下的对照图。生成的 EPUB、截图、构建产物和日志留在本地。

## 项目主页

[项目主页](https://wangyyyqw.github.io/EpubFlux/)的静态文件位于 [site](site)。运行 `python3 -m http.server 8000 --bind 127.0.0.1 --directory site` 预览。维护者提交并推送主分支后，可用 `git subtree push --prefix=site origin gh-pages` 发布该目录。发布前核对版本、下载链接和公开截图，勿放入书籍或设备数据。

## 本地开发快照

两个库共用 [SDK 版本号](sdk/version.txt)。日常构建自动加上 `-SNAPSHOT`。需要在其他工程验证 Maven 解析时，先执行以下命令。

```sh
./gradlew --offline :epubflux-engine:publishToMavenLocal :epub-compose:publishToMavenLocal
```

在宿主的 `dependencyResolutionManagement.repositories` 中保留 `google()`、`mavenCentral()`，添加以下配置。使用[源码接入](README.md#使用当前源码)中的快照坐标，并移除该库的 `includeBuild`，以便实际读取本地仓库。

```kotlin
exclusiveContent {
    forRepository { mavenLocal() }
    filter { includeGroup("dev.epubflux") }
}
```

## 验证第三方接入

[integration/consumer](integration/consumer) 是独立 Gradle 工程。日常用[组合构建](README.md#适配与验证)直接验证源码。检查本地 Maven 快照时，完成本地发布后运行以下命令。测试会自行生成两章 EPUB，无需另备样书。

```sh
./gradlew --offline -p integration/consumer desktopTest
./gradlew --offline -p integration/consumer -PwithReader desktopTest
```

第一条验证图片解码、采样与预算、离线及缓存策略、取消加载、行框与来源、竖排列、表格与图片、配色绘制、宿主字体回退、完整位置互通、跨页高亮、目录、搜索、重排、滚动、书内链接、图文脚注及会话释放。第二条还验证组件换书、正文绘制、左右覆盖翻页、按钮与拖动、切换连续滚动和退出释放。

验证 `0.2.0-rc.5` 请直接在[解压包内运行验收](docs/快速接入.md#验证解压包)。旧版 `0.2.0-rc.1` 缺少 `layoutForColorScheme`，请用其自带的测试。使用与解压包匹配的源码时，可在上述两条命令中追加 `-PepubSdk=/解压目录的绝对路径`，按包内的 `version.txt` 选取版本，只从该目录的 `repository/` 解析 `dev.epubflux`。

## 检查版本兼容性

在已配置 Android SDK 与 Xcode 的 macOS 上运行 `./gradlew --offline checkPublicApi`。首次缺少 Kotlin 校验工具时去掉 `--offline`。检查覆盖两个库的桌面、Android 和 iOS 签名，只读取已审核的版本基线。普通模块 `check` 也会执行对应校验。源码示例和类型别名另用上面的独立工程验证。

签名有变化时，先用对应模块的 `dumpLegacyAbi` 任务生成候选签名，对比模块下的 `build/kotlin/abi-legacy/` 和 `api/`。确认兼容性或提供迁移说明后，再对变更模块运行 `updateLegacyAbi`，审核基线差异并重跑 `checkPublicApi`。

使用 Maven 本地仓库时，确认宿主解析到本次构建的快照。验证候选版时，改用解压包的独占仓库配置。

## 示例阅读器的字体与打包

Android 和 iOS 的应用标识为 `dev.epubflux`。三端使用独立的新书库，首次运行从空书架开始，不复制或删除旧数据。原应用仍可打开时，可在书籍信息中选择「导出原书 EPUB」，再用新版导入。导出仅包含原书，不含进度、书签或偏好。

| 平台 | 默认书库路径 |
| --- | --- |
| Android | 应用私有目录下的 `files/EpubFlux/library` |
| iOS | 应用沙盒内的 `Library/Application Support/EpubFlux/library` |
| macOS | `~/Library/Application Support/EpubFlux/library` |
| Windows | `%LOCALAPPDATA%\EpubFlux\library` |
| Linux | `$XDG_DATA_HOME/EpubFlux/library`，未设置时为 `~/.local/share/EpubFlux/library` |

Android 阅读器的 `versionName` 直接读取 [sdk/version.txt](sdk/version.txt)。发布新版本时只需在该文件更新版本号。`versionCode` 由主版本、两位次版本、两位补丁号和三位候选序号组成。候选序号范围为 1 至 998，正式版使用 999。例如 `0.2.0-rc.5` 对应 `200005`，`0.2.0` 对应 `200999`。

Android 和 macOS 的示例阅读器需要 `MoyuSerif-Regular.otf`、`MoyuSerif-Bold.otf` 和原始 `LICENSE.txt`，这些文件未随仓库分发。将三个文件放在仓外同一目录，用 `EPUB_READER_FONTS_DIR` 或优先级更高的 `-PreaderFontsDir=/绝对路径/字体目录` 指定。构建时按[字体清单](composeApp/reader-fonts.tsv)校验文件长度和 SHA-256。

已有获准使用的 Spectacular 本地仓库时，可从固定提交提取文件。以下示例假设两个仓库位于同一父目录，从 EpubFlux 仓库根目录执行。

```sh
export EPUB_READER_FONTS_DIR="$(mktemp -d)"
git -C ../Spectacular archive 9da4dc26870cc849df83b3e770aa829e7a96ba65:apps/reader_mobile/assets/fonts \
    MoyuSerif-Regular.otf MoyuSerif-Bold.otf LICENSE.txt | tar -xf - -C "$EPUB_READER_FONTS_DIR"
./gradlew --offline :composeApp:prepareReaderFontAssets
```

任务将两份字体、许可与清单打包到 APK 的 `assets/reader-fonts/` 或 macOS 的 classpath `reader-fonts/`。macOS 运行、测试和打包共用这些输入。Windows 使用系统字体。对照采集所需的思源字体另行配置。

| 平台 | 运行与打包 |
| --- | --- |
| Android | `./gradlew --offline :composeApp:assembleDebug`，APK 位于 `composeApp/build/outputs/apk/debug/`。 |
| iOS | 在 Xcode 打开 `iosApp/EpubFlux.xcodeproj`，选择 `EpubFlux` 方案和 arm64 模拟器。真机需配置签名团队。若脚本提示缓存缺失，可设置 `COMPOSE_GRADLE_ONLINE=1` 后重跑 `xcodebuild`。 |
| macOS | `./gradlew --offline :composeApp:run` 启动，`./gradlew --offline :composeApp:packageDmg` 生成 DMG。 |
| Windows | `gradlew.bat --offline :composeApp:run` 启动。安装 WiX Toolset 3 后可用 `gradlew.bat --offline :composeApp:packageMsi` 生成 MSI。 |

桌面安装包位于 `composeApp/build/compose/binaries/main/`。macOS 可先运行 `./gradlew --offline :composeApp:createDistributable` 生成本地 `.app`。若使用 Homebrew OpenJDK 17 遇到 Compose 发行方检查，可加 `-Pcompose.desktop.packaging.checkJdkVendor=false`，随后实际启动检查。使用 `_JAVA_OPTIONS='-Duser.home=/绝对路径/隔离目录'` 启动 `.app/Contents/MacOS/EpubFlux` 可将书库隔离到指定目录。

## 回归与对照采集

- 日常回归运行 `./gradlew --offline -PportableDesktopTests=true :epubflux-engine:desktopTest :composeApp:desktopTest`。此模式排除依赖 macOS 系统字体、固定外部字体或 EPUB 样本的指定套件。测试范围见 [构建配置](composeApp/build.gradle.kts)。macOS 仍须配置示例阅读器字体。
  - 可移植模式未设置 `COMPOSE_EPUB_CAPTURE_FONTS` 时，`DesktopFontStretchTest` 跳过固定思源宋体断言，其余字宽测试独立运行。设置后会检查目录中的 `SourceHanSerifSC-Regular.otf`。完整模式缺少该配置会报错。
- 移动端运行 `./gradlew --offline --continue :epubflux-engine:testDebugUnitTest :composeApp:testDebugUnitTest :epubflux-engine:iosSimulatorArm64Test :composeApp:assembleDebug :composeApp:compileKotlinIosArm64 :composeApp:compileKotlinIosSimulatorArm64`。iOS 编译需要 macOS 和 Xcode。
- 完整桌面验收运行 `./gradlew --offline :epubflux-engine:desktopTest --rerun :composeApp:desktopTest --rerun`。默认保留所有测试，包括脚注上划线的原生绘制对照及跨后端像素断言。请在 macOS 上提供下列仓外输入。
  - `COMPOSE_EPUB_CAPTURE_FONTS` 指向四款思源字体目录，`COMPOSE_EPUB_C20_FONT` 指向其中的 `SourceHanSerifSC-Regular.otf`，`B24_FIXED_FONT` 指向字簇回归的 `synthetic.ttf`。
  - `COMPOSE_EPUB_CAPTURE_INPUTS` 为换行分隔的 EPUB 绝对路径，包含表格与竖排样本。另设 `COMPOSE_EPUB_CAPTURE_WIDTH`、`COMPOSE_EPUB_CAPTURE_HEIGHT`、`COMPOSE_EPUB_CAPTURE_FONT_SIZE`，每轮为 `COMPOSE_EPUB_CAPTURE_OUT` 新建空目录。
  - 竖排装饰、背景、混排字体及脚注回归另需各自的 `COMPOSE_EPUB_*_INPUT`。具体文件要求见[桌面测试源码](composeApp/src/desktopTest)。每轮输出使用新目录，保留旧证据。

### 采集工具

- `python3 tools/build_mixed_epub.py --help` 查看合成 EPUB 的生成方式。
- `python3 tools/capture_compose.py --help` 查看独立的 Compose 布局采集。对照采集需要四款思源宋体和思源黑体的 Regular、Bold OTF 文件。
- `python3 tools/capture_flutter.py --help` 查看固定提交的 Flutter 对照采集。脚本在临时目录运行，Flutter 仓库路径只用于对照。
- `python3 tools/compare_layout.py --help` 查看原文、逐行 UTF-16、CFI、页数和行框的比较规则。
- `python3 tools/epub_adapt.py --help` 查看真机当前页 EPUB 适配流程（截图 → 拉取当前书 → Chrome 阅读缩放同位置渲染 → 自动选基准对比 → 热点裁剪与 report.md 归因，可选引擎探针），操作说明见[EPUB 真机适配流程](docs/EPUB真机适配流程.md)。

桌面采集通过正式绘制入口使用白纸黑字配色，JSON 与 PNG 读取同一绘制准备结果；作者显式色、透明色和整纸背景按正式配色规则保留。计算样式来自本次分页实际使用的样式树，合并后的 `runs` 和保留覆盖顺序的 `layoutSpans` 分别记录有效跨度与原生跨度。

各章的 `unsupportedStyleFields` 列出尚不能恢复的字段，包括祖先投影盒、缺少包含块尺寸的百分比／calc、物理基线位移及独立 ruby 样式。字体请求链不等于最终 glyph 身份；核心比较通过也不代表详细样式、对象或像素一致。

EPUB 样本、字体、安装包、截图、布局 JSON 和日志存放在本地验收目录。

## 从源码打包

两个库、随包示例和独立验收工程共用 [SDK 版本号](sdk/version.txt)。临时仓库和归档文件按版本区分。重建旧版 `0.2.0-rc.1` 请在提交 `c7d9df1` 的独立目录中打包。修改发布内容时分配新版本，日常验证先使用源码或开发快照。

在配置好 JDK 17、Android SDK 36 和 Xcode 的 macOS 上执行。首次缺少依赖时去掉 `--offline` 重试。两个库都无需示例阅读器的字体。

```sh
./gradlew --offline packageEpubSdk
(cd build/distributions && shasum -a 256 -c "EpubFlux-$(cat ../../sdk/version.txt).zip.sha256")
```

任务检查公开签名，在 `build/sdk/<版本>/` 暂存 ZIP，检查包内版本、文档和各平台产物后解压。随包的独立宿主只使用解压仓库中的 EPUB 库，纯引擎和含组件两轮测试都通过后，才将 ZIP 和同名 `.sha256` 交付到 `build/distributions/`。同名文件已存在时只接受相同内容。打包和发布本地快照请分两次调用 Gradle。

打包后可用 `python3 -m unittest discover -s tools -p test_epub_sdk.py` 复验。测试在临时目录中替换候选包的版本、库文件和宿主用例，确认失败不交付、同名不同内容不覆盖。没有本地候选包时只检查接入坐标与随包工程配置。
