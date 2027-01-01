# 独立 Android 交互采集入口交付

2026-12-06 合并交付：相对本轮只读主工程，overlay 仅含 11 个新增工具/测试/文档，以及现有 `tools/android_capture/AndroidLayoutCapture.kt` 的一行采集接线。runner 以主工程现有 S71 版本为底，保留 `prepareWithMetadata`、`paginateChapterWithImageMetadata`、`fullscreenVariant` 和取消检查；原 glyph 断言、候选、locale、比较器不改，也不新增诊断类型。正式 `MainActivity`、业务生产源码、manifest 和 Gradle 文件均不在 overlay 中。本轮只写合并 staging，未执行 Gradle、安装、手机控制、提交或推送。

## 实际支持的流程与限制

在系统文件选择器导入平铺六文件 ZIP；通过原生按钮运行；用系统创建文档选择器导出原始布局、PNG、原探针结果及独立安装证据；桌面执行 `collect` 复验。界面只有平台标准控件，按钮同时有中文可见文字和 `contentDescription`，按钮排在可增长状态文本前，状态为无障碍 live region；不依赖截图或坐标。没有新增依赖、权限申请或手机 shell 路径。

按最新指定使用独立包名 `dev.composeepub.demo.interactivecapture`，应用显示名为 `EPUB 隔离交互采集`。它与正式包 `dev.composeepub.demo`、既有采集包 `dev.composeepub.demo.capture` 都不同。脚本只构建，不执行安装；主代理安装前仍需确认固定的新包名没有未知既有安装，避免把同名旧工具当成新装。只清理该独立包自己 `cache/epub-capture` 下的输入或上轮输出，不卸载任何包。

**系统 Instrumentation 与托管原入口必须区分。** 官方 Android 16 的 ActivityManagerService（固定提交 `99b01a65cc4c104933788b3143285ab6bae65827`）14525–14534 行表明：当系统 `Build.IS_DEBUGGABLE` 为 false，且调用者既不是 root/shell/system，也没有已激活的 Instrumentation 时，`startInstrumentation` 抛出 `SecurityException`。这里检查的是系统构建，目标应用的 `debuggable=true`、同 UID 和同签名都不足以绕过。另有目标与仪器签名核对。普通量产手机无法在这些约束下保证启动真正系统仪器。

官方来源：

