package com.liteferry.app.plugin;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import com.liteferry.app.ConfigStore;
import com.liteferry.app.R;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 轻渡 v8.0 后台事件驱动自动化引擎（插件不打开也能在后台自动干活）。
 * 支持触发器：transfer.uploaded / transfer.downloaded / note.updated / engine.state_changed / webhook.received / client.online_changed
 * 支持动作：notify（系统通知）/ move_to_dir（自动归档目录）/ auto_unzip（自动安全解压）/ append_note（写入共享便签）/ webhook_post（外部 HTTP 推送）
 */
public class PluginAutomationEngine {

    private static final String PREF_NAME = "liteferry_automations_v8";
    private static final String KEY_RULES = "rules_json";
    public static final String NOTIFY_CHANNEL_ID = "liteferry_plugin_auto";
    private static final int MAX_LOGS = 60;

    private static volatile PluginAutomationEngine instance;
    private final Context appContext;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final java.util.concurrent.ConcurrentHashMap<String, Long> lastIntervalRunMs = new java.util.concurrent.ConcurrentHashMap<>();
    private final Deque<JSONObject> logs = new ArrayDeque<>();
    private final AtomicInteger notifyIdGen = new AtomicInteger(7000);
    private volatile boolean started = false;

    private PluginAutomationEngine(Context context) {
        this.appContext = context.getApplicationContext();
        ensureNotificationChannel();
        startListening();
    }

    public static PluginAutomationEngine getInstance(Context context) {
        if (instance == null) {
            synchronized (PluginAutomationEngine.class) {
                if (instance == null) {
                    instance = new PluginAutomationEngine(context);
                }
            }
        }
        return instance;
    }

