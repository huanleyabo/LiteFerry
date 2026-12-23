package com.liteferry.app.plugin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.Map;

/**
 * 轻渡 v9.3 P0 安全体系核心：
 * 1. API 权限三级分类（normal / elevated / dangerous）
 * 2. 插件 manifest.json 声明权限与实际调用强制校验
 * 3. Shell / 截屏 / 剪贴板读取等敏感操作原生交互式授权（本次允许 / 始终允许 / 拒绝）
 * 4. 局域网敏感 API 与外网穿透（Cloudflare / bore）访问 Token 强制鉴权
 */
public final class PluginSecurityManager {

    public static final String ERR_OK = "OK";
    public static final String ERR_PERMISSION_DENIED = "ERR_PERMISSION_DENIED";
    public static final String ERR_USER_CANCELLED = "ERR_USER_CANCELLED";
    public static final String ERR_AUTH_REQUIRED = "ERR_AUTH_REQUIRED";
    public static final String ERR_INVALID_ARGS = "ERR_INVALID_ARGS";
    public static final String ERR_NOT_FOUND = "ERR_NOT_FOUND";
    public static final String ERR_UNSUPPORTED = "ERR_UNSUPPORTED";
    public static final String ERR_INTERNAL = "ERR_INTERNAL";

    private static final String PREF_SEC = "liteferry_security_v93";
    private static final String KEY_API_TOKEN = "lan_api_token";
    private static final String KEY_REQUIRE_LAN_TOKEN = "require_lan_token";

    public interface ConsentCallback {
        void onResult(boolean granted);
    }

    private PluginSecurityManager() {}

    public static String getTierForScope(String scope) {
        if (scope == null) return "normal";
        switch (scope) {
            case "shizuku":
            case "shell":
            case "screenshot":
            case "clipboard":
                return "dangerous";
            case "files":
            case "file":
            case "media":
            case "apps":
            case "transfer":
            case "sync":
            case "wol":
            case "automation":
            case "system":
                return "elevated";
            default:
                return "normal";
        }
    }

    /**
     * 校验插件是否在 manifest.json 的 inject 中声明了对应权限域。
     */
    public static boolean hasDeclaredScope(LiteFerryPlugin plugin, String scope) {
        if (plugin == null || scope == null || scope.isEmpty()) return false;
        if (plugin.builtIn) return true;
        if (plugin.injectServices == null || plugin.injectServices.isEmpty()) return false;
        for (String s : plugin.injectServices) {
            if ("*".equals(s) || scope.equalsIgnoreCase(s)) return true;
            if (("file".equals(scope) && "files".equalsIgnoreCase(s))
                    || ("files".equals(scope) && "file".equalsIgnoreCase(s))) return true;
            if ("clipboard".equals(scope) && ("ui".equalsIgnoreCase(s) || "system".equalsIgnoreCase(s))) return true;
        }
        return false;
    }

