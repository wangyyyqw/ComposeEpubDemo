# Compose EPUB

Kotlin Multiplatform EPUB 阅读引擎。应用可以自行管理页面、目录、书签和阅读进度，也可以直接嵌入 Compose 阅读区域。仓库中的阅读器演示了如何把这些能力接入完整应用。

| 模块 | 用途 |
| --- | --- |
| [epub-engine](epub-engine) | 解析 EPUB、处理 CSS 和字体、分页、绘制页面、搜索、命中测试、导航与原文位置恢复。排版后端使用 Compose UI。 |
| [epub-compose](epub-compose) | 可选阅读组件。提供分页、连续滚动、翻页动画和脚注交互，传递依赖引擎。 |
| [composeApp](composeApp) | 示例宿主。管理文件导入、书架、偏好、菜单、书签和进度存储。 |

当前提供本地 Maven 快照 `0.1.0-SNAPSHOT`，支持桌面 JVM、Android、iOS arm64 和 iOS 模拟器 arm64。iOS 通过 Kotlin Multiplatform 使用。尚未向公共 Maven 仓库发布。仓库根目录尚无项目级开源许可证，使用或分发前请先确认授权范围。

[引擎能力与公共 API 审计](docs/引擎能力与公共API审计.md) 列出各项能力的入口、验证范围和兼容性限制。

## 接入已有工程

使用 JDK 17。在配置好 Android SDK 36 和 Xcode 的 macOS 上，从仓库根目录执行以下命令。两个库都不需要设置 `EPUB_READER_FONTS_DIR`。首次构建缺少缓存时，移除 `--offline` 重试。

```sh
./gradlew --offline :epub-engine:publishToMavenLocal :epub-compose:publishToMavenLocal
```

在宿主的 `settings.gradle.kts` 中配置仓库。

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenLocal { content { includeGroup("dev.composeepub") } }
        google()
        mavenCentral()
    }
}
```

宿主的 `build.gradle.kts` 只需选择一个入口。示例使用 Kotlin 2.2.21、Compose Multiplatform 1.9.3，Android 最低 API 24，桌面 JVM 目标为 17。

```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("dev.composeepub:epub-compose:0.1.0-SNAPSHOT")
            // 自建界面时，将上一行替换为以下依赖
            // implementation("dev.composeepub:epub-engine:0.1.0-SNAPSHOT")
        }
    }
}
```

桌面宿主需要为当前系统提供 Skia 运行时，Compose Desktop 项目可在桌面源集中使用 `implementation(compose.desktop.currentOs)`。宿主负责把本地文件交给引擎，并选择专用图片缓存目录。对于系统选择器返回的 URI 或临时授权文件，应先取得会话期间可读的本地文件。默认允许加载远程图片。离线应用可在开书前用 `withImages` 禁用，详见下方的图片来源配置。

| 平台源集 | 创建引擎的方式，函数均在 `dev.composeepub.engine` |
| --- | --- |
| `desktopMain` | `desktopEpubEngine(imageCache)` |
| `androidMain` | `androidEpubEngine(context)`，也可以传入第二个参数指定缓存目录 |
| `iosMain` | `iosEpubEngine(imageCache)` |

文件与目录均使用 Okio 的 `Path`。默认采用平台和书内字体。请在应用初始化或 Compose 的 `remember` 中创建引擎，避免随重组反复开书。

### 新接入推荐入口

自建界面和 Compose 组件共用 `EpubReadingRequest`，宿主按书籍保存原文 CFI 字符串即可。以下入口的 Kotlin 公开签名只使用库主包和通用平台类型。已有项目仍可继续使用 `withBook`、`rememberEpubSession` 和会话版 `EpubReader`。

#### 自建分页界面

```kotlin
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.read
import okio.Path

suspend fun readPage(engine: EpubEngine, file: Path, saved: String?, save: (String) -> Unit) =
    engine.read(EpubReadingRequest(file, saved), onCfiChanged = save) { book ->
        val page = book.layout(360, 480, fontSize = 18f)
        println(book.chapterTitle)
        println(page.sourceText)
        if (book.turnPage(forward = true)) println(book.currentPage?.sourceText)
        book.currentCfi
    }
