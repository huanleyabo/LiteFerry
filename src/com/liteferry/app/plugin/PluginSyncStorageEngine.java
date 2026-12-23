package com.liteferry.app.plugin;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.StatFs;
import android.util.Base64;

import com.liteferry.app.ConfigStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 轻渡 v9.1 文件夹双向/单向同步引擎（LiteFerry.sync.*）+ 远程存储提供者扩展（LiteFerry.remoteStorage.*）：
 * - sync: create / compare / preview / start / pause / history
 * - remoteStorage: providers / registerProvider / connect / disconnect / search / quota
 */
public class PluginSyncStorageEngine {

    private static final String PREF_SYNC = "liteferry_sync_v9";
    private static volatile PluginSyncStorageEngine instance;

    private final Context appContext;
    private final ConcurrentHashMap<String, AtomicBoolean> pauseFlags = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, JSONObject> connections = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, JSONObject> customProviders = new ConcurrentHashMap<>();

    private PluginSyncStorageEngine(Context ctx) {
        this.appContext = ctx.getApplicationContext();
    }

    public static PluginSyncStorageEngine getInstance(Context ctx) {
        if (instance == null) {
            synchronized (PluginSyncStorageEngine.class) {
                if (instance == null) instance = new PluginSyncStorageEngine(ctx);
            }
        }
        return instance;
    }

    // ==================== 1. Sync Engine ====================

    private SharedPreferences sp() {
        return appContext.getSharedPreferences(PREF_SYNC, Context.MODE_PRIVATE);
    }

    private synchronized JSONArray loadTasks() {
        try { return new JSONArray(sp().getString("tasks", "[]")); }
        catch (Throwable ignored) { return new JSONArray(); }
    }

    private synchronized void saveTasks(JSONArray arr) {
        sp().edit().putString("tasks", arr.toString()).apply();
    }

