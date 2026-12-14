package com.liteferry.app.nas;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 轻渡 NAS v5.0.0 全能扩展引擎（纯 Java 零依赖）：
 * 1. 相册中心 + 极速缩略图 LRU 缓存（图片 + 视频首帧）
 * 2. 影音中心 + M3U 播放列表导出
 * 3. 离线下载中心（多线程 HTTP/HTTPS 后台下载、实时速度/进度、取消）
 * 4. 回收站（.liteferry_trash 软删除、一键还原、彻底删除、清空）
 * 5. 外链分享（提取码 + 有效期 + 下载计数 + 免密公网下载页）
 * 6. 存储空间分类分析 + Top 20 大文件 + SHA-256 重复文件扫描
 * 7. 移动 / 复制 / 在线解压 ZIP（防 Zip-Slip）
 * 8. 实时系统内存监控 + 200 条操作审计日志
 */
public final class NasFeatureEngine {

    private static final String PREF_SHARES = "pocket_nas_shares";
    private static final String KEY_SHARES = "shares_json";
    private static final String TRASH_DIR_NAME = ".liteferry_trash";
    private static final String TRASH_META_NAME = "meta.json";

    public static final long SERVER_START_MS = System.currentTimeMillis();

    // 1. Thumbnail LRU Cache (max 12 MB)
    private static final LruCache<String, byte[]> THUMB_CACHE = new LruCache<String, byte[]>(12 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, byte[] value) {
            return value == null ? 0 : value.length;
        }
    };

    // 2. Audit Log Ring Buffer (last 200 entries)
    private static final Deque<JSONObject> AUDIT_LOGS = new ArrayDeque<>(210);

    public static void recordAudit(String ip, String action, String detail) {
        try {
            JSONObject o = new JSONObject();
            o.put("time", System.currentTimeMillis());
            o.put("ip", ip != null ? ip : "-");
            o.put("action", action != null ? action : "");
            o.put("detail", detail != null ? detail : "");
            synchronized (AUDIT_LOGS) {
                AUDIT_LOGS.addFirst(o);
                while (AUDIT_LOGS.size() > 200) AUDIT_LOGS.removeLast();
            }
        } catch (Throwable ignored) {
        }
    }

    public static String listAuditLogsJson() {
        JSONArray arr = new JSONArray();
        synchronized (AUDIT_LOGS) {
            for (JSONObject o : AUDIT_LOGS) arr.put(o);
        }
        return "{\"logs\":" + arr.toString() + "}";
    }

    public static long[] getRamInfo(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                long total = mi.totalMem;
                long used = Math.max(0L, total - mi.availMem);
                return new long[]{used, total};
            }
        } catch (Throwable ignored) {
        }
        return new long[]{0L, 0L};
    }

    // 3. Thumbnail Engine (Image + Video)
    public static byte[] getThumbnailBytes(File file, int maxDim) {
        if (file == null || !file.exists() || !file.isFile()) return null;
        int dim = Math.max(120, Math.min(640, maxDim));
        String key = file.getAbsolutePath() + "|" + file.lastModified() + "|" + dim;
        byte[] cached = THUMB_CACHE.get(key);
        if (cached != null) return cached;

        Bitmap bmp = null;
        try {
            String lower = file.getName().toLowerCase(Locale.US);
            if (isVideoExt(lower)) {
                MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                try {
                    mmr.setDataSource(file.getAbsolutePath());
                    Bitmap frame = mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (frame != null) {
                        bmp = scaleDown(frame, dim);
                        if (bmp != frame) frame.recycle();
                    }
                } finally {
                    try { mmr.release(); } catch (Throwable ignored) {}
                }
            } else if (isImageExt(lower)) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
                int w = opts.outWidth;
                int h = opts.outHeight;
                if (w > 0 && h > 0) {
                    int inSample = 1;
                    while ((w / inSample) > dim * 2 || (h / inSample) > dim * 2) {
                        inSample *= 2;
                    }
                    BitmapFactory.Options dec = new BitmapFactory.Options();
                    dec.inSampleSize = inSample;
                    dec.inPreferredConfig = Bitmap.Config.RGB_565;
                    Bitmap raw = BitmapFactory.decodeFile(file.getAbsolutePath(), dec);
                    if (raw != null) {
                        bmp = scaleDown(raw, dim);
                        if (bmp != raw) raw.recycle();
                    }
                }
            }
            if (bmp == null) return null;
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos);
            bmp.recycle();
            byte[] bytes = baos.toByteArray();
            if (bytes.length > 0 && bytes.length < 512 * 1024) {
                THUMB_CACHE.put(key, bytes);
            }
            return bytes;
        } catch (Throwable e) {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            return null;
        }
    }

    private static Bitmap scaleDown(Bitmap src, int maxDim) {
        int w = src.getWidth(), h = src.getHeight();
        if (w <= maxDim && h <= maxDim) return src;
        float ratio = Math.min((float) maxDim / w, (float) maxDim / h);
        return Bitmap.createScaledBitmap(src, Math.max(1, Math.round(w * ratio)), Math.max(1, Math.round(h * ratio)), true);
    }

    // 4. Media Scanner (Photos Timeline + Video/Audio Library + M3U Playlist)
    public static boolean isImageExt(String lower) {
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".bmp") || lower.endsWith(".heic");
    }

    public static boolean isVideoExt(String lower) {
        return lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm")
                || lower.endsWith(".mov") || lower.endsWith(".avi") || lower.endsWith(".m4v");
    }

    public static boolean isAudioExt(String lower) {
        return lower.endsWith(".mp3") || lower.endsWith(".flac") || lower.endsWith(".wav")
                || lower.endsWith(".aac") || lower.endsWith(".m4a") || lower.endsWith(".ogg");
    }

    private static final class MediaItem {
        final String relPath;
        final String name;
        final long size;
        final long mtime;
        final String kind;

        MediaItem(String relPath, String name, long size, long mtime, String kind) {
            this.relPath = relPath;
            this.name = name;
            this.size = size;
            this.mtime = mtime;
            this.kind = kind;
        }
    }

    public static String scanMediaJson(File rootDir, String type, int limit) {
        List<MediaItem> items = new ArrayList<>();
        String t = type == null ? "photo" : type.toLowerCase(Locale.US);
        scanMediaRec(rootDir, rootDir, t, items, Math.min(limit, 800), 0);
        Collections.sort(items, (a, b) -> Long.compare(b.mtime, a.mtime));
        SimpleDateFormat ymFmt = new SimpleDateFormat("yyyy-MM", Locale.US);
        try {
            JSONArray arr = new JSONArray();
            for (MediaItem m : items) {
                JSONObject o = new JSONObject();
                o.put("path", m.relPath);
                o.put("name", m.name);
                o.put("size", m.size);
                o.put("mtime", m.mtime);
                o.put("month", ymFmt.format(new Date(m.mtime)));
                o.put("kind", m.kind);
                arr.put(o);
            }
            return "{\"items\":" + arr.toString() + ",\"total\":" + items.size() + "}";
        } catch (Throwable e) {
            return "{\"items\":[],\"total\":0}";
        }
    }

    public static String buildM3uPlaylist(File rootDir, String baseUrl, String type) {
        List<MediaItem> items = new ArrayList<>();
        scanMediaRec(rootDir, rootDir, type, items, 500, 0);
        Collections.sort(items, (a, b) -> Long.compare(b.mtime, a.mtime));
        StringBuilder sb = new StringBuilder("#EXTM3U\n");
        for (MediaItem m : items) {
            try {
                sb.append("#EXTINF:-1,").append(m.name).append("\n");
                sb.append(baseUrl).append("/raw/").append(encodePath(m.relPath)).append("\n");
            } catch (Throwable ignored) {}
        }
        return sb.toString();
    }

    private static String encodePath(String rel) throws Exception {
        String[] segs = rel.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segs.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(URLEncoder.encode(segs[i], "UTF-8").replace("+", "%20"));
        }
        return sb.toString();
    }

    private static void scanMediaRec(File root, File dir, String type, List<MediaItem> out, int limit, int depth) {
        if (depth > 6 || out.size() >= limit || dir == null || !dir.isDirectory()) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        String rootAbs = root.getAbsolutePath();
        for (File f : list) {
            if (out.size() >= limit) return;
            String n = f.getName();
            if (n.startsWith(".") || "Android".equals(n)) continue;
            if (f.isDirectory()) {
                scanMediaRec(root, f, type, out, limit, depth + 1);
            } else {
                String lower = n.toLowerCase(Locale.US);
                boolean hit = false;
                String kind = "";
                if ("photo".equals(type) && isImageExt(lower)) { hit = true; kind = "photo"; }
                else if ("video".equals(type) && isVideoExt(lower)) { hit = true; kind = "video"; }
                else if ("audio".equals(type) && isAudioExt(lower)) { hit = true; kind = "audio"; }
                else if ("av".equals(type) && (isVideoExt(lower) || isAudioExt(lower))) {
                    hit = true;
                    kind = isVideoExt(lower) ? "video" : "audio";
                }
                if (hit) {
                    String abs = f.getAbsolutePath();
                    String rel = abs.startsWith(rootAbs) ? abs.substring(rootAbs.length()) : n;
                    while (rel.startsWith("/") || rel.startsWith("\\")) rel = rel.substring(1);
                    rel = rel.replace('\\', '/');
                    out.add(new MediaItem(rel, n, f.length(), f.lastModified(), kind));
                }
            }
        }
    }

    // 5. Offline Download Center
    public static final class DownloadTask {
        public final String id;
        public final String url;
        public final String saveDirRel;
        public volatile String fileName;
        public volatile long downloaded;
        public volatile long total;
        public volatile long speedBps;
        public volatile String status; // queued, running, done, error, cancelled
        public volatile String error;
        public volatile boolean cancelled;
        public final long createdAt;

        DownloadTask(String url, String saveDirRel, String fileName) {
            this.id = UUID.randomUUID().toString().substring(0, 8);
            this.url = url;
            this.saveDirRel = saveDirRel;
            this.fileName = fileName;
            this.status = "queued";
            this.createdAt = System.currentTimeMillis();
        }
    }

    private static final ExecutorService DL_POOL = Executors.newFixedThreadPool(3);
    private static final Map<String, DownloadTask> DL_TASKS = new ConcurrentHashMap<>();
    private static final List<DownloadTask> DL_ORDER = Collections.synchronizedList(new ArrayList<>());

    public static DownloadTask addDownload(File rootDir, String urlStr, String saveDirRel, String customName) {
        String fname = customName != null ? customName.trim() : "";
        if (fname.isEmpty()) {
            try {
                String path = new URL(urlStr).getPath();
                int sl = path.lastIndexOf('/');
                fname = sl >= 0 ? path.substring(sl + 1) : "download.bin";
                if (fname.isEmpty()) fname = "download_" + System.currentTimeMillis() + ".bin";
            } catch (Throwable e) {
                fname = "download_" + System.currentTimeMillis() + ".bin";
            }
        }
        fname = fname.replace("/", "_").replace("\\", "_");
        DownloadTask task = new DownloadTask(urlStr, saveDirRel == null ? "" : saveDirRel, fname);
        DL_TASKS.put(task.id, task);
        DL_ORDER.add(0, task);

        DL_POOL.execute(() -> runDownload(rootDir, task));
        return task;
    }

    private static void runDownload(File rootDir, DownloadTask task) {
        task.status = "running";
        HttpURLConnection conn = null;
        File outFile = null;
        try {
            File targetDir = (task.saveDirRel == null || task.saveDirRel.isEmpty())
                    ? new File(rootDir, "Download")
                    : new File(rootDir, task.saveDirRel);
            if (!targetDir.exists()) targetDir.mkdirs();

            outFile = uniqueFile(targetDir, task.fileName);
            task.fileName = outFile.getName();

            URL u = new URL(task.url);
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "LiteFerry-NAS/5.0.0");

            int code = conn.getResponseCode();
            if (code >= 400) {
                task.status = "error";
                task.error = "HTTP " + code;
                return;
            }
            task.total = conn.getContentLengthLong();

            try (InputStream is = new BufferedInputStream(conn.getInputStream(), 65536);
                 FileOutputStream fos = new FileOutputStream(outFile)) {
                byte[] buf = new byte[65536];
                int n;
                long lastTick = System.currentTimeMillis();
                long bytesSinceTick = 0;
                while ((n = is.read(buf)) > 0) {
                    if (task.cancelled) {
                        task.status = "cancelled";
                        break;
                    }
                    fos.write(buf, 0, n);
                    task.downloaded += n;
                    bytesSinceTick += n;
                    NasService.totalDownloadBytes.addAndGet(n);
                    long now = System.currentTimeMillis();
                    if (now - lastTick >= 600) {
                        task.speedBps = (bytesSinceTick * 1000L) / Math.max(1L, now - lastTick);
                        lastTick = now;
                        bytesSinceTick = 0;
                    }
                }
            }
            if (task.cancelled) {
                if (outFile.exists()) outFile.delete();
                task.speedBps = 0;
            } else {
                task.status = "done";
                task.speedBps = 0;
                if (task.total <= 0) task.total = task.downloaded;
            }
        } catch (Throwable e) {
            task.status = "error";
            task.error = e.getMessage() != null ? e.getMessage() : "下载失败";
            task.speedBps = 0;
            if (outFile != null && outFile.exists() && task.downloaded == 0) outFile.delete();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static boolean cancelDownload(String id) {
        DownloadTask t = DL_TASKS.get(id);
        if (t == null) return false;
        t.cancelled = true;
        if ("queued".equals(t.status)) t.status = "cancelled";
        return true;
    }

    public static void clearFinishedDownloads() {
        synchronized (DL_ORDER) {
            for (int i = DL_ORDER.size() - 1; i >= 0; i--) {
                DownloadTask t = DL_ORDER.get(i);
                if (!"running".equals(t.status) && !"queued".equals(t.status)) {
                    DL_ORDER.remove(i);
                    DL_TASKS.remove(t.id);
                }
            }
        }
    }

    public static int getActiveDownloadCount() {
        int c = 0;
        synchronized (DL_ORDER) {
            for (DownloadTask t : DL_ORDER) {
                if ("running".equals(t.status) || "queued".equals(t.status)) c++;
            }
        }
        return c;
    }

    public static String listDownloadsJson() {
        JSONArray arr = new JSONArray();
        synchronized (DL_ORDER) {
            for (DownloadTask t : DL_ORDER) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("id", t.id);
                    o.put("url", t.url);
                    o.put("fileName", t.fileName);
                    o.put("saveDir", t.saveDirRel);
                    o.put("downloaded", t.downloaded);
                    o.put("total", t.total);
                    o.put("speed", t.speedBps);
                    o.put("status", t.status);
                    o.put("error", t.error != null ? t.error : "");
                    o.put("createdAt", t.createdAt);
                    arr.put(o);
                } catch (Throwable ignored) {}
            }
        }
        return "{\"tasks\":" + arr.toString() + "}";
    }

    // 6. Recycle Bin (.liteferry_trash)
    private static File getTrashDir(File rootDir) {
        File td = new File(rootDir, TRASH_DIR_NAME);
        if (!td.exists()) td.mkdirs();
        return td;
    }

    private static synchronized JSONArray readTrashMeta(File rootDir) {
        File meta = new File(getTrashDir(rootDir), TRASH_META_NAME);
        if (!meta.exists()) return new JSONArray();
        try (FileInputStream fis = new FileInputStream(meta)) {
            byte[] b = new byte[(int) Math.min(meta.length(), 1024 * 1024)];
            int n = fis.read(b);
            if (n <= 0) return new JSONArray();
            return new JSONArray(new String(b, 0, n, StandardCharsets.UTF_8));
        } catch (Throwable e) {
            return new JSONArray();
        }
    }

    private static synchronized void writeTrashMeta(File rootDir, JSONArray arr) {
        File meta = new File(getTrashDir(rootDir), TRASH_META_NAME);
        try (FileOutputStream fos = new FileOutputStream(meta)) {
            fos.write(arr.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    public static synchronized boolean moveToTrash(File rootDir, File target, String origRelPath) {
        if (target == null || !target.exists() || target.equals(rootDir)) return false;
        File td = getTrashDir(rootDir);
        String id = UUID.randomUUID().toString().substring(0, 8);
        File dst = new File(td, id + "_" + target.getName());
        long sz = computeSize(target);
        boolean isDir = target.isDirectory();
        boolean moved = target.renameTo(dst);
        if (!moved) {
            try {
                copyRecursive(target, dst);
                deleteRecursive(target);
                moved = true;
            } catch (Throwable e) {
                return false;
            }
        }
        try {
            JSONArray arr = readTrashMeta(rootDir);
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("storedName", dst.getName());
            o.put("name", target.getName());
            o.put("origPath", origRelPath != null ? origRelPath : target.getName());
            o.put("origAbsPath", target.getAbsolutePath());
            o.put("size", sz);
            o.put("isDir", isDir);
            o.put("deletedAt", System.currentTimeMillis());
            arr.put(o);
            writeTrashMeta(rootDir, arr);
        } catch (Throwable ignored) {}
        return true;
    }

    public static synchronized int getTrashCount(File rootDir) {
        return readTrashMeta(rootDir).length();
    }

    public static synchronized String listTrashJson(File rootDir) {
        JSONArray arr = readTrashMeta(rootDir);
        JSONArray clean = new JSONArray();
        File td = getTrashDir(rootDir);
        long totalBytes = 0L;
        for (int i = arr.length() - 1; i >= 0; i--) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            File stored = new File(td, o.optString("storedName"));
            if (stored.exists()) {
                clean.put(o);
                totalBytes += o.optLong("size", 0L);
            }
        }
        try {
            JSONObject res = new JSONObject();
            res.put("trashDir", td.getAbsolutePath());
            res.put("totalBytes", totalBytes);
            res.put("items", clean);
            return res.toString();
        } catch (Throwable e) {
            return "{\"trashDir\":\"\",\"totalBytes\":0,\"items\":[]}";
        }
    }

    public static synchronized boolean restoreFromTrash(File rootDir, String id) {
        JSONArray arr = readTrashMeta(rootDir);
        JSONArray next = new JSONArray();
        File td = getTrashDir(rootDir);
        boolean restored = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if (id.equals(o.optString("id"))) {
                File stored = new File(td, o.optString("storedName"));
                String abs = o.optString("origAbsPath", "");
                File dest = !abs.isEmpty() ? new File(abs) : new File(rootDir, o.optString("origPath", o.optString("name")));
                if (dest.getParentFile() != null && !dest.getParentFile().exists()) dest.getParentFile().mkdirs();
                if (dest.exists()) dest = uniqueFile(dest.getParentFile(), dest.getName());
                if (stored.exists()) {
                    if (!stored.renameTo(dest)) {
                        try {
                            copyRecursive(stored, dest);
                            deleteRecursive(stored);
                            restored = true;
                        } catch (Throwable ignored) {}
                    } else {
                        restored = true;
                    }
                }
            } else {
                next.put(o);
            }
        }
        writeTrashMeta(rootDir, next);
        return restored;
    }

    public static synchronized boolean deletePermanentFromTrash(File rootDir, String id) {
        JSONArray arr = readTrashMeta(rootDir);
        JSONArray next = new JSONArray();
        File td = getTrashDir(rootDir);
        boolean ok = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            if (id.equals(o.optString("id"))) {
                File stored = new File(td, o.optString("storedName"));
                if (stored.exists()) deleteRecursive(stored);
                ok = true;
            } else {
                next.put(o);
            }
        }
        writeTrashMeta(rootDir, next);
        return ok;
    }

    public static synchronized void emptyTrash(File rootDir) {
        File td = getTrashDir(rootDir);
        File[] list = td.listFiles();
        if (list != null) {
            for (File f : list) deleteRecursive(f);
        }
        writeTrashMeta(rootDir, new JSONArray());
    }

    // 7. Share Links (with optional password & expiry)
    public static final class ShareLink {
        public final String token;
        public final String relPath;
        public final String absPath;
        public final String name;
        public final boolean isDir;
        public final String password;
        public final long createdAt;
        public final long expiresAt; // 0 = never
        public int downloads;

        ShareLink(String token, String relPath, String absPath, String name, boolean isDir,
                  String password, long createdAt, long expiresAt, int downloads) {
            this.token = token;
            this.relPath = relPath;
            this.absPath = absPath;
            this.name = name;
            this.isDir = isDir;
            this.password = password == null ? "" : password;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
            this.downloads = downloads;
        }

        public boolean isExpired() {
            return expiresAt > 0 && System.currentTimeMillis() > expiresAt;
        }
    }

    public static synchronized List<ShareLink> getAllShares(Context ctx) {
        List<ShareLink> list = new ArrayList<>();
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_SHARES, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_SHARES, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                list.add(new ShareLink(
                        o.optString("token"),
                        o.optString("relPath"),
                        o.optString("absPath"),
                        o.optString("name"),
                        o.optBoolean("isDir"),
                        o.optString("password", ""),
                        o.optLong("createdAt"),
                        o.optLong("expiresAt"),
                        o.optInt("downloads")
                ));
            }
        } catch (Throwable ignored) {}
        return list;
    }

    private static synchronized void saveAllShares(Context ctx, List<ShareLink> list) {
        try {
            JSONArray arr = new JSONArray();
            for (ShareLink s : list) {
                JSONObject o = new JSONObject();
                o.put("token", s.token);
                o.put("relPath", s.relPath);
                o.put("absPath", s.absPath);
                o.put("name", s.name);
                o.put("isDir", s.isDir);
                o.put("password", s.password);
                o.put("createdAt", s.createdAt);
                o.put("expiresAt", s.expiresAt);
                o.put("downloads", s.downloads);
                arr.put(o);
            }
            ctx.getApplicationContext()
                    .getSharedPreferences(PREF_SHARES, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_SHARES, arr.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static synchronized ShareLink createShare(Context ctx, File target, String relPath, String password, int expireHours) {
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        long now = System.currentTimeMillis();
        long exp = expireHours > 0 ? now + expireHours * 3600_000L : 0L;
        ShareLink link = new ShareLink(token, relPath, target.getAbsolutePath(), target.getName(), target.isDirectory(),
                password == null ? "" : password.trim(), now, exp, 0);
        List<ShareLink> list = getAllShares(ctx);
        list.add(0, link);
        saveAllShares(ctx, list);
        return link;
    }

    public static synchronized boolean revokeShare(Context ctx, String token) {
        List<ShareLink> list = getAllShares(ctx);
        boolean ok = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).token.equals(token)) {
                list.remove(i);
                ok = true;
            }
        }
        if (ok) saveAllShares(ctx, list);
        return ok;
    }

    public static synchronized ShareLink findShare(Context ctx, String token) {
        for (ShareLink s : getAllShares(ctx)) {
            if (s.token.equals(token)) return s;
        }
        return null;
    }

    public static synchronized void incrementShareDownload(Context ctx, String token) {
        List<ShareLink> list = getAllShares(ctx);
        for (ShareLink s : list) {
            if (s.token.equals(token)) {
                s.downloads++;
                break;
            }
        }
        saveAllShares(ctx, list);
    }

    public static synchronized String listSharesJson(Context ctx) {
        JSONArray arr = new JSONArray();
        for (ShareLink s : getAllShares(ctx)) {
            try {
                JSONObject o = new JSONObject();
                o.put("token", s.token);
                o.put("relPath", s.relPath);
                o.put("name", s.name);
                o.put("isDir", s.isDir);
                o.put("hasPassword", !s.password.isEmpty());
                o.put("password", s.password);
                o.put("createdAt", s.createdAt);
                o.put("expiresAt", s.expiresAt);
                o.put("expired", s.isExpired());
                o.put("downloads", s.downloads);
                arr.put(o);
            } catch (Throwable ignored) {}
        }
        return "{\"shares\":" + arr.toString() + "}";
    }

    public static String buildPublicShareHtml(ShareLink s, String errMsg) {
        String safeName = escHtml(s.name);
        File f = new File(s.absPath);
        long sz = f.exists() ? (f.isDirectory() ? 0 : f.length()) : 0;
        String sizeStr = s.isDir ? "文件夹（自动打包 ZIP）" : formatBytes(sz);
        String expStr = s.expiresAt <= 0 ? "永久有效" : new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(s.expiresAt));
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>");
        sb.append("<title>轻渡分享 · ").append(safeName).append("</title>");
        sb.append("<style>body{margin:0;background:#F5F5F4;font-family:system-ui,-apple-system,sans-serif;color:#111113;display:flex;min-height:100vh;align-items:center;justify-content:center;padding:20px}");
        sb.append(".card{background:#fff;border:1px solid #E4E4E7;border-radius:24px;padding:32px;max-width:420px;width:100%;box-shadow:0 10px 30px rgba(0,0,0,.05);text-align:center}");
        sb.append(".tag{display:inline-block;background:#EFF6FF;color:#2563EB;font-weight:700;font-size:12px;padding:6px 14px;border-radius:99px;margin-bottom:14px}");
        sb.append("h2{margin:6px 0 10px;font-size:20px;word-break:break-all}.meta{color:#71717A;font-size:13px;margin-bottom:22px}");
        sb.append("input{width:100%;box-sizing:border-box;padding:12px 14px;border:1px solid #D4D4D8;border-radius:12px;font-size:15px;margin-bottom:12px;outline:none}");
        sb.append(".btn{display:block;width:100%;box-sizing:border-box;background:#2563EB;color:#fff;text-decoration:none;border:none;border-radius:99px;padding:13px;font-size:15px;font-weight:700;cursor:pointer}");
        sb.append(".err{color:#DC2626;font-size:13px;margin-bottom:10px}.foot{margin-top:20px;font-size:12px;color:#A1A1AA}</style></head><body><div class='card'>");
        sb.append("<div class='tag'>轻渡 LiteFerry 外链分享</div>");
        sb.append("<h2>").append(safeName).append("</h2>");
        sb.append("<div class='meta'>").append(sizeStr).append(" · 有效期至 ").append(expStr).append("</div>");
        if (errMsg != null && !errMsg.isEmpty()) {
            sb.append("<div class='err'>").append(escHtml(errMsg)).append("</div>");
        }
        sb.append("<form method='GET' action='/s/").append(s.token).append("/dl'>");
        if (!s.password.isEmpty()) {
            sb.append("<input name='pwd' placeholder='请输入提取码' required autofocus>");
        }
        sb.append("<button class='btn' type='submit'>立即高速下载</button></form>");
        sb.append("<div class='foot'>由轻渡掌上 NAS 提供直连服务</div></div></body></html>");
        return sb.toString();
    }

    // 8. Storage Analyzer & Duplicate Finder
    public static String analyzeStorageJson(File rootDir) {
        long[] cats = new long[6]; // 0:image, 1:video, 2:audio, 3:doc, 4:archive, 5:other
        int[] counts = new int[6];
        List<File> allFiles = new ArrayList<>();
        walkFiles(rootDir, allFiles, 15000, 0);

        for (File f : allFiles) {
            long sz = f.length();
            String l = f.getName().toLowerCase(Locale.US);
            int idx;
            if (isImageExt(l)) idx = 0;
            else if (isVideoExt(l)) idx = 1;
            else if (isAudioExt(l)) idx = 2;
            else if (l.endsWith(".pdf") || l.endsWith(".doc") || l.endsWith(".docx") || l.endsWith(".xls")
                    || l.endsWith(".xlsx") || l.endsWith(".ppt") || l.endsWith(".pptx") || l.endsWith(".txt") || l.endsWith(".md")) idx = 3;
            else if (l.endsWith(".zip") || l.endsWith(".rar") || l.endsWith(".7z") || l.endsWith(".tar")
                    || l.endsWith(".gz") || l.endsWith(".apk")) idx = 4;
            else idx = 5;
            cats[idx] += sz;
            counts[idx]++;
        }

        Collections.sort(allFiles, (a, b) -> Long.compare(b.length(), a.length()));
        String rootAbs = rootDir.getAbsolutePath();
        try {
            JSONObject root = new JSONObject();
            String[] names = {"image", "video", "audio", "doc", "archive", "other"};
            JSONObject catObj = new JSONObject();
            long scannedTotal = 0;
            for (int i = 0; i < 6; i++) {
                JSONObject c = new JSONObject();
                c.put("bytes", cats[i]);
                c.put("count", counts[i]);
                catObj.put(names[i], c);
                scannedTotal += cats[i];
            }
            root.put("categories", catObj);
            root.put("scannedTotal", scannedTotal);
            root.put("fileCount", allFiles.size());

            JSONArray topArr = new JSONArray();
            for (int i = 0; i < Math.min(20, allFiles.size()); i++) {
                File f = allFiles.get(i);
                JSONObject o = new JSONObject();
                o.put("name", f.getName());
                o.put("path", toRelPath(rootAbs, f));
                o.put("size", f.length());
                o.put("mtime", f.lastModified());
                topArr.put(o);
            }
            root.put("largest", topArr);
            return root.toString();
        } catch (Throwable e) {
            return "{\"error\":\"分析失败\"}";
        }
    }

    public static String findDuplicatesJson(File rootDir) {
        List<File> allFiles = new ArrayList<>();
        walkFiles(rootDir, allFiles, 12000, 0);
        Map<Long, List<File>> bySize = new HashMap<>();
        for (File f : allFiles) {
            long sz = f.length();
            if (sz < 4096) continue; // skip tiny files
            bySize.computeIfAbsent(sz, k -> new ArrayList<>()).add(f);
        }
        String rootAbs = rootDir.getAbsolutePath();
        JSONArray groups = new JSONArray();
        long wastedBytes = 0L;
        for (Map.Entry<Long, List<File>> e : bySize.entrySet()) {
            if (e.getValue().size() < 2) continue;
            Map<String, List<File>> byHash = new HashMap<>();
            for (File f : e.getValue()) {
                String h = quickSha256(f);
                if (h != null) byHash.computeIfAbsent(h, k -> new ArrayList<>()).add(f);
            }
            for (List<File> dupList : byHash.values()) {
                if (dupList.size() < 2) continue;
                try {
                    JSONObject g = new JSONObject();
                    g.put("size", e.getKey());
                    JSONArray fa = new JSONArray();
                    for (File f : dupList) {
                        JSONObject fo = new JSONObject();
                        fo.put("name", f.getName());
                        fo.put("path", toRelPath(rootAbs, f));
                        fo.put("mtime", f.lastModified());
                        fa.put(fo);
                    }
                    g.put("files", fa);
                    groups.put(g);
                    wastedBytes += e.getKey() * (dupList.size() - 1);
                } catch (Throwable ignored) {}
                if (groups.length() >= 60) break;
            }
            if (groups.length() >= 60) break;
        }
        try {
            JSONObject res = new JSONObject();
            res.put("groups", groups);
            res.put("wastedBytes", wastedBytes);
            return res.toString();
        } catch (Throwable e) {
            return "{\"groups\":[],\"wastedBytes\":0}";
        }
    }

    private static String quickSha256(File f) {
        try (FileInputStream fis = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int totalRead = 0;
            int n;
            // Hash up to first 2 MB + file length for blazing-fast duplicate detection on mobile
            while ((n = fis.read(buf)) > 0 && totalRead < 2 * 1024 * 1024) {
                md.update(buf, 0, n);
                totalRead += n;
            }
            md.update(Long.toString(f.length()).getBytes(StandardCharsets.UTF_8));
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable e) {
            return null;
        }
    }

    // 9. Move / Copy / Unzip (with Zip-Slip protection)
    public static boolean copyRecursive(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.exists() && !dst.mkdirs()) return false;
            File[] children = src.listFiles();
            if (children != null) {
                for (File c : children) {
                    copyRecursive(c, new File(dst, c.getName()));
                }
            }
            return true;
        } else {
            if (dst.getParentFile() != null && !dst.getParentFile().exists()) dst.getParentFile().mkdirs();
            try (FileInputStream fis = new FileInputStream(src);
                 FileOutputStream fos = new FileOutputStream(dst)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
            }
            return true;
        }
    }

    public static int unzipSafe(File zipFile, File destDir) throws IOException {
        if (!destDir.exists()) destDir.mkdirs();
        String destCanon = destDir.getCanonicalPath();
        int count = 0;
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zis.getNextEntry()) != null) {
                File out = new File(destDir, entry.getName());
                String outCanon = out.getCanonicalPath();
                if (!outCanon.equals(destCanon) && !outCanon.startsWith(destCanon + File.separator)) {
                    throw new IOException("Illegal zip entry: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                } else {
                    if (out.getParentFile() != null && !out.getParentFile().exists()) out.getParentFile().mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        int n;
                        while ((n = zis.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                    count++;
                }
                zis.closeEntry();
            }
        }
        return count;
    }

    // Helpers
    private static void walkFiles(File dir, List<File> out, int limit, int depth) {
        if (depth > 8 || out.size() >= limit || dir == null || !dir.isDirectory()) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (out.size() >= limit) return;
            String n = f.getName();
            if (n.startsWith(".") || "Android".equals(n)) continue;
            if (f.isDirectory()) walkFiles(f, out, limit, depth + 1);
            else out.add(f);
        }
    }

    private static String toRelPath(String rootAbs, File f) {
        String abs = f.getAbsolutePath();
        String rel = abs.startsWith(rootAbs) ? abs.substring(rootAbs.length()) : f.getName();
        while (rel.startsWith("/") || rel.startsWith("\\")) rel = rel.substring(1);
        return rel.replace('\\', '/');
    }

    public static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 9999; i++) {
            File cand = new File(dir, base + " (" + i + ")" + ext);
            if (!cand.exists()) return cand;
        }
        return new File(dir, base + "_" + System.currentTimeMillis() + ext);
    }

    public static long computeSize(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        long sum = 0L;
        File[] c = f.listFiles();
        if (c != null) {
            for (File x : c) sum += computeSize(x);
        }
        return sum;
    }

    public static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) return true;
        if (f.isDirectory()) {
            File[] c = f.listFiles();
            if (c != null) {
                for (File x : c) deleteRecursive(x);
            }
        }
        return f.delete();
    }

    private static String escHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String formatBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0));
    }
}