- [Android 16 ActivityManagerService 的固定源码](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/am/ActivityManagerService.java#14525)
- [Context.startInstrumentation 官方 API](https://developer.android.com/reference/android/content/Context#startInstrumentation(android.content.ComponentName,java.lang.String,android.os.Bundle))
- [Instrumentation 官方 API：onStart、getTargetContext、finish](https://developer.android.com/reference/android/app/Instrumentation)

因此提供两个明确命名的按钮：

1. `2. 尝试系统 Instrumentation`：真正调用 `Context.startInstrumentation`，记录返回值或原异常到 `system-start-attempt.json`。既有实跑记录为系统抛出 `SecurityException`，不能记为系统仪器通过。若其他系统接受，可能杀掉并重新启动该包进程；运行结束后重新打开隔离工具查看和导出。
2. `2. 运行原采集器（托管兼容模式）`：工作线程直接调用原 `AndroidLayoutCapture.onStart()`，仅注入本隔离包 Context、回收原 `finish`。`onStart`、测量、字体适配、glyph、位置和会话探针代码均不重写。证据标记 `hosted-original-instrumentation-onStart`；这不是系统挂载的 Instrumentation。`collect` 默认拒绝，必须显式加 `--allow-hosted-runner` 才接受此类数据。

原 runner 为 final；**构建脚本只在生成的临时工程副本**把类声明 `class AndroidLayoutCapture : Instrumentation()` 改为 `open class ...`，不改原仓或 S71 暂存文件。编译副本仍名 `AndroidLayoutCapture.kt`，类仍为 `dev.composeepub.demo.capture.AndroidLayoutCapture`。`runnerBridge` 记录原 SHA、编译 SHA 和确切变换。新仪器类是 `dev.composeepub.demo.capture.interactive.InteractiveLayoutCapture`；manifest 的 `targetPackage` 是独立 applicationId `dev.composeepub.demo.interactivecapture`，类所在 package 与 applicationId 不相等是有意设计。

## 既有实跑记录与本次合并边界

主代理提供的既有工具实跑 APK SHA-256 前缀为 `6d31cc3…`，执行方式为 `hosted-original-instrumentation-onStart`。本轮没有读取该 APK 或复跑设备，只保留所提供的摘要前缀，不补写完整 APK SHA。系统 Instrumentation 被 `SecurityException` 拒绝，托管原 `onStart` 实跑完成，两者必须分别记录。

既有真实段落记录为 132 组、264 张 PNG；复算退出码 0 只说明记录完整及 PNG 文件/ARGB 指纹一致。像素观察为 tail 0/120 匹配、120/120 不同，primary 0/12 匹配、12/12 不同，`glyphVerdict=unsupported`。这不是 generic 尾族、主族来源或实际 glyph 验收通过；本轮 Python 合成夹具也不替代这些设备记录。

合入的交互源码保留既有安全区修复：原生 `Theme.Material.Light.NoActionBar`，根 ScrollView 按实际 WindowInsets 设置四边 padding；API 30+ 使用系统栏与显示切口 Insets，API 24–29 使用实际 systemWindowInsets，并在 API 28+ 合并切口安全区。每次重新计算而非累加，启用 fillViewport，五个按钮位于可增长状态文本之前。没有硬编码系统栏高度、新增依赖或修改全局设置。

实际比对发现，指定不可变工具快照中的 runner SHA-256 为 `d4ddb25e28acf2b0353f5a53549f620c8dfc633012f743e0f5aab3e7191926dd`，仍是旧图片分页入口且没有真实段落 probe 调用；主工程现有 S71 runner 为 `e9201fba607c71cbc2ff2200c5e098c6f210f452ee846fd3d00b9f39e5aa76cd`。因此本轮采用后者，只增加真实段落采集调用，未用快照 runner 覆盖。新源码合入后，主代理必须基于 **S72 最终生产源码**重新编译工具并核对实际构建身份；既有 APK/设备记录不能证明这个新组合已编译或运行。参考：[Android 官方 View 安全区处理](https://developer.android.com/develop/ui/views/layout/edge-to-edge)、[WindowInsets 官方 API](https://developer.android.com/reference/android/view/WindowInsets)。

## 主代理构建与使用

以下为主代理后续命令，本轮未执行。示例以 overlay 已合入且 S72 生产源码已定稿为前提。`--capture-tools` 支持部分覆盖目录，其余原工具仍读 `--project/tools`；若主 runner 在本轮基线后又有变化，应只迁移下述一行接线，不能覆盖后续生产配套更新。

```sh
# 从 ComposeEpubDemo 根目录执行。
project="$PWD"
stage="${TMPDIR%/}/epub-capture-s72-run-01"
builder="$project/tools/build_interactive_android_capture.py"

# build-01 必须尚不存在；默认 --offline，复用原 Gradle 构建方法。
python3 -B "$builder" build --project "$project" --out "$stage/build-01"

# 尚未合入时，可从本次 overlay/tools 运行 builder，并增加：
# --capture-tools <本次合并staging>/overlay/tools
# 源工程是无 .git 的完整暂存树时，增加 --identity-checkout "$project"；
# 其真实生产源码摘要仍来自 --project 指定的实际构建树，并非只凭 HEAD。

python3 -B "$builder" pack-input --project "$project" \
  --build "$stage/build-01" --epub <本机样本.epub> \
  --fonts <四款冻结SourceHan字体目录> --preset snapshot --out "$stage/input-01.zip"

# 主代理通过 AndroMeld/文件提供器把 APK 和 ZIP 交给系统：
# 确认没有未知同名工具，用系统安装器安装新 APK，打开“EPUB 隔离交互采集”；
# 点“1. 选择输入 ZIP”，在系统选择器选择文件提供器的 input-01.zip；
# 点系统入口记录真实拒绝，或显式点托管兼容模式；等待原采集器结束；
# 点“3. 导出结果 ZIP”，在系统创建文档选择器保存到可回收的文件提供器。

python3 -B "$builder" collect --project "$project" --build "$stage/build-01" \
  --epub <同一份本机样本.epub> --zip <文件提供器回收的结果.zip> \
  --out "$stage/result-01" --allow-hosted-runner

# 真正系统仪器结果无需 --allow-hosted-runner。
# 后续原 compare_layout.py 命令不变；配置差异和 glyph 失败不能改报通过。
```

构建输出为 `interactive-capture.apk`、`artifact.json`、`build-identity.json`。构建记录真实源文件逐项摘要、生产聚合摘要、原工具聚合摘要、包含桥接后的采集摘要、checkout HEAD/状态、生成 manifest/Gradle 文件摘要；构建期间源输入改变则不发布。`captureSourceSha256` 包含编译的采集 Kotlin、原 Python 工具及新构建脚本，不包含身份 JSON 自身。

输入恰含根目录 `request.json`、`input.epub` 及 `SourceHan{Serif,Sans}SC-{Regular,Bold}.otf`。请求结构沿用原七字段，三个来源身份字段必须匹配 APK 内置身份；不允许用户用输入 JSON 冒充另一次构建。`width/height` 为 1–2048 整数，字号 1–128；request 最大 64 KiB，EPUB 最大 256 MiB，每字体最大 64 MiB，总展开量最大 512 MiB。重复、额外文件、目录、路径穿越和空文件被拒绝。Python 拒绝链接/加密 ZIP；Android 只向自建私有目录写白名单普通文件，不创建归档声明的链接，按实际流字节限额，ZipInputStream 校验 CRC。

导出最多 2 GiB，只允许固定证据文件、标准平铺 `sNNN-pNNN.png`，以及下述新探针明确记录的受限子目录 PNG。布局和原探针 JSON 不重写；原 runner 返回非 `RESULT_OK` 仍为失败。原失败堆栈、已有的部分布局/PNG 可导出诊断，但 `collect` 不发布成功目录。`collect` 调用原 `capture_validation.validate_capture`，保留 schema、EPUB SHA、完整 spine、PNG 命名/块 CRC/尺寸和 CFI 等全部既有检查，另核对请求、四个字体摘要、来源身份及实际安装包证据。原 glyph 断言仍在原 runner 内执行，本工具没有补造或修改探针结果。

## 真实段落探针的 264 张 PNG 与重复运行

配套说明见同目录 `ANDROID_PARAGRAPH_GENERIC_PROBE.md`。若 `layout.json.engine.productionParagraphGenericProbe.status` 为 `recorded`，必须有按下标 0–131 连续排列的 132 条记录；每条仅接受 `production.pixels.png = paragraph-generic-probe/q-N.png` 与 `independentGeneric.pixels.png = paragraph-generic-probe/g-N.png`。Android 导出逐项读取这 264 个路径，不遍历打包整个子目录或 cache。`collect` 从有界布局生成相同白名单，拒绝记录或 ZIP 中的重复、路径穿越、符号链接及额外子目录/文件，按原目录恢复，要求全部文件存在并逐项核对记录中的 `pngSha256`；保留原单文件和总量限制。无该字段或状态为 `unsupported/error` 时不新增任何文件许可，兼容旧采集。

本入口只保证 PNG 完整回收和文件 SHA 对应，不在 `collect` 内运行诊断像素算法、改判差异或补造 glyph 结论。主代理回收后独立执行已有复算器：

```sh
python3 -B "$project/tools/verify_paragraph_generic_probe.py" \
  "$stage/result-01"
```

`CaptureEvidence.clearPreviousResults → CaptureBundle.clearParagraphProbe` 在下次运行前先预检固定 `cache/epub-capture/paragraph-generic-probe`：只允许本探针生成的普通 `q-N.png/g-N.png`，N 为 0–131；发现未知文件、子目录、符号链接（含悬空链接）即拒绝，不先删除已通过预检的部分文件。全部通过后只逐文件删除并移除空目录，避免原探针的 `check(mkdirs())` 因遗留目录误报 error。导出也对路径各层执行公开 `Os.lstat` 链接检查。输入重新导入复用同一探针预检，再替换本包固定 capture 根；替换和临时导入树清理逐层 lstat，不使用会跟随符号链接的递归删除，不触及其余 cache。这里保留既有实现，不把既有实跑结论外推为 S72 合并源码的重复运行验收。

## 两类独立安装身份

交互工具自身：运行时实际读取 `applicationInfo.sourceDir` 的 APK 字节计算 SHA-256，并通过 PackageManager 读取当前签名证书；证据位于 `interactive-result.json.installedPackage`。桌面与本次 `artifact.json` 的真实构建 APK SHA/证书对比，包名和 splits 也检查。上传前的 APK 哈希本身不代表安装后核验；这里的安装身份仍是应用内读取后由桌面比对，不冒充外部特权安装证明。

正式包：manifest 显式加入且只新增 `<queries><package android:name="dev.composeepub.demo"/></queries>`。原采集器结束之后（成功/失败均保留原结果），`InstalledFormalApk.capture` 仅查询固定正式包的 ApplicationInfo.sourceDir 和 signingInfo，流式复制实际 base APK，同时计算 SHA-256/证书 SHA。单独输出 `installed-formal-apk.json`；可读时带回 `installed-formal-base.apk`（最多 256 MiB），供主代理与预期正式 APK 逐字节核对。找不到、不可读取或超限均记 `unsupported`，保留实际原因/异常，不阻断原采集；桌面也接受这些如实不可用状态。若连本工具私有证据文件都无法写入，记录系统日志而保留原采集结果，桌面显示 `not-recorded`。未读取正式包私有数据或其他应用，也不安装/覆盖/卸载正式包。正式 base 的读取结果不能外推为 splits、运行中进程或完整安装集合已复验。

## 文件清单与真实调用点

以下 7 个交互工具文件相对本轮主工程均为新增；另有配套文档列出的 4 个真实段落文件，以及原 runner 的一行接线。overlay 共 12 文件，生产源码没有合并项：

| 新文件 | 实际调用点 |
| --- | --- |
| `tools/build_interactive_android_capture.py` | CLI `build → stage_project → 原 copy_project/add_probe/build_apk`；`pack-input → ZIP`；`collect → 原 validate_capture` |
| `tools/android_interactive_capture/InteractiveCaptureActivity.kt` | 新 manifest launcher；原生按钮调用 SAF 导入/导出、公开 startInstrumentation、托管原入口 |
| `tools/android_interactive_capture/CaptureBundle.kt` | Activity 的 `importInput/export`；证据层的 `root/digest` |
| `tools/android_interactive_capture/InteractiveLayoutCapture.kt` | 新 manifest instrumentation；Activity 托管按钮；桥接原 `onStart/finish`，不改测量 |
| `tools/android_interactive_capture/InstalledFormalApk.kt` | `CaptureEvidence.finish → InstalledFormalApk.capture`；只读固定正式包安装证据 |
| `tools/test_interactive_android_capture.py` | unittest discover；ZIP、请求、类声明变换、manifest target/query、覆盖目录、APK/正式包证据及失败不发布边界 |
| `tools/ANDROID_INTERACTIVE_CAPTURE.md` | 本交付、来源、命令及限制说明 |

本轮只读主工程中的原文件 SHA-256（完整交付 SHA、diff 及来源比较由 overlay 外的交付清单记录）：

| 原文件 | SHA-256 |
| --- | --- |
| `tools/capture_android.py` | `97fe400f3810b5cb2baf33c68aa56d571ee6ddf5eed08037a604937682b3a8c3` |
| `tools/android_capture/AndroidLayoutCapture.kt` | `e9201fba607c71cbc2ff2200c5e098c6f210f452ee846fd3d00b9f39e5aa76cd` |
| `tools/capture_validation.py` | `3fddb7599e73279411faa35b59e64ebe597a165842c7932c6c7805392c766f74` |
| `tools/compare_layout.py` | `0329695d23b4d8868e7b62622e70f6b368c2b6637959065e339148b13ca308c4` |
| `tools/ANDROID_CAPTURE.md` | `8536c65444c59f9f5dcca4ea4a7271b28264056b0c021cb40665a99d47eb2547` |

## 已做和待做验证

交互 unittest 共 23 项，覆盖旧字段兼容、264 个明确记录路径、穿越/重复/漏图/链接拒绝、实际子目录恢复及被改动文件 SHA 拒绝发布等。与原工具 23 项、真实段落复算器 9 项合计 55 项；本轮在独立工作副本执行，结果及命令见 overlay 外的交付报告。传输夹具与矩阵是合成数据，不声称真实 TLR/PNG、实际安装身份或 glyph 已验收。类桥接测试只验证临时副本添加 `open`，不允许改写原 `onStart`。

合入后的轻量测试命令（测试临时目录放工程外）：

```sh
mkdir -p "$stage/.test-tmp"
TMPDIR="$stage/.test-tmp" python3 -B -m unittest discover -s "$project/tools" \
  -p 'test_*.py' -v
python3 -B "$builder" --help
```

Python 入口分成构建、六文件打包和桌面回收复验三个 CLI 动作，新诊断仅增加受限路径矩阵和文件 SHA 回收校验；未加入比较逻辑、字体策略、网络/服务器或额外库。构建与回收编排保留既有线性文件发布顺序，因此个别编排函数超过 40 行；本轮不借合并重构已实跑实现。

**本轮未执行 Gradle 或设备操作；S72 最终生产源码与此工具 overlay 的重新编译、安装及真机复验尚未完成。** 主代理后续应保留新的构建身份与实际 APK 摘要，既有 `6d31cc3…` 结果仅作历史记录。托管入口使用同一应用 Context 手动调用原 `onStart`，不具备系统挂载的 Instrumentation lifecycle，不能替代系统仪器启动证明。无后台服务/保活/跨进程断点续采；进程被杀后只查看残留状态，不改报成功。
