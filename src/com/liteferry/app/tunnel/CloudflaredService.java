package com.liteferry.app.tunnel;

import com.liteferry.app.R;
import com.liteferry.app.TunnelActivity;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import com.liteferry.app.plugin.PluginEventBus;
import org.json.JSONObject;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 后台高速保活服务 v1.9.0：
 * 1. 支持 Cloudflare 随机 HTTP 隧道、固定域名隧道、以及基于内置 bore 引擎的免费裸 TCP / FTP 穿透；
 * 2. 断线/进程异常退出自动重连（指数退避自愈）+ 监听网络切换；
 * 3. 支持「换节点重连」一键刷新边缘节点或重新建立 TCP 通道；
 * 4. 持有高性能 WiFi 锁与 CPU 唤醒锁，并自动剥离本地代理环境变量。
 */
public class CloudflaredService extends Service {
    public static final String ACTION_START = "com.liteferry.app.tunnel.START";
    public static final String ACTION_STOP = "com.liteferry.app.tunnel.STOP";
    public static final String ACTION_RECONNECT = "com.liteferry.app.tunnel.RECONNECT";
    public static final String ACTION_UPDATE = "com.liteferry.app.tunnel.UPDATE";

    public static final String MODE_QUICK = "quick";
    public static final String MODE_FIXED = "fixed";
    public static final String MODE_TCP = "tcp";

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_TARGETS = "targets";
    public static final String EXTRA_TCP_RULES = "tcp_rules";
    public static final String EXTRA_BORE_SERVER = "bore_server";
    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_PROTOCOL = "protocol";
    public static final String EXTRA_LOG = "log";
    public static final String EXTRA_SUMMARY = "summary";
    public static final String EXTRA_TARGET_URL = "target_url";
    public static final String EXTRA_PUBLIC_URL = "public_url";
    public static final String EXTRA_TCP_SERVER_IP = "tcp_server_ip";

    private static final String CHANNEL_ID = "liteferry_tunnel_channel";
    private static final int NOTIFICATION_ID = 3001;
    private static final Pattern TRY_CF_PATTERN =
            Pattern.compile("https://([a-z0-9-]+)\\.trycloudflare\\.com(?![/\\w])");
    private static final Pattern LOCATION_PATTERN =
            Pattern.compile("location=([a-zA-Z0-9]+)");
    private static final Pattern PROTOCOL_PATTERN =
            Pattern.compile("protocol=([a-zA-Z0-9]+)");
    private static final Pattern BORE_LISTENING_PATTERN =
            Pattern.compile("listening at\\s+([^:\\s]+):(\\d+)");
    private static final Pattern BORE_REMOTE_PORT_PATTERN =
            Pattern.compile("remote_port=(\\d+)");

    private static volatile boolean sRunning = false;
    private static volatile String sRunningMode = MODE_QUICK;
    private static volatile String sLastSummary = "未启动";
    public static volatile String LIVE_TCP_SERVER_IP = "";
    public static final ConcurrentHashMap<String, String> LIVE_URLS = new ConcurrentHashMap<>();

    private final List<Process> processes = new CopyOnWriteArrayList<>();
    private final Set<String> connectedLocations = new LinkedHashSet<>();
    private volatile String activeProtocol = "";
    private ExecutorService executor;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private ConnectivityManager.NetworkCallback networkCallback;

    private String lastMode = MODE_QUICK;
    private ArrayList<String> lastTargets = new ArrayList<>();
    private ArrayList<String> lastTcpRules = new ArrayList<>();
    private String lastBoreServer = "bore.pub";
    private String lastToken = "";
    private String lastProtocol = "auto";
    private volatile int generation = 0;

    public static boolean isServiceRunning() {
        return sRunning;
    }

    public static String getRunningMode() {
        return sRunningMode;
    }

