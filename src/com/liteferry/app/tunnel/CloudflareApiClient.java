package com.liteferry.app.tunnel;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 原生 Android Cloudflare API 自动化客户端（v1.9.0）：
 * - 智能识别各种粘贴格式：纯 API Token、带 Bearer 前缀、整段 curl 命令、以及 "邮箱:GlobalAPIKey"
 * - 优先从 Zone 响应直接提取 Account ID，兼容新版 Account API Token（不依赖 GET /accounts 权限）
 * - 支持一键配置固定域名 Tunnel 路由，以及为 TCP/FTP 模式一键绑定灰云（仅 DNS）CNAME 记录
 */
public final class CloudflareApiClient {

    private static final Pattern BEARER_PATTERN =
            Pattern.compile("Bearer\\s+([A-Za-z0-9_\\-\\.]+)", Pattern.CASE_INSENSITIVE);

    public static final class FixedRule {
        public final String subdomain;
        public final String serviceUrl;

        public FixedRule(String subdomain, String serviceUrl) {
            this.subdomain = cleanSubdomain(subdomain);
            this.serviceUrl = cleanServiceUrl(serviceUrl);
        }

        public static String cleanDomain(String raw) {
            if (raw == null) return "";
            String s = raw.trim()
                    .replace("。", ".")
                    .replace(" ", "")
                    .replace("\t", "")
                    .replace("\r", "")
                    .replace("\n", "");
            s = s.replaceFirst("^(?i)https?://", "");
            int slash = s.indexOf('/');
            if (slash >= 0) s = s.substring(0, slash);
            return s.replaceAll("^\\.+|\\.+$", "");
        }

        public static String cleanSubdomain(String raw) {
            if (raw == null) return "@";
            String s = raw.trim()
                    .replace("。", ".")
                    .replace(" ", "")
                    .replaceFirst("^(?i)https?://", "")
                    .replaceAll("/.*$", "")
                    .replaceAll("^\\.+|\\.+$", "");
            return s.isEmpty() ? "@" : s;
        }

        public static String cleanServiceUrl(String raw) {
            if (raw == null) return "";
            String s = raw.trim()
                    .replace("：", ":")
                    .replace("。", ".")
                    .replace(" ", "")
                    .replace("\t", "")
                    .replace("\r", "")
                    .replace("\n", "");
            if (s.isEmpty()) return "";
            if (s.matches("^\\d+$")) {
                return "http://127.0.0.1:" + s;
            }
            String scheme = "http://";
            String rest = s;
            if (s.toLowerCase().startsWith("http://")) {
                scheme = "http://";
                rest = s.substring(7);
            } else if (s.toLowerCase().startsWith("https://")) {
                scheme = "https://";
                rest = s.substring(8);
            } else if (s.toLowerCase().startsWith("tcp://")) {
                scheme = "tcp://";
                rest = s.substring(6);
            } else if (s.toLowerCase().startsWith("ssh://")) {
                scheme = "ssh://";
                rest = s.substring(6);
            }
            int slash = rest.indexOf('/');
            if (slash >= 0) {
                rest = rest.substring(0, slash);
            }
            int q = rest.indexOf('?');
            if (q >= 0) {
                rest = rest.substring(0, q);
            }
            return scheme + rest;
        }

        public String fullHostname(String rootDomain) {
            String cleanRoot = cleanDomain(rootDomain);
            String cleanSub = cleanSubdomain(subdomain);
            if (cleanSub.isEmpty() || "@".equals(cleanSub) || cleanSub.equalsIgnoreCase(cleanRoot)) {
                return cleanRoot;
            }
            String suffix = "." + cleanRoot.toLowerCase();
            if (cleanSub.toLowerCase().endsWith(suffix)) {
                return cleanSub;
            }
            return cleanSub + "." + cleanRoot;
        }
    }

    public interface Callback {
        void onProgress(String message);
    }

    private static final class AuthCredential {
        final String bearerToken;
        final String authEmail;
        final String authKey;

        AuthCredential(String bearerToken, String authEmail, String authKey) {
            this.bearerToken = bearerToken;
            this.authEmail = authEmail;
            this.authKey = authKey;
        }
    }

    private CloudflareApiClient() {}

    private static AuthCredential parseCredential(String rawInput) throws IOException {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            throw new IOException("请先在「固定域名」模式中填写 Cloudflare API 令牌");
        }
        String raw = rawInput.trim();

        Matcher m = BEARER_PATTERN.matcher(raw);
        if (m.find()) {
            return new AuthCredential(m.group(1).trim(), null, null);
        }

        String cleaned = raw.replace("\r", "").replace("\n", "").replace("\"", "").replace("'", "").trim();

        int colon = cleaned.indexOf(':');
        if (colon > 0 && cleaned.substring(0, colon).contains("@")) {
            String email = cleaned.substring(0, colon).trim();
            String key = cleaned.substring(colon + 1).trim();
            if (!email.isEmpty() && !key.isEmpty()) {
                return new AuthCredential(null, email, key);
            }
        }

