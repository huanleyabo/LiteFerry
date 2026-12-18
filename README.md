<p align="center">
  <img src="docs/icon.png" width="96" height="96" alt="轻渡 LiteFerry Icon" />
</p>

<h1 align="center">轻渡 (LiteFerry)</h1>

<p align="center">
  <strong>安卓手机上的局域网快传 + 掌上 NAS + 外网穿透</strong><br/>
  一台 Android 手机装上，电脑 / 平板 / iPhone / 安卓打开浏览器扫码即用，对方无需安装任何客户端。
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Version-v5.0.0-111113?style=flat-square" alt="Version" />
  <img src="https://img.shields.io/badge/Platform-Android_ARM64_+_ARMv7-16A34A?style=flat-square" alt="Platform" />
  <img src="https://img.shields.io/badge/minSdk-21_(32bit)_/_26_(64bit)-2563EB?style=flat-square" alt="minSdk" />
  <img src="https://img.shields.io/badge/License-Apache_2.0-71717A?style=flat-square" alt="Apache License 2.0" />
</p>

> [!NOTE]
> **v5.0.0 本次只更新了 Android 端，Windows 客户端未同步更新。**
> Windows 端源码与用法仍然保留在仓库 `windows/` 目录，可继续使用 v3.0.4 的构建方式编译。
> 电脑端无需安装客户端也能用：在同一 Wi-Fi 或手机热点下用浏览器扫码或输入地址即可访问。
> QQ交流群：1138027065

### 双端状态

