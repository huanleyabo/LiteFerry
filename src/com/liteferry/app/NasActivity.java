package com.liteferry.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.view.View;
import android.webkit.HttpAuthHandler;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.liteferry.app.nas.NasService;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 轻渡 · 掌上 NAS 控制界面（整合 PocketNAS 全协议引擎与轻渡极简 UI）。
 */
public class NasActivity extends Activity {

    private static final int REQ_FILE_CHOOSER = 4001;
    private static final int REQ_SHIZUKU_PERM = 4002;

    private ScrollView tabDash, tabSettings;
    private LinearLayout tabFiles, layoutFilesStopped, layoutWebContainer, layoutPermCard, layoutAuthFields;
    private TextView navDash, navFiles, navSettings;
    private LiquidGlassView nasTopGlassBar, nasGlassNavBar, fabNasToggleGlass;
    private TextView tvFabNasToggle;
    private View glassBtnNasToggle, glassBtnNasOpenInApp, glassBtnNasOpenBrowser, glassBtnNasApplySettings;
    private LiquidGlassHost nasGlassHost;

    private TextView tvTopBadge, tvSubStatus, tvHeroStatus, tvHeroIp, tvHeroSub;
    private TextView tvHttpUrl, tvWebDavUrl, tvSmbUrl, tvFtpUrl, tvFtpsUrl, tvSftpUrl;
    private TextView tvStoragePct, tvStorageDetail, tvBattery, tvTrafficDown, tvTrafficUp;
    private TextView tvPermStatus, tvLogs, tvWebAddr, tvKeepAliveStatus, tvActiveRootHint, btnSwitchIp;
    private ProgressBar pbStorage;
    private WebView nasWebView;

    private Button btnToggle, btnGrantPerm, btnOpenInApp, btnOpenBrowser, btnStartFromFiles, btnSmbForward445;
    private GlassSwitch cbEnHttp, cbEnSmb, cbEnFtp, cbEnFtps, cbEnSftp;
    private GlassSwitch cbAuth, cbReadOnly, cbAutoKeepAlive, cbBootStart;
    private EditText etPortHttp, etPortSmb, etPortFtp, etPortFtps, etPortSftp;
    private EditText etUser, etPass, etCustomRoot;
    private RadioGroup rgRootDir;
    private RadioButton rbAllStorage, rbDedicatedDir, rbCustomDir;

    private SharedPreferences prefs;
    private int currentTab = 0;
    private PredictiveBackHelper backHelper;
    private String lastLoadedWebUrl = "";
    private ValueCallback<Uri[]> fileChooserCallback;