        if (cleaned.matches("^[0-9a-fA-F]{37}$")) {
            throw new IOException("你粘贴的是 Global API Key（37位），请改成「你的邮箱:密钥」格式，或改粘页面上方点「创建令牌」生成的 API Token");
        }

        return new AuthCredential(cleaned, null, null);
    }

    /**
     * 为 TCP / FTP 穿透创建或更新一条灰云（仅 DNS，proxied=false）CNAME 记录。
     */
    public static String upsertGreyCname(
            String apiTokenRaw,
            String rootDomain,
            String subdomain,
            String targetHost,
            Callback cb
    ) throws Exception {
        AuthCredential cred = parseCredential(apiTokenRaw);
        String domain = FixedRule.cleanDomain(rootDomain);
        if (domain.isEmpty()) {
            throw new IOException("请先在「固定域名」模式中填写已托管到 Cloudflare 的域名");
        }
        String sub = FixedRule.cleanSubdomain(subdomain);
        String host;
        if ("@".equals(sub) || sub.isEmpty() || sub.equalsIgnoreCase(domain)) {
            host = domain;
        } else if (sub.toLowerCase().endsWith("." + domain.toLowerCase())) {
            host = sub;
        } else {
            host = sub + "." + domain;
        }
        String cleanTarget = FixedRule.cleanDomain(targetHost);
        if (cleanTarget.isEmpty()) cleanTarget = "bore.pub";

        cb.onProgress("正在查询域名 [" + domain + "]...");
        String encDomain = URLEncoder.encode(domain, "UTF-8");
        JSONArray zones = cfRequest("GET", "/zones?name=" + encDomain, cred, null).getJSONArray("result");
        if (zones.length() == 0) {
            throw new IOException("未在 Cloudflare 找到域名 " + domain + "，请确认域名已添加且状态为 Active");
        }
        String zoneId = zones.getJSONObject(0).getString("id");

        String encHost = URLEncoder.encode(host, "UTF-8");
        JSONArray allRecs = cfRequest(
                "GET",
                "/zones/" + zoneId + "/dns_records?name=" + encHost,
                cred,
                null
        ).getJSONArray("result");

        String existingCnameId = null;
        for (int i = 0; i < allRecs.length(); i++) {
            JSONObject rec = allRecs.getJSONObject(i);
            String type = rec.optString("type", "");
            String recId = rec.optString("id", "");
            if ("CNAME".equalsIgnoreCase(type) && existingCnameId == null) {
                existingCnameId = recId;
            } else if ("A".equalsIgnoreCase(type) || "AAAA".equalsIgnoreCase(type)) {
                cb.onProgress("清理同名冲突记录 (" + type + "): " + host);
                cfRequest("DELETE", "/zones/" + zoneId + "/dns_records/" + recId, cred, null);
            }
        }

        JSONObject dnsBody = new JSONObject();
        dnsBody.put("type", "CNAME");
        dnsBody.put("name", host);
        dnsBody.put("content", cleanTarget);
        dnsBody.put("proxied", false);

        if (existingCnameId != null) {
            cfRequest("PUT", "/zones/" + zoneId + "/dns_records/" + existingCnameId, cred, dnsBody.toString());
            cb.onProgress("已更新灰云 CNAME: " + host + " -> " + cleanTarget + "（仅 DNS）");
        } else {
            cfRequest("POST", "/zones/" + zoneId + "/dns_records", cred, dnsBody.toString());
            cb.onProgress("已新建灰云 CNAME: " + host + " -> " + cleanTarget + "（仅 DNS）");
        }
        return host;
    }

    public static String autoConfigure(
            String apiTokenRaw,
            String rootDomain,
            String tunnelName,
            List<FixedRule> rules,
            Callback cb
    ) throws Exception {
        AuthCredential cred = parseCredential(apiTokenRaw);
        String domain = FixedRule.cleanDomain(rootDomain);
        String tName = (tunnelName == null || tunnelName.trim().isEmpty()) ? "huoyun-home" : tunnelName.trim();

        cb.onProgress("1/5 正在验证凭据并查询域名 [" + domain + "]...");
        String encDomain = URLEncoder.encode(domain, "UTF-8");
        JSONArray zones = cfRequest("GET", "/zones?name=" + encDomain, cred, null).getJSONArray("result");
        if (zones.length() == 0) {
            throw new IOException("未在 Cloudflare 找到域名 " + domain + "，请确认域名已添加且状态为 Active（有效）");
        }
        JSONObject zoneObj = zones.getJSONObject(0);
        String zoneId = zoneObj.getString("id");

        String accountId = "";
        JSONObject acctObj = zoneObj.optJSONObject("account");
        if (acctObj != null) {
            accountId = acctObj.optString("id", "");
        }
        if (accountId.isEmpty()) {
            JSONArray accounts = cfRequest("GET", "/accounts", cred, null).getJSONArray("result");
            if (accounts.length() == 0) {
                throw new IOException("未查到 Cloudflare 账户，请确认令牌包含 Account 权限");
            }
            accountId = accounts.getJSONObject(0).getString("id");
        }
        cb.onProgress("    已获取 Zone ID 与 Account ID");

        cb.onProgress("2/5 正在创建或复用隧道 [" + tName + "]...");
        String encName = URLEncoder.encode(tName, "UTF-8");
        JSONArray existing = cfRequest(
                "GET",
                "/accounts/" + accountId + "/cfd_tunnel?name=" + encName + "&is_deleted=false",
                cred,
                null
        ).getJSONArray("result");

        String tunnelId;
        if (existing.length() > 0) {
            tunnelId = existing.getJSONObject(0).getString("id");
            cb.onProgress("    已复用现有隧道: " + tunnelId);
        } else {
            byte[] secretBytes = new byte[32];
            new SecureRandom().nextBytes(secretBytes);
            String secretB64 = Base64.encodeToString(secretBytes, Base64.NO_WRAP);
            JSONObject createBody = new JSONObject();
            createBody.put("name", tName);
            createBody.put("tunnel_secret", secretB64);
            createBody.put("config_src", "cloudflare");
            JSONObject created = cfRequest(
                    "POST",
                    "/accounts/" + accountId + "/cfd_tunnel",
                    cred,
                    createBody.toString()
            ).getJSONObject("result");
            tunnelId = created.getString("id");
            cb.onProgress("    已新建隧道: " + tunnelId);
        }

        cb.onProgress("3/5 正在写入 " + rules.size() + " 条内网路由规则...");
        JSONArray ingress = new JSONArray();
        for (FixedRule r : rules) {
            JSONObject item = new JSONObject();
            item.put("hostname", r.fullHostname(domain));
            item.put("service", r.serviceUrl);
            JSONObject originReq = new JSONObject();
            originReq.put("noTLSVerify", true);
            item.put("originRequest", originReq);
            ingress.put(item);
        }
        JSONObject fallback = new JSONObject();
        fallback.put("service", "http_status:404");
        ingress.put(fallback);

        JSONObject cfgWrapper = new JSONObject();
        JSONObject cfgInner = new JSONObject();
        cfgInner.put("ingress", ingress);
        cfgWrapper.put("config", cfgInner);

        cfRequest(
                "PUT",
                "/accounts/" + accountId + "/cfd_tunnel/" + tunnelId + "/configurations",
                cred,
                cfgWrapper.toString()
        );

        cb.onProgress("4/5 正在自动配置 DNS CNAME 记录...");
        String cnameTarget = tunnelId + ".cfargotunnel.com";
        for (FixedRule r : rules) {
            String host = r.fullHostname(domain);
            String encHost = URLEncoder.encode(host, "UTF-8");
            JSONArray recs = cfRequest(
                    "GET",
                    "/zones/" + zoneId + "/dns_records?type=CNAME&name=" + encHost,
                    cred,
                    null
            ).getJSONArray("result");

            JSONObject dnsBody = new JSONObject();
            dnsBody.put("type", "CNAME");
            dnsBody.put("name", host);
            dnsBody.put("content", cnameTarget);
            dnsBody.put("proxied", true);

            if (recs.length() > 0) {
                String recId = recs.getJSONObject(0).getString("id");
                cfRequest("PUT", "/zones/" + zoneId + "/dns_records/" + recId, cred, dnsBody.toString());
                cb.onProgress("    已更新 DNS: https://" + host);
            } else {
                cfRequest("POST", "/zones/" + zoneId + "/dns_records", cred, dnsBody.toString());
                cb.onProgress("    已新建 DNS: https://" + host);
            }
        }

        cb.onProgress("5/5 正在获取 Tunnel Token...");
        JSONObject tokenResp = cfRequest(
                "GET",
                "/accounts/" + accountId + "/cfd_tunnel/" + tunnelId + "/token",
                cred,
                null
        );
        String tunnelToken = tokenResp.getString("result");
        cb.onProgress("全部自动配置完成！");
        return tunnelToken;
    }

    private static JSONObject cfRequest(String method, String path, AuthCredential cred, String jsonBody) throws Exception {
        URL url = new URL("https://api.cloudflare.com/client/v4" + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        if (cred.authEmail != null && cred.authKey != null) {
            conn.setRequestProperty("X-Auth-Email", cred.authEmail);
            conn.setRequestProperty("X-Auth-Key", cred.authKey);
        } else {
            conn.setRequestProperty("Authorization", "Bearer " + cred.bearerToken);
        }
        conn.setRequestProperty("Content-Type", "application/json");

        if (jsonBody != null) {
            conn.setDoOutput(true);
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }

        int code = conn.getResponseCode();
        InputStream stream = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (stream != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
        }
        conn.disconnect();

        String raw = sb.toString();
        if (code < 200 || code >= 300) {
            throw new IOException("HTTP " + code + ": " + raw);
        }
        JSONObject obj = new JSONObject(raw);
        if (!obj.optBoolean("success", false)) {
            throw new IOException("Cloudflare API 错误: " + obj.optString("errors", raw));
        }
        return obj;
    }
}