    private void startListening() {
        if (started) return;
        started = true;
        PluginEventBus.getInstance().subscribe("*", event -> {
            if (event == null || "automation.executed".equals(event.name)) return;
            executor.execute(() -> evaluateEvent(event));
        });
        // v9.3 P2：周期定时触发器 + 低电量触发器轮询（每 30 秒检查一次）
        scheduler.scheduleAtFixedRate(() -> {
            try {
                long now = System.currentTimeMillis();
                JSONArray rules = loadRules();
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject rule = rules.optJSONObject(i);
                    if (rule == null || !rule.optBoolean("enabled", false)) continue;
                    String ev = rule.optString("event", "").trim();
                    if ("schedule.interval".equals(ev)) {
                        long sec = Math.max(30L, rule.optLong("intervalSec", 300L));
                        String rid = rule.optString("id", "sched_" + i);
                        long prev = lastIntervalRunMs.getOrDefault(rid, 0L);
                        if (now - prev >= sec * 1000L) {
                            lastIntervalRunMs.put(rid, now);
                            JSONObject payload = new JSONObject();
                            payload.put("intervalSec", sec);
                            payload.put("message", "定时触发（每 " + sec + " 秒）");
                            executeAction(rule, new PluginEventBus.EventRecord(now, "schedule.interval", "scheduler", now, payload));
                        }
                    } else if ("battery.low".equals(ev)) {
                        int threshold = rule.optInt("threshold", 20);
                        android.content.Intent bi = appContext.registerReceiver(null, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
                        if (bi != null) {
                            int lv = bi.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
                            int sc = bi.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
                            int pct = (lv >= 0 && sc > 0) ? (lv * 100 / sc) : 100;
                            String rid = rule.optString("id", "bat_" + i);
                            long prev = lastIntervalRunMs.getOrDefault(rid, 0L);
                            if (pct <= threshold && now - prev >= 15 * 60 * 1000L) {
                                lastIntervalRunMs.put(rid, now);
                                JSONObject payload = new JSONObject();
                                payload.put("battery", pct);
                                payload.put("message", "电量低于 " + threshold + "%（当前 " + pct + "%）");
                                executeAction(rule, new PluginEventBus.EventRecord(now, "battery.low", "battery_monitor", now, payload));
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }, 30, 30, java.util.concurrent.TimeUnit.SECONDS);
    }

    public void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                NotificationManager nm = (NotificationManager) appContext.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null && nm.getNotificationChannel(NOTIFY_CHANNEL_ID) == null) {
                    NotificationChannel ch = new NotificationChannel(
                            NOTIFY_CHANNEL_ID, "插件与自动化通知", NotificationManager.IMPORTANCE_DEFAULT);
                    ch.setDescription("轻渡插件及后台自动化规则触发的通知");
                    nm.createNotificationChannel(ch);
                }
            } catch (Throwable ignored) {}
        }
    }

    public void sendSystemNotification(String title, String body) {
        try {
            ensureNotificationChannel();
            NotificationManager nm = (NotificationManager) appContext.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(appContext, NOTIFY_CHANNEL_ID)
                    : new Notification.Builder(appContext);
            b.setSmallIcon(R.drawable.ic_launcher)
                    .setContentTitle(title != null && !title.isEmpty() ? title : "轻渡插件通知")
                    .setContentText(body != null ? body : "")
                    .setAutoCancel(true);
            if (Build.VERSION.SDK_INT >= 16) {
                b.setStyle(new Notification.BigTextStyle().bigText(body != null ? body : ""));
            }
            nm.notify(notifyIdGen.incrementAndGet(), b.build());
        } catch (Throwable ignored) {}
    }

    public synchronized JSONArray loadRules() {
        SharedPreferences sp = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_RULES, null);
        if (raw == null || raw.isEmpty()) {
            return createDefaultPresets();
        }
        try {
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    private JSONArray createDefaultPresets() {
        JSONArray arr = new JSONArray();
        try {
            JSONObject r1 = new JSONObject();
            r1.put("id", "preset_img_archive");
            r1.put("pluginId", "sample.lan_toolbox");
            r1.put("name", "图片上传自动归档");
            r1.put("event", "transfer.uploaded");
            r1.put("extFilter", "jpg,jpeg,png,webp,gif,heic");
            r1.put("action", "move_to_dir");
            r1.put("target", "图片归档");
            r1.put("notify", true);
            r1.put("enabled", false);
            arr.put(r1);

            JSONObject r2 = new JSONObject();
            r2.put("id", "preset_zip_extract");
            r2.put("pluginId", "sample.lan_toolbox");
            r2.put("name", "ZIP 上传自动解压");
            r2.put("event", "transfer.uploaded");
            r2.put("extFilter", "zip");
            r2.put("action", "auto_unzip");
            r2.put("target", "自动解压");
            r2.put("notify", true);
            r2.put("enabled", false);
            arr.put(r2);

            JSONObject r3 = new JSONObject();
            r3.put("id", "preset_webhook_notify");
            r3.put("pluginId", "sample.lan_toolbox");
            r3.put("name", "局域网 Webhook 推送通知");
            r3.put("event", "webhook.received");
            r3.put("extFilter", "");
            r3.put("action", "notify");
            r3.put("target", "收到局域网 Webhook：{{message}}");
            r3.put("notify", true);
            r3.put("enabled", true);
            arr.put(r3);
        } catch (Throwable ignored) {}
        saveRules(arr);
        return arr;
    }

    private synchronized void saveRules(JSONArray arr) {
        SharedPreferences sp = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_RULES, arr.toString()).apply();
    }

    public String listRulesJson() {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", true);
            out.put("rules", loadRules());
        } catch (Throwable ignored) {}
        return out.toString();
    }

