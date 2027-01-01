# 引擎能力与公共 API 审计

2026-12-13，针对 `0.1.0-SNAPSHOT`。审计以外部 Kotlin 工程能否单独消费 Maven 产物为准。构建见 [README](../README.md)，完整示例见 [API 使用指南](API使用指南.md)。推荐优先使用 `dev.composeepub.engine`，需要现成交互时再使用 `dev.composeepub.compose`。

## 接入结论

- **自建界面已可用。** 桌面独立工程仅应用 Kotlin Multiplatform 插件，在编译期只声明引擎和测试库，运行时提供本机 Skia 支持。已实际读取书籍、生成页面、绘制到位图并从文字命中取得 CFI。排版、绘制仍使用 Compose UI，宿主需要提供运行时。
- **可选组件已可用。** 仅声明 `epub-compose` 即可取得引擎。组件处理视图与手势。文件授权、书架、内容版本、书签及持久化由宿主管理。
- **本次审计基于开发快照。** 分页、目录、搜索、样式、滚动、完整位置、原文区间、翻页控制器、行框、绘制数据、宿主字体和图片加载配置都有主包实际类型，完整会话的部分签名仍通过 Kotlin 类型别名引用历史包。首版接入包的[授权范围](../THIRD_PARTY_NOTICES.md)另列，尚未发布公共 Maven 版本。

## 能力与边界

