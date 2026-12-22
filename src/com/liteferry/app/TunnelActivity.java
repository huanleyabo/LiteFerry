package com.liteferry.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.content.res.ColorStateList;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.liteferry.app.nas.NasService;
import com.liteferry.app.tunnel.CloudflareApiClient;
import com.liteferry.app.tunnel.CloudflaredService;
import com.liteferry.app.tunnel.WebDavToFtpGateway;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 轻渡 v4.0.0 第三引擎：外网穿透工作台（整合火云穿透双引擎 + WebDAV→本地 FTP 网关）
 * - Tab 0：公网穿透（免注册随机穿透 *.trycloudflare.com + Cloudflare 固定域名隧道）
 * - Tab 1：TCP/网关（WebDAV→本地 FTP 回环网关 + bore 原生 TCP/FTP 穿透）
 * - Tab 2：设置（传输协议与边缘节点重连 + 隧道实时日志 + 关于与使用说明）
 */
public class TunnelActivity extends Activity {

    private static final String PREFS = "liteferry_tunnel_prefs";
    private static final String[] PROTOS = {"auto", "quic", "http2"};

    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private LiquidGlassHost glassHost;
    private LiquidGlassView topGlassBar, navGlassBar, fabToggleGlass;
    private TextView tvTopTitle, tvTopBadge, tvSubStatus, tvVpnBanner, tvFabToggle, tvTunnelLogs;
    private TextView navHttp, navTcp, navSettings;
    private View tabHttp, tabTcp, tabSettings;
    private ScrollView scrollView;

    // Tab 0: Quick
    private LinearLayout quickTargetsContainer, cardQuickResults, quickResultsContainer;
    private Button btnQuickStartStop, btnTunnelProto;

    // Tab 1: Fixed
    private EditText etCfToken, etCfDomain;
    private LinearLayout fixedRulesContainer;
    private Button btnFixedSyncAndStart, btnFixedReconnect;

    // Tab 2: Gateway & bore TCP
    private TextView tvGwBadge, tvBoreIpBanner;
    private EditText etGwRemoteUrl, etGwUser, etGwPass, etGwPort;
    private Button btnGwToggle, btnGwCopy;
    private EditText etBoreServer, etBoreSecret;
    private LinearLayout tcpRulesContainer, tcpResultsContainer;
    private Button btnTcpStartStop;

    private int currentTab = 0;
    private PredictiveBackHelper backHelper;
    private int protoIndex = 0;
    private final List<String> quickTargets = new ArrayList<>();
    private final List<CloudflareApiClient.FixedRule> fixedRules = new ArrayList<>();
    private final List<String> tcpRules = new ArrayList<>(); // format: "proto|label|localHost|localPort|preferPort"
    private final Map<String, String> liveUrls = new LinkedHashMap<>();
    private final List<String> pendingQuickTargets = new ArrayList<>();
    private final List<String> pendingTcpKeys = new ArrayList<>();
    private TextView tvQuickResultsTitle, tvQuickProgressCount, tvTcpProgressTitle, tvTcpProgressCount;
    private ProgressBar pbQuickProgress, pbQuickSpin, pbTcpProgress, pbTcpSpin;
    private View layoutTcpProgress;
    private final StringBuilder logBuf = new StringBuilder();
    private boolean fixedSyncBusy = false;

