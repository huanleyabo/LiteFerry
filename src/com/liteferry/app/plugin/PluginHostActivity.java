package com.liteferry.app.plugin;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.liteferry.app.LauncherActivity;
import com.liteferry.app.PredictiveBackHelper;
import com.liteferry.app.ThemeManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 轻渡 v7.0 外部 .lfp 插件运行容器（参考 DSH 服务上下文 + 事件瀑布流 + 声明式配置 + HTTP 路由）。
 * 暴露九大分类 SDK（engine / network / files / notes / storage / config / events / http / services / ui），
 * 实时订阅 PluginEventBus 并在销毁时自动 dispose。
 */
public class PluginHostActivity extends Activity {
    private static final java.util.concurrent.ConcurrentHashMap<String, org.json.JSONObject> IPC_SERVICES = new java.util.concurrent.ConcurrentHashMap<>();
    private FrameLayout rootWrap;
    private LinearLayout contentWrapView;
    private FrameLayout topBarWrapView;
    private TextView topBarTitleView;
    private TextView topBarActionView;
    private int cachedStatusBarH = 0;
    private float cachedDp = 1f;
    private boolean customTopBarAction = false;

    public static final String EXTRA_PLUGIN_ID = "extra_plugin_id";
    public static final String EXTRA_SLOT_ACTION = "extra_slot_action";
    private static final int REQ_PICK_FILE = 7001;
    private static final int REQ_SHIZUKU_PERM = 7002;
    private volatile String pendingPickCallbackId = null;

    private PredictiveBackHelper predictiveBackHelper;
    private WebView webView;
    private LiteFerryPlugin plugin;
    private PluginManager pluginManager;
    private HostTransportBridge bridge;
    private String slotAction = "";
    private Runnable eventBusDisposer;
    private volatile boolean pageReady = false;
    private final ExecutorService asyncPool = Executors.newCachedThreadPool();

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeManager.applyWindowChrome(this);

        String pluginId = getIntent() != null ? getIntent().getStringExtra(EXTRA_PLUGIN_ID) : null;
        slotAction = getIntent() != null && getIntent().getStringExtra(EXTRA_SLOT_ACTION) != null
                ? getIntent().getStringExtra(EXTRA_SLOT_ACTION) : "";
        pluginManager = PluginManager.getInstance(this);
        bridge = pluginManager.getBridge();
        plugin = pluginManager.findPluginById(pluginId);

        if (plugin == null || plugin.builtIn) {
            Toast.makeText(this, "插件不存在或已卸载", Toast.LENGTH_SHORT).show();
            finishOrReturnHome();
            return;
        }
        File entryFile = plugin.resolveEntryFile();
        if (entryFile == null || !entryFile.exists()) {
            Toast.makeText(this, "插件入口文件缺失", Toast.LENGTH_SHORT).show();
            finishOrReturnHome();
            return;
        }

        final float dp = getResources().getDisplayMetrics().density;
        final ThemeManager.Palette p = ThemeManager.getPalette(this);
        cachedDp = dp;
        int statusBarH = getStatusBarHeight();
        cachedStatusBarH = statusBarH;

        FrameLayout root = new FrameLayout(this);
        rootWrap = root;
        root.setBackgroundColor(p.bg);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout contentWrap = new LinearLayout(this);
        contentWrapView = contentWrap;
        contentWrap.setOrientation(LinearLayout.VERTICAL);
        contentWrap.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentWrap.setPadding(0, statusBarH + (int) (74 * dp), 0, 0);

