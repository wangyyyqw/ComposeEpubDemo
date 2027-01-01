# EPUB 引擎后续优化交接（第 2–5 阶段）

适用仓库 [ComposeEpubDemo](https://github.com/wangyyyqw/ComposeEpubDemo)。`005503d` 是原计划编制时的代码基线（2026-12-19）；此后实现和验证状态按各任务条目持续归档。08–30 共 23 项已有不同程度实现，未勾选项仍缺条目中列明的验收证据。文中的实现路径是建议，勾选前请附上回归和性能证据。

**待办建议：补齐反向跨章等待的对照数据。** 在脚注样书的第 5 章和第 2 章之间交替跳转，每次章首出现后立即向上一章翻页。分别记录目标已就绪的比例、未命中时的等待、整次翻页耗时。先用同一份样本定位等待发生在哪一步，再改调度。当前已有 Release 真机未命中等待基线，但没有“提前预排”和“手势后请求”的同探针对照；若暂时没有真机，用 `ReaderSessionTest` 中的“显式后退取消尚未交付的正向预排且只提交上一章末页”复现时序。

| 阶段 | 优先级 | 建议分工 | 交付重点 |
| --- | --- | --- | --- |
| 二 · 08–14 | P0 | 协程调度、分页 | 用户目标优先，反向翻页更快，取消后无旧页发布 |
| 三 · 15–21 | P1 | 解析、排版、资源 | 复用有据可查，缓存失效可验证，控制峰值内存 |
| 四 · 22–26 | P1 | Compose 阅读组件 | 减少重复分页、绘制和重组，保持交互与像素一致 |
| 五 · 27–30 | P2 | 会话维护、复杂排版、测试 | 拆分职责，逐例修复排版差异，固化回归 |

建议按表中顺序推进。第 30 项的基线采集从第一份改动前开始。第 12 项先解决同一任务在内存中让出执行权，第 18 项再考虑跨会话恢复。第 21 项的内存计量要先于第 15–20 项扩大缓存。第 27 项独立提交，避免同时改变调度语义和代码位置。

## 已完成的边界与性能目标

第一阶段 01–07 已合入。完整章复用布局指纹，滚动命中和定位共用章节 CFI 索引。切片按页查找，追加时仅处理新增页和需要恢复尾部间距的原末页，同步增量更新锚点。搜索按章发布稳定的累计快照，减少临时集合。后续要保留稳定切片身份、旧代次失效、重复表头首次定位和历史搜索快照不变这四项行为。CFI 是指向书中原文的位置，页号和像素偏移仅在相应布局有效时可用。

下表沿用原清单的**建议目标**。历史数据来自[实施与验收台账](实施与验收台账.md)的两轮魅族 20、Android 16 采集。第一阶段只做了桌面局部测量，`005503d` 的真机基线待采。不要把历史数字填入新基线。

| 指标 | 历史实测 | 建议目标 | 取数位置 |
| --- | ---: | ---: | --- |
| 长正文开书 P50 | 173.55 ms | ≤ 120 ms | `bf46935` · `timed["plain/open"]` |
| 混排开书 P50 | 218.57 ms | ≤ 150 ms | `bf46935` · `timed["mixed/open"]` |
| 混排字号 18 → 20 重排 P50 | 129.63 ms | ≤ 80 ms | `bf46935` · `timed["mixed/reflow"]` |
| 跨章未命中等待 P50 | 784.08 ms | ≤ 300 ms | `35dd9b9` · `actions.wait` |
| 同章覆盖翻页超预算帧占比 | 6.14% | ≤ 3% | `35dd9b9` · `frames.turn.overBudgetRatio` |
| 连续滚动超预算帧占比 | 2.19% | ≤ 1% | `35dd9b9` · `frames.scroll.overBudgetRatio` |
| 采样峰值 PSS | 278.75 MiB | ≤ 220 MiB | `35dd9b9` · `peakPssKiB / 1024` |

P50 代表中位数，另报 P95 观察慢请求。开书计到有效页提交，未命中等待计到目标页排好，翻页总耗时还包括动画和提交。超预算占比按每帧实际预算统计。PSS 是进程内存采样值，和缓存估算字节、线程累计分配量分别报告。

## 第二阶段 · 分页与加载性能（P0）

主入口为 [ReaderSession.kt](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt)。从 `prepareChapter` 进入 `deliverChapter`、`paginate`，准备章节和图片后由 `producePages` 生成稳定页，`acceptPages` 接收并发布。先记录请求入队、取得锁、资源就绪、首批页、目标页、整章完成和取消退出的时间。已有 [benchmark_probes.py](../tools/benchmark_probes.py) 能拆出部分阶段，锁等待和持锁时长需另加诊断点，避免把两者相加后归因给排版。

### 调度与抢占

- [ ] **08 缩小共享 `Mutex` 范围。** 当前 `producePages` 由 `PaginationScheduler` 串行调度，并未持有 `worker`；`worker` 主要协调字体租约创建、脚注字体准备和最终关闭。归档读写自身由 `EpubBook` 的锁串行，不能把上一版描述的“整次分页占锁”当作现状。本轮已将搜索章节读取后的解码/扫描、命中核验、章节与作者 CSS 准备、脚注样式遍历及图片归档读取移出字体 worker，字体租约操作和关闭协调仍保留。`ReaderPaginationCancellationTest` 在字体闸门等待期间完成搜索；脚注会话/字体生命周期、图片准备取消及 API 检查通过。尚需记录慢章并发打开脚注、搜索和关书的等待分布，并确认没有关闭后读取、死锁或字体提前释放，再勾选完成。
- [ ] **09 提升当前页和显式目标页的优先级。** 现有 `ReaderSessionTasks.renderPriority` 区分导航目标、显式目标章、当前章和邻章预排；`PaginationScheduler` 在稳定页边界按动态优先级让出执行权，`prepareTarget` 复用正在运行的同章任务，交付桥容量为 1 且待发送页按序保留。`ReaderSessionTest` 现在覆盖无分页缓存时同章 CFI 导航以及导航后整章原文页边界递增，`PageTurnPendingPagesTest` 覆盖待发布邻页与单次提交。仍缺通道满时目标页迟交的确定性集成用例，以及首屏/章中目标耗时对照；补齐后再勾选完成。
- [ ] **10 按阅读方向调整邻章预排。** 当前 `preloadNeighbors` 按显式目标或最近阅读方向先启动一侧，首批发布后再启动另一侧；`prioritizeEdge` 在接近章界时准备下一章，稳定边界由动态优先级调度；窗口外任务会取消，预算恢复只安排一次延迟重试。已有 `ReaderSessionTest` 覆盖正反向、章首跳转、预算拒绝与往返，并新增 `快速反转方向后稳定页边界按新方向重排邻章` 验证已排队优先级随方向变化重算；`PageTurnPendingPagesTest` 覆盖待发布邻页和单次反向取消，滚动测试覆盖预算内外邻章。仍缺完整会话里的快速正反折返序列，也没有预取命中率、取消数、无效重排和等待时延数据；先补采集与会话级折返回归，再依据数据调提前量，不凭空改窗口或阈值。
- [ ] **11 缩短反向跨章末页等待。** `PageTarget(上一章, null)` 表示最终末页，`pageAt` 和 `commit` 均要求 `complete`；接近章界时提前准备相邻章，反向末页任务会在稳定边界获得调度机会，不以已发布前缀冒充末页。`ReaderPhaseTwoSchedulingTest` 验证长章闸门释放后才暴露完整末页，`ReaderStablePagesTest` 验证完整性门槛，`ReaderSessionTest` 验证反向目标正文和提交前原页不变；上述四组定向回归共 56 项通过。仍缺提前预排与手势后请求的等待耗时对照，未据此声称已有性能收益。

### 长章与首屏

- [ ] **12 长章节分段执行与恢复。** 现有 `ChapterFlow.block` 在块完成后触发可挂起 checkpoint；`ReaderSession.producePages` 仅在有稳定页发布后让出 `PaginationScheduler`，同一协程保留遍历栈、composer 草稿和字体租约继续运行。`PageComposer.publishStable` 以 rollback floor 阻止未决 `avoid` 试排泄漏。磁盘恢复点是另一条路径，只接受普通正文直属纯文本。`StableChapterPagesTest`、`ReaderPhaseTwoSchedulingTest`、`ChapterCancellationTest` 与 `ChapterPaginationResumeTest` 共 22 项通过，覆盖稳定前缀、调度让出、取消和纯文本恢复。仍未覆盖同一长章多次暂停后的逐页等价与重复测量计数；单个超长块及隔离测量的嵌套 flow 也不会内部让出。完成这些边界与量化验证前不勾选。
- [ ] **13 取消与抢占。** 现有 scheduler checkpoint 是同一 producer 的暂时挂起；视口重排、导航替换和关书会永久取消旧 owner。批次消费前同时验证 `pagination === request` 和任务 owner，`paginate` 先取消并 join producer，再清图层与临时图片租约，外层 `finally` 归还字体租约。`ReaderPaginationCancellationTest`、`ReaderSessionImmediateResetTest`、`ReaderSessionEventOrderTest`、`PageTurnPendingPagesTest`、`ReaderImagePreparationCancellationTest` 与 `ReaderFootnoteFontLifecycleTest` 共 27 项通过，覆盖重排、跳章/反向、关书、旧回调抑制和租约单次归还。仍缺批次已入 channel、consumer 尚未接收时取消的精确交付竞态，以及多任务反复抢占后的 owner/lease 交叉回归；补齐后再勾选。
- [ ] **14 减少首屏前的资源等待。** `preparePageImages` 先于 `producePages`；显示盒路径已延迟已知固有尺寸、仅用于正文绘制的图片采样，按稳定页绑定，保留满版图、背景、尺寸未知图片和字体依赖。`ReaderDisplayBoxSessionTest.纯文首屏先发布且章尾正文图解码可稍后完成` 用解码闸门验证：章尾图解码阻塞时首屏纯文页已发布且仍为当前页，整章末页未提前宣告完整；释放后图片位图与章尾文字均完成，回归通过。仍需量化首屏提交和图片最终可见耗时，并补充几何无跳版及多页复用时无重复读取证据；同时测量整章固有尺寸探测对首屏的影响后再勾选完成。

优先回归 `ReaderSessionTest`、`ReaderStablePagesTest`、`PageTurnPendingPagesTest`、`ReaderPaginationCancellationTest`、`ReaderSessionImmediateResetTest`、`ReaderImagePreparationCancellationTest`。补测“长章预排中触发脚注或搜索”和“取消恰好发生在交付前”两个交叉场景。

## 第三阶段 · 多级缓存与内存（P1）

每一层分别记录命中、未命中原因、淘汰次数、节省的实际工作量和持有字节。按空缓存、同书重开、同章往返、字号改动后改回、同路径换书五组对照。查不到完整依赖时走原路径，禁止缓存取消或失败的半成品。

| 编号与任务 | 当前入口与建议改法 | 验收重点 |
| --- | --- | --- |
| 15 · 复用 XHTML 解析结果 | `ReaderSession.prepareChapterResources`、搜索与命中核验通过会话内 LRU 按 `(spineIndex, path)` 复用只读章，默认最多 4 章且 DOM 与样式表估算上限 4 MiB；缓存未命中经 single-flight 复查后加载，避免并发分页/搜索重复解析。`ReaderPhaseThreeCacheTest` 覆盖并发首次加载只解析一次，以及章 0→2→3→0 归档只读一次且命中缓存；往返用例不发生淘汰，名称已校正。 | 仍需覆盖同路径重复 spine 槽位保持独立 CFI 身份、同路径换版不串缓存，并收集实际解析耗时/缓存命中省下的工作量。缓存不跨会话保留归档或回调。 |
| 16 · 缓存 CSS 计算样式 | `AuthorStyleCache` 按 `(书路径, contentRevision)` 持有最近一个作者规则缓存；规则键包含样式表路径/文本/media 和 viewport 尺寸/日夜，拒绝不完整或超限解析结果。ReaderSession 另有按章节实例、作者规则实例、视口及阅读样式键控的完整 styled/coordinates 缓存。现有 `AuthorStyleCacheTest` 覆盖书版、基址、视口、主题和缺失导入；本轮新增 CSS 文本及 media 变化失效回归。 | 仍需比较 `prepareStyledChapter` 缓存与无缓存的节点、字体请求、行框及原文投影，并记录级联命中省下的工作量；确认导入内容变化会改变 sheet identity 后再评估缓存命中率，不盲目扩大缓存。 |
| 17 · 段落测量和断行 | [ParagraphLayout.measure / measureFrom](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/layout/ParagraphLayout.kt) 已有局部度量缓存，限普通横排、无特殊 inline 来源的短段；键含测量器、字体键、文本与标注、样式、换行、约束、方向、密度和占位对象。来源映射仍由当前段重新绑定。已有宽度往返页几何/CFI 对照、重复段落来源独立和标注身份用例；本轮新增字体键、约束和方向变化失效计数。 | 仍需核对字体字形实际依赖与缓存 fontKey 的对应，并测量真实命中节省的 TextMeasurer 调用/成本。复杂排版继续回退，避免扩大缓存适用面。 |
| 18 · 可验证的磁盘分页恢复点 | [ChapterPaginationStore](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ChapterPaginationStore.kt) 在非空 `contentRevision` 下按书、版本、字体、章节和布局指纹校验完整页界与 CFI 摘要；`ChapterPaginationResumeTest` 对纯文本恢复点记录冷排与恢复的段落缓存 misses，断言恢复 misses 严格更少，同时目标页、全章页数、回填前缀和全部页面事实与基线一致。损坏恢复点另有回退用例。 | 当前只允许无跨页未决状态的普通正文直属纯文本恢复；仍需覆盖不同安全恢复点的测量量分布及复杂块/字体变化时拒绝恢复的成本对照。完整页界命中不单独视为性能收益。 |
| 19 · 字体匹配与字形覆盖 | 书内字体 Compose identity 使用 SHA-256 与 variable 标志；来源键含路径、字重、样式和字体域；分片选择按 variant、Unicode 范围及完整字簇实际覆盖。`BookFontsTest` 验证同路径字节变化后旧租约释放并重新读取、摘要变化及覆盖复验；`BookFontSubsetsTest` 覆盖字重分片、缺字回退、组合音标与补充平面，应用字体另有内容身份测试。 | 仍需端到端核对同路径不同字节且旧租约仍活跃时不串源，并用具备完整字符覆盖的字体样本复验 RTL、混合字体基线和 emoji。缓存指标与字体检查成本未量化。 |
| 20 · 图片按需解码与采样 | [ReaderDisplayBoxImages](../epubflux-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderDisplayBoxImages.kt) 按来源与目标宽去重，资源层合并同规格在途请求；已知固有尺寸使用像素准入。头信息未知时，受控显示盒路径先用无分配 bounds planner 取得尺寸，再申请既有预算；无 planner 的兼容路径不变。新增零像素预算回归，确认未知尺寸不回退旧解码器。MEIZU 20 / Android 16 实测 256 KiB 窗口外才出现 JPEG 尺寸标记的 329 KiB 样本：图片成功显示，图后文字仍正常排版。 | 仍需采样 Android planner 的真实解码尺寸/分配峰值和旋转样本；完整核验远程弱网/离线、取消后的重试和大图 PSS。不得放宽远程资源、编码字节或像素限制。 |
| 21 · 协调内存预算 | `ChapterCacheBudget` 按引用身份去重共享位图/字体，并估算 DOM、坐标、页行来源、TextLayout、图片、字体和 gallery；`ReaderChapterCache.memoryUsage` 分列解析、预样式、段落缓存、编码/inline 字节、位图与呈现图层。预算压力优先拒绝邻章预排并淘汰独占辅助缓存；当前章和显式目标可超软预算继续。 | 30 项 MEIZU 20 采样峰值 PSS 为 274.38 MiB，高于 220 MiB 目标；清除基准对旧会话的引用并等一帧后，关书 PSS P50/P95 仍为 198.86/257.19 MiB，63 次资源检查无未归还任务或租约。估算缓存不含完整 decoder scratch、RSS/native 或 GPU 实占，差额尚未归因；仍需核验 Bitmap/图层分配和更长的反复开关书曲线。磁盘配额独立。 |

**18 的恢复规则**

1. 保持磁盘缓存显式启用。沿用 `withPaginationCache` 和可靠 `contentRevision`，仅在完整章验证成功后写入。新增记录需标记格式与排版算法版本，保留旧缓存安全失效路径。
2. 从无跨页未决状态的段落开始，记录原文路径和偏移、页号、上下文及恢复必要状态。校验书籍版本、章节、布局指纹和实际字体依赖。无法验证跳过段落的依赖时从章首重排。
3. 当前 `ready.pages` 按连续前缀取下标，`ChapterPageIndex` 和滚动切片也依赖这一点。先解决跳过前缀后的索引、回翻和滚动高度，再允许直接跳到中间页。禁止填充空白假页。未解决前保留顺排和目标优先交付。
4. 在发布前重测恢复边界并核对原文范围、相邻断点和 CFI。旧格式、截断、篡改、字体变化或验证失败均丢弃该次恢复结果，完整顺排，不覆盖用户保存的原文位置。

优先回归 `AuthorStyleCacheTest`、`PaginationCacheTest`、`ChapterPageIndexTest`、`BookFontSubsetsTest`、`ReaderDisplayBoxSessionTest`、`ReaderImageOwnershipSessionTest`、`ChapterCacheBudgetTest`。新增缓存需有命中、失效、淘汰、关闭四类断言。

## 第四阶段 · 绘制与阅读体验（P1）

入口为 [EpubReader](../epub-compose/src/commonMain/kotlin/dev/composeepub/compose/EpubReader.kt)，两条渲染路径分别在 [ReaderPaper](../epub-compose/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderPaper.kt) 和 [ReaderScrollPaper](../epub-compose/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderScrollPaper.kt)。用同书同页反复切换模式，分别统计测量器创建、`resetChapters`、实际分页、图层录制和可见项重组次数，先区分是重排慢还是绘制慢。

- [x] **22 共享 `TextMeasurer`。** 正式入口 [EpubReader](../epub-compose/src/commonMain/kotlin/dev/composeepub/compose/EpubReader.kt) 在模式分支上方按 `(reader, fontResolver)` remember 唯一测量器，并传给分页和连续滚动分支；两组件只为直接独立调用保留 null fallback。逻辑密度与方向为 `Density(1f, 1f)` / `Ltr`。正式入口双向同尺寸切模式时页对象保持不变，分页请求包含测量器实例，因此同页复用证明分支切换使用同一测量器。另修复分页纸面首次布局把尚未测量的 `IntSize.Zero` 当作真实无效视口，导致切回分页额外重排的问题：未测量以 `null` 表示，收到布局实测尺寸立即排版，真实零尺寸仍暂停。6 项 `EpubMeasuredContentPaperTest` 验证首帧起排、零尺寸暂停和双向同页复用。
- [x] **23 条件相同才复用分页。** `setReadingLayoutMode` 本身不重分页；`setPagination` 用完整 `Pagination` data equality 校验视口、测量器、样式、DPR、布局合同、纸面和日夜，完全相同直接复用，任一变化则重置并按 CFI 恢复。`ReaderPhaseFourTest` 逐项验证同值请求复用，视口、样式、DPR、纸面、日夜、测量器变化各触发一次失效；相同几何下 `FrozenPublication` → `RawViewport` 也会失效，重复 RawViewport 请求则复用。正式 `EpubReader` 场景验证同几何模式切换、fixed-page fullscreen 单图模式切换及纸面原点变化、220×320 → 320×220 旋转重排和 CFI 保留；`ReaderScrollPaperTest` 另覆盖短末页恢复钳制与 CFI。6 项正式入口回归通过。
- [ ] **24 调整 `GraphicsLayer` 淘汰策略。** `PaperPaintCache` 默认最多 6 条，分页 `PaperLayers` 实际容量为 2；命中核对页面、尺寸和原点，淘汰/退出时释放 GraphicsLayer 和图片租约。内部 stats 分别记录 hits/misses/invalidations/evictions/releases。真实 Compose 图层回归用带图片 EPUB 验证尺寸与原点分别导致旧层释放并重录、高亮改动复用正文层，场景 close 后 3 次录制对应 3 次释放、retained 与 Presenting 图片 owner 均归零；另有滚动回归覆盖命中、跨页淘汰和 miss。只读审计确认分页两层对应当前/相邻纸面，滚动六层仍缺真机录制成本、layer lease 峰值和往返命中率。工具提交 `ec423f90` 已在基准工程副本中增加按操作序号与 VSYNC 时间配对的 hit/miss/record 耗时采样；该探针尚待真机对照，因此容量仍不调整。
- [ ] **25 减少无关 Compose 重组。** 连续滚动位置通过 `snapshotFlow` 采集并延迟 300 ms 保存，布局信息用 `derivedStateOf`；偏移变化不直接作为保存 effect 的 key。回归最初观察到 offset 改变会让可见项 SideEffect 提交数从 10 增至 38。现将 `LazyListLayoutInfo` 与 sticky placement 作为稳定 State 传入，item 组合只捕获 State；固定背景视口和 sticky 过滤在 Canvas 绘制阶段读取。逐帧 offset 回归现断言预绘 effect starts/stops 与可见项提交数均保持不变，并验证滚动后缓存命中和跨页淘汰；新增卸载纸面后 effect stop 计数到齐的生命周期取消回归，14 项 `ReaderScrollPaperTest` 通过。仍缺视口变化触发的预取取消证据与父级/逐节点的完整重组基线；状态改为绘制期读取会增加绘制计算，需在后续真机基准关注成本。
- [x] **26 高亮与正文分层。** [PaperLayers.draw](../epub-compose/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderPaper.kt) 缓存纯正文 GraphicsLayer，再独立叠加搜索标记；滚动模式沿 `scrollGeometryShift` 路由标记，sticky 覆盖区另绘。`ReaderSearchSessionTest` 覆盖跨页、替换、3 秒清除、重排/导航/关书清理，并新增会话作用域关闭后立即撤下高亮的回归。`ReaderPhaseFourTest` 有单层与分层逐像素等价用例，sticky 标题回归验证高亮跟随吸顶位置。真实 Compose 图层测试覆盖尺寸/原点变化导致失效重录、搜索标记变化复用正文层，close 后图层释放与图片 Presenting owner 归零；滚动回归还验证图层命中。

优先回归 `EpubMeasuredContentPaperTest`、`ReaderScrollPaperTest`、`ReaderScrollPositionPersistenceTest`、`ReaderSearchSessionTest`、`PageTurnSessionLifecycleTest`、`FullPageImagePaperPaintTest`。固定手势节奏和动画时长，分别报告同章翻页、跨章命中、跨章未命中和滚动。

## 第五阶段 · 架构与排版质量（P2）

- [ ] **27 拆分 `ReaderSession`。** `ReaderSession` 继续作为公开会话 facade；任务调度、事件、章节缓存、位置追踪、样式缓存已有独立组件。页面文字投影已提取到 `ReaderPageTextProjection`，脚注读取/候选解码与校验提取到 `FootnoteImageRequest`；本轮再把搜索高亮 pending/active、页范围投影、三秒计时与清理提取到 `ReaderSearchHighlightController`。会话保留当前章/CFI/代次核验，并在导航提交、页面追加时通知控制器；资源 owner 仍由会话绑定。新增脚注 Flow 重排后二次收集、会话 scope 关闭后撤下高亮两条真实会话回归；脚注四组 40 项、搜索三组 21 项通过。只读审计未发现更小且独立的低风险抽取点：`stagedScroll`、`scrollRestore` 与 `confirmedScroll` 同时参与导航代次、CFI、恢复和持久化通知；把它们抽成 coordinator 会连带迁移状态校验和会话回调。后续如拆滚动协调器，先锁定 `ReaderScrollSessionTest` 与 `ReaderScrollPositionPersistenceTest` 的恢复代次、CFI 导航、通知合并和落盘回归。ReaderSession 当前 1,881 行，分页导航与脚注准备等职责仍交织，继续按行为边界拆分并留意 API 回调和租约退出顺序。
- [x] **28 修复表格、浮动、Flex 和多栏跨页问题。** 按 Spectacular 的 `TablePageFlow` 对齐：可拆长单元格在文本行边界续排；单行高于整页且无法再拆时，只在空页消费一次以保证分页前进，剩余部分按页边裁切。Compose 的 `TablePageFlow` 已实现同一策略；`ComplexPaginationRegressionTest.不可拆超高单行和表格行跨多页仍推进且原文只出现一次` 核对三种页高下的原文唯一、CFI、命中及可见行框，`TablePageFlowRegressionTest` 覆盖前页余高、跨行格续排和重复表头，`BlockFloatPaginationTest` 覆盖浮动跨页；三组回归通过。未改变既有字号和行几何。
- [ ] **29 校正 RTL、竖排、注音和混合字体。** 当前逻辑顺序、逐字框/点击、竖排行内对象、补充平面和 ruby 跨行已有回归；历史参照端 Source Han 字体不覆盖阿拉伯文，不能用于判断 RTL ink 差异。继续调整算法前需有授权且 SHA 固定、确实覆盖阿拉伯/组合标记、CJK 与 emoji 的字体输入；随后逐字符核对实际选中字体、可见字形、行框、UTF-16 来源、CFI、点击和选区。缺固定字体时保留现有实现，不以无字形截图作为验收。
- [ ] **30 固化基准与回归。** `StageFiveDeterministicBenchmarkTest` 和独立 JVM 汇总脚本覆盖长章分批、带 `contentRevision` 的同行滚动、500 章搜索、模式往返和反向跨章；工具单测 26 项通过。修复首帧尺寸后的 `3c9b7e2c` 已与 `005503d` 在同一 MEIZU 20 / Android 16 / 120 Hz、同三本书和探针完成 Release 对照。探针源码为 `214762f5`，指纹 `57bc9732af3a02c9b8d6c6f13ee26252cb40a1654373f9856de60eb5270e584e`；两份完整报告无错误或缺项，滚动协议完整（正反各两次），63 次关书租约检查均干净。比较仍未达标：mixed/open P50/P95 193.08/235.81→158.79/203.75 ms（中位数下降 17.76%，未达 20%）；其中首屏分页 P50 115.21→93.20 ms，测量调用 197→127、测量墙钟 P50 29.32→22.79 ms，但 `readyToPaperCommit` P50 27.36→27.44 ms 不变，说明端到端还差约 4.3 ms 才过目标。mixed/reflow 139.68/166.26→99.83/150.64、notes/open 134.51/138.19→82.86/96.01、notes/reflow 87.50/99.41→61.26/77.87、plain/open 151.63/169.60→94.45/104.36、plain/reflow 101.43/114.24→67.71/82.98 ms。跨章等待 P50/P95 760.86/789.22→215.06/231.40 ms。翻页超预算帧 5/737→32/728（0.678%→4.396%），滚动 1/1373→3/1262（0.073%→0.238%），均回退；无缺帧报告。峰值 PSS 360329→372718 KiB（候选比基线高 3.44%，但仍远高于 220 MiB 峰值绝对目标）；原 `closed` 采样 PSS P50/P95 203616/262400→200104/243629 KiB。新增关书后即刻、250ms、1s 诊断各 63 轮：候选 PSS P95 234.36→232.94→232.94 MiB，Java 已用堆 P95 124.69 MiB，native 已分配堆 P95 42.43→39.11 MiB；到 1s 仍高于 PSS 目标，单轮配对中仅 2 轮各新增 1 次 GC。该变化不能单独归因到某类残留资源。工具提交 `ec423f90` 增加图层命中/miss/录制时间与 VSYNC 帧关联，新 probe `c2804048b8eff9b527c859a28adefa8abb81798563737a291578d5bab2c8f917` 的 baseline/candidate Release 均已成功构建，尚待同机采集。基线 `~/Documents/EPUB-perf-94b49be6.json` SHA-256 `006f3495f8fdf2899b30a822eb81e7f4f6a34275a5b7989ae561df4ce486e000`；候选 `~/Documents/EPUB-perf-4d4a0ca0.json` SHA-256 `b84a430d008134bfb9be80a4f14d05cd236367e14a1b0b71f1879a97243a484c`；完整比较 `/tmp/epub-memory-005503d-3c9b7e2c.json`。仍需定位 mixed/open 与帧率回退，验证性能目标，不以关书延迟采样代替绝对内存门槛。

早期 Android Release 真机采样（旧探针，数据不与上面的同探针对照混用）在 MEIZU 20 / Android 16 / 120 Hz / 1080×2400 采集，生产源码提交 `a3a04a4c`，输入指纹 `60770f25`，探针指纹 `f68e39050ddd6b09b24e97684ebaed116a49ec0bae4d3f93d8712d96aa5d5b12`。三种合成书各采集 21 轮开书和 21 轮重排（首轮预热、其余 20 轮统计），报告无错误，272 个计时样本、3,129 个帧记录、189 个资源观测、3,079 个阶段观测、289 个 PSS 采样（含启动、周期采样及 63 次关书点）。开书 P50/P95：mixed 168.87/187.15 ms、notes 111.31/125.26 ms、plain 89.72/93.26 ms；重排 P50/P95：107.90/122.28、81.47/83.50、56.60/60.79 ms。翻页、命中导航、未命中等待 P50/P95 分别为 182.98/187.22、182.31/185.16、214.39/223.48 ms。帧记录无丢报；翻页、命中、未命中、滚动超帧预算比例为 0.23%、0%、0.56%、0.08%。跨章滚动方向协议完整，前后往返各两次。

旧探针采样峰值 PSS 为 280,964 KiB（274.38 MiB），出现在 `plain-18/open`；当时关书 63 点 PSS P50/P95/最大值为 198.86/257.19/271.89 MiB。63 次资源检查均无未归还任务、owner 或字节租约；缓存估算峰值章节 35,002,390 B、关书只读快照 34,998,870 B、字体 34,650,284 B、图片 24 B、编码数据 88 B。相同 `plain` 只读快照估算 34,998,870 B 的 21 次关书样本，PSS 实测范围为 170,233–269,433 KiB；相同 `mixed` 估算值也对应相差约 114 MiB 的进程样本，说明进程 PSS 不能单独归因给章节缓存。`ChapterCacheBudget` 的闭书估算仍保留发布时字体成本（plain 约 33 MiB），而 `BookFonts.loaded` 在关闭后为零；不要把历史估算计费误当成存活章节内存。Android Activity 级 `AssetFontPool` 会跨会话保留字体对象，闭书资源检查不统计池中对象。旧报告还保留最后一次 `pagePublication`，并只等待一次 frame clock 后取 PSS。新探针已按第 30 项清除此引用、等待 frame commit 并采集即刻/250ms/1s 的 PSS、Java/native heap 与 GC；这些新数据仍不能区分 Activity 字体池、GPU/RenderThread 等其他类别，也不足以单独决定图层容量。`005503d` → `9d90ab9e` 原始报告 `EPUB-perf-36a7cec3.json` / `EPUB-perf-02a5f714.json` 是旧探针历史对照；新探针的当前结论和报告指纹见第 30 项。

优先回归 `TablePageFlowRegressionTest`、`RepeatedSourceScrollIndexTest`、`FloatOccupancyTest`、`FlexColumnParityTest`、`MulticolPaginationTest`、`VerticalPagePositionTest`、`HorizontalRubyLayoutTest`、`RunFontClusterSelectionTest`。最后一项依赖外部字体，便携套件会排除它。排版修复允许有明确原因的页界变化，提交时列出受影响的样书、页码、修复前后截图和 CFI 核对结果。

## 验证与交付

### 1. 本地回归

从项目根目录运行。按 [README 的环境与字体说明](../README.md#android-与-macos-示例应用的离线字体输入) 准备 JDK 17、Android SDK 36、Gradle 缓存及仓外字体。`EPUB_READER_FONTS_DIR` 指向通过 [reader-fonts.tsv](../composeApp/reader-fonts.tsv) 校验的两款 Moyu 字体和许可目录。`COMPOSE_EPUB_CAPTURE_FONTS` 指向四款思源 OTF 所在目录，macOS 的 `DesktopFontStretchTest` 也会读取此变量。iOS 编译需 macOS 和 Xcode。

```sh
# 第二阶段最小回归，其他阶段可替换为相应测试类名
./gradlew --offline -PportableDesktopTests=true :composeApp:desktopTest \
  --tests '*ReaderSessionTest' --tests '*ReaderStablePagesTest' \
  --tests '*PageTurnPendingPagesTest' --tests '*ReaderPaginationCancellationTest'

# 阶段交付前执行，checkPublicApi 同时检查两个库的 ABI
./gradlew --offline --continue -PportableDesktopTests=true \
  :composeApp:desktopTest :composeApp:testDebugUnitTest \
  :composeApp:compileKotlinIosArm64 :composeApp:compileKotlinIosSimulatorArm64 checkPublicApi
```

基线便携桌面通过 2,283 项，缺少冻结 `table.epub` 跳过 1 项，Android 单测通过 541 项。该次还设置了 `COMPOSE_EPUB_FOOTNOTE_LINEHEIGHT_INPUT`。便携套件另有[显式排除项](../composeApp/build.gradle.kts#L53-L73)，不能当作完整排版验收。完整套件按 README 准备外部输入后运行 `./gradlew --offline :composeApp:desktopTest --rerun`。记录缺失样本和跳过原因，勿靠放宽断言消除失败。

### 2. 桌面性能与排版对照

macOS 下在基线和候选工作区分别运行。`OUT` 指向同一仓外目录，`LABEL` 分别设为 `before` 和 `after`，每次输出子目录须尚不存在。`BOOK` 指向同一份测试 EPUB 的绝对路径。性能脚本省略 `--epub` 时使用固定的五章样本。

```sh
python3 tools/run_macos_session_benchmark.py --runs 5 --out "$OUT/session-$LABEL"
python3 tools/capture_compose.py --epub "$BOOK" --fonts "$COMPOSE_EPUB_CAPTURE_FONTS" \
  --preset snapshot --out "$OUT/layout-$LABEL"
```

两次采集完成后，`STEM` 取样书文件名去掉 `.epub` 的部分。对 `portrait`、`landscape`、`default` 重复采集时分别使用新的输出目录。

```sh
python3 tools/compare_layout.py "$OUT/layout-before/$STEM/layout.json" \
  "$OUT/layout-after/$STEM/layout.json" --checks --details --tolerance 0.5
```

检查原文、页数、行区间、行框和 CFI，几何容差单位为 CSS px。另对同环境生成的页面 PNG 做解码后 RGBA 比较。出现差异时从第一处变化的行或对象追踪，记录字体、图片和裁剪条件。性能改动要求输出保持一致，既有跨引擎差异单列。

### 3. Android 真机对照

用同一份采集工具从已提交的两个版本构建。首轮 `BASE=005503d`，后续阶段改成上一阶段已验收的提交。`CANDIDATE` 为待验收提交，`OUT` 为仓外目录。脚本通过 `git archive` 提取代码，未提交的修改不会进入 APK。

```sh
python3 tools/build_android_benchmark.py --revision "$BASE" --out "$OUT/android-before"
python3 tools/build_android_benchmark.py --revision "$CANDIDATE" --out "$OUT/android-after"
```

在同一台设备上依次运行两个隔离基准包 `dev.composeepub.demo.benchmark`，分别从 `Download/EPUB-performance` 导出报告，保存为 `before.json` 和 `after.json`。保持系统、刷新率、视口、密度、字体、采集器与样书一致。无真机时明确标记待测。

```sh
python3 tools/compare_android_benchmark.py "$OUT/before.json" "$OUT/after.json"
```

- [采集器](../tools/android_benchmark/BenchmarkActivity.kt) 对混排、脚注、长正文各跑 21 轮，首轮单列。常规用例没有传 `contentRevision`。验证磁盘恢复和指纹时需给两版增加相同的独立场景，固定内容版本，分别测缓存关闭、冷写、热读和失效。新旧探针的报告不能混比。
- [比较脚本](../tools/compare_android_benchmark.py) 默认要求各书开书、重排及未命中等待 P50 至少下降 20%，开书和重排 P95、采样峰值 PSS、关书后 PSS P95 回退不超过 5%，同章翻页和滚动超预算帧占比不升。关书后 PSS 少于 63 个样本的旧报告标为证据不足。**脚本的相对判定和上表的绝对目标分开报告**，保留原始结果与未达项。
- 两版各需至少 20 个未命中等待样本，四类手势各至少 300 个有效帧且无丢失报告，确认滚动跨章和 63 次关书检查。命中率提升导致未命中样本不足时，另外补测受控未命中，不能把缺样写成零等待。关书后核对活跃任务、图片所有者、字体及编码资源；只读页面快照估值单列。

### 5. 第30项桌面确定性基准

第 30 项的长章分批交付、带 `contentRevision` 的同行滚动、500 章高频搜索、模式往返和反向跨章样本由 [StageFiveDeterministicBenchmarkTest](../composeApp/src/desktopTest/kotlin/dev/composeepub/demo/performance/StageFiveDeterministicBenchmarkTest.kt) 执行，经 [run_stage5_benchmark.py](../tools/run_stage5_benchmark.py) 以独立测试 JVM 重复测量。第 2 版报告将 SHA-256 校验移出计时区，反向跨章只累计三次未命中末页的翻页等待和提交，排除前置跳转。搜索必须返回 216 个带来源的命中。旧报告需重新采集。

当前源桌面基线（5 个独立 JVM，每类 25 个样本；输入/校验值一致）报告在仓外 `/tmp/ComposeEpubStage5-baseline-20261227/summary.json`，输入集合摘要 SHA-256 为 `2b43ef5398ae0afcfe3f421523f77a3d6fed354bec9a9a0dc2d983d8d0f17a94`。长章分批 P50/P95 为 0.54/1.02 ms，同行滚动 3.09/4.34 ms，500 章搜索 53.64/67.74 ms，模式往返 0.23/0.29 ms，反向跨章 11.79/13.96 ms。每轮均输出调用线程和 JVM 全线程分配；报告留在仓外，不提交生成物。该基线不代表 Android 帧率或 PSS。

每轮 JSON 单列调用线程 `allocatedBytes` 和 JVM 全线程 `jvmAllocatedBytes`。后者包含异步搜索、分页及同期其他 JVM 线程的分配。汇总要求各轮校验值与输入一致，并输出耗时和两类分配量的中位数、P95、最小值和最大值。脚本回归用 `python3 -m unittest discover -s tools -p 'test_*benchmark.py'`。桌面结果只报告功能和局部成本，Android 隔离 Release 的真机帧与 PSS 继续按第 3 节单独采集，无真机时明确标记待测。

```sh
python3 tools/run_stage5_benchmark.py --runs 5 --out "$OUT/stage5-desktop"
```

### 4. 每项交付记录

按清单编号提交可独立回退的改动。交付说明至少填写以下内容，原始报告和样书留在仓外。

| 字段 | 要记录的内容 |
| --- | --- |
| 编号与改动 | 基线和候选提交、复现步骤、定位证据、修改入口、回退方式 |
| 正确性 | 原文无缺失、重复或错序，分页与 CFI 对照，书签、搜索、脚注、进度、翻页和滚动结果 |
| 工程验证 | 桌面与 Android 通过、失败、跳过数，iOS 两种目标编译，公开 API 和 ABI 结果 |
| 性能与资源 | 设备和输入、命中率、样本数、P50/P95、超预算帧分子和分母、峰值 PSS、关书残留、报告位置 |
| 未完成项 | 未测平台、缺失样本、已知回退、下一位接手人可直接执行的复现步骤 |
