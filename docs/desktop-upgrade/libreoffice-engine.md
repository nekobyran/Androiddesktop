# LibreOffice 原生引擎

## 来源与打包

- 引擎：LibreOffice `26.2.6.3`，官方 `LibreOffice/core` 同名版本标签。
- JNI 包装：官方 `android/Bootstrap/src/org/libreoffice/kit`，保留原始类名、字段、回调和 MPL 2.0 版权。
- 原生二进制：F-Droid `org.documentfoundation.libreoffice` 的 128 / 129 / 130 / 131 四包，分别对应 x86 / x86_64 / armeabi-v7a / arm64-v8a。
- `command/Prepare-LibreOffice.ps1 -Download` 获取缺少的固定版本包，核对实际 APK 包名、版本、ABI，逐 ABI 提取 14 个原生库及匹配的 program/share/unpack 资源。
- 引擎文件生成于 `app/build/generated/`，原始 APK 保存在 Git 忽略的 `resource/upstream/libreoffice-android/`。Gradle 资产与 JNI 合并任务依赖同一准备任务，按 ABI 分发。
- 未引入上游 Android 应用的 UI。许可证位于 `assets/office/licenses`；完整对应源码与构建资料：[LibreOffice 26.2.6.3](https://github.com/LibreOffice/core/tree/libreoffice-26.2.6.3) 与 [F-Droid 包记录](https://f-droid.org/packages/org.documentfoundation.libreoffice/)。

## 生命周期和处理边界

`NativeOfficeEngine` 首次打开文档时解包并初始化。JNI、文件读取、保存及瓦片渲染在一个工作线程上依次执行；Kotlin 负责 Android 生命周期和 URI，文档解析、排版、编辑与导出由原生 LibreOffice 处理。每个文档保留独立原生对象和工作目录，关闭时销毁对象及临时文件。

Rust 计算当前可见区域及一圈瓦片。固定瓦片为 384 个物理像素，缩放及 DPI 改变 CSS 和 twip 映射。原生 RGBA 缓冲区和 Bitmap 复用，避免整份长文档渲染。上游字体缓存目录改为当前应用自己的缓存目录。

上游 String paste JNI 错将 UTF-16 字符数当作 UTF-8 字节数，实际截断中文输入。`office_jni.c` 通过匹配版本的官方 C ABI 传输字节数组，选择文字也以 UTF-8 字节返回并释放原生返回内存。四 ABI 均以 `-Wall -Wextra -Werror` 编译。新增 Google Fonts 的 Noto Emoji 轮廓字体及 OFL 许可证，仅用于引擎自己的字体目录；PDF 的单色 Emoji 字形已实际渲染验证。

本地原文件保存先在同目录生成新文档，再使用原子 rename。SAF 文档使用已授权的 URI 写入；成功必须有真实引擎输出和写入结果。

## 验证要求

`OfficeEngineTest` 使用含中文、表格、页眉和显式分页的 DOCX：执行 Unicode 编辑、生成真实像素、保存原文件、检查表格/页眉、重开后读回编辑内容，并导出至少两页 PDF。页面还需渲染检查。

2026-10-13：四 ABI debug 与 instrumentation 构建成功，MuMu 1 Android 15 原生测试通过。文档保存后 7,093 bytes，PDF 31,447 bytes / 2 页，中文、Ω、猫咪字符、表格与页眉保留。PDFium 页面渲染已人工检查，末尾字形可见。证据为 `verification/desktop-upgrade/runtime/mumu-1/office-outline-emoji/`，复现入口为 `command/Verify-OfficeEngine.ps1`。

当前文档仅说明已接入的路径，不表示已经完成 WPS 级生产验收。完整 Office 窗口入口、工具栏各功能、复杂版式、字体、PDF 编辑、保存错误、多窗口及长期性能仍按总体验收矩阵推进。
