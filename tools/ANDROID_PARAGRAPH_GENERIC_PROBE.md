# 真实段落 generic 尾族诊断接线

2026-12-06 合并状态：真实段落 probe、复算器和 9 项测试沿用指定不可变工具快照，与原真实段落 staging 逐字节相同；现已在主工程 S71 runner 的 overlay 副本补入唯一采集调用。既有实跑记录由主代理提供：132 组、264 张 PNG，复算退出码 0 仅表示记录/ARGB/PNG 一致；tail 0/120 匹配、120/120 不同，primary 0/12 匹配、12/12 不同，`glyphVerdict=unsupported`。既有 APK SHA-256 只提供前缀 `6d31cc3…`，不是本轮新构建。原 S33–S35 `singleFamilyGenericProbe` 的既有 0/120 记录、原探针字段与断言保持原样。

本轮没有运行 Gradle、操作手机或修改正式字体策略。新源码合入后仍需主代理基于 **S72 最终生产源码**重编译工具；新组合的 Kotlin 编译与真机运行本轮未确认。系统 Instrumentation 既有尝试被 `SecurityException` 拒绝，成功执行的是 `hosted-original-instrumentation-onStart`，不能冒称系统仪器或 glyph 通过。

## 已整合的唯一 Kotlin 接线

overlay 中 `tools/android_capture/AndroidLayoutCapture.kt` 的 `capture()` 已在 `"engine" to (engineRecord(request) + mapOf(` 内，紧接 `"naturalMetricsProbe" to naturalMetrics,` 增加一行；合入时不要重复添加：

```kotlin
"productionParagraphGenericProbe" to productionParagraphGenericProbe(targetContext, root),
```

该调用会自行记录 error/unsupported，不因诊断差异阻断原采集；协程取消仍传播。runner 以主工程现有 S71 版本为底，除这一行外逐字节保留 `prepareWithMetadata`、`paginateChapterWithImageMetadata`、`fullscreenVariant`、取消检查、locale 与原采集流程。实际比对中，不可变工具快照内的 runner 仍是旧图片分页入口且没有这行调用，因此没有用它覆盖主工程版本。`capture_android.py:add_probe` 已自动收集 `tools/android_capture/*.kt`，无需改源文件枚举。

配套交互工具通过 `CaptureBundle.export → collect` 按布局白名单完整导出、回收并核对 264 个 PNG 文件 SHA，命令见同目录 `ANDROID_INTERACTIVE_CAPTURE.md`。注意：原 `capture_android.py:pull_layout` 仍只回拉普通页面 PNG；若另用原设备采集路径，必须在隔离包卸载之前回拉新记录的全部 `production/independentGeneric.pixels.png`，不能在会自动卸载的完整 `device_capture()` 返回后才回拉。仅保存 layout.json 不构成可复算绘制证据；本交付不修改原 runner 的下载、保护或卸载规则。

## 实现覆盖

