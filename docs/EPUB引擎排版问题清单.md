# EPUB 引擎排版问题清单

审查起点为 `db5195cd`，本次核对到 `99452242`，布局指纹为 `v142`。两版之间共 23 次提交。本文跟踪复杂 EPUB 排版和相关维护问题，阶段编号独立于[性能与阅读体验交接文档](EPUB引擎后续优化交接.md)。

**当前处于第三阶段。** 最初复现的五个排版缺陷已有针对性修复。下一步优先验证表格单元格中的跨页 Flex，同时补齐第二阶段遗留的行高和段距边界测试。继续维护现有引擎，保留分页提交、回滚、原文定位和公共 API。

| 阶段 | 状态 | 已交付 | 剩余工作 |
| --- | --- | --- | --- |
| 一、关键缺陷和持续集成 | 已完成 | Flex 尺寸分配、表格伪元素、Windows 工作流触发路径 | 保留回归覆盖 |
| 二、阅读样式 | 部分完成 | 统一字号缩放、间距适配、普通文字框随内容增高 | 拆分作者样式、阅读偏好和兼容规则，见 E04、E05 |
| 三、复杂容器 | 进行中 | 嵌套表格、弹性卡片、多浮动框及图文绕排跨页 | 验证跨容器组合，见 E01–E03 |
| 四、维护与扩展 | 尚未系统开展 | 已有部分独立布局类和组合回归测试 | 分离核心职责、迁移测试、补真机对照，见 E06–E08 |

## 待处理问题

P0 表示优先复现和处理的组合，P1 表示后续适配依赖的维护工作，P2 表示长期验证和扩展。优先级不代表已确认故障。标为“代码限制”的条目仅确认了实现边界，实际阅读表现仍需用样章验证。

### E01 · P0 · 表格中的 Flex 能否独立跨页