```

实际界面应在页面可见期间保持 `read` 作用域存活。用 `page.draw(drawScope)` 绘制，用正文区坐标调用 `page.cfiAt(point)` 或 `page.openLinkAt(point)`。观察 `book.footnote` 并通过 `book.dismissFootnote()` 关闭。导航用 `goToChapter(index)` 或 `goToCfi(cfi)`，二者返回已就绪的页面。翻页后读取 `book.currentPage`。只保存原文位置，避免持有已关闭的会话或页面。

#### 直接嵌入 Compose

```kotlin
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubReader
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubReadingRequest
import okio.Path

@Composable
fun ReaderScreen(
    engine: EpubEngine,
    file: Path,
    saved: String?,
    save: (String) -> Unit,
    showError: @Composable (Throwable) -> Unit,
) {
    EpubReader(engine, EpubReadingRequest(file, saved), onCfiChanged = save, showError = showError)
}
```

初始位置仅在开书时读取。需要绑定自己的目录或搜索面板时，使用下面的组件状态入口。已使用 `withBook` 或 `rememberEpubSession` 的项目可以通过原会话的 `session.reading` 获得同一套接口，无需重新开书。

#### 目录、搜索和文字样式

书架阶段可以读取 `readEpubMetadata(file).contents`，阅读时使用 `book.contents`。其中 `source` 区分 Nav、NCX 和按阅读顺序生成的目录，`chapters` 按原书顺序排列，`entries` 与 `children` 保留目录层级。纯分组的 `chapterIndex` 为空，点击时可展开子项。`activeContentsPath` 是当前目录项的层级下标。

```kotlin
import dev.composeepub.engine.EpubContentsEntry
import dev.composeepub.engine.EpubMatch
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubTextStyle

suspend fun applyStyle(book: EpubReadingSession, width: Int, height: Int) =
    book.layoutWithStyle(width, height, EpubTextStyle(
        fontSize = 18f,
        lineHeightMultiplier = 1.7f,
        paragraphSpacing = 8f,
        defaultFontFamilies = listOf("serif"),
        justifyUnspecifiedProse = true,
    ))

suspend fun selectEntry(book: EpubReadingSession, entry: EpubContentsEntry) =
    book.goToContents(entry)

suspend fun searchBook(book: EpubReadingSession, query: String, display: (List<EpubMatch>) -> Unit) =
    book.search.scan(query) { update -> display(update.results) }

suspend fun selectMatch(book: EpubReadingSession, match: EpubMatch) =
    book.search.goTo(match)
```

字号、段距和正文尺寸均以 CSS 像素计。样式变化时重新调用 `layoutWithStyle` 保留原文位置。扫描会逐章回调累计结果，界面可用 `scanned`、`total` 显示进度。只需最终列表时调用 `book.search.scan(query)`。请在用户选择后再定位，隐藏内容、其他会话的命中或失效结果返回空值。分页高亮矩形通过 `book.search.highlightRects` 读取，宿主可用 `clearHighlight()` 清除。切换查询时取消上一次扫描。

#### 读取行框和页面数据

分页取 `page.data`，连续滚动取 `slice.data`。两者都返回 `EpubPageData`，几何相对本页或切片左上角，单位为 CSS 像素。以下示例按命中位置找到对应的行框，表格续页也能使用。

```kotlin
import androidx.compose.ui.geometry.Offset
import dev.composeepub.engine.EpubLine
import dev.composeepub.engine.EpubPageData

fun linesAt(data: EpubPageData, point: Offset): List<EpubLine> =
    (data.lines + data.tableLines).filter { it.rect.contains(point) }
