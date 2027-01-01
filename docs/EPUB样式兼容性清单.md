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

基线 `a4c04707` 已包含 #61 与 #101 的专项实现和回归：`unicode-bidi:embed` 可解析，横排行内双向嵌入进入测量串且保持原文映射；非法 `text-emphasis` 简写会被忽略，前一条合法芝麻标记与颜色继续生效。当前工作区的 #82 `background-attachment: fixed` 实现支持整纸、普通块及连续滚动切片的视口定位，动态绘制路径只作用于含固定背景的滚动页；已用 7efb204c 验证根固定渐变随翻页纸面拖动及回弹，更多真书组合仍待复验。验证包括 `AuthorBackgroundLayersTest` 14 项、`ReaderScrollPaperTest` 11 项、独立消费者 `PageDataTest` 及完整 consumer `desktopTest` 通过，`checkPublicApi` 通过；MEIZU 20 / Android 16 手动导入含根固定渐变的 EPUB，连续滚动到段落 13 后，视口渐变相位保持顶部红、底部蓝。相同滚动下普通 `scroll` 背景反例已在桌面回归验证。

当前工作区另修复 #40、#93 的 `text-overflow: ellipsis`：只有内容被裁剪时才生成省略号，`overflow` 缺省或明确为 `visible` 时完整显示；横排、竖排均有回归断言。标准将 `text-overflow` 适用于 `overflow` 非 `visible` 的块容器，见 [CSS Overflow Module Level 3](https://www.w3.org/TR/css-overflow-3/#text-overflow)。`ParagraphLineEffectsTest` 8 项通过，不改公共 API。

当前工作区也修复 #32/#33 首行 `colspan` 在固定表格中的列宽分配。300px 表、首行两列合并格 `width:120px` 实得 `60/60/180`；首列显式 80px 时为 `80/60/160`，均与 Chrome 几何一致。引擎网格保留显式列宽优先，内距只计一次，合并列间距只计一次；Compose 表格与引擎网格合计 139 项回归含 1 项既有跳过，无失败或错误。无需公共 API 变化。

样例 #118 的 `width:calc(100% - 2em); margin:0 auto` 已新增字号专项：同一 280px 父宽下，18px 字号的外框为 246px、24px 字号为 234px，两个框中心均为 140px；两种字号保留相同正文与 CFI。`CssCalculationPaginationTest` 3 项、`AutoMarginLayoutTest` 29 项通过。

### #97 · 连续滚动 `position: sticky` 首期实现与边界

样例 #97 只覆盖分页静态初始位置。连续滚动另用可控的字体加载延迟复现增量排版，检查吸顶及链接命中。

首期已接入横排、普通正文直属块、明确 `top` 且没有其他 inset 的单页 sticky。伪元素、浮动、竖排、变换/裁剪/合成祖先和跨物理页 sticky 元素不进入该路径。从 835456fc 起，连续滚动在章节未完成时用已发布切片的累计高度限制吸顶位置，完成后改用整章高度。引擎提供 sticky 绘制组与原组抑制，滚动视口叠层、搜索矩形平移和点击坐标逆平移使用同一组几何。分页模式仍保留静态初始位置。

目前新增的合成回归覆盖 sticky 初始流几何不变、明确 top 单轴资格、吸顶像素、高密度裁剪、原文坐标逆变换与链接目标解析，以及父级底边夹限公式。冻结 #97 已完成静态重放，增量排版结束前后的标题位置和链接源坐标已通过合成测试。仍需补充真机连续滚动采集，并检查搜索高亮只绘制一次、嵌套滚动容器及跨切片元素；这些证据完成前，不将 #97 记作完整兼容。

### 全量复验与交互补测

引擎 b88de438 对应的仓外目录为 `EPUB-css-b88de438`。115 个样例与冻结版本逐字节一致，去重后有 736 条声明。含 #115 三种额外宽度共 118 组，`report/report.html` 两轮布局和 PNG 一致，`runtime.json` 记录规则命中。加入 #54 隐藏段落续行和 #34 多栏几何检查后，`evidence-final/report.html` 记录指定行为通过 94 组、部分验证 24 组。重复采集只检查稳定性，不能据此推断浏览器像素等价。

