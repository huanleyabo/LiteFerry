package com.liteferry.app.nas;

import com.liteferry.app.R;

import android.content.Context;
import android.os.StatFs;
import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class NasHttpServer {

    public interface LogListener {
        void onLog(String msg);
    }

    private final Context appContext;
    private final int port;
    private final File rootDir;
    private final boolean authEnabled;
    private final String username;
    private final String password;
    private final boolean readOnly;
    private final LogListener logListener;

    private ServerSocket serverSocket;
    private ExecutorService executor;
    private volatile boolean running = false;
    private static volatile String sharedClipboard = "";
    private final ThreadLocal<String> currentLocalIp = new ThreadLocal<>();
    private final ThreadLocal<String> currentClientIp = new ThreadLocal<>();

    public NasHttpServer(Context ctx, int port, File rootDir, boolean authEnabled, String username, String password, boolean readOnly, LogListener logListener) {
        this.appContext = ctx.getApplicationContext();
        this.port = port;
        this.rootDir = rootDir;
        this.authEnabled = authEnabled;
        this.username = username != null ? username : "";
        this.password = password != null ? password : "";
        this.readOnly = readOnly;
        this.logListener = logListener;
    }

    public void start() throws IOException {
        if (!rootDir.exists()) {
            rootDir.mkdirs();
        }
        serverSocket = new ServerSocket(port);
        running = true;
        executor = Executors.newCachedThreadPool();
        log("NAS 启动成功 · 端口:" + port + (readOnly ? " [只读]" : " [读写]") + " · 目录:" + rootDir.getAbsolutePath());

        Thread acceptThread = new Thread(() -> {
            while (running && !serverSocket.isClosed()) {
                try {
                    Socket client = serverSocket.accept();
                    executor.execute(() -> handleClient(client));
                } catch (IOException e) {
                    if (running) {
                        log("连接异常: " + e.getMessage());
                    }
                }
            }
        }, "NasAcceptThread");
        acceptThread.start();
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        log("NAS 服务已停止");
    }

    private void log(String msg) {
        if (logListener != null) {
            logListener.onLog(msg);
        }
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(120000);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 65536);
            OutputStream out = socket.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                socket.close();
                return;
            }

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendSimple(out, 400, "Bad Request", "Bad Request");
                socket.close();
                return;
            }

            String method = parts[0].toUpperCase(Locale.US);
            String rawTarget = parts[1];

            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int idx = line.indexOf(':');
                if (idx > 0) {
                    headers.put(line.substring(0, idx).trim().toLowerCase(Locale.US), line.substring(idx + 1).trim());
                }
            }

            String localIp = socket.getLocalAddress() != null ? socket.getLocalAddress().getHostAddress() : "";
            String clientIp = socket.getInetAddress() != null ? socket.getInetAddress().getHostAddress() : "";
            currentLocalIp.set(localIp);
            currentClientIp.set(clientIp);

            String prePathOnly = rawTarget;
            String preQuery = "";
            int preQ = rawTarget.indexOf('?');
            if (preQ >= 0) {
                prePathOnly = rawTarget.substring(0, preQ);
                preQuery = rawTarget.substring(preQ + 1);
            }
            if (prePathOnly.startsWith("/s/")) {
                handlePublicShare(method, prePathOnly, preQuery, headers, out);
                out.flush();
                socket.close();
                return;
            }

            if (authEnabled && !checkAuth(headers.get("authorization"))) {
                byte[] body = "401 Unauthorized".getBytes(StandardCharsets.UTF_8);
                String resp = "HTTP/1.1 401 Unauthorized\r\n" +
                        "WWW-Authenticate: Basic realm=\"PocketNAS\"\r\n" +
                        "Content-Type: text/plain; charset=utf-8\r\n" +
                        "Content-Length: " + body.length + "\r\n" +
                        "Connection: close\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.UTF_8));
                out.write(body);
                out.flush();
                socket.close();
                return;
            }

            String pathOnly = rawTarget;
            String query = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                pathOnly = rawTarget.substring(0, qIdx);
                query = rawTarget.substring(qIdx + 1);
            }

            if (!pathOnly.equals("/favicon.ico") && !pathOnly.equals("/api/device") && !pathOnly.startsWith("/api/thumb")) { NasFeatureEngine.recordAudit(clientIp, method, pathOnly); }
            if (!pathOnly.equals("/favicon.ico") && !pathOnly.equals("/api/device")) {
                log(clientIp + " -> " + method + " " + pathOnly);
            }

            if (pathOnly.equals("/dav") || pathOnly.startsWith("/dav/")) {
                handleWebDav(method, pathOnly, headers, in, out);
            } else if (pathOnly.startsWith("/api/")) {
                handleApi(method, pathOnly, query, headers, in, out);
            } else {
                handleWebUi(method, pathOnly, query, headers, out);
            }

            out.flush();
            socket.close();
        } catch (Exception e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private boolean checkAuth(String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Basic ")) return false;
        try {
            String b64 = authHeader.substring(6).trim();
            String decoded = new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
            int idx = decoded.indexOf(':');
            if (idx < 0) return false;
            return username.equals(decoded.substring(0, idx)) && password.equals(decoded.substring(idx + 1));
        } catch (Exception e) {
            return false;
        }
    }

    private void handleApi(String method, String path, String query, Map<String, String> headers, InputStream in, OutputStream out) throws IOException {
        Map<String, String> params = parseQuery(query);
        String relPath = params.getOrDefault("path", "");

        if ("/api/device".equals(path) && "GET".equals(method)) {
            long freeBytes = 0, totalBytes = 0;
            try {
                StatFs stat = new StatFs(rootDir.getAbsolutePath());
                freeBytes = stat.getAvailableBytes();
                totalBytes = stat.getTotalBytes();
            } catch (Exception ignored) {
            }
            int[] bat = NasService.getBatteryInfo(appContext);
            StringBuilder qd = new StringBuilder("[");
            try {
                File[] top = rootDir.listFiles();
                if (top != null) {
                    String[] preferred = {"DCIM", "Pictures", "Download", "Downloads", "Documents", "Movies", "Music"};
                    List<String> picked = new ArrayList<>();
                    for (String pref : preferred) {
                        for (File tf : top) {
                            if (tf.isDirectory() && tf.getName().equalsIgnoreCase(pref) && !picked.contains(tf.getName())) {
                                picked.add(tf.getName());
                            }
                        }
                    }
                    Arrays.sort(top, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                    for (File tf : top) {
                        if (picked.size() >= 8) break;
                        String n = tf.getName();
                        if (tf.isDirectory() && !n.startsWith(".") && !"Android".equals(n) && !picked.contains(n)) {
                            picked.add(n);
                        }
                    }
                    for (int i = 0; i < picked.size(); i++) {
                        if (i > 0) qd.append(',');
                        qd.append(jsonStr(picked.get(i)));
                    }
                }
            } catch (Exception ignored) {
            }
            qd.append("]");
            long[] ram = NasFeatureEngine.getRamInfo(appContext);
            String json = "{\"free\":" + freeBytes +
                    ",\"total\":" + totalBytes +
                    ",\"ramUsed\":" + ram[0] +
                    ",\"ramTotal\":" + ram[1] +
                    ",\"uptimeMs\":" + (System.currentTimeMillis() - NasFeatureEngine.SERVER_START_MS) +
                    ",\"battery\":" + bat[0] +
                    ",\"charging\":" + (bat[1] == 1) +
                    ",\"temp\":" + String.format(Locale.US, "%.1f", bat[2] / 10.0) +
                    ",\"readOnly\":" + readOnly +
                    ",\"upBytes\":" + NasService.totalUploadBytes.get() +
                    ",\"downBytes\":" + NasService.totalDownloadBytes.get() +
                    ",\"activeDownloads\":" + NasFeatureEngine.getActiveDownloadCount() +
                    ",\"trashCount\":" + NasFeatureEngine.getTrashCount(rootDir) +
                    ",\"shareCount\":" + NasFeatureEngine.getAllShares(appContext).size() +
                    ",\"mountCount\":" + NasMountManager.getAll(appContext).size() +
                    ",\"quickDirs\":" + qd.toString() + "}";
            sendJson(out, 200, json);
            return;
        }

        if ("/api/list".equals(path) && "GET".equals(method)) {
            NasMountManager.ResolvedTarget rt = resolveTarget(relPath, false);
            if (rt == null) {
                sendJson(out, 404, "{\"error\":\"目录不存在\"}");
                return;
            }
            if (rt.isVirtualRoot && rt.rootMounts != null) {
                StringBuilder sb = new StringBuilder();
                sb.append("{\"path\":\"\",\"readOnly\":true,\"virtualRoot\":true,\"items\":[");
                for (int i = 0; i < rt.rootMounts.size(); i++) {
                    NasMountManager.MountRule mr = rt.rootMounts.get(i);
                    if (i > 0) sb.append(',');
                    sb.append("{\"name\":").append(jsonStr(mr.alias));
                    sb.append(",\"isDir\":true,\"size\":0,\"mtime\":0");
                    sb.append(",\"merged\":").append(mr.isMerged());
                    sb.append(",\"poolCount\":").append(mr.localPaths.size());
                    sb.append(",\"mountRo\":").append(mr.readOnly).append('}');
                }
                sb.append("]}");
                sendJson(out, 200, sb.toString());
                return;
            }
            File[] files;
            if (rt.mergedDirs != null && !rt.mergedDirs.isEmpty()) {
                List<File> merged = NasMountManager.listMergedFiles(rt.mergedDirs);
                files = merged.toArray(new File[0]);
            } else {
                File dir = rt.file;
                if (dir == null || !dir.exists() || !dir.isDirectory()) {
                    sendJson(out, 404, "{\"error\":\"目录不存在\"}");
                    return;
                }
                File[] raw = dir.listFiles();
                List<File> filtered = new ArrayList<>();
                if (raw != null) {
                    for (File rf : raw) {
                        if (!rf.getName().startsWith(".liteferry_")) filtered.add(rf);
                    }
                }
                files = filtered.toArray(new File[0]);
            }
            String sort = params.getOrDefault("sort", "name");
            Arrays.sort(files, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                if ("size".equals(sort)) return Long.compare(b.length(), a.length());
                if ("mtime".equals(sort)) return Long.compare(b.lastModified(), a.lastModified());
                return a.getName().compareToIgnoreCase(b.getName());
            });

            StringBuilder sb = new StringBuilder();
            sb.append("{\"path\":").append(jsonStr(relPath)).append(",\"readOnly\":").append(rt.readOnly).append(",\"items\":[");
            for (int i = 0; i < files.length; i++) {
                File f = files[i];
                if (i > 0) sb.append(',');
                sb.append("{\"name\":").append(jsonStr(f.getName()));
                sb.append(",\"isDir\":").append(f.isDirectory());
                sb.append(",\"size\":").append(f.isDirectory() ? 0 : f.length());
                sb.append(",\"mtime\":").append(f.lastModified()).append('}');
            }
            sb.append("]}");
            sendJson(out, 200, sb.toString());
            return;
        }

        if ("/api/search".equals(path) && "GET".equals(method)) {
            String keyword = params.getOrDefault("q", "").trim().toLowerCase(Locale.US);
            File baseDir = resolveSafe(relPath);
            if (baseDir == null || !baseDir.isDirectory() || keyword.isEmpty()) {
                sendJson(out, 200, "{\"items\":[]}");
                return;
            }
            List<File> matches = new ArrayList<>();
            searchRecursive(baseDir, keyword, matches, 200, 0);
            String rootCan = rootDir.getCanonicalPath();
            StringBuilder sb = new StringBuilder("{\"items\":[");
            for (int i = 0; i < matches.size(); i++) {
                File f = matches.get(i);
                String fullCan = f.getCanonicalPath();
                String itemRel = fullCan.length() > rootCan.length() ? fullCan.substring(rootCan.length() + 1).replace('\\', '/') : "";
                if (i > 0) sb.append(',');
                sb.append("{\"name\":").append(jsonStr(f.getName()));
                sb.append(",\"relPath\":").append(jsonStr(itemRel));
                sb.append(",\"isDir\":").append(f.isDirectory());
                sb.append(",\"size\":").append(f.isDirectory() ? 0 : f.length());
                sb.append(",\"mtime\":").append(f.lastModified()).append('}');
            }
            sb.append("]}");
            sendJson(out, 200, sb.toString());
            return;
        }

        if ("/api/zip".equals(path) && "GET".equals(method)) {
            String pathsParam = params.getOrDefault("paths", relPath);
            if (pathsParam.isEmpty()) {
                sendSimple(out, 400, "Bad Request", "缺少路径");
                return;
            }
            String[] list = pathsParam.split("\\|");
            List<File> targets = new ArrayList<>();
            for (String p : list) {
                File f = resolveSafe(p);
                if (f != null && f.exists()) targets.add(f);
            }
            if (targets.isEmpty()) {
                sendSimple(out, 404, "Not Found", "文件不存在");
                return;
            }
            String zipName = targets.size() == 1 ? (targets.get(0).getName() + ".zip") : "PocketNAS_Pack.zip";
            String encodedName = URLEncoder.encode(zipName, "UTF-8").replace("+", "%20");
            String hdr = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/zip\r\n" +
                    "Content-Disposition: attachment; filename*=UTF-8''" + encodedName + "\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.UTF_8));
            try (ZipOutputStream zos = new ZipOutputStream(out)) {
                for (File f : targets) {
                    addToZip(zos, f, f.getName());
                }
                zos.finish();
            }
            return;
        }

        if ("/api/text".equals(path) && "GET".equals(method)) {
            File target = resolveSafe(relPath);
            if (target == null || !target.isFile()) {
                sendJson(out, 404, "{\"error\":\"文件不存在\"}");
                return;
            }
            if (target.length() > 2 * 1024 * 1024) {
                sendJson(out, 413, "{\"error\":\"文件超过 2MB，请直接下载查看\"}");
                return;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (FileInputStream fis = new FileInputStream(target)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = fis.read(buf)) > 0) baos.write(buf, 0, n);
            }
            String text = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            sendJson(out, 200, "{\"text\":" + jsonStr(text) + "}");
            return;
        }

        if ("/api/clipboard".equals(path)) {
            if ("GET".equals(method)) {
                sendJson(out, 200, "{\"text\":" + jsonStr(sharedClipboard) + "}");
                return;
            }
            if ("POST".equals(method)) {
                long len = parseLong(headers.get("content-length"), 0);
                if (len > 512 * 1024) {
                    sendJson(out, 413, "{\"error\":\"文本过长\"}");
                    return;
                }
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                copyFixed(in, baos, len);
                sharedClipboard = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                sendJson(out, 200, "{\"ok\":true}");
                return;
            }
        }

        // Write operations check read-only mode
        if (readOnly) {
            sendJson(out, 403, "{\"error\":\"当前为只读访客模式，禁止修改文件\"}");
            return;
        }

        if ("/api/text".equals(path) && "POST".equals(method)) {
            File target = resolveSafe(relPath);
            if (target == null || !isInsideRoot(target)) {
                sendJson(out, 403, "{\"error\":\"禁止访问\"}");
                return;
            }
            long len = parseLong(headers.get("content-length"), -1);
            if (len < 0 || len > 2 * 1024 * 1024) {
                sendJson(out, 400, "{\"error\":\"大小无效\"}");
                return;
            }
            try (FileOutputStream fos = new FileOutputStream(target)) {
                copyFixed(in, fos, len);
            }
            NasService.totalUploadBytes.addAndGet(len);
            sendJson(out, 200, "{\"ok\":true}");
            return;
        }

        if ("/api/upload".equals(path) && ("PUT".equals(method) || "POST".equals(method))) {
            String name = params.getOrDefault("name", "upload.bin");
            name = new File(name).getName();
            File dir = resolveSafe(relPath);
            if (dir == null || !dir.exists() || !dir.isDirectory()) {
                sendJson(out, 400, "{\"error\":\"目标目录无效\"}");
                return;
            }
            File target = new File(dir, name);
            if (!isInsideRoot(target)) {
                sendJson(out, 403, "{\"error\":\"禁止访问\"}");
                return;
            }
            long contentLength = parseLong(headers.get("content-length"), -1);
            if (contentLength < 0) {
                sendJson(out, 411, "{\"error\":\"缺少 Content-Length\"}");
                return;
            }
            try (FileOutputStream fos = new FileOutputStream(target)) {
                copyFixed(in, fos, contentLength);
            }
            NasService.totalUploadBytes.addAndGet(contentLength);
            sendJson(out, 200, "{\"ok\":true}");
            return;
        }

        if ("/api/mkdir".equals(path) && "POST".equals(method)) {
            String name = params.getOrDefault("name", "").trim();
            if (name.isEmpty() || name.contains("/") || name.contains("\\")) {
                sendJson(out, 400, "{\"error\":\"文件夹名称无效\"}");
                return;
            }
            File dir = resolveSafe(relPath);
            if (dir == null || !dir.isDirectory()) {
                sendJson(out, 400, "{\"error\":\"父目录不存在\"}");
                return;
            }
            File target = new File(dir, name);
            if (!isInsideRoot(target)) {
                sendJson(out, 403, "{\"error\":\"禁止访问\"}");
                return;
            }
            sendJson(out, (target.exists() || target.mkdirs()) ? 200 : 500, "{\"ok\":true}");
            return;
        }

        if ("/api/delete".equals(path) && "POST".equals(method)) {
            boolean perm = "1".equals(params.getOrDefault("permanent", "0"));
            String pathsParam = params.getOrDefault("paths", relPath);
            String[] list = pathsParam.split("\\|");
            boolean allOk = true;
            for (String p : list) {
                if (p.isEmpty()) continue;
                NasMountManager.ResolvedTarget rt = resolveTarget(p, true);
                if (rt == null || rt.readOnly || rt.isVirtualRoot) { allOk = false; continue; }
                File target = rt.file;
                if (target != null && !target.equals(rootDir) && target.exists()) {
                    boolean ok = perm ? deleteRecursive(target) : NasFeatureEngine.moveToTrash(rootDir, target, p);
                    if (!ok) allOk = false;
                }
            }
            sendJson(out, allOk ? 200 : 500, allOk ? "{\"ok\":true}" : "{\"error\":\"部分删除失败\"}");
            return;
        }

        if ("/api/rename".equals(path) && "POST".equals(method)) {
            String newName = params.getOrDefault("newName", "").trim();
            if (newName.isEmpty() || newName.contains("/") || newName.contains("\\")) {
                sendJson(out, 400, "{\"error\":\"新名称无效\"}");
                return;
            }
            File target = resolveSafe(relPath);
            if (target == null || target.equals(rootDir) || !target.exists()) {
                sendJson(out, 400, "{\"error\":\"目标不存在\"}");
                return;
            }
            File dest = new File(target.getParentFile(), newName);
            if (!isInsideRoot(dest)) {
                sendJson(out, 403, "{\"error\":\"禁止访问\"}");
                return;
            }
            boolean ok = target.renameTo(dest);
            sendJson(out, ok ? 200 : 500, ok ? "{\"ok\":true}" : "{\"error\":\"重命名失败\"}");
            return;
        }

        if ("/api/thumb".equals(path) && "GET".equals(method)) {
            File f = resolveSafe(relPath);
            int w = 320;
            try { w = Integer.parseInt(params.getOrDefault("w", "320")); } catch (Exception ignored) {}
            byte[] jpg = NasFeatureEngine.getThumbnailBytes(f, w);
            if (jpg == null) {
                sendSimple(out, 404, "Not Found", "No thumb");
                return;
            }
            String resp = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: image/jpeg\r\n" +
                    "Cache-Control: public, max-age=86400\r\n" +
                    "Content-Length: " + jpg.length + "\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            out.write(jpg);
            return;
        }

        if ("/api/media".equals(path) && "GET".equals(method)) {
            String type = params.getOrDefault("type", "photo");
            sendJson(out, 200, NasFeatureEngine.scanMediaJson(rootDir, type, 600));
            return;
        }

        if ("/api/playlist.m3u".equals(path) && "GET".equals(method)) {
            String type = params.getOrDefault("type", "av");
            String host = headers.getOrDefault("host", "127.0.0.1:" + port);
            String m3u = NasFeatureEngine.buildM3uPlaylist(rootDir, "http://" + host, type);
            byte[] b = m3u.getBytes(StandardCharsets.UTF_8);
            String resp = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: audio/x-mpegurl; charset=utf-8\r\n" +
                    "Content-Disposition: attachment; filename=\"LiteFerry_Playlist.m3u\"\r\n" +
                    "Content-Length: " + b.length + "\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            out.write(b);
            return;
        }

        if ("/api/downloads".equals(path) && "GET".equals(method)) {
            sendJson(out, 200, NasFeatureEngine.listDownloadsJson());
            return;
        }
        if ("/api/downloads/add".equals(path) && "POST".equals(method)) {
            if (readOnly) { sendJson(out, 403, "{\"error\":\"当前为只读模式\"}"); return; }
            String urlStr = params.getOrDefault("url", "").trim();
            String saveDir = params.getOrDefault("dir", "Download").trim();
            String fileName = params.getOrDefault("name", "").trim();
            if (!urlStr.startsWith("http://") && !urlStr.startsWith("https://")) {
                sendJson(out, 400, "{\"error\":\"仅支持 http/https 下载链接\"}");
                return;
            }
            NasFeatureEngine.DownloadTask t = NasFeatureEngine.addDownload(rootDir, urlStr, saveDir, fileName);
            sendJson(out, 200, "{\"ok\":true,\"id\":" + jsonStr(t.id) + "}");
            return;
        }
        if ("/api/downloads/cancel".equals(path) && "POST".equals(method)) {
            boolean ok = NasFeatureEngine.cancelDownload(params.getOrDefault("id", ""));
            sendJson(out, 200, "{\"ok\":" + ok + "}");
            return;
        }
        if ("/api/downloads/clear".equals(path) && "POST".equals(method)) {
            NasFeatureEngine.clearFinishedDownloads();
            sendJson(out, 200, "{\"ok\":true}");
            return;
        }

        if ("/api/trash".equals(path) && "GET".equals(method)) {
            sendJson(out, 200, NasFeatureEngine.listTrashJson(rootDir));
            return;
        }
        if ("/api/trash/restore".equals(path) && "POST".equals(method)) {
            if (readOnly) { sendJson(out, 403, "{\"error\":\"只读模式\"}"); return; }
            boolean ok = NasFeatureEngine.restoreFromTrash(rootDir, params.getOrDefault("id", ""));
            sendJson(out, ok ? 200 : 404, "{\"ok\":" + ok + "}");
            return;
        }
        if ("/api/trash/delete".equals(path) && "POST".equals(method)) {
            if (readOnly) { sendJson(out, 403, "{\"error\":\"只读模式\"}"); return; }
            boolean ok = NasFeatureEngine.deletePermanentFromTrash(rootDir, params.getOrDefault("id", ""));
            sendJson(out, ok ? 200 : 404, "{\"ok\":" + ok + "}");
            return;
        }
        if ("/api/trash/empty".equals(path) && "POST".equals(method)) {
            if (readOnly) { sendJson(out, 403, "{\"error\":\"只读模式\"}"); return; }
            NasFeatureEngine.emptyTrash(rootDir);
            sendJson(out, 200, "{\"ok\":true}");
            return;
        }

        if ("/api/shares".equals(path) && "GET".equals(method)) {
            sendJson(out, 200, NasFeatureEngine.listSharesJson(appContext));
            return;
        }
        if ("/api/shares/create".equals(path) && "POST".equals(method)) {
            File target = resolveSafe(relPath);
            if (target == null || !target.exists()) {
                sendJson(out, 404, "{\"error\":\"文件不存在\"}");
                return;
            }
            String pwd = params.getOrDefault("pwd", "");
            int hours = 24;
            try { hours = Integer.parseInt(params.getOrDefault("hours", "24")); } catch (Exception ignored) {}
            NasFeatureEngine.ShareLink sl = NasFeatureEngine.createShare(appContext, target, relPath, pwd, hours);
            sendJson(out, 200, "{\"ok\":true,\"token\":" + jsonStr(sl.token) + ",\"url\":\"/s/" + sl.token + "\"}");
            return;
        }
        if ("/api/shares/revoke".equals(path) && "POST".equals(method)) {
            boolean ok = NasFeatureEngine.revokeShare(appContext, params.getOrDefault("token", ""));
            sendJson(out, 200, "{\"ok\":" + ok + "}");
            return;
        }

        if ("/api/storage/analyze".equals(path) && "GET".equals(method)) {
            sendJson(out, 200, NasFeatureEngine.analyzeStorageJson(rootDir));
            return;
        }
        if ("/api/storage/duplicates".equals(path) && "GET".equals(method)) {
            sendJson(out, 200, NasFeatureEngine.findDuplicatesJson(rootDir));
            return;
        }

        if (("/api/move".equals(path) || "/api/copy".equals(path)) && "POST".equals(method)) {
            if (readOnly) { sendJson(out, 403, "{\"error\":\"只读模式\"}"); return; }
            boolean isCopy = "/api/copy".equals(path);
            String dstRel = params.getOrDefault("dest", "");
            NasMountManager.ResolvedTarget dstRt = resolveTarget(dstRel, true);
            if (dstRt == null || dstRt.readOnly || dstRt.file == null || !dstRt.file.isDirectory()) {
                sendJson(out, 400, "{\"error\":\"目标目录无效\"}");
                return;
            }
            String[] list = params.getOrDefault("paths", relPath).split("\\|");
            boolean allOk = true;
            for (String p : list) {
                if (p.isEmpty()) continue;
                File srcF = resolveSafe(p);
                if (srcF == null || !srcF.exists()) { allOk = false; continue; }
                File outF = NasFeatureEngine.uniqueFile(dstRt.file, srcF.getName());
                try {
                    if (isCopy) {
                        NasFeatureEngine.copyRecursive(srcF, outF);
                    } else if (!srcF.renameTo(outF)) {
                        NasFeatureEngine.copyRecursive(srcF, outF);
                        deleteRecursive(srcF);
                    }
                } catch (Throwable e) {
                    allOk = false;
                }
            }
            sendJson(out, allOk ? 200 : 500, allOk ? "{\"ok\":true}" : "{\"error\":\"部分操作失败\"}");
            return;
        }

        if ("/api/unzip".equals(path) && "POST".equals(method)) {
            if (readOnly) { sendJson(out, 403, "{\"error\":\"只读模式\"}"); return; }
            File zipF = resolveSafe(relPath);
            if (zipF == null || !zipF.exists() || !zipF.isFile()) {
                sendJson(out, 404, "{\"error\":\"压缩包不存在\"}");
                return;
            }
            String baseName = zipF.getName();
            if (baseName.toLowerCase(Locale.US).endsWith(".zip")) baseName = baseName.substring(0, baseName.length() - 4);
            File outDir = NasFeatureEngine.uniqueFile(zipF.getParentFile(), baseName);
            try {
                int cnt = NasFeatureEngine.unzipSafe(zipF, outDir);
                sendJson(out, 200, "{\"ok\":true,\"count\":" + cnt + ",\"folder\":" + jsonStr(outDir.getName()) + "}");
            } catch (Throwable e) {
                sendJson(out, 500, "{\"error\":" + jsonStr("解压失败: " + e.getMessage()) + "}");
            }
            return;
        }

        if ("/api/mounts".equals(path) && "GET".equals(method)) {
            sendJson(out, 200, NasMountManager.toJson(appContext));
            return;
        }
        if ("/api/mounts/add".equals(path) && "POST".equals(method)) {
            String alias = params.getOrDefault("alias", "").trim();
            String pathsSpec = params.getOrDefault("paths", params.getOrDefault("path", "")).trim();
            String protos = params.getOrDefault("protocols", "ALL").trim();
            String bindIp = params.getOrDefault("bindIp", "ALL").trim();
            boolean ro = "1".equals(params.getOrDefault("readOnly", "0")) || "true".equalsIgnoreCase(params.getOrDefault("readOnly", ""));
            List<String> pathList = NasMountManager.parsePathList(pathsSpec);
            if (pathList.isEmpty()) {
                sendJson(out, 400, "{\"error\":\"请至少填写一个有效目录路径\"}");
                return;
            }
            NasMountManager.MountRule mr = NasMountManager.addMount(appContext, alias, pathList, protos, bindIp, ro);
            sendJson(out, 200, "{\"ok\":true,\"id\":" + jsonStr(mr.id) + "}");
            return;
        }
        if ("/api/mounts/delete".equals(path) && "POST".equals(method)) {
            boolean ok = NasMountManager.removeMount(appContext, params.getOrDefault("id", ""));
            sendJson(out, 200, "{\"ok\":" + ok + "}");
            return;
        }

        if ("/api/video/subtitles".equals(path) && "GET".equals(method)) {
            File target = resolveSafe(relPath);
            if (target == null || !target.isFile()) {
                sendJson(out, 404, "{\"subtitles\":[],\"audioCodecs\":[]}");
                return;
            }
            MkvSubtitleExtractor.MediaProbe probe = MkvSubtitleExtractor.probe(target);
            StringBuilder sb = new StringBuilder("{\"subtitles\":[");
            for (int i = 0; i < probe.subtitles.size(); i++) {
                MkvSubtitleExtractor.SubTrack st = probe.subtitles.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"type\":").append(jsonStr(st.type))
                  .append(",\"track\":").append(st.trackNumber)
                  .append(",\"file\":").append(jsonStr(st.fileName))
                  .append(",\"label\":").append(jsonStr(st.label))
                  .append(",\"lang\":").append(jsonStr(st.lang))
                  .append(",\"codec\":").append(jsonStr(st.codec))
                  .append('}');
            }
            sb.append("],\"audioCodecs\":[");
            for (int i = 0; i < probe.audioCodecs.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(jsonStr(probe.audioCodecs.get(i)));
            }
            sb.append("]}");
            sendJson(out, 200, sb.toString());
            return;
        }

        if ("/api/video/subtitle_vtt".equals(path) && "GET".equals(method)) {
            File target = resolveSafe(relPath);
            if (target == null || !target.isFile()) {
                sendText(out, 404, "text/plain; charset=utf-8", "Not found");
                return;
            }
            String subType = params.getOrDefault("type", "mkv");
            try {
                String vtt;
                if ("ext".equals(subType)) {
                    String fn = params.getOrDefault("file", "");
                    File subF = new File(target.getParentFile(), new File(fn).getName());
                    if (!subF.isFile()) { sendText(out, 404, "text/plain; charset=utf-8", "Subtitle not found"); return; }
                    vtt = MkvSubtitleExtractor.convertExternalSubtitleToVtt(subF);
                } else {
                    int trk = Integer.parseInt(params.getOrDefault("track", "0"));
                    vtt = MkvSubtitleExtractor.extractMkvTrackToVtt(target, trk);
                }
                sendText(out, 200, "text/vtt; charset=utf-8", vtt);
            } catch (Throwable e) {
                sendText(out, 500, "text/plain; charset=utf-8", "WEBVTT\n\n");
            }
            return;
        }

        if ("/api/video/playlist.m3u".equals(path) && "GET".equals(method)) {
            File target = resolveSafe(relPath);
            if (target == null || !target.isFile()) {
                sendText(out, 404, "text/plain; charset=utf-8", "Not found");
                return;
            }
            String hostHdr = headers.getOrDefault("host", currentLocalIp.get() + ":" + port);
            String streamUrl = "http://" + hostHdr + "/preview?path=" + java.net.URLEncoder.encode(relPath, "UTF-8");
            String m3u = "#EXTM3U\n#EXTINF:-1," + target.getName() + "\n" + streamUrl + "\n";
            byte[] data = m3u.getBytes(StandardCharsets.UTF_8);
            String hdr = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: audio/x-mpegurl; charset=utf-8\r\n"
                    + "Content-Disposition: attachment; filename=\"play.m3u\"\r\n"
                    + "Content-Length: " + data.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.UTF_8));
            out.write(data);
            out.flush();
            return;
        }

        if ("/api/logs".equals(path) && "GET".equals(method)) {
            sendJson(out, 200, NasFeatureEngine.listAuditLogsJson());
            return;
        }

        sendJson(out, 404, "{\"error\":\"未知接口\"}");
    }

    private NasMountManager.ResolvedTarget resolveTarget(String relPath, boolean forWrite) {
        return NasMountManager.resolve(appContext, rootDir, readOnly, NasMountManager.PROTO_HTTP, currentLocalIp.get(), relPath, forWrite);
    }

    private void handlePublicShare(String method, String path, String query, Map<String, String> headers, OutputStream out) throws IOException {
        String sub = path.substring(3); // after "/s/"
        boolean isDl = sub.endsWith("/dl");
        String token = isDl ? sub.substring(0, sub.length() - 3) : sub;
        if (token.endsWith("/")) token = token.substring(0, token.length() - 1);

        NasFeatureEngine.ShareLink sl = NasFeatureEngine.findShare(appContext, token);
        if (sl == null) {
            sendSimple(out, 404, "Not Found", "分享链接不存在或已被撤销");
            return;
        }
        if (sl.isExpired()) {
            sendSimple(out, 410, "Gone", "该分享链接已过期");
            return;
        }
        File target = new File(sl.absPath);
        if (!target.exists()) {
            sendSimple(out, 404, "Not Found", "分享的文件已被移动或删除");
            return;
        }
        if (!isDl) {
            byte[] html = NasFeatureEngine.buildPublicShareHtml(sl, null).getBytes(StandardCharsets.UTF_8);
            String resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + html.length + "\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            out.write(html);
            return;
        }
        Map<String, String> params = parseQuery(query);
        String pwd = params.getOrDefault("pwd", "").trim();
        if (!sl.password.isEmpty() && !sl.password.equals(pwd)) {
            byte[] html = NasFeatureEngine.buildPublicShareHtml(sl, "提取码不正确，请重试").getBytes(StandardCharsets.UTF_8);
            String resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + html.length + "\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            out.write(html);
            return;
        }
        NasFeatureEngine.incrementShareDownload(appContext, token);
        NasFeatureEngine.recordAudit(currentClientIp.get(), "SHARE_DL", sl.name);
        if (target.isDirectory()) {
            String resp = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/zip\r\n" +
                    "Content-Disposition: attachment; filename=\"" + URLEncoder.encode(target.getName() + ".zip", "UTF-8") + "\"\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            try (ZipOutputStream zos = new ZipOutputStream(out)) {
                addToZip(zos, target, target.getName());
            }
        } else {
            serveFileWithRange(target, "HEAD".equals(method), true, headers.get("range"), out);
        }
    }

    private void searchRecursive(File dir, String keyword, List<File> out, int limit, int depth) {
        if (depth > 8 || out.size() >= limit) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (out.size() >= limit) return;
            if (f.getName().toLowerCase(Locale.US).contains(keyword)) {
                out.add(f);
            }
            if (f.isDirectory() && !f.getName().startsWith(".")) {
                searchRecursive(f, keyword, out, limit, depth + 1);
            }
        }
    }

    private void addToZip(ZipOutputStream zos, File file, String entryName) throws IOException {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null || children.length == 0) {
                zos.putNextEntry(new ZipEntry(entryName + "/"));
                zos.closeEntry();
            } else {
                for (File c : children) {
                    addToZip(zos, c, entryName + "/" + c.getName());
                }
            }
        } else {
            zos.putNextEntry(new ZipEntry(entryName));
            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = fis.read(buf)) > 0) {
                    zos.write(buf, 0, n);
                    NasService.totalDownloadBytes.addAndGet(n);
                }
            }
            zos.closeEntry();
        }
    }

    private void handleWebUi(String method, String path, String query, Map<String, String> headers, OutputStream out) throws IOException {
        if ("/".equals(path) || "/index.html".equals(path)) {
            byte[] html = buildWebUiHtml().getBytes(StandardCharsets.UTF_8);
            String resp = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: " + html.length + "\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            out.write(html);
            return;
        }

        if (path.startsWith("/raw/")) {
            String rawRel = urlDecode(path.substring(5));
            File f = resolveSafe(rawRel);
            if (f == null || !f.exists() || !f.isFile()) {
                sendSimple(out, 404, "Not Found", "文件不存在");
                return;
            }
            serveFileWithRange(f, "HEAD".equals(method), false, headers.get("range"), out);
            return;
        }

        if ("/download".equals(path) || "/preview".equals(path)) {
            Map<String, String> params = parseQuery(query);
            String relPath = params.getOrDefault("path", "");
            File f = resolveSafe(relPath);
            if (f == null || !f.exists() || !f.isFile()) {
                sendSimple(out, 404, "Not Found", "文件不存在");
                return;
            }
            serveFileWithRange(f, "HEAD".equals(method), "/download".equals(path), headers.get("range"), out);
            return;
        }

        sendSimple(out, 404, "Not Found", "Not Found");
    }

    private void handleWebDav(String method, String path, Map<String, String> headers, InputStream in, OutputStream out) throws IOException {
        String rel = path.length() > 4 ? path.substring(4) : "";
        rel = urlDecode(rel);
        while (rel.startsWith("/")) rel = rel.substring(1);

        if ("OPTIONS".equals(method)) {
            String allow = readOnly
                    ? "OPTIONS, GET, HEAD, PROPFIND"
                    : "OPTIONS, GET, HEAD, PUT, DELETE, MKCOL, PROPFIND, COPY, MOVE";
            String resp = "HTTP/1.1 200 OK\r\n" +
                    "DAV: 1, 2\r\n" +
                    "MS-Author-Via: DAV\r\n" +
                    "Allow: " + allow + "\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            return;
        }

        File target = resolveSafe(rel);
        if (target == null) {
            sendSimple(out, 403, "Forbidden", "Forbidden");
            return;
        }

        if ("PROPFIND".equals(method)) {
            if (!target.exists()) {
                sendSimple(out, 404, "Not Found", "Not Found");
                return;
            }
            String depth = headers.getOrDefault("depth", "1");
            StringBuilder xml = new StringBuilder();
            xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
            xml.append("<D:multistatus xmlns:D=\"DAV:\">\n");
            appendDavResponse(xml, target, "/dav/" + encodeDavPath(rel));
            if (target.isDirectory() && !"0".equals(depth)) {
                File[] children = target.listFiles();
                if (children != null) {
                    for (File child : children) {
                        String childRel = rel.isEmpty() ? child.getName() : (rel + "/" + child.getName());
                        appendDavResponse(xml, child, "/dav/" + encodeDavPath(childRel));
                    }
                }
            }
            xml.append("</D:multistatus>");
            byte[] data = xml.toString().getBytes(StandardCharsets.UTF_8);
            String resp = "HTTP/1.1 207 Multi-Status\r\n" +
                    "Content-Type: application/xml; charset=utf-8\r\n" +
                    "Content-Length: " + data.length + "\r\n" +
                    "Connection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            out.write(data);
            return;
        }

        if ("GET".equals(method) || "HEAD".equals(method)) {
            if (!target.exists() || target.isDirectory()) {
                sendSimple(out, 404, "Not Found", "Not Found");
                return;
            }
            serveFileWithRange(target, "HEAD".equals(method), false, headers.get("range"), out);
            return;
        }

        if (readOnly) {
            sendSimple(out, 403, "Forbidden", "Read-only mode");
            return;
        }

        if ("PUT".equals(method)) {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            long len = parseLong(headers.get("content-length"), -1);
            boolean existed = target.exists();
            if (len >= 0) {
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    copyFixed(in, fos, len);
                }
                NasService.totalUploadBytes.addAndGet(len);
            }
            sendSimple(out, existed ? 204 : 201, existed ? "No Content" : "Created", "");
            return;
        }

        if ("MKCOL".equals(method)) {
            if (target.exists()) {
                sendSimple(out, 405, "Method Not Allowed", "Already exists");
            } else if (target.mkdirs()) {
                sendSimple(out, 201, "Created", "");
            } else {
                sendSimple(out, 409, "Conflict", "Cannot create directory");
            }
            return;
        }

        if ("DELETE".equals(method)) {
            if (!target.exists()) {
                sendSimple(out, 404, "Not Found", "Not Found");
            } else if (target.equals(rootDir)) {
                sendSimple(out, 403, "Forbidden", "Cannot delete root");
            } else if (deleteRecursive(target)) {
                sendSimple(out, 204, "No Content", "");
            } else {
                sendSimple(out, 500, "Internal Server Error", "Delete failed");
            }
            return;
        }

        if ("MOVE".equals(method) || "COPY".equals(method)) {
            String destHeader = headers.get("destination");
            if (destHeader == null || !target.exists()) {
                sendSimple(out, 400, "Bad Request", "Missing Destination");
                return;
            }
            int davIdx = destHeader.indexOf("/dav");
            if (davIdx < 0) {
                sendSimple(out, 403, "Forbidden", "Invalid Destination");
                return;
            }
            String destRel = urlDecode(destHeader.substring(davIdx + 4));
            while (destRel.startsWith("/")) destRel = destRel.substring(1);
            File destFile = resolveSafe(destRel);
            if (destFile == null) {
                sendSimple(out, 403, "Forbidden", "Forbidden");
                return;
            }
            boolean existed = destFile.exists();
            if ("MOVE".equals(method)) {
                if (existed) deleteRecursive(destFile);
                boolean ok = target.renameTo(destFile);
                sendSimple(out, ok ? (existed ? 204 : 201) : 500, ok ? "OK" : "Error", "");
            } else {
                copyRecursive(target, destFile);
                sendSimple(out, existed ? 204 : 201, "Created", "");
            }
            return;
        }

        sendSimple(out, 405, "Method Not Allowed", "Unsupported");
    }

    private void appendDavResponse(StringBuilder xml, File f, String href) {
        if (f.isDirectory() && !href.endsWith("/")) href += "/";
        SimpleDateFormat sdf = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("GMT"));
        String mtime = sdf.format(new Date(f.lastModified()));

        xml.append("  <D:response>\n");
        xml.append("    <D:href>").append(escapeXml(href)).append("</D:href>\n");
        xml.append("    <D:propstat>\n");
        xml.append("      <D:prop>\n");
        xml.append("        <D:displayname>").append(escapeXml(f.getName())).append("</D:displayname>\n");
        xml.append("        <D:getlastmodified>").append(mtime).append("</D:getlastmodified>\n");
        if (f.isDirectory()) {
            xml.append("        <D:resourcetype><D:collection/></D:resourcetype>\n");
        } else {
            xml.append("        <D:resourcetype/>\n");
            xml.append("        <D:getcontentlength>").append(f.length()).append("</D:getcontentlength>\n");
            xml.append("        <D:getcontenttype>").append(guessMime(f.getName())).append("</D:getcontenttype>\n");
        }
        xml.append("      </D:prop>\n");
        xml.append("      <D:status>HTTP/1.1 200 OK</D:status>\n");
        xml.append("    </D:propstat>\n");
        xml.append("  </D:response>\n");
    }

    private void serveFileWithRange(File file, boolean headOnly, boolean asAttachment, String rangeHeader, OutputStream out) throws IOException {
        long fileLen = file.length();
        long start = 0;
        long end = fileLen > 0 ? fileLen - 1 : 0;
        boolean isPartial = false;

        if (rangeHeader != null && rangeHeader.startsWith("bytes=") && fileLen > 0) {
            String spec = rangeHeader.substring(6).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                String sStart = spec.substring(0, dash).trim();
                String sEnd = spec.substring(dash + 1).trim();
                if (!sStart.isEmpty()) {
                    start = Long.parseLong(sStart);
                    end = sEnd.isEmpty() ? (fileLen - 1) : Math.min(Long.parseLong(sEnd), fileLen - 1);
                } else if (!sEnd.isEmpty()) {
                    long suffix = Long.parseLong(sEnd);
                    start = Math.max(0, fileLen - suffix);
                    end = fileLen - 1;
                }
                if (start <= end && start < fileLen) {
                    isPartial = true;
                } else {
                    sendSimple(out, 416, "Range Not Satisfiable", "");
                    return;
                }
            }
        }

        long contentLen = fileLen == 0 ? 0 : (end - start + 1);
        String mime = guessMime(file.getName());
        StringBuilder hdr = new StringBuilder();
        hdr.append(isPartial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        hdr.append("Content-Type: ").append(mime).append("\r\n");
        hdr.append("Accept-Ranges: bytes\r\n");
        hdr.append("Content-Length: ").append(contentLen).append("\r\n");
        if (isPartial) {
            hdr.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(fileLen).append("\r\n");
        }
        if (asAttachment) {
            String encodedName = URLEncoder.encode(file.getName(), "UTF-8").replace("+", "%20");
            hdr.append("Content-Disposition: attachment; filename*=UTF-8''").append(encodedName).append("\r\n");
        }
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.UTF_8));

        if (!headOnly && contentLen > 0) {
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                raf.seek(start);
                byte[] buf = new byte[65536];
                long remaining = contentLen;
                while (remaining > 0) {
                    int read = raf.read(buf, 0, (int) Math.min(buf.length, remaining));
                    if (read < 0) break;
                    out.write(buf, 0, read);
                    NasService.totalDownloadBytes.addAndGet(read);
                    remaining -= read;
                }
            }
        }
    }

    private File resolveSafe(String relPath) {
        NasMountManager.ResolvedTarget rt = resolveTarget(relPath, false);
        return rt != null ? rt.file : null;
    }

    private boolean isInsideRoot(File target) {
        if (NasMountManager.isInside(rootDir, target)) return true;
        for (NasMountManager.MountRule r : NasMountManager.getAll(appContext)) {
            for (String p : r.localPaths) {
                if (NasMountManager.isInside(new File(p), target)) return true;
            }
        }
        return false;
    }

    private boolean deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        return f.delete();
    }

    private void copyRecursive(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.exists()) dst.mkdirs();
            File[] children = src.listFiles();
            if (children != null) {
                for (File c : children) copyRecursive(c, new File(dst, c.getName()));
            }
        } else {
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileInputStream fis = new FileInputStream(src); FileOutputStream fos = new FileOutputStream(dst)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
            }
        }
    }

    private void copyFixed(InputStream in, OutputStream out, long len) throws IOException {
        byte[] buf = new byte[65536];
        long remaining = len;
        while (remaining > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n < 0) break;
            out.write(buf, 0, n);
            remaining -= n;
        }
    }

    private String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
        }
        if (b == -1 && baos.size() == 0) return null;
        return baos.toString("UTF-8");
    }

    private void sendSimple(OutputStream out, int code, String status, String bodyText) throws IOException {
        byte[] body = bodyText.getBytes(StandardCharsets.UTF_8);
        String resp = "HTTP/1.1 " + code + " " + status + "\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n" +
                "Content-Length: " + body.length + "\r\n" +
                "Connection: close\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.UTF_8));
        if (body.length > 0) out.write(body);
    }

    private void sendJson(OutputStream out, int code, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        String resp = "HTTP/1.1 " + code + " OK\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: " + body.length + "\r\n" +
                "Connection: close\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.UTF_8));
        out.write(body);
    }

    private Map<String, String> parseQuery(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        for (String pair : query.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) map.put(urlDecode(pair.substring(0, idx)), urlDecode(pair.substring(idx + 1)));
        }
        return map;
    }

    private String urlDecode(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private String encodeDavPath(String rel) {
        if (rel == null || rel.isEmpty()) return "";
        String[] segs = rel.split("/");
        StringBuilder sb = new StringBuilder();
        for (String seg : segs) {
            if (seg.isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            try { sb.append(URLEncoder.encode(seg, "UTF-8").replace("+", "%20")); } catch (Exception e) { sb.append(seg); }
        }
        return sb.toString();
    }

    private long parseLong(String s, long def) {
        try { return s == null ? def : Long.parseLong(s.trim()); } catch (Exception e) { return def; }
    }

    private String jsonStr(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private String guessMime(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html; charset=utf-8";
        if (lower.endsWith(".txt") || lower.endsWith(".log") || lower.endsWith(".md") || lower.endsWith(".ini") || lower.endsWith(".xml") || lower.endsWith(".csv")) return "text/plain; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".flac")) return "audio/flac";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".apk")) return "application/vnd.android.package-archive";
        if (lower.endsWith(".zip")) return "application/zip";
        return "application/octet-stream";
    }

    private void sendText(OutputStream out, int code, String contentType, String body) throws IOException {
        byte[] data = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
        String statusText = code == 200 ? "OK" : (code == 404 ? "Not Found" : "Error");
        String hdr = "HTTP/1.1 " + code + " " + statusText + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.flush();
    }

    private String buildWebUiHtml() {
        try (InputStream is = appContext.getResources().openRawResource(R.raw.webui);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) baos.write(buf, 0, n);
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "<html><body><h2>PocketNAS WebUI Load Error</h2></body></html>";
        }
    }
}