    public synchronized String upsertRuleJson(String pluginId, String ruleJsonStr) {
        JSONObject out = new JSONObject();
        try {
            JSONObject rule = new JSONObject(ruleJsonStr != null ? ruleJsonStr : "{}");
            String id = rule.optString("id", "").trim();
            if (id.isEmpty()) id = "auto_" + System.currentTimeMillis();
            rule.put("id", id);
            rule.put("pluginId", pluginId != null ? pluginId : "host");
            if (!rule.has("enabled")) rule.put("enabled", true);

            JSONArray arr = loadRules();
            JSONArray next = new JSONArray();
            boolean replaced = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null && id.equals(item.optString("id"))) {
                    next.put(rule);
                    replaced = true;
                } else if (item != null) {
                    next.put(item);
                }
            }
            if (!replaced) next.put(rule);
            saveRules(next);
            out.put("ok", true);
            out.put("rule", rule);
            out.put("rules", next);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public synchronized String toggleRuleJson(String ruleId, boolean enabled) {
        JSONObject out = new JSONObject();
        try {
            JSONArray arr = loadRules();
            boolean found = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null && ruleId != null && ruleId.equals(item.optString("id"))) {
                    item.put("enabled", enabled);
                    found = true;
                }
            }
            saveRules(arr);
            out.put("ok", found);
            out.put("rules", arr);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public synchronized String removeRuleJson(String ruleId) {
        JSONObject out = new JSONObject();
        try {
            JSONArray arr = loadRules();
            JSONArray next = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null && (ruleId == null || !ruleId.equals(item.optString("id")))) {
                    next.put(item);
                }
            }
            saveRules(next);
            out.put("ok", true);
            out.put("rules", next);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public String getLogsJson(int limit) {
        int max = Math.max(1, Math.min(limit <= 0 ? 30 : limit, MAX_LOGS));
        JSONArray arr = new JSONArray();
        synchronized (logs) {
            int c = 0;
            for (JSONObject o : logs) {
                arr.put(o);
                if (++c >= max) break;
            }
        }
        JSONObject out = new JSONObject();
        try {
            out.put("ok", true);
            out.put("logs", arr);
        } catch (Throwable ignored) {}
        return out.toString();
    }

    private void recordLog(String ruleName, String eventName, boolean ok, String detail) {
        JSONObject log = new JSONObject();
        try {
            log.put("time", System.currentTimeMillis());
            log.put("rule", ruleName);
            log.put("event", eventName);
            log.put("ok", ok);
            log.put("detail", detail);
        } catch (Throwable ignored) {}
        synchronized (logs) {
            logs.addFirst(log);
            while (logs.size() > MAX_LOGS) logs.removeLast();
        }
    }

