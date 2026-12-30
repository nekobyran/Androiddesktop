# 0.9.1 浏览器与桌面

## 浏览器

桌面保留可拖动标签栏。左侧展开按钮或 Ctrl+Shift+A 打开标签搜索，可按页面标题或域名筛选，回车切换到首个匹配项。Ctrl+L 定位到地址栏，Ctrl+Tab 切换标签，Ctrl+T 新建标签。宽窗将网页共享和插件入口放在地址栏旁，宽度不超过 820 CSS 像素时收进菜单。

手机保留单行工具栏，点击带数字的标签按钮打开触控列表，可搜索、切换、新建或关闭标签。手机横屏也按手机形态显示。两种形态都从新标签页直接进入收藏、历史和下载。切换形态只改浏览器外层控件，原网页继续使用原来的 WebView。

沿用原有 Chromium 版本和 [BSD 许可](../../app/src/main/assets/licenses/chromium/LICENSE)。[桌面新标签页样式](https://github.com/chromium/chromium/blob/dd4aee947fb54d91b06a26940f547edabd1276ea/chrome/browser/resources/new_tab_page/app.css)和 [Android 工具栏尺寸](https://github.com/chromium/chromium/blob/dd4aee947fb54d91b06a26940f547edabd1276ea/chrome/browser/ui/android/toolbar/java/res/values/dimens.xml)原样放在 [chromiumLayout](../../app/src/chromiumLayout/)。构建时只提取桌面搜索框的高度、宽度档位和断点，以及 Android 新标签页搜索框高度。桌面采用 48 像素高，手机采用 64 像素高。图标、主题、地址栏、标签搜索与本地网页功能由 Androiddesktop 提供，不将整个浏览器宣称为 Chromium 的逐像素复制。

## 全屏

全屏前台撤去桌面外边距、窗口标题占位、圆角裁切、顶栏、底栏和 Dock，并允许从屏幕边缘临时唤出系统栏。桌面全屏时把指针移到顶边 8 dp 内，或在顶边轻触可唤出窗控。窗控出现后可正常移向还原按钮。还原时恢复原窗口模式和桌面栏设置。手机模式继续用系统返回操作。

## 移动桌面

应用和文件图标按实际字体行高、可用格高和图文间距分配空间。能排下两行时保留两行，小格子改为横排。超长名称在有限格宽下仍可省略，读屏可获取完整名称。

回收站从 [0.9.4](desktop-and-files-094.md) 起可以按格移动，点击打开文件管理器的回收站目录。以下为 0.9.1 的历史行为。

回收站复用相同的图文布局。它固定使用从右下角开始寻找的空格，单击或长按可打开。其他条目移动、批量移动或新建时会避开该格。旧版保存的任意拖动坐标不再参与布局。回收数据与文件还原逻辑不变。

## 真机验收

在 Android 12 上安装独立测试包 io.github.androiddesktop.builtinui，不替换正式应用。图片是本地测试数据和实际控件绘制的原尺寸 PNG。

| 项目 | 结果 |
| --- | --- |
| [桌面首页](../../test/longterm/ui091-browser-desktop-home.png)与[手机首页](../../test/longterm/ui091-browser-phone-home.png) | 新标签页分别读取 48 和 64 像素的高度。收藏、历史、下载、页内查找使用原生数据和当前网页。 |
| [桌面标签页](../../test/longterm/ui091-browser-desktop-tabs.png)与[手机标签页](../../test/longterm/ui091-browser-phone-tabs.png) | 两个页面筛出一个匹配项。切换形态后保持同一个网页实例，脚本标记和输入草稿仍在。 |
| [桌面全屏](../../test/longterm/ui091-files-ui-desktop-full.png)与[手机全屏](../../test/longterm/ui091-files-ui-phone-window.png) | 使用同一个文件窗口验证内容起点、宽高均与根视图一致。桌面横屏为 2676 × 1236，手机竖屏为 1236 × 2676，四角均不透明。鼠标进入 24 dp 处不弹窗控，移到 4 dp 处显示，在 24 dp 处能继续操作，离开至 90 dp 处隐藏。退出全屏后恢复窗控占位。 |
| 图标与回收站 | 在 390 × 468、760 × 320、800 × 500 dp 的网格中对照图标、格高和标签实际底边。竖向手机网格中“文件管理器”和“回收站”完整显示，拖动回收站后横纵位置不变。 |
