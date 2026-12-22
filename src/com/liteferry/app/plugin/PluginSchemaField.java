package com.liteferry.app.plugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 轻渡 v7.0 声明式扩展模型（参考 DSH Schema / Slot / HTTP Seam）：
 * - ConfigField：声明式配置表单项（string / number / boolean / select）
 * - SlotSpec：声明式 UI 槽位（launcher.quick_bar 等）
 * - HttpRouteSpec：局域网 HTTP 路由挂载配置（/p/<pluginId>/*）
 */
public final class PluginSchemaField {

    private PluginSchemaField() {}

    public static final class ConfigField {
        public final String key;
        public final String type; // string | number | boolean | select
        public final String label;
        public final String description;
        public final String defaultValue;
        public final List<String> options;

        public ConfigField(String key, String type, String label, String description,
                           String defaultValue, List<String> options) {
            this.key = key;
            this.type = type;
            this.label = label;
            this.description = description;
            this.defaultValue = defaultValue;
            this.options = options != null ? options : Collections.<String>emptyList();
        }

        public static List<ConfigField> parseList(JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<ConfigField> out = new ArrayList<>();
            for (int i = 0; i < arr.length() && i < 24; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String key = o.optString("key", "").trim();
                if (key.isEmpty()) continue;
                String type = o.optString("type", "string").trim().toLowerCase();
                if (!"string".equals(type) && !"number".equals(type)
                        && !"boolean".equals(type) && !"select".equals(type)) {
                    type = "string";
                }
                String label = o.optString("label", key).trim();
                String desc = o.optString("description", "").trim();
                Object defObj = o.opt("default");
                String defVal = defObj == null || defObj == JSONObject.NULL ? "" : String.valueOf(defObj);
                List<String> opts = new ArrayList<>();
                JSONArray optArr = o.optJSONArray("options");
                if (optArr != null) {
                    for (int j = 0; j < optArr.length() && j < 16; j++) {
                        String opt = optArr.optString(j, "").trim();
                        if (!opt.isEmpty()) opts.add(opt);
                    }
                }
                out.add(new ConfigField(key, type, label, desc, defVal, opts));
            }
            return out;
        }
    }

    public static final class SlotSpec {
        public final String slot;   // launcher.quick_bar
        public final String label;
        public final String badge;
        public final String action;

        public SlotSpec(String slot, String label, String badge, String action) {
            this.slot = slot;
            this.label = label;
            this.badge = badge;
            this.action = action;
        }

        public static List<SlotSpec> parseList(JSONArray arr) {
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<SlotSpec> out = new ArrayList<>();
            for (int i = 0; i < arr.length() && i < 6; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String slot = o.optString("slot", "").trim();
                String label = o.optString("label", "").trim();
                if (slot.isEmpty() || label.isEmpty()) continue;
                String badge = o.optString("badge", "").trim();
                String action = o.optString("action", "open").trim();
                out.add(new SlotSpec(slot, label, badge, action));
            }
            return out;
        }
    }

    public static final class HttpRouteSpec {
        public final boolean enabled;
        public final String staticDir;
        public final String defaultPage;
        public final boolean allowLanKv;
        public final boolean exposeEvents;

        public HttpRouteSpec(boolean enabled, String staticDir, String defaultPage,
                             boolean allowLanKv, boolean exposeEvents) {
            this.enabled = enabled;
            this.staticDir = staticDir;
            this.defaultPage = defaultPage;
            this.allowLanKv = allowLanKv;
            this.exposeEvents = exposeEvents;
        }

        public static HttpRouteSpec disabled() {
            return new HttpRouteSpec(false, "", "index.html", false, false);
        }

        public static HttpRouteSpec fromJson(JSONObject o) {
            if (o == null) return disabled();
            boolean enabled = o.optBoolean("enabled", false);
            String staticDir = o.optString("staticDir", "").trim();
            if (staticDir.contains("..")) staticDir = "";
            String defaultPage = o.optString("defaultPage", "index.html").trim();
            if (defaultPage.isEmpty() || defaultPage.contains("..")) defaultPage = "index.html";
            boolean allowLanKv = o.optBoolean("allowLanKv", false);
            boolean exposeEvents = o.optBoolean("exposeEvents", true);
            return new HttpRouteSpec(enabled, staticDir, defaultPage, allowLanKv, exposeEvents);
        }
    }
}
