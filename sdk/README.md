# Compose EPUB 0.1.0

将 EPUB 阅读区域嵌入现有应用，或者用引擎自己绘制阅读界面。支持 Android、桌面 JVM 和 iOS KMP 真机与模拟器 arm64。

1. 将整个解压目录放到宿主项目的 `libs/compose-epub/`。
2. 在 `settings.gradle.kts` 的 `dependencyResolutionManagement.repositories` 里添加 `maven { url = uri("libs/compose-epub/repository") }`，保留 `google()` 和 `mavenCentral()`。
3. 在 `commonMain.dependencies` 里添加 `implementation("dev.composeepub:epub-compose:0.1.0")`。自建界面时只需 `implementation("dev.composeepub:epub-engine:0.1.0")`。

[快速接入](docs/快速接入.md)包含最小阅读界面和运行命令。[API 使用指南](docs/API使用指南.md)介绍目录、搜索、位置恢复、自绘、字体与图片。

- [纯引擎示例](examples/engine)在终端打印正文、翻页和原文位置。传入第二个参数可在新目录导出带高亮的翻页预览 PNG，见[自绘代码](examples/engine/src/commonMain/kotlin/Read.kt)。
- [Compose 示例](examples/compose-reader)打开阅读窗口并记住进度。

首次构建需要下载 Gradle 和外部依赖。两个示例均从本包的 `repository/` 读取 EPUB 库，请保留目录结构。

[版本记录](CHANGELOG.md) · [Apache-2.0](LICENSE) · [第三方声明](THIRD_PARTY_NOTICES.md)
