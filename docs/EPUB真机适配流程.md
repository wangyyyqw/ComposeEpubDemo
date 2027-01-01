# EPUB 真机适配流程

用 EpubFlux 示例阅读器复现 EPUB 排版与渲染问题。脚本截取真机当前页面，读取对应的 EPUB，在浏览器渲染同一位置并标出差异，便于定位问题和验证修复。采集结果保存在仓外，脚本不会修改阅读进度。

## 前置条件

- 在 macOS 或 Linux 上用 `adb` 连接一台开发机。将可调试的示例阅读器（默认包名 `dev.epubflux`）置于前台，确保 `run-as` 可读其私有目录。`capture` 会校验前台包名，避免截取其他应用的画面。
- Python 3.9+（流程本身只用标准库，不依赖 Pillow）、Node.js 22+（自带 `fetch`/`WebSocket`）和本机 Chrome。
- Chrome 的 `--window-size` 在 headless 下会把布局宽度钳到 500px；流程使用 `tools/epub_adapt_browser.mjs` 通过 CDP `Emulation.setDeviceMetricsOverride` 精确设置视口。
- 可选：桌面引擎探针需要本机 Gradle 与离线字体目录（`--fonts-dir` 或 `EPUB_READER_FONTS_DIR`）。

入口：

```sh
python3 tools/epub_adapt.py --help
```

## 最快路径（一键）

```sh
python3 tools/epub_adapt.py run --serial <设备序列号> --out <仓外新目录> \
  --viewport 364x683 --content-origin 28,319 \
  --style both --engine --fonts-dir <离线字体目录>
```

完成后直接看 `<out>/report.md` 与 `<out>/compare-preview.png`、`<out>/hotspots/`。本机（1080×2400、density 2.8125）热缓存实测：capture 约 3.6s（冷启动拉 20MB EPUB 约 10s，之后走缓存）、render 约 1.7s、compare 约 4.6s、引擎探针约 5s，全流程约 14s；不带 `--engine` 约 9s。首次使用或换设备时用 `--viewport`、`--content-origin`/`--content-rect` 校准一次。

## 六步流程

### 1. 真机截图

```sh
python3 tools/epub_adapt.py capture --serial <设备序列号> --out <仓外新目录> \
  --viewport 364x683 --content-origin 28,319
```

`capture` 先读取前台包名：不是 `dev.epubflux` 时直接失败并提示切回目标阅读器，防止“截到别的应用 + 读取我们的书库”造成错配。随后执行 `adb exec-out screencap -p` 保存 `device.png`，读取屏幕尺寸、密度与系统栏 insets，写入 `capture.json`（含 `foregroundPackage`、纸面 CSS 尺寸与纸面边界）。

视口标定（单位 CSS px）：

- 宽度：`int(屏幕宽 / density - left - right)`，例如 1080 / 2.8125 - 10 - 10 = 364。
- 高度：`int((屏幕可用高 - 系统安全区) / density - top - bottom - 页眉 - 页脚)`。有页眉时占 22（20 + 2）；有页脚或开启设备状态时占 24（20 + 4）。`suggestedViewport` 不含刘海/手势附加安全区，只是参考值，必须以真机实际为准。
- 本机实测视口为 **364×683**，内容区左上角在截图中为 **(28, 319)**，对应物理裁切区 1024×1921。首次换设备/方向时用作者背景有分界的页或页眉/页脚位置反推，再通过参数固定。

### 2. 获取当前显示的 EPUB 与位置

`capture` 用 `adb exec-out run-as dev.epubflux cat` 读取：

- `files/EpubFlux/library/index.xml`：选 `lastReadAt` 最大且带 CFI 的书，记录书名、书 id、CFI、`pageIndex`、内容版本；可用 `--book-id` 或 `--title` 指定。
- `files/EpubFlux/library/<书 id>/source.epub`：保存为 `book.epub`。按远端 `stat -c '%s %y'` 指纹缓存在 `~/.cache/epub-adapt/books`（可用 `EPUB_ADAPT_CACHE` 覆盖）；同一本书重复跑不再经 adb 传大文件。`capture.json` 的 `bookCacheHit` 记录是否命中。
- `files/EpubFlux/library/reader-preferences.xml`：字号、行高、段距、四边页边距、角标（页眉/页脚）与日夜/分页设置。

CFI 的 `/6/<step>!` 映射 spine：`spineIndex = step / 2 - 1`（例如 `/6/10` → 第 5 项，0 基下标 4）。`render` 再用 `META-INF/container.xml` → OPF 的 `manifest`/`spine` 定位章节 XHTML，无法解析时用 `--spine-index` 手动指定。

### 3. 浏览器渲染截图的同一位置

```sh
python3 tools/epub_adapt.py render --out <目录> --style both --fonts-dir <离线字体目录>
```

