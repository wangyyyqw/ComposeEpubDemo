# EPUB 真机适配流程

本流程用于从真机当前阅读画面出发，低成本复现“真机显示与原书 CSS / 浏览器不同”的问题，并把每次排查的证据保存在仓外。脚本只读设备数据，不改阅读进度；修复动作另行提交。

## 前置条件

- macOS 或 Linux，`adb` 已连接一台开发机；阅读应用为可调试包（默认 `dev.composeepub.demo`，`run-as` 可读私有目录）。
- Python 3.9+（流程本身只用标准库，不依赖 Pillow）、Node.js 22+（自带 `fetch`/`WebSocket`）和本机 Chrome。
- Chrome 的 `--window-size` 在 headless 下会把布局宽度钳到 500px，不能用于小屏真机视口；流程使用 `tools/epub_adapt_browser.mjs` 通过 CDP `Emulation.setDeviceMetricsOverride` 精确设置视口。

入口：

```sh
python3 tools/epub_adapt.py --help
```

## 六步流程

### 1. 真机截图

```sh
python3 tools/epub_adapt.py capture --serial <设备序列号> --out <仓外新目录>
```

`capture` 执行 `adb exec-out screencap -p` 保存 `device.png`，同时读取应用的屏幕尺寸、密度与系统栏 insets，写入 `capture.json`。

### 2. 获取当前显示的 EPUB 与位置

`capture` 用 `adb exec-out run-as dev.composeepub.demo cat` 读取：

- `files/library/index.xml`：选 `lastReadAt` 最大且带 CFI 的书，记录书名、书 id、CFI、`pageIndex`、内容版本；可用 `--book-id` 或 `--title` 指定。
- `files/library/<书 id>/source.epub`：原样保存为 `book.epub`。
- `files/library/reader-preferences.xml`：字号、行高、段距、四边页边距、角标（页眉/页脚）与日夜/分页设置。

CFI 的 `/6/<step>!` 映射 spine：`spineIndex = step / 2 - 1`（例如 `/6/10` → 第 5 项，0 基下标 4）。`render` 再用 `META-INF/container.xml` → OPF 的 `manifest`/`spine` 定位章节 XHTML，无法解析时用 `--spine-index` 手动指定。

### 3. 浏览器渲染截图的同一位置

```sh
python3 tools/epub_adapt.py render --out <目录> --style both
```

- 解包 EPUB 到 `<out>/epub/`，按当前章节与真机 CSS 视口在 Chrome 中渲染。
- `original.png`：只加载章节与原书 CSS（外部样式表、字体、背景图按相对路径解析），作为“原书 CSS 规定样式”的基准。
- `reader.png`：在 `original` 基础上近似注入设备阅读参数（基础字号、行高、段距），用于减少阅读设置的干扰。注入规则在 `reader_style_css()`，是近似对齐，不是引擎样式算法的替代。
- 内容页 `pageIndex > 0` 时按 CFI 解析目标元素并滚动到视口顶部；`pageIndex == 0` 显示章首。
- `render.json` 记录章节、视口、DPR、锚点解析结果与缺失图片列表。

视口标定（单位 CSS px）：

- 宽度：`int(屏幕宽 / density - left - right)`，例如 1080 / 2.8125 - 10 - 10 = 364。
- 高度：`int((屏幕可用高 - 系统安全区) / density - top - bottom - 页眉 - 页脚)`。有页眉时占 22（20 + 2）；有页脚或开启设备状态时占 24（20 + 4）。`suggestedViewport` 只是不含刘海/手势附加安全区的参考值，必须以真机实际为准。
- 本机（1080×2400、450dpi → density 2.8125，页边距 10/38/10/8，页眉/页脚均显示）实测视口为 **364×683**，内容区左上角在截图中为 **(28, 319)**。

真机视口/原点通过参数传入并写入 `capture.json`：

```sh
python3 tools/epub_adapt.py capture --serial <序列号> --out <目录> \
  --viewport 364x683 --content-origin 28,319
# 或直接给物理像素裁切区：--content-rect 28,319,1024,1921
```

视口是排版与浏览器渲染用的 CSS 尺寸；内容区原点/裁切区是真机截图的物理像素坐标，两者不要混用。原点受系统栏、刘海/挖孔、页眉影响时，可临时抓一张作者背景有分界的页或按页眉/页脚位置反推，固定到 `--content-origin`。

### 4. 对比真机与浏览器截图

```sh
python3 tools/epub_adapt.py compare --out <目录> --against reader --threshold 32
```

