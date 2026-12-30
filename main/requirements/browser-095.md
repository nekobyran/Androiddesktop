# 0.9.5 浏览器

桌面窗口始终保留标签栏，手机横屏仍用手机工具栏。两种形态共用页面实例、收藏、历史和下载记录。

## 桌面

- 标签栏高 40 CSS 像素，工具栏高 46 CSS 像素。标签显示网页提供的图标，当前页与工具栏连在一起。拖动可排序或移到其他窗口，滚轮可横向浏览溢出的标签，中键关闭，右键打开标签菜单。
- 右键菜单支持新建、重新加载、复制、移到新窗口和关闭。复制普通网页会在新标签里重新加载网址。移动到新窗口会带走原网页。
- 地址栏旁的常用操作采用 Material 图标，悬停显示名称。网页加载中可点停止。窗口变窄后，「发送到 hegimi」和「插件」移入菜单。
- 书签栏显示最近的收藏，中键点书签可在新标签打开。隐藏或显示书签栏的偏好会保存在本机。
- 地址建议从本地收藏和历史匹配，按网址去重。使用上下箭头选择，回车打开。没有选中建议时沿用原有网址解析和搜索引擎。
- 点击新标签页的引擎名称可以切换搜索引擎。首页列出常用站点和最多三个额外收藏。
- 标签搜索从标签栏左端展开，收藏夹、历史和下载在右侧面板间切换。点外部或按 Esc 收起。

| 快捷键 | 操作 |
| --- | --- |
| Ctrl+1 至 Ctrl+8、Ctrl+9 | 定位到指定标签或最后一个标签 |
| Ctrl+Tab、Ctrl+Shift+Tab | 下一个、上一个标签 |
| Ctrl+L、Ctrl+R、F5 | 定位地址栏、刷新当前网页 |
| Ctrl+Shift+A、Ctrl+Shift+B | 搜索标签、切换书签栏 |
| Ctrl+T、Ctrl+W、Ctrl+N | 新建标签、关闭标签、新建窗口 |
| Ctrl+D、Ctrl+H、Ctrl+J、Ctrl+F | 收藏、历史、下载、页内查找 |

## 手机

手机用 56 CSS 像素的单行导航栏和 48 CSS 像素的主要按钮。点数字按钮打开可搜索的标签列表。浏览数据和插件使用触摸面板。窄屏下，前进、主页和刷新等入口可从菜单访问。

## 真机验收

0.9.5 的构建号为 206。使用独立测试包 `io.github.androiddesktop.builtinui`，三项用例通过。

| 用例 | 结果 |
| --- | --- |
| [桌面操作与网页状态](../../app/src/androidTest/java/io/github/androiddesktop/BrowserCapabilitiesTest.kt) | 右键复制标签后可用中键关闭。书签栏能隐藏和恢复。收藏测试网页后，地址栏能匹配该条收藏，方向键可选中，Esc 可收起建议。打开历史、下载并切换手机和桌面形态后，网页实例和输入内容保持不变。 |
| [窄窗和短窗](../../app/src/androidTest/java/io/github/androiddesktop/BrowserTabTransferTest.kt) | 在 1200 × 700 和 1100 × 205 像素窗口中，地址输入框仍有可用宽度。在 360 × 640 像素窗口中，首页搜索框不超过窗口宽度，菜单保留前进和主页入口。 |
| 横屏桌面切换到竖屏手机 | Ctrl+1 和 Ctrl+9 分别选中首尾标签。右键菜单中的「移动到新窗口」可用，主菜单没有超出窗口下缘。旋转后仍有三个标签。按实际字体测量，手机地址栏能完整显示提示。打开收藏夹时，收藏成功提示已收起。 |

### 真机原图

- 桌面横屏 2676 × 1236　[首页](../../test/longterm/ui095-browser-wide-home.png) · [标签右键菜单](../../test/longterm/ui095-browser-wide-tab-menu.png) · [主菜单](../../test/longterm/ui095-browser-wide-menu.png) · [标签搜索](../../test/longterm/ui095-browser-wide-tabs.png)
- 手机竖屏 1236 × 2676　[首页](../../test/longterm/ui095-browser-portrait-home.png) · [标签列表](../../test/longterm/ui095-browser-portrait-tabs.png)

## 实现依据

沿用项目固定的 Chromium 版本，参考[桌面标签控件](https://github.com/chromium/chromium/blob/dd4aee947fb54d91b06a26940f547edabd1276ea/chrome/browser/ui/views/tabs/tab.cc)与[工具栏](https://github.com/chromium/chromium/blob/dd4aee947fb54d91b06a26940f547edabd1276ea/chrome/browser/ui/views/toolbar/toolbar_view.cc)的分区和交互。上游原件、版本与[许可](../../app/src/main/assets/licenses/chromium/LICENSE)保留，仍由原有构建任务提取新标签页尺寸、处理浏览记录样式并生成矢量图标。新增界面由项目的浏览器外壳实现，网页引擎继续使用 Android WebView。地址解析和记录检索沿用 Rust 核心。
