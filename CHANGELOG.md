# Compose EPUB 版本记录

## 未发布

- 修复图片拉伸、相对定位、行内盒和采样解码丢失 `object-position` 的问题。普通单图尊重作者的缩放与定位，采样依据裁剪前的实际位图宽度。布局指纹更新至 v38。

- 新增 `EpubPageData.galleryPages` 和 `EpubGalleryPage`。宿主可在绘制前取得多看图集当前帧的文字、图片及其他排版结果，映射到页面或滚动切片，并读取图集在绘制组内的顺序。

- 多看图集和媒体按 CSS 空白识别完整类名，减少普通段落的正则和分词开销。布局指纹更新到 v37，旧页码提示和章节分页索引失效，原文 CFI 仍可用于恢复。

- 修复多看图集同时含正文图和装饰背景时，宿主通过 `EpubGalleryFrame.imageResourcePath` 取得背景图的问题。纯背景帧仍可预览。

- 修复 `background-clip: text` 丢失半透明文字下方底色或渐变的问题。支持 `-webkit-text-fill-color` 叠色，子元素改色时保留原始字形背景。

- 修复非正方形背景、标准及多看横排渐变字的对角方向。历史类型 `CssLinearGradient` 保留构造、复制和解构调用。该类型改为普通类，依赖 Kotlin 数据类反射或主构造器的宿主需迁移。

- 修复重复线性和径向渐变的起点错位，保留负色标与超出范围的色标。标准和多看横排渐变字同步修正。平铺背景在同一层内复用画刷。

- 新增 `EpubPagePaint.withImageRenderer`。宿主可在原图层替换或隐藏正文图片、整页图及多看图集当前帧中的图片，也可只为缺图绘制占位，保留其他图片的默认绘制。

- 修复行内渐变字在加粗、改色、相邻同样式元素以及换行处的色带错位。横排支持默认跨行连续填色和 `box-decoration-break: clone` 逐行填色。减少收集正文时的逐字样式比较和临时分配。

- 修复桌面 `monospace` 与多看 `DK-CODE` 误用比例字体的问题。分页布局指纹更新到 v36，旧页码提示和章节分页索引失效，原文 CFI 仍可用于恢复阅读位置。

- 横排文字支持多看线性渐变填色，以及单层纯色或线性渐变的 `background-clip: text`。支持 `-webkit-text-fill-color`。墨水屏模式按文字所在位置的底色切换为黑白文字。

- 支持 `color(srgb …)`、`color(srgb-linear …)` 和现代颜色函数中的 `none`。修复渐变、投影和多看填色丢失首色的问题。省略颜色或使用 `currentColor` 的投影跟随元素文字颜色。减少解析十六进制色值、渐变和投影时的临时分配。

- 新增 `EpubPageData.boundsForRange` 两个重载。宿主在提交翻页前可按章内偏移或 CFI 范围为目标页取框。纯引擎示例支持输出两页带高亮的翻页过程。

- 支持 HTML 的 `pointer-events: auto | none`。重叠的文字、图片、行内盒和多看图集按绘制层级命中，禁用点击的内容仍可按原文范围高亮。

- 优化选区、搜索高亮和点击取框。按 CFI 取框时跳过范围外的原文片段，减少字簇切分和临时对象。

- 分页与滚动的点击、链接和范围高亮跟随书内二维变换及组裁剪。原始行框、图片框和 CFI 仍按排版与原文提供。

- 翻页绘制复用页面的文字裁剪范围和变换矩阵，同一次配色复用相同字色和底色的对比度结果。修复多看图集可见帧丢失波浪线和自定义下划线的问题。

- 新增 `EpubPagePaint.withDecorations`，在整页绘制时按需替换背景、边框或轮廓，保留作者的分组和变换。重复背景沿用 CSS 指定的定位方向。

- 宿主可用 `EpubBackground.draw`、`EpubBorder.draw` 和 `EpubBackground.drawOutline` 独立绘制盒子装饰。修复背景平铺及负偏移渐变在定位区外被过早裁剪的问题。

- 阅读方式精简为左右覆盖和连续滚动。旧设置保留原阅读布局，其他分页效果统一迁移至左右覆盖。墨水屏模式保留高对比配色。
- 覆盖翻页复用相邻纸面，按松手速度和剩余距离收尾。邻章优先按阅读方向预排。
- 本次翻页接口变更需要宿主重新编译。移除旧模式枚举、模式参数和仿真触点参数，改用 `rememberEpubPageTurn(state)`、`startDrag()` 和 `dragBy(delta)`。连续滚动由 `EpubReaderOptions(continuousScroll = true)` 开启。

## 0.1.0 · 2026-12-13

首个独立分发版本，提供 Android、桌面 JVM、iOS arm64 和 iOS 模拟器 arm64 的 Kotlin Multiplatform 产物及源码。

- `epub-engine` 支持 EPUB 解析、元数据、CSS 排版、字体图片、分页与滚动、自绘、目录与搜索、位置恢复、链接和脚注。
- `epub-compose` 提供可嵌入的阅读区域、手势和翻页控制，自动引入同版本引擎。
- 保留开发快照中的会话接口。新项目推荐使用 `EpubReadingRequest` 搭配 `EpubEngine.read` 或 `EpubReader`。
- 修复导航完成后、组件下一帧重组前接收的翻页可能被取消的问题。
- ZIP 附两套独立示例。由宿主管理文件授权、书架和阅读进度。桌面需要匹配系统架构的 Skia 运行时。iOS 通过 Kotlin Multiplatform 使用。

从 `0.1.0-SNAPSHOT` 升级时，将本库仓库切换到解压后的 `repository/`，并将依赖版本改为 `0.1.0`。