```

- `lines` 提供正文行或竖排列，`tableLines` 包含格内文字、续格与重复表头。行框可用于辅助显示。需要精确选字时用页面或切片的 `hitTest` 和 `boundsForRange`。
- `line.text` 是显示片段。`firstOffset` 和 `endOffset` 属于章内原文，`layoutStart` 和 `layoutEnd` 属于该行的 `textLayout`，均为 UTF-16 半开区间。用 `sourceRuns` 中的 `sourceOffset` 换算测量边界，折叠空格的其他来源在 `aliases` 中。图片、换行与行内盒在 `sourceMarkers` 中。
- `verticalGlyphs` 和 `verticalRubies` 保留竖排字形与注音。横排注音见 `data.rubies`。表格单元格、图片、行内盒、背景与边框分别见 `tableCells`、`images`、`inlineBoxes`、`backgrounds` 和 `borders`。`textSlices` 是实际绘制带，已包含表格文字，切勿重复绘制。
- 这些列表按需生成，供检查排版及绘制叠层。组内绘制顺序无法单独还原全部 CSS 裁剪和合成效果。整页绘制使用下方的配色入口。会话关闭后不要继续持有排版对象、字体引用或引擎管理的位图。

#### 按正式阅读的配色绘制整纸

```kotlin
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.composeepub.engine.EpubPageData
import dev.composeepub.engine.EpubPagePaint
import dev.composeepub.engine.EpubPalette

fun prepareNightPage(data: EpubPageData): EpubPagePaint =
    data.preparePaint(EpubPalette(background = Color.Black, text = Color.White))

fun DrawScope.drawNightPage(paint: EpubPagePaint, marks: List<Rect>) {
    paint.draw(this, inset = Offset(16f * density, 24f * density), highlights = marks)
}
```

在页面或配色改变时准备一次，绘制时复用结果。整纸接口会铺纸色、绘制作者背景、正文和高亮，整页图片按纸面边界处理。`inset` 为正文原点相对画布左上角的物理像素偏移，正文及高亮由绘制器按画布密度缩放。自建透明预览仍可调用原来的 `page.draw(scope)` 或 `slice.draw(scope)`。

#### 注册宿主字体

```kotlin
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubFont
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubTextStyle

fun configureFonts(
    base: EpubEngine,
    regular: () -> ByteArray?,
    bold: () -> ByteArray?,
): EpubEngine = base.withFonts(listOf(
    EpubFont("Host Serif", readBytes = regular),
    EpubFont("Host Serif", weight = 700, readBytes = bold),
))

suspend fun layoutWithHostFont(book: EpubReadingSession) =
    book.layoutWithStyle(360, 480, EpubTextStyle(defaultFontFamilies = listOf("Host Serif", "serif")))
```

使用返回的引擎打开新会话。注册表替换此前的宿主字体集，原引擎及已打开的书不变。调用 `withFonts(emptyList())` 可清除宿主字体。自建界面可通过 `layoutWithStyle` 切换默认字族。使用现成组件时可将自带字体注册为默认族 `serif`。书内显式字体声明仍参与匹配。

同一字族允许多种字重和斜体，字重范围 1～1000，名称忽略大小写。同族、同字重、同样式只能注册一次。回调按需在排版线程执行，返回宿主有权使用的 TTF 或 OTF 字节，不可用时返回 `null`。回调应支持多会话并发读取，确保同一引擎内内容稳定，返回后不修改字节。文件内容变化时重新配置引擎。读入的资源摘要参与滚动恢复的布局指纹。`baseFontFamilies` 只反映 CSS 声明，实际字形可能来自回退字体。

#### 控制图片来源、远程加载和缓存

使用 `engine.withImages(options)` 返回的新引擎打开书籍。配置同时用于自建界面和 Compose 阅读组件。再次调用会替换整套图片选项，`withFonts` 与 `withImages` 可以按任意顺序组合。原引擎和已经打开的书保持原配置。

```kotlin
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubImageOptions
import dev.composeepub.engine.EpubImageSources
import dev.composeepub.engine.EpubRemoteMode

fun offlineEngine(base: EpubEngine) = base.withImages(
    EpubImageOptions(sources = EpubImageSources(remote = EpubRemoteMode.Disabled))
)
```

| 远程策略 | 读取磁盘缓存 | 缓存未命中时 |
| --- | --- | --- |
| `Disabled` | 否 | 保留缺图状态 |
| `CacheOnly` | 是 | 保留缺图状态，不请求、不写盘 |
| `Online`（默认） | 是 | 调用宿主加载器，未配置时使用平台传输 |

`allowArchive` 控制阅读时的包内图片和脚注图片，`allowInline` 控制 data URI 图片，默认均允许。图片来源设置不改变书架封面提取、字体读取或普通外链的处理方式。

```kotlin
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubImageCache
import dev.composeepub.engine.EpubImageLimits
import dev.composeepub.engine.EpubImageOptions
import dev.composeepub.engine.EpubImageSources
import dev.composeepub.engine.EpubRemoteImageRequest
import okio.Path

