<p align="center">
  <img src="docs/icon.png" width="96" height="96" alt="轻渡 LiteFerry Icon" />
</p>

<h1 align="center">轻渡 (LiteFerry)</h1>

<p align="center">
  <strong>插件即本体 · 极速快传 × 掌上 NAS × 外网穿透 · 纯 Java 零框架 Android 传输中枢</strong><br/>
  一台 Android 手机即可化身为局域网快传站、多协议私人 NAS、无公网 IP 外网穿透节点与可扩展插件宿主。
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Version-v7.1.1-111113?style=flat-square" alt="Version" />
  <img src="https://img.shields.io/badge/Android-5.0%2B_(arm32)_%7C_8.0%2B_(arm64)-16A34A?style=flat-square" alt="Android" />
  <img src="https://img.shields.io/badge/Plugin_SDK-v7.1_(44%2B_APIs)-2563EB?style=flat-square" alt="Plugin SDK" />
  <img src="https://img.shields.io/badge/License-Apache--2.0-71717A?style=flat-square" alt="Apache License 2.0" />
</p>

> QQ交流群：1138027065

> [!WARNING]
> **预览版（Preview）**：v7.1.1 为插件系统预览版本，尚未发布正式签名 APK。
> 本仓库提供完整源码、双架构清单与构建脚本，可自行编译 32/64 位安装包。

---

## 核心架构：「插件即本体」（v7.1）

轻渡 v7.x 参考 **DSH（deepseek-harness）** 的微内核与扩展架构，将三大核心引擎与外部 `.lfp` 插件统一纳入同一套宿主体系：

1. **极速快传（Fast Transfer）**：免装扫码直连、零流量热点与局域网多线程 HTTP/1.1 满速收发原图大文件、多条共享便签双向同步。
2. **掌上 NAS（Pocket NAS）**：整机存储挂载为局域网私人 NAS，内置 WebDAV / SMB2 / FTP / FTPS / SFTP 多协议服务。
3. **外网穿透（NAT Tunneling）**：无公网 IP 随时外网访问快传与 NAS，支持 Cloudflare 固定域名 / TryCloudflare 与 bore TCP。
4. **开放插件生态（`.lfp`）**：
   - **10 大类 44+ 宿主 SDK 接口**：`engine` / `events` / `http` / `config` / `services` / `network` / `files` / `notes` / `storage` / `ui`。
   - **全链路事件瀑布流（`PluginEventBus`）**：实时推送三大引擎状态变更、文件上传/下载/删除/重命名、共享便签与配置变更事件。
   - **局域网 HTTP 路由挂载（`/p/<pluginId>/*`）**：开启极速快传后，插件自动挂载至局域网 Web 地址，内置 `/api/meta`、`/api/files`、`/api/notes`、`/api/events`、`/api/kv`。
   - **声明式配置表单（`configSchema`）与首页 UI 槽位（`slots`）**：无需手写设置页，插件中心自动生成轻渡风格底部抽屉表单；支持向首页注入快捷胶囊入口。

---

## 插件开发与官方范例

- 完整插件开发文档：[`docs/PLUGIN_DEV_GUIDE.md`](docs/PLUGIN_DEV_GUIDE.md)
- 官方旗舰插件源码（局域网控制台 v4.0.1）：[`examples/lan_toolbox/`](examples/lan_toolbox/)

---

## 本地构建（双架构 APK）

需要安装 JDK 8+、Android SDK（Build-Tools `34.0.0` + Platform `android-34`）以及 `7z`：

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export KEYSTORE_PATH=/path/to/your_release.jks
export KEYSTORE_ALIAS=your_alias
export KEYSTORE_PASS=your_password

# 构建 64 位版本（arm64-v8a，Android 8.0+）
./build_apk.sh 64

# 构建 32 位怀旧兼容版（armeabi-v7a，Android 5.0+，v1+v2+v3 签名）
./build_apk.sh 32
```

---

## 开源协议

本项目基于 [Apache License 2.0](LICENSE) 开源，第三方依赖声明见 [NOTICE](NOTICE)。
