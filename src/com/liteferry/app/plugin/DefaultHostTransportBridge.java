package com.liteferry.app.plugin;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.StatFs;
import android.widget.Toast;

import com.liteferry.app.ConfigStore;
import com.liteferry.app.LanShareService;
import com.liteferry.app.MainActivity;
import com.liteferry.app.NasActivity;
import com.liteferry.app.PredictiveBackHelper;
import com.liteferry.app.QrShareCardExporter;
import com.liteferry.app.ThemeManager;
import com.liteferry.app.TunnelActivity;
import com.liteferry.app.nas.NasService;
import com.liteferry.app.tunnel.CloudflaredService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 轻渡默认宿主传输桥接实现（v6.1 六大分类能力）。
 */
public class DefaultHostTransportBridge implements HostTransportBridge {

    private final Context appContext;
    private final ConfigStore configStore;

    public DefaultHostTransportBridge(Context context) {
        this.appContext = context.getApplicationContext();
        this.configStore = new ConfigStore(this.appContext);
    }

    @Override
    public String getHostVersion() {
        try {
            return appContext.getPackageManager()
                    .getPackageInfo(appContext.getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
            return "6.1.0";
        }
    }

    @Override
    public String getHostInfoJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("version", getHostVersion());
            obj.put("sdkApiLevel", 2);
            obj.put("androidSdk", Build.VERSION.SDK_INT);
            obj.put("deviceModel", Build.MANUFACTURER + " " + Build.MODEL);
            obj.put("packageName", appContext.getPackageName());
        } catch (Throwable ignored) {}
        return obj.toString();
    }

    // ==================== 1. Engine ====================

    @Override
    public String getEngineStatusJson() {
        JSONObject root = new JSONObject();
        try {
            String ip = getBestLocalIp();

            JSONObject ft = new JSONObject();
            ft.put("running", LanShareService.isRunning);
            ft.put("port", LanShareService.runningPort);
            ft.put("onlineUsers", LanShareService.getOnlineUserCount());
            ft.put("url", "http://" + ip + ":" + LanShareService.runningPort);
            root.put("fastTransfer", ft);

            JSONObject nas = new JSONObject();
            nas.put("running", NasService.isRunning);
            nas.put("http", NasService.activeHttp);
            nas.put("httpPort", NasService.activePort);
            nas.put("ftp", NasService.activeFtp);
            nas.put("ftpPort", NasService.activeFtpPort);
            nas.put("ftps", NasService.activeFtps);
            nas.put("ftpsPort", NasService.activeFtpsPort);
            nas.put("sftp", NasService.activeSftp);
            nas.put("sftpPort", NasService.activeSftpPort);
            nas.put("smb", NasService.activeSmb);
            nas.put("smbPort", NasService.activeSmbPort);
            nas.put("readOnly", NasService.activeReadOnly);
            nas.put("uploadBytes", NasService.totalUploadBytes.get());
            nas.put("downloadBytes", NasService.totalDownloadBytes.get());
            nas.put("url", "http://" + ip + ":" + NasService.activePort);
            root.put("pocketNas", nas);

            JSONObject tun = new JSONObject();
            tun.put("running", CloudflaredService.isServiceRunning());
            tun.put("mode", CloudflaredService.getRunningMode());
            tun.put("summary", CloudflaredService.getLastSummary());
            tun.put("tcpServerIp", CloudflaredService.LIVE_TCP_SERVER_IP);
            JSONObject liveUrls = new JSONObject();
            for (Map.Entry<String, String> e : CloudflaredService.LIVE_URLS.entrySet()) {
                liveUrls.put(e.getKey(), e.getValue());
            }
            tun.put("liveUrls", liveUrls);
            root.put("natTunnel", tun);
        } catch (Throwable ignored) {}
        return root.toString();
    }

    @Override
    public String setFastTransferEnabled(boolean enable) {
        JSONObject res = new JSONObject();
        try {
            Intent intent = new Intent(appContext, LanShareService.class);
            intent.setAction(enable ? LanShareService.ACTION_START : LanShareService.ACTION_STOP);
            if (enable && Build.VERSION.SDK_INT >= 26) {
                appContext.startForegroundService(intent);
            } else {
                appContext.startService(intent);
            }
            res.put("ok", true);
            res.put("requested", enable);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    @Override
    public String setPocketNasEnabled(boolean enable) {
        JSONObject res = new JSONObject();
        try {
            Intent intent = new Intent(appContext, NasService.class);
            intent.setAction(enable ? NasService.ACTION_START_PREFS : NasService.ACTION_STOP);
            if (enable && Build.VERSION.SDK_INT >= 26) {
                appContext.startForegroundService(intent);
            } else {
                appContext.startService(intent);
            }
            res.put("ok", true);
            res.put("requested", enable);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    @Override
    public void openTunnelForPort(Activity activity, int port) {
        if (activity == null || activity.isFinishing()) return;
        activity.runOnUiThread(() -> {
            PredictiveBackHelper.captureLauncherBackdrop(activity);
            Intent intent = new Intent(activity, TunnelActivity.class);
            if (port > 0 && port <= 65535) {
                intent.putExtra("plugin_target_port", port);
            }
            activity.startActivity(intent);
            if (port > 0 && port <= 65535) {
                showToast("已打开外网穿透并填入目标端口 :" + port);
            }
        });
    }

    @Override
    public void openBuiltInPlugin(Activity activity, String pluginId) {
        if (activity == null || activity.isFinishing() || pluginId == null) return;
        activity.runOnUiThread(() -> {
            Class<?> target = null;
            if (PluginManager.ID_FAST_TRANSFER.equals(pluginId)) {
                target = MainActivity.class;
            } else if (PluginManager.ID_POCKET_NAS.equals(pluginId)) {
                target = NasActivity.class;
            } else if (PluginManager.ID_NAT_TUNNEL.equals(pluginId)) {
                target = TunnelActivity.class;
            }
            if (target != null) {
                PredictiveBackHelper.captureLauncherBackdrop(activity);
                activity.startActivity(new Intent(activity, target));
            }
        });
    }

    // ==================== 2. Network ====================

    private String getBestLocalIp() {
        String bestIp = "127.0.0.1";
        int bestScore = -1;
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() != null ? ni.getName().toLowerCase() : "";
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip == null) continue;
                        int score = 10;
                        if (name.startsWith("wlan")) score = 100;
                        else if (name.startsWith("ap") || name.startsWith("swlan")) score = 90;
                        else if (name.startsWith("eth")) score = 80;
                        else if (name.startsWith("rndis") || name.startsWith("usb")) score = 70;
                        else if (name.startsWith("tun") || name.startsWith("rmnet")) score = 20;
                        if (score > bestScore) {
                            bestScore = score;
                            bestIp = ip;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return bestIp;
    }

    @Override
    public String getNetworkInfoJson() {
        JSONObject root = new JSONObject();
        JSONArray ifaces = new JSONArray();
        String bestIp = getBestLocalIp();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() != null ? ni.getName().toLowerCase() : "";
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip == null) continue;
                        JSONObject item = new JSONObject();
                        item.put("name", name);
                        item.put("ip", ip);
                        ifaces.put(item);
                    }
                }
            }
            root.put("localIp", bestIp);
            root.put("interfaces", ifaces);
            root.put("vpnActive", CloudflaredService.isVpnActive(appContext));
        } catch (Throwable ignored) {}
        return root.toString();
    }

    @Override
    public String checkTcpPortJson(String host, int port, int timeoutMs) {
        JSONObject res = new JSONObject();
        String h = (host == null || host.trim().isEmpty()) ? "127.0.0.1" : host.trim();
        int p = Math.max(1, Math.min(65535, port));
        int t = Math.max(100, Math.min(5000, timeoutMs > 0 ? timeoutMs : 800));
        long start = System.currentTimeMillis();
        Socket sock = new Socket();
        try {
            sock.connect(new InetSocketAddress(h, p), t);
            long latency = System.currentTimeMillis() - start;
            res.put("open", true);
            res.put("host", h);
            res.put("port", p);
            res.put("latencyMs", latency);
        } catch (Throwable ex) {
            try {
                res.put("open", false);
                res.put("host", h);
                res.put("port", p);
                res.put("error", ex.getMessage());
            } catch (Throwable ignored) {}
        } finally {
            try { sock.close(); } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    @Override
    public String scanSubnetPortsJson(int port, int timeoutMs) {
        JSONObject root = new JSONObject();
        JSONArray found = new JSONArray();
        String localIp = getBestLocalIp();
        int p = Math.max(1, Math.min(65535, port));
        int t = Math.max(80, Math.min(1200, timeoutMs > 0 ? timeoutMs : 220));
        try {
            root.put("localIp", localIp);
            root.put("port", p);
            String[] parts = localIp.split("\\.");
            if (parts.length != 4 || "127".equals(parts[0])) {
                root.put("devices", found);
                root.put("error", "当前未连接局域网 Wi-Fi 或热点");
                return root.toString();
            }
            final String prefix = parts[0] + "." + parts[1] + "." + parts[2] + ".";
            ExecutorService pool = Executors.newFixedThreadPool(32);
            List<Future<JSONObject>> futures = new ArrayList<>();
            for (int i = 1; i <= 254; i++) {
                final String targetIp = prefix + i;
                final boolean isSelf = targetIp.equals(localIp);
                futures.add(pool.submit(new Callable<JSONObject>() {
                    @Override
                    public JSONObject call() {
                        long s = System.currentTimeMillis();
                        Socket sock = new Socket();
                        try {
                            sock.connect(new InetSocketAddress(targetIp, p), t);
                            long ms = System.currentTimeMillis() - s;
                            JSONObject item = new JSONObject();
                            item.put("ip", targetIp);
                            item.put("port", p);
                            item.put("latencyMs", ms);
                            item.put("isSelf", isSelf);
                            item.put("url", "http://" + targetIp + ":" + p);
                            return item;
                        } catch (Throwable ignored) {
                            return null;
                        } finally {
                            try { sock.close(); } catch (Throwable ignored) {}
                        }
                    }
                }));
            }
            for (Future<JSONObject> f : futures) {
                try {
                    JSONObject obj = f.get();
                    if (obj != null) found.put(obj);
                } catch (Throwable ignored) {}
            }
            pool.shutdownNow();
            root.put("devices", found);
            root.put("count", found.length());
        } catch (Throwable ex) {
            try { root.put("error", ex.getMessage()); } catch (Throwable ignored) {}
        }
        return root.toString();
    }

    @Override
    public String httpFetchJson(String urlStr, String method, String headersJson, String body) {
        JSONObject res = new JSONObject();
        HttpURLConnection conn = null;
        try {
            if (urlStr == null || (!urlStr.startsWith("http://") && !urlStr.startsWith("https://"))) {
                throw new IllegalArgumentException("仅支持 http:// 或 https:// 地址");
            }
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            String m = (method == null || method.trim().isEmpty()) ? "GET" : method.trim().toUpperCase();
            conn.setRequestMethod(m);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            if (headersJson != null && !headersJson.trim().isEmpty()) {
                JSONObject hdrs = new JSONObject(headersJson);
                Iterator<String> it = hdrs.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    conn.setRequestProperty(k, hdrs.optString(k, ""));
                }
            }
            if (body != null && !body.isEmpty() && ("POST".equals(m) || "PUT".equals(m) || "PATCH".equals(m))) {
                conn.setDoOutput(true);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                OutputStream os = conn.getOutputStream();
                os.write(bytes);
                os.flush();
                os.close();
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            String respBody = "";
            if (is != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = is.read(buf)) > 0 && total < 512 * 1024) {
                    bos.write(buf, 0, n);
                    total += n;
                }
                is.close();
                respBody = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
            res.put("ok", code >= 200 && code < 300);
            res.put("status", code);
            res.put("body", respBody);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("status", 0);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        } finally {
            if (conn != null) conn.disconnect();
        }
        return res.toString();
    }

    // ==================== 3. Shared Files ====================

    private File resolveSafeSharedFile(String relPath) throws Exception {
        File base = configStore.getSharedDir();
        if (relPath == null || relPath.trim().isEmpty() || "/".equals(relPath.trim())) {
            return base;
        }
        String clean = relPath.trim().replace("\\", "/").replaceFirst("^/+", "");
        File target = new File(base, clean);
        String baseCanon = base.getCanonicalPath();
        String targetCanon = target.getCanonicalPath();
        if (!targetCanon.equals(baseCanon) && !targetCanon.startsWith(baseCanon + File.separator)) {
            throw new SecurityException("禁止访问共享目录之外的路径");
        }
        return target;
    }

    @Override
    public String getSharedStorageInfoJson() {
        JSONObject obj = new JSONObject();
        try {
            File base = configStore.getSharedDir();
            long[] stats = ConfigStore.collectRecursiveStats(base);
            StatFs sf = new StatFs(base.getAbsolutePath());
            long availBytes = sf.getAvailableBytes();
            long totalBytes = sf.getTotalBytes();
            obj.put("sharedPath", base.getAbsolutePath());
            obj.put("fileCount", stats[0]);
            obj.put("usedBytes", stats[1]);
            obj.put("deviceAvailableBytes", availBytes);
            obj.put("deviceTotalBytes", totalBytes);
        } catch (Throwable t) {
            try { obj.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return obj.toString();
    }

    @Override
    public String listSharedFilesJson(String subPath) {
        JSONObject root = new JSONObject();
        JSONArray items = new JSONArray();
        try {
            File dir = resolveSafeSharedFile(subPath);
            String ip = getBestLocalIp();
            int port = LanShareService.runningPort;
            File[] children = dir.listFiles();
            if (children != null) {
                Arrays.sort(children, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                        return Long.compare(b.lastModified(), a.lastModified());
                    }
                });
                String cleanSub = (subPath == null) ? "" : subPath.trim().replace("\\", "/").replaceAll("^/+|/+$", "");
                for (File f : children) {
                    JSONObject it = new JSONObject();
                    String rel = cleanSub.isEmpty() ? f.getName() : (cleanSub + "/" + f.getName());
                    it.put("name", f.getName());
                    it.put("path", rel);
                    it.put("isDir", f.isDirectory());
                    it.put("size", f.isDirectory() ? 0 : f.length());
                    it.put("lastModified", f.lastModified());
                    if (!f.isDirectory()) {
                        it.put("downloadUrl", "http://" + ip + ":" + port + "/download/" + URLEncoder.encode(rel, "UTF-8").replace("+", "%20").replace("%2F", "/"));
                    }
                    items.put(it);
                }
            }
            root.put("ok", true);
            root.put("items", items);
        } catch (Throwable t) {
            try {
                root.put("ok", false);
                root.put("error", t.getMessage());
                root.put("items", items);
            } catch (Throwable ignored) {}
        }
        return root.toString();
    }

    @Override
    public String readSharedTextJson(String relPath) {
        JSONObject res = new JSONObject();
        try {
            File f = resolveSafeSharedFile(relPath);
            if (!f.exists() || !f.isFile()) throw new IllegalArgumentException("文件不存在");
            if (f.length() > 512 * 1024) throw new IllegalArgumentException("文本文件超过 512 KB 读取限制");
            FileInputStream fis = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            fis.close();
            res.put("ok", true);
            res.put("content", new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    @Override
    public String writeSharedTextJson(String relPath, String content) {
        JSONObject res = new JSONObject();
        try {
            if (relPath == null || relPath.trim().isEmpty()) throw new IllegalArgumentException("文件名不能为空");
            File f = resolveSafeSharedFile(relPath);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            byte[] data = (content != null ? content : "").getBytes(StandardCharsets.UTF_8);
            if (data.length > 2 * 1024 * 1024) throw new IllegalArgumentException("单次写入超过 2 MB 限制");
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(data);
            fos.flush();
            fos.close();
            res.put("ok", true);
            res.put("path", relPath);
            res.put("size", data.length);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    @Override
    public String deleteSharedFileJson(String relPath) {
        JSONObject res = new JSONObject();
        try {
            File base = configStore.getSharedDir();
            File f = resolveSafeSharedFile(relPath);
            if (f.getCanonicalPath().equals(base.getCanonicalPath())) {
                throw new SecurityException("不能删除共享根目录");
            }
            boolean ok = f.exists() && deleteRecursive(f);
            res.put("ok", ok);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    private static boolean deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) deleteRecursive(c);
        }
        return f.delete();
    }

    // ==================== 4. Shared Notes ====================


    @Override
    public String mkdirSharedJson(String relPath) {
        JSONObject res = new JSONObject();
        try {
            if (relPath == null || relPath.trim().isEmpty()) throw new IllegalArgumentException("目录名不能为空");
            File target = resolveSafeSharedFile(relPath);
            boolean ok = target.exists() ? target.isDirectory() : target.mkdirs();
            res.put("ok", ok);
            res.put("path", relPath);
            if (!ok) res.put("error", "无法创建目录");
        } catch (Throwable t) {
            try { res.put("ok", false); res.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    @Override
    public String renameSharedJson(String relPath, String newName) {
        JSONObject res = new JSONObject();
        try {
            if (newName == null || newName.trim().isEmpty() || newName.contains("/") || newName.contains("\\")) {
                throw new IllegalArgumentException("无效的新名称");
            }
            File src = resolveSafeSharedFile(relPath);
            if (!src.exists()) throw new IllegalArgumentException("目标不存在");
            File dst = new File(src.getParentFile(), newName.trim());
            if (dst.exists()) throw new IllegalArgumentException("同名文件已存在");
            boolean ok = src.renameTo(dst);
            res.put("ok", ok);
            res.put("name", dst.getName());
            if (!ok) res.put("error", "重命名失败");
        } catch (Throwable t) {
            try { res.put("ok", false); res.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    @Override
    public String listNotesJson() {
        JSONObject res = new JSONObject();
        try {
            ConfigStore.NotesState st = configStore.getNotesState();
            res.put("ok", true);
            res.put("version", st.version);
            res.put("notes", st.items);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    @Override
    public String upsertNoteJson(String id, String title, String content) {
        JSONObject res = new JSONObject();
        try {
            ConfigStore.NotesState st = configStore.upsertNote(id, title, content, "plugin", "插件");
            res.put("ok", true);
            res.put("version", st.version);
            res.put("notes", st.items);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    @Override
    public String deleteNoteJson(String id) {
        JSONObject res = new JSONObject();
        try {
            ConfigStore.NotesState st = configStore.deleteNote(id);
            res.put("ok", true);
            res.put("version", st.version);
            res.put("notes", st.items);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    // ==================== 5. Plugin KV Storage ====================

    private SharedPreferences kvPrefs(String pluginId) {
        String safe = (pluginId == null ? "default" : pluginId).replaceAll("[^a-zA-Z0-9._-]", "_");
        return appContext.getSharedPreferences("lf_plugin_kv_" + safe, Context.MODE_PRIVATE);
    }

    @Override
    public String kvGet(String pluginId, String key, String defaultValue) {
        if (key == null) return defaultValue != null ? defaultValue : "";
        return kvPrefs(pluginId).getString(key, defaultValue != null ? defaultValue : "");
    }

    @Override
    public void kvSet(String pluginId, String key, String value) {
        if (key == null) return;
        kvPrefs(pluginId).edit().putString(key, value != null ? value : "").apply();
    }

    @Override
    public void kvRemove(String pluginId, String key) {
        if (key == null) return;
        kvPrefs(pluginId).edit().remove(key).apply();
    }

    @Override
    public String kvGetAllJson(String pluginId) {
        JSONObject obj = new JSONObject();
        try {
            Map<String, ?> all = kvPrefs(pluginId).getAll();
            if (all != null) {
                for (Map.Entry<String, ?> e : all.entrySet()) {
                    obj.put(e.getKey(), e.getValue());
                }
            }
        } catch (Throwable ignored) {}
        return obj.toString();
    }

    @Override
    public void kvClear(String pluginId) {
        kvPrefs(pluginId).edit().clear().apply();
    }

    // ==================== 6. UI & Share ====================

    @Override
    public String getThemeJson() {
        JSONObject root = new JSONObject();
        try {
            ThemeManager.Palette p = ThemeManager.getPalette(appContext);
            root.put("isDark", p.isDark);
            root.put("bg", toHex(p.bg));
            root.put("card", toHex(p.card));
            root.put("cardBorder", toHex(p.cardBorder));
            root.put("textPrimary", toHex(p.textPrimary));
            root.put("textSecondary", toHex(p.textSecondary));
            root.put("accent", toHex(p.accent));
            root.put("pillBg", toHex(p.pillBg));
            root.put("cardRadiusDp", ThemeManager.getCardRadiusDp(appContext));
        } catch (Throwable ignored) {}
        return root.toString();
    }

    @Override
    public void showQrCard(Activity activity, String badge, String title, String url, String hint, int accentColor) {
        if (activity == null || activity.isFinishing()) return;
        activity.runOnUiThread(() -> {
            try {
                QrShareCardExporter.showQrShareDialog(
                        activity,
                        badge != null && !badge.isEmpty() ? badge : "轻渡插件",
                        title != null && !title.isEmpty() ? title : "扫码访问",
                        url != null ? url : "",
                        hint != null ? hint : "",
                        accentColor != 0 ? accentColor : ThemeManager.getPalette(activity).accent
                );
            } catch (Throwable t) {
                showToast("二维码卡片生成失败：" + t.getMessage());
            }
        });
    }

    @Override
    public void copyText(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) appContext.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label != null ? label : "LiteFerry", text != null ? text : ""));
            }
            showToast("已复制" + (label != null && !label.isEmpty() ? label : "内容"));
        } catch (Throwable ignored) {}
    }

    @Override
    public String readClipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager) appContext.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(appContext);
                return cs != null ? cs.toString() : "";
            }
        } catch (Throwable ignored) {}
        return "";
    }

    @Override
    public void showToast(String message) {
        if (message == null || message.trim().isEmpty()) return;
        Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void openExternalUrl(Activity activity, String url) {
        if (activity == null || url == null || url.trim().isEmpty()) return;
        activity.runOnUiThread(() -> {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()));
                activity.startActivity(i);
            } catch (Throwable t) {
                showToast("无法打开链接：" + t.getMessage());
            }
        });
    }

    public static String toHex(int color) {
        return String.format("#%06X", (0xFFFFFF & color));
    }
}