fun imageEngine(
    base: EpubEngine,
    directory: Path,
    fetch: suspend (EpubRemoteImageRequest) -> ByteArray?,
): EpubEngine = base.withImages(EpubImageOptions(
    cache = EpubImageCache(directory, maxBytes = 64L * 1024 * 1024, maxEntries = 100),
    limits = EpubImageLimits(maxImageBytes = 8 * 1024 * 1024, timeoutMillis = 5_000, maxRedirects = 2),
    sources = EpubImageSources(loadRemote = fetch),
))
```

- 远程原图按去除片段的 URL 缓存，保留查询参数。默认沿用平台工厂目录，容量 128 MiB、256 条，成功解码后落盘并按修改时间淘汰。请使用专用目录。任一缓存上限设为零会跳过读写，已有文件保留。
- 缓存命中时不调用 `fetch`。不同账号或不同授权范围应使用独立目录。需要每次请求前自行判断 URL 时，关闭磁盘缓存。自定义加载器收到 `request.url` 和 `request.limits`，需自行限制重定向及流式读取量。返回空值、抛出普通异常或超时后不会改走平台传输。请传播协程取消，避免阻塞式加载。
- 默认单张原图上限 20 MiB、超时 15 秒、最多 5 次重定向。默认传输在读取期间执行限制。自定义加载器返回后，引擎在解码前检查非空和字节上限。

#### 自定义解码和采样

仅修改缓存或联网策略时保留 `decoder = null`，继续使用各平台原来的实现。提供 `EpubImageDecoder` 后，宿主负责整套解码。回调可能并发执行，请勿修改或长期保留输入字节。

```kotlin
import androidx.compose.ui.graphics.ImageBitmap
import dev.composeepub.engine.EpubImageDecoder

fun sampledImages(
    decodeOriginal: (ByteArray) -> ImageBitmap?,
    decodeAtWidth: (ByteArray, Int) -> ImageBitmap?,
) = EpubImageDecoder(
    decode = decodeOriginal,
    sample = decodeAtWidth,
    sampleFullPage = decodeAtWidth,
)
```

传入 `base.withImages(EpubImageOptions(decoder = sampledImages(decode, sample)))`。普通可采样正文图按显示框宽度乘设备倍率向上取整，目标不超过原图宽度。同批同源使用最大目标宽度。整页图按视口像素宽度请求，`sampleFullPage` 返回空值时尝试原图。无法可靠取得几何或不支持按框采样的页面沿用完整解码。

```kotlin
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.engine.EpubImageDecodePlan
import dev.composeepub.engine.EpubImageDecoder

fun plannedImages(
    decodeOriginal: (ByteArray) -> ImageBitmap?,
    probe: (ByteArray) -> IntSize?,
    decodeSized: (ByteArray, IntSize) -> ImageBitmap?,
) = EpubImageDecoder(
    decode = decodeOriginal,
    plan = { bytes, width ->
        probe(bytes)?.let { EpubImageDecodePlan.forTarget(it, width, decodeSized) }
    },
)
```

`probe` 只读图片尺寸，不分配像素。目标宽度为空时按原尺寸计算。`forTarget` 复用引擎取整与 RGBA 峰值估算，`decodeSized` 必须返回指定尺寸。受管路径优先使用计划，尺寸不符、计划无效或超预算时放弃该次解码。

`maxEncodedImageBytes` 默认 64 MiB，受管包内图与内嵌图分别计量。`maxEstimatedPixelBytes` 默认 64 MiB，仅约束受管计划解码的估算峰值。远程图、整页图和未规划的直接解码仍需宿主控制像素分配。这些数值不能用作进程内存上限。

#### 自建连续滚动界面

```kotlin
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubScrollSlice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

