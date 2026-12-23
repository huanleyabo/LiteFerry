# 轻渡（LiteFerry）v9.3.5 插件开发完整手册

**宿主版本**：`v9.3.5`（`versionCode: 233`）  
**SDK 版本**：`9.3.5`（`apiLevel: 4`，共 21 大命名空间、134 个原生桥接接口）  
**插件包格式**：`.lfp`（标准 ZIP 归档，根目录必须包含 `manifest.json` 与入口 HTML）

---

## 一、快速上手：插件包结构与 `manifest.json`

### 1. 标准目录结构
```text
my_plugin.lfp (ZIP)
├── manifest.json       # 插件元信息、权限声明、首页卡片与微应用路由配置
├── index.html          # 手机端插件 UI（注入 window.LiteFerry SDK）
└── web/                # 可选：局域网/外网穿透浏览器访问的静态 Web UI
    └── index.html
```

### 2. 完整 `manifest.json` 规范
```json
{
  "id": "com.example.my_plugin",
  "name": "我的轻渡插件",
  "version": "1.0.0",
  "minHostVersion": "9.3.5",
  "author": "你的名字",
  "summary": "一句话说明插件核心能力",
  "entry": "index.html",
  "tags": ["效率", "局域网"],
  "card": {
    "span": "2x1",
    "surfaceStyle": "dark_hero",
    "cornerRadiusDp": 22,
    "accentColor": "#2563EB",
    "badge": "自定义",
    "visible": true
  },
  "inject": [
    "engine", "network", "http", "files", "transfer", "sync",
    "storage", "security", "compat", "ipc", "events", "notes",
    "config", "db", "automation", "system", "ui"
  ],
  "hooks": [
    "transfer.uploaded", "file.changed", "task.progress", "sync.completed"
  ],
  "httpRoutes": {
    "enabled": true,
    "staticDir": "web",
    "defaultPage": "index.html",
    "allowLanKv": true,
    "exposeEvents": true
  },
  "slots": [
    {
      "id": "slot_quick",
      "area": "home_quick_bar",
      "label": "快捷入口",
      "action": "open_quick",
      "accentColor": "#2563EB"
    }
  ],
  "configSchema": [
    {
      "key": "keepScreenOn",
      "label": "保持屏幕常亮",
      "type": "boolean",
      "default": false
    }
  ]
}
```

### 3. 启动生命周期与主题变量
宿主会在文档加载时注入 `window.LiteFerry` 与实时深浅色 CSS 变量（`--lf-bg`、`--lf-card`、`--lf-border`、`--lf-text`、`--lf-sub`、`--lf-accent`、`--lf-pill`、`--lf-radius`），并触发 `window.onLiteFerryReady(LF)`：

```html
<script>
  window.onLiteFerryReady = function (LF) {
    console.log('SDK:', LF.sdkVersion, 'apiLevel:', LF.apiLevel);
    if (!LF.compat.require(4).ok) {
      LF.ui.toast('请升级轻渡至 v9.3.5 及以上');
    }
  };
</script>
```

---

## 二、P0 安全体系与权限分级

### 1. 三级权限模型

| 级别 | 权限域（写入 `manifest.json` `inject`） | 运行时保护机制 |
| :--- | :--- | :--- |
| `normal` | `engine`、`network`、`notes`、`storage`、`config`、`events`、`http`、`db`、`ui`、`compat`、`security`、`ipc`、`services` | 安装即可调用 |
| `elevated` | `files`（与 `file` 等价）、`media`、`apps`、`transfer`、`sync`、`wol`、`automation`、`system` | **强校验声明**：未在 `inject` 声明时直接返回 `ERR_PERMISSION_DENIED` |
| `dangerous` | `shizuku`、`shell`、`screenshot`、`clipboard` | **声明强校验 + 原生交互式授权弹窗**（拒绝 / 仅本次允许 / 始终允许） |

### 2. 敏感操作交互式授权
以下高危调用在未获得「始终允许」前，宿主将弹出原生 `AlertDialog` 请求用户确认；用户拒绝时返回 `ERR_USER_CANCELLED`：
- `LiteFerry.shizuku.exec` / `screenshot` / `inputText` / `keyEvent` / `tap`
- `LiteFerry.ui.readClipboardAsync()`
- `LiteFerry.files.batchDelete(paths)`（原生不可撤销删除二次确认弹窗）

### 3. 局域网与外网穿透 Token 鉴权
- 宿主使用 `SecureRandom` 生成 24 位十六进制 API Token，支持以下三种方式传递：
  1. HTTP 请求头：`X-LiteFerry-Token: <token>`
  2. HTTP 请求头：`Authorization: Bearer <token>`
  3. URL 参数：`?token=<token>`（推荐用于 `EventSource` SSE 或扫码免密直连）
