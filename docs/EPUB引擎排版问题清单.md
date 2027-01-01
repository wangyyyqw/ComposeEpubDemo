# EPUB 引擎排版问题清单

审查起点为 `db5195cd`，首次整理基线为 `99452242`。本轮代码核对到 `372e87c0`，布局指纹为 `v146`。本文跟踪复杂 EPUB 排版和相关维护问题，阶段编号独立于[性能与阅读体验交接文档](EPUB引擎后续优化交接.md)。

**已进入第四阶段。** 最初复现的五个排版缺陷及 E01–E04 的复现样例均已修复。E05–E07 完成首批内部拆分和测试迁移。E08 已有桌面组合回归，移动端真机绘制仍待对照。

| 阶段 | 状态 | 已交付 | 剩余工作 |
| --- | --- | --- | --- |
| 一、关键缺陷和持续集成 | 已完成 | Flex 尺寸分配、表格伪元素、Windows 工作流触发路径 | 保留回归覆盖 |
| 二、阅读样式 | 本轮完成 | 统一字号与普通正文间距，普通文字框随内容增高，分离内部计算样式 | 保留标题、居中内容及短标签的兼容规则 |
| 三、复杂容器 | 样例通过 | 嵌套表格、弹性卡片、内外浮动及栏内表格跨页 | 补充真机对照，见 E08 |
| 四、维护与扩展 | 首批完成 | 提取浮动检查和多栏试排，迁移基础计算与分页测试 | 宿主仍承担阅读会话和绘制集成，见 E06–E08 |

## 问题与处理状态

P0 表示优先复现和处理的组合，P1 表示后续适配依赖的维护工作，P2 表示长期验证和扩展。优先级不代表已确认故障。已修复范围以各项的样章和验证记录为准。

### E01 · P0 · 表格中的 Flex 能否独立跨页