    private synchronized void appendHistory(JSONObject rec) {
        try {
            JSONArray hist = new JSONArray(sp().getString("history", "[]"));
            JSONArray next = new JSONArray();
            next.put(rec);
            for (int i = 0; i < Math.min(hist.length(), 39); i++) next.put(hist.get(i));
            sp().edit().putString("history", next.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public synchronized String createSyncJson(String specJson) {
        JSONObject out = new JSONObject();
        try {
            JSONObject spec = new JSONObject(specJson != null ? specJson : "{}");
            String id = spec.optString("id", "").trim();
            if (id.isEmpty()) id = "sync_" + System.currentTimeMillis();
            spec.put("id", id);
            if (!spec.has("name")) spec.put("name", "同步任务 " + id);
            if (!spec.has("mode")) spec.put("mode", "backup"); // backup | mirror
            JSONArray arr = loadTasks();
            JSONArray next = new JSONArray();
            boolean replaced = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it != null && id.equals(it.optString("id"))) { next.put(spec); replaced = true; }
                else if (it != null) next.put(it);
            }
            if (!replaced) next.put(spec);
            saveTasks(next);
            out.put("ok", true);
            out.put("task", spec);
            out.put("tasks", next);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private JSONObject findTask(String taskId) {
        JSONArray arr = loadTasks();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it != null && taskId != null && taskId.equals(it.optString("id"))) return it;
        }
        return null;
    }

    public String compareOrPreviewJson(String taskId) {
        JSONObject out = new JSONObject();
        try {
            JSONObject task = findTask(taskId);
            if (task == null) throw new IllegalArgumentException("同步任务不存在");
            File srcDir = PluginFileProEngine.resolveSafe(appContext, task.optString("sourceDir", ""));
            File dstDir = PluginFileProEngine.resolveSafe(appContext, task.optString("targetDir", ""));
            String mode = task.optString("mode", "backup");

            Map<String, File> srcMap = new HashMap<>();
            Map<String, File> dstMap = new HashMap<>();
            if (srcDir.exists()) scanRelMap(srcDir, "", srcMap);
            if (dstDir.exists()) scanRelMap(dstDir, "", dstMap);

            JSONArray toCopy = new JSONArray();
            JSONArray toUpdate = new JSONArray();
            JSONArray toDelete = new JSONArray();
            int unchanged = 0;

            for (Map.Entry<String, File> e : srcMap.entrySet()) {
                File df = dstMap.get(e.getKey());
                if (df == null) {
                    toCopy.put(e.getKey());
                } else if (df.length() != e.getValue().length() || e.getValue().lastModified() > df.lastModified() + 2000L) {
                    toUpdate.put(e.getKey());
                } else {
                    unchanged++;
                }
            }
            if ("mirror".equals(mode)) {
                for (String rel : dstMap.keySet()) {
                    if (!srcMap.containsKey(rel)) toDelete.put(rel);
                }
            }
            out.put("ok", true);
            out.put("taskId", taskId);
            out.put("toCopy", toCopy);
            out.put("toUpdate", toUpdate);
            out.put("toDelete", toDelete);
            out.put("unchangedCount", unchanged);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String startSyncJson(String taskId) {
        JSONObject out = new JSONObject();
        long start = System.currentTimeMillis();
        try {
            JSONObject task = findTask(taskId);
            if (task == null) throw new IllegalArgumentException("同步任务不存在");
            AtomicBoolean pause = pauseFlags.computeIfAbsent(taskId, k -> new AtomicBoolean(false));
            pause.set(false);

            JSONObject plan = new JSONObject(compareOrPreviewJson(taskId));
            if (!plan.optBoolean("ok")) return plan.toString();

            // v9.3 P2：支持多设备远端轻渡 HTTP 节点拉取同步（配置 remoteUrl 时生效）
            String remoteUrl = task.optString("remoteUrl", "").trim();
            if (!remoteUrl.isEmpty()) {
                return runRemoteMultiDeviceSync(task, remoteUrl, pause, start);
            }

            File srcDir = PluginFileProEngine.resolveSafe(appContext, task.optString("sourceDir", ""));
            File dstDir = PluginFileProEngine.resolveSafe(appContext, task.optString("targetDir", ""));
            if (!dstDir.exists()) dstDir.mkdirs();

            int copied = 0, updated = 0, deleted = 0;
            int totalOps = (plan.optJSONArray("toCopy") != null ? plan.optJSONArray("toCopy").length() : 0)
                    + (plan.optJSONArray("toUpdate") != null ? plan.optJSONArray("toUpdate").length() : 0);
            JSONArray toCopy = plan.optJSONArray("toCopy");
            JSONArray toUpdate = plan.optJSONArray("toUpdate");
            JSONArray toDelete = plan.optJSONArray("toDelete");

            if (toCopy != null) {
                for (int i = 0; i < toCopy.length(); i++) {
                    if (pause.get()) break;
                    copySingle(new File(srcDir, toCopy.getString(i)), new File(dstDir, toCopy.getString(i)));
                    copied++;
                    emitSyncProgress(taskId, copied + updated, Math.max(1, totalOps), "running");
                }
            }
            if (toUpdate != null && !pause.get()) {
                for (int i = 0; i < toUpdate.length(); i++) {
                    if (pause.get()) break;
                    copySingle(new File(srcDir, toUpdate.getString(i)), new File(dstDir, toUpdate.getString(i)));
                    updated++;
                }
            }
            if (toDelete != null && !pause.get()) {
                for (int i = 0; i < toDelete.length(); i++) {
                    if (pause.get()) break;
                    File f = new File(dstDir, toDelete.getString(i));
                    if (f.exists() && f.delete()) deleted++;
                }
            }

            JSONObject rec = new JSONObject();
            rec.put("taskId", taskId);
            rec.put("name", task.optString("name", taskId));
            rec.put("time", System.currentTimeMillis());
            rec.put("paused", pause.get());
            rec.put("copied", copied);
            rec.put("updated", updated);
            rec.put("deleted", deleted);
            rec.put("durationMs", System.currentTimeMillis() - start);
            appendHistory(rec);
            PluginEventBus.getInstance().emit("sync.completed", "sync_engine", rec);

            out.put("ok", true);
            out.put("result", rec);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String pauseSyncJson(String taskId) {
        AtomicBoolean f = pauseFlags.get(taskId);
        if (f != null) f.set(true);
        JSONObject out = new JSONObject();
        try { out.put("ok", true); out.put("taskId", taskId); } catch (Throwable ignored) {}
        return out.toString();
    }

    public String historySyncJson(int limit) {
        JSONObject out = new JSONObject();
        try {
            JSONArray hist = new JSONArray(sp().getString("history", "[]"));
            JSONArray sliced = new JSONArray();
            int max = Math.max(1, Math.min(limit <= 0 ? 20 : limit, hist.length()));
            for (int i = 0; i < max; i++) sliced.put(hist.get(i));
            out.put("ok", true);
            out.put("tasks", loadTasks());
            out.put("history", sliced);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private static void scanRelMap(File dir, String prefix, Map<String, File> map) {
        File[] cs = dir.listFiles();
        if (cs == null) return;
        for (File f : cs) {
            String rel = prefix.isEmpty() ? f.getName() : (prefix + "/" + f.getName());
            if (f.isDirectory()) scanRelMap(f, rel, map);
            else if (f.isFile()) map.put(rel, f);
        }
    }

    private static void copySingle(File src, File dst) throws Exception {
        File p = dst.getParentFile();
        if (p != null && !p.exists()) p.mkdirs();
        try (FileInputStream fis = new FileInputStream(src); FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
        }
        dst.setLastModified(src.lastModified());
    }

    // ==================== 2. Remote Storage Providers ====================

    public String listProvidersJson() {
        JSONObject out = new JSONObject();
        JSONArray arr = new JSONArray();
        try {
            arr.put(new JSONObject().put("id", "local_shared").put("name", "轻渡共享存储").put("builtin", true));
            arr.put(new JSONObject().put("id", "webdav").put("name", "WebDAV 远程存储").put("builtin", true));
            arr.put(new JSONObject().put("id", "http_remote").put("name", "HTTP 远程文件源").put("builtin", true));
            for (JSONObject cp : customProviders.values()) arr.put(cp);
            out.put("ok", true);
            out.put("providers", arr);
            out.put("activeConnections", connections.size());
        } catch (Throwable ignored) {}
        return out.toString();
    }

    public String registerProviderJson(String specJson) {
        JSONObject out = new JSONObject();
        try {
            JSONObject spec = new JSONObject(specJson != null ? specJson : "{}");
            String id = spec.optString("id", "").trim();
            if (id.isEmpty()) throw new IllegalArgumentException("提供者 id 不能为空");
            spec.put("builtin", false);
            customProviders.put(id, spec);
            out.put("ok", true);
            out.put("provider", spec);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String connectStorageJson(String configJson) {
        JSONObject out = new JSONObject();
        try {
            JSONObject cfg = new JSONObject(configJson != null ? configJson : "{}");
            String provider = cfg.optString("provider", "local_shared");
            String url = cfg.optString("url", "").trim();
            String user = cfg.optString("username", "");
            String pass = cfg.optString("password", "");
            if ("webdav".equals(provider)) {
                if (url.isEmpty()) throw new IllegalArgumentException("WebDAV 地址不能为空");
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setRequestMethod("OPTIONS");
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                if (!user.isEmpty()) {
                    String auth = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                    conn.setRequestProperty("Authorization", "Basic " + auth);
                }
                int code = conn.getResponseCode();
                conn.disconnect();
                if (code >= 400 && code != 405) throw new IllegalStateException("WebDAV 连接失败: HTTP " + code);
            }
            String connId = "conn_" + System.currentTimeMillis();
            cfg.put("connectionId", connId);
            cfg.put("connectedAt", System.currentTimeMillis());
            connections.put(connId, cfg);
            out.put("ok", true);
            out.put("connectionId", connId);
            out.put("provider", provider);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String disconnectStorageJson(String connId) {
        boolean removed = connId != null && connections.remove(connId) != null;
        JSONObject out = new JSONObject();
        try { out.put("ok", removed); out.put("connectionId", connId); } catch (Throwable ignored) {}
        return out.toString();
    }

    public String searchStorageJson(String connId, String keyword) {
        JSONObject out = new JSONObject();
        try {
            JSONObject cfg = connId != null ? connections.get(connId) : null;
            String provider = cfg != null ? cfg.optString("provider", "local_shared") : "local_shared";
            if ("local_shared".equals(provider)) {
                File base = new ConfigStore(appContext).getSharedDir();
                String baseCanon = base.getCanonicalPath();
                String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
                JSONArray items = new JSONArray();
                searchFileNames(base, baseCanon, kw, items, 100);
                out.put("ok", true);
                out.put("provider", provider);
                out.put("items", items);
            } else {
                out.put("ok", true);
                out.put("provider", provider);
                out.put("items", new JSONArray());
                out.put("note", "远程存储连接已就绪，请通过 http.request/PROPFIND 自定义查询");
            }
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String quotaStorageJson(String connId) {
        JSONObject out = new JSONObject();
        try {
            File base = new ConfigStore(appContext).getSharedDir();
            StatFs sf = new StatFs(base.getAbsolutePath());
            long total = sf.getTotalBytes();
            long avail = sf.getAvailableBytes();
            out.put("ok", true);
            out.put("connectionId", connId != null ? connId : "local_shared");
            out.put("totalBytes", total);
            out.put("availableBytes", avail);
            out.put("usedBytes", Math.max(0, total - avail));
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private static void searchFileNames(File dir, String baseCanon, String kw, JSONArray out, int limit) {
        if (out.length() >= limit) return;
        File[] cs = dir.listFiles();
        if (cs == null) return;
        for (File f : cs) {
            if (out.length() >= limit) return;
            if (kw.isEmpty() || f.getName().toLowerCase(Locale.ROOT).contains(kw)) {
                try {
                    String canon = f.getCanonicalPath();
                    String rel = canon.startsWith(baseCanon + File.separator)
                            ? canon.substring(baseCanon.length() + 1).replace("\\", "/")
                            : f.getName();
                    out.put(new JSONObject().put("name", f.getName()).put("path", rel).put("isDir", f.isDirectory()).put("size", f.length()));
                } catch (Throwable ignored) {}
            }
            if (f.isDirectory()) searchFileNames(f, baseCanon, kw, out, limit);
        }
    }

    private void emitSyncProgress(String taskId, int done, int total, String status) {
        try {
            JSONObject pev = new JSONObject();
            pev.put("taskId", taskId);
            pev.put("type", "sync");
            pev.put("status", status);
            pev.put("transferred", done);
            pev.put("total", total);
            pev.put("percent", total > 0 ? Math.min(100, done * 100 / total) : 100);
            PluginEventBus.getInstance().emit("task.progress", "sync_engine", pev);
        } catch (Throwable ignored) {}
    }

    private String runRemoteMultiDeviceSync(JSONObject task, String remoteUrl, AtomicBoolean pause, long start) {
        JSONObject out = new JSONObject();
        try {
            String taskId = task.optString("id", "sync_remote");
            String baseUrl = remoteUrl.endsWith("/") ? remoteUrl.substring(0, remoteUrl.length() - 1) : remoteUrl;
            String token = task.optString("token", "").trim();
            File dstDir = PluginFileProEngine.resolveSafe(appContext, task.optString("targetDir", "远端同步"));
            if (!dstDir.exists()) dstDir.mkdirs();

            HttpURLConnection listConn = (HttpURLConnection) new URL(baseUrl + "/api/files").openConnection();
            listConn.setRequestMethod("GET");
            listConn.setConnectTimeout(8000);
            listConn.setReadTimeout(12000);
            if (!token.isEmpty()) listConn.setRequestProperty("X-LiteFerry-Token", token);
            int code = listConn.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("远端设备列举失败: HTTP " + code);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream is = listConn.getInputStream()) {
                byte[] b = new byte[8192];
                int n;
                while ((n = is.read(b)) > 0) bos.write(b, 0, n);
            }
            listConn.disconnect();

            JSONObject resp = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            JSONArray files = resp.optJSONArray("files");
            if (files == null) files = resp.optJSONArray("items");
            int pulled = 0, skipped = 0;
            int total = files != null ? files.length() : 0;
            if (files != null) {
                for (int i = 0; i < files.length(); i++) {
                    if (pause.get()) break;
                    JSONObject item = files.optJSONObject(i);
                    if (item == null || item.optBoolean("isDir", false) || item.optBoolean("is_dir", false)) continue;
                    String rel = item.optString("relPath", item.optString("path", item.optString("name", "")));
                    if (rel.isEmpty() || rel.contains("..")) continue;
                    long rSize = item.optLong("size", -1);
                    File localFile = new File(dstDir, rel);
                    if (localFile.exists() && rSize >= 0 && localFile.length() == rSize) {
                        skipped++;
                        continue;
                    }
                    File parent = localFile.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    HttpURLConnection dl = (HttpURLConnection) new URL(baseUrl + "/download/" + android.net.Uri.encode(rel, "/")).openConnection();
                    dl.setConnectTimeout(8000);
                    dl.setReadTimeout(20000);
                    if (!token.isEmpty()) dl.setRequestProperty("X-LiteFerry-Token", token);
                    if (dl.getResponseCode() >= 200 && dl.getResponseCode() < 300) {
                        try (java.io.InputStream is = dl.getInputStream(); FileOutputStream fos = new FileOutputStream(localFile)) {
                            byte[] buf = new byte[32768];
                            int n;
                            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
                        }
                        pulled++;
                    }
                    dl.disconnect();
                    emitSyncProgress(taskId, i + 1, Math.max(1, total), "running");
                }
            }
            JSONObject rec = new JSONObject();
            rec.put("taskId", taskId);
            rec.put("name", task.optString("name", taskId));
            rec.put("remoteUrl", baseUrl);
            rec.put("time", System.currentTimeMillis());
            rec.put("paused", pause.get());
            rec.put("copied", pulled);
            rec.put("skipped", skipped);
            rec.put("durationMs", System.currentTimeMillis() - start);
            appendHistory(rec);
            emitSyncProgress(taskId, total, Math.max(1, total), "completed");
            PluginEventBus.getInstance().emit("sync.completed", "sync_engine", rec);
            out.put("ok", true);
            out.put("result", rec);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    /**
     * v9.3 P2：WebDAV PROPFIND 真实目录列举 + GET 下载 + PUT 上传
     */
    public String webdavListJson(String connId, String remoteSubPath) {
        JSONObject out = new JSONObject();
        HttpURLConnection conn = null;
        try {
            JSONObject cfg = connId != null ? connections.get(connId) : null;
            if (cfg == null) throw new IllegalArgumentException("远程存储连接不存在: " + connId);
            String baseUrl = cfg.optString("url", "").trim();
            String targetUrl = joinUrl(baseUrl, remoteSubPath);
            conn = (HttpURLConnection) new URL(targetUrl).openConnection();
            conn.setRequestMethod("PROPFIND");
            conn.setRequestProperty("Depth", "1");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            applyBasicAuth(conn, cfg);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("WebDAV PROPFIND 失败: HTTP " + code);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            String xml = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            JSONArray items = new JSONArray();
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<(?:[a-zA-Z0-9_-]+:)?href[^>]*>([^<]+)</(?:[a-zA-Z0-9_-]+:)?href>", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(xml);
            while (m.find()) {
                String href = m.group(1).trim();
                items.put(new JSONObject().put("href", href).put("isDir", href.endsWith("/")));
            }
            out.put("ok", true);
            out.put("url", targetUrl);
            out.put("count", items.length());
            out.put("items", items);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        } finally {
            if (conn != null) conn.disconnect();
        }
        return out.toString();
    }

    public String webdavTransferJson(String connId, String action, String remoteSubPath, String localRelPath) {
        JSONObject out = new JSONObject();
        HttpURLConnection conn = null;
        try {
            JSONObject cfg = connId != null ? connections.get(connId) : null;
            if (cfg == null) throw new IllegalArgumentException("远程存储连接不存在: " + connId);
            String targetUrl = joinUrl(cfg.optString("url", "").trim(), remoteSubPath);
            File localFile = PluginFileProEngine.resolveSafe(appContext, localRelPath);
            if ("upload".equalsIgnoreCase(action)) {
                if (!localFile.exists() || !localFile.isFile()) throw new IllegalArgumentException("本地文件不存在");
                conn = (HttpURLConnection) new URL(targetUrl).openConnection();
                conn.setRequestMethod("PUT");
                conn.setDoOutput(true);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(30000);
                applyBasicAuth(conn, cfg);
                try (FileInputStream fis = new FileInputStream(localFile); java.io.OutputStream os = conn.getOutputStream()) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
                }
                int code = conn.getResponseCode();
                out.put("ok", code >= 200 && code < 300);
                out.put("status", code);
                out.put("url", targetUrl);
                out.put("size", localFile.length());
            } else {
                conn = (HttpURLConnection) new URL(targetUrl).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(30000);
                applyBasicAuth(conn, cfg);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) throw new IllegalStateException("WebDAV 下载失败: HTTP " + code);
                File p = localFile.getParentFile();
                if (p != null && !p.exists()) p.mkdirs();
                long written = 0;
                try (java.io.InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(localFile)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = is.read(buf)) > 0) { fos.write(buf, 0, n); written += n; }
                }
                out.put("ok", true);
                out.put("path", localRelPath);
                out.put("size", written);
            }
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        } finally {
            if (conn != null) conn.disconnect();
        }
        return out.toString();
    }

    private static void applyBasicAuth(HttpURLConnection conn, JSONObject cfg) {
        String user = cfg.optString("username", "");
        String pass = cfg.optString("password", "");
        if (!user.isEmpty()) {
            String auth = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            conn.setRequestProperty("Authorization", "Basic " + auth);
        }
    }

    private static String joinUrl(String base, String sub) {
        String b = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        if (sub == null || sub.trim().isEmpty() || "/".equals(sub.trim())) return b + "/";
        String s = sub.trim().replaceFirst("^/+", "");
        return b + "/" + s;
    }
}