    private final BroadcastReceiver tunnelReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || isFinishing() || isDestroyed()) return;
            String log = intent.getStringExtra(CloudflaredService.EXTRA_LOG);
            if (!TextUtils.isEmpty(log)) appendLog(log);

            String target = intent.getStringExtra(CloudflaredService.EXTRA_TARGET_URL);
            String pub = intent.getStringExtra(CloudflaredService.EXTRA_PUBLIC_URL);
            if (!TextUtils.isEmpty(target) && !TextUtils.isEmpty(pub)) {
                liveUrls.put(target, pub);
                renderLiveResults();
            }

            String ip = intent.getStringExtra(CloudflaredService.EXTRA_TCP_SERVER_IP);
            if (!TextUtils.isEmpty(ip) && tvBoreIpBanner != null) {
                tvBoreIpBanner.setVisibility(View.VISIBLE);
                tvBoreIpBanner.setText("中转节点真实 IPv4：" + ip + "（可用于 FTP PASV 外部 IP）");
            }

            refreshServiceUi();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_tunnel);

        bindViews();
        loadSavedState();
        initNavAndActions();
        renderAllLists();
        applySyncedTheme();
        refreshServiceUi();
        ThemeManager.attachTactileFeedbackTree(findViewById(android.R.id.content));
    }

    private void bindViews() {
        scrollView = findViewById(R.id.tunnelScrollView);
        topGlassBar = findViewById(R.id.tunnelTopGlassBar);
        navGlassBar = findViewById(R.id.tunnelGlassNavBar);
        fabToggleGlass = findViewById(R.id.fabTunnelToggleGlass);
        tvTopTitle = findViewById(R.id.tvTunnelTopTitle);
        tvTopBadge = findViewById(R.id.tvTunnelTopBadge);
        tvSubStatus = findViewById(R.id.tvTunnelSubStatus);
        tvVpnBanner = findViewById(R.id.tvTunnelVpnBanner);
        tvFabToggle = findViewById(R.id.tvFabTunnelToggle);
        tvTunnelLogs = findViewById(R.id.tvTunnelLogs);

        navHttp = findViewById(R.id.navTunnelHttp);
        navTcp = findViewById(R.id.navTunnelTcp);
        navSettings = findViewById(R.id.navTunnelSettings);
        tabHttp = findViewById(R.id.tabTunnelHttp);
        tabTcp = findViewById(R.id.tabTunnelTcp);
        tabSettings = findViewById(R.id.tabTunnelSettings);

        quickTargetsContainer = findViewById(R.id.quickTargetsContainer);
        cardQuickResults = findViewById(R.id.cardQuickResults);
        tvQuickResultsTitle = findViewById(R.id.tvQuickResultsTitle);
        tvQuickProgressCount = findViewById(R.id.tvQuickProgressCount);
        pbQuickProgress = findViewById(R.id.pbQuickProgress);
        pbQuickSpin = findViewById(R.id.pbQuickSpin);
        layoutTcpProgress = findViewById(R.id.layoutTcpProgress);
        tvTcpProgressTitle = findViewById(R.id.tvTcpProgressTitle);
        tvTcpProgressCount = findViewById(R.id.tvTcpProgressCount);
        pbTcpProgress = findViewById(R.id.pbTcpProgress);
        pbTcpSpin = findViewById(R.id.pbTcpSpin);
        quickResultsContainer = findViewById(R.id.quickResultsContainer);
        btnQuickStartStop = findViewById(R.id.btnQuickStartStop);
        btnTunnelProto = findViewById(R.id.btnTunnelProto);

        etCfToken = findViewById(R.id.etCfToken);
        etCfDomain = findViewById(R.id.etCfDomain);
        fixedRulesContainer = findViewById(R.id.fixedRulesContainer);
        btnFixedSyncAndStart = findViewById(R.id.btnFixedSyncAndStart);
        btnFixedReconnect = findViewById(R.id.btnFixedReconnect);

        tvGwBadge = findViewById(R.id.tvGwBadge);
        etGwRemoteUrl = findViewById(R.id.etGwRemoteUrl);
        etGwUser = findViewById(R.id.etGwUser);
        etGwPass = findViewById(R.id.etGwPass);
        etGwPort = findViewById(R.id.etGwPort);
        btnGwToggle = findViewById(R.id.btnGwToggle);
        btnGwCopy = findViewById(R.id.btnGwCopy);

        etBoreServer = findViewById(R.id.etBoreServer);
        etBoreSecret = findViewById(R.id.etBoreSecret);
        tvBoreIpBanner = findViewById(R.id.tvBoreIpBanner);
        tcpRulesContainer = findViewById(R.id.tcpRulesContainer);
        tcpResultsContainer = findViewById(R.id.tcpResultsContainer);
        btnTcpStartStop = findViewById(R.id.btnTcpStartStop);
    }

    private void initNavAndActions() {
        if (topGlassBar != null) topGlassBar.setPreset(LiquidGlassView.Preset.NAV_BAR);
        if (navGlassBar != null) navGlassBar.setPreset(LiquidGlassView.Preset.NAV_BAR);
        if (fabToggleGlass != null) {
            fabToggleGlass.setPreset(LiquidGlassView.Preset.DROPLET);
            fabToggleGlass.setOnClickListener(v -> toggleActiveTabTunnel());
        }
        View backdrop = findViewById(R.id.tunnelBackdropLayer);
        if (backdrop != null && navGlassBar != null) {
            glassHost = new LiquidGlassHost(this, backdrop, topGlassBar, navGlassBar, fabToggleGlass);
            glassHost.attachScrollView(scrollView);
            navGlassBar.setTabIndicator(3, currentTab, false);
        }

        View btnBack = findViewById(R.id.btnTunnelBackHome);
        if (btnBack != null) {
            btnBack.setOnClickListener(v -> PredictiveBackHelper.finishWithPop(this));
        }
        backHelper = new PredictiveBackHelper(this, () -> true);
        backHelper.syncSystemBackIntercept(false, this::onBackPressed);
        if (false) {
        }

        View.OnClickListener tabClick = v -> {
            int idx = (v.getId() == R.id.navTunnelTcp) ? 1 : (v.getId() == R.id.navTunnelSettings ? 2 : 0);
            switchTab(idx, true);
        };
        navHttp.setOnClickListener(tabClick);
        navTcp.setOnClickListener(tabClick);
        navSettings.setOnClickListener(tabClick);
        if (navGlassBar != null) {
            navGlassBar.setOnTabDragSelectListener(idx -> switchTab(idx, true));
        }

        int pluginPort = getIntent() != null ? getIntent().getIntExtra("plugin_target_port", 0) : 0;
        if (pluginPort > 0 && pluginPort <= 65535) {
            addQuickTarget("http://127.0.0.1:" + pluginPort);
        }

        // Tab 0 buttons
        findViewById(R.id.btnQuickAddTransfer).setOnClickListener(v -> {
            int port = new ConfigStore(this).getConfig().port;
            addQuickTarget("http://127.0.0.1:" + port);
        });
        findViewById(R.id.btnQuickAddNas).setOnClickListener(v -> {
            int port = NasService.activePort > 0 ? NasService.activePort : 8088;
            addQuickTarget("http://127.0.0.1:" + port);
        });
        findViewById(R.id.btnQuickAddCustom).setOnClickListener(v -> showAddQuickTargetDialog());
        btnQuickStartStop.setOnClickListener(v -> {
            if (CloudflaredService.isServiceRunning()) stopTunnelService();
            else startQuickTunnel();
        });
        btnTunnelProto.setOnClickListener(v -> {
            protoIndex = (protoIndex + 1) % PROTOS.length;
            btnTunnelProto.setText("协议: " + PROTOS[protoIndex]);
            saveState();
        });

        // Tab 1 buttons
        findViewById(R.id.btnFixedAddRule).setOnClickListener(v -> showAddFixedRuleDialog());
        btnFixedSyncAndStart.setOnClickListener(v -> {
            if (CloudflaredService.isServiceRunning() && CloudflaredService.MODE_FIXED.equals(CloudflaredService.getRunningMode())) {
                stopTunnelService();
            } else {
                syncAndStartFixedTunnel();
            }
        });
        btnFixedReconnect.setOnClickListener(v -> {
            if (!CloudflaredService.isServiceRunning()) {
                toast("隧道未运行");
                return;
            }
            Intent i = new Intent(this, CloudflaredService.class);
            i.setAction(CloudflaredService.ACTION_RECONNECT);
            try { startService(i); } catch (Throwable ignored) {}
            toast("已触发重连最优边缘节点");
        });

        // Tab 2 buttons: Gateway
        btnGwToggle.setOnClickListener(v -> toggleWebDavGateway());
        btnGwCopy.setOnClickListener(v -> {
            int port = WebDavToFtpGateway.isRunning() ? WebDavToFtpGateway.getActivePort() : parsePort(etGwPort.getText().toString(), 2121);
            showQrDialog("ftp://127.0.0.1:" + port);
        });

        // Tab 2 buttons: bore TCP
        findViewById(R.id.btnTcpAddRule).setOnClickListener(v -> showAddTcpRuleDialog());
        btnTcpStartStop.setOnClickListener(v -> {
            if (CloudflaredService.isServiceRunning() && CloudflaredService.MODE_TCP.equals(CloudflaredService.getRunningMode())) {
                stopTunnelService();
            } else {
                startTcpTunnel();
            }
        });

        // Logs
        findViewById(R.id.btnTunnelCopyLog).setOnClickListener(v -> copyText("穿透日志", tvTunnelLogs.getText().toString()));
        findViewById(R.id.btnTunnelClearLog).setOnClickListener(v -> {
            logBuf.setLength(0);
            tvTunnelLogs.setText("日志已清空。");
        });
    }

    private void switchTab(int idx, boolean animate) {
        idx = Math.max(0, Math.min(2, idx));
        int dir = (idx >= currentTab) ? 1 : -1;
        boolean changed = (idx != currentTab);
        currentTab = idx;
        tabHttp.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
        tabTcp.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
        tabSettings.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
        if (animate && changed) {
            View target = idx == 1 ? tabTcp : (idx == 2 ? tabSettings : tabHttp);
            float dp = getResources().getDisplayMetrics().density;
            target.animate().cancel();
            target.setAlpha(0f);
            target.setTranslationX(dir * 30f * dp);
            target.animate().alpha(1f).translationX(0f).setDuration(250)
                    .setInterpolator(new DecelerateInterpolator(2.2f)).start();
        }
        updateTabColors();
        if (navGlassBar != null) navGlassBar.setTabIndicator(3, idx, animate);
        if (scrollView != null) scrollView.scrollTo(0, 0);
        if (glassHost != null) glassHost.requestCapture();
        saveState();
    }

    private void updateTabColors() {
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        int idleColor = Color.argb(214, Color.red(p.textPrimary), Color.green(p.textPrimary), Color.blue(p.textPrimary));
        TextView[] tabs = {navHttp, navTcp, navSettings};
        for (int i = 0; i < tabs.length; i++) {
            if (tabs[i] == null) continue;
            boolean active = (i == currentTab);
            tabs[i].setTextColor(active ? p.accent : idleColor);
            tabs[i].setTypeface(null, Typeface.BOLD);
        }
    }

    private void toggleActiveTabTunnel() {
        if (CloudflaredService.isServiceRunning()) {
            stopTunnelService();
            return;
        }
        if (currentTab == 1) startTcpTunnel();
        else startQuickTunnel();
    }

    private void startQuickTunnel() {
        ThemeManager.playServiceToggleFeedback(true, btnQuickStartStop, fabToggleGlass, tvTopBadge);
        if (btnQuickStartStop != null) btnQuickStartStop.setText("正在启动穿透...");
        if (quickTargets.isEmpty()) {
            int port = new ConfigStore(this).getConfig().port;
            quickTargets.add("http://127.0.0.1:" + port);
            renderQuickTargets();
        }
        saveState();
        liveUrls.clear();
        pendingQuickTargets.clear();
        pendingQuickTargets.addAll(quickTargets);
        pendingTcpKeys.clear();
        renderLiveResults();
        Intent i = new Intent(this, CloudflaredService.class);
        i.setAction(CloudflaredService.ACTION_START);
        i.putExtra(CloudflaredService.EXTRA_MODE, CloudflaredService.MODE_QUICK);
        i.putStringArrayListExtra(CloudflaredService.EXTRA_TARGETS, new ArrayList<>(quickTargets));
        i.putExtra(CloudflaredService.EXTRA_PROTOCOL, PROTOS[protoIndex]);
        launchService(i);
        toast("正在启动随机穿透...");
    }

    private void syncAndStartFixedTunnel() {
        if (fixedSyncBusy) {
            toast("正在同步 Cloudflare 配置，请稍候...");
            return;
        }
        final String tokenInput = etCfToken.getText().toString().trim();
        final String domainInput = etCfDomain.getText().toString().trim();
        if (tokenInput.isEmpty() || domainInput.isEmpty()) {
            toast("请先填写 Cloudflare API 凭证与主域名");
            return;
        }
        if (fixedRules.isEmpty()) {
            toast("请至少添加一条子域名映射规则");
            return;
        }
        saveState();
        fixedSyncBusy = true;
        renderLiveResults();
        btnFixedSyncAndStart.setText("正在同步 Cloudflare...");
        appendLog("开始同步 Cloudflare 固定域名与隧道配置...");

        final List<CloudflareApiClient.FixedRule> snapshot = new ArrayList<>(fixedRules);
        bgExecutor.execute(() -> {
            try {
                String tunnelToken = CloudflareApiClient.autoConfigure(
                        tokenInput, domainInput, "liteferry-home", snapshot,
                        msg -> uiHandler.post(() -> appendLog(msg))
                );
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("cf_tunnel_token", tunnelToken).apply();
                uiHandler.post(() -> {
                    fixedSyncBusy = false;
                    if (isFinishing() || isDestroyed()) return;
                    liveUrls.clear();
                    String cleanDom = CloudflareApiClient.FixedRule.cleanDomain(domainInput);
                    for (CloudflareApiClient.FixedRule r : snapshot) {
                        liveUrls.put(r.serviceUrl, "https://" + r.fullHostname(cleanDom));
                    }
                    renderLiveResults();
                    Intent i = new Intent(this, CloudflaredService.class);
                    i.setAction(CloudflaredService.ACTION_START);
                    i.putExtra(CloudflaredService.EXTRA_MODE, CloudflaredService.MODE_FIXED);
                    i.putExtra(CloudflaredService.EXTRA_TOKEN, tunnelToken);
                    i.putExtra(CloudflaredService.EXTRA_PROTOCOL, PROTOS[protoIndex]);
                    launchService(i);
                    toast("Cloudflare 同步成功，正在启动固定域名隧道");
                    refreshServiceUi();
                });
            } catch (Exception e) {
                uiHandler.post(() -> {
                    fixedSyncBusy = false;
                    if (isFinishing() || isDestroyed()) return;
                    appendLog("Cloudflare 同步失败：" + e.getMessage());
                    toast("同步失败：" + e.getMessage());
                    refreshServiceUi();
                });
            }
        });
    }

    private void startTcpTunnel() {
        ThemeManager.playServiceToggleFeedback(true, btnTcpStartStop, fabToggleGlass, tvTopBadge);
        if (btnTcpStartStop != null) btnTcpStartStop.setText("正在启动 TCP 穿透...");
        if (tcpRules.isEmpty()) {
            int ftpPort = NasService.activeFtpPort > 0 ? NasService.activeFtpPort : 2121;
            tcpRules.add("ftp|掌上NAS-FTP|127.0.0.1|" + ftpPort + "|0");
            renderTcpRules();
        }
        saveState();
        liveUrls.clear();
        pendingQuickTargets.clear();
        pendingTcpKeys.clear();
        for (String rule : tcpRules) {
            String[] seg = rule.split("\\|", -1);
            String label = (seg.length > 1 && !seg[1].isEmpty()) ? seg[1] : rule;
            String host = seg.length > 2 ? seg[2] : "127.0.0.1";
            String port = seg.length > 3 ? seg[3] : "";
            pendingTcpKeys.add(label + " (" + host + ":" + port + ")");
        }
        renderLiveResults();
        String server = etBoreServer.getText().toString().trim();
        if (server.isEmpty()) server = "bore.pub";
        String secret = etBoreSecret.getText().toString().trim();
        Intent i = new Intent(this, CloudflaredService.class);
        i.setAction(CloudflaredService.ACTION_START);
        i.putExtra(CloudflaredService.EXTRA_MODE, CloudflaredService.MODE_TCP);
        i.putExtra(CloudflaredService.EXTRA_BORE_SERVER, server);
        i.putStringArrayListExtra(CloudflaredService.EXTRA_TCP_RULES, new ArrayList<>(tcpRules));
        launchService(i);
        toast("正在启动 bore TCP 穿透...");
    }

    private void stopTunnelService() {
        ThemeManager.playServiceToggleFeedback(false, btnQuickStartStop, btnTcpStartStop, fabToggleGlass, tvTopBadge);
        pendingQuickTargets.clear();
        pendingTcpKeys.clear();
        Intent i = new Intent(this, CloudflaredService.class);
        i.setAction(CloudflaredService.ACTION_STOP);
        try { startService(i); } catch (Throwable ignored) {
            stopService(new Intent(this, CloudflaredService.class));
        }
        toast("正在停止穿透服务...");
    }

    private void launchService(Intent intent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent);
            else startService(intent);
        } catch (Throwable t) {
            try { startService(intent); } catch (Throwable t2) {
                toast("启动服务受限：" + t2.getMessage());
            }
        }
    }

    private void toggleWebDavGateway() {
        ThemeManager.playServiceToggleFeedback(!WebDavToFtpGateway.isRunning(), btnGwToggle);
        if (WebDavToFtpGateway.isRunning()) {
            WebDavToFtpGateway.stopGlobal();
            refreshServiceUi();
            toast("本地 FTP 网关已停止");
            return;
        }
        String url = etGwRemoteUrl.getText().toString().trim();
        if (url.isEmpty()) {
            toast("请先输入远程 WebDAV 地址（如 https://nas.你的域名/dav/）");
            return;
        }
        String user = etGwUser.getText().toString().trim();
        String pass = etGwPass.getText().toString();
        int port = parsePort(etGwPort.getText().toString(), 2121);
        saveState();
        bgExecutor.execute(() -> {
            try {
                WebDavToFtpGateway.startGlobal(url, user, pass, port,
                        msg -> uiHandler.post(() -> appendLog(msg)));
                uiHandler.post(() -> {
                    refreshServiceUi();
                    toast("网关已就绪：MT 管理器请连接 127.0.0.1:" + port);
                });
            } catch (Exception e) {
                uiHandler.post(() -> {
                    appendLog("启动 WebDAV→FTP 网关失败：" + e.getMessage());
                    toast("网关启动失败：" + e.getMessage());
                });
            }
        });
    }

    private void addQuickTarget(String url) {
        String clean = CloudflareApiClient.FixedRule.cleanServiceUrl(url);
        if (!quickTargets.contains(clean)) {
            quickTargets.add(clean);
            saveState();
            renderQuickTargets();
            toast("已添加 " + clean);
        } else {
            toast("该目标已在列表中");
        }
    }

    private void showAddQuickTargetDialog() {
        EditText et = new EditText(this);
        et.setHint("例如 http://127.0.0.1:8080");
        et.setText("http://127.0.0.1:");
        et.setSelection(et.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("添加本地服务地址")
                .setView(et)
                .setPositiveButton("添加", (d, w) -> {
                    String s = et.getText().toString().trim();
                    if (!s.isEmpty()) addQuickTarget(s);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAddFixedRuleDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, dp(10), pad, dp(4));

        EditText etSub = new EditText(this);
        etSub.setHint("子域名前缀（如 nas 或 share）");
        EditText etSvc = new EditText(this);
        int nasPort = NasService.activePort > 0 ? NasService.activePort : 8088;
        etSvc.setHint("本地目标地址");
        etSvc.setText("http://127.0.0.1:" + nasPort);
        box.addView(etSub);
        box.addView(etSvc);

        new AlertDialog.Builder(this)
                .setTitle("添加固定域名映射")
                .setView(box)
                .setPositiveButton("添加", (d, w) -> {
                    String sub = CloudflareApiClient.FixedRule.cleanSubdomain(etSub.getText().toString());
                    String svc = CloudflareApiClient.FixedRule.cleanServiceUrl(etSvc.getText().toString());
                    if (sub.isEmpty()) { toast("请输入子域名前缀"); return; }
                    fixedRules.add(new CloudflareApiClient.FixedRule(sub, svc));
                    saveState();
                    renderFixedRules();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAddTcpRuleDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, dp(10), pad, dp(4));

        EditText etLabel = new EditText(this);
        etLabel.setHint("名称（如 掌上NAS-FTP）");
        etLabel.setText("掌上NAS-FTP");
        EditText etPort = new EditText(this);
        etPort.setHint("本机端口（如 2121）");
        etPort.setText(String.valueOf(NasService.activeFtpPort > 0 ? NasService.activeFtpPort : 2121));
        box.addView(etLabel);
        box.addView(etPort);

        new AlertDialog.Builder(this)
                .setTitle("添加本地 TCP/FTP 端口")
                .setView(box)
                .setPositiveButton("添加", (d, w) -> {
                    String lb = etLabel.getText().toString().trim();
                    if (lb.isEmpty()) lb = "TCP";
                    int p = parsePort(etPort.getText().toString(), 2121);
                    tcpRules.add("ftp|" + lb.replace("|", "") + "|127.0.0.1|" + p + "|0");
                    saveState();
                    renderTcpRules();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void renderAllLists() {
        renderQuickTargets();
        renderFixedRules();
        renderTcpRules();
        renderLiveResults();
    }

    private void renderQuickTargets() {
        quickTargetsContainer.removeAllViews();
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        for (int i = 0; i < quickTargets.size(); i++) {
            final int idx = i;
            String target = quickTargets.get(i);
            quickTargetsContainer.addView(makeRuleRow(target, "移除", p, () -> {
                quickTargets.remove(idx);
                saveState();
                renderQuickTargets();
            }));
        }
    }

    private void renderFixedRules() {
        fixedRulesContainer.removeAllViews();
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        String dom = CloudflareApiClient.FixedRule.cleanDomain(etCfDomain.getText().toString());
        for (int i = 0; i < fixedRules.size(); i++) {
            final int idx = i;
            CloudflareApiClient.FixedRule r = fixedRules.get(i);
            String host = dom.isEmpty() ? r.subdomain : r.fullHostname(dom);
            fixedRulesContainer.addView(makeRuleRow("https://" + host + "  →  " + r.serviceUrl, "移除", p, () -> {
                fixedRules.remove(idx);
                saveState();
                renderFixedRules();
            }));
        }
    }

    private void renderTcpRules() {
        tcpRulesContainer.removeAllViews();
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        for (int i = 0; i < tcpRules.size(); i++) {
            final int idx = i;
            String[] parts = tcpRules.get(i).split("\\|");
            String label = parts.length > 1 ? parts[1] : "TCP";
            String host = parts.length > 2 ? parts[2] : "127.0.0.1";
            String port = parts.length > 3 ? parts[3] : "2121";
            tcpRulesContainer.addView(makeRuleRow(label + "  (" + host + ":" + port + ")", "移除", p, () -> {
                tcpRules.remove(idx);
                saveState();
                renderTcpRules();
            }));
        }
    }

    private void renderLiveResults() {
        quickResultsContainer.removeAllViews();
        tcpResultsContainer.removeAllViews();
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        boolean serviceRunning = CloudflaredService.isServiceRunning();
        String mode = CloudflaredService.getRunningMode();

        int httpDone = 0;
        int tcpDone = 0;
        for (Map.Entry<String, String> e : liveUrls.entrySet()) {
            String url = e.getValue();
            boolean isTcp = url.startsWith("tcp://") || url.startsWith("ftp://");
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(ThemeManager.makeRoundedBg(this, p.pillBg, p.cardBorder, 12f, 1));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            row.setLayoutParams(lp);

            TextView tvUrl = new TextView(this);
            tvUrl.setText(url);
            tvUrl.setTextColor(p.accent);
            tvUrl.setTextSize(13f);
            tvUrl.setTypeface(null, Typeface.BOLD);
            row.addView(tvUrl);

            TextView tvSrc = new TextView(this);
            tvSrc.setText("✓ 已生成 · 来源：" + e.getKey() + " · 点击查看二维码");
            tvSrc.setTextColor(p.textSecondary);
            tvSrc.setTextSize(11f);
            row.addView(tvSrc);

            row.setOnClickListener(v -> showQrDialog(url));
            if (!isTcp) {
                LinearLayout actions = new LinearLayout(this);
                actions.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                alp.topMargin = dp(8);
                actions.setLayoutParams(alp);
                actions.addView(makeMiniBtn("浏览器打开", p, () -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                    catch (Throwable t) { toast("无法打开浏览器"); }
                }));
                row.addView(actions);
            }

            if (isTcp) {
                tcpResultsContainer.addView(row);
                tcpDone++;
            } else {
                quickResultsContainer.addView(row);
                httpDone++;
            }
        }

        // Render pending HTTP/Quick targets that are still negotiating
        int httpTotal = pendingQuickTargets.isEmpty() ? httpDone : Math.max(pendingQuickTargets.size(), httpDone);
        boolean showHttpPending = !pendingQuickTargets.isEmpty() && (serviceRunning || httpDone < httpTotal);
        if (showHttpPending) {
            for (String target : pendingQuickTargets) {
                if (liveUrls.containsKey(target)) continue;
                quickResultsContainer.addView(makePendingRow(target, "正在向 Cloudflare 申请公网地址...", p));
            }
        }

        boolean showQuickCard = httpDone > 0 || showHttpPending || fixedSyncBusy;
        cardQuickResults.setVisibility(showQuickCard ? View.VISIBLE : View.GONE);
        if (showQuickCard && tvQuickResultsTitle != null && pbQuickProgress != null) {
            pbQuickProgress.setProgressTintList(ColorStateList.valueOf(p.accent));
            if (fixedSyncBusy) {
                tvQuickResultsTitle.setText("正在同步固定域名隧道...");
                tvQuickProgressCount.setText("同步中");
                tvQuickProgressCount.setTextColor(p.accent);
                pbQuickSpin.setVisibility(View.VISIBLE);
                pbQuickProgress.setVisibility(View.VISIBLE);
                pbQuickProgress.setIndeterminate(true);
            } else if (httpTotal > 0 && httpDone < httpTotal) {
                int pct = Math.max(12, Math.round(httpDone * 100f / httpTotal));
                tvQuickResultsTitle.setText("正在生成公网地址");
                tvQuickProgressCount.setText(httpDone + " / " + httpTotal + "（" + pct + "%）");
                tvQuickProgressCount.setTextColor(p.accent);
                pbQuickSpin.setVisibility(View.VISIBLE);
                pbQuickProgress.setVisibility(View.VISIBLE);
                pbQuickProgress.setIndeterminate(false);
                pbQuickProgress.setProgress(pct);
            } else {
                tvQuickResultsTitle.setText("公网地址已全部生成");
                tvQuickProgressCount.setText("✓ " + httpDone + " / " + Math.max(1, httpTotal));
                tvQuickProgressCount.setTextColor(0xFF16A34A);
                pbQuickSpin.setVisibility(View.GONE);
                pbQuickProgress.setVisibility(httpTotal > 1 ? View.VISIBLE : View.GONE);
                pbQuickProgress.setIndeterminate(false);
                pbQuickProgress.setProgress(100);
            }
        }

        // Render pending TCP targets + TCP progress bar
        int tcpTotal = pendingTcpKeys.isEmpty() ? tcpDone : Math.max(pendingTcpKeys.size(), tcpDone);
        boolean showTcpPending = !pendingTcpKeys.isEmpty()
                && (serviceRunning || CloudflaredService.MODE_TCP.equals(mode) || tcpDone < tcpTotal);
        if (showTcpPending && tcpDone < tcpTotal) {
            int remain = tcpTotal - tcpDone;
            for (int idx = 0; idx < pendingTcpKeys.size() && remain > 0; idx++) {
                String k = pendingTcpKeys.get(idx);
                boolean matched = false;
                for (String lk : liveUrls.keySet()) {
                    if (lk.equals(k) || k.contains(lk) || lk.contains(k.split(" ")[0])) {
                        matched = true;
                        break;
                    }
                }
                if (!matched) {
                    tcpResultsContainer.addView(makePendingRow(k, "正在连接中转节点分配公网端口...", p));
                    remain--;
                }
            }
        }

        if (layoutTcpProgress != null && tvTcpProgressTitle != null && pbTcpProgress != null) {
            boolean showTcpProg = tcpDone > 0 || showTcpPending;
            layoutTcpProgress.setVisibility(showTcpProg ? View.VISIBLE : View.GONE);
            if (showTcpProg) {
                pbTcpProgress.setProgressTintList(ColorStateList.valueOf(p.accent));
                if (tcpTotal > 0 && tcpDone < tcpTotal) {
                    int pct = Math.max(14, Math.round(tcpDone * 100f / tcpTotal));
                    tvTcpProgressTitle.setText("正在分配 TCP 公网端口");
                    tvTcpProgressCount.setText(tcpDone + " / " + tcpTotal + "（" + pct + "%）");
                    tvTcpProgressCount.setTextColor(p.accent);
                    pbTcpSpin.setVisibility(View.VISIBLE);
                    pbTcpProgress.setIndeterminate(false);
                    pbTcpProgress.setProgress(pct);
                } else {
                    tvTcpProgressTitle.setText("TCP 穿透已全部就绪");
                    tvTcpProgressCount.setText("✓ " + tcpDone + " / " + Math.max(1, tcpTotal));
                    tvTcpProgressCount.setTextColor(0xFF16A34A);
                    pbTcpSpin.setVisibility(View.GONE);
                    pbTcpProgress.setIndeterminate(false);
                    pbTcpProgress.setProgress(100);
                }
            }
        }
    }

    private LinearLayout makePendingRow(String title, String statusText, ThemeManager.Palette p) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(ThemeManager.makeRoundedBg(this, p.pillBg, p.cardBorder, 12f, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);

        ProgressBar spin = new ProgressBar(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(16), dp(16));
        slp.rightMargin = dp(10);
        spin.setLayoutParams(slp);
        row.addView(spin);

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);
        textBox.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextColor(p.textPrimary);
        tvTitle.setTextSize(12.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        textBox.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText(statusText);
        tvSub.setTextColor(p.textSecondary);
        tvSub.setTextSize(11f);
        textBox.addView(tvSub);

        row.addView(textBox);
        return row;
    }

    private LinearLayout makeRuleRow(String title, String actionLabel, ThemeManager.Palette p, Runnable onRemove) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(8), dp(8));
        row.setBackground(ThemeManager.makeRoundedBg(this, p.pillBg, p.cardBorder, 12f, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(p.textPrimary);
        tv.setTextSize(12.5f);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tv);

        TextView btn = new TextView(this);
        btn.setText(actionLabel);
        btn.setTextColor(0xFFDC2626);
        btn.setTextSize(12f);
        btn.setPadding(dp(10), dp(4), dp(10), dp(4));
        btn.setOnClickListener(v -> onRemove.run());
        row.addView(btn);
        return row;
    }

    private Button makeMiniBtn(String text, ThemeManager.Palette p, Runnable onClick) {
        Button b = new Button(this);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(12f);
        b.setTextColor(p.textPrimary);
        b.setBackground(ThemeManager.makeSecondaryPillBg(this, p, 999f));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), 0, dp(12), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34));
        lp.rightMargin = dp(8);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        if (backHelper != null && backHelper.onDispatchTouchEvent(ev)) return true;
        return super.dispatchTouchEvent(ev);
    }

    private void showQrDialog(String url) {
        QrShareCardExporter.showQrShareDialog(
                this, "外网穿透 · 公网直连", "无公网 IP 远程访问",
                url, "任意网络微信 / 相机扫码即可打开访问", 0xFF2563EB);
    }

    private void refreshServiceUi() {
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        boolean running = CloudflaredService.isServiceRunning();
        String mode = CloudflaredService.getRunningMode();
        boolean gwRun = WebDavToFtpGateway.isRunning();

        if (tvVpnBanner != null) {
            tvVpnBanner.setVisibility(CloudflaredService.isVpnActive(this) ? View.VISIBLE : View.GONE);
        }

        if (running) {
            String mLabel = CloudflaredService.MODE_FIXED.equals(mode) ? "固定域名运行中"
                    : (CloudflaredService.MODE_TCP.equals(mode) ? "TCP 运行中" : "随机穿透运行中");
            tvTopBadge.setText(mLabel);
            ThemeManager.styleStatusGlassBadge(this, tvTopBadge, true, false);
            tvSubStatus.setText(CloudflaredService.getLastSummary());
            tvFabToggle.setText("■");
            tvFabToggle.setTextColor(0xFF15803D);
            if (fabToggleGlass != null) fabToggleGlass.setGlowColor(0xFF10B981, true);
            btnQuickStartStop.setText("停止穿透服务");
            btnQuickStartStop.setBackground(ThemeManager.makePrimaryPillBg(this, 0xFFEF4444, 999f));
            btnQuickStartStop.setTextColor(Color.WHITE);
            if (!fixedSyncBusy) {
                btnFixedSyncAndStart.setText(CloudflaredService.MODE_FIXED.equals(mode) ? "停止固定域名隧道" : "同步并启动固定域名");
                btnFixedSyncAndStart.setBackground(ThemeManager.makePrimaryPillBg(this,
                        CloudflaredService.MODE_FIXED.equals(mode) ? 0xFFEF4444 : p.accent, 999f));
            }
            btnTcpStartStop.setText(CloudflaredService.MODE_TCP.equals(mode) ? "停止 bore TCP 穿透" : "启动 bore TCP 穿透");
            btnTcpStartStop.setBackground(ThemeManager.makePrimaryPillBg(this,
                    CloudflaredService.MODE_TCP.equals(mode) ? 0xFFEF4444 : p.accent, 999f));
        } else {
            tvTopBadge.setText(gwRun ? "网关运行中" : "未启动");
            ThemeManager.styleStatusGlassBadge(this, tvTopBadge, gwRun, false);
            tvSubStatus.setText("无公网 IP 外网直达 · Cloudflare / bore / WebDAV→FTP 网关");
            tvFabToggle.setText("▶");
            tvFabToggle.setTextColor(p.accent);
            if (fabToggleGlass != null) fabToggleGlass.setGlowColor(gwRun ? 0xFF10B981 : p.accent, gwRun);
            int accTxt = (p.accent == 0xFFE4E4E7) ? 0xFF111113 : Color.WHITE;
            btnQuickStartStop.setText("启动随机穿透");
            btnQuickStartStop.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
            btnQuickStartStop.setTextColor(accTxt);
            if (!fixedSyncBusy) {
                btnFixedSyncAndStart.setText("同步并启动固定域名");
                btnFixedSyncAndStart.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
                btnFixedSyncAndStart.setTextColor(accTxt);
            }
            btnTcpStartStop.setText("启动 bore TCP 穿透");
            btnTcpStartStop.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
            btnTcpStartStop.setTextColor(accTxt);
        }

        if (gwRun) {
            tvGwBadge.setText("运行中 :" + WebDavToFtpGateway.getActivePort());
            ThemeManager.styleStatusGlassBadge(this, tvGwBadge, true, false);
            btnGwToggle.setText("停止本地 FTP 网关");
            btnGwToggle.setBackground(ThemeManager.makePrimaryPillBg(this, 0xFFEF4444, 999f));
            btnGwToggle.setTextColor(Color.WHITE);
        } else {
            tvGwBadge.setText("未启动");
            ThemeManager.styleStatusGlassBadge(this, tvGwBadge, false, false);
            btnGwToggle.setText("启动本地 FTP 网关");
            btnGwToggle.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
            btnGwToggle.setTextColor(p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
        }
    }

    private void applySyncedTheme() {
        ThemeManager.applyThemeToHierarchy(this, findViewById(R.id.tunnelRoot), findViewById(R.id.tunnelBackdropLayer));
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        if (tvTopTitle != null) tvTopTitle.setTextColor(p.textPrimary);
        View back = findViewById(R.id.btnTunnelBackHome);
        if (back instanceof TextView) ((TextView) back).setTextColor(p.textPrimary);
        updateTabColors();
        if (glassHost != null) glassHost.applyThemeToControls();
        if (fabToggleGlass != null) fabToggleGlass.setCustomTint(0);
    }

    private void appendLog(String msg) {
        if (TextUtils.isEmpty(msg)) return;
        if (logBuf.length() > 8000) logBuf.delete(0, logBuf.length() - 4000);
        logBuf.append("• ").append(msg).append("\n");
        if (tvTunnelLogs != null) tvTunnelLogs.setText(logBuf.toString().trim());
    }

    private void loadSavedState() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        currentTab = Math.max(0, Math.min(2, sp.getInt("tab", 0)));
        protoIndex = sp.getInt("proto", 0) % PROTOS.length;
        btnTunnelProto.setText("协议: " + PROTOS[protoIndex]);

        etCfToken.setText(sp.getString("cf_token", ""));
        etCfDomain.setText(sp.getString("cf_domain", ""));
        etGwRemoteUrl.setText(sp.getString("gw_url", ""));
        etGwUser.setText(sp.getString("gw_user", ""));
        etGwPass.setText(sp.getString("gw_pass", ""));
        etGwPort.setText(sp.getString("gw_port", "2121"));
        etBoreServer.setText(sp.getString("bore_server", "bore.pub"));
        etBoreSecret.setText(sp.getString("bore_secret", ""));

        quickTargets.clear();
        try {
            JSONArray arr = new JSONArray(sp.getString("quick_targets", "[]"));
            for (int i = 0; i < arr.length(); i++) quickTargets.add(arr.getString(i));
        } catch (Throwable ignored) {}
        if (quickTargets.isEmpty()) {
            quickTargets.add("http://127.0.0.1:" + new ConfigStore(this).getConfig().port);
        }

        fixedRules.clear();
        try {
            JSONArray arr = new JSONArray(sp.getString("fixed_rules", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                fixedRules.add(new CloudflareApiClient.FixedRule(o.optString("sub"), o.optString("svc")));
            }
        } catch (Throwable ignored) {}
        if (fixedRules.isEmpty()) {
            int nasPort = NasService.activePort > 0 ? NasService.activePort : 8088;
            fixedRules.add(new CloudflareApiClient.FixedRule("nas", "http://127.0.0.1:" + nasPort));
        }

        tcpRules.clear();
        try {
            JSONArray arr = new JSONArray(sp.getString("tcp_rules", "[]"));
            for (int i = 0; i < arr.length(); i++) tcpRules.add(arr.getString(i));
        } catch (Throwable ignored) {}
        if (tcpRules.isEmpty()) {
            int ftpPort = NasService.activeFtpPort > 0 ? NasService.activeFtpPort : 2121;
            tcpRules.add("ftp|掌上NAS-FTP|127.0.0.1|" + ftpPort + "|0");
        }

        switchTab(currentTab, false);
    }

    private void saveState() {
        JSONArray qArr = new JSONArray();
        for (String s : quickTargets) qArr.put(s);
        JSONArray fArr = new JSONArray();
        for (CloudflareApiClient.FixedRule r : fixedRules) {
            try {
                JSONObject o = new JSONObject();
                o.put("sub", r.subdomain);
                o.put("svc", r.serviceUrl);
                fArr.put(o);
            } catch (Throwable ignored) {}
        }
        JSONArray tArr = new JSONArray();
        for (String s : tcpRules) tArr.put(s);

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt("tab", currentTab)
                .putInt("proto", protoIndex)
                .putString("cf_token", etCfToken.getText().toString().trim())
                .putString("cf_domain", etCfDomain.getText().toString().trim())
                .putString("gw_url", etGwRemoteUrl.getText().toString().trim())
                .putString("gw_user", etGwUser.getText().toString().trim())
                .putString("gw_pass", etGwPass.getText().toString())
                .putString("gw_port", etGwPort.getText().toString().trim())
                .putString("bore_server", etBoreServer.getText().toString().trim())
                .putString("bore_secret", etBoreSecret.getText().toString().trim())
                .putString("quick_targets", qArr.toString())
                .putString("fixed_rules", fArr.toString())
                .putString("tcp_rules", tArr.toString())
                .apply();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySyncedTheme();
        if (glassHost != null) glassHost.onResume();
        IntentFilter filter = new IntentFilter(CloudflaredService.ACTION_UPDATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(tunnelReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(tunnelReceiver, filter);
        }
        if (!CloudflaredService.LIVE_URLS.isEmpty()) {
            liveUrls.putAll(CloudflaredService.LIVE_URLS);
            renderLiveResults();
        }
        refreshServiceUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveState();
        if (glassHost != null) glassHost.onPause();
        try { unregisterReceiver(tunnelReceiver); } catch (Throwable ignored) {}
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        PredictiveBackHelper.finishWithPop(this);
    }

    @Override
    protected void onDestroy() {
        bgExecutor.shutdownNow();
        if (glassHost != null) glassHost.release();
        if (backHelper != null) backHelper.cleanup();
        super.onDestroy();
    }

    private int parsePort(String s, int def) {
        try {
            int p = Integer.parseInt(s.trim());
            return (p >= 1024 && p <= 65535) ? p : def;
        } catch (Throwable ignored) {
            return def;
        }
    }

    private void copyText(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            toast("已复制：" + text);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
