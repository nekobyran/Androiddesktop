# 0.9.4 桌面和文件管理器

## 回收站

0.9.1 把回收站固定在靠近右下角的空格。0.9.4 把回收站存为一条桌面记录。它和应用图标使用相同的格子、图文尺寸与拖动手势。桌面模式直接拖动，手机模式先长按再拖动。松手后图标吸附到网格，重开桌面或改变窗口尺寸时尽量保留原来的行列。点「整理桌面项目」会重新排列所有图标。桌面右键菜单由桌面层注册，关闭顶栏后仍可使用。

点击桌面回收站会选中文件管理器的「回收站」标签。如果文件窗口正在查看别的目录，会为回收站另开标签，原目录保持打开。文件选择器不会被用作回收站窗口。桌面快捷方式、桌面文件夹和普通文件分别按原有记录还原。桌面快捷方式的删除不会移走源文件。没有共享存储权限时，可以查看和还原桌面项目，读取共享存储中的回收文件需要另行授权。

## 创建文件和压缩包

| 位置 | 操作 | 保存位置 |
| --- | --- | --- |
| 桌面空白处 | 右键点「新建文件夹」或「新建」 | 桌面文件夹可收纳应用和快捷方式。新建文档的原件保存在「应用文档／桌面」，可以从文件管理器的「桌面文件」进入 |
| 文件目录空白处 | 右键新建文件夹、文本文档、Markdown 文档或自定文件名的空白文件 | 当前目录 |
| 文件夹项目 | 右键点「在此文件夹中新建」 | 选中的文件夹内部 |
| 桌面或文件目录空白处 | 右键点「创建压缩包…」，勾选要打包的内容，留空可创建空 ZIP | 桌面文件目录或当前目录 |
| 桌面文件、目录中的文件和文件夹 | 右键点「压缩为 ZIP…」 | 预先选中右键点击的文件或已选的多项。压缩时保留原文件 |
| 手机文件管理器 | 点击「更多选项」或每行的操作按钮 | 与对应的右键操作相同 |

ZIP 和新建文件均不覆盖同名项目。回收站内不提供创建和粘贴。Android 受限目录沿用已支持的文件夹操作。

## 实现参考

菜单按目录操作和单项操作分开组织，参考了 Material Files 的[目录菜单](https://github.com/zhanghai/MaterialFiles/blob/93c333960aa897836ba3f215a19d0cb0de494db1/app/src/main/res/menu/file_list.xml)、[项目菜单](https://github.com/zhanghai/MaterialFiles/blob/93c333960aa897836ba3f215a19d0cb0de494db1/app/src/main/res/menu/file_item.xml)和[新建对话框](https://github.com/zhanghai/MaterialFiles/blob/93c333960aa897836ba3f215a19d0cb0de494db1/app/src/main/java/me/zhanghai/android/files/filelist/CreateFileDialogFragment.kt)。这里使用项目自有的 Kotlin 菜单、Material 控件、文件控制器以及 Rust 网格和压缩代码。未引入上游代码、素材或运行时依赖。

网格继续加载原版 DocumentsUI 布局。Android 12 的 [TextView 单行设置](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/core/java/android/widget/TextView.java#L10362-L10379)会打开水平滚动，[绘制前](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-12.0.0_r1/core/java/android/widget/TextView.java#L7626-L7658)会调整可见文字的位置。项目在加载网格控件后关闭标题水平滚动，让居中标题按卡片宽度布局。回收日期在网格中使用短格式，列表里保留完整日期和时间。

## 真机验收

使用 Android 12 的独立测试包 `io.github.androiddesktop.builtinui`，正式包不参与测试。菜单图片取自真机控件的原始尺寸，保留 PNG。文件名中的 ui092 是首次验收时的开发版本。合入主分支的 Hegimi 0.9.3 后，本次发行版本改为 0.9.4，构建号 205。

| 范围 | 验收结果 |
| --- | --- |
| 桌面网格 | 在 390 × 468、760 × 320、800 × 500 dp 下检查同宽高的应用和回收站图标。手机短划不移位，长按后移动一行。桌面拖动后按格吸附，重新读取位置并调整为 688 × 420 dp 后保持行列 |
| [桌面右键](../../test/longterm/ui092-desktop-menu.png)和[新建子菜单](../../test/longterm/ui092-desktop-new.png) | 关闭顶栏后新建文本文档，右键该文件时没有同时打开文件。压缩包只收录了该文件，桌面同时显示原件和压缩包的快捷方式 |
| 回收站入口 | 移入回收站后，在文件窗口的「回收站」标签看到了快捷方式。再次打开时未增加标签或窗口。点击还原后快捷方式回到桌面，原文件仍在 |
| [桌面回收站列表](../../test/longterm/ui094-files-trash.png)与[手机竖屏网格](../../test/longterm/ui094-phone-trash-portrait.png) | 未授予共享存储权限时，两个界面各有一个授权入口。手机网格的「行程安排.md」、快捷方式类型和短日期均完整可见。清空桌面项目的操作独占一行 |
| [目录空白处](../../test/longterm/ui092-directory-menu.png) | 通过右键新建文件夹和 Markdown 文档，创建的空 ZIP 能打开，条目数为 0 |
| [文件项目](../../test/longterm/ui092-file-menu.png) | 鼠标右键带入选中的文件。解压后只有预选文件，内容与原文一致。同名新建返回失败，原文仍在 |
| [手机菜单](../../test/longterm/ui092-phone-menu.png) | 切换到手机形态后，通过「更多选项」能找到新建和创建压缩包 |
