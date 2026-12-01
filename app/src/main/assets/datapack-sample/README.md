# 数据包示例（datapack-sample）

这是 Androiddesktop 数据包的最小示例，只演示目录结构和可选配置，不包含任何二进制图片。
用户可把本目录内容替换为自己的资源后，按版本打成 zip 包，通过数据包更新流程安装。

## 目录结构

```
<version>/
├── pack.json                 # 版本清单（可选，也可使用 manifest.json）
├── config/
│   └── app.json              # 全局配置，可声明强调色等
├── wallpaper/
│   ├── default.png           # 壁纸覆盖（优先）
│   ├── default.jpg           # 壁纸覆盖（备选，png 不存在时使用）
│   └── default.webp          # 壁纸覆盖（备选）
└── icons/
    └── <package>.png         # 可选：按应用包名覆盖桌面图标
```

## 壁纸覆盖

把图片放到 `wallpaper/default.png`（或 `default.jpg` / `default.webp`），
桌面处于「内置壁纸」时会优先显示该图；没有该文件时继续使用 APK 内置壁纸，
行为与未安装数据包时完全一致。

## 配置示例

`config/app.json`：

```json
{"version":"1.0.0","accentColor":"#7C5CFF"}
```

`accentColor` 支持 `#RRGGBB` 或 `#AARRGGBB`，也可写成
`"theme": {"accent": "#7C5CFF"}`。生效后桌面 Material 强调色（Primary 等角色）
会按该颜色重新派生；未声明或格式错误时保持系统动态色。

## 图标覆盖（可选，预留）

`icons/<package>.png` 按应用包名提供桌面图标覆盖，例如
`icons/com.android.settings.png`。当前版本该目录仅预留，尚未接入图标渲染，
放下文件不会被消费；没有对应文件时使用内置图标。

## 说明

- 本示例目录仅作结构参考，不含真实大图。
- 数据包安装后位于应用私有目录 `filesDir/datapacks/versions/<version>/`，
  由 `active.json` 指向当前生效版本。
