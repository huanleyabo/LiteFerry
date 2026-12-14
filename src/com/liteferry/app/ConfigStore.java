package com.liteferry.app;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;

public class ConfigStore {
    public static class ShareConfig {
        public final String siteTitle;
        public final String announcement;
        public final int port;
        public final boolean allowGuestUpload;
        public final boolean allowGuestDelete;
        public final boolean allowWebSettings;

        public ShareConfig(String siteTitle, String announcement, int port,
                           boolean allowGuestUpload, boolean allowGuestDelete, boolean allowWebSettings) {
            this.siteTitle = siteTitle;
            this.announcement = announcement;
            this.port = port;
            this.allowGuestUpload = allowGuestUpload;
            this.allowGuestDelete = allowGuestDelete;
            this.allowWebSettings = allowWebSettings;
        }

        public JSONObject toPublicJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("site_title", siteTitle);
            obj.put("announcement", announcement);
            obj.put("port", port);
            obj.put("allow_guest_upload", allowGuestUpload);
            obj.put("allow_guest_delete", allowGuestDelete);
            obj.put("allow_web_settings", allowWebSettings);
            return obj;
        }
    }

    private final Context context;
    private final SharedPreferences prefs;

    public ConfigStore(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences("lan_share_prefs", Context.MODE_PRIVATE);
    }

    private static boolean isLegacyTitle(String t) {
        if (t == null) return true;
        String s = t.trim();
        if (s.isEmpty()) return true;
        return s.contains("热点") || s.contains("快传") || s.contains("会传")
                || s.contains("中心") || s.contains("轻渡")
                || s.contains("文件共享") || s.contains("共享空间");
    }

    public synchronized ShareConfig getConfig() {
        String title = prefs.getString("site_title", "LiteFerry Space");
        boolean migrated = false;
        if (isLegacyTitle(title)) {
            title = "LiteFerry Space";
            migrated = true;
        }
        String ann = prefs.getString("announcement", "欢迎访问 LiteFerry Space，点击文件即可直接下载。");
        if (ann != null && (ann.contains("手机轻渡站") || ann.contains("热点快传") || ann.contains("轻渡局域网传输站"))) {
            ann = "欢迎访问 LiteFerry Space，点击文件即可直接下载。";
            migrated = true;
        }
        if (migrated) {
            prefs.edit().putString("site_title", title).putString("announcement", ann).apply();
        }
        int port = prefs.getInt("port", 8080);
        boolean up = prefs.getBoolean("allow_guest_upload", true);
        boolean del = prefs.getBoolean("allow_guest_delete", false);
        boolean webSet = prefs.getBoolean("allow_web_settings", false);
        return new ShareConfig(title, ann, port, up, del, webSet);
    }

    public synchronized void saveConfig(ShareConfig cfg) {
        String t = cfg.siteTitle.length() > 80 ? cfg.siteTitle.substring(0, 80) : cfg.siteTitle;
        String a = cfg.announcement.length() > 300 ? cfg.announcement.substring(0, 300) : cfg.announcement;
        int p = Math.max(1024, Math.min(65535, cfg.port));
        prefs.edit()
                .putString("site_title", t)
                .putString("announcement", a)
                .putInt("port", p)
                .putBoolean("allow_guest_upload", cfg.allowGuestUpload)
                .putBoolean("allow_guest_delete", cfg.allowGuestDelete)
                .putBoolean("allow_web_settings", cfg.allowWebSettings)
                .apply();
    }

    /** 网页端仅在 App 开启允许后，才可修改标题与公告；绝不允许网页端篡改端口或权限 */
    public synchronized void updateDisplayOnlyFromWeb(JSONObject body) {
        ShareConfig cur = getConfig();
        String newTitle = body.optString("site_title", cur.siteTitle).trim();
        if (newTitle.isEmpty()) newTitle = cur.siteTitle;
        String newAnn = body.has("announcement") ? body.optString("announcement", "").trim() : cur.announcement;
        saveConfig(new ShareConfig(newTitle, newAnn, cur.port, cur.allowGuestUpload, cur.allowGuestDelete, cur.allowWebSettings));
    }

    public static class NotesState {
        public final JSONArray items;
        public final long version;

        public NotesState(JSONArray items, long version) {
            this.items = items;
            this.version = version;
        }
    }

    private JSONArray loadNotesArray() {
        String raw = prefs.getString("shared_notes_json", null);
        if (raw != null) {
            try {
                return new JSONArray(raw);
            } catch (Exception ignored) {}
        }
        // Migrate legacy single note if present
        JSONArray arr = new JSONArray();
        String legacy = prefs.getString("shared_note_content", "");
        if (legacy != null && !legacy.trim().isEmpty()) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", "n_legacy_" + System.currentTimeMillis());
                o.put("title", "便签");
                o.put("content", legacy);
                o.put("updated_at", prefs.getLong("shared_note_updated_at", System.currentTimeMillis()));
                arr.put(o);
            } catch (Exception ignored) {}
        }
        return arr;
    }

    public synchronized NotesState getNotesState() {
        return new NotesState(loadNotesArray(), prefs.getLong("shared_notes_version", 0L));
    }

    public synchronized long getNotesVersion() {
        return prefs.getLong("shared_notes_version", 0L);
    }

    public synchronized NotesState upsertNote(String id, String title, String content) {
        return upsertNote(id, title, content, "host", "主机");
    }

    public synchronized NotesState upsertNote(String id, String title, String content, String ownerId, String ownerLabel) {
        String safeTitle = title != null ? title.trim() : "";
        String safeContent = content != null ? content : "";
        if (safeTitle.length() > 80) safeTitle = safeTitle.substring(0, 80);
        if (safeContent.length() > 100_000) safeContent = safeContent.substring(0, 100_000);
        if (safeTitle.isEmpty()) {
            String firstLine = safeContent.trim().split("\r?\n")[0].trim();
            safeTitle = firstLine.length() > 24 ? firstLine.substring(0, 24) + "…" : (firstLine.isEmpty() ? "新便签" : firstLine);
        }

        JSONArray oldArr = loadNotesArray();
        JSONArray newArr = new JSONArray();
        long now = System.currentTimeMillis();
        String noteId = (id != null && !id.trim().isEmpty()) ? id.trim() : ("n_" + now + "_" + (int)(Math.random() * 9000 + 1000));

        try {
            JSONObject item = new JSONObject();
            item.put("id", noteId);
            item.put("title", safeTitle);
            item.put("content", safeContent);
            String finalOwnerId = (ownerId != null && !ownerId.trim().isEmpty()) ? ownerId.trim() : "host";
            String finalOwnerLabel = (ownerLabel != null && !ownerLabel.trim().isEmpty()) ? ownerLabel.trim() : "主机";
            for (int k = 0; k < oldArr.length(); k++) {
                JSONObject ex = oldArr.optJSONObject(k);
                if (ex != null && noteId.equals(ex.optString("id"))) {
                    String exOwner = ex.optString("owner_id", "");
                    if (!exOwner.isEmpty()) {
                        finalOwnerId = exOwner;
                        finalOwnerLabel = ex.optString("owner_label", finalOwnerLabel);
                    }
                    break;
                }
            }
            item.put("owner_id", finalOwnerId);
            item.put("owner_label", finalOwnerLabel);
            item.put("updated_at", now);
            newArr.put(item);

            for (int i = 0; i < oldArr.length(); i++) {
                JSONObject existing = oldArr.optJSONObject(i);
                if (existing != null && !noteId.equals(existing.optString("id"))) {
                    newArr.put(existing);
                }
            }
        } catch (Exception ignored) {}

        long nextVer = prefs.getLong("shared_notes_version", 0L) + 1L;
        prefs.edit()
                .putString("shared_notes_json", newArr.toString())
                .putLong("shared_notes_version", nextVer)
                .commit();
        return new NotesState(newArr, nextVer);
    }

    public synchronized NotesState deleteNote(String id) {
        JSONArray oldArr = loadNotesArray();
        JSONArray newArr = new JSONArray();
        for (int i = 0; i < oldArr.length(); i++) {
            JSONObject existing = oldArr.optJSONObject(i);
            if (existing != null && (id == null || !id.equals(existing.optString("id")))) {
                newArr.put(existing);
            }
        }
        long nextVer = prefs.getLong("shared_notes_version", 0L) + 1L;
        prefs.edit()
                .putString("shared_notes_json", newArr.toString())
                .putLong("shared_notes_version", nextVer)
                .commit();
        return new NotesState(newArr, nextVer);
    }

    // ========== Reusable File Bundle Templates ==========
    public File getTemplatesRootDir() {
        File base = new File(context.getFilesDir(), "file_templates");
        if (!base.exists()) base.mkdirs();
        return base;
    }

    public File getTemplateDir(String id) {
        String safeId = (id == null ? "tpl" : id.replaceAll("[^a-zA-Z0-9_-]", ""));
        if (safeId.isEmpty()) safeId = "tpl";
        File dir = new File(getTemplatesRootDir(), safeId);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static void countFilesAndSize(File dir, long[] out) {
        File[] list = dir != null ? dir.listFiles() : null;
        if (list == null) return;
        for (File f : list) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                countFilesAndSize(f, out);
            } else {
                out[0]++;
                out[1] += f.length();
            }
        }
    }

    public static int copyDirContents(File srcDir, File dstDir) {
        if (srcDir == null || !srcDir.exists() || !srcDir.isDirectory()) return 0;
        if (!dstDir.exists()) dstDir.mkdirs();
        File[] list = srcDir.listFiles();
        if (list == null) return 0;
        int copied = 0;
        for (File f : list) {
            if (f.getName().startsWith(".")) continue;
            File target = new File(dstDir, f.getName());
            if (f.isDirectory()) {
                if (!target.exists()) target.mkdirs();
                copied += copyDirContents(f, target);
            } else {
                try (java.io.FileInputStream fis = new java.io.FileInputStream(f);
                     java.io.FileOutputStream fos = new java.io.FileOutputStream(target)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
                    copied++;
                } catch (Exception ignored) {}
            }
        }
        return copied;
    }

    private static void clearDirContents(File dir) {
        File[] list = dir != null ? dir.listFiles() : null;
        if (list == null) return;
        for (File f : list) {
            if (f.getName().startsWith(".")) continue;
            LanHttpServer.deleteRecursively(f);
        }
    }

    public synchronized JSONArray getFileTemplates() {
        String raw = prefs.getString("file_templates_json", "[]");
        JSONArray out = new JSONArray();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                if (id.isEmpty()) continue;
                File dir = new File(getTemplatesRootDir(), id);
                long[] stats = new long[]{0L, 0L};
                if (dir.exists()) countFilesAndSize(dir, stats);
                JSONObject enriched = new JSONObject();
                enriched.put("id", id);
                enriched.put("name", o.optString("name", "未命名模版"));
                enriched.put("created_at", o.optLong("created_at", 0L));
                enriched.put("file_count", stats[0]);
                enriched.put("total_size", stats[1]);
                out.put(enriched);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public synchronized String createFileTemplate(String name) {
        String safeName = (name == null || name.trim().isEmpty()) ? "自定义文件模版" : name.trim();
        String id = "ftpl_" + System.currentTimeMillis();
        getTemplateDir(id);
        JSONArray oldArr = getFileTemplates();
        JSONArray newArr = new JSONArray();
        try {
            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("name", safeName);
            item.put("created_at", System.currentTimeMillis());
            newArr.put(item);
            for (int i = 0; i < oldArr.length(); i++) {
                JSONObject existing = oldArr.optJSONObject(i);
                if (existing != null) {
                    JSONObject clean = new JSONObject();
                    clean.put("id", existing.optString("id"));
                    clean.put("name", existing.optString("name"));
                    clean.put("created_at", existing.optLong("created_at", 0L));
                    newArr.put(clean);
                }
            }
        } catch (Exception ignored) {}
        prefs.edit().putString("file_templates_json", newArr.toString()).commit();
        return id;
    }

    public synchronized String saveCurrentSharedAsTemplate(String name) {
        File shared = getSharedDir();
        long[] stats = new long[]{0L, 0L};
        countFilesAndSize(shared, stats);
        File[] top = shared.listFiles();
        boolean hasAny = false;
        if (top != null) {
            for (File f : top) {
                if (!f.getName().startsWith(".")) { hasAny = true; break; }
            }
        }
        if (!hasAny) return null;
        String id = createFileTemplate(name);
        copyDirContents(shared, getTemplateDir(id));
        return id;
    }

    public synchronized void renameFileTemplate(String id, String newName) {
        if (id == null || newName == null || newName.trim().isEmpty()) return;
        JSONArray oldArr = getFileTemplates();
        JSONArray newArr = new JSONArray();
        try {
            for (int i = 0; i < oldArr.length(); i++) {
                JSONObject existing = oldArr.optJSONObject(i);
                if (existing == null) continue;
                JSONObject clean = new JSONObject();
                clean.put("id", existing.optString("id"));
                clean.put("name", id.equals(existing.optString("id")) ? newName.trim() : existing.optString("name"));
                clean.put("created_at", existing.optLong("created_at", 0L));
                newArr.put(clean);
            }
        } catch (Exception ignored) {}
        prefs.edit().putString("file_templates_json", newArr.toString()).commit();
    }

    public synchronized void deleteFileTemplate(String id) {
        if (id == null) return;
        JSONArray oldArr = getFileTemplates();
        JSONArray newArr = new JSONArray();
        try {
            for (int i = 0; i < oldArr.length(); i++) {
                JSONObject existing = oldArr.optJSONObject(i);
                if (existing == null || id.equals(existing.optString("id"))) continue;
                JSONObject clean = new JSONObject();
                clean.put("id", existing.optString("id"));
                clean.put("name", existing.optString("name"));
                clean.put("created_at", existing.optLong("created_at", 0L));
                newArr.put(clean);
            }
        } catch (Exception ignored) {}
        prefs.edit().putString("file_templates_json", newArr.toString()).commit();
        File dir = new File(getTemplatesRootDir(), id);
        if (dir.exists()) LanHttpServer.deleteRecursively(dir);
    }

    public int deployFileTemplate(String id, boolean clearExisting) {
        File tplDir = new File(getTemplatesRootDir(), id);
        if (!tplDir.exists() || !tplDir.isDirectory()) return 0;
        File shared = getSharedDir();
        if (clearExisting) clearDirContents(shared);
        return copyDirContents(tplDir, shared);
    }

    // ========== Complete File Manager Utilities (Copy / Move / Rename / Zip / Unzip / Stats) ==========
    public static boolean isSameOrSubDir(File parent, File candidate) {
        try {
            String p = parent.getCanonicalPath();
            String c = candidate.getCanonicalPath();
            return c.equals(p) || c.startsWith(p + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    public static File uniqueTarget(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = (dot > 0 && !f.isDirectory()) ? name.substring(0, dot) : name;
        String ext = (dot > 0 && !f.isDirectory()) ? name.substring(dot) : "";
        int i = 1;
        while (f.exists()) {
            f = new File(dir, base + " (" + i + ")" + ext);
            i++;
        }
        return f;
    }

    public static boolean copyFileOrDir(File src, File dstDir) {
        if (src == null || !src.exists() || dstDir == null) return false;
        if (src.isDirectory() && isSameOrSubDir(src, dstDir)) return false;
        if (!dstDir.exists()) dstDir.mkdirs();
        File target = uniqueTarget(dstDir, src.getName());
        if (src.isDirectory()) {
            if (!target.mkdirs() && !target.exists()) return false;
            copyDirContents(src, target);
            return true;
        } else {
            try (java.io.FileInputStream fis = new java.io.FileInputStream(src);
                 java.io.FileOutputStream fos = new java.io.FileOutputStream(target)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = fis.read(buf)) != -1) fos.write(buf, 0, n);
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    }

    public static boolean moveFileOrDir(File src, File dstDir) {
        if (src == null || !src.exists() || dstDir == null) return false;
        if (src.isDirectory() && isSameOrSubDir(src, dstDir)) return false;
        try {
            if (src.getParentFile() != null && src.getParentFile().getCanonicalPath().equals(dstDir.getCanonicalPath())) {
                return true;
            }
        } catch (Exception ignored) {}
        if (!dstDir.exists()) dstDir.mkdirs();
        File target = uniqueTarget(dstDir, src.getName());
        if (src.renameTo(target)) return true;
        if (copyFileOrDir(src, dstDir)) {
            LanHttpServer.deleteRecursively(src);
            return true;
        }
        return false;
    }

    public static File renameFileOrDir(File src, String newName) {
        if (src == null || !src.exists() || newName == null) return null;
        String clean = newName.trim().replaceAll("[\\\\/:*?\"<>|]", "");
        if (clean.isEmpty() || ".".equals(clean) || "..".equals(clean)) return null;
        File dst = new File(src.getParentFile(), clean);
        if (dst.exists()) return null;
        return src.renameTo(dst) ? dst : null;
    }

    public static boolean zipFiles(java.util.List<File> sources, File outZip) {
        if (sources == null || sources.isEmpty() || outZip == null) return false;
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(
                new java.io.BufferedOutputStream(new java.io.FileOutputStream(outZip)))) {
            for (File src : sources) {
                if (src != null && src.exists()) {
                    zipEntryRecursive(src, src.getName(), zos);
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void zipEntryRecursive(File file, String entryName, java.util.zip.ZipOutputStream zos) throws Exception {
        if (file.isDirectory()) {
            String dirEntry = entryName.endsWith("/") ? entryName : (entryName + "/");
            zos.putNextEntry(new java.util.zip.ZipEntry(dirEntry));
            zos.closeEntry();
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) {
                    if (!c.getName().startsWith(".")) {
                        zipEntryRecursive(c, dirEntry + c.getName(), zos);
                    }
                }
            }
        } else {
            zos.putNextEntry(new java.util.zip.ZipEntry(entryName));
            try (java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = fis.read(buf)) != -1) zos.write(buf, 0, n);
            }
            zos.closeEntry();
        }
    }

    public static int unzipArchive(File zipFile, File destDir) {
        if (zipFile == null || !zipFile.exists() || destDir == null) return -1;
        if (!destDir.exists()) destDir.mkdirs();
        int count = 0;
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(
                new java.io.BufferedInputStream(new java.io.FileInputStream(zipFile)))) {
            String destCanonical = destDir.getCanonicalPath();
            java.util.zip.ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                if (name == null || name.isEmpty()) continue;
                File out = new File(destDir, name);
                String outCanonical = out.getCanonicalPath();
                if (!outCanonical.equals(destCanonical) && !outCanonical.startsWith(destCanonical + File.separator)) {
                    continue; // Zip-Slip protection
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                } else {
                    File parent = out.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                        int n;
                        while ((n = zis.read(buf)) != -1) fos.write(buf, 0, n);
                    }
                    count++;
                }
                zis.closeEntry();
            }
            return count;
        } catch (Exception e) {
            return -1;
        }
    }

    public static long[] collectRecursiveStats(File f) {
        long[] res = new long[]{0L, 0L, 0L}; // files, dirs, bytes
        collectStatsHelper(f, res);
        return res;
    }

    private static void collectStatsHelper(File f, long[] res) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            res[1]++;
            File[] list = f.listFiles();
            if (list != null) {
                for (File c : list) {
                    if (!c.getName().startsWith(".")) collectStatsHelper(c, res);
                }
            }
        } else {
            res[0]++;
            res[2] += f.length();
        }
    }

    public File getSharedDir() {
        File base = context.getExternalFilesDir("shared_files");
        if (base == null) base = new File(context.getFilesDir(), "shared_files");
        if (!base.exists()) base.mkdirs();
        return base;
    }

    // ========== Custom Download Directory (SAF Tree URI / Default Download/) ==========
    public synchronized String getCustomDownloadTreeUri() {
        return prefs.getString("custom_download_tree_uri", "");
    }

    public synchronized String getDownloadDirLabel() {
        String uri = getCustomDownloadTreeUri();
        if (uri == null || uri.isEmpty()) return "默认：Download/";
        String lbl = prefs.getString("custom_download_dir_label", "");
        return (lbl != null && !lbl.isEmpty()) ? lbl : "已选自定义目录";
    }

    public synchronized void setCustomDownloadDir(String treeUri, String label) {
        prefs.edit()
                .putString("custom_download_tree_uri", treeUri == null ? "" : treeUri)
                .putString("custom_download_dir_label", label == null ? "" : label)
                .apply();
    }

    public synchronized void resetDownloadDir() {
        prefs.edit()
                .remove("custom_download_tree_uri")
                .remove("custom_download_dir_label")
                .apply();
    }

    /**
     * Save a file into the user-configured download directory (custom SAF folder if set, else system Download/).
     * Returns the saved display path on success, or throws an exception on failure.
     */
    public String saveFileToDownloadDir(File srcFile, String mimeType) throws Exception {
        if (srcFile == null || !srcFile.isFile()) throw new Exception("文件不存在");
        String safeMime = (mimeType == null || mimeType.isEmpty()) ? "application/octet-stream" : mimeType;
        String treeStr = getCustomDownloadTreeUri();
        if (treeStr != null && !treeStr.isEmpty()) {
            Uri treeUri = Uri.parse(treeStr);
            String treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId);
            Uri newDoc = DocumentsContract.createDocument(context.getContentResolver(), parentDocUri, safeMime, srcFile.getName());
            if (newDoc == null) throw new Exception("无法在自定义目录创建文件，请重新选择目录");
            try (java.io.InputStream in = new java.io.FileInputStream(srcFile);
                 java.io.OutputStream out = context.getContentResolver().openOutputStream(newDoc)) {
                if (out == null) throw new Exception("无法写入自定义目录");
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.flush();
            }
            return getDownloadDirLabel() + "/" + srcFile.getName();
        }
        if (Build.VERSION.SDK_INT >= 29) {
            Uri insertedUri = null;
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, srcFile.getName());
                values.put(MediaStore.Downloads.MIME_TYPE, safeMime);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                values.put(MediaStore.Downloads.IS_PENDING, 1);
                insertedUri = context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (insertedUri == null) throw new Exception("无法创建下载文件");
                try (java.io.InputStream in = new java.io.FileInputStream(srcFile);
                     java.io.OutputStream out = context.getContentResolver().openOutputStream(insertedUri)) {
                    if (out == null) throw new Exception("无法写入下载目录");
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.flush();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Downloads.IS_PENDING, 0);
                context.getContentResolver().update(insertedUri, done, null, null);
                return "Download/" + srcFile.getName();
            } catch (Exception e) {
                if (insertedUri != null) {
                    try { context.getContentResolver().delete(insertedUri, null, null); } catch (Exception ignored) {}
                }
                throw e;
            }
        }
        throw new UnsupportedOperationException("LEGACY_API");
    }

    /**
     * Safely clean ONLY orphan .uploading_* temp fragments and app cacheDir.
     * NEVER deletes normal shared files or file templates.
     * @param minAgeMs Only remove .uploading_* files older than minAgeMs (0 = remove all .uploading_*)
     * @return array [deletedCount, freedBytes]
     */
    public long[] cleanOrphanCache(long minAgeMs) {
        long[] res = new long[]{0L, 0L};
        long now = System.currentTimeMillis();
        cleanUploadingInDir(getSharedDir(), now, minAgeMs, res);
        File cacheDir = context.getCacheDir();
        if (cacheDir != null && cacheDir.exists()) {
            cleanDirFiles(cacheDir, res);
        }
        return res;
    }

    private void cleanUploadingInDir(File dir, long now, long minAgeMs, long[] res) {
        if (dir == null || !dir.isDirectory()) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.isDirectory()) {
                if (!f.getName().startsWith(".")) cleanUploadingInDir(f, now, minAgeMs, res);
            } else if (f.getName().startsWith(".uploading_")) {
                if (minAgeMs <= 0 || (now - f.lastModified() >= minAgeMs)) {
                    long len = f.length();
                    if (f.delete()) {
                        res[0]++;
                        res[1] += len;
                    }
                }
            }
        }
    }

    private void cleanDirFiles(File dir, long[] res) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.isDirectory()) {
                cleanDirFiles(f, res);
                f.delete();
            } else {
                long len = f.length();
                if (f.delete()) {
                    res[0]++;
                    res[1] += len;
                }
            }
        }
    }

    public String getFilesSignature() {
        long[] acc = new long[]{1469598103934665603L};
        hashDirEntries(getSharedDir(), "", acc);
        return Long.toHexString(acc[0]);
    }

    private void hashDirEntries(File dir, String prefix, long[] acc) {
        if (dir == null || !dir.isDirectory()) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        java.util.Arrays.sort(list, (a, b) -> a.getName().compareTo(b.getName()));
        for (File f : list) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            String key = prefix + "/" + n + "|" + (f.isDirectory() ? "D" : f.length()) + "|" + f.lastModified();
            for (int i = 0; i < key.length(); i++) {
                acc[0] ^= key.charAt(i);
                acc[0] *= 1099511628211L;
            }
            if (f.isDirectory()) hashDirEntries(f, prefix + "/" + n, acc);
        }
    }

    public synchronized String getNoteOwnerId(String id) {
        JSONArray arr = loadNotesArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id != null && id.equals(o.optString("id"))) {
                String oid = o.optString("owner_id", "");
                return oid.isEmpty() ? "host" : oid;
            }
        }
        return "host";
    }

    // ========== File Ownership Metadata ==========
    private JSONObject loadFileOwners() {
        String raw = prefs.getString("file_owners_json", "{}");
        try { return new JSONObject(raw); } catch (Exception e) { return new JSONObject(); }
    }

    public synchronized void setFileOwner(String relPath, String ownerId, String ownerLabel) {
        if (relPath == null || relPath.isEmpty()) return;
        JSONObject map = loadFileOwners();
        try {
            JSONObject rec = new JSONObject();
            rec.put("owner_id", (ownerId == null || ownerId.isEmpty()) ? "host" : ownerId);
            rec.put("owner_label", (ownerLabel == null || ownerLabel.isEmpty()) ? "主机" : ownerLabel);
            map.put(relPath, rec);
            prefs.edit().putString("file_owners_json", map.toString()).apply();
        } catch (Exception ignored) {}
    }

    public synchronized String getFileOwnerId(String relPath) {
        JSONObject rec = loadFileOwners().optJSONObject(relPath);
        if (rec == null) return "host";
        String oid = rec.optString("owner_id", "");
        return oid.isEmpty() ? "host" : oid;
    }

    public synchronized String getFileOwnerLabel(String relPath) {
        JSONObject rec = loadFileOwners().optJSONObject(relPath);
        if (rec == null) return "主机";
        String lbl = rec.optString("owner_label", "");
        return lbl.isEmpty() ? "主机" : lbl;
    }

    public synchronized void moveFileOwner(String oldRel, String newRel) {
        if (oldRel == null || newRel == null) return;
        JSONObject map = loadFileOwners();
        JSONObject rec = map.optJSONObject(oldRel);
        if (rec != null) {
            try {
                map.remove(oldRel);
                map.put(newRel, rec);
                prefs.edit().putString("file_owners_json", map.toString()).apply();
            } catch (Exception ignored) {}
        }
    }

    public synchronized void removeFileOwner(String relPath) {
        if (relPath == null) return;
        JSONObject map = loadFileOwners();
        if (map.has(relPath)) {
            map.remove(relPath);
            prefs.edit().putString("file_owners_json", map.toString()).apply();
        }
    }
}