- **外网穿透强制鉴权**：当请求头包含 `CF-Connecting-IP`、`CF-Ray` 或 `X-Forwarded-For` 时，对 `/p/<id>/api/*`（含 `/api/stream` 与 `/api/drop`）**一律强制校验 Token**，缺失或无效返回 HTTP `401` 与 `ERR_AUTH_REQUIRED`。
- **局域网敏感接口鉴权**：开启 `lanTokenRequired`（默认开启）时，局域网访问 `/api/shizuku/*`、`/api/clipboard`、`/api/apps/extract`、`POST /api/wol`、`POST /api/kv`、`POST /api/notes` 同样强制校验 Token。

---

## 三、P1 SDK 统一规范

### 1. 统一返回格式与错误码
所有 Promise 接口与标准化同步接口均返回 `{ ok, code, data, error }`：

| 错误码 (`code`) | 含义 |
| :--- | :--- |
| `OK` | 调用成功 |
| `ERR_PERMISSION_DENIED` | 未在 `manifest.json` 的 `inject` 中声明对应权限 |
| `ERR_USER_CANCELLED` | 用户在原生弹窗中拒绝授权或取消操作 |
| `ERR_AUTH_REQUIRED` | 局域网敏感接口或外网穿透请求缺少有效 API Token |
| `ERR_INVALID_ARGS` | 必填参数缺失或格式非法 |
| `ERR_NOT_FOUND` | 目标文件、任务或连接不存在 |
| `ERR_UNSUPPORTED` | 当前宿主版本或能力不支持 |
| `ERR_INTERNAL` | 内部执行异常 |

### 2. 统一 `file` / `files` 命名
- 推荐统一使用 **`LiteFerry.files`**；宿主在注入期直接执行 `LiteFerry.file = LiteFerry.files`（同一对象引用），同时保留 `searchContent` 与 `textSearch` 双向别名，旧插件零破坏兼容。

### 3. 统一任务进度事件 `task.progress`
`http.download`、`http.upload`、`transfer.*`、`sync.*` 均统一向事件总线广播 `task.progress`（同时保留 `http.progress` / `transfer.progress` 兼容）：
```js
LiteFerry.events.on('task.progress', (ev) => {
  const { taskId, type, status, transferred, total, percent, speedBps } = ev.payload;
});
```

---

## 四、全量 SDK API 参考（v9.3.5）

### 1. 安全与版本兼容（`security` / `compat`）
| 接口 | 说明 |
| :--- | :--- |
| `security.getApiToken()` | 获取当前 API Token 及 `lanTokenRequired` 状态 |
| `security.rotateApiToken()` | 生成新 24 位随机 Token（旧 Token 立即失效） |
| `security.setLanTokenRequired(bool)` | 开关局域网敏感接口强鉴权（外网穿透始终强制） |
| `security.getPermissions()` | 查询当前插件声明权限的分级与已记住的永久敏感授权 |
| `security.revokeGrants()` | 一键撤销当前插件的全部永久敏感授权 |
| `compat.sdkVersion` / `compat.apiLevel` | 当前版本号 `'9.3.5'` 与整数级别 `4` |
| `compat.has(feature)` | 探测特性是否可用（如 `'security.consent'`、`'storage.webdav'`、`'ipc.services'`） |
| `compat.require(minLevel)` | 校验宿主最低 `apiLevel`，不满足返回 `ERR_UNSUPPORTED` |

### 2. 文件管理与高级处理（`files` / `file`，需声明 `files`）
| 接口 | 说明 |
| :--- | :--- |
| `files.getSharedInfo()` / `listShared(subPath)` | 获取共享根目录信息 / 列举子目录文件 |
| `files.readSharedText(path)` / `writeSharedText(path, text)` | 读写共享目录文本文件 |
| `files.mkdir(path)` / `rename(path, newName)` / `move(src, dst)` / `copy(src, dst)` / `deleteShared(path)` | 基础目录与文件操作 |
| `files.zip(paths, outZip)` / `unzip(zipRel, outDir)` | 异步打包 ZIP / 防 Zip-Slip 安全解压 |
| `files.pickAndImport()` / `shareFile(path)` | 调起原生文件选择器导入 / 系统分享菜单分享文件 |
| `files.hash(path, algo)` | 计算文件 `MD5` / `SHA-1` / `SHA-256` 哈希 |
| `files.compare(pathA, pathB)` | 字节级/哈希比对两个文件是否完全一致 |
| `files.duplicate(dir)` | 扫描指定目录下的重复文件分组 |
| `files.batchRename(items)` / `batchMove(paths, dir)` | 批量重命名 / 批量移动 |
| `files.batchDelete(paths, { skipConfirm })` | 批量删除（默认弹原生确认框） |
| `files.metadata(path)` / `thumbnail(path, maxSize)` | 获取文件详细属性 / 图片与视频缩略图 DataURI |
| `files.watch(dir, recursive)` / `unwatch()` | 多目录/递归子目录实时监听（触发 `file.changed` 事件） |
| `files.searchContent(dir, keyword, max)` | 递归全文搜索文本/代码文件内容（别名 `textSearch`） |