| 宿主任务 | 入口 | 确认结果与限制 |
| --- | --- | --- |
| 自建分页界面 | [EpubFlux.read](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubReading.kt)、`EpubReadingRequest`、`EpubReadingSession`、`EpubPageView` | 新接入推荐。分页、原文定位、自绘、命中及图文脚注均可使用主包实际类型。默认回调只报告 CFI，完整位置使用 `readWithLocation`。 |
| 嵌入阅读区域 | [EpubReader(engine, request)](../epub-compose/src/commonMain/kotlin/dev/composeepub/compose/EpubReading.kt) | 从本地文件打开，宿主接收 CFI 与开书错误，组件沿用原会话生命周期。 |
| 书架扫描 | [readEpubMetadata](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubMetadata.kt)、`session.metadata` | 不必为书架建立阅读会话。已验证有无封面、原始字节、作者、语言、两章顺序、Nav 与 Spine 回退。NCX 另由冻结矩阵覆盖。 |
| 会话与资源 | [EpubFlux.withBook](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubFlux.kt) | 在同一界面线程使用，退出作用域会取消子任务并关闭书籍、字体和图片资源。不要缓存活动会话或在作用域外继续绘制旧页。 |
| 字体、样式、分页 | [EpubTextStyle](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubTextStyle.kt)、`layoutWithStyle`、`currentPage`、`turnPage` | CSS 像素为单位，正文尺寸必须为正，最小视口为 80 × 120。重排保留原文锚点。翻页需顺序调用，边界返回 false。 |
| 图片解码与采样 | [EpubImageOptions](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubImages.kt)、`engine.withImages`、`EpubImageDecoder` | 平台解码可整套替换。普通正文按显示框采样，整页图按视口宽度请求。可靠几何的受管解码优先使用 `EpubImageDecodePlan`。 |
| 图片缓存和预算 | `EpubImageCache`、`EpubImageLimits` | 远程原图按 URL 缓存。零容量或零条目跳过读写。单张限额覆盖正文和脚注，原字节与像素预算各有适用范围。 |
| 图片来源 | `EpubImageSources`、`EpubRemoteMode`、`EpubRemoteImageRequest` | 包内图及 data URI 可分别禁用。远程图可禁用、只读缓存或在线加载。自定义加载器失败时不再尝试平台传输。 |
| 宿主字体 | [EpubFont](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubFont.kt)、`engine.withFonts` | 静态字重与斜体可分别注册。按需读取，空值或无效数据走回退。更换字体集会得到新引擎，原会话不变。已有内置资产仍核验清单。 |
| 行框与来源 | [EpubLine](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubLine.kt)、`page.data.lines`、`slice.data.tableLines` | 分清章节、段落和 DOM 节点内的 UTF-16 偏移。表格来源含续格、重复表头。竖排字形和注音分别保留基文与注音坐标。 |
| 绘制与命中 | [EpubPageData](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt)、`preparePaint`、`hitTest` | 透明预览使用原来的 `draw`。配色对象提供正式整纸绘制，复用作者背景和整页图处理。图片、表格、背景、边框与文字绘制带可供宿主检查。 |
| 目录与位置 | [EpubContents](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubContents.kt)、`goToContents`、`activeContentsPath` | 书架和会话均可读取。章节下标从 0 开始。分组无跳转目标，子项保留原文路径和锚点。已验证跨章跳转和目录活动路径。 |
| 连续滚动 | [EpubScrolling](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubScrolling.kt)、`updates`、`pendingRestore` | 首次交付可能只有一页。收集增量窗口，程序回位后确认实际位置，用户滚动时暂存并在停止时提交。重排或导航后旧切片的命中和位置更新失效。 |
| 完整位置 | [EpubLocation](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubLocation.kt)、`EpubResumeRequest`、`readWithLocation`、`rememberEpubReaderStateWithLocation` | 分书保存已确认位置。版本匹配且目标页含该 CFI 时使用页号，滚动偏移还需匹配布局指纹。长章尚未完成分页时指纹可为空。 |
| 原文区间 | [EpubSourceHit、EpubSourceRange](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubSourceRange.kt)、`sourceRange`、`resolveRange`、`boundsForRange` | 命中提供章节及节点内的 UTF-16 偏移。范围 CFI 可跨页、重排和重新开书使用，跨章需分段。当前页和滚动切片均可取得本地矩形。 |
| 全文搜索 | [EpubTextSearch](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubTextSearch.kt)、`scan`、`goTo` | 逐章返回累计结果，点击时重验原文。已验证跨章高亮、拒绝隐藏命中和其他会话的结果。扫描结果数量大时应避免保留每个中间快照。 |
| 书内链接 | [session.links.openAt](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubLinks.kt) | 接收正文局部坐标，可传绘制时的页面或滚动切片。已验证跨章往返、原页失效、外链交回宿主、缺失锚点回章首。 |
| 脚注和尾注 | `session.links.footnote`、`dismissFootnote()` | 观察显示快照即可取得标签、纯文本、带字体样式的文字和图片。已验证图片有序更新、缺图回退、脚注与尾注切换、过期准备取消及重复关闭。 |
| 弹窗资源 | 会话管理 | 新请求、重排、换页、跨章和关书都会清理旧状态。独立宿主验证退出、抛错和取消。桌面专项阻塞首图解码，验证替换脚注后撤回旧图片持有记录，迟到结果不覆盖新弹窗。 |
| 页面组件 | [rememberEpubReaderState](../epub-compose/src/commonMain/kotlin/dev/composeepub/compose/EpubReaderState.kt)、`EpubReaderOptions`、`EpubReader(state)` | 组件与宿主用 `state.book` 共享目录和搜索。已验证切换字号、滚动模式后会话身份不变。 |
| 高级翻页 | [rememberEpubPageTurn](../epub-compose/src/commonMain/kotlin/dev/composeepub/compose/EpubPageTurnController.kt)、`EpubReader(controller)` | 按键、拖动与组件手势共享队列。桌面覆盖左右翻页、回弹、取消及连续滚动切换，禁用、连续滚动与移除组件后拒绝输入。 |

## 接入时需处理的情况