fun CoroutineScope.showContinuous(
    book: EpubReadingSession,
    display: (List<EpubScrollSlice>) -> Unit,
) = launch {
    book.scrolling.enabled = true
    book.scrolling.updates.collect { slices -> display(slices) }
}
```

在 `read` 的界面协程作用域内启动收集。首屏交付时长章可能仍在分页，持续更新列表并用章节和页下标共同标识切片。一次性读取可用 `book.scrolling.slices`。退出滚动界面时取消收集任务并设置 `enabled = false`。

- 用切片的 `extent` 设置高度，调用 `draw(scope)` 绘制。切片内的 `cfiAt(point)`、`openLinkAt(point)` 接收相对切片的 CSS 像素坐标。接近边缘时可用 `prepareChapter(index)` 预取邻章。
- 若 `book.scrolling.pendingRestore` 非空，按它的 `chapterIndex`、`pageIndex` 和 `offset` 定位。滚动完成后用 `restore.acknowledge(firstVisible, actualOffset)` 确认实际视口，避免列表边界钳制改变锚点。失败时重新读取最新切片和回位目标。
- 仅在用户主动滚动时调用 `firstVisible.stagePosition(offset)`，停止时调用 `book.scrolling.flush()`。离开 `read` 时会提交未通知的最后一次位置。需要保存页号和滚动偏移时使用下方的 `readWithLocation`。

#### 保存和恢复完整阅读位置

按书保存 `EpubLocation`。它包含原文 `cfi` 和可选的 `pageHint`。旧记录只有字符串时可用 `EpubLocation(cfi)`。原先使用 `EpubPosition` 的宿主可按同名字段读取已有记录，保留原来的存储格式。

```kotlin
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubResumeRequest
import dev.composeepub.engine.readWithLocation

suspend fun resumeBook(
    engine: EpubEngine,
    request: EpubResumeRequest,
    save: (EpubLocation) -> Unit,
    display: suspend (EpubReadingSession) -> Unit,
) = engine.readWithLocation(request, save) { book ->
    book.scrolling.enabled = true
    book.layout(360, 480)
    display(book)
}
```

- 用 `EpubResumeRequest(file, saved, contentRevision)` 打开。版本由宿主从当前文件确定，例如文件摘要。版本缺失或不匹配时按 CFI 恢复。页号从零开始，只有目标页包含该 CFI 时才使用提示。
- 连续阅读在首次排版前启用滚动。同版同布局时可恢复切片内的 `scrollOffset`，单位为 CSS 像素。请原样保存 `layoutFingerprint`。长章分页完成前指纹可能为空，后续回调会补齐。指纹缺失或因字号、窗口等变化而不符时，按原文重新定位。
- `book.currentLocation`、`book.pageIndex` 和 `book.readingProgress` 分别提供位置、章内页号和全书进度（0 到 1）。尚未就绪时可为空。以保存回调为准，退出阅读作用域前会提交最后一次暂存的滚动位置。

#### 从原文命中创建高亮

```kotlin
import androidx.compose.ui.geometry.Offset
import dev.composeepub.engine.EpubPageView
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubSourceRange

fun selectUntil(
    book: EpubReadingSession,
    page: EpubPageView,
    start: Offset,
    endExclusive: Offset,
): EpubSourceRange? {
    val from = page.hitTest(start)?.cfi ?: return null
    val until = page.hitTest(endExclusive)?.cfi ?: return null
    return book.sourceRange(from, until)
}
```

用 `page.boundsForRange(range)` 获取高亮矩形。区间包含起点，终点应取首个未选中的位置。可以跨页，跨章需分段。空区间、反向或无效端点返回 `null`。按书保存 `range.cfi`，重新打开时先定位并排版目标章，再用 `book.resolveRange(cfi)` 恢复。只对当前页或有效切片取框，重排后重新获取。

滚动切片同样提供 `hitTest` 和 `boundsForRange`。处理邻章时将 `slice.chapterIndex` 传给 `sourceRange` 或 `resolveRange`。矩形与命中均相对正文页或切片左上角，以 CSS 像素计。`hit.offset` 是章内排版原文的 UTF-16 偏移，可用于同次排版的 `boundsForRange(start, end)`。`hit.nodeOffset` 是 DOM 节点内的 UTF-16 偏移，图片等元素没有此值。

#### 在 Compose 组件中控制目录、搜索和滚动

```kotlin
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubReader
import dev.composeepub.compose.EpubReaderOptions
import dev.composeepub.compose.rememberEpubReaderState
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubReadingSession

@Composable
fun ControlledReader(
    engine: EpubEngine,
    request: EpubReadingRequest,
    save: (String) -> Unit,
    openMenu: (EpubReadingSession) -> Unit,
    showError: @Composable (Throwable) -> Unit,
) {
    val result = rememberEpubReaderState(engine, request, save) ?: return
    val state = result.getOrNull()
    if (state == null) showError(checkNotNull(result.exceptionOrNull()))
    else EpubReader(state,
        options = EpubReaderOptions(fontSize = 18f, continuousScroll = true),
        onOpenMenu = { openMenu(state.book) },
    )
}
```

`state.book` 与组件共用会话，宿主用它访问目录和搜索。组件负责测量、排版和滚动位置，修改 `EpubReaderOptions` 即可切换模式和样式，不要同时手动排版或上报视口。组件沿用字号 12～32、行高倍率 1.2～3、段距 0～40 的范围。自建界面可以使用 `EpubTextStyle` 另外指定字体和对齐方式。

#### 用宿主按键或手势控制翻页

```kotlin
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubPageTurnController
import dev.composeepub.compose.EpubPageTurnMode
import dev.composeepub.compose.EpubReader
import dev.composeepub.compose.rememberEpubPageTurn
import dev.composeepub.compose.rememberEpubReaderStateWithLocation
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubResumeRequest

@Composable
fun ReaderWithControls(
    engine: EpubEngine,
    request: EpubResumeRequest,
    save: (EpubLocation) -> Unit,
    controls: @Composable (EpubPageTurnController) -> Unit,
    showError: @Composable (Throwable) -> Unit,
) {
    val result = rememberEpubReaderStateWithLocation(engine, request, save) ?: return
    val state = result.getOrNull()
    if (state == null) {
        showError(checkNotNull(result.exceptionOrNull()))
        return
    }
    val turn = rememberEpubPageTurn(state, EpubPageTurnMode.SlideHorizontal)
    EpubReader(turn)
    controls(turn)
}
```

将按钮或键盘事件绑定到 `turn.previous()` 和 `turn.next()`。返回值表示组件是否接收输入，最终页号以会话为准。控制器与正文手势共享动画和队列。仅使用 CFI 时也可将 `rememberEpubReaderState` 返回的状态传给 `rememberEpubPageTurn`。

自定义拖动依次调用 `startDrag`、`dragBy`、`endDrag`。位移增量除以组件宽度，向左为负。传 `endDrag(false)` 回弹，`reset()` 立即取消动画与队列。可读取 `offset`、`waiting`、`error` 和实际生效的 `mode`。每个控制器只绑定一个阅读组件。组件禁用、进入连续滚动或离开组合后不接收翻页输入。

### 只读取书架信息

在创建引擎之前即可调用。函数会在后台解析归档并自动关闭，返回值可以独立保存。

```kotlin
import dev.composeepub.engine.EpubMetadata
import dev.composeepub.engine.readEpubMetadata
import okio.Path

suspend fun inspect(file: Path): EpubMetadata =
    readEpubMetadata(file, includeCover = true)
```

批量扫描时可以省略 `includeCover`，避免为每本书保留封面原始字节。`coverBytes` 在未请求、无封面、不可读或超限时为 `null`。宿主负责按需解码。已开书时直接读取 `session.metadata`，它包含书名、作者、语言、章节、目录、封面路径和资源统计，不加载封面字节。

### 使用完整会话嵌入阅读组件

以下函数可以放在宿主的 `commonMain` 中。菜单和进度由宿主接收，用户切换文件或离开组合时自动关闭会话。

```kotlin
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubReader
import dev.composeepub.compose.rememberEpubSession
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubPosition
import okio.Path

