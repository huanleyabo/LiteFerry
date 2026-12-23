package com.liteferry.app.plugin;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;

import com.liteferry.app.NetworkUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.Enumeration;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 轻渡 v9.1 网络诊断 + 高级 HTTP 客户端 + 可暂停/断点续传/限速的传输任务引擎：
 * - http.request / http.download / http.upload / http.batch
 * - network.ping / network.dns / network.speedTest / network.publicIP / network.monitor
 * - transfer.create / pause / resume / cancel / retry / progress / verify / setSpeedLimit
 */
public class PluginNetTransferEngine {

    private static volatile PluginNetTransferEngine instance;
    private final Context appContext;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final ConcurrentHashMap<String, TransferTask> tasks = new ConcurrentHashMap<>();
    private final AtomicLong globalSpeedLimitBps = new AtomicLong(0); // 0 = unlimited

    private PluginNetTransferEngine(Context ctx) {
        this.appContext = ctx.getApplicationContext();
    }

    public static PluginNetTransferEngine getInstance(Context ctx) {
        if (instance == null) {
            synchronized (PluginNetTransferEngine.class) {
                if (instance == null) instance = new PluginNetTransferEngine(ctx);
            }
        }
        return instance;
    }

    // ==================== 1. HTTP Request / Download / Upload / Batch ====================