1. 本地文件交给 Okio。当前归档上限为 512 MiB，通用单项资源上限为 32 MiB。读取书架时会解析包、目录并可能探测资源。封面按需返回原字节，空值不区分未请求、缺失、超限和不可读。缺失资源计数只涉及清单中的图片和字体，布局告警仅来自多看扩展。
2. 文件不存在、归档损坏、无可读章节与跳转失败的处理不同。开书失败时应提示用户重新选择文件。已显示页面时，严格导航失败由 `awaitPage()` 报告，可保留原页面并提示用户。请求被替换或离开页面时应传播协程取消。
3. 阅读默认允许在线加载远程图片。离线宿主可用 `EpubRemoteMode.Disabled` 或 `CacheOnly`。缓存命中时不会调用加载器。账号或授权范围不同的内容应使用不同目录。宿主自定义传输要自行约束重定向和流式读取量，响应返回后引擎再检查单张限额。此配置不控制封面提取、普通外链或字体。
4. 书内链接和严格 CFI 跳转的回退策略不同。目录与普通链接指向可读章节但锚点不存在时回到目标章首。书签或搜索需要严格定位时使用 `jumpToCfi`。
5. 自建弹窗只在当前快照有效时绘制。不要在宿主缓存中长期保存样式文字、图片或会话。取消时尚未返回的同步解码仍会占用任务预算，返回后释放。受管引用计数不能替代进程内存测量。使用现成 `EpubReader` 时保留组件自己的弹层与手势处理，避免重复消费同一次点击。

## 版本兼容性检查

### 接口选择与迁移

原类型和原函数继续保留，直接移动历史类会改变旧宿主引用的二进制名称。旧 `ReaderSession` 通过 `reading` 属性提供已打开的主包会话。六份 Kotlin ABI 中只有引擎的三份新增声明，新接口的参数、返回值和泛型均未新增 `dev.composeepub.demo.*` 类型。旧类作为声明所属者仍出现在 KLIB 签名注释中。这项核对针对 Kotlin 公开声明，不涵盖 JVM 上可反射访问的内部成员。

| 原接口 | 新接入方式 | 取舍 |
| --- | --- | --- |
| `EpubFlux` 构造器的解码回调与 `ReaderImageDecodePlan` | 平台工厂创建的引擎调用 `withImages(EpubImageOptions(...))` | 只改策略时保持 `decoder = null`。使用自定义解码器时显式提供所需的采样和计划回调。原构造器仍保留。 |
| `ReaderImagePolicy` 的内部配置 | `EpubImageLimits`、`EpubImageCache`、`EpubImageSources` | 不需要构造包内资源管理器。替换图片配置和替换字体集可以组合，不影响已打开的会话。 |
| `EpubPosition`、`EpubPageHint` | `EpubLocation`、`EpubLocationHint`、`EpubResumeRequest(file, saved, contentRevision)` | 各字段及单位保持一致。旧宿主可直接使用 `session.reading.currentLocation`。只存 CFI 时仍可使用 `EpubReadingRequest`。 |
| `withBook` | `read(request)` | 分页可调用 `layout`、`turnPage`、`goToCfi` 和 `goToChapter`。会话的 `contents`、`search` 和 `scrolling` 可直接用于自建界面。 |
| `drawEpubPage` 和会话命中 | `page.draw(scope)`、`page.cfiAt(point)`、`page.openLinkAt(point)` | 旧页不再把点击转发到新页。读取数据时使用当前页或有效切片。 |
| `ReaderLine`、`ReaderSourceRun` | `page.data.lines`、`tableLines`、`EpubSourceRun.sourceOffset` | 测量边界按段落计，返回章内原文偏移。持久化仍用 CFI。 |
| `ReaderPagePaint`、`drawPaperPage` | `data.preparePaint(EpubPalette(...))`、`paint.draw(scope, inset, highlights)` | 整纸绘制负责缩放，正文原点以物理像素计，高亮为正文 CSS 像素。页面或配色变化时重新准备。 |
| `ReaderFontPlatform` 与应用字体清单 | 平台工厂返回的引擎调用 `withFonts(listOf(EpubFont(...)))` | 供宿主注册字体文件，不要求实现平台解析器。实际字体回退仍由排版后端决定。 |
| `EpubPageHit`、原文节点与范围索引 | `page.hitTest(point)`、`book.sourceRange(startCfi, endCfi)`、`page.boundsForRange(range)` | 半开区间只对已排版章节解析。邻章切片传 `chapterIndex`。保存 `range.cfi`，重排后重新获取矩形。 |
| `EpubTocEntry`、`EpubChapterRef` | `metadata.contents`、`book.contents`、`book.goToContents(entry)` | 纯分组返回空值。使用同一本书的目录项，切换书籍后重新读取。 |
| `EpubSearch`、`EpubSearchHit` | `book.search.scan`、`book.search.goTo`、`EpubMatch` | 结果绑定当前会话，不持久化命中偏移。调用方取消被替代的扫描。 |
| `EpubReaderStyle` | `book.layoutWithStyle` 和 `EpubTextStyle` | 自建界面传入字号、行高倍率、段距、字体列表和默认对齐。原 `layout` 保持签名。 |
| `EpubScrollPage`、`EpubLayoutMode` | `book.scrolling.enabled`、`updates`、`EpubScrollSlice` | 自建界面负责回位确认、滚动暂存和提交。无需手动管理导航版本。 |
| `rememberEpubSession` 和 `EpubReader(session)` | `rememberEpubReaderState`、`EpubReader(state, options = …)` | 用选项控制字号、行高、段距及滚动，组件负责测量及视口。无上下文类型的 `::EpubReader` 函数引用需指定目标重载。 |
| `rememberReaderPageTurn`、`PageTurn` | `rememberEpubPageTurn(state)`、`EpubPageTurnController` | 用 `next()`、`previous()` 发送方向，`dragBy` 传页宽比例。默认左右覆盖，连续滚动由 `EpubReaderOptions(continuousScroll = true)` 开启。 |

