# Compose EPUB Demo

独立的 Kotlin Multiplatform 阅读器。打开本地 EPUB 后，可以左右拖动翻页或点按页面两侧。桌面端也可使用左右方向键、Page Up 和 Page Down，按 Esc 退出阅读。

## 构建与运行

使用 JDK 17 和 Gradle Wrapper。Android 构建还需要 Android SDK 36，并在 `ANDROID_HOME` 或 `local.properties` 中配置 SDK 路径。先尝试 `--offline`。若命令报告缓存缺少依赖，移除 `--offline` 补齐缓存后重试。

| 平台 | 命令与产物 |
| --- | --- |
| Android | `./gradlew --offline :composeApp:assembleDebug`。APK 位于模块的 `build/outputs/apk/debug/`。 |
| iOS 模拟器 | 在 Xcode 中打开 `iosApp/ComposeEpubDemo.xcodeproj`，选择 `ComposeEpubDemo` scheme 和 arm64 模拟器。若 Xcode 脚本报告缓存缺失，以环境变量 `COMPOSE_GRADLE_ONLINE=1` 重跑 `xcodebuild`。 |
| iOS 真机 | 在 Xcode 中选择真机并配置自己的签名团队。 |
| macOS | `./gradlew --offline :composeApp:run` 启动，`./gradlew --offline :composeApp:packageDmg` 生成 DMG。 |
| Windows | 在 Windows 上使用 `gradlew.bat --offline :composeApp:run` 启动。有 WiX Toolset 3 时可运行 `gradlew.bat --offline :composeApp:packageMsi`。 |

桌面安装包位于模块的 `build/compose/binaries/main/` 下。Windows 工作流在 GitHub Windows runner 上运行可移植测试并构建 MSI 与便携分发。窗口启动检查仅在手动触发并勾选 `run_window_smoke` 时执行，默认关闭。

macOS 可先运行 `./gradlew --offline :composeApp:createDistributable` 生成本地 `.app`，验证后再打 DMG。本机使用 Homebrew OpenJDK 17 时，Compose 的 vendor 检查会拦截打包；可在命令中加 `-Pcompose.desktop.packaging.checkJdkVendor=false`，生成后必须实际启动检查。验收期间可用 `_JAVA_OPTIONS='-Duser.home=/绝对路径/隔离目录'` 启动 `.app/Contents/MacOS/ComposeEpubDemo`，让书库写入独立目录。

### Android 与 macOS 离线字体输入

Android 和 macOS 构建需要预先准备 `MoyuSerif-Regular.otf`、`MoyuSerif-Bold.otf` 和原始 `LICENSE.txt`。固定来源为 Spectacular 提交 `9da4dc26870cc849df83b3e770aa829e7a96ba65` 的 `apps/reader_mobile/assets/fonts/`，三个文件的字节数和 SHA-256 以 `composeApp/reader-fonts.tsv` 为准；不要使用当前工作树或其他同名字体替代。

将三个文件放在仓外同一目录，通过 `EPUB_READER_FONTS_DIR` 或 Gradle 属性 `-PreaderFontsDir` 指定；同时设置时属性优先。本地验收目录的用法：

```sh
export EPUB_READER_FONTS_DIR="$PWD/../ComposeEpubDemo验收/font-inputs/moyu-serif-9da4dc26870cc849df83b3e770aa829e7a96ba65"
./gradlew --offline :composeApp:assembleDebug
# macOS 日常测试和打包使用同一输入
./gradlew --offline -PportableDesktopTests=true :composeApp:desktopTest :composeApp:createDistributable
# 也可显式传入同一目录：
./gradlew --offline -PreaderFontsDir="$EPUB_READER_FONTS_DIR" :composeApp:assembleDebug
```

`prepareReaderFontAssets` 校验全部输入，再将两份字体、许可和清单打包到 APK 的 `assets/reader-fonts/` 或 macOS 的 classpath `reader-fonts/`。macOS 运行、测试和打包均依赖此任务。未指定目录、缺文件、大小或摘要不符都会使构建失败；任务不会下载字体或退回其他字体。字体二进制和生成资源不提交到 Git。