    public static boolean isVpnActive(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network[] nets = cm.getAllNetworks();
            for (Network n : nets) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    public static String getLastSummary() {
        return sLastSummary;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopAllProcesses(true);
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_RECONNECT.equals(action)) {
            if (!sRunning) return START_NOT_STICKY;
            broadcastLog(MODE_TCP.equals(lastMode)
                    ? "正在重新连接 TCP / FTP 中转节点..."
                    : "正在切换 Cloudflare 边缘节点重新连接...");
            startTunnelsInternal(lastMode, lastTargets, lastTcpRules, lastBoreServer, lastToken, lastProtocol);
            return START_STICKY;
        }

        if (ACTION_START.equals(action)) {
            String mode = intent.getStringExtra(EXTRA_MODE);
            ArrayList<String> targets = intent.getStringArrayListExtra(EXTRA_TARGETS);
            ArrayList<String> tcpRules = intent.getStringArrayListExtra(EXTRA_TCP_RULES);
            String boreServer = intent.getStringExtra(EXTRA_BORE_SERVER);
            String rawToken = intent.getStringExtra(EXTRA_TOKEN);
            String protocol = intent.getStringExtra(EXTRA_PROTOCOL);
            if (protocol == null || protocol.trim().isEmpty()) {
                protocol = "auto";
            }
            if (boreServer == null || boreServer.trim().isEmpty()) {
                boreServer = "bore.pub";
            }
            String extractedToken = extractToken(rawToken);
            if (mode == null || mode.trim().isEmpty()) {
                mode = !extractedToken.isEmpty() ? MODE_FIXED : MODE_QUICK;
            }
            lastMode = mode;
            lastTargets = targets == null ? new ArrayList<>() : new ArrayList<>(targets);
            lastTcpRules = tcpRules == null ? new ArrayList<>() : new ArrayList<>(tcpRules);
            lastBoreServer = boreServer.trim();
            lastToken = extractedToken;
            lastProtocol = protocol;
            startTunnelsInternal(lastMode, lastTargets, lastTcpRules, lastBoreServer, lastToken, lastProtocol);
        }
        return START_STICKY;
    }

    private void startTunnelsInternal(
            String mode,
            ArrayList<String> targets,
            ArrayList<String> tcpRules,
            String boreServer,
            String token,
            String protocol
    ) {
        stopAllProcesses(false);
        final int myGen = ++generation;

        File resolvFile;
        File caCertFile;
        try {
            resolvFile = ensureResolvConf();
            caCertFile = ensureCaCertBundle();
        } catch (IOException e) {
            broadcastLog("错误：初始化 DNS/CA 证书失败 - " + e.getMessage());
            stopSelf();
            return;
        }

        sRunning = true;
        sRunningMode = mode;
        LIVE_URLS.clear();
        LIVE_TCP_SERVER_IP = "";
        synchronized (connectedLocations) {
            connectedLocations.clear();
        }
        activeProtocol = "";
        acquirePerformanceLocks();
        registerNetworkMonitor();
        executor = Executors.newCachedThreadPool();

        if (MODE_TCP.equals(mode)) {
            File boreBin = new File(getApplicationInfo().nativeLibraryDir, "libbore.so");
            if (!boreBin.exists()) {
                broadcastLog("错误：未找到内置 bore TCP 引擎（仅支持 ARM64 安卓设备）");
                stopAllProcesses(true);
                stopSelf();
                return;
            }
            String label = "正在启动 " + tcpRules.size() + " 条 TCP/FTP 穿透...";
            startInForeground(label);
            broadcastSummary(label);

            executor.execute(() -> {
                String resolvedIp = resolveRealIpv4(boreServer);
                if (!resolvedIp.isEmpty()) {
                    LIVE_TCP_SERVER_IP = resolvedIp;
                    broadcastTcpServerIp(resolvedIp);
                    broadcastLog("中转节点 " + boreServer + " 已解析真实 IPv4: " + resolvedIp);
                } else {
                    broadcastLog("提示：未解析到 IPv4，将直接用域名连接 " + boreServer);
                }
                final String connectHost = !resolvedIp.isEmpty() ? resolvedIp : boreServer;
                for (String rule : tcpRules) {
                    if (!sRunning || generation != myGen) break;
                    executor.execute(() -> runBoreWithAutoReconnect(myGen, boreBin, resolvFile, boreServer, connectHost, rule));
                }
            });
            return;
        }

        File bin = new File(getApplicationInfo().nativeLibraryDir, "libcloudflared.so");
        if (!bin.exists()) {
            broadcastLog("错误：未找到内置 cloudflared 引擎（仅支持 ARM64 安卓设备）");
            stopAllProcesses(true);
            stopSelf();
            return;
        }

        String modeLabel = MODE_FIXED.equals(mode)
                ? "固定域名连接中 (" + protocol + ")..."
                : "正在启动 " + (targets == null ? 0 : targets.size()) + " 条免费隧道...";
        startInForeground(modeLabel);
        broadcastSummary(modeLabel);

        String effectiveProto = protocol;
        if ("auto".equals(protocol) && isVpnActive(this)) {
            effectiveProto = "http2";
            broadcastLog("检测到手机已开启 VPN/梯子：已自动切为 HTTP/2 防超时（缺点：未在梯子绕过本软件时会消耗梯子流量）");
        }
        final String runProto = effectiveProto;
        if (MODE_FIXED.equals(mode) && !token.isEmpty()) {
            executor.execute(() -> runWithAutoReconnect(myGen, bin, resolvFile, caCertFile, null, token, runProto));
        } else if (targets != null) {
            for (String target : targets) {
                executor.execute(() -> runWithAutoReconnect(myGen, bin, resolvFile, caCertFile, target, "", runProto));
            }
        }
    }