@Composable
fun BookScreen(
    engine: EpubEngine,
    file: Path,
    progress: EpubPosition?,
    save: (EpubPosition) -> Unit,
    showError: @Composable (Throwable) -> Unit,
) {
    val result = rememberEpubSession(engine, file, progress, onPositionChanged = save)
        ?: return // 这里可以显示宿主的加载界面
    val session = result.getOrNull()
    if (session != null) EpubReader(session)
    else showError(checkNotNull(result.exceptionOrNull()))
}
```

`EpubReader` 接受 `modifier`、`preferences`、翻页控制器、交互开关及 `onOpenMenu` 回调。宿主可以用 `session.toc` 获取目录，调用 `jumpToTocEntry` 导航。Android 音量键翻页需要宿主实现可选的 `ReaderVolumeKeyHost`，可参考 [MainActivity](composeApp/src/androidMain/kotlin/dev/composeepub/demo/MainActivity.kt)。

### 使用完整会话自行显示页面

```kotlin
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubReaderStyle
import okio.Path

suspend fun readNext(engine: EpubEngine, file: Path, saved: EpubPosition?): EpubPosition? =
    engine.withBook(file, initialPosition = saved) { session ->
        val page = session.layout(width = 360, height = 480, style = EpubReaderStyle(fontSize = 18f))
        println("本页有 ${page.lines.size} 行正文")
        if (session.turnPage(forward = true)) println(session.currentChapterPageNumber)
        session.currentPosition
    }
```

- `layout` 接收扣除边距后的 CSS 像素尺寸并等待当前页。改变尺寸或样式后再次调用时，按原文锚点重排。可使用 `currentPage` 读取当前页，或在 Compose 的 `DrawScope` 中调用 `dev.composeepub.engine` 包的 `drawEpubPage(page)`。使用相同的正文区坐标调用 `session.hitTestCurrentPage(offset)`，需先逆转宿主设置的缩放和平移。
- `turnPage` 按前后顺序调用，到达边界时返回 `false`。调用 `jumpToChapter`、`jumpToTocEntry` 或 `jumpToCfi` 后，用 `awaitPage()` 等待结果。严格跳转失败会抛出 `IllegalStateException`，保留已提交的页面和位置。下一次翻页或重排可直接继续。导航被替换时请向上传递协程取消。详情见[会话接口](epub-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt)。
- 在同一界面线程使用会话。保持 `withBook` 作用域存活，退出或取消时会停止分页并释放字体、图片和归档。宿主可保存 `EpubPosition.cfi`，或以 `EpubPosition(cfi)` 恢复。只有传入匹配的 `contentRevision` 时才使用已保存的页码提示。
- 需要直接读取章节或资源时，可直接使用 [EpubBook.open](epub-engine/src/commonMain/kotlin/dev/composeepub/demo/epub/EpubBook.kt)，在后台线程执行并用 `finally` 关闭。部分底层类型沿用原有 `dev.composeepub.demo.*` 包名，它们已经随库分发。

### 处理书内链接和脚注

使用 `EpubReader` 时组件已经处理这些手势。自建界面在点击时传入绘制过的页面和正文区 CSS 像素坐标。每个点击使用独立的界面协程，以便新点击取消旧请求。

```kotlin
import androidx.compose.ui.geometry.Offset
import dev.composeepub.engine.EpubFootnotePopup
import dev.composeepub.engine.EpubLinkResult
import dev.composeepub.engine.EpubPage
import dev.composeepub.engine.EpubSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

fun CoroutineScope.observeNotes(session: EpubSession, display: (EpubFootnotePopup?) -> Unit) =
    launch { session.links.footnote.collect { display(it) } }

suspend fun onPageTap(session: EpubSession, page: EpubPage, point: Offset): Boolean =
    when (session.links.openAt(point, page)) {
        EpubLinkResult.Unhandled -> false
        EpubLinkResult.Navigated, EpubLinkResult.Footnote, EpubLinkResult.Unavailable -> true
    }

