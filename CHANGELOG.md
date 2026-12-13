# Compose EPUB 版本记录

## 0.1.0 · 2026-12-13

首个独立分发版本，提供 Android、桌面 JVM、iOS arm64 和 iOS 模拟器 arm64 的 Kotlin Multiplatform 产物及源码。

- `epub-engine` 支持 EPUB 解析、元数据、CSS 排版、字体图片、分页与滚动、自绘、目录与搜索、位置恢复、链接和脚注。
- `epub-compose` 提供可嵌入的阅读区域、手势和翻页控制，自动引入同版本引擎。
- 保留开发快照中的会话接口。新项目推荐使用 `EpubReadingRequest` 搭配 `EpubEngine.read` 或 `EpubReader`。
- 修复导航完成后、组件下一帧重组前接收的翻页可能被取消的问题。
- ZIP 附两套独立示例。由宿主管理文件授权、书架和阅读进度。桌面需要匹配系统架构的 Skia 运行时。iOS 通过 Kotlin Multiplatform 使用。

从 `0.1.0-SNAPSHOT` 升级时，将本库仓库切换到解压后的 `repository/`，并将依赖版本改为 `0.1.0`。
