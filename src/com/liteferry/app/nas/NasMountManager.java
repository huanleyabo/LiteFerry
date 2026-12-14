package com.liteferry.app.nas;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.StatFs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 多协议 / 多地址 / 多文件夹虚拟挂载与联合池化管理器（Union Pool）：
 * 1. 支持给不同协议（HTTP/WebDAV、FTP、SFTP、SMB）或不同本机 IP 分配不同文件夹。
 * 2. 支持给单个协议或地址分配多个共享文件夹（自动呈现在虚拟根目录下）。
 * 3. 支持「多文件夹合并成一个共享目录（联合存储池）」：
 *    - 读取/浏览时自动合并所有源目录内容，同名子目录无缝融合；
 *    - 写入/上传时自动挑选剩余可用空间最大的底层目录（Most-Free 策略），充分榨干内置存储 + SD 卡 / OTG U 盘空间！
 */
public final class NasMountManager {

    private static final String PREF_NAME = "pocket_nas_mounts";
    private static final String KEY_MOUNTS = "mounts_json";

    public static final String PROTO_HTTP = "HTTP";
    public static final String PROTO_FTP = "FTP";
    public static final String PROTO_SFTP = "SFTP";
    public static final String PROTO_SMB = "SMB";

    public static final class MountRule {
        public final String id;
        public final String alias;
        public final List<String> localPaths; // >= 1 paths; > 1 means Union/Merged Pool!
        public final String protocols;        // "ALL" or comma-separated "HTTP,FTP,SFTP,SMB"
        public final String bindIp;           // "ALL" or specific IP
        public final boolean readOnly;

        public MountRule(String id, String alias, List<String> localPaths, String protocols, String bindIp, boolean readOnly) {
            this.id = (id == null || id.isEmpty()) ? UUID.randomUUID().toString().substring(0, 8) : id;
            this.localPaths = new ArrayList<>();
            if (localPaths != null) {
                for (String p : localPaths) {
                    if (p != null && !p.trim().isEmpty()) {
                        String clean = p.trim();
                        if (!this.localPaths.contains(clean)) this.localPaths.add(clean);
                    }
                }
            }
            String first = this.localPaths.isEmpty() ? "" : this.localPaths.get(0);
            this.alias = sanitizeAlias(alias, first);
            this.protocols = (protocols == null || protocols.trim().isEmpty()) ? "ALL" : protocols.trim().toUpperCase(Locale.US);
            this.bindIp = (bindIp == null || bindIp.trim().isEmpty()) ? "ALL" : bindIp.trim();
            this.readOnly = readOnly;
        }

        public boolean isMerged() {
            return localPaths.size() > 1;
        }

        public String getPrimaryPath() {
            return localPaths.isEmpty() ? "" : localPaths.get(0);
        }

        public boolean hasAnyExistingDir() {
            for (String p : localPaths) {
                if (new File(p).exists()) return true;
            }
            return false;
        }

        /**
         * 联合存储池写入策略（Most-Free）：自动选择可用空间最大的底层目录
         */
        public File pickBestWriteBase() {
            File best = null;
            long bestFree = -1L;
            for (String p : localPaths) {
                File dir = new File(p);
                if (!dir.exists()) dir.mkdirs();
                if (!dir.exists() || !dir.isDirectory()) continue;
                long free = 0L;
                try {
                    StatFs sf = new StatFs(dir.getAbsolutePath());
                    free = sf.getAvailableBytes();
                } catch (Throwable ignored) {
                }
                if (best == null || free > bestFree) {
                    best = dir;
                    bestFree = free;
                }
            }
            return best != null ? best : new File(getPrimaryPath());
        }

        public boolean matches(String protocol, String localIp) {
            if (!"ALL".equals(protocols)) {
                String p = protocol != null ? protocol.toUpperCase(Locale.US) : "";
                boolean hit = false;
                for (String token : protocols.split(",")) {
                    if (token.trim().equals(p)) {
                        hit = true;
                        break;
                    }
                }
                if (!hit) return false;
            }
            if (!"ALL".equals(bindIp)) {
                if (localIp == null || localIp.isEmpty()) return false;
                if (!bindIp.equals(localIp.trim()) && !"127.0.0.1".equals(localIp.trim())) {
                    return false;
                }
            }
            return hasAnyExistingDir();
        }
    }