**代码限制。** [TablePageFlow.kt](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/TablePageFlow.kt#L37) 在存在 `nestedFlex` 时关闭通用行内拆分。[FlexLayout.kt](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/FlexLayout.kt#L740) 另有按栏拆分路径，Flex 自身也复用表格数据结构。仅凭这个条件，无法判断普通 `td` 内的 Flex 最终是否会丢失、溢出或退回普通块流。

**复现建议。** 外表含重复表头，左格跨两行，内部放两张并排且高度不同的 Flex 卡片。长卡片包含图片、图注和至少两页文字，右格放逐行编号。另做一个去掉外表的对照样章，记录两者采用的排版路径。

**验收条件。** 长栏逐页续排，短栏内容只出现一次，旁格不被覆盖。表头重复绘制时不重复计入原文。分别点按首片和末片的文字与图片，定位应回到实际显示页。先以回归用例确认失败路径，再决定是否调整拆分条件。

### E02 · P0 · 外层浮动框内再次浮动

**代码限制。** [ChapterLayout.kt](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ChapterLayout.kt#L1492) 要求普通浮动子树内的子元素没有浮动。多个同级浮动框已能同时续排，外框内再放浮图仍可能使外框退出这条路径。

**复现建议。** 左侧长卡片内放右浮图片、图注、绕排正文和 `clear:right`，外部再放右侧长浮动框。分别让图片出现在卡片首行和页尾。

**验收条件。** 内图只占用卡片内容区，清除内部浮动不影响外侧栏。翻页后按各自剩余高度恢复宽度。图片不缩放两次，图注、边框和点击范围不越过所属容器。

### E03 · P1 · 多栏正文包含复杂表格

**代码限制。** [MulticolLayout.kt](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/MulticolLayout.kt#L123) 在嵌套子页含表格布局记录时放弃该路径。普通多栏文字已有背景、边框和内边距支持，仍需验证混入合并表格后的分栏表现。

**复现建议。** 双栏正文中插入带 `thead`、`rowspan` 和 `colspan` 的内表，表格前后各放编号段落。先用能放入单栏的小表，再换成超过一页的长表。

**验收条件。** 可容纳的表格按栏净宽排版，超高表依次换栏、换页，表头不遮挡数据行。前后段落的阅读顺序连续。记录无法容纳时的回退结果，检查无漏字、重叠或空白页。

### E04 · P1 · 短文本判断仍影响行高和段距

**已确认规则，视觉影响待验证。** [CssReaderStyle.kt](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssReaderStyle.kt#L63) 仍通过 `textLength <= 40` 和装饰条件判断部分结构化文本。居中段落的固定字号突变已修复。剩余风险集中在非居中、带边框或内边距的段落，判断结果会参与行高和段距选择。

**验收条件。** 对照 39、40、41 字段落，分别测试居中和左对齐、有无装饰、作者显式行高和用户自定义段距。记录最终字号、行高、段距和分页位置。将兼容条件与阅读偏好分开，避免只因增减一个字切换样式策略。保留作者明确设置的裁剪、定位和图片尺寸。

### E05 · P1 · 背景数据同时承载文字和定位属性

**维护风险。** [CssValues.kt](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssValues.kt#L1676) 中，文字阴影、图片适配和层叠顺序等属性仍经 `backgroundPosition.area` 读取。修改背景时容易遗漏无关样式的传递。

**验收条件。** 在保留 [CssStyle](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/css/StyledNode.kt) 公开签名的前提下，逐步分离文字、盒模型、背景、定位和装饰的内部计算。分别覆盖背景简写、继承和覆盖，验证文字阴影、定位偏移、裁剪和层叠顺序保持一致，公共 API 检查通过。

### E06 · P1 · 分页与容器排版职责集中

**维护风险。** 当前 [PageComposer.kt](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/PageComposer.kt) 有 2444 行，[ChapterLayout.kt](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ChapterLayout.kt) 有 1785 行。浮动、表格和多栏分别维护测量、分页与装饰逻辑，调整任一组合都需要检查原文、试排回滚和绘制顺序。

**验收条件。** 优先围绕 E01–E03 的复现样例，逐类提取容器测量和续排逻辑。分页提交、回滚和定位继续使用同一实现。职责拆分与行为修复分别验证，纯拆分前后对照页数、原文范围、点击命中和截图，取消后重新排版结果一致。

### E07 · P2 · 引擎测试依赖宿主工程

**维护风险。** [composeApp/build.gradle.kts](../composeApp/build.gradle.kts#L147) 仍通过 `friendPaths` 访问内部实现。排版回归主要在宿主测试中运行，单独验证引擎的成本较高。

**验收条件。** 优先迁移不依赖宿主界面的 CSS 计算、尺寸分配和分页测试。保留真实阅读会话、导航和绘制集成测试。核对迁移前后用例、执行任务和跳过原因，确保仅修改引擎时仍能触发对应检查。

### E08 · P2 · 复杂样章和跨平台回归尚未闭合

**验证缺口。** 现有桌面回归覆盖多种组合，仓外样书、字体和设备条件仍会影响结果的可复现性。Android 单元测试和 iOS 模拟器测试不能替代真机视觉对照。

**验收条件。** 将可分发的最小样章或生成方式、字体、阅读设置和预期结果一起保存。对下表各类样章记录桌面、Android 和 iOS 的实际验证范围，注明缺少的样本或设备。

## 回归样本与核对方法

建议以 320 和 420 CSS 像素两档可用宽度、16 和 24 CSS 像素两档阅读字号交叉测试。每个组合再检查正常页高和仅剩一行空间的页尾。以下为建议覆盖矩阵，尚未逐项完成真机验收。

| 样章 | 重点对照 | 现有测试入口 |
| --- | --- | --- |
| 横纵 Flex、长短卡片 | 最小值超过最大值、伸缩后的上限、基线与内图百分比 | [FlexPaginationTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/FlexPaginationTest.kt) |
| 带装饰的 39–41 字段落 | 作者字号、行高、段距和内边距，流式与固定版面分别检查 | [CssReaderFontSizeTest](../composeApp/src/commonTest/kotlin/dev/composeepub/demo/css/CssReaderFontSizeTest.kt) |
| 多栏诗词与内表 | 栏宽、换栏顺序、页尾断点和装饰连续性 | [MulticolPaginationTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/MulticolPaginationTest.kt) |
| 合并格、嵌套表格和卡片 | 表头只计一次原文，旁格独立续排，首尾边框正确 | [ComplexPaginationRegressionTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ComplexPaginationRegressionTest.kt) |
| 多浮动框和定宽图文 | 单侧清除、窄缝避让、短框结束后恢复行宽 | [BlockFloatPaginationTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/BlockFloatPaginationTest.kt) |

每个样章都要比对章节原文与逐页拼接结果，检查相邻页的原文范围首尾相接。对提前显示、延后计入原文的旁栏，使用 CFI（书内位置标识）和实际点击页验证定位。截图另查裁字、重叠、空白页和边框。出现差异时记录提交、样章、视口、字号、预期与实际结果。

## 已修复问题与证据

| 原问题 | 当前行为 | 修复提交 |
| --- | --- | --- |
| 窄屏 Flex 约束冲突、伸缩越界 | 横纵轴共用尺寸分配，最小值超过最大值时不再产生非法区间。覆盖 `min-width:22em;max-width:100%` 和等分项限宽 40px | `182a000e` |
| 表格单元格丢失伪元素 | 单元格保留生成文字，生成内容不重复计入原文 | `30ab5394` |
| 普通多栏加底色、边框或内边距后降级 | 保留基础多栏排版及装饰 | `4e005407` |
| 居中段落从 40 字变为 41 字时字号突变 | 固定字号按 `作者字号 × 阅读字号 ÷ 16` 换算一次，覆盖正文、标题、行内文字、伪元素、表格和固定版面。阅读模式下普通文字框可随内容增高 | `4065ee6c`、`a4b0e222` |
| 仅修改引擎或阅读组件时漏跑 Windows 回归 | [工作流](../.github/workflows/windows.yml#L6) 已覆盖两个模块的主分支推送 | `cc595887` |
| CSS 变量展开缺少资源限制 | [变量解析](../epub-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssVariables.kt#L4) 限制单次展开结果长度为 1,048,576 个字符单位，最大嵌套深度为 128 | `87697565` |
| 长卡片、嵌套表格与浮动框难以组合跨页 | 嵌套卡片按栏续排，合并格按每页余高拆分，同侧和异侧多框可并排跨页，等宽行复用测量结果，过宽行内图文避让浮动 | `09bf5223`、`223fffad`、`260abd0f`、`125055ba`、`c93dcea1`、`5072da89`、`99452242` |

## 验证基线与范围

以下为 `99452242` 修复交付时的验证记录。本次整理文档未重跑构建。

| 检查 | 已记录结果 |
| --- | --- |
| 桌面便携测试 | 2702 项，2699 通过，3 项脚注行高测试因缺少指定样书跳过 |
| Android 单元测试 | 609 通过 |
| iOS 模拟器测试 | 3 通过 |
| 公共 API | `checkPublicApi` 通过 |
| 样书对照 | 8 本样书，16 和 24 两档字号，共 51 页，截图、章节原文及分页范围与 v140 一致 |

CSS Grid、`@supports`、`@layer` 和 `@page` 暂列为后续扩展候选。引入前先收集实际样书和最小复现，单独评估其对现有排版及公开接口的影响。

相关资料见[版本记录](../CHANGELOG.md)、[阅读样式与布局说明](API使用指南.md)、[W3C 弹性长度分配算法](https://www.w3.org/TR/css-flexbox-1/#resolve-flexible-lengths)和 [W3C 变量展开长度限制](https://www.w3.org/TR/css-variables-1/#long-variables)。