    public static String buildErrorJson(String code, String message) {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false);
            o.put("code", code != null ? code : ERR_INTERNAL);
            o.put("error", message != null ? message : "未知错误");
        } catch (Throwable ignored) {}
        return o.toString();
    }

    public static String permissionDeniedJson(String scope) {
        return buildErrorJson(ERR_PERMISSION_DENIED,
                "权限被拒绝：插件未在 manifest.json 的 inject 字段中声明「" + scope + "」(" + getTierForScope(scope) + ") 权限");
    }

    // ==================== 敏感操作交互式授权 ====================

    private static String grantKey(String pluginId, String opKey) {
        return "grant_" + pluginId + "_" + opKey;
    }

    public static boolean isPermanentlyGranted(Context ctx, String pluginId, String opKey) {
        return ctx.getSharedPreferences(PREF_SEC, Context.MODE_PRIVATE)
                .getBoolean(grantKey(pluginId, opKey), false);
    }

    public static void setPermanentGrant(Context ctx, String pluginId, String opKey, boolean allow) {
        ctx.getSharedPreferences(PREF_SEC, Context.MODE_PRIVATE)
                .edit().putBoolean(grantKey(pluginId, opKey), allow).apply();
    }

    public static void revokeAllGrants(Context ctx, String pluginId) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF_SEC, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        String prefix = "grant_" + pluginId + "_";
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith(prefix)) ed.remove(k);
        }
        ed.apply();
    }

    public static JSONArray listGrantsForPlugin(Context ctx, String pluginId) {
        JSONArray arr = new JSONArray();
        SharedPreferences sp = ctx.getSharedPreferences(PREF_SEC, Context.MODE_PRIVATE);
        String prefix = "grant_" + pluginId + "_";
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (e.getKey().startsWith(prefix) && Boolean.TRUE.equals(e.getValue())) {
                arr.put(e.getKey().substring(prefix.length()));
            }
        }
        return arr;
    }

    public static void requestSensitiveConsent(Activity activity, LiteFerryPlugin plugin,
                                               String opKey, String title, String detail,
                                               ConsentCallback cb) {
        if (activity == null || activity.isFinishing() || plugin == null) {
            cb.onResult(false);
            return;
        }
        if (isPermanentlyGranted(activity, plugin.id, opKey)) {
            cb.onResult(true);
            return;
        }
        activity.runOnUiThread(() -> {
            if (activity.isFinishing()) {
                cb.onResult(false);
                return;
            }
            new AlertDialog.Builder(activity)
                    .setTitle("敏感权限授权 · " + title)
                    .setMessage("插件「" + plugin.name + "」请求执行敏感操作：\n" + detail + "\n\n是否允许？")
                    .setNegativeButton("拒绝", (d, w) -> cb.onResult(false))
                    .setNeutralButton("仅本次允许", (d, w) -> cb.onResult(true))
                    .setPositiveButton("始终允许", (d, w) -> {
                        setPermanentGrant(activity, plugin.id, opKey, true);
                        cb.onResult(true);
                    })
                    .setOnCancelListener(d -> cb.onResult(false))
                    .show();
        });
    }

    // ==================== 局域网与外网穿透 Token 鉴权 ====================

    public static synchronized String getOrCreateApiToken(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREF_SEC, Context.MODE_PRIVATE);
        String tok = sp.getString(KEY_API_TOKEN, null);
        if (tok == null || tok.length() < 12) {
            tok = generateToken();
            sp.edit().putString(KEY_API_TOKEN, tok).apply();
        }
        return tok;
    }

    public static synchronized String rotateApiToken(Context ctx) {
        String tok = generateToken();
        ctx.getSharedPreferences(PREF_SEC, Context.MODE_PRIVATE)
                .edit().putString(KEY_API_TOKEN, tok).apply();
        return tok;
    }

    public static boolean isLanTokenRequired(Context ctx) {
        return ctx.getSharedPreferences(PREF_SEC, Context.MODE_PRIVATE)
                .getBoolean(KEY_REQUIRE_LAN_TOKEN, true);
    }

    public static void setLanTokenRequired(Context ctx, boolean required) {
        ctx.getSharedPreferences(PREF_SEC, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_REQUIRE_LAN_TOKEN, required).apply();
    }

    /**
     * 判断请求是否来自外网穿透（Cloudflare Tunnel / 反向代理）或访问敏感端点。
     */
    public static boolean isExternalTunnelRequest(Map<String, String> headers) {
        if (headers == null) return false;
        return headers.containsKey("cf-connecting-ip")
                || headers.containsKey("cf-ray")
                || headers.containsKey("x-forwarded-for");
    }

    public static boolean isValidHttpToken(Context ctx, Map<String, String> headers, Map<String, String> query) {
        String expected = getOrCreateApiToken(ctx);
        String provided = null;
        if (headers != null) {
            provided = headers.get("x-liteferry-token");
            if ((provided == null || provided.isEmpty()) && headers.containsKey("authorization")) {
                String auth = headers.get("authorization");
                if (auth != null && auth.toLowerCase().startsWith("bearer ")) {
                    provided = auth.substring(7).trim();
                }
            }
        }
        if ((provided == null || provided.isEmpty()) && query != null) {
            provided = query.get("token");
        }
        return provided != null && expected.equals(provided.trim());
    }

    private static String generateToken() {
        byte[] b = new byte[12];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(24);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }
}