**已修复，`125fbbbc`。** 合并格内短栏的起点曾从 16px 落到 80px。问题出在单元格构流时丢失弹性子项边界。[FlexLayout.measureCell](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/FlexLayout.kt#L80) 按格内净宽分配块级子项，复用内表续排并保留原文分隔和图片锚点。匿名文字和无法对应段落边界的子项仍会回退。

**回归样例。** 外表含重复表头，左格跨两行，内部放两张并排且高度不同的 Flex 卡片。长卡片包含图片、图注和至少两页文字，右格放逐行编号。另做一个去掉外表的对照样章，记录两者采用的排版路径。

**验收条件。** 长栏逐页续排，短栏内容只出现一次，旁格不被覆盖。表头重复绘制时不重复计入原文。分别点按首片和末片的文字与图片，定位应回到实际显示页。

### E02 · P0 · 外层浮动框内再次浮动

**已修复，`e64dc914`。** 右浮图和带清除的图注曾使外框退出浮动布局。[FloatLayout.kt](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/FloatLayout.kt#L58) 允许内部图片和符合普通文字浮动条件的子项独立绕排。内部清除只作用于局部分页器。

**回归样例。** 左侧长卡片内放右浮图片、图注、绕排正文和 `clear:right`，外部再放右侧长浮动框。分别让图片出现在卡片首行和页尾。

**验收条件。** 内图只占用卡片内容区，清除内部浮动不影响外侧栏。翻页后按各自剩余高度恢复宽度。图片不缩放两次，图注、边框和点击范围不越过所属容器。

### E03 · P1 · 多栏正文包含复杂表格

**已修复，`e1334d3c`。** 240px 双栏样章中，两列单元格的起点原相距 120px，现为 55px。[MulticolLayout.kt](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/MulticolLayout.kt#L123) 允许直接和块内嵌套的横排表格复用栏内子页，表格越过栏边界时退回整行。

**回归样例。** 双栏正文中插入带 `thead`、`rowspan` 和 `colspan` 的内表，表格前后各放编号段落。先用能放入单栏的小表，再换成超过一页的长表。

**验收条件。** 可容纳的表格按栏净宽排版，超高表依次换栏、换页，表头不遮挡数据行。前后段落的阅读顺序连续。记录无法容纳时的回退结果，检查无漏字、重叠或空白页。

### E04 · P1 · 短文本判断仍影响行高和段距

**已修复，`f2c9d608`。** [普通正文间距](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssReaderStyle.kt#L63)随阅读设置变化。40 字阈值仅用于短装饰标签的标点挤压、对齐和行尾补齐。

[回归测试](../epubflux-engine/src/commonTest/kotlin/dev/composeepub/demo/css/CssReaderParagraphSpacingTest.kt#L13)使用 14px 字号、20px 行高、3px 外边距，对照无装饰、1px 边框和 2px 左内边距。阅读字号 24px、行高倍率 2、段距 10px 时，39、40、41 字左对齐正文均为 21px 字号、42px 行高和 10px 上下边距。此前带装饰的前两组行高为 30px、边距为 4.5px。居中对照组保留 30px 和 4.5px。已有书籍可能重新分页。桌面测试使用 1000 × 90px 视口，关闭页边裁减。依次放入这三段时，普通正文各占一页，居中对照组前两段同页，第三段在第二页。

**验收条件。** 对照 39、40、41 字段落，分别测试居中和左对齐、有无装饰、作者显式行高和用户自定义段距。记录最终字号、行高、段距和分页位置。将兼容条件与阅读偏好分开，避免只因增减一个字切换样式策略。保留作者明确设置的裁剪、定位和图片尺寸。

### E05 · P1 · 背景数据同时承载文字和定位属性

**已分组，`5b57f5e6`。** [内部样式](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssStyleComponents.kt)分开计算背景、文字、定位、盒模型与装饰，默认实例共享。为保留公开构造和复制签名，仍由 `CssBackgroundPosition` 传递分组结果。内部更新按组复制，直接替换整个定位对象仍可能丢失其他组。[背景级联回归](../epubflux-engine/src/commonTest/kotlin/dev/composeepub/demo/css/TextShadowCssTest.kt#L12)覆盖简写、继承和覆盖。

**验收条件。** 在保留 [CssStyle](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/StyledNode.kt) 公开签名的前提下，逐步分离文字、盒模型、背景、定位和装饰的内部计算。分别覆盖背景简写、继承和覆盖，验证文字阴影、定位偏移、裁剪和层叠顺序保持一致，公共 API 检查通过。

### E06 · P1 · 分页与容器排版职责集中

**首批拆分完成，`e24412e`。** [FloatLayout](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/FloatLayout.kt)负责浮动子树和局部页边界检查，[MulticolPageFlow](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/MulticolPageFlow.kt)负责多栏游标及平衡试排。分页提交、回滚与原文定位保留原实现。主分页器仍负责不同容器之间的协调。

**验收条件。** 优先围绕 E01–E03 的复现样例，逐类提取容器测量和续排逻辑。分页提交、回滚和定位继续使用同一实现。职责拆分与行为修复分别验证，纯拆分前后对照页数、原文范围、点击命中和截图，取消后重新排版结果一致。

### E07 · P2 · 引擎测试依赖宿主工程

**首批迁移完成，`c0b2df6b`。** [引擎共享测试](../epubflux-engine/src/commonTest/kotlin/dev/composeepub/demo)包含字号、段距、文字阴影、浮动占位及表格网格与续页。Windows 工作流运行两个模块的桌面测试并读取双方的失败报告。[宿主](../composeApp/build.gradle.kts#L147)保留 `friendPaths`，继续覆盖真实阅读会话、导航与绘制。

**验收条件。** 优先迁移不依赖宿主界面的 CSS 计算、尺寸分配和分页测试。保留真实阅读会话、导航和绘制集成测试。核对迁移前后用例、执行任务和跳过原因，确保仅修改引擎时仍能触发对应检查。

### E08 · P2 · 复杂样章和跨平台回归尚未闭合

**已补桌面矩阵，真机待验证。** `6504e310` 增加 [ComplexContainerPaintTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/ComplexContainerPaintTest.kt)。测试动态生成 EPUB 和双色图片，使用等宽字体、作者字号 12px 和行高 16px。对照独立 Flex、合并格内 Flex、双栏内合并表格与内外浮动四类样章。宽度 320/420px、阅读字号 16/24px、页高 160px，分别从页首和仅剩一行的位置起排，共 32 组。检查原文、分页范围、实际栏位、CFI、点击命中和图片左右两侧像素。Android 和 iOS 尚未运行这一绘制矩阵。

**验收条件。** 将可分发的最小样章或生成方式、字体、阅读设置和预期结果一起保存。对下表各类样章记录桌面、Android 和 iOS 的实际验证范围，注明缺少的样本或设备。

## 回归样本与核对方法

桌面矩阵以 320 和 420 CSS 像素两档可用宽度、16 和 24 CSS 像素两档阅读字号交叉测试。每个组合再检查正常页高和仅剩一行空间的页尾。以下为建议覆盖矩阵，尚未逐项完成真机验收。

| 样章 | 重点对照 | 现有测试入口 |
| --- | --- | --- |
| 横纵 Flex、长短卡片 | 最小值超过最大值、伸缩后的上限、基线与内图百分比 | [FlexPaginationTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/layout/FlexPaginationTest.kt) |
| 带装饰的 39–41 字段落 | 作者字号、行高、段距和内边距，流式与固定版面分别检查 | [CssReaderFontSizeTest](../epubflux-engine/src/commonTest/kotlin/dev/composeepub/demo/css/CssReaderFontSizeTest.kt) |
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
| CSS 变量展开缺少资源限制 | [变量解析](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/css/CssVariables.kt#L4) 限制单次展开结果长度为 1,048,576 个字符单位，最大嵌套深度为 128 | `87697565` |
| 长卡片、嵌套表格与浮动框难以组合跨页 | 嵌套卡片按栏续排，合并格按每页余高拆分，同侧和异侧多框可并排跨页，等宽行复用测量结果，过宽行内图文避让浮动 | `09bf5223`、`223fffad`、`260abd0f`、`125055ba`、`c93dcea1`、`5072da89`、`99452242` |

## 验证基线与范围

本轮按 [README](../README.md) 设置字体，使用本地 Gradle 缓存。迁移前后桌面均为 2710 项，其中 52 项移至引擎。随后增加 E04 实际分页检查，总计 2711 项。Android 新增原来只在桌面运行的 23 项浮动和表格测试，iOS 模拟器新增全部 52 项共享测试。

| 检查 | 本轮结果 |
| --- | --- |
| 桌面便携测试 | 引擎 52 项、宿主 2659 项，共 2708 通过。3 项 `ReaderFootnoteLineHeightTest` 缺少指定版本样书而跳过 |
| Android 单元测试 | 引擎 52 项、宿主 582 项全部通过。未在已连接的 MEIZU 20 上安装本次构建 |
| iOS 模拟器测试 | 引擎 55 项全部通过。无可用 iOS 真机 |
| 公共 API | `checkPublicApi` 通过 |
| 样书对照 | 320 × 480、16px，思源宋体和黑体常规及粗体。8 本样书的章节布局记录和 26 张 PNG 与 v146 拆分前逐一相同 |

E08 的 32 组实际绘制和点击检查仅在桌面运行。移动端对 39–41 字段落验证计算样式，对表格验证网格、列宽、行高、表头续页，对浮动验证占位与清除。移动端尚未比较复杂组合样章的绘制、点击及跨页结果。Windows 工作流已更新，本机未执行 Windows 打包。

CSS Grid、`@supports`、`@layer` 和 `@page` 暂列为后续扩展候选。引入前先收集实际样书和最小复现，单独评估其对现有排版及公开接口的影响。

相关资料见[版本记录](../CHANGELOG.md)、[阅读样式与布局说明](API使用指南.md)、[W3C 弹性长度分配算法](https://www.w3.org/TR/css-flexbox-1/#resolve-flexible-lengths)和 [W3C 变量展开长度限制](https://www.w3.org/TR/css-variables-1/#long-variables)。