### 3. 网络诊断与 HTTP（`network` / `http`）
| 接口 | 说明 |
| :--- | :--- |
| `network.getInfo()` / `getInterfaces()` / `monitor()` | 获取局域网 IP、全量网卡 MTU/地址详情与实时网络状态 |
| `network.ping(host, timeoutMs)` / `dns(domain)` | 连通性延迟检测 / DNS 域名解析 |
| `network.publicIP()` / `speedTest(url)` | 公网 IP 查询 / 下载吞吐测速 |
| `network.checkPort(host, port, ms)` / `scanSubnetPorts(port, ms)` | 单端口探测 / 局域网同网段设备雷达扫描 |
| `http.request(url, { method, headers, body, timeoutMs })` | 通用异步 HTTP 客户端 |
| `http.download(url, saveRelPath, headers)` | 流式下载至共享目录，广播 `task.progress` |
| `http.upload(url, srcRelPath, fieldName, headers)` | Multipart 流式上传，广播 `task.progress` |
| `http.batch(requests)` / `http.websocket(url, protos)` | 批量并发请求 / 原生 WebSocket 连接 |
| `http.getMountInfo()` | 获取当前插件挂载的 `/p/<id>/` 局域网访问 URL |

### 4. 传输队列、同步与远程存储（`transfer` / `sync` / `storage`）
| 接口 | 说明 |
| :--- | :--- |
| `transfer.create(spec)` | 创建托管下载/上传任务（支持 HTTP Range 断点续传） |
| `transfer.pause(id)` / `resume(id)` / `cancel(id)` / `retry(id)` | 任务生命周期控制 |
| `transfer.progress(id)` / `verify(id, sha256)` / `setSpeedLimit(bps)` | 查询进度、SHA-256 完整性校验、全局限速 |
| `sync.create(spec)` | 创建本地目录同步或跨设备远端轻渡节点同步（传 `remoteUrl` + `token`） |
| `sync.compare(id)` / `preview(id)` / `start(id)` / `pause(id)` / `history(limit)` | 差异对比、预览、执行与历史记录 |
| `storage.get/set/remove/getAll/clear` | 插件隔离本地 KV 持久化存储 |
| `storage.providers()` / `registerProvider(spec)` / `connect(cfg)` / `disconnect(cid)` / `search(cid, kw)` / `quota(cid)` | 远程存储提供者注册、连接、搜索与空间配额 |
| `storage.webdavList(cid, path)` / `webdavDownload(cid, rPath, lPath)` / `webdavUpload(cid, rPath, lPath)` | WebDAV 真实 `PROPFIND` 目录列举与 `GET`/`PUT` 文件读写 |

### 5. 插件间 IPC 与事件总线（`ipc` / `events`）
| 接口 | 说明 |
| :--- | :--- |
| `ipc.registerService(name, desc, handler)` | 注册可被其他插件发现与调用的命名服务 |
| `ipc.listServices()` | 列举当前所有插件已注册的活跃服务 |
| `ipc.call(targetPluginId, serviceName, payload)` | 向目标插件派发跨插件服务调用请求 |
| `events.on(pattern, fn)` / `emit(name, payload)` / `history(limit)` | 支持通配符（`*` / `transfer.*`）的实时事件订阅与历史回溯 |

