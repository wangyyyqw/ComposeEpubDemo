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

标准 HTML 和 CSS 以相同视口、字号和字体下的 Chrome 渲染为准。只对多看专有扩展做兼容处理，不按书名、类名或页面内容识别版式。阅读器的安全区和状态栏由宿主管理，对照时单独记录安全区高度。

1. 在 [tools/epub_styles](tools/epub_styles) 中按顺序新增一对同名文件，例如 `001-标题居中.css` 和 `001-标题居中.html`。从 `001` 开始，每种独立场景一个三位编号。`000` 是使用说明，不计入适配记录。
2. CSS 保留复现所需的选择器、声明顺序和媒体条件。HTML 写符合 XHTML 语法的正文片段，保留必要的祖先结构、类名和行内样式，用原创短文替换原书内容。涉及整页选择器时可保留完整的 `<body>` 元素。在片段开头用 HTML 注释写明复现条件和预期效果。
3. 将原创 PNG 和静音 M4A 放在与记录同名的目录中，HTML 用 `Images/文件名.png` 和 `Audio/文件名.m4a` 引用。全书唯一的 `cover.png` 会标为 OPF 封面，`cover~slim.png` 只作为候选资源打包。CSS 引用 `Fonts/probe.ttf` 可使用项目自制的多边形字形。
4. 在仓库根目录运行以下命令。[生成脚本](tools/build_style_epub.py) 按编号把全部记录合入一本 EPUB，每条记录有独立的章节、样式表和目录入口。缺少配对文件、内容为空或编号重复时生成失败。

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
| 005 | 全屏封面与窄版选图 · [CSS](tools/epub_styles/005-全屏封面与窄版选图.css) · [HTML](tools/epub_styles/005-全屏封面与窄版选图.html) | 书架显示蓝色原图。无全屏标记的独立 SVG 封面自动选中橙色窄版，铺满整屏，四角标记完整。 |
| 006 | 跨页书籍卡片 · [CSS](tools/epub_styles/006-跨页书籍卡片.css) · [HTML](tools/epub_styles/006-跨页书籍卡片.html) | 364 × 500，字号 20。卡片两页水平居中，侧影连续且页缝无暗边。封面宽度为内容区的 40%，等比缩放并保留圆角。手写字体缺失时汉字回退到应用宋体。 |
| 007 | Flex 单页书籍卡片 · [CSS](tools/epub_styles/007-Flex单页书籍卡片.css) · [HTML](tools/epub_styles/007-Flex单页书籍卡片.html) | 364 × 715，阅读字号 16、20、21。双轴居中的 Flex 容器及后代保留作者的固定像素值，标题 24px、内边距 20px，标签同行，简介和页脚在同一页。封面宽 40%，高度按原图比例计算。 |
| 008 | SVG 独立封面 · [CSS](tools/epub_styles/008-SVG独立封面.css) · [HTML](tools/epub_styles/008-SVG独立封面.html) | 外层 SVG 使用 `preserveAspectRatio="none"`，单图匹配 OPF 封面时进入整页布局。合集复用 005 的封面，显示橙色窄版。无窄版且屏幕比例差异较大时，前景按可容纳尺寸的 85% 等比居中，模糊背景铺满屏幕。 |
| 009 | 单图扉页 · [CSS](tools/epub_styles/009-单图扉页.css) · [HTML](tools/epub_styles/009-单图扉页.html) | 无正文的独立大图按整屏等比居中，阅读字号 16、20、24 下尺寸一致，不叠加正文页边距和作者的 5pt 外边距。原图两边均至少 600px，宽高比为 0.5～0.9。缩略图、图文混排、连续扫描页保留原排版。 |
| 010 | 块级书籍简介卡片 · [CSS](tools/epub_styles/010-块级书籍简介卡片.css) · [HTML](tools/epub_styles/010-块级书籍简介卡片.html) | 364 × 715、阅读字号 16、20、21 时完整显示一页。独立简介页不叠加 body 固定上下内边距，百分比内边距保留。标题 32px、简介 17px，封面按两层 70% 宽度等比缩放。高度 500 时只在首尾闭合圆角，页缝保留侧边，显式 `box-decoration-break: clone` 仍逐页闭合。 |
| 011 | 全屏背景卷首页 · [CSS](tools/epub_styles/011-全屏背景卷首页.css) · [HTML](tools/epub_styles/011-全屏背景卷首页.html) | 384 × 853、字号 20。固定底图按 `cover` 等比铺满，独立标题框按 `contain` 居中，保留注音、1.1em 标题和 0.6em 副标题。副标题同行，点状分隔线高 1px，隐藏阅读页脚。带后续正文的章节沿用正文区域。 |
| 012 | 标题包裹的独立封面 · [CSS](tools/epub_styles/012-标题包裹的独立封面.css) · [HTML](tools/epub_styles/012-标题包裹的独立封面.html) | 首章 `h1` 至 `h6` 内仅有 `alt="封面"` 的竖图时，即使图片小于 600px、路径与 OPF 封面不同，也按独立封面显示。合集第 012 章用 `h1 class="cover"` 标记分册封面。384 × 853 下背景铺满，前景宽度为整纸的 85%，等比居中，无标题留白和阅读页脚。含图注或链接时保留正文排版。 |
| 013 | 透明头图出血与引文字体 · [CSS](tools/epub_styles/013-透明头图出血与引文字体.css) · [HTML](tools/epub_styles/013-透明头图出血与引文字体.html) | `qrbleed: left top right` 沿用多看三边出血规则。纸宽 384px 时，720 × 254 透明图等比显示为 384 × 135.5px，纯色背景贴顶、贴左右，底边随引文结束。文字保留版心和 2em 缩进，优先使用书内楷体，缺失时按作者字体顺序回退。 |
| 014 | 全屏背景书籍简介 · [CSS](tools/epub_styles/014-全屏背景书籍简介.css) · [HTML](tools/epub_styles/014-全屏背景书籍简介.html) | 384 × 853、字号 20、正文行高 1.6 倍。固定底图和遮罩铺到四角，单张 Flex 简介卡片整屏居中，隐藏阅读状态栏。作者与信息表使用字体自然行高，标题与简介保留 1.1 倍行高，封面按可用宽度等比显示。生成时嵌入 33 MiB 自制测试字体，观察评级“甲”的多边形字形。清单内字体单项限额 64 MiB，普通资源仍为 32 MiB。 |
| 015 | 连续图片独立扉页 · [CSS](tools/epub_styles/015-连续图片独立扉页.css) · [HTML](tools/epub_styles/015-连续图片独立扉页.html) | 同章仅有连续通栏图块，每块一张宽度为 100% 的竖图。每张图两边均至少 600px、宽高比 0.5～0.9 时，各占一页并按整屏等比居中，不叠加阅读页边距和 1em 外边距，隐藏阅读状态栏。每张图保留独立 CFI。含正文、图注、链接、画廊或尺寸不符的图片时保留原排版。 |
| 016 | 独立制作信息页 · [CSS](tools/epub_styles/016-独立制作信息页.css) · [HTML](tools/epub_styles/016-独立制作信息页.html) | 384 × 853、阅读字号 20。独立居中卡片含封面、标题和多行左右浮动字段时按整纸排版，隐藏阅读状态栏。仅根字号跟随阅读设置，保留作者字体、行高和间距。标题 28px、信息行 13px，书名与标签同行，底部说明同页。封面宽为卡片内容的 65%，保持 428∶616。含后续正文时保留正常分页。 |
| 017 | 竖排双语连续分栏 · [CSS](tools/epub_styles/017-竖排双语连续分栏.css) · [HTML](tools/epub_styles/017-竖排双语连续分栏.html) | 版心 364 × 715、字号 20。正文 `vertical-rl` 每栏宽 35px，原文在右，译文向左接排，整列跨页。保留作者字体、注音和竖排标点。译文 `rgba(var(--rgb), calc(var(--opacity) * 1%))` 为 12% 的淡粉色，圆角 4px、内边距 12px、上下外边距 8px。翻页优先使用书脊方向，未指定时整页竖排向右滑看下一页。 |
| 018 | SVG 独立内封 · [CSS](tools/epub_styles/018-SVG独立内封.css) · [HTML](tools/epub_styles/018-SVG独立内封.html) | 非 OPF 封面的单图页，SVG 宽 100%，`image` 完整覆盖 `viewBox`，按 `xMidYMid meet` 等比居中。原图两边均至少 600px、宽高比 0.5～0.9 时按整屏适配，不叠加正文边距或阅读状态栏。样例复用 006 的竖图，竖屏宽度随屏幕变化，横屏按高度限制。带图注、局部偏移、裁切或连续扫描章保留原排版。 |
| 019 | Flex 独立献词页 · [CSS](tools/epub_styles/019-Flex独立献词页.css) · [HTML](tools/epub_styles/019-Flex独立献词页.html) | 整纸 384 × 853，字号 20px。两段各一行，自动宽度含 2em 首行缩进，分别为 180px、260px。上下各 0.5em 外边距，段间相隔 1em。空标题和段落作为整体居中，隐藏阅读状态栏。书内缺少指定的汉仪旗黑时回退到系统黑体。 |
| 020 | 固定背景内容介绍 · [CSS](tools/epub_styles/020-固定背景内容介绍.css) · [HTML](tools/epub_styles/020-固定背景内容介绍.html) | 384 × 853、字号 20px。缺图时保持白底，头图父行高 26px，空标题的换行和带内边距的空行内盒均占位，保留三个空段。红色引文按整纸宽度排成 14 字和 8 字两行，保留 2em 首行缩进，不显示阅读状态栏。样书使用原创文字和后备字体，原书复核内嵌字体。 |
| 021 | 逐字粗体标题与上标链接 · [CSS](tools/epub_styles/021-逐字粗体标题与上标链接.css) · [HTML](tools/epub_styles/021-逐字粗体标题与上标链接.html) | 版心 364 × 715、字号 20px。整段逐字加粗的部标题、副标题为 19px，居中注号 15px，章标题 17px。苹方缺失时系统黑体以半粗显示粗体。正文随设置缩放，上标链接默认蓝色带下划线，作者可改色或取消下划线。 |
| 022 | 独立横向 Flex 简介卡片 · [CSS](tools/epub_styles/022-独立横向Flex简介卡片.css) · [HTML](tools/epub_styles/022-独立横向Flex简介卡片.html) | 整纸 384 × 853、阅读字号 20px、行高 1.6 倍。无底图的单张卡片在一页内居中，隐藏阅读状态栏。保留作者字体，简介行高 1.3 倍，标题和署名用自然行高。封面含边框宽为内容区的 40%，图像等比缩放。来源前的 12px 内嵌 SVG 书形图标与文字间隔 8px，制作信息和底部圆角完整。 |
| 023 | 独立图集与多看音频 · [CSS](tools/epub_styles/023-独立图集与多看音频.css) · [HTML](tools/epub_styles/023-独立图集与多看音频.html) | 版心 364 × 715、阅读字号 20px、行高 1.6 倍。标题“甲”显示书内多边形字形，`local()` 别名仅作后备。标题上距 19px、行高 26px。八张图分两行，每张宽 20% 且等比缩放。虚线上下各留 0.5em，保留两枚多看音频图标，样书使用半秒静音。 |
| 024 | 独立固定背景制作说明 · [CSS](tools/epub_styles/024-独立固定背景制作说明.css) · [HTML](tools/epub_styles/024-独立固定背景制作说明.html) | 整纸 384 × 853、阅读字号 20px。固定湖景等比覆盖整纸，圆月保持正圆，隐藏阅读状态栏。卡片从顶部安全区下沿再留原书的 `0.5em`（10px），不加页眉和正文边距。安全区高 53.33px 时距屏顶 63.33px，无安全区时为 10px。左右分别留 23.84px 和 63.84px，宽 296.32px，保留 28px 圆角、阴影和半透明底色。两种内嵌测试字体的基线不同，13px 双行段落高约 35.8px。 |
| 025 | 固定背景与百分比外边距 · [CSS](tools/epub_styles/025-固定背景与百分比外边距.css) · [HTML](tools/epub_styles/025-固定背景与百分比外边距.html) | 384 × 853、根字号 20px。固定底图等比覆盖整纸，圆环保持正圆，隐藏阅读状态栏。正文左右各留 1%，段落上下外边距按包含块宽度的 80% 计算。首行行盒距安全区下沿约 301.06px，三行均居中，字号 15px、行高 19.5px，“甲”显示内嵌测试字形。 |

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
