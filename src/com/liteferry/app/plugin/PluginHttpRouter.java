package com.liteferry.app.plugin;

import android.content.Context;

import com.liteferry.app.NetworkUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 轻渡 v7.0 插件局域网 HTTP 路由挂载器（/p/<pluginId>/* 与 /api/plugins）。
 * 允许声明了 httpRoutes.enabled=true 的 .lfp 插件直接通过极速快传 HTTP 服务对外提供局域网 Web UI 与 API。
 */
public final class PluginHttpRouter {

    public static final class HttpResponse {
        public final int status;
        public final String statusText;
        public final String contentType;
        public final byte[] body;

        public HttpResponse(int status, String statusText, String contentType, byte[] body) {
            this.status = status;
            this.statusText = statusText;
            this.contentType = contentType;
            this.body = body != null ? body : new byte[0];
        }

        public static HttpResponse json(int status, JSONObject obj) {
            String text = status == 200 ? "OK" : (status == 400 ? "Bad Request" : (status == 401 ? "Unauthorized" : (status == 403 ? "Forbidden" : (status == 404 ? "Not Found" : "Error"))));
            return new HttpResponse(status, text, "application/json; charset=utf-8",
                    obj.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private PluginHttpRouter() {}

    public static HttpResponse handlePluginList(Context ctx, int port) {
        PluginManager pm = PluginManager.getInstance(ctx);
        List<LiteFerryPlugin> externals = pm.getExternalPlugins();
        JSONArray arr = new JSONArray();
        List<String> ips = NetworkUtils.getLanIpAddresses(ctx);
        String primaryIp = ips.isEmpty() ? "127.0.0.1" : ips.get(0);

        for (LiteFerryPlugin p : externals) {
            if (p.httpRouteSpec != null && p.httpRouteSpec.enabled) {
                JSONObject item = new JSONObject();
                try {
                    item.put("id", p.id);
                    item.put("name", p.name);
                    item.put("version", p.version);
                    item.put("summary", p.summary);
                    item.put("path", "/p/" + p.id + "/");
                    item.put("url", "http://" + primaryIp + ":" + port + "/p/" + p.id + "/");
                    item.put("allowLanKv", p.httpRouteSpec.allowLanKv);
                    item.put("exposeEvents", p.httpRouteSpec.exposeEvents);
                    arr.put(item);
                } catch (Throwable ignored) {}
            }
        }
        JSONObject resp = new JSONObject();
        try {
            resp.put("ok", true);
            resp.put("sdkVersion", "9.3.5");
            resp.put("plugins", arr);
        } catch (Throwable ignored) {}
        return HttpResponse.json(200, resp);
    }

    public static HttpResponse handlePluginRoute(Context ctx, String method, String path,
                                                 String bodyText, int port, int onlineCount) {
        return handlePluginRoute(ctx, method, path, bodyText, null, null, port, onlineCount);
    }

    private static boolean isSensitiveApiPath(String subPath, String method) {
        if (subPath.startsWith("api/shizuku/")) return true;
        if ("api/clipboard".equals(subPath)) return true;
        if ("api/apps/extract".equals(subPath)) return true;
        if ("api/wol".equals(subPath) && "POST".equals(method)) return true;
        if ("api/kv".equals(subPath) && "POST".equals(method)) return true;
        if ("api/notes".equals(subPath) && "POST".equals(method)) return true;
        return false;
    }

    public static HttpResponse handlePluginRoute(Context ctx, String method, String path,
                                                 String bodyText, Map<String, String> headers,
                                                 Map<String, String> query, int port, int onlineCount) {
        // path starts with "/p/"
        String rest = path.substring(3);
        int slash = rest.indexOf('/');
        String pluginId = slash >= 0 ? rest.substring(0, slash) : rest;
        String subPath = slash >= 0 ? rest.substring(slash + 1) : "";

        PluginManager pm = PluginManager.getInstance(ctx);
        LiteFerryPlugin plugin = pm.findPluginById(pluginId);
        if (plugin == null || plugin.builtIn || plugin.installDir == null) {
            return errJson(404, "未找到该插件: " + pluginId);
        }
        if (plugin.httpRouteSpec == null || !plugin.httpRouteSpec.enabled) {
            return errJson(403, "该插件未启用局域网 HTTP 路由挂载");
        }

        // v9.3 P0：外网穿透全 API 强鉴权 + 局域网敏感 API Token 鉴权
        if (subPath.startsWith("api/")) {
            boolean external = PluginSecurityManager.isExternalTunnelRequest(headers);
            boolean needAuth = external || (PluginSecurityManager.isLanTokenRequired(ctx) && isSensitiveApiPath(subPath, method));
            if (needAuth && !PluginSecurityManager.isValidHttpToken(ctx, headers, query)) {
                JSONObject err = new JSONObject();
                try {
                    err.put("ok", false);
                    err.put("code", PluginSecurityManager.ERR_AUTH_REQUIRED);
                    err.put("externalTunnel", external);
                    err.put("error", external
                            ? "检测到外网穿透访问，必须在请求头 X-LiteFerry-Token 或 URL 参数 ?token= 中提供有效 API Token"
                            : "该敏感局域网接口需要认证：请提供 X-LiteFerry-Token 或 ?token=（或在安全设置中关闭局域网强校验）");
                } catch (Throwable ignored) {}
                return HttpResponse.json(401, err);
            }
        }

        // 内置插件 API 端点
        if ("api/meta".equals(subPath) && "GET".equals(method)) {
            JSONObject obj = new JSONObject();
            try {
                obj.put("ok", true);
                obj.put("id", plugin.id);
                obj.put("name", plugin.name);
                obj.put("version", plugin.version);
                obj.put("author", plugin.author);
                obj.put("summary", plugin.summary);
                obj.put("hostVersion", pm.getBridge().getHostVersion());
                obj.put("sdkVersion", "9.3.5");
                obj.put("port", port);
                obj.put("onlineCount", onlineCount);
                obj.put("config", pm.getPluginConfigJson(plugin));
                JSONArray urls = new JSONArray();
                for (String ip : NetworkUtils.getLanIpAddresses(ctx)) {
                    urls.put("http://" + ip + ":" + port + "/p/" + plugin.id + "/");
                }
                obj.put("urls", urls);
            } catch (Throwable ignored) {}
            return HttpResponse.json(200, obj);
        }

        // v9.0 手机相册免拷贝直出 & 媒体流
        if ("api/gallery".equals(subPath) && "GET".equals(method)) {
            try {
                return HttpResponse.json(200, new JSONObject(
                        PluginDeviceMediaEngine.listGalleryJson(ctx, plugin.id, "image", 48)));
            } catch (Throwable e) {
                return errJson(500, "读取手机相册失败");
            }
        }
        if ("api/gallery/videos".equals(subPath) && "GET".equals(method)) {
            try {
                return HttpResponse.json(200, new JSONObject(
                        PluginDeviceMediaEngine.listGalleryJson(ctx, plugin.id, "video", 24)));
            } catch (Throwable e) {
                return errJson(500, "读取手机视频失败");
            }
        }
        if (subPath.startsWith("api/media/") && "GET".equals(method)) {
            String mediaKey = subPath.substring("api/media/".length());
            PluginDeviceMediaEngine.MediaBytes mb = PluginDeviceMediaEngine.readMediaBytes(ctx, mediaKey);
            if (mb == null) return errJson(404, "媒体文件不存在或无权限读取");
            return new HttpResponse(200, "OK", mb.mime, mb.data);
        }

        // v9.0 跨设备剪贴板双向镜像
        if ("api/clipboard".equals(subPath)) {
            if ("GET".equals(method)) {
                JSONObject obj = new JSONObject();
                try {
                    obj.put("ok", true);
                    obj.put("text", pm.getBridge().readClipboardText());
                } catch (Throwable ignored) {}
                return HttpResponse.json(200, obj);
            } else if ("POST".equals(method)) {
                try {
                    JSONObject req = new JSONObject(bodyText != null && !bodyText.isEmpty() ? bodyText : "{}");
                    String txt = req.optString("text", "");
                    pm.getBridge().copyText("电脑推送", txt);
                    JSONObject ev = new JSONObject();
                    ev.put("length", txt.length());
                    ev.put("preview", txt.length() > 40 ? txt.substring(0, 40) : txt);
                    PluginEventBus.getInstance().emit("clipboard.synced", "lan_http", ev);
                    JSONObject resp = new JSONObject();
                    resp.put("ok", true);
                    resp.put("length", txt.length());
                    return HttpResponse.json(200, resp);
                } catch (Throwable e) {
                    return errJson(400, "写入手机剪贴板失败");
                }
            }
            return errJson(405, "不支持的请求方法");
        }

        // v9.0 已安装应用列表与免 Root 一键提取 APK
        if ("api/apps".equals(subPath) && "GET".equals(method)) {
            try {
                return HttpResponse.json(200, new JSONObject(
                        PluginDeviceMediaEngine.listInstalledAppsJson(ctx, false)));
            } catch (Throwable e) {
                return errJson(500, "读取应用列表失败");
            }
        }
        if ("api/apps/extract".equals(subPath) && "POST".equals(method)) {
            try {
                JSONObject req = new JSONObject(bodyText != null && !bodyText.isEmpty() ? bodyText : "{}");
                String pkg = req.optString("packageName", "");
                return HttpResponse.json(200, new JSONObject(
                        PluginDeviceMediaEngine.extractApkJson(ctx, pkg)));
            } catch (Throwable e) {
                return errJson(400, "提取 APK 失败");
            }
        }

        // v9.0 Shizuku / Root 无线反控（截屏 / 输入 / 按键 / 命令）
        if ("api/shizuku/status".equals(subPath) && "GET".equals(method)) {
            try { return HttpResponse.json(200, new JSONObject(PluginShizukuEngine.getStatusJson(ctx))); }
            catch (Throwable e) { return errJson(500, e.getMessage()); }
        }
        if ("api/shizuku/screenshot".equals(subPath) && "POST".equals(method)) {
            try { return HttpResponse.json(200, new JSONObject(PluginShizukuEngine.captureScreenshotJson(ctx))); }
            catch (Throwable e) { return errJson(500, e.getMessage()); }
        }
        if ("api/shizuku/input".equals(subPath) && "POST".equals(method)) {
            try {
                JSONObject req = new JSONObject(bodyText != null && !bodyText.isEmpty() ? bodyText : "{}");
                return HttpResponse.json(200, new JSONObject(PluginShizukuEngine.inputTextJson(ctx, req.optString("text", ""))));
            } catch (Throwable e) { return errJson(400, e.getMessage()); }
        }
        if ("api/shizuku/key".equals(subPath) && "POST".equals(method)) {
            try {
                JSONObject req = new JSONObject(bodyText != null && !bodyText.isEmpty() ? bodyText : "{}");
                return HttpResponse.json(200, new JSONObject(PluginShizukuEngine.keyEventJson(ctx, req.optInt("code", 4))));
            } catch (Throwable e) { return errJson(400, e.getMessage()); }
        }
        if ("api/shizuku/tap".equals(subPath) && "POST".equals(method)) {
            try {
                JSONObject req = new JSONObject(bodyText != null && !bodyText.isEmpty() ? bodyText : "{}");
                return HttpResponse.json(200, new JSONObject(PluginShizukuEngine.tapJson(ctx, req.optInt("x", 0), req.optInt("y", 0))));
            } catch (Throwable e) { return errJson(400, e.getMessage()); }
        }
        if ("api/shizuku/exec".equals(subPath) && "POST".equals(method)) {
            try {
                JSONObject req = new JSONObject(bodyText != null && !bodyText.isEmpty() ? bodyText : "{}");
                return HttpResponse.json(200, new JSONObject(PluginShizukuEngine.execCommandJson(ctx, req.optString("command", ""))));
            } catch (Throwable e) { return errJson(400, e.getMessage()); }
        }

        // v9.0 Wake-on-LAN 远程开机电脑
        if ("api/wol".equals(subPath)) {
            if ("GET".equals(method)) {
                try { return HttpResponse.json(200, new JSONObject(PluginDbEngine.getInstance(ctx).listWolDevicesJson())); }
                catch (Throwable e) { return errJson(500, e.getMessage()); }
            } else if ("POST".equals(method)) {
                try {
                    JSONObject req = new JSONObject(bodyText != null && !bodyText.isEmpty() ? bodyText : "{}");
                    return HttpResponse.json(200, new JSONObject(PluginDbEngine.sendMagicPacketJson(
                            ctx, req.optString("mac", ""), req.optString("broadcast", ""), req.optInt("port", 9))));
                } catch (Throwable e) { return errJson(400, e.getMessage()); }
            }
            return errJson(405, "不支持的请求方法");
        }

        if ("api/device".equals(subPath) && "GET".equals(method)) {
            try {
                return HttpResponse.json(200, new JSONObject(pm.getBridge().getDeviceStatsJson()));
            } catch (Throwable e) {
                return errJson(500, "读取设备状态失败");
            }
        }

        if ("api/webhook".equals(subPath)) {
            if (!"POST".equals(method) && !"GET".equals(method)) {
                return errJson(405, "Webhook 仅支持 GET 或 POST");
            }
            try {
                JSONObject payload = new JSONObject();
                String message = "外部触发 Webhook";
                if (bodyText != null && !bodyText.trim().isEmpty()) {
                    try {
                        JSONObject parsed = new JSONObject(bodyText);
                        payload.put("data", parsed);
                        message = parsed.optString("message",
                                parsed.optString("text",
                                        parsed.optString("title", bodyText.trim())));
                    } catch (Throwable ignored) {
                        payload.put("raw", bodyText.trim());
                        message = bodyText.trim();
                    }
                }
                payload.put("pluginId", plugin.id);
                payload.put("method", method);
                payload.put("message", message);
                PluginEventBus.getInstance().emit("webhook.received", "lan_webhook", payload);

                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("received", true);
                resp.put("pluginId", plugin.id);
                resp.put("event", "webhook.received");
                resp.put("message", message);
                return HttpResponse.json(200, resp);
            } catch (Throwable e) {
                return errJson(500, "Webhook 处理失败: " + e.getMessage());
            }
        }

        if ("api/files".equals(subPath) && "GET".equals(method)) {
            try {
                return HttpResponse.json(200, new JSONObject(pm.getBridge().listSharedFilesJson("")));
            } catch (Throwable e) {
                return errJson(500, "读取共享文件列表失败");
            }
        }

        if ("api/notes".equals(subPath)) {
            if ("GET".equals(method)) {
                try {
                    return HttpResponse.json(200, new JSONObject(pm.getBridge().listNotesJson()));
                } catch (Throwable e) {
                    return errJson(500, "读取共享便签失败");
                }
            } else if ("POST".equals(method)) {
                try {
                    JSONObject req = new JSONObject(bodyText != null && !bodyText.isEmpty() ? bodyText : "{}");
                    String out = pm.getBridge().upsertNoteJson(
                            req.optString("id", ""),
                            req.optString("title", "局域网便签"),
                            req.optString("content", ""));
                    return HttpResponse.json(200, new JSONObject(out));
                } catch (Throwable e) {
                    return errJson(400, "写入共享便签失败");
                }
            }
            return errJson(405, "不支持的请求方法");
        }

        if ("api/events".equals(subPath) && "GET".equals(method)) {
            if (!plugin.httpRouteSpec.exposeEvents) {
                return errJson(403, "插件未开放局域网事件流读取");
            }
            JSONObject obj = new JSONObject();
            try {
                obj.put("ok", true);
                obj.put("events", PluginEventBus.getInstance().getHistoryJson(50));
            } catch (Throwable ignored) {}
            return HttpResponse.json(200, obj);
        }

        if ("api/kv".equals(subPath)) {
            if (!plugin.httpRouteSpec.allowLanKv) {
                return errJson(403, "插件未开启局域网 KV 读写（allowLanKv=false）");
            }
            if ("GET".equals(method)) {
                try {
                    JSONObject obj = new JSONObject();
                    obj.put("ok", true);
                    obj.put("data", new JSONObject(pm.getBridge().kvGetAllJson(plugin.id)));
                    return HttpResponse.json(200, obj);
                } catch (Throwable e) {
                    return errJson(500, "读取 KV 失败");
                }
            } else if ("POST".equals(method)) {
                try {
                    JSONObject req = new JSONObject(bodyText != null && !bodyText.isEmpty() ? bodyText : "{}");
                    String key = req.optString("key", "").trim();
                    if (key.isEmpty()) return errJson(400, "缺少 key 参数");
                    String val = req.optString("value", "");
                    pm.getBridge().kvSet(plugin.id, key, val);
                    JSONObject evPayload = new JSONObject();
                    evPayload.put("pluginId", plugin.id);
                    evPayload.put("key", key);
                    PluginEventBus.getInstance().emit("plugin.kv_updated", "lan_http", evPayload);
                    JSONObject resp = new JSONObject();
                    resp.put("ok", true);
                    resp.put("key", key);
                    resp.put("value", val);
                    return HttpResponse.json(200, resp);
                } catch (Throwable e) {
                    return errJson(400, "无效的 JSON 请求体");
                }
            }
            return errJson(405, "不支持的请求方法");
        }

        // 静态资源文件映射
        if (!"GET".equals(method)) {
            return errJson(405, "静态资源仅支持 GET");
        }
        File baseDir = plugin.httpRouteSpec.staticDir.isEmpty()
                ? plugin.installDir
                : new File(plugin.installDir, plugin.httpRouteSpec.staticDir);
        if (!baseDir.exists() || !baseDir.isDirectory()) {
            baseDir = plugin.installDir;
        }
        String rel = subPath.isEmpty() ? plugin.httpRouteSpec.defaultPage : subPath;
        if (rel.endsWith("/")) rel += plugin.httpRouteSpec.defaultPage;

        try {
            String baseCanon = baseDir.getCanonicalPath();
            File target = new File(baseDir, rel);
            String targetCanon = target.getCanonicalPath();
            if (!targetCanon.equals(baseCanon) && !targetCanon.startsWith(baseCanon + File.separator)) {
                return errJson(403, "禁止越权访问路径");
            }
            if (!target.exists() || !target.isFile()) {
                return errJson(404, "插件静态资源不存在: " + rel);
            }
            if (target.length() > 8L * 1024L * 1024L) {
                return errJson(413, "插件静态资源超过 8MB 限制");
            }
            byte[] data = readFileBytes(target);
            return new HttpResponse(200, "OK", guessMime(target.getName()), data);
        } catch (IOException e) {
            return errJson(500, "读取插件文件失败");
        }
    }

    private static HttpResponse errJson(int code, String msg) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("ok", false);
            obj.put("error", msg);
        } catch (Throwable ignored) {}
        return HttpResponse.json(code, obj);
    }

    private static byte[] readFileBytes(File f) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
        }
        return baos.toByteArray();
    }

    private static String guessMime(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html; charset=utf-8";
        if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript; charset=utf-8";
        if (lower.endsWith(".css")) return "text/css; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".svg")) return "image/svg+xml; charset=utf-8";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".ico")) return "image/x-icon";
        if (lower.endsWith(".txt") || lower.endsWith(".md")) return "text/plain; charset=utf-8";
        return "application/octet-stream";
    }
}
