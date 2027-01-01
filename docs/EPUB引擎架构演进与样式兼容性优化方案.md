# Compose EPUB 引擎架构演进与样式兼容性优化方案

**状态**　分阶段实施中。架构审计基线为 `ffe3728c`、布局指纹 `compose-epub-layout-v161`；每轮实际实现和验收结果见第 9 节、[实施与验收台账](实施与验收台账.md)及[样式兼容性清单](EPUB样式兼容性清单.md)。原计划中的架构边界与退出条件继续作为后续工作的约束。

**目标**　拿到一本显示异常的 EPUB，能定位第一个偏离预期的声明、盒、行或绘制步骤。修复后，能列出受影响的书、章节和原文范围，说明哪些变化符合预期、哪些仍待复验。优先消除漏字、遮挡、错误跳转和阅读位置漂移。

**首轮决策**　保留 Kotlin Multiplatform、Okio、Ksoup、Compose `TextMeasurer` 和 `DrawScope`，在现有模块内演进。先用两个小样章打通样式诊断与回归，再依据真书数据选择要补的 CSS 能力。维持现有 SDK 接口、默认阅读设置和 CFI 存储格式。新增阅读模式、替换内核、引入依赖或跨模块调整需单独评审。

参考 Spectacular《墨屿 EPUB 引擎架构演进规划》第 3–12 节及 `475e459e` 至 `da703b8c` 的试点记录。沿用双重对照、按上下文验证 CSS、逐条验证兼容规则的做法。Flutter 项目的覆盖数量、像素基线和阅读策略只用于选题，Compose 的行为由本仓库独立验证。精确重放参考集需要相应版本的样例。正式阅读及独立的 Compose 回归不应依赖 Flutter 工作区。

**直接查看[样式适配清单](EPUB样式兼容性清单.md)**　以 Spectacular `45b1154f` 的 115 个样例作为首批输入。171 个属性名对应 736 组不同取值，其中 733 组可生成 Compose 声明。另 3 组包括一个故意非法的反例。该结果支持把首轮重点放在计算、布局和实绘对照上，无法推断真实书库的渲染正确率。

| 要解决的问题 | 阅读位置 |
| --- | --- |
| 哪些样式可以成批检查 | 配套清单中的五批样例、13 类属性和厂商前缀 |
| 怎样从一处错位找到首个原因 | 第 1、4、5 节 |
| 哪些结构应当保留，怎样逐步改造 | 第 2、3、6、7 节 |
| 如何只人工审查新增或异常场景 | 第 8 节 |
| 哪些结果已经验证 | 第 9 节和配套清单的复核口径 |

## 1. 先从症状找到负责的环节

| 复现现象 | 第一项检查 | 如何缩小范围 |
| --- | --- | --- |
| 一章的标题、段距和底图同时消失 | 对照章节中的 `link`、`style` 与实际装入的样式表 | 检查路径、编码、媒体条件、导入链和资源限额，再查选择器。缺失整张样式表会产生大量关联差异 |
| 同类元素只有部分失去样式 | 对照源节点、伪元素、选择器命中和胜出声明 | 区分无效规则、未支持语法、被更高优先级覆盖、变量求值失败 |
| 默认阅读时框错位，无阅读覆盖时正常 | 查字号、行高、段距的作者值与有效值 | 追踪 `px` 缩放、`em` 基准、包含块宽和自动边距。检查是否重复缩放 |
| 样式值正确，但文字重叠、图注截断 | 对照最终分配宽度、测量宽度和行高 | 找出第一处错误约束，核对图片固有尺寸、字体回退、浮动避让和表格续排 |
| 换页后文字丢失，或多出空白尾页 | 查上一页末行、续排起点、裁剪区和强制换页 | 区分内容确实遗漏、不可见装饰独占页、作者显式留白和到下一页才交付的浮动原文 |
| 行框正确但颜色、下划线、背景错误 | 对照文字绘制切片、配色与合成顺序 | 查主题改色、装饰接管、裁剪、混合和设备像素取整 |
| 画面正确但链接点偏，重开后才错 | 反算命中点并比较冷排与缓存回放 | 查变换、可见范围、页界索引、内容版本和作业是否过期 |

排查遵循“找首个差异”的顺序。确认前一层输入一致后再判断下一层。记录首个原因和受影响的后续页面，避免将同一次换行引起的整章移动重复统计为多个缺陷。

## 2. 当前实现与目标边界

### 2.1 正式路径

~~~text
EpubFlux.withBook → EpubBook.open → 按需读取章节和样式表
    ↓
ReaderSession.prepareChapterResources
    ├─ EpubChapter / ChapterDocumentIndex → DOM 路径、原文链接与 CFI 来源
    ├─ CssStyleSheets → ChapterStyler → StyledChapter
    └─ ChapterTextCoordinates + 书内字体租约
    ↓
preparePageImages → producePages → paginateChapterCooperatively
    ├─ 整页图及固定版相关分支
    └─ ChapterFlow → ParagraphLayout / 专项布局 → PreparedChapterFlow → PageComposer
    ↓
ReaderPage 草稿批次 → 按显示尺寸绑定图片 → 发布稳定页及位置索引
    ├─ ReaderPaintPlan + ReaderPagePaint → DrawScope / 纸面图层
    ├─ ScrollChapterLayout → 连续滚动切片
    └─ PageGeometry / PagePosition → 点击、选区、导航与进度
~~~

[公开阅读接口](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubReading.kt)、[阅读会话](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1818)和[阅读组件](../epub-compose/src/commonMain/kotlin/dev/composeepub/compose/EpubReader.kt)共用排版结果。`epubflux-engine` 下的 `demo` 包含正式实现。`epub-compose` 负责阅读界面、滚动和翻页，`composeApp` 管理示例宿主并承载大量集成测试。保持这些边界，避免在示例界面增加只对某本书生效的样式补丁。

