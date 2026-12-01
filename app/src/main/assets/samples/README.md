# 文件格式示例仓库

本目录存放文件管理器 / 预览能力的示例文件，供开发自测与演示使用。

- `sample-deck.pptx`：最小 OOXML 演示文稿，含 3 页文本与 1 张内嵌图片，
  用于验证 `PresentationPreviewPanel` 的逐页文本 + 首图预览与翻页。

预览实现：`app/src/main/java/io/github/androiddesktop/files/PresentationPreviewPanel.kt`
