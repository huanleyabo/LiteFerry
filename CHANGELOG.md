# Changelog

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