### 6. 硬件反控、应用、媒体、数据库与自动化
- **`shizuku`（需声明 `shizuku`，高危交互授权）**：`getStatus()`、`requestPermission()`、`exec(cmd)`、`screenshot()`、`inputText(txt)`、`keyEvent(code)`、`tap(x, y)`。
- **`apps`（需声明 `apps`）**：`listInstalled(includeSystem)`、`extractApk(packageName)`（免 Root 一键提取已安装 APK 并生成局域网下载链接）。
- **`media`（需声明 `media`）**：`listGallery(type, limit)`（免拷贝直出手机真实相册/视频流）。
- **`wol`（需声明 `wol`）**：`wake(mac, broadcast, port)`、`listDevices()`、`saveDevice(dev)`、`removeDevice(id)`。
- **`db`**：`put(col, id, doc)`、`get(col, id)`、`query(col, kw, limit)`、`remove(col, id)`（插件专属 SQLite 文档库）。
- **`automation`（需声明 `automation`）**：`list()`、`upsert(rule)`、`toggle(id, en)`、`remove(id)`、`logs(limit)`；支持触发器：`transfer.uploaded`、`transfer.downloaded`、`file.changed`、`clipboard.synced`、`sync.completed`、`webhook.received`、`schedule.interval`（配 `intervalSec`）、`battery.low`（配 `threshold`）；支持动作：`notify`、`move_to_dir`、`auto_unzip`、`append_note`、`webhook_post`。
- **`engine` / `system` / `notes` / `config` / `ui`**：三大引擎启停与穿透拉起、系统通知/震动/常亮/设备状态监控、共享便签读写、声明式配置读写、二维码弹窗/剪贴板（`readClipboardAsync()`）/Toast/触觉反馈。

### 7. UI 美化、沉浸式顶栏、原生弹窗（`ui`，v9.3.5 增强）
宿主自动向 `:root` 注入深浅色与安全区变量：`--lf-bg`、`--lf-card`、`--lf-border`、`--lf-text`、`--lf-sub`、`--lf-accent`、`--lf-pill`、`--lf-radius`、`--lf-hero-bg`、`--lf-status-h`、`--lf-topbar-h`。

| 接口 | 说明 |
| :--- | :--- |
| `ui.setTopBar({ visible, safeAreaTop, title, bgColor, textColor, actionText })` | 隐藏宿主顶栏实现全屏沉浸式自定义顶栏，或自定义顶栏标题/背景/文字/右上角按钮（点击触发 `ui.topbar_action` 事件） |
| `ui.setStatusBar({ color, navColor, lightIcons })` | 动态设置系统状态栏/导航栏颜色及深浅色状态栏图标 |
| `ui.setBackgroundColor(hex)` | 同步修改宿主根容器与 WebView 背景色，消除回弹露白 |
| `ui.getDesignTokens()` | 获取宿主完整设计令牌（暗色状态、屏幕宽高、密度、状态栏/顶栏 dp 高度、全局圆角及全套色板） |
| `ui.confirm({ title, message, confirmText, cancelText })` | 原生系统确认弹窗，返回 `{ ok, confirmed }` |
| `ui.prompt({ title, message, hint, defaultValue })` | 原生系统输入弹窗，返回 `{ ok, confirmed, value }` |
| `ui.actionSheet({ title, items })` | 原生系统选项菜单，返回 `{ ok, index, value }` |

---

## 五、局域网与外网穿透微应用路由（`/p/<pluginId>/*`）

当 `manifest.json` 开启 `httpRoutes.enabled = true` 时，插件自动挂载至轻渡 HTTP 服务 `/p/<pluginId>/`，可直接供电脑/平板浏览器访问：

| 端点 | 方法 | 说明 | 鉴权要求 |
| :--- | :--- | :--- | :--- |
| `/p/<id>/` | `GET` | 静态 Web UI（`staticDir`） | 公开（便于加载登录页） |
| `/p/<id>/api/meta` | `GET` | 插件元信息、SDK 版本与访问地址 | 外网需 Token |
| `/p/<id>/api/device` | `GET` | 手机电量、内存、存储状态 | 外网需 Token |
| `/p/<id>/api/stream` | `GET` | SSE 实时事件推送流（`text/event-stream`） | 外网需 Token |
| `/p/<id>/api/drop?name=...&folder=...` | `POST` | 文件收集箱免登录直传 | 外网需 Token |
| `/p/<id>/api/gallery` / `/api/media/<key>` | `GET` | 手机相册列表与原图/视频流 | 外网需 Token |
| `/p/<id>/api/apps` / `/api/apps/extract` | `GET` / `POST` | 应用列表 / 提取 APK | 提取需 Token |
| `/p/<id>/api/clipboard` | `GET` / `POST` | 跨设备剪贴板双向镜像 | 局域网/外网均需 Token |
| `/p/<id>/api/shizuku/*` | `GET` / `POST` | 截屏、点击、按键、输入、Shell | 局域网/外网均需 Token |
| `/p/<id>/api/wol` / `/api/kv` / `/api/notes` / `/api/webhook` | `GET` / `POST` | 远程开机、KV、便签与 Webhook | 写操作需 Token |

> 完整交互式参考实现请直接查阅仓库中的 `examples/lan_toolbox/`（旗舰示例插件 `sample.lan_toolbox` v6.2.0）。
