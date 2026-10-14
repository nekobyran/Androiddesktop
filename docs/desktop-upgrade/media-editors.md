# 内置图片编辑与视频剪辑

用户于 2026-10-15 明确要求图片程序能够编辑，视频程序提供基本剪辑。本模块使用现有 managed 窗口、应用内文件选择器和 Material 控件；编辑与输出使用实际原始文件。

## 图片

- 图片窗口提供自由及固定比例裁剪、角点和边缘拖动、旋转、水平/垂直翻转、亮度与对比度、撤销/重做、窗口适配和 PNG/JPEG 副本导出。
- UI 的采样预览只用于显示。`ImageEditEngine` 根据 Exif 八种方向和用户变换逆算原图区域，以 `BitmapRegionDecoder` 的原始像素生成输出；其他 Android 图片解码格式使用完整原图解码。输出方向显式规范为正常方向。
- 历史仅保存编辑值，不保存 Bitmap。全尺寸导出使用应用内共享门控；内存不足明确报告，不自动降低导出分辨率。像素缓冲预算保留可用堆空间的四分之一；解码器和 Android 图形资源仍需以设备实测约束。
- 小裁剪区域切换比例至少保留一个源像素。触摸使用二维最近边角和活动指针，切换手指时重新建立拖动基点。键盘箭头可移动裁剪区域，辅助功能操作可缩放。

## 视频

- 在视频播放窗口选择“剪辑视频”，即可设置入点和出点、在播放头分割、添加片段、调整顺序、删除、改变速度、旋转、撤销/重做，以及预览、导出 MP4 和取消。
- `VideoEditorProject` 保存不可变片段列表。成功导出的列表和画布选项独立记录；导出期间的新编辑不会被清除，撤销到已导出的内容会恢复干净状态。
- Media3 1.9.1 的 `Composition` 同时用于预览和导出。`setDurationUs` 使用完整源时长；裁剪使用微秒配置，速度同时作用于音频和视频。
- `CompositionPlayer` 不支持直接绑定 `PlayerView` 的 TextureView。本模块从 TextureView 创建原生 `Surface`，使用 `Surface + Size` 接入 CompositionPlayer，在后台释放预览播放器，恢复时重建并回到原播放头。
- 默认画布使用可容纳所有片段的各轴最大尺寸，重排不会静默降低后续片段的分辨率。720p、1080p、4K 是用户明确选择的输出选项。设备不支持请求尺寸时报告错误，不让编码器自动改变画质。
- 应用内所有窗口的导出共用串行队列，等候任务不创建编码器。导出后由 MediaExtractor 检查实际显示尺寸、样本、预期音轨和时间线时长；MP4 的轨道方向矩阵计入显示尺寸。时长容差包含实际源帧间隔。

## 文件与生命周期

应用内选择器提供保存位置和已有目标的替换确认。导出拒绝原文件目标，并通过原生文件描述符的设备号与 inode 识别 content URI 和文件路径指向同一原文件的情况。结果先写入临时文件，在检查完成后原子提交；失败和取消清理临时内容。

取消与最终提交共享同一个状态锁。取消先发生时不提交；提交先完成时取消返回失败，保留成功结果。编辑器关闭会停止导入、加载、预览和导出任务；过期位图回调在主线程释放，不依赖 View 再次附着。

## 来源

- [AndroidX Media3 1.9.1](https://github.com/androidx/media/tree/1.9.1)：Composition、CompositionPlayer、Transformer、效果与编码 API，Apache 2.0。
- [uCrop](https://github.com/Yalantis/uCrop)：图片坐标、裁剪与导出逻辑参考，Apache 2.0；本工程直接使用 Android Matrix、Canvas 和 AndroidX ExifInterface。
- [Grafika EncodeAndMux](https://github.com/google/grafika/blob/master/app/src/main/java/com/android/grafika/EncodeAndMuxActivity.java)：真实 AVC/EGL 测试视频生成模式，Apache 2.0。
- [Material Design Icons](https://github.com/google/material-design-icons)：标准编辑动作图标，Apache 2.0。

## 验证

`command/Verify-MediaEditors.ps1` 只运行任务创建的 MuMu 1（`127.0.0.1:16416`，创建标识 `1791822551030470`），生成原始像素、AVC/AAC、编辑后图片和真实 MP4，读取输出而非仅断言按钮存在。当前五项图片和四项视频仪器测试覆盖方向、全分辨率、原文件保护、裁剪手势、真实纹理预览、剪辑顺序、声音、速度、旋转、不同尺寸、取消、前后台及导出期间的编辑。

完整回归结果及证据位置在 [总体验收](verification.md) 中记录。此模块的通过范围不代替整体多窗口性能、所有媒体格式、WPS 级 Office 能力或正式签名版本的验收。