    public static final class ResolvedTarget {
        public final boolean isVirtualRoot;
        public final File file;                // Primary resolved file (or best write target when creating)
        public final List<File> mergedDirs;    // Non-null when target is a merged directory across multiple pool roots
        public final boolean readOnly;
        public final List<MountRule> rootMounts;
        public final MountRule matchedRule;

        public ResolvedTarget(boolean isVirtualRoot, File file, List<File> mergedDirs, boolean readOnly,
                              List<MountRule> rootMounts, MountRule matchedRule) {
            this.isVirtualRoot = isVirtualRoot;
            this.file = file;
            this.mergedDirs = mergedDirs;
            this.readOnly = readOnly;
            this.rootMounts = rootMounts;
            this.matchedRule = matchedRule;
        }
    }

    private NasMountManager() {}

    private static String sanitizeAlias(String alias, String localPath) {
        String a = alias != null ? alias.trim().replace("/", "_").replace("\\", "_") : "";
        if (a.isEmpty() && localPath != null && !localPath.isEmpty()) {
            a = new File(localPath).getName();
        }
        return a.isEmpty() ? "共享目录" : a;
    }

    public static List<String> parsePathList(String pathsSpec) {
        List<String> out = new ArrayList<>();
        if (pathsSpec == null) return out;
        for (String part : pathsSpec.split("[;\n|]")) {
            String t = part.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    public static synchronized List<MountRule> getAll(Context ctx) {
        List<MountRule> list = new ArrayList<>();
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_MOUNTS, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                List<String> paths = new ArrayList<>();
                JSONArray pa = o.optJSONArray("localPaths");
                if (pa != null) {
                    for (int j = 0; j < pa.length(); j++) {
                        String s = pa.optString(j);
                        if (s != null && !s.trim().isEmpty()) paths.add(s.trim());
                    }
                }
                if (paths.isEmpty() && o.has("localPath")) {
                    paths.addAll(parsePathList(o.optString("localPath")));
                }
                list.add(new MountRule(
                        o.optString("id"),
                        o.optString("alias"),
                        paths,
                        o.optString("protocols", "ALL"),
                        o.optString("bindIp", "ALL"),
                        o.optBoolean("readOnly", false)
                ));
            }
        } catch (Throwable ignored) {
        }
        return list;
    }

