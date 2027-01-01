# EpubFlux

EpubFlux 是基于 Kotlin Multiplatform 的 EPUB 排版与渲染引擎。可以直接取得分页结果，在自己的画布上绘制正文、标注和翻页动画，也可以嵌入配套的 Compose 阅读组件。

支持 Android API 24+、桌面 JVM 17 和 iOS arm64 真机及模拟器。排版使用 Compose UI。当前提供源码和本地构建方式，尚未发布到公共 Maven 仓库。

[运行示例](#从源码试读) · [接入工程](#接入现有工程) · [API 使用指南](docs/API使用指南.md#新接入推荐入口) · [文档索引](docs/README.md) · [版本记录](CHANGELOG.md) · [贡献指南](CONTRIBUTING.md)

## 选择模块

| 想做什么 | 模块 | 示例 |
| --- | --- | --- |
| 嵌入阅读界面，支持左右覆盖翻页、连续滚动和脚注交互 | [epub-compose](epub-compose)，已传递依赖引擎 | [阅读组件](sdk/examples/compose-reader/src/commonMain/kotlin/Reader.kt) |
| 自行管理分页、搜索、目录、命中测试、原文位置和绘制 | [epubflux-engine](epubflux-engine) | [离屏绘制与翻页预览](sdk/examples/engine/src/commonMain/kotlin/Read.kt) |
| 参考文件导入、书架、偏好、书签和进度存储的实现 | [composeApp](composeApp) | [完整阅读器 Demo](#运行阅读器-demo) |

引擎主要处理可重排 EPUB。固定版支持单图等场景，复杂固定版仍有限制。音视频播放由宿主处理。详见[多看扩展兼容性](docs/多看扩展兼容性.md)和[样式回归场景](docs/EPUB样式回归.md#场景索引)。

## 从源码试读

准备 JDK 17 和 Android SDK 36，用 `ANDROID_HOME` 指定 SDK 路径。在仓库根目录执行以下命令。轻量示例直接编译本仓库的库，无需安装候选包、发布本地快照或准备 Demo 字体。

```sh
# 使用自己的 EPUB 绝对路径
book="/绝对路径/书籍.epub"
./gradlew --offline -p sdk/examples run --args="\"$book\""
```

首次运行时，启动脚本会先查找本机 Gradle 8.14 缓存，缺少时下载并校验 Wrapper。若 Gradle 报告依赖未缓存，去掉 `--offline` 重试。Windows 使用 `gradlew.bat`。

没有样书时，可以用 Python 3 生成一本包含原创样式场景的 EPUB。以下命令运行纯引擎示例，输出前两页的文本和原文位置，并保存翻页过程的三张图片。

```sh
out="$(mktemp -d)"
python3 tools/build_style_epub.py --out "$out/样式回归.epub"
./gradlew --offline -p sdk/examples -PepubLibrary=epubflux-engine run \
    --args="\"$out/样式回归.epub\" \"$out/帧输出\""
```

## 接入现有工程

示例使用 Kotlin 2.2.21 和 Compose Multiplatform 1.9.3。使用阅读组件时启用 Compose Multiplatform 和 Kotlin Compose 编译插件。选择以下一种来源，保留工程原有的 `google()` 和 `mavenCentral()`。

### 已有候选包

仅适用于已取得 `0.2.0-rc.5` 的项目。先[校验并解压](docs/快速接入.md#先运行示例)到 `libs/compose-epub-0.2.0-rc.5/`。从旧候选包升级请先核对[引擎改名与重新编译要求](docs/快速接入.md#从旧候选版升级)。首版用户另请阅读[迁移说明](docs/快速接入.md#从首版迁移)。

```kotlin
// settings.gradle.kts 的 dependencyResolutionManagement.repositories
exclusiveContent {
    forRepository { maven { url = uri("libs/compose-epub-0.2.0-rc.5/repository") } }
    filter { includeGroup("dev.composeepub") }
}

// build.gradle.kts 的 commonMain.dependencies，二选一
implementation("dev.composeepub:epub-compose:0.2.0-rc.5")
// implementation("dev.composeepub:epubflux-engine:0.2.0-rc.5")
```

### 使用当前源码

将两个工程放在同一父目录下，按实际目录名修改路径。Gradle 会用本地源码替换对应坐标。也可以[发布到本地 Maven 仓库](CONTRIBUTING.md#本地开发快照)。

```kotlin
// settings.gradle.kts 顶层
includeBuild("../ComposeEpubDemo")

// build.gradle.kts 的 commonMain.dependencies，二选一
implementation("dev.composeepub:epub-compose:0.2.0-rc.5-SNAPSHOT")
// implementation("dev.composeepub:epubflux-engine:0.2.0-rc.5-SNAPSHOT")
```

### 显示阅读区域

用 [平台工厂](docs/快速接入.md#创建引擎和选择文件) 创建并复用 `EpubFlux`，传入可持续读取的本地文件路径。宿主按书保存 CFI 原文位置，组件退出时释放会话。引擎默认允许加载远程图片，仅阅读本地内容时可[关闭远程加载](docs/API使用指南.md#控制图片来源远程加载和缓存)。

```kotlin
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubReader
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubReadingRequest
import okio.Path

@Composable
fun Reader(engine: EpubFlux, file: Path, saved: String?, save: (String) -> Unit) {
    EpubReader(
        engine = engine,
        request = EpubReadingRequest(file, saved),
        onCfiChanged = save,
        showError = { BasicText("书籍打开失败，请检查文件是否可读。") },
    )
}
```

自建界面可从 [`engine.read` 和 `book.layout`](docs/API使用指南.md#自建分页界面) 开始。需要自定义动画时，[翻页预览回调](docs/API使用指南.md#宿主自行绘制翻页过程)可以同时绘制当前页与目标页，由宿主决定提交或回弹。

## 运行阅读器 Demo

完整 Demo 提供书架导入、点击和拖动翻页。桌面端支持方向键、Page Up、Page Down 和 Esc。**Android 和 macOS 请先准备下方字体。**

| 平台 | 命令与产物 |
| --- | --- |
| Android | `./gradlew --offline :composeApp:assembleDebug`。APK 位于模块的 `build/outputs/apk/debug/`。 |
| iOS 模拟器 | 在 Xcode 中打开 `iosApp/ComposeEpubDemo.xcodeproj`，选择 `ComposeEpubDemo` scheme 和 arm64 模拟器。若 Xcode 脚本报告缓存缺失，以环境变量 `COMPOSE_GRADLE_ONLINE=1` 重跑 `xcodebuild`。 |
| iOS 真机 | 在 Xcode 中选择真机并配置自己的签名团队。 |
| macOS | `./gradlew --offline :composeApp:run` 启动，`./gradlew --offline :composeApp:packageDmg` 生成 DMG。 |
| Windows | 在 Windows 上使用 `gradlew.bat --offline :composeApp:run` 启动。有 WiX Toolset 3 时可运行 `gradlew.bat --offline :composeApp:packageMsi`。 |

### Android 与 macOS 示例应用的离线字体输入

完整 Demo 使用 `MoyuSerif-Regular.otf`、`MoyuSerif-Bold.otf` 和原始 `LICENSE.txt`。来源为 Spectacular 提交 `9da4dc26870cc849df83b3e770aa829e7a96ba65` 的 `apps/reader_mobile/assets/fonts/`。文件未随仓库分发。没有这些输入时可以先[运行轻量示例](#从源码试读)。

将三个文件放在仓外同一目录，设置 `EPUB_READER_FONTS_DIR` 或传入 `-PreaderFontsDir=/绝对路径/字体目录`，后者优先。构建会按[字体清单](composeApp/reader-fonts.tsv)校验文件长度与 SHA-256。缺失或不匹配时构建会失败。详见[字体准备与打包](CONTRIBUTING.md#完整示例的字体与打包)。

## 验证与复现

```sh
./gradlew --offline :epubflux-engine:desktopTest
./gradlew --offline -p integration/consumer --include-build "$PWD" desktopTest
./gradlew --offline -p integration/consumer --include-build "$PWD" -PwithReader desktopTest
```

后两条命令分别验证纯引擎和含阅读组件的独立宿主。宿主测试会生成自己的 EPUB，无需外部样书。更多内容见[完整桌面测试和对照采集](CONTRIBUTING.md#回归与对照采集)、[样式测试书](docs/EPUB样式回归.md)和[公开接口检查](CONTRIBUTING.md#检查版本兼容性)。

## 许可

[Apache License 2.0](LICENSE) · [第三方声明与授权范围](THIRD_PARTY_NOTICES.md) · [Unicode 数据许可](epubflux-engine/src/commonMain/resources/licenses/Unicode-3.0.txt) · [英文断词数据许可](epubflux-engine/src/commonMain/resources/hyphenation/LICENSE.txt)
