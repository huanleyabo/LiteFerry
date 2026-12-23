package com.liteferry.app.plugin;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.Toast;

import com.liteferry.app.ConfigStore;
import com.liteferry.app.LanShareService;
import com.liteferry.app.NetworkUtils;
import com.liteferry.app.PredictiveBackHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 轻渡 v7.0 插件注册中心、声明式配置与运行时管理器（参考 DSH 服务上下文与扩展体系）。
 */
public class PluginManager {

    public static final String ID_FAST_TRANSFER = "core.fast_transfer";
    public static final String ID_POCKET_NAS = "core.pocket_nas";
    public static final String ID_NAT_TUNNEL = "core.nat_tunnel";

    private static final String PREF_NAME = "liteferry_plugins_v6";
    private static final String PREF_CONFIG = "liteferry_plugin_configs_v7";
    private static final String DIR_PLUGINS = "plugins";
    private static final String SAMPLE_ASSET_PATH = "sample_plugins/lan_toolbox.lfp";
    private static final long MAX_UNPACKED_BYTES = 32L * 1024L * 1024L;

    public static final class DeclaredSlotEntry {
        public final LiteFerryPlugin plugin;
        public final PluginSchemaField.SlotSpec slot;

        public DeclaredSlotEntry(LiteFerryPlugin plugin, PluginSchemaField.SlotSpec slot) {
            this.plugin = plugin;
            this.slot = slot;
        }
    }

    private static volatile PluginManager instance;
    private final Context appContext;
    private final DefaultHostTransportBridge bridge;

