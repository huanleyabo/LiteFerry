# 轻渡（LiteFerry）v7.1 插件制作完整指南

轻渡 v7.1 采用参考 **DSH（deepseek-harness）** 的「**插件即本体**」架构：三大内置引擎（极速快传、掌上 NAS、外网穿透）与外部 `.lfp` 插件共享统一的元数据、首页卡片定制、声明式配置表单、实时事件瀑布流与局域网 HTTP 路由体系。

用纯 **HTML + CSS + JavaScript**（零构建工具、零编译环境），3 分钟即可做出一个同时运行在**手机端**与**局域网浏览器端**的跨设备插件。

---

## 1. 快速上手：3 分钟做第一个插件

### 目录结构
新建一个文件夹 `hello_plugin/`，放 2 个文件（如需局域网电脑端访问，再加一个 `web/` 目录）：

```text
hello_plugin/
├── plugin.json        # 必需：插件清单、卡片样式、声明式配置、槽位与路由
├── index.html         # 必需：手机端 WebView 入口页面
└── web/               # 可选：局域网 /p/<id>/ 静态挂载目录
    └── index.html     # 同一 Wi-Fi 下电脑/手机浏览器直接打开的 Web 面板
```

### 最小 `plugin.json`
```json
{
  "id": "com.example.hello",
  "name": "我的第一个插件",
  "version": "1.0.0",
  "author": "你的名字",
  "summary": "读取本机局域网 IP 并一键生成扫码卡片",
  "entry": "index.html",
  "tags": ["入门示例", "局域网"],
  "card": {
    "span": "2x1",
    "surfaceStyle": "accent_tint",
    "accentColor": "#2563EB",
    "cornerRadiusDp": 22,
    "badge": "自定义插件",
    "visible": true
  }
}
```

### 最小 `index.html`
```html
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no"/>
<style>
  body { margin: 0; padding: 16px; background: var(--lf-bg); color: var(--lf-text); font-family: sans-serif; }
  .card { background: var(--lf-card); border: 1px solid var(--lf-border); border-radius: var(--lf-radius); padding: 16px; }
  button { margin-top: 12px; padding: 10px 16px; border: none; border-radius: 12px; background: var(--lf-accent); color: #fff; font-weight: 700; }
</style>
</head>
<body>
  <div class="card">
    <h3 style="margin:0 0 8px">你好，轻渡插件！</h3>
    <div id="info">正在读取网络状态...</div>
    <button onclick="shareQr()">弹出局域网二维码</button>
  </div>
<script>
  function init(LF) {
    var net = LF.network.getInfo();
    var st = LF.engine.getStatus();
    document.getElementById('info').textContent =
      '本机 IP：' + net.localIp + ' · 快传状态：' + (st.fastTransfer.running ? '运行中' : '未启动');
  }
  function shareQr() {
    var net = window.LiteFerry.network.getInfo();
    window.LiteFerry.ui.showQrCard('HELLO', '局域网地址', 'http://' + net.localIp + ':8080', '扫码体验轻渡插件', '#2563EB');
  }
  // v7.1 已在 <head> 同步注入 window.LiteFerry，同时兼容回调写法
  if (window.LiteFerry) init(window.LiteFerry);
  else window.onLiteFerryReady = init;
</script>
</body>
</html>
```

### 打包与导入
将 `hello_plugin/` 内的文件打成标准 ZIP 压缩包，把后缀 `.zip` 改为 **`.lfp`**（注意 `plugin.json` 要在压缩包根目录，或仅嵌套一层文件夹，解压体积上限 32 MB）。  
在手机端打开 **轻渡 → 插件中心 → 导入 `.lfp` 插件** 即可立即生效。

---

## 2. `plugin.json` 完整清单规范（v7.1）

```json
{
  "id": "com.example.lan_console",
  "name": "局域网控制台",
  "version": "1.0.0",
  "author": "开发者",
  "summary": "插件功能简介",
  "entry": "index.html",
  "tags": ["标签1", "标签2"],
  "card": {
    "span": "2x2",
    "surfaceStyle": "accent_tint",
    "accentColor": "#2563EB",
    "cornerRadiusDp": 22,
    "badge": "扩展插件",
    "visible": true
  },
  "inject": ["engine", "events", "http", "config", "services", "network", "files", "notes", "storage", "ui"],
  "hooks": ["transfer.uploaded", "transfer.downloaded", "engine.state_changed", "note.updated", "config.changed"],
  "httpRoutes": {
    "enabled": true,
    "staticDir": "web",
    "defaultPage": "index.html",
    "allowLanKv": true,
    "exposeEvents": true
  },
  "slots": [
    {
      "slot": "launcher.quick_bar",
      "label": "设备雷达",
      "badge": "SCAN",
      "action": "tab:radar"
    }
  ],
  "configSchema": [
    {
      "key": "defaultScanPort",
      "type": "number",
      "label": "默认扫描端口",
      "description": "雷达页面默认扫描的端口",
      "default": 8080
    },
    {
      "key": "eventFilter",
      "type": "select",
      "label": "默认事件过滤",
      "default": "*",
      "options": ["*", "transfer.*", "engine.*", "note.*"]
    },
    {
      "key": "autoListen",
      "type": "boolean",
      "label": "实时监听事件流",
      "default": true
    },
    {
      "key": "lanTitle",
      "type": "string",
      "label": "局域网面板标题",
      "default": "轻渡控制台"
    }
  ]
}
```

