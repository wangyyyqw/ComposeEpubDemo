# Spectacular 排版差异审计

## 2026-12-19 第二轮中文断行复验

沿用下文的 `snapshot` 参数，比较 `e2ce5d5`、本轮修改和 Spectacular `3cbd5690`。短段落正文能放入一行但加上首行缩进后超宽时，按剩余宽度重测。含行内盒的段落直接按原文位置试排引号断点，避免移动图片占位。注号紧接收尾标点时，尽量带上前一个中文字簇和相邻闭引号换行。极窄行无法容纳组合时保留平台断点。分页指纹更新为 v27。

| 《食南之徒》 | 上一版 | 本轮 | Spectacular |
|---|---:|---:|---:|
| 页数 | 442 | 444 | 482 |
| 行数 | 10,580 | 10,606 | 10,606 |
| 行首出现 `，。！？：；”’` 中的字符 | 14 | 0 | 1 |
| 与参考端行首尾 CFI 均一致 | 10,409 | 10,501 | — |
| 与参考端行首相同但行尾不同 | 61 | 28 | — |

19 个书脊项可见原文一致。修改前后 298 个对象的顺序、类型、CFI、原文锚点与资源引用一致，两份 CSS 专项样本的整页 PNG 字节相同。与参考端行首尾一致的 10,501 行中，显示文字差异为零，10,399 行高度差超过 0.5 CSS px。保留现有字体回退与行高度量，真机效果待复验。

## 2026-12-19 样式与中文换行复验

以 ComposeEpubDemo `b41fa17` 为修改前基线，对照 Spectacular `3cbd5690`。桌面采集使用 `snapshot`，正文 358 × 812 CSS px，字号 18 px，阅读行高倍率 1.6，像素比 3。以下结论限于该配置。

- `text-shadow` 与 `duokan-text-shadow` 共用级联和绘制路径，支持首层阴影、继承及 `none`。横排文字装饰按换行后的实际区间绘制，支持作者颜色、波浪线、双线、虚线和点线。复杂双向文字与竖排装饰仍需单独对照。
- 等宽同色实线和双线边框使用与背景一致的圆角外缘，内圈按线宽收缩。非等边边框与表格单元格仍沿用原绘制路径。
- 普通横排中文在开引号前和闭引号后补充可选断点，按 UTF-16 映射恢复原文。禁用换行、`keep-all`、行内盒及含图片的段落不套用这项处理。
- 《食南之徒》第一章对照实验中，仅把原书正文候选字体改为 `serif` 后，Flutter 测试宿主的常见行框高度由 32 px 变为 28.8 px，页数从 22 降至 20，首页缺字方块消失。本项目保留原有字体回退和行高度量。真机需结合实际可用字体复验。

用 `tools/compare_layout.py --checks --details --cross-engine` 跨页匹配同章唯一行首 CFI，再核对行尾。《食南之徒》19 个书脊项可见原文均一致。修改前后与参考引擎行首尾均匹配的行数从 9,823 增至 10,409，匹配行显示文字全部一致，其中 10,314 行高度差超过 0.5 CSS px。两份样式专项 EPUB 修改前后的行框、显示文字与行首尾 CFI 均一致。

| 整书指标 | 修改前 | 修改后 | Spectacular |
|---|---:|---:|---:|
| 页数 | 444 | 442 | 482 |
| 行数 | 10,604 | 10,580 | 10,606 |
| 第一章第 14 行原文区间 | `[205,222)` | `[205,224)` | `[205,224)` |

## 2026-12-13 原始审计

