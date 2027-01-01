# Compose EPUB 公共 API 与第三方接入审计

本文保留审计时的模块名和 API。自 `0.2.0-rc.5` 起，引擎更名为 EpubFlux，当前接入方式见[升级说明](快速接入.md#从旧候选版升级)。

**两个库已统一到本地候选版 `0.2.0-rc.1`，尚未公开发布。** 首版 `0.1.0` 已保留。翻页组件存在二进制不兼容变更，旧项目需要[迁移调用并重新编译](快速接入.md#从首版迁移)。见[候选包实测](#候选包实测)和[发布前必须解决的问题](#发布前必须解决的问题)。

首版对应 `c779355`，首次审计基线为 `e3f4ec5`。归档候选包的库源码和六份签名与 `3485be6` 一致，分页缓存使用 v44。[极坐标渐变](#极坐标渐变与色相路径)使用 v45，[多看全屏交互图](#多看全屏交互图)使用 v46，[选择器修复](#选择器列表和同类序号)使用 v47，[元素配色方案](#元素配色方案)使用 v48，[变量求值](#变量继承和引用环)使用 v49，章节默认配色使用 v50，[连续行内图片](#连续行内图片)使用 v51，[单字行内间距](#单字行内间距)使用 v52，[章首浮动插图](#章首浮动插图)使用 v53，[卷首空白尾页](#卷首空白尾页)使用 v54，[说明框末行分页](#说明框末行分页)使用 v55，[浮动大首字绕排](#浮动大首字绕排)使用 v56，[信息页最小高度](#信息页最小高度)使用 v57，当前[注号和弹窗样式](#注号和弹窗样式)使用 v58。移动端运行仅覆盖文中列出的模拟器场景。早期快照见[历史审计](引擎能力与公共API审计.md)。

## 第三方应依赖什么

| 需求 | 宿主在 KMP 的 `commonMain` 引入 | 接入边界 |
| --- | --- | --- |
| 管理自己的画布、交互与翻页 | `dev.composeepub:epub-engine` | 宿主控制测量时机和绘制目标。引擎公开 Compose UI 类型，含 `DrawScope`、`TextLayoutResult` 和 `ImageBitmap`。桌面运行时需要匹配架构的 Skia。 |
| 嵌入带手势的阅读区域 | `dev.composeepub:epub-compose` | 传递引入同版本引擎。宿主启用 Compose 编译插件，提供书籍文件、错误界面、菜单和持久化。 |
| 仅读取元数据或检查归档 | `dev.composeepub:epub-engine` | 无需创建阅读会话。该坐标仍会引入 Compose 依赖，目前没有独立的无 UI 解析包。 |

两个库均可脱离 `composeApp` 使用，无需示例书库或示例应用字体。[引擎构建脚本](../epubflux-engine/build.gradle.kts#L15)列出 Android API 24+、桌面 JVM 17、`iosArm64` 和 `iosSimulatorArm64`。iOS 在 KMP 代码中调用，原生 Swift 直连、Intel 模拟器、JS 和 Wasm 不在此分发范围。[组件构建脚本](../epub-compose/build.gradle.kts#L25)声明引擎为 API 依赖。

审计用构建组合为 Kotlin 2.2.21、Compose Multiplatform 1.9.3、Android Gradle 插件 8.11.1、Android compileSdk 36。引擎向下游暴露 Compose runtime/UI、协程 1.10.2、Okio 3.15.0、Ksoup 0.2.5。其他版本组合需在宿主中验证。

## 推荐入口和行为契约

下表的引擎文件位于 [dev.composeepub.engine](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine)，组件文件位于 [dev.composeepub.compose](../epub-compose/src/commonMain/kotlin/dev/composeepub/compose)。实际签名以两个模块的 [引擎 ABI](../epubflux-engine/api)和[组件 ABI](../epub-compose/api)为准。

| 功能 | 公开入口和源码位置 | 宿主要处理的边界 |
| --- | --- | --- |
| 创建引擎 | `androidEpubEngine(context)`、`desktopEpubEngine(imageCache)`、`iosEpubEngine(imageCache)`，各平台源集的工厂文件 | 提供可读的本地 Okio `Path` 和独立缓存目录。文件授权、URI 复制和沙盒生命周期由宿主管理。 |
| 书架、目录、诊断 | `readEpubMetadata`、`EpubMetadata.contents`、`inspectEpub`，EpubMetadata.kt:14–49、EpubContents.kt:9–28、EpubInspection.kt:13–51 | 封面按需返回原始字节，空值不能区分未请求和读取失败。默认检查包结构，深度检查逐章读取，避免在开书前无条件调用。目录分组可能没有目标。 |
| 会话、状态、资源释放 | `EpubEngine.read`、`EpubReadingSession`，EpubReading.kt:18–59、EpubEngine.kt:71–110 | 同一界面线程访问。阅读协程覆盖整个可见期，正常退出、异常和取消均触发清理。宿主传播协程取消，关书后丢弃页、绘制对象、脚注资源。 |
| 位置和修订 | `readWithLocation`、`EpubResumeRequest`、`relocateEpubPositions`，EpubLocation.kt:7–48、EpubRevision.kt:11–51 | CFI 按书持久化。宿主更新内容版本，同版本页码提示才可用于恢复。修订迁移需要原书和新版，`Pending` 保留旧记录，`Approximate` 仅适用于进度。 |
| 分页与纸面 | `layout`、`layoutWithStyle`、`layoutPaper`、`EpubTextStyle`，EpubReading.kt:61–76、EpubTextStyle.kt:6–29 | 正文宽高为正，视口至少 80 × 120 CSS 像素。纸面相对正文原点，必须包含正文。设备像素比为有限正数。尺寸、字体、边距变化时重新排版。 |
| 书内日夜样式（开发快照） | [`layoutForColorScheme`](API使用指南.md#按书内日夜样式排版)，[EpubReading.kt](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubReading.kt#L82) | 宿主指定 `dark`，切换时重取排版结果。原入口仍按浅色排版。绘制配色单独指定。候选包缺少此方法，使用新接口的宿主需要同时更新运行库。 |
| 排版数据和绘制 | `EpubPageView.data`、`EpubScrollSlice.data`、`EpubPageData.preparePaint`、`EpubPagePaint.draw`，EpubPageData.kt:36–258、EpubLine.kt:19–95 | 取得行框、基线、来源、竖排字形、表格、图片、行内盒、注音、背景、边框和文字绘制带。表格来源行用于定位，文字绘制带已含表格。整页绘制保留分组、裁剪和叠放顺序。 |
| 整页替换装饰 | [`EpubPagePaint.withDecorations`](API使用指南.md#在整页绘制中替换装饰) | 原排版、配色与命中可复用。回调在已有的组变换、裁剪和叠放顺序中执行。返回 `true` 接管当前步骤，返回 `false` 继续默认绘制。整纸和根背景独立处理。 |
| 在原图层替换图片 | [`EpubPagePaint.withImageRenderer`](API使用指南.md#在原图层替换图片) | 按正文图片内容框或整页纸面裁剪，缺图也可接管。可与装饰回调组合。图集仅处理当前帧，CSS 背景图和列表标记图不进入此回调。 |
| 单独绘制文字 | [文字带](API使用指南.md#在宿主画布上单独绘制文字)与 [EpubPagePaint.drawTextSlice](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L137) | 下标来自同一快照的 `textSlices`。使用正文局部 CSS 像素，保留画布底图。包含横排字形、阴影和装饰线。自行定位字形可用 `EpubTextSlice.paintShiftYAt(density)`。宿主负责密度、边距、祖先变换及其他独立图层。 |
| 单独绘制装饰 | [背景与边框](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L217)的 `EpubBackground.paintRectAt`、`draw`、`drawOutline` 和 `EpubBorder.draw` | 可在宿主画布复用渐变、图片、阴影、边框及轮廓。按原始盒子绘制，不含祖先合成和纸面出血扩展。背景与边框列表没有按下标配对的契约。 |
| 图集 | `data.galleries`、`withGalleryFrame`、[galleryPages](API使用指南.md#取得图集当前帧的排版)，[帧数据](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubGallery.kt) | 分页、滚动和预览均可选帧。选择只作用于返回的视图。开发快照的 Compose 阅读器提供[画廊切换按钮](API使用指南.md#切换多看图集与读取媒体)，自绘宿主自行管理帧下标。 |
| 媒体 | `mediaAt`、`readResource`，[媒体类型](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubMedia.kt) | 点击后按原节点解析书内资源，声明类型不能替代解码检查。单次完整读取至多 32 MiB。大媒体流式播放不在本接口范围。 |
| 命中、选区与标注 | `hitTest`、`cfiAt`、`sourceRange`、`resolveRange`、`boundsForRange`，EpubReading.kt:120–182、EpubSourceRange.kt:8–17 | 章内 UTF-16 偏移为半开区间，段落测量偏移通过 `EpubSourceRun.sourceOffset` 换算。跨排版保存范围 CFI，跨章拆段。重排后从新页重新取矩形。[排版框和点击坐标](API使用指南.md#区分排版框和可见坐标)在书内变换后可能不同。 |
| 导航和翻页 | `goToContents`、`goToChapter`、`goToCfi`、`turnPage`、`turnPageWithPreview`，EpubReading.kt:92–117 | 顺序调用。目录纯分组返回空值，书首或书尾返回 `false`。严格跳转失败时保留已提交位置，导航被替换时处理取消，成功后重取 `currentPage`。 |
| 搜索 | `search.scan`、`goTo`、`highlightRects`、`clearHighlight`，EpubTextSearch.kt:19–48 | 宿主取消上次扫描。进度回调含累计结果，不宜保存每次快照。过期、隐藏或其他会话的结果可能无法跳转。 |
| 滚动 | `scrolling.enabled`、`updates`、`prepareChapter`、`pendingRestore`、`acknowledge`、`stagePosition`、`flush`，EpubScrolling.kt:12–113 | 首次滚动恢复在排版前启用。使用章、页二元下标。切片坐标相对切片，程序化回位用实际首个可见项确认，用户停止滚动时提交位置。 |
| 链接与脚注 | `openLinkAt`、`footnote`、`dismissFootnote`，EpubLinks.kt:27–103 | 外链和普通点击可返回 `Unhandled`，引擎不自动打开外部应用。脚注图片异步更新，宿主只使用当前弹窗。 |
| 字体与图片 | `withFonts`、`withImages`、`EpubImageDecoder`、`EpubImageDecodePlan`，EpubEngine.kt:36–65、EpubFont.kt:12–33、EpubImages.kt:10–96 | 配置返回新引擎。字体、图片回调允许后台并发读取。像素预算依赖解码计划，不能据此保证整个进程的内存上限。 |
| 分页缓存 | `withPaginationCache`、`EpubPaginationCacheOptions`，EpubEngine.kt:39–43、EpubPaginationCacheOptions.kt:5–17 | 使用单独目录和稳定的非空 `contentRevision`，内容修改就换版本。默认配置对象预算为 64 MiB，零预算关闭读写。缓存不替代进度保存。 |
| 现成组件 | `EpubReader(engine, request)`、`rememberEpubReaderState`、`rememberEpubReaderStateWithLocation`、`EpubReader(state)`，组件 EpubReading.kt:14、EpubReaderState.kt:19–78 | 加载期间状态为空，失败通过结果或回调交付。复用引擎实例。换引擎、文件或内容版本会重开，更新保存位置本身不重开。 |
| 组件翻页 | `rememberEpubPageTurn(state)`、`EpubReader(controller)`，EpubPageTurnController.kt:13–69 | 一个控制器绑定一个组件。按钮返回是否接收输入。拖动增量除以页宽，向左为负。连续滚动、禁用和离开组合时不接受翻页输入。 |

### 自建画布与翻页

1. 在 `read` 或 `readWithLocation` 作用域中取得排版页。宿主决定何时绘制，目标可以是界面画布或位图上的 `CanvasDrawScope`。`page.draw(scope)` 和 `slice.draw(scope)` 走正文坐标，宿主自行处理变换。
2. 使用 `data.preparePaint(EpubPalette(...))` 准备整纸结果。同一页、同一配色可复用，避免在每帧执行。改色可能触发局部文字重测，见 [ReaderPagePaint.kt:74–110](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderPagePaint.kt#L74)。画布上的正文起点 `inset` 使用物理像素，高亮矩形使用正文 CSS 像素。命中先逆转动画变换，再按 `(触点 - inset) / density` 换算，出血图允许负坐标。
3. 基线的 `draw(scope, inset, highlights)` 使用固定琥珀色，透明度 35%。基线的 `turnPage` 在目标就绪后直接提交，见 [PaperPage.kt:39](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/PaperPage.kt#L39) 和 [ReaderSession.kt:977–1003](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L977)。
4. 本轮新增 `draw(scope, inset, highlights, highlightColor)` 和挂起函数 `turnPageWithPreview(forward) { target -> … }`。宿主在回调期间持有目标页的 `EpubPageData`，控制两页的位移、裁剪和透明度。返回真值提交一次，返回假值回弹，无目标时不执行回调。预览中断、导航或重排后不提交旧页。上述扩展不属于旧版 `0.1.0`。详见[画布与翻页示例](API使用指南.md#宿主自行绘制翻页过程)。
5. 在预览回调内用 [EpubPageData.boundsForRange](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L74) 取得目标页的标注框。传入章内 UTF-16 偏移或同书的 `EpubSourceRange`。保存范围 CFI 时按书和章区分，使用 `book.resolveRange(cfi, target.chapterIndex)` 恢复。此时 `book.currentPage` 和默认章节仍属于原页。切换图集帧后对返回的新数据取框，再按这份数据准备配色。预览结束、重排或关书时释放旧快照，避免继续持有章节索引和图片。

## 兼容风险

### 桌面端与移动端文字缓存

Compose Desktop 1.9.3 的 [文字实现源码](https://repo.maven.apache.org/maven2/org/jetbrains/compose/ui/ui-text-desktop/1.9.3/ui-text-desktop-1.9.3-sources.jar)中，`ParagraphBuilder.skiko.kt` 第 259、558 行的样式缓存被所有段落共用。`Cache.jvm.kt` 第 27 行通过未同步的 `WeakHashMap.getOrPut` 访问它。改色绘制可能重新构造段落，与后台分页同时读写缓存。

iOS 使用同版本的 [Compose 原生文字实现](https://repo.maven.apache.org/maven2/org/jetbrains/compose/ui/ui-text/1.9.3/ui-text-1.9.3-sources.jar)。`Cache.native.kt` 第 24–36 行先遍历清理共享的 `HashMap`，再查找或写入样式。后台分页和前台改色绘制并发操作时，模拟器上出现过 `WeakKeysCache.clean` 抛出 `ConcurrentModificationException`，也出现过章节读取失败。

[桌面引擎](../epubflux-engine/src/desktopMain/kotlin/dev/composeepub/demo/layout/DesktopNaturalFontExtents.kt)和 [iOS 引擎](../epubflux-engine/src/iosMain/kotlin/dev/composeepub/demo/layout/IosNaturalFontExtents.kt)各使用一把可重入锁，协调引擎内的文字测量和绘制，单次调用结束即释放。不同书籍也会竞争这把锁。锁的范围不包括整页绘制、图片回调或翻页预览。Android 直接执行原调用。宿主自己的 Compose 文字调用与其他库不会自动使用这把锁。请按[宿主画布指南](API使用指南.md#书内颜色与宿主画布)验证实际界面与后台分页同时运行的情况。

[iOS 并发回归](../epubflux-engine/src/iosTest/kotlin/dev/composeepub/demo/layout/TextStyleCacheTest.kt)在两条线程各执行 120 次文字操作，修复前检测到同时进入，修复后通过。iOS 27 模拟器上的独立宿主边翻页边改色绘制，`f184836` 启动 5 次均未完成，其中 1 次捕获上述缓存异常，其余为当前章或目标章加载失败。加入同步和下述对齐缓存优化后，单独启动 10 次，每次按 1、1.5、2、3、1 倍依次排版，每轮 8 页共 400 页，全部翻至下一章。完整宿主另跑一次，验证跨章回弹、点击定位、画布绘制和恢复。未覆盖真机及宿主其他 Compose 组件高频并发绘字。

### 公开签名超出了推荐入口

下表按候选版的六份 ABI 文件统计。JVM 按公开类头统计，包含文件门面和嵌套类。KLIB 按顶层类、接口、对象统计，两个 iOS 目标共用一份基线。计数仅用于定位历史包暴露范围，不作跨平台功能数量比较。

| 库 | Android 主包 / 历史包 | 桌面主包 / 历史包 | iOS 主包 / 历史包 |
| --- | ---: | ---: | ---: |
| `epub-engine` | 77 / 218 | 77 / 218 | 67 / 170 |
| `epub-compose` | 8 / 23 | 8 / 22 | 3 / 13 |

- `dev.composeepub.demo.*` 在库内有真实公开声明。引擎主包中有 14 个 `typealias`，分布在 EpubEngine.kt、EpubLinks.kt、EpubMetadata.kt、EpubPage.kt。移动原类型会改变二进制名称。已有调用方应保留旧入口并逐步迁移，新增接口优先返回主包实际类型。
- `EpubEngine` 构造器、`withBook`、`EpubLinks.openAt`、`EpubMetadata.tocSource`、`drawEpubPage` 等签名仍引用旧类型。新代码优先选择平台工厂、`read`、`page.openLinkAt`、`metadata.contents`、`page.draw`。旧组件入口 `rememberEpubSession` 和接受 `EpubSession` 的重载优先迁移到 `EpubReaderState`。
- [旧组件重载](../epub-compose/src/commonMain/kotlin/dev/composeepub/compose/EpubReader.kt#L41)使用 Foundation 的 `WindowInsets`，而构建把 Foundation 声明为 `implementation`。旧重载使用方需确认编译类路径，示例显式引入 Foundation，不能用该示例证明仅依赖组件即可调用这个重载。
- [历史排版类型](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderPage.kt#L203)中，`ReaderLine`、`ReaderVerticalGlyph`、`ReaderVerticalRuby`、`ReaderSourceRun`、`ReaderSourceAlias`、`ReaderSourceMarker` 和 `ReaderImage` 的主构造器为 `internal`，生成的 `copy` 仍进入公开签名。当前编译器提示语言版本 2.5 下相关声明会报错。升级前应审查这些签名是否需要保留。按 [Kotlin 的可见性迁移说明](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin/-exposed-copy-visibility/)，保留旧二进制入口也不能保证新源码仍可访问。宿主应读取引擎返回的数据，自行保存业务状态。
- [桌面字体实现](../epubflux-engine/src/desktopMain/kotlin/dev/composeepub/demo/ui/DesktopBookFonts.kt#L1)使用 Compose 内部字体接口并抑制可见性检查。升级 Kotlin 或 Compose 时要复验桌面打包、中文回退和等宽字体测量。

### 历史线性渐变类型的兼容边界

为区分 `to top right` 和 `45deg`，[CssLinearGradient](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssValues.kt#L1426) 沿用同包 `CssBackgroundPosition` 的做法，改为显式实现复制、解构和比较。旧三参数构造器仍表示固定角度。解析对角关键字时，`angleDegrees` 仍为正方形中的角度，实际方向在绘制时按宽高计算。两者的相等性和哈希会区分关键字与固定角度。复制时若角度值不变则保留方向语义，改为其他角度后按固定角度绘制。

六份 Kotlin 公开签名未变。使用 `4e02a6f` 隔离包预编译的桌面程序在新旧引擎中均可构造、复制、解构和比较渐变对象。反射仍有差异，`KClass.isData` 变为 `false`，主构造器转为内部四参数形式。依赖数据类反射、主构造器或自动序列化的宿主需单独迁移。建议保存作者 CSS，使用引擎提供的背景或整页绘制接口。

### 历史径向渐变类型的兼容边界

[CssRadialGradient](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssValues.kt#L1471) 保留五参数公开主构造器、默认值、解构、`copy` 和原字符串格式。用 `60b61e4` 包编译的桌面程序在新旧包上均能调用这些接口。Kotlin 反射的 `isData` 从 `true` 变为 `false`。依赖数据类反射或自动序列化的宿主需单独核对。

新尺寸参与相等性和哈希计算。复制时修改颜色、中心或重复方式仍保留尺寸。切换圆与椭圆时保留尺寸关键字，显式半径回到默认的最远角。五个解构值与字符串均不含尺寸，无法据此还原带尺寸的渐变。需要重绘时优先复用页面提供的画刷，跨会话保存作者 CSS。

### 从旧包升级

实查本地 `compose-epub-0.1.0.zip`，SHA-256 为 `662c8d48edc6fcb9bbe87d99dc3cff7bdc471681262d9b6b9a4e68db0dd340e3`，与同名校验文件一致。包内有 10 份 POM、10 份模块元数据、2 份 AAR、4 份 KLIB，以及桌面、公共产物、源码、许可和两套示例。该结果仅对应这个归档。

| 首版与候选版差异 | 影响与迁移 |
| --- | --- |
| 旧包有 `EpubPageTurnMode` 和带模式参数的控制器入口。旧 `startDrag`、`dragBy` 可传触点参数。 | 移除模式与仿真触点参数，使用 `rememberEpubPageTurn(state)`、`startDrag()`、`dragBy(delta)`。连续滚动由 `EpubReaderOptions(continuousScroll = true)` 启用。含旧方法引用的宿主及中间库需重新编译。 |
| 历史包中的 `ReaderLine` 构造和 `copy` 签名改变，`PageTurnContinuationGeometry`、`PageTurnContinuationPart` 等类型移除。 | 使用 `EpubLine` 读取行数据，翻页几何由宿主管理。不要跨版本序列化布局对象。 |
| 旧包的源码归档缺少 EpubInspection.kt、EpubRevision.kt、EpubPaginationCacheOptions.kt，亦无 `layoutPaper` 新入口。 | 旧包使用同包文档。新宿主按实际解析到的版本调用，切勿直接复制开发分支的新示例到旧包工程。 |
| 历史审计称整书上限为 512 MiB。 | [EpubArchive.kt:14–32](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/epub/EpubArchive.kt#L14)按文件打开 ZIP，512 MiB 仅保留给旧整包内存构造。元数据、章节、普通资源解压限制分别为 2、16、32 MiB。 |

可用 `git diff c779355..3485be6 -- epub-engine/api epub-compose/api` 复核。与仓内最新基线一致只能说明没有未审核的签名变化。源码类型别名、命名参数、默认行为、取消时序和旧二进制的链接仍需要独立验证。

## 发布前必须解决的问题

| 范围 | 证据与缺口 | 通过条件 |
| --- | --- | --- |
| 所有渠道，版本 | 候选版已解决同坐标冲突。[根构建](../build.gradle.kts#L13)读取 [sdk/version.txt](../sdk/version.txt)，[独立宿主](../integration/consumer/build.gradle.kts#L9)和[随包示例](../sdk/examples/build.gradle.kts#L11)使用解压目录的版本。 | 正式发布前确定正式版号，同步安装说明和[版本记录](../CHANGELOG.md#L3)，重新打包并验收。保留已分发归档和校验文件，避免同一坐标对应不同字节。 |
| 所有渠道，接口 | 历史签名仍外露，首版翻页 ABI 已改变。[迁移说明](快速接入.md#从首版迁移)列出必须重编译的调用。 | 确定旧入口的维护期限，审查正式版相对首版和候选版的六份签名差异，复测旧调用及新增重载。 |
| 所有渠道，实际消费 | [随包验收工程](../integration/consumer/build.gradle.kts#L19)只有桌面目标。候选版已覆盖 [双页自绘](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L314)、[归档检查、位置修订和分页缓存](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L427)。移动端运行记录来自仓外模拟器工程。 | 用正式版同一归档重跑下方验证，区分编译、链接和实际运行。移动端需单独验收阅读组件及真机表现。 |
| 所有渠道，安全与分发 | [图片选项](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubImages.kt#L45)默认允许远程图片。ZIP 内含 Apache-2.0、第三方声明和断词许可。 | 明示联网默认行为，离线场景验证 `Disabled` 或 `CacheOnly`。自定义加载器约束重定向和读取量。按[第三方声明](../THIRD_PARTY_NOTICES.md)核对移植代码授权、字体和断词数据的再分发范围，确保单独分发库时也能获取适用声明。 |
| 仅限 Maven Central | [发布任务](../build.gradle.kts#L37)仅配置文件仓库。候选包桌面 POM 有许可，缺项目名称、说明、主页、开发者和 SCM。候选包未见签名和 Javadoc 归档。 | 确认命名空间权属，补齐 POM、文档归档、签名和校验文件，按 [Sonatype 发布要求](https://central.sonatype.org/publish/requirements/)校验所有目标。文件仓库 ZIP 可独立分发。 |

## 候选包验收

1. 记录候选提交、版本和构建环境。核对 `sdk/version.txt` 与接入文档中的坐标后，执行 `./gradlew --offline checkPublicApi` 和 `./gradlew --offline packageEpubSdk`。对比上次正式版与本次签名，不以自动重写基线代替审查。验证 SHA-256 后解到新目录。
2. 先按[解压包验收](快速接入.md#验证解压包)运行随包的独立宿主测试。在与包对应的源码提交上复核时（`0.2.0-rc.1` 使用 `c7d9df1`），将环境变量 `EPUB_SDK_DIR` 指向含 `version.txt` 和 `repository/` 的解压根目录，在源码根目录运行下列命令。检查解析出的模块版本，排除本地快照干扰。两种模式都要跑，因为组件依赖可能掩盖引擎缺少的依赖。

   ```sh
   python3 tools/check_android_sdk.py "$EPUB_SDK_DIR"
   ./gradlew --offline -p integration/consumer -PepubSdk="$EPUB_SDK_DIR" desktopTest --rerun
   ./gradlew --offline -p integration/consumer -PepubSdk="$EPUB_SDK_DIR" -PwithReader desktopTest --rerun
   ```

3. 以 [PageDataTest.kt](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L459) 的位图像素、CFI 和矩形断言为基础，覆盖非单位密度、出血边距、自定义高亮、两次不同时间绘制、同章与跨章预览、取消和确认。验证翻页前不提交进度，确认后只提交一次，书首书尾无目标。覆盖预览期间重排、导航或关书，确保旧异步结果不会覆盖新页。
4. 从解压包的 `examples/engine` 和 `examples/compose-reader` 分别运行 `./gradlew --offline compileKotlinDesktop compileReleaseKotlinAndroid compileKotlinIosArm64 compileKotlinIosSimulatorArm64`。在 Android 和 iOS 的独立宿主中再完成链接、启动、开书、绘制、跨章、旋转重排、恢复位置与关闭资源。记录平台、设备、样书和失败结果。
5. 验证损坏章节隔离、版本迁移、缓存失效、禁止联网、超限资源和取消路径。保留本轮测试报告与实际候选包摘要，选择发布渠道后再按对应条件放行。

## 候选包实测

在 macOS arm64 上用 JDK 17 和 Gradle 8.14 离线构建。候选包 `compose-epub-0.2.0-rc.1.zip` 的 SHA-256 为 `2de3cbe08f73096d7cb5e2cd28df3204452998202852e53965e238ffd854f134`。首版 ZIP 与打包前逐字节相同，两份校验文件均通过。此次只做本地验收。

- 10 份 POM 和 10 份 Gradle 模块元数据的版本、平台引用和库间依赖一致。50 份仓库文件的 SHA-256 均匹配。解压后核对了 48 个本地文档链接。对两版桌面 JAR 运行 `javap`，确认候选版移除了 `getMode()` 及带触点的拖动方法和默认参数桥接方法，`rememberEpubPageTurn` 的描述符也已改变。用首版 JAR 编译的最小调用程序直接换用候选版，调用旧 `getMode()` 时复现 `NoSuchMethodError`。
- 将最终包解压到含中文和空格的独立目录，清除专用字体环境变量。包内工程使用随包配置，源码工程显式指定解压目录，两者均通过纯引擎 101 项、含组件 109 项。桌面运行时依赖报告中，前者只解析候选版引擎，后者额外解析同版本组件。另以隔离的 Maven 本地仓库验证 `0.2.0-rc.1-SNAPSHOT`，两种模式分别通过 101 和 109 项。
- 仓外纯引擎宿主只启用 Kotlin Multiplatform 和 Android Library 插件，桌面测试运行时提供 `skiko-awt-runtime-macos-arm64:0.9.22.2`。四目标编译和 101 项桌面测试通过。这个用法仍依赖引擎传递引入的 Compose UI。
- 两套示例分别通过桌面、Android Release、iOS 真机 arm64 和模拟器 arm64 编译。纯引擎示例导出三张带高亮的浮动渐变样书预览图。半程帧与首尾页按预期裁剪合成的结果逐像素一致，共 172,800 个像素。
- 两份 AAR 共检查 1,368 个类，未发现检查脚本所列的不兼容集合调用。仓外纯引擎宿主使用与最终 ZIP 逐文件相同的文件仓库，在 Android API 34 arm64 模拟器和 iPhone 18 Pro 模拟器运行通过。覆盖多密度盒阴影、文字阴影继承、渐变、多看装饰色、图层接管、选区、翻页预览与回弹、跨章、横竖屏重排、关闭与恢复。未在移动真机或多看原客户端对照。

### 源码回归与缺失输入

`checkPublicApi` 通过。iOS 模拟器原生测试通过 3 项。桌面使用 `-PportableDesktopTests=true` 时通过 2,497 项，跳过 4 项。该配置排除依赖特定环境和样书的测试。将源码验收工程指向首版归档时，构建会提示缺少 `version.txt`，不会退回本地快照。

完整桌面任务执行 2,675 项，2,615 项通过、4 项跳过、56 项因缺少指定输入而失败。按测试报告和对应源码核对，5 项需要 `B24_FIXED_FONT` 指定的 `synthetic.ttf`，其余 51 项需要脚注、混排、背景或竖排等冻结样书。详见[桌面测试所需的仓外输入](../README.md#验证与复现)。发布前应补齐原始文件，重新运行完整任务。

## 历次隔离验收结果

建议将分页和参考绘制保留在引擎中。分页依赖实际字体、行盒和图片尺寸，选区与链接命中也使用这套坐标。宿主可以只取排版数据，或在自己的画布上复用参考绘制。手势、菜单和动画策略由宿主选择，现成阅读界面通过单独的 `epub-compose` 提供。若要面向完全不依赖 Compose 的宿主，还需要另行设计字体测量和绘制接口。

- 在仓外副本运行 `packageEpubSdk`，公共签名检查和 ZIP 摘要校验通过。测试包 SHA-256 为 `367d2184fddc220a3de838b2cb190cf7d1408ec99b9f3abc2bde484d0afaad8c`。它仍用旧版号，仅作隔离验证，未覆盖原包或上传制品仓库。
- 对比 `e3f4ec5`，三个引擎签名文件各新增 [draw 重载](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L152)、[bitmapDestination](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L180)、[turnPageWithPreview](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubReading.kt#L106)、图集和媒体接口，三个组件签名文件未变。旧分发包到基线之间的破坏性差异仍然存在。
- 独立桌面工程从解压仓库解析依赖，仅引擎 52 项通过，启用阅读组件 60 项通过，后者包含前者。[图集测试](../integration/consumer/src/desktopTest/kotlin/GalleryTest.kt)和[媒体测试](../integration/consumer/src/desktopTest/kotlin/MediaTest.kt)覆盖切帧绘制与链接、原视图有效期、多图标题、封面、外链过滤及读取上限。[宿主绘制测试](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt)覆盖双倍密度、出血、分帧合成、高亮、跨章预览与进度提交、取消及重排，也调用归档检查、位置修订与分页缓存配置。
- 两个随包示例均通过桌面 JVM、Android Release、iOS 真机 arm64、iOS 模拟器 arm64 的 Kotlin 编译。首次离线缺少 Android Gradle 插件解析元数据，联网补齐后最终包离线复验通过。独立宿主运行结果见下文。

### 移动端独立引擎实测

从同一解压包的引擎示例创建仓外临时宿主，Android 14 API 34 ARM64 模拟器运行调试 APK，iOS 27 ARM64 模拟器运行 Kotlin/Native 调试可执行文件。使用两章中文 EPUB，验证首屏文字、200 × 100 比例块、80 × 80 图片目标矩形、背景像素、离屏位图非透明像素、预览回弹、确认跨章、320 × 480 与 480 × 320 重排、关闭后按 CFI 重开，两个平台均通过。图集和媒体交互只在独立桌面工程验证。未验证 API 24 真机、iOS 真机、系统旋转事件和阅读组件的移动端手势。

首次 Android 14 开书在 `PageComposer.endBlock` 触发 `NoSuchMethodError`。编译 SDK 36 会将可变列表的 `removeLast()` 绑定到 [Android 15 新增的 Java 集合方法](https://developer.android.com/about/versions/15/behavior-changes-15#openjdk-api-changes)。改用 `removeAt(lastIndex)`，保留 Kotlin `ArrayDeque` 自身的出队操作。用 [AAR 检查工具](../tools/check_android_sdk.py) 和 JDK 17 的 `javap` 对比两个包，修复前引擎有 7 处直接调用，本次候选包引擎 1,210 个类与组件 118 个类均无命中。该检查只覆盖列出的集合方法，仍需执行 Android Lint 和低版本运行测试。

### 图片与比例布局

[普通块](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/BlockAspectRatioTest.kt)与[图片](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/BlockImageGeometryTest.kt)的回归使用 Chrome 159 的实测尺寸。宽 120、比例 2 的普通块空时高 60，放入高 100 的子块时默认撑至 100，指定 `min-height:0` 时仍为 60。含 4 像素内边距和 2 像素边框的边框盒图片，宽 80、指定比例 2 时内容框为 68 × 28。图片的 `auto 2` 优先使用固有比例，缺少固有尺寸时才用 2。作者指定的自动尺寸优先于 HTML 宽高提示。分页仍按可用版心缩放超大图片。

[宿主位图目标矩形](API使用指南.md#在宿主画布上单独绘制图片)已验证留白、裁剪、缺图和整页纸面适配。示例见 [ImageApiTest](../integration/consumer/src/desktopTest/kotlin/ImageApiTest.kt) 和 [PageDataTest](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L153)。本轮未验证所有弹性布局、表格及绝对定位下的比例传递。

### 样式与耗时的验证范围

用 Chrome 159 对照根字号、混合百分比计算、背景、变换、裁剪、透明度、六种方向的逻辑定位和颜色语法。回归用例见 [CssCalculationTest](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssCalculationTest.kt) 和 [CssColorTest](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssColorTest.kt)。这些用例只验证选定属性和参照盒，不能证明整本书在不同字体和平台上逐像素相同。[多看扩展](多看扩展兼容性.md)单独列出降级行为。

桌面 JVM 在颜色解析补丁前对比 `e3f4ec5` 和 `1143a27`，两章、600 个中文段落、32 个根变量、360 × 480，每进程预热 6 次后取 15 次中位数。每轮均为 72 页，计时从开书到首次排版或顺序翻完，不含绘制。单位为毫秒。

| 轮次 | 基线首屏 | 新版首屏 | 基线全书 | 新版全书 |
| --- | ---: | ---: | ---: | ---: |
| 1 | 24.24 | 22.05 | 599.76 | 594.07 |
| 2 | 24.26 | 22.07 | 600.21 | 600.31 |
| 3 | 26.14 | 128.83 | 604.35 | 6730.39 |
| 独立复测 | 24.22 | 21.84 | 598.74 | 597.11 |

第三轮异常未在独立复测中重现，原因未定。现有证据不足以承诺全书翻页提速，发布前应在目标设备记录长尾耗时和内存峰值。

单独对比 `e3f4ec5` 和 `e57dc28` 的样式预处理。每章 1,000 个段落，校验每段颜色。每进程预热 20 次、测量 31 次，取三轮进程中位数的中位数。32 个根变量、正文引用一个变量时，耗时从 5.52 降至 3.20 毫秒，单次调用线程分配量从 22,074,672 降至 9,589,968 字节，取消检查回调从 1,305,534 降至 681,556 次。无变量时耗时从 3.50 降至 3.14 毫秒。线程分配量不代表常驻内存。

最终源码使用 `-PportableDesktopTests=true :composeApp:desktopTest` 运行，2,395 项通过，4 项缺少指定样书跳过，涉及表格切片和脚注行高。此前一次运行中，[脚注弹窗测试](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/ReaderFootnoteImageBudgetTest.kt#L221)观察到两个准备阶段的图片持有者，预期为一个。在隔离副本中将下一章预排延迟 1.2 秒后复现。预排与脚注共用准备阶段计数，图片任务结束时预排仍可持有租约。测试改为等待下一章交付末页并归还准备租约后打开弹窗，保留全部断言，相同延迟下通过。

### 后续快照的视口媒体查询

引擎按正文视口应用 [CSS 媒体查询范围语法](https://www.w3.org/TR/mediaqueries-4/#mq-range-context)。宽高支持等值、单侧与双侧比较，比例支持分数和小数。媒体条件中的 `em`、`rem` 以 16 CSS 像素为基准。无单位非零宽高与未知特性取反后也不生效。条件分组最多嵌套 32 层。分页缓存键更新至 v31。

[媒体查询回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/css/ReadingMediaParityTest.kt)覆盖读章保留、横竖屏与嵌套条件。在 Chrome 159 的 360 × 640、640 × 360、360 × 640 三次视口下，12 个中文字符的段落宽度依次为 90、300、90 像素，行数为 3、1、3。[独立宿主](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt)在同一会话内三次排版得到相同结果。隔离 Maven 快照验证仅引擎 53 项、启用组件 61 项通过。桌面回归通过 2,398 项，4 项缺样书跳过，两个库的公开签名检查通过。上述结果独立于前述 ZIP 和模拟器验收。

### 计算长度、行高与字体回退

按 [CSS 计算类型](https://www.w3.org/TR/css-values-4/#calc-type-checking)检查加减两侧的单位，乘除后按最终类型匹配属性。长度不接受纯数字计算结果。无单位行高保留倍率，到子元素重新按字号换算。支持嵌套 `calc()`、带符号数和科学计数法。除零仍沿用引擎的无效值处理，和浏览器对无穷大尺寸的钳制有差异。

依据 [CSS 行盒高度](https://www.w3.org/TR/css-inline-3/#inline-height)，与段落字体样式相同、没有行内替换盒的文字采用首选字体的显式行高。同行回退字形继续参与内容边界和页边裁切。`normal`、不同字号的跨度及图片和行内盒仍走各自的测量路径。正文排版缓存键已更新至 v32，旧分页索引需重建。

- Chrome 159 与 [独立宿主](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt)均测得两个段落为 70 × 30 和 60 × 45 CSS 像素。前者保留被无效乘法覆盖前的宽度，后者继承 1.5 倍行高并按 30 像素字号重算。
- 用相同的思源宋体对照阿文、拉丁文、中文和表情。18 像素字号、1.6 倍行高时，Chrome 每行约 28.797 像素，引擎为 28.8 像素。按此修订 [回退字体](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/FallbackLineHeightC19Test.kt)和[页边裁切](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/PageEdgeTrimC20Test.kt)的文字预期，保留原文、基线、裁边和图片精度断言。
- 在 macOS 单独运行 C19、C20、C23 与 InlineImageMiddleAlignmentTest 共 27 项。与 `0713fa1` 的独立副本对照，两次均通过 14 项，失败 13 项，失败用例和异常消息相同。6 项缺少指定的 `footnote-formats.epub`，7 项旧图片和原子盒高度预期仍与 `a2af760` 引入的占位度量方式冲突。上述专项不计入便携桌面测试。

本次仓外测试包 SHA-256 为 `364e2e9d72cdedd7466b2aa2ab961d25702dd97c455e9027728b0d0765c9f002`。公开签名检查通过，便携桌面测试通过 2,400 项，4 项缺少指定样书跳过。解压后两个独立宿主分别通过 54、62 项，两套示例四个目标编译通过。AAR 集合方法检查覆盖引擎 1,213 个类、组件 118 个类，未命中已知不兼容调用。未用此包复跑移动端模拟器。

沿用上述两章、600 段、32 个变量的 JVM 基准，按 v31、v32、v32、v31 顺序启动四个独立进程。每次预热 6 次，测量 15 次取中位数。四次均为 72 页。v31 的全书顺序翻页为 594.17 和 582.28 毫秒，v32 为 548.23 和 553.81 毫秒。首屏从 22.67 和 21.55 毫秒变为 23.81 和 21.99 毫秒。这个样本的顺序翻页用时减少约 6%，首屏未改善。未测移动设备内存峰值。

### 行内对齐、上标脚注与宿主自绘

排版缓存 v33 至 v35 依次调整顶底对齐、父字号和嵌套基线。宿主应重建旧分页索引，跨重排恢复阅读位置时使用 CFI。分页与命中共用引擎产出的几何信息，宿主可以保留默认绘制，也可以读取页面数据自行绘制。翻页预览期间由宿主决定回弹或提交。

- 依据 [CSS 行盒高度](https://www.w3.org/TR/css-inline-3/#inline-height)，先合并基线对齐的内容，再为顶底对齐盒分配额外高度。Chrome 159 使用思源宋体、18 像素字号和 1.6 倍行高时，50.25 像素的顶对齐图片保留正文基线 22 像素，与 35 像素的基线图片同行时基线为 35 像素。对照浏览器修订前述 7 项旧高度预期，保留图片绘制、点击和 CFI 检查。
- [正文和表格测试](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/InlineBaselineParityTest.kt)覆盖嵌套上标、改色和位移相消。双层上标在 Chrome 中偏移 −12.96875 像素，引擎为 −12.98 像素。16、18、22 像素字号下，上标图片所在行与浏览器的高度差均小于 0.5 CSS 像素。`middle` 仍通过父字号和 `font-size-adjust` 或默认比例估算 x 高度。
- [图片居中测试](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/InlineImageMiddleAlignmentTest.kt)中两项合成 EPUB 用例改用生成的 18 × 18 PNG。定向测试 46 项通过。便携桌面测试 2,401 项通过，4 项跳过。缺少指定的 `footnote-formats.epub`，未验证原书坐标。
- 仓外候选包 SHA-256 为 `797e5beb5b5624774fa71dae60fa5def381c4cca59bb3f8e8fa5b10e9a349d84`。公开签名检查通过，独立引擎和阅读组件宿主分别通过 55、63 项，两个示例均通过四目标编译。AAR 检查覆盖引擎 1,215 个类、组件 118 个类，未命中已知不兼容集合调用。
- Android API 34 和 iOS 27 模拟器运行仓外独立宿主，验证图片比例、离屏像素、跨章回弹和提交、横竖屏重排、上标脚注弹窗、图集切帧命中、音频读取限额与关闭后恢复。音频仅使用 3 字节样本检查资源访问，未验证解码和播放。此包仅供隔离验收，未发布。

### 宿主独立绘制装饰

[接入示例](API使用指南.md#单独绘制一个盒子的装饰)使用三个新增方法。复核 Android、桌面和 KLIB 签名，仅增加这三个方法。原有二进制兼容风险仍见上文。

- 依据 [CSS 背景平铺规则](https://www.w3.org/TR/css-backgrounds-3/#background-repeat)，定位区决定起点和尺寸，绘制区决定裁剪范围。[背景像素回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/AuthorBackgroundLayersTest.kt)以 60 × 60 像素内容、10 像素内边距、负偏移渐变和重复位图验证，四个采样点与 Chrome 一致。背景专项通过 76 项，另 3 项因缺少指定的 28 章样书无法执行。便携桌面测试另计，通过 2,402 项、跳过 4 项。
- 仓外候选包 SHA-256 为 `73fa959b60a5e1b36a57b43bb5da3835a0e6561f9eb29ed943404bcdc6d11d9e`。公开签名检查通过。[独立宿主](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt)两种依赖方式分别通过 56、64 项。两个示例均通过四目标编译。阅读组件示例首次编译遇到 Gradle 守护进程元空间耗尽，使用新进程和原配置离线重跑通过。AAR 检查覆盖引擎 1,215 个类、组件 118 个类，未命中已知不兼容集合调用。
- Android API 34 和 iOS 27 模拟器在独立画布上依次绘制绿色渐变、红色边框和蓝色轮廓，验证三处颜色及未选盒子的透明度。沿用上一轮脚注、图集、音频限额和阅读恢复验证。未验证真机或全部祖先变换组合。

### 重复背景的定位方向

[CSS 背景重复规则](https://www.w3.org/TR/css-backgrounds-3/#background-repeat)要求先确定尺寸与位置，再沿重复轴铺满绘制区。Chrome 159 中，24 × 24 的非对称瓦片偏移 (6, 10) 时，覆盖左上角的瓦片从 (−18, −14) 开始。旧阅读器参考值 (−6, −10) 会反转偏移。改用浏览器相位后，位图、渐变和浮点网格专项从 7 项失败变为 22 项全部通过，覆盖整纸、普通块、正负偏移、单轴重复和多密度采样。28 章外部样书的重复网格预期也按 CSS 更新，尚未取得原书复验。

### 整页绘制中的装饰回调

- 公开签名仅新增 `EpubPagePaint.withDecorations` 及 JVM 默认参数入口。新对象沿用原有文字测量和配色结果。未设置回调的步骤直接使用默认绘制。回调替换整个步骤，包括该步骤自身的圆角、背景层和阴影。宿主应按需选择保留哪些步骤。
- [独立宿主像素验证](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt)覆盖平移、纸面边距、父级裁剪及半透明合成。宿主替换红底，保留蓝框并跳过轮廓，验证回调顺序、裁剪区外像素与原绘制对象互不影响。Android API 34 与 iOS 27 模拟器另验证整页替换渐变、跳过边框和轮廓、保留其他盒子的底色。未验证真机及全部滤镜组合。
- 仓外包 SHA-256 为 `4c3f478241fc7748b3835b5c64117a1aa5902570ac2edd9fb9fe1141079acae7`。便携桌面测试通过 2,402 项，4 项跳过。独立引擎与组件宿主分别通过 57、65 项。首次组件验证暴露旧测试仅按页号选择回位切片，在相邻章预加载后出现重号，已按正式组件的章节与页号组合修订测试。两套示例通过四目标编译，AAR 扫描 1,215 和 118 个类，未命中已知不兼容集合调用。

### 重绘分配与图集配色

[页面绘制计划](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderPage.kt#L639)随页保留文字裁剪、浮动底色判断和组变换矩阵。首次准备计划承担这部分计算。单次配色复用相同文字来源的对比度结果，保留作者显式字色与普通主题分别计算。可见图集帧也参与装饰处理，[切帧测试](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GalleryPaginationTest.kt)检查多看红色波浪线和标准蓝色下划线的实际像素及隐藏帧不串色。

在 macOS、JDK 17 上，以独立 JVM 按 `7e80161`、新版本、新版本、`7e80161` 顺序复测。同一宿主生成两章 EPUB，首章逐段编号，每段一行，字号 16、行高 1.5 倍、视口宽 360 CSS 像素。整页准备白底黑字配色后复用绘制对象和离屏位图。每个场景预热 10 组，测量 15 组取中位数，下表取两个进程中位数的平均值。分配量由 JVM 线程分配计数器测量，单位为字节。

| 场景 | 单次准备配色耗时（微秒） | 配色分配量 | 单帧重绘耗时（微秒） | 重绘分配量 |
| --- | ---: | ---: | ---: | ---: |
| 18 段普通正文 | 1,556 → 1,531 | 492,404 → 416,490 | 134 → 133 | 1,904 → 1,904 |
| 72 段分别平移 | 6,060 → 5,805 | 2,033,218 → 1,723,946 | 481 → 480 | 25,002 → 13,482 |
| 72 段平移和波浪线 | 6,304 → 6,378 | 2,496,818 → 2,188,794 | 5,705 → 5,708 | 39,978 → 29,610 |
| 72 段普通正文 | 5,850 → 5,835 | 2,000,338 → 1,727,938 | 525 → 535 | 6,626 → 6,626 |
| 72 段保留作者字色 | 54.7 → 26.7 | 109,034 → 28,922 | 561 → 532 | 4,898 → 4,898 |

五组输出逐像素计算的 CRC32 均与改动前一致。配色分配量下降 12% 至 73%，平移样本的单帧分配量下降 46%。重绘耗时有升有降，普通长页增加约 1.7%。该实验未测首次开书、首次绘制、原生图形内存或真机峰值，不能据此推断设备帧率。

本轮仓外包 SHA-256 为 `763ef442cf2a73be1fad24ad72233062327c56f15fc11352c666fa7f30b41d2d`。公开签名检查通过。便携桌面测试通过 2,403 项，跳过 4 项。80 项绘制定向测试通过。另行运行的非便携绘制专项中，7 项因缺少 `footnote-formats.epub` 和 `mixed-fonts.epub` 无法验证。独立引擎和组件宿主分别通过 57、65 项，两套示例均通过四目标编译。AAR 检查覆盖 1,216 和 118 个类，未发现已知不兼容集合调用。Android API 34 和 iOS 27 模拟器均验证了切帧后的红色多看波浪线和绿色标准下划线，图集区域中只出现当前帧的装饰色。

### 变换、裁剪与宿主点击

[点击与选区](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/position/PageGeometry.kt)复用绘制组的矩阵和裁剪路径。点击从祖先到子元素逆变换，范围从局部向外映射。排版行框、原始图片框、CFI 和滚动流高不变。透明度为零的内容仍可命中，折叠到零面积的变换无法命中。高亮接口仍返回轴对齐矩形，旋转或裁剪后的矩形内可能包含透明区域。链接与媒体须按触点判断。

Chrome 159 对照页用 `elementFromPoint` 验证了以下场景。18 × 25 的链接经父级平移和自身 1.5 倍缩放后，左上角为 (100, 40)，宽高为 27 × 37.5，原位置不再命中。60 × 20 的图片框旋转 45° 后包围框宽约 56.57，中心命中，空角不命中。圆形裁剪外和 `scale(0)` 的内容不响应。同一矩形沿同方向绕两圈时，默认填充保留内部，`evenodd` 排除内部。[位置回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/position/PagePositionTest.kt)覆盖这些几何条件。

Android API 34 模拟器上，矩形多边形仅调用 `close()` 时，`PathHitTester` 漏判了位于 (135, 13.3) 的平移上标脚注。显式连回起点后同一点通过检测。独立桌面宿主另行验证了[分页和滚动链接](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L73)以及[图集切帧后的跨章跳转](../integration/consumer/src/desktopTest/kotlin/GalleryTest.kt#L68)。

本次隔离包 SHA-256 为 `306c21f5aa25b2113abb6a52716c2001ad714f702241e3e0fb3dd22d2e7ccf16`。公开签名检查通过。便携桌面测试通过 2,409 项，因缺少指定的表格书及字体配置、脚注样书输入跳过 4 项。另跑的 127 项定向测试全部通过。解压后独立引擎与组件宿主分别通过 59、67 项，两套示例均完成四目标编译。两个 AAR 分别检查 1,218 和 118 个类，未发现已知不兼容集合调用。Android API 34 与 iOS 27 模拟器使用同一包，均验证了圆形裁剪内外点击、平移前后脚注响应、图集切帧取色和音频读取限额。尚未在真机复核。

### 选区与点击的开销

[范围定位](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/position/PagePosition.kt)先按原文片段和折叠空格的其他来源筛选，再为相交字簇取框。常见中英文单码元行省去字簇切分。复杂横排沿平台字簇边界顺序推进，竖排使用已有字形。点击只为命中的字形构建原文位置。[CFI 解析](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/position/ChapterCfiIndex.kt)每个端点只解析一次，仍校验包、节点、断言、偏移和顺序。

用同一桌面宿主分别加载 `f803438` 与本轮解压包的引擎，按旧、新、新、旧顺序启动独立 JVM。macOS、JDK 17，字号 16，行高 1.5 倍，视口宽 360 CSS 像素，单长行压力样本宽 9,500。每组预热 10 轮，计时 15 轮取中位数，再平均两个进程的中位数。短选区用中间行内跨度为 5 个 UTF-16 码元的范围 CFI，整页用首尾 UTF-16 偏移，点击取短选区首字中心。表中耗时为单次调用的微秒数，分配量为 JVM 线程分配字节数。

| 样本 | 短选区耗时 | 短选区分配量 | 整页取框耗时 | 点击耗时 |
| --- | ---: | ---: | ---: | ---: |
| 20 行中文 | 303.4 → 16.1 | 123,488 → 9,016 | 301.3 → 211.2 | 5.6 → 2.0 |
| 72 行中文 | 1,036.6 → 9.8 | 418,176 → 10,048 | 1,050.2 → 724.6 | 5.3 → 1.5 |
| 24 行含组合字符、表情与粗体 | 541.4 → 14.4 | 160,800 → 9,680 | 546.2 → 524.8 | 6.0 → 6.0 |
| 516 个码元的单长行 | 377.4 → 15.9 | 165,578 → 7,682 | 373.2 → 304.5 | 346.1 → 280.1 |

四组逐字节比较范围 CFI、两种取框结果的四边坐标、各框中心命中的 CFI 和章内偏移，结果一致。混排行点击耗时基本不变。单长行末端点击仍会顺序查找前面的字形。这里仅测已排好页面的查询，不代表排版、整书搜索或移动设备的耗时。

仓外包 SHA-256 为 `6a9c98f2dc594fab2272ad1c05147eb3ce3098c431911815db7a6c7ac5e2067b`。公开签名检查和两套示例的四目标编译通过。便携桌面测试通过 2,410 项，缺少指定表格书、字体配置或脚注输入跳过 4 项，另跑的 195 项定向测试全部通过。独立引擎与组件宿主分别通过 60 和 68 项，覆盖[跨节点选区](../integration/consumer/src/desktopTest/kotlin/SourceRangeTest.kt#L39)。两个 AAR 分别检查 1,216 和 118 个类，未发现已知不兼容集合调用。Android API 34 和 iOS 27 模拟器均验证了跨节点范围保存和恢复、组合字符与表情内部取框和点击，另有[制表符展开回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/position/PagePositionTest.kt#L74)。

### 重叠目标与点击穿透

按 [CSS UI 4 的 pointer-events 定义](https://www.w3.org/TR/css-ui-4/#pointer-events-control)，HTML 元素默认允许点击，`none` 由子元素继承，后代可显式用 `auto` 恢复。级联时记录禁用的原文路径，分页、滚动、位图回填和图集切帧沿用同一份结果。已有范围的高亮不依赖点击资格。此实现仅面向引擎能定位到原文的目标，不模拟背景遮挡、事件冒泡、键盘焦点或 SVG 专用取点规则。

Chrome 159 用 `elementFromPoint` 对照了九种叠放场景。两个同级定位元素重叠时，高层在前，同层取后绘制的目标。上层透明度为零仍接收点击，裁剪范围外和 `pointer-events: none` 处命中下层。上层的子元素恢复 `auto` 后，只有该子元素重新接收点击。低层父组的子元素即使为 `z-index: 8`，也不会盖过父组外的高层图片。

[绘制与命中回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/OverlapPaintTest.kt#L228)包含修改前失败的三项测试，校验像素、原文路径和滚动范围。[独立宿主](../integration/consumer/src/desktopTest/kotlin/MediaTest.kt#L75)验证脚注与音频封面重叠时，点击上层链接打开脚注，点击旁边禁用响应的文字则得到下层音频。另测[图集切帧](../integration/consumer/src/desktopTest/kotlin/GalleryTest.kt#L107)后恢复点击并跨章导航。

沿用上一节四个非重叠样本，与 `0cc6ef1` 交替复测。矩形、CFI 和偏移逐字节一致。四组点击耗时依次为 2.0 → 1.9、1.5 → 1.5、6.1 → 5.8、286.9 → 282.1 微秒。72 行样本单次点击分配量由 712 增至 792 字节，其余三组分别下降 200、132 和 16 字节。这些数据未覆盖大量重叠元素或移动端分配量。

隔离包 SHA-256 为 `860eaf171c538ea2ba0788f6f939974f05febf11e97f8ccb1ea13b713cfef1a2`。公开签名检查通过。便携桌面测试通过 2,413 项、跳过 4 项，定向测试通过 251 项、跳过 3 项，跳过项缺少指定的样书或字体配置。独立引擎与组件宿主分别通过 62、70 项，两套示例均完成四目标编译。两个 AAR 分别检查 1,217 和 118 个类，未发现已知不兼容集合调用。Android API 34 和 iOS 27 模拟器均验证了脚注与音频封面重叠时的点击穿透、裁剪、多看图集和原文选区。

### 预览期间的双页标注

相对 `22278e7`，三个引擎 Kotlin 签名文件各新增两个 `EpubPageData.boundsForRange` 重载，组件无变化。快照复用已就绪的章节 CFI 索引。Kotlin 的 `internal` 构造器不在这些签名文件内。桌面产物用 `javap` 对比可见该构造器增加了索引参数，直接调用旧内部构造器的 Java 二进制会失效。宿主从 `page.data`、`slice.data` 或翻页回调取数据。

[独立宿主绘制测试](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L314)在双倍密度、带边距的画布上对照两页的标注像素，验证回弹时不保存进度、确认只保存一次。同章下一页使用非零章内偏移，跨章时原章范围在目标页返回空列表。另测滚动切片和多看图集切帧。

[纯引擎示例](../sdk/examples/engine/src/commonMain/kotlin/Read.kt)从解压包运行。双章样书的半程帧左半与原页左半、右半与目标页左半逐点相同，360 × 480 个像素全部吻合且两种高亮均可见。单页书只生成首帧，省略输出目录时仍可在终端阅读。两份示例和指南的翻页代码均通过桌面、Android、iOS 设备和模拟器 arm64 编译。

隔离包 SHA-256 为 `ab67a52fec9819d03b4f62eaf1fad9a62aa2c3a77240223ce3b2927342de826f`，沿用临时坐标，仅供本地验收。公开签名检查通过。便携桌面测试通过 2,413 项、跳过 4 项，独立引擎与组件模式分别通过 62、70 项。Android API 34 与 iOS 27 模拟器均验证跨章预览、目标页按偏移与 CFI 取框、回弹和提交。未验证物理设备。

### 现代颜色、渐变与投影

对照 [CSS Color 4 的预定义色彩空间](https://www.w3.org/TR/css-color-4/#color-function)、[缺失通道](https://www.w3.org/TR/css-color-4/#missing)、[渐变色标语法](https://www.w3.org/TR/css-images-3/#color-stop-syntax)和[投影函数](https://www.w3.org/TR/filter-effects-1/#funcdef-filter-drop-shadow)，复核了文字、渐变、边框和投影共用的颜色解析。Chrome 159 的 Canvas 对半强度线性光通道返回 188。现代函数里的 `none` 用零值绘制，旧式逗号语法不接受该值。白度和黑度之和超过 100% 时按比例归一，例如 `hwb(0 180% 30%)` 得到 `#dbdbdb`。[颜色测试](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssColorTest.kt#L31)与[色标回归](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/GradientCssTest.kt#L30)覆盖转换与无效声明回退。

Chrome 使用 sRGB 输出，在 1、2、3 倍密度下对照[整纸渐变](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GradientBackgroundLayerTest.kt#L43)。左半绿色取样一致。右半为 `color(srgb-linear 0 0 .5)`，Chrome 在 100 × 100 CSS 像素的区域内交替输出 187 和 188，引擎固定为 188。[投影像素](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/FilterPaginationTest.kt#L79)覆盖省略颜色、当前色和独立色。浏览器不执行多看私有属性，[多看填色](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/css/CssAliasParityTest.kt#L13)独立验证取首色。尚未覆盖广色域、缺失通道的跨色标插值和渐变文字的逐像素绘制。

以 `f2ef500` 为基线，桌面 JVM 17 交替启动新旧进程各三次。每组预热 20 批，测量 31 批，每批调用 `parseCssDeclarations` 1,000 次。取各批单次耗时与线程分配字节数的中位数，再取三次进程的中位数。十六进制短色值全部枚举，六位和八位色值各抽样 65,536 个，新旧均与独立展开的 ARGB 结果一致。下表只衡量声明解析，不代表整书耗时。

| 输入 | 单次耗时，纳秒 | 单次分配，字节 |
| --- | ---: | ---: |
| 正文、背景与边框三条十六进制颜色声明 | 2,261 → 1,816 | 6,168 → 3,664 |
| 四色标线性渐变，含双位置、RGBA 和 HSL | 8,630 → 5,459 | 29,968 → 9,416 |
| 含 RGBA 颜色的投影 | 2,579 → 2,058 | 7,816 → 4,928 |
| 多看渐变填色，带角度和 RGB 首色 | 1,564 → 1,250 | 2,240 → 2,144 |

本次 Kotlin 公开签名未变。桌面 JAR 的 `javap` 对比显示，历史包的 Kotlin 内部函数 `CssValuesKt.cssFilters` 在 JVM 字节码中改为返回含当前色位置的声明对象。直接调用该内部函数的 Java 二进制无法沿用。通过引擎排版或组件接入的宿主无需调用它。

隔离包 SHA-256 为 `f8843a068408a49af841b6584cc9732fd2ff64a700d3ee5892cbc12b67823aaf`，未对外发布。便携桌面通过 2,422 项，另有 4 项缺少表格或脚注样书配置。样式、渐变与滤镜定向测试通过 327 项，已包含在便携套件内。独立引擎与组件宿主分别通过 62、70 项。示例通过四目标编译。Android 两个 AAR 分别检查 1,218 和 118 个类，未发现检查脚本所列的集合兼容问题。Android API 34 与 iOS 27 模拟器均验证现代色带、边框和多看图集装饰色。

### 横排渐变字和桌面等宽字体

宿主仍可只依赖引擎。使用 `EpubPageData.preparePaint` 后按需绘制，或保留 `textSlices` 中原生排版结果的画刷。仅提取纯色再绘制会丢失渐变。墨水屏模式根据局部底色选择黑白文字，切换配色不改变 CFI 和选区。见[宿主滚动与重绘](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L486)和[绘制与命中测试](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt#L44)。

按 [CSS Backgrounds 4 的文字裁剪规则](https://drafts.csswg.org/css-backgrounds-4/#valdef-background-clip-text)验证单层纯色和线性渐变。Chrome 159 强制 sRGB，在宽 240 CSS 像素、字号 24、行高 32 的样本中，标准与 WebKit 前缀两段的蓝色起点都是 120。桌面引擎在 1、2、3 倍密度下结果相同。两端对齐将首行单独塑形时，原先会把色带起点移至 115，修复后仍为 120。另用纵向渐变验证软换行与跨页。浏览器与系统字体的字宽、边缘像素仍有差异。图片、多层背景、半透明叠色、嵌套和跨行行内分片、装饰遮罩都不在本次一致性结论内。

多看线性渐变填色按[仓内用例](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/css/CssAliasParityTest.kt#L13)和上述标准效果适配。查阅[制书技巧](https://www.jianshu.com/p/ce7fa8b83da8)及[制书模板](https://github.com/Eninix/sigil-template)，未找到原厂对该属性的渐变定位规则，未做多看客户端对照。竖排及非线性渐变字回退至首色。

[Compose 1.9.3 源码](https://repo.maven.apache.org/maven2/org/jetbrains/compose/ui/ui-text-desktop/1.9.3/ui-text-desktop-1.9.3-sources.jar)中，SkiaParagraph 按段尺寸定位画刷。引擎对行内渐变按实际文字范围重测，对独立重排的渐变行按段落原点校正。普通文字不会因此重测。复用上节的声明解析基准，比较 `4099e30` 与本次代码。三轮中位数显示，多看线性渐变由只取首色改为解析完整色带后，每次从 1,238 增至 1,721 纳秒，线程分配从 2,144 增至 3,760 字节。这组结果仅反映单条声明的解析成本。

桌面 `monospace` 和 `DK-CODE` 使用 Compose 的等宽字体候选顺序，保留书内匹配和后续中文回退。见[字形对照](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/DesktopBookFontsTest.kt#L105)和[独立宿主取框](../integration/consumer/src/desktopTest/kotlin/FontTest.kt#L16)。换行位置可能改变，布局指纹升至 v36。升级后不复用旧章节分页索引，按原文 CFI 恢复。

隔离包 SHA-256 为 `66fbfbc7dede884d62427fdb28fc71363ce71c51f37227d2757dc365575392f4`。公开签名检查通过。便携桌面通过 2,430 项，另有 4 项缺少表格或脚注样书配置。独立引擎与组件宿主分别通过 64、72 项，两个示例均通过 Android、桌面、iOS 设备和模拟器目标编译。两个 AAR 分别检查 1,221 和 118 个类，未发现检查脚本所列的不兼容集合调用。

Android API 34 和 iOS 27 模拟器使用同一份 EPUB，分别验证标准、WebKit 和多看行内渐变字。标准样本首行在两端分别检出 389 和 304 个纯红像素、294 和 260 个纯蓝像素，切换墨水屏后纯红纯蓝均为零，白字仍可见。验证使用仓外解压包，未覆盖历史分发文件，未对外发布。

### 行内渐变跨样式、换行和翻页

[行内渐变定位](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/InlineGradient.kt)以声明所在元素区分色带。根据 [CSS Fragmentation 3 的分片规则](https://www.w3.org/TR/css-break-3/#valdef-box-decoration-break-slice)，默认按父级文字方向拼接，显式 `clone` 时每行重新起算。加粗、改色和嵌套元素占用外层色带的宽度。同样式的相邻元素各自起算。多看填色沿用该规则，尚未在多看客户端验证。

Chrome 159 与解压后的桌面引擎均使用 Menlo、24 像素字号、32 像素行高、240 像素行宽及红蓝各半的线性渐变。七组样本包括加粗、开头改色、相邻元素、强制换行、自动换行、嵌套渐变和逐行复制。每个父级方向 108 个字形，分别在 1、2、3 倍密度对照纯红、纯蓝、纯绿像素最多的颜色，648 次主色判断一致。对照范围限于这组拉丁字母和明确的断行条件，未覆盖混合双向字形、抗锯齿边缘、首字下沉绕排或任意渐变角度。见[绘制回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt#L78)。

[独立宿主预览](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L518)使用八行同一个多看渐变元素，前四行在当前页，后四行在下一页。前一隔离包在当前页错误绘制蓝色。新包验证当前页仅有红字、预览页仅有蓝字，两页均可按原文取框，取消预览后当前页绘制与阅读位置不变。宿主继续使用现有的 `turnPageWithPreview` 和 `preparePaint` 即可。

正文收集基准对比 `a8d944b` 和本次解压包。每次向 `InlineContent` 写入 2,048 个汉字并调用 `finish`，校验原文与样式范围数。每个版本三个 JVM 进程交替执行，每进程预热 20 轮、测量 31 轮，每轮 120 次，取进程内中位数后再取三次中位数。数据仅覆盖收集和合并样式，不计 ZIP 解压、样式计算、文字塑形、分页和绘制。

| 正文样式 | 每次耗时，纳秒 | 每次线程分配，字节 |
| --- | ---: | ---: |
| 单一样式 | 39,628 → 14,175 | 77,888 → 45,144 |
| 32 段交替常规与粗体 | 36,111 → 13,215 | 87,176 → 54,432 |

普通正文不再为查找渐变遍历全部跨度。含行内渐变的段落按最终断行计算每个元素的范围和画刷原点，仍需为变更画刷的文字重测。复用整段布局的多行共享重测结果。

隔离包 SHA-256 为 `d67ba5004bce7b33f352c4bb70f820b2cf0664e6d0951102bb5a70ff57614b2c`。公开签名检查通过，桌面通过 2,434 项，另有 4 项缺少表格或脚注样书配置。189 项定向测试包含在桌面结果内。独立引擎和组件宿主分别通过 65 和 73 项。两个示例均通过四目标编译，两个 AAR 分别检查 1,225 和 118 个类，未发现脚本所列的集合兼容问题。Android API 34 和 iOS 27 模拟器对同一份标准、WebKit 与多看样本逐字检查，84 个字在普通模式下均为预期主色，墨水屏模式下均为白字。未发布或替换旧包。

### 在原图层替换图片

[图片回调](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L122)复用原页的排版、配色、装饰回调和命中。返回 `true` 跳过默认绘制，返回 `false` 保留已经画出的内容并继续默认绘制。隐藏不会阻止图片加载或取消命中。投影和本体分开绘制，同一张图在一帧内可能多次进入回调。宿主应在回调外加载资源，不保存画布引用。

[五项独立宿主测试](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L122)覆盖行内图替换与回退、缺图和装饰组合、滚动切片的投影、整页图预览回弹和多看图集切帧。解包后的引擎示例用一份首章含缺图的书输出三张 360 × 480 帧，当前页和翻页中间帧均有 1,881 个占位灰色像素，下一页为零。Android API 34 和 iOS 27 模拟器各自绘制两张图，保留第一张的默认绘制，接管第二张。平移后圆形裁剪区内的中心像素为替换色，外角没有染色。

与 `a6624f3` 相比，Android、桌面和 iOS 合并的引擎签名各新增一个 `withImageRenderer`，组件三份签名不变。前一开发包的桌面宿主测试类未经重编译，在前后两个隔离包上各通过 73 项。此结果只覆盖相邻开发包已测试的桌面调用，首版 `0.1.0` 的翻页接口仍有二进制不兼容问题。

本轮隔离包 SHA-256 为 `1d5e30b62f42d16ef32f8a2cc507de7496b6f401182bd61a3cdd85273884b32e`。公开签名检查通过，桌面通过 2,434 项，缺少样书配置跳过 4 项。解包后的独立宿主仅引擎通过 70 项，启用阅读组件通过 78 项，后者包含前者。两个示例均通过四目标编译。两个 AAR 分别检查 1,225 和 118 个类，未发现脚本所列的不兼容调用。未发布或覆盖旧包。

### 重复渐变、色标越界与平铺开销

[绘制实现](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderGradient.kt#L339)按 [色标修正规则](https://www.w3.org/TR/css-images-3/#color-stop-fixup)保留负位置，先修正倒序色标，再均分未定位的中间色标。重复时按首末位置之差取得周期。线性渐变平移画刷起点，径向渐变从圆心对应的颜色开始衔接前后两个周期。零周期采用 Chrome 159 实测的末色，与[规范规定的平均色](https://www.w3.org/TR/css-images-3/#repeating-gradients)有差异。

在 Chrome 159.0.8154.108 和解包后桌面引擎中绘制同一组 16 个 240 × 20 CSS 像素的背景，覆盖首色标正负偏移、重复边界、负值与超过 100% 的位置、缺省位置、零周期以及圆形径向渐变。逐像素比较 RGB 通道，任一通道差值超过 2 记一次。与 `e5917a0` 的开发包对比如下。

| 画布密度 | 比较像素数 | 修复前超差 | 修复后超差 | 修复后最大通道差值 |
| --- | ---: | ---: | ---: | ---: |
| 1 倍 | 76,800 | 45,015 | 0 | 1 |
| 2 倍 | 307,200 | 180,246 | 0 | 1 |
| 3 倍 | 691,200 | 405,496 | 0 | 1 |

[背景回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GradientPaintTest.kt#L33)另外检查圆心落在突变边界、所有径向色标均为负数的情况。[渐变字回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt#L568)对照标准与多看写法，未验证多看客户端。[独立宿主](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L554)分别通过背景对象与整纸对象绘制，检查四行内 960 个位置。浏览器对照未覆盖半透明叠色、过渡提示和非正方形盒子的对角方向关键字。

同一背景层的所有瓦片在一次绘制中复用画刷。桌面 JVM 17 用 240 × 320 的离屏画布反复绘制同一份已配色的页面。平铺使用 12 × 16 的瓦片，每帧 400 块。两个解包版本各启动三个进程，每进程预热 12 轮、测量 21 轮，单块每轮 35 帧，平铺每轮 8 帧。先取轮次中位数，再取三个进程的中位数。四组前后帧像素数组的哈希值各自相同。线程分配不含原生内存，数据不含开书、排版和首次准备配色。

| 背景 | 每帧耗时，纳秒 | 每帧线程分配，字节 |
| --- | ---: | ---: |
| 单块线性 | 80,575 → 79,680 | 1,528 → 1,176 |
| 平铺线性 | 634,953 → 385,463 | 333,344 → 1,120 |
| 平铺径向 | 464,739 → 265,213 | 381,344 → 1,112 |
| 平铺圆锥 | 806,974 → 648,484 | 330,144 → 992 |

隔离包 SHA-256 为 `585b75f13828705a07e53642012038bde6ca5ab77bf7744e82593d00c3e2392e`。六份 Kotlin 公开签名未变。桌面用 `javap -public -s` 对比引擎主包的 114 个类和阅读组件的 114 个类，输出均与上一开发包一致。历史包中的 Kotlin 内部方法 `ReaderGradientKt.drawReaderGradient`、`resolveGradientStops` 和内部类型 `ResolvedGradient`、`ResolvedGradientStop` 已移除。直接调用这些 JVM 入口的 Java 宿主需要改用 [`EpubBackground.draw`](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L232) 或 `EpubPagePaint.draw` 后重新编译。

桌面通过 2,438 项，缺少冻结的表格和脚注样书跳过 4 项。独立宿主仅引擎通过 71 项，启用组件通过 79 项。两个示例均通过四目标编译。两个 AAR 检查 1,224 和 118 个类，未发现脚本所列的不兼容调用。Android API 34 和 iOS 27 模拟器均在三种密度下验证正负起点、零周期和径向色带。未发布或替换旧包。

### 对角方向与半透明字形背景

[对角方向](https://www.w3.org/TR/css-images-3/#linear-gradient-syntax)要求渐变线垂直于相邻两角的连线。引擎保留关键字语义，在绘制时使用实际渐变区域的高度和宽度作为方向向量两个分量的绝对值。见[宽矩形与固定角度对照](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GradientPaintTest.kt#L211)和[标准与多看渐变字](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt#L579)。

Chrome 159.0.8154.108 和解包后的桌面引擎绘制同一组 16 条 240 × 20 CSS 像素的背景，包括四个对角方向、45 度和 135 度、突变色标、重复色带、透明与半透明色标。以任一 RGB 通道相差超过 2 计为超差。与 `4e02a6f` 的隔离包相比，1、2、3 倍密度分别从 28,831、115,175、259,223 个超差像素降至零。总计 1,075,200 个像素，最大通道差值为 1。固定角度和独立的半透明背景在旧版已有正确结果。

[文字裁剪](https://drafts.csswg.org/css-backgrounds-4/#valdef-background-clip-text)限定背景的可见区域。对于横排纯色和单层线性渐变，引擎按作者底色、渐变、文字前景的顺序做[源覆盖合成](https://www.w3.org/TR/compositing-1/#porterduffcompositingoperators_srcover)，保留剩余透明度。级联时计算色标，子元素改色时复用原始字形背景。见[普通属性、WebKit 写法、子级换色和墨水屏](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt#L590)及[宿主在预览期间切换纸色并取消翻页](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L575)。

文字对照使用黑白底、10 行 Menlo 字母、24 像素字号和 32 像素行高。每行在四个相同的文字内部区域统计出现最多的非底色，避开相邻字色的交界。三种密度共 120 处主色，旧版 96 处超差，修复后全部与 Chrome 一致。按与底色反差最大的像素复核时，3 倍密度有 3 处通道相差 4。当前将颜色合成后一次绘制字形，与浏览器分层绘制的抗锯齿边缘仍会有差异。未覆盖图片和多层背景的字形遮罩、竖排、强调符号或复杂双向文字。

合成到不透明底色时，[八位通道](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssColor.kt#L16)按整数权重计算。对解包后的桌面引擎穷举 256 个透明度、256 个前景通道值及 256 个不透明底色通道值，共 16,777,216 组，输出与 Compose `Color.compositeOver` 一致。底色有透明度时仍用 Compose 合成。仓内[颜色回归](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssColorTest.kt#L12)覆盖三种底色与全部 256 个前景透明度。

桌面 JVM 17 对比 `4e02a6f` 与本次解包的 `readerPaintBackground`。每组 4,096 对颜色，底色不透明。每版本三个进程，每进程预热 20 轮、测量 31 轮，每轮 32 组。先取轮次中位数，再取三个进程的中位数。三种透明度下前后输出校验值一致。仅测背景颜色合成，不包含开书、排版和画布绘制。

| 前景透明度通道 | 旧版每组耗时，纳秒 | 新版每组耗时，纳秒 |
| --- | ---: | ---: |
| 255 | 40,161 | 3,559 |
| 128 | 43,281 | 11,558 |
| 0 | 42,476 | 3,850 |

隔离包 SHA-256 为 `229ecacc654ad2e35ac471245649d1f496955b6f8f81fdb71d62a9ab6b1e7c8c`。与 `4e02a6f` 对照，六份 Kotlin 公开签名未变，`javap -public -s` 检查引擎主包和阅读组件各 114 个桌面类，输出一致。历史包的 `CssLinearGradient` 在 JVM 上可见额外的四参构造器和内部访问器，Kotlin 反射变化见[历史线性渐变类型的兼容边界](#历史线性渐变类型的兼容边界)。宿主不要直接调用 Kotlin 内部成员。

桌面通过 2,444 项，缺少冻结表格样书跳过 1 项，缺少脚注样书跳过 3 项。独立宿主仅引擎通过 72 项，启用组件通过 80 项。两套示例均通过四目标编译，两个 AAR 共检查 1,342 个类，未发现脚本所列的不兼容调用。Android API 34 和 iOS 27 模拟器分别在三种密度下对照 Chrome 的 2,304 个背景采样点，最大通道差值均为 1。两端各检查 10 行文字在三种密度下的首段字色，均找到与预期差值不超过 2 的字形像素。未发布或覆盖旧包。

### 多看图集预览与类名匹配

[多看画廊示例](https://dongzl.github.io/2020/08/01/32-Duokan-Epub-Specification/)在帧内使用 `img`。引擎对同时包含正文图和背景的帧优先返回第一张有资源路径的正文图，纯背景帧仍可预览。[独立宿主回归](../integration/consumer/src/desktopTest/kotlin/MediaTest.kt#L111)在旧版得到两张背景图，修复后首帧预览与点击返回同一资源，第二帧返回背景图。多图帧的预览只代表其中一张，点击仍按实际位置取图。

Chrome 159 标准模式对 13 组类名分别执行 5 个选择器，[引擎匹配结果](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/css/SelectorParityTest.kt#L80)一致。Android API 34 的旧正则将不换行空格视为分隔符，iOS 27 则保留在类名中。现在两端均按 CSS 空白识别[图集和帧](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GalleryPaginationTest.kt#L212)。可能改变旧书在 Android 的分页，布局指纹升至 v37。浏览器仅用于核对类名匹配，未与多看客户端逐像素比较。

桌面 JVM 17 对比 `e88584e` 与本次解包的图集识别函数。每组 4,096 个普通段落，无类名、单类名、多类名、含相似前缀的类名各占四分之一。每版本三个独立进程，预热 20 轮、测量 30 轮，每轮重复 30 组。先取各进程轮次中位数，再取三个进程的中位数。每组耗时从 363,365 降至 36,770 纳秒，线程分配从 3,072,000 降至 0 字节。仅覆盖图集识别，不含样式计算和整章分页。

- 主仓离线检查六份公开签名，桌面回归通过 2,446 项，缺少表格和脚注样书跳过 4 项。独立宿主仅引擎通过 73 项，含组件通过 81 项。两套示例均编译通过桌面、Android 和两个 iOS 目标。上一版已编译的 80 项宿主测试直接加载新版通过。两份 AAR 分别检查 1,224 和 118 个类，未发现已知不兼容集合调用。
- Android API 34 和 iOS 27 模拟器均验证类名、主图命中、切帧和纯背景预览。Android 首次启动时测试宿主重复执行，另一样书读取出现文件提前结束，单次冷启动复测通过。未验证真机和并发改写书籍。
- 仓外验收包 SHA-256 为 `eeeeefe6b5c68118f39413e30aca343ac1f60a4af5f4a7309530522fed0eedf9`。验证后仅调整随包使用指南，逐文件比对其余内容一致。未发布或覆盖旧包。

### 读取当前帧的排版分片

[galleryPages](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L65)按需包装选中帧已有的排版结果。绘制前即可读取图片、行、文字绘制带、表格、背景和边框。顶层列表的内容不变，图集通过 `EpubGallery.paintOrder` 参与所在组的排序。切帧或更换排版后，从新快照重新取分片。宿主可在同一快照上复用查询结果，避免逐帧创建包装对象。

[分片映射](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubGallery.kt#L24)与页面选区使用同一套图集缩放、裁剪和祖先变换计算。`boundsInPage` 接收分片局部坐标，返回上级坐标中的轴对齐包围框。它不根据矩形推断子元素的 CSS 变换、遮挡关系或透明度。精确点击仍应使用页面或切片的 `hitTest`。图集内部有独立绘制组，单靠排序字段不能重建所有 CSS 合成效果。

- [独立宿主](../integration/consumer/src/desktopTest/kotlin/GalleryTest.kt#L129)验证缩放、手动画布裁剪、指示器留白、分片强制分页、祖先平移和溢出裁剪、章内偏移与 CFI 选区。另覆盖[滚动命中](../integration/consumer/src/desktopTest/kotlin/GalleryTest.kt#L87)和[跨章预览取消](../integration/consumer/src/desktopTest/kotlin/GalleryTest.kt#L219)。
- 对比 `b5a9ec6`，三份引擎签名仅新增 `EpubGalleryPage`、`EpubGallery.paintOrder` 和 `EpubPageData.galleryPages`，三份阅读组件签名未变。桌面主包用 `javap -public -s` 对比无移除项，原有 81 项已编译宿主测试直接加载新包通过。Kotlin 的内部构造器在 JVM 字节码仍可见，宿主应通过页面取得分片。与首版翻页接口的兼容风险仍存在。
- 主仓桌面回归通过 2,446 项，缺少表格和脚注样书跳过 4 项。解包后仅引擎和含组件的独立宿主分别通过 76、84 项。两套示例的桌面、Android 和两个 iOS 目标均编译通过。两份 AAR 分别检查 1,225 和 118 个类，未发现已知不兼容集合调用。
- Android API 34 和 iOS 27 模拟器直接编译[使用指南的取框示例](API使用指南.md#取得图集当前帧的排版)。图集按约 0.357 倍缩放，1、2、3 倍密度下分别核对图片中心替换色和标题选区高亮色，检查图片点击、标题及原帧状态。未验证真机。隔离包 SHA-256 为 `983311ecca6e8dffdac6dbf624feceb9d643206774dcc4789f3bf95985beb9dd`，未发布或覆盖旧包。

### 正文图片的缩放、位置与解码

按 [CSS Images 的对象定位规则](https://www.w3.org/TR/css-images-3/#the-object-position)，图片尺寸确定后再相对内容框定位。即使拉伸到两者等大，仍需保留长度偏移。Chrome 159 忽略三值 `object-position`，同一写法在 [background-position](https://www.w3.org/TR/css-backgrounds-3/#background-position) 中仍可用。见[声明回归](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/ObjectFitCssTest.kt)和[独立宿主](../integration/consumer/src/desktopTest/kotlin/ObjectPositionTest.kt)。

- 在 100 × 50 CSS 像素的白底框中放入 80 × 40 纯红 PNG。12 组写法覆盖正负偏移、远边、百分比、混合计算、继承、重置和无效声明。按 1、2、3 倍密度逐像素比较各内容框。桌面版对照 Chrome 截图的差异由 `bf4863b` 的 192,332 个降至 0，共 840,000 个像素。Android API 34、iOS 27 模拟器按同组 Chrome 红色覆盖矩形检查每个像素，结果也相同。未验证真机、非整数密度或照片插值质量。
- 仅普通流式单图的自动整页判定会让位于作者显式缩放与定位。OPF 显式整页和固定版仍保留原规则。布局指纹升至 v38。多看音视频封面、相对定位、纯图行内盒和采样解码保留原始缩放与偏移。宿主通过 `bitmapDestination()` 取裁剪前的矩形，通过 `contentRect` 取内容框。点击按内容框命中。
- 下表是桌面独立宿主同一张 80 × 40 原图、设备倍率 1、使用 `EpubImageDecodePlan.forTarget` 的结果。估算仅按输出尺寸乘每像素 4 字节计算，不含解码临时内存。为避免裁剪时放大低清位图，`cover` 和 `none` 可能请求更多像素，仍受原图尺寸和解码预算限制。

| object-fit | 内容框 | 旧版输出 | 新版输出 | 旧版字节 | 新版字节 |
| --- | --- | --- | --- | ---: | ---: |
| contain、scale-down | 60 × 10 | 60 × 30 | 20 × 10 | 7,200 | 800 |
| cover | 30 × 30 | 30 × 15 | 60 × 30 | 1,800 | 7,200 |
| none | 60 × 10 | 60 × 30 | 80 × 40 | 7,200 | 12,800 |
| fill | 60 × 10 | 60 × 30 | 60 × 30 | 7,200 | 7,200 |

六份公开签名未变，上一版已编译的 84 项宿主测试直接加载本次解包产物通过。主仓桌面通过 2,447 项，缺少冻结表格与脚注样书跳过 4 项。独立宿主仅引擎和含阅读组件分别通过 82、90 项。两套示例编译通过桌面、Android、iOS 真机和模拟器目标。两份 AAR 检查 1,225 和 118 个类，未发现已知不兼容集合调用。仓外包 SHA-256 为 `9349ac81193ec27529eec3aae9c144b3c49deec694351d5f06a11228b1acc8af`，未发布或覆盖旧包。

### 长样式表的选择器、级联与视口单位

以 `3d5d5f7` 为对照。[选择器](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssSelector.kt)只用最右侧直接声明的 ID、类或标签筛选候选。没有这些条件的规则始终参与匹配。[章节索引](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/StyleChapter.kt)保留原始声明顺序，完成本次样式准备后即可释放。[级联](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssCascade.kt)只对待展开变量和相对值求值，保留默认样式的 `revert` 回退。见[混合选择器](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/StyleChapterTest.kt)、[变量回退](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssVariablesTest.kt)和[取消与重试](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/css/StyleChapterCancellationTest.kt)。

以下只计桌面 JVM 17 在作者规则已解析后准备样式树的成本。每种输入预热 9 次、测量 15 次取中位数，新旧交替各运行三个进程，再取三次中位数。每章含五条基础规则。稀疏组额外规则按类名、祖先与类名、ID、奇数子元素与类名轮换，密集组额外规则均选中全部段落。所有组逐段汇总颜色、缩进和字重的校验值相同。分配按调用线程统计，不代表常驻内存或整本开书耗时。

| 段落 | 额外规则 | 旧版毫秒 | 新版毫秒 | 旧版分配字节 | 新版分配字节 |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 600 | 0 | 6.53 | 5.67 | 7,164,544 | 6,936,848 |
| 600 | 64 | 8.85 | 6.38 | 7,575,040 | 7,187,584 |
| 600 | 1,024 | 20.20 | 5.19 | 7,440,040 | 7,195,240 |
| 600 | 2,048 | 35.75 | 5.26 | 7,433,688 | 7,262,040 |
| 600 | 64，全部命中 | 7.31 | 6.01 | 16,116,360 | 11,038,456 |
| 3 | 1,024 | 0.178 | 0.089 | 71,912 | 151,840 |

600 段配 2,048 条额外规则时，取消回调从 2,879,269 次降至 33,449 次。极短章节仍须建立完整索引，3 段样例多分配 79,928 字节。没有将索引长期保留在书籍缓存中。

- 同一份包含 1,024 条额外规则的 EPUB 在 iOS 27 模拟器调试构建上超过 30 秒。线程采样指向视口单位正则的负向后顾。[视口单位换算](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssViewport.kt)改用显式左边界后，原样书、原 30 秒限制下整套模拟器验证进程用时 3.13 秒。桌面端固定种子 337 的 30,000 组混合输入换算结果与旧版相同。见[视口长度回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/PageBleedTest.kt)。
- 七个 100 × 20 色块使用重复类名、属性、ID、相邻兄弟、`:is()`、`:has()`、`:nth-child(… of …)`、变量和重要声明。以 Chrome 159 的计算背景色为准，桌面、Android API 34 和 iOS 27 模拟器各检查 14,000 个像素，差异均为零。
- 两章混排样书含 132 段、1,024 条额外规则、生成内容、多看波浪线和脚注。独立宿主以 320 和 480 两种宽度、480 高度从第一页翻至书末。完成的对照共 36 页、530 行，原文偏移、首尾 CFI、行框、基线、显示文字和 6,912,000 像素的逐页摘要一致。另有两次桌面运行停在 Compose 文字缓存，分别经过绘制和后台测量，须单独排查后再发布。
- 六份公开签名未变。主仓桌面通过 2,451 项，缺少冻结表格与脚注样书跳过 4 项。仅引擎和含阅读组件的独立宿主分别通过 82、90 项。上一版已编译的 90 项测试直接加载新包通过。两套示例编译通过桌面、Android 和两个 iOS 目标。两份 AAR 检查 1,222 和 118 个类，未发现已知不兼容集合调用。仓外验证包 SHA-256 为 `1f58b9be04a4a9aa4cb6d26332345d7c1a3d5765bbfc7b31e302d59b50a5f00b`。未发布，历史包保留。

### 桌面后台分页与前台绘制

复用上节混排样书，分别启动独立 JVM，连续翻页、准备配色并绘制到宿主位图。单进程限制 12 秒。`81ea965` 的解包产物在 12 次中有 2 次超时，线程均停在 `WeakKeysCache.get`，其中一次前台绘制和后台测量同时停在该处。已按[桌面端与移动端文字缓存](#桌面端与移动端文字缓存)处理，加入[独立宿主连续翻页回归](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt)。

- 修复后在同时编译、跑测试和运行模拟器的条件下，30 次中完成 28 次。其余 2 次超过 12 秒，采样分别位于 Skia 行指标读取和脚注文本检查，未见原缓存调用栈。不同负载下的超时次数不能直接比较。
- 停止其他构建和模拟器后，保持原时限，解包产物 30 次全部完成。用时中位数 1.23 秒，范围 1.19 至 1.33 秒，包含 JVM 启动。所有完成的对照与原 36 页的行数据、CFI 及像素摘要一致。未验证多窗口吞吐和宿主绕过引擎直接绘字的安全性。
- `checkPublicApi` 通过，六份公开签名以及两个推荐包的 JVM 公开描述符未变。主仓桌面通过 2,451 项，缺少冻结样书跳过 4 项。仅引擎和含组件的独立宿主分别通过 83、91 项。上一版已编译的 90 项直接加载新包通过。两套示例通过四目标编译，两份 AAR 未检出已知不兼容集合调用。Android API 34、iOS 27 模拟器通过开书、翻页、恢复、宿主画布及七组选择器背景色验证。
- 仓外验证包 SHA-256 为 `9fb3b4f0f89b388611308332ecfcd1d7c67951b1d9ae2f69ef27e8ef63d83dc2`。未发布，原 `0.1.0` 分发包校验通过。

### 文字阴影和装饰线

`d35f84d` 在第一层之后填充选区路径，连空格和字孔都涂上了阴影。[新绘制路径](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/TextShadowLayers.kt)把同一段内相同层次的文字放在一起塑形，隐藏字形前景，按从后到前的顺序叠加阴影及相应的装饰线。隐藏文字不投影，透明前景仍可投影。标准与多看别名共用[字形与波浪线回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt)。参见 [CSS 文字阴影](https://www.w3.org/TR/css-text-decor-3/#text-shadow-property)、Chromium 的[自动线宽](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/style/text_decoration_thickness.cc)和[下划线间距](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/layout/text_decoration_offset.cc)。Android 依据 [Paint](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-14.0.0_r1/libs/hwui/jni/Paint.cpp#L1025-L1038) 和[模糊半径换算](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-14.0.0_r1/libs/hwui/utils/Blur.cpp)逆向换算参数，小半径受平台最小值限制。

桌面和 Chrome 159 使用 Menlo、36 像素字号和 64 像素行高。因引擎首行裁边，按正文首个字形对齐，1、2、3 倍密度分别相差 11、23、34 个设备像素。逐像素比较横向偏移 120 和 240 CSS 像素的阴影区域。15 组含字孔、空格、粗体、透明和隐藏文字、局部取消、模糊、半透明、多层覆盖及背景的样本，共 3,225,600 个像素。与浏览器不同的像素由 373,578 个降到 1,491 个，剩余通道偏差至多 1。第 16 组带下划线，线宽及边缘仍有 1,062 个像素不同。对照只覆盖这些横排阴影区域，未证明整页基线或全部浏览器样式相同。

桌面 JVM 17 独立宿主在 240 × 340 画布上绘制 12 段混合字重的文字。每组预热 12 次、测量 33 次，新旧交替各运行三个进程，表中取各进程中位数的中位数。分配由调用线程统计，不含原生字形和 GPU 内存。

| 样式 | 准备配色并首次绘制，毫秒 | 复用配色重绘，毫秒 | 首次分配字节 | 重绘分配字节 |
| --- | ---: | ---: | ---: | ---: |
| 普通 | 0.943 → 0.947 | 0.088 → 0.083 | 231,352 → 246,088 | 1,696 → 736 |
| 单层 | 0.624 → 0.665 | 0.133 → 0.131 | 224,840 → 224,280 | 1,696 → 736 |
| 双层 | 0.752 → 1.282 | 0.319 → 0.194 | 279,848 → 574,624 | 58,720 → 1,888 |
| 三层模糊 | 16.814 → 1.936 | 16.351 → 0.335 | 332,840 → 1,099,648 | 115,360 → 2,272 |

多层阴影增加首次塑形分配。仅在页面配色对象里保留最近一次绘制密度的结果，重复绘制应复用 `preparePaint` 返回的对象。未准备配色的直接绘制不会缓存这些附加层。公开签名一致，主仓桌面通过 2,453 项，缺少冻结样书跳过 4 项。

### 宿主按文字带绘制

[独立宿主测试](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L62)用双倍密度和非零边距只画第一段，检查多看双层阴影、透明底图、相邻段落、越界处理及原文位置。[跨页预览测试](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L518)检查预览页只绘制当前片段的渐变色，正文视口外保持透明。独立绘制沿用桌面文字缓存保护，按源覆盖合成。若需要完整分组、竖排、注音及作者的叠放顺序，请用整页绘制。

隔离包 SHA-256 为 `d491e08224d7f307b469fa1a85f334bccfc2722dc7d5c199ea064230ef422182`。主仓通过公开签名检查，桌面通过 2,453 项，缺少冻结样书跳过 4 项。解包后仅引擎通过 84 项，带阅读组件通过 92 项。三份引擎签名各增加一个方法，组件签名未变。对照 `d35f84d` 开发包，桌面引擎主包 115 个类与阅读组件 114 个类的公开 JVM 描述符仅新增上述方法，原有桌面宿主的 91 项测试无需重编译即可通过。首版翻页接口仍需迁移。

三端均编译并运行[指南中的示例](API使用指南.md#在宿主画布上单独绘制文字)。桌面用 132 段、1,024 条样式规则的样书，在两种宽度下读取 36 页、530 行。页首 CFI、行框、基线、原文与整页参考结果相同。30 个独立进程逐带绘制的每页像素摘要一致。独立文字层不含整页底色和其他图层，未用整页摘要代替逐带结果。

Android API 34 和 iOS 27 模拟器分别以 1、2、3 倍密度验证八组双层阴影。七组无模糊样本按红蓝阈值比较平移后的字形，Android 差异为零，iOS 最大差异为 88 个像素，占该组红色像素的 5.6%。另一组有模糊，只检查两层均有可见像素及面积上限。两端另通过图片定位、图集、渐变、预览、高亮和阅读位置恢复。尚未在真机上测量峰值内存或滚动帧率。

### 横排下划线的偏移、线宽和叠放顺序

[文字装饰实现](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderTextDecoration.kt)支持 `text-underline-offset` 的自动值、正负长度、百分比、变量和计算式。长度在声明处换算，百分比按发起下划线的元素字号求值。[继承与叠放测试](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt#L822)检查祖先偏移不被子元素覆盖，简写不重置偏移，负偏移的线画在行内底色上方、字形下方。默认普通下划线继续使用平台字体度量。使用作者自定义装饰的宿主应按实际密度绘制，行内底色可能独立进入背景列表。

参考 [CSS 文字装饰第 4 级](https://www.w3.org/TR/css-text-decor-4/#underline-offset)、[Skia 字形基线](https://github.com/google/skia/blob/main/modules/skparagraph/src/TextLine.cpp#L445-L452)、Chromium 的[线宽与位置取整](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/paint/decoration_line_painter.cc#L27-L51)、[双线间距](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/paint/text_decoration_info.cc#L440-L465)及[塑形宽度](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/platform/fonts/shaping/shape_result.h#L173)使用的[坐标精度](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/platform/geometry/layout_unit.h#L473)。

隔离包与 Chrome 159 的桌面对照继续使用 Menlo、36 像素字号、64 像素行高及三种密度。每段正文为 O，比较首行字形对齐后每段左上 45 × 48 CSS 像素。16 组覆盖正负和零偏移、相对单位、计算式、分数线宽、实线与双线，浏览器使用 `text-decoration-skip-ink:none`。共 483,840 个设备像素，差异从 18,558 降到 0。上轮带下划线的文字阴影区域差异从 1,062 降到 0。另 16 组混合样本仍有 20,578 个像素差异，包含行内背景边缘、同位置阴影和不同字号连续段落的基线累计偏差。首行裁边、默认避让字形、嵌套多种装饰与竖排未达到全面一致。

桌面 JVM 17 复用配色绘制 12 段混合字重正文，每次预热 12 帧后采样 33 帧，新旧各三个进程，取进程中位数的中位数。实线重绘从 0.308 降至 0.114 毫秒，调用线程分配从 24,448 降到 3,808 字节。双线从 0.452 降至 0.127 毫秒，分配从 47,776 降到 4,960 字节。普通文字分配均为 736 字节。原生内存和 GPU 未计入。

隔离包 SHA-256 为 `a3ad1e631f50f927464b6907702b0519b3fc18b567a4e17965794f11172408cf`。六份公开签名无变化，对照 `bf2c496` 桌面主包与组件的公开 JVM 描述符无变化。主仓桌面通过 2,455 项，跳过 4 项。独立引擎通过 85 项，带组件通过 93 项，上一开发包预编译的 92 项宿主测试通过。Android API 34 和 iOS 27 模拟器验证 [整页与文字带](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L491)在各自平台的红色像素行号一致。多看 0.5 像素双线的单线宽在三种密度下分别为 1、1、2 个设备像素。两平台的绝对基线仍随字体变化。

### 标准与多看横排波浪线

[组合简写](多看扩展兼容性.md)沿用标准装饰的级联与冲突判定。[波浪线绘制](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderTextDecoration.kt#L149)按设备像素计算周期和控制点，保留完整波形再裁剪。参考 [CSS 文字装饰](https://www.w3.org/TR/css-text-decor-4/#text-decoration-style-property)与 Chromium 的[波形参数](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/paint/decoration_line_painter.cc#L185-L200)和[平铺方式](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/paint/decoration_line_painter.cc#L506-L540)。同一份页面配色按原始线宽和自动取值方式共享蒙版，每种只保留最近一次实际线宽的位图，装饰颜色和投影单独着色。线宽超过 32 个设备像素时直接绘制矢量曲线，单张蒙版最大为 131 × 100 像素。多种线宽的位图内存会累加。

桌面独立宿主与 Chrome 159 使用 Menlo、36 像素字号、64 像素行高。每段连续九个 O，比较首行对齐后每段左上 210 × 52 CSS 像素。16 组波浪线含不同正负偏移和线宽，1、2、3 倍密度合计 2,446,080 个设备像素。与 `db9871c` 对照，差异由 206,784 降至 1,591 个。红、蓝通道的最大差值由 255 降到 49。前述 16 组实线和双线仍为零差异。另用 36 CSS 像素宽波浪线验证三种密度的矢量路径均可见，纯红像素未越过文字右边界。尚未验证跨不同字重片段的波形相位、竖排、非整数动画缩放和多看客户端。

[独立宿主](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L521)验证私有红色和标准蓝色波浪线。Android API 34、iOS 27 模拟器额外对照整页和文字带，按 1、2、3、1 倍密度连续绘制。两端对各自样本检查红色像素是否按周期重复、是否超出文字右边界、对应位置是否出现蓝色，三项错误计数均为零。平台字体不同，未比较两端绝对像素数。

隔离包 SHA-256 为 `b7da2042aae79993620f87a17c2db49c03e1e759756bee21e15e5fa8021f6a78`。六份公开签名、桌面引擎主包和组件的公开 JVM 描述符均未变。独立引擎通过 86 项，带组件通过 94 项，上一开发版预编译宿主通过 93 项。内部 JVM 方法 `ReaderTextDecorationKt.cssDecorations` 增加了波形缓存参数，`ReaderUnderline` 的构造签名也有变化。直接使用这些内部类的 Java 调用方应迁移到 `EpubPagePaint.draw` 或 `drawTextSlice`。

主仓通过公开签名检查，桌面通过 2,456 项，缺表格与脚注样书跳过 4 项。沿用上节的 JVM 17、12 段文字和三进程测量方法，直接加载两份解包后的引擎。逐帧绘制完整曲线的试验方案在多看样本中约需 0.565 毫秒，最终采用周期蒙版。结果只计调用线程分配，未计原生位图和 GPU 开销。普通文字耗时略有上浮，多看样本的首次分配增加约 9 KB，无法据此推断全书都提速。

| 样式 | 配色及首次绘制，毫秒 | 复用配色重绘，毫秒 | 首次分配字节 | 重绘分配字节 |
| --- | ---: | ---: | ---: | ---: |
| 普通文字 | 0.984 → 1.020 | 0.082 → 0.091 | 232,920 → 233,056 | 736 → 736 |
| 标准波浪线 | 1.455 → 1.138 | 0.510 → 0.150 | 424,736 → 425,840 | 8,128 → 3,808 |
| 多看波浪线，指定 2 像素宽 | 1.131 → 0.933 | 0.468 → 0.144 | 413,480 → 422,448 | 7,360 → 3,808 |
| 标准波浪线与双层阴影 | 2.716 → 1.786 | 1.396 → 0.367 | 845,616 → 848,152 | 21,376 → 4,928 |

### 横排混合字号与宿主基线

[横排正文](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/TextLineMetrics.kt#L135)在显式行高下分别计算段落首选字体和各字号的上下沿。上半行距向下取整，余量归下半部，再取基线上下各自的最大值。表格保留格根和分隔符的原生度量。[单行大字绘制](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/PageComposer.kt#L1838)考虑超出指定行高的自然上沿。依据为 [CSS 行内布局](https://www.w3.org/TR/css-inline-3/#line-height)、Chromium 的[字体度量](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/platform/fonts/font_metrics.cc)、[行距分配](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/layout/inline/line_utils.cc)和[行框合并](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/layout/inline/inline_box_state.cc)。

桌面 Chrome 159 与解包宿主使用 Menlo、36px 正文、64px 行高和 16–80px 行内字号。1 倍时，36px 与 20px 混排行高从 70px 修正到 69px。排除首尾裁边的两行后，32 行中高度不符的从 9 行降至 0 行，段顶最大累计偏差从 4px 降至 0.001px 以内。

34 段包含前 16 段装饰和后 18 段字号样本。按首行字形一次性对齐 11、23、34 个设备像素，比较 360 CSS 像素全宽到浏览器末段底部，合计 11,428,920 像素。后续各行不平移。

| Chrome 设备像素比 | 全部差异像素，修复前 → 后 | 后 18 段差异像素，修复前 → 后 |
| --- | ---: | ---: |
| 1 | 13,151 → 1,500 | 9,414 → 0 |
| 2 | 39,020 → 27,781 | 28,595 → 18,291 |
| 3 | 87,695 → 49,063 | 63,485 → 30,926 |

Chrome 会随密度重新取整，上面的 69px 在 2、3 倍时分别为 69.5px 和约 69.33px。引擎在 CSS 坐标中分页，宿主改变画布密度仍复用同一行框。当时的样本仍有高密度累计偏差、行内背景、重叠阴影和嵌套装饰差异。

Android API 34 和 iOS 27 模拟器运行[小数行高样例](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L360)，前 3 行均高 69.5px，80px 大字行分别高 79.5px、80.5px。两端分别在 1、2、3 倍下核对整页与单独文字带，每行深色像素计数相同。跨设备用原文 CFI 恢复，分页缓存指纹升至 v39。

桌面 JVM 17 对同一章 48 段文字逐次换宽重排，预热 15 次、采样 31 次，每版各运行 3 个进程，取各进程中位数的中位数。18px 正文混排 12px 小字时，耗时 9.35 → 8.64 毫秒，进程内 Java 线程分配 5,038,384 → 4,799,392 字节。同字号对照耗时 10.64 → 10.15 毫秒，分配略增，4,950,376 → 4,972,304 字节。未计原生内存，真机性能待测。

最终隔离包 SHA-256 为 `417f6c6cfc5d2fb8af1f87ebe9599caf740c6274159f429138308b22c86d6d6d`。主仓通过 2,456 项，缺表格和脚注冻结样书跳过 4 项。独立引擎与带组件宿主分别通过 87、95 项，上一开发版的 94 项预编译测试直接加载新包通过。六份公开签名和两个推荐包的 JVM 公开描述符未变，两套示例均通过四目标编译，两份 AAR 未发现不兼容调用。此对照限于相邻开发版，旧分发包的翻页接口仍需迁移。

### 横排行内背景与独立文字带

正文的普通行内底色从原生文字跨度移至 `data.backgrounds`。只使用 `drawTextSlice` 的宿主若要保留作者底色，需在文字之前调用相应的 `background.draw(scope)`。整页入口自动处理。表格内的普通行内底色仍保留原生跨度。公开签名未变，分层绘制的内容有变化。见[接入指南](API使用指南.md#在宿主画布上单独绘制文字)与[独立宿主回归](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L323)。

[行内范围](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/TextLineMetrics.kt#L231)按元素和行合并，外层背景跨过粗体、变色和嵌套底色，子元素使用自己的字体。多字符范围一次取最终排版路径的横向边界。[背景上下沿](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/InlineBackground.kt)使用元素字体度量和基线位移，保留内边距，按画布密度对齐。参照 [CSS 行内布局](https://www.w3.org/TR/css-inline-3/#line-height)、[背景绘制范围](https://www.w3.org/TR/css-backgrounds-3/#background-clip)、Chromium 的[行内框度量](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/layout/inline/inline_box_state.cc)与[背景边缘取整](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/paint/box_painter_base.cc)。

桌面 Chrome 159 与解包宿主使用 36px Menlo、72px 行高、白色段底和灰色行内背景。16 段覆盖普通底色、渐变、内边距、圆角、阴影、装饰线、混合字号和不同起点。多看波浪线在浏览器侧用标准波浪线对照。整页从左上角比较 360 × 1,172 CSS 像素，未平移，三种密度共 5,906,880 像素。

| 设备像素比 | 背景四边一致的段数 | 整页差异像素 |
| --- | ---: | ---: |
| 1 | 0 → 16 | 13,606 → 676 |
| 2 | 0 → 9 | 56,743 → 9,321 |
| 3 | 0 → 9 | 119,702 → 14,097 |

1 倍下普通底色由 72px 修正为 41px。字形抗锯齿等差异仍存在。2、3 倍下各有 7 段的上下沿相差 1–2 个设备像素，出现在混合字号及后续段落。上节的 34 段样本原位复测，1 倍差异从 1,500 降至 406，后 18 段仍为零。

桌面 JVM 17 对 24 段 16px 等宽字逐次换宽重排，复用配色绘制 2,540 × 900 位图。重排预热 11 次，重绘预热 10 次，各测 25 次，每版取 3 个进程中位数的中位数。重排分配统计进程内 Java 线程，重绘只计调用线程，未计原生内存。普通底色独立成盒增加短段开销，长段省去逐字符取框的收益更明显。

| 每段内容 | 重排毫秒 | 重排分配字节 | 重绘毫秒 | 重绘分配字节 |
| --- | ---: | ---: | ---: | ---: |
| 无底色短段 | 8.47 → 8.20 | 2,128,944 → 2,126,032 | 0.282 → 0.288 | 1,176 → 1,176 |
| 纯色短段 | 4.18 → 4.65 | 1,938,704 → 1,986,944 | 0.232 → 0.250 | 1,176 → 2,656 |
| 纯色加红色下划线短段 | 3.88 → 3.82 | 1,986,552 → 1,988,480 | 3.545 → 3.305 | 17,568 → 7,584 |
| 纯色加红色下划线，240 个字母加序号 | 10.79 → 8.26 | 4,727,784 → 3,787,056 | 8.755 → 5.846 | 16,032 → 7,584 |

隔离包 SHA-256 为 `55b9571d17e362bf6a1bdd693146f4ed3a1a45729f0e8d62cd467c5b6f149c58`。Android API 34 和 iOS 27 模拟器分别在 1、2、3、1 倍下绘制嵌套底色、粗体、换行与内边距，整页绘制与宿主分别绘制背景和文字带的像素差异均为零。主仓通过 2,456 项，缺表格与脚注冻结样书跳过 4 项。独立引擎与带组件的宿主分别通过 88、96 项，上一开发版的 95 项预编译测试直接加载新包通过。六份公开签名及两个推荐包的 JVM 公开描述符未变。两套示例均通过四目标编译，两份 AAR 检查未发现不兼容调用。内部排版类的构造参数有变，宿主应使用公开的 `EpubBackground`。

### 横排嵌套文字装饰

按 [CSS Text Decoration 3 的传播规则](https://www.w3.org/TR/css-text-decor-3/#line-decoration)，每个发起装饰的元素保留自己的颜色、线型、字号、厚度和偏移。祖先的装饰可穿过变色、变字号和声明 `none` 的文字，跳过隐藏文字和图片，在行内块及脱流元素处断开。上划线与删除线的定位参考 [Chromium 的文字装饰实现](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/paint/text_decoration_info.cc#L626-L659)。[排版回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt#L525)覆盖同种下划线叠加、单元格跨块传播和局部多层阴影。[宿主回归](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L603)检查红色多看波浪线和蓝色删除线在中间文字上同时出现。该用例在上一开发包失败。

与 `9f0111d` 比较，桌面独立宿主和 Chrome 159 均使用 Menlo、36px 字号、72px 行高和白色段落底色。24 段涵盖三层嵌套、块级传播、混合字号、隐藏文字、行内块、同种线叠加和虚线。Chrome 使用 `text-decoration-skip-ink:none`，多看波浪线替换为标准写法。每段从相同原点直接比较 360 × 72 CSS 像素，三种密度共 8,709,120 个设备像素。

| 密度 | 上版差异像素 | 本版差异像素 |
| --- | ---: | ---: |
| 1 倍 | 6,743 | 3,766 |
| 2 倍 | 41,691 | 34,490 |
| 3 倍 | 70,566 | 52,936 |

1 倍下首组蓝色删除线位于第 36 至 38 行，第二组绿色上划线位于第 13 至 14 行，均与 Chrome 一致，行号从 0 开始。2 倍和 3 倍下，这两条线和字形仍比 Chrome 高一个设备像素。其他差异包括字形横向取整、子样式端点抗锯齿和虚线间距。竖排仍使用原有装饰路径。多看组合声明未与原客户端对照。

桌面 JVM 17 使用 24 段 16px 等宽字，每段 40 个 O 加段号。混排和多层样本每四个字的中间两字分别设蓝字或蓝色删除线。重排逐次换宽，预热 11 次。准备配色和复用配色绘制 2,540 × 900 位图各预热 10 次。每项测 25 次，每版取 3 个进程中位数的中位数。分配仅统计准备配色时调用线程的 Java 堆分配。

| 内容 | 重排毫秒 | 准备配色毫秒 | 准备配色分配字节 | 重绘毫秒 |
| --- | ---: | ---: | ---: | ---: |
| 普通文字 | 8.86 → 9.24 | 0.53 → 0.54 | 174,808 → 171,928 | 0.508 → 0.499 |
| 红色下划线 | 5.89 → 6.15 | 1.12 → 0.57 | 385,104 → 239,736 | 2.928 → 2.922 |
| 红色下划线与蓝字混排 | 13.70 → 12.96 | 3.77 → 1.58 | 3,258,712 → 1,567,360 | 3.791 → 3.626 |
| 红色下划线与蓝色删除线 | 11.79 → 11.18 | 3.63 → 2.33 | 3,469,968 → 2,066,232 | 3.426 → 3.230 |

准备配色时先移除已由 CSS 接管的原生线，桌面无需再测量这些线。收益集中在带装饰的段落。普通文字和单层下划线的重排耗时略有上升。

隔离包 SHA-256 为 `497071ffb9eed4ca42afa2837cf22a24f3c9f65356210aa7a0c019e8ff8c679f`。Android API 34 与 iOS 27 模拟器按实际行框检查红色波浪线、蓝色删除线、绿色上划线与红色下划线。1、2、3、1 倍密度下，整页与宿主分别绘制文字带的像素差异均为零。主仓 2,459 项通过，缺表格和脚注冻结样书跳过 4 项。独立引擎与带组件的宿主分别通过 89、97 项。上版 96 项预编译测试直接加载新包通过。六份公开签名与两个推荐包的 JVM 公开描述符未变。两套示例均通过四目标编译，两份 AAR 检查未发现不兼容调用。内部排版和装饰类的参数有变化，以上兼容结论限于推荐的公开入口，不适用于首个分发包。

### 画布密度、文字基线与背景边缘

- 在同一份排版上切换画布密度时，宿主用 [EpubTextSlice.paintShiftYAt](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L203) 取得原生文字的纵向偏移，用 [EpubBackground.paintRectAt](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L226) 取得对齐后的背景范围。两者都返回正文局部 CSS 像素。整页和分层绘制已自动应用。旧属性 `paintShiftY` 表示 1 倍密度的偏移，`rect` 仍表示排版框。直接调用原始 `drawEpubPage` 保持旧绘制原点。
- 横排显式行高、单一字体的正文按 [Chromium 字体上下沿取整](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/platform/fonts/font_metrics.cc#L105-L131)与[半行距分配](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/layout/inline/line_utils.cc)确定基线。复用段落已有度量，页首裁掉行距后以首行作参照。微调只影响绘制。混合字号、注音、原子盒、竖排和表格仍使用各自的合成度量。单独改变画布密度不触发重新分页。混合字号重排的变化见下节。
- [独立宿主测试](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L450)从实际字体测量上下沿，验证两行文字的基线和底色、下划线、原文选区及 CFI。在 Android API 34 和 iOS 27 模拟器上依次切换 1、1.5、2、3、1 倍，整页与宿主分别绘制背景和文字的像素差异均为零。Android 首次启动出现两次测试流程并发写入同名样书，一次打开时 ZIP 为零字节。停止后单实例冷启动完整通过。移动端未与浏览器逐像素比较。

桌面 Chrome 159 与独立 SDK 宿主使用 Menlo、白色段落底色、灰色行内背景、黑色字母 OO 和偏移 1px 的红色 1px 下划线。18 种字号从 12px 到 64px，各配 3 种行高，另有 4 组各 3 行的显式换行，共 66 行。浏览器另在屏幕外的相同排版中用零高行内块读取基线。比较 200 × 3,386 CSS 像素的整段图像，不平移。下表从 `b5dc49f` 对照到当前隔离包。

| 密度 | 字形顶端不符行数 | 下划线起点不符行数 | 背景上下边不符行数 | 差异像素 |
| --- | ---: | ---: | ---: | ---: |
| 1 | 12 → 0 | 12 → 0 | 12 → 0 | 7,979 → 4,047 |
| 1.5 | 35 → 0 | 35 → 0 | 24 → 0 | 23,928 → 5,595 |
| 2 | 37 → 0 | 37 → 0 | 9 → 0 | 33,475 → 7,641 |
| 3 | 46 → 0 | 46 → 0 | 19 → 0 | 61,242 → 11,544 |

264 个样本的红线顶端减去指定偏移后均与浏览器基线一致。总计 11,004,500 个设备像素，差异由 126,624 减至 28,827。2 倍时剩余像素的最大通道差为 1，其他密度仍有边缘取整差异。前述 24 段嵌套装饰差异从 91,192 降至 12,948，16 段行内背景从 24,094 降至 22,109。沿用首行裁边对齐的 34 段混排样本从 64,662 降至 64,230，其中后 18 段混合字号差异未变。

桌面 JVM 17 用 24 段 16px 等宽字、32px 行高、白色段底测试。每段 40 个 O 加段号。重排逐次换宽，预热 11 次。准备配色与复用配色在 2 倍密度下绘制 1,040 × 1,800 位图，各预热 10 次。每项测 25 次，每版取 6 个进程中位数的中位数。分配只计重绘调用线程的 Java 堆。

| 内容 | 重排毫秒 | 准备配色毫秒 | 重绘毫秒 | 重绘分配字节，两版相同 |
| --- | ---: | ---: | ---: | ---: |
| 普通文字 | 8.79 → 8.94 | 0.554 → 0.546 | 3.459 → 3.465 | 12,832 |
| 红色下划线 | 5.98 → 5.37 | 0.633 → 0.606 | 5.981 → 5.939 | 17,760 |
| 红色下划线与绿底蓝字 | 13.79 → 14.38 | 1.526 → 1.539 | 9.106 → 9.122 | 20,992 |
| 红色下划线与蓝色删除线 | 10.16 → 10.06 | 1.690 → 2.148 | 6.370 → 6.354 | 21,696 |

短预热下多层装饰的配色耗时上升。只运行该样本并把配色预热延长到 99 次、采样 101 次，仍按每版 6 个进程统计，耗时为 1.379 → 1.372 毫秒。两组测试的执行顺序和预热次数不同，不能据此推断真机首屏开销。

隔离包 SHA-256 为 `95360e6f9053b1578b210515eef2aaee7cd36a236168dd1e93588bc464da0d5a`。三份引擎签名只增加上述两个方法，三份组件签名不变。桌面推荐包的 JVM 描述符无移除项。内部绘制类的构造和方法签名有变。主仓 2,459 项通过，缺表格和脚注冻结样书跳过 4 项。两个独立宿主分别通过 90、98 项，上版预编译的 97 项测试直接加载此包通过。两套解包示例均通过四目标编译，两份 AAR 检查未发现不兼容调用。首版翻页接口的迁移要求仍然适用。

### 混合字号与排版密度

从 `7ae8c66` 升级后，横排正文在显式行高下混用字号或行高时，按 `layout`、`layoutWithStyle`、`layoutPaper` 的 `devicePixelRatio` 合成行框。参考 [CSS 行高](https://www.w3.org/TR/css-inline-3/#line-height)、[Chromium 半行距分配](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/layout/inline/line_utils.cc#L35)和[行内盒度量](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/layout/inline/inline_box_state.cc#L172-L184)。[字体上下沿](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/TextLineMetrics.kt#L57)分别在设备像素中取整，先给每个字体分配行距，再合并上沿和下沿。装饰线复用文字范围的几何信息，按相同的原生行高误差定位，无需再查一次光标。

- 新排版的行高、基线、选区和断页可能改变。布局指纹升至 v40，旧分页索引自动失效。原文 CFI 可继续使用。
- 仅切换绘制画布时仍复用现有几何。原始视口入口保持 1 倍度量。这里的混排规则不覆盖竖排、表格单元格与表题，未验证所有回退字体或注音组合。
- [独立宿主测试](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L553)按实际字体计算两行基线，核对下划线像素、选区中心的 CFI、翻到同字号不同显式行高的下一页，再按 CFI 返回。上版运行新增用例时，预期基线为 45，实际为 45.60547。

macOS Chrome 159.0.8154.108 与独立桌面宿主在相同密度下分别排版。每档 44 行，Menlo 正文 36px，子字号 16 至 80px，含子元素在前、在后、独占整行、64.5px 小数行高、42px 子行高和显式换行。白色段落背景保留行距。浏览器另用零高行内块标记基线，截图在原坐标比较。行高和基线按 0.01 CSS 像素容差统计，表中各列从上版对照到本次隔离包。

| 密度 | 行高不符行数 | 最大基线误差（CSS 像素） | 下划线首行不符行数 | 字形顶端不符行数 | 行内背景上下边不符行数 | 不同像素数 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 0 → 0 | 0.4629 → 0 | 24 → 0 | 0 → 0 | 2 → 0 | 3,184 → 416 |
| 1.5 | 29 → 0 | 2.4629 → 0.0002 | 33 → 0 | 31 → 0 | 30 → 0 | 40,899 → 1,307 |
| 2 | 29 → 0 | 9 → 0 | 42 → 0 | 43 → 0 | 40 → 0 | 147,705 → 1,265 |
| 3 | 31 → 0 | 6 → 0.0005 | 44 → 0 | 44 → 0 | 41 → 0 | 249,055 → 2,404 |

仍有字形边缘、背景左右边界等像素差异。Android API 34 和 iOS 27 模拟器按 1、1.5、2、3、1 倍重新排版，逐档核对两行文字、下划线、翻页和 CFI 恢复。两端整页与宿主独立绘制背景和文字带的像素差异均为零。系统等宽字体度量随平台而异，2 倍时首行分别高 69.5 和 70 CSS 像素。

桌面 JVM 在 2 倍密度下逐次改变视口宽度，重排 48 段。两版各 6 个进程，每进程预热 15 次、采样 31 次，先取进程内中位数再取跨进程中位数。单一字号短段耗时 10.74 → 11.22 毫秒，混合字号短段 8.34 → 8.67 毫秒，每段重复 12 组不同字号的文字时为 21.58 → 21.40 毫秒。三组总分配字节变化均小于 0.3%。短段耗时略升，本次未观察到稳定提速。

隔离包 SHA-256 为 `210b4bdf988eac1dc271e888b9f4801140beac8dca3c43d280aa6afafecc1acc`。主仓 2,459 项通过，缺表格和脚注冻结样书跳过 4 项。独立引擎和带组件的宿主分别通过 91、99 项。六份公开签名与上版推荐包的 JVM 公开描述符未变，上版预编译的 98 项测试加载新包通过。两套示例均通过四目标编译，两份 AAR 检查未发现不兼容调用。隔离验证沿用测试坐标，首版翻页接口仍需迁移，正式分发前须更换版本。

### 章节重排时的重复遍历与临时分配

与 `3be9a47` 对照。正文补齐、默认对齐和标点挤压共用一次样式树遍历，后代直接读取祖先的排版状态。保留[伪内容和浮动的不同判定](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/layout/ProseFragmentDefaultsTest.kt#L83)。链接扫描只为实际链接复制来源路径，脚注扫描只为隐藏的定义或容器保存路径。原文路径仍计入文本节点，保留取消检查和跨章节目标判定。见[多看回链与行内目标](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/epub/EpubDocumentCfiTest.kt#L151)。

同一台桌面 JVM 17 分别加载两个隔离包。2 倍排版密度，正文 18px、行高 32px，48 段，每轮视口加宽 1 CSS 像素。每版每组各用 6 个独立进程，交替执行。每进程预热 15 次、采样 31 次，取进程中位数的中位数。分配量统计 JVM 各线程在重排期间的累计分配，不含原生内存，不能代表常驻内存或移动端首屏延迟。

| 每段内容 | 单次重排毫秒 | 单次分配字节 | 分配降幅 |
| --- | --- | --- | --- |
| 等宽拉丁文，单一字号 | 10.75 → 10.07 | 4,852,148 → 3,775,068 | 22.2% |
| 等宽拉丁文，含 12px 子段 | 8.10 → 8.17 | 4,665,948 → 3,598,712 | 22.9% |
| 等宽拉丁文，12 组交替字号 | 21.38 → 20.45 | 22,256,404 → 16,793,416 | 24.5% |
| 中文短句 | 19.13 → 19.70 | 5,930,204 → 5,241,728 | 11.6% |
| 中文，含变色小字和粗体 | 27.30 → 27.15 | 10,143,488 → 8,573,600 | 15.5% |
| 中文，8 组交替字号 | 16.11 → 15.42 | 16,535,588 → 12,915,312 | 21.9% |
| 中文，含注音 | 12.86 → 12.68 | 6,728,084 → 5,112,772 | 24.0% |

首轮中，中文短句和拉丁文短混排的耗时上升。单独复测两组，先测中文再测拉丁文，每版 6 个进程，每进程预热 40 次、采样 81 次。中文短句为 16.29 → 16.08 毫秒，拉丁文短混排为 6.08 → 5.70 毫秒。两轮预热次数和测试顺序不同，短段耗时变化方向不稳定，分配量均下降。

另用 JVM 飞行记录器抽样定位分配来源。三组拉丁文共 138 次重排，包含引擎调用且经过 Kotlin 集合工具的分配抽样权重从约 210 MiB 降至 4.6 MiB。该统计仅用于定位热点，不能当作整章内存降幅。

仓外对照覆盖 4,800 组样式树和 3,000 组嵌套注释树。逐节点比较对齐、标点挤压、是否应用阅读样式和行尾补齐，逐章比较隐藏路径，未见差异。独立桌面宿主用同一份含中文、注音、伪元素和多看脚注的 EPUB，按 1、1.5、2、3 倍密度，分别使用书内字号和 22px 阅读字号，共 60 页。逐页比较位图、行框、原文范围、选区及命中 CFI，结果相同。多看脚注点击和缺失目标的 `alt` 回退通过。

隔离包 SHA-256 为 `090946d6426ba853226f269237d33a86d1f2a78c024c117c8b23e878f7bb4e4e`。主仓 2,461 项通过，缺表格和脚注冻结样书跳过 4 项。独立引擎和带组件的宿主分别通过 91、99 项，上版预编译的 99 项测试直接加载新包通过。六份公开签名、两个推荐包的 JVM 公开描述符及布局指纹 v40 未变。两套示例通过四目标编译，两份 AAR 检查未发现不兼容调用。Android API 34、iOS 27 模拟器均通过图文排版、图集、脚注命中、翻页、关闭和恢复检查。

### 页尾裁边与 iOS 连续重排

与 `ab13584` 对照。横排文字和图文混排在[完整行能放下](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/PageComposer.kt#L548)时跳过下沿复测。遇到临界行、页首空间约束或封页时，按[调整字距前的原行](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ParagraphLayout.kt#L1075)计算一次。试排和回退可复用结果。每个可裁边的行框会短暂持有延迟测量对象，交付的页面不保留该对象。内部 `ReaderLine.textBottomTrim` 只记录实际裁去的高度，页内行保持零值。[临界高度回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/PageRootTextTrimTest.kt#L138)检查视口缩短 1 CSS 像素后，四行从 3 + 1 分页变成 2 + 2，原文和 CFI 连续。

独立宿主反复调用 `layout`、`turnPage` 和 `goToCfi` 时，旧版 iOS 可复现“当前章节未能交付页面”。原因是样式缓存删除映射条目后继续读取条目大小，触发 Kotlin/Native 的 `ConcurrentModificationException`。提交 `7beec59` 在移除前扣减字节数，覆盖样式和段落缓存的容量淘汰与主动释放。[两项原生回归](../epubflux-engine/src/iosTest/kotlin/dev/composeepub/demo/ui/ReaderCacheEvictionTest.kt)在修复前均失败，修复后均通过。

独立桌面宿主将 10 种正文按 1、1.5、2、3 倍密度排版。初测 43 种请求高度中有一部分低于引擎的 120 CSS 像素下限，实际视口重复。复测固定宽度 212，选用 120 至 200 的全部整数高度和 240、320，共 3,320 组。逐页比较 6,891 页的原文起止、CFI、行框上下沿、基线、文字原点、UTF-16 范围及 ARGB 位图 CRC32，未见差异。另用含多看脚注、注音和伪元素的 EPUB 比对 60 页，选区、命中和位图字节均一致。这些结果验证新旧版本的一致性，浏览器对照范围仍以各样式小节为准。

Android API 34 与 iOS 27 模拟器均使用解压包，在 1、1.5、2、3 倍密度以及切回 1 倍时验证 147 与 146 CSS 像素高的临界换页。iOS 另在同一会话重复 20 轮，共 200 次临界排版、翻页和 CFI 返回。主仓桌面 2,462 项通过，缺表格和脚注冻结样书跳过 4 项。独立引擎和带组件的宿主分别通过 91、99 项，旧版预编译的 99 项测试直接加载新包通过。两套示例均通过四目标编译，两份 AAR 未检出不兼容调用。六份公开签名、两个推荐包的 JVM 公开描述符和分页指纹 v40 未变。隔离包 SHA-256 为 `a16428d3f01290a050b6543c9e6888fe66fd3b208cbd15fbfa4ce462294d580b`，未覆盖原分发包。

与上节相同的 7 组 48 段样本，每版各 6 个进程交替运行，每个进程预热 15 次、采样 31 次。前 7 组在高视口中容纳全部 48 行。最后一组将中文混排样本的视口高度改为 600 CSS 像素，计入重排、逐页翻完 48 行和返回章首。以下均取进程中位数的中位数，负值表示下降。

| 场景 | 单次耗时毫秒 | 耗时变化 | JVM 单次分配字节 | 分配变化 |
| --- | --- | --- | --- | --- |
| 等宽拉丁文，单一字号 | 9.80 → 8.53 | -13.0% | 3,770,340 → 3,435,508 | -8.9% |
| 等宽拉丁文，含 12px 子段 | 8.15 → 6.54 | -19.8% | 3,592,360 → 3,273,288 | -8.9% |
| 等宽拉丁文，12 组交替字号 | 20.41 → 15.53 | -23.9% | 16,749,808 → 15,167,824 | -9.4% |
| 中文短句 | 18.41 → 18.50 | +0.4% | 5,237,004 → 4,882,384 | -6.8% |
| 中文，含变色小字和粗体 | 26.92 → 24.08 | -10.5% | 8,563,196 → 7,894,132 | -7.8% |
| 中文，8 组交替字号 | 15.39 → 10.00 | -35.0% | 12,902,876 → 11,661,136 | -9.6% |
| 中文，含注音 | 12.54 → 12.75 | +1.6% | 5,108,332 → 5,077,568 | -0.6% |
| 中文，含变色小字和粗体，分页阅读 | 30.66 → 27.44 | -10.5% | 8,896,896 → 8,352,732 | -6.1% |

中文短句和注音样本耗时分别增加 0.45% 和 1.64%，这两组未观察到提速。JVM 飞行记录器对三组拉丁文共 138 次重排抽样，调用栈含页尾文字测量或其准备步骤的分配权重从约 105 MiB 降至 3.5 MiB。该数字只用于定位分配来源。短页中临界行所占比例更高，注音等不参与裁边的正文也不会直接受益。桌面 JVM 分配量不代表移动端峰值内存。

### 径向中心与横排渐变字

径向渐变的中心按 [CSS Images 3](https://www.w3.org/TR/css-images-3/#radial-gradient-syntax) 和 [CSS Values 4 的位置语法](https://www.w3.org/TR/css-values-4/#typedef-position) 分轴解析。修正 `at top right`、`at bottom center` 与 `at bottom 5px left 25%` 等位置。轴冲突、缺少位置及三值写法不覆盖已有声明，见[位置回归](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/GradientCssTest.kt#L76)。

[背景和文字](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderGradient.kt#L365)共用径向色标和基础圆锥渐变的方向。局部矩阵只缩放或旋转画刷。[块级定位](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ParagraphLayout.kt#L526)补偿原生文字原点和设备基线偏移。普通横向线性色带无需为垂直偏移重测。多看两种前缀按 [标准单层文字裁剪的效果](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt#L669)适配，墨水屏保留纯色字形。未在多看客户端验证这些扩展值。

桌面独立宿主与 macOS Chrome 159.0.8154.108 使用相同的 240 × 40 CSS 像素区域，分别绘制 10 个背景及对应的 10 个文字样本，正文为 Menlo 28px、行高 40px、14 个 M。排版与画布均使用 1、2、3 倍密度。表中计数包含抗锯齿边缘，任一 RGB 通道相差超过 2 即计入。旧版取 `1e5e61b` 的隔离包。

| 样本 | 比对像素 | 超差像素，旧版 → 本次 | 本次最大通道差 |
| --- | --- | --- | --- |
| 全部背景 | 1,344,000 | 593,427 → 0 | 1 |
| 8 种径向渐变字，含重复椭圆 | 1,075,200 | 287,256 → 0 | 1 |
| 圆锥渐变字 | 134,400 | 38,036 → 9,602 | 24 |
| 对角线性渐变字 | 134,400 | 2,081 → 0 | 1 |

圆锥渐变字仍有边缘差异。以白底样本中两侧 RGB 最低通道都不超过 2 的像素近似表示实心字形，圆锥组 28,084 个此类像素的最大通道差为 1。这批样本的范围限于最远角半径、等分纯色圆锥和横排单层文字。未覆盖显式半径、其他尺寸关键字、竖排、复杂双向文字及只换画布密度而未重排的定位精度。

[独立宿主回归](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L596)检查文字分层绘制、整页绘制和同尺寸背景。Android API 34 和 iOS 27 模拟器用解压包在 1、1.5、2、3 倍和切回 1 倍时绘制圆形、重复椭圆与圆锥渐变。分层与整页像素一致。标准写法和多看别名在相邻行的最大通道差为 1。标准字形内部与同尺寸背景的蓝色通道最大差为 1。Android 的原生文字原点曾偏离段落顶端约 0.6 CSS 像素，修复前重复椭圆在 1 倍下有 529 个实心像素超差，修复后为 0。

本次隔离包 SHA-256 为 `c00be5846c8c8f05fe48e30c39ca5b0a62456c83c686bd8bc3471fcba7b647cb`。主仓桌面通过 2,464 项，缺表格和脚注冻结样书跳过 4 项。iOS 原生测试通过 2 项。独立引擎和带组件宿主分别通过 92 和 100 项，上一版预编译的 99 项测试直接加载新包通过。两个示例通过四目标编译，两份 AAR 检查未发现不兼容调用。六份公开签名、两个推荐包的 JVM 公开描述符与分页指纹 v40 保持不变，原分发包摘要未变。

### 径向渐变尺寸与零半径

[尺寸解析](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssDeclarations.kt#L1205)按 [CSS Images 3](https://www.w3.org/TR/css-images-3/#radial-gradient-syntax) 处理四个尺寸关键字和显式半径。[绘制](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderGradient.kt#L522)以中心到两侧的绝对距离计算半径，允许中心在区域外。椭圆百分比分别按宽、高计算，长度色标仍沿水平半径定位。[声明回归](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/GradientCssTest.kt#L93)检查推断形状、复制和无效声明回退。Chrome 159 拒绝同一半径内的 `calc(30% + 6px)`，接受两轴分别使用百分比和长度。测试与此行为对齐。

[零半径样本](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GradientPaintTest.kt#L78)按 Chrome 159 的可见结果处理。任一半径为零时，普通渐变取末色，重复渐变将绝对长度折叠到原点，剩余相对周期为正时按色带宽度对各颜色通道加权。例如红色占前 25%、蓝色占后 75% 得到 `#4000bf`。透明色采用浏览器实测的分通道平均，与规范的[退化形状处理](https://www.w3.org/TR/css-images-3/#degenerate-radials)和[预乘平均色](https://www.w3.org/TR/css-images-3/#gradient-average-color)存在差异。

沿用上节桌面浏览器、字号和绘制区域，在 1、2、3 倍密度逐像素对照 40 组背景与相同声明的 40 组横排字形。样本含外部中心、显式半径、重复与退化渐变及一组被浏览器拒绝的混合单位声明。比较白底 RGB，任一通道相差超过 2 计为超差。

| 样本 | 比对像素 | 超差像素，`60b61e4` → 本次 | 本次最大通道差 |
| --- | --- | --- | --- |
| 背景 | 5,376,000 | 4,288,069 → 0 | 1 |
| 横排单层文字 | 5,376,000 | 1,212,755 → 0 | 1 |

[独立宿主](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L596)以字号 28px、区域高度 40px 验证 `ellipse 2em 40%`，按 56px 和 16px 的半径检查着色。Android API 34 和 iOS 27 模拟器分别在 1、1.5、2、3 倍及切回 1 倍时验证最近边圆形、显式半径重复椭圆和最近角椭圆。宿主分层与整页绘制逐像素一致。标准字形内部与同尺寸背景的蓝色通道最大差为 1，标准与多看写法在相邻行的最大通道差也为 1。未在多看客户端实测，竖排和圆锥渐变的限制仍见上节。

隔离包 SHA-256 为 `3d903b92047552d60525919257c2272c18bab17b0b6a314b12c5e7373d6a0e26`。主仓桌面通过 2,468 项，缺表格和脚注冻结样书跳过 4 项。iOS 原生测试通过 2 项。独立引擎和带组件宿主分别通过 92 和 100 项。上一版预编译的 100 项测试直接加载新包通过。两套示例通过四目标编译，两个 AAR 未检出不兼容调用。六份公开签名、两个推荐包的 JVM 公开描述符和分页指纹 v40 未变。反射变化见[历史径向渐变类型的兼容边界](#历史径向渐变类型的兼容边界)。旧分发包未改动。

### 回翻长章的等待和页面通知

[翻页预览](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1008)在上一章完成前仍显示原页。[末页查询](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1202)要求整章完成，未排完时的最后一页可能继续变化。此前显式翻页会使目标章的每次稳定页交付都尝试唤醒宿主，接收方重复绑定图片、更新预算和刷新页面状态。

[交付策略](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1891)保留首页、定位页和完整末批的及时交付。分页跨章仍优先排版，中间页按原有的 8 页或 48 毫秒条件合并。普通导航和连续滚动的显式目标仍可立即交付。48 毫秒只在出现稳定页时检查，通道已满会继续合并，不能作为等待上限。未关闭取消、任务归属或完整性检查。

[调度器](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/PaginationScheduler.kt#L28)没有等待者时跳过优先级查询。[单页交付](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/PageComposer.kt#L1636)省去临时子列表，正文和表格行分别计量。[预算上界](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderChapterCache.kt#L187)按各章独占资源估算，包含位图、字体、内容和段落缓存。只在可能超限时进入原去重及淘汰逻辑。见[调度回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/ReaderSessionTest.kt#L376)和[共享字体与缓存边界](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/ChapterCacheBudgetTest.kt#L69)。

[独立宿主](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L353)从第二章章首回翻到上一章第 40 页，验证原文、可见范围、回弹、再提交和持久化回调。Android API 34、iOS 27 模拟器使用同一隔离包，在 1、1.5、2、3 倍及再次 1 倍密度下重新开书。每轮都能在宿主画布绘出预览末页，回弹后提交至 `epubcfi(/6/2!/4/80/1:0)`，逐页回到书首再翻至第二章。尚未在真机测量帧率或峰值内存。

与 `af5dafe` 的隔离包对照。桌面 JVM 17，最大堆 768 MiB，新旧进程交替运行。每次测量从发起回翻前开始，至预览返回真值并提交结束，不含动画。下表汇总各版全部有效样本，P95 用最近秩。通知为会话页面发布计数的增量，可能包含同期其他章节的交付。界面线程指桌面宿主的调用线程，分配量来自 JVM 线程计数器。

| 场景 | 回翻耗时 P50，毫秒 | 回翻耗时 P95，毫秒 | 通知次数中位数 | 调用线程分配字节中位数 | JVM 总分配字节中位数 |
| --- | --- | --- | --- | --- | --- |
| 160 页，逐段强制换页 | 115.56 → 113.25 | 129.26 → 127.30 | 161 → 21 | 1,170,692 → 292,048 | 32,311,392 → 31,455,668 |
| 46 页，多看简易脚注，自然换页 | 325.60 → 327.95 | 335.03 → 333.63 | 46 → 8 | 618,000 → 368,292 | 96,488,536 → 96,391,460 |

- 强制换页使用 440 × 180 CSS 像素、18px 正文、32px 行高，每段含小字和粗体。从第二章章首恢复后立即回翻，每轮新开会话。每版 6 个进程，各预热 10 次，测量 21 次，共 126 次。两版均到达第 160 页，末页首 CFI 相同。
- 自然换页使用六章合成 EPUB，360 × 520 CSS 像素、18px 正文、30px 行高。第 1、4 章各含 240 段中文和 240 个带 `alt` 的 `duokan-footnote`，章尾另加一段标记。同一会话交替跳至第 5、2 章，章首就绪后立即回翻。每版 4 个进程，各预热 6 次，测量 16 次，共 64 次。两版目标末页预先就绪均为 0 次，全部落在正确章节第 46 页。等待预览回调的中位数从 325.45 变为 327.80 毫秒，未观察到提速。收益主要是减少调用线程分配和通知，仍需正向排完上一章。

隔离包 SHA-256 为 `77db77e6f637832a09602a6dea018bafa636c4de2bff9d8af3c8a82a444a9655`。主仓桌面通过 2,470 项，缺表格和脚注冻结样书跳过 4 项。iOS 原生测试通过 2 项。独立引擎和带组件宿主分别通过 93 和 101 项，旧版预编译的 100 项宿主测试可直接加载新包。两套示例通过四目标编译。两份 AAR 未检出不兼容调用。六份公开签名、两个推荐包的 JVM 公开描述符和分页指纹 v40 未变。原分发包未替换。

### 横排两端对齐与原文位置

[单行测量](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/CjkJustification.kt#L173)在同一章内最多保留 32 项。自然行和拉伸后的行按最近使用顺序淘汰。临时测量零字距和采样字距时不占用缓存。最终行的键包括带样式文字、排版输入、对齐模式、可拉伸间隙和额外宽度。[回归用例](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/TextJustifyProductTest.kt#L244)覆盖重复段落、不同宽度和被注音锁定的间隙。宿主不能用 `TextLayoutResult` 的对象身份区分原文行，同一份布局可以对应多个 CFI。

- 桌面独立宿主用旧包编译，分别加载 `f184836` 和隔离新包。八种正文组合使用 188、237、279 像素宽和 1、1.5、2、3 倍密度，另测上节脚注样书首章的四种密度。100 组共 784 页，原文偏移、首尾 CFI、行框、基线、字符框、点击定位与页面 ARGB 的 CRC32 逐页一致。两份记录的 SHA-256 均为 `75f573a7652cbbb3cbb6cdfdbccd39ddd71ec506fcb0044a58d96ee44a32915e`。此项检验新旧引擎的等价性。
- Android API 34 与 iOS 27 模拟器各以 1、1.5、2、3、1 倍密度连续翻页并在宿主画布绘制。每轮 8 页，24 行重复文字复用同一布局，逐行点击得到 24 个不同的 CFI。Android 首次启动时测试应用重复写入样书，读取空 ZIP 失败，单次冷启动复测通过。Android 复测所用引擎 AAR 与最终隔离包逐字节相同。iOS 并发问题及适用范围见[文字缓存](#桌面端与移动端文字缓存)。

沿用上节六章样书和回翻流程，第二组把第 1、4 章的脚注显示文字从相同的“注”换成每章 240 个不同的汉字。每组新旧包交替启动，各 4 个独立 JVM，每次预热 6 轮再测 16 轮。下表汇总各版每组 64 次回翻至提交的耗时及期间 JVM 分配量。分配量含同时运行的后台任务，不代表常驻内存或原生内存峰值。

| 注号 | 回翻耗时 P50，毫秒 | 回翻耗时 P95，毫秒 | JVM 总分配字节中位数 |
| --- | --- | --- | --- |
| 全部相同 | 323.26 → 315.00 | 333.45 → 326.77 | 96,275,928 → 88,789,744 |
| 每章各不相同 | 578.22 → 571.84 | 600.15 → 592.47 | 138,584,764 → 138,292,144 |

两组预排命中均为 0，全部到达目标章第 46 页，末页首 CFI 一致。注号相同时，回翻耗时中位数降低约 2.6%，JVM 分配量中位数降低约 7.8%。注号各不相同时，分配量差约 0.2%，且单次最长耗时从 607.67 变为 628.76 毫秒。不能据此推断普通书籍或移动端的提速幅度。

另用相同注号的样书各运行 39 轮，JVM 飞行记录延迟 3 秒开始。含 `CjkJustification.stretch` 的调用栈分配采样权重合计由约 1.71 GB 降到 0.96 GB。这项采样用于定位开销，不能直接换算每轮节省的字节数。

隔离包 SHA-256 为 `d16643051ac61ced7bb166eaef96e5810448defa190042ae2c9b0282233caab6`。主仓桌面通过 2,473 项，缺表格和脚注冻结样书跳过 4 项。iOS 原生通过 3 项，独立引擎和带组件宿主分别通过 93 和 101 项，上一开发版预编译的 101 项测试通过。两套示例均通过四目标编译。两份 AAR 未检出不兼容调用，六份公开签名和推荐包的 JVM 公开描述符无变化。正式发行仍须按[发布前检查](#发布前必须解决的问题)分配新版本。

### 圆锥渐变与独立绘制

[解析入口](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssDeclarations.kt#L1192)按 [CSS Images 4 的圆锥渐变语法](https://drafts.csswg.org/css-images-4/#conic-gradient-syntax)处理起始角、中心和[角度色标](https://drafts.csswg.org/css-images-4/#typedef-angular-color-stop)。接受百分比、零、四种角度单位和双位置色标。非法声明不会覆盖已有标准背景。后续补充的过渡提示和指定插值空间见[渐变插值与浮动文字](#渐变插值与浮动文字)。多看填色沿用标准渐变语义，未与多看客户端对照。

[画刷](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderGradient.kt#L377)保留渐变区域，按一圈可见范围截取色带，跨越边界时补上插值颜色。重复渐变保留首色标的相位，零周期沿用 Chrome 实测的末色。重复展开超过 4,096 个色标时使用一周期的加权平均色。[绘制回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GradientPaintTest.kt#L133)覆盖偏心、逆序、负角度、整圈外色标、零周期和极短周期。

[独立宿主回归](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L604)用同一渐变分别画背景、标准渐变字和多看文字。首次实现中，1 倍密度的像素 (51, 16) 正好落在 45° 接缝上，背景为红色，文字为蓝色。单纯重排色标在 1.5 倍密度仍有差异。现为斜向旋转预留 1/4096 度的舍入余量，优先取顺时针一侧。半径 2,048 像素处的位移小于 0.01 像素。宿主整页与分层绘制均通过 1、1.5、2、3 倍验证。

桌面独立宿主用同一份程序加载 `3258ff2` 和新包。Chrome 159.0.8154.108 关闭 GPU，使用 240 × 40 CSS 像素区域、白底和 28px Menlo，覆盖 20 组背景及相同样式的文字，分别取 1、2、3 倍截图。任一 RGB 通道相差超过 2 计为超差。

| 样本 | 比对像素 | 超差像素，旧版 → 新版 |
| --- | --- | --- |
| 背景 | 2,688,000 | 2,684,747 → 84 |
| 文字区域，含抗锯齿边缘 | 2,688,000 | 759,382 → 28,811 |

新版有 84 个背景像素落在 `from -.125turn at right 3em bottom 12px` 的斜向颜色分界，3 倍截图与 Chrome 取色相反，最大通道差 255，其余背景最大通道差 1。按两侧 RGB 最低通道均不超过 2 近似统计实心文字，527,592 个像素中有 5 个超差，均在同一斜向分界。三色渐变字仍有抗锯齿差异。这组结果不能外推到所有书籍、字体或屏幕。

Android API 34 和 iOS 27 模拟器使用解压后的引擎，验证越界色标、偏心重复渐变和相对字号边距。两端分别在 1、1.5、2、3 倍再切回 1 倍时整页与分层绘制相同。逐行对照多看与标准填色，最大通道差 1。未覆盖真机。

[底层类型](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssValues.kt#L1520)保留单参数构造、解构、默认复制和替换色标。用旧包编译的 Kotlin 程序直接加载新包，以上调用及默认实例的散列和字符串对照通过。`CssConicGradient::class.isData` 从 `true` 变为 `false`，依赖数据类反射的宿主需要适配。JVM 字节码可见内部四参数构造和带模块后缀的角度、中心读取方法，不承诺其 Java 调用兼容性。两个推荐包的 JVM 公开描述符与六份 Kotlin 签名未变。

隔离包 SHA-256 为 `5d8d628a0d2c6df6fd983c48fc4290d60dca2590e05790c35bfca0ee7a7c6edf`。主仓桌面通过 2,476 项，缺冻结表格及脚注样书跳过 4 项。iOS 原生通过 3 项。解压后的纯引擎和带组件宿主分别通过 94 项和 102 项，旧开发包预编译的 101 项宿主测试可直接加载新包。两个示例均通过四目标编译。两份 Android AAR 未检出不兼容调用。首版归档与校验文件保持原样。

### 多看出血与跨版本位置恢复

[贴边判定](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/PageBleed.kt#L32)限制普通图文的扩展范围。[图片排版](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ChapterLayout.kt#L438)仅为请求横向出血的图片判定可用宽度，宽度变化时复用已解析的路径、位图和固有尺寸。全向整纸扩展和满宽图的限宽规则见[兼容性说明](多看扩展兼容性.md)。

[独立宿主](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L280)在 160 × 140 正文和四周留白的纸面上依次绘制三张 64 × 32 图片。第一张未同时贴近两侧，左边保留在 0。第二张右对齐至纸面 168，第三张下沿与后文起点同为 96。Android API 34 和 iOS 27 模拟器按 1、1.5、2、3、1 倍密度验证图片框、宿主替换绘制、边缘像素和 CFI 命中。iOS 首次跑完整套宿主检查时在贴边检查通过后超时，同一程序单独重跑通过。未验证真机和多看客户端。

[布局指纹](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1711)从 v40 升至 v41。[恢复逻辑](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1570)仅在提示页包含目标 CFI 时使用页号。仓外桌面宿主用 `cceb3b2` 的隔离包保存连续 32 张宽度为 82% 的图片中最后一张的位置。同一内容版本下，保留旧分页索引和空缓存两次均由第 32 页恢复到第 16 页第二张图，CFI 不变。另测连续滚动，旧切片偏移 17.5 在新布局下重算为 65.6 个 CSS 像素，仍指向同一原文。

隔离包 SHA-256 为 `f948c77e157dc048e0f738bc47d300832f5104a2541ec5632570a6649e43cb21`。主仓桌面通过 2,481 项，缺表格和脚注样书跳过 4 项，iOS 原生通过 3 项。独立引擎与带组件宿主分别通过 95 和 103 项，上一开发包预编译的 102 项测试直接加载新包通过。六份 Kotlin 签名和两个推荐包的 JVM 公开描述符未变。两套示例均通过四目标编译，两份 Android AAR 未检出不兼容调用。首版归档校验通过，本次未发布新版本。

### CSS 颜色转换、绘制与边框分页

[颜色解析](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssColor.kt#L31)按 CSS Color 4 的 [Lab 和 Oklab](https://www.w3.org/TR/css-color-4/#lab-colors)、[预定义空间](https://www.w3.org/TR/css-color-4/#predefined)及[转换矩阵](https://www.w3.org/TR/css-color-4/#color-conversion-code)实现。D50 空间先做色适应，转到线性 sRGB 后才裁剪通道。`rec2020` 跟随 Chrome 159 的分段传递曲线，与规范的 2.4 次幂曲线不同。接口仍输出八位 sRGB。后续的渐变插值会保留超域色标的线性光分量，最终仍输出 sRGB。

- [声明测试](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssColorTest.kt#L92)覆盖百分比、角度、负彩度、缺失通道、透明度和非法数值。[多看填色](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/css/CssAliasParityTest.kt#L88)覆盖变量、首色及无效声明回退。
- Chrome 159.0.8154.108 使用 sRGB 画布，对照解压后的桌面包。用 `CSS.supports` 和 `getImageData` 检查 6,696 组输入，双方均拒绝 828 组。有效输入中 5,749 组完全一致，119 组最大通道差为 1。样本包括 12 种新写法各 250 组随机值、常用颜色及分隔符组合。浏览器对照使用不透明色，半透明通道另由单元测试验证。
- [独立宿主](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L696)验证 32 像素高的渐变盒、四周 4 像素的 Lab 边框和下一行多看填色。将私有填色改为等价的标准 `color` 后，在 Chrome 的 1、2、3 倍密度截图中，正文同样从 40 CSS 像素开始。边框、右侧色带和字内取色一致，左侧红通道为 190，引擎为 191。
- [边框简写](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssBorderDeclarations.kt#L153)此前可能因颜色无法识别而整体失效。[布局指纹](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1711)升至 v42。给连续 32 张图片的容器加上 8 像素 Lab 边框，以 `8677b56` 开发包保存第 11 页首图。保留旧索引和空缓存两次均恢复到第 16 页同一张图。另测连续滚动，旧偏移 17.5 重算为 61 CSS 像素，原文 CFI 不变。
- Android API 34、iOS 27 模拟器用 1、1.5、2、3、1 倍密度检查边框、渐变、文字带与原文命中。Android 将样例中的现代颜色全部替换为等值十六进制颜色后，三种画法的对应位图均逐像素一致。直接比较[不透明整纸](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderPage.kt#L500)与[文字带](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubPageData.kt#L143)，字形覆盖范围相同，`SrcAtop` 与 `SrcOver` 导致的最大通道差为 1。宿主先铺白底、透明纸色绘制整页时，文字区域逐像素一致。未覆盖真机和多看客户端。

[通道读取](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssColor.kt#L99)避免重复拆分和复制列表，常用短整数直接读取。桌面 JDK 17 对照上一开发包和隔离包，各用三个进程，每种输入预热 20 批，测量 31 批，每批 5,000 次，取各进程中位数的中位数。下表只测单个颜色解析，不代表整书提速。

| 输入 | 旧版 → 新版，每次纳秒 | 旧版 → 新版，每次分配字节 |
| --- | ---: | ---: |
| `#abc` | 9 → 10 | 16 → 16 |
| `rgb(1,2,3)` | 141 → 119 | 600 → 336 |
| `rgba(255, 0, 0, 0.5)` | 221 → 174 | 848 → 511 |
| `rgb(120 20% 0 / 50%)` | 255 → 145 | 1,096 → 416 |
| `hsl(120 100% 50%)` | 310 → 169 | 1,160 → 344 |
| `color(srgb-linear 0 .5 1)` | 260 → 231 | 1,152 → 904 |
| `color(srgb none 50% 1 / none)` | 244 → 159 | 1,376 → 728 |

隔离包 SHA-256 为 `ad5dd3c549323bfe807ec4807006b9d96fd94c65716f995a1e4f8363221b3f06`。主仓桌面通过 2,485 项，表格和脚注样书缺失跳过 4 项。iOS 原生通过 3 项。独立引擎和带组件宿主分别通过 96、104 项，上一开发包预编译的 103 项测试直接加载新包通过。六份 Kotlin 签名和推荐入口的 JVM 公开描述符不变。两套示例通过四目标编译，两份 Android AAR 未检出不兼容调用。首版归档未覆盖。

### 渐变插值与浮动文字

[声明解析](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssDeclarations.kt#L1054)和[取样](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/GradientInterpolation.kt#L81)参照 [CSS Images 4](https://www.w3.org/TR/css-images-4/#coloring-gradient-line) 与 [CSS Images 3](https://www.w3.org/TR/css-images-3/#coloring-gradient-line)。非居中过渡提示按 [Chromium 的九点近似](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/css/css_gradient_value.cc#L271-L396)处理。透明度参与预乘，部分超出 sRGB 的色标在线性光空间保留扩展分量。支持范围和剩余限制见[使用指南](API使用指南.md#渐变颜色与过渡提示)。

- [声明回归](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/GradientCssTest.kt#L229)覆盖等价声明、复制和非法前缀。底层 `stops` 只列出作者色标，两个列表相等不表示画面相同。渐变对象的相等性和哈希同时考虑空间、过渡提示与超域颜色。用同长度的普通列表调用 `copy` 会保留提示和未改色位置的扩展分量，改变长度时仅保留插值空间。推荐宿主复用页面绘制对象。
- [像素回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GradientPaintTest.kt#L255)覆盖三种渐变、透明度、超域色标和提示。仓外以 Chrome 159.0.8154.108 的 sRGB 截图对照隔离包，共 64 组背景，每组 176 × 40 CSS 像素，密度为 1、2、3。逐像素取 RGB 三通道最大绝对差，6,307,840 个像素中，差值超过 2 的数量从 `cdb74c1` 的 5,635,407 降至 100，峰值从 255 降至 3。剩余 100 个均来自 `in a98-rgb` 的红蓝渐变。此结果只覆盖所测样本。
- 普通 sRGB 且无提示和超域分量时沿用原画刷。其他渐变按需细分，深度最多 12，累计色标达到 4,096 后停止补点，后续作者色标仍保留。上述 64 组里 57 组需要取样，展开后中位数 27 个，最多 75 个。57 组同宽重取均复用列表，48 组从 176 改到 264 仍复用。桌面 JDK 17 对 Oklab、25% 提示、Display P3 超域色标、带 5px 起点的 Oklab 分别预热并读取 10 万次，线程计数器测得同宽缓存命中各分配 0 字节。测量仅含取样入口，不含首次展开、画刷和整页绘制。
- [浮动文字](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ChapterLayout.kt#L1154)允许只含渐变的行内背景继续参与绕排。引入显式空间后，原先被忽略的背景会触发块流回退，176 × 100 的样例首屏原文末偏移从 88 降到 78，修复后回到 88。[左右浮动测试](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L742)核对同排基线、避让范围、两端颜色和原文命中。
- 既有渐变也会改变绕排，[布局指纹](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1711)升至 v43。仓外以 32 组左浮动渐变标题和正文验证，上一开发包保存的末页 CFI 从页下标 18 恢复至 17，复用旧缓存和空缓存的结果一致。连续滚动保留原 CFI，偏移从 17.5 重新计算为 120。
- [独立宿主](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L615)比较整页和单独文字带。仓外 Android API 34 与 iOS 27 模拟器按 1、1.5、2、3、1 倍依次重排，分别核对 Oklab 线性渐变、线性光径向渐变和带角度提示的圆锥渐变。两端各 15 组，整页与分层输出一致，标准裁字与多看文字逐像素一致。与相同背景的字内样本比较，Android 共 43,387 点，通道最大差 1，iOS 共 41,850 点，最大差 0。Chrome 不执行多看私有属性，未对照多看客户端或真机。
- iOS 首次运行仓外组合测试时，两端对齐段落的首字中心 `cfiAt` 返回空值，发生在渐变检查之前。当时并行执行构建，测试设有 30 秒总时限，日志不足以确认原因。同一可执行文件随后两次完整通过。发布前应在独占设备复测，区分会话失效与实际命中失败。

隔离包 SHA-256 为 `9be92ba189dafe3f91b98b318ae5200e5784eb89315587772dd7b9c78fd436f6`。桌面通过 2,488 项，缺表格和脚注样书跳过 4 项，iOS 原生通过 3 项。独立引擎与带组件宿主分别通过 98 和 106 项。上一开发包的 104 项预编译测试直接加载新包通过。六份 Kotlin 签名和推荐包的 JVM 公开描述符不变。两套示例均通过四目标编译，两份 Android AAR 未检出不兼容调用。首版归档校验通过，未发布新版本。

### 重复读取排版结果与滚动窗口

自建界面反复读取 [currentPage](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubReading.kt#L58) 和 [slices](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubScrolling.kt#L22) 时，先前会重新创建视图以及整个滚动窗口内的所有切片。现在[章节交付结果](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderChapterCache.kt#L46)只记录最近一次访问的分页视图和当前滚动窗口。窗口创建时固定片段引用，按访问的下标创建切片。导航时释放窗口，替换章节时同时释放两类缓存。已访问的切片及其延迟读取的行、图片等数据会留到窗口替换，宿主长期持有旧列表会延长这些对象的生命期。

[位置暂存](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L844)合并了会话状态、导航代次、章节范围和片段查找，保留实际片段身份校验，避免已裁剪的旧末页覆盖新位置。[独立宿主测试](../integration/consumer/src/desktopTest/kotlin/ReadingFeaturesTest.kt#L191)验证重取视图、导航前后首次访问旧列表、回位确认、切换模式与重排。对象复用属于实现细节。宿主仍以页面交付和自身绘制状态为准，见[连续滚动界面](API使用指南.md#自建连续滚动界面)。

桌面 JDK 17 使用相同的仓外宿主对照 `d70ff05` 与本轮隔离包。首章每段强制换页，另有一页邻章，正文 320 × 320 CSS 像素。各启动三个 JVM，每进程取 31 轮的中位数，再取三进程中位数。首次读取通过切换模式重建窗口，计时仅包含获取列表和中间切片首行，预热 2,000 次。其他读取预热 12 轮，每轮 160 或 500 次。字节为调用线程分配量，不代表常驻内存或整帧开销。

| 操作 | 窗口切片数 | 每次纳秒，旧 → 新 | 每次分配字节，旧 → 新 |
| --- | ---: | ---: | ---: |
| 新窗口首次取中间切片首行 | 17 | 584 → 1,542 | 2,752 → 1,352 |
| 新窗口首次取中间切片首行 | 161 | 2,917 → 1,959 | 18,960 → 3,304 |
| 新窗口首次取中间切片首行 | 641 | 10,208 → 3,458 | 74,960 → 10,024 |
| 重取列表 | 641 | 9,741 → 14 | 74,224 → 0 |
| 重取中间切片首行 | 641 | 9,850 → 33 | 74,960 → 0 |
| 重取分页视图首行 | 641 | 89 → 33 | 808 → 0 |
| 同一切片暂存偏移 | 641 | 102 → 95 | 72 → 72 |

短窗口首次取行多约 1 微秒。重复读取三个窗口的列表与首行均未测到新增分配。暂存位置耗时在 161 个切片时从 198 增至 230 纳秒，结果随窗口和预热变化，不能断言所有场景均加速。

Android API 34 和 iOS 27 模拟器使用同一隔离包，以 1、1.5、2、3、1 倍密度依次开书。各次窗口由 1 个切片增至 41 个，旧列表的大小与末页高度不变。每次重复取视图 200 次，验证导航、重排和旧位置拒绝。两端均验证了同一首字在会话活动时命中，主动取消后原排版数据仍有矩形，交互返回空值。仓外组合测试总时限从 30 秒调到 120 秒，包含构建并行时的运行。停止其他构建后 iOS 又独立运行三次，每次五组各 24 行中文均命中不同 CFI，用时约 3.0 至 3.8 秒。上轮偶发失败当时没有记录会话状态，仍不能确定原因。未在真机验证。

隔离包 SHA-256 为 `de6a2fdf1be2a80040a6fb39066e6c1308942159459e47e5709a5e7f8d0856a9`。桌面通过 2,488 项，表格和脚注缺样书跳过 4 项，iOS 原生通过 3 项。独立引擎和带组件宿主分别通过 99 和 107 项。上轮预编译的 106 项测试直接加载本轮包通过。六份 Kotlin 签名和两个推荐包的 JVM 公开描述符不变，两个示例均通过四目标编译。两份 Android AAR 合计检查 1,365 个类，未发现已知不兼容集合调用。首版归档校验通过，未发布新版本。

### 渐变中的当前文字色和单个色标

[CSS Color 4](https://www.w3.org/TR/css-color-4/#resolving-other-colors) 要求继承时保留 `currentColor` 关键字。引擎在级联后按元素解析，保留双位置色标、现代颜色和显式插值空间。见[继承测试](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/GradientCssTest.kt#L285)。[CSS Images 4](https://www.w3.org/TR/css-images-4/#typedef-color-stop-list) 的色标列表允许只有一个色标。此时按[瓦片区域](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GradientPaintTest.kt#L304)直接填色，省去渐变着色器。

桌面用 Chrome 159.0.8154.108 的 sRGB 输出对照 64 组标准 CSS 背景，每组 176 × 40 CSS 像素，密度 1、2、3 倍，共 6,307,840 像素。相对 `6c9e868`，单通道最大差值从 255 降到 2，差值超过 2 的像素从 5,705,300 降到 0。另复测上一轮的 64 组插值和提示样例，仍有 100 个像素差值为 3。3,032 条独立颜色输入的解析结果与上一轮相同。

当新支持的渐变取代 `url(cover.png)` 时，[浮动文字绕排](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L742)会改变。在 176 × 100 的页面上，左浮动和固定宽度右浮动的首屏末偏移均从 78 变为 88。布局指纹升至 v44。用 v43 的分页缓存和阅读位置重新打开重复 32 组浮动标题的样书，原 CFI 所在页索引从 18 变为 17，另一处滚动位置的偏移从 17.5 变为 120。两次恢复都与空缓存结果相同。

Android API 34 和 iOS 27 模拟器按 1、1.5、2、3、1 倍密度依次验证红色、Display P3 红色和单色标圆锥渐变。两端各 15 组，整页与宿主分层绘制逐像素相同。[标准裁字与多看填色](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L628)的字形像素相同。Android 抽取 43,619 个字内像素，与背景最大通道差为 1，iOS 抽取 41,850 个，最大差为 0。多看填色取继承文字色是本库的兼容选择，未与多看客户端或真机对照。

隔离包 SHA-256 为 `f85de4f50c24aac086a090d2d349aed62f24b165b6ec1ce8b77d2c035fcd1f3a`。桌面通过 2,492 项，缺样书跳过 4 项，iOS 原生通过 3 项。独立引擎和带组件宿主分别通过 100 和 108 项。上一轮预编译的 107 项测试直接加载本轮包通过。六份 Kotlin 签名和两个推荐包的 JVM 公开描述符不变。两套示例均通过四目标编译，两份 Android AAR 共检查 1,367 个类，未发现已知不兼容集合调用。首版归档校验通过，未发布新版本。

### 多层盒阴影与多看文字阴影继承

按 [CSS Backgrounds 3 §6.1](https://www.w3.org/TR/css-backgrounds-3/#box-shadow) 绘制外阴影、盒背景和内阴影。同类阴影从后往前画，第一层在最上方。小圆角按规范的三次曲线扩张，内阴影按边框内沿裁剪。不透明背景下外阴影的裁剪边界向内避开一个设备像素，减少重复抗锯齿造成的白缝，参考 [Chromium 的边界裁剪](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/paint/box_painter_base.cc#L166-L197)。跨页拆开的片段沿用原有绘制限制。

[文字阴影](https://www.w3.org/TR/css-text-decor-3/#propdef-text-shadow)默认继承。Chrome 159 中，父级字号为 10px、子级字号为 20px 时，继承的 `1em` 偏移仍为 10px。父级红色、子级蓝色时，省略颜色和写 `currentColor` 的两层均变蓝，显式的红色不变。[级联测试](../epubflux-engine/src/commonTest/kotlin/dev/composeepub/demo/css/TextShadowCssTest.kt#L74)还验证盒阴影显式继承和两种多看别名。多看写法属于引擎兼容处理，未与多看客户端对照。

桌面使用 Chrome 159.0.8154.108，强制 sRGB，按 1、2、3 倍密度比较每组 176 × 40 CSS 像素的完整背景。表中统计任一 RGB 通道差值超过 2 的像素。旧版为 `9979623`。

| 样例 | 组数 | 对照像素 | 旧版超差 | 新版超差 | 新版最大通道差 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 直角、叠层、半透明、显式或省略颜色、非法声明回退 | 32 | 3,153,920 | 398,748 | 0 | 0 |
| 小数偏移、负扩张与大范围内阴影 | 24 | 2,365,440 | 8,480 | 0 | 1 |
| 圆角、混合直角、透明边框，无模糊 | 12 | 1,182,720 | 54,613 | 130 | 53 |
| 模糊，含叠层与圆角 | 12 | 1,182,720 | 133,011 | 63,086 | 19 |

直角内阴影在同一路径加入内外矩形。试过直接用矩形作差裁剪，`0.125px` 的偏移出现单通道差值 28，故保留路径的部分像素覆盖。见[圆角与小数偏移回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintTest.kt#L763)。模糊和圆角仍有栅格化差异。

用独立宿主在桌面 JVM 的 176 × 230 离屏画布重复调用 `EpubBackground.draw`，盒子为 128 × 20，无模糊。每组 600 次，预热 12 组后取 31 组中位数，新旧包交替启动，各取五个进程的中位数。分配量由 JDK 17 的线程计数器读取，不含原生图形内存。

| 内容 | 每次纳秒，旧 → 新 | 每次分配字节，旧 → 新 |
| --- | ---: | ---: |
| 纯底色 | 5,069 → 5,065 | 368 → 368 |
| 单层外阴影 | 6,147 → 5,651 | 664 → 424 |
| 单层内阴影 | 6,240 → 6,136 | 776 → 560 |
| 三层外阴影 | 6,167 → 6,625 | 744 → 456 |
| 两层内阴影、两层外阴影 | 6,183 → 8,112 | 744 → 728 |

直角无模糊外阴影直接画矩形，同类阴影共用裁剪。旧版多层样本只绘制第一层，新版绘制所有层，四层混合样本每次多用约 1.9 微秒。该对照只测重复绘制，不代表整本书的排版速度。

[独立宿主](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L771)按设备密度对照背景单独绘制和整页绘制的中心行。Android API 34 和 iOS 27 模拟器以 1、1.5、2、3、1 倍密度分别绘制四个盒子和三行文字。两端各五次，整页与分层绘制的完整位图逐像素相同。标准写法与两种多看别名在各自平台的蓝色继承层和红色固定层命中数一致。未在真机验证。

隔离包 SHA-256 为 `832804e35d02f428337eaea8c645a2bd40102609bf78e6962ea7da4f70f35ad4`。桌面全量首次与移动端构建并行时，脚注字体用例在[等待首屏](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/ReaderFootnoteFontPaintTest.kt#L191)时超过 5 秒。保持原超时限制，单独重跑全量通过 2,497 项，缺样书跳过 4 项，前述用例耗时 1.417 秒。尚不能确定首次超时原因。iOS 原生通过 3 项。纯引擎和带组件宿主分别通过 101 和 109 项。上轮预编译的 108 项测试直接加载本轮包通过，六份 Kotlin 签名与两个推荐包的 JVM 公开描述符不变。两套示例各通过四目标编译。Android AAR 共检查 1,368 个类，未发现已知不兼容集合调用。首版归档校验通过，未发布新版本。

### 独立接入工程和包内文档

`58ad7fc` 的隔离包里，[API 使用指南](API使用指南.md)有四个本地链接指向未随包分发的文件。开发版 ZIP 现包含[多看兼容说明](多看扩展兼容性.md)和[独立消费工程](../integration/consumer)。文档中只有源码仓库才提供的多看测试及内部实现，在 ZIP 中按文件名与行号标出。指向独立宿主的链接可直接打开。[跨章回翻](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L353)改为指向实际等待上章末页的用例。

- [打包校验](../build.gradle.kts#L56)逐个检查 Markdown 内联链接的本地文件或目录。人为加入指向缺失文件的链接后任务失败，错误包含文档和目标路径，未留下旧摘要。恢复后重打两次有效包的 SHA-256 均为 `744faac1287605cec9b7bb50411bb6d270df5999a649bd2698a709981700ac87`。另在解压后核对全部 43 个本地链接，包括标题和 Kotlin 行号。构建任务不检查锚点语义或外部链接。
- 在 macOS arm64 的中文带空格目录解压，清除专用字体环境变量，从包内三个工程各自的 `./gradlew` 离线运行。两套示例各通过桌面、Android Release 和两个 iOS arm64 目标编译。纯引擎通过 101 项，含组件通过 109 项。依赖报告显示纯引擎只取 `epub-engine-desktop`，组件模式还取 `epub-compose-desktop`。仅复制验收工程、缺少包内文件仓库时，Gradle 在该目录查找引擎失败，未使用本地快照。
- 另用仓外 KMP 宿主移除两个 Compose 插件，仅启用 Kotlin Multiplatform 和 Android Library 插件，保留同一引擎坐标。桌面测试运行时单独提供 `org.jetbrains.skiko:skiko-awt-runtime-macos-arm64:0.9.22.2`，沿用原依赖图中的版本。首次编译 iOS 时 Gradle 报元空间不足，改用 `-Dorg.gradle.jvmargs="-Xmx1g -XX:MaxMetaspaceSize=768m"` 后四目标编译通过，桌面 101 项通过。该结果只覆盖非组合函数的用法，引擎仍传递依赖 Compose UI。其他操作系统和处理器需要匹配的运行时。
- 文件仓库与上一轮隔离包逐文件相同。两份 Android AAR 的 1,368 个类通过集合调用检查。首版归档未改动。当时的隔离包仍使用旧坐标，仅供内部验证。

### 纯引擎示例的翻页快照

用带浮动文字和渐变背景的 EPUB 运行 `ccaa5ea` 的解压包，半程帧与首尾页拼接结果有 136 个像素的单通道差值为 1。[翻页示例](../sdk/examples/engine/src/commonMain/kotlin/Read.kt#L44)现在将两页分别渲染一次，再用裁剪和平移绘制半程帧。当前页交给 `onFrame` 后仍需参与合成，回调应保持位图只读。三张 360 × 480 位图同时存在时，四通道像素数据共约 1.98 MiB，不含编码和图形后端开销。

- 仓外解压后从包内 `examples/engine` 运行，书名及输出目录含中文和空格。浮动渐变样书的首尾 PNG 与改动前逐字节相同。同章和跨章各检查 172,800 个像素，半程帧左半与当前页左半相同，右半与目标页左半相同。跨章原文位置与不导出图片的终端模式一致。单页书仅输出 `01-current.png`。
- 桌面 JVM 比较渐变样书从首帧回调到末帧回调的耗时，包含取得目标页的等待，不含 PNG 编码和写盘。每个进程预热 9 次、测量 21 次，各取 3 个进程中位数。原版分别为 10.655、12.431、11.483 毫秒，快照版为 10.915、11.744、10.785 毫秒。两组范围重叠，无法据此推断实际设备的帧率。
- 最终隔离包 SHA-256 为 `15ca0b25de88d622e9fdc20daff5da056b0ef3a12d330e666a1a0b19fa19614a`。43 个本地链接有效，包内独立宿主分别通过 101 和 109 项，两套示例各通过四目标编译。两库的文件仓库与修改示例前逐文件相同。

### 极坐标渐变与色相路径

以下记录对应 `c7d9df1` 之后的开发快照。核对已归档的候选包时请使用随包测试或 `c7d9df1` 的源码验收工程，最新源码增加了旧包未实现的绘制断言。

[声明解析](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssDeclarations.kt#L1054)依照 [CSS Images 4](https://www.w3.org/TR/css-images-4/#coloring-gradient-line) 处理插值方法。[色相方向](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/GradientHue.kt#L47)依照 [CSS Color 4](https://www.w3.org/TR/css-color-4/#hue-interpolation) 选择，保留半圈的方向和同色长弧。路径、色彩空间均参与渐变相等性与复制，见[级联测试](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/GradientCssTest.kt#L254)。仅在极坐标插值时额外检查区间两侧，防止中点恰落在直线上而漏掉色域边界的转折。过渡提示按 [Chromium 的色标展开方式](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/core/css/css_gradient_value.cc)处理，每个子区间重新选弧。见[像素测试](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GradientPaintTest.kt#L280)。

仓外用 Chrome 159.0.8154.108 的 sRGB 截图和独立桌面宿主逐像素比较。每种背景 176 × 40 CSS 像素，分别用 1、2、3 倍密度绘制。差值取八位 RGB 三通道绝对差的最大值。

| 样本 | 比较像素 | 差值超过 2 的像素 | 峰值 |
| --- | ---: | ---: | ---: |
| 58 组基础样本，归档候选版 | 5,716,480 | 5,610,300 | 255 |
| 同 58 组，开发快照 | 5,716,480 | 5,105 | 8 |
| 112 组方向、透明度、多色标和过渡提示组合 | 11,038,720 | 40 | 3 |
| 96 组灰阶至彩色的 LCH 和 OKLCH 渐变 | 9,461,760 | 252,249 | 29 |

- 灰阶端点先按 [Blink 的规则](https://github.com/chromium/chromium/blob/main/third_party/blink/renderer/platform/graphics/gradient.cc)借用相邻色相，再估算转换至 [Skia](https://github.com/google/skia/blob/main/src/shaders/gradients/SkGradientBaseShader.cpp) 时的白点误差。计算使用 [sRGB 固定点矩阵](https://github.com/google/skia/blob/main/include/core/SkColorSpace.h)的行和、[Chromium D50](https://github.com/chromium/chromium/blob/main/ui/gfx/color_conversions.cc) 与 CSS D50 的白点。LCH 单位白的残余色度约 0.018804，换算到 CSS 白点时两个轴修正约为 −0.016537 和 0.000372。OKLCH 单位白的两个轴约为 0.000045495 和 0.000020078。接近零的色度对舍入敏感，白到红的 OKLCH 在 3 倍密度下仍有最大 29 的通道差。显式缺失通道与超出 sRGB 的端点也不能保证和浏览器一致。
- 原有 64 组非极坐标插值的三种密度差异统计逐项不变。红蓝两端点分别按四种空间的短弧、长弧取样，生成 5 至 72 个色标。相对长度从 176 切至 264 复用同一列表。JDK 17 预热 15 万次后，线程分配计数器记录每组连续命中缓存 10 万次均分配 0 字节。仅测色标列表读取，不含首次取样或实际绘制。
- [独立宿主测试](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L732)核对标准裁字和多看填色。Android API 34 和 iOS 模拟器按 1、1.5、2、3、1 倍密度重排，四种空间各验证五次。两端整页与分层输出一致，标准裁字与多看文字逐像素相同。字内与对应背景的比较在 Android 取 62,460 点，最大通道差 1，iOS 取 55,800 点，最大差 0。未与多看原客户端或真机对照。
- 32 组左浮动文字使用 PNG 回退和带 `currentColor` 的 HSL 长弧渐变。开发快照从候选版的页下标 18 恢复到 17，原文 CFI 相同，有旧缓存和空缓存的结果一致。滚动按同一 CFI 恢复，偏移从 17.5 重新计算为 120。[布局指纹](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1711)更新至 v45。
- 公开签名检查通过。便携桌面回归通过 2,499 项，表格和脚注样书缺失跳过 4 项。iOS 原生通过 3 项。离线隔离快照的独立宿主分别通过 102 和 110 项。未改动两个归档版本。

## 多看全屏交互图

- 开发快照识别 [多看全屏交互标记](多看扩展兼容性.md)。[整页判断](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/FullPageImageDecision.kt#L67)对流式交互图仅接管可见单图，[保留图集](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/FullPageImageDecisionTest.kt#L383)和正文。布局指纹为 v46。公开签名检查通过，首版和候选版归档的 SHA-256 均未变化。
- 宿主继续使用 [`mediaAt` 和 `readResource`](API使用指南.md#切换多看图集与读取媒体)。[资源查询](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubMedia.kt#L58)按当前页的书内键精确匹配，旋转、放大和翻页效果由宿主实现。候选归档跑 [5 项新用例](../integration/consumer/src/desktopTest/kotlin/MediaTest.kt#L134)时有 4 项未通过。隔离快照全部通过，包含变体选择、左右裁切、适窗留白、穿透、正文回退、带井号的资源名和跨章预览取消。
- Android API 34 与 iOS 模拟器在独立纯引擎宿主内依次排版 360×240、240×360、360×240。每页在自建画布采样九点，依次为原图红色、变体蓝色、原图红色。核对每次重排后的资源读取、旧页失效、原文 CFI 及滚动切片点击。未验证多看原客户端和真机，`duokan-page-fullscreen-vertflow` 仍只保留标记。
- 固定版单图只扫描可见内容，整页图片沿用已解析的来源和位图缓存，跳过正文尺寸计算。以 `482fc88` 快照为基线，用 JDK 17 在既有固定页测试的 `body > img` 树上单独调用 `decideFullPageImage`。两版各启动三个 JVM，每次预热 25 万次，再测七组各 25 万次。各进程单次耗时中位数由 53、53、56 纳秒降至 33、34、34 纳秒，线程分配量由每次 376 字节降至 216 字节。此项不含开书、解码、完整分页或绘制。
- 便携桌面通过 2,500 项，缺样书跳过 4 项。iOS 原生通过 3 项。独立宿主纯引擎通过 107 项，含组件通过 115 项。Android 两个 AAR 共检查 1,376 个类，未发现低版本不兼容调用。

## 选择器列表和同类序号

- [选择器列表](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssSelector.kt#L146)按 [Selectors 4 的宽容解析](https://www.w3.org/TR/selectors-4/#forgiving-selector)处理 `:is()` 和 `:where()`。无效项全部移除后仍是合法的空匹配，特异性为零。[首字回归](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssFirstLetterSelectorTest.kt#L54)区分了 `:not(p::first-letter)` 和 `:is(p::first-letter)`。按 [关系选择器规则](https://www.w3.org/TR/selectors-4/#relational)禁止嵌套 `:has()`，包括通过 `:not()` 和 `:nth-child(… of …)` 间接嵌套。宽容列表只移除无效分支。
- 以 Chrome 159 的 `querySelectorAll` 为准，40 组规则比较语法有效性和有 ID 元素的匹配顺序。与 `9e4bf42` 相比，差异从 22 组降至 0 组。另以 4 种标签或类条件、19 种同类序号、6 种附加条件和 10 种组合方式生成 4,560 组选择器，匹配结果全部一致。见[列表和嵌套回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/css/SelectorParityTest.kt#L94)。
- [独立宿主](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L628)绘制 8 个 120 × 24 色块。Chrome 截图和桌面宿主各核对 23,040 个像素。Android API 34 和 iOS 模拟器在同一会话内按 1、2、3、1 倍重排并在自建画布绘制，每端核对 345,600 个像素。各色块均与浏览器计算颜色一致。仅验证这组纯色矩形，未验证真机。
- [同类序号](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssSelector.kt#L80)在首次需要时按父节点扫描一次，正序、逆序和总数共享结果。忽略文本节点，取消时丢弃未完成的索引。索引只在本次样式准备期间有效。未用到同类序号规则或没有元素兄弟时无需分配该索引。

桌面 JDK 17 对同一份已解析的作者规则准备样式树。每五个元素含一个标题和四个段落，按正逆序、首末和唯一同类五种条件设置颜色。新旧各三个进程交替运行，每组预热 9 次，测量 15 次取中位数，再取三个进程的中位数。每组逐元素颜色校验值均相同。分配量按调用线程统计，不包含开书、分页和绘制。

| 同级元素 | 旧版毫秒 | 新版毫秒 | 旧版分配字节 | 新版分配字节 |
| --- | ---: | ---: | ---: | ---: |
| 800，去掉五条同类规则 | 4.26 | 4.14 | 4,213,144 | 4,244,744 |
| 80 | 0.68 | 0.46 | 467,560 | 447,208 |
| 800 | 6.91 | 2.79 | 4,284,632 | 4,216,472 |
| 3,200 | 142.43 | 4.91 | 17,102,552 | 16,828,952 |

不含同类选择器的对照组在首次测量中从 4.06 毫秒升至 4.21 毫秒，收紧计数器可见性后复测结果见表。两次方向不同，无法确认这组有速度收益。3,200 个元素的样例新增 3,200 次取消检查，避免统计期间长时间无法中断。此次收益来自消除逐元素重复扫描。

同一章 32 段文字使用 `:is(:unknown), p` 将段宽由 80 改为 155 CSS 像素。v46 保存的页下标 36 在 v47 恢复到 13，分别使用旧缓存和空缓存时，页内文字、首尾 CFI 和目标 CFI 一致。连续滚动按原文 CFI 从切片 1 恢复到切片 0，偏移从 17.5 重算为 39.421875。

两个库在 Android、桌面和 iOS 的六份签名与基线逐字节一致。直接用新快照加载候选版已编译的桌面宿主，109 项测试全部通过。新宿主纯引擎通过 108 项，含阅读组件通过 116 项。便携桌面通过 2,503 项，表格和脚注样书缺失跳过 4 项。iOS 原生通过 3 项。检查两份 AAR 的 1,378 个类，未发现已知低版本不兼容调用。首版与候选版本地归档校验通过。

## 独立宿主的日夜排版与脚注

开发快照的 [`layoutForColorScheme`](API使用指南.md#按书内日夜样式排版) 让自绘宿主按 [Media Queries 5 的颜色偏好](https://www.w3.org/TR/mediaqueries-5/#prefers-color-scheme) 选择书内样式。此轮只覆盖媒体条件，元素级方案见[后续验证](#元素配色方案)。[布局指纹](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1711)已区分日夜，沿用 v47。

- Chrome 159 在浅色和深色下计算得到背景色 `#36c` 和 `#fc0`，第二段的 `break-before` 分别为 `auto` 和 `page`。[独立宿主](../integration/consumer/src/desktopTest/kotlin/ReadingApiTest.kt#L130)使用相同规则，浅色两段同页，深色第二段移到预览页。回弹保留原文 CFI，提交后切回浅色仍定位第二段。浏览器只比对计算样式。
- [直接脚注](../integration/consumer/src/desktopTest/kotlin/ReadingApiTest.kt#L104)原先漏用媒体条件，浅色只显示“灯塔”。现在生成内容按偏好显示“日间 灯塔”或“夜间 灯塔”，生成失败时回退文字也按当前规则转换。[导入规则计数](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/ApplicationFontSessionTest.kt#L118)覆盖浅、深、浅三次排版及六次点击，同一份导入表总共读取两次。[滚动模式的多看跨章脚注](../integration/consumer/src/desktopTest/kotlin/ReadingApiTest.kt#L169)按目标章规则依次显示 `Light`、`LIGHT`、`Light`。
- Android 和 iOS 模拟器上的仓外宿主分别以 1、2、3 倍密度切换浅、深、浅，核对 120 × 24 CSS 像素的色块，每端 120,960 个像素均符合预期。分页预览回弹及滚动直接脚注通过。两份 AAR 共检查 1,379 个类，未发现已知低版本不兼容调用。未验证移动真机或多看客户端。
- 六份 ABI 与审查后的基线一致。仅引擎新增上述 Kotlin 方法和 JVM 默认参数方法。候选版已编译的桌面宿主直接加载快照通过 109 项。新宿主纯引擎通过 111 项，含组件通过 119 项，指南示例单独编译通过。便携桌面通过 2,504 项，缺表格和脚注样书跳过 4 项，iOS 原生通过 3 项。首版及候选包 SHA-256 校验通过。

## 元素配色方案

开发快照按 [CSS Color Adjustment 1](https://www.w3.org/TR/css-color-adjust-1/#color-scheme-prop) 选择元素使用的方案，按 [CSS Color 5](https://www.w3.org/TR/css-color-5/#funcdef-light-dark) 解析颜色和背景图分支。宿主调用方式见[日夜排版](API使用指南.md#按书内日夜样式排版)。当前不处理 HTML 元数据中的配色声明、系统控件主题、强制反色或任意 CSS 图像函数。`none` 沿用引擎的无背景图处理。嵌套上限为 32 层。

- [样式回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/css/ReadingMediaParityTest.kt#L173)覆盖继承、重置、变量、两侧类型校验、相对长度、嵌套颜色和图片地址。Chrome 159 在深色偏好下，默认方案及 `only light` 取浅色，`light dark` 与 `dark light` 均取深色。无效的未选分支仍使整条字面声明失效。
- [独立宿主](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L658)原先将浅色背景画成透明。新快照检查背景、边框、多看渐变字及字形命中。多看私有声明按引擎扩展验证，未在多看客户端核对。
- 32 组浮动文字先声明 PNG 背景，再声明 `light-dark(linear-gradient(red,blue),url(cover.png))`。旧版使用 PNG，浅色新版使用渐变，绕排因此改变。[布局指纹](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1711)由 v47 升到 v48。旧页下标 18 恢复为 17，旧缓存和空缓存的正文、首尾及目标 CFI 一致。滚动切片下标 1 恢复为 0，偏移从 17.5 重算为 120，原文 CFI 一致。
- Chrome 159 与 Android API 34、iOS 27 模拟器均绘制两块 120 × 24 CSS 像素的矩形，包含 2 像素边框。上块跟随宿主，下块固定浅色。浏览器在 1、2、3 倍下各取浅色和深色截图，逐像素核对。移动端按浅、深、浅切换，每端 241,920 个像素与相应浏览器结果一致，多看渐变字命中预期色，分页回弹及滚动脚注通过。未验证真机。
- 六份公开签名未变。旧候选版已编译宿主加载快照通过 109 项。新桌面宿主纯引擎通过 112 项，含组件通过 120 项。便携桌面通过 2,507 项，缺样书跳过 4 项，iOS 原生通过 3 项。两份 AAR 共检查 1,383 个类，未发现已知低版本不兼容调用。首版和候选包校验通过。

## 变量继承和引用环

子元素复用父级已计算的变量。仅有一个局部引用时直接查询继承值，同名自引用会失效。多个本地变量按[实际引用顺序](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssVariables.kt#L34)求值，完成后复用结果。遇到环时移除环内定义，环外可以使用回退。普通声明读取已计算值。无局部定义时复用整张父表，有局部定义时仍需复制父表。[回归用例](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssVariablesTest.kt#L181)覆盖父子隔离、前向引用、自引用、循环、缺失值和长字符串。

- 对照 Chrome 159 的 `getComputedStyle`。三个变量 `--a`、`--b`、`--c` 各自取以下九个值之一，逐组比较三个结果。共 729 组，`e62e08f` 有 517 组不同，开发快照差异为零。
  - `red`、`var(--a)`、`var(--b)`、`var(--c)`
  - `var(--a,red)`、`var(--b,blue)`、`var(--c,green)`
  - `var(--missing,var(--a,orange))`、`var(--b,var(--c,black))`
- 与 [CSS 自定义属性规范的依赖环定义](https://www.w3.org/TR/css-variables-1/#cycles)有一处边界。规范将未选中的回退引用也计入依赖图，实测 Chrome 在 `--old:#abc;--c:var(--old,var(--c))` 中保留 `#abc`。引擎跟随该浏览器结果。未验证任意深度的嵌套引用。
- [独立宿主](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt#L684)与 Chrome 均得到 155 CSS 像素的内容宽、159 像素的边框盒宽、`#369` 背景和 `#abc` 边框。32 段等宽文字的段宽由 80 恢复为 155，布局指纹从 v48 升到 v49。原文位置从页下标 36 恢复到 13，保留旧缓存和清空缓存得到的页内文本、首尾及目标 CFI 相同。滚动切片从 1 恢复到 0，偏移从 17.5 重算为 39.421875，目标 CFI 一致。

### 变量求值耗时与分配

桌面 JDK 17，比较 `e62e08f` 与开发快照的 `CssCascade.resolveVariables`。父级变量均为 `light-dark(#36c, #fc0)`，本地声明为 `--local:#123` 或 `--local:var(--inherited0, red)`。继承表为空时引用采用回退。每组校验整张结果表。新旧各三个进程交替运行，每个进程预热 36 轮、测量 11 轮，先取轮次中位数再取进程中位数。按父级变量数 0、16、256，每轮分别调用 100,000、5,000、500 次。耗时单位为纳秒，分配单位为调用线程每次分配的字节。

| 父级变量数 | 本地值 | 旧耗时 | 新耗时 | 旧分配 | 新分配 |
| ---: | --- | ---: | ---: | ---: | ---: |
| 0 | 字面量 | 49 | 20 | 680 | 288 |
| 0 | 引用 | 179 | 186 | 1,176 | 736 |
| 16 | 字面量 | 1,155 | 162 | 7,424 | 1,232 |
| 16 | 引用 | 1,342 | 312 | 8,072 | 1,776 |
| 256 | 字面量 | 19,657 | 1,779 | 114,144 | 14,192 |
| 256 | 引用 | 19,999 | 1,885 | 114,792 | 14,736 |

继承 256 个变量并新增一条引用时，取消检查回调从 6,202 次降至 34 次。仍在扫描当前声明时响应取消。空继承表加一条引用时，旧版三个进程的中位数范围为 177–190 纳秒，新版为 183–201 纳秒，无法确认提速。此测量不含整章解析、分页、绘制或移动端耗时。

### 变量回退的宿主验证

Android API 34、iOS 27 模拟器在上一节日夜色块的基础上，为宽度和填色添加互相引用的变量，环外分别回退到 116 像素内容宽和书内日夜颜色。两端以 1、2、3 倍密度切换浅、深、浅，每端核对 241,920 个像素，差异为零。多看渐变字、预览回弹和脚注切换通过。两份 AAR 共检查 1,385 个类，未发现已知低版本不兼容调用。

公开签名六份未变。候选版已编译的桌面宿主直接加载新快照通过 109 项，新宿主纯引擎通过 113 项，含组件通过 121 项。便携桌面通过 2,509 项，缺少表格和脚注样书跳过 4 项。iOS 原生通过 3 项。首版和候选版本地归档的 SHA-256 均通过校验。

## 样式缓存的查询成本

[缓存键](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderContentCache.kt#L35)原先按引用比较章节和作者规则，却按内容计算哈希。当前用章节下标、视口宽高和日夜偏好计算哈希，命中前仍核对章节及作者规则实例、宽高、日夜、字号、行高与阅读样式。相同哈希下的不同配置可以共存，不改变容量、淘汰或持久化格式。

[缓存回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/ReaderPhaseThreeCacheTest.kt#L48)在包含 512 段文字的容器上记录读取次数。同一结果命中一次，再依次更换为内容相同的章节副本、作者规则副本、深色偏好。三次均未命中。四次查询合计读取容器子节点的次数从 2,560 降至 0。

在桌面 JDK 17 上单独测量 `ReaderContentCache.prepared` 命中一次并更新访问顺序。样书每段一个不同的 ID 和文本，作者规则为空。新旧各三个进程交替运行，每个进程预热 13 轮、测量 11 轮，先取轮次中位数，再取进程中位数。每次断言返回已存入的对象。以下不含解析、分页、字体和绘制时间。

| 段落数 | 每轮查询数 | 旧版纳秒/次 | 新版纳秒/次 | 旧版分配字节/次 | 新版分配字节/次 |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 50,000 | 50 | 30 | 200 | 168 |
| 128 | 2,000 | 1,473 | 36 | 200 | 168 |
| 2,048 | 150 | 23,183 | 137 | 200 | 168 |

2,048 段时，三个进程的旧版中位数为 13,930–23,717 纳秒，新版为 134–143 纳秒。各组每轮调用次数不同，应在同一组内比较。没有据此估计整书速度或真机帧率。

## 连续行内图片

横排可重排章节中，同一段的连续图片按行内内容排版。图片间的空白、外边距和段落对齐参与测量，块元素分隔不同组。独立单图仍可按实际高度排版，显式块图不参与行内排列。纯图行的原文长度仍为零，各图保留独立的 CFI 和点击区域。

[图片布局回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/BlockImageGeometryTest.kt#L42)覆盖两行各四张、无空格自动换行和块间单图。分页指纹由 v50 升至 v51，宿主应使用原文位置恢复阅读进度，不能复用旧页码推断新页界。

魅族 20（Android 16）覆盖安装后从原阅读位置打开《万相之王》“其他人物图”。两页分别显示 4＋4 和 3＋4＋2 张图，分组、居中与 Chrome 对原书 XHTML 的渲染一致。翻回原页仍显示 8 张图。本次核对分组和位置，未做逐像素比对。

## 单字行内间距

横排从左向右且有独立背景的行内元素只有一个正文文本节点、一个非空字簇且左右内外边距合计为正时，按字宽、水平内边距、边框和外边距参与排版。上下内边距只扩展背景。多字文本、注音及竖排沿用原路径。布局指纹由 v51 升至 v52。

[间距与换行回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/AtomicInlineContentPaginationTest.kt#L41)验证半透明底色、居中、窄行、正文位置及逐字命中。字号 20 像素、左右各 0.2em 内边距、左外边距 0.1em 时，相邻色块从重叠 8 像素变为间隔 2 像素。

魅族 20（Android 16）与 Chrome 对照《新本格魔法少女莉丝佳》的“内容简介”，四个单字底色相互分离且居中。分页和滚动阅读的无障碍文本使用行内盒对应的原文，分页真机确认标题文字完整。

## 章首浮动插图

有明确宽度的单图浮动容器支持负下边距，缩短文字绕排范围，分页时仍按插图完整高度判断能否放入当前页。包含块高度不确定时，单图容器的百分比高度按内容计算。布局指纹由 v52 升至 v53。

[浮动分页回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/FloatPaginationTest.kt#L50)覆盖插图与透明占位共同绕排、标题和图片的独立命中及页尾整图换页。

对照 Chrome 和魅族 20 上《格列佛游记》的信件章首，标题均排在插图右下方。真机上标题分两行，正文从图下方开始，第二页接续正文。

## 卷首空白尾页

第一页已有内容时，若 html 或 body 使用不超过 100% 的百分比高度且未指定最小高度，页尾补白和下内缩只占用本页剩余空间。布局指纹由 v53 升至 v54。

[页尾回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/PageEndMarginTest.kt#L50)覆盖卷首单图和显式空白页。魅族 20 上《格列佛游记》第一卷卷首翻一次即进入第一章。

## 说明框末行分页

判断末行能否放入当前页时，先为正文和说明框的内边距、边框留位，再按剩余空间估算根元素的补白。预估与实际排版使用相同的上限。布局指纹由 v54 升至 v55。

[说明框回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/PageEndMarginTest.kt#L61)验证末行留在第一页且下边框在内容后闭合。魅族 20 上《格林童话》的制作说明全文位于同一页，下一页为图书在版编目数据。

## 画廊切换与阴影

开发快照在引擎的 Android、桌面和 iOS 签名中新增 `galleryItems`、`selectGalleryFrame` 和 `hitTestGalleryPage`，供使用原始页的阅读界面切换图集。Compose 库公开签名不变，归档包未更新。切图不修改分页缓存或书籍进度。

[画廊回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/GalleryPaginationTest.kt)覆盖可见帧标题、循环切换和外阴影像素。完整可见且没有独立合成组或装饰裁剪的画框可向纸面边距绘制外阴影。魅族 20 分页模式实测《格林童话》三张插图，前后切换时进度保持在 0.42%。

## 浮动大首字绕排

自动宽度的浮动 span 只含一个非空字簇，且字号大于正文时，与它相交的正文行可在两字宽的剩余空间内排版。普通浮动的三字宽下限和显式宽度的处理不变。布局指纹由 v55 升至 v56。

[插图与首字回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/FloatPaginationTest.kt#L29)覆盖首行位置、前两行避让、首字结束后恢复行宽及原文连续性。

## 信息页最小高度

纵向弹性根盒只指定最小高度时，按包含块宽度解析百分比内边距。使用 `box-sizing: border-box` 时，内边距计入最小高度。[分页回归](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/PageBleedTest.kt#L186)覆盖五行信息单页显示及十五行内容跨页连续性。布局指纹由 v56 升至 v57。

## 注号和弹窗样式

背景图注号按原书尺寸参与排版。分页和连续滚动阅读在轻点时共用半径 22 的逻辑像素热区，优先保留准确命中的链接，重叠时选最近的注号。选字和定位仍用原始几何。布局指纹由 v57 升至 v58。

脚注和尾注弹窗仅沿用作者字体、字号和文字颜色，段落和背景跟随阅读器。作者文字颜色在默认底色上难以辨认时，弹窗优先选对比度更高的主题反色表面。独立解析接口继续提供完整样式。
