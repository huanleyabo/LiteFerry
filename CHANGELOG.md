# Changelog

## v9.3.5 (2026-12-23)
- 插件中心移除冗长的 SDK 与 API 分类说明列表，精简为仓库内 Markdown 开发文档（`docs/PLUGIN_DEV_GUIDE.md`）直达指引。

## v9.3.4 (2026-12-23)
- **彻底移除插件中心「卡片样式」按钮**：取消单插件卡片自定义入口，避免与全局主题及卡片外观设置冲突，并同步更新插件中心 API 能力清单至 v9.3.4。

## v9.3.3 (2026-12-23)
- **移除 `ui.updateCardStyle` 接口**：首页插件卡片的尺寸、材质与配色统一由宿主全局卡片配置管理，避免插件侧覆盖与全局主题/布局冲突。

## v9.3.2 (2026-12-22)
- **修复首页 1×1 卡片不显示问题**：修复 `LauncherActivity` 横向 `WRAP_CONTENT` 行容器内子卡片使用 `MATCH_PARENT` 导致高度塌缩为 1px 的布局缺陷，为 1×1 方卡改为 `WRAP_CONTENT` 并设定 132dp/136dp 最小高度。
- **大幅增强 UI 美化与沉浸式交互 API（`LiteFerry.ui`）**：新增 `setTopBar`（隐藏/自定义顶栏与右上角按钮事件 `ui.topbar_action`）、`setStatusBar`（状态栏/导航栏配色与深浅图标）、`setBackgroundColor`、`getDesignTokens`（及 `--lf-status-h`/`--lf-topbar-h`/`--lf-hero-bg` 安全区 CSS 变量）、原生 `confirm` / `prompt` / `actionSheet` 弹窗。

## v9.3.1 (2026-12-22)
- **修复插件无法导入致命缺陷**：`PluginManager` 现同时兼容 `manifest.json` 与 `plugin.json`（此前仅识别 `plugin.json` 导致仅含 `manifest.json` 的 `.lfp` 包无法导入）。
- **修复权限声明被截断缺陷**：将 `inject` / `hooks` 解析上限由 12/16 提升至 64，解决声明超过 12 个权限时后续权限被静默丢弃并误报 `ERR_PERMISSION_DENIED` 的问题。
- **修复 SDK 返回对象循环引用**：`normRes` 改为浅拷贝生成 `data` 副本，彻底解决 `JSON.stringify(res)` 报错崩溃的问题。

## v9.3.0 (2026-12-22)
- **P0 安全体系**：新增 `PluginSecurityManager`，实现三级权限分类（`normal`/`elevated`/`dangerous`）、`manifest.json` 声明强校验、Shell/截屏/远程输入/剪贴板读取原生交互式授权（拒绝/仅本次/始终允许）、局域网敏感端点与外网穿透全链路 Token 鉴权（`401`/`ERR_AUTH_REQUIRED`）及 `LiteFerry.security` 管理 API。
- **P1 SDK 规范**：统一 `LiteFerry.file === LiteFerry.files`；标准化 `{ ok, code, data, error }` 返回结构与 8 类错误码；统一广播 `task.progress` 进度事件；新增 `LiteFerry.compat`（`apiLevel: 4`）。
- **P2 能力增强**：新增 WebDAV `PROPFIND`/`GET`/`PUT` 远程读写、多目录递归 `files.watch(dir, recursive)`、跨设备远端轻渡节点同步、插件间服务调用 `LiteFerry.ipc`、后台自动化新增 `schedule.interval` 与 `battery.low` 触发器。
- **旗舰示例插件升级至 v6.2.0**：新增「🛡️ 安全 & 增强」交互面板，扫码打开电脑控制台自动携带安全 Token。

## v9.2.0 (2026-12-22)
- 对齐 `LiteFerry.files.*` 命名规范，新增 `network.getInterfaces()`，`files.batchDelete()` 接入原生 `AlertDialog` 二次确认。

## v9.1.0 (2026-12-22)
- 新增 `PluginFileProEngine`（哈希/比对/查重/批量操作/缩略图/监听/正文搜索）、`PluginNetTransferEngine`（HTTP/Ping/DNS/测速/公网 IP/断点续传队列）、`PluginSyncStorageEngine`（目录同步与存储扩展）。

