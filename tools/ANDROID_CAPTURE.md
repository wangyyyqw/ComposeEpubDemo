# Android 真机 EPUB 对照采集

先用 `basic.epub` 验证正式入口和逐项比较。用 `mixed.epub` 检查多页章节、补充平面字符、中西混排、RTL、硬换行及行内图。复采直接复用已有样本，不重新打包 EPUB。`build_mixed_epub.py` 只用于明确需要另建样本的场合。

下列命令在 EpubFlux 仓库根目录执行。样本、字体和证据使用工程外路径。Flutter 基线为 `9da4dc26870cc849df83b3e770aa829e7a96ba65`。采集器从显式传入的 Flutter 仓库导出该提交，在临时目录用 `EpubFormatOpener.openFile`、`loadChapter`、`loadAnchorChapter` 和 `PagePainter` 运行。

```sh
# 从仓库根目录运行，按本机目录调整以下路径。
m0="$PWD/../EpubFlux验收/M0"
flutter_repo="$PWD/../Spectacular"
flutter_bin="$(command -v flutter)"
baseline=9da4dc26870cc849df83b3e770aa829e7a96ba65
fixture="$m0/samples/basic.epub"
font_export=$(mktemp -d)
git -C "$flutter_repo" archive "$baseline" test_fonts | tar -xf - -C "$font_export"

python3 -B tools/capture_flutter.py --flutter-checkout "$flutter_repo" \
  --flutter "$flutter_bin" --baseline "$baseline" --epub "$fixture" \
  --pub-lock "$m0/flutter/basic-run-1/pubspec.lock" --preset snapshot \
  --out "$m0/flutter/basic-retest"

adb devices -l
printf '请输入 adb devices 所列真机序列号\n'
read -r capture_serial
python3 -B tools/capture_android.py --serial "$capture_serial" \
  --epub "$fixture" --fonts "$font_export/test_fonts" --preset snapshot \
  --manual-install --out "$m0/android/layout-basic-retest"

python3 -B tools/compare_layout.py "$m0/flutter/basic-retest/layout.json" \
  "$m0/android/layout-basic-retest/layout.json" \
  --compare-config diagnose --checks --font-requests
```

每次采集请用一个新输出目录。真机允许 ADB 安装时可省略 `--manual-install`，脚本即可从构建到采集自动执行；`--manual-install` 是显式人工安装模式，不能在无人值守环境使用。魅族 MEIZU 20 实测需将脚本打印的 APK 传到手机，在系统安装器完成安装，再按回车。两种安装路径均拉取设备端 APK，核对非空 SHA-256 签名证书与完整文件 SHA-256，防止同一 debug 签名的旧包混入本次采集；使用独立包名并在采集结束时卸载。Android 构建默认使用 Gradle 本地缓存，依赖缺失时可用 `--online` 补齐。设备排版与绘制默认 600 秒超时，可用 `--capture-timeout 900` 显式增加；超时或卸载失败均返回采集失败，已有的原始错误不会被清理失败覆盖。

Android 探针在真机使用 Android `TextMeasurer`、`EpubBook`、`styleChapter`、`paginateChapter` 和 `drawReaderPage`。`snapshot` 为 358×812 CSS px 正文区、四边各 16 px、阅读字号 18、行高 1.6、裁边开启、离屏 DPR 3 和文字缩放 1。JSON 单列系统实际密度与字体缩放。固定视口 PNG 来自真机离屏绘制。手势、跨章交互和改宽后的定位需由阅读器宿主实测。

基础样式与阅读覆盖分开记录：两端基础字号均为 16、基础字体为 `serif`，基础行高为 `normal`（`baseLineHeight: null`）；阅读字号为预设值、阅读行高为 1.6。Compose 采集将 `null` 实际传入 `styleChapter`，默认客户端的基础行高未改变。Flutter 从正式 `source.baseStyle` 和 `source.overrides` 读取导出值，普通正文默认两端对齐来自正式入口的 `proseSpacingDefaults`。四款指定字体为 SourceHanSerifSC 与 SourceHanSansSC 的 Regular/Bold OTF，分别实际加载为 `builtin_song`/`builtin_hei`，每个文件记录 SHA-256。

## 当前字体链阻断与真实诊断

冻结基线 `css/font_face.dart` 的 `FontFamilyAliases.defaultChain` 为 `builtin_song → builtin_hei → Noto Serif CJK SC → Noto Sans CJK SC`；`sansChain` 为 `PingFang SC → Heiti SC → Noto Sans CJK SC → Source Han Sans SC → Microsoft YaHei → builtin_hei`。`layout/line_breaker.dart` 的 `TextLayoutEngine.textStyleFor/_fallbackChain` 在声明族之后追加该固定链，并去掉与主字体重复的项；`_scriptFamilies` 也消费该链。`ReaderOpenOptions.style` 只提供基础 `ComputedStyle`，不能移除自动追加的链。因此向 Flutter 注入基础字体列表不能使当前 Compose 的回退实现与之等价。

