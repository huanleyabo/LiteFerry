<p align="center">
  <img src="docs/icon.png" width="96" height="96" alt="轻渡 LiteFerry Icon" />
</p>

<h1 align="center">轻渡 (LiteFerry)</h1>

<p align="center">
  <strong>仅 104 KB · 零第三方依赖 · 局域网与手机热点免流量文件快传</strong><br/>
  一台 Android 手机装上，电脑 / 平板 / iPhone / 安卓打开浏览器扫码即下，无需安装任何客户端。
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Version-v2.6.5-111113?style=flat-square" alt="Version" />
  <img src="https://img.shields.io/badge/APK_Size-104_KB-2563EB?style=flat-square" alt="APK Size" />
  <img src="https://img.shields.io/badge/Android-7.0%2B_(API_24--34)-16A34A?style=flat-square" alt="Android" />
  <img src="https://img.shields.io/badge/Dependencies-0-52525B?style=flat-square" alt="Zero Dependencies" />
  <img src="https://img.shields.io/badge/License-Apache_2.0-71717A?style=flat-square" alt="Apache License 2.0" />
</p>

---

## 这是什么？

**轻渡（LiteFerry）** 是一个用纯 Android SDK（Java 8）+ 原生 HTML/CSS/JS 从零编写的轻量级局域网文件共享工具。它直接在手机本机启动一个多线程 HTTP/1.1 服务，**不经过任何云端服务器，也完全不消耗手机流量**。

### 三步上手
1. **选文件并开服**：在手机上添加要分享的文件或文件夹，点击「启动服务」。
2. **扫码或输地址**：另一台设备（Windows / macOS / iOS / Android）连接同一 Wi-Fi 或你的手机热点，扫码或在浏览器输入局域网地址。
3. **满速直连下载**：原画质不压缩，支持浏览器直接预览图片/视频/音频/文本，也支持按需开启网页端反向上传。

---

## 核心特性

- **零流量离线可用**：支持 Wi-Fi 与手机个人热点双网卡自动识别，关掉移动数据只开热点同样可用。
- **极致轻量（104 KB）**：无任何第三方 SDK 或广告框架，自带纯 Java 二维码生成与多线程 HTTP/1.1 引擎（支持 `Keep-Alive`、`Range` 断点续传与 `Gzip` 压缩）。
- **端内完整文件管理器**：支持多级目录浏览、递归搜索、排序切换、长按多选批量操作、跨目录复制/剪切/粘贴剪贴板、原生 ZIP 压缩与防 Zip-Slip 安全解压、内置图片与文本预览及属性统计。
- **可编辑目录的文件模版**：把常用资料包存为模版（支持在模版内自由新建子文件夹、增删改文件），通过文件栏下方的紧凑胶囊条**一键部署**（可选覆盖或追加并自动拉起服务）。
- **多条共享便签实时同步**：手机与网页端均可新建、编辑、删除多条文本便签，1.5 秒准实时双向同步，告别给自己发微信文件传输助手。
- **克制 UI 与安全默认**：浅色极简编辑风 + 20dp 现代圆角弹窗，网页端支持浅/深色切换；端口修改、网页端删除与站点设置默认仅宿主 App 可控。

---

## 目录结构

```text
LiteFerry/
├── AndroidManifest.xml                  # 应用清单（minSdk 24, targetSdk 34）
├── assets/
│   └── index.html                       # 局域网网页端单页应用
├── res/
│   ├── layout/activity_main.xml         # 宿主 App 主界面布局
│   ├── drawable/*.xml                   # 15 个圆角/波纹/现代弹窗样式
│   ├── drawable-xxhdpi/ic_launcher.png  # 纯白底极简单线条图标
│   └── values/{strings,styles}.xml      # 应用名与浅色状态栏主题
├── src/com/lanshare/app/
│   ├── MainActivity.java                # 主界面、完整文件管理器、文件模版、现代弹窗与便签
│   ├── LanShareService.java             # 前台保活服务、WakeLock/WifiLock 与通知栏控制
│   ├── LanHttpServer.java               # 内置多线程 HTTP/1.1 服务端与 REST API
│   ├── ConfigStore.java                 # 配置、便签、文件模版与 Copy/Move/Zip/Unzip 引擎
│   ├── NetworkUtils.java                # Wi-Fi 与手机热点多网卡 IPv4 自动枚举
│   └── QrCodeGenerator.java             # 纯 Java 零依赖二维码生成器
├── .github/workflows/build-apk.yml      # GitHub Actions 自动编译工作流
├── docs/icon.png                        # 512×512 图标素材
├── build.sh                             # 本地命令行一键编译脚本
├── CHANGELOG.md                         # 版本演进记录
└── LICENSE                              # Apache-2.0 开源协议
```

---

## 本地编译指南

环境要求：**JDK 17+** 与 **Android SDK**（包含 `platforms/android-34/android.jar` 以及 `build-tools` 中的 `aapt2`、`d8`、`zipalign`、`apksigner`）。

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
chmod +x build.sh
./build.sh
```

> **签名提示**：首次执行 `./build.sh` 会在本地自动生成 `release.jks`（已被 `.gitignore` 忽略，不会误提交到仓库）。后续版本升级请保留同一份 `release.jks`，即可在手机上直接覆盖安装无需卸载。

## License

[Apache License 2.0](LICENSE)
