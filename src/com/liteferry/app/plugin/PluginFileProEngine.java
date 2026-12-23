package com.liteferry.app.plugin;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.FileObserver;
import android.util.Base64;
import android.webkit.MimeTypeMap;

import com.liteferry.app.ConfigStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 轻渡 v9.1 高级文件能力引擎（LiteFerry.file.* 十大完整接口）：
 * hash / compare / duplicate / batchRename / batchMove / batchDelete / metadata / thumbnail / watch / textSearch
 */
public final class PluginFileProEngine {

    private static final java.util.concurrent.ConcurrentHashMap<String, FileObserver> activeObservers = new java.util.concurrent.ConcurrentHashMap<>();

    private PluginFileProEngine() {}

    public static File resolveSafe(Context ctx, String relPath) throws Exception {
        File base = new ConfigStore(ctx).getSharedDir();
        if (!base.exists()) base.mkdirs();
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

    public static String computeHash(File f, String algo) throws Exception {
        String a = (algo == null || algo.trim().isEmpty()) ? "SHA-256" : algo.trim().toUpperCase(Locale.ROOT);
        if ("SHA256".equals(a)) a = "SHA-256";
        if ("SHA1".equals(a)) a = "SHA-1";
        MessageDigest md = MessageDigest.getInstance(a);
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = fis.read(buf)) > 0) md.update(buf, 0, n);
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    public static String hashJson(Context ctx, String relPath, String algo) {
        JSONObject out = new JSONObject();
        try {
            File f = resolveSafe(ctx, relPath);
            if (!f.exists() || !f.isFile()) throw new IllegalArgumentException("文件不存在");
            String a = (algo == null || algo.trim().isEmpty()) ? "SHA-256" : algo.trim().toUpperCase(Locale.ROOT);
            String h = computeHash(f, a);
            out.put("ok", true);
            out.put("path", relPath);
            out.put("algorithm", a);
            out.put("hash", h);
            out.put("size", f.length());
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static String compareJson(Context ctx, String pathA, String pathB) {
        JSONObject out = new JSONObject();
        try {
            File fa = resolveSafe(ctx, pathA);
            File fb = resolveSafe(ctx, pathB);
            if (!fa.exists() || !fa.isFile()) throw new IllegalArgumentException("文件 A 不存在");
            if (!fb.exists() || !fb.isFile()) throw new IllegalArgumentException("文件 B 不存在");
            String ha = computeHash(fa, "SHA-256");
            String hb = computeHash(fb, "SHA-256");
            out.put("ok", true);
            out.put("identical", fa.length() == fb.length() && ha.equals(hb));
            out.put("sizeA", fa.length());
            out.put("sizeB", fb.length());
            out.put("lastModifiedA", fa.lastModified());
            out.put("lastModifiedB", fb.lastModified());
            out.put("hashA", ha);
            out.put("hashB", hb);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static String duplicateJson(Context ctx, String subPath) {
        JSONObject out = new JSONObject();
        try {
            File base = new ConfigStore(ctx).getSharedDir();
            String baseCanon = base.getCanonicalPath();
            File dir = resolveSafe(ctx, subPath);
            Map<Long, List<File>> bySize = new HashMap<>();
            collectFilesBySize(dir, bySize);

            JSONArray groups = new JSONArray();
            long wasted = 0;
            for (Map.Entry<Long, List<File>> e : bySize.entrySet()) {
                if (e.getKey() <= 0 || e.getValue().size() < 2) continue;
                Map<String, List<File>> byHash = new HashMap<>();
                for (File f : e.getValue()) {
                    try {
                        String h = computeHash(f, "SHA-256");
                        byHash.computeIfAbsent(h, k -> new ArrayList<>()).add(f);
                    } catch (Throwable ignored) {}
                }
                for (Map.Entry<String, List<File>> he : byHash.entrySet()) {
                    List<File> dup = he.getValue();
                    if (dup.size() > 1) {
                        JSONObject grp = new JSONObject();
                        grp.put("hash", he.getKey());
                        grp.put("size", e.getKey());
                        JSONArray paths = new JSONArray();
                        for (File df : dup) {
                            String canon = df.getCanonicalPath();
                            String rel = canon.startsWith(baseCanon + File.separator)
                                    ? canon.substring(baseCanon.length() + 1).replace("\\", "/")
                                    : df.getName();
                            paths.put(rel);
                        }
                        grp.put("files", paths);
                        groups.put(grp);
                        wasted += e.getKey() * (dup.size() - 1);
                    }
                }
            }
            out.put("ok", true);
            out.put("groupCount", groups.length());
            out.put("wastedBytes", wasted);
            out.put("groups", groups);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private static void collectFilesBySize(File dir, Map<Long, List<File>> bySize) {
        File[] cs = dir.listFiles();
        if (cs == null) return;
        for (File c : cs) {
            if (c.isDirectory()) collectFilesBySize(c, bySize);
            else if (c.isFile()) bySize.computeIfAbsent(c.length(), k -> new ArrayList<>()).add(c);
        }
    }

    public static String batchRenameJson(Context ctx, String itemsJson) {
        JSONObject out = new JSONObject();
        JSONArray results = new JSONArray();
        int okCount = 0, failCount = 0;
        try {
            JSONArray arr = new JSONArray(itemsJson != null ? itemsJson : "[]");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String rel = it.optString("path", "");
                String newName = it.optString("newName", "").trim();
                JSONObject r = new JSONObject();
                r.put("path", rel);
                r.put("newName", newName);
                try {
                    if (newName.isEmpty() || newName.contains("/") || newName.contains("\\")) {
                        throw new IllegalArgumentException("无效文件名");
                    }
                    File src = resolveSafe(ctx, rel);
                    File dst = new File(src.getParentFile(), newName);
                    if (!src.exists()) throw new IllegalArgumentException("不存在");
                    if (dst.exists()) throw new IllegalArgumentException("目标已存在");
                    boolean ok = src.renameTo(dst);
                    r.put("ok", ok);
                    if (ok) okCount++; else failCount++;
                } catch (Throwable ex) {
                    r.put("ok", false);
                    r.put("error", ex.getMessage());
                    failCount++;
                }
                results.put(r);
            }
            out.put("ok", failCount == 0);
            out.put("renamed", okCount);
            out.put("failed", failCount);
            out.put("results", results);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static String batchMoveJson(Context ctx, String pathsJson, String targetDirRel) {
        JSONObject out = new JSONObject();
        int moved = 0, failed = 0;
        try {
            File targetDir = resolveSafe(ctx, targetDirRel);
            if (!targetDir.exists()) targetDir.mkdirs();
            JSONArray arr = new JSONArray(pathsJson != null ? pathsJson : "[]");
            for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i, "");
                try {
                    File src = resolveSafe(ctx, p);
                    if (!src.exists()) { failed++; continue; }
                    File dst = new File(targetDir, src.getName());
                    boolean ok = src.renameTo(dst);
                    if (!ok) {
                        copyRec(src, dst);
                        delRec(src);
                        ok = dst.exists();
                    }
                    if (ok) moved++; else failed++;
                } catch (Throwable ignored) { failed++; }
            }
            out.put("ok", failed == 0);
            out.put("moved", moved);
            out.put("failed", failed);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static String batchDeleteJson(Context ctx, String pathsJson) {
        JSONObject out = new JSONObject();
        int deleted = 0, failed = 0;
        try {
            File base = new ConfigStore(ctx).getSharedDir();
            String baseCanon = base.getCanonicalPath();
            JSONArray arr = new JSONArray(pathsJson != null ? pathsJson : "[]");
            for (int i = 0; i < arr.length(); i++) {
                String p = arr.optString(i, "");
                try {
                    File f = resolveSafe(ctx, p);
                    if (f.getCanonicalPath().equals(baseCanon)) { failed++; continue; }
                    if (f.exists() && delRec(f)) deleted++; else failed++;
                } catch (Throwable ignored) { failed++; }
            }
            out.put("ok", failed == 0);
            out.put("deleted", deleted);
            out.put("failed", failed);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static String metadataJson(Context ctx, String relPath) {
        JSONObject out = new JSONObject();
        try {
            File f = resolveSafe(ctx, relPath);
            if (!f.exists()) throw new IllegalArgumentException("目标不存在");
            String name = f.getName();
            String ext = "";
            int dot = name.lastIndexOf('.');
            if (dot >= 0 && dot < name.length() - 1) ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
            String mime = f.isDirectory() ? "inode/directory" : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mime == null) mime = "application/octet-stream";

            out.put("ok", true);
            out.put("name", name);
            out.put("path", relPath);
            out.put("isDir", f.isDirectory());
            out.put("size", f.isDirectory() ? 0 : f.length());
            out.put("lastModified", f.lastModified());
            out.put("extension", ext);
            out.put("mime", mime);
            out.put("canRead", f.canRead());
            out.put("canWrite", f.canWrite());

            if (!f.isDirectory() && mime.startsWith("image/")) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    out.put("imageWidth", opts.outWidth);
                    out.put("imageHeight", opts.outHeight);
                }
            }
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static String thumbnailJson(Context ctx, String relPath, int maxSize) {
        JSONObject out = new JSONObject();
        int max = Math.max(64, Math.min(maxSize <= 0 ? 320 : maxSize, 720));
        try {
            File f = resolveSafe(ctx, relPath);
            if (!f.exists() || !f.isFile()) throw new IllegalArgumentException("文件不存在");
            String lower = f.getName().toLowerCase(Locale.ROOT);
            Bitmap bmp = null;
            if (lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm") || lower.endsWith(".mov")) {
                MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                try {
                    mmr.setDataSource(f.getAbsolutePath());
                    bmp = mmr.getFrameAtTime(1000000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                } finally {
                    try { mmr.release(); } catch (Throwable ignored) {}
                }
            } else {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
                int sample = 1;
                while (opts.outWidth / sample > max * 2 || opts.outHeight / sample > max * 2) sample *= 2;
                BitmapFactory.Options dOpts = new BitmapFactory.Options();
                dOpts.inSampleSize = sample;
                bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), dOpts);
            }
            if (bmp == null) throw new IllegalStateException("该文件不支持生成缩略图");
            int w = bmp.getWidth(), h = bmp.getHeight();
            float scale = Math.min(1f, (float) max / Math.max(w, h));
            if (scale < 1f) {
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true);
                bmp.recycle();
                bmp = scaled;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 78, bos);
            int finalW = bmp.getWidth(), finalH = bmp.getHeight();
            bmp.recycle();
            String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            out.put("ok", true);
            out.put("width", finalW);
            out.put("height", finalH);
            out.put("dataUri", "data:image/jpeg;base64," + b64);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static synchronized String watchJson(Context ctx, String subPath) {
        return watchJson(ctx, subPath, false);
    }

    public static synchronized String watchJson(Context ctx, String subPath, boolean recursive) {
        JSONObject out = new JSONObject();
        try {
            File base = new ConfigStore(ctx).getSharedDir();
            String baseCanon = base.getCanonicalPath();
            File dir = resolveSafe(ctx, subPath);
            if (!dir.exists() || !dir.isDirectory()) throw new IllegalArgumentException("监听目录不存在");
            List<File> targets = new ArrayList<>();
            targets.add(dir);
            if (recursive) collectSubDirs(dir, targets, 32);
            int mask = FileObserver.CREATE | FileObserver.DELETE | FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE;
            JSONArray added = new JSONArray();
            for (File d : targets) {
                String canon = d.getCanonicalPath();
                if (activeObservers.containsKey(canon)) continue;
                final String relDir = canon.equals(baseCanon) ? ""
                        : canon.substring(baseCanon.length() + 1).replace("\\", "/");
                //noinspection deprecation
                FileObserver obs = new FileObserver(d.getAbsolutePath(), mask) {
                    @Override
                    public void onEvent(int event, String path) {
                        if (path == null) return;
                        String action = (event & FileObserver.CREATE) != 0 ? "created"
                                : ((event & FileObserver.DELETE) != 0 ? "deleted"
                                : ((event & FileObserver.MOVED_TO) != 0 ? "moved" : "modified"));
                        JSONObject ev = new JSONObject();
                        try {
                            ev.put("action", action);
                            ev.put("fileName", path);
                            ev.put("name", path);
                            ev.put("dir", relDir);
                            String fullRel = relDir.isEmpty() ? path : (relDir + "/" + path);
                            ev.put("path", fullRel);
                            ev.put("relPath", fullRel);
                        } catch (Throwable ignored) {}
                        PluginEventBus.getInstance().emit("file.changed", "file_watcher", ev);
                    }
                };
                obs.startWatching();
                activeObservers.put(canon, obs);
                added.put(relDir.isEmpty() ? "/" : relDir);
            }
            out.put("ok", true);
            out.put("watching", subPath == null || subPath.trim().isEmpty() ? "/" : subPath.trim());
            out.put("recursive", recursive);
            out.put("addedDirs", added);
            out.put("activeWatchCount", activeObservers.size());
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private static void collectSubDirs(File rootDir, List<File> out, int limit) {
        if (out.size() >= limit) return;
        File[] cs = rootDir.listFiles();
        if (cs == null) return;
        for (File c : cs) {
            if (out.size() >= limit) return;
            if (c.isDirectory() && !c.getName().startsWith(".")) {
                out.add(c);
                collectSubDirs(c, out, limit);
            }
        }
    }

    public static synchronized String unwatchJson() {
        JSONObject out = new JSONObject();
        try {
            int count = activeObservers.size();
            for (FileObserver obs : activeObservers.values()) {
                try { obs.stopWatching(); } catch (Throwable ignored) {}
            }
            activeObservers.clear();
            out.put("ok", true);
            out.put("stoppedCount", count);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static String textSearchJson(Context ctx, String subPath, String keyword, int maxResults) {
        JSONObject out = new JSONObject();
        JSONArray matches = new JSONArray();
        int limit = Math.max(1, Math.min(maxResults <= 0 ? 50 : maxResults, 200));
        try {
            if (keyword == null || keyword.trim().isEmpty()) throw new IllegalArgumentException("搜索关键词不能为空");
            String kwLower = keyword.trim().toLowerCase(Locale.ROOT);
            File base = new ConfigStore(ctx).getSharedDir();
            String baseCanon = base.getCanonicalPath();
            File dir = resolveSafe(ctx, subPath);
            searchTextRecursive(dir, baseCanon, kwLower, limit, matches);
            out.put("ok", true);
            out.put("keyword", keyword.trim());
            out.put("count", matches.length());
            out.put("matches", matches);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private static void searchTextRecursive(File dir, String baseCanon, String kwLower, int limit, JSONArray out) {
        if (out.length() >= limit) return;
        File[] cs = dir.listFiles();
        if (cs == null) return;
        for (File f : cs) {
            if (out.length() >= limit) return;
            if (f.isDirectory()) {
                searchTextRecursive(f, baseCanon, kwLower, limit, out);
                continue;
            }
            if (!f.isFile() || f.length() > 1024 * 1024) continue;
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (!(n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".json") || n.endsWith(".log")
                    || n.endsWith(".csv") || n.endsWith(".xml") || n.endsWith(".html") || n.endsWith(".js")
                    || n.endsWith(".css") || n.endsWith(".java") || n.endsWith(".py") || n.endsWith(".sh")
                    || n.endsWith(".yml") || n.endsWith(".yaml") || n.endsWith(".ini") || n.endsWith(".conf"))) {
                continue;
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                int lineNo = 0;
                while ((line = br.readLine()) != null && out.length() < limit) {
                    lineNo++;
                    if (line.toLowerCase(Locale.ROOT).contains(kwLower)) {
                        String canon = f.getCanonicalPath();
                        String rel = canon.startsWith(baseCanon + File.separator)
                                ? canon.substring(baseCanon.length() + 1).replace("\\", "/")
                                : f.getName();
                        JSONObject m = new JSONObject();
                        m.put("path", rel);
                        m.put("line", lineNo);
                        m.put("snippet", line.length() > 140 ? line.substring(0, 140) + "..." : line);
                        out.put(m);
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void copyRec(File src, File dst) throws Exception {
        if (src.isDirectory()) {
            if (!dst.exists()) dst.mkdirs();
            File[] cs = src.listFiles();
            if (cs != null) for (File c : cs) copyRec(c, new File(dst, c.getName()));
            return;
        }
        try (FileInputStream fis = new FileInputStream(src); FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
        }
    }

    private static boolean delRec(File f) {
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) delRec(c);
        }
        return f.delete();
    }
}