    private PluginManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.bridge = new DefaultHostTransportBridge(this.appContext);
        PluginAutomationEngine.getInstance(this.appContext);
        migrateStaleV6BuiltInOverridesOnce();
    }

    /**
     * 一次性清理 v6.x 早期测试可能残留的内置卡片异常覆盖（例如极速快传误存为白色浅底），
     * 迁移完成后用户后续的任意自定义都会完整保留。
     */
    private void migrateStaleV6BuiltInOverridesOnce() {
        SharedPreferences sp = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        if (!sp.getBoolean("v7_migrated_builtin_cards", false)) {
            resetCardOverrides(ID_FAST_TRANSFER);
            resetCardOverrides(ID_POCKET_NAS);
            resetCardOverrides(ID_NAT_TUNNEL);
            sp.edit().putBoolean("v7_migrated_builtin_cards", true).apply();
        }
        // 自动将旧版官方示例插件升级为 v3.0.1，避免残留旧版导致按钮无响应或状态错位
        if (!sp.getBoolean("v931_upgraded_sample_v620", false)) {
            try {
                File sampleDir = new File(getPluginsRootDir(), sanitizeId("sample.lan_toolbox"));
                if (sampleDir.exists() && sampleDir.isDirectory()) {
                    installBuiltInSamplePlugin();
                }
            } catch (Throwable ignored) {}
            sp.edit().putBoolean("v931_upgraded_sample_v620", true).apply();
        }
    }

    public static PluginManager getInstance(Context context) {
        if (instance == null) {
            synchronized (PluginManager.class) {
                if (instance == null) {
                    instance = new PluginManager(context);
                }
            }
        }
        return instance;
    }

    public HostTransportBridge getBridge() {
        return bridge;
    }

    public File getPluginsRootDir() {
        File dir = new File(appContext.getFilesDir(), DIR_PLUGINS);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public List<LiteFerryPlugin> getBuiltInPlugins() {
        List<LiteFerryPlugin> list = new ArrayList<>();

        LiteFerryPlugin transfer = new LiteFerryPlugin(
                ID_FAST_TRANSFER,
                "极速快传",
                bridge.getHostVersion(),
                "LiteFerry 内置引擎",
                "免装扫码直连、零流量热点与局域网满速收发原图大文件",
                true,
                null,
                null,
                Arrays.asList("扫码免装", "0 流量热点", "共享便签"),
                new PluginCardSpec(PluginCardSpec.Span.SPAN_2X2, PluginCardSpec.SurfaceStyle.DARK_HERO, 22f, 0, "内置核心", true),
                Arrays.asList("engine", "http", "events", "files", "notes"),
                Arrays.asList("transfer.uploaded", "transfer.downloaded", "note.updated"),
                Collections.<PluginSchemaField.ConfigField>emptyList(),
                Collections.<PluginSchemaField.SlotSpec>emptyList(),
                PluginSchemaField.HttpRouteSpec.disabled()
        );
        transfer.cardSpec = applySavedOverrides(transfer.id, transfer.defaultCardSpec);
        list.add(transfer);

        LiteFerryPlugin nas = new LiteFerryPlugin(
                ID_POCKET_NAS,
                "掌上 NAS",
                bridge.getHostVersion(),
                "LiteFerry 内置引擎",
                "整机存储挂载为局域网私人 NAS，支持 WebDAV / SMB2 / FTP / SFTP",
                true,
                null,
                null,
                Arrays.asList("WebDAV", "SMB2", "FTP / FTPS", "SFTP"),
                new PluginCardSpec(PluginCardSpec.Span.SPAN_2X2, PluginCardSpec.SurfaceStyle.MATTE_SOLID, 22f, 0, "内置核心", true),
                Arrays.asList("engine", "files", "network"),
                Arrays.asList("engine.state_changed"),
                Collections.<PluginSchemaField.ConfigField>emptyList(),
                Collections.<PluginSchemaField.SlotSpec>emptyList(),
                PluginSchemaField.HttpRouteSpec.disabled()
        );
        nas.cardSpec = applySavedOverrides(nas.id, nas.defaultCardSpec);
        list.add(nas);

        LiteFerryPlugin tunnel = new LiteFerryPlugin(
                ID_NAT_TUNNEL,
                "外网穿透",
                bridge.getHostVersion(),
                "LiteFerry 内置引擎",
                "无公网 IP 随时外网访问快传与 NAS，支持 Cloudflare 固定域名与 bore TCP",
                true,
                null,
                null,
                Arrays.asList("Cloudflare", "固定域名", "bore TCP"),
                new PluginCardSpec(PluginCardSpec.Span.SPAN_2X2, PluginCardSpec.SurfaceStyle.DARK_HERO, 22f, 0, "内置核心", true),
                Arrays.asList("engine", "network", "tunnel"),
                Arrays.asList("engine.state_changed"),
                Collections.<PluginSchemaField.ConfigField>emptyList(),
                Collections.<PluginSchemaField.SlotSpec>emptyList(),
                PluginSchemaField.HttpRouteSpec.disabled()
        );
        tunnel.cardSpec = applySavedOverrides(tunnel.id, tunnel.defaultCardSpec);
        list.add(tunnel);

        return list;
    }

    public List<LiteFerryPlugin> getExternalPlugins() {
        List<LiteFerryPlugin> list = new ArrayList<>();
        File root = getPluginsRootDir();
        File[] children = root.listFiles();
        if (children == null) return list;
        for (File dir : children) {
            if (!dir.isDirectory()) continue;
            LiteFerryPlugin p = loadPluginFromDir(dir);
            if (p != null) {
                p.cardSpec = applySavedOverrides(p.id, p.defaultCardSpec);
                list.add(p);
            }
        }
        Collections.sort(list, new Comparator<LiteFerryPlugin>() {
            @Override
            public int compare(LiteFerryPlugin a, LiteFerryPlugin b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return list;
    }

    public List<LiteFerryPlugin> getAllPlugins() {
        List<LiteFerryPlugin> all = new ArrayList<>();
        all.addAll(getBuiltInPlugins());
        all.addAll(getExternalPlugins());
        return all;
    }

    public LiteFerryPlugin findPluginById(String id) {
        if (id == null || id.trim().isEmpty()) return null;
        for (LiteFerryPlugin p : getAllPlugins()) {
            if (id.equals(p.id)) return p;
        }
        return null;
    }

    public PluginCardSpec getCardSpecFor(String pluginId) {
        LiteFerryPlugin p = findPluginById(pluginId);
        if (p != null) return p.cardSpec;
        return new PluginCardSpec(PluginCardSpec.Span.SPAN_2X1, PluginCardSpec.SurfaceStyle.MATTE_SOLID, 22f, 0, "", true);
    }

    public boolean hasCustomCardOverrides(String pluginId) {
        SharedPreferences sp = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        return sp.contains("span_" + pluginId)
                || sp.contains("style_" + pluginId)
                || sp.contains("vis_" + pluginId)
                || sp.contains("accent_" + pluginId)
                || sp.contains("radius_" + pluginId);
    }

    public void saveCardOverrides(String pluginId, PluginCardSpec.Span span,
                                  PluginCardSpec.SurfaceStyle style, boolean visible,
                                  int accentColor, float cornerRadiusDp) {
        SharedPreferences sp = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        sp.edit()
                .putString("span_" + pluginId, span.key)
                .putString("style_" + pluginId, style.key)
                .putBoolean("vis_" + pluginId, visible)
                .putInt("accent_" + pluginId, accentColor)
                .putFloat("radius_" + pluginId, cornerRadiusDp)
                .apply();
    }

    public void resetCardOverrides(String pluginId) {
        SharedPreferences sp = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        sp.edit()
                .remove("span_" + pluginId)
                .remove("style_" + pluginId)
                .remove("vis_" + pluginId)
                .remove("accent_" + pluginId)
                .remove("radius_" + pluginId)
                .apply();
    }

    // ==================== v7.0 声明式配置读写 ====================

    public JSONObject getPluginConfigJson(LiteFerryPlugin plugin) {
        JSONObject result = new JSONObject();
        if (plugin == null) return result;
        SharedPreferences sp = appContext.getSharedPreferences(PREF_CONFIG, Context.MODE_PRIVATE);
        String raw = sp.getString("cfg_" + plugin.id, null);
        JSONObject saved = new JSONObject();
        if (raw != null && !raw.isEmpty()) {
            try {
                saved = new JSONObject(raw);
            } catch (Throwable ignored) {}
        }
        // 先填充 schema 默认值，再覆盖用户保存值
        for (PluginSchemaField.ConfigField f : plugin.configSchema) {
            try {
                if (saved.has(f.key)) {
                    result.put(f.key, saved.get(f.key));
                } else {
                    result.put(f.key, parseTypedValue(f.type, f.defaultValue));
                }
            } catch (Throwable ignored) {}
        }
        // 也保留用户通过 SDK 动态写入的额外键
        try {
            java.util.Iterator<String> it = saved.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (!result.has(k)) {
                    result.put(k, saved.get(k));
                }
            }
        } catch (Throwable ignored) {}
        return result;
    }

    public void savePluginConfig(LiteFerryPlugin plugin, JSONObject newConfig) {
        if (plugin == null || newConfig == null) return;
        SharedPreferences sp = appContext.getSharedPreferences(PREF_CONFIG, Context.MODE_PRIVATE);
        sp.edit().putString("cfg_" + plugin.id, newConfig.toString()).apply();
        JSONObject ev = new JSONObject();
        try {
            ev.put("pluginId", plugin.id);
            ev.put("config", newConfig);
        } catch (Throwable ignored) {}
        PluginEventBus.getInstance().emit("config.changed", plugin.id, ev);
    }

    public void setPluginConfigKey(LiteFerryPlugin plugin, String key, Object value) {
        if (plugin == null || key == null || key.trim().isEmpty()) return;
        JSONObject cur = getPluginConfigJson(plugin);
        try {
            cur.put(key.trim(), value);
        } catch (Throwable ignored) {}
        savePluginConfig(plugin, cur);
    }

    public void resetPluginConfig(String pluginId) {
        if (pluginId == null || pluginId.isEmpty()) return;
        SharedPreferences sp = appContext.getSharedPreferences(PREF_CONFIG, Context.MODE_PRIVATE);
        sp.edit().remove("cfg_" + pluginId).apply();
        JSONObject ev = new JSONObject();
        try {
            ev.put("pluginId", pluginId);
            ev.put("reset", true);
        } catch (Throwable ignored) {}
        PluginEventBus.getInstance().emit("config.changed", pluginId, ev);
    }

    public static Object parseTypedValue(String type, String raw) {
        if ("boolean".equals(type)) {
            return "true".equalsIgnoreCase(raw) || "1".equals(raw);
        }
        if ("number".equals(type)) {
            try {
                if (raw != null && raw.contains(".")) return Double.parseDouble(raw.trim());
                return Integer.parseInt(raw != null ? raw.trim() : "0");
            } catch (Throwable ignored) {
                return 0;
            }
        }
        return raw != null ? raw : "";
    }

    // ==================== v7.0 局域网 HTTP 挂载信息 & UI 槽位 ====================

    public JSONObject getHttpMountInfoJson(LiteFerryPlugin plugin) {
        JSONObject obj = new JSONObject();
        try {
            boolean enabled = plugin != null && plugin.hasHttpRoute();
            boolean serverRunning = LanShareService.isRunning;
            ConfigStore store = new ConfigStore(appContext);
            int port = store.getConfig().port;
            List<String> ips = NetworkUtils.getLanIpAddresses(appContext);
            String ip = ips.isEmpty() ? "127.0.0.1" : ips.get(0);
            String path = plugin != null ? ("/p/" + plugin.id + "/") : "/";
            String baseUrl = "http://" + ip + ":" + port + path;

            obj.put("declared", enabled);
            obj.put("serverRunning", serverRunning);
            obj.put("mounted", enabled && serverRunning);
            obj.put("port", port);
            obj.put("path", path);
            obj.put("baseUrl", baseUrl);
            obj.put("metaUrl", baseUrl + "api/meta");
            obj.put("eventsUrl", baseUrl + "api/events");
            obj.put("kvUrl", baseUrl + "api/kv");
            obj.put("allowLanKv", plugin != null && plugin.httpRouteSpec != null && plugin.httpRouteSpec.allowLanKv);
            obj.put("exposeEvents", plugin != null && plugin.httpRouteSpec != null && plugin.httpRouteSpec.exposeEvents);
            JSONArray allUrls = new JSONArray();
            for (String addr : ips) {
                allUrls.put("http://" + addr + ":" + port + path);
            }
            obj.put("urls", allUrls);
        } catch (Throwable ignored) {}
        return obj;
    }

    public List<DeclaredSlotEntry> getDeclaredSlots(String slotName) {
        List<DeclaredSlotEntry> out = new ArrayList<>();
        if (slotName == null || slotName.isEmpty()) return out;
        for (LiteFerryPlugin p : getExternalPlugins()) {
            if (p.cardSpec != null && !p.cardSpec.visible) continue;
            for (PluginSchemaField.SlotSpec s : p.slots) {
                if (slotName.equals(s.slot)) {
                    out.add(new DeclaredSlotEntry(p, s));
                }
            }
        }
        return out;
    }

    public JSONObject getServiceRegistryStatusJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("sdkVersion", "9.3.5");
            JSONObject services = new JSONObject();
            services.put("engine", true);
            services.put("network", true);
            services.put("files", true);
            services.put("notes", true);
            services.put("storage", true);
            services.put("config", true);
            services.put("events", true);
            services.put("http", LanShareService.isRunning);
            services.put("ui", true);
            obj.put("services", services);
            obj.put("eventListeners", PluginEventBus.getInstance().getListenerCount());
            obj.put("externalPlugins", getExternalPlugins().size());
        } catch (Throwable ignored) {}
        return obj;
    }

    private PluginCardSpec applySavedOverrides(String pluginId, PluginCardSpec def) {
        SharedPreferences sp = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        String spanKey = sp.getString("span_" + pluginId, null);
        String styleKey = sp.getString("style_" + pluginId, null);
        boolean hasVis = sp.contains("vis_" + pluginId);
        boolean hasAccent = sp.contains("accent_" + pluginId);
        boolean hasRadius = sp.contains("radius_" + pluginId);

        PluginCardSpec.Span span = spanKey != null ? PluginCardSpec.Span.fromKey(spanKey, def.span) : def.span;
        PluginCardSpec.SurfaceStyle style = styleKey != null ? PluginCardSpec.SurfaceStyle.fromKey(styleKey, def.surfaceStyle) : def.surfaceStyle;
        boolean vis = hasVis ? sp.getBoolean("vis_" + pluginId, def.visible) : def.visible;
        int accent = hasAccent ? sp.getInt("accent_" + pluginId, def.accentColor) : def.accentColor;
        float radius = hasRadius ? sp.getFloat("radius_" + pluginId, def.cornerRadiusDp) : def.cornerRadiusDp;
        return def.withOverrides(span, style, vis, accent, radius);
    }

    private static File findManifestFile(File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        File mf = new File(dir, "manifest.json");
        if (mf.isFile()) return mf;
        File pf = new File(dir, "plugin.json");
        if (pf.isFile()) return pf;
        return null;
    }

    private LiteFerryPlugin loadPluginFromDir(File dir) {
        File manifestFile = findManifestFile(dir);
        if (manifestFile == null) return null;
        try {
            String raw = readTextFile(manifestFile);
            JSONObject json = new JSONObject(raw);
            String id = json.optString("id", "").trim();
            String name = json.optString("name", "").trim();
            if (id.isEmpty() || name.isEmpty()) return null;
            String version = json.optString("version", "1.0.0").trim();
            String author = json.optString("author", "第三方开发者").trim();
            String summary = json.optString("summary", "").trim();
            String entry = json.optString("entry", "index.html").trim();
            if (entry.isEmpty() || entry.contains("..")) entry = "index.html";
            File entryFile = new File(dir, entry);
            if (!entryFile.exists() || !entryFile.isFile()) return null;

            List<String> tags = parseStringArray(json.optJSONArray("tags"), 8);
            List<String> injectServices = parseStringArray(json.optJSONArray("inject"), 64);
            List<String> hookEvents = parseStringArray(json.optJSONArray("hooks"), 64);
            List<PluginSchemaField.ConfigField> configSchema = PluginSchemaField.ConfigField.parseList(json.optJSONArray("configSchema"));
            List<PluginSchemaField.SlotSpec> slots = PluginSchemaField.SlotSpec.parseList(json.optJSONArray("slots"));
            PluginSchemaField.HttpRouteSpec httpSpec = PluginSchemaField.HttpRouteSpec.fromJson(json.optJSONObject("httpRoutes"));

            PluginCardSpec fallback = new PluginCardSpec(
                    PluginCardSpec.Span.SPAN_2X1,
                    PluginCardSpec.SurfaceStyle.ACCENT_TINT,
                    22f,
                    0xFF2563EB,
                    "外部插件",
                    true
            );
            PluginCardSpec card = PluginCardSpec.fromJson(json.optJSONObject("card"), fallback);
            return new LiteFerryPlugin(id, name, version, author, summary, false, dir, entry, tags, card,
                    injectServices, hookEvents, configSchema, slots, httpSpec);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<String> parseStringArray(JSONArray arr, int max) {
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length() && i < max; i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    public LiteFerryPlugin installBuiltInSamplePlugin() throws Exception {
        InputStream in = appContext.getAssets().open(SAMPLE_ASSET_PATH);
        try {
            return installLfpFromStream(in);
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    public LiteFerryPlugin installLfpFromUri(Uri uri) throws Exception {
        if (uri == null) throw new IllegalArgumentException("未选择插件文件");
        InputStream in = appContext.getContentResolver().openInputStream(uri);
        if (in == null) throw new IllegalArgumentException("无法读取所选插件文件");
        try {
            return installLfpFromStream(in);
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    public LiteFerryPlugin installLfpFromStream(InputStream in) throws Exception {
        File tempDir = new File(appContext.getCacheDir(), "lfp_stage_" + System.currentTimeMillis());
        if (!tempDir.mkdirs()) {
            throw new IllegalStateException("无法创建插件临时解压目录");
        }
        try {
            String tempCanonical = tempDir.getCanonicalPath() + File.separator;
            long totalBytes = 0L;
            byte[] buf = new byte[8192];
            ZipInputStream zis = new ZipInputStream(new BufferedInputStream(in));
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String entryName = entry.getName();
                if (entryName == null || entryName.trim().isEmpty()) continue;
                File outFile = new File(tempDir, entryName);
                String outCanonical = outFile.getCanonicalPath();
                if (!outCanonical.startsWith(tempCanonical)) {
                    throw new SecurityException("插件包含非法路径（Zip-Slip 已拦截）");
                }
                if (entry.isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    outFile.mkdirs();
                } else {
                    File parent = outFile.getParentFile();
                    if (parent != null && !parent.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        parent.mkdirs();
                    }
                    FileOutputStream fos = new FileOutputStream(outFile);
                    try {
                        int len;
                        while ((len = zis.read(buf)) > 0) {
                            totalBytes += len;
                            if (totalBytes > MAX_UNPACKED_BYTES) {
                                throw new IllegalStateException("插件包解压体积超过 32 MB 限制");
                            }
                            fos.write(buf, 0, len);
                        }
                    } finally {
                        try { fos.close(); } catch (Throwable ignored) {}
                    }
                }
                zis.closeEntry();
            }

            File manifestRoot = locateManifestRoot(tempDir);
            if (manifestRoot == null) {
                throw new IllegalArgumentException("插件包缺少有效的 manifest.json / plugin.json 清单文件");
            }
            LiteFerryPlugin parsed = loadPluginFromDir(manifestRoot);
            if (parsed == null) {
                throw new IllegalArgumentException("manifest.json / plugin.json 格式无效或缺少入口 HTML 文件");
            }
            if (parsed.id.startsWith("core.")) {
                throw new IllegalArgumentException("外部插件 ID 不能以 core. 保留前缀开头");
            }

            String safeFolder = sanitizeId(parsed.id);
            File finalDir = new File(getPluginsRootDir(), safeFolder);
            if (finalDir.exists()) {
                deleteRecursive(finalDir);
            }
            copyRecursive(manifestRoot, finalDir);
            LiteFerryPlugin installed = loadPluginFromDir(finalDir);
            if (installed == null) {
                throw new IllegalStateException("插件安装校验失败");
            }
            installed.cardSpec = applySavedOverrides(installed.id, installed.defaultCardSpec);

            JSONObject ev = new JSONObject();
            try {
                ev.put("id", installed.id);
                ev.put("name", installed.name);
                ev.put("version", installed.version);
            } catch (Throwable ignored) {}
            PluginEventBus.getInstance().emit("plugin.installed", "host", ev);
            return installed;
        } finally {
            deleteRecursive(tempDir);
        }
    }

    public boolean uninstallExternalPlugin(String pluginId) {
        if (pluginId == null || pluginId.startsWith("core.")) return false;
        LiteFerryPlugin target = findPluginById(pluginId);
        if (target == null || target.builtIn || target.installDir == null) return false;
        boolean ok = deleteRecursive(target.installDir);
        resetCardOverrides(pluginId);
        resetPluginConfig(pluginId);
        bridge.kvClear(pluginId);
        if (ok) {
            JSONObject ev = new JSONObject();
            try { ev.put("id", pluginId); } catch (Throwable ignored) {}
            PluginEventBus.getInstance().emit("plugin.uninstalled", "host", ev);
        }
        return ok;
    }

    public void launchPlugin(Activity activity, LiteFerryPlugin plugin) {
        launchPlugin(activity, plugin, null);
    }

    public void launchPlugin(Activity activity, LiteFerryPlugin plugin, String slotAction) {
        if (activity == null || plugin == null) return;
        PredictiveBackHelper.captureLauncherBackdrop(activity);
        if (plugin.builtIn) {
            bridge.openBuiltInPlugin(activity, plugin.id);
            return;
        }
        Intent intent = new Intent(activity, PluginHostActivity.class);
        intent.putExtra(PluginHostActivity.EXTRA_PLUGIN_ID, plugin.id);
        if (slotAction != null && !slotAction.isEmpty()) {
            intent.putExtra(PluginHostActivity.EXTRA_SLOT_ACTION, slotAction);
        }
        activity.startActivity(intent);
    }

    public boolean handleDeepLink(Activity activity, Uri data) {
        if (activity == null || data == null) return false;
        if (!"liteferry".equalsIgnoreCase(data.getScheme())) return false;
        String host = data.getHost() != null ? data.getHost().toLowerCase() : "";
        if ("center".equals(host) || "plugins".equals(host)) {
            PredictiveBackHelper.captureLauncherBackdrop(activity);
            activity.startActivity(new Intent(activity, PluginCenterActivity.class));
            return true;
        }
        if ("transfer".equals(host)) {
            bridge.openBuiltInPlugin(activity, ID_FAST_TRANSFER);
            return true;
        }
        if ("nas".equals(host)) {
            bridge.openBuiltInPlugin(activity, ID_POCKET_NAS);
            return true;
        }
        if ("tunnel".equals(host)) {
            int port = 0;
            try {
                String p = data.getQueryParameter("port");
                if (p != null) port = Integer.parseInt(p);
            } catch (Throwable ignored) {}
            bridge.openTunnelForPort(activity, port);
            return true;
        }
        if ("plugin".equals(host)) {
            String path = data.getPath();
            String pluginId = path != null ? path.replaceFirst("^/+", "").trim() : "";
            if (!pluginId.isEmpty()) {
                LiteFerryPlugin target = findPluginById(pluginId);
                if (target != null) {
                    launchPlugin(activity, target, data.getQueryParameter("action"));
                    return true;
                } else {
                    Toast.makeText(activity, "未安装插件：" + pluginId, Toast.LENGTH_SHORT).show();
                    return true;
                }
            }
        }
        return false;
    }

    private File locateManifestRoot(File dir) {
        if (findManifestFile(dir) != null) return dir;
        File[] children = dir.listFiles();
        if (children != null && children.length == 1 && children[0].isDirectory()) {
            if (findManifestFile(children[0]) != null) return children[0];
        }
        return null;
    }

    private static String sanitizeId(String id) {
        return id.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static String readTextFile(File f) throws Exception {
        FileInputStream fis = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { fis.close(); } catch (Throwable ignored) {}
        }
    }

    private static void copyRecursive(File src, File dst) throws Exception {
        if (src.isDirectory()) {
            if (!dst.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dst.mkdirs();
            }
            File[] files = src.listFiles();
            if (files != null) {
                for (File child : files) {
                    copyRecursive(child, new File(dst, child.getName()));
                }
            }
        } else {
            FileInputStream in = new FileInputStream(src);
            FileOutputStream out = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
                try { out.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) return true;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        return f.delete();
    }
}