### 2.2 改造落点

| 现有实现 | 已核实的行为 | 计划改造 |
| --- | --- | --- |
| [EpubDocument](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/epub/EpubDocument.kt#L399)、[CssStyleSheet](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssStyleSheet.kt#L94) | 有样式资源缺失记录、媒体条件与导入处理。规则块分派处理普通规则、`@media` 和 `@font-face`，其他块缺少逐项解释 | 将资源、语法和条件判断串起来，分别报告未读到、主动跳过、无法解析 |
| [CssSelector](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssSelector.kt#L143)、[CssDeclarations](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssDeclarations.kt#L51) | 普通选择器列表可能整组失效，部分函数伪类另有宽容解析。未生成声明的原因难以从最终样式还原 | 保留各自语义，在实际解析分支采集原因。禁止为提高命中数直接拆开全部逗号列表 |
| [CssCascade](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssCascade.kt#L144)、[StyleChapter](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/StyleChapter.kt#L341)、[CssReaderStyle](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssReaderStyle.kt#L25) | 读取胜出声明时可能按阅读比例换值，构树时设置字号基准，构树后还处理行高及段距 | 从原始胜出声明追踪到有效值。按属性族迁移策略，先锁定现有结果 |
| [CssBox](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssBox.kt#L59)、[ChapterLayout](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ChapterLayout.kt#L258)、[PreparedChapterFlow](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/PreparedChapterFlow.kt) | 已有宽度求解、流式事件、特殊容器与回退路径 | 复用已有对象，明确父约束、测量结果及可分页位置由哪一层产生 |
| [PageComposer](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/PageComposer.kt#L2163)、[ReaderPage](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderPage.kt#L42) | 封页保存行、文字切片、表格来源、图片、组合层和原文范围 | 以封页几何为各消费者共同输入。保留 `ReaderPage` 与 `EpubPageView` 对外语义 |
| [ReaderPaper](../epub-compose/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderPaper.kt#L344)、[PaperPage](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/PaperPage.kt#L19)、[PageGeometry](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/position/PageGeometry.kt) | 纸面执行平移和密度缩放，正文已有变换和逆向命中，翻页复用图层 | 同一组坐标样本覆盖引擎直绘、整纸绘制、预览、滚动、命中与高亮 |

### 2.3 全程保持的行为

1. **来源可追溯。** 保留包内路径、书脊项身份和 DOM 路径。原文范围按章节锚点的 UTF-16 半开区间比较。生成内容、重复表头、隐藏注释、图片叶和注音分别检查。字号重排用原文 CFI 恢复，内容换版走现有位置校验。
2. **稳定页可立即使用。** 同一作业已发布的稳定前缀不能被试排回滚。区分当前可读页、局部恢复窗口、准确页数和整章完成。预排、跳章、关闭后，旧任务不能回填新页面或进度。
3. **绘制和交互共用几何。** 文字切片定义可见墨迹，行和来源映射用于定位。绘制顺序服从层叠关系，原文顺序服从文档。滚动复用分页断行，保持固定版和整页图的专用行为。
4. **保留原有资源约束。** 缺图、坏字体、异常归档和失效索引沿用受限读取与正常回退。诊断不能绕过大小、深度、预算或取消检查。字体、位图及翻页图层仍按会话和租约释放。

## 3. 交付顺序和退出条件

沿用参考规划的 P0–P9 编号表示阶段，便于查对原方案。缺陷按“阻断阅读、影响版式、局部视觉”排序。P0–P2 建立最小对照后即可处理已复现的阻断问题。P3–P7 每次只迁移一个属性族或布局机制。P8 随每项修复复核，P9 从首次采样持续到交付。

| 阶段 | 首次交付 | 可以进入下一步的证据 | 不满足时 |
| --- | --- | --- | --- |
| P0 固定基线 | 两个最小样章、输入清单、现有用例选测表 | 同一版本复测两次，正文、来源、断行和页界可重现。记录时间和内存波动 | 隔离字体、缓存和系统差异，保留原始输出 |
| P1 差异报告 | 同版本复测、新旧版本对照、Chrome 参考和独立预期 | 能分别识别一个退化、一个改善、一个缺样本，能指出首个不同节点 | 保留各层原始结果，停止批量改基线 |
| P2 能力矩阵 | 样式表读取、宽度、行内背景三组条目和最小反例 | 每个支持结论可定位到用例与断言，可重放失败组合 | 仅标为出现过或未验证 |
| P3 分离策略 | 追踪原始胜出声明、阅读覆盖和特例，先迁移字号相关判断 | 原书与阅读设置各自对旧版等价，开关诊断不改变输出 | 保留原计算入口，先定位策略分歧 |
| P4 统一尺寸 | 普通块相对宽度、约束、自动边距与行高 | 首个试点通过，字号和视口往返无累计偏移，旧索引不污染新行为 | 按属性族恢复旧求值路径 |
| P5 统一布局输入 | 普通块和行内盒共享约束与来源 | 逐盒、逐行和首个稳定页一致，内存无持续增长 | 继续使用原有构流路径 |
| P6 迁移专项布局 | 每次交付一个算法、一个组合缺陷和一个反例 | 真书问题消失，窄屏、跨页、邻接内容和降级路径通过 | 仅撤回该机制的迁移 |
| P7 统一几何与缓存 | 第二个试点、切片与交互对照、缓存失效表 | 冷排、增量、恢复、重建结果一致，旧任务无法越界发布 | 先关闭异常复用或恢复原几何路径 |
| P8 清理特判 | 一条规则的适用条件、禁用实验和去留结论 | 禁用后历史正反例均有解释，替代逻辑覆盖同类场景 | 保留规则和退出条件 |
| P9 性能决策 | 同设备交替对照及正式后端去留结论 | 功能等价，代价与收益超出波动且可复现 | 继续使用现有后端 |

等价重构、改变排版语义、更新预期结果分别审查。重构期间发现旧缺陷时先保存失败样本。每次行为修复说明允许变化的节点、指标、预期连锁影响及禁止变化的相邻内容。

## 4. P0–P2 建立可复现的诊断与验证

### 4.1 固定输入并校验选测

给每次采集保存一份仓外清单。与现有 [桌面采集工具](../tools/capture_compose.py)的源码摘要和 [视口预设](../tools/capture_presets.py)对接，增加缺失字段。先校验输入，再比较结果。

| 分组 | 固定的信息 |
| --- | --- |
| 书籍 | EPUB 字节摘要、内容版本、OPF 路径、原始书脊项和路径、章节及引用样式表和资源摘要。重复引用同一 XHTML 时保留各自的书脊位置 |
| 软件 | 提交、工作区源码摘要、采集工具版本、平台、系统、构建模式、字体后端和布局指纹 |
| 视口 | 纸面和正文尺寸、四边内缩、安全区、设备像素比、方向、实际布局约定。区分 `FrozenPublication` 与 `RawViewport` |
| 字体与设置 | 字体文件摘要、请求族及可观察的回退、语言、字号、行高、段距、对齐、深浅媒体条件、绘制配色、滚动或分页 |
| 运行状态 | 冷开、同进程复用、重启回放、目标 CFI、图片状态、是否触发降级、应跑和实际执行的测试 |

使用 `EpubReadingSession.layout(width, height, fontSize = null)` 取得无阅读样式输入的基线。同纸面或深色场景可用 `layoutForColorScheme` 传 `style = null`。这两条路径仍有引擎默认样式。传入空的 [EpubTextStyle](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/engine/EpubTextStyle.kt) 会带入默认字体、行高和对齐选项。示例组件另取[阅读偏好](../epub-compose/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderPreferences.kt#L56)，默认 20px、1.6 倍行高、10px 段距。三者分栏记录。

按改动选测时核对 [Windows 工作流](../.github/workflows/windows.yml)、[宿主测试过滤器](../composeApp/build.gradle.kts#L64)与实际 JUnit XML。分类只说明计划执行范围。单独列出未选中、明确排除、运行时跳过、超时、缺输入和执行失败。

| 改动位置 | 最小回归范围 |
| --- | --- |
| 文档、选择器、声明、媒体规则 | 资源导入、变量、层叠、原文路径、阅读覆盖、受影响的正式排版 |
| 字号、盒尺寸、文字测量 | CSS 计算、行与页几何、实绘、点击、跨页 CFI、恢复与段落缓存 |
| 容器、切片、稳定页发布 | 复杂布局、滚动、跨章、取消、分页索引和旧提示失效 |
| 配色、画序、图片和变换 | 像素、层叠、裁剪、逆向命中、预览图层、图片释放及独立 SDK 宿主 |

### 4.2 沿正式调用链采集证据

优先扩展测试采集与现有 [真机适配探针](../tools/epub_adapt.py)，沿用 `layout.json` 的章节原文、行区间和 CFI。额外诊断先用独立文件关联，避免改变现有比较工具的输入格式。诊断限定到单次作业，可过滤到章节、DOM 路径或属性。关闭时不复制 DOM、整棵样式树、位图或候选声明列表。

| 采集处 | 最小记录内容 | 能回答的问题 |
| --- | --- | --- |
| [样式表装入](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/epub/EpubDocument.kt#L399)与 [导入](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssStyleSheet.kt#L57) | 基准路径、实际路径、导入父项、媒体条件、读取结果、预算或循环限制 | 是路径不存在、条件不适用，还是解析阶段根本没有拿到输入 |
| 选择器与声明 | 规则顺序、源文件偏移、选择器组、原属性名及别名、原值、结果和拒绝原因 | 哪个选择器或属性值导致丢弃，后面的合法规则是否继续生效 |
| 级联与样式计算 | 节点及伪元素、来源、重要性、优先级、继承节点、变量结果、胜出值、阅读策略及兼容规则 | 作者设置何时变化，变化依据是什么 |
| 布局与分页 | 包含块、可用宽度、最终字号、内容宽和外框、行宽、基线、换行点、切片范围、回退理由 | 首次偏差来自约束、文字测量还是分页 |
| 绘制与交互 | 绘制组、阶段、裁剪区、变换、源区间、可见矩形、命中返回的 CFI | 同一份几何能否解释像素和点击结果 |

命中缓存时标明复用的层次。缺失的来源信息可在隔离测试中按同一输入强制重算并与缓存结果比对，不能把“没有事件”推断为“规则没有命中”。正文、截图、解包资源和原始记录留在仓外，提交合成样章生成逻辑与脱敏断言。

### 4.3 比较方法与报告判定

1. **新旧 Compose 比较变化。** 同一环境先比章节及原文，再比盒、行、页界、绘制与命中。按书脊项、源节点路径、伪元素类型、原文区间重新配对。一个节点跨多页时按可见区间拆分。首个偏差之后记录受影响范围，避免仅按页码配对。
2. **Chrome 检查标准样式。** 用相同 XHTML、资源、字体和正文宽度，先对照无覆盖的计算值及页内几何。浏览器 `reader` 结果近似阅读设置，`original` 保留作者 CSS。固定每项断言的参考路径，报告两者结果。工具自动选择差异较小的图只供排查。连续流不能裁决页数、强制换页、CFI 或私有属性。
3. **独立断言验证产品行为。** 对阅读策略、[多看扩展](多看扩展兼容性.md)、滚动、固定版投影、缓存和设备实绘，使用明确的正反例。已有 [Spectacular 排版差异审计](Spectacular排版差异审计.md)可用于挑选断行及字体边界，跨后端字体差异单列。

建议在每轮仓外目录输出 `manifest.json`、原始采集、`differences.json` 和 `report.html`。首页按用例和指标分别统计应跑、实跑、跳过、失败、未配对和缺输入。详情显示首个差异及其父级约束、样式来源、原文范围、基线图、候选图、可用的浏览器参照和复现参数。保留旧差异的实测值，避免用总差异数下降抵消新增退化。

| 结论 | 处理方式 |
| --- | --- |
| 一致 | 输入可比且执行了对应断言。历史差异仍挂在原指标上 |
| 改善 | 旧失败达到预期，加入长期正例和邻接反例 |
| 预期变化 | 限定到预先声明的样本、节点和指标，人工复核后只更新相关预期 |
| 意外回归 | 新差异、旧差异扩大、内容丢失或命中错误均阻断该项验收 |
| 未验证或不适用 | 缺样本、未配对、配置不一致、跳过和超时列为未验证。机制本身不可比时说明不适用原因，必测项缺证据不能判通过 |

先为报告自身做三次受控验证。将一个盒宽改动 2 CSS px，移去一张候选截图，再构造一项改善与另一项退化并存。分别验证首差定位、缺证据和阻断结果。仅在临时合成输入中操作。

### 4.4 建立 CSS 能力矩阵

每一行固定“属性及取值 × 布局上下文 × 阅读设置 × 平台”。将解析、级联计算、布局、分页、实绘、命中分别标为已验证、部分支持、明确降级、未支持、未验证或不适用。只有解析断言时，后续列保持未验证。每个结论附用例、最近执行版本、断言与证据路径。

首批行来自第 5 节的尺寸和画序试点，以及外链缺失、嵌套导入、媒体切换、伪元素、变量引用、无效声明回退。真书先统计每种写法涉及的去重书数、章节数和实际触发数，再按用户影响排序。仅在未命中的媒体分支出现的声明单列。

普通块组合覆盖宽度单位、显式或继承字号、父宽、内边距、左右自动边距、`box-sizing`、嵌套层数和阅读设置。先过滤不适用组合，用两两覆盖降低日常运行量，额外覆盖“字号来源 × 相对单位 × 自动边距”和“跨页 × 行内底色 × 变换”。记录种子、组合总数、已覆盖及缺失项。失败时逐项删去无关节点和声明，每次确认同一指标仍失败，最后保留能通过的邻近反例。

## 5. P3–P4 分离策略，先走通两个样章

### 5.1 每类决定只做一次

| 层次 | 输入和输出 | 迁移约束 |
| --- | --- | --- |
| EPUB 与 CSS 输入 | 原始路径、媒体条件和语法 → 有来源的声明 | 用 [CssPropertyAliases](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssPropertyAliases.kt)归一别名，同时可追溯原名。保留导入链各自的 URL 基准 |
| 作者样式 | 匹配声明、层叠、变量、继承和默认值 → 原始胜出项及其计算依赖 | 先旁路读取 `CssCascade` 的候选信息。已有 `winner()` 在有阅读缩放时可能已换值，不能把它直接标成作者原值 |
| 阅读策略 | 用户设置、节点角色、明确的兼容规则 → 有效字号、间距、约束基准及决策原因 | 先提取 `forReading` 的尺度选择，再处理 `finishReaderStyle` 的行高和段距。每步保持旧结果，保留首行、首字、伪元素和脚注路径 |
| 尺寸求解 | 有效字号、包含块、可用尺寸、内在尺寸 → 实际外框和内容框 | 复用 [CssCalculation](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssCalculation.kt) 和 `CssBox`。测量各层传递已解析的依赖，不重新猜测原始单位 |
| 纸面呈现 | 页面几何、配色、设备密度和裁剪 → 可见像素与交互区域 | 物理像素取整留在输出端，禁止回写为下次布局输入 |

按依赖先解字号，再解相对长度。字号中的 `em` 以父字号为基准，普通宽度中的 `em` 用本元素有效字号，`rem` 取根字号。百分比等到对应包含块约束可用时求值。对 `calc()` 保留混合单位各自的基准。先解盒尺寸及最小、最大约束，再分配自动外边距。无单位行高保留倍率，已求出的固定长度按长度继承。分别测试 `normal`、显式继承、变量和子元素变字号。

不要求常驻两套样式树。正常路径只携带布局所需的最终值与必要依赖。测试时对指定节点补充来源记录，验证读取顺序、缓存命中与字号往返都不会再次乘缩放倍率。

### 5.2 样章 A · 字号、相对宽度、自动边距和换行

先复用 [CssReaderFontSizeTest](../epubflux-engine/src/commonTest/kotlin/dev/composeepub/demo/css/CssReaderFontSizeTest.kt#L253)、[CssCalculationTest](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssCalculationTest.kt) 和 [CssReaderParagraphSpacingTest](../epubflux-engine/src/commonTest/kotlin/dev/composeepub/demo/css/CssReaderParagraphSpacingTest.kt) 的行为。再用同一段 XHTML 和 CSS 生成浏览器输入及最小 EPUB，前后各保留一个普通段落用于检查连锁位移。

~~~html
<div class="panel">
  <p>前段</p>
  <p class="local">春水渐涨，桥下的小船在两岸灯火之间缓缓穿行。</p>
  <p>后段</p>
</div>
~~~

~~~css
.panel { width: 280px }
.panel p { padding: 0; border: 0; margin: 0 }
.panel .local {
  font-size: 18.4px;
  width: 10em;
  margin: 1em auto;
  text-indent: 2em;
}
~~~

阅读字号 18px、基准 16px 时，按当前普通段落测试，有效字号为 `18.4 × 18 / 16 = 20.7px`。宽度 207px、缩进 41.4px、上外边距声明的使用值 20.7px。父内容宽确为 280px 且没有边框和内边距时，预计左右各 36.5px。最后一项及完整样章的断行、绘制仍需实测。段落实际纵向间距另查边距折叠和页首处理。

| 变体 | 操作 | 验收重点 |
| --- | --- | --- |
| 无覆盖与往返 | 无覆盖 → 18 → 24 → 18 → 无覆盖 | 相同配置的盒、行、页界和 CFI 恢复一致，前后段保留相同原文 |
| 继承与显式字号 | 改为继承、`1.15em`、`1.15rem`，分别改变父字号和根字号 | 只有具备对应依赖的尺寸跟随变化。区分文字缩放和装饰框保护 |
| 混合宽度 | 改为 `calc(100% - 2em)`。父内容宽 200px，元素有效字号 18px | 无额外约束时内容宽 164px，父宽增 80px 后为 244px。再加 `border-box`、内边距和最大宽度逐项求解 |
| 固定框反例 | 沿用[固定宽高用例](../epubflux-engine/src/commonTest/kotlin/dev/composeepub/demo/css/CssReaderFontSizeTest.kt#L55)，设阅读字号 20px | 原有 80px 宽保持，280px 高变为 350px，负上边距 −225px 变为 −281.25px。保护这一特定组合，不能推广到所有固定框 |
| 角色边界 | 39、40、41 字，居中与左对齐，有无边框，单段与多段 | 复用 [ComplexContainerPaintTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ComplexContainerPaintTest.kt#L30) 验证段距与分页。分别查标点和行尾补齐使用的短文本条件 |

参考规划中 `12px × 10em = 120px` 的卡片是另一套阅读策略的约定。Compose 应另建卡片样本和外观相近的普通段落，获取当前结果后再决定是否新增保护条件。不能只凭 `width:10em` 或文本长度判断用途。

### 5.3 样章 B · 行内底色、链接与跨页裁剪

合成两行文字，第一行有明显下伸笔画，第二行开头放带浅色背景、底边和下划线的链接。缩小行高使两行绘制范围相交，再增加前置段落，把第二行推到下一页。保留正常行高、无背景、非链接三种反例。用同一份原文分别在普通纸色、深色纸面与带作者背景的页面上验证。

1. **样式和布局。** 记录链接的实际样式跨度、行矩形、基线、来源路径和 `ReaderTextSlice` 的原点及裁剪带。确认行与切片能通过来源关联，避免假定一行只对应一个切片。
2. **绘制。** 核对 [ReaderPaintPlan](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderPage.kt#L653) 中同组普通行内装饰的顺序为“上一行文字 → 本行底色与底边 → 本行文字”。在底色内部、边框、交叠区和裁剪外采点，避开未固定字体的抗锯齿边界。检查[文字装饰准备](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ReaderPagePaint.kt#L108)是否重复绘制或遗漏下划线。
3. **交互。** 在可见链接中心和裁剪外分别点击。前者返回正确链接及原文位置，后者不得命中被裁去的链接。再给父级增加平移或裁剪，核对选区矩形、搜索高亮和滚动时的同一原文位置。
4. **隔离变量。** 先只改变绘制配色，再用会改变几何的深色媒体规则复测。前者保留断行和页界，后者按新样式重排。翻页预览回弹后，当前页、阅读进度和图层资源与预览前相符。

## 6. P5–P6 按机制演进布局和样式支持

### 6.1 逐步统一布局输入

从 [ChapterFlow.block](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ChapterLayout.kt#L456) 的普通块开始，沿用 `FlowBox`、`PreparedBox` 和 [PreparedChapterFlow](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/PreparedChapterFlow.kt)。布局树表示父子约束与来源关系，可先保存活动父盒链。只有确实需要回看兄弟、对子项共同分配宽度或保留续排状态的容器才延长局部数据寿命。

| 边界 | 负责决定 | 不应重复的工作 |
| --- | --- | --- |
| 文档与样式 → 布局 | 提供有效样式、资源引用、原文锚点、书写方向 | 通用布局无需打开 ZIP、访问阅读会话或重做选择器匹配 |
| 父盒 → 子盒 | 给出包含块、可用宽高、确定高度、浮动占用和书写轴 | 子项不能把整个视口当作局部包含块 |
| 文字与图片测量 → 构流 | 输出行、基线、图片占位、内在尺寸、合法切点和来源 | 允许试排。分配宽度变化后按最终宽度重测，禁止用旧宽度的行高封页 |
| 构流 → 分页 | 提交已测内容、分割约束、续排状态和装饰边界 | 保留 `PageComposer` 的提交、回滚与稳定页发布权，容器不自行发布试排页 |
| 封页 → 绘制及命中 | 输出不可再试排的页面几何与可见范围 | 纸面复用布局结果，特殊整页图的纸面适配保留明确的坐标换算 |

先在测试中用新旧路径处理同一输入，比较每层约束和结果。线上仅运行被选中的路径。每种机制通过后再接入下一种，避免同时保留整章双树、双份文字布局和两套常驻分页器。

### 6.2 待验证的兼容性清单

下表为选择首批问题的依据。已有覆盖的项目先补组合测试，按实测失败决定是否改实现。

| 机制与入口 | 首批组合及风险 | 验收证据 |
| --- | --- | --- |
| 样式输入与条件规则 | 外链相对 URL、嵌套 `@import`、禁用或备用样式表、媒体切换、变量指向图片。单独统计 `@supports`、`@layer`、`@page` | 区分无效、未支持、条件不匹配。扩展时分别验证条件求值、层叠顺序与页盒语义，不将未知块无条件展开 |
| [文字测量](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ParagraphLayout.kt#L558) | 中西文间距、标点挤压、网址与右引号、RTL 续行、字簇、注号、缺字回退 | 字簇与原文范围连续，逐行核对断点、行尾、基线和命中。对不能合法换行的长串保留对照 |
| [浮动](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/FloatLayout.kt)与[图片绑定](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderDisplayBoxImages.kt) | 内外浮动、窄缝、`clear`、末行图注、页首高图、缺图及整页图后的空标题 | 图注无漏字，显示框与采样尺寸分开。检查页尾裁切和作者强制留白，区分资源缺失与布局错误 |
| [表格](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/TableLayout.kt)、[网格](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/TableGrid.kt) | 跨行跨列、重复表头、长格、格内图片与链接、极窄自动表格 | 列来源正确，续格不侵占旁格，重复表头不重复计入原文，表格内链接可点 |
| [Flex](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/FlexLayout.kt)与[多栏](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/MulticolLayout.kt) | 窄屏信息栏、格内 Flex、双栏合并格、长短卡片跨页 | 按最终栏宽测量。记录回退原因，检查每栏首尾、跨页续排和短栏是否重复 |
| [定位](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/PositionedLayout.kt)、[竖排](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/VerticalParagraphLayout.kt) | 相对定位、变换、裁剪、竖排 Ruby 与强调符、不同书写方向嵌套 | 逐轴检查包含块、可见边、命中逆变换和选区 |
| 背景、装饰和私有扩展 | 渐变、背景图、作者整页底色、圆角、边框延续、多看别名、脚注和画廊换帧 | 核对样式来源、画序、合成结果和新旧帧命中。私有扩展用项目约定和样书判断 |
| 新布局能力 | 当前 [CssDisplay](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/StyledNode.kt#L243) 没有 Grid 类型。先收集使用该布局的书及现有回退画面 | 若内容重叠或顺序丢失且覆盖面足够，再单独评审轨道、放置、内在尺寸、跨页和降级范围。只识别属性名不能标为布局支持 |

### 6.3 用跨页表格检验职责

沿用 [E01–E08 的已有样章](EPUB引擎排版问题清单.md)，先做“左格跨两行含长短 Flex 卡片，右格独立，表头重复”的组合。构建时记录每格起点和跨度，测量时记录列宽、最终子项宽和行高，分页时记录切点与续格范围，绘制时核对边框、图片两侧和链接。去掉外表格再跑一次，判断第一处差异出现在哪层。

桌面复用 320/420px 宽、16/24px 字号、160px 页高、页首与仅剩一行两种起点。已有四类容器共 32 组组合，保持原断言。另补 Android 和 iOS 的实际渲染记录，分别注明设备、平台和未验证项。

## 7. P7–P8 统一几何、缓存与兼容规则

### 7.1 按同一条原文验证全链路

取一段跨页链接，记录它的 DOM 路径、CFI、各页可见区间与边界。布局输出正文坐标系中的 CSS 像素。画布应用纸面偏移、密度和组变换。点击按相反顺序换回局部坐标，复用 [PageGeometry](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/position/PageGeometry.kt) 与 [PagePosition](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/position/PagePosition.kt#L26) 的契约。

- 在首行、中间行、最后一行分别取点，验证可见点能定位到目标原文，裁剪外和被遮挡区域按实际交互规则命中。检查 `pointer-events`、变换、出血、文字与图片重叠和画廊切帧。
- 分页与 [连续滚动](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ScrollChapterLayout.kt) 比较相同原文片段。允许页间留白压缩，检查落点、图片位置、选区和上下页接缝。不能用元素所在物理页号替代原文身份。
- 对照 `drawEpubPage` 正文直绘与 `drawPaperPage` 整纸绘制时先统一原点和比例。作者整纸背景与出血单独裁决。现有[适配探针的限制](EPUB真机适配流程.md#L135)包括未分组画序和滚动定位精度，涉及嵌套变换时另采组树、裁剪与实际点击证据。

### 7.2 为每一层定义何时可以复用

| 触发变化 | 可以保留 | 必须重算或核验 |
| --- | --- | --- |
| 仅纸色或高亮改变，媒体条件和度量不变 | 原文、行、页界 | 更新配色、装饰、图层或独立标记。`prepareReaderPagePaint` 可能重测换色跨度，需确认行位置保持 |
| 视口、方向或 `prefers-color-scheme` 条件变化 | 同版本 DOM | 重选媒体规则和资源，重算有效样式、受影响的行、页和位置。区分换纸色和切换作者日夜样式 |
| 字号、字体可用性、行高、段距、图片固有尺寸变化 | 仍有效的原文锚点和无关资源 | 核验字体实际依赖、占位、段落测量和页界，按 CFI 恢复。仅像素采样尺寸变化且几何未变时重绑图片 |
| 内容版本或排版算法变化 | 经验证仍适用的原文位置 | 失效对应章节、样式、段落和索引。内容版本不同不能沿用旧页码提示 |
| 连续改字号、跳章、关书 | 仍有消费者的有效共享资源 | 在异步恢复、发布页面、写缓存、保存进度前核验代次。旧任务退出后释放租约 |

[作者规则缓存](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/AuthorStyleCache.kt)跨会话共享要求同路径和非空版本。[章节缓存](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderContentCache.kt#L35)按章节和作者规则实例、视口、深浅及阅读设置等判等。[段落缓存](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ParagraphLayoutCache.kt#L24)只复用适用的普通横排测量，来源需重新绑定。不要将一次测量命中计为整章复用。

[磁盘分页索引](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ChapterPaginationStore.kt)需显式启用并提供稳定内容版本。若新策略改变断行或页界，同步审查 [layoutFingerprint](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt#L1784) 的版本与依赖。新增配置应进入所有受影响的缓存键。算法版本与磁盘记录格式分开处理，旧记录不可用时正常分页重建。

用同一输入对照完整顺排、稳定前缀、同进程复用、跨进程回放和损坏索引重建。补测中段恢复后的前缀回填、预排被前台接管、快速往返和取消。已有 [ReaderStablePagesTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/ReaderStablePagesTest.kt)、[PaginationCacheTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/PaginationCacheTest.kt)、[ChapterPaginationResumeTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/ui/ChapterPaginationResumeTest.kt) 可作为起点。

### 7.3 一次核对一条兼容规则

为每条特殊处理保存触发条件、影响属性、历史原因、正例、相邻反例和退出条件。先查窄标题表格、固定高度装饰框、短标签和窄浮动字列。仅在测试中禁用一条规则，比较两种阅读配置及字号往返。若通用算法覆盖原行为且无新差异，再删旧判断。保留有明确产品目标的差异及测试，禁止使用书名、文件路径或单本书的类名作为通用修复条件。

## 8. P9 性能与批量验收

### 8.1 怎样减少逐本核对

以[样式兼容性清单](EPUB样式兼容性清单.md)的 115 个样例为第一批固定输入。仓内 [css_compatibility.py](../tools/css_compatibility.py) 已能读取指定参考版本的 JSON，保留 `name`、`css`、`html`、`tags`、`expect` 与分页、平台限制，生成同源 HTML 和最小 EPUB，并调用正式桌面采集入口。运行期不依赖 Flutter。`css_compatibility_evidence.py` 独立核对原文、几何、分页、像素及样例预期。涉及外部资源时先确认可分发范围，缺失的资源明确标记。真实书籍只提供新场景和修复后的抽查证据。

1. **第一次建库。** 每个样例记录输入摘要、适用的平台和设置、预期行为及最接近的 Kotlin 回归测试。解析全部样例，按清单的五批顺序补齐布局、像素和命中断言。先用 61、82、101、115、118 五例验证导入链路，分别覆盖双向文本、背景、非法值、媒体和相对宽度。
2. **新增一本书。** 在本地按章盘点实际加载的样式、选择器、变量、字体和资源。先按样式表内容与解析基准路径复用静态结果，再按取值、父约束、书写方向、节点角色和阅读设置区分行为。相同类名或相同声明文本不足以认定场景相同。
3. **只把异常交给人。** 自动汇总新语法、新布局组合、主动降级、旧差异扩大、文字遗漏、异常尾页、溢出和定位失败。每组给出受影响书数、章节数、首个节点及一个代表页面。几何相交只作为候选，结合裁剪与实绘确认遮挡。已覆盖场景抽查代表页，未跑的页面继续标为未验证。
4. **修一次，回放同类。** 将代表页缩减成合成样章，补一个不应变化的相邻反例。修复后重跑该组全部受影响样本及跨层固定集。对仍缺证据的书保留清单，禁止批量重录预期图。
5. **参考集升级。** 对比 Git 树与每个样例摘要。新增或变更的取值重新排队，删除的旧例若仍保护 Compose 行为就留下本地反例。每批同时报告需人工查看的页数、去重前后问题数和漏报抽查结果，验证是否真正节省排查时间。

### 8.2 性能比较与停止条件

固定同一设备、系统栏、安全区、字体、样书、构建类型和缓存状态。先做两轮基线估计波动，再交替运行基线和候选。建议每个场景至少五次独立采样，附样本数、中位数、范围与原始记录。少量样本仅作趋势判断。分别记录以下指标。

| 场景 | 记录 | 重点防范 |
| --- | --- | --- |
| 长章冷开、章中恢复 | 到目标正文首帧、到准确页数、到整章完成的耗时，图片首帧单列 | 将第一章首帧误记为目标页就绪 |
| 同进程重开、重启回放、反向跨章 | 缓存命中层次、回退原因、等待时间、重测段数 | 把页数提示、索引命中和完整页面复用混在一起 |
| 连续改字号、切换日夜与滚动、来回翻页 | 旧作业取消、峰值及关书后内存、图片和图层释放、卡顿 | 为诊断常驻整棵树、重复测量或持有旧页面 |
| 复杂容器与富图片 | 压缩数据读取、图片探测与采样、表格续排、绘制和命中耗时 | 将嵌套调用时间相加，或用桌面耗时代替移动端体验 |

复用[桌面确定性基准](../tools/run_stage5_benchmark.py)、[桌面会话基准](../tools/run_macos_session_benchmark.py)及 [Android 对照工具](../tools/compare_android_benchmark.py)。诊断关闭和开启分开测量。若目标页稳定变慢且超出基线波动，先撤回对应迁移并隔离测量。出现内容丢失、旧任务覆盖新位置、内存持续增长时立即停止推广。只有重复采样指向同一热点，才另行评估原生实现及其复制、取消、分发和回退成本。

### 8.3 每次交付的最低证据

- **行为变化**记录输入版本、目标原文、首个不同声明或几何、修复前后结果、反例、影响范围和未验证场景。
- **公共契约**维持引擎和组件的 ABI，涉及公开页面或资源行为时验证 [独立宿主](../integration/consumer) 的纯引擎和带组件两种接入。保持业务样式修改与 SDK 发布分开。
- **平台**将桌面、Android 真机、iOS 模拟器和真机分列。字体、方向、密度、图层混合及图片采样需要各自证据。模拟器和桌面通过不能推断手机像素一致。
- **回退**明确恢复到哪个既有分支、哪些缓存须重建、怎样按原文恢复。新旧行为无法同时解释时暂缓扩展。

## 9. 现有命令与本次核查

以下命令在 ComposeEpubDemo 根目录运行。优先使用本地依赖。macOS 宿主测试需要 `EPUB_READER_FONTS_DIR` 指向符合 [字体清单](../composeApp/reader-fonts.tsv) 的两份 Moyu 字体和许可。四份思源对照字体用于另行采集，不能代替宿主输入。

### 9.1 已执行的快速回归

~~~sh
./gradlew --offline -PportableDesktopTests=true \
  :epubflux-engine:desktopTest --rerun \
  :composeApp:desktopTest --rerun \
  --tests '*CssCalculationTest' --tests '*CssStructuralSelectorTest' \
  --tests '*ComplexContainerPaintTest' --tests '*ReaderPagePaintTest' \
  --tests '*ReaderStablePagesTest' --tests '*PaginationCacheTest' \
  --tests '*ReaderPaginationCancellationTest'

python3 -m unittest discover -s tools -p 'test_epub_adapt.py'
python3 -m unittest discover -s tools -p 'test_capture_tools.py'
~~~

在 `ffe3728c` 上使用 JDK 17 和本机缓存中通过构建清单校验的字体副本执行。引擎 5 个套件共 53 项，宿主指定的 7 个套件共 90 项，JUnit 记录均无失败、错误或跳过。两组 Python 工具测试分别通过 10 和 25 项。这里只说明现有入口可用。附录的声明探测另外执行，未计入回归用例。

**未闭合的样本。** 便携模式排除了 [ReaderPagePaintSpanOrderTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ReaderPagePaintSpanOrderTest.kt)。此前专项复查有 6 项未通过，混排组 1 项样本摘要不一致、2 项像素摘要不同，脚注组 1 项下划线记录缺失、2 项像素断言失败。先找回测试指定版本的 `mixed-fonts.epub`，核对 `footnote-formats.epub` 版本和四份思源字体，再按样章 B 的步骤复验。当前不能把六项都归因于绘制缺陷，也不能计为通过。

### 9.2 后续按改动扩大验证

~~~sh
./gradlew --offline -PportableDesktopTests=true :epubflux-engine:desktopTest :composeApp:desktopTest
./gradlew --offline checkPublicApi
python3 tools/capture_compose.py --help
python3 tools/compare_layout.py --help
python3 tools/epub_adapt.py --help
~~~

固定样本与外部字体准备好后，用下列命令分别采集旧版和候选。`EPUB_SAMPLE` 为同一本样书，`CAPTURE_OUT` 每轮指定不同的仓外新目录。`BASE_LAYOUT` 和 `CANDIDATE_LAYOUT` 指向各自输出中样书子目录下的 `layout.json`。

~~~sh
python3 tools/capture_compose.py --epub "$EPUB_SAMPLE" --fonts "$COMPOSE_EPUB_CAPTURE_FONTS" --preset snapshot --out "$CAPTURE_OUT"
python3 tools/compare_layout.py "$BASE_LAYOUT" "$CANDIDATE_LAYOUT" --checks --details
~~~

[比较工具](../tools/compare_layout.py)默认几何容差为 0.5 CSS px。原文区间、CFI、页数和是否命中按各自的精确断言检查。退出码 0 表示该次比较一致，1 表示布局差异，2 表示输入或结构错误，3 表示配置不符。诊断模式可以继续列出差异，仍需保留配置不符的结论。移动端操作与完整输入见 [README](../README.md) 和 [真机适配流程](EPUB真机适配流程.md)。

**样式专项复核 · 2026-12-27**　从固定 Spectacular 样例集导入 61、82、101、115、118 共五例，使用同一 Compose 提交和冻结的四份思源测试字体采集两轮；报告对比覆盖 8 个“样例 × 预设”（含 115 的 399、400、401 宽度），全部布局和 PNG 摘要一致。独立证据核对将其中 7 组判为指定行为已验证，82 判为部分验证。随后实现 #82 固定背景在连续滚动中的视口定位，覆盖根背景、普通块和渐变，保留普通 `scroll` 反例与变换祖先回退；桌面专项 25 项、完整 consumer 桌面测试、ABI 检查、Android 构建和 MEIZU 20 / Android 16 手动滚动验收通过。#82 阶段的 composeApp 桌面套件为 2,944 项、53 项失败、4 项跳过；随后在同一 `1a84fa39` 源码提交的临时工作树重复运行，数量相同。此为同版本复跑，不是变更前基线对照。其后 #40/#93、#32/#33 和 #118 只完成各自定向回归，尚未再跑当前 HEAD 全量套件。#40/#93 横竖排 `text-overflow:ellipsis` 仅在 `overflow` 非 `visible` 时触发，专项 8 项通过且 API 不变。#32/#33 固定表格首行按 colspan 分配宽度并保留显式列优先；三列桌面样例与 Chrome 几何一致，139 项表格/网格回归含 1 项跳过，无失败或错误。#118 补充 `calc(100% - 2em)` 和字号组合断言：父宽 280px 时 18px / 24px 字号分别得到 246px / 234px 外框，中心均为 140px，相关 32 项通过。#97 首期已实现横排 body 直属、单页、单轴 `top` 的滚动吸顶；仅整章完成后按真实章高启用。静态页几何不变，视口绘制会抑制原组并叠层重绘，搜索矩形和点击点使用同一纵向位移。`PositionedPaginationTest` 与 `ReaderScrollPaperTest` 定向桌面回归、`checkPublicApi` 和 Android Debug 构建通过。尚缺 Spectacular #97 全输入复验、真机滚动采集、搜索标记去重实测、章节未完成切换和跨切片/嵌套容器扩展；样章 A、B 与全量 115 例仍未完成。
