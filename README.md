# EpubFlux

**EpubFlux 是一个跨平台 EPUB 排版与渲染引擎，帮助开发者更快地为阅读器加入 EPUB 支持。** 接入 [`epubflux-engine`](epubflux-engine)，传入 EPUB 文件和正文区域尺寸，就能得到可绘制的页面。引擎负责解析书籍、处理 CSS、分页和定位原文，你可以沿用自己的界面和翻页动画。

[Compose 阅读组件](epub-compose)和[示例阅读器](composeApp)是为适配不同 EPUB 而开发的配套工具，方便复现排版问题、验证交互。两者均为可选项。

引擎基于 Kotlin Multiplatform，使用 Compose UI 排版，支持 Android API 24+、桌面 JVM 17 和 iOS arm64 真机及模拟器。

[项目主页与复杂排版实拍](https://wangyyyqw.github.io/EpubFlux/) · [下载 SDK 0.2.0-rc.6](https://github.com/wangyyyqw/EpubFlux/releases/tag/0.2.0-rc.6) · [真机截图与 APK](#示例阅读器真机截图) · [运行引擎示例](#从源码试读) · [源码接入](#使用当前源码) · [API 使用指南](docs/API使用指南.md) · [文档索引](docs/README.md)

## 引擎能做什么

| 阅读器功能 | 引擎提供的能力 |
| --- | --- |
| 分页与连续滚动 | 处理图文混排、表格、竖排和书内字体。可读取[页面数据](docs/API使用指南.md#读取行框和页面数据)或接入[连续滚动](docs/API使用指南.md#自建连续滚动界面)。 |
| 自定义绘制与翻页 | 直接绘制整页，或按行框、图片和装饰自行绘制。通过[翻页预览](docs/API使用指南.md#宿主自行绘制翻页过程)取得目标页，手势结束时决定翻页或回弹。 |
| 目录、搜索与标注 | 按[目录或搜索结果](docs/API使用指南.md#目录搜索和文字样式)跳转，将点击坐标映射到原文，处理[书内链接和脚注](docs/API使用指南.md#处理书内链接和脚注)，为选区[绘制高亮](docs/API使用指南.md#从原文命中创建高亮)。 |
| 阅读进度 | 用 EPUB CFI 记录[原文位置](docs/API使用指南.md#保存和恢复完整阅读位置)。换字号或改变窗口大小后，按原文恢复阅读。 |

引擎主要面向可重排 EPUB。固定版支持单图等场景，复杂固定版仍有限制。音视频播放由应用处理。具体效果可对照[样式回归场景](docs/EPUB样式回归.md#场景索引)和[多看扩展兼容性](docs/多看扩展兼容性.md)。

## 示例阅读器真机截图

以下截图来自魅族 20（Android 16）。点击预览图可查看大图，也可以在[项目主页](https://wangyyyqw.github.io/EpubFlux/#gallery)浏览更多排版样张。

| 书架 | 章首插图 | 图文绕排 |
| :---: | :---: | :---: |
| [![三列封面书架，顶部可搜索书名或作者](site/images/preview/bookshelf.webp)](site/images/bookshelf.webp) | [![《长安的荔枝》第一章，荔枝插画与章节标题并排](docs/images/preview/reading.webp)](docs/images/reading.webp) | [![《看不见的城市》的通栏版画、浮动插图和绕排正文](site/images/preview/cities.webp)](site/images/cities.webp) |

| 多看头图 | 多看画廊 | 全页背景 |
| :---: | :---: | :---: |
| [![《重塑千禧年代》的菱形城市拼图和竖置书名](site/images/preview/skyline.webp)](site/images/skyline.webp) | [![《我，救世组织神秘领袖》人物图鉴中的插画、简介和图片切换控件](site/images/preview/portraits.webp)](site/images/portraits.webp) | [![《普罗之主》简介页的渐变背景、同心圆和旋转书名](site/images/preview/spirals.webp)](site/images/spirals.webp) |

| 行间注音 | 异色夹批 | 合并单元格 |
| :---: | :---: | :---: |
| [![《西游记》的朱红首字下沉和地支上方的拼音](site/images/preview/journey.webp)](site/images/journey.webp) | [![《红楼梦脂评汇校本》正文中穿插不同颜色和字号的夹批](site/images/preview/honglou.webp)](site/images/honglou.webp) | [![《EPub指南——从入门到放弃》的两级表头、省线表和三线表](site/images/preview/tables.webp)](site/images/tables.webp) |

[下载 Android 调试版 APK](https://github.com/wangyyyqw/EpubFlux/releases/download/0.2.0-rc.6/EpubFlux-reader-android-0.2.0-rc.6-debug.apk) · [SHA-256 校验文件](https://github.com/wangyyyqw/EpubFlux/releases/download/0.2.0-rc.6/EpubFlux-reader-android-0.2.0-rc.6-debug.apk.sha256)

Android 示例阅读器与 SDK 的版本均为 `0.2.0-rc.6`。书架按需加载封面，升级后无需重新导入已有书籍。APK 支持 Android API 24 及以上，截图中的书籍需自行导入。

## 从源码试读

准备 JDK 17 和 Android SDK 36，用 `ANDROID_HOME` 指定 SDK 路径。在仓库根目录用 Python 3 生成一本样式测试书，再运行引擎示例。无需准备示例阅读器的字体。

```sh
out="$(mktemp -d)"
python3 tools/build_style_epub.py --out "$out/样式回归.epub"
./gradlew --offline -p sdk/examples -PepubLibrary=epubflux-engine run \
    --args="\"$out/样式回归.epub\" \"$out/帧输出\""
```

[引擎示例](sdk/examples/engine/src/commonMain/kotlin/Read.kt)会在终端输出章节、正文和 CFI，并在 `$out/帧输出` 中保存当前页、翻页中间帧和下一页三张 PNG。试读自己的书时，可跳过生成步骤，直接运行下方命令。省略第二个参数时只输出文本。

```sh
./gradlew --offline -p sdk/examples -PepubLibrary=epubflux-engine run --args='"/绝对路径/书籍.epub"'
```

首次运行若缺少依赖缓存，去掉 `--offline` 重试。Windows 使用 `gradlew.bat`。

## 接入现有工程

可以使用 GitHub 预发布版随附的本地 Maven 仓库，也可以直接接入源码。以下示例使用 Kotlin 2.2.21 和 Compose Multiplatform 1.9.3。

<details>
<summary>使用 0.2.0-rc.6 SDK 中的 Maven 仓库</summary>

下载 [SDK 压缩包](https://github.com/wangyyyqw/EpubFlux/releases/download/0.2.0-rc.6/EpubFlux-0.2.0-rc.6.zip)和 [SHA-256 校验文件](https://github.com/wangyyyqw/EpubFlux/releases/download/0.2.0-rc.6/EpubFlux-0.2.0-rc.6.zip.sha256)，[校验并解压](docs/快速接入.md#先运行示例)到 `libs/EpubFlux-0.2.0-rc.6/`。从旧版升级请先核对[升级说明](docs/快速接入.md#从旧候选版升级)。

```kotlin
// settings.gradle.kts 的 dependencyResolutionManagement.repositories
exclusiveContent {
    forRepository { maven { url = uri("libs/EpubFlux-0.2.0-rc.6/repository") } }
    filter { includeGroup("dev.epubflux") }
}

// build.gradle.kts 的 commonMain.dependencies，二选一
implementation("dev.epubflux:epubflux-engine:0.2.0-rc.6")
// implementation("dev.epubflux:epub-compose:0.2.0-rc.6")
```

</details>

### 使用当前源码

将 EpubFlux 与应用工程放在同一父目录下，保留应用的 `google()` 和 `mavenCentral()`。Gradle 会用本地源码替换对应的依赖。

```kotlin
// settings.gradle.kts 顶层
includeBuild("../EpubFlux")

// build.gradle.kts 的 commonMain.dependencies
implementation("dev.epubflux:epubflux-engine:0.2.0-rc.6-SNAPSHOT")
// 如需直接嵌入阅读组件，用下一行替换上一行，组件已包含引擎依赖
// implementation("dev.epubflux:epub-compose:0.2.0-rc.6-SNAPSHOT")
```

桌面端还需提供 Skia 运行时，配置见[示例工程](sdk/examples/build.gradle.kts)。使用阅读组件时请启用 Compose Multiplatform 和 Kotlin Compose 编译插件。

### 打开一本书并分页

在平台端用 [`androidEpubFlux`、`desktopEpubFlux` 或 `iosEpubFlux`](docs/快速接入.md#创建引擎和选择文件) 创建并复用引擎。将本地文件路径传给共享代码，确保会话期间文件可读。下例以 360 × 480 CSS 像素的正文区域排版，读取当前页并尝试向后翻一页。

```kotlin
import dev.epubflux.engine.EpubFlux
import dev.epubflux.engine.EpubReadingRequest
import dev.epubflux.engine.read
import okio.Path

suspend fun readPages(engine: EpubFlux, file: Path, savedCfi: String? = null) {
    engine.read(EpubReadingRequest(file, savedCfi)) { book ->
        val page = book.layout(360, 480, fontSize = 18f)
        println(page.sourceText)
        if (book.turnPage(forward = true)) {
            println(book.currentPage?.sourceText)
        }
        println(book.currentCfi)
    }
}
```

实际阅读时，在界面可见期间保持 `read` 会话。用 `page.draw(drawScope)` 绘制页面，翻页后从 `book.currentPage` 取得新页。通过 `onCfiChanged` 按书保存位置，下次打开时传入 `savedCfi`。会话结束后页面资源随之释放。默认允许加载远程图片，离线阅读可[关闭远程加载](docs/API使用指南.md#控制图片来源远程加载和缓存)。

## 适配与验证

- [阅读组件](sdk/examples/compose-reader/src/commonMain/kotlin/Reader.kt)封装了翻页、连续滚动和脚注交互。运行 `./gradlew --offline -p sdk/examples run --args='"/绝对路径/书籍.epub"'` 可直接查看排版效果。
- [示例阅读器](composeApp)提供文件导入、书架、偏好、书签和进度存储，方便在不同平台复现问题。新版使用独立的空书库，不自动迁移旧数据。参见[书库路径、字体准备与运行方式](CONTRIBUTING.md#示例阅读器的字体与打包)。
- [独立宿主测试](integration/consumer)会自行生成 EPUB。运行 `./gradlew --offline -p integration/consumer --include-build "$PWD" desktopTest` 验证引擎接入，追加 `-PwithReader` 可一起验证阅读组件。

[贡献指南](CONTRIBUTING.md) · [版本记录](CHANGELOG.md) · [Apache License 2.0](LICENSE) · [第三方声明](THIRD_PARTY_NOTICES.md) · [Unicode 数据许可](epubflux-engine/src/commonMain/resources/licenses/Unicode-3.0.txt) · [英文断词数据许可](epubflux-engine/src/commonMain/resources/hyphenation/LICENSE.txt)
