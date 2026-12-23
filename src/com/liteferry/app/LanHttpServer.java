package com.liteferry.app;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import com.liteferry.app.plugin.PluginEventBus;
import com.liteferry.app.plugin.PluginHttpRouter;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPOutputStream;

public class LanHttpServer {
    private static final long ACTIVE_WINDOW_MS = 10_000L;

    private static final class ClientSession {
        final String deviceKey;
        volatile long lastSeenMs;
        ClientSession(String deviceKey, long lastSeenMs) {
            this.deviceKey = deviceKey;
            this.lastSeenMs = lastSeenMs;
        }
    }

    private final Context appContext;
    private final byte[] indexHtmlBytes;
    private final byte[] indexHtmlGzip;
    private final ConfigStore configStore;
    private final int port;
    private final String qrLoginToken;
    private final Runnable onStateChanged;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private final ExecutorService workerPool = new ThreadPoolExecutor(
            4, 24, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(64),
            new ThreadPoolExecutor.CallerRunsPolicy());
    private final ConcurrentHashMap<String, ClientSession> activeTabs = new ConcurrentHashMap<>();
    private volatile int lastReportedOnline = 0;

    public LanHttpServer(Context context, ConfigStore configStore, int port, String qrLoginToken,
                         Runnable onStateChanged) throws IOException {
        this.appContext = context.getApplicationContext();
        this.configStore = configStore;
        this.port = port;
        this.qrLoginToken = qrLoginToken;
        this.onStateChanged = onStateChanged;
        try (InputStream is = appContext.getAssets().open("index.html");
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
            this.indexHtmlBytes = baos.toByteArray();
        }
        this.indexHtmlGzip = gzipBytes(this.indexHtmlBytes);
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) return;
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        try { serverSocket.setReceiveBufferSize(512 * 1024); } catch (Exception ignored) {}
        // Bind explicitly to IPv4 0.0.0.0 (no DNS lookup, works across Wi-Fi, Hotspot, USB, Ethernet on all Android ROMs)
        InetAddress anyIpv4 = InetAddress.getByAddress(new byte[]{0, 0, 0, 0});
        serverSocket.bind(new InetSocketAddress(anyIpv4, port), 128);

        Thread acceptThread = new Thread(() -> {
            while (running.get()) {
                try {
                    Socket client = serverSocket.accept();
                    workerPool.execute(() -> handleClient(client));
                } catch (IOException e) {
                    if (!running.get()) break;
                }
            }
        }, "LanHttpAcceptThread");
        acceptThread.setPriority(Thread.MAX_PRIORITY);
        acceptThread.start();