    private void evaluateEvent(PluginEventBus.EventRecord event) {
        JSONArray rules = loadRules();
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            if (rule == null || !rule.optBoolean("enabled", false)) continue;
            String trigger = rule.optString("event", "").trim();
            if (!matchesTrigger(trigger, event.name)) continue;

            // 扩展名过滤（针对文件类事件）
            String extFilter = rule.optString("extFilter", "").trim().toLowerCase(Locale.ROOT);
            if (!extFilter.isEmpty()) {
                String fname = event.payload.optString("name", event.payload.optString("relPath", "")).toLowerCase(Locale.ROOT);
                boolean extHit = false;
                for (String ext : extFilter.split(",")) {
                    String clean = ext.trim().replace(".", "");
                    if (!clean.isEmpty() && fname.endsWith("." + clean)) {
                        extHit = true;
                        break;
                    }
                }
                if (!extHit) continue;
            }

            executeAction(rule, event);
        }
    }

    private static boolean matchesTrigger(String pattern, String eventName) {
        if (pattern.isEmpty() || "*".equals(pattern)) return true;
        if (pattern.endsWith(".*")) {
            return eventName.startsWith(pattern.substring(0, pattern.length() - 1));
        }
        return pattern.equals(eventName);
    }

    private void executeAction(JSONObject rule, PluginEventBus.EventRecord event) {
        String ruleName = rule.optString("name", rule.optString("id", "自动化规则"));
        String action = rule.optString("action", "notify");
        String target = rule.optString("target", "");
        boolean alsoNotify = rule.optBoolean("notify", false);

        try {
            if ("notify".equals(action)) {
                String msg = renderTemplate(target.isEmpty() ? ("事件 " + event.name + " 已触发") : target, event.payload);
                sendSystemNotification(ruleName, msg);
                recordLog(ruleName, event.name, true, msg);
            } else if ("move_to_dir".equals(action)) {
                String relPath = event.payload.optString("relPath", "");
                if (relPath.isEmpty()) return;
                ConfigStore store = new ConfigStore(appContext);
                File base = store.getSharedDir();
                File src = new File(base, relPath);
                if (!src.exists() || !src.isFile()) return;
                String subDir = target.isEmpty() ? "自动归档" : target.replace("..", "").replaceAll("^/+|/+$", "");
                File dstDir = new File(base, subDir);
                if (!dstDir.exists()) //noinspection ResultOfMethodCallIgnored
                    dstDir.mkdirs();
                File dst = new File(dstDir, src.getName());
                if (dst.exists()) {
                    dst = new File(dstDir, System.currentTimeMillis() + "_" + src.getName());
                }
                boolean moved = src.renameTo(dst);
                String msg = moved ? ("已归档 " + src.getName() + " → " + subDir + "/") : ("归档失败：" + src.getName());
                if (alsoNotify) sendSystemNotification(ruleName, msg);
                recordLog(ruleName, event.name, moved, msg);
            } else if ("auto_unzip".equals(action)) {
                String relPath = event.payload.optString("relPath", "");
                if (relPath.isEmpty()) return;
                ConfigStore store = new ConfigStore(appContext);
                File base = store.getSharedDir();
                File zipFile = new File(base, relPath);
                if (!zipFile.exists() || !zipFile.isFile()) return;
                String subDir = target.isEmpty() ? "自动解压" : target.replace("..", "").replaceAll("^/+|/+$", "");
                String folderName = zipFile.getName().replaceAll("(?i)\\.zip$", "");
                File outDir = new File(new File(base, subDir), folderName);
                int count = safeUnzip(zipFile, outDir);
                String msg = "已解压 " + zipFile.getName() + "（" + count + " 个文件）→ " + subDir + "/" + folderName;
                if (alsoNotify) sendSystemNotification(ruleName, msg);
                recordLog(ruleName, event.name, true, msg);
            } else if ("append_note".equals(action)) {
                ConfigStore store = new ConfigStore(appContext);
                String text = renderTemplate(target.isEmpty() ? ("事件：" + event.name) : target, event.payload);
                store.upsertNote("", ruleName, text, "automation", "自动化引擎");
                if (alsoNotify) sendSystemNotification(ruleName, "已写入便签：" + text);
                recordLog(ruleName, event.name, true, "已写入共享便签");
            } else if ("webhook_post".equals(action)) {
                if (target.startsWith("http://") || target.startsWith("https://")) {
                    HttpURLConnection conn = (HttpURLConnection) new URL(target).openConnection();
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(4000);
                    conn.setReadTimeout(5000);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    byte[] data = event.toJson().toString().getBytes(StandardCharsets.UTF_8);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(data);
                    }
                    int code = conn.getResponseCode();
                    conn.disconnect();
                    String msg = "Webhook 推送 HTTP " + code + " → " + target;
                    if (alsoNotify) sendSystemNotification(ruleName, msg);
                    recordLog(ruleName, event.name, code >= 200 && code < 400, msg);
                }
            }
        } catch (Throwable t) {
            recordLog(ruleName, event.name, false, t.getMessage() != null ? t.getMessage() : "执行失败");
        }
    }

    private static String renderTemplate(String tpl, JSONObject payload) {
        if (tpl == null) return "";
        String out = tpl;
        try {
            java.util.Iterator<String> it = payload.keys();
            while (it.hasNext()) {
                String k = it.next();
                out = out.replace("{{" + k + "}}", String.valueOf(payload.opt(k)));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static int safeUnzip(File zipFile, File destDir) throws Exception {
        if (!destDir.exists()) //noinspection ResultOfMethodCallIgnored
            destDir.mkdirs();
        String destCanon = destDir.getCanonicalPath() + File.separator;
        int count = 0;
        byte[] buf = new byte[8192];
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                File out = new File(destDir, entry.getName());
                if (!out.getCanonicalPath().startsWith(destCanon)) {
                    throw new SecurityException("拦截非法压缩路径（Zip-Slip）");
                }
                if (entry.isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    out.mkdirs();
                } else {
                    File parent = out.getParentFile();
                    if (parent != null && !parent.exists()) //noinspection ResultOfMethodCallIgnored
                        parent.mkdirs();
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
}
