# Compose EPUB 样式兼容性清单

[架构演进与样式兼容性优化方案](EPUB引擎架构演进与样式兼容性优化方案.md)的首批样本索引。按 CSS 属性搜索即可找到具体取值、Spectacular 样例编号和需要验证的行为。优先用这一批合成样例覆盖同类 EPUB，再用真书验证尚未出现的组合。

**本次实测**　Spectacular `45b1154f` 的 `tool/css_parity/cases` 共 115 个 JSON 样例。读取其中 1,776 次声明，保留前缀和原始取值后得到 171 个属性名、736 组不同的属性与值。Compose `ffe3728c` 的桌面解析器对其中 733 组返回了非空声明。342 组不同的选择器文本均能生成选择器。这里只验证了解析入口，尚未逐例检查选择器是否命中正确节点、简写是否完整展开、级联、排版、分页和像素。

## 首次探测基线中的三组未生成声明

以下数字是 `ffe3728c` 上的历史解析快照，不代表当前分支。当前复核结果见后文“当前状态与重复采集”。

| 样例 | 输入 | 对照结论 | 下一步 |
| --- | --- | --- | --- |
| 61 · 逻辑属性 | `unicode-bidi: embed` | 当前解析为空。Flutter 的 `ua_stylesheet.dart` 也注明该属性有仅保存的路径 | 用中英阿混排、数字、标点和链接对照 `direction:rtl`、`bdi` 与 `bdo`。有显示次序或命中错误时，沿段落方向、字簇和来源映射一起修 |
| 82 · 边框图与背景 | `background-attachment: fixed` | 首次基线解析为空。Flutter 的 `background_declarations.dart` 有背景简写处理，这不足以证明固定背景实际随视口绘制 | 已实现整纸、普通块、连续滚动切片的视口定位；翻页预览与真书组合仍需后续复验 |
| 101 · 着重号简写 | `text-emphasis: circle bogus` | 样例主动注入非法值，忽略该条符合该反例目的 | 检查前一条 `sesame #0066cc` 在级联和实绘中保留，避免为追求全部非空而接收非法值 |

即使返回非空声明，行为仍可能缺失。例如 97 只检查静态分页中 `position:sticky` 的初始位置，不能推断连续滚动已实现吸顶。#118 的父宽、有效字号与自动边距已补行为回归，见后文。#97 仍是下一项跨绘制、命中和高亮几何的实现工作。

## 当前状态与重复采集 · 2026-12-27

基线 `a4c04707` 已包含 #61 与 #101 的专项实现和回归：`unicode-bidi:embed` 可解析，横排行内双向嵌入进入测量串且保持原文映射；非法 `text-emphasis` 简写会被忽略，前一条合法芝麻标记与颜色继续生效。当前工作区的 #82 `background-attachment: fixed` 实现支持整纸、普通块及连续滚动切片的视口定位，动态绘制路径只作用于含固定背景的滚动页；翻页预览及更多真书组合仍待复验。验证包括 `AuthorBackgroundLayersTest` 14 项、`ReaderScrollPaperTest` 11 项、独立消费者 `PageDataTest` 及完整 consumer `desktopTest` 通过，`checkPublicApi` 通过；MEIZU 20 / Android 16 手动导入含根固定渐变的 EPUB，连续滚动到段落 13 后，视口渐变相位保持顶部红、底部蓝。相同滚动下普通 `scroll` 背景反例已在桌面回归验证。

当前工作区另修复 #40、#93 的 `text-overflow: ellipsis`：只有内容被裁剪时才生成省略号，`overflow` 缺省或明确为 `visible` 时完整显示；横排、竖排均有回归断言。标准将 `text-overflow` 适用于 `overflow` 非 `visible` 的块容器，见 [CSS Overflow Module Level 3](https://www.w3.org/TR/css-overflow-3/#text-overflow)。`ParagraphLineEffectsTest` 8 项通过，不改公共 API。

当前工作区也修复 #32/#33 首行 `colspan` 在固定表格中的列宽分配。300px 表、首行两列合并格 `width:120px` 实得 `60/60/180`；首列显式 80px 时为 `80/60/160`，均与 Chrome 几何一致。引擎网格保留显式列宽优先，内距只计一次，合并列间距只计一次；Compose 表格与引擎网格合计 139 项回归含 1 项既有跳过，无失败或错误。无需公共 API 变化。

样例 #118 的 `width:calc(100% - 2em); margin:0 auto` 已新增字号专项：同一 280px 父宽下，18px 字号的外框为 246px、24px 字号为 234px，两个框中心均为 140px；两种字号保留相同正文与 CFI。`CssCalculationPaginationTest` 3 项、`AutoMarginLayoutTest` 29 项通过。

### #97 · 连续滚动 `position: sticky` 首期实现与边界

样例 #97 只有分页静态初始位置预期。解析层已保存 `sticky` 和四边 inset，布局目前让它留在普通流，连续滚动没有吸顶。不能只移动绘制：源切片离开 LazyColumn 可见区后可能回收，搜索高亮还是分页矩形，链接命中也按源切片静态坐标逆查。当前 `overflow:hidden/clip/auto/scroll` 也被合并成布尔裁剪标志，无法区分滚动容器。

首期已接入横排、普通正文直属块、明确 `top` 且没有其他 inset 的单页 sticky。伪元素、浮动、竖排、变换/裁剪/合成祖先和跨物理页 sticky 元素不进入该路径。连续滚动只在整章排版完成后按章总高度计算父级底边；未完成章继续绘制静态流位置。引擎提供 sticky 绘制组与原组抑制，滚动视口叠层、搜索矩形平移和点击坐标逆平移使用同一组几何。分页模式仍保留静态初始位置。

目前新增的合成回归覆盖 sticky 初始流几何不变、明确 top 单轴资格、吸顶像素、高密度裁剪、原文坐标逆变换与链接目标解析，以及父级底边夹限公式。仍需用冻结 Spectacular #97 输入复验，补充真机连续滚动采集，并检查长章节完成前后的动态变化、搜索高亮只绘制一次、嵌套滚动容器及跨切片元素；这些证据完成前，不将 #97 记作完整兼容。