- 解包 EPUB 到 `<out>/epub/`，按当前章节与真机 CSS 视口在 Chrome 中渲染；`original` 与 `reader` 并行执行。
- `original.png`：只加载章节与原书 CSS（外部样式表、字体、背景图按相对路径解析），作为“原书 CSS 规定样式”的基准。
- `reader.png`：对齐设备阅读偏好的近似基准。浏览器助手按引擎规则处理阅读缩放 `readerScale = 阅读字号 / 16`：
  - 作者样式里的固定 px `font-size`、`line-height`、缩进、字距、词距、`vertical-align`、行列间距、`margin`/`padding`、`border-spacing` 按比例改写（`em/rem/%` 保留相对语义）；
  - 同时固定 px 宽高的块级版面框（排除行内块与图片等替换元素）只同比缩放**高度**，宽度保持原值，使 `height:280px + margin:-225px` 这类遮挡构图保持比例；
  - 给有可见文字的段落加 `__epub_adapt_para` 标记，仅对这些段落注入阅读段距；给非居中正文加 `__epub_adapt_prose` 标记，仅对普通正文注入阅读行高（标题/居中版面保留作者行高）。
  - 这是引擎规则的近似复刻；样式真源仍是原书 CSS，必要时用 `original` 对照。
  - 浏览器不识别多看 `DK-*` 字体别名：`--fonts-dir` 下存在 `MoyuSerif-Regular/Bold.otf` 时，`DK-SONGTI/DK-SERIF/DK-FANGSONG/DK-XIAOBIAOSONG` 直接映射到应用内置宋体（`builtin_song`），否则回退本机 Songti；黑体/楷体等回退平台字体。没有它时 Chrome 会把 `DK-SONGTI` 落到 `sans-serif`，断行会明显偏离真机。
- `browser/<style>.json` 同时输出诊断：`bodyBackground`、关键元素矩形与计算样式 `elements`（含 `fontFamily`）、命中当前页的作者规则 `matchedCss`、`cssFiles`、`fixedBoxes`、`inlineOverlaps`（后一行行内背景/底边与上一行文字矩形重叠）、`visibleLines`（当前视口逐行文本与 top/left/right）、`fontStatus/fontChecks`、`failedImages`、视口与 CFI 锚点信息。
- 内容页 `pageIndex > 0` 时按 CFI 定位并滚动：偶数 step 取元素子节点；奇数 step 表示“元素后、下一元素前的文本槽”，`:offset` 是该槽内字符偏移（含前面文本累计，与引擎 `ChapterCfiIndex` 一致）。助手滚动到 offset 所在视觉行的上沿，而不是段落顶部；`pageIndex == 0` 显示章首。

### 4. 对比真机与浏览器截图

```sh
python3 tools/epub_adapt.py compare --out <目录>
```

- 按 `contentRect` 裁出真机内容区；浏览器按设备 DPR 2.8125 渲染时同为 1024×1921，直接逐像素对比（不等尺寸时最近邻重采样到浏览器尺寸）。
- 默认 `--against auto`：同时计算 `original`/`reader` 的差异率，自动选择更低者作为主基准（`compare.json.byStyle` 保留两种结果）。也可显式指定 `--against original|reader`。
- 任一 RGB 通道差超过阈值（默认 32）记为差异像素；输出 `diff.png`、`device-content.png`、三栏 `compare-preview.png`、`compare.json`（差异占比、平均通道差、64px 网格热点）与 `hotspots/hot-01..04.png`（热点 ±24px、2× 放大的“真机 | 浏览器 | 差异”三栏裁剪）。

### 5. 分析异常原因

```sh
python3 tools/epub_adapt.py report --out <目录>
```

`report.md` 自动汇总：书/章节/CFI/阅读偏好、两种基准差异表、热点裁剪图、关键 DOM 表、命中 CSS（`relevant-css.txt`）与自动诊断线索：

- **整页背景口径**：body 背景图 `cover` 且纸面 ≠ 内容视口时，给出图片尺寸与两种 `cover` 缩放比例。真机按整纸 384×853 绘制、浏览器按内容视口 364×683 绘制，裁切差异可能只是基准口径（不是缺陷）；仅在面板/文字也异常时继续排查。
- **行内层叠**：若 Chrome 检测到后一行行内背景/底边与上一行文字重叠，列出文本与重叠尺寸。若真机该行文字反而浮在背景上，检查引擎行内背景是否错误排在全部文字之前（正确顺序：上一行文字 → 行内背景 → 本行文字）。
- **固定 px 版面框**：列出阅读缩放后宽度/高度仍为固定 px 的块，提示核对框高与负边距比例。
- **缺失图片**：列出 `failedImages`。
- **引擎探针**（`--engine`）：在 `<out>/engine.json` 输出当前章的真实分页几何（行框、背景、边框、`paintSteps` 绘制顺序）。探针读取图片尺寸元数据（`imageMetadataFor`），与真机同样按当前视口与纸面边界分页；报告自动检查行内背景/底边是否满足“上一行文字 → 行内背景 → 本行文字”，并用 `visibleLines` 与引擎同页 `lines` 逐行比较文本：不一致时提示“浏览器/引擎行文本差异”，多为字体回退或 Chrome 不支持 `text-justify:inter-ideograph` 标点压缩导致的断行差，优先排查结构样式。探针需要 `--fonts-dir` 或 `EPUB_READER_FONTS_DIR`。

