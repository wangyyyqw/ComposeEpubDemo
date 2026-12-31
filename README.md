# Compose EPUB

Kotlin Multiplatform EPUB 阅读引擎。应用可以自行管理页面、目录、书签和阅读进度，也可以直接嵌入 Compose 阅读区域。仓库中的阅读器演示了如何把这些能力接入完整应用。

| 模块 | 用途 |
| --- | --- |
| [epub-engine](epub-engine) | 解析 EPUB、处理 CSS 和字体、分页、绘制页面、搜索、命中测试、导航与原文位置恢复。排版后端使用 Compose UI。 |
| [epub-compose](epub-compose) | 可选阅读组件。提供左右覆盖翻页、连续滚动和脚注交互，传递依赖引擎。 |
| [composeApp](composeApp) | 示例宿主。管理文件导入、书架、偏好、菜单、书签和进度存储。 |

自建阅读器时，只接入 `epub-engine` 即可取得分页结果。本版支持在翻页提交前同时绘制两页，宿主决定何时画、画在哪个画布上、各页配色与标注，以及松手后提交还是回弹。见[纯引擎离屏示例](sdk/examples/engine/src/commonMain/kotlin/Read.kt)和[预览回调说明](docs/API使用指南.md#宿主自行绘制翻页过程)。引擎仍依赖 Compose UI 排版。

## 安装候选版 0.2.0-rc.2

本候选版包含[按书内日夜样式排版](docs/API使用指南.md#按书内日夜样式排版)、渐变色相路径及脚注与行内背景修复。翻页接口与首版不兼容，升级前请阅读[从首版迁移](docs/快速接入.md#从首版迁移)。

将 `compose-epub-0.2.0-rc.2.zip` 解压到宿主项目的 `libs/compose-epub-0.2.0-rc.2/`。在 `settings.gradle.kts` 的 `dependencyResolutionManagement.repositories` 中加入文件仓库，保留 `google()` 和 `mavenCentral()`。

```kotlin
exclusiveContent {
    forRepository { maven { url = uri("libs/compose-epub-0.2.0-rc.2/repository") } }
    filter { includeGroup("dev.composeepub") }
}
```

在 `commonMain.dependencies` 中选择一个入口。

```kotlin
implementation("dev.composeepub:epub-compose:0.2.0-rc.2")
// 自建界面时改用 implementation("dev.composeepub:epub-engine:0.2.0-rc.2")
```

使用阅读组件时，先启用 Compose Multiplatform 和 Kotlin Compose 编译插件。在 Compose 界面中传入平台引擎和本地 EPUB 路径。宿主按书保存位置，阅读区域退出时自动释放会话。

```kotlin
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubReader
import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubReadingRequest
import okio.Path

@Composable
fun ReaderScreen(
    engine: EpubEngine,
    file: Path,
    saved: String?,
    save: (String) -> Unit,
    showError: @Composable (Throwable) -> Unit,
) {
    EpubReader(engine, EpubReadingRequest(file, saved), onCfiChanged = save, showError = showError)
}
```

支持 Android API 24+、桌面 JVM 17、iOS KMP 真机和模拟器 arm64。尚未发布到公共 Maven 仓库。详见[快速接入](docs/快速接入.md)、[API 使用指南](docs/API使用指南.md)、[公开 API 与发布审计](docs/公共API与第三方接入审计.md)、[多看扩展兼容性](docs/多看扩展兼容性.md)和[授权范围](THIRD_PARTY_NOTICES.md)。

## 从源码打包

两个库、随包示例和独立验收工程共用 [SDK 版本号](sdk/version.txt)。临时仓库和归档文件按版本区分。重建旧版 `0.2.0-rc.1` 请在提交 `c7d9df1` 的独立目录中打包。修改发布内容时分配新版本，日常验证使用下方的开发快照。

在配置好 JDK 17、Android SDK 36 和 Xcode 的 macOS 上执行。首次缺少依赖时去掉 `--offline` 重试。两个库都无需示例应用的字体。

```sh
./gradlew --offline packageEpubSdk
(cd build/distributions && shasum -a 256 -c compose-epub-0.2.0-rc.2.zip.sha256)
```

任务检查公开签名，在 `build/sdk/<版本>/` 暂存 ZIP，检查包内版本、文档和各平台产物后解压。随包的独立宿主只使用解压仓库中的 EPUB 库，纯引擎和含组件两轮测试都通过后，才将 ZIP 和同名 `.sha256` 交付到 `build/distributions/`。同名文件已存在时只接受相同内容。打包和发布本地快照请分两次调用 Gradle。

打包后可用 `python3 -m unittest discover -s tools -p test_epub_sdk.py` 复验。测试在临时目录中替换候选包的版本、库文件和宿主用例，确认失败不交付、同名不同内容不覆盖。没有本地候选包时只检查接入坐标与随包工程配置。

### 本地开发快照

```sh
./gradlew --offline :epub-engine:publishToMavenLocal :epub-compose:publishToMavenLocal
```

在宿主的 `settings.gradle.kts` 中配置仓库。

```kotlin
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { mavenLocal() }
            filter { includeGroup("dev.composeepub") }
        }
        google()
        mavenCentral()
    }
}
```

宿主的 `build.gradle.kts` 只需选择一个入口。示例使用 Kotlin 2.2.21、Compose Multiplatform 1.9.3，Android 最低 API 24，桌面 JVM 目标为 17。

```kotlin
kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation("dev.composeepub:epub-compose:0.2.0-rc.2-SNAPSHOT")
            // 自建界面时，将上一行替换为以下依赖
            // implementation("dev.composeepub:epub-engine:0.2.0-rc.2-SNAPSHOT")
        }
    }
}
```

### 验证第三方接入

[integration/consumer](integration/consumer) 是独立 Gradle 工程，只通过 Maven 坐标消费发布包。完成本地发布后可运行以下命令。测试会自行生成两章 EPUB，无需另备样书。

```sh
./gradlew --offline -p integration/consumer desktopTest
./gradlew --offline -p integration/consumer -PwithReader desktopTest
```

第一条验证图片解码、采样与预算、离线及缓存策略、取消加载、行框与来源、竖排列、表格与图片、配色绘制、宿主字体回退、完整位置互通、跨页高亮、目录、搜索、重排、滚动、书内链接、图文脚注及会话释放。第二条还验证组件换书、正文绘制、左右覆盖翻页、按钮与拖动、切换连续滚动和退出释放。

验证 `0.2.0-rc.2` 请直接在[解压包内运行验收](docs/快速接入.md#验证解压包)。旧版 `0.2.0-rc.1` 缺少 `layoutForColorScheme`，请用其自带的测试。使用与解压包匹配的源码时，可在上述两条命令中追加 `-PepubSdk=/解压目录的绝对路径`，按包内的 `version.txt` 选取版本，只从该目录的 `repository/` 解析 `dev.composeepub`。

### 检查版本兼容性

在已配置 Android SDK 与 Xcode 的 macOS 上运行 `./gradlew --offline checkPublicApi`。首次缺少 Kotlin 校验工具时去掉 `--offline`。检查覆盖两个库的桌面、Android 和 iOS 签名，只读取已审核的版本基线。普通模块 `check` 也会执行对应校验。源码示例和类型别名另用上面的独立工程验证。

提交公开接口变更前，按[兼容性检查与基线更新说明](docs/引擎能力与公共API审计.md#版本兼容性检查)审核签名差异。使用 Maven 本地仓库时，确认宿主解析到本次构建的快照。验证候选版时，改用解压包的独占仓库配置。

## 运行阅读器 Demo

示例应用支持书架导入。阅读布局可选左右覆盖和连续滚动，左右覆盖支持拖动和点击翻页。桌面端支持方向键、Page Up、Page Down 和 Esc。

使用 JDK 17 和 Gradle Wrapper。Android 构建还需要 Android SDK 36，并在 `ANDROID_HOME` 或 `local.properties` 中配置 SDK 路径。先尝试 `--offline`。若命令报告缓存缺少依赖，移除 `--offline` 补齐缓存后重试。

| 平台 | 命令与产物 |
| --- | --- |
| Android | `./gradlew --offline :composeApp:assembleDebug`。APK 位于模块的 `build/outputs/apk/debug/`。 |
| iOS 模拟器 | 在 Xcode 中打开 `iosApp/ComposeEpubDemo.xcodeproj`，选择 `ComposeEpubDemo` scheme 和 arm64 模拟器。若 Xcode 脚本报告缓存缺失，以环境变量 `COMPOSE_GRADLE_ONLINE=1` 重跑 `xcodebuild`。 |
| iOS 真机 | 在 Xcode 中选择真机并配置自己的签名团队。 |
| macOS | `./gradlew --offline :composeApp:run` 启动，`./gradlew --offline :composeApp:packageDmg` 生成 DMG。 |
| Windows | 在 Windows 上使用 `gradlew.bat --offline :composeApp:run` 启动。有 WiX Toolset 3 时可运行 `gradlew.bat --offline :composeApp:packageMsi`。 |

桌面安装包位于模块的 `build/compose/binaries/main/` 下。Windows 工作流在 GitHub Windows runner 上运行可移植测试并构建 MSI 与便携分发。窗口启动检查仅在手动触发并勾选 `run_window_smoke` 时执行，默认关闭。

macOS 可先运行 `./gradlew --offline :composeApp:createDistributable` 生成本地 `.app`，验证后再打 DMG。本机使用 Homebrew OpenJDK 17 时，Compose 的 vendor 检查会拦截打包；可在命令中加 `-Pcompose.desktop.packaging.checkJdkVendor=false`，生成后必须实际启动检查。验收期间可用 `_JAVA_OPTIONS='-Duser.home=/绝对路径/隔离目录'` 启动 `.app/Contents/MacOS/ComposeEpubDemo`，让书库写入独立目录。

### Android 与 macOS 示例应用的离线字体输入

构建 Android 和 macOS 示例应用时需要预先准备 `MoyuSerif-Regular.otf`、`MoyuSerif-Bold.otf` 和原始 `LICENSE.txt`。固定来源为 Spectacular 提交 `9da4dc26870cc849df83b3e770aa829e7a96ba65` 的 `apps/reader_mobile/assets/fonts/`，三个文件的字节数和 SHA-256 以 `composeApp/reader-fonts.tsv` 为准；不要使用当前工作树或其他同名字体替代。

将三个文件放在仓外同一目录，通过 `EPUB_READER_FONTS_DIR` 或 Gradle 属性 `-PreaderFontsDir` 指定；同时设置时属性优先。本地验收目录的用法：

```sh
export EPUB_READER_FONTS_DIR="$PWD/../ComposeEpubDemo验收/font-inputs/moyu-serif-9da4dc26870cc849df83b3e770aa829e7a96ba65"
./gradlew --offline :composeApp:assembleDebug
# macOS 日常测试和打包使用同一输入
./gradlew --offline -PportableDesktopTests=true :epub-engine:desktopTest :composeApp:desktopTest :composeApp:createDistributable
# 也可显式传入同一目录：
./gradlew --offline -PreaderFontsDir="$EPUB_READER_FONTS_DIR" :composeApp:assembleDebug
```

`prepareReaderFontAssets` 校验全部输入，再将两份字体、许可和清单打包到 APK 的 `assets/reader-fonts/` 或 macOS 的 classpath `reader-fonts/`。macOS 运行、测试和打包均依赖此任务。未指定目录、缺文件、大小或摘要不符都会使构建失败；任务不会下载字体或退回其他字体。字体二进制和生成资源不提交到 Git。

此供应接入正式 Android 和 macOS 阅读路径，来源加载记录不代表最终 glyph 身份。Windows 保留无内置应用资产的桌面路径。M0 对照采集所需的四份思源字体仍由采集工具独立配置，不与这里的两份 Moyu 字体混用。

## 验证与复现

### EPUB 样式适配记录与测试书

从现在起，每次适配 EPUB 样式，都要在同一次变更中记录对应的 CSS 和 HTML，重新生成《EPUB 样式适配回归》并复查新增章节。以前的适配不回填。

普通章节以相同版心、根字号、行高和字体下的 Chrome 为对照。阅读器先扣除安全区、页眉页脚和阅读边距，再将正文视口交给排版引擎。普通页的阅读信息由阅读设置控制。根背景可以覆盖纸面，背景的固定定位、尺寸和是否加载成功都不改变正文宽度。百分比上下外边距按包含块宽度计算。

- 分页模式沿用墨屿的整页背景规则。`html` 背景按整张纸定位和绘制，包含阅读边距及安全区。`html` 透明且无背景图时，`body` 背景传播到根，只绘制一次。纸面的中心与正文高度、空段落和根盒边距无关。`background-size: 100%` 按纸宽等比缩放，若图片高于纸面，超出部分按 `background-position` 裁剪。
- 分页时，若 `body` 只有一个正常文流背景盒，作者指定高度及 `background-size: cover`，该盒只有一个排版块且边框盒恰好占满版心，则背景按整张纸等比覆盖，保留作者的背景定位、文字颜色及 Flex 布局，隐藏阅读角标。存在外边距、圆角、变换或裁剪路径时，仍按普通盒绘制。图片与屏幕比例不同时，`cover` 会裁掉超出纸面的部分。
- 未传播的 `body` 与普通元素遵循 Chrome 的盒模型。`background-origin` 决定定位区域，`background-clip` 决定绘制范围，百分比内边距按包含块宽度计算。固定背景按视口定位。参见 [CSS 背景定位与裁剪](https://www.w3.org/TR/css-backgrounds-3/#background-origin)。
- 普通文流中，百分比高度以直接包含块的确定高度为基准。中间层高度随内容变化时，子元素的百分比高度按 `auto` 排版，百分比最小、最大高度不再限制内容。含百分比的 `calc()` 同理。版心高度不能代替缺失的父级高度，百分比内边距仍按包含块宽度计算。
- 横排普通正文按阅读设置覆盖全局基础字号和行高，行内相对字号和段落的 `em` 首行缩进跟随正文。保留内嵌字体、局部指定的字号和行高，以及固定像素行高。普通段落仅含换行标签时也按阅读行高占位。标题、图文混排中的换行、浮动、表格和 Flex 布局不套用此覆盖。
- 阅读模式下，左右外边距均为 `auto` 的普通横排定宽块按父内容盒限宽，先扣除内边距和边框，再遵守作者的最小宽度。子元素的百分比外边距按最终内容宽度计算。百分比宽度、单侧自动外边距和定位脱离文流的元素沿用原有规则。
- 普通定高容器内的块级正文排得下时，超出页底的定高补白不挤走末行。底部内边距和边框仍需留位，页内能容纳的定高保持不变。祖先行高不超过自身字号的 1.05 倍，且段落字号小于直接父级的 90% 时，保留书内字号和行高。
- 普通横排定高块只有硬换行时，按声明高度整块占位。当前页已有内容且余量不足时，整个块移至下一页。空页放不下时仍只占一页，保留换行来源、内边距和边框。正文、图片和显式分页继续按原规则排版。
- 单行 Flex 内容本身能放进一页时，底部内边距和边框随该行绘制，保留内容盒的高度和居中位置。仅尾部装饰越界不另起空白页。多行或超高内容仍按可用空间分页。
- Flex 直接子项未从书内样式获得行高时，文字按字体自然行高排版。子项和祖先声明的行高照常生效，普通正文仍使用阅读行高。
- 包裹块级内容或插图的普通容器以书内字号计算字体相对宽高、尺寸限制和相应的边框、内外边距。阅读器的书内初始字号为 16px，作者声明的根字号和嵌套字号参与计算。文字按阅读字号排版，保留内嵌字体和相对行高。百分比外边距仍以包含块宽度为基准，左右自动外边距平分外框之外的可用空间。
- 横排短文本外框只包裹一条不超过 40 个字符的文字时，若局部样式用 `em` 指定宽度、未自定字号且左外边距非 `auto`，则宽度和内外边距按阅读字号计算。多段、含插图或显式换行的外框沿用普通容器规则。
- 空标题等空文本块按书内字号计算外边距，再按正常文流折叠。仅有可折叠空白时也沿用此规则。标题中有文字、图片、换行或生成内容时保留原有阅读排版。普通段落的阅读段距只补足作者未指定的上下边距。
- 段落中只有一张行内图时，文字基线、行高和图片的 `vertical-align` 一起决定行盒高度。图高小于行高时仍保留行内空间。块级图、缺图占位、多看出血图和依赖自动外边距的独立图沿用各自的布局。
- 脚注或尾注定义里的链接即使也标为 `noteref`，指回同章正文锚点时仍按回链处理。正文保留引用段落与注号，注文由弹窗显示。指向另一条有定义标记的注文时保留注释引用。
- 读取内嵌字体时优先匹配完整包内路径。仅当大小写不同且归档中只有一个匹配项时才恢复实际路径。依然要求字体在清单中登记，同名冲突或目录不同的资源按原有来源顺序回退。
- 文件名、类名、图像比例、标题层级、字数、卡片结构、封面元数据与同目录的窄图均不能单独指定版式。普通 SVG、连续图片及 Flex 项遵循各自的 CSS 盒模型。
- 重排章节中，`h1` 至 `h6` 包裹的独立竖图可按悬浮封面显示。首个书脊项的独立竖图带有 `alt="封面"` 或 `alt="Cover Image"` 等明确语义时，普通块和 Flex 容器也可使用悬浮封面。此时允许短边小于 600 像素，使用章节实际引用的图片，无需与 OPF 声明路径相同。分卷封面需由标题的 `title`、`epub:type` 或 `role="doc-cover"` 标明。原图宽高比不超过 0.9，除首章标注的封面外，短边至少 600 像素。带有正文、图注、链接、装饰或受限尺寸的图片保留原排版。
- 独立 SVG 仅含一张占满视框的竖图时，按章节路径解析 `image` 的 `href`、`xlink:href` 或嵌套 `img` 的 `src`，与 OPF 中 EPUB 3 的 `cover-image` 或 EPUB 2 的 `meta name="cover"` 所指资源匹配。匹配后按声明封面选择资源，不要求短边达到 600 像素。允许外层 SVG 的 `preserveAspectRatio="none"`，以原图宽高比绘制前景。书架扫描所得的回退图、其他目录的同名图、带偏移、裁切或叠图的 SVG 仍按普通文流排版。
- 仅包含行内文字的横排块按阅读覆盖后的实际字号计算 `em` 宽度，百分比和固定像素宽度仍按原规则计算。普通空白折叠后按所在字体测量，居中排版保留不换行空格和全角空格的宽度。
- 纯图片段落中的行内图片保留各自的百分比宽度、比例和外边距。阅读段距可覆盖通用样式的上下外边距清零，局部指定的边距及重要声明优先。相邻普通段落的垂直外边距按文流折叠。
- 阅读模式下，无装饰且无尺寸约束的普通占位段落若只含宽空格（U+2002、U+2003、U+3000）和普通空白，不生成文字行盒，也不补阅读段距。带可见背景、边框、指定宽高或最小尺寸的宽空格段落保留行盒，负外边距照常折叠。正文内部的空格、显式换行和预排版文本照常保留。宽度大于零且不超过 1em 的表格单元格若用 em 或百分比指定字号，按作者字号基准解析字形、列宽和相对行高。
- 文字浮动按作者指定的宽度换行。单字宽的列保留字号、行高和负外边距，同侧浮动在剩余宽度内依次并排。`clear: both` 让后续内容从左右浮动外边距盒的最低处继续，不累加各列高度。
- 重排章节仅有一张独立竖图时，未指定宽度或指定 85% 至 100% 宽度的 `img`，以及单图占满视框的简单 SVG 也可使用同目录的 `~slim`，无需声明为 OPF 封面。窄版宽高比更接近整张纸且能解码时，按自身比例居中覆盖整屏，隐藏本页阅读信息。没有合适窄版时保留原有排版。带图注、链接、局部裁切或叠图的 SVG 不参与切换。
- OPF 声明的独立封面无需多看全屏标记。优先选择同目录同名的 `~slim` 图片，允许跨扩展名，多个候选选等比覆盖整屏时裁切最少的一张。普通封面命中窄版或直接引用窄版时，宽高分别贴合纸面，隐藏阅读状态栏。图片比例和纸面不同会拉伸，无裁切、留白或悬浮层。
- 重排书脊声明 `duokan-page-fullscreen` 且独立单图匹配 OPF 封面时，仅在没有可用窄版或窄版解码失败时按原图计算保留比例 `min(图宽高比 / 纸面宽高比, 纸面宽高比 / 图宽高比)`。达到 92% 时等比居中覆盖，否则使用 85% 悬浮封面。两种方式都隐藏阅读状态栏。窗口适配、交互页和固定版沿用原规则。
- 多看左右全屏封面（`duokan-page-fullscreen-spread-left`、`duokan-page-fullscreen-spread-right`）优先使用同目录同名 `~slim` 窄版，缺少或解码失败时使用原图。按声明贴左或贴右、垂直居中、等比覆盖整页，隐藏阅读状态栏。方向优先于 92% 阈值和悬浮封面。普通全屏封面仍按上一条处理。
- 独立 `img` 的 `max-width` 和 `max-height` 均为 `100%` 时，按章节路径核对 OPF 声明的封面资源，也可由图片的 `alt="Cover Image"` 或元素的封面语义确认。允许文档白底，沿用竖图和尺寸检查。仅有尺寸上限、带图注或有装饰的普通插图仍按 CSS 盒模型排版。
- 独立竖图也可由章节文件名标明封面。去掉目录和扩展名后按完整名称匹配，例如 `x1cover.xhtml`、`Vol-2-Cover.xhtml`。固定宽度按当前版心计算，至少达到版心宽度的 85% 才参与悬浮封面判断。判断封面时忽略阅读器给纯图行添加的段距，保留作者外边距限制，仍检查原图比例、尺寸和文档内容。普通插图、缩略图和明确指定高度的图片保留原文流。
- 已有封面语义的独立图片允许 `margin: 0 auto` 水平居中。仅在上下外边距为零且左右均为 `auto` 时放宽外边距检查。普通图片保留 CSS 盒模型和多看出血规则。
- 悬浮封面按整屏尺寸等比适配后缩放至 85% 并居中。背景使用同一张图片居中裁切、模糊铺满，前景保留原图比例并添加圆角和阴影。该页隐藏阅读信息，其他页沿用阅读设置。
- 重排章节只有一张可见的 `img`，且作者 CSS 同时指定 `width: 100%` 和 `height: 100%` 时，沿用墨屿的单图铺页规则。图片按整张纸等比居中显示，包含安全区和阅读边距，即使原书写了 `object-fit: fill` 也不拉伸。图片和纸面比例不同会在两侧或上下对称留白。该页隐藏阅读页眉、页脚与设备信息，翻到普通页后沿用原设置。
- 单图铺页不依赖章节位置、书名、类名或图片文件名。混排正文、图集、链接、受限容器、装饰和缺图保留普通排版。只指定图片宽度且没有合适窄版时，仍按版心自适应。显式版式优先。
- 多看保留出血、图集、音频、全屏与窗口适配。EPUB 全书版式读取 `rendition:layout`，书脊项的 `rendition:layout-pre-paginated` 或 `rendition:layout-reflowable` 优先。固定版沿用已有单图绘制能力，复杂固定版仍有局限。参见 [EPUB 3.3 版式声明](https://www.w3.org/TR/epub-33/#layout)。

1. 在 [tools/epub_styles](tools/epub_styles) 中按顺序新增一对同名文件，例如 `001-标题居中.css` 和 `001-标题居中.html`。从 `001` 开始，每种独立场景一个三位编号。`000` 是使用说明，不计入适配记录。
2. CSS 保留复现所需的选择器、声明顺序和媒体条件。HTML 写符合 XHTML 语法的正文片段，保留必要的祖先结构、类名和行内样式，用原创短文替换原书内容。涉及整页选择器时可保留完整的 `<body>` 元素。在片段开头用 HTML 注释写明复现条件和预期效果。
3. 将原创 PNG 和静音 M4A 放在与记录同名的目录中，HTML 用 `Images/文件名.png` 和 `Audio/文件名.m4a` 引用。全书唯一的 `cover.png` 会标为 OPF 封面，`cover~slim.png` 只作为候选资源打包。CSS 引用 `Fonts/probe.ttf` 可使用项目自制的多边形字形。
4. 在仓库根目录运行以下命令。[生成脚本](tools/build_style_epub.py) 按编号把全部记录合入一本 EPUB，每条记录有独立的章节、样式表和目录入口。需要声明书脊版式时，在同名 `.properties` 文件中写入 OPF 的 `itemref` 属性值。缺少配对文件、内容为空或编号重复时生成失败。

```sh
python3 tools/build_style_epub.py --out "$HOME/Documents/EPUB样式回归-$(date +%Y%m%d-%H%M%S).epub"
```

修复后打包新 APK，在真机上用原书、原页和原阅读设置对照修复前后的截图。测试 EPUB 用于后续回归，按编号打开对应章节，对照 HTML 注释复查。仅提交记录源文件，生成的 EPUB 保留在仓外。输出路径须为已有目录下的新文件。

| 编号 | 样式记录 | 复查要点 |
| --- | --- | --- |
| 001 | 表格图文换行 · [CSS](tools/epub_styles/001-表格图文换行.css) · [HTML](tools/epub_styles/001-表格图文换行.html) | 图片换行后说明只出现一次，图片按列宽等比缩放，同行小图两侧的文字都保留。 |
| 002 | 图文表格自动列宽与分页 · [CSS](tools/epub_styles/002-图文表格自动列宽与分页.css) · [HTML](tools/epub_styles/002-图文表格自动列宽与分页.html) | 按图片原宽参与自动分列，图像等比缩放。能在新页放下的图文行整体换页，图框完整。 |
| 003 | 制作信息跨页与字体回退 · [CSS](tools/epub_styles/003-制作信息跨页与字体回退.css) · [HTML](tools/epub_styles/003-制作信息跨页与字体回退.html) | 封面等比铺满内容宽，跨页时上下内边距只留在首尾，作者完整留在第一页。缺少 Songti 时正文按字体栈回退到无衬线。 |
| 004 | 标题行内脚注图标 · [CSS](tools/epub_styles/004-标题行内脚注图标.css) · [HTML](tools/epub_styles/004-标题行内脚注图标.html) | 图标内的不换行空格保留原文位置，不撑高 1em 图标。与空标签对照，标题框等高。 |
| 005 | 全屏封面与窄版选图 · [CSS](tools/epub_styles/005-全屏封面与窄版选图.css) · [HTML](tools/epub_styles/005-全屏封面与窄版选图.html) | SVG 单图匹配 OPF 声明，选用同目录橙色窄版全屏显示。 |
| 006 | 跨页书籍卡片 · [CSS](tools/epub_styles/006-跨页书籍卡片.css) · [HTML](tools/epub_styles/006-跨页书籍卡片.html) | 364 × 500，字号 20。卡片两页水平居中，侧影连续且页缝无暗边。封面宽度为内容区的 40%，等比缩放并保留圆角。手写字体缺失时汉字回退到应用宋体。 |
| 007 | Flex 单页书籍卡片 · [CSS](tools/epub_styles/007-Flex单页书籍卡片.css) · [HTML](tools/epub_styles/007-Flex单页书籍卡片.html) | Flex 按版心可用空间布局。标题 24px、内边距 20px 不随阅读字号缩放，封面宽 40%，高度按原图比例计算。 |
| 008 | SVG 独立封面 · [CSS](tools/epub_styles/008-SVG独立封面.css) · [HTML](tools/epub_styles/008-SVG独立封面.html) | 相对路径引用 005 的 OPF 封面。选中窄版后按纸面宽高拉伸，不受 SVG 视框限制。 |
| 009 | 单图扉页 · [CSS](tools/epub_styles/009-单图扉页.css) · [HTML](tools/epub_styles/009-单图扉页.html) | 保留正文边距与作者的 5pt 外边距。图片按包含块宽度等比显示，图像尺寸和长宽比不触发整页。 |
| 010 | 块级书籍简介卡片 · [CSS](tools/epub_styles/010-块级书籍简介卡片.css) · [HTML](tools/epub_styles/010-块级书籍简介卡片.html) | 保留 body 上下内边距和自动左右外边距，标题 32px、简介 17px。按可用高度分页，分片遵循作者的 box-decoration-break。 |
| 011 | 全屏背景卷首页 · [CSS](tools/epub_styles/011-全屏背景卷首页.css) · [HTML](tools/epub_styles/011-全屏背景卷首页.html) | 根背景按 cover 覆盖纸面。标题框按版心布局，保留注音、1.1em 标题、0.6em 副标题及 1px 分隔线。 |
| 012 | 标题包裹的独立封面 · [CSS](tools/epub_styles/012-标题包裹的独立封面.css) · [HTML](tools/epub_styles/012-标题包裹的独立封面.html) | 非首章，只有类名和图片替代文字。保留 h1 的盒模型和阅读信息，与 032 对照。 |
| 013 | 透明头图出血与引文字体 · [CSS](tools/epub_styles/013-透明头图出血与引文字体.css) · [HTML](tools/epub_styles/013-透明头图出血与引文字体.html) | `qrbleed: left top right` 沿用多看三边出血规则。纸宽 384px 时，720 × 254 透明图等比显示为 384 × 135.5px，纯色背景贴顶、贴左右，底边随引文结束。文字保留版心和 2em 缩进，优先使用书内楷体，缺失时按作者字体顺序回退。 |
| 014 | 全屏背景书籍简介 · [CSS](tools/epub_styles/014-全屏背景书籍简介.css) · [HTML](tools/epub_styles/014-全屏背景书籍简介.html) | 根背景与局部遮罩分别按画布和元素盒绘制。Flex 在版心布局，保留作者 1.1 倍行高、图片比例及 33 MiB 测试字体的“甲”字形。 |
| 015 | 连续图片独立扉页 · [CSS](tools/epub_styles/015-连续图片独立扉页.css) · [HTML](tools/epub_styles/015-连续图片独立扉页.html) | 连续图片按原顺序进入文流，保留 1em 外边距、100% 宽度和各自的 CFI。只在空间不足或作者指定时换页。 |
| 016 | 独立制作信息页 · [CSS](tools/epub_styles/016-独立制作信息页.css) · [HTML](tools/epub_styles/016-独立制作信息页.html) | 浮动字段按卡片可用宽度换行。标题 28px、信息行 13px，封面宽为卡片内容的 65%，保持 428∶616。 |
| 017 | 竖排双语连续分栏 · [CSS](tools/epub_styles/017-竖排双语连续分栏.css) · [HTML](tools/epub_styles/017-竖排双语连续分栏.html) | 版心 364 × 715、字号 20。正文 `vertical-rl` 每栏宽 35px，原文在右，译文向左接排，整列跨页。保留作者字体、注音和竖排标点。译文 `rgba(var(--rgb), calc(var(--opacity) * 1%))` 为 12% 的淡粉色，圆角 4px、内边距 12px、上下外边距 8px。翻页优先使用书脊方向，未指定时整页竖排向右滑看下一页。 |
| 018 | SVG 独立内封 · [CSS](tools/epub_styles/018-SVG独立内封.css) · [HTML](tools/epub_styles/018-SVG独立内封.html) | SVG 使用包含块宽度及原始 viewBox，按 xMidYMid meet 等比居中，保留正文边距。 |
| 019 | Flex 独立献词页 · [CSS](tools/epub_styles/019-Flex独立献词页.css) · [HTML](tools/epub_styles/019-Flex独立献词页.html) | 居中范围为版心，保留 2em 缩进和上下各 0.5em 外边距。增减文字或包裹空样式 span 不改变布局规则。 |
| 020 | 固定背景内容介绍 · [CSS](tools/epub_styles/020-固定背景内容介绍.css) · [HTML](tools/epub_styles/020-固定背景内容介绍.html) | 原样保留缺失的 fly.png 和 ss.jpg、空段及行内元素。引文按版心宽度换行，保留 2em 缩进，不补造装饰行。 |
| 021 | 逐字粗体标题与上标链接 · [CSS](tools/epub_styles/021-逐字粗体标题与上标链接.css) · [HTML](tools/epub_styles/021-逐字粗体标题与上标链接.html) | 版心 364 × 715、字号 20px。整段逐字加粗的部标题、副标题为 19px，居中注号 15px，章标题 17px。苹方缺失时系统黑体以半粗显示粗体。正文随设置缩放，上标链接默认蓝色带下划线，作者可改色或取消下划线。 |
| 022 | 独立横向 Flex 简介卡片 · [CSS](tools/epub_styles/022-独立横向Flex简介卡片.css) · [HTML](tools/epub_styles/022-独立横向Flex简介卡片.html) | 横向 Flex 按版心布局，简介行高 1.3 倍。封面含边框宽为内容区的 40%，等比缩放。保留 12px 书形图标及 8px 间距。 |
| 023 | 独立图集与多看音频 · [CSS](tools/epub_styles/023-独立图集与多看音频.css) · [HTML](tools/epub_styles/023-独立图集与多看音频.html) | 版心 364 × 715、阅读字号 20px、行高 1.6 倍。标题“甲”显示书内多边形字形，`local()` 别名仅作后备。标题上距 19px、行高 26px。八张图分两行，每张宽 20% 且等比缩放。虚线上下各留 0.5em，保留两枚多看音频图标，样书使用半秒静音。 |
| 024 | 独立固定背景制作说明 · [CSS](tools/epub_styles/024-独立固定背景制作说明.css) · [HTML](tools/epub_styles/024-独立固定背景制作说明.html) | 版心宽 364px、根字号 20px 时，卡片距版心顶部 10px，左右分别留 23.64px 和 63.64px，宽 276.72px。保留 28px 圆角、内嵌字体和等比覆盖的固定背景。 |
| 025 | 固定背景与百分比外边距 · [CSS](tools/epub_styles/025-固定背景与百分比外边距.css) · [HTML](tools/epub_styles/025-固定背景与百分比外边距.html) | 版心宽 364px 时，段落上距为 364 × 98% × 80% ≈ 285.38px，从版心顶端量起。根字号 20px 时，三行居中，字号 15px、行高 19.5px，背景圆环保持正圆。 |
| 026 | 普通文流与标签变化 · [CSS](tools/epub_styles/026-普通文流与标签变化.css) · [HTML](tools/epub_styles/026-普通文流与标签变化.html) | 同一居中 Flex 内，直接文字与包裹 span 的段落等宽等高。相邻粗体标签不改变 18px 字号。40 字与 41 字仅按剩余宽度自然换行。 |
| 027 | 多看显式全屏 · [CSS](tools/epub_styles/027-多看显式全屏.css) · [HTML](tools/epub_styles/027-多看显式全屏.html) · [书脊](tools/epub_styles/027-多看显式全屏.properties) | 本章 itemref 显式声明 duokan-page-fullscreen。窄竖屏按多看规则选择 005 的橙色窄图，无需匹配 OPF 封面。 |
| 028 | EPUB显式固定版 · [CSS](tools/epub_styles/028-EPUB显式固定版.css) · [HTML](tools/epub_styles/028-EPUB显式固定版.html) · [书脊](tools/epub_styles/028-EPUB显式固定版.properties) | 本章 itemref 显式声明 rendition:layout-pre-paginated。固定版单图等比居中，使用 005 的原图，不启用多看窄版选择。 |
| 029 | 根背景定位与画布绘制 · [CSS](tools/epub_styles/029-根背景定位与画布绘制.css) · [HTML](tools/epub_styles/029-根背景定位与画布绘制.html) | 透明根元素承接 body 背景。360×920 纸面上，图片等比缩放至 360×800，上下各留 60px。空段落和段距不影响居中。 |
| 030 | 整页根背景与普通盒背景 · [CSS](tools/epub_styles/030-整页根背景与普通盒背景.css) · [HTML](tools/epub_styles/030-整页根背景与普通盒背景.html) | html 的竖图按纸宽等比居中。body 的白色底仅覆盖自身内边距盒。子块的蓝色渐变仅占内容盒右半边，四周浅色内边距等宽。 |
| 031 | 独立单图整页等比居中 · [CSS](tools/epub_styles/031-独立单图整页等比居中.css) · [HTML](tools/epub_styles/031-独立单图整页等比居中.html) | 无书脊扩展声明。Flex 内的单图在 360×800 纸面上完整铺满，在 400×800 纸面上左右各留 20px。页眉页脚隐藏，图片不变形。 |
| 032 | 标题包裹的悬浮封面 · [CSS](tools/epub_styles/032-标题包裹的悬浮封面.css) · [HTML](tools/epub_styles/032-标题包裹的悬浮封面.html) | 标题声明封面语义。360×800 纸面上前景宽 306px，水平、垂直居中，四周可见全屏模糊衬底，带圆角和阴影，隐藏阅读状态栏。 |
| 033 | OPF 声明的 SVG 悬浮封面 · [CSS](tools/epub_styles/033-OPF声明的SVG悬浮封面.css) · [HTML](tools/epub_styles/033-OPF声明的SVG悬浮封面.html) | 600×800 视框引用 700×960 的声明封面。窄版按纸面宽高拉伸铺满，移除窄版时在 360×800 纸面上显示约 306×420 的悬浮原图。对照 018 的普通 SVG。 |
| 034 | 容器相对尺寸与纯图行盒 · [CSS](tools/epub_styles/034-容器相对尺寸与纯图行盒.css) · [HTML](tools/epub_styles/034-容器相对尺寸与纯图行盒.html) | 364px 版心中，18em 内容宽 288px，外框宽 304px，左右各 30px，上距 145.6px。正文从 16px 放大到 20px 后由三行变四行，星饰高 16px，各占 26px 行盒。背景等比覆盖。 |
| 035 | 空标题外边距与普通 SVG · [CSS](tools/epub_styles/035-空标题外边距与普通SVG.css) · [HTML](tools/epub_styles/035-空标题外边距与普通SVG.html) | 书内基准为 16px，阅读字号在 16、20、24px 间切换时，空标题折叠后的上距均为 13.4px。364px 版心左右各留 5pt，普通 SVG 约为 350.67 × 526px，等比缩放并保留阅读信息。 |
| 036 | 脚注回链与字体路径大小写 · [CSS](tools/epub_styles/036-脚注回链与字体路径大小写.css) · [HTML](tools/epub_styles/036-脚注回链与字体路径大小写.html) | 首尾引文和两个注号均保留，点按分别显示对应注文。“甲”使用书内自制字形。364px 版心、20px 字号时卡片宽 344px，背景为 `#e7f0fd`，圆角 10px，内边距和首行缩进均为 20px，行高 30px。 |
| 037 | Flex 单行分页与自然行高 · [CSS](tools/epub_styles/037-Flex单行分页与自然行高.css) · [HTML](tools/epub_styles/037-Flex单行分页与自然行高.html) | 364×713 版心内，100vh 内容盒加上下各 20px 内边距只排一页，卡片宽 264px，中心距版心顶端 376.5px。标题和副标题按 24px、16px 字号取自然行高，引文为 1.5 倍行高。保留内嵌字形、圆角、阴影和等比覆盖的背景。 |
| 038 | 百分比高度与正文行高 · [CSS](tools/epub_styles/038-百分比高度与正文行高.css) · [HTML](tools/epub_styles/038-百分比高度与正文行高.html) | 364×713 版心、20px 字号、1.6 倍行高、10px 段距下共 2 页。父级高度为 auto，300% 容器随内容结束，无空白尾页。正文行高 32px，首行缩进 40px。保留内嵌字形、半透明圆角边框和等比覆盖的背景。 |
| 039 | 定宽居中容器与紧凑行高 · [CSS](tools/epub_styles/039-定宽居中容器与紧凑行高.css) · [HTML](tools/epub_styles/039-定宽居中容器与紧凑行高.html) | 364×713 版心、20px 字号下，600×800px 居中外框内的卡片宽 327.6px，上距 43.68px。标题居中，正文 16px、行高 20.8px、首行缩进 32px，末行与底边同页。保留内嵌字形、半透明底色、圆角、边框、阴影和等比覆盖的背景。 |
| 040 | 定高块仅含换行 · [CSS](tools/epub_styles/040-定高块仅含换行.css) · [HTML](tools/epub_styles/040-定高块仅含换行.html) | 364×713 版心内，600×800px 的居中块只含一个 `<br/>`。保留 800px 流高，不为多出的 87px 生成空白页。`body` 背景整页居中等比覆盖，图中圆形保持正圆，保留图片自身的边线。 |
| 041 | OPF 封面窄版选择 · [CSS](tools/epub_styles/041-OPF封面窄版选择.css) · [HTML](tools/epub_styles/041-OPF封面窄版选择.html) | 无全屏声明。1000×1333 的 SVG 引用原图，360×800 纸面使用 540×1200 橙色窄版等比铺满，无悬浮层。 |
| 042 | 独立单图窄版选择 · [CSS](tools/epub_styles/042-独立单图窄版选择.css) · [HTML](tools/epub_styles/042-独立单图窄版选择.html) | 非封面 SVG 引用蓝色原图。360×800 纸面显示 540×1200 橙色窄版，四边无留白，隐藏阅读信息。宽屏上原图更匹配时按普通 SVG 排版。 |
| 043 | 单字宽文字浮动与清除 · [CSS](tools/epub_styles/043-单字宽文字浮动与清除.css) · [HTML](tools/epub_styles/043-单字宽文字浮动与清除.html) | 364×713 版心、20px 基准字号下，标题右外边距为 −1em，12 段 1em 宽的文字从右向左并排。正文行高 1.1em，末尾清除浮动后全章 1 页，背景等比覆盖整纸。 |
| 044 | 行内标题与纯图段距 · [CSS](tools/epub_styles/044-行内标题与纯图段距.css) · [HTML](tools/epub_styles/044-行内标题与纯图段距.html) | 364px 版心、阅读字号 20px 时，105% 字号的标题宽 10em（210px），六个橙色色块一行居中，保留五个空格。图片每行两张，宽度各占 40%。段距从 0 调为 10px 后，相邻图片行的起点间距增加 10px。 |
| 045 | 混合字号首行与绘制裁剪 · [CSS](tools/epub_styles/045-混合字号首行与绘制裁剪.css) · [HTML](tools/epub_styles/045-混合字号首行与绘制裁剪.html) | 题图上、左、右出血。正文缩进 2em，红色粗体首字放大至 2em，与正文共用基线。缩窄版心触发软换行时，首行无白线，续行无重复笔画。混排段落在断行和对齐后按行独绘，裁剪范围包含行盒和字形上下沿，选区与分页沿用原布局。 |
| 046 | 标题对齐拼写纠错 · [CSS](tools/epub_styles/046-标题对齐拼写纠错.css) · [HTML](tools/epub_styles/046-标题对齐拼写纠错.html) | 图片上外边距 30%，宽 50%，等比居中。两行提示居中并保留多看脚注，复用字体类的正文不居中。仅 h1–h6 和带 cover、title、chapter-title、preface-title、subtitle 类的 p 在无有效对齐且方向唯一时纠错（各 title 类允许数字后缀）。ennter、cener、cenetr、centre 归为 center，rihgt 归为 right，letf、lrft、lft 归为 left。 |
| 047 | 强制分页后标题背景出血 · [CSS](tools/epub_styles/047-强制分页后标题背景出血.css) · [HTML](tools/epub_styles/047-强制分页后标题背景出血.html) | 强制分页后保留一个空行。正常文档流中的标题有非透明底色和上内边距，负上外边距的绝对值同时不小于空行占高和上内边距时，仅将首片背景向上延伸到纸面顶部。标题宽度、边框、文字坐标和分页高度保持不变。 |
| 048 | 独立整页背景与文字颜色 · [CSS](tools/epub_styles/048-独立整页背景与文字颜色.css) · [HTML](tools/epub_styles/048-独立整页背景与文字颜色.html) | 9∶20 纸面上，背景图四边贴屏且上下完整，白色“封面”在 Flex 盒中居中，无阅读角标。图像比例随纸面等比缩放。 |
| 049 | 宽空格占位与单字宽表格 · [CSS](tools/epub_styles/049-宽空格占位与单字宽表格.css) · [HTML](tools/epub_styles/049-宽空格占位与单字宽表格.html) | 364×713 版心、阅读字号 20px、段距 10px 时，首段不占行，边框上距约 28.5px。80×280px 内容盒和 1px 边框保持固定，白底中英文标题上移 225px 遮住两侧边线。署名列字号、行高和列宽均为 8px，“著”在框内。 |
| 050 | 双上限独立图片封面 · [CSS](tools/epub_styles/050-双上限独立图片封面.css) · [HTML](tools/epub_styles/050-双上限独立图片封面.html) | 白底、零边距、居中单图。样书用 006 的 1228×1669 竖图，在 360×800 纸面上前景约 306×416，居中且背景模糊铺满，不显示阅读状态栏。 |
| 051 | 固定宽度分卷封面 · [CSS](tools/epub_styles/051-固定宽度分卷封面.css) · [HTML](tools/epub_styles/051-固定宽度分卷封面.html) | 章节名 `x1cover.xhtml`，无作者 CSS，图片 `width="900"`、空 alt。360×800 纸面上自制竖图约 306×416，等比居中，模糊背景铺到四边，隐藏阅读状态栏。 |
| 052 | SVG 内嵌 img 声明封面 · [CSS](tools/epub_styles/052-SVG内嵌img声明封面.css) · [HTML](tools/epub_styles/052-SVG内嵌img声明封面.html) | 518×751 视框中的 `img src` 引用 005 的 OPF 封面。窄屏优先窄版，无窄版时按实际位图比例悬浮居中，背景铺满并隐藏阅读状态栏。对照 033 的 `image` 和 018 的普通插图。 |
| 053 | 多看全屏封面裁切比例 · [CSS](tools/epub_styles/053-多看全屏封面裁切比例.css) · [HTML](tools/epub_styles/053-多看全屏封面裁切比例.html) · [书脊](tools/epub_styles/053-多看全屏封面裁切比例.properties) | 360×800 纸面优先显示 005 的橙色窄版。移除窄版后，700×960 原图在 360×800 纸面上悬浮居中，在 360×500 纸面上等比覆盖。两种模式均隐藏阅读状态栏。 |
| 054 | 首章独立图片封面 · [CSS](tools/epub_styles/054-首章独立图片封面.css) · [HTML](tools/epub_styles/054-首章独立图片封面.html) | 样书将本项放在使用说明之前，验证首章语义。Flex 包裹的 428×616 竖图与 OPF 封面不同，360×800 纸面上约 306×440，居中且背景模糊铺满，隐藏阅读状态栏。对照非首章 012。 |
| 055 | 水平自动外边距封面 · [CSS](tools/epub_styles/055-水平自动外边距封面.css) · [HTML](tools/epub_styles/055-水平自动外边距封面.html) | 标题指定左、上、右出血，图片宽 100%、高度自动、外边距为 `0 auto`。360×800 纸面上 006 自制竖图约 306×416，等比居中，模糊背景铺满，隐藏阅读状态栏。 |
| 056 | 三边出血与负外边距 · [CSS](tools/epub_styles/056-三边出血与负外边距.css) · [HTML](tools/epub_styles/056-三边出血与负外边距.html) | 章首无水平缩进的 `duokan-bleed: lefttopright` 容器内，100% 宽单图按纸宽等比占位。360 像素纸宽对应 250 像素图高，透明区域透出固定云纹，后文保留正文顶部内距。负外边距 `-1em` 的首字可伸出版心，普通图片按包含块计算。 |
| 057 | 负外边距链接图片 · [CSS](tools/epub_styles/057-负外边距链接图片.css) · [HTML](tools/epub_styles/057-负外边距链接图片.html) | 链接外层使用 `margin: 5% -5%`，图片没有类名。第一张图按扩宽后的包含块等比缩放，越出版心的部分可显示并点击，最远到纸边。第二张图受普通版心限制，两图均保持 10∶1。 |
| 058 | 负外边距正文与纯图间距 · [CSS](tools/epub_styles/058-负外边距正文与纯图间距.css) · [HTML](tools/epub_styles/058-负外边距正文与纯图间距.html) | 阅读字号 20px、行高 1.6 时，纯图容器顶部 1em 按书内 16px 计算，图片宽 50% 并保留透明留白。正文两侧为 -2em，仅在字行越过纸边时收回版心，首行缩进 40px，行高 32px。居中署名沿用作者行高。 |
| 059 | 宽空格装饰与短文本外框 · [CSS](tools/epub_styles/059-宽空格装饰与短文本外框.css) · [HTML](tools/epub_styles/059-宽空格装饰与短文本外框.html) | 364×713 版心、20px 字号和 1.6 倍行高下，红色圆角块高 37.8px，与白色标题重叠。黑白条目内容宽 320px，左内距 14px，含边框宽 340px。第一页 9 条，下一页 1 条，星空背景等比覆盖。 |
| 060 | 左全屏分卷封面 · [CSS](tools/epub_styles/060-左全屏分卷封面.css) · [HTML](tools/epub_styles/060-左全屏分卷封面.html) · [书脊](tools/epub_styles/060-左全屏分卷封面.properties) | 原书 nm001.html 的独立图片带有 alt="cover"，未匹配 OPF 主封面。样书复用 006 的自制图，无窄版，360×800 纸面等比覆盖，保留左侧、裁去右侧，隐藏阅读状态栏。 |
| 061 | 右全屏分卷封面与窄版 · [CSS](tools/epub_styles/061-右全屏分卷封面与窄版.css) · [HTML](tools/epub_styles/061-右全屏分卷封面与窄版.html) · [书脊](tools/epub_styles/061-右全屏分卷封面与窄版.properties) | 右侧全屏对照。复用 042 的自制原图及同名窄版，优先用窄版贴右等比覆盖，隐藏阅读状态栏。 |
| 062 | 多行标题与行内装饰 · [CSS](tools/epub_styles/062-多行标题与行内装饰.css) · [HTML](tools/epub_styles/062-多行标题与行内装饰.html) | 原书 fm001.xhtml。标题继承 130% 行高，字号 150%，换行后的红底带 2px 上下内边距。按相邻自然字框、内边距及边框的重叠量补足行距，首行基线不随第二行装饰移动。保留外框 30% 上边距、25% 左边距、右侧出血与圆角，固定背景等比覆盖。样书复用 059 星空图和自制测试字体。 |
| 063 | 右全屏封面与原图裁切 · [CSS](tools/epub_styles/063-右全屏封面与原图裁切.css) · [HTML](tools/epub_styles/063-右全屏封面与原图裁切.html) · [书脊](tools/epub_styles/063-右全屏封面与原图裁切.properties) | 《晋末长剑》封面含空 h2 和宽度 100% 的图片。样书与 060 使用同一张自制原图，核对左右裁切方向相反。即使保留比例低于 92%，右边缘仍贴纸面，左侧允许裁切，隐藏阅读状态栏。 |
| 064 | 普通全屏窄版保留比例 · [CSS](tools/epub_styles/064-普通全屏窄版保留比例.css) · [HTML](tools/epub_styles/064-普通全屏窄版保留比例.html) · [书脊](tools/epub_styles/064-普通全屏窄版保留比例.properties) | 《“太空漫游”四部曲》用 SVG 引用 OPF 封面。720×1280 窄版在 720×1600 纸面上纵向拉伸 25%，中英文标题与分隔线应完整。样书复用 005 的 540×1200 窄版，在 360×640 和 360×800 纸面均应铺满四角并隐藏阅读状态栏。 |
| 065 | 直引窄版封面 · [CSS](tools/epub_styles/065-直引窄版封面.css) · [HTML](tools/epub_styles/065-直引窄版封面.html) | 与 064 对照。独立 img 直接引用 005 的窄版，使用 alt 封面语义和 100% 最大宽高约束。核对宽高分别贴合纸面，没有悬浮背景和阅读状态栏。 |
| 066 | 负外边距浮动标签 · [CSS](tools/epub_styles/066-负外边距浮动标签.css) · [HTML](tools/epub_styles/066-负外边距浮动标签.html) | 保留标题 25% 上边距。左浮动以 -4.5em 回移，双线边框、绿色子标签的内边距和冒号计入固有宽度。核对七组标签与正文首行同行，续行对齐正文，正文使用阅读行高。 |
| 067 | 旋转块与图片右浮动 · [CSS](tools/epub_styles/067-旋转块与图片右浮动.css) · [HTML](tools/epub_styles/067-旋转块与图片右浮动.html) | 插图高 6em，负上外边距与内边距抵消，左边框向上延伸。四列按最宽子块收缩，右浮动后旋转 −5°。核对白字蓝影、黄色大字和 clear: both 后的署名位置。 |
| 068 | 阅读字号与浮动图片 · [CSS](tools/epub_styles/068-阅读字号与浮动图片.css) · [HTML](tools/epub_styles/068-阅读字号与浮动图片.html) | 全局 16px、阅读字号 20px 时，核对主标题 30px、居中小标题 20px、浮图高 120px 和正文行高 32px。检查阴影、负外边距、向右出血的边框和等比绕排。 |
| 069 | 三边虚线与底部圆角 · [CSS](tools/epub_styles/069-三边虚线与底部圆角.css) · [HTML](tools/epub_styles/069-三边虚线与底部圆角.html) | 卡片贴版心顶部，顶边开放。左右和底部的虚线沿两个 15px 下圆角绘制，保留米色背景与阴影。居中短段的 14px、11px 相邻默认外边距折叠为 14px，末段下边距仍为 5px。 |
| 070 | 行内脚注缺图 · [CSS](tools/epub_styles/070-行内脚注缺图.css) · [HTML](tools/epub_styles/070-行内脚注缺图.html) | 原章无外部 CSS。带注文的 `img.qqreader-footnote` 缺图时使用半个字号的行内上标，点击显示 `alt` 注文。句号紧跟注号，下一段正常衔接。有图时保留原图，普通缺图仍按原规则占位。 |
| 071 | 浮动首字与连续注音 · [CSS](tools/epub_styles/071-浮动首字与连续注音.css) · [HTML](tools/epub_styles/071-浮动首字与连续注音.html) | 364px 版心、20px 阅读字号下，左浮动首字 56px，行高 50.4px，右距 11.2px。前两行绕排，恢复全宽时拼音避让上一行，正文无截断。保留标题 3em 上距和四句居中诗文。 |
| 072 | SVG 直引窄版封面 · [CSS](tools/epub_styles/072-SVG直引窄版封面.css) · [HTML](tools/epub_styles/072-SVG直引窄版封面.html) | OPF 声明 005 的 `cover.png`，独立 SVG 直接引用同目录 `cover~slim.png`。1080×1440 视框不压扁窄版，橙色封面铺满整纸，无阅读边距和状态栏。非封面 SVG 的 image 默认等比居中，遵循自身的 `preserveAspectRatio`。 |
| 073 | 居中短段与带框正文 · [CSS](tools/epub_styles/073-居中短段与带框正文.css) · [HTML](tools/epub_styles/073-居中短段与带框正文.html) | 阅读字号 20px、行高 1.6 时，三行署名均为 16px，行高 20.8px，段距 16px，通用 2em 缩进归零。说明文字为 15px，行高 24px，保留 5px 左边框和 10px 左内边距。头图三边出血并保持比例，标题上距 30px。 |
| 074 | 浮动避让与居中长段 · [CSS](tools/epub_styles/074-浮动避让与居中长段.css) · [HTML](tools/epub_styles/074-浮动避让与居中长段.html) | 首个普通块的负上距与祖先折叠，左浮动图与右图一起上移，单图 div 不补段距。标题行越过浮动外框底部后按整行居中。阅读字号 20px、行高 1.6 时，两层 0.8em 的长段字号 12.8px、行高 20.48px，短句保留 15.36px 行高。 |
| 075 | 多看全屏窄图与阅读状态栏 · [CSS](tools/epub_styles/075-多看全屏窄图与阅读状态栏.css) · [HTML](tools/epub_styles/075-多看全屏窄图与阅读状态栏.html) · [书脊](tools/epub_styles/075-多看全屏窄图与阅读状态栏.properties) | 《白之书》分卷 SVG 引用非主封面，书脊声明 `duokan-page-fullscreen`。样书复用 042 的 `art.png`，命中 `art~slim.png` 后铺满纸面，隐藏时间、电量和进度。窄图解码失败时沿用原图的显示与角标规则。 |
| 076 | 负外边距与嵌套装饰 · [CSS](tools/epub_styles/076-负外边距与嵌套装饰.css) · [HTML](tools/epub_styles/076-负外边距与嵌套装饰.html) | 《白之书》「假面舞会」使用三边出血头图和 −84% 上下外边距。白色圆角卡片上移后，内层背景与 3px 点线框可随父盒进入版心外，四边点线完整，保留父盒的 overflow 裁剪。样书使用自制吊饰和回退字体。 |
| 077 | 潮汐手记与响应式扉页 · [CSS](tools/epub_styles/077-潮汐手记与响应式扉页.css) · [HTML](tools/epub_styles/077-潮汐手记与响应式扉页.html) | 切换 320px 和 600px 版心，居中扉页宽度应为 288px 和 420px。标题随视口缩放，题签按扉页净宽计算。 |
| 078 | 潮汐手记与观测网格 · [CSS](tools/epub_styles/078-潮汐手记与观测网格.css) · [HTML](tools/epub_styles/078-潮汐手记与观测网格.html) | 在 @supports 中嵌套媒体查询。版心小于 480px 时每行两站，达到 480px 时每行三站，首尾两条深色横幅各占整行。 |
| 079 | 潮汐手记与潮位表 · [CSS](tools/epub_styles/079-潮汐手记与潮位表.css) · [HTML](tools/epub_styles/079-潮汐手记与潮位表.html) | 日期和水位列按视口宽度计算并限制上下界。检查跨行日期、末列余宽及通栏尾注。 |
| 080 | 潮汐手记与跨页旁注 · [CSS](tools/epub_styles/080-潮汐手记与跨页旁注.css) · [HTML](tools/epub_styles/080-潮汐手记与跨页旁注.html) | 在媒体查询中检测浮动和 clamp()。正文沿右侧旁注绕排，越过旁注后恢复整行。放大阅读字号跨页检查四段编号和引语。 |
| 081 | 山邮与双向竖排题签 · [CSS](tools/epub_styles/081-山邮与双向竖排题签.css) · [HTML](tools/epub_styles/081-山邮与双向竖排题签.html) | 两枚竖排题签分别向左、向右换列。核对起止圆角、行内星标和两位数字合排。 |
| 082 | 山邮与双侧浮图回流 · [CSS](tools/epub_styles/082-山邮与双侧浮图回流.css) · [HTML](tools/epub_styles/082-山邮与双侧浮图回流.html) | 右侧日出图和左侧山脊图按容器宽度缩放。查看文字绕排、段内星标随字号缩放及末段恢复整行。 |
| 083 | 山邮与嵌套图文卡 · [CSS](tools/epub_styles/083-山邮与嵌套图文卡.css) · [HTML](tools/epub_styles/083-山邮与嵌套图文卡.html) | 双列网格内嵌弹性标题、等宽山脊图和图注。核对图标是否完整、图文间距和底部班次表的对齐。 |
| 084 | 山邮与网格内强制换页 · [CSS](tools/epub_styles/084-山邮与网格内强制换页.css) · [HTML](tools/epub_styles/084-山邮与网格内强制换页.html) | 秋信前强制分页。检查春夏、秋冬各占一行，通栏寄语跟随对应行，续页顶部没有多余行距。 |
| 085 | 山邮与长卷竖排续页 · [CSS](tools/epub_styles/085-山邮与长卷竖排续页.css) · [HTML](tools/epub_styles/085-山邮与长卷竖排续页.html) | 二十列竖排长卷按框内净宽分页。查看续页边框和首列位置，卷尾收印恢复横排。 |
| 086 | 潮港与竖排灯标 · [CSS](tools/epub_styles/086-潮港与竖排灯标.css) · [HTML](tools/epub_styles/086-潮港与竖排灯标.html) | 混合字向竖排拼音、正立假名、数字合排和局部正立字母。查看注音是否沿基字居中。 |
| 087 | 潮港与嵌套班轮表 · [CSS](tools/epub_styles/087-潮港与嵌套班轮表.css) · [HTML](tools/epub_styles/087-潮港与嵌套班轮表.html) | 外表的码头和内表的班轮共用续页。核对两层表头、16 个班次、末行和尾注。 |
| 088 | 潮港与双栏浮图 · [CSS](tools/epub_styles/088-潮港与双栏浮图.css) · [HTML](tools/epub_styles/088-潮港与双栏浮图.html) | 两栏各有一幅 40% 宽的浮图，分别靠左和靠右。检查绕排外边距、分隔线与栏后落款。 |
| 089 | 潮港与跨页图注 · [CSS](tools/epub_styles/089-潮港与跨页图注.css) · [HTML](tools/epub_styles/089-潮港与跨页图注.html) | 页底只放得下插图时，能在一页内完整显示的图组携题注移到下一页。 |
| 090 | 潮港与信号旗图例 · [CSS](tools/epub_styles/090-潮港与信号旗图例.css) · [HTML](tools/epub_styles/090-潮港与信号旗图例.html) | 网格内嵌弹性标题、两倍列宽和通栏尾项。对比图标位置、内外边框及文字命中。 |
| 091 | 光谱与圆角取景窗 · [CSS](tools/epub_styles/091-光谱与圆角取景窗.css) · [HTML](tools/epub_styles/091-光谱与圆角取景窗.html) | 同图使用不同的 object-position 纵向焦点。检查非对称内边距和各角的椭圆半径。 |
| 092 | 光谱与三层圆角底色 · [CSS](tools/epub_styles/092-光谱与三层圆角底色.css) · [HTML](tools/epub_styles/092-光谱与三层圆角底色.html) | 底色分别延伸到边框、内沿和内容区。通过虚线间隙和角点核对三种背景裁剪范围。 |
| 093 | 光谱与折光渐变 · [CSS](tools/epub_styles/093-光谱与折光渐变.css) · [HTML](tools/epub_styles/093-光谱与折光渐变.html) | 对比朝角点的双色渐变、四片重复渐变和固定角度。切换横屏检查各条交界线的方向。 |
| 094 | 光谱与叠印花纹 · [CSS](tools/epub_styles/094-光谱与叠印花纹.css) · [HTML](tools/epub_styles/094-光谱与叠印花纹.html) | 条纹和底色使用不同的定位与裁剪区域。检查百分比圆角、条纹起点和空隙中的底色。 |
| 095 | 光谱与跨页样片 · [CSS](tools/epub_styles/095-光谱与跨页样片.css) · [HTML](tools/epub_styles/095-光谱与跨页样片.html) | 没有子块的正文显式声明逐页复制装饰。检查圆角框、内边距、浅色内容区和十八个连续编号。 |
| 096 | 星轨与暮光叠色 · [CSS](tools/epub_styles/096-星轨与暮光叠色.css) · [HTML](tools/epub_styles/096-星轨与暮光叠色.html) | 对照透明黑与透明金的渐隐效果。检查深色底上的半透明色标和不透明度过渡。 |
| 097 | 星轨与双星光环 · [CSS](tools/epub_styles/097-星轨与双星光环.css) · [HTML](tools/epub_styles/097-星轨与双星光环.html) | 组合最近角椭圆、两层星光和负色标重复光环。左星半径按百分比减固定长度。 |
| 098 | 星轨与旋转星盘 · [CSS](tools/epub_styles/098-星轨与旋转星盘.css) · [HTML](tools/epub_styles/098-星轨与旋转星盘.html) | 偏转起点后用百分比除法指定扇区。检查重复扇区穿过零度的接缝和透明拖尾。 |
| 099 | 星轨与阵列校准 · [CSS](tools/epub_styles/099-星轨与阵列校准.css) · [HTML](tools/epub_styles/099-星轨与阵列校准.html) | 对照背景取整、留空和双向平铺。每枚光点的色标按单个瓦片的渐变半径计算。 |
| 100 | 星轨与晨雾光带 · [CSS](tools/epub_styles/100-星轨与晨雾光带.css) · [HTML](tools/epub_styles/100-星轨与晨雾光带.html) | 比较限宽的中间色位置与线性光混色。斜纹从相对位置开始，重复周期保持固定。 |
| 101 | 霜印与四色套印 · [CSS](tools/epub_styles/101-霜印与四色套印.css) · [HTML](tools/epub_styles/101-霜印与四色套印.html) | 四边逐一分色。检查等宽、不等宽和对角留直的印框在色界处能否连成弧线。 |
| 102 | 霜印与折角印泥 · [CSS](tools/epub_styles/102-霜印与折角印泥.css) · [HTML](tools/epub_styles/102-霜印与折角印泥.html) | 超高圆角先等比缩放。对照内沿、内容区及不等宽边框的底色裁剪。 |
| 103 | 霜印与绳纹印框 · [CSS](tools/epub_styles/103-霜印与绳纹印框.css) · [HTML](tools/epub_styles/103-霜印与绳纹印框.html) | 闭合虚线、点线从左上切点起笔，检查周长余量的分配及不同密度下的节距。 |
| 104 | 霜印与双圈书签 · [CSS](tools/epub_styles/104-霜印与双圈书签.css) · [HTML](tools/epub_styles/104-霜印与双圈书签.html) | 双线分别改变各边宽度与颜色。检查角部空隙、双线收口与底色内沿。 |
| 105 | 霜印与窗格残印 · [CSS](tools/epub_styles/105-霜印与窗格残印.css) · [HTML](tools/epub_styles/105-霜印与窗格残印.html) | 检查去掉一至两边、侧边透明及半透明横边时的圆角和底色。 |
| 106 | 冬藏与续接箱号 · [CSS](tools/epub_styles/106-冬藏与续接箱号.css) · [HTML](tools/epub_styles/106-冬藏与续接箱号.html) | 按书内箱号和单项跳号检查列表标记。对照单字母到双字母的进位、背景内距和左边框。 |
| 107 | 冬藏与倒序归还 · [CSS](tools/epub_styles/107-冬藏与倒序归还.css) · [HTML](tools/epub_styles/107-冬藏与倒序归还.html) | 分别省略和指定倒序列表起点，检查零值、罗马数字与圆角底色。 |
| 108 | 冬藏与多层索引 · [CSS](tools/epub_styles/108-冬藏与多层索引.css) · [HTML](tools/epub_styles/108-冬藏与多层索引.html) | 嵌套有序与无序列表，检查各级缩进、独立计数和样式表对标签类型的覆盖。 |
| 109 | 冬藏与长签并排 · [CSS](tools/epub_styles/109-冬藏与长签并排.css) · [HTML](tools/epub_styles/109-冬藏与长签并排.html) | 四位数和长罗马数字需要独立测量标记宽度。切换阅读字号检查正文前的间隙。 |
| 110 | 冬藏与跨页清单 · [CSS](tools/epub_styles/110-冬藏与跨页清单.css) · [HTML](tools/epub_styles/110-冬藏与跨页清单.html) | 同一条目包含两段正文。检查跨页标记、续段与逐页重复的边框，编号不进入原文和 CFI。 |
| 111 | 汀兰与行间晨曦 · [CSS](tools/epub_styles/111-汀兰与行间晨曦.css) · [HTML](tools/epub_styles/111-汀兰与行间晨曦.html) | 三张段内图分别拉伸或等比填充，检查圆、椭圆、对角圆弧和文字基线。 |
| 112 | 汀兰与绕岸浮影 · [CSS](tools/epub_styles/112-汀兰与绕岸浮影.css) · [HTML](tools/epub_styles/112-汀兰与绕岸浮影.html) | 对照左右浮图的圆角和叶形角。绕排仍按矩形占位，裁掉的角不应命中图片。 |
| 113 | 汀兰与小窗并列 · [CSS](tools/epub_styles/113-汀兰与小窗并列.css) · [HTML](tools/epub_styles/113-汀兰与小窗并列.html) | 一对行内盒放置反向圆角图片，再与块级图片对照米色底和图像边缘。 |
| 114 | 汀兰与云图索引 · [CSS](tools/epub_styles/114-汀兰与云图索引.css) · [HTML](tools/epub_styles/114-汀兰与云图索引.html) | 在定宽表格的两行分别放入圆角图和圆形图，检查单元格底色及图片锚点。 |
| 115 | 汀兰与山形切片 · [CSS](tools/epub_styles/115-汀兰与山形切片.css) · [HTML](tools/epub_styles/115-汀兰与山形切片.html) | 段内和块级图使用相同的不对称半径与水平焦点，检查缩放及内容裁剪。 |
| 116 | 书笺与年签靠右 · [CSS](tools/epub_styles/116-书笺与年签靠右.css) · [HTML](tools/epub_styles/116-书笺与年签靠右.html) | 对比混合块中的靠右年签，检查固定内距与相对内距。 |
| 117 | 书笺与书名盖印 · [CSS](tools/epub_styles/117-书笺与书名盖印.css) · [HTML](tools/epub_styles/117-书笺与书名盖印.html) | 在换行后对齐上下细线和下方圆角落款，核查固定留白与外框。 |
| 118 | 书笺与夹注留白 · [CSS](tools/epub_styles/118-书笺与夹注留白.css) · [HTML](tools/epub_styles/118-书笺与夹注留白.html) | 用三种单位设置夹注内外距，比较同一段文字在不同字号下的行宽。 |
| 119 | 书笺与四字藏印 · [CSS](tools/epub_styles/119-书笺与四字藏印.css) · [HTML](tools/epub_styles/119-书笺与四字藏印.html) | 区分段落固定字号、印章固定字号和局部百分比字号，核查印章间距。 |
| 120 | 书笺与窄行折签 · [CSS](tools/epub_styles/120-书笺与窄行折签.css) · [HTML](tools/epub_styles/120-书笺与窄行折签.html) | 用 65px 和 55px 窄栏检验印章换行和后续短题位置。 |
| 121 | 院落与月洞门 · [CSS](tools/epub_styles/121-院落与月洞门.css) · [HTML](tools/epub_styles/121-院落与月洞门.html) | 用纯色子块拼接胶囊窗和椭圆窗，核查隐藏溢出后的内圆角。 |
| 122 | 院落与双色窗沿 · [CSS](tools/epub_styles/122-院落与双色窗沿.css) · [HTML](tools/epub_styles/122-院落与双色窗沿.html) | 比较不等厚边框和椭圆角的内沿，检查后代背景是否盖住窗框。 |
| 123 | 院落与漏窗叠景 · [CSS](tools/epub_styles/123-院落与漏窗叠景.css) · [HTML](tools/epub_styles/123-院落与漏窗叠景.html) | 组合两层圆角和多边形裁剪，检查渐变、边框和斜边。 |
| 124 | 院落与借景入画 · [CSS](tools/epub_styles/124-院落与借景入画.css) · [HTML](tools/epub_styles/124-院落与借景入画.html) | 给普通图片的父块添加圆角边框，检查图片与窗沿的交界。 |
| 125 | 院落与横窗透光 · [CSS](tools/epub_styles/125-院落与横窗透光.css) · [HTML](tools/epub_styles/125-院落与横窗透光.html) | 对比单轴 clip 与双轴 clip，检验子块在开放轴上的直角。 |
| 126 | 回廊与两扇屏风 · [CSS](tools/epub_styles/126-回廊与两扇屏风.css) · [HTML](tools/epub_styles/126-回廊与两扇屏风.html) | 对比可见溢出与双轴裁剪，核查父子外距与兄弟外距折叠。 |
| 127 | 回廊与夹墙藏间 · [CSS](tools/epub_styles/127-回廊与夹墙藏间.css) · [HTML](tools/epub_styles/127-回廊与夹墙藏间.html) | 比较隐藏和自动滚动容器，确认上下各保留 8px 子块外距。 |
| 128 | 回廊与叠院深浅 · [CSS](tools/epub_styles/128-回廊与叠院深浅.css) · [HTML](tools/epub_styles/128-回廊与叠院深浅.html) | 嵌套两级外距，区分纵向滚动和仅裁剪纵轴的首尾留白。 |
| 129 | 回廊与门槛高低 · [CSS](tools/epub_styles/129-回廊与门槛高低.css) · [HTML](tools/epub_styles/129-回廊与门槛高低.html) | 分别用内距、逻辑边框阻断父子外距折叠，检查两侧背景范围。 |
| 130 | 回廊与回廊有风 · [CSS](tools/epub_styles/130-回廊与回廊有风.css) · [HTML](tools/epub_styles/130-回廊与回廊有风.html) | 组合相邻正负外距和容器内的两段，检查折叠后的色块间距。 |
| 131 | 织机与三道纬线 · [CSS](tools/epub_styles/131-织机与三道纬线.css) · [HTML](tools/epub_styles/131-织机与三道纬线.html) | 纵向弹性子项的固定外距和行距相加，隐藏项不占位。 |
| 132 | 织机与穗尾垂坠 · [CSS](tools/epub_styles/132-织机与穗尾垂坠.css) · [HTML](tools/epub_styles/132-织机与穗尾垂坠.html) | 在首项后或末项前设置自动外距，对照纵向分组。 |
| 133 | 织机与对称留空 · [CSS](tools/epub_styles/133-织机与对称留空.css) · [HTML](tools/epub_styles/133-织机与对称留空.html) | 给纵向色带设置两条和三条自动边，核查剩余高度均分。 |
| 134 | 织机与错落分色 · [CSS](tools/epub_styles/134-织机与错落分色.css) · [HTML](tools/epub_styles/134-织机与错落分色.html) | 对照百分比宽度、限高伸缩和固定外距后的剩余高度。 |
| 135 | 织机与窄幅织边 · [CSS](tools/epub_styles/135-织机与窄幅织边.css) · [HTML](tools/epub_styles/135-织机与窄幅织边.html) | 交叉轴自动外距与主轴自动外距并用，检查三个色签的横纵位置。 |
| 136 | 方寸与铜尺横量 · [CSS](tools/epub_styles/136-方寸与铜尺横量.css) · [HTML](tools/epub_styles/136-方寸与铜尺横量.html) | 给固定宽度的横尺设置百分比外距、单侧像素外距和反向逻辑边距，检验自动余量。 |
| 137 | 方寸与两端收束 · [CSS](tools/epub_styles/137-方寸与两端收束.css) · [HTML](tools/epub_styles/137-方寸与两端收束.html) | 测试最大宽、最小宽、超宽行与绝对定位块的横向起点。 |
| 138 | 方寸与画中有画 · [CSS](tools/epub_styles/138-方寸与画中有画.css) · [HTML](tools/epub_styles/138-方寸与画中有画.html) | 在定宽边框内部组合相对标题和居中图片，核查 calc 采用的父内容宽度。 |
| 139 | 方寸与节号成印 · [CSS](tools/epub_styles/139-方寸与节号成印.css) · [HTML](tools/epub_styles/139-方寸与节号成印.html) | 分别用内容宽、最大内容宽和最小宽度限制单字节号，检查两边的固定留白。 |
| 140 | 方寸与双格书箱 · [CSS](tools/epub_styles/140-方寸与双格书箱.css) · [HTML](tools/epub_styles/140-方寸与双格书箱.html) | 固定宽度的表格和弹性框上下对照，检查内外距是否只计入一次。 |
| 141 | 卷首与纸上余白 · [CSS](tools/epub_styles/141-卷首与纸上余白.css) · [HTML](tools/epub_styles/141-卷首与纸上余白.html) | 观察扉页开头的排版空格、带三次换行的空表格和竖向署名。 |
| 142 | 卷首与居中分题 · [CSS](tools/epub_styles/142-卷首与居中分题.css) · [HTML](tools/epub_styles/142-卷首与居中分题.html) | 对比分行标题继承的正文缩进和自身的固定缩进，核对首行中心位置。 |
| 143 | 卷首与半行落款 · [CSS](tools/epub_styles/143-卷首与半行落款.css) · [HTML](tools/epub_styles/143-卷首与半行落款.html) | 分别使用四种空格检查占位段的行高、底色与后续落款。 |
| 144 | 卷首与双格校记 · [CSS](tools/epub_styles/144-卷首与双格校记.css) · [HTML](tools/epub_styles/144-卷首与双格校记.html) | 对比 content-box 和 border-box 的百分比面板，检查边缘和表格净宽。 |
| 145 | 卷首与一纸书目 · [CSS](tools/epub_styles/145-卷首与一纸书目.css) · [HTML](tools/epub_styles/145-卷首与一纸书目.html) | 在窄屏书目表中组合相对字号、单元格最小宽度和多行说明。 |
| 146 | 春汛与一字报春 · [CSS](tools/epub_styles/146-春汛与一字报春.css) · [HTML](tools/epub_styles/146-春汛与一字报春.html) | 用相同字形区分首字的固定像素、段落相对字号和根相对字号。 |
| 147 | 春汛与着色初潮 · [CSS](tools/epub_styles/147-春汛与着色初潮.css) · [HTML](tools/epub_styles/147-春汛与着色初潮.html) | 比较仅声明颜色、显式继承和局部相对字号，检查首字与正文字号。 |
| 148 | 春汛与两行沉舟 · [CSS](tools/epub_styles/148-春汛与两行沉舟.css) · [HTML](tools/epub_styles/148-春汛与两行沉舟.html) | 同页比较下沉首字和浮动首字的占位、行数和回流。 |
| 149 | 春汛与上下两声 · [CSS](tools/epub_styles/149-春汛与上下两声.css) · [HTML](tools/epub_styles/149-春汛与上下两声.html) | 首字组合字符跨两个节点，比较普通排版、显式配色和下沉时的原文锚点。 |
| 150 | 春汛与首行藏风 · [CSS](tools/epub_styles/150-春汛与首行藏风.css) · [HTML](tools/epub_styles/150-春汛与首行藏风.html) | 首行和首字分别设定相对字号，检查叠加顺序与第二行的恢复。 |
| 151 | 织锦与半扇窗 · [CSS](tools/epub_styles/151-织锦与半扇窗.css) · [HTML](tools/epub_styles/151-织锦与半扇窗.html) | 比较两条不同行高轨道内的半高子项和固定高度参照。 |
| 152 | 织锦与跨格排线 · [CSS](tools/epub_styles/152-织锦与跨格排线.css) · [HTML](tools/epub_styles/152-织锦与跨格排线.html) | 核查跨两行子项的高度包含行距，单行项按各自格高求值。 |
| 153 | 织锦与两重锦带 · [CSS](tools/epub_styles/153-织锦与两重锦带.css) · [HTML](tools/epub_styles/153-织锦与两重锦带.html) | 比较拉伸与明确定高网格项的内层半高纹样，检查边缘内距。 |
| 154 | 织锦与横竖牵引 · [CSS](tools/epub_styles/154-织锦与横竖牵引.css) · [HTML](tools/epub_styles/154-织锦与横竖牵引.html) | 同时设置水平、垂直自动外距，核查从右向左布列后的格内对齐。 |
| 155 | 织锦与余线收拢 · [CSS](tools/epub_styles/155-织锦与余线收拢.css) · [HTML](tools/epub_styles/155-织锦与余线收拢.html) | 针对不同轨道的百分比最大和最小高度检查拉伸边界。 |
| 156 | 锦匣与藏签 · [CSS](tools/epub_styles/156-锦匣与藏签.css) · [HTML](tools/epub_styles/156-锦匣与藏签.html) | 对照居中与四边自动外距，检查单字、内距、边框共同占宽。 |
| 157 | 锦匣与靠边 · [CSS](tools/epub_styles/157-锦匣与靠边.css) · [HTML](tools/epub_styles/157-锦匣与靠边.html) | 检查单侧自动外距与另一侧固定留白能否同时生效。 |
| 158 | 锦匣与余幅 · [CSS](tools/epub_styles/158-锦匣与余幅.css) · [HTML](tools/epub_styles/158-锦匣与余幅.html) | 用固定列宽核对小数比例列在定宽子项之后分配余幅的结果。 |
| 159 | 锦匣与等分 · [CSS](tools/epub_styles/159-锦匣与等分.css) · [HTML](tools/epub_styles/159-锦匣与等分.html) | 比较带边框和内距的主签在比例列与定宽列中的右边缘。 |
| 160 | 锦匣与窄格 · [CSS](tools/epub_styles/160-锦匣与窄格.css) · [HTML](tools/epub_styles/160-锦匣与窄格.html) | 比较默认比例列和可缩至零的比例列对相邻色块遮挡的影响。 |
| 161 | 夜渡与潮次 · [CSS](tools/epub_styles/161-夜渡与潮次.css) · [HTML](tools/epub_styles/161-夜渡与潮次.html) | 核查反向纵列的视觉顺序、原文顺序与均匀分布。 |
| 162 | 夜渡与候船 · [CSS](tools/epub_styles/162-夜渡与候船.css) · [HTML](tools/epub_styles/162-夜渡与候船.html) | 将固定边距、单侧自动边距和双侧居中放在一列中比较。 |
| 163 | 夜渡与泊位 · [CSS](tools/epub_styles/163-夜渡与泊位.css) · [HTML](tools/epub_styles/163-夜渡与泊位.html) | 交叉轴从右到左，观察反向主轴上的边框和对齐位置。 |
| 164 | 夜渡与帆影 · [CSS](tools/epub_styles/164-夜渡与帆影.css) · [HTML](tools/epub_styles/164-夜渡与帆影.html) | 在反向纵列中放入图文混排，检查星标、文字和锚点。 |
| 165 | 夜渡与长航 · [CSS](tools/epub_styles/165-夜渡与长航.css) · [HTML](tools/epub_styles/165-夜渡与长航.html) | 用十七站长卷检查超页反向纵列保留原文顺序和连续分页。 |
| 166 | 层岩与下缘 · [CSS](tools/epub_styles/166-层岩与下缘.css) · [HTML](tools/epub_styles/166-层岩与下缘.html) | 反向换行从底部开始，检查原文顺序与视觉层次能否分别保留。 |
| 167 | 层岩与上缘 · [CSS](tools/epub_styles/167-层岩与上缘.css) · [HTML](tools/epub_styles/167-层岩与上缘.html) | 反向换行靠上排列，同时检查每行横向末端对齐。 |
| 168 | 层岩与双逆 · [CSS](tools/epub_styles/168-层岩与双逆.css) · [HTML](tools/epub_styles/168-层岩与双逆.html) | 主轴与交叉轴同时反转，对照四个编号的摆放和原文次序。 |
| 169 | 层岩与石纹 · [CSS](tools/epub_styles/169-层岩与石纹.css) · [HTML](tools/epub_styles/169-层岩与石纹.html) | 反向换行时按行均匀留白，检查第三块中的行内图锚点。 |
| 170 | 层岩与断层 · [CSS](tools/epub_styles/170-层岩与断层.css) · [HTML](tools/epub_styles/170-层岩与断层.html) | 二十八块带编号的岩样超页后，从第一项起按原文逐页显示。 |
| 171 | 节候与春列 · [CSS](tools/epub_styles/171-节候与春列.css) · [HTML](tools/epub_styles/171-节候与春列.html) | 固定高度的纵向弹性容器按列换行，各列主轴分别对齐。 |
| 172 | 节候与秋列 · [CSS](tools/epub_styles/172-节候与秋列.css) · [HTML](tools/epub_styles/172-节候与秋列.html) | 由右向左换列，检查列内对齐和列间环绕分布。 |
| 173 | 节候与合页 · [CSS](tools/epub_styles/173-节候与合页.css) · [HTML](tools/epub_styles/173-节候与合页.html) | 同时反转主轴和列方向，保留四季题签的原文次序。 |
| 174 | 节候与雪标 · [CSS](tools/epub_styles/174-节候与雪标.css) · [HTML](tools/epub_styles/174-节候与雪标.html) | 外层从右向左，子项从左向右，观察小图随冬签进入第二列。 |
| 175 | 节候与流转 · [CSS](tools/epub_styles/175-节候与流转.css) · [HTML](tools/epub_styles/175-节候与流转.html) | 核查拉伸列宽与每列独立伸缩，注意列中不同的分界高度。 |
| 176 | 潮注与星记 · [CSS](tools/epub_styles/176-潮注与星记.css) · [HTML](tools/epub_styles/176-潮注与星记.html) | 将直接图形注号与两种链接上标嵌套放在同页，核查图片尺寸覆盖。 |
| 177 | 潮注与异体 · [CSS](tools/epub_styles/177-潮注与异体.css) · [HTML](tools/epub_styles/177-潮注与异体.html) | 比较局部文字、链接与段落字号对注号尺寸和基线的影响。 |
| 178 | 潮注与长符 · [CSS](tools/epub_styles/178-潮注与长符.css) · [HTML](tools/epub_styles/178-潮注与长符.html) | 让横图、竖图、近方形图使用同一注号占位，核查等比显示。 |
| 179 | 潮注与笺表 · [CSS](tools/epub_styles/179-潮注与笺表.css) · [HTML](tools/epub_styles/179-潮注与笺表.html) | 比较表格与正文里固定字号文字和普通文字的图形注号。 |
| 180 | 潮注与回链 · [CSS](tools/epub_styles/180-潮注与回链.css) · [HTML](tools/epub_styles/180-潮注与回链.html) | 组合 EPUB 注释回链、掌阅及 QQ 阅读图形注号，观察锚点和原文。 |
| 181 | 海窗与定框 · [CSS](tools/epub_styles/181-海窗与定框.css) · [HTML](tools/epub_styles/181-海窗与定框.html) | 对照宽推高和高推宽，检查边框盒与内容框各自的尺寸和相邻边界。 |
| 182 | 海窗与随形 · [CSS](tools/epub_styles/182-海窗与随形.css) · [HTML](tools/epub_styles/182-海窗与随形.html) | 上排使用原图比例，下排固定方框，观察行内图框和居中基线。 |
| 183 | 海窗与折边 · [CSS](tools/epub_styles/183-海窗与折边.css) · [HTML](tools/epub_styles/183-海窗与折边.html) | 比较边框盒与内容盒中宽高比、内距和边框的实际占宽。 |
| 184 | 海窗与半格 · [CSS](tools/epub_styles/184-海窗与半格.css) · [HTML](tools/epub_styles/184-海窗与半格.html) | 以 6.25px 外距核查块级图片和背景的亚像素边缘。 |
| 185 | 海窗与内景 · [CSS](tools/epub_styles/185-海窗与内景.css) · [HTML](tools/epub_styles/185-海窗与内景.html) | 比较百分比宽度的圆角窗框内完整显示与靠右下裁剪。 |
| 186 | 星舟与并行 · [CSS](tools/epub_styles/186-星舟与并行.css) · [HTML](tools/epub_styles/186-星舟与并行.html) | 比较居中的连续纯图在换行后的两行占宽。 |
| 187 | 星舟与余辉 · [CSS](tools/epub_styles/187-星舟与余辉.css) · [HTML](tools/epub_styles/187-星舟与余辉.html) | 首行缩进与图片外距同时存在时核对右侧边缘。 |
| 188 | 星舟与隔岸 · [CSS](tools/epub_styles/188-星舟与隔岸.css) · [HTML](tools/epub_styles/188-星舟与隔岸.html) | 在含文字和图片的段落核查非对称内距、圆角和换行。 |
| 189 | 星舟与环带 · [CSS](tools/epub_styles/189-星舟与环带.css) · [HTML](tools/epub_styles/189-星舟与环带.html) | 把并排图片装进三个行内盒，核查纯占位符多行的行首与居中。 |
| 190 | 星舟与长夜 · [CSS](tools/epub_styles/190-星舟与长夜.css) · [HTML](tools/epub_styles/190-星舟与长夜.html) | 二十一幅图跨页，复查每页的图片数量、锚点和尾图位置。 |
| 191 | 石阶与刻字 · [CSS](tools/epub_styles/191-石阶与刻字.css) · [HTML](tools/epub_styles/191-石阶与刻字.html) | 用链接、全角空格和放大的粗体核对两端对齐及下划线终点。 |
| 192 | 石阶与夹注 · [CSS](tools/epub_styles/192-石阶与夹注.css) · [HTML](tools/epub_styles/192-石阶与夹注.html) | 检查一字和双字拼音注释与大字号短行高的相互影响。 |
| 193 | 石阶与双语 · [CSS](tools/epub_styles/193-石阶与双语.css) · [HTML](tools/epub_styles/193-石阶与双语.html) | 对照中西文合字、局部字距、数字和阿拉伯文的断行。 |
| 194 | 石阶与留白 · [CSS](tools/epub_styles/194-石阶与留白.css) · [HTML](tools/epub_styles/194-石阶与留白.html) | 在保留空格的段落核查手动换行与居中。 |
| 195 | 石阶与回声 · [CSS](tools/epub_styles/195-石阶与回声.css) · [HTML](tools/epub_styles/195-石阶与回声.html) | 在多段带链接的记录间检查续行、页首和末尾题记。 |
| 196 | 译笺与移印 · [CSS](tools/epub_styles/196-译笺与移印.css) · [HTML](tools/epub_styles/196-译笺与移印.html) | 把水平平移和等值左外距并列，检查数字续行的绘制次数。 |
| 197 | 译笺与刻度 · [CSS](tools/epub_styles/197-译笺与刻度.css) · [HTML](tools/epub_styles/197-译笺与刻度.html) | 对比半像素位移和混合字号的行首。 |
| 198 | 译笺与字心 · [CSS](tools/epub_styles/198-译笺与字心.css) · [HTML](tools/epub_styles/198-译笺与字心.html) | 检查相邻整数宽度下多行等宽文字的中心。 |
| 199 | 译笺与留隙 · [CSS](tools/epub_styles/199-译笺与留隙.css) · [HTML](tools/epub_styles/199-译笺与留隙.html) | 对照普通空格和不换行空格的居中占宽。 |
| 200 | 译笺与折页 · [CSS](tools/epub_styles/200-译笺与折页.css) · [HTML](tools/epub_styles/200-译笺与折页.html) | 用平移的长框追踪页首页尾数字是否重印。 |
| 201 | 墨影与窄廊 · [CSS](tools/epub_styles/201-墨影与窄廊.css) · [HTML](tools/epub_styles/201-墨影与窄廊.html) | 审查跨页的水平投影是否只延续侧边。 |
| 202 | 墨影与拓边 · [CSS](tools/epub_styles/202-墨影与拓边.css) · [HTML](tools/epub_styles/202-墨影与拓边.html) | 比较内缩实线轮廓、圆角切口和偏移投影。 |
| 203 | 墨影与内沿 · [CSS](tools/epub_styles/203-墨影与内沿.css) · [HTML](tools/epub_styles/203-墨影与内沿.html) | 检查非对称圆角盒中的内阴影和分片边缘。 |
| 204 | 墨影与回纹 · [CSS](tools/epub_styles/204-墨影与回纹.css) · [HTML](tools/epub_styles/204-墨影与回纹.html) | 在显式克隆的多页框上比较虚线与内距。 |
| 205 | 墨影与双痕 · [CSS](tools/epub_styles/205-墨影与双痕.css) · [HTML](tools/epub_styles/205-墨影与双痕.html) | 核对圆角双线轮廓的宽度、间隙和同心偏移。 |
| 206 | 渡簿与水位 · [CSS](tools/epub_styles/206-渡簿与水位.css) · [HTML](tools/epub_styles/206-渡簿与水位.html) | 在相同列组下对照自动与固定布局的百分比列宽。 |
| 207 | 渡簿与泊位 · [CSS](tools/epub_styles/207-渡簿与泊位.css) · [HTML](tools/epub_styles/207-渡簿与泊位.html) | 核查定长首格在内容盒和边框盒下分配的余量。 |
| 208 | 渡簿与潮汐 · [CSS](tools/epub_styles/208-渡簿与潮汐.css) · [HTML](tools/epub_styles/208-渡簿与潮汐.html) | 检查首行百分比与像素混合时的内距计算。 |
| 209 | 渡簿与沿程 · [CSS](tools/epub_styles/209-渡簿与沿程.css) · [HTML](tools/epub_styles/209-渡簿与沿程.html) | 在跨列表头上区分列净宽和合并后的真实宽度。 |
| 210 | 渡簿与往返 · [CSS](tools/epub_styles/210-渡簿与往返.css) · [HTML](tools/epub_styles/210-渡簿与往返.html) | 跨页追踪带间距的百分比列、表头与原文。 |
| 211 | 驼铃与商队 · [CSS](tools/epub_styles/211-驼铃与商队.css) · [HTML](tools/epub_styles/211-驼铃与商队.html) | 同组中阿文表格分别按右起与左起排布。 |
| 212 | 驼铃与驿路 · [CSS](tools/epub_styles/212-驼铃与驿路.css) · [HTML](tools/epub_styles/212-驼铃与驿路.html) | 核查右起表格内的合并表头、跨行单元格与公共边线。 |
| 213 | 驼铃与驿印 · [CSS](tools/epub_styles/213-驼铃与驿印.css) · [HTML](tools/epub_styles/213-驼铃与驿印.html) | 检查右起首列中图片链接的位置与 CFI。 |
| 214 | 驼铃与行囊 · [CSS](tools/epub_styles/214-驼铃与行囊.css) · [HTML](tools/epub_styles/214-驼铃与行囊.html) | 在右起表格中插入左起内表，比较内外格位。 |
| 215 | 驼铃与商账 · [CSS](tools/epub_styles/215-驼铃与商账.css) · [HTML](tools/epub_styles/215-驼铃与商账.html) | 跨页核对右端编号、重复表头和原文顺序。 |
| 216 | 更漏与漏壶 · [CSS](tools/epub_styles/216-更漏与漏壶.css) · [HTML](tools/epub_styles/216-更漏与漏壶.html) | 在定高表里按一行和两行的自然高度分配多余空间。 |
| 217 | 更漏与夜巡 · [CSS](tools/epub_styles/217-更漏与夜巡.css) · [HTML](tools/epub_styles/217-更漏与夜巡.html) | 用百分比指定首行高度，比较右起表和左起表。 |
| 218 | 更漏与班次 · [CSS](tools/epub_styles/218-更漏与班次.css) · [HTML](tools/epub_styles/218-更漏与班次.html) | 检查跨行格扩展与行间距。 |
| 219 | 更漏与钟鼓 · [CSS](tools/epub_styles/219-更漏与钟鼓.css) · [HTML](tools/epub_styles/219-更漏与钟鼓.html) | 比较最小表高、行高约束和内容超出表高时的布局。 |
| 220 | 更漏与长夜 · [CSS](tools/epub_styles/220-更漏与长夜.css) · [HTML](tools/epub_styles/220-更漏与长夜.html) | 定高长表跨页，检查表头、行距和续页编号。 |
| 221 | 字匣与小印 · [CSS](tools/epub_styles/221-字匣与小印.css) · [HTML](tools/epub_styles/221-字匣与小印.html) | 核对注音渐长时居中短题的字号和基字宽度。 |
| 222 | 字匣与双注 · [CSS](tools/epub_styles/222-字匣与双注.css) · [HTML](tools/epub_styles/222-字匣与双注.html) | 比较回退括号、多层夹注与基字计数。 |
| 223 | 字匣与签条 · [CSS](tools/epub_styles/223-字匣与签条.css) · [HTML](tools/epub_styles/223-字匣与签条.html) | 检查横向内距、引号和带框长段的阅读行高。 |
| 224 | 字匣与字数 · [CSS](tools/epub_styles/224-字匣与字数.css) · [HTML](tools/epub_styles/224-字匣与字数.html) | 在四十字前后比较普通段落和含内部空格的混合标签。 |
| 225 | 字匣与长题 · [CSS](tools/epub_styles/225-字匣与长题.css) · [HTML](tools/epub_styles/225-字匣与长题.html) | 让多条带注短题跨页，核查卷号、原文和基字字号。 |
| 226 | 书帷与悬题 · [CSS](tools/epub_styles/226-书帷与悬题.css) · [HTML](tools/epub_styles/226-书帷与悬题.html) | 固定像素的细框与负外距叠排，检查遮盖后露出的竖线长度。 |
| 227 | 书帷与满幅 · [CSS](tools/epub_styles/227-书帷与满幅.css) · [HTML](tools/epub_styles/227-书帷与满幅.html) | 通栏色带按负外距伸入页眉，核对标题文字位置和纸边留白。 |
| 228 | 书帷与拱门 · [CSS](tools/epub_styles/228-书帷与拱门.css) · [HTML](tools/epub_styles/228-书帷与拱门.html) | 对照椭圆底色与矩形行框，检查圆角对换行的影响。 |
| 229 | 书帷与书额 · [CSS](tools/epub_styles/229-书帷与书额.css) · [HTML](tools/epub_styles/229-书帷与书额.html) | 带注音的章首标题上移，复核基字、注音和后续正文的可见范围。 |
| 230 | 书帷与题跋 · [CSS](tools/epub_styles/230-书帷与题跋.css) · [HTML](tools/epub_styles/230-书帷与题跋.html) | 核查负外距通栏标题和跨页圆角题跋的遮盖顺序与续页边缘。 |
| 231 | 灯序与空章 · [CSS](tools/epub_styles/231-灯序与空章.css) · [HTML](tools/epub_styles/231-灯序与空章.html) | 满高纵向弹性容器中，空标题的相对外距参与献词居中。 |
| 232 | 灯序与隐题 · [CSS](tools/epub_styles/232-灯序与隐题.css) · [HTML](tools/epub_styles/232-灯序与隐题.html) | 隐藏整个标题，核对外距移除后的首行缩进与段落中心。 |
| 233 | 灯序与明题 · [CSS](tools/epub_styles/233-灯序与明题.css) · [HTML](tools/epub_styles/233-灯序与明题.html) | 生成式章名与两段献词居中，复核可见字与原文的区别。 |
| 234 | 灯序与暗款 · [CSS](tools/epub_styles/234-灯序与暗款.css) · [HTML](tools/epub_styles/234-灯序与暗款.html) | 隐藏标题保留空间，右侧落款叠加间距、边框和百分比留白。 |
| 235 | 灯序与长寄 · [CSS](tools/epub_styles/235-灯序与长寄.css) · [HTML](tools/epub_styles/235-灯序与长寄.html) | 八段长信撑开最小高度后自然跨页，核查续页和原文区间。 |
| 236 | 门笺与正中 · [CSS](tools/epub_styles/236-门笺与正中.css) · [HTML](tools/epub_styles/236-门笺与正中.html) | 两轴同时指定偏移，按最终边框盒与可用空间居中题签。 |
| 237 | 门笺与落印 · [CSS](tools/epub_styles/237-门笺与落印.css) · [HTML](tools/epub_styles/237-门笺与落印.html) | 两组相反方向的单侧自动外距把题签与印章推向对角。 |
| 238 | 门笺与右起 · [CSS](tools/epub_styles/238-门笺与右起.css) · [HTML](tools/epub_styles/238-门笺与右起.html) | 右起容器中定位左起标题，核对过约束方向与垂直居中。 |
| 239 | 门笺与长幅 · [CSS](tools/epub_styles/239-门笺与长幅.css) · [HTML](tools/epub_styles/239-门笺与长幅.html) | 不同盒模型下给定上下偏移，比较两张自动高度题签的底边。 |
| 240 | 门笺与合扉 · [CSS](tools/epub_styles/240-门笺与合扉.css) · [HTML](tools/epub_styles/240-门笺与合扉.html) | 百分比偏移与最大宽高叠加，复核圆角题签的最后位置。 |
| 241 | 染笺与衬纸 · [CSS](tools/epub_styles/241-染笺与衬纸.css) · [HTML](tools/epub_styles/241-染笺与衬纸.html) | 自动高度正文框下铺设四边定位的圆角底色，检查负层级。 |
| 242 | 染笺与暗线 · [CSS](tools/epub_styles/242-染笺与暗线.css) · [HTML](tools/epub_styles/242-染笺与暗线.html) | 将伪元素虚线边框与底色叠合，复核两层圆角和正文位置。 |
| 243 | 染笺与留窗 · [CSS](tools/epub_styles/243-染笺与留窗.css) · [HTML](tools/epub_styles/243-染笺与留窗.html) | 按最终父框宽高计算百分比偏移，绘制线性渐变衬纸。 |
| 244 | 染笺与续边 · [CSS](tools/epub_styles/244-染笺与续边.css) · [HTML](tools/epub_styles/244-染笺与续边.html) | 底纹和外框逐页完整复制，检查跨页留白与段落连续性。 |
| 245 | 染笺与连色 · [CSS](tools/epub_styles/245-染笺与连色.css) · [HTML](tools/epub_styles/245-染笺与连色.html) | 底纹随外框连续切片，核对续页顶端、末端和原文位置。 |
| 246 | 印潮与窄列 · [CSS](tools/epub_styles/246-印潮与窄列.css) · [HTML](tools/epub_styles/246-印潮与窄列.html) | 一字宽浮动模拟竖排，比较未指定行高的列尾和底框。 |
| 247 | 印潮与题签 · [CSS](tools/epub_styles/247-印潮与题签.css) · [HTML](tools/epub_styles/247-印潮与题签.html) | 一倍行高的诗列与相对字号题签并排，观察阅读字号影响。 |
| 248 | 印潮与字印 · [CSS](tools/epub_styles/248-印潮与字印.css) · [HTML](tools/epub_styles/248-印潮与字印.html) | 百分宽框内的诗句、题签与落款图像同排，核查印章原文位置。 |
| 249 | 印潮与小序 · [CSS](tools/epub_styles/249-印潮与小序.css) · [HTML](tools/epub_styles/249-印潮与小序.html) | 增设带细框的小序和清除浮动的尾句，检查末行位置。 |
| 250 | 印潮与分界 · [CSS](tools/epub_styles/250-印潮与分界.css) · [HTML](tools/epub_styles/250-印潮与分界.html) | 双侧浮动留出窄缝，验证正文移到盒底后恢复可用宽度和首行缩进。 |
| 251 | 寸墨与细字 · [CSS](tools/epub_styles/251-寸墨与细字.css) · [HTML](tools/epub_styles/251-寸墨与细字.html) | 两倍字号、四倍 ex 和混合表达式同排，检查阅读模式下行首对齐。 |
| 252 | 寸墨与合尺 · [CSS](tools/epub_styles/252-寸墨与合尺.css) · [HTML](tools/epub_styles/252-寸墨与合尺.html) | 指定书内根字号，分开核算局部字号与根相对缩进。 |
| 253 | 寸墨与刻度 · [CSS](tools/epub_styles/253-寸墨与刻度.css) · [HTML](tools/epub_styles/253-寸墨与刻度.html) | 对照容器继承缩进与混合净宽百分比，核查最终行宽基准。 |
| 254 | 寸墨与限幅 · [CSS](tools/epub_styles/254-寸墨与限幅.css) · [HTML](tools/epub_styles/254-寸墨与限幅.html) | 在字号临界点比较最小、最大和区间限制的首行缩进。 |
| 255 | 寸墨与续章 · [CSS](tools/epub_styles/255-寸墨与续章.css) · [HTML](tools/epub_styles/255-寸墨与续章.html) | 首段等待双浮动结束后跨页，核查缩进次数与续页原文。 |
| 256 | 书衣与扉星 · [CSS](tools/epub_styles/256-书衣与扉星.css) · [HTML](tools/epub_styles/256-书衣与扉星.html) | 固定扉页标题和星形装饰，核对阅读字号变化与尾图位置。 |
| 257 | 书衣与封里 · [CSS](tools/epub_styles/257-书衣与封里.css) · [HTML](tools/epub_styles/257-书衣与封里.html) | 满页弹性标题使用边框盒，上下内距计入页高。 |
| 258 | 书衣与天头 · [CSS](tools/epub_styles/258-书衣与天头.css) · [HTML](tools/epub_styles/258-书衣与天头.html) | 满页标题改用内容盒，比较标题中心位移和正文起页位置。 |
| 259 | 书衣与短序 · [CSS](tools/epub_styles/259-书衣与短序.css) · [HTML](tools/epub_styles/259-书衣与短序.html) | 默认续框的圆角书卡中，封面图占内容宽度一半并保持比例。 |
| 260 | 书衣与长序 · [CSS](tools/epub_styles/260-书衣与长序.css) · [HTML](tools/epub_styles/260-书衣与长序.html) | 显式切片的书卡跨页，检查圆角、图像尺寸和正文连续性。 |
| 261 | 浅塘与水尺 · [CSS](tools/epub_styles/261-浅塘与水尺.css) · [HTML](tools/epub_styles/261-浅塘与水尺.html) | 自动高度容器里的百分比图高按固有比例回退。 |
| 262 | 浅塘与岸线 · [CSS](tools/epub_styles/262-浅塘与岸线.css) · [HTML](tools/epub_styles/262-浅塘与岸线.html) | 直接包含块定高，图片按百分比取确定的内容高。 |
| 263 | 浅塘与倒影 · [CSS](tools/epub_styles/263-浅塘与倒影.css) · [HTML](tools/epub_styles/263-浅塘与倒影.html) | 祖先定高但中间层为自动高度，检查带百分比的混合算式。 |
| 264 | 浅塘与芦苇 · [CSS](tools/epub_styles/264-浅塘与芦苇.css) · [HTML](tools/epub_styles/264-浅塘与芦苇.html) | 只有最小高度的容器中，行内图片的百分比最大高度不误用版心。 |
| 265 | 浅塘与双塘 · [CSS](tools/epub_styles/265-浅塘与双塘.css) · [HTML](tools/epub_styles/265-浅塘与双塘.html) | 两层百分比连续求值与中间层自动高度并排对照，核对双图位置。 |
| 266 | 霁色与退潮 · [CSS](tools/epub_styles/266-霁色与退潮.css) · [HTML](tools/epub_styles/266-霁色与退潮.html) | 检查等比完整显示时从右下边缘计算的相对偏移和 min() 上限。 |
| 267 | 霁色与仰望 · [CSS](tools/epub_styles/267-霁色与仰望.css) · [HTML](tools/epub_styles/267-霁色与仰望.html) | 同一竖图铺满横框，比较左上与右下裁切区域。 |
| 268 | 霁色与镜面 · [CSS](tools/epub_styles/268-霁色与镜面.css) · [HTML](tools/epub_styles/268-霁色与镜面.html) | 检查拉伸填充后绝对偏移与百分比偏移的不同效果。 |
| 269 | 霁色与落日 · [CSS](tools/epub_styles/269-霁色与落日.css) · [HTML](tools/epub_styles/269-霁色与落日.html) | 核查椭圆裁切边缘、原始尺寸和仅缩小策略。 |
| 270 | 霁色与长卷 · [CSS](tools/epub_styles/270-霁色与长卷.css) · [HTML](tools/epub_styles/270-霁色与长卷.html) | 多幅图跨页，核对复合位置表达式、图片锚点和题注。 |
| 271 | 锦边与小幅 · [CSS](tools/epub_styles/271-锦边与小幅.css) · [HTML](tools/epub_styles/271-锦边与小幅.html) | 比较两个固定宽度装饰框在不同版心的外沿位置。 |
| 272 | 锦边与转角 · [CSS](tools/epub_styles/272-锦边与转角.css) · [HTML](tools/epub_styles/272-锦边与转角.html) | 对照非对称九宫格边条在 repeat 与 round 下的图案相位。 |
| 273 | 锦边与对花 · [CSS](tools/epub_styles/273-锦边与对花.css) · [HTML](tools/epub_styles/273-锦边与对花.html) | 比较 space 的两端留白和不足一片时的绘制。 |
| 274 | 锦边与出界 · [CSS](tools/epub_styles/274-锦边与出界.css) · [HTML](tools/epub_styles/274-锦边与出界.html) | 观察上下边与左右边宽度不同时中心填片的比例和裁切。 |
| 275 | 锦边与连屏 · [CSS](tools/epub_styles/275-锦边与连屏.css) · [HTML](tools/epub_styles/275-锦边与连屏.html) | 长框使用 clone 跨页，核对续页四角和文字定位。 |
| 276 | 量笺与尺分 · [CSS](tools/epub_styles/276-量笺与尺分.css) · [HTML](tools/epub_styles/276-量笺与尺分.html) | 对照绝对根字号、相对标题、嵌套正文与根相对小字。 |
| 277 | 量笺与格距 · [CSS](tools/epub_styles/277-量笺与格距.css) · [HTML](tools/epub_styles/277-量笺与格距.html) | 验证百分宽度容器的书内内距和局部文字比例。 |
| 278 | 量笺与夹注 · [CSS](tools/epub_styles/278-量笺与夹注.css) · [HTML](tools/epub_styles/278-量笺与夹注.html) | 比较嵌套 em 与 rem 外边距、通用预排字和局部声明。 |
| 279 | 量笺与小楷 · [CSS](tools/epub_styles/279-量笺与小楷.css) · [HTML](tools/epub_styles/279-量笺与小楷.html) | 核对独立星图的根相对尺寸和定高短段的溢出。 |
| 280 | 量笺与重排 · [CSS](tools/epub_styles/280-量笺与重排.css) · [HTML](tools/epub_styles/280-量笺与重排.html) | 九组短札跨页，检查段距累积和续页位置。 |
| 281 | 星印与端点 · [CSS](tools/epub_styles/281-星印与端点.css) · [HTML](tools/epub_styles/281-星印与端点.html) | 核查带偏移原点的 SVG 在横框左右对齐时的留白。 |
| 282 | 星印与满幅 · [CSS](tools/epub_styles/282-星印与满幅.css) · [HTML](tools/epub_styles/282-星印与满幅.html) | 比较默认等比容纳和非等比铺满。 |
| 283 | 星印与长窗 · [CSS](tools/epub_styles/283-星印与长窗.css) · [HTML](tools/epub_styles/283-星印与长窗.html) | 对照 slice 在宽框中的上下裁切位置。 |
| 284 | 星印与侧影 · [CSS](tools/epub_styles/284-星印与侧影.css) · [HTML](tools/epub_styles/284-星印与侧影.html) | 对照 slice 在窄框中的左右裁切位置。 |
| 285 | 星印与星册 · [CSS](tools/epub_styles/285-星印与星册.css) · [HTML](tools/epub_styles/285-星印与星册.html) | 跨页混排六种 SVG 对齐方式，核对图文衔接。 |
| 286 | 釉彩与叠色 · [CSS](tools/epub_styles/286-釉彩与叠色.css) · [HTML](tools/epub_styles/286-釉彩与叠色.html) | 比较属性、行内样式和半透明图层的叠色。 |
| 287 | 釉彩与镂空 · [CSS](tools/epub_styles/287-釉彩与镂空.css) · [HTML](tools/epub_styles/287-釉彩与镂空.html) | 核对继承的奇偶填充与路径自身的非零填充。 |
| 288 | 釉彩与描金 · [CSS](tools/epub_styles/288-釉彩与描金.css) · [HTML](tools/epub_styles/288-釉彩与描金.html) | 检查 currentColor、圆头描边和镂空边线。 |
| 289 | 釉彩与倒影 · [CSS](tools/epub_styles/289-釉彩与倒影.css) · [HTML](tools/epub_styles/289-釉彩与倒影.html) | 同一路径分别平移和绕中心旋转。 |
| 290 | 釉彩与连纹 · [CSS](tools/epub_styles/290-釉彩与连纹.css) · [HTML](tools/epub_styles/290-釉彩与连纹.html) | 八幅路径图跨页，验证图层状态和原文定位。 |
| 291 | 铸字与字模 · [CSS](tools/epub_styles/291-铸字与字模.css) · [HTML](tools/epub_styles/291-铸字与字模.html) | 同一段文字对照项目字模和普通衬线体。 |
| 292 | 铸字与复刻 · [CSS](tools/epub_styles/292-铸字与复刻.css) · [HTML](tools/epub_styles/292-铸字与复刻.html) | CSS 引用目录仅大小写不同，比较字形与行宽。 |
| 293 | 铸字与选字 · [CSS](tools/epub_styles/293-铸字与选字.css) · [HTML](tools/epub_styles/293-铸字与选字.html) | 用 unicode-range 将字母与汉字分配给不同字库。 |
| 294 | 铸字与双行 · [CSS](tools/epub_styles/294-铸字与双行.css) · [HTML](tools/epub_styles/294-铸字与双行.html) | 以两套同形字模对照字体升降部和自然行高。 |
| 295 | 铸字与字谱 · [CSS](tools/epub_styles/295-铸字与字谱.css) · [HTML](tools/epub_styles/295-铸字与字谱.html) | 字模与正文跨页，验证本地名未命中时的书内字体回退。 |
| 296 | 题牌与悬签 · [CSS](tools/epub_styles/296-题牌与悬签.css) · [HTML](tools/epub_styles/296-题牌与悬签.html) | 悬签资料框内外的通用正文与行内加粗文字 |
| 297 | 题牌与对齐 · [CSS](tools/epub_styles/297-题牌与对齐.css) · [HTML](tools/epub_styles/297-题牌与对齐.html) | 两种交叉轴对齐下的固定与相对字号 |
| 298 | 题牌与缩放 · [CSS](tools/epub_styles/298-题牌与缩放.css) · [HTML](tools/epub_styles/298-题牌与缩放.html) | 弹性容器的 em、标签的 rem 和固定行高 |
| 299 | 题牌与明细 · [CSS](tools/epub_styles/299-题牌与明细.css) · [HTML](tools/epub_styles/299-题牌与明细.html) | 局部百分比行高与作者段距 |
| 300 | 题牌与名录 · [CSS](tools/epub_styles/300-题牌与名录.css) · [HTML](tools/epub_styles/300-题牌与名录.html) | 多页资料框的悬签与重复边框 |
| 301 | 朱校与线谱 · [CSS](tools/epub_styles/301-朱校与线谱.css) · [HTML](tools/epub_styles/301-朱校与线谱.html) | 细点、粗点、虚线、双线与波浪线的行带裁剪 |
| 302 | 朱校与眉批 · [CSS](tools/epub_styles/302-朱校与眉批.css) · [HTML](tools/epub_styles/302-朱校与眉批.html) | 跨字号与颜色的祖先装饰线 |
| 303 | 朱校与改字 · [CSS](tools/epub_styles/303-朱校与改字.css) · [HTML](tools/epub_styles/303-朱校与改字.html) | 上划线、删除线与百分比线宽 |
| 304 | 朱校与旁点 · [CSS](tools/epub_styles/304-朱校与旁点.css) · [HTML](tools/epub_styles/304-朱校与旁点.html) | 着重号形状、标点与上下位置 |
| 305 | 朱校与校样 · [CSS](tools/epub_styles/305-朱校与校样.css) · [HTML](tools/epub_styles/305-朱校与校样.html) | 跨页长校样的混合字级与波浪线 |
| 306 | 断简与书号 · [CSS](tools/epub_styles/306-断简与书号.css) · [HTML](tools/epub_styles/306-断简与书号.html) | 可选断点与窄宽书号对照 |
| 307 | 断简与对照 · [CSS](tools/epub_styles/307-断简与对照.css) · [HTML](tools/epub_styles/307-断简与对照.html) | 可选断点、软连字符、零宽空格和强制换行 |
| 308 | 断简与索引 · [CSS](tools/epub_styles/308-断简与索引.css) · [HTML](tools/epub_styles/308-断简与索引.html) | 跨标签断点、链接与禁止换行 |
| 309 | 断简与分栏 · [CSS](tools/epub_styles/309-断简与分栏.css) · [HTML](tools/epub_styles/309-断简与分栏.html) | 表格及行内盒的书号断点和命中 |
| 310 | 断简与续页 · [CSS](tools/epub_styles/310-断简与续页.css) · [HTML](tools/epub_styles/310-断简与续页.html) | 多段书号跨页时的原文与位置 |

### 回归与对照采集

当前 EPUB 引擎复刻以 macOS 为验收平台，分段进度与保留差异见 [实施与验收台账](docs/实施与验收台账.md)。复杂容器分页、阅读样式和维护风险见[EPUB 引擎排版问题清单](docs/EPUB引擎排版问题清单.md)。桌面测试、Flutter 对照采集及本地 `.app` 启动分别提供引擎、排版一致性和正式宿主证据；每项只按实际结果记录。

- 日常回归运行 `./gradlew --offline -PportableDesktopTests=true :epub-engine:desktopTest :composeApp:desktopTest`。与 Windows 工作流一样，显式排除依赖 macOS 系统字体、固定外部字体或 EPUB 样本的指定套件。测试范围见 [构建配置](composeApp/build.gradle.kts)。macOS 仍须配置上面的应用字体。
  - 可移植模式未设置 `COMPOSE_EPUB_CAPTURE_FONTS` 时，`DesktopFontStretchTest` 跳过固定思源宋体断言，其余字宽测试独立运行。设置后会检查目录中的 `SourceHanSerifSC-Regular.otf`。完整模式缺少该配置会报错。
- 移动端运行 `./gradlew --offline --continue :epub-engine:testDebugUnitTest :composeApp:testDebugUnitTest :epub-engine:iosSimulatorArm64Test :composeApp:assembleDebug :composeApp:compileKotlinIosArm64 :composeApp:compileKotlinIosSimulatorArm64`。iOS 编译需要 macOS 和 Xcode。
- 完整桌面验收运行 `./gradlew --offline :epub-engine:desktopTest --rerun :composeApp:desktopTest --rerun`。默认保留所有测试，包括脚注上划线的原生绘制对照及跨后端像素断言。请在 macOS 上提供下列仓外输入。
  - `COMPOSE_EPUB_CAPTURE_FONTS` 指向四款思源字体目录，`COMPOSE_EPUB_C20_FONT` 指向其中的 `SourceHanSerifSC-Regular.otf`，`B24_FIXED_FONT` 指向字簇回归的 `synthetic.ttf`。
  - `COMPOSE_EPUB_CAPTURE_INPUTS` 为换行分隔的 EPUB 绝对路径，包含表格与竖排样本。另设 `COMPOSE_EPUB_CAPTURE_WIDTH`、`COMPOSE_EPUB_CAPTURE_HEIGHT`、`COMPOSE_EPUB_CAPTURE_FONT_SIZE`，每轮为 `COMPOSE_EPUB_CAPTURE_OUT` 新建空目录。
  - 竖排装饰、背景、混排字体及脚注回归另需各自的 `COMPOSE_EPUB_*_INPUT`。本机已有验收包时可对照仓外 `stage109-20261212/verification/command.json` 的 `environment` 和 `stage111-20261212/run-verification.py` 的 `environment()` 函数，复用输入并重新计算当前源码摘要。每轮输出使用新目录，保留旧证据。
- `python3 tools/build_mixed_epub.py --help` 查看合成 EPUB 的生成方式。
- `python3 tools/capture_compose.py --help` 查看独立的 Compose 布局采集。对照采集需要四款思源宋体和思源黑体的 Regular、Bold OTF 文件。
- `python3 tools/capture_flutter.py --help` 查看固定提交的 Flutter 对照采集。脚本在临时目录运行，Flutter 仓库路径只用于对照。
- `python3 tools/compare_layout.py --help` 查看原文、逐行 UTF-16、CFI、页数和行框的比较规则。
- `python3 tools/epub_adapt.py --help` 查看真机当前页 EPUB 适配流程（截图 → 拉取当前书 → Chrome 阅读缩放同位置渲染 → 自动选基准对比 → 热点裁剪与 report.md 归因，可选引擎探针），操作说明见[EPUB 真机适配流程](docs/EPUB真机适配流程.md)。

桌面采集通过正式绘制入口使用白纸黑字配色，JSON 与 PNG 读取同一绘制准备结果；作者显式色、透明色和整纸背景按正式配色规则保留。计算样式来自本次分页实际使用的样式树，合并后的 `runs` 和保留覆盖顺序的 `layoutSpans` 分别记录有效跨度与原生跨度。

各章的 `unsupportedStyleFields` 列出尚不能恢复的字段，包括祖先投影盒、缺少包含块尺寸的百分比／calc、物理基线位移及独立 ruby 样式。字体请求链不等于最终 glyph 身份；核心比较通过也不代表详细样式、对象或像素一致。

EPUB 样本、字体、安装包、截图、布局 JSON 和日志存放在本地验收目录。