- 按 `contentRect` 裁出真机内容区（1024×1921）；浏览器按设备 DPR 2.8125 渲染时也是 1024×1921，可直接逐像素对比。不等尺寸时真机裁片按最近邻重采样到浏览器尺寸。
- 任一 RGB 通道差超过阈值（默认 32）记为差异像素，写入 `diff.png`（灰色为一致，红色为差异）和 `compare-preview.png`（左：真机；中：浏览器；右：差异）。
- `compare.json` 记录差异像素数、占比、平均通道差、差异包围框与 64px 网格热点前 12 项。

### 5. 分析异常原因

先看 `compare-preview.png`，再用热点坐标定位：

- **背景/颜色/边框/圆角/图片缺失**：先对照 `browser/original.png` 与原书 CSS；这类差异通常与阅读器主题/字体无关，优先排查绘制与背景层叠。
- **整体字号、行距、断行不同**：先确认 `reader.png` 是否已近似设备参数；Android 与 Chrome 字体回退/光栅化不同也会产生大量差异像素。不要把字体抗锯齿差异当成排版 bug。
- **固定高度、溢出、下一页空白/缺图**：检查分页策略（如 `PreparedChapterFlow` 的定高增长判定、`PageComposer` 的余量预估与试排）；必要时在桌面写最小分页测试，打印每页 `lines`、`images`、`backgrounds`、`flowExtent`。
- **修改前后**：可以对同一设备位置前后各跑一次 `run`，比较 `compare.json` 和 `diff.png`；也可用 `original` 与 `reader` 两个基准分别归因“作者 CSS 问题”与“阅读覆盖问题”。

### 6. 修复与验证

1. 在引擎或宿主定位并最小修改；不要为通过对比改原书 CSS（`book.epub` 只读）。
2. 补最小回归：分页/背景类加到 `composeApp/src/desktopTest/...`（如 `TitlePageOverflowPaginationTest`）；改分页结果时同步升级 `ReaderSession.kt` 的 `compose-epub-layout-vNNN` 布局指纹，避免旧缓存复用旧页。
3. 定向测试 → 桌面测试 → 离线构建 Debug APK → `adb install -r` 覆盖安装（保留设备数据）。
4. 重新执行本流程（`run`），确认 `compare-preview.png` 中问题消失，并在真机上翻页/返回验证阅读位置与交互未回归。

一键串联：

```sh
python3 tools/epub_adapt.py run --serial <序列号> --out <仓外新目录> \
  --viewport 364x683 --content-origin 28,319 --style both --against reader
```

## 产物

```text
<out>/
  device.png                 真机原始截图
  index.xml                  设备书库索引副本（含当前 CFI）
  reader-preferences.xml     设备阅读偏好副本
  book.epub                  当前书原件
  capture.json               设备、书、偏好、视口与裁切区
  epub/                      解包后的章节、CSS、图片、字体（供 Chrome 读取）
  browser/original.png       原书 CSS 浏览器基准
  browser/reader.png         注入阅读参数后的浏览器近似基准
  browser/*.json             视口、DPR、CFI 锚点解析与缺图信息
  render.json                渲染所用章节、锚点与样式
  diff.png                   像素差异图
  compare-preview.png        三栏预览
  compare.json               差异统计与热点
```

## 本次样本实跑

- 真机：《魔王大人深不可测》，当前第 1 章（`epubcfi(/6/10!/4/2/2/2/2/1:0)`，spine 4 → `OEBPS/Text/section_0003.xhtml`，`pageIndex=0`）。
- 环境：1080×2400，density 2.8125；视口 364×683，内容原点 28,319。
- 流程输出到仓外 `/tmp/epub-adapt/run-1`（不提交设备文件与截图）。`reader` 基准阈值 32 下差异 406,765 / 1,967,104 像素（20.68%），热点集中在正文文字带，预览显示主要来自 Android 与 Chrome 字体回退/字重与行高近似差异，而非背景或装饰缺失；这说明流程可用于定位，但不能把原始像素差异率直接当作引擎正确率。
- 流程自身离线回归：`python3 -B -m unittest discover -s tools -p 'test_epub_adapt.py'`，8 项通过。

## 限制

- 依赖可调试包与 `run-as`；正式发布包读取私有数据需走应用导出或调试构建，本工具不处理加密/Non-debuggable 包。
- 阅读样式注入只覆盖基础字号/行高/段距；字体文件命名回退、表格/弹性/图片的复杂规则以设备为准，必要时直接用 `original` 基准或增加专用 CSS 探针。
- `suggestedViewport` 未计刘海/手势附加安全区；每台设备首次使用请用 `--viewport`、`--content-origin`/`--content-rect` 校准并固化到命令记录。
- PNG 对比仅支持 8 位非隔行 RGB/RGBA；不是视觉语义理解，仍需人工查看预览做最终归因。
- 连续滚动模式下 CFI 定位为近似；本流程主要面向分页阅读。