Android API 29+ 的采集专用 `CaptureFonts` 先按冻结规则映射声明族、追加固定尾链，然后将其中已装载的 `builtin_song`/`builtin_hei` 按序接入 `Typeface.CustomFallbackBuilder`。每个 native family 同时含真实 Regular 400、Bold 700 upright OTF；Compose `AndroidFont` 注册 100–900 字重 × Normal/Italic 描述符，loader 将所选 weight/style 传入 native `setStyle`。这使黑体实际接续宋体缺字，而不是仅在 JSON 中列出黑体。未提供斜体字体文件，斜体由 native 样式匹配/合成，`assetStyles` 如实为 `normal`。平台尾链显式使用 `sans-serif`，不推测最终平台字形字体。

探针只将确有资产的规范名解析到 native family，不把追加尾链再次 alias 映射。默认链中的 `Noto Serif CJK SC`、`Noto Sans CJK SC`，黑体尾链中的 `PingFang SC`、`Heiti SC`、`Noto Sans CJK SC`、`Source Han Sans SC`、`Microsoft YaHei` 均为 `unresolved`：当前未通过公开接口证实这些名称能按指定顺序加载，不等于断言系统没有相应字体。不得用 `Typeface.create` 静默回落的默认字体冒充解析成功，也不得把同一 OTF 改名注册成这些字族。因此 API 29+ 的真实配置仍是 `defaultFallback: [builtin_song, builtin_hei, platform]`、`sansFallback: [builtin_hei, platform]`，与冻结 Flutter 请求链不等价，配置比较继续返回 `3`。本段不实现 Flutter `_scriptFamilies` 的分段选择，也不改生产客户端字体路径。

API 24–28 保留原有 Compose 首族/平台回退路径，`defaultFallback: [builtin_song, platform]`、`sansFallback: [builtin_hei, platform]`；`engine.fontAdapter.mode` 为 `legacy-primary-platform`，`orderedFallback: false`，不能宣称有序链已生效。API 29–30 可建立真实链，但没有公开的 `TextRunShaper` 最终字形选择检查，`glyphProbe.status` 为 `unsupported`。

API 31+ 采集发布前通过真实 Compose `FontFamily.Resolver` → `TextRunShaper` 自检：普通/粗体 × 正体/斜体请求都必须使“甲”选中宋体、“炷”选中黑体，且实际选择的文件、400/700 字重、非零 glyph ID 均正确，否则整次采集失败。冻结宋体 Regular/Bold 均不含“炷”，冻结黑体两款均包含它，此检查验证实际缺字消费。`engine.fontAdapter.glyphProbe.checks` 记录八条选择结果；`requestPolicyProbe` 同时检查冻结 alias、声明回退、去重与不做包含匹配的规则。Android 16 应输出 `glyphProbe.status: passed`，仍不代表跨平台 M0 已通过。

`productionBookFontsProbe` 检查 EpubFlux 在 Android 上如何从多个书内字体族中选择字体。该探针构造带四个真实字体资源的章节，经 `androidReaderFontPlatform`、`BookFonts.chapterResolver`、正式 Compose resolver 到 `TextRunShaper`，复用生产字体文件缓存和 native 链工厂，不调用采集专用 builder。API 31+ 对宋→黑、黑→宋两种顺序，分别请求 400／523／700 与正体／斜体，验证“甲”来自首族、“炷”来自黑体，共 24 项。按文件 SHA-256 识别生产缓存的随机文件名；400／700 检查真实资产字重，523 检查实际请求描述符和 native 所选资产，不虚构 523 字体文件。辅助功能字重 adjustment 如实记录；没有变量字体资产时明确记为未测。

同一正式探针还要求四个 face 在重复解析时只创建四个缓存文件，`BookFonts.close()` 后全部删除；此项证明文件释放，不代表 native 字体缓存或进程 RSS 已释放。API 31 以下明确返回 `unsupported`。生产链只表达书中实际声明的有序字体族，不因此声称已补齐冻结 Flutter 的默认 alias、系统尾链或 `_scriptFamilies` 分段策略；书籍布局仍使用前述采集专用配置，两个入口的证据分别记录。

自然度量由 `engine.naturalMetricsProbe` 单独记录。API 31+ 的九组样例先经正式 `styleChapter → paginateChapter`，再按该结果的同一 `TextLayoutInput`、strut 与有效行内跨度重测自然范围；不注入书籍字体请求，也不把独立塑形结果当作正式分页。样例覆盖三个分数字号的显式与 `normal` 行高、BMP 多脚本粗斜体 fallback、非零基线位移与 emoji。探针逐行记录 raw/cursor 两组 ascent/descent 及预测 baseline、有效 Sp 像素、正式 baseline/行高、`layoutOrigin`、原文 UTF-16 范围与首尾 CFI。

发布前必须有至少一个分数字号样例使 raw 与旧 cursor 的预测 baseline 实际相差超过浮点核对误差 0.001 CSS px，且正式 baseline 匹配 raw 预测；所有样例还要求正式绘制 baseline、原文、分页连续性和页行 CFI 一致。非零基线位移与 emoji 的对应 run 必须真实返回 `rawSupported: false`，生产按 cursor 回退；`normal` 行高两侧分别取整，baseline 保留自然小数。任何断言失败均中止本次采集，API 31 以下明确记为 `unsupported`；探针通过不代表配置差异或 M0 已通过。