| 平台 | 当前状态 | 获取方式 |
|---|---|---|
| Android 64 位 | **v5.0.0**，arm64-v8a，Android 8.0+ | [Releases v5.0.0](https://github.com/huanleyabo/LiteFerry/releases/tag/v5.0.0) 的 `LiteFerry_v5.0.0.apk` |
| Android 32 位 | **v5.0.0 Legacy**，armeabi-v7a，Android 5.0+ | [Releases v5.0.0](https://github.com/huanleyabo/LiteFerry/releases/tag/v5.0.0) 的 `LiteFerry_v5.0.0_Legacy_32bit.apk` |
| Windows x64 | 保留 v3.0.4 版本，本版未更新 | [Releases v3.0.4](https://github.com/huanleyabo/LiteFerry/releases/tag/v3.0.4) 的 `LiteFerry_v3.0.4_Windows_x64.exe`，或仓库 `windows/` 目录自行编译 |

> 说明：v3.0.4 与 v5.0.0 的发行 APK 使用**同一把正式签名密钥**，可以直接覆盖升级。

---

## 这是什么？

**轻渡（LiteFerry）** 是一个用纯 Android SDK（Java）+ 原生 HTML/CSS/JS 编写的 Android 应用，把手机变成一个局域网服务中心。它直接在手机本机启动 HTTP / SFTP / SMB / FTP 服务，**不经过任何云端中转**。

从 v5.0.0 起，应用分为三条主线：

### 1. 极速快传（局域网）
在手机上添加要分享的文件或文件夹，点击「启动服务」，另一台设备连接同一 Wi-Fi 或手机热点后扫码访问即可。原画质不压缩，支持浏览器直接预览图片 / 视频 / 音频 / 文本，也支持按需开启网页端反向上传。

### 2. 掌上 NAS（多协议）
把手机挂成一台小型 NAS，同时对外提供多种访问方式：

| 协议 | 实现 | 典型客户端 |
|---|---|---|
| HTTP | `NasHttpServer` | 任意浏览器 |
| SFTP | `SftpNasServer`（Apache MINA SSHD） | WinSCP、Cyberduck、文件管理器 |
| SMB2 | `Smb2NasServer` | Windows 资源管理器、macOS Finder |
| FTP | `FtpNasServer` | 各类 FTP 客户端 |
| WebDAV | `WebDavToFtpGateway`（网关桥接） | 系统「连接服务器」 |

支持开机自启（`BootReceiver`）、挂载管理（`NasMountManager`）与统一特性开关（`NasFeatureEngine`）。

### 3. 外网穿透
内置两条隧道通道，可把局域网服务暴露到公网：

- **Cloudflare Tunnel**：基于内置 `libcloudflared.so`，配合 `CloudflareApiClient` 做 API 侧配置
- **bore**：基于内置 `libbore.so`，轻量 TCP 隧道

两者都以后台前台服务（`CloudflaredService`）方式运行，熄屏不断流。

---

## 核心特性

- **零云端中转**：局域网内 100% 本机直连，不消耗手机流量；关掉移动数据只开热点同样可用。
- **三端 UI 重构**：启动分流页（`LauncherActivity`）、快传主界面、NAS 界面各自独立，含液态玻璃质感控件（`LiquidGlass*` 系列）与预测式返回（`PredictiveBackHelper`）。
- **端内完整文件管理器**：多级目录浏览、递归搜索、名称/时间/大小排序、长按多选批量操作、跨目录复制/剪切/粘贴、ZIP 压缩与防 Zip-Slip 解压、图片与文本预览。
- **可编辑目录的文件模版**：常用资料包存为模版，支持在模版内新建子文件夹与增删改，一键部署并自动拉起服务。
- **多条共享便签**：手机与网页端双向准实时同步。
- **等价保活**：前台服务 + WakeLock/WifiLock，可选 Shizuku / Dhizuku 提权通道，写入 Doze 白名单。

---

## 目录结构

```text
LiteFerry/
├── AndroidManifest.xml                  # 64 位清单（minSdk 26, targetSdk 34, versionCode 170）
├── AndroidManifest_32bit.xml            # 32 位清单（minSdk 21，Legacy 版）
├── assets/index.html                    # 局域网网页端单页应用
├── lib/
│   ├── arm64-v8a/                       # 64 位隧道二进制
│   │   ├── libbore.so                   # bore（1.9 MB）
│   │   └── libcloudflared.so            # cloudflared（25 MB）
│   └── armeabi-v7a/                     # 32 位隧道二进制
│       ├── libbore.so（1.8 MB）
│       └── libcloudflared.so（25 MB）
├── libs/                                # Apache MINA SSHD 及 SLF4J 依赖
│   ├── sshd-core.jar / sshd-common.jar / sshd-sftp.jar / sshd-mina.jar
│   ├── mina-core.jar
│   └── slf4j-api.jar / slf4j-nop.jar
├── res/
│   ├── layout/                          # activity_launcher / activity_main / activity_nas / activity_tunnel
│   ├── drawable/                        # 22 个圆角、波纹、液态玻璃样式
│   ├── raw/                             # webui.html、cacert.pem、nas_tls.p12（NAS 自签 TLS）
│   └── values/{strings,styles,ids}.xml
├── src/com/liteferry/app/
│   ├── LauncherActivity.java            # 启动分流页：极速快传 / 掌上 NAS
│   ├── MainActivity.java                # 快传主界面与文件管理器
│   ├── NasActivity.java                 # NAS 主界面
│   ├── TunnelActivity.java              # 外网穿透配置界面
│   ├── LanHttpServer.java               # 多线程 HTTP/1.1 服务端与 REST API
│   ├── LanShareService.java             # 快传前台保活服务
│   ├── nas/                             # NasService、NasHttpServer、Sftp/Smb2/Ftp 服务端
│   ├── tunnel/                          # CloudflaredService、CloudflareApiClient、WebDav 网关
│   ├── ConfigStore.java                 # 配置、便签、文件模版与 Copy/Move/Zip/Unzip 引擎
│   ├── NetworkUtils.java                # Wi-Fi 与热点多网卡 IPv4 枚举
│   └── QrCodeGenerator.java             # 纯 Java 零依赖二维码生成器
├── windows/                             # Windows 客户端（v3.0.4 版本，本次未更新）
│   ├── main.go / server.go / store.go   # 主程序、HTTP 服务、配置存储
│   ├── ui_*.go / gfx_windows.go         # 原生 Win32 + GDI+ 界面
│   ├── build_windows.sh                 # 交叉编译脚本（mingw）
│   └── assets/index.html                # 内嵌网页端
├── build_apk.sh                         # 双 ABI 构建脚本（./build_apk.sh 64 | 32）
├── .github/workflows/build-apk.yml      # GitHub Actions 自动编译
├── CHANGELOG.md
└── LICENSE                              # Apache License 2.0
```

---

## 编译

### Android 端

环境要求：**JDK 17+** 与 **Android SDK**（`platforms/android-34/android.jar`，以及 `build-tools` 中的 `aapt2`、`d8`、`zipalign`、`apksigner`）。

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
chmod +x build_apk.sh

./build_apk.sh 64   # 64 位 arm64-v8a，Android 8.0+，v2/v3 签名
./build_apk.sh 32   # 32 位 armeabi-v7a Legacy，Android 5.0+，v1+v2+v3 签名
```

> **签名提示**：脚本通过 `KEYSTORE_PATH` / `KEYSTORE_ALIAS` / `KEYSTORE_PASS` 读取签名密钥库（默认 `lanshare_persistent.jks`，已被 `.gitignore` 忽略）。**务必保留同一份密钥库**，否则后续版本无法覆盖升级。
>
> 构建依赖 `aapt2`、`javac`、`d8`、`zipalign`、`apksigner` 以及 `7z`（用于压缩 APK）。

### Windows 端

`windows/` 目录保持 v3.0.4 的构建方式，需要 Go 1.21+ 与 mingw-w64（提供 `windres` 用于打包图标资源）：

```bash
cd windows
bash build_windows.sh
```

产物为 `LiteFerry_Windows_x64.exe`，纯 Win32 + GDI+ 原生程序，无 Electron、无 WebView 依赖。

---

## 相比 v3.0.4

- **新增**：掌上 NAS（HTTP / SFTP / SMB2 / FTP / WebDAV）
- **新增**：外网穿透（Cloudflare Tunnel / bore）
- **新增**：启动分流页与液态玻璃 UI、预测式返回
- **变更**：64 位 minSdk 由 23 提升至 26；新增 32 位 Legacy 版，minSdk 21（Android 5.0+）
- **变更**：引入 Apache MINA SSHD 与 SLF4J（仅 SFTP 服务端使用），不再是「零第三方依赖」
- **未变**：Windows 客户端本次未更新，源码与构建方式保持 v3.0.4 原样

---

## License

[Apache License 2.0](LICENSE)

本项目使用 Apache License 2.0 开源。第三方组件遵循各自协议：

| 组件 | 版本 | 协议 |
|---|---|---|
| Apache MINA SSHD (sshd-core / common / sftp / mina) | 2.12.1 | Apache-2.0 |
| Apache MINA Core | 2.2.3 | Apache-2.0 |
| SLF4J (api / nop) | 1.7.36 | MIT |
| cloudflared | 内置二进制 | Apache-2.0 |
| bore | 内置二进制 | MIT |