## v9.0.0 (2026-12-22)
- 新增 Shizuku/Root 无线反控、免 Root 提取 APK、相册免拷贝直出、公网文件收集箱、Wake-on-LAN 远程开机、SQLite 文档数据库与 SSE 事件流推送。

## v8.0.0 (2026-12-22)
- 新增后台事件驱动自动化引擎 `PluginAutomationEngine`、原生文件分享 `SharedFileProvider` 与局域网 Webhook 路由。


## v7.1.1
- **关键修复**：补全 `proguard-rules.pro` 的 `*Annotation*` 与 `@android.webkit.JavascriptInterface` 保留规则，彻底解决 R8 发布构建裁剪桥接注解导致 WebView 插件按钮无响应的问题（64/32 位 DEX 均保留全部 44 个桥接方法）。
- **宿主同步注入**：`PluginHostActivity` 将 `NativeBridge` 设为 `public` 并通过 `loadDataWithBaseURL` 在 `<head>` 同步注入 `window.LiteFerry`。
- **旗舰插件 v4.0.1**：重做「局域网控制台」，采用页内模态框替代原生 `prompt/confirm`，涵盖三引擎中控、设备雷达卡片与一键穿透、共享目录浏览与在线编辑、全链路实时事件流及 3 秒自动同步电脑端 Web 面板。

## v7.1.0
- 统一全应用 7 个页面顶部导航栏右上角为 `ThemeManager.styleStatusGlassBadge` 液态玻璃胶囊。
- 将掌上 NAS（`NasService`）与外网穿透（`CloudflaredService`）接入 `PluginEventBus`。
- 扩展 `LiteFerry.files.mkdir` / `rename` 与局域网路由 `/p/<id>/api/files`、`/p/<id>/api/notes`。

## v7.0.0
- 引入参考 DSH 的「插件即本体」扩展架构：`PluginEventBus` 事件瀑布流、`PluginHttpRouter` 局域网 `/p/<id>/*` 路由挂载、`configSchema` 声明式底部抽屉配置表单、`slots` 首页快捷槽位与服务注册表。

## v6.1.1
- 根除 `PluginHostActivity` 在 API 31+ 上因离屏 `RenderNode` 录制导致的 WebView 闪屏问题。
- 为外部 `.lfp` 插件卡片与插件中心补齐原生 3D 液态玻璃倾斜与 CTA 按压动效，并保障未自定义内置卡片 100% 保持原生样式。

## v2.6.5 (2026-12-12)
- 正式更名为 **轻渡（LiteFerry）**。
- 采用代码 8 倍超采样重绘纯白底极简单线条图标，APK 体积精简回 **104 KB**。

## v2.6.1
- 全面收紧网页端按钮高度与移动端排布，取消小屏整行拉伸。

## v2.6.0
- 手机端补全完整文件管理器：递归搜索、名称/时间/大小排序、长按多选批量操作、跨目录复制/剪切/粘贴剪贴板、ZIP 压缩与防 Zip-Slip 解压、内置图片/文本预览与属性统计。
- 文件模版内部支持完整多级文件夹浏览与编辑。

## v2.5.0
- 精简为轻量「文件模版」一键部署方案（支持覆盖/追加部署）。
- 彻底移除老旧原生 `AlertDialog`，全应用弹窗重做为 20dp 现代圆角卡片。

## v2.3.0
- 新增多条「共享便签」，手机端与网页端 1.5 秒准实时双向同步。

## v2.1.0
- 重构极简克制编辑风 UI，支持网页端浅/深色切换、真实缩略图与浏览器内音视频/文本预览。

## v1.4.2
- 支持固定密钥库直接覆盖升级，新增手机端一键下载至 `Download/LiteFerry/`。

## v1.0.0 – v1.3.1
- 实现零依赖内置多线程 HTTP/1.1 服务端、`0.0.0.0` 全网口绑定、Wi-Fi/热点自动识别、二维码扫码直连与精准设备去重在线计数。
