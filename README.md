<p align="center">
  <img src="docs/icon.png" width="96" height="96" alt="轻渡 LiteFerry Icon" />
</p>

<h1 align="center">轻渡 (LiteFerry) v9.3.5</h1>

<p align="center">
  <strong>插件即本体 · 极速快传 × 掌上 NAS × 外网穿透 · 纯 Java 零框架 Android 传输与插件宿主</strong><br/>
  一台 Android 手机即可化身为局域网快传站、多协议私人 NAS、外网穿透节点与安全可控的 `.lfp` 插件平台。
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Version-v9.3.5-111113?style=flat-square" alt="Version" />
  <img src="https://img.shields.io/badge/Android-5.0%2B_(arm32)_%7C_8.0%2B_(arm64)-16A34A?style=flat-square" alt="Android" />
  <img src="https://img.shields.io/badge/Plugin_SDK-v9.3_(apiLevel_4_%7C_134_APIs)-2563EB?style=flat-square" alt="Plugin SDK" />
  <img src="https://img.shields.io/badge/License-Apache--2.0-71717A?style=flat-square" alt="Apache License 2.0" />
</p>

---

## 核心能力全景（v9.3.5）

1. **极速快传（Fast Transfer）**：免装扫码直连、局域网/热点多线程 HTTP/1.1 原画质收发大文件、多条共享便签双向同步。
2. **掌上 NAS（Pocket NAS）**：整机存储挂载为局域网私人 NAS，内置 WebDAV / SMB2 / FTP / FTPS / SFTP 多协议服务。
3. **外网穿透（NAT Tunneling）**：无公网 IP 随时外网访问快传、NAS 与插件微应用，支持 Cloudflare Tunnel 与 bore TCP。
4. **「插件即本体」`.lfp` 平台（SDK v9.3 / `apiLevel: 4`）**：
   - **P0 安全体系**：`normal` / `elevated` / `dangerous` 三级权限分级、`manifest.json` 声明权限强校验、Shell/截屏/剪贴板原生交互式授权弹窗、局域网敏感接口与外网穿透全链路 Token 鉴权（`X-LiteFerry-Token` / `Bearer` / `?token=`）。
   - **P1 SDK 规范**：`LiteFerry.file === LiteFerry.files` 零分叉统一、统一 `{ ok, code, data, error }` Promise 返回与 8 类错误码、统一 `task.progress` 任务进度事件、`LiteFerry.compat` 版本与能力探测。
   - **P2 能力增强**：WebDAV 真实 `PROPFIND`/`GET`/`PUT` 远程存储、多目录递归文件监听、跨设备远端轻渡节点文件同步、插件间 IPC 服务调用（`LiteFerry.ipc`）、周期定时与低电量自动化触发器。
   - **杀手级硬件与文件引擎**：Shizuku/Root 无线反控与实时看屏、免 Root 一键提取 APK、手机真实相册免拷贝直出、Wake-on-LAN 远程开机、SQLite 文档数据库、文件哈希/查重/批量处理/内容搜索与断点续传队列。

---

## 目录结构

```text
LiteFerry/
├── AndroidManifest.xml             # 64 位清单（arm64-v8a, Android 8.0+）
├── AndroidManifest_32bit.xml       # 32 位清单（armeabi-v7a, Android 5.0+）
├── build_apk.sh                    # 无 Gradle 纯 Android SDK 一键构建脚本
├── proguard-rules.pro              # R8 规则（完整保留 @JavascriptInterface 注解）
├── src/com/liteferry/app/          # 核心引擎与插件宿主 Java 源码
├── assets/sample_plugins/          # 预置旗舰示例插件 lan_toolbox.lfp (v6.2.0)
├── examples/lan_toolbox/           # 旗舰示例插件完整未打包源码（可直接修改学习）
└── docs/PLUGIN_DEV_GUIDE.md        # 轻渡 v9.3.5 插件 SDK 架构与安全开发手册
```

---

## 一键编译

需准备 Android SDK（Build-Tools 34.0.0 & Platform android-34）与 JDK 17+：

```bash
# 编译 64 位 APK（推荐主流设备）
ANDROID_SDK_ROOT=/path/to/android-sdk ./build_apk.sh 64

# 编译 32 位兼容 APK（旧设备 Android 5.0+）
ANDROID_SDK_ROOT=/path/to/android-sdk ./build_apk.sh 32
```

完整插件开发接口、权限声明与安全鉴权说明请查阅 [`docs/PLUGIN_DEV_GUIDE.md`](docs/PLUGIN_DEV_GUIDE.md)。