fun onNoteClosed(session: EpubSession) = session.links.dismissFootnote()
```

- 在 `withBook` 的接收作用域中调用一次 `observeNotes`，或在自建 Compose 界面中收集 `session.links.footnote`。空值表示关闭。非空时用 `label`、`isEndnote`、`styledText` 或纯文本 `text` 展示。图片按原书顺序保留位置，先显示文字，后续快照逐张更新。图片的 `loading` 为假且 `bitmap` 为空表示该图不可用。
- 普通正文、外链及无法解析到书内文档的点击返回 `Unhandled`，宿主可继续判断菜单或翻页手势。引擎不会自动打开外链。`Navigated` 表示已交付目标页，重新读取 `session.currentPage`。沿用目录导航规则，可读章节缺少指定锚点时回到章首。目标章节加载失败沿用 `awaitPage` 的异常语义。
- `Footnote` 表示已打开脚注或尾注，不移动原位置。`Unavailable` 表示页面已失效、正在导航或注释无法显示，应忽略此次点击。连续滚动使用 `session.setReadingLayoutMode(EpubLayoutMode.ContinuousScroll)`，绘制 `session.scrollPages` 中的 `slice.segment.content`，点击时调用 `session.links.openAt(point, slice)`，坐标相对该切片。
- 点击关闭按钮时调用 `dismissFootnote()`，可重复调用。新点击、换页、重排、导航、退出或取消会话都会撤销旧脚注并归还资源。不要跨弹窗缓存样式文字或位图。被替换的脚注准备任务会收到协程取消。已打开的弹窗由会话管理，点击协程返回后仍可显示。

### 使用完整会话搜索全文并定位

在已经排版的会话中调用。搜索逐章提供累计结果，宿主可以用新快照替换上一批。下例使用第一个结果，实际应用可将定位部分放在用户选择结果时执行。

```kotlin
import dev.composeepub.engine.EpubPage
import dev.composeepub.engine.EpubSearch
import dev.composeepub.engine.EpubSearchHit
import dev.composeepub.engine.EpubSession
import dev.composeepub.engine.jumpToCfi

suspend fun findFirst(session: EpubSession, query: String): EpubPage? {
    var first: EpubSearchHit? = null
    EpubSearch(session).scan(query) { first = it.results.firstOrNull() }
    val hit = first ?: return null
    val cfi = session.resolveSearchHit(hit) ?: return null
    session.jumpToCfi(cfi)
    return session.awaitPage()
}
```

搜索偏移仅用于排序和展示。定位前需重新验证命中的原文来源，隐藏或无法映射的命中可能返回 `null`。发起新搜索、翻页或关闭阅读页时，宿主应取消仍在等待的旧搜索与定位任务。

### 验证第三方接入

[integration/consumer](integration/consumer) 是独立 Gradle 工程，只通过 Maven 坐标消费发布包。完成本地发布后可运行以下命令。测试会自行生成两章 EPUB，无需另备样书。

```sh
./gradlew --offline -p integration/consumer desktopTest
./gradlew --offline -p integration/consumer -PwithReader desktopTest
```

第一条验证图片解码、采样与预算、离线及缓存策略、取消加载、行框与来源、竖排列、表格与图片、配色绘制、宿主字体回退、完整位置互通、跨页高亮、目录、搜索、重排、滚动、书内链接、图文脚注及会话释放。第二条还验证组件换书、正文绘制、翻页模式切换、按钮与拖动、切换滚动和退出释放。

### 检查版本兼容性

在已配置 Android SDK 与 Xcode 的 macOS 上运行 `./gradlew --offline checkPublicApi`。首次缺少 Kotlin 校验工具时去掉 `--offline`。检查覆盖两个库的桌面、Android 和 iOS 签名，只读取已审核的版本基线。普通模块 `check` 也会执行对应校验。源码示例和类型别名另用上面的独立工程验证。

提交公开接口变更前，按[兼容性检查与基线更新说明](docs/引擎能力与公共API审计.md#版本兼容性检查)审核签名差异。发布到 Maven 本地仓库后请确认宿主解析到当前候选版本，避免同名快照干扰结果。

## 运行阅读器 Demo

示例应用支持书架导入、左右拖动和点击翻页。桌面端支持方向键、Page Up、Page Down 和 Esc。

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

### Android 与 macOS 示例应用的离线字体输入

构建 Android 和 macOS 示例应用时需要预先准备 `MoyuSerif-Regular.otf`、`MoyuSerif-Bold.otf` 和原始 `LICENSE.txt`。固定来源为 Spectacular 提交 `9da4dc26870cc849df83b3e770aa829e7a96ba65` 的 `apps/reader_mobile/assets/fonts/`，三个文件的字节数和 SHA-256 以 `composeApp/reader-fonts.tsv` 为准；不要使用当前工作树或其他同名字体替代。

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