使用本清单冻结的 Spectacular 样例目录，从 61、82、101、115、118 导入 5 个最小 EPUB；使用固定版本的四份 Source Han 测试字体经正式 Compose 桌面入口连续采集两轮。差异报告检查 8 组样例与预设，布局和页面 PNG 均一致；独立证据报告判定 7 组达到所选样例的指定行为，82 部分验证。115 在 399、400、401 CSS px 三个视口都进入采集。结果证明导入和重放稳定，不代表 Chrome 等价，也没有验证点击、真机像素或完整 115 例。

仓外复现入口：`python3 tools/css_compatibility.py import --cases ../Spectacular/tool/css_parity/cases --out <新目录> --source-ref 45b1154f4a2390e84bad76acb08e02387796180c`。全量导入后，用 `capture` 分别指定两个新输出目录、同一 `--suite`、同一 `--fonts ../Spectacular/test_fonts`，以及 `--case 61 --case 82 --case 101 --case 115 --case 118`；再以 `report --baseline <首轮> --candidate <复采>` 比较。`css_compatibility_evidence.py` 对首轮独立核对样例断言。不要把同版本重复结果记作新旧版本改善。

## 按优先级批量复验

| 批次 | 先跑的样例编号 | 需要观察的第一个结果 |
| --- | --- | --- |
| 一 · 字号、盒与继承 | 01、03、09、21–23、39、46–47、58、61、98–99、113、115、117–118 | 先核对命中元素、声明优先级、继承与根字号，再看包含块和行宽。115 在媒体阈值两侧和恰好等于阈值时分别采集 |
| 二 · 文字和交互 | 04–08、16–20、40、44–45、55–57、62、71、77–78、84、100–104、106–108、110、116 | 校验混排、行内图片、断行、基线、注音、装饰和可见链接。竖排与横排分别记录 |
| 三 · 容器和分页 | 11–12、14、30–35、38、41–43、59、63–64、66–67、86、90–94、109、112 | 核对表头与跨格、卡片最终宽度、图注末行、浮动避让、栏序和翻页后原文完整性 |
| 四 · 图片、背景和叠放 | 10、13、24–29、36–37、48–54、60、68–70、72–76、79、82–83、88、96–97、105、111、114 | 先核对图片资源与装饰范围，再核对层叠、裁剪、像素和逆向点击 |
| 五 · 字体专项 | 02、15、80–81、89、95 | 确认实际可用字体和测量后端，逐项核对字距、字宽、连字和回退 |

五批覆盖全部 115 个编号。遇到漏字、遮挡和跳错位置时直接前移对应批次。44、45、60、64、66、67、77、84 标为 `engine_only`，改用行为断言或可比的局部几何。41、42、43、59 显式标为 `multipage`。66、67 另带 `expect`，保留其独立预期。不能只依据文件名选择参照或截取第一页。

## 标准样例之外的适配

### 前缀和私有属性

