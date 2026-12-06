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

桌面安装包位于模块的 `build/compose/binaries/main/` 下。Windows 工作流在 GitHub Windows runner 上验证共享引擎并构建 MSI 与便携分发；窗口启动检查仅在手动触发并勾选 `run_window_smoke` 时执行，默认关闭。

### Android 离线字体输入

Android 构建需要预先准备 `MoyuSerif-Regular.otf`、`MoyuSerif-Bold.otf` 和原始 `LICENSE.txt`。固定来源为 Spectacular 提交 `9da4dc26870cc849df83b3e770aa829e7a96ba65` 的 `apps/reader_mobile/assets/fonts/`，三个文件的字节数和 SHA-256 以 `composeApp/reader-fonts.tsv` 为准；不要使用当前工作树或其他同名字体替代。

将三个文件放在仓外同一目录，通过 `EPUB_READER_FONTS_DIR` 或 Gradle 属性 `-PreaderFontsDir` 指定；同时设置时属性优先。本地验收目录的用法：

```sh
export EPUB_READER_FONTS_DIR="$PWD/../ComposeEpubDemo验收/font-inputs/moyu-serif-9da4dc26870cc849df83b3e770aa829e7a96ba65"
./gradlew --offline :composeApp:assembleDebug
# 也可显式传入同一目录：
./gradlew --offline -PreaderFontsDir="$EPUB_READER_FONTS_DIR" :composeApp:assembleDebug
```

`prepareReaderFontAssets` 在 Android assets 合并前校验全部输入，再将两份字体、许可和清单打包到 APK 的 `assets/reader-fonts/`。未指定目录、缺文件、大小或摘要不符都会使构建失败；任务不会下载字体或退回其他字体。字体二进制和生成的 assets 不提交到 Git。

此供应目前接入正式 Android 阅读路径，来源加载记录不代表最终 glyph 身份。M0 对照采集所需的四份思源字体仍由采集工具独立配置，不与这里的两份 Moyu 字体混用。

## 验证与复现

- `./gradlew --offline :composeApp:desktopTest` 验证 EPUB、CSS 和原文位置。
- `python3 tools/build_mixed_epub.py --help` 查看合成 EPUB 的生成方式。
- `python3 tools/capture_compose.py --help` 查看独立的 Compose 布局采集。对照采集需要四款思源宋体和思源黑体的 Regular、Bold OTF 文件。
- `python3 tools/capture_flutter.py --help` 查看固定提交的 Flutter 对照采集。脚本在临时目录运行，Flutter 仓库路径只用于对照。
- `python3 tools/compare_layout.py --help` 查看原文、逐行 UTF-16、CFI、页数和行框的比较规则。

EPUB 样本、字体、安装包、截图、布局 JSON 和日志存放在本地验收目录。
