package com.liteferry.app.plugin;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.text.InputType;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.liteferry.app.BackdropContainer;
import com.liteferry.app.GlassSwitch;
import com.liteferry.app.LanShareService;
import com.liteferry.app.LauncherActivity;
import com.liteferry.app.LiquidGlassHost;
import com.liteferry.app.LiquidGlassView;
import com.liteferry.app.PredictiveBackHelper;
import com.liteferry.app.ThemeManager;
import com.liteferry.app.nas.NasService;
import com.liteferry.app.tunnel.CloudflaredService;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻渡插件中心（v6.1 精修版）。
 * 全自研底部抽屉卡片样式编辑器（实时预览 + 尺寸/材质/强调色/圆角/显示开关）与六大分类 API 速查。
 */
public class PluginCenterActivity extends Activity {

    private static final int REQ_PICK_LFP = 6001;

    private static final int[] ACCENT_SWATCHES = {
            0,          // 跟随全局主题
            0xFF2563EB, // 宝石蓝
            0xFF6366F1, // 靛紫
            0xFF0EA5E9, // 晴空蓝
            0xFF10B981, // 翡翠绿
            0xFFF59E0B, // 琥珀橙
            0xFFEC4899, // 玫瑰粉
            0xFF18181B  // 曜石黑
    };
    private static final float[] RADIUS_OPTIONS = {14f, 22f, 28f};