    private String curHttpUrl = "", curWebDavUrl = "", curSmbUrl = "", curFtpUrl = "", curFtpsUrl = "", curSftpUrl = "";
    private String selectedIpOverride = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_nas);
        prefs = getSharedPreferences("nas_prefs", MODE_PRIVATE);

        bindViews();
        loadPrefs();
        setupWebView();
        setupListeners();
        applySyncedTheme();
        selectTab(0);
        ThemeManager.attachTactileFeedbackTree(findViewById(android.R.id.content));
    }

    private void applySyncedTheme() {
        ThemeManager.applyThemeToHierarchy(this, findViewById(R.id.nasRoot), findViewById(R.id.nasBackdropLayer));
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        TextView tTitle = findViewById(R.id.tvNasTopTitle);
        if (tTitle != null) tTitle.setTextColor(p.textPrimary);
        TextView tBack = findViewById(R.id.btnNasBackHome);
        if (tBack != null) tBack.setTextColor(p.textPrimary);
        styleNav(navDash, currentTab == 0);
        styleNav(navFiles, currentTab == 1);
        styleNav(navSettings, currentTab == 2);
        int nasAccTxt = (p.accent == 0xFFE4E4E7) ? 0xFF111113 : Color.WHITE;
        if (glassBtnNasOpenInApp != null) {
            glassBtnNasOpenInApp.setBackground(ThemeManager.makeHeroGlassPillBg(this, 999f));
            if (btnOpenInApp != null) btnOpenInApp.setTextColor(Color.WHITE);
        }
        if (glassBtnNasOpenBrowser != null) {
            glassBtnNasOpenBrowser.setBackground(ThemeManager.makeHeroGlassPillBg(this, 999f));
            if (btnOpenBrowser != null) btnOpenBrowser.setTextColor(Color.WHITE);
        }
        if (glassBtnNasApplySettings != null) {
            glassBtnNasApplySettings.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 12f));
            View b = findViewById(R.id.btnNasApplySettings);
            if (b instanceof TextView) ((TextView) b).setTextColor(nasAccTxt);
        }
        int[] nasPrimaryIds = {R.id.btnNasStartFromFiles, R.id.btnNasGrantPerm};
        for (int pid : nasPrimaryIds) {
            View pb = findViewById(pid);
            if (pb != null) {
                pb.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 12f));
                if (pb instanceof TextView) ((TextView) pb).setTextColor(nasAccTxt);
            }
        }
        int[] nasSecIds = {
                R.id.btnNasPickDir, R.id.btnNasManageMounts, R.id.btnNasSmbForward445, R.id.btnNasWebBack,
                R.id.btnNasWebReload, R.id.btnNasClearLogs
        };
        for (int nid : nasSecIds) {
            View nb = findViewById(nid);
            if (nb != null) {
                nb.setBackground(ThemeManager.makeSecondaryPillBg(this, p, 12f));
                if (nb instanceof TextView) ((TextView) nb).setTextColor(p.textPrimary);
            }
        }
        View jumpProto = findViewById(R.id.btnNasJumpProtocols);
        if (jumpProto instanceof TextView) {
            jumpProto.setBackground(null);
            ((TextView) jumpProto).setTextColor(p.accent);
        }
                GlassSwitch[] nasSwitches = {cbEnHttp, cbEnSmb, cbEnFtp, cbEnFtps, cbEnSftp, cbAuth, cbReadOnly, cbAutoKeepAlive, cbBootStart};
        for (GlassSwitch sw : nasSwitches) {
            if (sw != null) sw.setThemeColors(p.accent, p.isDark);
        }
        if (nasGlassHost != null) nasGlassHost.applyThemeToControls();
    }

    private void bindViews() {
        tabDash = findViewById(R.id.tabNasDash);
        tabFiles = findViewById(R.id.tabNasFiles);
        tabSettings = findViewById(R.id.tabNasSettings);
        layoutFilesStopped = findViewById(R.id.layoutNasFilesStopped);
        layoutWebContainer = findViewById(R.id.layoutNasWebContainer);
        layoutPermCard = findViewById(R.id.layoutNasPermCard);
        layoutAuthFields = findViewById(R.id.layoutNasAuthFields);

        navDash = findViewById(R.id.navNasDash);
        navFiles = findViewById(R.id.navNasFiles);
        navSettings = findViewById(R.id.navNasSettings);
        nasTopGlassBar = findViewById(R.id.nasTopGlassBar);
        nasGlassNavBar = findViewById(R.id.nasGlassNavBar);
        fabNasToggleGlass = findViewById(R.id.fabNasToggleGlass);
        tvFabNasToggle = findViewById(R.id.tvFabNasToggle);
        glassBtnNasToggle = findViewById(R.id.glassBtnNasToggle);
        glassBtnNasOpenInApp = findViewById(R.id.glassBtnNasOpenInApp);
        glassBtnNasOpenBrowser = findViewById(R.id.glassBtnNasOpenBrowser);
        glassBtnNasApplySettings = findViewById(R.id.glassBtnNasApplySettings);
        if (nasTopGlassBar != null) nasTopGlassBar.setPreset(LiquidGlassView.Preset.NAV_BAR);
        if (nasGlassNavBar != null) nasGlassNavBar.setPreset(LiquidGlassView.Preset.NAV_BAR);
        if (fabNasToggleGlass != null) {
            fabNasToggleGlass.setPreset(LiquidGlassView.Preset.DROPLET);
            fabNasToggleGlass.setOnClickListener(v -> toggleServer());
        }
        View nasBackdrop = findViewById(R.id.nasBackdropLayer);
        if (nasGlassNavBar != null && nasBackdrop != null) {
            nasGlassHost = new LiquidGlassHost(this, nasBackdrop, nasTopGlassBar, nasGlassNavBar, fabNasToggleGlass);
            if (tabDash instanceof ScrollView) nasGlassHost.attachScrollView((ScrollView) tabDash);
            if (tabSettings instanceof ScrollView) nasGlassHost.attachScrollView((ScrollView) tabSettings);
            nasGlassNavBar.setTabIndicator(3, 0, false);
            nasGlassNavBar.setOnTabDragSelectListener(idx -> selectTab(idx));
        }

        tvTopBadge = findViewById(R.id.tvNasTopBadge);
        tvSubStatus = findViewById(R.id.tvNasSubStatus);
        tvHeroStatus = findViewById(R.id.tvNasHeroStatus);
        tvHeroIp = findViewById(R.id.tvNasHeroIp);
        tvHeroSub = findViewById(R.id.tvNasHeroSub);

        tvHttpUrl = findViewById(R.id.tvNasHttpUrl);
        tvWebDavUrl = findViewById(R.id.tvNasWebDavUrl);
        tvSmbUrl = findViewById(R.id.tvNasSmbUrl);
        tvFtpUrl = findViewById(R.id.tvNasFtpUrl);
        tvFtpsUrl = findViewById(R.id.tvNasFtpsUrl);
        tvSftpUrl = findViewById(R.id.tvNasSftpUrl);

        tvStoragePct = findViewById(R.id.tvNasStoragePct);
        tvStorageDetail = findViewById(R.id.tvNasStorageDetail);
        pbStorage = findViewById(R.id.pbNasStorage);
        tvBattery = findViewById(R.id.tvNasBattery);
        tvTrafficDown = findViewById(R.id.tvNasTrafficDown);
        tvTrafficUp = findViewById(R.id.tvNasTrafficUp);

        tvPermStatus = findViewById(R.id.tvNasPermStatus);
        tvLogs = findViewById(R.id.tvNasLogs);
        tvWebAddr = findViewById(R.id.tvNasWebAddr);
        tvKeepAliveStatus = null;
        tvActiveRootHint = findViewById(R.id.tvNasActiveRootHint);
        btnSwitchIp = findViewById(R.id.btnNasSwitchIp);
        nasWebView = findViewById(R.id.nasWebView);

        btnToggle = findViewById(R.id.btnNasToggle);
        btnGrantPerm = findViewById(R.id.btnNasGrantPerm);
        btnOpenInApp = findViewById(R.id.btnNasOpenInApp);
        btnOpenBrowser = findViewById(R.id.btnNasOpenBrowser);
        btnStartFromFiles = findViewById(R.id.btnNasStartFromFiles);
        btnSmbForward445 = findViewById(R.id.btnNasSmbForward445);

        cbEnHttp = findViewById(R.id.cbNasEnHttp);
        cbEnSmb = findViewById(R.id.cbNasEnSmb);
        cbEnFtp = findViewById(R.id.cbNasEnFtp);
        cbEnFtps = findViewById(R.id.cbNasEnFtps);
        cbEnSftp = findViewById(R.id.cbNasEnSftp);

        etPortHttp = findViewById(R.id.etNasPortHttp);
        etPortSmb = findViewById(R.id.etNasPortSmb);
        etPortFtp = findViewById(R.id.etNasPortFtp);
        etPortFtps = findViewById(R.id.etNasPortFtps);
        etPortSftp = findViewById(R.id.etNasPortSftp);

        rgRootDir = findViewById(R.id.rgNasRootDir);
        rbAllStorage = findViewById(R.id.rbNasAllStorage);
        rbDedicatedDir = findViewById(R.id.rbNasDedicatedDir);
        rbCustomDir = findViewById(R.id.rbNasCustomDir);
        etCustomRoot = findViewById(R.id.etNasCustomRoot);

        cbAuth = findViewById(R.id.cbNasAuth);
        etUser = findViewById(R.id.etNasUser);
        etPass = findViewById(R.id.etNasPass);
        cbReadOnly = findViewById(R.id.cbNasReadOnly);
        cbAutoKeepAlive = findViewById(R.id.cbNasAutoKeepAlive);
        cbBootStart = findViewById(R.id.cbNasBootStart);
    }

    private void setupWebView() {
        WebSettings ws = nasWebView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);

        nasWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedHttpAuthRequest(WebView view, HttpAuthHandler handler, String host, String realm) {
                if (cbAuth.isChecked()) {
                    handler.proceed(etUser.getText().toString().trim(), etPass.getText().toString());
                } else {
                    super.onReceivedHttpAuthRequest(view, handler, host, realm);
                }
            }
        });

        nasWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(NasActivity.this)
                        .setTitle("轻渡 NAS")
                        .setMessage(message)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(NasActivity.this)
                        .setTitle("确认操作")
                        .setMessage(message)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, JsPromptResult result) {
                final EditText input = new EditText(NasActivity.this);
                input.setText(defaultValue);
                new AlertDialog.Builder(NasActivity.this)
                        .setTitle(message)
                        .setView(input)
                        .setPositiveButton("确定", (d, w) -> result.confirm(input.getText().toString()))
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                if (fileChooserCallback != null) fileChooserCallback.onReceiveValue(null);
                fileChooserCallback = filePathCallback;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(Intent.createChooser(i, "选择要上传的文件"), REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    fileChooserCallback = null;
                    return false;
                }
            }
        });

        nasWebView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            try {
                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                req.setMimeType(mimetype);
                String fname = URLUtil.guessFileName(url, contentDisposition, mimetype);
                req.setTitle(fname);
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fname);
                DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                if (dm != null) {
                    dm.enqueue(req);
                    Toast.makeText(this, "已开始下载: " + fname, Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            }
        });
    }

    private void setupListeners() {
        View btnBack = findViewById(R.id.btnNasBackHome);
        if (btnBack != null) {
            btnBack.setOnClickListener(v -> PredictiveBackHelper.finishWithPop(this));
        }
        backHelper = new PredictiveBackHelper(this, () -> !(currentTab == 1 && nasWebView != null && nasWebView.canGoBack()));
        syncNasBackIntercept();
        if (false) {
        }
        if (tvTopBadge != null) {
            tvTopBadge.setOnClickListener(v -> {
                selectTab(0);
                refreshUi();
                Toast.makeText(this, NasService.isRunning
                        ? ("NAS 运行中 · " + NasService.getActiveProtocolsSummary())
                        : "NAS 未启动，点击右下角 ▶ 即可一键启动", Toast.LENGTH_SHORT).show();
            });
        }
        navDash.setOnClickListener(v -> selectTab(0));
        navFiles.setOnClickListener(v -> selectTab(1));
        navSettings.setOnClickListener(v -> selectTab(2));
        findViewById(R.id.btnNasJumpProtocols).setOnClickListener(v -> selectTab(2));


        btnGrantPerm.setOnClickListener(v -> requestStoragePermission());
        btnToggle.setOnClickListener(v -> toggleServer());
        btnStartFromFiles.setOnClickListener(v -> {
            if (!NasService.isRunning) {
                cbEnHttp.setChecked(true);
                toggleServer();
            }
        });
        btnOpenInApp.setOnClickListener(v -> {
            if (!NasService.isRunning || !NasService.activeHttp) {
                Toast.makeText(this, "请先启动 HTTP/WebDAV 服务", Toast.LENGTH_SHORT).show();
                return;
            }
            selectTab(1);
        });
        btnOpenBrowser.setOnClickListener(v -> {
            if (!NasService.isRunning || !NasService.activeHttp) {
                Toast.makeText(this, "请先启动 HTTP/WebDAV 服务", Toast.LENGTH_SHORT).show();
                return;
            }
            String u = "http://127.0.0.1:" + NasService.activePort + "/";
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
            } catch (Exception e) {
                Toast.makeText(this, "无法打开浏览器", Toast.LENGTH_SHORT).show();
            }
        });

        findViewById(R.id.btnNasWebBack).setOnClickListener(v -> {
            if (nasWebView.canGoBack()) nasWebView.goBack();
            else Toast.makeText(this, "已是第一页", Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.btnNasWebReload).setOnClickListener(v -> syncFilesTab(true));
        findViewById(R.id.btnNasClearLogs).setOnClickListener(v -> {
            NasService.clearLogs();
            refreshUi();
        });

        bindProtoQr(R.id.tvNasHttpUrl, "掌上 NAS · HTTP", "浏览器控制台地址", () -> curHttpUrl);
        bindProtoQr(R.id.tvNasWebDavUrl, "掌上 NAS · WebDAV", "播放器 / 电视挂载地址", () -> curWebDavUrl);
        bindProtoQr(R.id.tvNasSmbUrl, "掌上 NAS · SMB2", "Windows / Mac 网上邻居", () -> curSmbUrl);
        bindProtoQr(R.id.tvNasFtpUrl, "掌上 NAS · FTP", "文件管理器直连地址", () -> curFtpUrl);
        bindProtoQr(R.id.tvNasFtpsUrl, "掌上 NAS · FTPS", "TLS 加密 FTP 地址", () -> curFtpsUrl);
        bindProtoQr(R.id.tvNasSftpUrl, "掌上 NAS · SFTP", "SSH 加密文件通道", () -> curSftpUrl);

        rgRootDir.setOnCheckedChangeListener((g, id) -> updateRootHint());
        findViewById(R.id.btnNasPickDir).setOnClickListener(v -> {
            if (!hasStoragePermission()) {
                Toast.makeText(this, "请先授予所有文件访问权限", Toast.LENGTH_SHORT).show();
                requestStoragePermission();
                return;
            }
            File start = getSelectedRootDir();
            if (start == null || !start.exists() || !start.isDirectory()) {
                start = Environment.getExternalStorageDirectory();
            }
            showFolderPickerDialog(start);
        });
        findViewById(R.id.btnNasApplySettings).setOnClickListener(v -> applySettingsAndMaybeRestart());
        View btnMounts = findViewById(R.id.btnNasManageMounts);
        if (btnMounts != null) btnMounts.setOnClickListener(v -> showMountManagerDialog());
        btnSwitchIp.setOnClickListener(v -> showIpPickerDialog());
        tvHeroIp.setOnClickListener(v -> showIpPickerDialog());
        cbAuth.setOnCheckedChangeListener(checked ->
                layoutAuthFields.setVisibility(checked ? View.VISIBLE : View.GONE));

        btnSmbForward445.setOnClickListener(v -> {
            Toast.makeText(this, "正在请求 Root 配置 445 端口转发...", Toast.LENGTH_SHORT).show();
            int smbPort = parsePort(etPortSmb, 4445);
            new Thread(() -> {
                String cmd = "iptables -t nat -D PREROUTING -p tcp --dport 445 -j REDIRECT --to-port " + smbPort + " 2>/dev/null; "
                        + "iptables -t nat -A PREROUTING -p tcp --dport 445 -j REDIRECT --to-port " + smbPort
                        + " && echo DONE_IPT_445";
                String res = KeepAliveHelper.execRootCommand(cmd);
                boolean ok = res.contains("DONE_IPT_445");
                String msg = ok
                        ? "已将 445 端口转发至 " + smbPort + "，Windows 可直接访问 \\\\" + getLanIp() + "\\PocketNAS"
                        : "Root 转发失败: " + res;
                NasService.addLog(msg);
                runOnUiThread(() -> {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    refreshUi();
                });
            }, "SmbFwd445").start();
        });

    }

    private void runShizukuKeepAlive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && KeepAliveHelper.isShizukuInstalled(this)
                && checkSelfPermission("moe.shizuku.manager.permission.API_V23") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"moe.shizuku.manager.permission.API_V23"}, REQ_SHIZUKU_PERM);
            return;
        }
        new Thread(() -> {
            KeepAliveHelper.Result res = KeepAliveHelper.applyShizukuKeepAlive(this);
            runOnUiThread(() -> {
                Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                if (res.needsUserAction && res.actionIntent != null) {
                    try { startActivity(res.actionIntent); } catch (Throwable ignored) {}
                }
                refreshKeepAliveStatus();
            });
        }, "NasKaShizuku").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySyncedTheme();
        if (nasGlassHost != null) nasGlassHost.onResume();
        if (!NasService.isRunning && KeepAliveHelper.isRootApplied(this) && KeepAliveHelper.isNasWantRunningFlagSet(this)) {
            try {
                Intent svc = NasService.buildStartIntentFromPrefs(this);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
                else startService(svc);
            } catch (Throwable ignored) {}
        }
        NasService.stateListener = () -> runOnUiThread(this::refreshUi);
        refreshPermissionCard();
        refreshKeepAliveStatus();
        refreshUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (nasGlassHost != null) nasGlassHost.onPause();
        NasService.stateListener = null;
        savePrefs(
                parsePort(etPortHttp, 8088),
                parsePort(etPortFtp, 2121),
                parsePort(etPortFtps, 2122),
                parsePort(etPortSftp, 2222),
                parsePort(etPortSmb, 4445)
        );
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        if (backHelper != null && backHelper.onDispatchTouchEvent(ev)) return true;
        return super.dispatchTouchEvent(ev);
    }

    private void syncNasBackIntercept() {
        if (backHelper == null) return;
        boolean need = (currentTab == 1 && nasWebView != null && nasWebView.canGoBack());
        backHelper.syncSystemBackIntercept(need, this::onBackPressed);
    }

    private void showNasQrCard() {
        if (!NasService.isRunning || !NasService.activeHttp) {
            Toast.makeText(this, "请先启动 HTTP/WebDAV 服务", Toast.LENGTH_SHORT).show();
            return;
        }
        String ip = getLanIp();
        String url = "http://" + ip + ":" + NasService.activePort + "/";
        QrShareCardExporter.showQrShareDialog(
                this, "掌上 NAS · 私有云", "浏览器与多协议文件管理",
                url, "同一局域网扫码进入轻渡 NAS 控制台", 0xFF16A34A);
    }

    @Override
    public void onBackPressed() {
        if (currentTab == 1 && nasWebView != null && nasWebView.canGoBack()) {
            nasWebView.goBack();
            return;
        }
        PredictiveBackHelper.finishWithPop(this);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER && fileChooserCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    results = new Uri[n];
                    for (int i = 0; i < n; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            fileChooserCallback.onReceiveValue(results);
            fileChooserCallback = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_SHIZUKU_PERM) runShizukuKeepAlive();
        refreshPermissionCard();
    }

    private void selectTab(int index) {
        int dir = (index >= currentTab) ? 1 : -1;
        boolean changed = (index != currentTab);
        currentTab = index;
        tabDash.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        tabFiles.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        tabSettings.setVisibility(index == 2 ? View.VISIBLE : View.GONE);

        if (changed) {
            View target = (index == 1) ? tabFiles : (index == 2 ? tabSettings : tabDash);
            float dp = getResources().getDisplayMetrics().density;
            target.animate().cancel();
            target.setAlpha(0f);
            target.setTranslationX(dir * 34f * dp);
            target.setScaleX(0.97f);
            target.setScaleY(0.97f);
            target.animate().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f)
                    .setDuration(250)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(2.4f))
                    .start();
        }

        styleNav(navDash, index == 0);
        styleNav(navFiles, index == 1);
        styleNav(navSettings, index == 2);

        if (nasGlassNavBar != null) nasGlassNavBar.setTabIndicator(3, index, true);
        if (nasGlassHost != null) nasGlassHost.requestCapture();
        if (index == 1) syncFilesTab(false);
    }

    private void styleNav(TextView tv, boolean active) {
        if (tv == null) return;
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        int idleColor = Color.argb(214, Color.red(p.textPrimary), Color.green(p.textPrimary), Color.blue(p.textPrimary));
        tv.setTextColor(active ? p.accent : idleColor);
        tv.setTypeface(null, Typeface.BOLD);
    }

    private void syncFilesTab(boolean forceReload) {
        if (NasService.isRunning && NasService.activeHttp) {
            layoutFilesStopped.setVisibility(View.GONE);
            layoutWebContainer.setVisibility(View.VISIBLE);
            String url = "http://127.0.0.1:" + NasService.activePort + "/";
            tvWebAddr.setText(url);
            if (forceReload || !url.equals(lastLoadedWebUrl)) {
                lastLoadedWebUrl = url;
                nasWebView.loadUrl(url);
            }
        } else {
            layoutWebContainer.setVisibility(View.GONE);
            layoutFilesStopped.setVisibility(View.VISIBLE);
        }
    }

    private void loadPrefs() {
        cbEnHttp.setChecked(prefs.getBoolean("en_http", true));
        etPortHttp.setText(String.valueOf(prefs.getInt("port", 8088)));
        cbEnFtp.setChecked(prefs.getBoolean("en_ftp", false));
        etPortFtp.setText(String.valueOf(prefs.getInt("port_ftp", 2121)));
        cbEnFtps.setChecked(prefs.getBoolean("en_ftps", false));
        etPortFtps.setText(String.valueOf(prefs.getInt("port_ftps", 2122)));
        cbEnSftp.setChecked(prefs.getBoolean("en_sftp", false));
        etPortSftp.setText(String.valueOf(prefs.getInt("port_sftp", 2222)));
        cbEnSmb.setChecked(prefs.getBoolean("en_smb", false));
        etPortSmb.setText(String.valueOf(prefs.getInt("port_smb", 4445)));

        int rootMode = prefs.getInt("root_mode", 0);
        if (rootMode == 1) rbDedicatedDir.setChecked(true);
        else if (rootMode == 2) rbCustomDir.setChecked(true);
        else rbAllStorage.setChecked(true);
        etCustomRoot.setText(prefs.getString("custom_root", ""));
        etCustomRoot.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(android.text.Editable s) {
                if (s != null && !s.toString().trim().isEmpty() && !rbCustomDir.isChecked()) {
                    rbCustomDir.setChecked(true);
                }
                updateRootHint();
            }
        });
        updateRootHint();

        boolean auth = prefs.getBoolean("auth", false);
        cbAuth.setChecked(auth);
        layoutAuthFields.setVisibility(auth ? View.VISIBLE : View.GONE);
        etUser.setText(prefs.getString("user", "admin"));
        etPass.setText(prefs.getString("pass", "123456"));
        cbReadOnly.setChecked(prefs.getBoolean("readonly", false));
        cbAutoKeepAlive.setChecked(prefs.getBoolean("auto_ka", true));
        cbBootStart.setChecked(prefs.getBoolean("boot_start", false));
    }

    private void savePrefs(int portHttp, int portFtp, int portFtps, int portSftp, int portSmb) {
        int rootMode = rbDedicatedDir.isChecked() ? 1 : (rbCustomDir.isChecked() ? 2 : 0);
        prefs.edit()
                .putBoolean("en_http", cbEnHttp.isChecked())
                .putInt("port", portHttp)
                .putBoolean("en_ftp", cbEnFtp.isChecked())
                .putInt("port_ftp", portFtp)
                .putBoolean("en_ftps", cbEnFtps.isChecked())
                .putInt("port_ftps", portFtps)
                .putBoolean("en_sftp", cbEnSftp.isChecked())
                .putInt("port_sftp", portSftp)
                .putBoolean("en_smb", cbEnSmb.isChecked())
                .putInt("port_smb", portSmb)
                .putInt("root_mode", rootMode)
                .putString("custom_root", etCustomRoot.getText().toString().trim())
                .putBoolean("auth", cbAuth.isChecked())
                .putString("user", etUser.getText().toString().trim())
                .putString("pass", etPass.getText().toString())
                .putBoolean("readonly", cbReadOnly.isChecked())
                .putBoolean("auto_ka", cbAutoKeepAlive.isChecked())
                .putBoolean("boot_start", cbBootStart.isChecked())
                .apply();
    }

    private int parsePort(EditText et, int fallback) {
        try {
            int p = Integer.parseInt(et.getText().toString().trim());
            if (p >= 1024 && p <= 65535) return p;
        } catch (Exception ignored) {}
        return fallback;
    }

    private File getSelectedRootDir() {
        if (rbDedicatedDir.isChecked()) {
            return new File(Environment.getExternalStorageDirectory(), "LiteFerryNAS");
        }
        if (rbCustomDir.isChecked()) {
            String custom = etCustomRoot.getText().toString().trim();
            if (!custom.isEmpty()) return new File(custom);
        }
        return Environment.getExternalStorageDirectory();
    }

    private void toggleServer() {
        if (NasService.isRunning) {
            ThemeManager.playServiceToggleFeedback(false, glassBtnNasToggle, fabNasToggleGlass, tvTopBadge);
            if (btnToggle != null) btnToggle.setText("正在停止 NAS...");
            Toast.makeText(this, "正在停止「掌上 NAS」服务...", Toast.LENGTH_SHORT).show();
            Intent stopIntent = new Intent(this, NasService.class);
            stopIntent.setAction(NasService.ACTION_STOP);
            startService(stopIntent);
            return;
        }
        if (!hasStoragePermission()) {
            Toast.makeText(this, "请先授予所有文件访问权限", Toast.LENGTH_SHORT).show();
            requestStoragePermission();
            return;
        }
        if (!cbEnHttp.isChecked() && !cbEnFtp.isChecked() && !cbEnFtps.isChecked()
                && !cbEnSftp.isChecked() && !cbEnSmb.isChecked()) {
            Toast.makeText(this, "请至少在「设置」中勾选一个协议", Toast.LENGTH_SHORT).show();
            selectTab(2);
            return;
        }

        ThemeManager.playServiceToggleFeedback(true, glassBtnNasToggle, fabNasToggleGlass, tvTopBadge);
        if (btnToggle != null) btnToggle.setText("正在启动 NAS...");
        Toast.makeText(this, "正在启动「掌上 NAS」服务...", Toast.LENGTH_SHORT).show();
        startNasWithCurrentConfig();
    }

    private void startNasWithCurrentConfig() {
        int portHttp = parsePort(etPortHttp, 8088);
        int portFtp = parsePort(etPortFtp, 2121);
        int portFtps = parsePort(etPortFtps, 2122);
        int portSftp = parsePort(etPortSftp, 2222);
        int portSmb = parsePort(etPortSmb, 4445);
        savePrefs(portHttp, portFtp, portFtps, portSftp, portSmb);

        File root = getSelectedRootDir();
        if (!root.exists()) root.mkdirs();

        Intent svc = new Intent(this, NasService.class);
        svc.setAction(NasService.ACTION_START);
        svc.putExtra(NasService.EXTRA_ROOT, root.getAbsolutePath());
        svc.putExtra(NasService.EXTRA_AUTH, cbAuth.isChecked());
        svc.putExtra(NasService.EXTRA_USER, etUser.getText().toString().trim());
        svc.putExtra(NasService.EXTRA_PASS, etPass.getText().toString());
        svc.putExtra(NasService.EXTRA_READONLY, cbReadOnly.isChecked());
        svc.putExtra(NasService.EXTRA_AUTO_KA, cbAutoKeepAlive.isChecked());
        svc.putExtra(NasService.EXTRA_EN_HTTP, cbEnHttp.isChecked());
        svc.putExtra(NasService.EXTRA_PORT, portHttp);
        svc.putExtra(NasService.EXTRA_EN_FTP, cbEnFtp.isChecked());
        svc.putExtra(NasService.EXTRA_PORT_FTP, portFtp);
        svc.putExtra(NasService.EXTRA_EN_FTPS, cbEnFtps.isChecked());
        svc.putExtra(NasService.EXTRA_PORT_FTPS, portFtps);
        svc.putExtra(NasService.EXTRA_EN_SFTP, cbEnSftp.isChecked());
        svc.putExtra(NasService.EXTRA_PORT_SFTP, portSftp);
        svc.putExtra(NasService.EXTRA_EN_SMB, cbEnSmb.isChecked());
        svc.putExtra(NasService.EXTRA_PORT_SMB, portSmb);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
        else startService(svc);
    }

    private void refreshUi() {
        if (nasGlassHost != null) nasGlassHost.requestCapture();
        String ip = getLanIp();
        tvHeroIp.setText(ip);

        if (NasService.isRunning) {
            tvTopBadge.setText("运行中");
            ThemeManager.styleStatusGlassBadge(this, tvTopBadge, true, false);
            tvSubStatus.setText(NasService.getActiveProtocolsSummary());

            tvHeroStatus.setText("NAS 服务运行中 · " + (NasService.activeReadOnly ? "只读" : "读写"));
            tvHeroStatus.setTextColor(Color.parseColor("#4ADE80"));
            tvHeroSub.setText("活跃协议: " + NasService.getActiveProtocolsSummary());
            btnToggle.setText("停止 NAS 服务");
            if (tvFabNasToggle != null) { tvFabNasToggle.setText("■"); tvFabNasToggle.setTextColor(Color.parseColor("#15803D")); }
            if (fabNasToggleGlass != null) { fabNasToggleGlass.setCustomTint(0); fabNasToggleGlass.setGlowColor(0xFF10B981, true); }
            btnToggle.setBackgroundColor(Color.TRANSPARENT);
            btnToggle.setTextColor(Color.WHITE);
            if (glassBtnNasToggle != null) glassBtnNasToggle.setBackground(ThemeManager.makePrimaryPillBg(this, 0xFFEF4444, 999f));
        } else {
            tvTopBadge.setText("已停止");
            ThemeManager.styleStatusGlassBadge(this, tvTopBadge, false, false);
            tvSubStatus.setText("多协议掌上存储服务");

            tvHeroStatus.setText("NAS 服务未启动");
            tvHeroStatus.setTextColor(Color.parseColor("#A1A1AA"));
            tvHeroSub.setText("在「设置」中勾选所需协议，点击下方按钮一键启动");
            btnToggle.setText("启动 NAS 服务");
            if (tvFabNasToggle != null) { tvFabNasToggle.setText("▶"); tvFabNasToggle.setTextColor(ThemeManager.getPalette(this).accent); }
            if (fabNasToggleGlass != null) { fabNasToggleGlass.setCustomTint(0); fabNasToggleGlass.setGlowColor(ThemeManager.getPalette(this).accent, false); }
            btnToggle.setBackgroundColor(Color.TRANSPARENT);
            btnToggle.setTextColor(Color.parseColor("#111113"));
            if (glassBtnNasToggle != null) glassBtnNasToggle.setBackground(ThemeManager.makeRoundedBg(this, Color.WHITE, 0, 999f, 0));
        }

        curHttpUrl = (NasService.isRunning && NasService.activeHttp) ? "http://" + ip + ":" + NasService.activePort + "/" : "";
        curWebDavUrl = (NasService.isRunning && NasService.activeHttp) ? "http://" + ip + ":" + NasService.activePort + "/dav/" : "";
        curSmbUrl = (NasService.isRunning && NasService.activeSmb) ? "smb://" + ip + ":" + NasService.activeSmbPort + "/PocketNAS" : "";
        curFtpUrl = (NasService.isRunning && NasService.activeFtp) ? "ftp://" + ip + ":" + NasService.activeFtpPort + "/" : "";
        curFtpsUrl = (NasService.isRunning && NasService.activeFtps) ? "ftps://" + ip + ":" + NasService.activeFtpsPort + "/" : "";
        curSftpUrl = (NasService.isRunning && NasService.activeSftp) ? "sftp://" + ip + ":" + NasService.activeSftpPort + "/" : "";

        tvHttpUrl.setText("HTTP WebUI:  " + (curHttpUrl.isEmpty() ? "未运行" : curHttpUrl));
        tvWebDavUrl.setText("WebDAV:  " + (curWebDavUrl.isEmpty() ? "未运行" : curWebDavUrl));
        tvSmbUrl.setText("SMB2:  " + (curSmbUrl.isEmpty() ? "未启用" : curSmbUrl));
        tvFtpUrl.setText("FTP:  " + (curFtpUrl.isEmpty() ? "未启用" : curFtpUrl));
        tvFtpsUrl.setText("FTPS:  " + (curFtpsUrl.isEmpty() ? "未启用" : curFtpsUrl));
        tvSftpUrl.setText("SFTP:  " + (curSftpUrl.isEmpty() ? "未启用" : curSftpUrl));

        try {
            StatFs sf = new StatFs(Environment.getExternalStorageDirectory().getPath());
            long total = sf.getTotalBytes();
            long avail = sf.getAvailableBytes();
            long used = total - avail;
            int pct = total > 0 ? (int) (used * 100L / total) : 0;
            pbStorage.setProgress(pct);
            tvStoragePct.setText(pct + "%");
            tvStorageDetail.setText(String.format(Locale.US, "已用 %.1f GB · 可用 %.1f GB / 共 %.1f GB",
                    used / 1e9, avail / 1e9, total / 1e9));
        } catch (Throwable ignored) {}

        int[] bat = NasService.getBatteryInfo(this);
        if (bat[0] >= 0) {
            tvBattery.setText(String.format(Locale.US, "%d%% · %.1f℃",
                    bat[0], bat[2] / 10.0));
        }
        tvTrafficDown.setText(fmtBytes(NasService.totalDownloadBytes.get()));
        tvTrafficUp.setText(fmtBytes(NasService.totalUploadBytes.get()));
        tvLogs.setText(NasService.getLogsText());

        if (currentTab == 1) syncFilesTab(false);
    }

    private void refreshKeepAliveStatus() {
        new Thread(() -> {
            String s = KeepAliveHelper.getStatusSummary(this);
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed() && tvKeepAliveStatus != null) tvKeepAliveStatus.setText(s);
            });
        }, "NasKaStatus").start();
    }

    private void refreshPermissionCard() {
        boolean ok = hasStoragePermission();
        layoutPermCard.setVisibility(ok ? View.GONE : View.VISIBLE);
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, 101);
        }
    }

    private void copyIfReady(String label, String text) {
        if (text == null || text.isEmpty()) {
            Toast.makeText(this, label + " 尚未运行", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(this, "已复制 " + label + " 地址", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateRootHint() {
        if (tvActiveRootHint != null) {
            File f = getSelectedRootDir();
            tvActiveRootHint.setText("当前共享路径：" + (f != null ? f.getAbsolutePath() : "/storage/emulated/0"));
        }
    }

    private void showFolderPickerDialog(File currentDir) {
        if (currentDir == null || !currentDir.exists()) {
            currentDir = Environment.getExternalStorageDirectory();
        }
        final File dir = currentDir;
        File[] children = dir.listFiles(f -> f.isDirectory() && !f.isHidden());
        List<File> subDirs = new ArrayList<>();
        if (children != null) {
            subDirs.addAll(Arrays.asList(children));
            Collections.sort(subDirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        }
        boolean canGoUp = dir.getParentFile() != null && dir.getParentFile().canRead();
        List<String> labels = new ArrayList<>();
        if (canGoUp) labels.add(".. 返回上级目录");
        for (File f : subDirs) labels.add("📁  " + f.getName());

        new AlertDialog.Builder(this)
                .setTitle(dir.getAbsolutePath())
                .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                    if (canGoUp && which == 0) {
                        showFolderPickerDialog(dir.getParentFile());
                    } else {
                        int idx = canGoUp ? which - 1 : which;
                        if (idx >= 0 && idx < subDirs.size()) {
                            showFolderPickerDialog(subDirs.get(idx));
                        }
                    }
                })
                .setPositiveButton("选定当前目录", (dialog, which) -> {
                    rbCustomDir.setChecked(true);
                    etCustomRoot.setText(dir.getAbsolutePath());
                    updateRootHint();
                    applySettingsAndMaybeRestart();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void applySettingsAndMaybeRestart() {
        int portHttp = parsePort(etPortHttp, 8088);
        int portFtp = parsePort(etPortFtp, 2121);
        int portFtps = parsePort(etPortFtps, 2122);
        int portSftp = parsePort(etPortSftp, 2222);
        int portSmb = parsePort(etPortSmb, 4445);
        savePrefs(portHttp, portFtp, portFtps, portSftp, portSmb);
        updateRootHint();
        if (NasService.isRunning) {
            startNasWithCurrentConfig();
            Toast.makeText(this, "配置已保存，NAS 已自动重启生效", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show();
        }
    }

    private void showIpPickerDialog() {
        List<String> ips = NetworkUtils.getLanIpAddresses(this);
        if (ips == null || ips.isEmpty()) {
            Toast.makeText(this, "未检测到可用的局域网 IP，请检查 Wi-Fi 或热点", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = ips.toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setTitle("选择显示的局域网地址")
                .setItems(items, (d, which) -> {
                    selectedIpOverride = items[which];
                    refreshUi();
                    Toast.makeText(this, "已切换展示地址为 " + selectedIpOverride, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String getLanIp() {
        List<String> ips = NetworkUtils.getLanIpAddresses(this);
        if (ips != null && !ips.isEmpty()) {
            if (!selectedIpOverride.isEmpty() && ips.contains(selectedIpOverride)) {
                return selectedIpOverride;
            }
            return ips.get(0);
        }
        return "127.0.0.1";
    }

    private String fmtBytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0));
    }

    private interface StrSupplier { String get(); }

    private void bindProtoQr(int viewId, String badge, String title, StrSupplier urlSup) {
        View v = findViewById(viewId);
        if (v == null) return;
        v.setOnClickListener(btn -> {
            String u = urlSup.get();
            if (u == null || u.trim().isEmpty()) {
                Toast.makeText(this, "该协议尚未启动", Toast.LENGTH_SHORT).show();
                return;
            }
            ThemeManager.Palette p = ThemeManager.getPalette(this);
            QrShareCardExporter.showQrShareDialog(
                    this, badge, title, u.trim(),
                    "同一局域网扫码获取连接地址或分享卡片", p.accent);
        });
    }

    private void showMountManagerDialog() {
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        float den = getResources().getDisplayMetrics().density;
        int dp16 = (int) (16 * den), dp12 = (int) (12 * den), dp8 = (int) (8 * den);
        int accTxt = (p.accent == 0xFFE4E4E7 || p.accent == 0xFFFFFFFF) ? 0xFF111113 : Color.WHITE;

        android.widget.LinearLayout root = new android.widget.LinearLayout(this);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        root.setPadding(dp16, dp16, dp16, dp16);
        android.graphics.drawable.GradientDrawable rootBg = new android.graphics.drawable.GradientDrawable();
        rootBg.setColor(p.card);
        rootBg.setCornerRadius(24 * den);
        rootBg.setStroke((int) den, p.cardBorder);
        root.setBackground(rootBg);

        TextView tvTitle = new TextView(this);
        java.util.List<com.liteferry.app.nas.NasMountManager.MountRule> list =
                com.liteferry.app.nas.NasMountManager.getAll(this);
        tvTitle.setText("共享映射与联合存储池 (" + list.size() + ")");
        tvTitle.setTextColor(p.textPrimary);
        tvTitle.setTextSize(17f);
        tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText("支持按协议/IP 分配目录，或用分号 ; 合并多目录为联合存储池");
        tvSub.setTextColor(p.textSecondary);
        tvSub.setTextSize(12f);
        android.widget.LinearLayout.LayoutParams subLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = (int) (4 * den);
        subLp.bottomMargin = dp12;
        root.addView(tvSub, subLp);

        AlertDialog dlg = new AlertDialog.Builder(this).setView(root).create();
        if (dlg.getWindow() != null) dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        android.widget.LinearLayout listBox = new android.widget.LinearLayout(this);
        listBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        sv.addView(listBox);
        android.widget.LinearLayout.LayoutParams svLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        svLp.bottomMargin = dp12;
        root.addView(sv, svLp);

        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("当前未配置自定义规则，所有协议共享默认根目录。\n点击下方「新增映射 / 合并池」开始配置。");
            empty.setTextColor(p.textSecondary);
            empty.setTextSize(13f);
            empty.setPadding(dp12, dp12, dp12, dp12);
            empty.setBackground(ThemeManager.makeSoftPillBg(this, p.pillBg, p.cardBorder, 16f));
            listBox.addView(empty);
        } else {
            for (com.liteferry.app.nas.NasMountManager.MountRule r : list) {
                android.widget.LinearLayout item = new android.widget.LinearLayout(this);
                item.setOrientation(android.widget.LinearLayout.HORIZONTAL);
                item.setGravity(android.view.Gravity.CENTER_VERTICAL);
                item.setPadding(dp12, dp12, dp12, dp12);
                item.setBackground(ThemeManager.makeSoftPillBg(this, p.pillBg, p.cardBorder, 16f));
                android.widget.LinearLayout.LayoutParams ilp = new android.widget.LinearLayout.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.bottomMargin = dp8;
                item.setLayoutParams(ilp);

                android.widget.LinearLayout info = new android.widget.LinearLayout(this);
                info.setOrientation(android.widget.LinearLayout.VERTICAL);
                android.widget.LinearLayout.LayoutParams infLp = new android.widget.LinearLayout.LayoutParams(
                        0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                infLp.rightMargin = dp8;
                info.setLayoutParams(infLp);

                TextView t1 = new TextView(this);
                String tag = r.isMerged() ? (" · 联合池(" + r.localPaths.size() + "目录)") : "";
                String ro = r.readOnly ? " · 只读" : "";
                t1.setText("/" + r.alias + tag + ro);
                t1.setTextColor(p.textPrimary);
                t1.setTextSize(14f);
                t1.setTypeface(null, android.graphics.Typeface.BOLD);
                info.addView(t1);

                TextView t2 = new TextView(this);
                t2.setText("协议: " + r.protocols + " · 地址: " + r.bindIp + "\n" + android.text.TextUtils.join(" + ", r.localPaths));
                t2.setTextColor(p.textSecondary);
                t2.setTextSize(11.5f);
                info.addView(t2);
                item.addView(info);

                TextView btnDel = new TextView(this);
                btnDel.setText("删除");
                btnDel.setTextColor(0xFFDC2626);
                btnDel.setTextSize(12f);
                btnDel.setTypeface(null, android.graphics.Typeface.BOLD);
                btnDel.setPadding((int) (12 * den), (int) (6 * den), (int) (12 * den), (int) (6 * den));
                btnDel.setBackground(ThemeManager.makeSoftPillBg(this, p.card, p.cardBorder, 999f));
                btnDel.setOnClickListener(v -> {
                    com.liteferry.app.nas.NasMountManager.removeMount(this, r.id);
                    Toast.makeText(this, "已删除映射 /" + r.alias, Toast.LENGTH_SHORT).show();
                    dlg.dismiss();
                    showMountManagerDialog();
                });
                item.addView(btnDel);
                listBox.addView(item);
            }
        }

        android.widget.LinearLayout btnRow = new android.widget.LinearLayout(this);
        btnRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        TextView btnClose = makeThemedCapsuleBtn("关闭", p.pillBg, p.textPrimary, p.cardBorder, den);
        TextView btnAdd = makeThemedCapsuleBtn("新增映射 / 合并池", p.accent, accTxt, p.accent, den);
        android.widget.LinearLayout.LayoutParams lp1 = new android.widget.LinearLayout.LayoutParams(0, (int) (42 * den), 1f);
        lp1.rightMargin = dp8;
        android.widget.LinearLayout.LayoutParams lp2 = new android.widget.LinearLayout.LayoutParams(0, (int) (42 * den), 1.4f);
        btnRow.addView(btnClose, lp1);
        btnRow.addView(btnAdd, lp2);
        root.addView(btnRow);

        btnClose.setOnClickListener(v -> dlg.dismiss());
        btnAdd.setOnClickListener(v -> { dlg.dismiss(); showAddMountDialog(); });
        dlg.show();
    }

    private void showAddMountDialog() {
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        float den = getResources().getDisplayMetrics().density;
        int dp16 = (int) (16 * den), dp10 = (int) (10 * den), dp8 = (int) (8 * den);
        int accTxt = (p.accent == 0xFFE4E4E7 || p.accent == 0xFFFFFFFF) ? 0xFF111113 : Color.WHITE;

        android.widget.LinearLayout root = new android.widget.LinearLayout(this);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        root.setPadding(dp16, dp16, dp16, dp16);
        android.graphics.drawable.GradientDrawable rootBg = new android.graphics.drawable.GradientDrawable();
        rootBg.setColor(p.card);
        rootBg.setCornerRadius(24 * den);
        rootBg.setStroke((int) den, p.cardBorder);
        root.setBackground(rootBg);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("新增共享映射 / 联合存储池");
        tvTitle.setTextColor(p.textPrimary);
        tvTitle.setTextSize(17f);
        tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        android.widget.LinearLayout.LayoutParams tlp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp10;
        root.addView(tvTitle, tlp);

        EditText etAlias = makeThemedInput("共享目录名（如 影视库 / 联合盘）", "", p, den);
        EditText etPaths = makeThemedInput("本地路径，多目录合并用分号 ; 分隔", Environment.getExternalStorageDirectory().getAbsolutePath() + "/Download", p, den);
        EditText etProtos = makeThemedInput("适用协议：ALL 或 HTTP,FTP,SFTP,SMB", "ALL", p, den);
        EditText etIp = makeThemedInput("绑定本机 IP：ALL 或具体地址", "ALL", p, den);
        root.addView(etAlias);
        root.addView(etPaths);
        root.addView(etProtos);
        root.addView(etIp);

        android.widget.CheckBox cbRo = new android.widget.CheckBox(this);
        cbRo.setText("仅允许只读访问此映射");
        cbRo.setTextColor(p.textPrimary);
        cbRo.setTextSize(13f);
        android.widget.LinearLayout.LayoutParams cblp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        cblp.topMargin = (int) (4 * den);
        cblp.bottomMargin = dp10;
        root.addView(cbRo, cblp);

        AlertDialog dlg = new AlertDialog.Builder(this).setView(root).create();
        if (dlg.getWindow() != null) dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);

        android.widget.LinearLayout btnRow = new android.widget.LinearLayout(this);
        btnRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        TextView btnCancel = makeThemedCapsuleBtn("取消", p.pillBg, p.textPrimary, p.cardBorder, den);
        TextView btnSave = makeThemedCapsuleBtn("保存规则", p.accent, accTxt, p.accent, den);
        android.widget.LinearLayout.LayoutParams lp1 = new android.widget.LinearLayout.LayoutParams(0, (int) (42 * den), 1f);
        lp1.rightMargin = dp8;
        android.widget.LinearLayout.LayoutParams lp2 = new android.widget.LinearLayout.LayoutParams(0, (int) (42 * den), 1f);
        btnRow.addView(btnCancel, lp1);
        btnRow.addView(btnSave, lp2);
        root.addView(btnRow);

        btnCancel.setOnClickListener(v -> dlg.dismiss());
        btnSave.setOnClickListener(v -> {
            java.util.List<String> paths = com.liteferry.app.nas.NasMountManager.parsePathList(etPaths.getText().toString());
            if (paths.isEmpty()) {
                Toast.makeText(this, "请输入至少一个有效路径", Toast.LENGTH_SHORT).show();
                return;
            }
            com.liteferry.app.nas.NasMountManager.MountRule r =
                    com.liteferry.app.nas.NasMountManager.addMount(
                            this, etAlias.getText().toString(), paths,
                            etProtos.getText().toString(), etIp.getText().toString(), cbRo.isChecked());
            Toast.makeText(this, "已添加 /" + r.alias + (r.isMerged() ? "（联合存储池）" : ""), Toast.LENGTH_SHORT).show();
            dlg.dismiss();
            showMountManagerDialog();
        });
        dlg.show();
    }

    private EditText makeThemedInput(String hint, String defVal, ThemeManager.Palette p, float den) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(defVal);
        et.setTextColor(p.textPrimary);
        et.setHintTextColor(p.textSecondary);
        et.setTextSize(13.5f);
        et.setBackground(ThemeManager.makeSoftPillBg(this, p.pillBg, p.cardBorder, 14f));
        int px = (int) (12 * den), py = (int) (10 * den);
        et.setPadding(px, py, px, py);
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = (int) (8 * den);
        et.setLayoutParams(lp);
        return et;
    }

    private TextView makeThemedCapsuleBtn(String text, int fill, int textCol, int stroke, float den) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(textCol);
        tv.setTextSize(14f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        tv.setGravity(android.view.Gravity.CENTER);
        tv.setBackground(ThemeManager.makeSoftPillBg(this, fill, stroke, 999f));
        return tv;
    }

}