对照 [Spectacular 主线 0157f9f9](https://github.com/wangyyyqw/Spectacular/tree/0157f9f93444ed58b7c4ed9860ec539a177eed8e) 与 [Compose EPUB 修复前的 a2a89aa](https://github.com/wangyyyqw/ComposeEpubDemo/tree/a2a89aae96854520f26dd3344046d6070df9dade)。当时改动针对作者背景、图片、头图和出血。**其他排版缺口中，优先验证高表格丢字、定位容器错页、按条件选错样式和字体分片。** 这些差异可能改变正文可见性、断行或跨页位置。

## 2026-12-14 复验

本节对照 [Spectacular 9da4dc2](https://github.com/wangyyyqw/Spectacular/tree/9da4dc26870cc849df83b3e770aa829e7a96ba65) 与 [b515c15b](https://github.com/wangyyyqw/Spectacular/tree/b515c15b55493153674c1b2a5aaffb002f79bf39)，Compose 从 `763315a` 更新到 `bf46935`。下文原审计保留旧版行号与当时缺口，重叠项目以本节复验为准。

桌面按 snapshot、portrait、landscape、default 四档采集混排和竖排书，另在 snapshot 采集 100%、80%、300px 三种头图以及 body 和 flex 背景，共 13 组、89 页。历史 29 组冻结样本的完整目录未找到。使用 `tools/compare_layout.py --checks --details` 检查布局，几何容差 0.5 CSS px。图像按解码后 RGBA 逐像素比较。

| 比较对象 | 原文及章节页数一致 | 行区间、行及页首尾 CFI 一致 | 含行框的严格比较通过 | 像素全同页 | 差异像素 |
|---|---:|---:|---:|---:|---:|
| 两版 Spectacular | 13/13 | 13/13 | 10/13 | 86/89 | 10,900 |
| Compose 修复前与 b515c15b | 13/13 | 9/13 | 1/13 | 30/89 | 14,242,029 |
| Compose 修复后与 b515c15b | 13/13 | 9/13 | 1/13 | 30/89 | 11,075,273 |

- 采集端补齐纸面外延与样式视口，三种头图的纵坐标差异消失。仍有文字宽度差异，例如 80% 头图首行参照宽 72，Compose 宽 47.754。差异像素减少包含采集口径修正，不能据此推断真机性能或全部排版能力。
- 四档混排的首处区间差异都涉及 RTL 段落。采集所用四份思源字体缺阿拉伯字形，两版 Flutter 采集图中的对应行无墨迹，Compose 使用后备字体。保留可见字形，后续需统一后备字体复验。竖排原文和 CFI 相同，仍有行内替换对象宽度和图像可见性差异。
- 已补齐超高表格与跨行格的格内续排、可容纳正文时的多行表头重复、后续行的列宽约束。超出整页且无法拆分的单行仍会裁剪，嵌套表格沿用降级排版。此次矩阵不覆盖表格，表格结论来自独立回归。
- 已补充 `:has()`、`:lang()`、筛选序号、禁用样式表、按视口筛选媒体条件、常用厂商属性、统一正字距的中文补距和固定背景注号的绘制与命中。两种阅读模式均传递作者日夜条件，墨水屏沿用浅色。补充同族字体按 Unicode 范围和完整字簇回退、首行相对字号、横竖排单行省略、行尾悬挂和深色背景文字对比度。

### 本轮复核结果

在同一套样书和四档视口上，`bf46935` 与前轮修复后的 13 份布局 JSON 除引擎标识外逐项一致，89 张 PNG 逐字节相同。这里的比较对象是两轮 Compose 输出。与 Spectacular 的差异仍见上表。原文与页数相同也不能推断每处点击都等价。

| 项目 | 已复核的行为 | 证据与边界 |
| --- | --- | --- |
| 定位与浮动 | 按包含块计算绝对及固定偏移，保留负外边距、清除浮动和气泡内缩 | `PositionedPaginationTest` 等专项。复杂定位子树遇表格或强制分页仍可能降级。 |
| 表格 | 综合后续行声明、合并格和固有宽度，按最终格宽重算百分比图片，固定图保留最小宽度 | `TableColumnParityTest`、`TableMergedContentParityTest`、`TableIntrinsicWidthTest`。纯图段使用插入点，不额外写入分隔符。 |
| 多栏和 Flex | 处理纯图片伪元素的样式表基址、匿名文本、嵌套块、页尾换栏和浮动避让 | `GeneratedImageContentTest` 和 `FlexColumnParityTest`。跨页浮动栏组回退到普通多栏流，多页嵌套 Flex 按原格位处理。混合 URL 内容及远程伪元素图片不参与本次扩展。 |
| 绘制 | 区分单轴裁剪、滚动溢出，按分片绘制内外阴影、轮廓和圆角 | `ReaderPagePaintTest`。支持首层投影，尚无多层投影等价证据。 |
| 画廊与提示框 | 标题、画廊、上下内边距恰好占满 118 像素时保留同页，去掉页尾多计的 10 像素滚动空白 | `GalleryPaginationTest`、`PageEndMarginTest`。同时覆盖嵌套边框、负外边距、显式空白页与纯图页。 |
| 重开与换版 | 可选磁盘页界、同版作者规则复用、跨版 CFI 迁移 | `PaginationCacheTest`、`AuthorStyleCacheTest`、`EpubRevisionTest`。磁盘复用仍需从章首测量，迁移结果由宿主采纳。 |

下文保留 2026-12-13 源码审计的历史行号和判断。与本节重复的项目以本次回归为准。

## 范围与计数

以 Git 对象为准，按目录清点 `*_test.dart`，核对历史对照提交 `9da4dc2` 之后的变动，再从代表性测试追查声明、测量、分页、绘制和命中路径。表中统计的是测试文件。没有逐项执行 Flutter 测试，不能据此给出通过率。既有 29 组冻结样本仍可用于回归，不覆盖下列所有场景。

| Spectacular 测试目录 | 文件数 | 相对 9da4dc2 新增或变更 | 核查范围 |
|---|---:|---:|---|
| `reader_core/test/css` | 83 | 12 | 选择器、级联、字体、作者盒、表格、装饰 |
| `layout`、`pagination`、`table` | 75 | 10 | 断行、横竖混排、浮动、分栏和分页 |
| `paint` | 73 | 1 | 背景、边框、主题、阴影、坐标与合成 |
| `epub`、`parser` | 49 | 9 | 文档、资源、书内字体、脚注、渐进布局 |
| `text`、`position`、`cache` | 18 | 5 | 字簇、原文坐标、改版恢复、分页索引 |
| `snapshot`、`audit` | 6 | 0 | 样本和集成检查 |
| **核心合计** | **304** | **37** | 不含编辑器、TXT 转换、性能基准与顶层包测试 |
| `reader_ui/test` | 116 | 41 | 清点全部文件，仅抽查与版面、资源和命中相关的交互 |

以下行号固定在上述两个提交。Kotlin 路径默认相对 [epub-engine 的 demo 目录](https://github.com/wangyyyqw/ComposeEpubDemo/tree/a2a89aae96854520f26dd3344046d6070df9dade/epub-engine/src/commonMain/kotlin/dev/composeepub/demo)，Dart 路径默认相对 [reader_core/lib](https://github.com/wangyyyqw/Spectacular/tree/0157f9f93444ed58b7c4ed9860ec539a177eed8e/packages/reader_core/lib)，测试相对 [reader_core/test](https://github.com/wangyyyqw/Spectacular/tree/0157f9f93444ed58b7c4ed9860ec539a177eed8e/packages/reader_core/test)。`ui 包` 指 [reader_ui/lib](https://github.com/wangyyyqw/Spectacular/tree/0157f9f93444ed58b7c4ed9860ec539a177eed8e/packages/reader_ui/lib)。

## 本轮背景与出血的验证边界

| 场景 | 修复前行为 | 对方可复验的断言 |
|---|---|---|
| HTML 与 body 同时有背景 | `layout/ChapterLayout.kt:947` 只提取 body 为页背景 | `css/epub_style_compatibility_chapter_test.dart:109–132` 要求整页底色与正文盒底色分别保留 |
| 单个满页 cover 容器 | `ui/PaperPage.kt:35` 只允许专用整页图越过正文裁剪 | `css/full_page_background_container_test.dart:129` 对照四边色带、文字、CFI 和点击 |
| 多层图片、渐变和边缘偏移 | `css/CssDeclarations.kt:757–800` 最多两个定位值，未保留完整层列表 | `css/title_background_chapter_test.dart:176` 核对右侧 20px 留白，`paint/page_background_test.dart:155` 核对铺满 |
| 多看父级头图出血 | `css/CssDeclarations.kt:97–108` 缺少两种出血属性入口 | `css/ancestor_bleed_chapter_test.dart:243` 用比例和定宽限制检查图宽、页顶、右边缘及后续正文 |
| 表格行背景 | `layout/PageComposer.kt:1284–1305` 整行直接涂满，格间隙、跨行续格和隐藏格未分开 | `css/table_row_background_chapter_test.dart:133,188,221,447` 按起始行定位图层，在可见格裁剪，重复表头单独复核 |

### 本轮同书实测

使用 [fa6a5488](https://github.com/wangyyyqw/Spectacular/tree/fa6a5488e673d0ce128f9803bd6d01f4e05b5f05) 的 Flutter 测试环境离线执行上表相关的 9 个测试文件，90 项通过。复核至 [0157f9f9 的增量](https://github.com/wangyyyqw/Spectacular/compare/fa6a5488...0157f9f9)，变化限于编辑器及其测试，阅读排版、绘制和本轮用例均未改变。Flutter 的通过数只表示参照行为可复现。

从对方测试导出 5 份合成 EPUB，交给本项目桌面端打开和绘制。双方均为单页。测试未改动参照引擎，没有把样书、像素文件或本机路径写入仓库。

| 用例 | 条件 | 结果 |
|---|---|---|
| 祖先出血头图 | 1080 × 2400，倍率 2.8125，绿色区域按左、上、右、下记录，右下不含边界 | 两端的 100% 均为 (0, 0, 1080, 607)，80% 为 (108, 0, 972, 486)，300px 为 (119, 0, 961, 474) |
| body 整纸色带图 | 384 × 853⅓，输出 384 × 854 | RGB 差异仅在第 213、426、853 行，坐标从零起算。前两行为色带过渡，末行为非整数纸面边缘 |
| Flex 满页色带图叠加标题 | 同上，含居中 TEXT 标题 | 两侧边缘仅有上述三行存在差异。中部标题区域另有差异，两端未统一 Ahem 字体，不能据此判定文字像素一致 |

[本项目的修复](https://github.com/wangyyyqw/ComposeEpubDemo/commit/8c45014a28c2e87dd127d660c40ebebb51eab44c)对应的可移植回归见 `PageBleedTest`、`AuthorBackgroundLayersTest`、`TableRowBackgroundTest`。实测不包含设备系统栏、原书复现或全部 29 组冻结矩阵。连续滚动只在横向扩展至纸面，纵向按章节切片衔接。上述色带交界与字体差异仍需在相同字体、倍率和渲染后端下复核。

## 其他已确认的实现差距

以下按影响排序。已确认指源码中存在不同的处理规则。用户实际书籍受影响的页数和视觉程度仍需同书对照。

| 优先级与场景 | Compose EPUB 路径 | Spectacular 路径与最小验证 |
|---|---|---|
| P0　超高表格续排 | `layout/PageComposer.kt:1190–1246,1392–1422` 按行推进，首行放不下可直接提交整行。格内缺少独立的续排游标，存在页外文字被裁掉的风险 | `layout/table_page_flow.dart:14–50,241–305` 按格保存下一文字行。用 `css/table_row_background_chapter_test.dart:299,328` 的长文本和 rowspan，拼接各页原文，核对不丢不重及首尾 CFI。行背景修复不改变该分页算法 |
| P0　绝对和固定定位、堆叠顺序 | `css/CssValues.kt:6–41` 有 position 枚举，缺少 top、right、bottom、left、逻辑 inset 和 z-index。`layout/ChapterLayout.kt:372–387` 仍走常规内容流 | `css/computed_style.dart:2503–2506,3297`、`layout/paginator.dart:1912–1970`、`paint/page_renderer.dart:386`。定位标签跟随卡片换页，交换 z-index 后检查遮挡次序，参考 `css/orphaned_absolute_page_boundary_test.dart:14` 和 `paint/z_index_test.dart:70–95` |
| P0　样式表条件 | `epub/EpubDocument.kt:421–454` 过滤 alternate，未排除 disabled。`css/CssStyleSheet.kt:158–168` 仅识别有限媒体类型 | `css/parser.dart:602`、`css/cascade.dart:759–821`。用禁用样式表和含 min/max-width、orientation 的规则切换横竖屏。支持 vw/vh 单位仍需单独验证媒体条件 |
| P0　选择器漏配 | `css/CssSelector.kt:223–258` 支持 is、not、where 和基础 nth 公式，缺少 :lang、:has、nth-child(An+B of S)。同一列表解析失败可能跳过整条规则，见 `css/CssStyleSheet.kt:140` | `css/selector.dart:950–995`，对照 `css/selector_test.dart:255,298,316` 的继承语言、相邻图片和筛选后序号 |
| P0　字体分片 | `css/CssFontFace.kt:49–73` 只记录是否声明 unicode-range，未保存范围供选字 | `css/font_face_selection.dart:19–68,94–96`。按 `css/book_font_subsets_test.dart:89,136,205` 以同族同字重的拉丁与汉字分片测试重叠范围、补充平面和整簇回退 |
| P1　多看及旧前缀 | `css/CssDeclarations.kt:97–108` 未统一映射 duokan-paragraph-align、duokan-margin-before、-duokan-text-fill、-epub-writing-mode、-webkit-text-combine 等别名 | `css/property_aliases.dart:14–105,209–215`。核对 `css/private_properties_test.dart:27–44,61–74` 的缩进、对齐、渐变首色、段距及专用垂直对齐 |
| P1　首行和行尾 | `css/CssSelector.kt:146–156` 支持首字，缺少 ::first-line。`css/CssValues.kt:6–41` 未声明 hanging-punctuation、text-overflow | `epub/chapter/chapter_styles.dart:315`、`layout/line_breaker.dart:3240,4857`。分别测重排后的首行范围、allow-end 及 nowrap 加 ellipsis 的有效宽度 |
| P1　中文固定字距 | `layout/CjkJustification.kt:44–63` 对非零字距跳过行末补齐 | `layout/prose_line_fill.dart:6–23` 允许全段统一正字距。按 `css/prose_line_fill_chapter_test.dart:228` 验证 344px 宽、1px 字距，末行、缩进和命中不变 |
| P1　复杂分栏 | `layout/MulticolLayout.kt:61–73,99–124` 遇嵌套多栏、块图、部分装饰子树时回退普通块流 | `layout/multicol_flow.dart:196–254`，参考 `css/multicol_container_chapter_test.dart:541,630,644`，检查嵌套跨页、浮动绕排和底边框 |
| P1　Flex 生成内容 | `layout/FlexLayout.kt:27–43,167–170` 直接文本回退，过滤前后伪元素 | `epub/chapter/generated_block_builder.dart:12`。按 `css/generated_flex_metadata_chapter_test.dart:166–242` 检查动态标签、计数器、装饰短线和生成图片 |
| P1　自动表格列宽和 HTML 格线 | `layout/TableLayout.kt:102–118,344–371` 取列及首行声明，未逐格传 preferredWidth。`css/StyleChapter.kt:593` 无 table border 属性映射 | `epub/chapter/table_block_builder.dart:752–769`、`css/cascade.dart:257–266`。首行合并两列，次行分配百分比列宽，见 `css/table_row_background_chapter_test.dart:391` |
| P1　脚注尺寸与点击区 | `epub/EpubLinks.kt:456–459` 能识别注号，未见 `layout/ChapterImages.kt:28–62` 针对掌阅注图做半字号处理 | `epub/chapter/inline_content_builder.dart:48–74` 的掌阅图标按外层正文字号一半并上标。`epub/chapter/chapter_style_resolver.dart:714–755` 对指定注号属性的固定背景盒放大 1.4 倍。需分别测图片、背景盒和普通链接 |
| P1　夜间文字可读性 | `layout/ReaderPaintStyle.kt:39–53` 显式色通常只在与底色相同时回退，未按深底深色中性色的对比度处理 | `paint/page_renderer.dart:1290–1343`。对照 `paint/page_background_test.dart:282–357`，检查接近底色的深灰、透明字、强调色及离开卡片后的恢复 |
| P1　盒裁剪与装饰 | `css/CssValues.kt:6–41` 缺少 overflow 族、box-shadow 和 outline 族的作者声明 | `css/computed_style.dart:2040,2190`、`paint/page_renderer.dart:750,2395,2430,6315`。核对固定高度溢出、内外阴影及轮廓偏移。text-shadow 在对方有解析，尚未确认文字绘制消费，不按完整功能计入 |

## 阅读时重排、定位与交互

| 场景 | 源码差异与回归方向 |
|---|---|
| 读者样式覆盖 | `../engine/EpubTextStyle.kt:5–13` 的宿主入口缺少独立首行缩进、强制正文字体、紧凑中西文及字距选项，参见 `css/reader_overrides.dart:12–50`。书内 CSS 支持这些属性不能替代用户覆盖 |
| 原文范围装饰 | `../engine/EpubReading.kt:86–127` 支持 CFI 范围和几何，未见按范围改变字体、字距和占位再重排的入口。对方 `text/reader_text_overlay.dart:10–50` 与 `epub/epub_chapter_source.dart:537` 区分测量和纯颜色变化 |
| 双页与图片手势 | `ui/ReadingLayoutMode.kt:12–16` 和 `epub-compose` 的 `ReaderPaper.kt:255–266` 未见对开配页、页内双击图片预览。对照 ui 包 `reader_session.dart:492–550`、`reader_gallery_controller.dart:137–191`，测试跨章配页及双击不误翻页。OPF 左右裁切和双页阅读是独立能力 |
| 阅读语义 | `epub-compose` 的 `ReaderPaper.kt:320–326` 合并正文行。对方 `paint/semantics_builder.dart:6–36` 与 ui 包 `a11y/semantics_layer.dart:81–84` 保留分块角色、位置和阅读顺序。需检查表格、标题、列表和滚动焦点 |
| 会话间复用 | `ui/ChapterCacheBudget.kt:31` 与 `../engine/EpubLocation.kt:6–22` 提供内存预算和续读提示。未检出等价的分页索引落盘或外链样式解析跨会话复用，参见 `cache/chapter_pagination_store.dart:11–52`、`epub/epub_chapter_source.dart:1270–1310`、`epub/chapter/chapter_styles.dart:31,203–207`。未做耗时比较 |
| 文件改版 | `../engine/EpubLocation.kt:15–22` 在版本不匹配时只使用 CFI。对方 `position/revision_relocator.dart:12–67` 还校验摘录、章节指纹并处理重新分章和歧义。这与同版改字号后恢复分开验证 |

## 尚需同书验证

- 浮动清除已有 `layout/PreparedChapterFlow.kt:287` 和 `layout/PageComposer.kt:966`，用 `css/chat_container_clear_chapter_test.dart:74` 的左右头像、双侧清除和行间距确认容器底边。不能仅凭对方修复记录判为缺失。
- `layout/PageComposer.kt:317` 共用普通占位。对照 `layout/paginator.dart:3393` 和 `layout/image_gallery_test.dart:152`，仅尾外边距超页时核对标题和整组画廊能否同页。
- 竖排、注音、双向文字、自动断词、固定版单图已有实现。窄 Flex 竖排标题、混合字簇、Ruby 内边距、SVG 变体分别参考 `css/vertical_flex_title_chapter_test.dart:92`、`text/script_fallback_test.dart:19`、`css/ruby_content_box_chapter_test.dart`、`css/fullscreen_svg_variant_chapter_test.dart`。两边的固定版复杂图文降级应另记，不用单图结果代表复杂固定版。

复验时固定 EPUB、字体文件、字号、设备倍率、系统安全区和纸面边距，先比较章节原文、逐行 UTF-16 区间、页首尾 CFI 与命中，再核对可见矩形和像素。横竖屏、夜间、连续滚动及翻页快照分别采集。`tools/capture_flutter.py` 默认使用旧版，复测其他版本用 `--baseline` 指定提交并使用独立输出目录。
