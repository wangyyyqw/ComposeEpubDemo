# EpubFlux 0.2.0-rc.6 · EPUB 排版与渲染引擎

EpubFlux 为 Android、桌面 JVM 和 iOS arm64 真机及模拟器提供 EPUB 解析、CSS 排版、分页绘制和原文定位。引擎可独立接入，配套的 Compose 阅读组件用于快速验证排版和交互。

此 SDK 为 [0.2.0-rc.6 预发布版](https://github.com/wangyyyqw/EpubFlux/releases/tag/0.2.0-rc.6)。使用旧版的项目请先阅读[从旧候选版升级](../docs/快速接入.md#从旧候选版升级)或[从首版迁移](../docs/快速接入.md#从首版迁移)。

1. 将整个解压目录放到宿主项目的 `libs/EpubFlux-0.2.0-rc.6/`。
2. 按[仓库配置](../docs/快速接入.md#添加到现有工程)将 `dev.epubflux` 限定到本包的文件仓库，保留 `google()` 和 `mavenCentral()`。
3. 在 `commonMain.dependencies` 中添加 `implementation("dev.epubflux:epubflux-engine:0.2.0-rc.6")`。如需嵌入现成的阅读界面，改用 `implementation("dev.epubflux:epub-compose:0.2.0-rc.6")`，它会自动引入引擎。

[快速接入](../docs/快速接入.md)介绍引擎接入和示例运行方式。[API 使用指南](../docs/API使用指南.md)介绍目录、搜索、位置恢复、自绘、字体与图片。[多看扩展兼容性](../docs/多看扩展兼容性.md)列出已适配的写法和限制。

- [纯引擎示例](examples/engine)在终端打印正文、翻页和原文位置。传入第二个参数可在新目录导出带高亮的翻页预览 PNG，见[自绘代码](examples/engine/src/commonMain/kotlin/Read.kt)。
- [Compose 示例](examples/compose-reader)打开阅读窗口并记住进度。
- [独立宿主测试](../integration/consumer)自行生成样书，可分别验证纯引擎和阅读组件。见[运行命令](../docs/快速接入.md#验证解压包)。

首次构建需要下载 Gradle 和外部依赖。示例和测试均按根目录的 `version.txt` 选择版本，从本包的 `repository/` 读取 EPUB 库，请保留目录结构。

[版本记录](../CHANGELOG.md) · [Apache-2.0](../LICENSE) · [第三方声明](../THIRD_PARTY_NOTICES.md)