    private boolean isFakeOrPrivateIpv4(byte[] addr) {
        if (addr == null || addr.length != 4) return true;
        int b0 = addr[0] & 0xFF;
        int b1 = addr[1] & 0xFF;
        // 198.18.0.0/15 is Clash/VPN Fake-IP pool; 127.0.0.0/8 loopback; 0.0.0.0/8
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return true;
        if (b0 == 127 || b0 == 0) return true;
        return false;
    }

    private String resolveRealIpv4(String host) {
        if (host == null || host.trim().isEmpty()) return "";
        String clean = host.trim();
        if (clean.matches("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) {
            return clean;
        }
        // 1. Prefer real IPv4 from system DNS (skip IPv6 and 198.18.x.x Fake-IP)
        try {
            InetAddress[] all = InetAddress.getAllByName(clean);
            for (InetAddress a : all) {
                if (a instanceof Inet4Address && !isFakeOrPrivateIpv4(a.getAddress())) {
                    return a.getHostAddress();
                }
            }
            broadcastLog("检测到系统 DNS 返回了 IPv6 或 VPN 虚拟 IP，正在通过 DoH 获取真实 IPv4...");
        } catch (Exception ignored) {}

        // 2. Fallback to AliDNS DoH (JSON A record) to bypass IPv6-only or Fake-IP DNS
        try {
            String urlStr = "https://223.5.5.5/resolve?name=" + URLEncoder.encode(clean, "UTF-8") + "&type=A";
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            if (conn.getResponseCode() == 200) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    String ln;
                    while ((ln = br.readLine()) != null) sb.append(ln);
                }
                Matcher m = Pattern.compile("\"data\"\\s*:\\s*\"(\\d+\\.\\d+\\.\\d+\\.\\d+)\"").matcher(sb.toString());
                while (m.find()) {
                    String ip = m.group(1);
                    if (!ip.startsWith("198.18.") && !ip.startsWith("198.19.")) {
                        return ip;
                    }
                }
            }
            conn.disconnect();
        } catch (Exception ignored) {}
        return "";
    }

    private void runBoreWithAutoReconnect(
            int myGen,
            File boreBin,
            File resolvFile,
            String serverDisplayHost,
            String connectHost,
            String rule
    ) {
        // rule format: proto|localHost:localPort|preferPort|label
        String[] parts = rule.split("\\|", -1);
        String proto = parts.length > 0 ? parts[0] : "ftp";
        String localAddr = parts.length > 1 ? parts[1] : "";
        String preferPortStr = parts.length > 2 ? parts[2] : "0";
        String label = parts.length > 3 && !parts[3].isEmpty() ? parts[3] : localAddr;

        String localHost = "127.0.0.1";
        int localPort = 0;
        int colon = localAddr.lastIndexOf(':');
        if (colon > 0) {
            localHost = localAddr.substring(0, colon);
            try { localPort = Integer.parseInt(localAddr.substring(colon + 1)); } catch (Exception ignored) {}
        } else {
            try { localPort = Integer.parseInt(localAddr); } catch (Exception ignored) {}
        }
        int preferPort = 0;
        try { preferPort = Integer.parseInt(preferPortStr); } catch (Exception ignored) {}

        if (localPort <= 0 || localPort > 65535) {
            broadcastLog("[" + label + "] 端口无效，已跳过: " + localAddr);
            return;
        }

        int backoffSec = 3;
        while (sRunning && generation == myGen) {
            long startMs = System.currentTimeMillis();
            launchBoreTunnel(boreBin, resolvFile, serverDisplayHost, connectHost, rule, proto, label, localHost, localPort, preferPort);
            if (!sRunning || generation != myGen) break;
            if (System.currentTimeMillis() - startMs > 30000L) {
                backoffSec = 3;
            }
            String waitMsg = "[" + label + "] TCP 通道断开，" + backoffSec + " 秒后自动重连...";
            broadcastLog(waitMsg);
            broadcastSummary("TCP 重连中 (" + backoffSec + "s)...");
            try {
                Thread.sleep(backoffSec * 1000L);
            } catch (InterruptedException e) {
                break;
            }
            backoffSec = Math.min(backoffSec * 2, 15);
        }
    }

    private void launchBoreTunnel(
            File boreBin,
            File resolvFile,
            String serverDisplayHost,
            String connectHost,
            String ruleKey,
            String proto,
            String label,
            String localHost,
            int localPort,
            int preferPort
    ) {
        List<String> cmd = new ArrayList<>();
        cmd.add(boreBin.getAbsolutePath());
        cmd.add("local");
        cmd.add(String.valueOf(localPort));
        cmd.add("--local-host");
        cmd.add(localHost);
        cmd.add("--to");
        cmd.add(connectHost);
        if (preferPort > 0 && preferPort <= 65535) {
            cmd.add("--port");
            cmd.add(String.valueOf(preferPort));
        }

        broadcastLog("[" + label + "] 正在连接 " + serverDisplayHost + " -> " + localHost + ":" + localPort);
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectInput(resolvFile);
            Map<String, String> env = pb.environment();
            env.remove("HTTP_PROXY");
            env.remove("HTTPS_PROXY");
            env.remove("ALL_PROXY");
            env.remove("http_proxy");
            env.remove("https_proxy");
            env.remove("all_proxy");
            env.put("RUST_LOG", "info");

            p = pb.start();
            processes.add(p);

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String cleanLine = line.replaceAll("\\u001B\\[[;\\d]*m", "").trim();
                    if (cleanLine.isEmpty()) continue;

                    String assignedPort = null;
                    Matcher lm = BORE_LISTENING_PATTERN.matcher(cleanLine);
                    if (lm.find()) {
                        assignedPort = lm.group(2);
                    } else {
                        Matcher pm = BORE_REMOTE_PORT_PATTERN.matcher(cleanLine);
                        if (pm.find()) {
                            assignedPort = pm.group(1);
                        }
                    }

                    if (assignedPort != null && !assignedPort.isEmpty()) {
                        LIVE_URLS.put(ruleKey, assignedPort);
                        emitTunnelState(true, assignedPort);
                        String prefix = "ftp".equalsIgnoreCase(proto) ? "ftp://" : "";
                        String display = prefix + serverDisplayHost + ":" + assignedPort;
                        broadcastUrl(ruleKey, assignedPort);
                        broadcastLog("[" + label + "] 公网通道已就绪: " + display);
                        String sum = "TCP/FTP 运行中（" + LIVE_URLS.size() + " 条 · " + serverDisplayHost + "）";
                        updateNotification(sum);
                        broadcastSummary(sum);
                    } else if (cleanLine.toLowerCase(Locale.US).contains("error")
                            || cleanLine.toLowerCase(Locale.US).contains("warn")
                            || cleanLine.contains("connected")
                            || cleanLine.contains("exiting")) {
                        broadcastLog("[" + label + "] " + cleanLine);
                    }
                }
            }
            int code = p.waitFor();
            if (sRunning) {
                broadcastLog("[" + label + "] bore 进程退出 (code=" + code + ")");
            }
        } catch (Exception e) {
            if (sRunning) {
                broadcastLog("[" + label + "] 运行异常: " + e.getMessage());
            }
        } finally {
            if (p != null) {
                processes.remove(p);
            }
        }
    }

    private void runWithAutoReconnect(
            int myGen,
            File bin,
            File resolvFile,
            File caCertFile,
            String quickTarget,
            String token,
            String protocol
    ) {
        int backoffSec = 3;
        while (sRunning && generation == myGen) {
            long startMs = System.currentTimeMillis();
            if (!token.isEmpty()) {
                launchTokenTunnel(bin, resolvFile, caCertFile, token, protocol);
            } else {
                launchQuickTunnel(bin, resolvFile, caCertFile, quickTarget, protocol);
            }
            if (!sRunning || generation != myGen) {
                break;
            }
            if (System.currentTimeMillis() - startMs > 30000L) {
                backoffSec = 3;
            }
            String waitMsg = "连接中断，" + backoffSec + " 秒后自动重连...";
            broadcastLog(waitMsg);
            broadcastSummary(waitMsg);
            try {
                Thread.sleep(backoffSec * 1000L);
            } catch (InterruptedException e) {
                break;
            }
            backoffSec = Math.min(backoffSec * 2, 15);
        }
    }

    private void registerNetworkMonitor() {
        unregisterNetworkMonitor();
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                networkCallback = new ConnectivityManager.NetworkCallback() {
                    private boolean seenFirst = false;

                    @Override
                    public void onAvailable(Network network) {
                        if (!seenFirst) {
                            seenFirst = true;
                            return;
                        }
                        if (sRunning) {
                            broadcastLog("检测到网络切换/恢复，隧道将保持或自动重连...");
                        }
                    }

                    @Override
                    public void onLost(Network network) {
                        if (sRunning) {
                            broadcastLog("当前网络暂时断开，等待恢复后自动重连...");
                        }
                    }
                };
                cm.registerDefaultNetworkCallback(networkCallback);
            }
        } catch (Exception ignored) {}
    }

    private void unregisterNetworkMonitor() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && networkCallback != null) {
                cm.unregisterNetworkCallback(networkCallback);
            }
        } catch (Exception ignored) {}
        networkCallback = null;
    }

    @SuppressWarnings("deprecation")
    private void acquirePerformanceLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && (wakeLock == null || !wakeLock.isHeld())) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "liteferry:tunnel_cpu");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }
        } catch (Exception ignored) {}

        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && (wifiLock == null || !wifiLock.isHeld())) {
                int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(mode, "liteferry:tunnel_wifi");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Exception ignored) {}
    }

    private void releasePerformanceLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {}
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Exception ignored) {}
    }

    private File ensureResolvConf() throws IOException {
        File f = new File(getFilesDir(), "resolv.conf");
        String content = "nameserver 223.5.5.5\nnameserver 1.1.1.1\nnameserver 8.8.8.8\n";
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(content.getBytes(StandardCharsets.US_ASCII));
        }
        return f;
    }

    private File ensureCaCertBundle() throws IOException {
        File f = new File(getFilesDir(), "cacert.pem");
        if (f.exists() && f.length() > 10000) {
            return f;
        }
        try (InputStream is = getResources().openRawResource(R.raw.cacert);
             FileOutputStream fos = new FileOutputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
        }
        return f;
    }

    private void launchQuickTunnel(File bin, File resolvFile, File caCertFile, String target, String protocol) {
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("tunnel");
        cmd.add("--no-autoupdate");
        cmd.add("--protocol");
        cmd.add(protocol);
        cmd.add("--no-tls-verify");
        cmd.add("--url");
        cmd.add(target);

        broadcastLog("启动高速隧道 (" + protocol + "): " + target);
        runProcess(cmd, resolvFile, caCertFile, target);
    }

    private void launchTokenTunnel(File bin, File resolvFile, File caCertFile, String token, String protocol) {
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("tunnel");
        cmd.add("--no-autoupdate");
        cmd.add("--protocol");
        cmd.add(protocol);
        cmd.add("--ha-connections");
        cmd.add("4");
        cmd.add("run");
        cmd.add("--token");
        cmd.add(token);

        broadcastLog("启动固定域名高速隧道（协议=" + protocol + "，4路并发 + 断线自愈）...");
        runProcess(cmd, resolvFile, caCertFile, "FixedTunnel");
    }

    private void runProcess(List<String> cmd, File resolvFile, File caCertFile, String tag) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectInput(resolvFile);
            Map<String, String> env = pb.environment();
            env.remove("HTTP_PROXY");
            env.remove("HTTPS_PROXY");
            env.remove("ALL_PROXY");
            env.remove("http_proxy");
            env.remove("https_proxy");
            env.remove("all_proxy");
            env.put("HOME", getFilesDir().getAbsolutePath());
            env.put("TMPDIR", getCacheDir().getAbsolutePath());
            env.put("SSL_CERT_FILE", caCertFile.getAbsolutePath());
            env.put("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts");

            p = pb.start();
            processes.add(p);

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String lower = line.toLowerCase(Locale.US);
                    boolean isErrorLine = lower.contains(" err ") || lower.contains("error") || lower.contains("failed");

                    if (!isErrorLine) {
                        Matcher m = TRY_CF_PATTERN.matcher(line);
                        if (m.find()) {
                            String sub = m.group(1);
                            if (!"api".equals(sub) && !"www".equals(sub) && !"update".equals(sub)) {
                                String pubUrl = m.group(0);
                                LIVE_URLS.put(tag, pubUrl);
                                emitTunnelState(true, pubUrl);
                                broadcastUrl(tag, pubUrl);
                                broadcastLog("[" + tag + "] 公网地址已就绪: " + pubUrl);
                                updateNotification("已就绪 " + LIVE_URLS.size() + " 条公网隧道");
                                continue;
                            }
                        }
                    }

                    if (line.contains("Registered tunnel connection")) {
                        updateEdgeInfoFromLine(line, tag);
                        broadcastLog("[" + tag + "] " + line);
                    } else if (isErrorLine
                            || line.contains("Switching to fallback protocol")
                            || line.contains("Requesting new quick Tunnel")
                            || line.contains("Your quick Tunnel has been created")) {
                        broadcastLog("[" + tag + "] " + line);
                    }
                }
            }
            int code = p.waitFor();
            if (sRunning) {
                broadcastLog("[" + tag + "] 隧道进程退出 (code=" + code + ")");
            }
        } catch (Exception e) {
            if (sRunning) {
                broadcastLog("[" + tag + "] 运行异常: " + e.getMessage());
            }
        } finally {
            if (p != null) {
                processes.remove(p);
            }
        }
    }

    private void updateEdgeInfoFromLine(String line, String tag) {
        Matcher lm = LOCATION_PATTERN.matcher(line);
        if (lm.find()) {
            String loc = lm.group(1).toUpperCase(Locale.US);
            synchronized (connectedLocations) {
                connectedLocations.add(loc);
            }
        }
        Matcher pm = PROTOCOL_PATTERN.matcher(line);
        if (pm.find()) {
            activeProtocol = pm.group(1).toUpperCase(Locale.US);
        }

        StringBuilder locs = new StringBuilder();
        synchronized (connectedLocations) {
            for (String s : connectedLocations) {
                if (locs.length() > 0) locs.append("/");
                locs.append(s);
            }
        }

        String summary;
        if ("FixedTunnel".equals(tag)) {
            summary = "已连接"
                    + (locs.length() > 0 ? " · 节点 " + locs : "")
                    + (!activeProtocol.isEmpty() ? " · " + activeProtocol : "");
        } else {
            summary = "运行中（" + LIVE_URLS.size() + " 条）"
                    + (locs.length() > 0 ? " · 节点 " + locs : "")
                    + (!activeProtocol.isEmpty() ? " · " + activeProtocol : "");
        }
        updateNotification(summary);
        broadcastSummary(summary);
    }

    private void stopAllProcesses(boolean broadcastStop) {
        if (broadcastStop) {
            sRunning = false;
            generation++;
            unregisterNetworkMonitor();
            releasePerformanceLocks();
        }
        LIVE_URLS.clear();
        LIVE_TCP_SERVER_IP = "";
        for (Process p : processes) {
            try {
                p.destroy();
            } catch (Exception ignored) {}
        }
        processes.clear();
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        if (broadcastStop) {
            broadcastSummary("已停止");
        }
    }

    private String extractToken(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        String[] parts = trimmed.split("\\s+");
        return parts[parts.length - 1];
    }

    private void broadcastLog(String msg) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        Intent i = new Intent(ACTION_UPDATE);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_LOG, "[" + ts + "] " + msg);
        sendBroadcast(i);
    }

    private void broadcastSummary(String summary) {
        sLastSummary = summary;
        Intent i = new Intent(ACTION_UPDATE);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_SUMMARY, summary);
        sendBroadcast(i);
    }

    private void broadcastTcpServerIp(String ip) {
        Intent i = new Intent(ACTION_UPDATE);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_TCP_SERVER_IP, ip);
        sendBroadcast(i);
    }

    private void broadcastUrl(String target, String publicUrl) {
        Intent i = new Intent(ACTION_UPDATE);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_TARGET_URL, target);
        i.putExtra(EXTRA_PUBLIC_URL, publicUrl);
        if (!MODE_TCP.equals(sRunningMode)) {
            String s = "运行中（已生成 " + LIVE_URLS.size() + " 条公网地址）";
            sLastSummary = s;
            i.putExtra(EXTRA_SUMMARY, s);
        }
        sendBroadcast(i);
    }

    private void startInForeground(String text) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && sRunning) {
            nm.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }

    @SuppressWarnings("deprecation")
    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, TunnelActivity.class);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        return builder
                .setContentTitle("轻渡外网穿透运行中")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    "轻渡外网穿透保活通知",
                    NotificationManager.IMPORTANCE_LOW
            );
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
    }

    @Override
    public void onDestroy() {
        emitTunnelState(false, "");
        stopAllProcesses(true);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static void emitTunnelState(boolean running, String url) {
        try {
            JSONObject payload = new JSONObject();
            payload.put("engine", "nat_tunnel");
            payload.put("running", running);
            payload.put("mode", getRunningMode());
            if (url != null && !url.isEmpty()) payload.put("url", url);
            PluginEventBus.getInstance().emit("engine.state_changed", "nat_tunnel", payload);
        } catch (Throwable ignored) {}
    }
}
