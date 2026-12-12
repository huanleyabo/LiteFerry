# 轻渡 LiteFerry v3.0.4

<p align="center">
  <img src="docs/icon.png" width="96" alt="LiteFerry Icon" />
</p>

<p align="center">
  <b>零依赖、超轻量的跨平台局域网 / 手机热点文件与便签互传工具</b><br/>
  纯本地直传 · 不限速 · 不压画质 · 无需网盘与账号 · 对方免装客户端
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Version-v3.0.4-2563EB?style=flat-square" />
  <img src="https://img.shields.io/badge/Android_APK-113.8_KB-16A34A?style=flat-square" />
  <img src="https://img.shields.io/badge/Windows_x64-5.3_MB_(Native_Win32)-0EA5E9?style=flat-square" />
  <img src="https://img.shields.io/badge/License-Apache_2.0-64748B?style=flat-square" />
</p>

---

## 下载安装

| 平台 | 文件 | 大小 |
|---|---|---|
| Android | [LiteFerry_v3.0.4_Android.apk](dist/LiteFerry_v3.0.4_Android.apk) | 114 KB |
| Windows x64 | [LiteFerry_v3.0.4_Windows_x64.exe](dist/LiteFerry_v3.0.4_Windows_x64.exe) | 5.3 MB |

也可在 [Releases](../../releases) 页面下载。Android 端为纯 SDK 原生实现，无需 Google 服务框架；Windows 端为纯 Win32 + GDI+ 原生程序，无需 .NET 或运行库。

---

## 核心特性

### 极速局域网直传（双端互通）
- **扫码免密直连**：同 Wi-Fi 或手机热点下，对方设备打开浏览器扫码即可访问 `LiteFerry Space` 网页端，无需安装任何 App。
- **不限速、不压画质**：1 MB Socket/TCP 缓冲区 + 512 KB 内存池复用 + HTTP Keep-Alive 复用，大视频与原图跑满局域网带宽。
- **实时共享便签**：文字、链接、代码片段在手机、电脑与网页端毫秒级同步。
- **隐私与安全**：100% 本地局域网传输，零云端服务器；默认关闭网页端删除权限（仅客户端可删），重启或升级不会自动清空共享文件。

### Windows 64 位纯原生客户端（5.3 MB）
- **100% 原生 Win32 + GDI+ 现代 UI**：零 Electron、零 WebView、零浏览器依赖；静态层缓存 + 按需帧动画，低配电脑空闲 **0% CPU** 占用。
- **原生文件管理器体验**：
  - 左键长按拖拽蓝框多选（自动边缘滚动）
  - `Shift + 左键` 区间连选、`Ctrl + 左键` 单项切换、点击空白取消选中
  - 原生右键上下文菜单（打开、在资源管理器定位 `explorer /select`、复制文件名、全选、刷新、删除）
  - 文件与便签滚动条均支持左键拖动
  - 完整快捷键：`Ctrl+A` 全选、`F5` 刷新、`Backspace` / 鼠标侧键返回上级、`Delete` 删除、`Esc` 取消选择，支持直接拖入文件/文件夹。

### Android 超轻量客户端（113.8 KB）
- **零第三方依赖**：纯 Android SDK 原生编写，安装包仅 **113.8 KB**。
- **三重特权保活**：内置零依赖 **Shizuku / Dhizuku / Root** 原生通道，自动写入 Doze 白名单并解除后台限制，熄屏传大文件不断流。
- **Android 12–14 稳定加固**：完整适配高版本前台服务生命周期，覆盖升级后启动不闪退。

---

## 项目目录结构

```text
LiteFerry/
├── android/                  # Android 客户端源码 (com.liteferry.app)
│   ├── AndroidManifest.xml
│   ├── assets/index.html     # 共享网页端界面（与 Windows 端一致）
│   ├── res/                  # 原生 XML 布局与矢量/形状资源
│   ├── src/com/liteferry/app/# 纯 Java 源码（无第三方 SDK 依赖）
│   └── build_android.sh      # 一键命令行编译脚本
├── windows/                  # Windows 64位原生客户端源码 (纯 Go + Win32/GDI+)
│   ├── *.go                  # 服务端、GDI+ 抗锯齿渲染与原生文件管理器
│   ├── assets/               # 内嵌网页端与预压缩资源
│   ├── LiteFerry.ico         # 应用图标
│   ├── LiteFerry.manifest    # DPI 感知与 Visual Styles 清单
│   └── build_windows.sh      # 一键交叉编译脚本
├── .github/workflows/
│   └── release.yml           # GitHub Actions 双端自动构建发布工作流
├── docs/icon.png
├── CHANGELOG.md
└── LICENSE
```

---

## 从源码构建

### Windows 64 位客户端
需安装 Go 1.21+（以及可选的 `x86_64-w64-mingw32-windres` 用于打包图标资源）：
```bash
cd windows
bash build_windows.sh
```

### Android 客户端
需配置 Android SDK（Build-Tools 34 + Platform 34）与 JDK 11+：
```bash
cd android
bash build_android.sh
```

---

## 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源，欢迎 Star、Fork 与提交 Issue / PR。