        webView = new WebView(this);
        webView.setBackgroundColor(p.bg);
        webView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        if (Build.VERSION.SDK_INT >= 21) {
            ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        }
        webView.addJavascriptInterface(new NativeBridge(), "_LiteFerryNative");
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage cm) {
                if (cm != null && cm.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                    final String msg = cm.message();
                    runOnUiThread(() -> Toast.makeText(PluginHostActivity.this, "插件脚本错误: " + msg, Toast.LENGTH_LONG).show());
                }
                return super.onConsoleMessage(cm);
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                injectSdkAndTheme(view, p);
                pageReady = true;
            }
        });

        contentWrap.addView(webView);
        root.addView(contentWrap);

        // 顶部悬浮磨砂胶囊导航栏（不将 WebView 放进离屏 RenderNode，彻底杜绝 API 31+ 闪屏）
        FrameLayout topBarWrap = new FrameLayout(this);
        topBarWrapView = topBarWrap;
        int barFill = p.isDark
                ? Color.argb(232, Color.red(p.card), Color.green(p.card), Color.blue(p.card))
                : Color.argb(238, Color.red(p.card), Color.green(p.card), Color.blue(p.card));
        topBarWrap.setBackground(ThemeManager.makeRoundedBg(this, barFill, p.cardBorder, 999f, 1));
        topBarWrap.setElevation(4f * dp);
        ThemeManager.applySoftShadowTint(topBarWrap, p.isDark);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (54 * dp));
        barLp.gravity = Gravity.TOP;
        barLp.leftMargin = (int) (16 * dp);
        barLp.rightMargin = (int) (16 * dp);
        barLp.topMargin = statusBarH + (int) (10 * dp);
        topBarWrap.setLayoutParams(barLp);

        LinearLayout barRow = new LinearLayout(this);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        barRow.setPadding((int) (6 * dp), 0, (int) (10 * dp), 0);
        barRow.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView btnBack = new TextView(this);
        btnBack.setText("←");
        btnBack.setTextSize(18f);
        btnBack.setTypeface(null, Typeface.BOLD);
        btnBack.setTextColor(p.textPrimary);
        btnBack.setGravity(Gravity.CENTER);
        btnBack.setLayoutParams(new LinearLayout.LayoutParams((int) (40 * dp), (int) (40 * dp)));
        btnBack.setOnClickListener(v -> handleBackAction());
        barRow.addView(btnBack);

        TextView tvTitle = new TextView(this);
        topBarTitleView = tvTitle;
        tvTitle.setText(plugin.name);
        tvTitle.setTextSize(15f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setTextColor(p.textPrimary);
        tvTitle.setSingleLine(true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = (int) (4 * dp);
        tvTitle.setLayoutParams(titleLp);
        barRow.addView(tvTitle);

        TextView tvVer = new TextView(this);
        topBarActionView = tvVer;
        tvVer.setText("刷新");
        tvVer.setTextSize(12f);
        tvVer.setTypeface(null, Typeface.BOLD);
        tvVer.setGravity(Gravity.CENTER);
        tvVer.setMinHeight((int) (28 * dp));
        tvVer.setClickable(true);
        tvVer.setOnClickListener(v -> {
            if (customTopBarAction) {
                JSONObject ev = new JSONObject();
                try { ev.put("pluginId", plugin.id); ev.put("label", tvVer.getText().toString()); } catch (Throwable ignored) {}
                PluginEventBus.getInstance().emit("ui.topbar_action", "host_ui", ev);
            } else {
                if (webView != null) webView.reload();
                Toast.makeText(this, "已刷新插件", Toast.LENGTH_SHORT).show();
            }
        });
        ThemeManager.styleStatusGlassBadge(this, tvVer, false, false);
        barRow.addView(tvVer);

        topBarWrap.addView(barRow);
        root.addView(topBarWrap);
        setContentView(root);
        predictiveBackHelper = new PredictiveBackHelper(this, () -> true);
        predictiveBackHelper.syncSystemBackIntercept(false, this::handleBackAction);

        // 订阅全局事件瀑布流（类似 DSH ctx.on，onDestroy 自动 dispose）
        eventBusDisposer = PluginEventBus.getInstance().subscribe("*", event -> {
            if (!pageReady || webView == null || isFinishing()) return;
            final String evJson = event.toJson().toString();
            runOnUiThread(() -> {
                if (webView == null || isFinishing()) return;
                String js = "window.__lfDispatchEvent && window.__lfDispatchEvent(" + JSONObject.quote(evJson) + ");";
                if (Build.VERSION.SDK_INT >= 19) {
                    webView.evaluateJavascript(js, null);
                } else {
                    webView.loadUrl("javascript:" + js);
                }
            });
        });

        try {
            java.io.FileInputStream fis = new java.io.FileInputStream(entryFile);
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int len;
            while ((len = fis.read(buf)) != -1) baos.write(buf, 0, len);
            fis.close();
            String rawHtml = new String(baos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            String sdkScriptTag = "<script>" + buildSdkJs(p) + "</script>";
            String injectedHtml;
            int headIdx = rawHtml.toLowerCase().indexOf("<head>");
            if (headIdx >= 0) {
                injectedHtml = rawHtml.substring(0, headIdx + 6) + sdkScriptTag + rawHtml.substring(headIdx + 6);
            } else {
                injectedHtml = sdkScriptTag + rawHtml;
            }
            String baseUrl = Uri.fromFile(plugin.installDir).toString();
            if (!baseUrl.endsWith("/")) baseUrl += "/";
            webView.loadDataWithBaseURL(baseUrl, injectedHtml, "text/html", "UTF-8", null);
        } catch (Throwable e) {
            webView.loadUrl(Uri.fromFile(entryFile).toString());
        }
    }

    private void injectSdkAndTheme(WebView view, ThemeManager.Palette p) {
        try {
            String js = "if(!window.LiteFerry){" + buildSdkJs(p) + "}else if(typeof window.onLiteFerryReady==='function'&&!window.__lfBooted){window.__lfBooted=true;try{window.onLiteFerryReady(window.LiteFerry);}catch(e){}}";
            if (Build.VERSION.SDK_INT >= 19) {
                view.evaluateJavascript(js, null);
            } else {
                view.loadUrl("javascript:" + js);
            }
        } catch (Throwable ignored) {}
    }

    private String buildSdkJs(ThemeManager.Palette p) {
        float radius = ThemeManager.getCardRadiusDp(this);
        return "(function(){"
                    + "var r=document.documentElement.style;"
                    + "r.setProperty('--lf-bg','" + DefaultHostTransportBridge.toHex(p.bg) + "');"
                    + "r.setProperty('--lf-card','" + DefaultHostTransportBridge.toHex(p.card) + "');"
                    + "r.setProperty('--lf-border','" + DefaultHostTransportBridge.toHex(p.cardBorder) + "');"
                    + "r.setProperty('--lf-text','" + DefaultHostTransportBridge.toHex(p.textPrimary) + "');"
                    + "r.setProperty('--lf-sub','" + DefaultHostTransportBridge.toHex(p.textSecondary) + "');"
                    + "r.setProperty('--lf-accent','" + DefaultHostTransportBridge.toHex(p.accent) + "');"
                    + "r.setProperty('--lf-pill','" + DefaultHostTransportBridge.toHex(p.pillBg) + "');"
                    + "r.setProperty('--lf-radius','" + ((int) radius) + "px');"
                    + "r.setProperty('--lf-hero-bg','" + DefaultHostTransportBridge.toHex(p.heroBg) + "');"
                    + "r.setProperty('--lf-status-h','" + Math.round(cachedStatusBarH / Math.max(1f, cachedDp)) + "px');"
                    + "r.setProperty('--lf-topbar-h','" + (Math.round(cachedStatusBarH / Math.max(1f, cachedDp)) + 74) + "px');"
                    + "document.documentElement.setAttribute('data-theme','" + (p.isDark ? "dark" : "light") + "');"
                    + "var n=window._LiteFerryNative; if(!n) return;"
                    + "var cbs={}; var seq=1; var evSubs=[];"
                    + "function normRes(d){if(d&&typeof d==='object'&&!Array.isArray(d)&&typeof d.ok==='boolean'){if(!d.code)d.code=d.ok?'OK':'ERR_INTERNAL';if(!('data' in d)){var cp={};for(var k in d){if(Object.prototype.hasOwnProperty.call(d,k))cp[k]=d[k];}d.data=cp;}}return d;}"
                    + "window.__lfResolve=function(id,ok,payload){var cb=cbs[id];if(!cb)return;delete cbs[id];"
                    + "try{var d=normRes((typeof payload==='string')?JSON.parse(payload):payload); ok?cb.res(d):cb.rej(d);}catch(e){ok?cb.res(payload):cb.rej(payload);}};"
                    + "function matchEv(pat,name){if(!pat||pat==='*')return true;if(pat.endsWith('.*'))return name.indexOf(pat.slice(0,-1))===0;return pat===name;}"
                    + "window.__lfDispatchEvent=function(raw){try{var ev=(typeof raw==='string')?JSON.parse(raw):raw;"
                    + "for(var i=0;i<evSubs.length;i++){var s=evSubs[i];if(matchEv(s.p,ev.name)){try{s.fn(ev);}catch(e){}}}"
                    + "window.dispatchEvent(new CustomEvent('liteferry:event',{detail:ev}));}catch(e){}};"
                    + "function callAsync(fn){return new Promise(function(res,rej){var id='cb_'+(seq++);cbs[id]={res:res,rej:rej};fn(id);});}"
                    + "function pj(s){try{return normRes(JSON.parse(s));}catch(e){return {ok:false,code:'ERR_INTERNAL',error:'JSON parse error'};}}"
                    + "function pAsync(fn){return new Promise(function(res){try{res(pj(fn()));}catch(e){res({ok:false,code:'ERR_INTERNAL',error:String(e)});}});}"
                    + "var __lfFeatures=['security.tiers','security.token','security.consent','files.watch.recursive','files.unified','sdk.codes','events.task_progress','storage.webdav','sync.multidevice','ipc.services','automation.interval','ui.beautify','ui.dialogs','ui.immersive'];"
                    + "window.LiteFerry={"
                    + "  sdkVersion:'9.3.5',"
                    + "  apiLevel:4,"
                    + "  engine:{"
                    + "    getStatus:function(){return pj(n.getEngineStatus());},"
                    + "    startFastTransfer:function(){return pj(n.setFastTransferEnabled(true));},"
                    + "    stopFastTransfer:function(){return pj(n.setFastTransferEnabled(false));},"
                    + "    startPocketNas:function(){return pj(n.setPocketNasEnabled(true));},"
                    + "    stopPocketNas:function(){return pj(n.setPocketNasEnabled(false));},"
                    + "    openTunnel:function(port){n.openTunnel(port||0);},"
                    + "    openBuiltIn:function(id){n.openBuiltIn(id||'');}"
                    + "  },"
                    + "  network:{"
                    + "    getInfo:function(){return pj(n.getNetworkInfo());},"
                    + "    checkPort:function(host,port,timeoutMs){return callAsync(function(id){n.checkPortAsync(id,host||'127.0.0.1',port||80,timeoutMs||800);});},"
                    + "    scanSubnetPorts:function(port,timeoutMs){return callAsync(function(id){n.scanSubnetPortsAsync(id,port||8080,timeoutMs||220);});},"
                    + "    httpFetch:function(url,opts){opts=opts||{};return callAsync(function(id){n.httpFetchAsync(id,url||'',opts.method||'GET',JSON.stringify(opts.headers||{}),opts.body||'');});},"
                    + "    ping:function(host,to){return callAsync(function(id){n.netPingAsync(id,host||'',to||2500);});},"
                    + "    dns:function(domain){return callAsync(function(id){n.netDnsAsync(id,domain||'');});},"
                    + "    speedTest:function(url){return callAsync(function(id){n.netSpeedTestAsync(id,url||'');});},"
                    + "    publicIP:function(){return callAsync(function(id){n.netPublicIpAsync(id);});},"
                    + "    getInterfaces:function(){return callAsync(function(id){n.netGetInterfacesAsync(id);});},"
                    + "    monitor:function(){return pAsync(function(){return n.netMonitor();});}"
                    + "  },"
                    + "  files:{"
                    + "    getSharedInfo:function(){return pj(n.getSharedStorageInfo());},"
                    + "    listShared:function(subPath){return pj(n.listSharedFiles(subPath||''));},"
                    + "    readSharedText:function(relPath){return pj(n.readSharedText(relPath||''));},"
                    + "    writeSharedText:function(relPath,content){return pj(n.writeSharedText(relPath||'',content||''));},"
                    + "    deleteShared:function(relPath){return pj(n.deleteSharedFile(relPath||''));},"
                    + "    mkdir:function(relPath){return pj(n.mkdirShared(relPath||''));},"
                    + "    rename:function(relPath,newName){return pj(n.renameShared(relPath||'',newName||''));},"
                    + "    move:function(src,dst){return pj(n.moveShared(src||'',dst||''));},"
                    + "    copy:function(src,dst){return pj(n.copyShared(src||'',dst||''));},"
                    + "    shareFile:function(relPath){return pj(n.shareSharedFile(relPath||''));},"
                    + "    zip:function(paths,outZip){return callAsync(function(id){n.zipSharedAsync(id,JSON.stringify(Array.isArray(paths)?paths:[paths]),outZip||'');});},"
                    + "    unzip:function(zipRel,outDir){return callAsync(function(id){n.unzipSharedAsync(id,zipRel||'',outDir||'');});},"
                    + "    pickAndImport:function(){return callAsync(function(id){n.pickAndImportAsync(id);});},"
                    + "    hash:function(path,algo){return callAsync(function(id){n.fileHashAsync(id,path||'',algo||'SHA-256');});},"
                    + "    compare:function(a,b){return callAsync(function(id){n.fileCompareAsync(id,a||'',b||'');});},"
                    + "    batchRename:function(items){return callAsync(function(id){n.fileBatchRenameAsync(id,JSON.stringify(items||[]));});},"
                    + "    batchMove:function(paths,dir){return callAsync(function(id){n.fileBatchMoveAsync(id,JSON.stringify(paths||[]),dir||'');});},"
                    + "    batchDelete:function(paths,opts){opts=opts||{};return callAsync(function(id){n.fileBatchDeleteConfirmedAsync(id,JSON.stringify(paths||[]),!!opts.skipConfirm);});},"
                    + "    duplicate:function(dir){return callAsync(function(id){n.fileDuplicateAsync(id,dir||'');});},"
                    + "    metadata:function(path){return pAsync(function(){return n.fileMetadata(path||'');});},"
                    + "    thumbnail:function(path,max){return callAsync(function(id){n.fileThumbnailAsync(id,path||'',max||320);});},"
                    + "    watch:function(dir,rec){return pAsync(function(){return n.fileWatchRecursive(dir||'',!!rec);});},"
                    + "    unwatch:function(){return pAsync(function(){return n.fileUnwatch();});},"
                    + "    searchContent:function(dir,kw,max){return callAsync(function(id){n.fileTextSearchAsync(id,dir||'',kw||'',max||50);});},"
                    + "    textSearch:function(dir,kw,max){return callAsync(function(id){n.fileTextSearchAsync(id,dir||'',kw||'',max||50);});}"
                    + "  },"
                    + "  notes:{"
                    + "    list:function(){return pj(n.listNotes());},"
                    + "    upsert:function(id,title,content){return pj(n.upsertNote(id||'',title||'',content||''));},"
                    + "    remove:function(id){return pj(n.deleteNote(id||''));}"
                    + "  },"
                    + "  storage:{"
                    + "    get:function(k,def){return n.kvGet(k||'',def==null?'':String(def));},"
                    + "    set:function(k,v){n.kvSet(k||'',v==null?'':String(v));},"
                    + "    remove:function(k){n.kvRemove(k||'');},"
                    + "    getAll:function(){return pj(n.kvGetAll());},"
                    + "    clear:function(){n.kvClear();},"
                    + "    providers:function(){return pj(n.storageProviders());},"
                    + "    registerProvider:function(spec){return pj(n.storageRegisterProvider(JSON.stringify(spec||{})));},"
                    + "    connect:function(cfg){return callAsync(function(id){n.storageConnectAsync(id,JSON.stringify(cfg||{}));});},"
                    + "    disconnect:function(cid){return pj(n.storageDisconnect(cid||''));},"
                    + "    search:function(cid,kw){return callAsync(function(id){n.storageSearchAsync(id,cid||'',kw||'');});},"
                    + "    quota:function(cid){return pAsync(function(){return n.storageQuota(cid||'');});},"
                    + "    webdavList:function(cid,path){return callAsync(function(id){n.storageWebdavListAsync(id,cid||'',path||'');});},"
                    + "    webdavDownload:function(cid,rPath,lPath){return callAsync(function(id){n.storageWebdavTransferAsync(id,cid||'','download',rPath||'',lPath||'');});},"
                    + "    webdavUpload:function(cid,rPath,lPath){return callAsync(function(id){n.storageWebdavTransferAsync(id,cid||'','upload',rPath||'',lPath||'');});}"
                    + "  },"
                    + "  config:{"
                    + "    getAll:function(){return pj(n.configGetAll());},"
                    + "    get:function(k,def){var c=pj(n.configGetAll());return (c&&Object.prototype.hasOwnProperty.call(c,k))?c[k]:def;},"
                    + "    set:function(k,v){return pj(n.configSet(k||'',JSON.stringify({v:v})));},"
                    + "    reset:function(){return pj(n.configReset());}"
                    + "  },"
                    + "  events:{"
                    + "    on:function(pat,fn){if(typeof fn!=='function')return function(){};var item={p:pat||'*',fn:fn};evSubs.push(item);"
                    + "      return function(){var i=evSubs.indexOf(item);if(i>=0)evSubs.splice(i,1);};},"
                    + "    history:function(limit){var a=pj(n.eventsHistory(limit||40));return Array.isArray(a)?a:[];},"
                    + "    emit:function(name,payload){return pj(n.eventsEmit(name||'',JSON.stringify(payload||{})));}"
                    + "  },"
                    + "  http:{"
                    + "    getMountInfo:function(){return pj(n.httpGetMountInfo());},"
                    + "    request:function(url,opts){opts=opts||{};return callAsync(function(id){n.httpRequestAsync(id,url||'',opts.method||'GET',JSON.stringify(opts.headers||{}),opts.body||'',opts.timeoutMs||10000);});},"
                    + "    download:function(url,path,hdrs){return callAsync(function(id){n.httpDownloadAsync(id,url||'',path||'',JSON.stringify(hdrs||{}));});},"
                    + "    upload:function(url,path,field,hdrs){return callAsync(function(id){n.httpUploadAsync(id,url||'',path||'',field||'file',JSON.stringify(hdrs||{}));});},"
                    + "    batch:function(reqs){return callAsync(function(id){n.httpBatchAsync(id,JSON.stringify(reqs||[]));});},"
                    + "    websocket:function(url,protos){return protos?new WebSocket(url,protos):new WebSocket(url);}"
                    + "  },"
                    + "  services:{"
                    + "    getRegistry:function(){return pj(n.servicesGetRegistry());},"
                    + "    getInjected:function(){var m=pj(n.getPluginMeta());return (m&&Array.isArray(m.inject))?m.inject:[];}"
                    + "  },"
                    + "  automation:{"
                    + "    list:function(){return pj(n.automationList());},"
                    + "    upsert:function(rule){return pj(n.automationUpsert(JSON.stringify(rule||{})));},"
                    + "    toggle:function(id,en){return pj(n.automationToggle(id||'',!!en));},"
                    + "    remove:function(id){return pj(n.automationRemove(id||''));},"
                    + "    logs:function(limit){return pj(n.automationLogs(limit||30));}"
                    + "  },"
                    + "  system:{"
                    + "    notify:function(title,body){return pj(n.systemNotify(title||'',body||''));},"
                    + "    getDeviceStats:function(){return pj(n.systemGetDeviceStats());},"
                    + "    vibrate:function(ms){n.systemVibrate(ms||50);},"
                    + "    shareText:function(title,text){n.systemShareText(title||'',text||'');},"
                    + "    setKeepScreenOn:function(en){n.systemSetKeepScreenOn(!!en);}"
                    + "  },"
                    + "  shizuku:{"
                    + "    getStatus:function(){return pj(n.shizukuGetStatus());},"
                    + "    requestPermission:function(){n.shizukuRequestPermission();},"
                    + "    exec:function(cmd){return callAsync(function(id){n.shizukuExecAsync(id,cmd||'');});},"
                    + "    screenshot:function(){return callAsync(function(id){n.shizukuScreenshotAsync(id);});},"
                    + "    inputText:function(txt){return callAsync(function(id){n.shizukuInputTextAsync(id,txt||'');});},"
                    + "    keyEvent:function(code){return callAsync(function(id){n.shizukuKeyEventAsync(id,code||4);});},"
                    + "    tap:function(x,y){return callAsync(function(id){n.shizukuTapAsync(id,x||0,y||0);});}"
                    + "  },"
                    + "  apps:{"
                    + "    listInstalled:function(incSys){return callAsync(function(id){n.appsListAsync(id,!!incSys);});},"
                    + "    extractApk:function(pkg){return callAsync(function(id){n.appsExtractApkAsync(id,pkg||'');});}"
                    + "  },"
                    + "  media:{"
                    + "    listGallery:function(type,limit){return callAsync(function(id){n.mediaListGalleryAsync(id,type||'image',limit||40);});}"
                    + "  },"
                    + "  wol:{"
                    + "    wake:function(mac,bcast,port){return callAsync(function(id){n.wolWakeAsync(id,mac||'',bcast||'',port||9);});},"
                    + "    listDevices:function(){return pj(n.wolListDevices());},"
                    + "    saveDevice:function(dev){return pj(n.wolSaveDevice(JSON.stringify(dev||{})));},"
                    + "    removeDevice:function(id){return pj(n.wolRemoveDevice(id||''));}"
                    + "  },"
                    + "  db:{"
                    + "    put:function(col,id,doc){return pj(n.dbPut(col||'default',id||'',JSON.stringify(doc||{})));},"
                    + "    get:function(col,id){return pj(n.dbGet(col||'default',id||''));},"
                    + "    query:function(col,kw,limit){return pj(n.dbQuery(col||'default',kw||'',limit||50));},"
                    + "    remove:function(col,id){return pj(n.dbRemove(col||'default',id||''));}"
                    + "  },"
                    + "  security:{"
                    + "    getApiToken:function(){return pAsync(function(){return n.securityGetApiToken();});},"
                    + "    rotateApiToken:function(){return pAsync(function(){return n.securityRotateApiToken();});},"
                    + "    setLanTokenRequired:function(req){return pAsync(function(){return n.securitySetLanTokenRequired(!!req);});},"
                    + "    getPermissions:function(){return pAsync(function(){return n.securityGetPermissions();});},"
                    + "    revokeGrants:function(){return pAsync(function(){return n.securityRevokeGrants();});}"
                    + "  },"
                    + "  compat:{"
                    + "    sdkVersion:'9.3.5',"
                    + "    apiLevel:4,"
                    + "    features:__lfFeatures,"
                    + "    has:function(f){return __lfFeatures.indexOf(f)>=0;},"
                    + "    require:function(minLvl){var ok=(4>=(minLvl||1));return {ok:ok,code:ok?'OK':'ERR_UNSUPPORTED',currentLevel:4,minLevel:minLvl||1,error:ok?'':'当前宿主 SDK 版本过低'};}"
                    + "  },"
                    + "  ipc:{"
                    + "    registerService:function(name,desc,handler){if(typeof handler==='function'){window.LiteFerry.events.on('ipc.call',function(ev){if(ev&&ev.payload&&ev.payload.serviceName===name){try{handler(ev.payload);}catch(e){}}});}return pAsync(function(){return n.ipcRegisterService(name||'',desc||'');});},"
                    + "    listServices:function(){return pAsync(function(){return n.ipcListServices();});},"
                    + "    call:function(targetPluginId,serviceName,payload){return pAsync(function(){return n.ipcCallService(targetPluginId||'',serviceName||'',JSON.stringify(payload||{}));});}"
                    + "  },"
                    + "  transfer:{"
                    + "    create:function(spec){return pAsync(function(){return n.transferCreate(JSON.stringify(spec||{}));});},"
                    + "    pause:function(tid){return pAsync(function(){return n.transferControl(tid||'','pause');});},"
                    + "    resume:function(tid){return pAsync(function(){return n.transferControl(tid||'','resume');});},"
                    + "    cancel:function(tid){return pAsync(function(){return n.transferControl(tid||'','cancel');});},"
                    + "    retry:function(tid){return pAsync(function(){return n.transferControl(tid||'','retry');});},"
                    + "    progress:function(tid){return pAsync(function(){return n.transferProgress(tid||'');});},"
                    + "    verify:function(tid,sha){return callAsync(function(id){n.transferVerifyAsync(id,tid||'',sha||'');});},"
                    + "    setSpeedLimit:function(bps){return pAsync(function(){return n.transferSetSpeedLimit(bps||0);});}"
                    + "  },"
                    + "  sync:{"
                    + "    create:function(spec){return pAsync(function(){return n.syncCreate(JSON.stringify(spec||{}));});},"
                    + "    compare:function(tid){return callAsync(function(id){n.syncCompareAsync(id,tid||'');});},"
                    + "    preview:function(tid){return callAsync(function(id){n.syncCompareAsync(id,tid||'');});},"
                    + "    start:function(tid){return callAsync(function(id){n.syncStartAsync(id,tid||'');});},"
                    + "    pause:function(tid){return pAsync(function(){return n.syncPause(tid||'');});},"
                    + "    history:function(lim){return pAsync(function(){return n.syncHistory(lim||20);});}"
                    + "  },"
                    + "  ui:{"
                    + "    getTheme:function(){return pj(n.getTheme());},"
                    + "    getHostInfo:function(){return pj(n.getHostInfo());},"
                    + "    getPluginMeta:function(){return pj(n.getPluginMeta());},"
                    + "    getLaunchParams:function(){return pj(n.getLaunchParams());},"
                    + "    showQrCard:function(badge,title,url,hint,accent){n.showQrCard(badge||'',title||'',url||'',hint||'',accent||'');},"
                    + "    copyText:function(label,text){n.copyText(label||'',text||'');},"
                    + "    readClipboard:function(){return n.readClipboard();},"
                    + "    readClipboardAsync:function(){return callAsync(function(id){n.readClipboardAsync(id);});},"
                    + "    toast:function(msg){n.toast(msg||'');},"
                    + "    haptic:function(){n.haptic();},"
                    + "    openExternalUrl:function(url){n.openExternalUrl(url||'');},"
                    + "    setTopBar:function(opts){return pAsync(function(){return n.uiSetTopBar(JSON.stringify(opts||{}));});},"
                    + "    setStatusBar:function(opts){return pAsync(function(){return n.uiSetStatusBar(JSON.stringify(opts||{}));});},"
                    + "    setBackgroundColor:function(hex){return pAsync(function(){return n.uiSetBackgroundColor(hex||'');});},"
                    + "    getDesignTokens:function(){return pj(n.uiGetDesignTokens());},"
                    + "    confirm:function(opts){return callAsync(function(id){n.uiConfirmAsync(id,JSON.stringify(opts||{}));});},"
                    + "    prompt:function(opts){return callAsync(function(id){n.uiPromptAsync(id,JSON.stringify(opts||{}));});},"
                    + "    actionSheet:function(opts){return callAsync(function(id){n.uiActionSheetAsync(id,JSON.stringify(opts||{}));});},"
                    + "    close:function(){n.close();}"
                    + "  },"
                    + "  /* v6.0 扁平兼容别名 */"
                    + "  getHostVersion:function(){return n.getHostVersion();},"
                    + "  getNetworkInfo:function(){return n.getNetworkInfo();},"
                    + "  getEngineStatus:function(){return n.getEngineStatus();},"
                    + "  getTheme:function(){return n.getTheme();},"
                    + "  getPluginMeta:function(){return n.getPluginMeta();},"
                    + "  showQrCard:function(b,t,u,h,a){n.showQrCard(b||'',t||'',u||'',h||'',a||'');},"
                    + "  copyText:function(l,t){n.copyText(l||'',t||'');},"
                    + "  toast:function(m){n.toast(m||'');},"
                    + "  openTunnel:function(pt){n.openTunnel(pt||0);},"
                    + "  openBuiltIn:function(id){n.openBuiltIn(id||'');},"
                    + "  close:function(){n.close();}"
                    + "};"
                    + "window.LiteFerry.file=window.LiteFerry.files;"
                    + "window.dispatchEvent(new CustomEvent('liteferry:ready',{detail:window.LiteFerry.ui.getTheme()}));"
                    + "if(typeof window.onLiteFerryReady==='function'&&!window.__lfBooted){window.__lfBooted=true;try{window.onLiteFerryReady(window.LiteFerry);}catch(e){}}"
                    + "})();";
    }

    private void resolveJsAsync(final String cbId, final boolean ok, final String jsonPayload) {
        if (webView == null || isFinishing()) return;
        runOnUiThread(() -> {
            if (webView == null || isFinishing()) return;
            String escaped = JSONObject.quote(jsonPayload != null ? jsonPayload : "{}");
            String js = "window.__lfResolve && window.__lfResolve(" + JSONObject.quote(cbId) + "," + (ok ? "true" : "false") + "," + escaped + ");";
            if (Build.VERSION.SDK_INT >= 19) {
                webView.evaluateJavascript(js, null);
            } else {
                webView.loadUrl("javascript:" + js);
            }
        });
    }

    private void handleBackAction() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        finishOrReturnHome();
    }

    private void finishOrReturnHome() {
        if (isTaskRoot()) {
            Intent i = new Intent(this, LauncherActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
            finish();
        } else {
            PredictiveBackHelper.finishWithPop(this);
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (predictiveBackHelper != null && predictiveBackHelper.onDispatchTouchEvent(ev)) {
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public void onBackPressed() {
        handleBackAction();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILE) {
            final String cbId = pendingPickCallbackId;
            pendingPickCallbackId = null;
            if (cbId == null) return;
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                resolveJsAsync(cbId, true, "{\"ok\":false,\"cancelled\":true}");
                return;
            }
            final Uri uri = data.getData();
            asyncPool.execute(() -> resolveJsAsync(cbId, true, bridge.importPickedUriJson(uri)));
        }
    }

    @Override
    protected void onDestroy() {
        pageReady = false;
        if (eventBusDisposer != null) {
            eventBusDisposer.run();
            eventBusDisposer = null;
        }
        asyncPool.shutdownNow();
        if (predictiveBackHelper != null) predictiveBackHelper.cleanup();
        if (webView != null) {
            try {
                webView.removeJavascriptInterface("_LiteFerryNative");
                webView.destroy();
            } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }

    private int getStatusBarHeight() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return resId > 0 ? getResources().getDimensionPixelSize(resId) : 0;
    }

    public class NativeBridge {
        @JavascriptInterface public String getHostVersion() { return bridge.getHostVersion(); }
        @JavascriptInterface public String getHostInfo() { return bridge.getHostInfoJson(); }
        @JavascriptInterface public String getNetworkInfo() { return bridge.getNetworkInfoJson(); }
        @JavascriptInterface public String getEngineStatus() { return bridge.getEngineStatusJson(); }
        @JavascriptInterface public String getTheme() { return bridge.getThemeJson(); }

        @JavascriptInterface
        public String getPluginMeta() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", plugin.id);
                obj.put("name", plugin.name);
                obj.put("version", plugin.version);
                obj.put("author", plugin.author);
                obj.put("span", plugin.cardSpec.span.key);
                obj.put("surfaceStyle", plugin.cardSpec.surfaceStyle.key);
                JSONArray inj = new JSONArray();
                for (String s : plugin.injectServices) inj.put(s);
                obj.put("inject", inj);
                JSONArray hks = new JSONArray();
                for (String s : plugin.hookEvents) hks.put(s);
                obj.put("hooks", hks);
                obj.put("hasConfigSchema", plugin.hasConfigSchema());
                obj.put("hasHttpRoute", plugin.hasHttpRoute());
            } catch (Throwable ignored) {}
            return obj.toString();
        }

        @JavascriptInterface
        public String getLaunchParams() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("slotAction", slotAction != null ? slotAction : "");
            } catch (Throwable ignored) {}
            return obj.toString();
        }

        // Engine controls
        @JavascriptInterface public String setFastTransferEnabled(boolean enable) { return bridge.setFastTransferEnabled(enable); }
        @JavascriptInterface public String setPocketNasEnabled(boolean enable) { return bridge.setPocketNasEnabled(enable); }
        @JavascriptInterface public void openTunnel(int port) { bridge.openTunnelForPort(PluginHostActivity.this, port); }
        @JavascriptInterface public void openBuiltIn(String pluginId) { bridge.openBuiltInPlugin(PluginHostActivity.this, pluginId); }

        // Async Network
        @JavascriptInterface
        public void checkPortAsync(final String cbId, final String host, final int port, final int timeoutMs) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, bridge.checkTcpPortJson(host, port, timeoutMs)));
        }

        @JavascriptInterface
        public void scanSubnetPortsAsync(final String cbId, final int port, final int timeoutMs) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, bridge.scanSubnetPortsJson(port, timeoutMs)));
        }

        @JavascriptInterface
        public void httpFetchAsync(final String cbId, final String url, final String method, final String headersJson, final String body) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, bridge.httpFetchJson(url, method, headersJson, body)));
        }

        // Shared Files
        @JavascriptInterface public String getSharedStorageInfo() { return bridge.getSharedStorageInfoJson(); }
        @JavascriptInterface public String listSharedFiles(String subPath) { return bridge.listSharedFilesJson(subPath); }
        @JavascriptInterface public String readSharedText(String relPath) { return bridge.readSharedTextJson(relPath); }
        @JavascriptInterface public String writeSharedText(String relPath, String content) { return bridge.writeSharedTextJson(relPath, content); }
        @JavascriptInterface public String deleteSharedFile(String relPath) { return bridge.deleteSharedFileJson(relPath); }
        @JavascriptInterface public String mkdirShared(String relPath) { return bridge.mkdirSharedJson(relPath); }
        @JavascriptInterface public String renameShared(String relPath, String newName) { return bridge.renameSharedJson(relPath, newName); }


        // v8.0 Shared Files Pro
        @JavascriptInterface public String moveShared(String src, String dst) { return bridge.moveSharedJson(src, dst); }
        @JavascriptInterface public String copyShared(String src, String dst) { return bridge.copySharedJson(src, dst); }
        @JavascriptInterface public String shareSharedFile(String relPath) { return bridge.shareSharedFileJson(PluginHostActivity.this, relPath); }
        @JavascriptInterface public void zipSharedAsync(final String cbId, final String pathsJson, final String outZip) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, bridge.zipSharedJson(pathsJson, outZip)));
        }
        @JavascriptInterface public void unzipSharedAsync(final String cbId, final String zipRel, final String outDir) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, bridge.unzipSharedJson(zipRel, outDir)));
        }
        @JavascriptInterface public void pickAndImportAsync(final String cbId) {
            runOnUiThread(() -> {
                try {
                    pendingPickCallbackId = cbId;
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                    startActivityForResult(intent, REQ_PICK_FILE);
                } catch (Throwable t) {
                    pendingPickCallbackId = null;
                    resolveJsAsync(cbId, true, "{\"ok\":false,\"error\":" + JSONObject.quote(String.valueOf(t.getMessage())) + "}");
                }
            });
        }

        // v8.0 Background Automation Engine
        @JavascriptInterface public String automationList() { return PluginAutomationEngine.getInstance(PluginHostActivity.this).listRulesJson(); }
        @JavascriptInterface public String automationUpsert(String ruleJson) { if (!PluginSecurityManager.hasDeclaredScope(plugin, "automation")) return PluginSecurityManager.permissionDeniedJson("automation"); return PluginAutomationEngine.getInstance(PluginHostActivity.this).upsertRuleJson(plugin.id, ruleJson); }
        @JavascriptInterface public String automationToggle(String id, boolean enabled) { return PluginAutomationEngine.getInstance(PluginHostActivity.this).toggleRuleJson(id, enabled); }
        @JavascriptInterface public String automationRemove(String id) { return PluginAutomationEngine.getInstance(PluginHostActivity.this).removeRuleJson(id); }
        @JavascriptInterface public String automationLogs(int limit) { return PluginAutomationEngine.getInstance(PluginHostActivity.this).getLogsJson(limit); }

        // v8.0 Native System & Hardware
        @JavascriptInterface public String systemNotify(String title, String body) { return bridge.notifySystemJson(title, body); }
        @JavascriptInterface public String systemGetDeviceStats() { return bridge.getDeviceStatsJson(); }
        @JavascriptInterface public void systemVibrate(long ms) { bridge.vibrateDevice(ms); }
        @JavascriptInterface public void systemShareText(String title, String text) { bridge.shareText(PluginHostActivity.this, title, text); }
        @JavascriptInterface public void systemSetKeepScreenOn(final boolean enable) {
            runOnUiThread(() -> {
                if (getWindow() == null) return;
                if (enable) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }


        private boolean checkScopeOrReject(String cbId, String scope) {
            if (PluginSecurityManager.hasDeclaredScope(plugin, scope)) return true;
            resolveJsAsync(cbId, true, PluginSecurityManager.permissionDeniedJson(scope));
            return false;
        }

        // v9.0 / v9.3 P0 Shizuku / Root 无线玩机反控（声明权限校验 + 交互式敏感授权）
        @JavascriptInterface public String shizukuGetStatus() { return PluginShizukuEngine.getStatusJson(PluginHostActivity.this); }
        @JavascriptInterface public void shizukuRequestPermission() { PluginShizukuEngine.requestShizukuPermission(PluginHostActivity.this, REQ_SHIZUKU_PERM); }
        @JavascriptInterface public void shizukuExecAsync(final String cbId, final String cmd) {
            if (!checkScopeOrReject(cbId, "shizuku")) return;
            PluginSecurityManager.requestSensitiveConsent(PluginHostActivity.this, plugin, "shell_exec",
                    "执行 Shell 命令", "命令：" + (cmd != null && cmd.length() > 60 ? cmd.substring(0, 60) + "..." : cmd), granted -> {
                if (!granted) { resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_USER_CANCELLED, "用户拒绝执行 Shell 命令")); return; }
                asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginShizukuEngine.execCommandJson(PluginHostActivity.this, cmd)));
            });
        }
        @JavascriptInterface public void shizukuScreenshotAsync(final String cbId) {
            if (!checkScopeOrReject(cbId, "shizuku")) return;
            PluginSecurityManager.requestSensitiveConsent(PluginHostActivity.this, plugin, "screenshot",
                    "截取手机屏幕", "将捕获当前屏幕画面并保存至共享目录", granted -> {
                if (!granted) { resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_USER_CANCELLED, "用户拒绝截屏授权")); return; }
                asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginShizukuEngine.captureScreenshotJson(PluginHostActivity.this)));
            });
        }
        @JavascriptInterface public void shizukuInputTextAsync(final String cbId, final String text) {
            if (!checkScopeOrReject(cbId, "shizuku")) return;
            PluginSecurityManager.requestSensitiveConsent(PluginHostActivity.this, plugin, "input_control",
                    "远程模拟输入", "向当前屏幕注入文本输入", granted -> {
                if (!granted) { resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_USER_CANCELLED, "用户拒绝远程输入授权")); return; }
                asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginShizukuEngine.inputTextJson(PluginHostActivity.this, text)));
            });
        }
        @JavascriptInterface public void shizukuKeyEventAsync(final String cbId, final int code) {
            if (!checkScopeOrReject(cbId, "shizuku")) return;
            PluginSecurityManager.requestSensitiveConsent(PluginHostActivity.this, plugin, "input_control",
                    "远程按键控制", "模拟系统按键事件（KeyCode: " + code + "）", granted -> {
                if (!granted) { resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_USER_CANCELLED, "用户拒绝远程按键授权")); return; }
                asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginShizukuEngine.keyEventJson(PluginHostActivity.this, code)));
            });
        }
        @JavascriptInterface public void shizukuTapAsync(final String cbId, final int x, final int y) {
            if (!checkScopeOrReject(cbId, "shizuku")) return;
            PluginSecurityManager.requestSensitiveConsent(PluginHostActivity.this, plugin, "input_control",
                    "远程点击屏幕", "模拟点击屏幕坐标 (" + x + ", " + y + ")", granted -> {
                if (!granted) { resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_USER_CANCELLED, "用户拒绝远程点击授权")); return; }
                asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginShizukuEngine.tapJson(PluginHostActivity.this, x, y)));
            });
        }

        // v9.0 已安装应用管理 & 免 Root 一键提取 APK
        @JavascriptInterface public void appsListAsync(final String cbId, final boolean includeSystem) {
            if (!checkScopeOrReject(cbId, "apps")) return;
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginDeviceMediaEngine.listInstalledAppsJson(PluginHostActivity.this, includeSystem)));
        }
        @JavascriptInterface public void appsExtractApkAsync(final String cbId, final String packageName) {
            if (!checkScopeOrReject(cbId, "apps")) return;
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginDeviceMediaEngine.extractApkJson(PluginHostActivity.this, packageName)));
        }

        // v9.0 手机真实相册/媒体库免拷贝直出
        @JavascriptInterface public void mediaListGalleryAsync(final String cbId, final String type, final int limit) {
            if (!checkScopeOrReject(cbId, "media")) return;
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginDeviceMediaEngine.listGalleryJson(PluginHostActivity.this, plugin.id, type, limit)));
        }

        // v9.0 Wake-on-LAN 远程唤醒电脑
        @JavascriptInterface public void wolWakeAsync(final String cbId, final String mac, final String broadcast, final int port) {
            if (!checkScopeOrReject(cbId, "wol")) return;
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginDbEngine.sendMagicPacketJson(PluginHostActivity.this, mac, broadcast, port)));
        }
        @JavascriptInterface public String wolListDevices() { return PluginDbEngine.getInstance(PluginHostActivity.this).listWolDevicesJson(); }
        @JavascriptInterface public String wolSaveDevice(String devJson) { return PluginDbEngine.getInstance(PluginHostActivity.this).saveWolDeviceJson(devJson); }
        @JavascriptInterface public String wolRemoveDevice(String id) { return PluginDbEngine.getInstance(PluginHostActivity.this).removeWolDeviceJson(id); }

        // v9.0 插件结构化 SQLite 文档数据库
        @JavascriptInterface public String dbPut(String col, String id, String docJson) { return PluginDbEngine.getInstance(PluginHostActivity.this).putDocJson(plugin.id, col, id, docJson); }
        @JavascriptInterface public String dbGet(String col, String id) { return PluginDbEngine.getInstance(PluginHostActivity.this).getDocJson(plugin.id, col, id); }
        @JavascriptInterface public String dbQuery(String col, String kw, int limit) { return PluginDbEngine.getInstance(PluginHostActivity.this).queryDocsJson(plugin.id, col, kw, limit); }
        @JavascriptInterface public String dbRemove(String col, String id) { return PluginDbEngine.getInstance(PluginHostActivity.this).removeDocJson(plugin.id, col, id); }


        // v9.1 File Pro APIs (file.*)
        @JavascriptInterface public void fileHashAsync(final String cbId, final String path, final String algo) {
            if (!checkScopeOrReject(cbId, "files")) return;
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginFileProEngine.hashJson(PluginHostActivity.this, path, algo)));
        }
        @JavascriptInterface public void fileCompareAsync(final String cbId, final String a, final String b) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginFileProEngine.compareJson(PluginHostActivity.this, a, b)));
        }
        @JavascriptInterface public void fileDuplicateAsync(final String cbId, final String dir) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginFileProEngine.duplicateJson(PluginHostActivity.this, dir)));
        }
        @JavascriptInterface public void fileBatchRenameAsync(final String cbId, final String itemsJson) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginFileProEngine.batchRenameJson(PluginHostActivity.this, itemsJson)));
        }
        @JavascriptInterface public void fileBatchMoveAsync(final String cbId, final String pathsJson, final String targetDir) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginFileProEngine.batchMoveJson(PluginHostActivity.this, pathsJson, targetDir)));
        }
        @JavascriptInterface public void fileBatchDeleteAsync(final String cbId, final String pathsJson) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginFileProEngine.batchDeleteJson(PluginHostActivity.this, pathsJson)));
        }
        @JavascriptInterface public String fileMetadata(String path) { return PluginFileProEngine.metadataJson(PluginHostActivity.this, path); }
        @JavascriptInterface public void fileThumbnailAsync(final String cbId, final String path, final int max) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginFileProEngine.thumbnailJson(PluginHostActivity.this, path, max)));
        }
        @JavascriptInterface public String fileWatch(String dir) { return PluginFileProEngine.watchJson(PluginHostActivity.this, dir); }
        @JavascriptInterface public String fileUnwatch() { return PluginFileProEngine.unwatchJson(); }
        @JavascriptInterface public void fileTextSearchAsync(final String cbId, final String dir, final String kw, final int max) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginFileProEngine.textSearchJson(PluginHostActivity.this, dir, kw, max)));
        }

        // v9.1 HTTP & Network Diagnostics (http.* / network.*)
        @JavascriptInterface public void httpRequestAsync(final String cbId, final String url, final String method, final String hdrs, final String body, final int to) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).httpRequestJson(url, method, hdrs, body, to)));
        }
        @JavascriptInterface public void httpDownloadAsync(final String cbId, final String url, final String path, final String hdrs) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).httpDownloadJson(url, path, hdrs)));
        }
        @JavascriptInterface public void httpUploadAsync(final String cbId, final String url, final String path, final String field, final String hdrs) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).httpUploadJson(url, path, field, hdrs)));
        }
        @JavascriptInterface public void httpBatchAsync(final String cbId, final String reqsJson) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).httpBatchJson(reqsJson)));
        }
        @JavascriptInterface public void netPingAsync(final String cbId, final String host, final int to) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).pingJson(host, to)));
        }
        @JavascriptInterface public void netDnsAsync(final String cbId, final String domain) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).dnsJson(domain)));
        }
        @JavascriptInterface public void netSpeedTestAsync(final String cbId, final String url) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).speedTestJson(url)));
        }
        @JavascriptInterface public void netPublicIpAsync(final String cbId) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).publicIpJson()));
        }
        @JavascriptInterface public String netMonitor() { return PluginNetTransferEngine.getInstance(PluginHostActivity.this).monitorJson(); }

        // v9.1 Managed Transfer Queue (transfer.*)
        @JavascriptInterface public String transferCreate(String specJson) { if (!PluginSecurityManager.hasDeclaredScope(plugin, "transfer")) return PluginSecurityManager.permissionDeniedJson("transfer"); return PluginNetTransferEngine.getInstance(PluginHostActivity.this).createTransferJson(specJson); }
        @JavascriptInterface public String transferControl(String tid, String act) { return PluginNetTransferEngine.getInstance(PluginHostActivity.this).controlTransferJson(tid, act); }
        @JavascriptInterface public String transferProgress(String tid) { return PluginNetTransferEngine.getInstance(PluginHostActivity.this).progressTransferJson(tid); }
        @JavascriptInterface public void transferVerifyAsync(final String cbId, final String tid, final String sha) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).verifyTransferJson(tid, sha)));
        }
        @JavascriptInterface public String transferSetSpeedLimit(long bps) { return PluginNetTransferEngine.getInstance(PluginHostActivity.this).setSpeedLimitJson(bps); }

        // v9.1 Sync & Remote Storage Providers (sync.* / storage.*)
        @JavascriptInterface public String syncCreate(String specJson) { if (!PluginSecurityManager.hasDeclaredScope(plugin, "sync")) return PluginSecurityManager.permissionDeniedJson("sync"); return PluginSyncStorageEngine.getInstance(PluginHostActivity.this).createSyncJson(specJson); }
        @JavascriptInterface public void syncCompareAsync(final String cbId, final String tid) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginSyncStorageEngine.getInstance(PluginHostActivity.this).compareOrPreviewJson(tid)));
        }
        @JavascriptInterface public void syncStartAsync(final String cbId, final String tid) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginSyncStorageEngine.getInstance(PluginHostActivity.this).startSyncJson(tid)));
        }
        @JavascriptInterface public String syncPause(String tid) { return PluginSyncStorageEngine.getInstance(PluginHostActivity.this).pauseSyncJson(tid); }
        @JavascriptInterface public String syncHistory(int lim) { return PluginSyncStorageEngine.getInstance(PluginHostActivity.this).historySyncJson(lim); }
        @JavascriptInterface public String storageProviders() { return PluginSyncStorageEngine.getInstance(PluginHostActivity.this).listProvidersJson(); }
        @JavascriptInterface public String storageRegisterProvider(String specJson) { return PluginSyncStorageEngine.getInstance(PluginHostActivity.this).registerProviderJson(specJson); }
        @JavascriptInterface public void storageConnectAsync(final String cbId, final String cfgJson) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginSyncStorageEngine.getInstance(PluginHostActivity.this).connectStorageJson(cfgJson)));
        }
        @JavascriptInterface public String storageDisconnect(String cid) { return PluginSyncStorageEngine.getInstance(PluginHostActivity.this).disconnectStorageJson(cid); }
        @JavascriptInterface public void storageSearchAsync(final String cbId, final String cid, final String kw) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginSyncStorageEngine.getInstance(PluginHostActivity.this).searchStorageJson(cid, kw)));
        }
        @JavascriptInterface public String storageQuota(String cid) { return PluginSyncStorageEngine.getInstance(PluginHostActivity.this).quotaStorageJson(cid); }


        // v9.2 Detailed Interfaces & Native Confirmation for Destructive Batch Delete
        @JavascriptInterface public void netGetInterfacesAsync(final String cbId) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginNetTransferEngine.getInstance(PluginHostActivity.this).getInterfacesJson()));
        }
        @JavascriptInterface public void fileBatchDeleteConfirmedAsync(final String cbId, final String pathsJson, final boolean skipConfirm) {
            if (!checkScopeOrReject(cbId, "files")) return;
            if (skipConfirm) {
                asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginFileProEngine.batchDeleteJson(PluginHostActivity.this, pathsJson)));
                return;
            }
            int count = 0;
            try { count = new JSONArray(pathsJson != null ? pathsJson : "[]").length(); } catch (Throwable ignored) {}
            final int total = count;
            if (total <= 0) {
                resolveJsAsync(cbId, true, "{\"ok\":false,\"error\":\"未选择任何待删除文件\"}");
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing()) {
                    resolveJsAsync(cbId, true, "{\"ok\":false,\"cancelled\":true,\"error\":\"页面已关闭\"}");
                    return;
                }
                new AlertDialog.Builder(PluginHostActivity.this)
                        .setTitle("确认批量删除")
                        .setMessage("插件「" + plugin.name + "」请求永久删除共享目录中的 " + total + " 个文件/目录，此操作不可撤销，是否继续？")
                        .setNegativeButton("取消", (d, w) -> resolveJsAsync(cbId, true, "{\"ok\":false,\"cancelled\":true,\"error\":\"用户取消了批量删除\"}"))
                        .setPositiveButton("确认删除", (d, w) -> asyncPool.execute(() ->
                                resolveJsAsync(cbId, true, PluginFileProEngine.batchDeleteJson(PluginHostActivity.this, pathsJson))))
                        .setOnCancelListener(d -> resolveJsAsync(cbId, true, "{\"ok\":false,\"cancelled\":true,\"error\":\"用户取消了批量删除\"}"))
                        .show();
            });
        }

        // Shared Notes
        @JavascriptInterface public String listNotes() { return bridge.listNotesJson(); }
        @JavascriptInterface public String upsertNote(String id, String title, String content) { return bridge.upsertNoteJson(id, title, content); }
        @JavascriptInterface public String deleteNote(String id) { return bridge.deleteNoteJson(id); }

        // Plugin KV Storage
        @JavascriptInterface public String kvGet(String key, String def) { return bridge.kvGet(plugin.id, key, def); }
        @JavascriptInterface public void kvSet(String key, String val) { bridge.kvSet(plugin.id, key, val); }
        @JavascriptInterface public void kvRemove(String key) { bridge.kvRemove(plugin.id, key); }
        @JavascriptInterface public String kvGetAll() { return bridge.kvGetAllJson(plugin.id); }
        @JavascriptInterface public void kvClear() { bridge.kvClear(plugin.id); }

        // v7.0 Declarative Config
        @JavascriptInterface public String configGetAll() { return pluginManager.getPluginConfigJson(plugin).toString(); }

        @JavascriptInterface
        public String configSet(String key, String wrappedJson) {
            try {
                JSONObject w = new JSONObject(wrappedJson != null ? wrappedJson : "{}");
                Object val = w.opt("v");
                pluginManager.setPluginConfigKey(plugin, key, val != null ? val : "");
                return pluginManager.getPluginConfigJson(plugin).toString();
            } catch (Throwable e) {
                return pluginManager.getPluginConfigJson(plugin).toString();
            }
        }

        @JavascriptInterface
        public String configReset() {
            pluginManager.resetPluginConfig(plugin.id);
            return pluginManager.getPluginConfigJson(plugin).toString();
        }

        // v7.0 Event Bus Waterfall
        @JavascriptInterface
        public String eventsHistory(int limit) {
            return PluginEventBus.getInstance().getHistoryJson(limit).toString();
        }

        @JavascriptInterface
        public String eventsEmit(String name, String payloadJson) {
            try {
                JSONObject p = new JSONObject(payloadJson != null && !payloadJson.isEmpty() ? payloadJson : "{}");
                PluginEventBus.EventRecord rec = PluginEventBus.getInstance().emit(name, plugin.id, p);
                return rec != null ? rec.toJson().toString() : "{}";
            } catch (Throwable e) {
                return "{}";
            }
        }

        // v7.0 LAN HTTP Route Mount & Service Registry
        @JavascriptInterface public String httpGetMountInfo() { return pluginManager.getHttpMountInfoJson(plugin).toString(); }
        @JavascriptInterface public String servicesGetRegistry() { return pluginManager.getServiceRegistryStatusJson().toString(); }

        // UI & Share
        @JavascriptInterface
        public void showQrCard(String badge, String title, String url, String hint, String accentHex) {
            int accent = PluginCardSpec.parseColorSafe(accentHex, plugin.cardSpec.accentColor);
            bridge.showQrCard(PluginHostActivity.this, badge, title, url, hint, accent);
        }

        @JavascriptInterface public void copyText(String label, String text) { runOnUiThread(() -> bridge.copyText(label, text)); }
        @JavascriptInterface public String readClipboard() { return bridge.readClipboardText(); }
        @JavascriptInterface public void readClipboardAsync(final String cbId) {
            if (!checkScopeOrReject(cbId, "clipboard")) return;
            PluginSecurityManager.requestSensitiveConsent(PluginHostActivity.this, plugin, "clipboard_read",
                    "读取系统剪贴板", "读取当前剪贴板中的文本内容", granted -> {
                if (!granted) { resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_USER_CANCELLED, "用户拒绝读取剪贴板")); return; }
                JSONObject o = new JSONObject();
                try { o.put("ok", true); o.put("code", "OK"); o.put("text", bridge.readClipboardText()); } catch (Throwable ignored) {}
                resolveJsAsync(cbId, true, o.toString());
            });
        }

        // v9.3 P0 安全管理 API (LiteFerry.security.*)
        @JavascriptInterface public String securityGetApiToken() {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", true); o.put("code", "OK");
                o.put("token", PluginSecurityManager.getOrCreateApiToken(PluginHostActivity.this));
                o.put("lanTokenRequired", PluginSecurityManager.isLanTokenRequired(PluginHostActivity.this));
            } catch (Throwable ignored) {}
            return o.toString();
        }
        @JavascriptInterface public String securityRotateApiToken() {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", true); o.put("code", "OK");
                o.put("token", PluginSecurityManager.rotateApiToken(PluginHostActivity.this));
            } catch (Throwable ignored) {}
            return o.toString();
        }
        @JavascriptInterface public String securitySetLanTokenRequired(boolean required) {
            PluginSecurityManager.setLanTokenRequired(PluginHostActivity.this, required);
            JSONObject o = new JSONObject();
            try { o.put("ok", true); o.put("code", "OK"); o.put("lanTokenRequired", required); } catch (Throwable ignored) {}
            return o.toString();
        }
        @JavascriptInterface public String securityGetPermissions() {
            JSONObject o = new JSONObject();
            try {
                JSONArray declared = new JSONArray();
                if (plugin.injectServices != null) {
                    for (String sc : plugin.injectServices) {
                        declared.put(new JSONObject().put("scope", sc).put("tier", PluginSecurityManager.getTierForScope(sc)));
                    }
                }
                o.put("ok", true); o.put("code", "OK");
                o.put("declared", declared);
                o.put("permanentGrants", PluginSecurityManager.listGrantsForPlugin(PluginHostActivity.this, plugin.id));
                o.put("lanTokenRequired", PluginSecurityManager.isLanTokenRequired(PluginHostActivity.this));
            } catch (Throwable ignored) {}
            return o.toString();
        }
        @JavascriptInterface public String securityRevokeGrants() {
            PluginSecurityManager.revokeAllGrants(PluginHostActivity.this, plugin.id);
            JSONObject o = new JSONObject();
            try { o.put("ok", true); o.put("code", "OK"); } catch (Throwable ignored) {}
            return o.toString();
        }

        // v9.3 P2 多目录/递归监听 + WebDAV 操作 + 插件间 IPC 服务调用
        @JavascriptInterface public String fileWatchRecursive(String dir, boolean recursive) {
            if (!PluginSecurityManager.hasDeclaredScope(plugin, "files")) {
                return PluginSecurityManager.permissionDeniedJson("files");
            }
            return PluginFileProEngine.watchJson(PluginHostActivity.this, dir, recursive);
        }
        @JavascriptInterface public void storageWebdavListAsync(final String cbId, final String cid, final String remotePath) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginSyncStorageEngine.getInstance(PluginHostActivity.this).webdavListJson(cid, remotePath)));
        }
        @JavascriptInterface public void storageWebdavTransferAsync(final String cbId, final String cid, final String action, final String remotePath, final String localPath) {
            asyncPool.execute(() -> resolveJsAsync(cbId, true, PluginSyncStorageEngine.getInstance(PluginHostActivity.this).webdavTransferJson(cid, action, remotePath, localPath)));
        }
        @JavascriptInterface public String ipcRegisterService(String serviceName, String desc) {
            JSONObject o = new JSONObject();
            try {
                if (serviceName == null || serviceName.trim().isEmpty()) {
                    return PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INVALID_ARGS, "服务名不能为空");
                }
                String key = plugin.id + ":" + serviceName.trim();
                JSONObject spec = new JSONObject();
                spec.put("key", key);
                spec.put("pluginId", plugin.id);
                spec.put("pluginName", plugin.name);
                spec.put("serviceName", serviceName.trim());
                spec.put("description", desc != null ? desc : "");
                spec.put("registeredAt", System.currentTimeMillis());
                IPC_SERVICES.put(key, spec);
                o.put("ok", true); o.put("code", "OK"); o.put("service", spec);
            } catch (Throwable t) {
                return PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INTERNAL, t.getMessage());
            }
            return o.toString();
        }
        @JavascriptInterface public String ipcListServices() {
            JSONObject o = new JSONObject();
            JSONArray arr = new JSONArray();
            for (JSONObject sObj : IPC_SERVICES.values()) arr.put(sObj);
            try { o.put("ok", true); o.put("code", "OK"); o.put("services", arr); } catch (Throwable ignored) {}
            return o.toString();
        }
        @JavascriptInterface public String ipcCallService(String targetPluginId, String serviceName, String payloadJson) {
            JSONObject o = new JSONObject();
            try {
                String reqId = "ipc_" + System.currentTimeMillis();
                JSONObject ev = new JSONObject();
                ev.put("requestId", reqId);
                ev.put("fromPluginId", plugin.id);
                ev.put("targetPluginId", targetPluginId != null ? targetPluginId : "*");
                ev.put("serviceName", serviceName != null ? serviceName : "");
                ev.put("payload", new JSONObject(payloadJson != null && !payloadJson.isEmpty() ? payloadJson : "{}"));
                PluginEventBus.getInstance().emit("ipc.call", plugin.id, ev);
                o.put("ok", true); o.put("code", "OK"); o.put("requestId", reqId); o.put("dispatched", true);
            } catch (Throwable t) {
                return PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INTERNAL, t.getMessage());
            }
            return o.toString();
        }
        @JavascriptInterface public void toast(String message) { runOnUiThread(() -> bridge.showToast(message)); }
        @JavascriptInterface public void haptic() {
            runOnUiThread(() -> {
                if (webView != null) {
                    try { webView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                }
            });
        }
        @JavascriptInterface public void openExternalUrl(String url) { bridge.openExternalUrl(PluginHostActivity.this, url); }
        // v9.3.2 高级 UI 美化、沉浸式顶栏/状态栏、原生交互弹窗与首页卡片动态换肤 API
        @JavascriptInterface public String uiSetTopBar(String optsJson) {
            try {
                JSONObject o = new JSONObject(optsJson != null && !optsJson.isEmpty() ? optsJson : "{}");
                runOnUiThread(() -> {
                    if (topBarWrapView == null || contentWrapView == null) return;
                    if (o.has("visible")) {
                        boolean vis = o.optBoolean("visible", true);
                        topBarWrapView.setVisibility(vis ? View.VISIBLE : View.GONE);
                        int padTop = vis ? (cachedStatusBarH + (int) (74 * cachedDp)) : (o.optBoolean("safeAreaTop", false) ? cachedStatusBarH : 0);
                        contentWrapView.setPadding(0, padTop, 0, 0);
                    }
                    if (o.has("title") && topBarTitleView != null) {
                        topBarTitleView.setText(o.optString("title", plugin.name));
                    }
                    if (o.has("textColor") && topBarTitleView != null) {
                        int tc = PluginCardSpec.parseColorSafe(o.optString("textColor", ""), 0);
                        if (tc != 0) topBarTitleView.setTextColor(tc);
                    }
                    if (o.has("bgColor")) {
                        int bg = PluginCardSpec.parseColorSafe(o.optString("bgColor", ""), 0);
                        if (bg != 0) {
                            ThemeManager.Palette pal = ThemeManager.getPalette(PluginHostActivity.this);
                            topBarWrapView.setBackground(ThemeManager.makeRoundedBg(PluginHostActivity.this, bg, pal.cardBorder, 999f, 1));
                        }
                    }
                    if (o.has("actionText") && topBarActionView != null) {
                        String act = o.optString("actionText", "").trim();
                        if (act.isEmpty()) {
                            customTopBarAction = false;
                            topBarActionView.setText("刷新");
                        } else {
                            customTopBarAction = true;
                            topBarActionView.setText(act);
                        }
                    }
                });
                return "{\"ok\":true,\"code\":\"OK\"}";
            } catch (Throwable t) {
                return PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INVALID_ARGS, t.getMessage());
            }
        }

        @JavascriptInterface public String uiSetStatusBar(String optsJson) {
            try {
                JSONObject o = new JSONObject(optsJson != null && !optsJson.isEmpty() ? optsJson : "{}");
                runOnUiThread(() -> {
                    if (getWindow() == null || Build.VERSION.SDK_INT < 21) return;
                    if (o.has("color")) {
                        int c = PluginCardSpec.parseColorSafe(o.optString("color", ""), Color.TRANSPARENT);
                        getWindow().setStatusBarColor(c);
                    }
                    if (o.has("navColor")) {
                        int nc = PluginCardSpec.parseColorSafe(o.optString("navColor", ""), Color.TRANSPARENT);
                        getWindow().setNavigationBarColor(nc);
                    }
                    if (o.has("lightIcons") && Build.VERSION.SDK_INT >= 23) {
                        boolean light = o.optBoolean("lightIcons", false);
                        View decor = getWindow().getDecorView();
                        int flags = decor.getSystemUiVisibility();
                        if (light) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        decor.setSystemUiVisibility(flags);
                    }
                });
                return "{\"ok\":true,\"code\":\"OK\"}";
            } catch (Throwable t) {
                return PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INVALID_ARGS, t.getMessage());
            }
        }

        @JavascriptInterface public String uiSetBackgroundColor(String hex) {
            int c = PluginCardSpec.parseColorSafe(hex, 0);
            if (c == 0) return PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INVALID_ARGS, "无效的十六进制颜色值");
            runOnUiThread(() -> {
                if (rootWrap != null) rootWrap.setBackgroundColor(c);
                if (webView != null) webView.setBackgroundColor(c);
            });
            return "{\"ok\":true,\"code\":\"OK\"}";
        }

        @JavascriptInterface public String uiGetDesignTokens() {
            JSONObject o = new JSONObject();
            try {
                ThemeManager.Palette pal = ThemeManager.getPalette(PluginHostActivity.this);
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                JSONObject colors = new JSONObject();
                colors.put("bg", DefaultHostTransportBridge.toHex(pal.bg));
                colors.put("card", DefaultHostTransportBridge.toHex(pal.card));
                colors.put("border", DefaultHostTransportBridge.toHex(pal.cardBorder));
                colors.put("text", DefaultHostTransportBridge.toHex(pal.textPrimary));
                colors.put("sub", DefaultHostTransportBridge.toHex(pal.textSecondary));
                colors.put("accent", DefaultHostTransportBridge.toHex(pal.accent));
                colors.put("pill", DefaultHostTransportBridge.toHex(pal.pillBg));
                colors.put("heroBg", DefaultHostTransportBridge.toHex(pal.heroBg));
                o.put("ok", true); o.put("code", "OK");
                o.put("isDark", pal.isDark);
                o.put("density", dm.density);
                o.put("screenWidthPx", dm.widthPixels);
                o.put("screenHeightPx", dm.heightPixels);
                o.put("statusBarHeightDp", Math.round(cachedStatusBarH / Math.max(1f, cachedDp)));
                o.put("topBarHeightDp", Math.round(cachedStatusBarH / Math.max(1f, cachedDp)) + 74);
                o.put("cardRadiusDp", (int) ThemeManager.getCardRadiusDp(PluginHostActivity.this));
                o.put("colors", colors);
            } catch (Throwable ignored) {}
            return o.toString();
        }

        @JavascriptInterface public void uiConfirmAsync(final String cbId, final String optsJson) {
            runOnUiThread(() -> {
                if (isFinishing()) { resolveJsAsync(cbId, true, "{\"ok\":false,\"code\":\"ERR_USER_CANCELLED\",\"confirmed\":false}"); return; }
                try {
                    JSONObject o = new JSONObject(optsJson != null && !optsJson.isEmpty() ? optsJson : "{}");
                    new AlertDialog.Builder(PluginHostActivity.this)
                            .setTitle(o.optString("title", "确认操作"))
                            .setMessage(o.optString("message", ""))
                            .setNegativeButton(o.optString("cancelText", "取消"), (d, w) -> resolveJsAsync(cbId, true, "{\"ok\":true,\"code\":\"OK\",\"confirmed\":false}"))
                            .setPositiveButton(o.optString("confirmText", "确定"), (d, w) -> resolveJsAsync(cbId, true, "{\"ok\":true,\"code\":\"OK\",\"confirmed\":true}"))
                            .setOnCancelListener(d -> resolveJsAsync(cbId, true, "{\"ok\":true,\"code\":\"OK\",\"confirmed\":false}"))
                            .show();
                } catch (Throwable t) {
                    resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INVALID_ARGS, t.getMessage()));
                }
            });
        }

        @JavascriptInterface public void uiPromptAsync(final String cbId, final String optsJson) {
            runOnUiThread(() -> {
                if (isFinishing()) { resolveJsAsync(cbId, true, "{\"ok\":false,\"code\":\"ERR_USER_CANCELLED\",\"confirmed\":false}"); return; }
                try {
                    JSONObject o = new JSONObject(optsJson != null && !optsJson.isEmpty() ? optsJson : "{}");
                    final android.widget.EditText et = new android.widget.EditText(PluginHostActivity.this);
                    et.setHint(o.optString("hint", ""));
                    et.setText(o.optString("defaultValue", ""));
                    int pad = (int) (18 * cachedDp);
                    android.widget.FrameLayout wrap = new android.widget.FrameLayout(PluginHostActivity.this);
                    wrap.setPadding(pad, pad / 2, pad, 0);
                    wrap.addView(et);
                    new AlertDialog.Builder(PluginHostActivity.this)
                            .setTitle(o.optString("title", "请输入"))
                            .setMessage(o.optString("message", ""))
                            .setView(wrap)
                            .setNegativeButton(o.optString("cancelText", "取消"), (d, w) -> resolveJsAsync(cbId, true, "{\"ok\":true,\"code\":\"OK\",\"confirmed\":false,\"value\":\"\"}"))
                            .setPositiveButton(o.optString("confirmText", "确定"), (d, w) -> {
                                JSONObject r = new JSONObject();
                                try { r.put("ok", true); r.put("code", "OK"); r.put("confirmed", true); r.put("value", et.getText().toString()); } catch (Throwable ignored) {}
                                resolveJsAsync(cbId, true, r.toString());
                            })
                            .setOnCancelListener(d -> resolveJsAsync(cbId, true, "{\"ok\":true,\"code\":\"OK\",\"confirmed\":false,\"value\":\"\"}"))
                            .show();
                } catch (Throwable t) {
                    resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INVALID_ARGS, t.getMessage()));
                }
            });
        }

        @JavascriptInterface public void uiActionSheetAsync(final String cbId, final String optsJson) {
            runOnUiThread(() -> {
                if (isFinishing()) { resolveJsAsync(cbId, true, "{\"ok\":false,\"code\":\"ERR_USER_CANCELLED\",\"index\":-1}"); return; }
                try {
                    JSONObject o = new JSONObject(optsJson != null && !optsJson.isEmpty() ? optsJson : "{}");
                    JSONArray arr = o.optJSONArray("items");
                    if (arr == null || arr.length() == 0) {
                        resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INVALID_ARGS, "items 不能为空"));
                        return;
                    }
                    final String[] labels = new String[arr.length()];
                    for (int i = 0; i < arr.length(); i++) labels[i] = arr.optString(i, "");
                    new AlertDialog.Builder(PluginHostActivity.this)
                            .setTitle(o.optString("title", "请选择"))
                            .setItems(labels, (d, which) -> {
                                JSONObject r = new JSONObject();
                                try { r.put("ok", true); r.put("code", "OK"); r.put("index", which); r.put("value", labels[which]); } catch (Throwable ignored) {}
                                resolveJsAsync(cbId, true, r.toString());
                            })
                            .setNegativeButton("取消", (d, w) -> resolveJsAsync(cbId, true, "{\"ok\":true,\"code\":\"OK\",\"index\":-1,\"value\":\"\"}"))
                            .setOnCancelListener(d -> resolveJsAsync(cbId, true, "{\"ok\":true,\"code\":\"OK\",\"index\":-1,\"value\":\"\"}"))
                            .show();
                } catch (Throwable t) {
                    resolveJsAsync(cbId, true, PluginSecurityManager.buildErrorJson(PluginSecurityManager.ERR_INVALID_ARGS, t.getMessage()));
                }
            });
        }

        @JavascriptInterface public void close() { runOnUiThread(PluginHostActivity.this::finishOrReturnHome); }
    }
}