新采集的 `engine.fontRequests` 只记录已参与排版的实际请求：Flutter 从已排版行/区间的正式 `TextStyle` 汇总 `declared/primary/fallback`；Compose 在实际 resolver 调用时记录相同三项，API 29+ 另外列出冻结 `requestedPrimary/requestedFallback` 与尚未接入的 `unresolved`。`primary/fallback` 只列实际交给 native 的链；自检不会混入书籍的请求汇总。`platform` 表示随后由平台继续回退，不代表已经识别最终字形字体。`--font-requests` 会打印两端请求；旧产物未含此诊断时明确要求复采。

## 工具回归与其他采集入口

无需手机、Flutter 或 Gradle 的行为回归：

```sh
python3 -B -m unittest discover -s tools -p 'test_*.py' -v
```

三个采集器发布输出前共用 `capture_validation.py`：校验布局 schema、实际 EPUB SHA-256、完整 spine 下标（Flutter 显式按章采集除外）、实际基础行高字段、逐页确定性 PNG 名称、PNG 块完整性/CRC 和与配置/DPR 相符的像素尺寸。缺文件、越界路径或损坏页面均不能发布成功目录。Compose/Flutter 同时记录采集工具源码摘要，采集期间工具源码变化会中止发布。

复采 `mixed.epub` 时，将上述 `fixture` 改为 `$m0/samples/mixed.epub`，并将两个输出目录分别改为 `mixed-retest` 和 `layout-mixed-retest`。使用同一组 `--preset snapshot`；`--pub-lock` 可继续沿用已存在的 `$m0/flutter/basic-run-1/pubspec.lock`，字体仍取同一冻结提交。

需要桌面排版对照时，可复用上文已导出的字体：

```sh
python3 -B tools/capture_compose.py --epub "$fixture" \
  --fonts "$font_export/test_fonts" --preset snapshot \
  --out "$m0/Compose/basic-retest"
python3 -B tools/compare_layout.py "$m0/flutter/basic-retest/layout.json" \
  "$m0/Compose/basic-retest/basic/layout.json" \
  --compare-config diagnose --checks --font-requests
```

`layout.json` 为 schema v1。章节记录 ZIP 路径、可见原文及其 UTF-16 长度和实际页数。页和行记录首尾 CFI，行另有原文 UTF-16 半开区间、硬换行和 `[x, y, width, height]`。比较器要求两份输入 SHA-256 相同，逐项核对章节路径和原文、行区间、行框、行及页 CFI 和逐章页数。默认几何容差是 0.5 CSS px。带原文区间的行和页必须有首尾 CFI 才能通过。

`--compare-config diagnose --checks` 打印配置差异、总体首差和逐项首差。逐项结果对应导出字段，CFI 按字符串核对。图叶 CFI、DOM 落点解析和往返需另行验证。退出码 `0` 表示配置和核心布局一致，`1` 表示布局不同，`2` 表示输入或 schema 错误，`3` 表示配置不同。配置不同的诊断应保留 `3`。

## 正式竖排样本与位置探针

首次创建竖排样本可运行 `python3 -B tools/build_vertical_epub.py --out <仓外尚不存在的路径.epub>`；复采继续使用已冻结字节。生成器包含横→右起竖排→左起竖排→横排、三种字向、数字合并、补充平面字符、混字号、注音、图片、生成／隐藏内容和长列带跨页，使用前述四字体及 snapshot 配置运行两端正式入口。

共用采集器从正式页读取 `writingMode`，竖排列另记 `columnRect`、逐字形真实 TLR 变换、占位格、绘制框和逐码点 `positionCells`。竖排 `baseline` 为 null；水平字段保持原语义。注音单列基文首尾 CFI 和显示几何，不产生正文来源；章与页的图片告警都由实际解码状态生成。

Android 每章 `positionProbe` 逐 Unicode scalar 调用正式 `boundsForRange → hitTest → ChapterCfiIndex.resolve`，同时检查原文、代理对、图片、硬换行、生成内容和注音。最长多页竖排章另通过正式 `ReaderSession` 检查初始内部 CFI、改宽、改字号及恢复。会话使用系统 resolver 和空书内字体提供器，仅支持当前无书内 font-face 的竖排样本；它与采用冻结四字体的布局采集分别记录，不把两者当成同一字体环境。

采集退出 0 表示结果已保存，验收还须读取各探针的 `passed`、`firstFailure` 与四个会话阶段。等待条件要求目标 CFI 可定位且章末页已经完整发布；会话进度只保存在隔离内存回调，结束时先取消并等待任务，再关闭字体。固定引擎的命中接口返回插入点，KMP 返回字符起点，比较时须先统一语义并保留原值；不能据数字合并组的原始命中偏移不同直接判定 CFI 或来源错误。