### 日常校验

在配置好 JDK 17、Android SDK 36 与 Xcode 的 macOS 上执行。项目使用 [Kotlin Gradle 插件的二进制兼容性校验](https://kotlinlang.org/docs/gradle-binary-compatibility-validation.html)。以下任务名已按项目锁定的 Kotlin 2.2.21 验证。首次缺少校验工具时去掉 `--offline`。

```sh
./gradlew --offline checkPublicApi
```

根任务汇总两个模块的 `checkLegacyAbi`。各模块的 `check` 也依赖对应检查。每个模块的 `api/` 目录保存桌面 JVM、Android 与合并的 iOS KLIB 文本签名。iOS 必须覆盖设备和模拟器 arm64。基线包含旧公开类型和新接口，保留旧宿主依赖的签名。检查比较签名是否一致，兼容性新增也会触发差异。检查通过不能保证 Kotlin 源码、默认值行为及运行时语义均未改变。

### 基线更新

1. 先运行检查并阅读失败差异。也可用下列命令只生成候选，分别比较每个库的 `build/kotlin/abi-legacy/` 和 `api/`。

```sh
./gradlew --offline :epubflux-engine:dumpLegacyAbi :epub-compose:dumpLegacyAbi
git diff --no-index epubflux-engine/api epubflux-engine/build/kotlin/abi-legacy
git diff --no-index epub-compose/api epub-compose/build/kotlin/abi-legacy
```

2. 发现删除、改名、参数或返回类型变化时，先保留旧入口或补齐迁移路径。核对新增签名是否引入历史实现包，重点检查泛型和回调。用独立宿主验证新旧源码。已有发布版本时，还要将旧库编译的宿主放到新运行库上复测，避免仅验证重新编译后的结果。
3. 只在变更已确认后更新相关模块，审核签名文件与实现差异，并重新运行检查。不要手动修剪生成文件中的空行。

```sh
./gradlew --offline :epubflux-engine:updateLegacyAbi :epub-compose:updateLegacyAbi
git diff -- epubflux-engine/api epub-compose/api
./gradlew --offline checkPublicApi
```

### 本轮证据

- 相对 `2be32ee`，新增 8 个引擎主包类型和 `withImages`。六份 Kotlin 签名无删除或替换，组件三份无变化。引擎更新前检出新增，审核后 `checkPublicApi` 通过。桌面 JAR 和 Android AAR 中的原有类、公开和受保护的 JVM 签名均无移除。
- 上一版独立宿主替换运行库，124 个宿主类哈希保持不变。首次运行出现与上一轮相同的翻页等待超时，未调整超时或断言。之后连续四次各 35 项通过。
- 本地 HTTP 服务核验禁用、只读缓存和自定义加载器拒绝时均为零请求。默认传输按重定向上限执行。另验证了缓存淘汰、取消加载、脚注字节上限及组件切换引擎后不再绘制禁用的远程图片。
- 新接入包解压后纯引擎 42 项、含组件 49 项通过。保留 14 个历史类型别名的源码用例。README 20 段示例在 Android 和两个 iOS arm64 目标编译通过。移动端未验证旧版二进制运行。

## 发布前待办

1. 明确哪些历史公开类型需长期支持，避免依赖缓存、租约与内部调度细节。
2. 核对桌面字体后端依赖的 Compose 内部接口。主包可注册字体文件及配置图片解码，替换整个平台字体解析器仍涉及历史类型。
3. 本轮验证包含 Android 和 iOS 双 arm64 目标的外部 Kotlin 编译。真机阅读、独立 Swift 接入、正式窗口性能以及 Android、iOS 旧宿主运行时兼容性仍待验证。本次只提供本地分发包。

## 复验入口

- [图片解码测试](../integration/consumer/src/desktopTest/kotlin/ImageApiTest.kt) 验证采样、计划检查、来源和预算。[远程图片测试](../integration/consumer/src/desktopTest/kotlin/RemoteImageTest.kt) 使用宿主回调和本机 HTTP 服务验证传输、缓存与取消。
- [页面绘制数据测试](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt) 覆盖原文映射、竖排、表格、图片、边框、滚动和配色。[宿主字体测试](../integration/consumer/src/desktopTest/kotlin/FontTest.kt) 覆盖按需加载、隔离、无效资源回退与变体冲突。
- [完整位置测试](../integration/consumer/src/desktopTest/kotlin/LocationTest.kt) 验证新旧会话双向恢复、缺失指纹、版本及窗口变化。[原文区间测试](../integration/consumer/src/desktopTest/kotlin/SourceRangeTest.kt) 覆盖代理对、嵌套节点、跨页、重排和失效的滚动切片。
- [目录、搜索、样式和滚动测试](../integration/consumer/src/desktopTest/kotlin/ReadingFeaturesTest.kt) 覆盖书架跳转、隐藏命中、重排、长章切片、回位确认和跨章保存。
- [分页接口测试](../integration/consumer/src/desktopTest/kotlin/ReadingApiTest.kt) 验证新旧 CFI 双向恢复、绘制与事件。[组件测试](../integration/consumer/src/readerTest/kotlin/ReaderTest.kt) 覆盖文件、会话、组件状态和高级翻页控制。
- [独立宿主工程](../integration/consumer) 仅从 Maven 取库。[书架与自绘测试](../integration/consumer/src/desktopTest/kotlin/PublicApiTest.kt) 在临时目录生成样书，文件删除后继续校验封面字节。[导航测试](../integration/consumer/src/desktopTest/kotlin/NavigationTest.kt) 验证越界失败后双向翻页与重排。
- [第三方链接测试](../integration/consumer/src/desktopTest/kotlin/LinkTest.kt) 使用发布包完成正文点击、滚动切片、脚注内容和会话生命周期验证。[慢图专项](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/ReaderFootnoteImageStateTest.kt) 额外检查图片持有、任务和解码结果。
- 运行 README 的两条 `desktopTest` 命令。第一条只在运行期加入桌面平台支持，第二条额外测试可选组件。平台编译和冻结对照结果见[实施与验收台账](实施与验收台账.md)。
