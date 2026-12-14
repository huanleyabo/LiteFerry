package com.liteferry.app;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.view.Window;
import android.view.WindowManager;
import android.widget.HorizontalScrollView;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.CheckBox;
import android.widget.ScrollView;
import java.util.LinkedHashSet;
import java.util.Set;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import org.json.JSONArray;
import org.json.JSONObject;
import android.webkit.MimeTypeMap;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_PICK_FILES = 101;
    private static final int REQ_PICK_TEMPLATE_FILES = 103;
    private String pendingTemplateIdForPick = null;
    private String pendingTemplateRelPathForPick = "";
    private String currentTemplateBrowseRelPath = "";

    // File manager state (search, sort, multi-select, clipboard)
    private EditText etFileSearch;
    private TextView btnSortFiles;
    private TextView btnMultiSelect;
    private LinearLayout clipboardBar;
    private LinearLayout batchActionBar;
    private String fileSearchQuery = "";
    private int fileSortMode = 0; // 0=name asc, 1=time desc, 2=size desc
    private boolean isMultiSelectMode = false;
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private final List<File> clipboardFiles = new ArrayList<>();
    private boolean clipboardIsCut = false;
    private static final int REQ_NOTIF_PERM = 102;
    private static final int REQ_SAVE_FILE = 104;
    private static final int REQ_PICK_DOWNLOAD_DIR = 105;
    private static final int REQ_SHIZUKU_PERM = 106;
    private TextView tvKeepAliveStatus;
    private File pendingSaveFile = null;

    private ConfigStore configStore;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private boolean isFileListExpanded = true;
    private String currentBrowseRelPath = "";
    private Button btnFileTemplates;
    private HorizontalScrollView tplQuickScroll;
    private LinearLayout tplQuickStrip;
    private String selectedIp = null;
    private String lastQrContent = "";

    private TextView tvStatus;
    private LiquidGlassHost mainGlassHost;
    private LiquidGlassView mainTopGlassBar, mainGlassNavBar, fabMainToggleGlass;
    private View glassBtnToggleServer, glassBtnCopyUrl, glassBtnOpenBrowser, glassBtnPickFiles, glassBtnNewFolder, glassBtnFileTemplates, glassBtnAddNote;
    private int currentMainTab = 0;
    private TextView tvFabMainToggle;
    private TextView tvOnlineCount;
    private LinearLayout ipListContainer;
    private TextView tvFileSummary;
    private TextView tvExpandToggle;
    private LinearLayout qrContainer;
    private ImageView ivQrCode;
    private PredictiveBackHelper backHelper;
    private TextView tvQrUrlLabel;
    private LinearLayout fileListContainer;
    private Button btnToggleServer;
    private Button btnBatteryOpt;
    private TextView tvNoteSummary;
    private TextView tvNoteExpandToggle;
    private LinearLayout noteListContainer;
    private boolean isNoteListExpanded = true;
    private long lastSyncedNotesVersion = -1L;
    private EditText etSiteTitle;
    private EditText etAnnouncement;
    private TextView tvDownloadDirLabel;
    private EditText etPort;
    private GlassSwitch swAllowUpload;
    private GlassSwitch swAllowDelete;
    private GlassSwitch swAllowWebSettings;

    private final Runnable onlineRefreshTask = new Runnable() {
        @Override
        public void run() {
            updateOnlineBadge();
            syncNoteFromStore(false);
            uiHandler.postDelayed(this, 2000);
        }
    };

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (isFinishing() || isDestroyed()) return;
            try {
                if (etSiteTitle != null && !etSiteTitle.hasFocus()
                        && etAnnouncement != null && !etAnnouncement.hasFocus()
                        && etPort != null && !etPort.hasFocus()) {
                    loadConfigInputs();
                }
                syncNoteFromStore(false);
                updateBatteryOptBanner();
                refreshUi();
            } catch (Throwable ignored) {}
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        configStore = new ConfigStore(this);

        tvStatus = findViewById(R.id.tvStatus);
        tvOnlineCount = findViewById(R.id.tvOnlineCount);
        ipListContainer = findViewById(R.id.ipListContainer);
        tvFileSummary = findViewById(R.id.tvFileSummary);
        tvExpandToggle = findViewById(R.id.tvExpandToggle);
        qrContainer = findViewById(R.id.qrContainer);
        ivQrCode = findViewById(R.id.ivQrCode);
        tvQrUrlLabel = findViewById(R.id.tvQrUrlLabel);
        fileListContainer = findViewById(R.id.fileListContainer);
        btnToggleServer = findViewById(R.id.btnToggleServer);
        btnBatteryOpt = null;
        if (btnBatteryOpt != null) {
            btnBatteryOpt.setOnClickListener(v -> requestIgnoreBatteryOpt());
            updateBatteryOptBanner();
        }
        btnFileTemplates = findViewById(R.id.btnFileTemplates);
        tplQuickScroll = findViewById(R.id.tplQuickScroll);
        tplQuickStrip = findViewById(R.id.tplQuickStrip);
        btnFileTemplates.setOnClickListener(v -> showFileTemplateManagerDialog());
        initBottomTabs();
        View btnBackHome = findViewById(R.id.btnTransferBackHome);
        if (btnBackHome != null) {
            btnBackHome.setOnClickListener(v -> PredictiveBackHelper.finishWithPop(this));
        }
        backHelper = new PredictiveBackHelper(this, () -> !isMultiSelectMode && (currentBrowseRelPath == null || currentBrowseRelPath.isEmpty()));
        if (ivQrCode != null) {
            ivQrCode.setOnClickListener(v -> {
                if (lastQrContent != null && !lastQrContent.isEmpty()) {
                    QrShareCardExporter.showQrShareDialog(
                            this, "极速快传 · 扫码直连", "局域网免装软件高速传输",
                            lastQrContent, "同一 Wi-Fi 或手机热点下扫码即可满速下载", 0xFF2563EB);
                }
            });
        }
        if (tvOnlineCount != null) {
            tvOnlineCount.setOnClickListener(v -> {
                updateOnlineBadge();
                toast(LanShareService.isRunning
                        ? ("局域网服务运行中 · 当前 " + LanShareService.getOnlineUserCount() + " 人在线")
                        : "局域网服务未启动，点击右下角 ▶ 即可一键启动");
            });
        }
        initKeepAliveUi();
        View btnCleanCache = findViewById(R.id.btnCleanCache);
        if (btnCleanCache != null) {
            btnCleanCache.setOnClickListener(v -> ioExecutor.execute(() -> {
                long[] r = configStore.cleanOrphanCache(0L);
                uiHandler.post(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        toast(r[0] > 0 ? ("已清理 " + r[0] + " 个临时缓存文件，释放 " + formatSize(r[1])) : "当前没有可清理的临时缓存");
                    }
                });
            }));
        }
        ioExecutor.execute(() -> {
            try { configStore.cleanOrphanCache(30 * 60 * 1000L); } catch (Throwable ignored) {}
        });

        tvNoteSummary = findViewById(R.id.tvNoteSummary);
        tvNoteExpandToggle = findViewById(R.id.tvNoteExpandToggle);
        noteListContainer = findViewById(R.id.noteListContainer);
        etSiteTitle = findViewById(R.id.etSiteTitle);
        etAnnouncement = findViewById(R.id.etAnnouncement);
        tvDownloadDirLabel = findViewById(R.id.tvDownloadDirLabel);
        etPort = findViewById(R.id.etPort);

        findViewById(R.id.noteHeader).setOnClickListener(v -> {
            isNoteListExpanded = !isNoteListExpanded;
            noteListContainer.setVisibility(isNoteListExpanded ? View.VISIBLE : View.GONE);
            tvNoteExpandToggle.setText(isNoteListExpanded ? "收起 ▲" : "展开 ▼");
        });
        findViewById(R.id.btnAddNote).setOnClickListener(v -> showNoteEditorDialog(null, "", ""));
        findViewById(R.id.btnRefreshNotes).setOnClickListener(v -> {
            syncNoteFromStore(true);
            toast("已刷新便签");
        });
        swAllowUpload = findViewById(R.id.swAllowUpload);
        swAllowDelete = findViewById(R.id.swAllowDelete);
        swAllowWebSettings = findViewById(R.id.swAllowWebSettings);

        btnToggleServer.setOnClickListener(v -> toggleLanShareService());

        findViewById(R.id.btnRefreshIp).setOnClickListener(v -> {
            selectedIp = null;
            lastQrContent = "";
            refreshUi();
            toast("已重新检测 Wi-Fi / 热点 IP");
        });

        findViewById(R.id.btnCopyUrl).setOnClickListener(v -> {
            String url = getSelectedLanUrl(false);
            if (url == null) {
                toast("请先启动局域网网页服务");
            } else {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("LAN URL", url));
                    toast("已复制：" + url);
                }
            }
        });

        findViewById(R.id.btnOpenBrowser).setOnClickListener(v -> {
            if (!LanShareService.isRunning) {
                toast("请先启动局域网网页服务");
                return;
            }
            String localUrl = "http://127.0.0.1:" + LanShareService.runningPort
                    + "/?login=" + LanShareService.qrLoginToken;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(localUrl)));
            } catch (Exception e) {
                toast("无法打开浏览器：" + e.getMessage());
            }
        });

        findViewById(R.id.btnPickFiles).setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(intent, REQ_PICK_FILES);
        });

        findViewById(R.id.btnNewFolder).setOnClickListener(v -> showCreateFolderDialog(getCurrentBrowseDir(), this::renderInAppFileList));
        etFileSearch = findViewById(R.id.etFileSearch);
        btnSortFiles = findViewById(R.id.btnSortFiles);
        btnMultiSelect = findViewById(R.id.btnMultiSelect);
        clipboardBar = findViewById(R.id.clipboardBar);
        batchActionBar = findViewById(R.id.batchActionBar);

        findViewById(R.id.btnToggleSearch).setOnClickListener(v -> {
            if (etFileSearch.getVisibility() == View.VISIBLE) {
                etFileSearch.setText("");
                fileSearchQuery = "";
                etFileSearch.setVisibility(View.GONE);
            } else {
                isFileListExpanded = true;
                etFileSearch.setVisibility(View.VISIBLE);
                etFileSearch.requestFocus();
            }
            renderInAppFileList();
        if (mainGlassHost != null) mainGlassHost.requestCapture();
        });
        etFileSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                fileSearchQuery = s != null ? s.toString().trim().toLowerCase(Locale.getDefault()) : "";
                renderInAppFileList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        btnSortFiles.setOnClickListener(v -> {
            fileSortMode = (fileSortMode + 1) % 3;
            btnSortFiles.setText(fileSortMode == 0 ? "名称↑" : (fileSortMode == 1 ? "时间↓" : "大小↓"));
            renderInAppFileList();
        });
        btnMultiSelect.setOnClickListener(v -> {
            isMultiSelectMode = !isMultiSelectMode;
            selectedPaths.clear();
            btnMultiSelect.setText(isMultiSelectMode ? "取消多选" : "多选");
            btnMultiSelect.setTextColor(Color.parseColor(isMultiSelectMode ? "#2563EB" : "#52525B"));
            isFileListExpanded = true;
            renderInAppFileList();
        });
        findViewById(R.id.btnRefresh).setOnClickListener(v -> {
            refreshUi();
            toast("已刷新状态与文件列表");
        });

        findViewById(R.id.fileListHeader).setOnClickListener(v -> {
            isFileListExpanded = !isFileListExpanded;
            updateFileListVisibility();
        });

        findViewById(R.id.btnApplyPort).setOnClickListener(v -> applyPortOnly());
        findViewById(R.id.btnSaveConfig).setOnClickListener(v -> saveQuickConfig());
        findViewById(R.id.btnChooseDownloadDir).setOnClickListener(v -> openDownloadDirPicker());
        findViewById(R.id.btnResetDownloadDir).setOnClickListener(v -> {
            configStore.resetDownloadDir();
            tvDownloadDirLabel.setText(configStore.getDownloadDirLabel());
            toast("已恢复默认下载目录：Download/");
        });

        try { loadConfigInputs(); } catch (Throwable t) { toast("配置加载异常：" + t.getMessage()); }
        try { applySyncedTheme(); } catch (Throwable ignored) {}
        try { refreshUi(); } catch (Throwable ignored) {}
        try { ThemeManager.attachTactileFeedbackTree(findViewById(android.R.id.content)); } catch (Throwable ignored) {}
    }

    private void toggleLanShareService() {
        boolean starting = !LanShareService.isRunning;
        ThemeManager.playServiceToggleFeedback(starting, glassBtnToggleServer, fabMainToggleGlass, tvOnlineCount);
        if (btnToggleServer != null) {
            btnToggleServer.setText(starting ? "正在启动服务..." : "正在停止服务...");
        }
        if (!starting) {
            toast("正在停止「极速快传」服务...");
            KeepAliveHelper.stopRootWatchdogAsync(this);
            Intent stopIntent = new Intent(this, LanShareService.class);
            stopIntent.setAction(LanShareService.ACTION_STOP);
            try { startService(stopIntent); } catch (Throwable ignored) {
                stopService(new Intent(this, LanShareService.class));
            }
        } else {
            toast("正在启动「极速快传」服务...");
            ensureNotificationPermissionAndStart();
        }
    }

    private void applySyncedTheme() {
        ThemeManager.applyThemeToHierarchy(this, findViewById(R.id.mainRoot), findViewById(R.id.mainBackdropLayer));
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        TextView tTitle = findViewById(R.id.tvMainTopTitle);
        if (tTitle != null) tTitle.setTextColor(p.textPrimary);
        TextView tBack = findViewById(R.id.btnTransferBackHome);
        if (tBack != null) tBack.setTextColor(p.textPrimary);
        updateMainTabColors(currentMainTab);
        int accentTxt = (p.accent == 0xFFE4E4E7) ? 0xFF111113 : Color.WHITE;
        if (glassBtnPickFiles != null) {
            glassBtnPickFiles.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
            View b = findViewById(R.id.btnPickFiles);
            if (b instanceof TextView) ((TextView) b).setTextColor(accentTxt);
        }
        if (glassBtnAddNote != null) {
            glassBtnAddNote.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
            View b = findViewById(R.id.btnAddNote);
            if (b instanceof TextView) ((TextView) b).setTextColor(accentTxt);
        }
        int[] primaryDirectIds = {R.id.btnSaveConfig, R.id.btnApplyPort};
        for (int pid : primaryDirectIds) {
            View pb = findViewById(pid);
            if (pb != null) {
                pb.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
                if (pb instanceof TextView) ((TextView) pb).setTextColor(accentTxt);
            }
        }
        View[] neutralBtns = {glassBtnCopyUrl, glassBtnOpenBrowser, glassBtnNewFolder, glassBtnFileTemplates};
        for (View gv : neutralBtns) {
            if (gv != null) gv.setBackground(ThemeManager.makeSecondaryPillBg(this, p, 999f));
        }
        int[] compactPillIds = {
                R.id.btnToggleSearch, R.id.btnSortFiles, R.id.btnMultiSelect, R.id.btnRefresh,
                R.id.tvExpandToggle, R.id.tvNoteExpandToggle
        };
        for (int cid : compactPillIds) {
            View cb = findViewById(cid);
            if (cb != null) {
                cb.setBackground(ThemeManager.makeSecondaryPillBg(this, p, 999f));
                if (cb instanceof TextView) ((TextView) cb).setTextColor(p.textSecondary);
            }
        }
        int[] neutralDirectIds = {
                R.id.btnRefreshIp, R.id.btnRefreshNotes, R.id.btnChooseDownloadDir, R.id.btnResetDownloadDir,
                R.id.btnCleanCache
        };
        for (int nid : neutralDirectIds) {
            View nb = findViewById(nid);
            if (nb != null) {
                nb.setBackground(ThemeManager.makeSecondaryPillBg(this, p, 999f));
                if (nb instanceof TextView) ((TextView) nb).setTextColor(p.textPrimary);
            }
        }
        int[] neutralTextIds = {R.id.btnCopyUrl, R.id.btnOpenBrowser, R.id.btnNewFolder, R.id.btnFileTemplates};
        for (int tid : neutralTextIds) {
            View tb = findViewById(tid);
            if (tb instanceof TextView) ((TextView) tb).setTextColor(p.textPrimary);
        }
        if (swAllowUpload != null) swAllowUpload.setThemeColors(p.accent, p.isDark);
        if (swAllowDelete != null) swAllowDelete.setThemeColors(p.accent, p.isDark);
        if (swAllowWebSettings != null) swAllowWebSettings.setThemeColors(p.accent, p.isDark);
        if (mainGlassHost != null) {
            mainGlassHost.applyThemeToControls();
        }
        if (fabMainToggleGlass != null) {
            fabMainToggleGlass.setCustomTint(0);
        }
    }

    private void updateMainTabColors(int idx) {
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        int activeColor = p.accent;
        int idleColor = p.textSecondary;
        TextView tTransfer = findViewById(R.id.navTabTransfer);
        TextView tNotes = findViewById(R.id.navTabNotes);
        TextView tSettings = findViewById(R.id.navTabSettings);
        if (tTransfer != null) {
            tTransfer.setTextColor(idx == 0 ? activeColor : idleColor);
            tTransfer.setTypeface(null, idx == 0 ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (tNotes != null) {
            tNotes.setTextColor(idx == 1 ? activeColor : idleColor);
            tNotes.setTypeface(null, idx == 1 ? Typeface.BOLD : Typeface.NORMAL);
        }
        if (tSettings != null) {
            tSettings.setTextColor(idx == 2 ? activeColor : idleColor);
            tSettings.setTypeface(null, idx == 2 ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySyncedTheme();
        if (mainGlassHost != null) mainGlassHost.onResume();
        if (!LanShareService.isRunning && KeepAliveHelper.isRootApplied(this) && KeepAliveHelper.isWantRunningFlagSet(this)) {
            try {
                Intent svc = new Intent(this, LanShareService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
                else startService(svc);
            } catch (Throwable ignored) {}
        }
        IntentFilter filter = new IntentFilter(LanShareService.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, filter);
        }
        loadConfigInputs();
        renderTemplateList();
        syncNoteFromStore(true);
        updateBatteryOptBanner();
        refreshUi();
        uiHandler.removeCallbacks(onlineRefreshTask);
        uiHandler.postDelayed(onlineRefreshTask, 2000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mainGlassHost != null) mainGlassHost.onPause();
        uiHandler.removeCallbacks(onlineRefreshTask);
        try { unregisterReceiver(stateReceiver); } catch (IllegalArgumentException ignored) {}
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        ioExecutor.shutdownNow();
        if (backHelper != null) backHelper.cleanup();
        super.onDestroy();
        if (mainGlassHost != null) mainGlassHost.release();
    }


    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF_PERM) startShareService(false);
        else if (requestCode == REQ_SHIZUKU_PERM) runShizukuKeepAlive();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILES && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) importFilesToSharedDir(uris);
        } else if (requestCode == REQ_PICK_TEMPLATE_FILES && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            String tplId = pendingTemplateIdForPick;
            pendingTemplateIdForPick = null;
            if (!uris.isEmpty() && tplId != null) importFilesToTemplate(tplId, uris);
        } else if (requestCode == REQ_SAVE_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            File target = pendingSaveFile;
            pendingSaveFile = null;
            if (target != null && target.exists()) {
                exportFileToUri(target, data.getData());
            }
        } else if (requestCode == REQ_PICK_DOWNLOAD_DIR && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri treeUri = data.getData();
            try {
                int takeFlags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                if (takeFlags == 0) takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                getContentResolver().takePersistableUriPermission(treeUri, takeFlags);
                String docId = DocumentsContract.getTreeDocumentId(treeUri);
                String label = docId;
                if (label != null && label.startsWith("primary:")) {
                    label = "内部存储/" + label.substring("primary:".length());
                }
                if (label == null || label.trim().isEmpty()) label = "自定义目录";
                configStore.setCustomDownloadDir(treeUri.toString(), label);
                tvDownloadDirLabel.setText(configStore.getDownloadDirLabel());
                toast("已设置下载目录：" + label);
            } catch (Exception e) {
                toast("设置目录失败：" + e.getMessage());
            }
        }
    }

    private void ensureNotificationPermissionAndStart() {
        // 直接启动快传服务，不再因通知权限被系统静默拒绝而卡死启动流程
        startShareService(false);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM); } catch (Throwable ignored) {}
        }
    }

    private void startShareService(boolean isRestart) {
        try {
            Intent intent = new Intent(this, LanShareService.class);
            intent.setAction(isRestart ? LanShareService.ACTION_RESTART : LanShareService.ACTION_START);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Throwable t) {
            try {
                Intent fallback = new Intent(this, LanShareService.class);
                fallback.setAction(isRestart ? LanShareService.ACTION_RESTART : LanShareService.ACTION_START);
                startService(fallback);
            } catch (Throwable t2) {
                toast("服务启动被系统暂时拦截，请稍后再点一次启动");
            }
        }
    }

    private String getSelectedLanUrl(boolean withLoginToken) {
        if (!LanShareService.isRunning) return null;
        List<NetworkUtils.LanEndpoint> eps = NetworkUtils.getLanEndpoints(this);
        String ip = selectedIp;
        boolean found = false;
        if (ip != null) {
            for (NetworkUtils.LanEndpoint ep : eps) {
                if (ep.ip.equals(ip)) { found = true; break; }
            }
        }
        if (!found) {
            ip = eps.get(0).ip;
            selectedIp = ip;
        }
        String base = "http://" + ip + ":" + LanShareService.runningPort;
        if (withLoginToken && LanShareService.qrLoginToken != null && !LanShareService.qrLoginToken.isEmpty()) {
            return base + "/?login=" + LanShareService.qrLoginToken;
        }
        return base;
    }

    private void openDownloadDirPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(intent, REQ_PICK_DOWNLOAD_DIR);
        } catch (Exception e) {
            toast("当前系统不支持目录选择器：" + e.getMessage());
        }
    }

    private void loadConfigInputs() {
        ConfigStore.ShareConfig cfg = configStore.getConfig();
        etSiteTitle.setText(cfg.siteTitle);
        etAnnouncement.setText(cfg.announcement);
        etPort.setText(String.valueOf(cfg.port));
        tvDownloadDirLabel.setText(configStore.getDownloadDirLabel());
        swAllowUpload.setChecked(cfg.allowGuestUpload);
        swAllowDelete.setChecked(cfg.allowGuestDelete);
        swAllowWebSettings.setChecked(cfg.allowWebSettings);
    }

    private void applyPortOnly() {
        ConfigStore.ShareConfig cur = configStore.getConfig();
        int port;
        try {
            port = Integer.parseInt(etPort.getText().toString().trim());
            if (port < 1024 || port > 65535) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            toast("端口号必须在 1024 - 65535 之间");
            return;
        }
        configStore.saveConfig(new ConfigStore.ShareConfig(
                cur.siteTitle, cur.announcement, port,
                cur.allowGuestUpload, cur.allowGuestDelete, cur.allowWebSettings
        ));
        if (LanShareService.isRunning) {
            startShareService(true);
            toast("端口已修改为 " + port + "，正在切换并更新二维码...");
        } else {
            toast("端口已保存为 " + port + "，启动服务时生效");
        }
        refreshUi();
    }

    private void saveQuickConfig() {
        ConfigStore.ShareConfig cur = configStore.getConfig();
        String title = etSiteTitle.getText().toString().trim();
        if (title.isEmpty()) title = cur.siteTitle;
        String ann = etAnnouncement.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(etPort.getText().toString().trim());
            if (port < 1024 || port > 65535) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            toast("端口号必须在 1024 - 65535 之间");
            return;
        }
        boolean portChanged = (port != cur.port);
        configStore.saveConfig(new ConfigStore.ShareConfig(
                title, ann, port,
                swAllowUpload.isChecked(), swAllowDelete.isChecked(), swAllowWebSettings.isChecked()
        ));
        if (portChanged && LanShareService.isRunning) {
            startShareService(true);
            toast("配置已保存，已切换至新端口 " + port);
        } else {
            toast("配置已保存并立即生效");
        }
        refreshUi();
    }

    private void importFilesToSharedDir(List<Uri> uris) {
        toast("正在映射 " + uris.size() + " 个文件到网页...");
        ioExecutor.execute(() -> {
            File sharedDir = getCurrentBrowseDir();
            int success = 0;
            for (Uri uri : uris) {
                try {
                    String rawName = queryDisplayName(uri);
                    if (rawName == null || rawName.trim().isEmpty()) rawName = "file_" + System.currentTimeMillis();
                    String safeName = rawName.replaceAll("[\\\\/:*?\"<>|]", "_");
                    File dest = uniqueFile(sharedDir, safeName);
                    try (InputStream is = getContentResolver().openInputStream(uri);
                         FileOutputStream fos = new FileOutputStream(dest)) {
                        if (is != null) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
                            success++;
                        }
                    }
                } catch (Exception ignored) {}
            }
            int finalSuccess = success;
            runOnUiThread(() -> {
                toast("已映射 " + finalSuccess + " 个文件到局域网网页");
                isFileListExpanded = true;
                refreshUi();
            });
        });
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return cursor.getString(idx);
            }
        } catch (Exception ignored) {}
        String seg = uri.getLastPathSegment();
        return seg != null && seg.contains("/") ? seg.substring(seg.lastIndexOf('/') + 1) : seg;
    }

    private File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        int i = 1;
        while (true) {
            f = new File(dir, stem + " (" + i + ")" + ext);
            if (!f.exists()) return f;
            i++;
        }
    }

    private void updateFileListVisibility() {
        fileListContainer.setVisibility(isFileListExpanded ? View.VISIBLE : View.GONE);
        tvExpandToggle.setText(isFileListExpanded ? "收起 ▲" : "展开 ▼");
    }

    private void renderIpEndpoints() {
        ipListContainer.removeAllViews();
        if (!LanShareService.isRunning) {
            TextView tv = new TextView(this);
            tv.setText("点击上方「启动局域网服务」按钮获取访问地址");
            tv.setTextColor(Color.parseColor("#52525B"));
            tv.setTextSize(14f);
            tv.setBackgroundResource(R.drawable.url_bg);
            tv.setPadding(dp(12), dp(10), dp(12), dp(10));
            ipListContainer.addView(tv);
            return;
        }

        List<NetworkUtils.LanEndpoint> eps = NetworkUtils.getLanEndpoints(this);
        getSelectedLanUrl(false); // ensures selectedIp is valid
        ThemeManager.Palette epPal = ThemeManager.getPalette(this);
        for (NetworkUtils.LanEndpoint ep : eps) {
            final String fullUrl = "http://" + ep.ip + ":" + LanShareService.runningPort;
            boolean isSel = ep.ip.equals(selectedIp);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(ThemeManager.makeSoftPillBg(this, isSel ? epPal.pillBg : epPal.card, isSel ? epPal.accent : epPal.cardBorder, 14f));
            row.setPadding(dp(12), dp(9), dp(10), dp(9));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(6);
            row.setLayoutParams(rlp);

            TextView tv = new TextView(this);
            tv.setText("[" + ep.label + "] " + fullUrl + (isSel ? "  ✓" : ""));
            tv.setTextColor(isSel ? epPal.textPrimary : epPal.textSecondary);
            tv.setTextSize(13f);
            if (isSel) tv.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            tlp.rightMargin = dp(8);
            tv.setLayoutParams(tlp);
            tv.setOnClickListener(v -> {
                selectedIp = ep.ip;
                lastQrContent = "";
                refreshUi();
            });
            row.addView(tv);

            TextView btnQr = new TextView(this);
            btnQr.setText("二维码");
            btnQr.setTextColor(epPal.textPrimary);
            btnQr.setTextSize(11.5f);
            btnQr.setTypeface(null, Typeface.BOLD);
            btnQr.setBackground(ThemeManager.makeSoftPillBg(this, epPal.card, epPal.cardBorder, 999f));
            btnQr.setPadding(dp(11), dp(5), dp(11), dp(5));
            btnQr.setOnClickListener(v -> QrShareCardExporter.showQrShareDialog(
                    this, "极速快传 · " + ep.label, "局域网免装软件高速传输",
                    fullUrl, "同一 Wi-Fi 或手机热点下扫码即可满速下载", epPal.accent));
            row.addView(btnQr);

            ipListContainer.addView(row);
        }
    }

    // ========== Modern Rounded Dialog System (Custom Rounded Card) ==========
    private Dialog createModernDialogBase(String title, String subtitle, View bodyView,
                                          LinearLayout actionRow) {
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.dialog_bg);
        card.setPadding(dp(22), dp(20), dp(22), dp(18));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextColor(Color.parseColor("#111113"));
        tvTitle.setTextSize(17.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        card.addView(tvTitle);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView tvSub = new TextView(this);
            tvSub.setText(subtitle);
            tvSub.setTextColor(Color.parseColor("#71717A"));
            tvSub.setTextSize(13.5f);
            tvSub.setLineSpacing(dp(2), 1f);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(6);
            tvSub.setLayoutParams(slp);
            card.addView(tvSub);
        }

        if (bodyView != null) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(14);
            bodyView.setLayoutParams(blp);
            card.addView(bodyView);
        }

        if (actionRow != null) {
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            alp.topMargin = dp(18);
            actionRow.setLayoutParams(alp);
            card.addView(actionRow);
        }

        dialog.setContentView(card);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams wlp = win.getAttributes();
            int screenW = getResources().getDisplayMetrics().widthPixels;
            wlp.width = Math.min((int) (screenW * 0.90f), dp(420));
            wlp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            wlp.dimAmount = 0.42f;
            win.setAttributes(wlp);
        }
        return dialog;
    }

    private Button makeDialogButton(String text, int bgRes, int textColor, boolean bold, float weight) {
        Button b = makeFlatButton();
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14f);
        if (bold) b.setTypeface(null, Typeface.BOLD);
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        if (bgRes == R.drawable.btn_primary) {
            b.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
            b.setTextColor(p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
        } else if (bgRes == R.drawable.btn_danger_solid) {
            b.setBackground(ThemeManager.makePrimaryPillBg(this, 0xFFEF4444, 999f));
            b.setTextColor(Color.WHITE);
        } else {
            b.setBackground(ThemeManager.makeSecondaryPillBg(this, p, 999f));
            b.setTextColor(textColor == Color.parseColor("#2563EB") ? p.accent : p.textPrimary);
        }
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                weight > 0 ? 0 : LinearLayout.LayoutParams.MATCH_PARENT, dp(42), weight);
        b.setLayoutParams(lp);
        ThemeManager.attachTactileFeedbackTree(b);
        return b;
    }

    private EditText makeDialogInput(String hint, String initText, boolean multiLine) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(initText != null ? initText : "");
        et.setTextColor(Color.parseColor("#111113"));
        et.setHintTextColor(Color.parseColor("#A1A1AA"));
        et.setTextSize(14f);
        et.setBackgroundResource(R.drawable.input_bg);
        et.setPadding(dp(13), dp(11), dp(13), dp(11));
        if (multiLine) {
            et.setMinLines(4);
            et.setMaxLines(9);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setSingleLine(true);
        }
        return et;
    }

    private void showModernConfirmDialog(String title, String message, String confirmText,
                                         boolean danger, Runnable onConfirm) {
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        Button btnCancel = makeDialogButton("取消", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 1f);
        ((LinearLayout.LayoutParams) btnCancel.getLayoutParams()).rightMargin = dp(8);
        Button btnOk = makeDialogButton(
                confirmText,
                danger ? R.drawable.btn_danger_solid : R.drawable.btn_primary,
                Color.WHITE, true, 1f);

        actions.addView(btnCancel);
        actions.addView(btnOk);

        Dialog dlg = createModernDialogBase(title, message, null, actions);
        btnCancel.setOnClickListener(v -> dlg.dismiss());
        btnOk.setOnClickListener(v -> {
            dlg.dismiss();
            if (onConfirm != null) onConfirm.run();
        });
        dlg.show();
    }

    // ========== File Bundle Templates (Compact & 1-Click Deploy) ==========
    private void renderTemplateList() {
        if (btnFileTemplates == null || tplQuickScroll == null || tplQuickStrip == null) return;
        JSONArray items = configStore.getFileTemplates();
        int count = items.length();
        btnFileTemplates.setText(count > 0 ? ("文件模版(" + count + ")") : "文件模版");

        tplQuickStrip.removeAllViews();
        if (count == 0) {
            tplQuickScroll.setVisibility(View.GONE);
            return;
        }
        tplQuickScroll.setVisibility(View.VISIBLE);

        for (int i = 0; i < count; i++) {
            JSONObject tpl = items.optJSONObject(i);
            if (tpl == null) continue;
            final String id = tpl.optString("id", "");
            final String name = tpl.optString("name", "未命名模版");
            final long fc = tpl.optLong("file_count", 0);

            LinearLayout pill = new LinearLayout(this);
            pill.setOrientation(LinearLayout.HORIZONTAL);
            pill.setGravity(Gravity.CENTER_VERTICAL);
            pill.setBackgroundResource(R.drawable.tpl_pill_bg);
            pill.setPadding(dp(12), dp(7), dp(12), dp(7));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i > 0) plp.leftMargin = dp(8);
            pill.setLayoutParams(plp);

            TextView tv = new TextView(this);
            tv.setText(name + " · " + fc + "项");
            tv.setTextColor(Color.parseColor("#111113"));
            tv.setTextSize(12.5f);
            tv.setTypeface(null, Typeface.BOLD);
            pill.addView(tv);

            TextView badge = new TextView(this);
            badge.setText("  部署 ▸");
            badge.setTextColor(Color.parseColor("#2563EB"));
            badge.setTextSize(12f);
            badge.setTypeface(null, Typeface.BOLD);
            pill.addView(badge);

            pill.setOnClickListener(v -> confirmAndDeployFileTemplate(id, name, fc));
            tplQuickStrip.addView(pill);
        }
    }

    private void pickFilesForTemplate(String tplId, String relPath) {
        pendingTemplateIdForPick = tplId;
        pendingTemplateRelPathForPick = relPath != null ? relPath : "";
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, REQ_PICK_TEMPLATE_FILES);
    }

    private File getTemplateBrowseDir(String tplId, String relPath) {
        File root = configStore.getTemplateDir(tplId);
        if (relPath == null || relPath.isEmpty()) return root;
        File sub = new File(root, relPath);
        if (!sub.exists() || !sub.isDirectory()) return root;
        return sub;
    }

    private void importFilesToTemplate(String tplId, List<Uri> uris) {
        final String targetRel = pendingTemplateRelPathForPick != null ? pendingTemplateRelPathForPick : "";
        toast("正在添加 " + uris.size() + " 个文件到模版...");
        ioExecutor.execute(() -> {
            File tplDir = getTemplateBrowseDir(tplId, targetRel);
            int success = 0;
            for (Uri uri : uris) {
                try {
                    String rawName = queryDisplayName(uri);
                    if (rawName == null || rawName.trim().isEmpty()) rawName = "file_" + System.currentTimeMillis();
                    String safeName = rawName.replaceAll("[\\\\/:*?\"<>|]", "_");
                    File dest = uniqueFile(tplDir, safeName);
                    try (InputStream is = getContentResolver().openInputStream(uri);
                         FileOutputStream fos = new FileOutputStream(dest)) {
                        if (is != null) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
                            success++;
                        }
                    }
                } catch (Exception ignored) {}
            }
            int finalSuccess = success;
            runOnUiThread(() -> {
                toast("已添加 " + finalSuccess + " 个文件到模版");
                renderTemplateList();
                showTemplateFilesEditorDialog(tplId);
            });
        });
    }

    private void showFileTemplateManagerDialog() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        // Top 2 compact actions: + 新建模版 / 存当前文件为模版
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        Button btnNew = makeDialogButton("+ 新建文件模版", R.drawable.btn_primary, Color.WHITE, true, 1f);
        ((LinearLayout.LayoutParams) btnNew.getLayoutParams()).rightMargin = dp(8);
        Button btnSaveCur = makeDialogButton("存当前文件为模版", R.drawable.btn_outline, Color.parseColor("#111113"), false, 1f);
        topBar.addView(btnNew);
        topBar.addView(btnSaveCur);
        body.addView(topBar);

        ScrollView listScroll = new ScrollView(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(12);
        listScroll.setLayoutParams(slp);

        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listBox);
        body.addView(listScroll);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnClose = makeDialogButton("关闭", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 1f);
        actions.addView(btnClose);

        Dialog dlg = createModernDialogBase(
                "文件模版",
                "将常用文件/目录打包为模版，随时一键部署到共享列表",
                body,
                actions);

        btnClose.setOnClickListener(v -> dlg.dismiss());
        btnNew.setOnClickListener(v -> {
            dlg.dismiss();
            showCreateFileTemplateDialog(false);
        });
        btnSaveCur.setOnClickListener(v -> {
            dlg.dismiss();
            showCreateFileTemplateDialog(true);
        });

        JSONArray items = configStore.getFileTemplates();
        if (items.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText("暂无文件模版\n可新建模版挑选文件，或直接把当前共享文件存为模版");
            empty.setTextColor(Color.parseColor("#8A8A93"));
            empty.setTextSize(13f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(8), dp(22), dp(8), dp(18));
            listBox.addView(empty);
        } else {
            for (int i = 0; i < items.length(); i++) {
                JSONObject tpl = items.optJSONObject(i);
                if (tpl == null) continue;
                final String id = tpl.optString("id", "");
                final String name = tpl.optString("name", "未命名模版");
                final long fc = tpl.optLong("file_count", 0);
                final long sz = tpl.optLong("total_size", 0);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundResource(R.drawable.file_row_bg);
                row.setPadding(dp(12), dp(10), dp(10), dp(10));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = dp(8);
                row.setLayoutParams(rlp);

                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                col.setOnClickListener(v -> {
                    dlg.dismiss();
                    currentTemplateBrowseRelPath = "";
                    showTemplateFilesEditorDialog(id);
                });

                TextView tvName = new TextView(this);
                tvName.setText(name);
                tvName.setTextColor(Color.parseColor("#111113"));
                tvName.setTextSize(14f);
                tvName.setTypeface(null, Typeface.BOLD);

                TextView tvMeta = new TextView(this);
                tvMeta.setText(fc + " 个文件 · " + formatSize(sz));
                tvMeta.setTextColor(Color.parseColor("#71717A"));
                tvMeta.setTextSize(12f);
                col.addView(tvName);
                col.addView(tvMeta);
                row.addView(col);

                Button btnDeploy = makeFlatButton();
                btnDeploy.setText("部署");
                btnDeploy.setAllCaps(false);
                btnDeploy.setTextSize(12f);
                btnDeploy.setTextColor(Color.WHITE);
                btnDeploy.setTypeface(null, Typeface.BOLD);
                btnDeploy.setBackgroundResource(R.drawable.btn_primary);
                btnDeploy.setPadding(dp(11), dp(4), dp(11), dp(4));
                btnDeploy.setMinHeight(0); btnDeploy.setMinimumHeight(0);
                btnDeploy.setMinWidth(0); btnDeploy.setMinimumWidth(0);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
                dlp.leftMargin = dp(6);
                btnDeploy.setLayoutParams(dlp);
                btnDeploy.setOnClickListener(v -> {
                    dlg.dismiss();
                    confirmAndDeployFileTemplate(id, name, fc);
                });
                row.addView(btnDeploy);

                Button btnEdit = makeFlatButton();
                btnEdit.setText("管理");
                btnEdit.setAllCaps(false);
                btnEdit.setTextSize(12f);
                btnEdit.setTextColor(Color.parseColor("#111113"));
                btnEdit.setBackgroundResource(R.drawable.btn_soft);
                btnEdit.setPadding(dp(9), dp(4), dp(9), dp(4));
                btnEdit.setMinHeight(0); btnEdit.setMinimumHeight(0);
                btnEdit.setMinWidth(0); btnEdit.setMinimumWidth(0);
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
                elp.leftMargin = dp(5);
                btnEdit.setLayoutParams(elp);
                btnEdit.setOnClickListener(v -> {
                    dlg.dismiss();
                    currentTemplateBrowseRelPath = "";
                    showTemplateFilesEditorDialog(id);
                });
                row.addView(btnEdit);

                Button btnDel = makeFlatButton();
                btnDel.setText("删");
                btnDel.setAllCaps(false);
                btnDel.setTextSize(12f);
                btnDel.setTextColor(Color.parseColor("#DC2626"));
                btnDel.setBackgroundResource(R.drawable.btn_danger_soft);
                btnDel.setPadding(dp(9), dp(4), dp(9), dp(4));
                btnDel.setMinHeight(0); btnDel.setMinimumHeight(0);
                btnDel.setMinWidth(0); btnDel.setMinimumWidth(0);
                LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
                xlp.leftMargin = dp(5);
                btnDel.setLayoutParams(xlp);
                btnDel.setOnClickListener(v -> {
                    dlg.dismiss();
                    showModernConfirmDialog("删除文件模版", "确定删除模版「" + name + "」及其内部文件吗？", "删除", true, () -> {
                        configStore.deleteFileTemplate(id);
                        renderTemplateList();
                        toast("已删除模版：" + name);
                    });
                });
                row.addView(btnDel);

                listBox.addView(row);
            }
        }
        dlg.show();
    }

    private void showCreateFileTemplateDialog(final boolean fromCurrentShared) {
        EditText etName = makeDialogInput("输入模版名称（如：会议资料包）", "", false);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCancel = makeDialogButton("取消", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 1f);
        ((LinearLayout.LayoutParams) btnCancel.getLayoutParams()).rightMargin = dp(8);
        Button btnOk = makeDialogButton(fromCurrentShared ? "保存模版" : "创建并选文件", R.drawable.btn_primary, Color.WHITE, true, 1f);
        actions.addView(btnCancel);
        actions.addView(btnOk);

        Dialog dlg = createModernDialogBase(
                fromCurrentShared ? "将当前共享文件存为模版" : "新建文件模版",
                fromCurrentShared ? "会完整保存当前共享目录下的所有文件与子文件夹" : "创建后立即从手机选择文件加入此模版",
                etName,
                actions);

        btnCancel.setOnClickListener(v -> dlg.dismiss());
        btnOk.setOnClickListener(v -> {
            String name = etName.getText().toString().trim();
            if (name.isEmpty()) {
                toast("请输入模版名称");
                return;
            }
            dlg.dismiss();
            if (fromCurrentShared) {
                toast("正在打包当前共享文件...");
                ioExecutor.execute(() -> {
                    String id = configStore.saveCurrentSharedAsTemplate(name);
                    runOnUiThread(() -> {
                        if (id == null) {
                            toast("当前共享目录为空，请先添加文件");
                        } else {
                            renderTemplateList();
                            toast("已保存为文件模版：" + name);
                        }
                    });
                });
            } else {
                String id = configStore.createFileTemplate(name);
                renderTemplateList();
                currentTemplateBrowseRelPath = "";
                pickFilesForTemplate(id, "");
            }
        });
        dlg.show();
    }

    private void showTemplateFilesEditorDialog(final String tplId) {
        JSONArray all = configStore.getFileTemplates();
        String tplName = "文件模版";
        long totalFiles = 0;
        for (int i = 0; i < all.length(); i++) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && tplId.equals(o.optString("id"))) {
                tplName = o.optString("name", tplName);
                totalFiles = o.optLong("file_count", 0);
                break;
            }
        }
        final String finalTplName = tplName;
        final long finalTotalFiles = totalFiles;
        final File curDir = getTemplateBrowseDir(tplId, currentTemplateBrowseRelPath);
        if (curDir.equals(configStore.getTemplateDir(tplId))) {
            currentTemplateBrowseRelPath = "";
        }
        File[] raw = curDir.listFiles();
        List<File> files = new ArrayList<>();
        if (raw != null) {
            sortFileArray(raw);
            for (File f : raw) if (!f.getName().startsWith(".")) files.add(f);
        }

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        // Top toolbar: + 文件 | + 文件夹 | 改名 | 部署
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        Button btnAdd = makeDialogButton("+ 文件", R.drawable.btn_primary, Color.WHITE, true, 1f);
        ((LinearLayout.LayoutParams) btnAdd.getLayoutParams()).rightMargin = dp(6);
        Button btnNewDir = makeDialogButton("+ 文件夹", R.drawable.btn_soft, Color.parseColor("#111113"), false, 1.05f);
        ((LinearLayout.LayoutParams) btnNewDir.getLayoutParams()).rightMargin = dp(6);
        Button btnRenameTpl = makeDialogButton("改名", R.drawable.btn_outline, Color.parseColor("#111113"), false, 0.72f);
        ((LinearLayout.LayoutParams) btnRenameTpl.getLayoutParams()).rightMargin = dp(6);
        Button btnDeployNow = makeDialogButton("部署", R.drawable.btn_outline, Color.parseColor("#2563EB"), true, 0.72f);
        topBar.addView(btnAdd);
        topBar.addView(btnNewDir);
        topBar.addView(btnRenameTpl);
        topBar.addView(btnDeployNow);
        body.addView(topBar);

        // Clipboard bar inside template editor (supports copy/cut/paste across folders!)
        if (!clipboardFiles.isEmpty()) {
            LinearLayout clipRow = new LinearLayout(this);
            clipRow.setOrientation(LinearLayout.HORIZONTAL);
            clipRow.setGravity(Gravity.CENTER_VERTICAL);
            clipRow.setBackgroundResource(R.drawable.btn_soft);
            clipRow.setPadding(dp(10), dp(7), dp(10), dp(7));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.topMargin = dp(8);
            clipRow.setLayoutParams(clp);

            TextView tvClip = new TextView(this);
            tvClip.setText((clipboardIsCut ? "已剪切 " : "已复制 ") + clipboardFiles.size() + " 项");
            tvClip.setTextColor(Color.parseColor("#111113"));
            tvClip.setTextSize(12f);
            tvClip.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            clipRow.addView(tvClip);

            Button btnPaste = makeFlatButton();
            btnPaste.setText("粘贴到此目录");
            btnPaste.setAllCaps(false);
            btnPaste.setTextSize(11.5f);
            btnPaste.setTextColor(Color.WHITE);
            btnPaste.setTypeface(null, Typeface.BOLD);
            btnPaste.setBackgroundResource(R.drawable.btn_primary);
            btnPaste.setPadding(dp(10), dp(3), dp(10), dp(3));
            btnPaste.setMinHeight(0); btnPaste.setMinimumHeight(0);
            btnPaste.setMinWidth(0); btnPaste.setMinimumWidth(0);
            clipRow.addView(btnPaste);

            body.addView(clipRow);
            // Click handler wired once dlg is created below
            btnPaste.setTag("paste_btn");
        }

        // Subfolder back navigation bar inside template
        LinearLayout navRow = null;
        if (!currentTemplateBrowseRelPath.isEmpty()) {
            navRow = new LinearLayout(this);
            navRow.setOrientation(LinearLayout.HORIZONTAL);
            navRow.setGravity(Gravity.CENTER_VERTICAL);
            navRow.setBackgroundResource(R.drawable.btn_soft);
            navRow.setPadding(dp(11), dp(8), dp(11), dp(8));
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = dp(8);
            navRow.setLayoutParams(nlp);

            TextView tvBack = new TextView(this);
            tvBack.setText("← 返回上级   /" + currentTemplateBrowseRelPath);
            tvBack.setTextColor(Color.parseColor("#111113"));
            tvBack.setTextSize(12.5f);
            tvBack.setTypeface(null, Typeface.BOLD);
            navRow.addView(tvBack);
            body.addView(navRow);
        }

        ScrollView sv = new ScrollView(this);
        int maxListH = (int) (getResources().getDisplayMetrics().heightPixels * 0.42f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(10);
        sv.setLayoutParams(slp);
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox);
        body.addView(sv);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnBack = makeDialogButton("返回模版列表", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 1f);
        actions.addView(btnBack);

        String subTitle = "当前路径：/" + (currentTemplateBrowseRelPath.isEmpty() ? "" : currentTemplateBrowseRelPath)
                + " · 模版共 " + finalTotalFiles + " 个文件";
        Dialog dlg = createModernDialogBase(finalTplName, subTitle, body, actions);

        Runnable reopenTemplate = () -> {
            renderTemplateList();
            showTemplateFilesEditorDialog(tplId);
        };

        View pasteBtn = body.findViewWithTag("paste_btn");
        if (pasteBtn != null) {
            pasteBtn.setOnClickListener(v -> {
                dlg.dismiss();
                executePasteToDir(curDir, reopenTemplate);
            });
        }

        if (navRow != null) {
            navRow.setOnClickListener(v -> {
                dlg.dismiss();
                int idx = currentTemplateBrowseRelPath.lastIndexOf('/');
                currentTemplateBrowseRelPath = idx > 0 ? currentTemplateBrowseRelPath.substring(0, idx) : "";
                showTemplateFilesEditorDialog(tplId);
            });
        }

        btnBack.setOnClickListener(v -> {
            dlg.dismiss();
            currentTemplateBrowseRelPath = "";
            showFileTemplateManagerDialog();
        });
        btnAdd.setOnClickListener(v -> {
            dlg.dismiss();
            pickFilesForTemplate(tplId, currentTemplateBrowseRelPath);
        });
        btnNewDir.setOnClickListener(v -> {
            dlg.dismiss();
            showCreateFolderDialog(curDir, reopenTemplate);
        });
        btnRenameTpl.setOnClickListener(v -> {
            dlg.dismiss();
            showRenameTemplateDialog(tplId, finalTplName);
        });
        btnDeployNow.setOnClickListener(v -> {
            dlg.dismiss();
            confirmAndDeployFileTemplate(tplId, finalTplName, Math.max(finalTotalFiles, files.size()));
        });

        if (files.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(currentTemplateBrowseRelPath.isEmpty()
                    ? "模版里还没有内容，点击上方「+ 文件」或「+ 文件夹」"
                    : "此文件夹为空，可点击上方「+ 文件」或「+ 文件夹」");
            empty.setTextColor(Color.parseColor("#8A8A93"));
            empty.setTextSize(13f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(8), dp(20), dp(8), dp(16));
            listBox.addView(empty);
        } else {
            for (int i = 0; i < files.size(); i++) {
                final File f = files.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundResource(R.drawable.file_row_bg);
                row.setPadding(dp(10), dp(9), dp(8), dp(9));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (i > 0) rlp.topMargin = dp(6);
                row.setLayoutParams(rlp);

                TextView badge = createFileBadge(f);
                row.addView(badge);

                LinearLayout info = new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                ilp.leftMargin = dp(9);
                info.setLayoutParams(ilp);

                TextView tvName = new TextView(this);
                tvName.setText(f.getName());
                tvName.setTextColor(Color.parseColor("#111113"));
                tvName.setTextSize(13.5f);

                TextView tvMeta = new TextView(this);
                tvMeta.setText(f.isDirectory() ? "文件夹 · 点击进入" : formatSize(f.length()));
                tvMeta.setTextColor(Color.parseColor("#8A8A93"));
                tvMeta.setTextSize(11.5f);

                info.addView(tvName);
                info.addView(tvMeta);
                row.addView(info);

                if (f.isDirectory()) {
                    View.OnClickListener enterTplDir = v -> {
                        dlg.dismiss();
                        currentTemplateBrowseRelPath = currentTemplateBrowseRelPath.isEmpty()
                                ? f.getName()
                                : (currentTemplateBrowseRelPath + "/" + f.getName());
                        showTemplateFilesEditorDialog(tplId);
                    };
                    row.setOnClickListener(enterTplDir);
                    badge.setOnClickListener(enterTplDir);
                    info.setOnClickListener(enterTplDir);
                } else {
                    row.setOnClickListener(v -> {
                        dlg.dismiss();
                        showFileActionSheet(f, curDir, false, reopenTemplate);
                    });
                }

                Button btnMore = makeFlatButton();
                btnMore.setText("⋯");
                btnMore.setAllCaps(false);
                btnMore.setTextSize(14f);
                btnMore.setTextColor(Color.parseColor("#111113"));
                btnMore.setTypeface(null, Typeface.BOLD);
                btnMore.setBackgroundResource(R.drawable.btn_soft);
                btnMore.setPadding(dp(10), dp(2), dp(10), dp(2));
                btnMore.setMinHeight(0); btnMore.setMinimumHeight(0);
                btnMore.setMinWidth(0); btnMore.setMinimumWidth(0);
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
                mlp.leftMargin = dp(6);
                btnMore.setLayoutParams(mlp);
                btnMore.setOnClickListener(v -> {
                    dlg.dismiss();
                    showFileActionSheet(f, curDir, false, reopenTemplate);
                });
                row.addView(btnMore);
                listBox.addView(row);
            }
        }
        dlg.show();
        // Clamp tall lists cleanly
        sv.post(() -> {
            if (sv.getHeight() > maxListH) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) sv.getLayoutParams();
                lp.height = maxListH;
                sv.setLayoutParams(lp);
            }
        });
    }

    private void showRenameTemplateDialog(final String tplId, final String oldName) {
        EditText et = makeDialogInput("输入新的模版名称", oldName, false);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCancel = makeDialogButton("取消", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 1f);
        ((LinearLayout.LayoutParams) btnCancel.getLayoutParams()).rightMargin = dp(8);
        Button btnSave = makeDialogButton("保存名称", R.drawable.btn_primary, Color.WHITE, true, 1f);
        actions.addView(btnCancel);
        actions.addView(btnSave);

        Dialog dlg = createModernDialogBase("重命名模版", null, et, actions);
        btnCancel.setOnClickListener(v -> {
            dlg.dismiss();
            showTemplateFilesEditorDialog(tplId);
        });
        btnSave.setOnClickListener(v -> {
            String n = et.getText().toString().trim();
            if (n.isEmpty()) {
                toast("请输入模版名称");
                return;
            }
            dlg.dismiss();
            configStore.renameFileTemplate(tplId, n);
            renderTemplateList();
            showTemplateFilesEditorDialog(tplId);
        });
        dlg.show();
    }

    private void confirmAndDeployFileTemplate(final String tplId, final String tplName, long fileCount) {
        File tplDir = configStore.getTemplateDir(tplId);
        File[] top = tplDir.listFiles();
        boolean hasAny = false;
        if (top != null) {
            for (File f : top) if (!f.getName().startsWith(".")) { hasAny = true; break; }
        }
        if (!hasAny) {
            toast("该模版暂无文件或文件夹，请先添加");
            currentTemplateBrowseRelPath = "";
            showTemplateFilesEditorDialog(tplId);
            return;
        }
        File[] existing = configStore.getSharedDir().listFiles();
        boolean hasExisting = false;
        if (existing != null) {
            for (File f : existing) {
                if (!f.getName().startsWith(".")) { hasExisting = true; break; }
            }
        }
        if (!hasExisting) {
            executeDeployFileTemplate(tplId, tplName, false);
            return;
        }

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        Button btnOverwrite = makeDialogButton("覆盖部署（清空现有文件）", R.drawable.btn_primary, Color.WHITE, true, 0f);
        Button btnAppend = makeDialogButton("追加部署（保留现有文件）", R.drawable.btn_outline, Color.parseColor("#111113"), false, 0f);
        ((LinearLayout.LayoutParams) btnAppend.getLayoutParams()).topMargin = dp(8);
        Button btnCancel = makeDialogButton("取消", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 0f);
        ((LinearLayout.LayoutParams) btnCancel.getLayoutParams()).topMargin = dp(8);

        body.addView(btnOverwrite);
        body.addView(btnAppend);
        body.addView(btnCancel);

        Dialog dlg = createModernDialogBase(
                "一键部署「" + tplName + "」",
                "当前共享目录已有文件，请选择部署方式（部署后会自动启动共享服务）",
                body,
                null);

        btnOverwrite.setOnClickListener(v -> {
            dlg.dismiss();
            executeDeployFileTemplate(tplId, tplName, true);
        });
        btnAppend.setOnClickListener(v -> {
            dlg.dismiss();
            executeDeployFileTemplate(tplId, tplName, false);
        });
        btnCancel.setOnClickListener(v -> dlg.dismiss());
        dlg.show();
    }

    private void executeDeployFileTemplate(final String tplId, final String tplName, final boolean clearExisting) {
        toast("正在部署「" + tplName + "」...");
        ioExecutor.execute(() -> {
            int deployed = configStore.deployFileTemplate(tplId, clearExisting);
            runOnUiThread(() -> {
                currentBrowseRelPath = "";
                isFileListExpanded = true;
                if (!LanShareService.isRunning) {
                    ensureNotificationPermissionAndStart();
                }
                refreshUi();
                toast("已部署「" + tplName + "」（" + deployed + " 个文件）");
            });
        });
    }

    // ========== Complete File Manager Actions (Shared & Template Unified) ==========
    private void sortFileArray(File[] raw) {
        Arrays.sort(raw, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            if (fileSortMode == 1) {
                return Long.compare(b.lastModified(), a.lastModified());
            } else if (fileSortMode == 2) {
                return Long.compare(b.length(), a.length());
            }
            return a.getName().toLowerCase(Locale.getDefault()).compareTo(b.getName().toLowerCase(Locale.getDefault()));
        });
    }

    private void searchFilesRecursively(File dir, String query, List<File> out) {
        File[] list = dir.listFiles();
        if (list == null) return;
        sortFileArray(list);
        for (File f : list) {
            if (f.getName().startsWith(".")) continue;
            if (f.getName().toLowerCase(Locale.getDefault()).contains(query)) {
                out.add(f);
            }
            if (f.isDirectory()) {
                searchFilesRecursively(f, query, out);
            }
        }
    }

    private void setClipboard(List<File> files, boolean isCut, Runnable onAfter) {
        clipboardFiles.clear();
        clipboardFiles.addAll(files);
        clipboardIsCut = isCut;
        toast((isCut ? "已剪切 " : "已复制 ") + files.size() + " 项，进入目标目录后点击「粘贴到此处」");
        if (onAfter != null) onAfter.run();
    }

    private void executePasteToDir(final File targetDir, final Runnable onDone) {
        if (clipboardFiles.isEmpty()) return;
        final List<File> items = new ArrayList<>(clipboardFiles);
        final boolean isCut = clipboardIsCut;
        toast("正在" + (isCut ? "移动" : "复制") + " " + items.size() + " 项...");
        ioExecutor.execute(() -> {
            int ok = 0;
            for (File f : items) {
                if (!f.exists()) continue;
                boolean res = isCut ? ConfigStore.moveFileOrDir(f, targetDir) : ConfigStore.copyFileOrDir(f, targetDir);
                if (res) ok++;
            }
            int finalOk = ok;
            runOnUiThread(() -> {
                if (isCut) clipboardFiles.clear();
                toast((isCut ? "已移动 " : "已粘贴 ") + finalOk + " 项");
                if (onDone != null) onDone.run();
            });
        });
    }

    private void showRenameFileDialog(final File file, final Runnable onDone) {
        EditText et = makeDialogInput("输入新名称", file.getName(), false);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCancel = makeDialogButton("取消", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 1f);
        ((LinearLayout.LayoutParams) btnCancel.getLayoutParams()).rightMargin = dp(8);
        Button btnOk = makeDialogButton("重命名", R.drawable.btn_primary, Color.WHITE, true, 1f);
        actions.addView(btnCancel);
        actions.addView(btnOk);

        Dialog dlg = createModernDialogBase("重命名", null, et, actions);
        btnCancel.setOnClickListener(v -> {
            dlg.dismiss();
            if (onDone != null) onDone.run();
        });
        btnOk.setOnClickListener(v -> {
            String newName = et.getText().toString().trim();
            if (newName.isEmpty() || newName.equals(file.getName())) {
                dlg.dismiss();
                if (onDone != null) onDone.run();
                return;
            }
            File renamed = ConfigStore.renameFileOrDir(file, newName);
            if (renamed != null) {
                dlg.dismiss();
                toast("已重命名为：" + renamed.getName());
                if (onDone != null) onDone.run();
            } else {
                toast("重命名失败（名称无效或已存在同名项）");
            }
        });
        dlg.show();
    }

    private void showFileDetailsDialog(final File file, final Runnable onClose) {
        long[] stats = ConfigStore.collectRecursiveStats(file);
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault());
        StringBuilder sb = new StringBuilder();
        sb.append("名称：").append(file.getName()).append("\n");
        sb.append("类型：").append(file.isDirectory() ? "文件夹" : guessMimeType(file.getName())).append("\n");
        if (file.isDirectory()) {
            sb.append("包含：").append(stats[0]).append(" 个文件，").append(Math.max(0, stats[1] - 1)).append(" 个子目录\n");
            sb.append("总大小：").append(formatSize(stats[2])).append("\n");
        } else {
            sb.append("大小：").append(formatSize(file.length())).append("（").append(file.length()).append(" 字节）\n");
        }
        sb.append("修改时间：").append(sdf.format(new Date(file.lastModified())));

        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        tv.setTextColor(Color.parseColor("#3F3F46"));
        tv.setTextSize(13.5f);
        tv.setLineSpacing(dp(4), 1f);
        tv.setBackgroundResource(R.drawable.file_row_bg);
        tv.setPadding(dp(14), dp(12), dp(14), dp(12));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnOk = makeDialogButton("知道了", R.drawable.btn_primary, Color.WHITE, true, 1f);
        actions.addView(btnOk);

        Dialog dlg = createModernDialogBase("属性详情", null, tv, actions);
        btnOk.setOnClickListener(v -> {
            dlg.dismiss();
            if (onClose != null) onClose.run();
        });
        dlg.show();
    }

    private boolean isPreviewableImage(String name) {
        String l = name.toLowerCase(Locale.US);
        return l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp") || l.endsWith(".bmp");
    }

    private boolean isPreviewableText(String name) {
        String l = name.toLowerCase(Locale.US);
        return l.endsWith(".txt") || l.endsWith(".md") || l.endsWith(".json") || l.endsWith(".xml")
                || l.endsWith(".csv") || l.endsWith(".log") || l.endsWith(".html") || l.endsWith(".css")
                || l.endsWith(".js") || l.endsWith(".java") || l.endsWith(".py") || l.endsWith(".ini") || l.endsWith(".yml");
    }

    private void showInAppPreviewDialog(final File file, final Runnable onClose) {
        String name = file.getName();
        View body = null;
        if (isPreviewableImage(name)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            int maxDim = 1080;
            int sample = 1;
            while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) sample *= 2;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (bmp == null) {
                toast("无法解码该图片");
                if (onClose != null) onClose.run();
                return;
            }
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(bmp);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setMaxHeight((int) (getResources().getDisplayMetrics().heightPixels * 0.50f));
            body = iv;
        } else if (isPreviewableText(name)) {
            StringBuilder text = new StringBuilder();
            try (InputStream is = new java.io.FileInputStream(file)) {
                byte[] buf = new byte[Math.min((int) file.length(), 65536)];
                int n = is.read(buf);
                if (n > 0) text.append(new String(buf, 0, n, "UTF-8"));
                if (file.length() > 65536) text.append("\n\n...（文件较大，仅预览前 64 KB）");
            } catch (Exception e) {
                text.append("读取失败：").append(e.getMessage());
            }
            ScrollView sv = new ScrollView(this);
            TextView tv = new TextView(this);
            tv.setText(text.toString());
            tv.setTextColor(Color.parseColor("#18181B"));
            tv.setTextSize(12.5f);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setBackgroundResource(R.drawable.file_row_bg);
            tv.setPadding(dp(12), dp(10), dp(12), dp(10));
            sv.addView(tv);
            body = sv;
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnDownload = makeDialogButton("下载到手机", R.drawable.btn_soft, Color.parseColor("#111113"), false, 1f);
        ((LinearLayout.LayoutParams) btnDownload.getLayoutParams()).rightMargin = dp(8);
        Button btnClose = makeDialogButton("关闭", R.drawable.btn_primary, Color.WHITE, true, 1f);
        actions.addView(btnDownload);
        actions.addView(btnClose);

        Dialog dlg = createModernDialogBase(name, formatSize(file.length()), body, actions);
        btnDownload.setOnClickListener(v -> {
            dlg.dismiss();
            downloadFileToDevice(file);
            if (onClose != null) onClose.run();
        });
        btnClose.setOnClickListener(v -> {
            dlg.dismiss();
            if (onClose != null) onClose.run();
        });
        dlg.show();
    }

    private void showFileActionSheet(final File file, final File parentDir, final boolean isSharedView, final Runnable onDone) {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        final Dialog[] dlgRef = new Dialog[1];
        java.util.function.BiConsumer<String, Runnable> addOption = (label, action) -> {
            Button b = makeDialogButton(label, R.drawable.btn_outline, Color.parseColor("#111113"), false, 0f);
            if (body.getChildCount() > 0) ((LinearLayout.LayoutParams) b.getLayoutParams()).topMargin = dp(7);
            b.setOnClickListener(v -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                action.run();
            });
            body.addView(b);
        };

        if (file.isDirectory()) {
            if (isSharedView) {
                addOption.accept("打开文件夹", () -> enterFolder(file));
            }
        } else {
            if (isPreviewableImage(file.getName()) || isPreviewableText(file.getName())) {
                addOption.accept("预览文件", () -> showInAppPreviewDialog(file, onDone));
            }
            addOption.accept("下载到手机", () -> {
                downloadFileToDevice(file);
                if (onDone != null) onDone.run();
            });
        }

        addOption.accept("重命名", () -> showRenameFileDialog(file, onDone));
        addOption.accept("复制", () -> setClipboard(java.util.Collections.singletonList(file), false, onDone));
        addOption.accept("剪切 / 移动", () -> setClipboard(java.util.Collections.singletonList(file), true, onDone));
        addOption.accept("压缩为 ZIP", () -> {
            toast("正在压缩...");
            ioExecutor.execute(() -> {
                String base = file.getName();
                int dot = base.lastIndexOf('.');
                if (!file.isDirectory() && dot > 0) base = base.substring(0, dot);
                File outZip = ConfigStore.uniqueTarget(parentDir, base + ".zip");
                boolean ok = ConfigStore.zipFiles(java.util.Collections.singletonList(file), outZip);
                runOnUiThread(() -> {
                    toast(ok ? ("已压缩为：" + outZip.getName()) : "压缩失败");
                    if (onDone != null) onDone.run();
                });
            });
        });

        if (!file.isDirectory() && file.getName().toLowerCase(Locale.US).endsWith(".zip")) {
            addOption.accept("解压到当前目录", () -> {
                toast("正在解压...");
                ioExecutor.execute(() -> {
                    int cnt = ConfigStore.unzipArchive(file, parentDir);
                    runOnUiThread(() -> {
                        toast(cnt >= 0 ? ("已解压 " + cnt + " 个文件") : "解压失败");
                        if (onDone != null) onDone.run();
                    });
                });
            });
        }

        addOption.accept("属性详情", () -> showFileDetailsDialog(file, onDone));

        Button btnDel = makeDialogButton("删除", R.drawable.btn_danger_soft, Color.parseColor("#DC2626"), true, 0f);
        ((LinearLayout.LayoutParams) btnDel.getLayoutParams()).topMargin = dp(7);
        btnDel.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showModernConfirmDialog(
                    "删除确认",
                    "确定要删除「" + file.getName() + "」吗？",
                    "删除",
                    true,
                    () -> {
                        if (LanHttpServer.deleteRecursively(file)) {
                            toast("已删除：" + file.getName());
                        } else {
                            toast("删除失败");
                        }
                        if (onDone != null) onDone.run();
                    });
        });
        body.addView(btnDel);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCancel = makeDialogButton("取消", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 1f);
        actions.addView(btnCancel);

        Dialog dlg = createModernDialogBase(
                file.getName(),
                file.isDirectory() ? "文件夹操作" : ("文件操作 · " + formatSize(file.length())),
                body,
                actions);
        dlgRef[0] = dlg;
        btnCancel.setOnClickListener(v -> {
            dlg.dismiss();
            if (!isSharedView && onDone != null) onDone.run();
        });
        dlg.show();
    }

    // ========== Folder Browsing in Android App ==========
    private File getCurrentBrowseDir() {
        File root = configStore.getSharedDir();
        if (currentBrowseRelPath == null || currentBrowseRelPath.isEmpty()) return root;
        File target = new File(root, currentBrowseRelPath);
        if (!target.exists() || !target.isDirectory()) {
            currentBrowseRelPath = "";
            return root;
        }
        return target;
    }

    private void enterFolder(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        selectedPaths.clear();
        try {
            String rootPath = configStore.getSharedDir().getCanonicalPath();
            String dirPath = dir.getCanonicalPath();
            if (dirPath.startsWith(rootPath + File.separator)) {
                currentBrowseRelPath = dirPath.substring(rootPath.length() + 1).replace(File.separatorChar, '/');
            } else {
                currentBrowseRelPath = currentBrowseRelPath.isEmpty()
                        ? dir.getName()
                        : (currentBrowseRelPath + "/" + dir.getName());
            }
        } catch (Exception e) {
            currentBrowseRelPath = currentBrowseRelPath.isEmpty()
                    ? dir.getName()
                    : (currentBrowseRelPath + "/" + dir.getName());
        }
        renderInAppFileList();
    }

    private void navigateUpFolder() {
        if (currentBrowseRelPath == null || currentBrowseRelPath.isEmpty()) return;
        selectedPaths.clear();
        int idx = currentBrowseRelPath.lastIndexOf('/');
        currentBrowseRelPath = idx > 0 ? currentBrowseRelPath.substring(0, idx) : "";
        renderInAppFileList();
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        if (backHelper != null && backHelper.onDispatchTouchEvent(ev)) return true;
        return super.dispatchTouchEvent(ev);
    }

    private void syncMainBackIntercept() {
        if (backHelper == null) return;
        boolean need = isMultiSelectMode || (currentBrowseRelPath != null && !currentBrowseRelPath.isEmpty());
        backHelper.syncSystemBackIntercept(need, this::onBackPressed);
    }

    @Override
    public void onBackPressed() {
        if (isMultiSelectMode) {
            isMultiSelectMode = false;
            selectedPaths.clear();
            btnMultiSelect.setText("多选");
            btnMultiSelect.setTextColor(Color.parseColor("#52525B"));
            renderInAppFileList();
            syncMainBackIntercept();
            return;
        }
        if (currentBrowseRelPath != null && !currentBrowseRelPath.isEmpty()) {
            navigateUpFolder();
            return;
        }
        super.onBackPressed();
    }

    private void showCreateFolderDialog(final File targetDir, final Runnable onCreated) {
        EditText et = makeDialogInput("输入文件夹名称", "", false);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCancel = makeDialogButton("取消", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 1f);
        ((LinearLayout.LayoutParams) btnCancel.getLayoutParams()).rightMargin = dp(8);
        Button btnCreate = makeDialogButton("创建", R.drawable.btn_primary, Color.WHITE, true, 1f);
        actions.addView(btnCancel);
        actions.addView(btnCreate);

        Dialog dlg = createModernDialogBase("新建文件夹", "将创建在当前浏览目录中", et, actions);
        btnCancel.setOnClickListener(v -> {
            dlg.dismiss();
            if (onCreated != null) onCreated.run();
        });
        btnCreate.setOnClickListener(v -> {
            String name = et.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|]", "");
            if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
                toast("请输入有效文件夹名称");
                return;
            }
            File f = new File(targetDir, name);
            if (f.exists()) {
                toast("同名文件或文件夹已存在");
            } else if (f.mkdirs()) {
                dlg.dismiss();
                toast("已创建文件夹：" + name);
                isFileListExpanded = true;
                if (onCreated != null) onCreated.run();
            } else {
                toast("创建失败");
            }
        });
        dlg.show();
    }

    private void renderClipboardAndBatchBars(final List<File> visibleItems) {
        if (clipboardBar != null) {
            clipboardBar.removeAllViews();
            if (clipboardFiles.isEmpty()) {
                clipboardBar.setVisibility(View.GONE);
            } else {
                clipboardBar.setVisibility(View.VISIBLE);
                TextView tv = new TextView(this);
                tv.setText((clipboardIsCut ? "已剪切 " : "已复制 ") + clipboardFiles.size() + " 项");
                tv.setTextColor(Color.parseColor("#111113"));
                tv.setTextSize(12.5f);
                tv.setTypeface(null, Typeface.BOLD);
                tv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                clipboardBar.addView(tv);

                Button btnPaste = makeFlatButton();
                btnPaste.setText("粘贴到此处");
                btnPaste.setAllCaps(false);
                btnPaste.setTextSize(12f);
                btnPaste.setTextColor(Color.WHITE);
                btnPaste.setTypeface(null, Typeface.BOLD);
                btnPaste.setBackgroundResource(R.drawable.btn_primary);
                btnPaste.setPadding(dp(11), dp(4), dp(11), dp(4));
                btnPaste.setMinHeight(0); btnPaste.setMinimumHeight(0);
                btnPaste.setMinWidth(0); btnPaste.setMinimumWidth(0);
                btnPaste.setOnClickListener(v -> executePasteToDir(getCurrentBrowseDir(), this::renderInAppFileList));
                clipboardBar.addView(btnPaste);

                Button btnClear = makeFlatButton();
                btnClear.setText("取消");
                btnClear.setAllCaps(false);
                btnClear.setTextSize(12f);
                btnClear.setTextColor(Color.parseColor("#52525B"));
                btnClear.setBackgroundResource(R.drawable.btn_outline);
                btnClear.setPadding(dp(9), dp(4), dp(9), dp(4));
                btnClear.setMinHeight(0); btnClear.setMinimumHeight(0);
                btnClear.setMinWidth(0); btnClear.setMinimumWidth(0);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                clp.leftMargin = dp(6);
                btnClear.setLayoutParams(clp);
                btnClear.setOnClickListener(v -> {
                    clipboardFiles.clear();
                    renderInAppFileList();
                });
                clipboardBar.addView(btnClear);
            }
        }

        if (batchActionBar != null) {
            batchActionBar.removeAllViews();
            if (!isMultiSelectMode) {
                batchActionBar.setVisibility(View.GONE);
            } else {
                batchActionBar.setVisibility(View.VISIBLE);
                LinearLayout top = new LinearLayout(this);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);

                TextView tvSel = new TextView(this);
                tvSel.setText("已选 " + selectedPaths.size() + " 项");
                tvSel.setTextColor(Color.parseColor("#111113"));
                tvSel.setTextSize(12.5f);
                tvSel.setTypeface(null, Typeface.BOLD);
                tvSel.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(tvSel);

                TextView tvAll = new TextView(this);
                boolean allSelected = !visibleItems.isEmpty() && selectedPaths.size() >= visibleItems.size();
                tvAll.setText(allSelected ? "取消全选" : "全选");
                tvAll.setTextColor(Color.parseColor("#2563EB"));
                tvAll.setTextSize(12.5f);
                tvAll.setTypeface(null, Typeface.BOLD);
                tvAll.setOnClickListener(v -> {
                    if (allSelected) {
                        selectedPaths.clear();
                    } else {
                        for (File f : visibleItems) selectedPaths.add(f.getAbsolutePath());
                    }
                    renderInAppFileList();
                });
                top.addView(tvAll);
                batchActionBar.addView(top);

                LinearLayout btns = new LinearLayout(this);
                btns.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                blp.topMargin = dp(8);
                btns.setLayoutParams(blp);

                List<File> selFiles = new ArrayList<>();
                for (String p : selectedPaths) {
                    File f = new File(p);
                    if (f.exists()) selFiles.add(f);
                }

                Button bCopy = makeDialogButton("复制", R.drawable.btn_outline, Color.parseColor("#111113"), false, 1f);
                ((LinearLayout.LayoutParams) bCopy.getLayoutParams()).height = dp(34);
                ((LinearLayout.LayoutParams) bCopy.getLayoutParams()).rightMargin = dp(5);
                bCopy.setTextSize(12f);
                bCopy.setOnClickListener(v -> {
                    if (selFiles.isEmpty()) { toast("请先勾选文件"); return; }
                    isMultiSelectMode = false;
                    selectedPaths.clear();
                    btnMultiSelect.setText("多选");
                    btnMultiSelect.setTextColor(Color.parseColor("#52525B"));
                    setClipboard(selFiles, false, this::renderInAppFileList);
                });

                Button bCut = makeDialogButton("移动", R.drawable.btn_outline, Color.parseColor("#111113"), false, 1f);
                ((LinearLayout.LayoutParams) bCut.getLayoutParams()).height = dp(34);
                ((LinearLayout.LayoutParams) bCut.getLayoutParams()).rightMargin = dp(5);
                bCut.setTextSize(12f);
                bCut.setOnClickListener(v -> {
                    if (selFiles.isEmpty()) { toast("请先勾选文件"); return; }
                    isMultiSelectMode = false;
                    selectedPaths.clear();
                    btnMultiSelect.setText("多选");
                    btnMultiSelect.setTextColor(Color.parseColor("#52525B"));
                    setClipboard(selFiles, true, this::renderInAppFileList);
                });

                Button bZip = makeDialogButton("压缩ZIP", R.drawable.btn_outline, Color.parseColor("#111113"), false, 1.15f);
                ((LinearLayout.LayoutParams) bZip.getLayoutParams()).height = dp(34);
                ((LinearLayout.LayoutParams) bZip.getLayoutParams()).rightMargin = dp(5);
                bZip.setTextSize(12f);
                bZip.setOnClickListener(v -> {
                    if (selFiles.isEmpty()) { toast("请先勾选文件"); return; }
                    toast("正在批量压缩 " + selFiles.size() + " 项...");
                    ioExecutor.execute(() -> {
                        File outZip = ConfigStore.uniqueTarget(getCurrentBrowseDir(), "打包文件.zip");
                        boolean ok = ConfigStore.zipFiles(selFiles, outZip);
                        runOnUiThread(() -> {
                            isMultiSelectMode = false;
                            selectedPaths.clear();
                            btnMultiSelect.setText("多选");
                            btnMultiSelect.setTextColor(Color.parseColor("#52525B"));
                            toast(ok ? ("已压缩为：" + outZip.getName()) : "压缩失败");
                            renderInAppFileList();
                        });
                    });
                });

                Button bDel = makeDialogButton("删除", R.drawable.btn_danger_soft, Color.parseColor("#DC2626"), true, 0.9f);
                ((LinearLayout.LayoutParams) bDel.getLayoutParams()).height = dp(34);
                bDel.setTextSize(12f);
                bDel.setOnClickListener(v -> {
                    if (selFiles.isEmpty()) { toast("请先勾选文件"); return; }
                    showModernConfirmDialog(
                            "批量删除",
                            "确定永久删除选中的 " + selFiles.size() + " 个项目吗？",
                            "全部删除",
                            true,
                            () -> {
                                int ok = 0;
                                for (File f : selFiles) {
                                    if (LanHttpServer.deleteRecursively(f)) ok++;
                                }
                                isMultiSelectMode = false;
                                selectedPaths.clear();
                                btnMultiSelect.setText("多选");
                                btnMultiSelect.setTextColor(Color.parseColor("#52525B"));
                                toast("已删除 " + ok + " 项");
                                renderInAppFileList();
                            });
                });

                btns.addView(bCopy);
                btns.addView(bCut);
                btns.addView(bZip);
                btns.addView(bDel);
                batchActionBar.addView(btns);
            }
        }
    }

    private void renderInAppFileList() {
        File curDir = getCurrentBrowseDir();
        List<File> items = new ArrayList<>();
        if (fileSearchQuery != null && !fileSearchQuery.isEmpty()) {
            searchFilesRecursively(curDir, fileSearchQuery, items);
        } else {
            File[] raw = curDir.listFiles();
            if (raw != null) {
                sortFileArray(raw);
                for (File f : raw) if (!f.getName().startsWith(".")) items.add(f);
            }
        }

        String pathSuffix = currentBrowseRelPath.isEmpty() ? "" : (" · /" + currentBrowseRelPath);
        tvFileSummary.setText("共享文件（" + items.size() + "）" + pathSuffix);
        updateFileListVisibility();
        renderClipboardAndBatchBars(items);
        fileListContainer.removeAllViews();

        if (!currentBrowseRelPath.isEmpty()) {
            LinearLayout navRow = new LinearLayout(this);
            navRow.setOrientation(LinearLayout.HORIZONTAL);
            navRow.setGravity(Gravity.CENTER_VERTICAL);
            navRow.setBackgroundResource(R.drawable.btn_soft);
            navRow.setPadding(dp(12), dp(9), dp(12), dp(9));
            navRow.setOnClickListener(v -> navigateUpFolder());

            TextView tvBack = new TextView(this);
            tvBack.setText("← 返回上级   /" + currentBrowseRelPath);
            tvBack.setTextColor(Color.parseColor("#111113"));
            tvBack.setTextSize(13f);
            tvBack.setTypeface(null, Typeface.BOLD);
            navRow.addView(tvBack);
            fileListContainer.addView(navRow);
        }

        if (items.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText((fileSearchQuery != null && !fileSearchQuery.isEmpty())
                    ? ("未找到包含「" + fileSearchQuery + "」的文件")
                    : (currentBrowseRelPath.isEmpty()
                        ? "暂无共享文件，点击上方「+ 添加文件」"
                        : "此文件夹为空，可点击上方「+ 添加文件」或「+ 文件夹」"));
            empty.setTextColor(Color.parseColor("#8A8A93"));
            empty.setTextSize(13f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(18), dp(12), dp(18));
            fileListContainer.addView(empty);
            return;
        }

        SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        for (File file : items) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.file_row_bg);
            row.setPadding(dp(11), dp(10), dp(10), dp(10));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(6);
            row.setLayoutParams(rowLp);

            if (isMultiSelectMode) {
                CheckBox cb = new CheckBox(this);
                cb.setChecked(selectedPaths.contains(file.getAbsolutePath()));
                cb.setOnCheckedChangeListener((b, checked) -> {
                    if (checked) selectedPaths.add(file.getAbsolutePath());
                    else selectedPaths.remove(file.getAbsolutePath());
                    renderClipboardAndBatchBars(items);
                });
                LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                cblp.rightMargin = dp(4);
                cb.setLayoutParams(cblp);
                row.addView(cb);
            }

            TextView tvBadge = createFileBadge(file);
            row.addView(tvBadge);

            LinearLayout infoCol = new LinearLayout(this);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            infoLp.leftMargin = dp(10);
            infoCol.setLayoutParams(infoLp);

            TextView tvName = new TextView(this);
            tvName.setText(file.getName());
            tvName.setTextColor(Color.parseColor("#111113"));
            tvName.setTextSize(14f);

            TextView tvMeta = new TextView(this);
            tvMeta.setText((file.isDirectory() ? "文件夹" : formatSize(file.length()))
                    + " · " + sdf.format(new Date(file.lastModified())));
            tvMeta.setTextColor(Color.parseColor("#8A8A93"));
            tvMeta.setTextSize(12f);

            infoCol.addView(tvName);
            infoCol.addView(tvMeta);
            row.addView(infoCol);

            View.OnLongClickListener enterMulti = v -> {
                if (!isMultiSelectMode) {
                    isMultiSelectMode = true;
                    selectedPaths.clear();
                    selectedPaths.add(file.getAbsolutePath());
                    btnMultiSelect.setText("取消多选");
                    btnMultiSelect.setTextColor(Color.parseColor("#2563EB"));
                    renderInAppFileList();
                }
                return true;
            };
            row.setOnLongClickListener(enterMulti);
            infoCol.setOnLongClickListener(enterMulti);

            if (isMultiSelectMode) {
                row.setOnClickListener(v -> {
                    String p = file.getAbsolutePath();
                    if (selectedPaths.contains(p)) selectedPaths.remove(p);
                    else selectedPaths.add(p);
                    renderInAppFileList();
                });
            } else {
                if (file.isDirectory()) {
                    View.OnClickListener openFolderClick = v -> enterFolder(file);
                    row.setOnClickListener(openFolderClick);
                    tvBadge.setOnClickListener(openFolderClick);
                    infoCol.setOnClickListener(openFolderClick);
                } else {
                    View.OnClickListener fileTap = v -> {
                        if (isPreviewableImage(file.getName()) || isPreviewableText(file.getName())) {
                            showInAppPreviewDialog(file, null);
                        } else {
                            showFileActionSheet(file, curDir, true, this::renderInAppFileList);
                        }
                    };
                    row.setOnClickListener(fileTap);
                    infoCol.setOnClickListener(fileTap);
                }

                Button btnMore = makeFlatButton();
                btnMore.setText("⋯");
                btnMore.setAllCaps(false);
                btnMore.setTextSize(15f);
                btnMore.setTextColor(Color.parseColor("#111113"));
                btnMore.setTypeface(null, Typeface.BOLD);
                btnMore.setBackgroundResource(R.drawable.btn_soft);
                btnMore.setPadding(dp(11), dp(2), dp(11), dp(2));
                btnMore.setMinHeight(0); btnMore.setMinimumHeight(0);
                btnMore.setMinWidth(0); btnMore.setMinimumWidth(0);
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(34));
                mlp.leftMargin = dp(8);
                btnMore.setLayoutParams(mlp);
                btnMore.setOnClickListener(v -> showFileActionSheet(file, curDir, true, this::renderInAppFileList));
                row.addView(btnMore);
            }

            fileListContainer.addView(row);
        }
    }

    private String guessMimeType(String name) {
        int idx = name.lastIndexOf('.');
        if (idx > 0 && idx < name.length() - 1) {
            String ext = name.substring(idx + 1).toLowerCase(Locale.US);
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mime != null && !mime.isEmpty()) return mime;
        }
        return "application/octet-stream";
    }

    private void downloadFileToDevice(File file) {
        if (!file.exists() || !file.isFile()) {
            toast("文件不存在");
            return;
        }
        String customTree = configStore.getCustomDownloadTreeUri();
        if ((customTree != null && !customTree.isEmpty()) || Build.VERSION.SDK_INT >= 29) {
            toast("正在保存到 " + configStore.getDownloadDirLabel() + " ...");
            ioExecutor.execute(() -> {
                try {
                    String savedPath = configStore.saveFileToDownloadDir(file, guessMimeType(file.getName()));
                    uiHandler.post(() -> toast("已保存：" + savedPath));
                } catch (Exception e) {
                    uiHandler.post(() -> toast("保存失败：" + e.getMessage()));
                }
            });
        } else {
            pendingSaveFile = file;
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType(guessMimeType(file.getName()));
            intent.putExtra(Intent.EXTRA_TITLE, file.getName());
            startActivityForResult(intent, REQ_SAVE_FILE);
        }
    }

    private void exportFileToUri(File file, Uri destUri) {
        toast("正在保存文件...");
        ioExecutor.execute(() -> {
            try (InputStream in = new FileInputStream(file);
                 OutputStream out = getContentResolver().openOutputStream(destUri)) {
                if (out == null) throw new Exception("无法打开目标位置");
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                out.flush();
                uiHandler.post(() -> toast("已保存：" + file.getName()));
            } catch (Exception e) {
                uiHandler.post(() -> toast("保存失败：" + e.getMessage()));
            }
        });
    }

    private void confirmDelete(File file) {
        showModernConfirmDialog(
                "删除确认",
                "确定要从共享列表中删除「" + file.getName() + "」吗？",
                "删除",
                true,
                () -> {
                    if (LanHttpServer.deleteRecursively(file)) {
                        toast("已删除：" + file.getName());
                        renderInAppFileList();
                    } else {
                        toast("删除失败");
                    }
                });
    }

    private TextView createFileBadge(File file) {
        String label = "FILE";
        int bgColor = Color.parseColor("#F4F4F5");
        int txtColor = Color.parseColor("#52525B");
        if (file.isDirectory()) {
            label = "DIR";
            bgColor = Color.parseColor("#FEF3C7");
            txtColor = Color.parseColor("#92400E");
        } else {
            String n = file.getName();
            int dot = n.lastIndexOf('.');
            String ext = (dot > 0 && dot < n.length() - 1) ? n.substring(dot + 1).toLowerCase(Locale.US) : "";
            if (!ext.isEmpty()) label = ext.length() > 4 ? ext.substring(0, 4).toUpperCase(Locale.US) : ext.toUpperCase(Locale.US);
            if ("jpg,jpeg,png,gif,webp,bmp,heic".contains(ext) && !ext.isEmpty()) {
                bgColor = Color.parseColor("#FCE7F3"); txtColor = Color.parseColor("#9D174D");
            } else if ("mp4,mkv,mov,avi,webm".contains(ext) && !ext.isEmpty()) {
                bgColor = Color.parseColor("#EDE9FE"); txtColor = Color.parseColor("#5B21B6");
            } else if ("mp3,wav,flac,m4a,aac".contains(ext) && !ext.isEmpty()) {
                bgColor = Color.parseColor("#E0F2FE"); txtColor = Color.parseColor("#075985");
            } else if ("zip,rar,7z,tar,gz".contains(ext) && !ext.isEmpty()) {
                bgColor = Color.parseColor("#FFEDD5"); txtColor = Color.parseColor("#9A3412");
            } else if ("apk,exe,dmg".contains(ext) && !ext.isEmpty()) {
                bgColor = Color.parseColor("#DCFCE7"); txtColor = Color.parseColor("#166534");
            } else if ("pdf,doc,docx,xls,xlsx,ppt,pptx,txt,md".contains(ext) && !ext.isEmpty()) {
                bgColor = Color.parseColor("#DBEAFE"); txtColor = Color.parseColor("#1E40AF");
            }
        }
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(txtColor);
        tv.setTextSize(10f);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bgColor);
        gd.setCornerRadius(dp(9));
        tv.setBackground(gd);
        tv.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(38)));
        return tv;
    }

    private void syncNoteFromStore(boolean force) {
        if (noteListContainer == null) return;
        ConfigStore.NotesState st = configStore.getNotesState();
        if (!force && st.version == lastSyncedNotesVersion) return;
        lastSyncedNotesVersion = st.version;
        renderNoteList(st.items);
    }

    private void renderNoteList(JSONArray items) {
        int count = items != null ? items.length() : 0;
        tvNoteSummary.setText("共享便签（" + count + "）");
        noteListContainer.setVisibility(isNoteListExpanded ? View.VISIBLE : View.GONE);
        tvNoteExpandToggle.setText(isNoteListExpanded ? "收起 ▲" : "展开 ▼");
        noteListContainer.removeAllViews();

        if (count == 0) {
            TextView empty = new TextView(this);
            empty.setText("暂无便签，点击上方「+ 新建便签」添加");
            empty.setTextColor(Color.parseColor("#8A8A93"));
            empty.setTextSize(13f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(10), dp(14), dp(10), dp(14));
            noteListContainer.addView(empty);
            return;
        }

        SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        for (int i = 0; i < count; i++) {
            JSONObject obj = items.optJSONObject(i);
            if (obj == null) continue;
            final String id = obj.optString("id", "");
            final String title = obj.optString("title", "未命名便签");
            final String content = obj.optString("content", "");
            final long updatedAt = obj.optLong("updated_at", 0L);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.file_row_bg);
            row.setPadding(dp(12), dp(10), dp(10), dp(10));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = dp(6);
            row.setLayoutParams(rlp);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            col.setOnClickListener(v -> showNoteEditorDialog(id, title, content));

            TextView tvT = new TextView(this);
            tvT.setText(title);
            tvT.setTextColor(Color.parseColor("#111113"));
            tvT.setTextSize(14f);
            tvT.setTypeface(null, Typeface.BOLD);
            tvT.setMaxLines(1);
            col.addView(tvT);

            if (!content.isEmpty()) {
                TextView tvC = new TextView(this);
                tvC.setText(content);
                tvC.setTextColor(Color.parseColor("#52525B"));
                tvC.setTextSize(12.5f);
                tvC.setMaxLines(2);
                col.addView(tvC);
            }

            if (updatedAt > 0) {
                TextView tvTime = new TextView(this);
                tvTime.setText(sdf.format(new Date(updatedAt)));
                tvTime.setTextColor(Color.parseColor("#8A8A93"));
                tvTime.setTextSize(11f);
                col.addView(tvTime);
            }
            row.addView(col);

            Button btnCp = makeFlatButton();
            btnCp.setText("复制");
            btnCp.setAllCaps(false);
            btnCp.setTextSize(12f);
            btnCp.setTextColor(Color.parseColor("#111113"));
            btnCp.setBackgroundResource(R.drawable.btn_soft);
            btnCp.setPadding(dp(10), dp(4), dp(10), dp(4));
            btnCp.setMinHeight(0); btnCp.setMinimumHeight(0);
            btnCp.setMinWidth(0); btnCp.setMinimumWidth(0);
            LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
            cpLp.leftMargin = dp(8);
            btnCp.setLayoutParams(cpLp);
            btnCp.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("SharedNote", content.isEmpty() ? title : content));
                    toast("已复制便签");
                }
            });
            row.addView(btnCp);

            Button btnDel = makeFlatButton();
            btnDel.setText("删除");
            btnDel.setAllCaps(false);
            btnDel.setTextSize(12f);
            btnDel.setTextColor(Color.parseColor("#DC2626"));
            btnDel.setBackgroundResource(R.drawable.btn_danger_outline);
            btnDel.setPadding(dp(10), dp(4), dp(10), dp(4));
            btnDel.setMinHeight(0); btnDel.setMinimumHeight(0);
            btnDel.setMinWidth(0); btnDel.setMinimumWidth(0);
            LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
            delLp.leftMargin = dp(6);
            btnDel.setLayoutParams(delLp);
            btnDel.setOnClickListener(v -> showModernConfirmDialog(
                    "删除便签",
                    "确定删除「" + title + "」吗？",
                    "删除",
                    true,
                    () -> {
                        configStore.deleteNote(id);
                        syncNoteFromStore(true);
                        toast("已删除便签");
                    }));
            row.addView(btnDel);

            noteListContainer.addView(row);
        }
    }

    private void showNoteEditorDialog(final String editId, String initTitle, String initContent) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        EditText etTitle = makeDialogInput("标题（可选）", initTitle, false);
        box.addView(etTitle);

        EditText etContent = makeDialogInput("输入要实时同步的文本、链接或代码...", initContent, true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(10);
        etContent.setLayoutParams(clp);
        box.addView(etContent);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button btnCancel = makeDialogButton("取消", R.drawable.btn_soft, Color.parseColor("#52525B"), false, 1f);
        ((LinearLayout.LayoutParams) btnCancel.getLayoutParams()).rightMargin = dp(8);
        Button btnSave = makeDialogButton("保存", R.drawable.btn_primary, Color.WHITE, true, 1f);
        actions.addView(btnCancel);
        actions.addView(btnSave);

        Dialog dlg = createModernDialogBase(
                editId == null ? "新建便签" : "编辑便签",
                "保存后将实时同步至局域网网页端",
                box,
                actions);

        btnCancel.setOnClickListener(v -> dlg.dismiss());
        btnSave.setOnClickListener(v -> {
            String t = etTitle.getText().toString().trim();
            String c = etContent.getText().toString().trim();
            if (t.isEmpty() && c.isEmpty()) {
                toast("请输入便签内容");
                return;
            }
            dlg.dismiss();
            configStore.upsertNote(editId, t, c);
            syncNoteFromStore(true);
            toast(editId == null ? "已新建便签" : "便签已更新");
        });
        dlg.show();
    }

    private void updateOnlineBadge() {
        tvOnlineCount.setText(LanShareService.getOnlineUserCount() + " 人在线");
        ThemeManager.styleStatusGlassBadge(this, tvOnlineCount, LanShareService.isRunning, false);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double val = bytes;
        int u = -1;
        do { val /= 1024.0; u++; } while (val >= 1024.0 && u < units.length - 1);
        return String.format(Locale.US, val >= 100 ? "%.0f %s" : "%.1f %s", val, units[u]);
    }

    private void refreshUi() {
        updateOnlineBadge();
        renderIpEndpoints();
        if (LanShareService.isRunning) {
            tvStatus.setText("运行中 · 端口 " + LanShareService.runningPort);
            tvStatus.setTextColor(Color.parseColor("#15803D"));
            btnToggleServer.setText("停止局域网服务");
            if (tvFabMainToggle != null) { tvFabMainToggle.setText("■"); tvFabMainToggle.setTextColor(Color.parseColor("#15803D")); }
            if (fabMainToggleGlass != null) { fabMainToggleGlass.setCustomTint(0); fabMainToggleGlass.setGlowColor(0xFF10B981, true); }
            btnToggleServer.setBackgroundColor(Color.TRANSPARENT);
            btnToggleServer.setTextColor(Color.WHITE);
            if (glassBtnToggleServer != null) glassBtnToggleServer.setBackground(ThemeManager.makePrimaryPillBg(this, 0xFFEF4444, 999f));

            String qrUrl = getSelectedLanUrl(true);
            String plainUrl = getSelectedLanUrl(false);
            if (qrUrl != null) {
                qrContainer.setVisibility(View.VISIBLE);
                tvQrUrlLabel.setText(plainUrl + "\n点击二维码可导出分享卡片");
                if (!qrUrl.equals(lastQrContent)) {
                    lastQrContent = qrUrl;
                    try {
                        Bitmap bmp = QrCodeGenerator.toBitmap(qrUrl, 520);
                        ivQrCode.setImageBitmap(bmp);
                    } catch (Exception ignored) {}
                }
            }
        } else {
            tvStatus.setText(LanShareService.lastError != null ? LanShareService.lastError : "服务未启动");
            tvStatus.setTextColor(Color.parseColor(LanShareService.lastError != null ? "#DC2626" : "#71717A"));
            btnToggleServer.setText("启动局域网服务");
            if (tvFabMainToggle != null) { tvFabMainToggle.setText("▶"); tvFabMainToggle.setTextColor(ThemeManager.getPalette(this).accent); }
            if (fabMainToggleGlass != null) { fabMainToggleGlass.setCustomTint(0); fabMainToggleGlass.setGlowColor(ThemeManager.getPalette(this).accent, false); }
            ThemeManager.Palette pBtn = ThemeManager.getPalette(this);
            btnToggleServer.setBackgroundColor(Color.TRANSPARENT);
            btnToggleServer.setTextColor(pBtn.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
            if (glassBtnToggleServer != null) glassBtnToggleServer.setBackground(ThemeManager.makePrimaryPillBg(this, pBtn.accent, 999f));
            qrContainer.setVisibility(View.GONE);
            lastQrContent = "";
        }
        renderInAppFileList();
    }


    private Button makeFlatButton() {
        Button b = new Button(this);
        b.setStateListAnimator(null);
        b.setElevation(0f);
        return b;
    }

    private void toast(String msg) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show(); }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            updateBatteryOptBanner();
            refreshKeepAliveStatus();
        }
    }


    private void initBottomTabs() {
        View pTransfer = findViewById(R.id.tabPanelTransfer);
        View pNotes = findViewById(R.id.tabPanelNotes);
        View pSettings = findViewById(R.id.tabPanelSettings);
        TextView tTransfer = findViewById(R.id.navTabTransfer);
        TextView tNotes = findViewById(R.id.navTabNotes);
        TextView tSettings = findViewById(R.id.navTabSettings);
        ScrollView sv = findViewById(R.id.mainScrollView);
        mainTopGlassBar = findViewById(R.id.mainTopGlassBar);
        mainGlassNavBar = findViewById(R.id.mainGlassNavBar);
        fabMainToggleGlass = findViewById(R.id.fabMainToggleGlass);
        tvFabMainToggle = findViewById(R.id.tvFabMainToggle);
        glassBtnToggleServer = findViewById(R.id.glassBtnToggleServer);
        glassBtnCopyUrl = findViewById(R.id.glassBtnCopyUrl);
        glassBtnOpenBrowser = findViewById(R.id.glassBtnOpenBrowser);
        glassBtnPickFiles = findViewById(R.id.glassBtnPickFiles);
        glassBtnNewFolder = findViewById(R.id.glassBtnNewFolder);
        glassBtnFileTemplates = findViewById(R.id.glassBtnFileTemplates);
        glassBtnAddNote = findViewById(R.id.glassBtnAddNote);
        if (mainTopGlassBar != null) mainTopGlassBar.setPreset(LiquidGlassView.Preset.NAV_BAR);
        if (mainGlassNavBar != null) mainGlassNavBar.setPreset(LiquidGlassView.Preset.NAV_BAR);
        if (fabMainToggleGlass != null) {
            fabMainToggleGlass.setPreset(LiquidGlassView.Preset.DROPLET);
            fabMainToggleGlass.setOnClickListener(v -> toggleLanShareService());
        }
        View backdropLayer = findViewById(R.id.mainBackdropLayer);
        if (mainGlassNavBar != null && backdropLayer != null) {
            mainGlassHost = new LiquidGlassHost(this, backdropLayer, mainTopGlassBar, mainGlassNavBar, fabMainToggleGlass);
            mainGlassHost.attachScrollView(sv);
            mainGlassNavBar.setTabIndicator(3, 0, false);
        }
        if (pTransfer == null || pNotes == null || pSettings == null) return;

        View.OnClickListener pick = v -> {
            int idx = (v.getId() == R.id.navTabNotes) ? 1 : (v.getId() == R.id.navTabSettings ? 2 : 0);
            int dir = (idx >= currentMainTab) ? 1 : -1;
            boolean changed = (idx != currentMainTab);
            currentMainTab = idx;
            View targetPanel = (idx == 1) ? pNotes : (idx == 2 ? pSettings : pTransfer);
            pTransfer.setVisibility(idx == 0 ? View.VISIBLE : View.GONE);
            pNotes.setVisibility(idx == 1 ? View.VISIBLE : View.GONE);
            pSettings.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
            if (changed) {
                float dp = getResources().getDisplayMetrics().density;
                targetPanel.animate().cancel();
                targetPanel.setAlpha(0f);
                targetPanel.setTranslationX(dir * 34f * dp);
                targetPanel.setScaleX(0.97f);
                targetPanel.setScaleY(0.97f);
                targetPanel.animate().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f)
                        .setDuration(250)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator(2.4f))
                        .start();
            }
            updateMainTabColors(idx);
            if (mainGlassNavBar != null) mainGlassNavBar.setTabIndicator(3, idx, true);
            if (sv != null) sv.scrollTo(0, 0);
            if (mainGlassHost != null) mainGlassHost.requestCapture();
        };
        if (tTransfer != null) tTransfer.setOnClickListener(pick);
        if (tNotes != null) tNotes.setOnClickListener(pick);
        if (tSettings != null) tSettings.setOnClickListener(pick);
        if (mainGlassNavBar != null) {
            mainGlassNavBar.setOnTabDragSelectListener(idx -> {
                View target = (idx == 1) ? tNotes : (idx == 2 ? tSettings : tTransfer);
                if (target != null) pick.onClick(target);
            });
        }
    }

    private void initKeepAliveUi() {
        tvKeepAliveStatus = null;
        View btnRoot = null;
        View btnShizuku = null;
        View btnDhizuku = null;
        if (btnRoot != null) {
            btnRoot.setOnClickListener(v -> {
                toast("正在请求 Root 授权保活...");
                ioExecutor.execute(() -> {
                    KeepAliveHelper.Result res = KeepAliveHelper.applyRootKeepAlive(this);
                    uiHandler.post(() -> {
                        toast(res.message);
                        refreshKeepAliveStatus();
                    });
                });
            });
        }
        if (btnShizuku != null) {
            btnShizuku.setOnClickListener(v -> runShizukuKeepAlive());
        }
        if (btnDhizuku != null) {
            btnDhizuku.setOnClickListener(v -> {
                toast("正在检测 Dhizuku 授权...");
                ioExecutor.execute(() -> {
                    KeepAliveHelper.Result res = KeepAliveHelper.applyDhizukuKeepAlive(this);
                    uiHandler.post(() -> {
                        toast(res.message);
                        refreshKeepAliveStatus();
                        if (res.needsUserAction && res.actionIntent != null) {
                            try { startActivity(res.actionIntent); } catch (Exception ignored) {}
                        }
                    });
                });
            });
        }
        refreshKeepAliveStatus();
    }

    private void runShizukuKeepAlive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && KeepAliveHelper.isShizukuInstalled(this)
                && checkSelfPermission("moe.shizuku.manager.permission.API_V23") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"moe.shizuku.manager.permission.API_V23"}, REQ_SHIZUKU_PERM);
            return;
        }
        toast("正在通过 Shizuku 写入后台保活豁免...");
        ioExecutor.execute(() -> {
            KeepAliveHelper.Result res = KeepAliveHelper.applyShizukuKeepAlive(this);
            uiHandler.post(() -> {
                toast(res.message);
                refreshKeepAliveStatus();
                if (res.needsUserAction && res.actionIntent != null) {
                    try { startActivity(res.actionIntent); } catch (Exception ignored) {}
                }
            });
        });
    }

    private void refreshKeepAliveStatus() {
        if (tvKeepAliveStatus == null) return;
        ioExecutor.execute(() -> {
            try {
                String summary = KeepAliveHelper.getStatusSummary(this);
                uiHandler.post(() -> {
                    if (!isFinishing() && !isDestroyed() && tvKeepAliveStatus != null) {
                        tvKeepAliveStatus.setText(summary);
                    }
                });
            } catch (Throwable ignored) {}
        });
    }

    private void updateBatteryOptBanner() {
        if (btnBatteryOpt == null) return;
        boolean dismissed = getSharedPreferences("lanshare_ui", MODE_PRIVATE).getBoolean("battery_opt_dismissed", false);
        if (dismissed) {
            btnBatteryOpt.setVisibility(View.GONE);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            btnBatteryOpt.setVisibility(ignoring ? View.GONE : View.VISIBLE);
        } else {
            btnBatteryOpt.setVisibility(View.GONE);
        }
    }

    private void requestIgnoreBatteryOpt() {
        getSharedPreferences("lanshare_ui", MODE_PRIVATE).edit().putBoolean("battery_opt_dismissed", true).apply();
        if (btnBatteryOpt != null) btnBatteryOpt.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                toast("请在系统设置 -> 应用管理 -> 轻渡 -> 省电策略中设为「无限制」");
            }
        }
    }
}