        Thread reaperThread = new Thread(() -> {
            while (running.get()) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    break;
                }
                if (running.get()) {
                    notifyOnlineCountIfChanged();
                }
            }
        }, "LanHttpPresenceReaper");
        reaperThread.setDaemon(true);
        reaperThread.start();
        emitEvent("engine.state_changed", "fast_transfer", new String[]{"engine", "fast_transfer", "running", "true", "port", String.valueOf(port)});
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) return;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        workerPool.shutdownNow();
        activeTabs.clear();
        lastReportedOnline = 0;
        emitEvent("engine.state_changed", "fast_transfer", new String[]{"engine", "fast_transfer", "running", "false", "port", String.valueOf(port)});
    }

    public int getOnlineCount() {
        long now = System.currentTimeMillis();
        Set<String> uniqueDevices = new HashSet<>();
        Iterator<Map.Entry<String, ClientSession>> it = activeTabs.entrySet().iterator();
        while (it.hasNext()) {
            ClientSession session = it.next().getValue();
            if (now - session.lastSeenMs > ACTIVE_WINDOW_MS) {
                it.remove();
            } else {
                uniqueDevices.add(session.deviceKey);
            }
        }
        return uniqueDevices.size();
    }

    private void notifyOnlineCountIfChanged() {
        int count = getOnlineCount();
        if (count != lastReportedOnline) {
            lastReportedOnline = count;
            if (onStateChanged != null) onStateChanged.run();
            emitEvent("client.online_changed", "fast_transfer", new String[]{"onlineCount", String.valueOf(count)});
        }
    }

    private void recordClientActivity(String remoteIp, Map<String, String> headers, Map<String, String> query) {
        String cid = headers.get("x-client-id");
        if (cid == null || cid.isEmpty()) cid = query.get("cid");
        if (cid == null || cid.isEmpty()) return;
        String tid = headers.get("x-tab-id");
        if (tid == null || tid.isEmpty()) tid = query.get("tid");
        if (tid == null || tid.isEmpty()) tid = "default";
        String deviceKey = remoteIp + "|" + cid;
        String tabKey = deviceKey + "#" + tid;
        activeTabs.put(tabKey, new ClientSession(deviceKey, System.currentTimeMillis()));
        notifyOnlineCountIfChanged();
    }

    private void removeClientActivity(String remoteIp, Map<String, String> headers, Map<String, String> query) {
        String cid = headers.get("x-client-id");
        if (cid == null || cid.isEmpty()) cid = query.get("cid");
        if (cid == null || cid.isEmpty()) return;
        String tid = headers.get("x-tab-id");
        if (tid == null || tid.isEmpty()) tid = query.get("tid");
        String devicePrefix = remoteIp + "|" + cid + "#";
        if (tid != null && !tid.isEmpty()) {
            activeTabs.remove(devicePrefix + tid);
        } else {
            Iterator<String> it = activeTabs.keySet().iterator();
            while (it.hasNext()) {
                if (it.next().startsWith(devicePrefix)) it.remove();
            }
        }
        notifyOnlineCountIfChanged();
    }


    private String requesterIdFrom(Map<String, String> headers, Map<String, String> query) {
        String cid = headers.get("x-client-id");
        if (cid == null || cid.trim().isEmpty()) cid = query != null ? query.get("cid") : null;
        if (cid == null || cid.trim().isEmpty()) return "guest";
        return cid.trim();
    }

    private String ownerLabelFromId(String cid) {
        if ("host".equals(cid)) return "主机";
        if (cid == null || cid.isEmpty() || "guest".equals(cid)) return "访客";
        String clean = cid.replaceAll("[^a-zA-Z0-9]", "");
        String tail = clean.length() > 4 ? clean.substring(clean.length() - 4).toUpperCase(Locale.US) : clean.toUpperCase(Locale.US);
        return tail.isEmpty() ? "访客" : ("访客·" + tail);
    }

    private boolean hasQrLoginToken(Map<String, String> headers) {
        String token = headers.get("x-login-token");
        return token != null && !token.isEmpty() && token.equals(qrLoginToken);
    }

    private void handleClient(Socket socket) {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE);
        } catch (Throwable ignored) {}
        try (Socket s = socket) {
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
            try { s.setSendBufferSize(1024 * 1024); } catch (Exception e) { try { s.setSendBufferSize(512 * 1024); } catch (Exception ignored) {} }
            try { s.setReceiveBufferSize(1024 * 1024); } catch (Exception e) { try { s.setReceiveBufferSize(512 * 1024); } catch (Exception ignored) {} }
            s.setSoTimeout(60_000);

            String remoteIp = s.getInetAddress() != null ? s.getInetAddress().getHostAddress() : "unknown";
            BufferedInputStream input = new BufferedInputStream(s.getInputStream(), 256 * 1024);
            BufferedOutputStream output = new BufferedOutputStream(s.getOutputStream(), 256 * 1024);

            for (int reqCount = 0; reqCount < 100 && running.get(); reqCount++) {
                String requestLine = readLineCrlf(input);
                if (requestLine == null || requestLine.isEmpty()) break;
                String[] parts = requestLine.split(" ");
                if (parts.length < 2) break;
                String method = parts[0].toUpperCase(Locale.US);
                String rawTarget = parts[1];

                Map<String, String> headers = new HashMap<>();
                while (true) {
                    String line = readLineCrlf(input);
                    if (line == null || line.isEmpty()) break;
                    int idx = line.indexOf(':');
                    if (idx > 0) {
                        headers.put(line.substring(0, idx).trim().toLowerCase(Locale.US),
                                line.substring(idx + 1).trim());
                    }
                }

                String connHeader = headers.get("connection");
                boolean keepAlive = connHeader == null || !connHeader.toLowerCase(Locale.US).contains("close");
                String acceptEnc = headers.get("accept-encoding");
                boolean allowGzip = acceptEnc != null && acceptEnc.toLowerCase(Locale.US).contains("gzip");

                int qIdx = rawTarget.indexOf('?');
                String path = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;
                Map<String, String> query = qIdx >= 0 ? parseQuery(rawTarget.substring(qIdx + 1)) : new HashMap<>();

                if ("/api/leave".equals(path)) {
                    try {
                        String cl = headers.get("content-length");
                        if (cl != null) {
                            long len = Long.parseLong(cl.trim());
                            if (len > 0 && len <= 4096) { byte[] drain = new byte[(int) len]; int r = 0; while (r < drain.length) { int n = input.read(drain, r, drain.length - r); if (n < 0) break; r += n; } }
                        }
                    } catch (Exception ignored) {
                    }
                    removeClientActivity(remoteIp, headers, query);
                    try {
                        sendJson(output, 200, new JSONObject().put("ok", true), false, false);
                    } catch (Exception ignored) {
                    }
                    break;
                }

                if (path.startsWith("/api/")) {
                    recordClientActivity(remoteIp, headers, query);
                }

                try {
                    if ("GET".equals(method) && "/favicon.ico".equals(path)) {
                        byte[] fav = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 64 64\"><rect x=\"2\" y=\"2\" width=\"60\" height=\"60\" rx=\"14\" fill=\"#FFFFFF\" stroke=\"#E4E4E7\" stroke-width=\"2\"/><g fill=\"none\" stroke=\"#18181B\" stroke-width=\"3.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"M32 41V17\"/><path d=\"M21 28l11-11 11 11\"/><path d=\"M17 47h30\"/></g></svg>".getBytes(StandardCharsets.UTF_8);
                        sendBytes(output, 200, "OK", "image/svg+xml; charset=utf-8", fav, false, keepAlive);
                    } else if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                        if (allowGzip) {
                            sendBytes(output, 200, "OK", "text/html; charset=utf-8", indexHtmlGzip, true, keepAlive);
                        } else {
                            sendBytes(output, 200, "OK", "text/html; charset=utf-8", indexHtmlBytes, false, keepAlive);
                        }
                    } else if ("GET".equals(method) && "/api/ping".equals(path)) {
                        JSONObject resp = new JSONObject();
                        resp.put("ok", true);
                        resp.put("online_count", getOnlineCount());
                        resp.put("notes_version", configStore.getNotesVersion());
                        resp.put("files_version", configStore.getFilesSignature());
                        sendJson(output, 200, resp, allowGzip, keepAlive);
                    } else if ("GET".equals(method) && "/api/notes".equals(path)) {
                        ConfigStore.NotesState st = configStore.getNotesState();
                        JSONObject resp = new JSONObject();
                        resp.put("items", st.items);
                        resp.put("version", st.version);
                        sendJson(output, 200, resp, allowGzip, keepAlive);
                    } else if ("POST".equals(method) && "/api/notes".equals(path)) {
                        JSONObject body = readJsonBody(input, headers);
                        String reqCid = requesterIdFrom(headers, query);
                        ConfigStore.NotesState st = configStore.upsertNote(
                                body.optString("id", ""),
                                body.optString("title", ""),
                                body.optString("content", ""),
                                reqCid, ownerLabelFromId(reqCid));
                        if (onStateChanged != null) onStateChanged.run();
                        emitEvent("note.updated", "fast_transfer", new String[]{"title", body.optString("title", ""), "owner", ownerLabelFromId(reqCid)});
                        JSONObject resp = new JSONObject();
                        resp.put("ok", true);
                        resp.put("items", st.items);
                        resp.put("version", st.version);
                        sendJson(output, 200, resp, allowGzip, keepAlive);
                    } else if ("DELETE".equals(method) && "/api/notes".equals(path)) {
                        String id = query.get("id");
                        if (!configStore.getConfig().allowGuestDelete) {
                            sendJson(output, 403, new JSONObject().put("error", "主机未开启网页端删除权限"), allowGzip, keepAlive);
                            continue;
                        }
                        ConfigStore.NotesState st = configStore.deleteNote(id);
                        if (onStateChanged != null) onStateChanged.run();
                        JSONObject resp = new JSONObject();
                        resp.put("ok", true);
                        resp.put("items", st.items);
                        resp.put("version", st.version);
                        sendJson(output, 200, resp, allowGzip, keepAlive);
                    } else if ("GET".equals(method) && "/api/qr-login".equals(path)) {
                        String token = query.get("token");
                        if (token != null && token.equals(qrLoginToken)) {
                            sendJson(output, 200, new JSONObject().put("ok", true), allowGzip, keepAlive);
                        } else {
                            sendJson(output, 401, new JSONObject().put("error", "二维码登录凭证无效或已过期"), allowGzip, keepAlive);
                        }
                    } else if ("GET".equals(method) && "/api/info".equals(path)) {
                        ConfigStore.ShareConfig cfg = configStore.getConfig();
                        JSONArray urls = new JSONArray();
                        for (String ip : NetworkUtils.getLanIpAddresses(appContext)) {
                            urls.put("http://" + ip + ":" + port);
                        }
                        JSONObject resp = new JSONObject();
                        resp.put("config", cfg.toPublicJson());
                        resp.put("lan_urls", urls);
                        resp.put("running_port", port);
                        resp.put("online_count", getOnlineCount());
                        sendJson(output, 200, resp, allowGzip, keepAlive);
                    } else if ("GET".equals(method) && "/api/files".equals(path)) {
                        handleListFiles(output, query.containsKey("path") ? query.get("path") : "", allowGzip, keepAlive);
                    } else if ("GET".equals(method) && path.startsWith("/download/")) {
                        String rel = path.substring("/download/".length());
                        boolean inline = "1".equals(query.get("inline"));
                        handleDownload(output, headers, rel, inline);
                        break;
                    } else if ("POST".equals(method) && "/api/upload".equals(path)) {
                        handleUpload(input, output, headers, query.containsKey("path") ? query.get("path") : "");
                        break;
                    } else if ("POST".equals(method) && "/api/mkdir".equals(path)) {
                        handleMkdir(input, output, headers, allowGzip, keepAlive);
                    } else if ("DELETE".equals(method) && "/api/files".equals(path)) {
                        handleDelete(output, headers, query.containsKey("path") ? query.get("path") : "", allowGzip, keepAlive);
                    } else if ("POST".equals(method) && "/api/settings".equals(path)) {
                        handleSettings(input, output, headers, allowGzip, keepAlive);
                    } else if ("POST".equals(method) && "/api/rename".equals(path)) {
                        handleRename(input, output, headers, allowGzip, keepAlive);
                    } else if ("POST".equals(method) && "/api/batch".equals(path)) {
                        handleBatch(input, output, headers, allowGzip, keepAlive);
                    } else if ("POST".equals(method) && "/api/unzip".equals(path)) {
                        handleUnzip(input, output, headers, allowGzip, keepAlive);
                    } else if ("POST".equals(method) && "/api/edit-text".equals(path)) {
                        handleEditText(input, output, headers, allowGzip, keepAlive);
                    } else if ("GET".equals(method) && "/api/plugins".equals(path)) {
                        PluginHttpRouter.HttpResponse pr = PluginHttpRouter.handlePluginList(appContext, port);
                        sendBytes(output, pr.status, pr.statusText, pr.contentType, pr.body, false, keepAlive);
                    } else if ("GET".equals(method) && path.startsWith("/p/") && path.endsWith("/api/stream")) {
                        if (com.liteferry.app.plugin.PluginSecurityManager.isExternalTunnelRequest(headers)
                                && !com.liteferry.app.plugin.PluginSecurityManager.isValidHttpToken(appContext, headers, query)) {
                            sendJson(output, 401, new JSONObject().put("ok", false).put("code", "ERR_AUTH_REQUIRED").put("error", "外网穿透访问事件流需要提供有效 API Token"), allowGzip, keepAlive);
                        } else {
                            handlePluginSseStream(output);
                            break;
                        }
                    } else if ("POST".equals(method) && path.startsWith("/p/") && path.endsWith("/api/drop")) {
                        if (com.liteferry.app.plugin.PluginSecurityManager.isExternalTunnelRequest(headers)
                                && !com.liteferry.app.plugin.PluginSecurityManager.isValidHttpToken(appContext, headers, query)) {
                            sendJson(output, 401, new JSONObject().put("ok", false).put("code", "ERR_AUTH_REQUIRED").put("error", "外网穿透投递文件需要提供有效 API Token"), allowGzip, keepAlive);
                        } else {
                            handlePluginFileDrop(input, output, headers, query, allowGzip, keepAlive);
                        }
                    } else if (path.startsWith("/p/")) {
                        String bodyText = "";
                        if ("POST".equals(method) || "PUT".equals(method)) {
                            bodyText = readRawBodyString(input, headers);
                        }
                        PluginHttpRouter.HttpResponse pr = PluginHttpRouter.handlePluginRoute(appContext, method, path, bodyText, headers, query, port, getOnlineCount());
                        sendBytes(output, pr.status, pr.statusText, pr.contentType, pr.body, false, keepAlive);
                    } else {
                        sendJson(output, 404, new JSONObject().put("error", "接口不存在"), allowGzip, keepAlive);
                    }
                } catch (Exception e) {
                    try {
                        sendJson(output, 500, new JSONObject().put("error", e.getMessage() != null ? e.getMessage() : "服务器内部错误"), false, false);
                    } catch (Exception ignored) {
                    }
                    break;
                }

                if (!keepAlive) break;
            }
        } catch (IOException ignored) {
        }
    }


    private void handlePluginSseStream(OutputStream output) {
        final java.util.concurrent.LinkedBlockingQueue<String> queue = new java.util.concurrent.LinkedBlockingQueue<>(64);
        Runnable disposer = com.liteferry.app.plugin.PluginEventBus.getInstance().subscribe("*", ev -> {
            if (ev != null) queue.offer(ev.toJson().toString());
        });
        try {
            String hdr = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: text/event-stream; charset=utf-8\r\n"
                    + "Cache-Control: no-cache\r\n"
                    + "Connection: keep-alive\r\n"
                    + "Access-Control-Allow-Origin: *\r\n\r\n"
                    + "event: connected\ndata: {\"ok\":true}\n\n";
            output.write(hdr.getBytes(StandardCharsets.UTF_8));
            output.flush();
            while (running.get()) {
                String msg = queue.poll(15, java.util.concurrent.TimeUnit.SECONDS);
                if (msg != null) {
                    String frame = "event: bus\ndata: " + msg + "\n\n";
                    output.write(frame.getBytes(StandardCharsets.UTF_8));
                } else {
                    output.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                }
                output.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            if (disposer != null) disposer.run();
        }
    }

    private void handlePluginFileDrop(InputStream input, OutputStream output, Map<String, String> headers,
                                      Map<String, String> query, boolean allowGzip, boolean keepAlive) throws Exception {
        long len = 0;
        try { len = Long.parseLong(headers.getOrDefault("content-length", "0").trim()); } catch (Throwable ignored) {}
        String rawName = query.containsKey("name") ? query.get("name") : ("drop_" + System.currentTimeMillis() + ".bin");
        rawName = rawName.replace("/", "_").replace("\\", "_").trim();
        if (rawName.isEmpty()) rawName = "drop_" + System.currentTimeMillis() + ".bin";
        String folder = query.containsKey("folder") ? query.get("folder").replace("..", "").replaceAll("^/+|/+$", "") : "收集箱";
        if (folder.isEmpty()) folder = "收集箱";

        File base = configStore.getSharedDir();
        File dir = new File(base, folder);
        if (!dir.exists()) dir.mkdirs();
        File dst = new File(dir, rawName);
        if (dst.exists()) {
            int dot = rawName.lastIndexOf('.');
            String stem = dot > 0 ? rawName.substring(0, dot) : rawName;
            String ext = dot > 0 ? rawName.substring(dot) : "";
            int seq = 1;
            while (dst.exists()) dst = new File(dir, stem + "_" + (seq++) + ext);
        }

        long written = 0;
        try (FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[32768];
            long rem = len;
            while (rem > 0) {
                int r = input.read(buf, 0, (int) Math.min(buf.length, rem));
                if (r <= 0) break;
                fos.write(buf, 0, r);
                rem -= r;
                written += r;
            }
            fos.flush();
        }
        String rel = folder + "/" + dst.getName();
        JSONObject ev = new JSONObject();
        ev.put("fileName", dst.getName());
        ev.put("path", rel);
        ev.put("size", written);
        ev.put("source", "dropbox");
        com.liteferry.app.plugin.PluginEventBus.getInstance().emit("transfer.uploaded", "dropbox", ev);

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("name", dst.getName());
        resp.put("path", rel);
        resp.put("size", written);
        sendJson(output, 200, resp, allowGzip, keepAlive);
    }

    private void handleListFiles(OutputStream output, String relPath, boolean allowGzip, boolean keepAlive) throws Exception {
        File baseDir = configStore.getSharedDir();
        File targetDir;
        try {
            targetDir = resolveSafePath(baseDir, relPath);
        } catch (SecurityException e) {
            sendJson(output, 403, new JSONObject().put("error", e.getMessage()), allowGzip, keepAlive);
            return;
        }
        if (!targetDir.exists() || !targetDir.isDirectory()) {
            sendJson(output, 404, new JSONObject().put("error", "目录不存在"), allowGzip, keepAlive);
            return;
        }

        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
        String baseCanonical = baseDir.getCanonicalPath();
        File[] rawFiles = targetDir.listFiles();
        JSONArray items = new JSONArray();
        if (rawFiles != null) {
            Arrays.sort(rawFiles, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().toLowerCase(Locale.getDefault()).compareTo(b.getName().toLowerCase(Locale.getDefault()));
            });
            for (File f : rawFiles) {
                if (f.getName().startsWith(".")) continue;
                String rel = toRelativePosix(baseCanonical, f.getCanonicalPath());
                JSONObject item = new JSONObject();
                item.put("name", f.getName());
                item.put("rel_path", rel);
                item.put("is_dir", f.isDirectory());
                item.put("size", f.isDirectory() ? JSONObject.NULL : f.length());
                item.put("mtime", sdf.format(new Date(f.lastModified())));
                item.put("owner_id", configStore.getFileOwnerId(rel));
                item.put("owner_label", configStore.getFileOwnerLabel(rel));
                items.put(item);
            }
        }
        JSONObject resp = new JSONObject();
        resp.put("path", toRelativePosix(baseCanonical, targetDir.getCanonicalPath()));
        resp.put("items", items);
        sendJson(output, 200, resp, allowGzip, keepAlive);
    }

    private void handleUpload(InputStream input, OutputStream output, Map<String, String> headers, String relDir) throws Exception {
        ConfigStore.ShareConfig cfg = configStore.getConfig();
        if (!cfg.allowGuestUpload && !hasQrLoginToken(headers)) {
            sendJson(output, 403, new JSONObject().put("error", "主机未开启访客上传权限"), false, false);
            return;
        }

        String rawName = headers.get("x-filename");
        if (rawName == null || rawName.trim().isEmpty()) {
            sendJson(output, 400, new JSONObject().put("error", "缺少 X-Filename 请求头"), false, false);
            return;
        }
        long contentLength;
        try {
            contentLength = Long.parseLong(headers.get("content-length"));
            if (contentLength < 0) throw new NumberFormatException();
        } catch (Exception e) {
            sendJson(output, 411, new JSONObject().put("error", "缺少有效的 Content-Length"), false, false);
            return;
        }

        String filename;
        try {
            filename = sanitizeFilename(URLDecoder.decode(rawName, "UTF-8"));
        } catch (Exception e) {
            sendJson(output, 400, new JSONObject().put("error", "文件名无效"), false, false);
            return;
        }

        File baseDir = configStore.getSharedDir();
        File targetDir;
        try {
            targetDir = resolveSafePath(baseDir, relDir);
        } catch (SecurityException e) {
            sendJson(output, 403, new JSONObject().put("error", e.getMessage()), false, false);
            return;
        }
        if (!targetDir.exists() || !targetDir.isDirectory()) {
            sendJson(output, 404, new JSONObject().put("error", "目标目录不存在"), false, false);
            return;
        }

        File destFile = uniqueTargetFile(targetDir, filename);
        File tmpFile = new File(targetDir, ".uploading_" + System.currentTimeMillis() + "_" + filename);
        try (BufferedOutputStream fos = new BufferedOutputStream(new FileOutputStream(tmpFile), 256 * 1024)) {
            byte[] buf = new byte[256 * 1024];
            long remaining = contentLength;
            while (remaining > 0) {
                int toRead = (int) Math.min(buf.length, remaining);
                int read = input.read(buf, 0, toRead);
                if (read == -1) throw new IOException("客户端连接提前断开");
                fos.write(buf, 0, read);
                remaining -= read;
            }
        } catch (Exception e) {
            tmpFile.delete();
            sendJson(output, 500, new JSONObject().put("error", "保存文件失败: " + e.getMessage()), false, false);
            return;
        }

        if (!tmpFile.renameTo(destFile)) {
            copyFile(tmpFile, destFile);
            tmpFile.delete();
        }
        String uploadedRel = toRelativePosix(baseDir.getCanonicalPath(), destFile.getCanonicalPath());
        String upCid = requesterIdFrom(headers, null);
        configStore.setFileOwner(uploadedRel, upCid, ownerLabelFromId(upCid));
        mirrorToPublicDownloads(destFile);
        if (onStateChanged != null) onStateChanged.run();
        emitEvent("transfer.uploaded", "fast_transfer", new String[]{"name", destFile.getName(), "relPath", uploadedRel, "size", String.valueOf(destFile.length()), "owner", ownerLabelFromId(upCid)});

        JSONObject resp = new JSONObject();
        resp.put("message", "上传成功");
        resp.put("name", destFile.getName());
        resp.put("rel_path", uploadedRel);
        resp.put("size", destFile.length());
        sendJson(output, 201, resp, false, false);
    }

    private void handleDownload(OutputStream output, Map<String, String> headers, String relPath, boolean inline) throws Exception {
        File baseDir = configStore.getSharedDir();
        File target;
        try {
            target = resolveSafePath(baseDir, relPath);
        } catch (SecurityException e) {
            sendJson(output, 403, new JSONObject().put("error", e.getMessage()), false, false);
            return;
        }
        if (!target.exists() || !target.isFile()) {
            sendJson(output, 404, new JSONObject().put("error", "文件不存在"), false, false);
            return;
        }

        long fileSize = target.length();
        String mime = guessMimeType(target.getName());
        long start = 0;
        long end = fileSize > 0 ? fileSize - 1 : 0;
        int status = 200;
        String statusText = "OK";

        String range = headers.get("range");
        if (range != null && range.startsWith("bytes=") && fileSize > 0) {
            String spec = range.substring(6).split(",")[0].trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                String sPart = spec.substring(0, dash);
                String ePart = spec.substring(dash + 1);
                try {
                    if (!sPart.isEmpty()) {
                        start = Long.parseLong(sPart);
                        end = !ePart.isEmpty() ? Long.parseLong(ePart) : fileSize - 1;
                    } else if (!ePart.isEmpty()) {
                        long suffix = Long.parseLong(ePart);
                        start = Math.max(0, fileSize - suffix);
                        end = fileSize - 1;
                    }
                    if (start < 0 || end >= fileSize || start > end) {
                        String resp = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + fileSize + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                        output.write(resp.getBytes(StandardCharsets.US_ASCII));
                        output.flush();
                        return;
                    }
                    status = 206;
                    statusText = "Partial Content";
                } catch (NumberFormatException ignored) {
                    start = 0;
                    end = fileSize - 1;
                }
            }
        }

        long length = fileSize == 0 ? 0 : (end - start + 1);
        String disp = buildContentDisposition(target.getName(), inline);
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(" ").append(statusText).append("\r\n");
        sb.append("Content-Type: ").append(mime).append("\r\n");
        sb.append("Content-Disposition: ").append(disp).append("\r\n");
        sb.append("Accept-Ranges: bytes\r\n");
        sb.append("Content-Length: ").append(length).append("\r\n");
        if (status == 206) {
            sb.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(fileSize).append("\r\n");
        }
        sb.append("Connection: close\r\n\r\n");
        output.write(sb.toString().getBytes(StandardCharsets.US_ASCII));

        if (length > 0) {
            try (RandomAccessFile raf = new RandomAccessFile(target, "r")) {
                raf.seek(start);
                byte[] buf = new byte[256 * 1024];
                long left = length;
                while (left > 0) {
                    int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n == -1) break;
                    output.write(buf, 0, n);
                    left -= n;
                }
            }
        }
        output.flush();
        emitEvent("transfer.downloaded", "fast_transfer", new String[]{"name", target.getName(), "relPath", relPath, "size", String.valueOf(length), "inline", String.valueOf(inline)});
    }

    private void handleMkdir(InputStream input, OutputStream output, Map<String, String> headers, boolean allowGzip, boolean keepAlive) throws Exception {
        ConfigStore.ShareConfig cfg = configStore.getConfig();
        if (!cfg.allowGuestUpload && !hasQrLoginToken(headers)) {
            sendJson(output, 403, new JSONObject().put("error", "主机未开启访客上传权限"), allowGzip, keepAlive);
            return;
        }
        JSONObject body = readJsonBody(input, headers);
        String relDir = body.optString("path", "");
        String name = sanitizeFilename(body.optString("name", ""));
        File baseDir = configStore.getSharedDir();
        String combined = relDir.trim().isEmpty() ? name : (relDir + "/" + name);
        File target = resolveSafePath(baseDir, combined);
        if (target.exists()) {
            sendJson(output, 409, new JSONObject().put("error", "同名文件夹已存在"), allowGzip, keepAlive);
            return;
        }
        if (target.mkdir()) {
            String mkCid = requesterIdFrom(headers, null);
            configStore.setFileOwner(toRelativePosix(baseDir.getCanonicalPath(), target.getCanonicalPath()), mkCid, ownerLabelFromId(mkCid));
            if (onStateChanged != null) onStateChanged.run();
            sendJson(output, 201, new JSONObject().put("message", "创建成功").put("name", name), allowGzip, keepAlive);
        } else {
            sendJson(output, 500, new JSONObject().put("error", "创建文件夹失败"), allowGzip, keepAlive);
        }
    }

    private void handleDelete(OutputStream output, Map<String, String> headers, String relPath, boolean allowGzip, boolean keepAlive) throws Exception {
        String reqCid = requesterIdFrom(headers, null);
        File baseDir = configStore.getSharedDir();
        File target;
        try {
            target = resolveSafePath(baseDir, relPath);
        } catch (SecurityException e) {
            sendJson(output, 403, new JSONObject().put("error", e.getMessage()), allowGzip, keepAlive);
            return;
        }
        if (target.getCanonicalPath().equals(baseDir.getCanonicalPath())) {
            sendJson(output, 403, new JSONObject().put("error", "不能删除根目录"), allowGzip, keepAlive);
            return;
        }
        if (!target.exists()) {
            sendJson(output, 404, new JSONObject().put("error", "文件或目录不存在"), allowGzip, keepAlive);
            return;
        }
        String targetRel = toRelativePosix(baseDir.getCanonicalPath(), target.getCanonicalPath());
        if (!configStore.getConfig().allowGuestDelete) {
            sendJson(output, 403, new JSONObject().put("error", "主机未开启网页端删除权限"), allowGzip, keepAlive);
            return;
        }
        if (deleteRecursively(target)) {
            configStore.removeFileOwner(targetRel);
            if (onStateChanged != null) onStateChanged.run();
            emitEvent("transfer.deleted", "fast_transfer", new String[]{"relPath", targetRel});
            sendJson(output, 200, new JSONObject().put("message", "删除成功"), allowGzip, keepAlive);
        } else {
            sendJson(output, 500, new JSONObject().put("error", "删除失败"), allowGzip, keepAlive);
        }
    }

    private void handleSettings(InputStream input, OutputStream output, Map<String, String> headers, boolean allowGzip, boolean keepAlive) throws Exception {
        ConfigStore.ShareConfig cfg = configStore.getConfig();
        if (!cfg.allowWebSettings) {
            sendJson(output, 403, new JSONObject().put("error", "主机未开启网页端设置权限（请在手机 App 内修改）"), allowGzip, keepAlive);
            return;
        }
        JSONObject body = readJsonBody(input, headers);
        configStore.updateDisplayOnlyFromWeb(body);
        if (onStateChanged != null) onStateChanged.run();
        JSONObject resp = new JSONObject();
        resp.put("message", "设置已保存");
        resp.put("config", configStore.getConfig().toPublicJson());
        sendJson(output, 200, resp, allowGzip, keepAlive);
    }


    private void handleRename(InputStream input, OutputStream output, Map<String, String> headers, boolean allowGzip, boolean keepAlive) throws Exception {
        ConfigStore.ShareConfig cfg = configStore.getConfig();
        if (!cfg.allowGuestUpload && !hasQrLoginToken(headers)) {
            sendJson(output, 403, new JSONObject().put("error", "主机未开启网页端修改权限"), allowGzip, keepAlive);
            return;
        }
        JSONObject body = readJsonBody(input, headers);
        String relPath = body.optString("rel_path", "");
        String newName = sanitizeFilename(body.optString("new_name", ""));
        File baseDir = configStore.getSharedDir();
        File src = resolveSafePath(baseDir, relPath);
        if (src.getCanonicalPath().equals(baseDir.getCanonicalPath()) || !src.exists()) {
            sendJson(output, 404, new JSONObject().put("error", "目标不存在"), allowGzip, keepAlive);
            return;
        }
        File dst = new File(src.getParentFile(), newName);
        if (dst.exists()) {
            sendJson(output, 409, new JSONObject().put("error", "同名文件或文件夹已存在"), allowGzip, keepAlive);
            return;
        }
        if (src.renameTo(dst)) {
            configStore.moveFileOwner(toRelativePosix(baseDir.getCanonicalPath(), src.getCanonicalPath()), toRelativePosix(baseDir.getCanonicalPath(), dst.getCanonicalPath()));
            if (onStateChanged != null) onStateChanged.run();
            emitEvent("transfer.renamed", "fast_transfer", new String[]{"from", relPath, "to", newName});
            sendJson(output, 200, new JSONObject().put("ok", true).put("name", newName), allowGzip, keepAlive);
        } else {
            sendJson(output, 500, new JSONObject().put("error", "重命名失败"), allowGzip, keepAlive);
        }
    }

    private void handleEditText(InputStream input, OutputStream output, Map<String, String> headers, boolean allowGzip, boolean keepAlive) throws Exception {
        ConfigStore.ShareConfig cfg = configStore.getConfig();
        if (!cfg.allowGuestUpload && !hasQrLoginToken(headers)) {
            sendJson(output, 403, new JSONObject().put("error", "主机未开启网页端修改权限"), allowGzip, keepAlive);
            return;
        }
        JSONObject body = readJsonBody(input, headers);
        String relPath = body.optString("rel_path", "");
        String content = body.optString("content", "");
        File baseDir = configStore.getSharedDir();
        File target = resolveSafePath(baseDir, relPath);
        boolean createNew = body.optBoolean("create", false);
        boolean existed = target.exists();
        if (!existed && !createNew) {
            sendJson(output, 404, new JSONObject().put("error", "文件不存在"), allowGzip, keepAlive);
            return;
        }
        if (existed && target.isDirectory()) {
            sendJson(output, 400, new JSONObject().put("error", "不能编辑文件夹"), allowGzip, keepAlive);
            return;
        }
        try (FileOutputStream fos = new FileOutputStream(target)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        }
        if (!existed) {
            String edCid = requesterIdFrom(headers, null);
            configStore.setFileOwner(toRelativePosix(baseDir.getCanonicalPath(), target.getCanonicalPath()), edCid, ownerLabelFromId(edCid));
        }
        if (onStateChanged != null) onStateChanged.run();
        sendJson(output, 200, new JSONObject().put("ok", true).put("size", target.length()), allowGzip, keepAlive);
    }

    private void handleUnzip(InputStream input, OutputStream output, Map<String, String> headers, boolean allowGzip, boolean keepAlive) throws Exception {
        ConfigStore.ShareConfig cfg = configStore.getConfig();
        if (!cfg.allowGuestUpload && !hasQrLoginToken(headers)) {
            sendJson(output, 403, new JSONObject().put("error", "主机未开启网页端修改权限"), allowGzip, keepAlive);
            return;
        }
        JSONObject body = readJsonBody(input, headers);
        String relPath = body.optString("rel_path", "");
        File baseDir = configStore.getSharedDir();
        File zipFile = resolveSafePath(baseDir, relPath);
        if (!zipFile.exists() || !zipFile.isFile()) {
            sendJson(output, 404, new JSONObject().put("error", "压缩包不存在"), allowGzip, keepAlive);
            return;
        }
        String name = zipFile.getName();
        String folder = name.toLowerCase(Locale.US).endsWith(".zip") ? name.substring(0, name.length() - 4) : (name + "_unzip");
        if (folder.trim().isEmpty()) folder = "extracted";
        File destDir = uniqueTargetFile(zipFile.getParentFile(), folder);
        int count = ConfigStore.unzipArchive(zipFile, destDir);
        if (onStateChanged != null) onStateChanged.run();
        sendJson(output, 200, new JSONObject().put("ok", true).put("count", count).put("folder", destDir.getName()), allowGzip, keepAlive);
    }

    private void handleBatch(InputStream input, OutputStream output, Map<String, String> headers, boolean allowGzip, boolean keepAlive) throws Exception {
        ConfigStore.ShareConfig cfg = configStore.getConfig();
        JSONObject body = readJsonBody(input, headers);
        String action = body.optString("action", "");
        if ("delete".equals(action)) {
            // Per-device ownership enforced below
        } else if (!cfg.allowGuestUpload && !hasQrLoginToken(headers)) {
            sendJson(output, 403, new JSONObject().put("error", "主机未开启网页端修改权限"), allowGzip, keepAlive);
            return;
        }
        JSONArray arr = body.optJSONArray("paths");
        if (arr == null || arr.length() == 0) {
            sendJson(output, 400, new JSONObject().put("error", "请先选择文件或文件夹"), allowGzip, keepAlive);
            return;
        }
        File baseDir = configStore.getSharedDir();
        java.util.List<File> files = new java.util.ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            File f = resolveSafePath(baseDir, arr.optString(i, ""));
            if (f.exists() && !f.getCanonicalPath().equals(baseDir.getCanonicalPath())) files.add(f);
        }
        if ("delete".equals(action)) {
            if (!configStore.getConfig().allowGuestDelete) {
                sendJson(output, 403, new JSONObject().put("error", "主机未开启网页端删除权限"), allowGzip, keepAlive);
                return;
            }
            int deleted = 0;
            for (File f : files) {
                String fRel = toRelativePosix(baseDir.getCanonicalPath(), f.getCanonicalPath());
                if (deleteRecursively(f)) { configStore.removeFileOwner(fRel); deleted++; }
            }
            if (onStateChanged != null) onStateChanged.run();
            sendJson(output, 200, new JSONObject().put("ok", true).put("count", deleted), allowGzip, keepAlive);
        } else if ("copy".equals(action) || "move".equals(action)) {
            File destDir = resolveSafePath(baseDir, body.optString("dest_dir", ""));
            if (!destDir.isDirectory()) {
                sendJson(output, 404, new JSONObject().put("error", "目标目录不存在"), allowGzip, keepAlive);
                return;
            }
            int done = 0;
            for (File f : files) {
                if (ConfigStore.isSameOrSubDir(f, destDir)) continue;
                if ("move".equals(action)) {
                    if (ConfigStore.moveFileOrDir(f, destDir)) done++;
                } else {
                    if (ConfigStore.copyFileOrDir(f, destDir)) done++;
                }
            }
            if (onStateChanged != null) onStateChanged.run();
            sendJson(output, 200, new JSONObject().put("ok", true).put("count", done), allowGzip, keepAlive);
        } else if ("zip".equals(action)) {
            File destDir = resolveSafePath(baseDir, body.optString("dest_dir", ""));
            String zName = body.optString("zip_name", "").trim();
            if (zName.isEmpty()) zName = "打包_" + new SimpleDateFormat("MMdd_HHmm", Locale.US).format(new Date()) + ".zip";
            if (!zName.toLowerCase(Locale.US).endsWith(".zip")) zName += ".zip";
            zName = sanitizeFilename(zName);
            File outZip = uniqueTargetFile(destDir, zName);
            ConfigStore.zipFiles(files, outZip);
            if (onStateChanged != null) onStateChanged.run();
            sendJson(output, 200, new JSONObject().put("ok", true).put("name", outZip.getName()), allowGzip, keepAlive);
        } else {
            sendJson(output, 400, new JSONObject().put("error", "不支持的操作"), allowGzip, keepAlive);
        }
    }

    private JSONObject readJsonBody(InputStream input, Map<String, String> headers) throws Exception {
        int len = Integer.parseInt(headers.get("content-length"));
        if (len <= 0 || len > 2 * 1024 * 1024) throw new IllegalArgumentException("请求体大小无效");
        byte[] buf = new byte[len];
        int offset = 0;
        while (offset < len) {
            int n = input.read(buf, offset, len - offset);
            if (n == -1) break;
            offset += n;
        }
        return new JSONObject(new String(buf, 0, offset, StandardCharsets.UTF_8));
    }

    private void sendJson(OutputStream output, int status, JSONObject json, boolean allowGzip, boolean keepAlive) throws IOException {
        String text = status == 200 ? "OK" : status == 201 ? "Created" : status == 400 ? "Bad Request"
                : status == 401 ? "Unauthorized" : status == 403 ? "Forbidden" : status == 404 ? "Not Found"
                : status == 409 ? "Conflict" : status == 411 ? "Length Required" : "Error";
        byte[] raw = json.toString().getBytes(StandardCharsets.UTF_8);
        if (allowGzip && raw.length > 256) {
            sendBytes(output, status, text, "application/json; charset=utf-8", gzipBytes(raw), true, keepAlive);
        } else {
            sendBytes(output, status, text, "application/json; charset=utf-8", raw, false, keepAlive);
        }
    }

    private void sendBytes(OutputStream output, int status, String statusText, String contentType,
                           byte[] body, boolean isGzipped, boolean keepAlive) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(" ").append(statusText).append("\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        if (isGzipped) sb.append("Content-Encoding: gzip\r\n");
        sb.append("Cache-Control: no-store\r\n");
        sb.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n\r\n");
        output.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        output.write(body);
        output.flush();
    }

    private static byte[] gzipBytes(byte[] raw) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gos = new GZIPOutputStream(baos)) {
            gos.write(raw);
        }
        return baos.toByteArray();
    }

    private static String readLineCrlf(InputStream input) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b = input.read();
        if (b == -1) return null;
        while (b != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
            b = input.read();
        }
        return baos.toString("UTF-8");
    }

    private static Map<String, String> parseQuery(String qs) {
        Map<String, String> map = new HashMap<>();
        try {
            for (String pair : qs.split("&")) {
                if (pair.isEmpty()) continue;
                int idx = pair.indexOf('=');
                String k = URLDecoder.decode(idx >= 0 ? pair.substring(0, idx) : pair, "UTF-8");
                String v = idx >= 0 ? URLDecoder.decode(pair.substring(idx + 1), "UTF-8") : "";
                map.put(k, v);
            }
        } catch (Exception ignored) {
        }
        return map;
    }

    private static String sanitizeFilename(String name) {
        String base = name.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.trim().replaceAll("[\\x00-\\x1f<>:\"|?*]", "_");
        if (base.isEmpty() || ".".equals(base) || "..".equals(base)) {
            throw new IllegalArgumentException("无效的文件名");
        }
        return base;
    }

    private static File resolveSafePath(File baseDir, String relPath) throws IOException {
        String decoded = URLDecoder.decode(relPath == null ? "" : relPath, "UTF-8").replace('\\', '/');
        while (decoded.startsWith("/")) decoded = decoded.substring(1);
        File baseCanonical = baseDir.getCanonicalFile();
        File target = decoded.isEmpty() ? baseCanonical : new File(baseCanonical, decoded).getCanonicalFile();
        String basePrefix = baseCanonical.getPath() + File.separator;
        if (!target.getPath().equals(baseCanonical.getPath()) && !target.getPath().startsWith(basePrefix)) {
            throw new SecurityException("禁止访问共享目录之外的路径");
        }
        return target;
    }

    private static File uniqueTargetFile(File dir, String filename) {
        File f = new File(dir, filename);
        if (!f.exists()) return f;
        int dot = filename.lastIndexOf('.');
        String stem = dot > 0 ? filename.substring(0, dot) : filename;
        String ext = dot > 0 ? filename.substring(dot) : "";
        int i = 1;
        while (true) {
            f = new File(dir, stem + " (" + i + ")" + ext);
            if (!f.exists()) return f;
            i++;
        }
    }

    private static String toRelativePosix(String baseCanonical, String targetCanonical) {
        if (targetCanonical.equals(baseCanonical)) return "";
        String rel = targetCanonical.substring(baseCanonical.length());
        while (rel.startsWith(File.separator)) rel = rel.substring(1);
        return rel.replace(File.separatorChar, '/');
    }

    public static boolean deleteRecursively(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteRecursively(c);
        }
        return f.delete();
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
        }
    }

    private static String guessMimeType(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) return "application/octet-stream";
        String ext = filename.substring(dot + 1).toLowerCase(Locale.US);
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return mime != null ? mime : "application/octet-stream";
    }

    private static String buildContentDisposition(String filename, boolean inline) throws Exception {
        String type = inline ? "inline" : "attachment";
        String asciiFallback = filename.replaceAll("[^\\x20-\\x7e]", "_").replace("\"", "_");
        String utf8Encoded = URLEncoder.encode(filename, "UTF-8").replace("+", "%20");
        return type + "; filename=\"" + asciiFallback + "\"; filename*=UTF-8''" + utf8Encoded;
    }

    private void mirrorToPublicDownloads(File srcFile) {
        try {
            configStore.saveFileToDownloadDir(srcFile, guessMimeType(srcFile.getName()));
        } catch (Exception ignored) {}
    }

    private String readRawBodyString(InputStream input, Map<String, String> headers) throws IOException {
        String clStr = headers.get("content-length");
        if (clStr == null) return "";
        int len = Integer.parseInt(clStr.trim());
        if (len <= 0 || len > 512 * 1024) return "";
        byte[] buf = new byte[len];
        int read = 0;
        while (read < len) {
            int n = input.read(buf, read, len - read);
            if (n < 0) break;
            read += n;
        }
        return new String(buf, 0, read, StandardCharsets.UTF_8);
    }

    private static void emitEvent(String name, String source, String[] kv) {
        try {
            JSONObject p = new JSONObject();
            for (int i = 0; i + 1 < kv.length; i += 2) {
                p.put(kv[i], kv[i + 1]);
            }
            PluginEventBus.getInstance().emit(name, source, p);
        } catch (Throwable ignored) {}
    }
}