    private BackdropContainer backdropContainer;
    private LiquidGlassView topGlassBar;
    private LiquidGlassHost glassHost;
    private PredictiveBackHelper predictiveBackHelper;
    private LinearLayout contentContainer;
    private TextView tvTopBadge;
    private PluginManager pluginManager;
    private Runnable activeSheetDismiss;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeManager.applyWindowChrome(this);
        pluginManager = PluginManager.getInstance(this);
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (glassHost != null) glassHost.onResume();
        rebuildPluginList();
    }

    @Override
    protected void onPause() {
        if (glassHost != null) glassHost.onPause();
        super.onPause();
    }

    private void buildUi() {
        final float dp = getResources().getDisplayMetrics().density;
        final ThemeManager.Palette p = ThemeManager.getPalette(this);
        int statusBarH = getStatusBarHeight();

        FrameLayout root = new FrameLayout(this);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        backdropContainer = new BackdropContainer(this);
        backdropContainer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        backdropContainer.setBackground(ThemeManager.createStyledBackground(this));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        int sidePad = (int) (18 * dp);
        contentContainer.setPadding(sidePad, statusBarH + (int) (82 * dp), sidePad, (int) (36 * dp));
        scroll.addView(contentContainer);
        backdropContainer.addView(scroll);
        root.addView(backdropContainer);

        // 顶部悬浮液态玻璃导航栏
        topGlassBar = new LiquidGlassView(this);
        topGlassBar.setPreset(LiquidGlassView.Preset.NAV_BAR);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (54 * dp));
        barLp.gravity = Gravity.TOP;
        barLp.leftMargin = (int) (16 * dp);
        barLp.rightMargin = (int) (16 * dp);
        barLp.topMargin = statusBarH + (int) (10 * dp);
        topGlassBar.setLayoutParams(barLp);

        LinearLayout barRow = new LinearLayout(this);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        barRow.setPadding((int) (6 * dp), 0, (int) (12 * dp), 0);
        barRow.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView btnBack = new TextView(this);
        btnBack.setText("←");
        btnBack.setTextSize(18f);
        btnBack.setTypeface(null, Typeface.BOLD);
        btnBack.setTextColor(p.textPrimary);
        btnBack.setGravity(Gravity.CENTER);
        btnBack.setLayoutParams(new LinearLayout.LayoutParams((int) (40 * dp), (int) (40 * dp)));
        btnBack.setOnClickListener(v -> handleBack());
        barRow.addView(btnBack);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("插件中心");
        tvTitle.setTextSize(15f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setTextColor(p.textPrimary);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = (int) (4 * dp);
        tvTitle.setLayoutParams(titleLp);
        barRow.addView(tvTitle);

        tvTopBadge = new TextView(this);
        tvTopBadge.setText("0 个扩展");
        tvTopBadge.setTextSize(12f);
        tvTopBadge.setTypeface(null, Typeface.BOLD);
        tvTopBadge.setGravity(Gravity.CENTER);
        tvTopBadge.setMinHeight((int) (28 * dp));
        tvTopBadge.setClickable(true);
        tvTopBadge.setOnClickListener(v -> {
            rebuildPluginList();
            Toast.makeText(this, "已刷新插件列表", Toast.LENGTH_SHORT).show();
        });
        ThemeManager.styleStatusGlassBadge(this, tvTopBadge, false, false);
        barRow.addView(tvTopBadge);

        topGlassBar.addView(barRow);
        root.addView(topGlassBar);
        setContentView(root);

        glassHost = new LiquidGlassHost(this, backdropContainer, topGlassBar);
        glassHost.attachScrollView(scroll);

        predictiveBackHelper = new PredictiveBackHelper(this, () -> activeSheetDismiss == null);
        predictiveBackHelper.syncSystemBackIntercept(false, this::handleBack);

        rebuildPluginList();
    }

    private void rebuildPluginList() {
        if (contentContainer == null) return;
        contentContainer.removeAllViews();

        final float dp = getResources().getDisplayMetrics().density;
        final ThemeManager.Palette p = ThemeManager.getPalette(this);
        final float radius = ThemeManager.getCardRadiusDp(this);

        List<LiteFerryPlugin> builtIns = pluginManager.getBuiltInPlugins();
        List<LiteFerryPlugin> externals = pluginManager.getExternalPlugins();
        if (tvTopBadge != null) {
            tvTopBadge.setText(externals.isEmpty() ? "3 内置" : (externals.size() + " 个扩展"));
            ThemeManager.styleStatusGlassBadge(this, tvTopBadge, !externals.isEmpty(), false);
        }

        int runningEngines = (LanShareService.isRunning ? 1 : 0)
                + (NasService.isRunning ? 1 : 0)
                + (CloudflaredService.isServiceRunning() ? 1 : 0);

        // 1. 顶部概览 Hero 卡片
        LinearLayout heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.VERTICAL);
        heroCard.setPadding((int) (20 * dp), (int) (20 * dp), (int) (20 * dp), (int) (20 * dp));
        heroCard.setBackground(ThemeManager.makeRoundedBg(this, p.heroBg, p.isDark ? p.cardBorder : 0, radius, p.isDark ? 1 : 0));
        heroCard.setElevation(2.5f * dp);
        ThemeManager.applySoftShadowTint(heroCard, p.isDark);

        LinearLayout heroHead = new LinearLayout(this);
        heroHead.setOrientation(LinearLayout.HORIZONTAL);
        heroHead.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvHeroTitle = new TextView(this);
        tvHeroTitle.setText("插件即本体");
        tvHeroTitle.setTextSize(20f);
        tvHeroTitle.setTypeface(null, Typeface.BOLD);
        tvHeroTitle.setTextColor(p.heroText);
        tvHeroTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heroHead.addView(tvHeroTitle);

        TextView tvHeroPill = new TextView(this);
        tvHeroPill.setText(runningEngines + "/3 引擎运行 · " + externals.size() + " 扩展");
        tvHeroPill.setTextSize(11f);
        tvHeroPill.setTypeface(null, Typeface.BOLD);
        tvHeroPill.setTextColor(0xFF34D399);
        tvHeroPill.setPadding((int) (10 * dp), (int) (4 * dp), (int) (10 * dp), (int) (4 * dp));
        tvHeroPill.setBackground(ThemeManager.makeRoundedBg(this, 0x2610B981, 0, 999f, 0));
        heroHead.addView(tvHeroPill);
        heroCard.addView(heroHead);

        TextView tvHeroSub = new TextView(this);
        tvHeroSub.setText("参考 DSH 插件即本体架构：服务上下文注入、传输事件瀑布流、局域网 /p/ HTTP 路由挂载、声明式配置表单与首页 UI 槽位扩展。");
        tvHeroSub.setTextSize(12.5f);
        tvHeroSub.setTextColor(p.heroSub);
        tvHeroSub.setLineSpacing(3.5f, 1f);
        LinearLayout.LayoutParams hsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hsLp.topMargin = (int) (8 * dp);
        tvHeroSub.setLayoutParams(hsLp);
        heroCard.addView(tvHeroSub);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.topMargin = (int) (16 * dp);
        actionRow.setLayoutParams(arLp);

        TextView btnImport = makePillButton("导入 .lfp 插件", Color.WHITE, 0xFF111113, dp);
        btnImport.setOnClickListener(v -> launchLfpPicker());
        btnImport.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (42 * dp), 1f));
        actionRow.addView(btnImport);

        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams((int) (10 * dp), 1));
        actionRow.addView(spacer);

        TextView btnSample = makePillButton("安装官方示例", p.heroChipBg, p.heroText, dp);
        btnSample.setOnClickListener(v -> installSamplePlugin());
        btnSample.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (42 * dp), 1f));
        actionRow.addView(btnSample);

        heroCard.addView(actionRow);
        contentContainer.addView(heroCard);

        // 2. 内置核心插件
        addSectionTitle("内置核心插件（3）", p, dp);
        for (LiteFerryPlugin plugin : builtIns) {
            contentContainer.addView(buildPluginRowCard(plugin, p, radius, dp));
        }

        // 3. 外部 .lfp 插件
        addSectionTitle("已安装外部插件（" + externals.size() + "）", p, dp);
        if (externals.isEmpty()) {
            LinearLayout emptyCard = new LinearLayout(this);
            emptyCard.setOrientation(LinearLayout.VERTICAL);
            emptyCard.setPadding((int) (18 * dp), (int) (18 * dp), (int) (18 * dp), (int) (18 * dp));
            emptyCard.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText("尚未安装外部 .lfp 插件。\n点击上方「安装官方示例」即可体验完整版局域网传输工具箱（含引擎控制、子网雷达、共享文件/便签与二维码历史）。");
            tvEmpty.setTextSize(13f);
            tvEmpty.setTextColor(p.textSecondary);
            tvEmpty.setLineSpacing(4.5f, 1f);
            emptyCard.addView(tvEmpty);
            contentContainer.addView(emptyCard);
        } else {
            for (LiteFerryPlugin plugin : externals) {
                contentContainer.addView(buildPluginRowCard(plugin, p, radius, dp));
            }
        }

        // 4. 六大分类传输 API 目录
        addSectionTitle("宿主 SDK v7.0 分类接口目录（10 大类 · 40+ API）", p, dp);
        contentContainer.addView(buildCategorizedApiCard(p, radius, dp));
    }

    private View buildPluginRowCard(final LiteFerryPlugin plugin, ThemeManager.Palette p, float radius, float dp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding((int) (18 * dp), (int) (16 * dp), (int) (18 * dp), (int) (16 * dp));
        card.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));
        card.setElevation(1.5f * dp);
        ThemeManager.applySoftShadowTint(card, p.isDark);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = (int) (12 * dp);
        card.setLayoutParams(lp);

        int dotColor = plugin.cardSpec.accentColor != 0 ? plugin.cardSpec.accentColor : p.accent;

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        View colorDot = new View(this);
        colorDot.setBackground(ThemeManager.makeRoundedBg(this, dotColor, 0, 999f, 0));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams((int) (10 * dp), (int) (10 * dp));
        dotLp.rightMargin = (int) (8 * dp);
        colorDot.setLayoutParams(dotLp);
        topRow.addView(colorDot);

        TextView tvName = new TextView(this);
        tvName.setText(plugin.name);
        tvName.setTextSize(16.5f);
        tvName.setTypeface(null, Typeface.BOLD);
        tvName.setTextColor(p.textPrimary);
        tvName.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topRow.addView(tvName);

        String statusLabel = getPluginStatusLabel(plugin);
        TextView tvPill = new TextView(this);
        tvPill.setText(statusLabel);
        tvPill.setTextSize(11f);
        tvPill.setTypeface(null, Typeface.BOLD);
        boolean running = "运行中".equals(statusLabel) || "已连通".equals(statusLabel);
        tvPill.setTextColor(running ? 0xFF059669 : p.textSecondary);
        tvPill.setPadding((int) (9 * dp), (int) (3 * dp), (int) (9 * dp), (int) (3 * dp));
        tvPill.setBackground(ThemeManager.makeRoundedBg(this,
                running ? 0x2210B981 : p.pillBg, p.cardBorder, 999f, 1));
        topRow.addView(tvPill);
        card.addView(topRow);

        TextView tvSummary = new TextView(this);
        tvSummary.setText(plugin.summary);
        tvSummary.setTextSize(12.5f);
        tvSummary.setTextColor(p.textSecondary);
        tvSummary.setLineSpacing(3f, 1f);
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sumLp.topMargin = (int) (6 * dp);
        tvSummary.setLayoutParams(sumLp);
        card.addView(tvSummary);

        // 当前卡片配置胶囊
        TextView tvMeta = new TextView(this);
        StringBuilder metaSb = new StringBuilder();
        metaSb.append(plugin.cardSpec.describeCompact()).append("  ·  v").append(plugin.version);
        if (plugin.hasHttpRoute()) metaSb.append("  ·  LAN /p/");
        if (plugin.hasConfigSchema()) metaSb.append("  ·  ").append(plugin.configSchema.size()).append(" 项配置");
        if (!plugin.slots.isEmpty()) metaSb.append("  ·  ").append(plugin.slots.size()).append(" 槽位");
        tvMeta.setText(metaSb.toString());
        tvMeta.setTextSize(11.5f);
        tvMeta.setTypeface(null, Typeface.BOLD);
        tvMeta.setTextColor(dotColor);
        tvMeta.setPadding((int) (10 * dp), (int) (4 * dp), (int) (10 * dp), (int) (4 * dp));
        int metaBg = Color.argb(p.isDark ? 36 : 18, Color.red(dotColor), Color.green(dotColor), Color.blue(dotColor));
        tvMeta.setBackground(ThemeManager.makeRoundedBg(this, metaBg, 0, 999f, 0));
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = (int) (9 * dp);
        tvMeta.setLayoutParams(metaLp);
        card.addView(tvMeta);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = (int) (13 * dp);
        btnRow.setLayoutParams(brLp);

        TextView btnOpen = makePillButton("打开", p.accent, p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE, dp);
        btnOpen.setOnClickListener(v -> pluginManager.launchPlugin(PluginCenterActivity.this, plugin));
        btnOpen.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (38 * dp), 1f));
        btnRow.addView(btnOpen);

        View sp1 = new View(this);
        sp1.setLayoutParams(new LinearLayout.LayoutParams((int) (8 * dp), 1));
        btnRow.addView(sp1);

        TextView btnStyle = makePillButton("卡片样式", p.pillBg, p.textPrimary, dp);
        btnStyle.setOnClickListener(v -> showCardCustomizerSheet(plugin));
        btnStyle.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (38 * dp), 1.05f));
        btnRow.addView(btnStyle);

        if (plugin.hasConfigSchema()) {
            View spCfg = new View(this);
            spCfg.setLayoutParams(new LinearLayout.LayoutParams((int) (8 * dp), 1));
            btnRow.addView(spCfg);

            int cfgBg = Color.argb(p.isDark ? 42 : 20, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent));
            TextView btnCfg = makePillButton("配置", cfgBg, p.accent, dp);
            btnCfg.setOnClickListener(v -> showPluginConfigSheet(plugin));
            btnCfg.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (38 * dp), 0.85f));
            btnRow.addView(btnCfg);
        }

        if (!plugin.builtIn) {
            View sp2 = new View(this);
            sp2.setLayoutParams(new LinearLayout.LayoutParams((int) (8 * dp), 1));
            btnRow.addView(sp2);

            TextView btnDel = makePillButton("卸载", 0x1CEF4444, 0xFFDC2626, dp);
            btnDel.setOnClickListener(v -> showUninstallSheet(plugin));
            btnDel.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (38 * dp), 0.78f));
            btnRow.addView(btnDel);
        }

        card.addView(btnRow);
        return card;
    }

    private View buildCategorizedApiCard(ThemeManager.Palette p, float radius, float dp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding((int) (18 * dp), (int) (16 * dp), (int) (18 * dp), (int) (16 * dp));
        card.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));

        String[][] groups = {
                {"events", "事件瀑布流 (v7)", "#EF4444",
                        "on(pattern, fn) 返回 dispose() · history(limit) · emit(name, payload)（实时推送上传/下载/便签/在线状态）"},
                {"http", "局域网路由 (v7)", "#14B8A6",
                        "getMountInfo()（插件通过 /p/<id>/ 静态挂载，内置 /api/meta · /api/events · /api/kv 与 /api/plugins）"},
                {"config", "声明式配置 (v7)", "#6366F1",
                        "getAll() · get(k, def) · set(k, v) · reset()（与插件中心自动生成的 Schema 表单双向同步）"},
                {"services", "服务注册表 (v7)", "#F97316",
                        "getRegistry() · getInjected()（检查宿主已就绪服务与插件声明的 inject 依赖）"},
                {"engine", "引擎控制", "#2563EB",
                        "getStatus() · start/stopFastTransfer() · start/stopPocketNas() · openTunnel(port) · openBuiltIn(id)"},
                {"network", "局域网雷达", "#0EA5E9",
                        "getInfo() · checkPort(host, port) · scanSubnetPorts(port) · httpFetch(url, opts) 无跨域代理"},
                {"files", "共享空间", "#10B981",
                        "getSharedInfo() · listShared(dir) · readSharedText(path) · writeSharedText(path, text) · deleteShared(path)"},
                {"notes", "共享便签", "#F59E0B",
                        "list() · upsert(id, title, content) · remove(id)（与局域网网页端实时同步）"},
                {"storage", "插件存储", "#8B5CF6",
                        "get(k, def) · set(k, v) · remove(k) · getAll() · clear()（独立持久化命名空间）"},
                {"ui", "交互与槽位", "#EC4899",
                        "getTheme() · getLaunchParams() · showQrCard(...) · copyText / readClipboard · toast · haptic · openExternalUrl"}
        };

        for (int i = 0; i < groups.length; i++) {
            String[] g = groups[i];
            int color = Color.parseColor(g[2]);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            if (i > 0) {
                View div = new View(this);
                div.setBackgroundColor(p.cardBorder);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
                dlp.topMargin = (int) (10 * dp);
                dlp.bottomMargin = (int) (10 * dp);
                div.setLayoutParams(dlp);
                card.addView(div);
            }

            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);

            TextView badge = new TextView(this);
            badge.setText("LiteFerry." + g[0]);
            badge.setTextSize(11.5f);
            badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            badge.setTextColor(color);
            badge.setPadding((int) (8 * dp), (int) (3 * dp), (int) (8 * dp), (int) (3 * dp));
            badge.setBackground(ThemeManager.makeRoundedBg(this,
                    Color.argb(p.isDark ? 42 : 20, Color.red(color), Color.green(color), Color.blue(color)), 0, 8f, 0));
            head.addView(badge);

            TextView label = new TextView(this);
            label.setText("  " + g[1]);
            label.setTextSize(12.5f);
            label.setTypeface(null, Typeface.BOLD);
            label.setTextColor(p.textPrimary);
            head.addView(label);
            row.addView(head);

            TextView desc = new TextView(this);
            desc.setText(g[3]);
            desc.setTextSize(12f);
            desc.setTextColor(p.textSecondary);
            desc.setLineSpacing(3.5f, 1f);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.topMargin = (int) (5 * dp);
            desc.setLayoutParams(dLp);
            row.addView(desc);

            card.addView(row);
        }
        return card;
    }

    // ==================== 全自研轻渡风格卡片自定义底部抽屉 ====================

    private void showCardCustomizerSheet(final LiteFerryPlugin plugin) {
        if (activeSheetDismiss != null) return;
        final ViewGroup decor = getWindow() != null ? (ViewGroup) getWindow().getDecorView() : null;
        if (decor == null) return;

        final float dp = getResources().getDisplayMetrics().density;
        final ThemeManager.Palette p = ThemeManager.getPalette(this);

        final PluginCardSpec.Span[] selSpan = {plugin.cardSpec.span};
        final PluginCardSpec.SurfaceStyle[] selStyle = {plugin.cardSpec.surfaceStyle};
        final int[] selAccent = {plugin.cardSpec.accentColor};
        final float[] selRadius = {plugin.cardSpec.cornerRadiusDp};
        final boolean[] selVisible = {plugin.cardSpec.visible};

        final FrameLayout outer = new FrameLayout(this);
        outer.setClickable(true);
        outer.setFocusable(true);
        outer.setElevation(48f * dp);
        outer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final View scrim = new View(this);
        scrim.setBackgroundColor(0x78000000);
        scrim.setAlpha(0f);
        scrim.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        outer.addView(scrim);

        final LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(p.card);
        float topR = 28f * dp;
        sheetBg.setCornerRadii(new float[]{topR, topR, topR, topR, 0, 0, 0, 0});
        sheetBg.setStroke((int) (1 * dp), p.cardBorder);
        sheet.setBackground(sheetBg);
        sheet.setClickable(true);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.86f);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.gravity = Gravity.BOTTOM;
        sheet.setLayoutParams(slp);
        outer.addView(sheet);

        final Runnable dismiss = () -> {
            if (activeSheetDismiss == null) return;
            activeSheetDismiss = null;
            if (predictiveBackHelper != null) {
                predictiveBackHelper.syncSystemBackIntercept(false, this::handleBack);
            }
            scrim.animate().alpha(0f).setDuration(180).start();
            sheet.animate().translationY(sheet.getHeight() + 60 * dp).setDuration(210)
                    .withEndAction(() -> decor.removeView(outer)).start();
        };
        activeSheetDismiss = dismiss;
        if (predictiveBackHelper != null) {
            predictiveBackHelper.syncSystemBackIntercept(true, dismiss);
        }
        scrim.setOnClickListener(v -> dismiss.run());

        // 顶部拖拽指示条
        View dragBar = new View(this);
        dragBar.setBackground(ThemeManager.makeRoundedBg(this, p.cardBorder, 0, 999f, 0));
        LinearLayout.LayoutParams dblp = new LinearLayout.LayoutParams((int) (40 * dp), (int) (4 * dp));
        dblp.gravity = Gravity.CENTER_HORIZONTAL;
        dblp.topMargin = (int) (10 * dp);
        dblp.bottomMargin = (int) (8 * dp);
        dragBar.setLayoutParams(dblp);
        sheet.addView(dragBar);

        // 标题行
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.setPadding((int) (20 * dp), (int) (4 * dp), (int) (16 * dp), (int) (10 * dp));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvSheetTitle = new TextView(this);
        tvSheetTitle.setText("自定义主页卡片");
        tvSheetTitle.setTextSize(17.5f);
        tvSheetTitle.setTypeface(null, Typeface.BOLD);
        tvSheetTitle.setTextColor(p.textPrimary);
        titleCol.addView(tvSheetTitle);

        TextView tvSheetSub = new TextView(this);
        tvSheetSub.setText(plugin.name + "  ·  " + plugin.id);
        tvSheetSub.setTextSize(12f);
        tvSheetSub.setTextColor(p.textSecondary);
        titleCol.addView(tvSheetSub);
        headRow.addView(titleCol);

        TextView btnClose = new TextView(this);
        btnClose.setText("✕");
        btnClose.setTextSize(14f);
        btnClose.setTypeface(null, Typeface.BOLD);
        btnClose.setTextColor(p.textSecondary);
        btnClose.setGravity(Gravity.CENTER);
        btnClose.setBackground(ThemeManager.makeRoundedBg(this, p.pillBg, p.cardBorder, 999f, 1));
        btnClose.setLayoutParams(new LinearLayout.LayoutParams((int) (32 * dp), (int) (32 * dp)));
        btnClose.setOnClickListener(v -> dismiss.run());
        headRow.addView(btnClose);
        sheet.addView(headRow);

        ScrollView bodyScroll = new ScrollView(this);
        bodyScroll.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams bsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyScroll.setLayoutParams(bsLp);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding((int) (20 * dp), (int) (6 * dp), (int) (20 * dp), (int) (14 * dp));

        // --- 实时预览容器 ---
        final FrameLayout previewWrap = new FrameLayout(this);
        previewWrap.setPadding((int) (14 * dp), (int) (14 * dp), (int) (14 * dp), (int) (14 * dp));
        previewWrap.setBackground(ThemeManager.makeRoundedBg(this, p.bg, p.cardBorder, 18f, 1));
        body.addView(previewWrap);

        final Runnable[] refreshPreviewHolder = new Runnable[1];

        // --- 1. 卡片尺寸 ---
        addSheetLabel(body, "卡片尺寸", p, dp);
        final LinearLayout spanRow = new LinearLayout(this);
        spanRow.setOrientation(LinearLayout.HORIZONTAL);
        final PluginCardSpec.Span[] spans = PluginCardSpec.Span.values();
        final TextView[] spanChips = new TextView[spans.length];
        for (int i = 0; i < spans.length; i++) {
            final int idx = i;
            TextView chip = makeChoiceChip(spans[i].label, dp);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, (int) (38 * dp), 1f);
            if (i > 0) clp.leftMargin = (int) (8 * dp);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                selSpan[0] = spans[idx];
                refreshPreviewHolder[0].run();
            });
            spanChips[i] = chip;
            spanRow.addView(chip);
        }
        body.addView(spanRow);

        // --- 2. 卡片材质 ---
        addSheetLabel(body, "视觉材质", p, dp);
        final LinearLayout styleRow1 = new LinearLayout(this);
        styleRow1.setOrientation(LinearLayout.HORIZONTAL);
        final LinearLayout styleRow2 = new LinearLayout(this);
        styleRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams sr2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sr2Lp.topMargin = (int) (8 * dp);
        styleRow2.setLayoutParams(sr2Lp);

        final PluginCardSpec.SurfaceStyle[] styles = PluginCardSpec.SurfaceStyle.values();
        final TextView[] styleChips = new TextView[styles.length];
        for (int i = 0; i < styles.length; i++) {
            final int idx = i;
            TextView chip = makeChoiceChip(styles[i].label, dp);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, (int) (38 * dp), 1f);
            if (i % 2 == 1) clp.leftMargin = (int) (8 * dp);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                selStyle[0] = styles[idx];
                refreshPreviewHolder[0].run();
            });
            styleChips[i] = chip;
            (i < 2 ? styleRow1 : styleRow2).addView(chip);
        }
        body.addView(styleRow1);
        body.addView(styleRow2);

        // --- 3. 强调色板 ---
        addSheetLabel(body, "卡片强调色（首项为跟随全局主题）", p, dp);
        final LinearLayout swatchRow = new LinearLayout(this);
        swatchRow.setOrientation(LinearLayout.HORIZONTAL);
        swatchRow.setGravity(Gravity.CENTER_VERTICAL);
        final FrameLayout[] swatchViews = new FrameLayout[ACCENT_SWATCHES.length];
        for (int i = 0; i < ACCENT_SWATCHES.length; i++) {
            final int colorVal = ACCENT_SWATCHES[i];
            FrameLayout ring = new FrameLayout(this);
            int sz = (int) (32 * dp);
            LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(sz, sz);
            if (i > 0) swLp.leftMargin = (int) (8 * dp);
            ring.setLayoutParams(swLp);

            View dot = new View(this);
            int innerSz = (int) (22 * dp);
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(innerSz, innerSz, Gravity.CENTER);
            dot.setLayoutParams(dlp);
            int showColor = colorVal == 0 ? p.accent : colorVal;
            dot.setBackground(ThemeManager.makeRoundedBg(this, showColor, 0, 999f, 0));
            ring.addView(dot);

            if (colorVal == 0) {
                TextView autoTag = new TextView(this);
                autoTag.setText("A");
                autoTag.setTextSize(10f);
                autoTag.setTypeface(null, Typeface.BOLD);
                autoTag.setTextColor(Color.WHITE);
                autoTag.setGravity(Gravity.CENTER);
                ring.addView(autoTag);
            }
            ring.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                selAccent[0] = colorVal;
                refreshPreviewHolder[0].run();
            });
            swatchViews[i] = ring;
            swatchRow.addView(ring);
        }
        body.addView(swatchRow);

        // --- 4. 卡片圆角 ---
        addSheetLabel(body, "圆角大小", p, dp);
        final LinearLayout radRow = new LinearLayout(this);
        radRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] radChips = new TextView[RADIUS_OPTIONS.length];
        String[] radLabels = {"利落 14dp", "标准 22dp", "圆润 28dp"};
        for (int i = 0; i < RADIUS_OPTIONS.length; i++) {
            final float rVal = RADIUS_OPTIONS[i];
            TextView chip = makeChoiceChip(radLabels[i], dp);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, (int) (36 * dp), 1f);
            if (i > 0) clp.leftMargin = (int) (8 * dp);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                selRadius[0] = rVal;
                refreshPreviewHolder[0].run();
            });
            radChips[i] = chip;
            radRow.addView(chip);
        }
        body.addView(radRow);

        // --- 5. 主页显示开关 ---
        LinearLayout visRow = new LinearLayout(this);
        visRow.setOrientation(LinearLayout.HORIZONTAL);
        visRow.setGravity(Gravity.CENTER_VERTICAL);
        visRow.setPadding((int) (14 * dp), (int) (12 * dp), (int) (14 * dp), (int) (12 * dp));
        visRow.setBackground(ThemeManager.makeRoundedBg(this, p.bg, p.cardBorder, 16f, 1));
        LinearLayout.LayoutParams vrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vrLp.topMargin = (int) (16 * dp);
        visRow.setLayoutParams(vrLp);

        LinearLayout visText = new LinearLayout(this);
        visText.setOrientation(LinearLayout.VERTICAL);
        visText.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tvVisTitle = new TextView(this);
        tvVisTitle.setText("在首页显示此插件卡片");
        tvVisTitle.setTextSize(13.5f);
        tvVisTitle.setTypeface(null, Typeface.BOLD);
        tvVisTitle.setTextColor(p.textPrimary);
        visText.addView(tvVisTitle);
        TextView tvVisSub = new TextView(this);
        tvVisSub.setText("关闭后仍可随时从插件中心启动");
        tvVisSub.setTextSize(11.5f);
        tvVisSub.setTextColor(p.textSecondary);
        visText.addView(tvVisSub);
        visRow.addView(visText);

        GlassSwitch swVis = new GlassSwitch(this, selVisible[0], p.accent, checked -> {
            selVisible[0] = checked;
            refreshPreviewHolder[0].run();
        });
        swVis.setThemeColors(p.accent, p.isDark);
        visRow.addView(swVis);
        body.addView(visRow);

        // 实时刷新逻辑
        refreshPreviewHolder[0] = () -> {
            int effAccent = selAccent[0] != 0 ? selAccent[0] : p.accent;
            for (int i = 0; i < spans.length; i++) {
                styleChoiceChip(spanChips[i], spans[i] == selSpan[0], effAccent, p);
            }
            for (int i = 0; i < styles.length; i++) {
                styleChoiceChip(styleChips[i], styles[i] == selStyle[0], effAccent, p);
            }
            for (int i = 0; i < ACCENT_SWATCHES.length; i++) {
                boolean active = ACCENT_SWATCHES[i] == selAccent[0];
                swatchViews[i].setBackground(active
                        ? ThemeManager.makeRoundedBg(this, Color.TRANSPARENT, effAccent, 999f, 2)
                        : null);
            }
            for (int i = 0; i < RADIUS_OPTIONS.length; i++) {
                styleChoiceChip(radChips[i], Math.abs(RADIUS_OPTIONS[i] - selRadius[0]) < 2f, effAccent, p);
            }

            // 渲染实时预览卡片
            previewWrap.removeAllViews();
            LinearLayout pv = new LinearLayout(this);
            pv.setOrientation(LinearLayout.VERTICAL);
            boolean isSquare = selSpan[0] == PluginCardSpec.Span.SPAN_1X1;
            int pvW = isSquare ? (int) (165 * dp) : ViewGroup.LayoutParams.MATCH_PARENT;
            FrameLayout.LayoutParams pvLp = new FrameLayout.LayoutParams(pvW, ViewGroup.LayoutParams.WRAP_CONTENT);
            pvLp.gravity = Gravity.CENTER_HORIZONTAL;
            pv.setLayoutParams(pvLp);
            int pad = (int) ((isSquare ? 14 : 18) * dp);
            pv.setPadding(pad, pad, pad, pad);
            pv.setAlpha(selVisible[0] ? 1f : 0.45f);

            boolean darkSurface = (selStyle[0] == PluginCardSpec.SurfaceStyle.DARK_HERO);
            int titleColor = darkSurface ? p.heroText : p.textPrimary;
            int subColor = darkSurface ? p.heroSub : p.textSecondary;

            if (selStyle[0] == PluginCardSpec.SurfaceStyle.DARK_HERO) {
                pv.setBackground(ThemeManager.makeRoundedBg(this, p.heroBg, p.isDark ? p.cardBorder : 0, selRadius[0], p.isDark ? 1 : 0));
            } else if (selStyle[0] == PluginCardSpec.SurfaceStyle.LIQUID_GLASS) {
                int gBg = p.isDark ? Color.argb(175, 32, 38, 52) : Color.argb(215, 255, 255, 255);
                int gStroke = Color.argb(p.isDark ? 110 : 185, 255, 255, 255);
                pv.setBackground(ThemeManager.makeRoundedBg(this, gBg, gStroke, selRadius[0], 1));
            } else if (selStyle[0] == PluginCardSpec.SurfaceStyle.ACCENT_TINT) {
                int tBg = Color.argb(p.isDark ? 50 : 24, Color.red(effAccent), Color.green(effAccent), Color.blue(effAccent));
                int tStroke = Color.argb(p.isDark ? 110 : 85, Color.red(effAccent), Color.green(effAccent), Color.blue(effAccent));
                pv.setBackground(ThemeManager.makeRoundedBg(this, tBg, tStroke, selRadius[0], 1));
            } else {
                pv.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, selRadius[0], 1));
            }

            TextView pvTitle = new TextView(this);
            pvTitle.setText(plugin.name);
            pvTitle.setTextSize(isSquare ? 15f : 17.5f);
            pvTitle.setTypeface(null, Typeface.BOLD);
            pvTitle.setTextColor(titleColor);
            pv.addView(pvTitle);

            TextView pvDesc = new TextView(this);
            pvDesc.setText(selVisible[0] ? plugin.summary : "当前已设为在首页隐藏");
            pvDesc.setTextSize(12f);
            pvDesc.setTextColor(subColor);
            pvDesc.setMaxLines(isSquare ? 2 : (selSpan[0] == PluginCardSpec.Span.SPAN_2X2 ? 3 : 1));
            LinearLayout.LayoutParams pdLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pdLp.topMargin = (int) (4 * dp);
            pvDesc.setLayoutParams(pdLp);
            pv.addView(pvDesc);

            if (selSpan[0] == PluginCardSpec.Span.SPAN_2X2) {
                TextView pvCta = new TextView(this);
                pvCta.setText("进入 " + plugin.name + "  →");
                pvCta.setTextSize(12.5f);
                pvCta.setTypeface(null, Typeface.BOLD);
                pvCta.setGravity(Gravity.CENTER);
                if (darkSurface) {
                    pvCta.setBackground(ThemeManager.makeRoundedBg(this, Color.WHITE, 0, 999f, 0));
                    pvCta.setTextColor(0xFF111113);
                } else {
                    pvCta.setBackground(ThemeManager.makeRoundedBg(this, effAccent, 0, 999f, 0));
                    pvCta.setTextColor(effAccent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
                }
                LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, (int) (36 * dp));
                pcLp.topMargin = (int) (10 * dp);
                pvCta.setLayoutParams(pcLp);
                pv.addView(pvCta);
            }
            previewWrap.addView(pv);
        };
        refreshPreviewHolder[0].run();

        bodyScroll.addView(body);
        sheet.addView(bodyScroll);

        // 底部固定双按钮栏
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setPadding((int) (20 * dp), (int) (10 * dp), (int) (20 * dp), (int) (22 * dp));

        TextView btnReset = makePillButton("恢复默认", p.pillBg, p.textPrimary, dp);
        btnReset.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (44 * dp), 0.9f));
        btnReset.setOnClickListener(v -> {
            pluginManager.resetCardOverrides(plugin.id);
            Toast.makeText(this, "已恢复「" + plugin.name + "」默认卡片样式", Toast.LENGTH_SHORT).show();
            dismiss.run();
            rebuildPluginList();
        });
        footer.addView(btnReset);

        View fGap = new View(this);
        fGap.setLayoutParams(new LinearLayout.LayoutParams((int) (10 * dp), 1));
        footer.addView(fGap);

        TextView btnSave = makePillButton("保存并应用", p.accent, p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE, dp);
        btnSave.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (44 * dp), 1.4f));
        btnSave.setOnClickListener(v -> {
            pluginManager.saveCardOverrides(plugin.id, selSpan[0], selStyle[0], selVisible[0], selAccent[0], selRadius[0]);
            Toast.makeText(this, "已应用「" + plugin.name + "」主页卡片样式", Toast.LENGTH_SHORT).show();
            dismiss.run();
            rebuildPluginList();
        });
        footer.addView(btnSave);
        sheet.addView(footer);

        // 限制抽屉最大高度并执行平滑弹出动画
        sheet.post(() -> {
            if (sheet.getHeight() > maxH) {
                ViewGroup.LayoutParams cur = sheet.getLayoutParams();
                cur.height = maxH;
                sheet.setLayoutParams(cur);
            }
            sheet.setTranslationY(sheet.getHeight() + 40 * dp);
            scrim.animate().alpha(1f).setDuration(200).start();
            sheet.animate().translationY(0f).setDuration(260)
                    .setInterpolator(new DecelerateInterpolator(2f)).start();
        });
        decor.addView(outer);
    }

    private void showUninstallSheet(final LiteFerryPlugin plugin) {
        if (activeSheetDismiss != null) return;
        final ViewGroup decor = getWindow() != null ? (ViewGroup) getWindow().getDecorView() : null;
        if (decor == null) return;

        final float dp = getResources().getDisplayMetrics().density;
        final ThemeManager.Palette p = ThemeManager.getPalette(this);

        final FrameLayout outer = new FrameLayout(this);
        outer.setClickable(true);
        outer.setElevation(48f * dp);
        outer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final View scrim = new View(this);
        scrim.setBackgroundColor(0x78000000);
        scrim.setAlpha(0f);
        scrim.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        outer.addView(scrim);

        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding((int) (22 * dp), (int) (22 * dp), (int) (22 * dp), (int) (20 * dp));
        card.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, 24f, 1));
        card.setClickable(true);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        clp.leftMargin = (int) (24 * dp);
        clp.rightMargin = (int) (24 * dp);
        card.setLayoutParams(clp);
        outer.addView(card);

        final Runnable dismiss = () -> {
            if (activeSheetDismiss == null) return;
            activeSheetDismiss = null;
            if (predictiveBackHelper != null) {
                predictiveBackHelper.syncSystemBackIntercept(false, this::handleBack);
            }
            scrim.animate().alpha(0f).setDuration(150).start();
            card.animate().alpha(0f).scaleX(0.95f).scaleY(0.95f).setDuration(150)
                    .withEndAction(() -> decor.removeView(outer)).start();
        };
        activeSheetDismiss = dismiss;
        if (predictiveBackHelper != null) {
            predictiveBackHelper.syncSystemBackIntercept(true, dismiss);
        }
        scrim.setOnClickListener(v -> dismiss.run());

        TextView t = new TextView(this);
        t.setText("卸载外部插件");
        t.setTextSize(17f);
        t.setTypeface(null, Typeface.BOLD);
        t.setTextColor(p.textPrimary);
        card.addView(t);

        TextView msg = new TextView(this);
        msg.setText("确定要卸载「" + plugin.name + "」并清理其本地存储数据吗？");
        msg.setTextSize(13.5f);
        msg.setTextColor(p.textSecondary);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.topMargin = (int) (8 * dp);
        msg.setLayoutParams(mLp);
        card.addView(msg);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = (int) (18 * dp);
        row.setLayoutParams(rLp);

        TextView btnCancel = makePillButton("取消", p.pillBg, p.textPrimary, dp);
        btnCancel.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (42 * dp), 1f));
        btnCancel.setOnClickListener(v -> dismiss.run());
        row.addView(btnCancel);

        View gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams((int) (10 * dp), 1));
        row.addView(gap);

        TextView btnOk = makePillButton("确认卸载", 0xFFDC2626, Color.WHITE, dp);
        btnOk.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (42 * dp), 1f));
        btnOk.setOnClickListener(v -> {
            pluginManager.uninstallExternalPlugin(plugin.id);
            Toast.makeText(this, "已卸载 " + plugin.name, Toast.LENGTH_SHORT).show();
            dismiss.run();
            rebuildPluginList();
        });
        row.addView(btnOk);
        card.addView(row);

        card.setAlpha(0f);
        card.setScaleX(0.95f);
        card.setScaleY(0.95f);
        decor.addView(outer);
        scrim.animate().alpha(1f).setDuration(180).start();
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start();
    }

    private void addSheetLabel(LinearLayout parent, String text, ThemeManager.Palette p, float dp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(p.textSecondary);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (15 * dp);
        lp.bottomMargin = (int) (7 * dp);
        tv.setLayoutParams(lp);
        parent.addView(tv);
    }

    private TextView makeChoiceChip(String text, float dp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        return tv;
    }

    private void styleChoiceChip(TextView chip, boolean selected, int accent, ThemeManager.Palette p) {
        if (selected) {
            int softBg = Color.argb(p.isDark ? 56 : 24, Color.red(accent), Color.green(accent), Color.blue(accent));
            chip.setBackground(ThemeManager.makeRoundedBg(this, softBg, accent, 12f, 2));
            chip.setTextColor(accent);
        } else {
            chip.setBackground(ThemeManager.makeRoundedBg(this, p.bg, p.cardBorder, 12f, 1));
            chip.setTextColor(p.textSecondary);
        }
    }

    private String getPluginStatusLabel(LiteFerryPlugin plugin) {
        if (PluginManager.ID_FAST_TRANSFER.equals(plugin.id)) {
            return LanShareService.isRunning ? "运行中" : "内置核心";
        }
        if (PluginManager.ID_POCKET_NAS.equals(plugin.id)) {
            return NasService.isRunning ? "运行中" : "内置核心";
        }
        if (PluginManager.ID_NAT_TUNNEL.equals(plugin.id)) {
            return CloudflaredService.isServiceRunning() ? "已连通" : "内置核心";
        }
        return "外部 .lfp";
    }

    private void launchLfpPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_PICK_LFP);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择器：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void installSamplePlugin() {
        try {
            LiteFerryPlugin p = pluginManager.installBuiltInSamplePlugin();
            Toast.makeText(this, "已安装官方示例：" + p.name + " v" + p.version, Toast.LENGTH_SHORT).show();
            rebuildPluginList();
        } catch (Throwable t) {
            Toast.makeText(this, "安装示例插件失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_LFP && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            try {
                LiteFerryPlugin installed = pluginManager.installLfpFromUri(uri);
                Toast.makeText(this, "插件导入成功：" + installed.name + " v" + installed.version, Toast.LENGTH_SHORT).show();
                rebuildPluginList();
            } catch (Throwable t) {
                Toast.makeText(this, "导入失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void addSectionTitle(String title, ThemeManager.Palette p, float dp) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(13f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(p.textSecondary);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (18 * dp);
        lp.bottomMargin = (int) (8 * dp);
        lp.leftMargin = (int) (4 * dp);
        tv.setLayoutParams(lp);
        contentContainer.addView(tv);
    }

    private TextView makePillButton(String text, int bgColor, int textColor, float dp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(textColor);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(ThemeManager.makeRoundedBg(this, bgColor, 0, 999f, 0));
        return tv;
    }

    private void handleBack() {
        if (activeSheetDismiss != null) {
            activeSheetDismiss.run();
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
        if (activeSheetDismiss == null && predictiveBackHelper != null && predictiveBackHelper.onDispatchTouchEvent(ev)) {
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    @Override
    protected void onDestroy() {
        if (glassHost != null) glassHost.release();
        if (predictiveBackHelper != null) predictiveBackHelper.cleanup();
        super.onDestroy();
    }

    private int getStatusBarHeight() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return resId > 0 ? getResources().getDimensionPixelSize(resId) : 0;
    }

    // ==================== v7.0 声明式配置 Schema 底部抽屉 ====================

    private void showPluginConfigSheet(final LiteFerryPlugin plugin) {
        if (activeSheetDismiss != null || plugin == null || !plugin.hasConfigSchema()) return;
        final float dp = getResources().getDisplayMetrics().density;
        final ThemeManager.Palette p = ThemeManager.getPalette(this);
        final ViewGroup decor = (ViewGroup) getWindow().getDecorView();

        final JSONObject currentConfig = pluginManager.getPluginConfigJson(plugin);
        final Map<String, Object> pendingValues = new LinkedHashMap<>();
        for (PluginSchemaField.ConfigField f : plugin.configSchema) {
            Object cur = currentConfig.opt(f.key);
            pendingValues.put(f.key, cur != null && cur != JSONObject.NULL ? cur : PluginManager.parseTypedValue(f.type, f.defaultValue));
        }

        final FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0x00000000);
        overlay.setClickable(true);
        overlay.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(p.card);
        float topR = 26f * dp;
        sheetBg.setCornerRadii(new float[]{topR, topR, topR, topR, 0, 0, 0, 0});
        sheetBg.setStroke((int) Math.max(1, dp), p.cardBorder);
        sheet.setBackground(sheetBg);
        sheet.setPadding((int) (20 * dp), (int) (12 * dp), (int) (20 * dp), (int) (24 * dp));
        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        sheet.setLayoutParams(sheetLp);

        View handle = new View(this);
        handle.setBackground(ThemeManager.makeRoundedBg(this, p.cardBorder, 0, 999f, 0));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams((int) (40 * dp), (int) (4 * dp));
        hLp.gravity = Gravity.CENTER_HORIZONTAL;
        hLp.bottomMargin = (int) (14 * dp);
        handle.setLayoutParams(hLp);
        sheet.addView(handle);

        TextView tvHead = new TextView(this);
        tvHead.setText("配置 · " + plugin.name);
        tvHead.setTextSize(17.5f);
        tvHead.setTypeface(null, Typeface.BOLD);
        tvHead.setTextColor(p.textPrimary);
        sheet.addView(tvHead);

        TextView tvSub = new TextView(this);
        tvSub.setText("由插件 configSchema 自动生成，保存后实时推送 config.changed 事件");
        tvSub.setTextSize(12f);
        tvSub.setTextColor(p.textSecondary);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = (int) (4 * dp);
        subLp.bottomMargin = (int) (14 * dp);
        tvSub.setLayoutParams(subLp);
        sheet.addView(tvSub);

        ScrollView formScroll = new ScrollView(this);
        formScroll.setVerticalScrollBarEnabled(false);
        int maxScrollH = (int) (getResources().getDisplayMetrics().heightPixels * 0.56f);
        formScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout formBox = new LinearLayout(this);
        formBox.setOrientation(LinearLayout.VERTICAL);

        final Map<String, EditText> textInputs = new LinkedHashMap<>();

        for (final PluginSchemaField.ConfigField field : plugin.configSchema) {
            LinearLayout itemBox = new LinearLayout(this);
            itemBox.setOrientation(LinearLayout.VERTICAL);
            itemBox.setPadding((int) (14 * dp), (int) (12 * dp), (int) (14 * dp), (int) (12 * dp));
            itemBox.setBackground(ThemeManager.makeRoundedBg(this, p.pillBg, p.cardBorder, 16f, 1));
            LinearLayout.LayoutParams ibLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ibLp.bottomMargin = (int) (10 * dp);
            itemBox.setLayoutParams(ibLp);

            if ("boolean".equals(field.type)) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);

                LinearLayout left = new LinearLayout(this);
                left.setOrientation(LinearLayout.VERTICAL);
                left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView lbl = new TextView(this);
                lbl.setText(field.label);
                lbl.setTextSize(14f);
                lbl.setTypeface(null, Typeface.BOLD);
                lbl.setTextColor(p.textPrimary);
                left.addView(lbl);

                if (!field.description.isEmpty()) {
                    TextView d = new TextView(this);
                    d.setText(field.description);
                    d.setTextSize(11.5f);
                    d.setTextColor(p.textSecondary);
                    left.addView(d);
                }
                row.addView(left);

                boolean initVal = Boolean.TRUE.equals(pendingValues.get(field.key))
                        || "true".equalsIgnoreCase(String.valueOf(pendingValues.get(field.key)));
                GlassSwitch sw = new GlassSwitch(this, initVal, p.accent, checked -> pendingValues.put(field.key, checked));
                sw.setThemeColors(p.accent, p.isDark);
                row.addView(sw);
                itemBox.addView(row);
            } else {
                TextView lbl = new TextView(this);
                lbl.setText(field.label);
                lbl.setTextSize(13.5f);
                lbl.setTypeface(null, Typeface.BOLD);
                lbl.setTextColor(p.textPrimary);
                itemBox.addView(lbl);

                if (!field.description.isEmpty()) {
                    TextView d = new TextView(this);
                    d.setText(field.description);
                    d.setTextSize(11.5f);
                    d.setTextColor(p.textSecondary);
                    LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    dLp.topMargin = (int) (2 * dp);
                    d.setLayoutParams(dLp);
                    itemBox.addView(d);
                }

                if ("select".equals(field.type) && !field.options.isEmpty()) {
                    LinearLayout optRow = new LinearLayout(this);
                    optRow.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams orLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    orLp.topMargin = (int) (8 * dp);
                    optRow.setLayoutParams(orLp);

                    final TextView[] optViews = new TextView[field.options.size()];
                    for (int i = 0; i < field.options.size(); i++) {
                        final String opt = field.options.get(i);
                        TextView tv = new TextView(this);
                        tv.setText(opt);
                        tv.setTextSize(12f);
                        tv.setTypeface(null, Typeface.BOLD);
                        tv.setGravity(Gravity.CENTER);
                        tv.setPadding((int) (10 * dp), (int) (8 * dp), (int) (10 * dp), (int) (8 * dp));
                        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                        if (i > 0) tLp.leftMargin = (int) (6 * dp);
                        tv.setLayoutParams(tLp);
                        optViews[i] = tv;
                        optRow.addView(tv);
                    }
                    final Runnable refreshOpts = () -> {
                        String cur = String.valueOf(pendingValues.get(field.key));
                        for (int i = 0; i < field.options.size(); i++) {
                            boolean sel = field.options.get(i).equals(cur);
                            optViews[i].setBackground(ThemeManager.makeRoundedBg(this,
                                    sel ? p.accent : p.card, sel ? 0 : p.cardBorder, 10f, sel ? 0 : 1));
                            optViews[i].setTextColor(sel ? (p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE) : p.textPrimary);
                        }
                    };
                    for (int i = 0; i < field.options.size(); i++) {
                        final String opt = field.options.get(i);
                        optViews[i].setOnClickListener(v -> {
                            pendingValues.put(field.key, opt);
                            refreshOpts.run();
                        });
                    }
                    refreshOpts.run();
                    itemBox.addView(optRow);
                } else {
                    EditText et = new EditText(this);
                    et.setText(String.valueOf(pendingValues.get(field.key)));
                    et.setTextSize(13.5f);
                    et.setTextColor(p.textPrimary);
                    et.setHintTextColor(p.textSecondary);
                    et.setSingleLine(true);
                    if ("number".equals(field.type)) {
                        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
                    }
                    et.setPadding((int) (12 * dp), (int) (9 * dp), (int) (12 * dp), (int) (9 * dp));
                    et.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, 12f, 1));
                    LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    etLp.topMargin = (int) (8 * dp);
                    et.setLayoutParams(etLp);
                    textInputs.put(field.key, et);
                    itemBox.addView(et);
                }
            }
            formBox.addView(itemBox);
        }

        formScroll.addView(formBox);
        formScroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t > maxScrollH) {
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                lp.height = maxScrollH;
                v.setLayoutParams(lp);
            }
        });
        sheet.addView(formScroll);

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.topMargin = (int) (14 * dp);
        footer.setLayoutParams(fLp);

        final Runnable dismiss = () -> {
            activeSheetDismiss = null;
            sheet.animate().translationY(sheet.getHeight() + 80 * dp).setDuration(200)
                    .setInterpolator(new DecelerateInterpolator()).start();
            overlay.animate().alpha(0f).setDuration(200).withEndAction(() -> decor.removeView(overlay)).start();
        };
        activeSheetDismiss = dismiss;
        overlay.setOnClickListener(v -> dismiss.run());

        TextView btnReset = makePillButton("恢复默认", p.pillBg, p.textPrimary, dp);
        btnReset.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (44 * dp), 0.9f));
        btnReset.setOnClickListener(v -> {
            pluginManager.resetPluginConfig(plugin.id);
            dismiss.run();
            Toast.makeText(this, "已恢复默认配置", Toast.LENGTH_SHORT).show();
            rebuildPluginList();
        });
        footer.addView(btnReset);

        View sp = new View(this);
        sp.setLayoutParams(new LinearLayout.LayoutParams((int) (10 * dp), 1));
        footer.addView(sp);

        TextView btnSave = makePillButton("保存配置", p.accent, p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE, dp);
        btnSave.setLayoutParams(new LinearLayout.LayoutParams(0, (int) (44 * dp), 1.3f));
        btnSave.setOnClickListener(v -> {
            JSONObject out = new JSONObject();
            for (PluginSchemaField.ConfigField f : plugin.configSchema) {
                try {
                    if (textInputs.containsKey(f.key)) {
                        String raw = textInputs.get(f.key).getText().toString().trim();
                        out.put(f.key, PluginManager.parseTypedValue(f.type, raw));
                    } else {
                        out.put(f.key, pendingValues.get(f.key));
                    }
                } catch (Throwable ignored) {}
            }
            pluginManager.savePluginConfig(plugin, out);
            dismiss.run();
            Toast.makeText(this, "已保存「" + plugin.name + "」配置", Toast.LENGTH_SHORT).show();
            rebuildPluginList();
        });
        footer.addView(btnSave);
        sheet.addView(footer);

        overlay.addView(sheet);
        decor.addView(overlay);
        overlay.setBackgroundColor(0x88000000);
        overlay.setAlpha(0f);
        sheet.setTranslationY(420 * dp);
        overlay.animate().alpha(1f).setDuration(220).start();
        sheet.animate().translationY(0f).setDuration(260).setInterpolator(new DecelerateInterpolator(1.6f)).start();
    }
}