### 关键配置项说明
- **`id`**：插件唯一标识，**不能**以保留前缀 `core.` 开头，建议用反向域名（如 `com.yourname.tool`）。
- **`card.span`**：`"1x1"`（双列方卡）、`"2x1"`（通栏紧凑卡）、`"2x2"`（通栏大卡，自带原生 CTA 胶囊和 3D 液态玻璃倾斜动效）。
- **`card.surfaceStyle`**：`"dark_hero"`（深色 Hero）、`"matte_solid"`（跟随主题实色卡）、`"liquid_glass"`（液态玻璃）、`"accent_tint"`（强调色淡彩）。
- **`configSchema`**：支持 `string`、`number`、`boolean`（自动渲染原生 `GlassSwitch`）、`select`（自动渲染胶囊单选）。用户在「插件中心 → 配置」保存后，宿主会自动持久化并广播 `config.changed` 事件。
- **`slots`**：目前支持 `"launcher.quick_bar"`，在首页扩展区顶部生成横向快捷胶囊；点击后宿主将 `action` 透传给插件，插件通过 `LiteFerry.ui.getLaunchParams().slotAction` 读取并跳转对应标签页。
- **`httpRoutes`**：设为 `enabled: true` 后，只要极速快传运行中，插件自动挂载至 `http://<LAN_IP>:<PORT>/p/<pluginId>/`。

---

## 3. 主题 CSS 变量（自动同步轻渡深浅主题）

宿主在 `<head>` 同步注入以下 CSS 变量与 `data-theme="light|dark"` 属性，直接使用即可无缝融入轻渡视觉：

| CSS 变量 | 含义 |
| :--- | :--- |
| `--lf-bg` | 页面主背景色 |
| `--lf-card` | 卡片底色 |
| `--lf-border` | 卡片边框色 |
| `--lf-text` | 主文字色 |
| `--lf-sub` | 次要说明文字色 |
| `--lf-accent` | 全局主题强调色 |
| `--lf-pill` | 胶囊 / 次级按钮底色 |
| `--lf-radius` | 全局卡片圆角（如 `22px`） |

---

## 4. `window.LiteFerry` SDK v7.1 全量接口（10 大类 · 44+ API）

### 4.1 `LiteFerry.engine` — 三大传输引擎控制
- `getStatus()` → 返回嵌套状态对象：
  - `fastTransfer`: `{ running, port, onlineUsers, url }`
  - `pocketNas`: `{ running, http, httpPort, ftp, ftpPort, ftps, ftpsPort, sftp, sftpPort, smb, smbPort, readOnly, uploadBytes, downloadBytes, url }`
  - `natTunnel`: `{ running, mode, summary, tcpServerIp, liveUrls }`
- `startFastTransfer()` / `stopFastTransfer()`
- `startPocketNas()` / `stopPocketNas()`
- `openTunnel(port)`：打开外网穿透页并自动预填本地目标端口
- `openBuiltIn(pluginId)`：跳转内置核心页（`core.fast_transfer` / `core.pocket_nas` / `core.nat_tunnel`）

### 4.2 `LiteFerry.events` — 全链路实时事件瀑布流
- `on(pattern, handler)` → 订阅实时事件，返回 `dispose()` 退订函数（页面关闭时宿主自动回收）。支持 `"*"`、前缀通配符（如 `"transfer.*"` / `"engine.*"`）或精确事件名。
- `history(limit)` → 获取最近事件历史（Ring Buffer 最多保留 120 条）。
- `emit(name, payload)` → 广播自定义跨插件事件。
- **内置标准事件**：
  - `transfer.uploaded` / `transfer.downloaded` / `transfer.deleted` / `transfer.renamed`
  - `engine.state_changed`（覆盖快传、掌上 NAS 与外网穿透三引擎）
  - `client.online_changed`
  - `note.updated`
  - `config.changed` / `plugin.installed` / `plugin.uninstalled` / `plugin.kv_updated`