`hits.json` 覆盖 115 章 123 页，其中 122 页有可抽样文本。分页和滚动各命中 380 点，各有 8 点因裁剪或缺少内部点无法取样，已命中点未发现 CFI 不一致。样例无声明链接，链接交互另用合成回归。835456fc 和 7efb204c 对应桌面专项 248 项通过，Android 单测、iOS 两个目标编译及公共 API 检查通过。

### 按轴裁剪和实绘复验

引擎 `f5c851de` 从级联到分页和绘制分别保留横纵裁剪方向。按 [CSS Overflow 3](https://www.w3.org/TR/css-overflow-3/#overflow-properties) 处理单轴 clip 与 visible 组合。横排省略号依赖横向裁剪，竖排依赖纵向裁剪。hidden、auto 和 scroll 在静态纸面仍按双轴裁剪，不提供盒内独立滚动。阅读模式允许纵向可见的普通文字盒增高。桌面专项 310 项、Android 单测 595 项、iOS 两个目标编译和公共 API 检查通过。

仓外 `axis` 为修复后采集，`report-axis/differences.json` 与 b88de438 比较的 118 组布局和页面图全部一致。原 #73 只对比 hidden 和 visible，另用 OverflowYPaintTest 验证单轴 clip 及混合双值。对应 `runtime-axis.json` 和 `evidence-filter/report.html` 按工具 70a1517f 验证，97 组指定行为通过、21 组部分验证。新增证据包括 #34 栏间线 4094 个像素、#73 两组第三行墨迹 0 和 97、#37 五组背景色与模糊边缘。滤镜期望取自 [Filter Effects 1](https://www.w3.org/TR/filter-effects-1/#sepiaEquivalent)。工具单测 71 项通过。

#39 的无裁边双模式对照在 `32c1a88c` 独立验证。冻结截图仍使用阅读覆盖和裁边，未将该样例改为整组通过。

#96 的 `79111285` 合成对照覆盖 inset、circle、ellipse、polygon 四种路径。在禁用裁剪时能命中链接的同一位置，启用裁剪后应为纸色且不能命中，裁内文字墨迹仍可命中正确链接。裁剪和纵向溢出专项 15 项通过。原始 #96 文本透明且没有链接，仍保留部分验证。

### 背板滤镜、浮动和层叠复验

`c37e21ec` 修正背板只采样整页背景的问题。参考 [Filter Effects 2 工作草案](https://drafts.csswg.org/filter-effects-2/#BackdropRoot)，沿父组逆变换，重放当前组之前的绘制步骤。父级透明度、滤镜、背板滤镜和裁剪路径会限制向上取样。旧实现在两个蓝色兄弟块对照中都错误地反转了红色页背。修复后返回黄色，卡片自身前景和更高层内容保持原色。为避免递归放大，重放较早的背板组时只重绘其普通内容和常规滤镜，不重复采样它的背板。多个滤镜区域相互重叠时仍可能有差异，重放成本也随前序绘制步骤增加，尚缺真机耗时数据。

在同一仓外目录复验 `backdrop`。与 `axis` 比较，`report-backdrop/differences.json` 的布局和页面 PNG 共 118 组均一致，`runtime-backdrop.json` 记录 118 组命中。按 `3af612b8` 核验的 `evidence-backdrop/report.html` 有 100 组指定行为通过、18 组部分验证，无失败。新增 #14 左右浮动、恢复与溢出裁边，#79 前缀与标准写法的位移、颜色及旋转原点，#83 卡片外底纹、模糊去色、怀旧提亮与前景颜色检查。桌面专项 466 项、Android 单测 595 项、CSS 工具 76 项、iOS 双目标编译和公共 API 检查通过，保留原 ABI 基线。

#27 和 #29 另用 `dd5f4453` 的非对称图案与纵向渐变检查背景锚点、缩放和平铺。#68 另用 `062b0c12` 检查逆转层级、禁用指针事件时的前景像素与链接目标。这些对照不替换冻结输入。部分验证清单为 #13、15、20、27、29、32、33、36、39、56、60、68、71、81、82、89、95、96。

### 字偶距与阴影复验

仓外目录 `EPUB-css-b88de438` 下的 `typography` 与上一轮 `backdrop` 比较，`report-typography/differences.json` 中 118 组布局和 PNG 均一致。`runtime-typography.json` 导出 118 组命中，`evidence-typography/report.html` 记录 103 组指定行为已验证、15 组部分验证。该比较只说明 Compose 两轮输出稳定。

`1239ceb4` 核对 #89、95 的字偶距开关和首尾字形中心，#89 的 AVATAR 默认间距 86.37 CSS 像素，关闭后 95.31。palt 只验证特性传递。`7c08e979` 核对 #13 阴影位置、透明度及衰减，不推断精确模糊核。另以 `b52895cf` 验证长词列宽，以 `5665c44e` 验证变换后链接实绘和点击。两项独立测试不替代冻结样例。桌面专项 65 项和样式工具 81 项通过。

部分验证仍有 #15、20、27、29、32、33、36、39、56、60、68、71、81、82、96。

### 独立列宽与行高复验

`71aeedcf` 用 `tools/css_compatibility_controls.py` 读取同一冻结套件与字体生成仓外 `table-controls`，再向上一轮证据命令增加 `--controls`，沿用 `typography`、`runtime-typography.json`。对照书按原始输入重新派生并逐字节比较，同时核对采集环境、源码摘要、字体与视口。报告在 `EPUB-css-b88de438/evidence-controls/report.html`。118 组中 106 组指定行为已验证，12 组部分验证。无独立对照的历史采集不升级判定。

- #32 每格按同字号和字重独立单行测量，三列预期与实测约 133.58、90.84、133.58 CSS 像素。只适用于该跨格标题无需额外撑宽的样例。
- #33 固定表第二行首格改为 90% 后四格边界不变。自动表两列为 143.2、214.8 CSS 像素，足以容纳独立单行测量结果。
- #39 正文前后增加守卫段消除首尾裁边，按原文区间逐行核对字号与行高。阅读首尾实测 27 和 30.6，作者 28px 与 150% 实测 28 和 25.5。normal 核对未指定行高及行盒为正，未跨平台固定自然行高。
- `f876174a` 核对 #96 四种裁剪轮廓内外 4290 个采样点，绕开抗锯齿边缘。命中仍由独立链接用例覆盖，原样例保留部分验证。桌面专项 80 项、样式工具 88 项通过。

部分验证剩余 #15、20、27、29、36、56、60、68、71、81、82、96。

### 背景混合与段尾断词修复

`b2dbf6f8` 修复非普通混合模式只作用于背景底色的问题。多层背景先叠加，再整体与背板混合。同色渐变及半透明渐变叠底的像素对照通过。该修复只覆盖背景，未扩展为整个元素子树混合。`77dcdbb1` 保留段尾软连字符的原文和 UTF-16 末边界，避免多余短横，三种断词模式和跨 DOM 回环通过。

仓外 `~/Documents/EPUB-css-b88de438` 的 `mix-shy` 与 `typography` 对比，`report-mix-shy` 的 118 组布局与 PNG 均一致。重新生成 `controls-mix-shy` 和 `runtime-mix-shy.json`，`evidence-mix-shy` 的 106 组指定行为已验证、12 组部分验证。冻结 #20 不含段尾软连字符，#71 白底红块无法区分普通填色与乘色，两例仍为部分验证。

### 第 36 号变换与触点复验

以 `340014b0` 的引擎、`5988d09b` 的验证工具复采，仓外同一目录的 `transform36`、`controls-transform36`、`runtime-transform36.json`、`hit36-grouped.json` 对应 `report-transform36` 和 `evidence-transform36`。与 `mix-shy` 比较，118 组布局与页面图一致。107 组指定行为已验证，余下 #15、20、27、29、56、60、68、71、81、82、96 部分验证。桌面变换与命中专项 43 项、样式工具 91 项通过。

#36 的 15 条断言验证正常流、平移、左上原点缩放、旋转、组合变换与双模式原文命中。组合前缀可见墨迹交并比按作者顺序为 0.895，倒序为 0.130。分页和滚动各有 11 个直接命中、1 个被裁切首字、1 个被后绘制的旋转段覆盖的点。通用探针保留覆盖点的不同来源记录，专项按逆旋转坐标和前景原文偏移 4 另行校验。使用 `css_hit_probe.py --case 36` 采集原书后，用 `css_compatibility_evidence.py --hits` 传入报告。缺报告时该项仍部分验证。范围限冻结输入可见区域和桌面排版命中，未验证 Android 实际手势。

### 第 96 号裁剪内外命中复验

`22e6a2c1` 在裁剪前字框中按横纵 10%、50%、90% 取点，分页、滚动各覆盖 25 个字形。每模式 225 点，排除距形状边缘过近的 5 点，余下 150 个裁内点均命中预期原文偏移和 CFI，70 个裁外点均无命中。圆角内缩、圆、椭圆、多边形分别核对 42、53、62、63 点。仅覆盖原样例透明文字的直接命中，不扩展为链接验证。使用 `css_hit_probe.py --case 36 --case 96` 采集，两例的命中报告与页面采集须使用同一版引擎、采集代码、字体及正文视口。

仓外同一目录的 `clip96fresh`、`controls-clip96fresh`、`runtime-clip96fresh.json`、`hit36-96-final.json` 对应 `report-clip96fresh` 和 `evidence-clip96fresh`。与 `transform36` 比较 118 组布局与 PNG 一致。#96 共 17 条独立断言通过，桌面专项 75 项、样式工具 94 项通过。指定行为已验证 108 组，部分验证剩余 #15、20、27、29、56、60、68、71、81、82。

### 叠放命中、背景与出血复验

`579f8583` 保留 #68 原书空色块的红蓝叠放检查。独立链接对照由 `css_hit_probe.py --case 36 --case 68 --case 96` 同轮采集，核对唯一成功的 JUnit 方法与测试源码 SHA-256。正反层级及前景禁用指针事件共四种组合，点击白色字形像素均命中预期链接。原书没有可点链接。

`d5b1b85b` 通过 `css_compatibility_controls.py` 从冻结书派生对照。#27 用非对称四色图辨别定位、横向平铺、cover 裁剪和 contain 留白。#29 把后层渐变改成纵向，验证 40px 周期及前层遮盖。#60 仅给纯文本加背景时页首不再回收段距和行距，故另比较两份同底色、仅切换出血的对照书。文字、来源和行框一致，指定侧背景延伸至纸边，另一侧与普通段落的页边保持纸色。#82 的根背景四个远端采样点与源图 RGB 一致，纯色无法证明固定定位随滚动的行为。

仓外 `~/Documents/EPUB-css-b88de438` 中 `report-trim97` 对比 `clip96fresh` 和 `trim97`，118 组布局和图片均一致。以 `trim97`、`runtime-trim97.json`、`hit-stack98.json` 及 `controls-bg100` 生成 `evidence-bg100`，指定行为 112 组已验证，#15、20、56、71、81、82 共 6 组部分验证。样式工具单测 100 项通过。上述结论限指定行为和独立对照。

### 第 82 号固定背景机制复验

`69abb941` 使用 `css_hit_probe.py --case 36 --case 68 --case 82 --case 96`，保留原书边框与根背景像素检查，增加原书 body 选择器命中及 BackgroundImage、BackgroundAttachment、BackgroundRepeat、BackgroundSize 声明检查。独立渐变对照滚动 40px 后，整纸和普通块在相同屏幕位置的 fixed 采样颜色不变，scroll 采样颜色改变。此为独立机制验证，原书 1×1 纯色图本身仍不能区分位置。采集使用 `hit-fixed101.json` 及上节 `trim97`、`runtime-trim97.json` 和 `controls-bg100`，结果在 `evidence-fixed101`。样式工具 102 项通过。118 组中 113 组指定行为已验证，部分验证为 #15、20、56、71、81。

### 英文断词、中西文间距、断行与混色复验

`f3b91bfa` 在横排正文的常规和宽松模式中，根据中日文语言声明或无声明时相邻的汉字和假名，为 U+301C、U+30A0 开放断点，严格模式沿用平台禁则。对应 [CSS Text 3 §5.3](https://www.w3.org/TR/css-text-3/#line-break-property)。实测 42px 段宽下，修复前「甲乙〜丁」两种模式均为「甲 / 乙〜 / 丁」，修复后常规模式为「甲乙 / 〜丁」。该修复范围为普通横排文字，不涵盖竖排、双向控制符或含图与行内盒段落。桌面专项 936 项通过，3 项缺指定脚注样书。Android 单测 595 项通过，双 iOS 编译及公开接口检查通过。

`c33532b7` 配合上述修复验证三组派生书。#20 在 68px 宽度下核对 hyphenation 的词典断点 2、6，自动及手动断词尾部横线、逐行 UTF-16 与 CFI，以及段末软连字符不增加行宽。#56 核对四处中西文边界各增加 1/8 em、相邻闭标点压缩半字、行首孤立开标点不压缩，并与保留全宽的对照比较。#71 在同宽段落比较断点并检查纯红前景叠加 #c08040 底色，普通填色为 #ff0000，multiply 为 #c00000。

仓外 `~/Documents/EPUB-css-b88de438` 中 `cjk106` 采集于提交前，生产指纹以采集 JSON 为准。与 `trim97` 比较，`report-cjk106` 的 118 组布局和图片均一致。使用 `controls-cjk106`、`hit-cjk106.json` 和 `runtime-cjk106.json` 生成 `evidence-cjk106`，116 组指定行为已验证，#15 和 #81 部分验证。样式工具 105 项通过。

### 第 15、81 号字形与字宽复验

`e8b1a832` 核对冻结原书 smcp、c2sc、合字关闭、行内 normal 重置、字号及 condensed 计算值。冻结的四个思源字体没有 smcp、c2sc 替换及可变宽度轴，故另经正式排版和绘制路径，用本机只读 SFNS.ttf（SHA-256 `44890958f3e0b997028121ed7c7a789f3f5cce227c7a93ce8f86ec0db26da571`）做七页像素对照。小型大写改变小写字形且保留大写；同词小写转小型大写与大写转全小型大写的墨迹一致，行内 normal 恢复原墨迹。condensed 行框和实际墨迹均变窄。未提交字体。此处仅核验拉丁字母，不作为架构第 29 项多文字回退验收。

在上节的 `cjk106`、`controls-cjk106` 与 `runtime-cjk106.json` 基础上，用 `css_hit_probe.py --case 15 --case 36 --case 68 --case 81 --case 82 --case 96 --font-variant-control` 采集 `hit-caps107.json`。新报告 `evidence-caps107` 共 118 组指定行为已验证。样式工具 106 项通过。复验可用 `COMPOSE_EPUB_STRETCH_FONT` 指定相同摘要的字体，未启用对照时保留部分验证，启用后缺失字体或测试跳过时不发布成功报告。结论只覆盖快照预设下的指定行为及列出的独立对照，未验证的通用检查、其他视口、真机与浏览器一致性仍分别计量。

`c6d70b49` 定位前缀复用后重跑。仓外 `~/Documents/EPUB-css-b88de438/report-cfi108/differences.json` 与 `cjk106` 对照，布局和 PNG 应跑 118 组、实比 118 组、一致 118 组、阻断 0 组。重采 `runtime-cfi108.json`、`controls-cfi108` 和含字体对照的六例 `hit-cfi108.json`，`evidence-cfi108/report.html` 确认全部 118 组指定行为通过。

`158cbc88` 更改空和单项 DOM 集合、属性实体回退与字号注解后重跑。对照 `cfi108` 的 `report-dom109/differences.json` 应跑与实比均 118 组，全部布局与 PNG 一致。重新生成 `controls-dom109`、`runtime-dom109.json`、含字体对照的 `hit-dom109.json`，`evidence-dom109/report.html` 指定行为通过 118 组。

`35641038` 在中日韩文字两端对齐时按作者跨度边界复用有效字距和字体特性。每个间隙仍单独生成跨度，新增嵌套字距、补充平面汉字和 kern 恢复回归。与 dom109 对照，report-gap48/differences.json 的 118 组布局和页面 PNG 全部一致，无阻断。重采运行时、对照组与六例命中，evidence-gap48/evidence.json 确认 118 组指定行为通过。

`423668ce` 增加整书运行时检查。使用 `python3 tools/css_runtime.py --book "$BOOK" --all-chapters --width 320 --width 400 --max-jobs 128 --out "$OUT"`，BOOK 为本地 EPUB，OUT 指向仓外尚不存在的 JSON。可重复传 --book，不能同时传 --chapter。引擎先打开去重后的路径清点可读章节，作业数超过上限会报告总数并停止。打开失败的书仍以首章任务记录失败。样例、显式选章用法不变。~/Documents/EPUB-runtime-b68d78ab/three.json 记录混排 2 章、脚注 5 章、长正文 5 章，两档宽度共 24 项全部采集，规则记录命中 70 项、未命中 98 项。mixed-bad.json 中两章成功、一项失败且返回非零。报告未写入本机路径，仅说明规则匹配，不证明分页或可见像素。

### 早期五例复验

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
