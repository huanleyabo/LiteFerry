package com.liteferry.app.plugin;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.liteferry.app.NetworkUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.List;

/**
 * 轻渡 v9.0 插件结构化文档数据库（SQLite 全文检索）+ Wake-on-LAN 远程唤醒引擎。
 */
public class PluginDbEngine extends SQLiteOpenHelper {

    private static final String DB_NAME = "liteferry_plugin_docs_v9.db";
    private static final int DB_VERSION = 1;
    private static final String PREF_WOL = "liteferry_wol_devices_v9";
    private static final String KEY_WOL_LIST = "devices_json";

    private static volatile PluginDbEngine instance;
    private final Context appContext;

    private PluginDbEngine(Context ctx) {
        super(ctx.getApplicationContext(), DB_NAME, null, DB_VERSION);
        this.appContext = ctx.getApplicationContext();
    }

    public static PluginDbEngine getInstance(Context ctx) {
        if (instance == null) {
            synchronized (PluginDbEngine.class) {
                if (instance == null) {
                    instance = new PluginDbEngine(ctx);
                }
            }
        }
        return instance;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS plugin_docs ("
                + "plugin_id TEXT NOT NULL,"
                + "collection TEXT NOT NULL,"
                + "doc_id TEXT NOT NULL,"
                + "body TEXT NOT NULL,"
                + "updated_at INTEGER NOT NULL,"
                + "PRIMARY KEY (plugin_id, collection, doc_id))");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_plugin_docs_col ON plugin_docs(plugin_id, collection, updated_at DESC)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {}

    // ==================== Structured Document DB ====================

    public synchronized String putDocJson(String pluginId, String collection, String docId, String bodyJson) {
        JSONObject out = new JSONObject();
        try {
            String pid = pluginId != null ? pluginId : "default";
            String col = (collection == null || collection.trim().isEmpty()) ? "default" : collection.trim();
            String id = (docId == null || docId.trim().isEmpty()) ? ("doc_" + System.currentTimeMillis()) : docId.trim();
            String body = (bodyJson == null || bodyJson.trim().isEmpty()) ? "{}" : bodyJson;
            long now = System.currentTimeMillis();

            ContentValues cv = new ContentValues();
            cv.put("plugin_id", pid);
            cv.put("collection", col);
            cv.put("doc_id", id);
            cv.put("body", body);
            cv.put("updated_at", now);
            getWritableDatabase().insertWithOnConflict("plugin_docs", null, cv, SQLiteDatabase.CONFLICT_REPLACE);

            out.put("ok", true);
            out.put("id", id);
            out.put("collection", col);
            out.put("updatedAt", now);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public synchronized String getDocJson(String pluginId, String collection, String docId) {
        JSONObject out = new JSONObject();
        try (Cursor c = getReadableDatabase().query(
                "plugin_docs",
                new String[]{"doc_id", "body", "updated_at"},
                "plugin_id=? AND collection=? AND doc_id=?",
                new String[]{pluginId, collection, docId},
                null, null, null)) {
            if (c.moveToFirst()) {
                out.put("ok", true);
                out.put("id", c.getString(0));
                out.put("doc", new JSONObject(c.getString(1)));
                out.put("updatedAt", c.getLong(2));
            } else {
                out.put("ok", false);
                out.put("error", "文档不存在");
            }
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public synchronized String queryDocsJson(String pluginId, String collection, String keyword, int limit) {
        JSONObject out = new JSONObject();
        JSONArray items = new JSONArray();
        int max = Math.max(1, Math.min(limit <= 0 ? 50 : limit, 200));
        try {
            String where = "plugin_id=? AND collection=?";
            String[] args;
            if (keyword != null && !keyword.trim().isEmpty()) {
                where += " AND (body LIKE ? OR doc_id LIKE ?)";
                String like = "%" + keyword.trim() + "%";
                args = new String[]{pluginId, collection, like, like};
            } else {
                args = new String[]{pluginId, collection};
            }
            try (Cursor c = getReadableDatabase().query(
                    "plugin_docs",
                    new String[]{"doc_id", "body", "updated_at"},
                    where, args, null, null, "updated_at DESC", String.valueOf(max))) {
                while (c.moveToNext()) {
                    JSONObject row = new JSONObject();
                    row.put("id", c.getString(0));
                    try { row.put("doc", new JSONObject(c.getString(1))); }
                    catch (Throwable ignored) { row.put("doc", c.getString(1)); }
                    row.put("updatedAt", c.getLong(2));
                    items.put(row);
                }
            }
            out.put("ok", true);
            out.put("count", items.length());
            out.put("items", items);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public synchronized String removeDocJson(String pluginId, String collection, String docId) {
        JSONObject out = new JSONObject();
        try {
            int n = getWritableDatabase().delete("plugin_docs",
                    "plugin_id=? AND collection=? AND doc_id=?",
                    new String[]{pluginId, collection, docId});
            out.put("ok", n > 0);
            out.put("deleted", n);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    // ==================== Wake-on-LAN (WOL) ====================

    public static String sendMagicPacketJson(Context ctx, String macStr, String broadcastIp, int port) {
        JSONObject out = new JSONObject();
        try {
            if (macStr == null || macStr.trim().isEmpty()) {
                throw new IllegalArgumentException("请输入目标电脑的 MAC 地址（如 AA:BB:CC:DD:EE:FF）");
            }
            String clean = macStr.trim().replace("-", ":").replace(".", ":");
            String[] hex = clean.split(":");
            if (hex.length != 6) {
                throw new IllegalArgumentException("MAC 地址格式无效，应为 6 组十六进制（如 AA:BB:CC:DD:EE:FF）");
            }
            byte[] macBytes = new byte[6];
            for (int i = 0; i < 6; i++) {
                macBytes[i] = (byte) Integer.parseInt(hex[i], 16);
            }
            byte[] packet = new byte[6 + 16 * 6];
            for (int i = 0; i < 6; i++) packet[i] = (byte) 0xFF;
            for (int i = 6; i < packet.length; i += 6) {
                System.arraycopy(macBytes, 0, packet, i, 6);
            }

            int p = (port > 0 && port <= 65535) ? port : 9;
            String target = (broadcastIp != null && !broadcastIp.trim().isEmpty()) ? broadcastIp.trim() : "255.255.255.255";

            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setBroadcast(true);
                socket.send(new DatagramPacket(packet, packet.length, InetAddress.getByName(target), p));
                // 同步向当前子网广播地址再发一份，兼容部分屏蔽 255.255.255.255 的路由器
                List<String> ips = NetworkUtils.getLanIpAddresses(ctx);
                if (!ips.isEmpty()) {
                    String[] parts = ips.get(0).split("\\.");
                    if (parts.length == 4) {
                        String subnetBcast = parts[0] + "." + parts[1] + "." + parts[2] + ".255";
                        if (!subnetBcast.equals(target)) {
                            socket.send(new DatagramPacket(packet, packet.length, InetAddress.getByName(subnetBcast), p));
                        }
                    }
                }
            }
            out.put("ok", true);
            out.put("mac", clean.toUpperCase());
            out.put("broadcast", target);
            out.put("port", p);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public synchronized String listWolDevicesJson() {
        JSONObject out = new JSONObject();
        try {
            SharedPreferences sp = appContext.getSharedPreferences(PREF_WOL, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_WOL_LIST, "[]"));
            out.put("ok", true);
            out.put("devices", arr);
        } catch (Throwable t) {
            try { out.put("ok", true); out.put("devices", new JSONArray()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public synchronized String saveWolDeviceJson(String deviceJson) {
        JSONObject out = new JSONObject();
        try {
            JSONObject dev = new JSONObject(deviceJson != null ? deviceJson : "{}");
            String id = dev.optString("id", "").trim();
            if (id.isEmpty()) id = "wol_" + System.currentTimeMillis();
            dev.put("id", id);
            SharedPreferences sp = appContext.getSharedPreferences(PREF_WOL, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_WOL_LIST, "[]"));
            JSONArray next = new JSONArray();
            boolean replaced = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it != null && id.equals(it.optString("id"))) {
                    next.put(dev);
                    replaced = true;
                } else if (it != null) {
                    next.put(it);
                }
            }
            if (!replaced) next.put(dev);
            sp.edit().putString(KEY_WOL_LIST, next.toString()).apply();
            out.put("ok", true);
            out.put("devices", next);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    public synchronized String removeWolDeviceJson(String id) {
        JSONObject out = new JSONObject();
        try {
            SharedPreferences sp = appContext.getSharedPreferences(PREF_WOL, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_WOL_LIST, "[]"));
            JSONArray next = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it != null && (id == null || !id.equals(it.optString("id")))) next.put(it);
            }
            sp.edit().putString(KEY_WOL_LIST, next.toString()).apply();
            out.put("ok", true);
            out.put("devices", next);
        } catch (Throwable t) {
            try { out.put("ok", false); out.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out.toString();
    }
}