- 复用既有 SourceHanSerifSC Regular/Bold 两份 face 文件、CaptureFace、CaptureJson 与 File.sha256，不新增依赖、字体资产或生产映射。
- 构造一本单章临时 EPUB，包含真实 `@font-face`、2 个 generic × 400/523/700 × 正体/斜体 × 10 个原候选及“甲”，总共 132 个单字符段落。用 ZIP 标准库流式写入字体，临时 EPUB 关闭后删除。
- 探针沿用既有 `EpubBook.open → loadChapter → prepareChapterStyles → BookFonts.chapterLease → paginateChapter → ParagraphLayout → TextMeasurer → ReaderLine.textLayout` 入口，不调用不存在的 `loadStyledChapter`。这是无图片的字体诊断 fixture；runner 主采集仍保留 S71 的图片 metadata/fullscreen 分页入口。
- 正式路径使用正式 Android reader platform、同一正式 resolver 和 lease.resolve；参考路径仍分页同一章同一 StyledChapter，只将字体回调换成独立 FontFamily.Serif/SansSerif。真实段落 TextStyle/SpanStyle（含原始 toString）、locale、feature、synthesis、platformStyle、density、fontScale、constraints、换行与溢出参数逐项记录。两路除 family 外的输入完整快照单独比较；null 保留 null，不倒填推测值。
- 记录真实 ReaderLine 的 CFI、来源偏移、原点、矩形、基线，以及 TLR 的行范围、几何与每字符框。每个候选直接 `drawText(真实TLR)` 到相同 256×128、不缩放、白底画布，原点 (32,32)，DPR=1；保留 PNG。绘制对象不是另造 Paint，主族“甲”也不混入尾族整图。
- 指纹输入为宽、高各 uint32 大端，接逐行逐像素 A/R/G/B 各一字节，SHA-256。同时存储 PNG 文件 SHA、墨迹数与边界墨迹数；Bitmap 在 finally 中回收，行缓存仅局部持有，lease、BookFonts、EpubBook 都有 finally 释放。

## 原生观测边界

仅尝试本地 Compose ui-text 1.9.4 字节码已核实的 getter：MultiParagraph 的 `getParagraphInfoList$ui_text`、ParagraphInfo 的 `getParagraph`、AndroidParagraph 的 `getTextPaint$ui_text` 与 `getCharSequence$ui_text`。未扫描或猜测私有字段，也不修改 Paint。参考缓存 classes.jar SHA-256：`34887f41ede0f07b73dabf53827d771c5500751e11f01d7e2187eec56d53de64`。实际加载版本或混淆导致 getter 不可用即 `unsupported`，真实 TLR 绘制仍继续。

观测的是 drawText 前真实基础 TextPaint 的只读副本，记录实际 textLocales、flags、size、scale/skew、间距、feature/variation、hinting、synthesis 相关 Paint 位、Typeface 等。若原生 CharSequence 有任何 CharacterStyle，基础 Paint 不代表最终 run；只存跨度类、位置、flags，重塑形明确 unsupported，不复制 companion 的 Paint 参数冒充最终值。

仅在无 CharacterStyle、原生文本完整等于单候选文本时，用该 Paint 副本独立 TextRunShaper 重塑形，记录 glyphId、位置和最终 Font 的文件 SHA、TTC、weight/slant、axes、fontLocales、sourceIdentifier。此项始终标记为独立重塑形，而非原 TLR 绘制 glyph 截获。整个新探针 `glyphVerdict` 固定 unsupported，不因参数、像素或重塑形匹配而报告 glyph 通过；API<31 整段 unsupported。

## 本地复算与测试

无需 Gradle、手机、Pillow 或新依赖：

```sh
python3 -B -m unittest discover -s tools -p 'test_paragraph_generic_probe.py' -v
python3 -B tools/verify_paragraph_generic_probe.py /完整回拉的采集目录
```

复算器独立解码 PNG（RGB/RGBA8、5 种过滤器），核文件 SHA 和完整 ARGB 指纹。完整保留 120 项尾族、12 项主族记录。只在独立 serif/sans 对该候选的真实 TLR 像素可区分、画布有墨迹且边界无墨迹时，逐候选记录 match/different；否则 inconclusive。几何是否相同另列，不把 mixed-primary 整图差异当尾族失败。主族像素差异只记观察，不表示“甲”书内来源验收通过。任何候选不足、参数不等、缺图、减项、释放失败或冒称 glyph 通过均不能变成成功验收。

测试只验证复算器和拒绝伪报的行为，所有矩阵是合成数据，不代表真机执行。与交互工具 23 项、原工具 23 项共 55 项；本轮独立工作副本的执行命令和结果见 overlay 外的交付报告。真实设备可能全部带原生跨度，此时重塑形全部 unsupported 是允许且应保留的结果。开头所列既有设备像素差异仅为观察，不能改判为 glyph 或 generic 尾族验收通过。
