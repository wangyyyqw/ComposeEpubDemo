# EPUB 双引擎解析对照

在仓库根运行，沿用 EpubFlux 示例阅读器的 `EPUB_READER_FONTS_DIR`。需要本地 Gradle 依赖、Flutter 和已完成依赖解析的 Spectacular 工作树。默认读取同级 `../Spectacular`，可用 `--spectacular` 指定其他目录。

```sh
python3 tools/compare_epub.py --out samples.json
python3 tools/compare_epub.py --samples --out books.json 图书目录/*.epub
```

不传文件时运行四个异常 XHTML 样本。传入书籍时可用 `--samples` 一起运行。退出码 0 表示比较通过，1 表示有差异或执行失败，请结合控制台和本次生成的 JSON 判断。脚本临时导出每本书的解析数据，退出时清理，报告仅列出计数与首个差异位置。

比较项目包括章节路径、目录来源和层级、封面、图片、字体、外链样式表路径、正文元素及其 CFI、逻辑文本与起点 CFI。外链样式表对照取 Spectacular 的 head 直接子链接，带媒体条件、禁用或放在正文中的链接需人工核实。资源比较只验证路径。相邻文本仅在同一 CFI 步且 UTF-16 偏移连续时合并。仅有 CRLF 或 CR 与 LF 差异的纯空白片段单独计数，非空白正文中的换行差异仍会报错。