另核对 Spectacular `packages/reader_core/lib/css/property_aliases.dart` 中 54 个别名。每个分别使用有、无前导连字符的写法，以 `inherit` 探测，108 种写法在 Compose 均返回了声明。其中 52 个名称的两种拼法与 [Compose 别名表](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssPropertyAliases.kt)的目标名称相同，另 2 个由 [声明入口](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssDeclarations.kt#L101)直接接收。该探测只验证名称入口。下表省略可选的前导连字符，大括号中的各项分别替换。

| 属性族 | Spectacular 名称 | 必测差异 |
| --- | --- | --- |
| 多看正文 | `duokan-{text-indent,paragraph-align,text-align,line-height,letter-spacing,font-weight}` | 与标准声明交换顺序及重要性后，检查覆盖和继承 |
| 多看版面 | `duokan-{bleed,drop-caps-style,break-inside,page-break-inside,page-break-before,page-break-after,margin-before,margin-after,padding-before,padding-after}` | 出血方向、两行与三行首字下沉、边距和跨页。`duokan-bleed` 直接进入专用属性 |
| 多看字形与颜色 | `duokan-{text-color,text-fill,text-shadow,text-decoration}` | Compose 具有渐变填字路径。保留渐变方向、纯色回退和墨水配色反例，详见[多看扩展](多看扩展兼容性.md) |
| 着重号 | `{duokan,webkit,epub}-text-emphasis` 及其 `-style`、`-color`、`-position` | 检验简称、长属性、`currentColor`、竖排和无效值 |
| 断行与方向 | `{duokan,webkit}-line-break`、`{duokan,epub,webkit}-writing-mode`、`duokan-writing-orientation`、`duokan-block-progression`、`{duokan,epub}-text-orientation` | 检查书写方向与单字朝向独立，私有方向值单测 |
| 断词与合字 | `{epub,webkit}-hyphens`、`{epub,webkit}-text-combine`、`ms-text-combine-horizontal` | 核对软连字符、竖排数字占位和原文命中 |
| WebKit 装饰 | `webkit-{filter,backdrop-filter,transform,transform-origin}` | Compose 对 `webkit-backdrop-filter` 使用单独属性，并有[标准声明优先的测试](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/BackdropFilterCssTest.kt#L29)。Flutter 映射到标准属性，需分别对照两种声明顺序 |
| WebKit 间距 | `webkit-{margin,padding}-{start,end}` | 检验逻辑边映射、书写方向和 RTL |

### 需要单列的布局与语法

- **Grid。** 这批 JSON 没有 `display:grid`。Flutter 的 `packages/reader_core/test/css/grid_chapter_test.dart`、`lib/layout/grid_tracks.dart` 和 `grid_placement.dart` 另有轨道和放置场景。Compose 的 [CssDisplay](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/StyledNode.kt#L243) 尚无对应类型。先单列 `grid-template-columns`、`grid-template-rows`、`grid-column`、`grid-row` 及后两者的 `-start` 和 `-end`，从两列固定宽与 `1fr`、间隙、跨列和窄屏降级开始，再评估 `repeat()`、`minmax()` 与跨页拆分。表格网格测试不能替代 Grid 验收。
- **不在普通声明清单中的输入。** 外链及导入、`@font-face`、`@media`、变量、伪元素、选择器优先级和 HTML 语义需整章测试。对 `@supports`、`@layer`、`@page` 单独跟踪真实出现次数与处理结果。对新增属性和缺少的取值保留未知项，不能因为清单未列出就丢弃。

## 复核口径

1. 固定 Spectacular 提交 `45b1154f4a2390e84bad76acb08e02387796180c`，样例目录的 Git 树为 `9a224519029be8697cbd80e5ccae0780f7f160a6`。编号来自 JSON 文件名前缀，01–118 中缺 65、85、87。按文件名检索，无需从 EPUB 中寻找同名章节。
2. 读每例的 `css` 和 HTML 内样式。该快照没有行内 `style` 声明。保留媒体块内所有普通规则，忽略条件是否成立。取 678 个普通规则块，按引号和括号边界切分声明，保留数据 URL 内的分号。名字转小写并去两端空白，值只去两端空白。用原始属性名和取值去重，保留全部来源编号。
3. 本次使用临时 JVM 探针调用 [parseCssDeclarations](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssDeclarations.kt#L51)，每次传一条声明，基准路径 `EPUB/style.css`，无资源映射。选择器按整组原文去重后调用 [parseCssSelectors](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssSelector.kt#L143)。检查非空返回，不要求已绑定字体、图片或页面。探针未加入项目。后续按主方案在测试工程中固定一键复查入口。
4. 清单按属性族分表。取值后括号为使用该值的样例编号，“续”承接上一行计数。内嵌 PNG 以数据 URL 文本 SHA-256 的前八位代替字节，重放时从原例取资源。更新样例版本时单列新增、删除、取值变化和预期变化，旧记录保留对应版本。

## 按属性检索

| 属性族 | 属性名 | 取值组合 | 生成声明 | 下一层验证 |
| --- | ---: | ---: | ---: | --- |
| 1 · 字体与文字度量 | 15 | 67 | 67 | 先核对字体请求、字形回退及行高，再比较断行与基线。 |
| 2 · 段落、空白与断行 | 20 | 51 | 50 | 同一原文在窄宽屏、字号往返和 RTL 段落中核对断点及点击位置。 |
| 3 · 书写方向、注音与强调 | 9 | 40 | 39 | 横竖排分别检查字形朝向、注音位置、着重号颜色继承与跨页裁切。 |
| 4 · 文字装饰与生成内容 | 10 | 45 | 45 | 检查下划线与装饰简写重置，伪元素、引号及计数器不应污染作者原文偏移。 |
| 5 · 流、尺寸与盒约束 | 16 | 109 | 109 | 核对包含块、盒宽、最小和最大尺寸及隐藏节点的来源。 |
| 6 · 外边距与内边距 | 15 | 102 | 102 | 以左右自动边距、百分比、负边距以及逻辑方向映射作为相邻反例。 |
| 7 · 边框、圆角与轮廓 | 26 | 90 | 90 | 比较各边简写展开、逻辑边优先级、圆角裁切、跨页装饰和图片边框。 |
| 8 · 背景、出血与替换图 | 13 | 114 | 113 | 区分整纸和内容区，逐层检查绘制原点、平铺、缩放、透明区和图片命中。 |
| 9 · 定位、浮动与层叠 | 9 | 32 | 32 | 分别验证普通流中的占位、定位参照、层级、遮挡和逆向命中。 |
| 10 · 变换、滤镜与合成 | 11 | 26 | 26 | 对照变换原点、分组裁剪与滤镜顺序。绑定平台与图形后端后再比较像素。 |
| 11 · 列表与表格 | 9 | 21 | 21 | 检查标记占位、跨行跨列、空格框、表头重复与跨页原文锚点。 |
| 12 · 弹性布局与多栏 | 13 | 34 | 34 | 先验证最终分配宽度，再核对文字重测、最后一栏、跨页切片和回退。 |
| 13 · 分页约束 | 5 | 5 | 5 | 用正式分页与连续滚动核对硬断点、内容完整性和恢复锚点。 |
| **合计** | **171** | **736** | **733** | 仅统计声明生成，其他阶段另验 |

### 1. 字体与文字度量

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `font` | 3 / 3 | `700 16px/1.6 "builtin_song"`（58） · `italic 15px "builtin_song"`（58） · `15px/1.4 "builtin_song"`（58） |
| `font-family` | 2 / 2 | `"builtin_song"`（01–64、66–84、86、88–97） · `builtin_song`（98–118） |
| `font-size` | 24 / 24 | `17px`（01–24、26–64、68–71、79、90、93、97、100、109–117） · `0.7em`（05） · `12px`（05、07、27、99、113） · `24px`（07、78、89、95、100–104、106、118） · `36px`（102） |
| `font-size` | 续 | `.8em`（103、106） · `.5em`（103） · `13px`（22、24、26、28、29、32、33、43、52、72、82、105） · `32px`（106） · `20px`（99、107、108） · `.7em`（107、108） · `.65em`（108） |
| `font-size` | 续 | `16px`（66、67、73–76、83、93、96、98、99、108） · `.72em`（109、112） · `22px`（81、98、110–113） · `18px`（80、81、84、118） · `15px`（12、30、31、35–37、39、48、49、64、86、90–92、94） |
| `font-size` | 续 | `14px`（25、34、40、50、51、63、86、88） · `1.4em`（39） · `120%`（39） · `11pt`（39） · `1.2rem`（39） · `28px`（77） · `50%`（77） |
| `font-size-adjust` | 2 / 2 | `1`（80） · `0.5`（80） |
| `font-weight` | 5 / 5 | `300`（07） · `700`（07、12） · `900`（07） · `bolder`（07） · `bold`（107、113） |
| `font-style` | 1 / 1 | `italic`（07） |
| `font-variant` | 1 / 1 | `small-caps`（15） |
| `font-variant-caps` | 3 / 3 | `small-caps`（81） · `all-small-caps`（81） · `normal`（81） |
| `font-variant-ligatures` | 1 / 1 | `none`（15、95） |
| `font-stretch` | 1 / 1 | `condensed`（15） |
| `font-kerning` | 2 / 2 | `none`（89、95） · `normal`（89） |
| `font-feature-settings` | 6 / 6 | `"liga" 0`（15） · `"kern" 0`（95） · `"kern" 1`（95） · `"liga" on, 'ss01' 1, "kern" off`（95） · `"palt" 1`（95） · `normal`（95） |
| `line-height` | 14 / 14 | `1.6`（01–03、06–10、13–18、20、23、35、36、38、46–49、53、54、64、69–71、81、83、89、95、97、106、109–112） · `1.8`（04、05、30、45、55、113–116） · `2`（19、57、100–104、106、108） |
| `line-height` | 续 | `1.4`（72、96、105） · `1.7`（11、31、41–43、54、56、59–62、78） · `30px`（117） · `1.5`（21、34、63、75、76、79、80、93） · `normal`（39） · `28px`（39、84、99） · `150%`（39） |
| `line-height` | 续 | `1.9`（44） · `24px`（66、67、98） · `1.45`（73、74） · `20px`（88、90） |
| `letter-spacing` | 1 / 1 | `2px`（02） |
| `word-spacing` | 1 / 1 | `8px`（02） |

### 2. 段落、空白与断行

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `text-indent` | 6 / 6 | `2em`（03、42、113） · `0`（45、109、110、112） · `10%`（16） · `25%`（16） · `3em`（16） · `-2em`（16） |
| `text-align` | 4 / 4 | `center`（03、12、32、86、107、109、110、112、113） · `right`（03、12、107、112、113） · `justify`（03、17、18、113） · `left`（17、107、112–117） |
| `text-align-last` | 4 / 4 | `right`（17、107） · `center`（17、107） · `left`（107） · `justify`（17） |
| `text-justify` | 3 / 3 | `inter-word`（18） · `inter-character`（18） · `distribute`（18） |
| `text-transform` | 5 / 5 | `uppercase`（08） · `lowercase`（08） · `capitalize`（08） · `full-width`（08） · `small-caps`（08） |
| `text-overflow` | 2 / 2 | `ellipsis`（40、93） · `clip`（40、93） |
| `white-space` | 4 / 4 | `pre`（06） · `nowrap`（06、40、62、93、106、107） · `pre-wrap`（06、115） · `normal`（40、93、115） |
| `tab-size` | 2 / 2 | `4`（71） · `8`（71） |
| `hyphens` | 1 / 1 | `auto`（20） |
| `word-break` | 1 / 1 | `break-all`（20、62） |
| `word-wrap` | 1 / 1 | `break-word`（62） |
| `overflow-wrap` | 1 / 1 | `break-word`（20、40、93） |
| `line-break` | 2 / 2 | `strict`（71） · `anywhere`（71） |
| `hanging-punctuation` | 2 / 2 | `allow-end`（44） · `none`（44） |
| `initial-letter` | 1 / 1 | `3`（45） |
| `text-autospace` | 1 / 1 | `normal`（56） |
| `text-spacing-trim` | 3 / 3 | `trim-both`（113） · `space-all`（113–116） · `trim-adjacent`（56） |
| `direction` | 1 / 1 | `rtl`（61） |
| `unicode-bidi` | 0 / 1 | **未生成** `embed`（61） |
| `vertical-align` | 6 / 6 | `super`（05、113） · `sub`（05） · `6px`（05） · `text-top`（05） · `text-bottom`（05） · `middle`（05、106、108、110） |

### 3. 书写方向、注音与强调

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `writing-mode` | 3 / 3 | `vertical-rl`（35、64、66、67、84、93） · `vertical-lr`（35） · `horizontal-tb`（35、64） |
| `text-orientation` | 2 / 2 | `mixed`（64、66、67） · `upright`（64） |
| `text-combine-upright` | 2 / 2 | `all`（84） · `none`（84） |
| `ruby-position` | 2 / 2 | `over`（77） · `under`（77） |
| `ruby-align` | 3 / 3 | `center`（77） · `start`（77） · `space-around`（77） |
| `text-emphasis` | 15 / 16 | `open circle #cc0000`（101） · `filled`（101） · `open rgb(0, 102, 204)`（101） · `circle`（101） · `circle #cc0000`（101、102、104） · `sesame #0066cc`（101） |
| `text-emphasis` | 续 | **未生成** `circle bogus`（101） · `open currentcolor`（101） · `none`（101、102） · `open circle #0066cc`（102） · `circle currentcolor`（102） |
| `text-emphasis` | 续 | `filled sesame #0066cc`（104） · `dot`（13） · `filled dot`（19） · `open circle`（19） · `filled sesame`（19） |
| `text-emphasis-color` | 2 / 2 | `#cc0000`（19、100、101） · `#0066cc`（57、100、101） |
| `text-emphasis-position` | 3 / 3 | `under right`（19、100） · `under`（101、102、104） · `over right`（19） |
| `text-emphasis-style` | 7 / 7 | `filled dot`（57、100） · `open dot`（100） · `filled circle`（100） · `open circle`（100） · `filled sesame`（100） · `open sesame`（57、100） · `circle`（57） |

### 4. 文字装饰与生成内容

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `color` | 22 / 22 | `#fff`（10、26、28、29、37、75、76、79、83） · `#008000`（101–103、110、112） · `#cc0000`（62、101、103） · `#35445d`（106） · `#fce49d`（107） · `#3b2849`（108） · `#682f34`（108） |
| `color` | 续 | `#b32025`（109） · `#a23b28`（113） · `#234567`（114） · `#008800`（115） · `red`（115） · `#0066cc`（62） · `#b23a2a`（78） · `#2a5aa6`（78） · `#111`（79–81） |
| `color` | 续 | `#16212a`（83） · `#1f5266`（86） · `transparent`（96） · `#a33424`（98） · `#155c45`（99） · `#a00000`（99） |
| `text-decoration` | 5 / 5 | `underline`（04、114） · `line-through`（04） · `overline`（04） · `underline wavy #c00`（04） · `underline dotted #06c`（04） |
| `text-decoration-color` | 2 / 2 | `red`（114） · `#cc0000`（55、116） |
| `text-decoration-line` | 3 / 3 | `line-through`（114） · `underline`（55、116） · `overline line-through`（55、116） |
| `text-decoration-style` | 2 / 2 | `double`（55、114、116） · `dotted`（55、116） |
| `text-shadow` | 2 / 2 | `2px 2px 3px #999999`（13） · `1px 1px 0 #f00`（13） |
| `content` | 4 / 4 | `"【前缀】"`（62） · `attr(data-tag) " · "`（62） · `counter(item) ". "`（78） · `"[" counter(step) "] "`（78） |
| `quotes` | 1 / 1 | `"「" "」" "『" "』"`（20） |
| `counter-reset` | 2 / 2 | `item 0`（78） · `step`（78） |
| `counter-increment` | 2 / 2 | `item 1`（78） · `step`（78） |

### 5. 流、尺寸与盒约束

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `display` | 4 / 4 | `inline-block`（53、102–104、106–108、113） · `block`（53、72、88、90） · `flex`（90–92、94） · `none`（99） |
| `visibility` | 1 / 1 | `hidden`（54） |
| `box-sizing` | 2 / 2 | `border-box`（09、21、75、76、83、86、91、92、94、96、109） · `content-box`（21、88） |
| `width` | 39 / 39 | `200px`（09、21、62、71、118） · `180px`（96、102） · `36px`（90、102、103） · `60px`（24、103、112） · `150px`（79、103） · `50%`（103） · `280px`（105、118） |
| `width` | 续 | `100%`（12、32、33、43、72、107） · `90px`（38、53、107） · `20px`（107） · `45%`（109） · `80%`（109） · `2.4em`（110） · `34px`（113） · `calc(100% - 2em)`（118） |
| `width` | 续 | `120px`（14、53、88） · `100px`（14、69、86） · `160px`（25、53、68） · `40%`（33） · `80px`（38、53） · `170px`（40） · `220px`（62、74） · `210px`（73） · `108px`（75） |
| `width` | 续 | `118px`（75、76） · `104px`（75） · `110px`（75、92） · `124px`（75） · `112px`（76） · `126px`（76） · `270px`（82） · `260px`（83、92） · `300px`（86、91、94） · `96px`（88、93） |
| `width` | 续 | `66px`（90） · `44px`（90） · `72px`（90） · `128px`（91） · `54px`（93） |
| `min-width` | 1 / 1 | `200px`（22） |
| `max-width` | 3 / 3 | `280px`（22） · `180px`（22） · `80%`（22） |
| `height` | 42 / 42 | `18px`（102、103） · `72px`（105） · `60px`（14、24、90、106） · `.8em`（110） · `1px`（111） · `2px`（111） · `auto`（111） · `50px`（75、76、112） · `15px`（112） |
| `height` | 续 | `40px`（14、88、92） · `80px`（22、29） · `44px`（24、73、75） · `16px`（25、90） · `56px`（26、38、50、51） · `32px`（26） · `64px`（27） · `200px`（35、64） · `34px`（53） |
| `height` | 续 | `24px`（53） · `220px`（64） · `120px`（68） · `100px`（69） · `96px`（72） · `46px`（75） · `48px`（75、88） · `52px`（76） · `54px`（76、82、90） · `42px`（79） · `104px`（83） |
| `height` | 续 | `88px`（83） · `260px`（84） · `38px`（86） · `20px`（88） · `84px`（90） · `26px`（90） · `45px`（90、91） · `68px`（91） · `180px`（92） · `150px`（93） · `130px`（93） |
| `height` | 续 | `36px`（94） · `90px`（96） |
| `min-height` | 3 / 3 | `60px`（22） · `780px`（75） · `800px`（82、83） |
| `max-height` | 1 / 1 | `40px`（22） |
| `inline-size` | 2 / 2 | `210px`（117） · `80%`（117） |
| `max-inline-size` | 1 / 1 | `240px`（117） |
| `min-block-size` | 1 / 1 | `60px`（117） |
| `aspect-ratio` | 4 / 4 | `3 / 1`（88） · `4 / 1`（88） · `1`（88） · `5 / 1`（88） |
| `overflow` | 2 / 2 | `hidden`（14、22、40、93） · `visible`（90） |
| `overflow-x` | 1 / 1 | `hidden`（62） |
| `overflow-y` | 2 / 2 | `hidden`（73） · `visible`（73） |

### 6. 外边距与内边距

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `margin` | 38 / 38 | `0`（01–64、66–84、86、88–118） · `8px 0`（01、05、10、12、19、24、26、27、32–37、40–43、45、48、49、55–64、70、71、73、78、81、84、89、93、95、97、99、101–103、106、107、116） |
| `margin` | 续 | `6px 0`（02–04、06–09、11、14–18、20–23、30、38、39、43、44、47、53、54、69） · `10px 20px`（09） · `12px 0`（52、78、100、114、115） · `16px 0`（104） · `8px 0 0 12px`（105） |
| `margin` | 续 | `0 0 12px`（90、108） · `.5em .3em .5em 0`（108） · `2px 4px 2px 0`（108） · `9px 4px 9px 0`（108） · `2px 0`（108） · `.5em`（109） |
| `margin` | 续 | `10px 0`（13、28、29、50、51、80、86、109、113、117） · `20px 0`（77、110） · `0 10px`（110） · `1.5em 1em`（111） · `16px 20px`（111） · `10px`（69、70、91、94、112） · `0 auto`（118） |
| `margin` | 续 | `2% 5%`（23） · `5px 0`（25） · `4px 0`（31、79） · `8px`（71） · `6px 0 2px`（72） · `0 0 10px`（72） · `28px 0 0 24px`（74） · `42px 0 0 24px`（74） · `4px 6px`（76） |
| `margin` | 续 | `8px 4px`（76） · `0 22px`（82） · `6px 22px 14px`（82） · `0 0 18px`（83） · `28px 25px`（83） · `22px 25px`（83） · `0 0 8px`（88） · `0 0 16px 20px`（88） |
| `margin` | 续 | `16px 0 14px 16px`（96） |
| `margin-top` | 5 / 5 | `-3px`（108） · `24px`（46） · `-8px`（46） · `70px`（73） · `12px`（98） |
| `margin-right` | 4 / 4 | `5px`（106） · `10px`（14） · `5%`（23） · `8px`（38） |
| `margin-bottom` | 3 / 3 | `2px`（106） · `30px`（46） · `22px`（79） |
| `margin-left` | 4 / 4 | `.7em`（109） · `10%`（23） · `-10px`（23） · `8px`（38） |
| `margin-inline-start` | 1 / 1 | `24px`（61） |
| `margin-inline-end` | 1 / 1 | `40px`（61） |
| `padding` | 26 / 26 | `0`（01–64、66–78、81–84、86、88–113、116、118） · `8px 16px`（09） · `10px`（09、21、70、79、80、96、114） · `6px`（10、13、37、79） · `24px 0 0`（100–102、104） · `2px`（25、103） |
| `padding` | 续 | `4px 8px`（104） · `1px 4px`（106） · `8px 0`（107） · `1px 6px`（107） · `1px 2px`（108） · `1px 7px`（108） · `5px`（73、76、86、108） · `0 3px`（109） · `4px 6px`（12） |
| `padding` | 续 | `10px 20px`（21） · `5% 10%`（23） · `14px`（28、52、83） · `3px 5px`（32、43、90） · `2px 4px`（33） · `4px`（36、62） · `8px`（69、71、84、91、92、98） · `6px 8px`（74、97） |
| `padding` | 续 | `8px 12px`（82） · `20px`（83） · `16px`（83） |
| `padding-top` | 2 / 2 | `10%`（23） · `3px`（48） |
| `padding-right` | 3 / 3 | `40px`（47） · `12px`（47） · `9px`（48） |
| `padding-bottom` | 3 / 3 | `26px`（47） · `8px`（47） · `4px`（49） |
| `padding-left` | 9 / 9 | `40px`（11） · `2em`（16） · `28px`（30） · `24px`（31、99） · `10px`（49） · `30px`（54） · `18px`（98） · `20px`（99） · `2px`（99） |
| `padding-inline` | 1 / 1 | `8px`（117） |
| `padding-inline-start` | 1 / 1 | `12px`（61） |
| `padding-inline-end` | 1 / 1 | `18px`（61） |

### 7. 边框、圆角与轮廓

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `border` | 33 / 33 | `2px solid #3366cc`（09、24、50、69） · `3px solid #cc3366`（09、21） · `1px solid #666666`（103） · `1px solid #3b485e`（106） · `none`（107、111） |
| `border` | 续 | `1px solid #d4af37`（107） · `1px solid #4a3860`（108） · `1px solid black`（109） · `1px solid #808080`（113） · `1px solid #aaa`（117） · `1px solid #888`（12） |
| `border` | 续 | `3px solid #3366cc`（21、73） · `2px solid #333`（21、90） · `1px solid #999`（27、35、40、47、62、64、66、67、93） · `6px dashed #3366cc`（28、52） |
| `border` | 续 | `1px solid #666`（32、33、43） · `2px solid #cc3366`（51） · `8px groove #888888`（70） · `8px ridge #888888`（70） · `8px inset #888888`（70） |
| `border` | 续 | `8px outset #888888`（70） · `3px solid #cc6633`（73） · `2px solid #8b6b3d`（74） · `2px solid #376a9f`（74） · `3px solid #26384a`（76） |
| `border` | 续 | `16px solid transparent`（82） · `2px solid rgba(255,255,255,.72)`（83） · `1px solid #9aa7b0`（84） · `2px solid #557887`（86） · `2px solid #345`（88） |
| `border` | 续 | `1px solid #557887`（91、92） · `1px solid #b06a44`（91、92） · `1px solid #425c68`（94） |
| `border-top` | 3 / 3 | `1px dashed #304598`（111） · `2px dotted #cc0000`（111） · `5px solid #3366cc`（48） |
| `border-right` | 2 / 2 | `7px dashed #cc3366`（48） · `4px solid #317558`（98） |
| `border-bottom` | 3 / 3 | `2px solid #008000`（111） · `6px double #3366cc`（49） · `1px solid #c88`（97） |
| `border-left` | 1 / 1 | `8px solid #cc3366`（49） |
| `border-width` | 1 / 1 | `4px`（25） |
| `border-style` | 10 / 10 | `solid`（25） · `dashed`（25） · `dotted`（25） · `double`（25） · `groove`（25） · `ridge`（25） · `inset`（25） · `outset`（25） · `solid dashed dotted double`（25） |
| `border-style` | 续 | `hidden`（25） |
| `border-color` | 3 / 3 | `#7e3b41`（108） · `#3366cc`（25） · `#cc0000`（25） |
| `border-block` | 1 / 1 | `2px dashed #963`（117） |
| `border-block-width` | 1 / 1 | `2px 4px`（117） |
| `border-block-color` | 1 / 1 | `#369 #963`（117） |
| `border-block-style` | 1 / 1 | `solid`（117） |
| `border-inline` | 1 / 1 | `solid #369`（117） |
| `border-inline-start` | 2 / 2 | `6px solid #369`（117） · `4px solid #3366cc`（61） |
| `border-inline-end` | 1 / 1 | `6px dashed #cc3366`（61） |
| `border-inline-width` | 1 / 1 | `3px 7px`（117） |
| `border-inline-color` | 1 / 1 | `#369 #963`（117） |
| `border-radius` | 9 / 9 | `6px`（09） · `4px 12px`（24） · `2px 8px 14px 20px`（24） · `30px / 10px`（24） · `50%`（24、69） · `25% 0 25% 0`（69） · `10px`（74） · `22px`（83） · `14px`（83） |
| `border-top-left-radius` | 2 / 2 | `14px`（50） · `6px`（50） |
| `border-top-right-radius` | 2 / 2 | `24px`（50） · `18px`（50） |
| `border-bottom-left-radius` | 2 / 2 | `30px`（51） · `16px`（51） |
| `border-bottom-right-radius` | 2 / 2 | `20px`（51） · `8px`（51） |
| `border-image` | 2 / 2 | `url("内嵌图-86d79f54") 50% repeat`（82） · `url("内嵌图-86d79f54") 25% fill round`（82） |
| `outline` | 2 / 2 | `4px solid #c0392b`（74） · `3px dashed #1f6f4a`（74） |
| `outline-color` | 1 / 1 | `#145c3a`（74） |
| `outline-offset` | 2 / 2 | `7px`（74） · `3px`（74） |

### 8. 背景、出血与替换图

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `background` | 40 / 40 | `linear-gradient(90deg, #ff0000, #0000ff)`（10） · `#dddddd`（102） · `#eeeeee`（103、104） · `#ddeeff`（103） · `#ffcc99`（103） · `#dfe6ef`（106） · `#3a2e12`（107） |
| `background` | 续 | `#e7deed`（108） · `#f3dddd`（108） · `#d0d0d0`（109） · `currentColor content-box`（114） · `#cceebb`（114） |
| `background` | 续 | `linear-gradient(90deg, #cdf, #cdf) no-repeat left top / 100% 10px, linear-gradient(#fdd, #fdd) no-repeat left bottom / 100% 10px #ffffff`（114） |
| `background` | 续 | `linear-gradient(45deg, #ff0000, #0000ff)`（26） · `radial-gradient(circle at 30% 30%, #00ff00, #000000)`（26） |
| `background` | 续 | `repeating-linear-gradient(0deg, #000 0 4px, #fff 4px 8px)`（26） · `linear-gradient(90deg, #ff0000 0 50%, #0000ff 50% 100%)`（26） · `#ff0000`（68、71） |
| `background` | 续 | `#0000ff`（68） · `#cc3366`（69） · `#eef3ff`（69） · `#e8f1ff`（73） · `#fff1e8`（73） · `#fff8e8`（74） · `#eef6ff`（74） · `#336699`（75、76） · `#7a4f35`（75、76） |
| `background` | 续 | `#476b3f`（75、76） · `#6d456f`（75） · `#8a5d22`（75） · `#fff`（79–81） · `#1f6f78`（79） · `rgba(255,255,255,.28)`（83） · `rgba(20,70,90,.35)`（83） · `#f6eee6`（91、92） |
| `background` | 续 | `#d94a3d`（96） · `#2f7f78`（96） · `#d7a83f`（96） · `#4569a8`（96） · `#fee`（97） |
| `background-color` | 29 / 29 | `#eef3ff`（09、21、48、49、61、117） · `#ffeeaa`（10） · `#e8edf0`（94、105） · `red`（114） · `#ddeeff`（115） · `#eee`（12、32、38、43、90） · `#f5f5f5`（13） |
| `background-color` | 续 | `#cce5ff`（14、24、36、38、50） · `#ffe0e0`（14、36、38、51） · `#e0ffe0`（14、36） · `#ffeef3`（21、48、49） · `#eef`（22、23、46、53） · `#fee`（22、23、53） |
| `background-color` | 续 | `#efe`（22、23、38、41、47、53） · `#ffe`（22、53） · `#3366cc`（24、37） · `#ff0000`（28） · `#00aa00`（28） · `#0000aa`（28） · `#fff0cc`（36） · `#d44`（90） · `#4a7`（90） |
| `background-color` | 续 | `#9cf`（90） · `#d8e5eb`（94） · `#d8eee4`（98） · `#f1dfb5`（98） · `#cce5dd`（99） · `#f2cccc`（99） · `#e9dfba`（99） |
| `background-image` | 5 / 5 | `url("内嵌图-9e203031")`（27、52、90、105） · `linear-gradient(red, blue)`（114） |
| `background-image` | 续 | `linear-gradient(0deg, #ff0000, #0000ff), linear-gradient(90deg, #00ff00, #000000)`（29） · `url("内嵌图-75251089")`（82） · `url("内嵌图-29995aa2")`（83） |
| `background-repeat` | 4 / 4 | `no-repeat`（27、52、90、105） · `repeat-x`（27） · `no-repeat, repeat`（29） · `repeat`（82、83） |
| `background-size` | 9 / 9 | `48px 32px`（105） · `20px 20px`（27） · `12px 12px`（27） · `cover`（27） · `contain`（27、90） · `50% 100%, 25% 50%`（29） · `18px 18px`（52） · `1px 1px`（82） |
| `background-size` | 续 | `32px 32px`（83） |
| `background-position` | 11 / 11 | `top center`（105） · `center top`（105） · `bottom center`（105） · `center bottom`（105） · `center left`（105） · `left center`（105） · `center right`（105） |
| `background-position` | 续 | `right center`（105） · `right bottom`（27） · `center center`（27） · `left top, right top`（29） |
| `background-clip` | 3 / 3 | `content-box`（28） · `padding-box`（28） · `border-box`（28） |
| `background-origin` | 3 / 3 | `border-box`（52） · `padding-box`（52） · `content-box`（52） |
| `background-attachment` | 0 / 1 | **未生成** `fixed`（82） |
| `duokan-bleed` | 1 / 1 | `left`（60） |
| `-duokan-bleed` | 1 / 1 | `right`（60） |
| `object-fit` | 3 / 3 | `cover`（72） · `contain`（72） · `fill`（88） |
| `object-position` | 4 / 4 | `left top`（72） · `right bottom`（72） · `left center`（72） · `right center`（72） |

### 9. 定位、浮动与层叠

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `position` | 3 / 3 | `relative`（53、115） · `absolute`（53、68、75、76） · `sticky`（97） |
| `inset` | 5 / 5 | `12px 30px`（75） · `70px 44px 28px 150px`（75） · `140px 30px auto auto`（75） · `220px 40px 0 160px`（75） · `auto auto 34px 40px`（75） |
| `top` | 7 / 7 | `20px`（115） · `6px`（53） · `12px`（53） · `0`（68、97） · `60px`（68） · `18px`（76） · `94px`（76） |
| `right` | 2 / 2 | `12px`（53） · `20px`（76） |
| `bottom` | 2 / 2 | `16px`（53） · `28px`（76） |
| `left` | 8 / 8 | `30px`（115） · `inherit`（115） · `18px`（53） · `220px`（53） · `0`（68） · `80px`（68） · `24px`（76） · `42px`（76） |
| `z-index` | 2 / 2 | `2`（68） · `1`（68） |
| `float` | 2 / 2 | `right`（14、38、109、112） · `left`（14、38、109） |
| `clear` | 1 / 1 | `both`（38、109） |

### 10. 变换、滤镜与合成

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `transform` | 6 / 6 | `translate(20px, 10px)`（36） · `scale(0.8)`（36） · `rotate(15deg)`（36） · `translateX(-10px) scaleX(1.2)`（36） · `translateX(8px)`（79） · `rotate(8deg)`（79） |
| `transform-origin` | 1 / 1 | `left top`（36） |
| `-webkit-transform` | 1 / 1 | `translateX(24px)`（79） |
| `-webkit-transform-origin` | 1 / 1 | `0 0`（79） |
| `filter` | 4 / 4 | `blur(2px)`（37） · `grayscale(100%)`（37） · `sepia(0.6)`（37） · `brightness(1)`（79） |
| `-webkit-filter` | 1 / 1 | `grayscale(1)`（79） |
| `backdrop-filter` | 2 / 2 | `blur(5px) grayscale(.8)`（83） · `sepia(.65) brightness(1.1)`（83） |
| `opacity` | 3 / 3 | `0.5`（13） · `0.4`（37） · `0.7`（37） |
| `box-shadow` | 2 / 2 | `3px 3px 6px #999999`（13） · `0 8px 24px rgba(18,49,70,.2)`（83） |
| `mix-blend-mode` | 1 / 1 | `multiply`（71） |
| `clip-path` | 4 / 4 | `inset(12px 18px round 18px)`（96） · `circle(45% at 40% 55%)`（96） · `ellipse(38% 32% at 60% 50%) padding-box`（96） |
| `clip-path` | 续 | `polygon(0 0, 100% 0, 72% 100%, 18% 82%)`（96） |

### 11. 列表与表格

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `list-style` | 2 / 2 | `square`（54） · `square inside`（54） |
| `list-style-type` | 6 / 6 | `lower-roman`（11、30） · `lower-alpha`（11） · `square`（11、31） · `none`（30） · `circle`（31） · `decimal`（31） |
| `list-style-position` | 2 / 2 | `inside`（30） · `outside`（30） |
| `list-style-image` | 1 / 1 | `url("内嵌图-9e203031")`（30） |
| `table-layout` | 2 / 2 | `fixed`（33、86、107） · `auto`（33） |
| `border-collapse` | 2 / 2 | `collapse`（12、32、33、43、107） · `separate`（33、86） |
| `border-spacing` | 2 / 2 | `4px 6px`（33） · `0`（86） |
| `empty-cells` | 2 / 2 | `hide`（86） · `show`（86） |
| `caption-side` | 2 / 2 | `bottom`（86） · `top`（86） |

### 12. 弹性布局与多栏

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `flex` | 7 / 7 | `0 0 60px`（94） · `0 2 180px`（94） · `0 1 180px`（94） · `1`（94） · `0 0 20%`（94） · `1 1 40%`（94） · `2 1 20%`（94） |
| `flex-basis` | 1 / 1 | `40px`（94） |
| `flex-grow` | 2 / 2 | `1`（94） · `2`（94） |
| `flex-wrap` | 1 / 1 | `wrap`（91、92） |
| `gap` | 1 / 1 | `10px 12px`（92） |
| `justify-content` | 3 / 3 | `center`（90） · `space-between`（90） · `flex-end`（90） |
| `align-items` | 4 / 4 | `center`（90） · `flex-start`（90） · `flex-end`（90） · `stretch`（94） |
| `align-content` | 1 / 1 | `space-between`（92） |
| `columns` | 2 / 2 | `2`（34） · `3 60px`（34） |
| `column-count` | 2 / 2 | `2`（63） · `3`（63） |
| `column-width` | 1 / 1 | `120px`（63） |
| `column-gap` | 5 / 5 | `16px`（34） · `8px`（34） · `18px`（63） · `12px`（91） · `10px`（94） |
| `column-rule` | 4 / 4 | `1px solid #999`（34） · `2px solid #cc0000`（63） · `1px dotted #3366cc`（63） · `3px double #009900`（63） |

### 13. 分页约束

| 属性 | 生成声明 / 取值数 | 取值与样例编号 |
| --- | ---: | --- |
| `break-before` | 1 / 1 | `page`（59） |
| `break-after` | 1 / 1 | `page`（59） |
| `page-break-before` | 1 / 1 | `always`（41、43） |
| `page-break-after` | 1 / 1 | `always`（59） |
| `page-break-inside` | 1 / 1 | `avoid`（41） |