其他判断顺序：先看热点裁剪；背景/颜色/边框/圆角/缺图优先对照 `original` 与原书 CSS；字号/断行先确认 `reader` 缩放近似；固定高度/溢出/下一页空白/缺图则查分页策略并写最小分页测试打印每页行/图/背景/流高。

### 6. 修复与验证

1. 在引擎或宿主定位并最小修改；不要改原书 CSS（`book.epub` 只读）。
2. 补最小回归：分页/背景类加到 `composeApp/src/desktopTest/...`（如 `TitlePageOverflowPaginationTest`）；改分页结果时同步升级 `ReaderSession.kt` 的 `compose-epub-layout-vNNN` 布局指纹，避免旧缓存复用旧页。
3. 定向测试 → 桌面测试 → 离线构建 Debug APK → `adb install -r` 覆盖安装（保留设备数据）→ 打开目标书页。
4. 重新执行 `run`（建议带 `--engine`），确认 `report.md` 中问题线索/热点消失、`compare-preview.png` 一致，并在真机翻页/返回验证未回归。

## 产物

```text
<out>/
  device.png                 真机原始截图
  index.xml / reader-preferences.xml / book.epub
  capture.json               设备、书、偏好、视口、裁切区、前台包名、缓存命中
  epub/                      解包后的章节、CSS、图片、字体（供 Chrome 读取）
  browser/original.png       原书 CSS 浏览器基准
  browser/reader.png         阅读缩放后的近似基准
  browser/*.json             视口/锚点、DOM 矩形、命中 CSS、行内重叠、固定框
  render.json                渲染所用章节、锚点、readerScale
  device-content.png         真机内容区裁片（与浏览器同尺寸）
  diff.png                   像素差异图
  compare-preview.png        三栏预览（真机 | 浏览器 | 差异）
  hotspots/hot-01..04.png    热点放大裁剪
  compare.json               差异统计、byStyle、热点
  engine.json                可选：引擎探针几何与绘制顺序
  relevant-css.txt           命中当前页的作者 CSS 规则
  report.md                  自动归因报告（先看这个）
```

## 已用样本验证

- 《十角馆事件》书名页：`readerScale=1.25` 时固定框 80×280 缩放为 80×350（rect 高 352 含边框），浏览器框顶 74.53 CSS 与真机 74.67 对齐，差异约 2.2%；框线/负边距比例问题在报告中以“固定 px 版面框”提示。
- 《穿进赛博游戏后干掉BOSS成功上位》卷首：浏览器自动检测“无光之海”红底与上一行“第一卷”重叠 82.8×15.5px；引擎探针自动核对行内背景绘制顺序（上一行文字 → 行内背景 → 本行文字）。
- 《银河帝国18册合集》目录页：`original` 65.29% vs `reader` 28.21%，自动采用 `reader`；报告将整页背景 cover 口径列为首要线索，避免把 65% 误当排版缺陷。
- 《格列佛游记》第 2 页：CFI 带 `:44` 字符偏移时浏览器曾错误滚到段首；修复后 `visibleLines` 与 `engine.json` 逐行对照。又通过探针发现引擎把 `notef6..9` 定义项里带 `title` 摘录的 `<a href="#noteN">` 回链误判为 Footnote，导致正文段落被当脚注定义隐藏；修复后引擎页数由 13 恢复为 21，真机显示“从莱顿回来后不久…”整段，`--fonts-dir` 使 reader 与真机使用同一 MoyuSerif。
- 离线回归：`python3 -B -m unittest discover -s tools -p 'test_epub_adapt.py'`，10 项通过。

## 限制

- 依赖可调试包与 `run-as`；正式发布包需走应用导出或调试构建，本工具不处理加密/Non-debuggable 包。
- `capture` 只校验前台包名，不自动关闭应用内弹窗/设置面板；截图前请确保真机处于纯阅读页。
- 阅读样式改写覆盖基础 px 缩放、固定块高度、正文行高/段距；复杂选择器、`calc()` 内的绝对长度、表格内联背景等仍以 `original` 或真机为准。`reader` 仅辅助对齐，不是引擎排版算法的替代。Chrome 不支持 `text-justify:inter-ideograph` 的中文标点压缩，即使使用 MoyuSerif，浏览器每行也可能比真机少 1–2 字并引起累计换行差；报告中的“浏览器/引擎行文本差异”即用于标记这类基准限制，不要据此改引擎。
- `suggestedViewport` 未计刘海/手势附加安全区；每台设备首次使用请用 `--viewport`、`--content-origin`/`--content-rect` 校准并记录。
- 引擎探针只输出未分组（无 paintGroup）的绘制步骤；有变换/合成组的页面顺序检查可能不完整。PNG 对比仅支持 8 位非隔行 RGB/RGBA，不是语义视觉理解，最终归因仍需结合预览与 DOM/CSS。
- 连续滚动模式下 CFI 定位为近似；本流程主要面向分页阅读。整页背景按整纸 cover 是既有策略，与浏览器内容视口 cover 的差异默认视为基准口径。
