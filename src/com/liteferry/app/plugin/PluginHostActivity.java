package com.liteferry.app.plugin;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewGroup;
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

    public static final String EXTRA_PLUGIN_ID = "extra_plugin_id";
    public static final String EXTRA_SLOT_ACTION = "extra_slot_action";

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
        int statusBarH = getStatusBarHeight();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(p.bg);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout contentWrap = new LinearLayout(this);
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
        tvVer.setText("刷新");
        tvVer.setTextSize(12f);
        tvVer.setTypeface(null, Typeface.BOLD);
        tvVer.setGravity(Gravity.CENTER);
        tvVer.setMinHeight((int) (28 * dp));
        tvVer.setClickable(true);
        tvVer.setOnClickListener(v -> {
            if (webView != null) webView.reload();
            Toast.makeText(this, "已刷新插件", Toast.LENGTH_SHORT).show();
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
                    + "document.documentElement.setAttribute('data-theme','" + (p.isDark ? "dark" : "light") + "');"
                    + "var n=window._LiteFerryNative; if(!n) return;"
                    + "var cbs={}; var seq=1; var evSubs=[];"
                    + "window.__lfResolve=function(id,ok,payload){var cb=cbs[id];if(!cb)return;delete cbs[id];"
                    + "try{var d=(typeof payload==='string')?JSON.parse(payload):payload; ok?cb.res(d):cb.rej(d);}catch(e){ok?cb.res(payload):cb.rej(payload);}};"
                    + "function matchEv(pat,name){if(!pat||pat==='*')return true;if(pat.endsWith('.*'))return name.indexOf(pat.slice(0,-1))===0;return pat===name;}"
                    + "window.__lfDispatchEvent=function(raw){try{var ev=(typeof raw==='string')?JSON.parse(raw):raw;"
                    + "for(var i=0;i<evSubs.length;i++){var s=evSubs[i];if(matchEv(s.p,ev.name)){try{s.fn(ev);}catch(e){}}}"
                    + "window.dispatchEvent(new CustomEvent('liteferry:event',{detail:ev}));}catch(e){}};"
                    + "function callAsync(fn){return new Promise(function(res,rej){var id='cb_'+(seq++);cbs[id]={res:res,rej:rej};fn(id);});}"
                    + "function pj(s){try{return JSON.parse(s);}catch(e){return {};}}"
                    + "window.LiteFerry={"
                    + "  sdkVersion:'7.0.0',"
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
                    + "    httpFetch:function(url,opts){opts=opts||{};return callAsync(function(id){n.httpFetchAsync(id,url||'',opts.method||'GET',JSON.stringify(opts.headers||{}),opts.body||'');});}"
                    + "  },"
                    + "  files:{"
                    + "    getSharedInfo:function(){return pj(n.getSharedStorageInfo());},"
                    + "    listShared:function(subPath){return pj(n.listSharedFiles(subPath||''));},"
                    + "    readSharedText:function(relPath){return pj(n.readSharedText(relPath||''));},"
                    + "    writeSharedText:function(relPath,content){return pj(n.writeSharedText(relPath||'',content||''));},"
                    + "    deleteShared:function(relPath){return pj(n.deleteSharedFile(relPath||''));},mkdir:function(relPath){return pj(n.mkdirShared(relPath||''));},rename:function(relPath,newName){return pj(n.renameShared(relPath||'',newName||''));}"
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
                    + "    clear:function(){n.kvClear();}"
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
                    + "    getMountInfo:function(){return pj(n.httpGetMountInfo());}"
                    + "  },"
                    + "  services:{"
                    + "    getRegistry:function(){return pj(n.servicesGetRegistry());},"
                    + "    getInjected:function(){var m=pj(n.getPluginMeta());return (m&&Array.isArray(m.inject))?m.inject:[];}"
                    + "  },"
                    + "  ui:{"
                    + "    getTheme:function(){return pj(n.getTheme());},"
                    + "    getHostInfo:function(){return pj(n.getHostInfo());},"
                    + "    getPluginMeta:function(){return pj(n.getPluginMeta());},"
                    + "    getLaunchParams:function(){return pj(n.getLaunchParams());},"
                    + "    showQrCard:function(badge,title,url,hint,accent){n.showQrCard(badge||'',title||'',url||'',hint||'',accent||'');},"
                    + "    copyText:function(label,text){n.copyText(label||'',text||'');},"
                    + "    readClipboard:function(){return n.readClipboard();},"
                    + "    toast:function(msg){n.toast(msg||'');},"
                    + "    haptic:function(){n.haptic();},"
                    + "    openExternalUrl:function(url){n.openExternalUrl(url||'');},"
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
        @JavascriptInterface public void toast(String message) { runOnUiThread(() -> bridge.showToast(message)); }
        @JavascriptInterface public void haptic() {
            runOnUiThread(() -> {
                if (webView != null) {
                    try { webView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                }
            });
        }
        @JavascriptInterface public void openExternalUrl(String url) { bridge.openExternalUrl(PluginHostActivity.this, url); }
        @JavascriptInterface public void close() { runOnUiThread(PluginHostActivity.this::finishOrReturnHome); }
    }
}