此供应接入正式 Android 和 macOS 阅读路径，来源加载记录不代表最终 glyph 身份。Windows 保留无内置应用资产的桌面路径。M0 对照采集所需的四份思源字体仍由采集工具独立配置，不与这里的两份 Moyu 字体混用。

## 验证与复现

当前 EPUB 引擎复刻以 macOS 为验收平台，分段进度与保留差异见 [实施与验收台账](docs/实施与验收台账.md)。桌面测试、Flutter 对照采集及本地 `.app` 启动分别提供引擎、排版一致性和正式宿主证据；每项只按实际结果记录。

- 日常回归运行 `./gradlew --offline -PportableDesktopTests=true :composeApp:desktopTest`。与 Windows 工作流一样，显式排除依赖 macOS 系统字体、固定外部字体或 EPUB 样本的指定套件。测试范围见 [构建配置](composeApp/build.gradle.kts)。macOS 仍须配置上面的应用字体。
- 移动端运行 `./gradlew --offline --continue :composeApp:testDebugUnitTest :composeApp:assembleDebug :composeApp:compileKotlinIosArm64 :composeApp:compileKotlinIosSimulatorArm64`。iOS 编译需要 macOS 和 Xcode。
- 完整桌面验收运行 `./gradlew --offline :composeApp:desktopTest --rerun`。默认保留所有测试，包括脚注上划线的原生绘制对照及跨后端像素断言。请在 macOS 上提供下列仓外输入。
  - `COMPOSE_EPUB_CAPTURE_FONTS` 指向四款思源字体目录，`COMPOSE_EPUB_C20_FONT` 指向其中的 `SourceHanSerifSC-Regular.otf`，`B24_FIXED_FONT` 指向字簇回归的 `synthetic.ttf`。
  - `COMPOSE_EPUB_CAPTURE_INPUTS` 为换行分隔的 EPUB 绝对路径，包含表格与竖排样本。另设 `COMPOSE_EPUB_CAPTURE_WIDTH`、`COMPOSE_EPUB_CAPTURE_HEIGHT`、`COMPOSE_EPUB_CAPTURE_FONT_SIZE`，每轮为 `COMPOSE_EPUB_CAPTURE_OUT` 新建空目录。
  - 竖排装饰、背景、混排字体及脚注回归另需各自的 `COMPOSE_EPUB_*_INPUT`。本机已有验收包时可对照仓外 `stage109-20261212/verification/command.json` 的 `environment` 和 `stage111-20261212/run-verification.py` 的 `environment()` 函数，复用输入并重新计算当前源码摘要。每轮输出使用新目录，保留旧证据。
- `python3 tools/build_mixed_epub.py --help` 查看合成 EPUB 的生成方式。
- `python3 tools/capture_compose.py --help` 查看独立的 Compose 布局采集。对照采集需要四款思源宋体和思源黑体的 Regular、Bold OTF 文件。
- `python3 tools/capture_flutter.py --help` 查看固定提交的 Flutter 对照采集。脚本在临时目录运行，Flutter 仓库路径只用于对照。
- `python3 tools/compare_layout.py --help` 查看原文、逐行 UTF-16、CFI、页数和行框的比较规则。

桌面采集通过正式绘制入口使用白纸黑字配色，JSON 与 PNG 读取同一绘制准备结果；作者显式色、透明色和整纸背景按正式配色规则保留。计算样式来自本次分页实际使用的样式树，合并后的 `runs` 和保留覆盖顺序的 `layoutSpans` 分别记录有效跨度与原生跨度。

各章的 `unsupportedStyleFields` 列出尚不能恢复的字段，包括祖先投影盒、缺少包含块尺寸的百分比／calc、物理基线位移及独立 ruby 样式。字体请求链不等于最终 glyph 身份；核心比较通过也不代表详细样式、对象或像素一致。

EPUB 样本、字体、安装包、截图、布局 JSON 和日志存放在本地验收目录。
