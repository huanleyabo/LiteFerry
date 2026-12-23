package com.liteferry.app.plugin;

import android.content.ContentUris;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import com.liteferry.app.ConfigStore;
import com.liteferry.app.LanShareService;
import com.liteferry.app.NetworkUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 轻渡 v9.0 手机已安装应用管理（免 Root 一键提取 APK）+ 手机真实相册/媒体库免拷贝直出引擎。
 */
public final class PluginDeviceMediaEngine {

    private PluginDeviceMediaEngine() {}

    // ==================== 1. Installed Apps & APK Extraction ====================

    public static String listInstalledAppsJson(Context ctx, boolean includeSystem) {
        JSONObject out = new JSONObject();
        JSONArray arr = new JSONArray();
        try {
            PackageManager pm = ctx.getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            List<JSONObject> rows = new ArrayList<>();
            for (ApplicationInfo ai : apps) {
                boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                if (isSys && !includeSystem) continue;
                if (ai.sourceDir == null) continue;
                File apk = new File(ai.sourceDir);
                if (!apk.exists()) continue;
                String label = String.valueOf(pm.getApplicationLabel(ai));
                String ver = "";
                try {
                    PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                    if (pi != null && pi.versionName != null) ver = pi.versionName;
                } catch (Throwable ignored) {}

                JSONObject item = new JSONObject();
                item.put("packageName", ai.packageName);
                item.put("name", label);
                item.put("versionName", ver);
                item.put("sizeBytes", apk.length());
                item.put("isSystem", isSys);
                item.put("lastModified", apk.lastModified());
                rows.add(item);
            }
            Collections.sort(rows, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return a.optString("name").compareToIgnoreCase(b.optString("name"));
                }
            });
            for (JSONObject r : rows) arr.put(r);
            out.put("ok", true);
            out.put("count", arr.length());
            out.put("apps", arr);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static String extractApkJson(Context ctx, String packageName) {
        JSONObject out = new JSONObject();
        try {
            if (packageName == null || packageName.trim().isEmpty()) {
                throw new IllegalArgumentException("请指定包名");
            }
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(packageName.trim(), 0);
            if (ai == null || ai.sourceDir == null) throw new IllegalArgumentException("找不到该应用的安装包路径");
            File src = new File(ai.sourceDir);
            if (!src.exists() || !src.canRead()) throw new IllegalStateException("无法读取 APK 文件");

            String label = String.valueOf(pm.getApplicationLabel(ai)).replaceAll("[\\\\/:*?\"<>|]", "_").trim();
            if (label.isEmpty()) label = packageName.trim();
            String ver = "";
            try {
                PackageInfo pi = pm.getPackageInfo(packageName.trim(), 0);
                if (pi != null && pi.versionName != null) ver = pi.versionName.replaceAll("[\\\\/:*?\"<>|]", "_");
            } catch (Throwable ignored) {}

            File shared = new ConfigStore(ctx).getSharedDir();
            File apkDir = new File(shared, "APK提取");
            if (!apkDir.exists()) apkDir.mkdirs();
            String fileName = label + (ver.isEmpty() ? "" : ("_v" + ver)) + ".apk";
            File dst = new File(apkDir, fileName);

            try (FileInputStream fis = new FileInputStream(src); FileOutputStream fos = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
            }

            String relPath = "APK提取/" + fileName;
            List<String> ips = NetworkUtils.getLanIpAddresses(ctx);
            String ip = ips.isEmpty() ? "127.0.0.1" : ips.get(0);
            int port = LanShareService.runningPort;
            String dlUrl = "http://" + ip + ":" + port + "/download/"
                    + URLEncoder.encode(relPath, "UTF-8").replace("+", "%20").replace("%2F", "/");

            JSONObject ev = new JSONObject();
            ev.put("fileName", fileName);
            ev.put("path", relPath);
            ev.put("size", dst.length());
            ev.put("source", "apk_extract");
            PluginEventBus.getInstance().emit("transfer.uploaded", "apk_extractor", ev);

            out.put("ok", true);
            out.put("packageName", packageName.trim());
            out.put("name", fileName);
            out.put("path", relPath);
            out.put("size", dst.length());
            out.put("downloadUrl", dlUrl);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    // ==================== 2. Phone Gallery / MediaStore Direct Streaming ====================

    public static String listGalleryJson(Context ctx, String pluginId, String type, int limit) {
        JSONObject out = new JSONObject();
        JSONArray items = new JSONArray();
        int max = Math.max(1, Math.min(limit <= 0 ? 40 : limit, 120));
        String t = (type == null || type.trim().isEmpty()) ? "image" : type.trim().toLowerCase();
        try {
            List<String> ips = NetworkUtils.getLanIpAddresses(ctx);
            String ip = ips.isEmpty() ? "127.0.0.1" : ips.get(0);
            int port = LanShareService.runningPort;
            String pid = (pluginId == null || pluginId.isEmpty()) ? "sample.lan_toolbox" : pluginId;

            Uri uri = "video".equals(t)
                    ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            String[] proj = {
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.MIME_TYPE,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_ADDED
            };
            try (Cursor c = ctx.getContentResolver().query(
                    uri, proj, null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                if (c != null) {
                    int count = 0;
                    while (c.moveToNext() && count < max) {
                        long id = c.getLong(0);
                        String name = c.getString(1);
                        String mime = c.getString(2);
                        long size = c.getLong(3);
                        long dateAdded = c.getLong(4);

                        JSONObject item = new JSONObject();
                        String mediaKey = ("video".equals(t) ? "v_" : "i_") + id;
                        item.put("id", mediaKey);
                        item.put("type", "video".equals(t) ? "video" : "image");
                        item.put("name", name != null ? name : mediaKey);
                        item.put("mime", mime != null ? mime : ("video".equals(t) ? "video/mp4" : "image/jpeg"));
                        item.put("size", size);
                        item.put("dateAdded", dateAdded * 1000L);
                        item.put("streamUrl", "http://" + ip + ":" + port + "/p/" + pid + "/api/media/" + mediaKey);
                        items.put(item);
                        count++;
                    }
                }
            }
            out.put("ok", true);
            out.put("type", "video".equals(t) ? "video" : "image");
            out.put("count", items.length());
            out.put("items", items);
        } catch (Throwable ex) {
            try { out.put("ok", false); out.put("error", ex.getMessage()); out.put("items", items); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public static final class MediaBytes {
        public final byte[] data;
        public final String mime;
        public MediaBytes(byte[] data, String mime) {
            this.data = data;
            this.mime = mime;
        }
    }

    public static MediaBytes readMediaBytes(Context ctx, String mediaKey) {
        try {
            if (mediaKey == null || mediaKey.length() < 3) return null;
            boolean isVideo = mediaKey.startsWith("v_");
            long id = Long.parseLong(mediaKey.substring(2));
            Uri base = isVideo
                    ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            Uri itemUri = ContentUris.withAppendedId(base, id);
            String mime = ctx.getContentResolver().getType(itemUri);
            if (mime == null || mime.isEmpty()) mime = isVideo ? "video/mp4" : "image/jpeg";

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = ctx.getContentResolver().openInputStream(itemUri)) {
                if (is == null) return null;
                byte[] buf = new byte[16384];
                int n, total = 0;
                int limit = 24 * 1024 * 1024; // 24MB inline cap
                while ((n = is.read(buf)) > 0 && total < limit) {
                    bos.write(buf, 0, n);
                    total += n;
                }
            }
            return new MediaBytes(bos.toByteArray(), mime);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