    public String httpRequestJson(String urlStr, String method, String headersJson, String body, int timeoutMs) {
        JSONObject res = new JSONObject();
        long start = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            if (urlStr == null || (!urlStr.startsWith("http://") && !urlStr.startsWith("https://"))) {
                throw new IllegalArgumentException("仅支持 http:// 或 https://");
            }
            int to = Math.max(1000, Math.min(timeoutMs <= 0 ? 10000 : timeoutMs, 60000));
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            String m = (method == null || method.trim().isEmpty()) ? "GET" : method.trim().toUpperCase();
            conn.setRequestMethod(m);
            conn.setConnectTimeout(to);
            conn.setReadTimeout(to);
            applyHeaders(conn, headersJson);
            if (body != null && !body.isEmpty() && ("POST".equals(m) || "PUT".equals(m) || "PATCH".equals(m))) {
                conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            String respBody = readLimitedString(is, 1024 * 1024);
            JSONObject respHeaders = new JSONObject();
            Map<String, List<String>> hdrMap = conn.getHeaderFields();
            if (hdrMap != null) {
                for (Map.Entry<String, List<String>> e : hdrMap.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                        respHeaders.put(e.getKey(), e.getValue().get(0));
                    }
                }
            }
            res.put("ok", code >= 200 && code < 300);
            res.put("status", code);
            res.put("headers", respHeaders);
            res.put("body", respBody);
            res.put("durationMs", System.currentTimeMillis() - start);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("status", 0);
                res.put("error", t.getMessage());
                res.put("durationMs", System.currentTimeMillis() - start);
            } catch (Throwable ignored) {}
        } finally {
            if (conn != null) conn.disconnect();
        }
        return res.toString();
    }

    public String httpDownloadJson(String urlStr, String targetRelPath, String headersJson) {
        JSONObject res = new JSONObject();
        long start = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            File dst = PluginFileProEngine.resolveSafe(appContext, targetRelPath);
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            applyHeaders(conn, headersJson);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code);
            long total = 0;
            try (InputStream is = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int n;
                String taskId = "dl_" + System.currentTimeMillis();
                long contentLen = conn.getContentLengthLong();
                long lastEmit = 0;
                while ((n = is.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    total += n;
                    long now = System.currentTimeMillis();
                    if (now - lastEmit >= 350) {
                        lastEmit = now;
                        JSONObject pev = new JSONObject();
                        pev.put("taskId", taskId);
                        pev.put("type", "download");
                        pev.put("path", targetRelPath);
                        pev.put("transferred", total);
                        pev.put("total", contentLen);
                        pev.put("percent", contentLen > 0 ? Math.min(100, (int) (total * 100L / contentLen)) : 0);
                        pev.put("status", "running");
                        PluginEventBus.getInstance().emit("http.progress", "http_download", pev);
                        PluginEventBus.getInstance().emit("task.progress", "http_download", pev);
                    }
                }
                res.put("taskId", taskId);
            }
            long ms = Math.max(1, System.currentTimeMillis() - start);
            res.put("ok", true);
            res.put("path", targetRelPath);
            res.put("size", total);
            res.put("durationMs", ms);
            res.put("speedBps", total * 1000L / ms);
        } catch (Throwable t) {
            try { res.put("ok", false); res.put("error", t.getMessage()); } catch (Throwable ignored) {}
        } finally {
            if (conn != null) conn.disconnect();
        }
        return res.toString();
    }

    public String httpUploadJson(String urlStr, String sourceRelPath, String fieldName, String headersJson) {
        JSONObject res = new JSONObject();
        long start = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            File src = PluginFileProEngine.resolveSafe(appContext, sourceRelPath);
            if (!src.exists() || !src.isFile()) throw new IllegalArgumentException("待上传文件不存在");
            String field = (fieldName == null || fieldName.trim().isEmpty()) ? "file" : fieldName.trim();
            String boundary = "----LiteFerryBoundary" + System.currentTimeMillis();

            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            applyHeaders(conn, headersJson);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

            try (OutputStream os = conn.getOutputStream(); FileInputStream fis = new FileInputStream(src)) {
                String head = "--" + boundary + "\r\n"
                        + "Content-Disposition: form-data; name=\"" + field + "\"; filename=\"" + src.getName() + "\"\r\n"
                        + "Content-Type: application/octet-stream\r\n\r\n";
                os.write(head.getBytes(StandardCharsets.UTF_8));
                byte[] buf = new byte[32768];
                int n;
                String taskId = "ul_" + System.currentTimeMillis();
                long fileLen = src.length();
                long sent = 0, lastEmit = 0;
                while ((n = fis.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    sent += n;
                    long now = System.currentTimeMillis();
                    if (now - lastEmit >= 350) {
                        lastEmit = now;
                        JSONObject pev = new JSONObject();
                        pev.put("taskId", taskId);
                        pev.put("type", "upload");
                        pev.put("path", sourceRelPath);
                        pev.put("transferred", sent);
                        pev.put("total", fileLen);
                        pev.put("percent", fileLen > 0 ? Math.min(100, (int) (sent * 100L / fileLen)) : 0);
                        pev.put("status", "running");
                        PluginEventBus.getInstance().emit("http.progress", "http_upload", pev);
                        PluginEventBus.getInstance().emit("task.progress", "http_upload", pev);
                    }
                }
                res.put("taskId", taskId);
                os.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            int code = conn.getResponseCode();
            String body = readLimitedString(code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream(), 256 * 1024);
            res.put("ok", code >= 200 && code < 300);
            res.put("status", code);
            res.put("body", body);
            res.put("size", src.length());
            res.put("durationMs", System.currentTimeMillis() - start);
        } catch (Throwable t) {
            try { res.put("ok", false); res.put("error", t.getMessage()); } catch (Throwable ignored) {}
        } finally {
            if (conn != null) conn.disconnect();
        }
        return res.toString();
    }

    public String httpBatchJson(String requestsJson) {
        JSONObject out = new JSONObject();
        JSONArray results = new JSONArray();
        try {
            JSONArray reqs = new JSONArray(requestsJson != null ? requestsJson : "[]");
            for (int i = 0; i < reqs.length(); i++) {
                JSONObject r = reqs.optJSONObject(i);
                if (r == null) continue;
                String respStr = httpRequestJson(
                        r.optString("url", ""),
                        r.optString("method", "GET"),
                        r.optJSONObject("headers") != null ? r.optJSONObject("headers").toString() : "{}",
                        r.optString("body", ""),
                        r.optInt("timeoutMs", 8000)
                );
                results.put(new JSONObject(respStr));
            }
            out.put("ok", true);
            out.put("count", results.length());
            out.put("results", results);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    // ==================== 2. Network Diagnostics ====================

    public String pingJson(String host, int timeoutMs) {
        JSONObject out = new JSONObject();
        int to = Math.max(300, Math.min(timeoutMs <= 0 ? 2500 : timeoutMs, 10000));
        long start = System.currentTimeMillis();
        try {
            if (host == null || host.trim().isEmpty()) throw new IllegalArgumentException("主机不能为空");
            String h = host.trim();
            InetAddress addr = InetAddress.getByName(h);
            boolean reachable = addr.isReachable(to);
            if (!reachable) {
                // 回退 TCP 80 / 443 探测（部分内网/公网屏蔽 ICMP）
                for (int p : new int[]{80, 443}) {
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress(addr, p), to);
                        reachable = true;
                        break;
                    } catch (Throwable ignored) {}
                }
            }
            out.put("ok", true);
            out.put("reachable", reachable);
            out.put("host", h);
            out.put("ip", addr.getHostAddress());
            out.put("latencyMs", System.currentTimeMillis() - start);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("reachable", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String dnsJson(String domain) {
        JSONObject out = new JSONObject();
        long start = System.currentTimeMillis();
        try {
            if (domain == null || domain.trim().isEmpty()) throw new IllegalArgumentException("域名不能为空");
            InetAddress[] all = InetAddress.getAllByName(domain.trim());
            JSONArray addrs = new JSONArray();
            for (InetAddress a : all) addrs.put(a.getHostAddress());
            out.put("ok", true);
            out.put("domain", domain.trim());
            out.put("addresses", addrs);
            out.put("latencyMs", System.currentTimeMillis() - start);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String speedTestJson(String testUrl) {
        JSONObject out = new JSONObject();
        HttpURLConnection conn = null;
        try {
            String url = (testUrl == null || testUrl.trim().isEmpty())
                    ? "https://speed.cloudflare.com/__down?bytes=2000000"
                    : testUrl.trim();
            long start = System.currentTimeMillis();
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(12000);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IllegalStateException("HTTP " + code);
            long bytes = 0;
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = is.read(buf)) > 0 && bytes < 8 * 1024 * 1024) bytes += n;
            }
            long ms = Math.max(1, System.currentTimeMillis() - start);
            double kbps = (bytes / 1024.0) / (ms / 1000.0);
            double mbps = (bytes * 8.0 / 1_000_000.0) / (ms / 1000.0);
            out.put("ok", true);
            out.put("url", url);
            out.put("bytes", bytes);
            out.put("durationMs", ms);
            out.put("speedKBps", Math.round(kbps * 10.0) / 10.0);
            out.put("speedMbps", Math.round(mbps * 100.0) / 100.0);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        } finally {
            if (conn != null) conn.disconnect();
        }
        return out.toString();
    }

    public String publicIpJson() {
        JSONObject out = new JSONObject();
        String[] endpoints = {"https://api.ipify.org", "https://ifconfig.me/ip"};
        for (String ep : endpoints) {
            try {
                JSONObject r = new JSONObject(httpRequestJson(ep, "GET", "{}", "", 5000));
                if (r.optBoolean("ok")) {
                    String ip = r.optString("body", "").trim();
                    if (!ip.isEmpty() && ip.length() < 64) {
                        out.put("ok", true);
                        out.put("ip", ip);
                        out.put("source", ep);
                        return out.toString();
                    }
                }
            } catch (Throwable ignored) {}
        }
        try { out.put("ok", false); out.put("error", "无法获取公网 IP（可能未连外网）"); } catch (Throwable ignored) {}
        return out.toString();
    }

    public String monitorJson() {
        JSONObject out = new JSONObject();
        try {
            ConnectivityManager cm = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            //noinspection deprecation
            NetworkInfo ni = cm != null ? cm.getActiveNetworkInfo() : null;
            out.put("ok", true);
            out.put("connected", ni != null && ni.isConnected());
            out.put("type", ni != null ? ni.getTypeName() : "NONE");
            List<String> ips = NetworkUtils.getLanIpAddresses(appContext);
            out.put("localIp", ips.isEmpty() ? "" : ips.get(0));
            out.put("ipCount", ips.size());
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }


    public String getInterfacesJson() {
        JSONObject out = new JSONObject();
        JSONArray list = new JSONArray();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                JSONObject item = new JSONObject();
                item.put("name", ni.getName());
                item.put("displayName", ni.getDisplayName());
                item.put("isUp", ni.isUp());
                item.put("isLoopback", ni.isLoopback());
                item.put("isVirtual", ni.isVirtual());
                try { item.put("mtu", ni.getMTU()); } catch (Throwable ignored) {}
                JSONArray addrs = new JSONArray();
                Enumeration<InetAddress> as = ni.getInetAddresses();
                while (as != null && as.hasMoreElements()) {
                    InetAddress a = as.nextElement();
                    if (a.getHostAddress() != null) addrs.put(a.getHostAddress());
                }
                item.put("addresses", addrs);
                if (addrs.length() > 0) list.put(item);
            }
            out.put("ok", true);
            out.put("count", list.length());
            out.put("interfaces", list);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    // ==================== 3. Managed Transfer Task Queue ====================

    private static final class TransferTask {
        final String id;
        final String type; // "download" | "upload"
        final String url;
        final String relPath;
        volatile String status = "queued";
        volatile long transferred = 0;
        volatile long total = -1;
        volatile long speedBps = 0;
        volatile String error = "";
        final AtomicBoolean paused = new AtomicBoolean(false);
        final AtomicBoolean cancelled = new AtomicBoolean(false);

        TransferTask(String id, String type, String url, String relPath) {
            this.id = id;
            this.type = type;
            this.url = url;
            this.relPath = relPath;
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("type", type);
                o.put("url", url);
                o.put("path", relPath);
                o.put("status", status);
                o.put("transferred", transferred);
                o.put("total", total);
                o.put("percent", total > 0 ? Math.min(100, (int) (transferred * 100L / total)) : 0);
                o.put("speedBps", speedBps);
                if (!error.isEmpty()) o.put("error", error);
            } catch (Throwable ignored) {}
            return o;
        }
    }

    public String createTransferJson(String specJson) {
        JSONObject out = new JSONObject();
        try {
            JSONObject spec = new JSONObject(specJson != null ? specJson : "{}");
            String type = spec.optString("type", "download");
            String url = spec.optString("url", "").trim();
            String path = spec.optString("path", "").trim();
            if (url.isEmpty() || path.isEmpty()) throw new IllegalArgumentException("url 和 path 不能为空");
            String id = "tx_" + System.currentTimeMillis();
            TransferTask task = new TransferTask(id, type, url, path);
            tasks.put(id, task);
            startTransferAsync(task, false);
            out.put("ok", true);
            out.put("task", task.toJson());
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private void startTransferAsync(final TransferTask task, final boolean resume) {
        task.paused.set(false);
        task.cancelled.set(false);
        task.error = "";
        task.status = "running";
        pool.execute(() -> {
            HttpURLConnection conn = null;
            try {
                if ("upload".equals(task.type)) {
                    String r = httpUploadJson(task.url, task.relPath, "file", "{}");
                    JSONObject ro = new JSONObject(r);
                    task.total = ro.optLong("size", 0);
                    task.transferred = task.total;
                    task.status = ro.optBoolean("ok") ? "completed" : "failed";
                    task.error = ro.optString("error", "");
                    PluginEventBus.getInstance().emit("transfer.task_updated", "transfer_mgr", task.toJson());
                    return;
                }
                File dst = PluginFileProEngine.resolveSafe(appContext, task.relPath);
                File parent = dst.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                long existing = (resume && dst.exists()) ? dst.length() : 0;

                conn = (HttpURLConnection) new URL(task.url).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(30000);
                if (existing > 0) conn.setRequestProperty("Range", "bytes=" + existing + "-");
                int code = conn.getResponseCode();
                boolean partial = (code == 206);
                if (code != 200 && !partial) throw new IllegalStateException("HTTP " + code);

                long contentLen = conn.getContentLengthLong();
                task.total = partial && contentLen > 0 ? (existing + contentLen) : contentLen;
                task.transferred = partial ? existing : 0;

                try (InputStream is = conn.getInputStream();
                     RandomAccessFile raf = new RandomAccessFile(dst, "rw")) {
                    if (partial) raf.seek(existing);
                    else raf.setLength(0);
                    byte[] buf = new byte[16384];
                    int n;
                    long winStart = System.currentTimeMillis();
                    long winBytes = 0;
                    while ((n = is.read(buf)) > 0) {
                        if (task.cancelled.get()) { task.status = "cancelled"; return; }
                        if (task.paused.get()) { task.status = "paused"; return; }
                        raf.write(buf, 0, n);
                        task.transferred += n;
                        winBytes += n;
                        long elapsed = System.currentTimeMillis() - winStart;
                        if (elapsed >= 500) {
                            task.speedBps = winBytes * 1000L / elapsed;
                            JSONObject tj = task.toJson();
                            tj.put("taskId", task.id);
                            PluginEventBus.getInstance().emit("transfer.progress", "transfer_mgr", tj);
                            PluginEventBus.getInstance().emit("task.progress", "transfer_mgr", tj);
                            long limit = globalSpeedLimitBps.get();
                            if (limit > 0 && task.speedBps > limit) {
                                long sleepMs = (winBytes * 1000L / limit) - elapsed;
                                if (sleepMs > 0 && sleepMs < 3000) Thread.sleep(sleepMs);
                            }
                            winStart = System.currentTimeMillis();
                            winBytes = 0;
                        }
                    }
                }
                task.status = "completed";
                PluginEventBus.getInstance().emit("transfer.task_updated", "transfer_mgr", task.toJson());
            } catch (Throwable t) {
                task.status = "failed";
                task.error = String.valueOf(t.getMessage());
                PluginEventBus.getInstance().emit("transfer.task_updated", "transfer_mgr", task.toJson());
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    public String controlTransferJson(String taskId, String action) {
        JSONObject out = new JSONObject();
        try {
            TransferTask task = tasks.get(taskId);
            if (task == null) throw new IllegalArgumentException("任务不存在: " + taskId);
            if ("pause".equals(action)) {
                task.paused.set(true);
                task.status = "paused";
            } else if ("cancel".equals(action)) {
                task.cancelled.set(true);
                task.status = "cancelled";
            } else if ("resume".equals(action)) {
                startTransferAsync(task, true);
            } else if ("retry".equals(action)) {
                startTransferAsync(task, false);
            }
            out.put("ok", true);
            out.put("task", task.toJson());
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String progressTransferJson(String taskId) {
        JSONObject out = new JSONObject();
        try {
            if (taskId != null && !taskId.trim().isEmpty()) {
                TransferTask t = tasks.get(taskId.trim());
                if (t == null) { out.put("ok", false); out.put("error", "任务不存在"); return out.toString(); }
                out.put("ok", true);
                out.put("task", t.toJson());
            } else {
                JSONArray arr = new JSONArray();
                for (TransferTask t : tasks.values()) arr.put(t.toJson());
                out.put("ok", true);
                out.put("speedLimitBps", globalSpeedLimitBps.get());
                out.put("tasks", arr);
            }
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String verifyTransferJson(String taskId, String expectedSha256) {
        JSONObject out = new JSONObject();
        try {
            TransferTask task = tasks.get(taskId);
            if (task == null) throw new IllegalArgumentException("任务不存在");
            File f = PluginFileProEngine.resolveSafe(appContext, task.relPath);
            if (!f.exists() || !f.isFile()) throw new IllegalArgumentException("传输文件不存在");
            String actual = PluginFileProEngine.computeHash(f, "SHA-256");
            boolean match = expectedSha256 == null || expectedSha256.trim().isEmpty()
                    || actual.equalsIgnoreCase(expectedSha256.trim());
            out.put("ok", true);
            out.put("verified", match);
            out.put("sha256", actual);
            out.put("size", f.length());
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String setSpeedLimitJson(long bytesPerSec) {
        globalSpeedLimitBps.set(Math.max(0, bytesPerSec));
        JSONObject out = new JSONObject();
        try {
            out.put("ok", true);
            out.put("speedLimitBps", globalSpeedLimitBps.get());
        } catch (Throwable ignored) {}
        return out.toString();
    }

    private static void applyHeaders(HttpURLConnection conn, String headersJson) {
        if (headersJson == null || headersJson.trim().isEmpty()) return;
        try {
            JSONObject h = new JSONObject(headersJson);
            Iterator<String> it = h.keys();
            while (it.hasNext()) {
                String k = it.next();
                conn.setRequestProperty(k, h.optString(k, ""));
            }
        } catch (Throwable ignored) {}
    }

    private static String readLimitedString(InputStream is, int maxBytes) {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (InputStream in = is) {
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0 && total < maxBytes) {
                bos.write(buf, 0, Math.min(n, maxBytes - total));
                total += n;
            }
        } catch (Throwable ignored) {}
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