    private static synchronized void saveAll(Context ctx, List<MountRule> list) {
        try {
            JSONArray arr = new JSONArray();
            for (MountRule r : list) {
                JSONObject o = new JSONObject();
                o.put("id", r.id);
                o.put("alias", r.alias);
                JSONArray pa = new JSONArray();
                for (String p : r.localPaths) pa.put(p);
                o.put("localPaths", pa);
                o.put("localPath", r.getPrimaryPath());
                o.put("protocols", r.protocols);
                o.put("bindIp", r.bindIp);
                o.put("readOnly", r.readOnly);
                arr.put(o);
            }
            ctx.getApplicationContext()
                    .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_MOUNTS, arr.toString())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    public static synchronized MountRule addMount(Context ctx, String alias, List<String> localPaths,
                                                  String protocols, String bindIp, boolean readOnly) {
        List<MountRule> list = getAll(ctx);
        MountRule rule = new MountRule(null, alias, localPaths, protocols, bindIp, readOnly);
        list.add(rule);
        saveAll(ctx, list);
        return rule;
    }

    public static synchronized boolean removeMount(Context ctx, String id) {
        List<MountRule> list = getAll(ctx);
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).id.equals(id)) {
                list.remove(i);
                removed = true;
            }
        }
        if (removed) saveAll(ctx, list);
        return removed;
    }

    public static List<MountRule> getMatching(Context ctx, String protocol, String localIp) {
        List<MountRule> out = new ArrayList<>();
        for (MountRule r : getAll(ctx)) {
            if (r.matches(protocol, localIp)) out.add(r);
        }
        return out;
    }

    /**
     * 合并多个底层目录的文件列表（同名目录自动融合，同名文件按优先级去重）
     */
    public static List<File> listMergedFiles(List<File> dirs) {
        Map<String, File> byName = new LinkedHashMap<>();
        if (dirs == null) return new ArrayList<>();
        for (File dir : dirs) {
            if (dir == null || !dir.exists() || !dir.isDirectory()) continue;
            File[] children = dir.listFiles();
            if (children == null) continue;
            for (File f : children) {
                String name = f.getName();
                if (name.startsWith(".liteferry_")) continue;
                if (!byName.containsKey(name)) {
                    byName.put(name, f);
                } else if (f.isDirectory() && !byName.get(name).isDirectory()) {
                    byName.put(name, f);
                }
            }
        }
        return new ArrayList<>(byName.values());
    }

    public static ResolvedTarget resolve(Context ctx, File defaultRoot, boolean globalReadOnly,
                                         String protocol, String localIp, String relPath) {
        return resolve(ctx, defaultRoot, globalReadOnly, protocol, localIp, relPath, false);
    }

    public static ResolvedTarget resolve(Context ctx, File defaultRoot, boolean globalReadOnly,
                                         String protocol, String localIp, String relPath, boolean forWrite) {
        List<MountRule> matched = getMatching(ctx, protocol, localIp);
        String clean = relPath == null ? "" : relPath.replace('\\', '/').trim();
        while (clean.startsWith("/")) clean = clean.substring(1);
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);

        if (matched.isEmpty()) {
            File target = clean.isEmpty() ? defaultRoot : new File(defaultRoot, clean);
            if (!isInside(defaultRoot, target)) return null;
            return new ResolvedTarget(false, target, null, globalReadOnly, null, null);
        }

        if (clean.isEmpty()) {
            return new ResolvedTarget(true, defaultRoot, null, true, matched, null);
        }

        int slash = clean.indexOf('/');
        String alias = slash >= 0 ? clean.substring(0, slash) : clean;
        String sub = slash >= 0 ? clean.substring(slash + 1) : "";

        for (MountRule r : matched) {
            if (!r.alias.equals(alias)) continue;
            boolean ro = globalReadOnly || r.readOnly;

            if (!r.isMerged()) {
                File base = new File(r.getPrimaryPath());
                File target = sub.isEmpty() ? base : new File(base, sub);
                if (!isInside(base, target)) return null;
                return new ResolvedTarget(false, target, null, ro, matched, r);
            }

            // Merged / Union Pool Resolution
            List<File> existingDirs = new ArrayList<>();
            File firstExistingFile = null;
            for (String p : r.localPaths) {
                File base = new File(p);
                File cand = sub.isEmpty() ? base : new File(base, sub);
                if (!isInside(base, cand)) return null;
                if (cand.exists()) {
                    if (cand.isDirectory()) {
                        existingDirs.add(cand);
                    } else if (firstExistingFile == null) {
                        firstExistingFile = cand;
                    }
                }
            }

            if (!existingDirs.isEmpty() && !forWrite) {
                return new ResolvedTarget(false, existingDirs.get(0), existingDirs, ro, matched, r);
            }
            if (firstExistingFile != null) {
                return new ResolvedTarget(false, firstExistingFile, null, ro, matched, r);
            }

            // New write target -> pick Most-Free base dir automatically!
            File bestBase = r.pickBestWriteBase();
            File writeTarget = sub.isEmpty() ? bestBase : new File(bestBase, sub);
            if (!isInside(bestBase, writeTarget)) return null;
            return new ResolvedTarget(false, writeTarget, existingDirs.isEmpty() ? null : existingDirs, ro, matched, r);
        }
        return null;
    }

    public static boolean isInside(File base, File target) {
        try {
            String b = base.getCanonicalPath();
            String t = target.getCanonicalPath();
            return t.equals(b) || t.startsWith(b + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    public static String toJson(Context ctx) {
        try {
            JSONArray arr = new JSONArray();
            for (MountRule r : getAll(ctx)) {
                JSONObject o = new JSONObject();
                o.put("id", r.id);
                o.put("alias", r.alias);
                JSONArray pa = new JSONArray();
                long totalFree = 0L;
                for (String p : r.localPaths) {
                    pa.put(p);
                    try {
                        File f = new File(p);
                        if (f.exists()) totalFree += new StatFs(f.getAbsolutePath()).getAvailableBytes();
                    } catch (Throwable ignored) {}
                }
                o.put("localPaths", pa);
                o.put("localPath", r.getPrimaryPath());
                o.put("merged", r.isMerged());
                o.put("poolCount", r.localPaths.size());
                o.put("protocols", r.protocols);
                o.put("bindIp", r.bindIp);
                o.put("readOnly", r.readOnly);
                o.put("exists", r.hasAnyExistingDir());
                o.put("freeBytes", totalFree);
                arr.put(o);
            }
            return "{\"mounts\":" + arr.toString() + "}";
        } catch (Throwable e) {
            return "{\"mounts\":[]}";
        }
    }
}