### 4.3 `LiteFerry.http` — 局域网 HTTP 路由挂载信息
- `getMountInfo()` → `{ declared, serverRunning, mounted, port, path, baseUrl, metaUrl, eventsUrl, kvUrl, urls }`

### 4.4 `LiteFerry.config` — 声明式配置读写
- `getAll()`：返回合并 `configSchema` 默认值与用户保存值的配置对象
- `get(key, defaultValue)`
- `set(key, value)`：写入配置并触发 `config.changed`
- `reset()`：重置为 `configSchema` 默认值

### 4.5 `LiteFerry.services` — 服务注册表
- `getRegistry()` → `{ sdkVersion, services: { engine, network, files, notes, storage, config, events, http, ui }, eventListeners, externalPlugins }`
- `getInjected()` → 返回当前插件声明的 `inject` 数组

### 4.6 `LiteFerry.network` — 局域网探测与无跨域 HTTP（异步 Promise）
- `getInfo()` → `{ localIp, interfaces: [{ name, ip }], vpnActive }`
- `checkPort(host, port, timeoutMs)` → `Promise<{ open, host, port, latencyMs }>`
- `scanSubnetPorts(port, timeoutMs)` → `Promise<{ ok, subnet, port, hosts: [{ host, port, latencyMs }] }>`
- `httpFetch(url, { method, headers, body })` → `Promise<{ ok, status, body, error }>`（原生代理，无浏览器 CORS 限制）

### 4.7 `LiteFerry.files` — 共享目录文件管理
- `getSharedInfo()` → 共享根目录路径与空间信息
- `listShared(subPath)` → `{ ok, items: [{ name, path, isDir, size, lastModified, downloadUrl }] }`
- `mkdir(relPath)` → `{ ok, path }`（v7.1 新增）
- `rename(relPath, newName)` → `{ ok, name }`（v7.1 新增）
- `readSharedText(relPath)` → `{ ok, content }`（支持 512 KB 以内文本）
- `writeSharedText(relPath, content)` → `{ ok }`
- `deleteShared(relPath)` → `{ ok }`

### 4.8 `LiteFerry.notes` — 共享便签（与局域网网页端双向同步）
- `list()` → `{ ok, version, items: [{ id, title, content, ownerLabel, updatedAt }] }`
- `upsert(id, title, content)`（新建传 `""`）
- `remove(id)`

### 4.9 `LiteFerry.storage` — 插件独立 KV 持久化
- `get(key, defaultValue)` / `set(key, value)` / `remove(key)` / `getAll()` / `clear()`

### 4.10 `LiteFerry.ui` — 原生交互、二维码与槽位参数
- `getTheme()` / `getHostInfo()` / `getPluginMeta()`
- `getLaunchParams()` → `{ slotAction }`
- `showQrCard(badge, title, url, hint, accentHex)`：弹出轻渡原生高清二维码分享卡片（支持一键保存/分享图片）
- `copyText(label, text)` / `readClipboard()`
- `toast(message)` / `haptic()` / `openExternalUrl(url)` / `close()`

---

## 5. 局域网 HTTP 路由端点（`/p/<pluginId>/*`）

当极速快传运行且插件声明 `httpRoutes.enabled: true` 时，局域网内任何设备都可直接访问：

| 路由 | 方法 | 说明 |
| :--- | :--- | :--- |
| `/api/plugins` | `GET` | 列出所有已挂载局域网路由的外部插件 |
| `/p/<id>/` | `GET` | 提供 `staticDir` 下的静态网页与资源（含路径越权拦截，单文件 ≤ 8 MB） |
| `/p/<id>/api/meta` | `GET` | 返回插件信息、宿主版本、在线设备数与当前配置 `config` |
| `/p/<id>/api/files` | `GET` | 返回共享根目录文件列表与 `/download/<rel>` 下载链接（v7.1 新增） |
| `/p/<id>/api/notes` | `GET` / `POST` | 读取或向手机写入共享便签（v7.1 新增） |
| `/p/<id>/api/events` | `GET` | 当 `exposeEvents: true` 时返回最近 50 条事件流 |
| `/p/<id>/api/kv` | `GET` / `POST` | 当 `allowLanKv: true` 时支持跨设备读写插件 KV 存储 |

---

## 6. 开发与调试建议

1. **避免使用 `window.prompt` / `window.confirm`**：建议用页内 HTML 模态框替代，交互体验更贴近原生且不依赖系统弹窗实现。
2. **错误排查**：宿主已内置 `WebChromeClient.onConsoleMessage` 错误捕获，脚本运行出错时会直接弹出 Toast 提示具体报错信息。
3. **参考完整范例**：GitHub 仓库中的 `examples/lan_toolbox/` 目录包含官方旗舰插件 **局域网控制台 v4.0.1** 的完整源码，可直接复制改造成自己的插件。
