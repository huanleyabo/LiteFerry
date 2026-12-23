package com.liteferry.app;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import com.liteferry.app.plugin.LiteFerryPlugin;
import com.liteferry.app.plugin.PluginCardSpec;
import com.liteferry.app.plugin.PluginCenterActivity;
import com.liteferry.app.plugin.PluginManager;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import com.liteferry.app.nas.NasService;
import com.liteferry.app.tunnel.CloudflaredService;
import com.liteferry.app.tunnel.WebDavToFtpGateway;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 轻渡 v5.1.0 分流起始页：
 * - 统一悬浮液态玻璃顶栏（与极速快传、掌上 NAS 共享同一视觉语法）
 * - 明显可感知的触感按压回弹与页面过渡动效
 * - 全定制「美化主题」底部抽屉工作台（告别原生 AlertDialog，液态玻璃仅保留单一开关）
 */
public class LauncherActivity extends Activity {

    private static boolean hasPlayedSplash = false;
    private boolean isSplashPlaying = false;
    private boolean skipNextResumeThemeApply = false;

    private View launcherRoot, launcherBackdropLayer;
    private LiquidSplashView liquidSplashView;
    private final java.util.concurrent.ExecutorService overviewExec = java.util.concurrent.Executors.newSingleThreadExecutor();

    private View launcherHeader, divOverview, divTheme;
    private ScrollView launcherScroll;
    private LinearLayout cardTransfer, cardNas, cardTunnel, cardOverview, cardPlugins, cardAbout, cardThemeStudio, containerBuiltInPlugins, containerExternalPlugins;
    private TextView tvPluginCardTitle, tvPluginCardDesc, tvPluginCardBadge, tvPluginCardArrow;
    private TextView tvAboutCardTitle, tvAboutCardDesc, tvAboutCardArrow, tvLauncherFooter;
    private LiquidGlassView launcherTopGlassBar;
    private View glassTransferCta, glassNasCta, glassTunnelCta, glassThemeCta;
    private LiquidGlassHost glassHost;
    private LauncherMotionController motionController;
    private Runnable activeThemeSheetDismiss = null;

    private View ivLauncherLogo;
    private LinearLayout rowTransferTags, rowNasTags, rowTunnelTags;
    private TextView tvBrand, tvBrandEn, tvVer, tvHeroTitle, tvSubtitle, btnThemeStudio;
    private TextView tvTransferTitle, tvTransferDesc, tvTransferBadge, btnTransferCta;
    private TextView tvNasTitle, tvNasDesc, tvNasBadge, btnNasCta;
    private TextView tvTunnelTitle, tvTunnelDesc, tvTunnelBadge, btnTunnelCta;
    private TextView tvThemeCardTitle, tvThemeCardDesc, tvThemeCardBadge;
    private Button btnLauncherKaShizuku, btnLauncherKaDhizuku, btnLauncherKaRoot, btnLauncherBatteryOpt;
    private TextView tvIpLabel, tvLauncherIp, tvStorageLabel, tvLauncherStorage, tvLauncherKeepAlive;

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (activeThemeSheetDismiss != null) {
            activeThemeSheetDismiss.run();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_launcher);

        bindViews();
        clipLogoRounded();

        // 全链路 3D 液态玻璃动效引擎：等深 3D 倾斜 + 动态棱边高光 + 触点光学镜面 + 弹簧回弹
        motionController = new LauncherMotionController(this);
        motionController.attachCard3DGlassTilt(cardTransfer, true);
        motionController.attachCard3DGlassTilt(cardNas, false);
        motionController.attachCard3DGlassTilt(cardTunnel, true);
        motionController.attachCard3DGlassTilt(cardOverview, false);
        motionController.attachCard3DGlassTilt(cardPlugins, false);
        motionController.attachCard3DGlassTilt(cardAbout, false);
        motionController.attachCtaMotion(glassTransferCta, btnTransferCta, cardTransfer);
        motionController.attachCtaMotion(glassNasCta, btnNasCta, cardNas);
        motionController.attachCtaMotion(glassTunnelCta, btnTunnelCta, cardTunnel);
        motionController.attachCtaMotion(glassThemeCta, btnThemeStudio, cardOverview);

        View.OnClickListener openTransfer = v -> {
            try {
                PredictiveBackHelper.captureLauncherBackdrop(this);
                startActivity(new Intent(this, MainActivity.class));
                overridePendingTransition(R.anim.page_enter, R.anim.page_exit);
            } catch (Throwable t) {
                Toast.makeText(this, "打开极速快传失败：" + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        };
        View.OnClickListener openNas = v -> {
            PredictiveBackHelper.captureLauncherBackdrop(this);
                startActivity(new Intent(this, NasActivity.class));
            overridePendingTransition(R.anim.page_enter, R.anim.page_exit);
        };
        View.OnClickListener openTunnel = v -> {
            PredictiveBackHelper.captureLauncherBackdrop(this);
                startActivity(new Intent(this, TunnelActivity.class));
            overridePendingTransition(R.anim.page_enter, R.anim.page_exit);
        };
        if (glassTransferCta != null) glassTransferCta.setOnClickListener(openTransfer);
        if (btnTransferCta != null) btnTransferCta.setOnClickListener(openTransfer);
        if (glassNasCta != null) glassNasCta.setOnClickListener(openNas);
        if (btnNasCta != null) btnNasCta.setOnClickListener(openNas);
        if (glassTunnelCta != null) glassTunnelCta.setOnClickListener(openTunnel);
        if (btnTunnelCta != null) btnTunnelCta.setOnClickListener(openTunnel);
        if (glassThemeCta != null) glassThemeCta.setOnClickListener(v -> showThemeStudioSheet());
        if (btnThemeStudio != null) btnThemeStudio.setOnClickListener(v -> showThemeStudioSheet());
        setupGlobalKeepAlive();
        setupPluginCenterCard();
        setupAboutCard();

        // 状态标签独立点击：中心微光闪烁 + 弹性回弹（不误触跳转）
        setupBadgeQuickToggle();

        glassHost = new LiquidGlassHost(this, launcherBackdropLayer, launcherTopGlassBar);
        ThemeManager.attachTactileFeedbackTree(findViewById(android.R.id.content));
        glassHost.attachScrollView(launcherScroll);
        motionController.attachScrollDepthPhysics(launcherScroll, launcherHeader, launcherTopGlassBar);

        applyTheme();
        skipNextResumeThemeApply = true;
        if (getIntent() != null && getIntent().getData() != null) {
            PluginManager.getInstance(this).handleDeepLink(this, getIntent().getData());
        }

        // 开屏视图按需懒加载，播完即销毁并释放图标位图与 AGSL 着色器内存

        int splashStyle = ThemeManager.getSplashStyle(this);
        if (!hasPlayedSplash && splashStyle != 2) {
            hasPlayedSplash = true;
            playLaunchAnimation(splashStyle);
        } else {
            playCardEntranceStagger();
        }

        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 201);
            }
        }
    }

    private void bindViews() {
        launcherRoot = findViewById(R.id.launcherRoot);
        launcherBackdropLayer = findViewById(R.id.launcherBackdropLayer);

        launcherScroll = findViewById(R.id.launcherScroll);
        launcherHeader = findViewById(R.id.launcherHeader);
        launcherTopGlassBar = findViewById(R.id.launcherTopGlassBar);
        if (launcherTopGlassBar != null) launcherTopGlassBar.setPreset(LiquidGlassView.Preset.NAV_BAR);
        ivLauncherLogo = findViewById(R.id.ivLauncherLogo);
        tvBrand = findViewById(R.id.tvLauncherBrand);
        tvBrandEn = findViewById(R.id.tvLauncherBrandEn);
        tvVer = findViewById(R.id.tvLauncherVer);
        tvHeroTitle = findViewById(R.id.tvLauncherHeroTitle);
        tvSubtitle = findViewById(R.id.tvLauncherSubtitle);
        btnThemeStudio = findViewById(R.id.btnThemeStudio);

        cardTransfer = findViewById(R.id.cardLaunchTransfer);
        tvTransferTitle = findViewById(R.id.tvTransferTitle);
        tvTransferDesc = findViewById(R.id.tvTransferDesc);
        tvTransferBadge = findViewById(R.id.tvTransferBadge);
        rowTransferTags = findViewById(R.id.rowTransferTags);
        glassTransferCta = findViewById(R.id.glassTransferCta);
        btnTransferCta = findViewById(R.id.btnTransferCta);

        cardNas = findViewById(R.id.cardLaunchNas);
        tvNasTitle = findViewById(R.id.tvNasTitle);
        tvNasDesc = findViewById(R.id.tvNasDesc);
        tvNasBadge = findViewById(R.id.tvNasBadge);
        rowNasTags = findViewById(R.id.rowNasTags);
        glassNasCta = findViewById(R.id.glassNasCta);
        btnNasCta = findViewById(R.id.btnNasCta);

        cardTunnel = findViewById(R.id.cardLaunchTunnel);
        tvTunnelTitle = findViewById(R.id.tvTunnelTitle);
        tvTunnelDesc = findViewById(R.id.tvTunnelDesc);
        tvTunnelBadge = findViewById(R.id.tvTunnelBadge);
        rowTunnelTags = findViewById(R.id.rowTunnelTags);
        glassTunnelCta = findViewById(R.id.glassTunnelCta);
        btnTunnelCta = findViewById(R.id.btnTunnelCta);

        cardOverview = findViewById(R.id.cardLauncherOverview);
        cardThemeStudio = null;
        divTheme = findViewById(R.id.divLauncherTheme);
        tvThemeCardTitle = findViewById(R.id.tvThemeCardTitle);
        tvThemeCardDesc = findViewById(R.id.tvThemeCardDesc);
        tvThemeCardBadge = findViewById(R.id.tvThemeCardBadge);
        glassThemeCta = findViewById(R.id.glassThemeCta);
        btnLauncherKaShizuku = findViewById(R.id.btnLauncherKaShizuku);
        btnLauncherKaDhizuku = findViewById(R.id.btnLauncherKaDhizuku);
        btnLauncherKaRoot = findViewById(R.id.btnLauncherKaRoot);
        btnLauncherBatteryOpt = findViewById(R.id.btnLauncherBatteryOpt);
        tvIpLabel = findViewById(R.id.tvLauncherIpLabel);
        tvLauncherIp = findViewById(R.id.tvLauncherIp);
        tvStorageLabel = findViewById(R.id.tvLauncherStorageLabel);
        tvLauncherStorage = findViewById(R.id.tvLauncherStorage);
        divOverview = findViewById(R.id.divLauncherOverview);
        tvLauncherKeepAlive = findViewById(R.id.tvLauncherKeepAlive);

        containerBuiltInPlugins = findViewById(R.id.containerBuiltInPlugins);
        containerExternalPlugins = findViewById(R.id.containerExternalPlugins);
        cardPlugins = findViewById(R.id.cardLauncherPlugins);
        tvPluginCardTitle = findViewById(R.id.tvPluginCardTitle);
        tvPluginCardDesc = findViewById(R.id.tvPluginCardDesc);
        tvPluginCardBadge = findViewById(R.id.tvPluginCardBadge);
        tvPluginCardArrow = findViewById(R.id.tvPluginCardArrow);
        cardAbout = findViewById(R.id.cardLauncherAbout);
        tvAboutCardTitle = findViewById(R.id.tvAboutCardTitle);
        tvAboutCardDesc = findViewById(R.id.tvAboutCardDesc);
        tvAboutCardArrow = findViewById(R.id.tvAboutCardArrow);
        tvLauncherFooter = findViewById(R.id.tvLauncherFooter);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getData() != null) {
            PluginManager.getInstance(this).handleDeepLink(this, intent.getData());
        }
    }

    private void setupPluginCenterCard() {
        if (cardPlugins != null) {
            cardPlugins.setClickable(true);
            cardPlugins.setOnClickListener(v -> {
                try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                PredictiveBackHelper.captureLauncherBackdrop(this);
                startActivity(new Intent(this, PluginCenterActivity.class));
                overridePendingTransition(R.anim.page_enter, R.anim.page_exit);
            });
        }
    }

    private void applyPluginCustomizationsAndRender(ThemeManager.Palette p, float radius, boolean elev, boolean compact, float dp) {
        PluginManager pm = PluginManager.getInstance(this);
        PluginCardSpec specTransfer = pm.getCardSpecFor(PluginManager.ID_FAST_TRANSFER);
        PluginCardSpec specNas = pm.getCardSpecFor(PluginManager.ID_POCKET_NAS);
        PluginCardSpec specTunnel = pm.getCardSpecFor(PluginManager.ID_NAT_TUNNEL);

        // 仅在用户主动自定义了某张内置卡片时才覆盖样式，未自定义时 100% 保持原生主题效果零干扰
        if (pm.hasCustomCardOverrides(PluginManager.ID_FAST_TRANSFER)) {
            applyBuiltInCardVisual(cardTransfer, tvTransferTitle, tvTransferDesc, rowTransferTags, glassTransferCta, btnTransferCta,
                    specTransfer, p, elev, dp, MainActivity.class);
        } else if (cardTransfer != null) {
            cardTransfer.setVisibility(View.VISIBLE);
            if (rowTransferTags != null) rowTransferTags.setVisibility(View.VISIBLE);
            if (glassTransferCta != null) glassTransferCta.setVisibility(View.VISIBLE);
            if (tvTransferTitle != null) tvTransferTitle.setTextSize(22f);
            cardTransfer.setClickable(false);
        }

        if (pm.hasCustomCardOverrides(PluginManager.ID_POCKET_NAS)) {
            applyBuiltInCardVisual(cardNas, tvNasTitle, tvNasDesc, rowNasTags, glassNasCta, btnNasCta,
                    specNas, p, elev, dp, NasActivity.class);
        } else if (cardNas != null) {
            cardNas.setVisibility(View.VISIBLE);
            if (rowNasTags != null) rowNasTags.setVisibility(View.VISIBLE);
            if (glassNasCta != null) glassNasCta.setVisibility(View.VISIBLE);
            if (tvNasTitle != null) tvNasTitle.setTextSize(22f);
            cardNas.setClickable(false);
        }

        if (pm.hasCustomCardOverrides(PluginManager.ID_NAT_TUNNEL)) {
            applyBuiltInCardVisual(cardTunnel, tvTunnelTitle, tvTunnelDesc, rowTunnelTags, glassTunnelCta, btnTunnelCta,
                    specTunnel, p, elev, dp, TunnelActivity.class);
        } else if (cardTunnel != null) {
            cardTunnel.setVisibility(View.VISIBLE);
            if (rowTunnelTags != null) rowTunnelTags.setVisibility(View.VISIBLE);
            if (glassTunnelCta != null) glassTunnelCta.setVisibility(View.VISIBLE);
            if (tvTunnelTitle != null) tvTunnelTitle.setTextSize(21f);
            cardTunnel.setClickable(false);
        }

        boolean anyCustomBuiltInLayout = (specTransfer.span == PluginCardSpec.Span.SPAN_1X1)
                || (specNas.span == PluginCardSpec.Span.SPAN_1X1)
                || (specTunnel.span == PluginCardSpec.Span.SPAN_1X1)
                || (containerBuiltInPlugins != null && containerBuiltInPlugins.getChildCount() != 3);
        if (anyCustomBuiltInLayout) {
            relayoutBuiltInPluginCards(
                    new LinearLayout[]{cardTransfer, cardNas, cardTunnel},
                    new PluginCardSpec[]{specTransfer, specNas, specTunnel},
                    dp);
        }

        java.util.List<LiteFerryPlugin> externals = pm.getExternalPlugins();
        if (tvPluginCardBadge != null) {
            tvPluginCardBadge.setText(externals.isEmpty() ? "3 内置" : ("3 内置 · " + externals.size() + " 扩展"));
        }
        if (cardPlugins != null) {
            int padH = (int) ((compact ? 18 : 22) * dp);
            int padV = (int) ((compact ? 15 : 18) * dp);
            cardPlugins.setPadding(padH, padV, padH, padV);
            cardPlugins.setElevation(elev ? 1.5f * dp : 0f);
            ThemeManager.applySoftShadowTint(cardPlugins, p.isDark);
            cardPlugins.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));
            if (tvPluginCardTitle != null) tvPluginCardTitle.setTextColor(p.textPrimary);
            if (tvPluginCardDesc != null) tvPluginCardDesc.setTextColor(p.textSecondary);
            if (tvPluginCardBadge != null) {
                int softBg = Color.argb(p.isDark ? 48 : 24, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent));
                tvPluginCardBadge.setBackground(ThemeManager.makeRoundedBg(this, softBg, 0, 999f, 0));
                tvPluginCardBadge.setTextColor(p.accent);
            }
            if (tvPluginCardArrow != null) {
                int arrowColor = Color.argb(p.isDark ? 130 : 150, Color.red(p.textSecondary), Color.green(p.textSecondary), Color.blue(p.textSecondary));
                tvPluginCardArrow.setTextColor(arrowColor);
            }
        }
        renderExternalPluginCards(externals, pm, p, radius, elev, dp);
    }

    private void relayoutBuiltInPluginCards(LinearLayout[] cards, PluginCardSpec[] specs, float dp) {
        if (containerBuiltInPlugins == null) return;
        for (LinearLayout c : cards) {
            if (c != null && c.getParent() instanceof ViewGroup) {
                ((ViewGroup) c.getParent()).removeView(c);
            }
        }
        containerBuiltInPlugins.removeAllViews();

        java.util.List<Integer> visIdx = new java.util.ArrayList<>();
        for (int i = 0; i < cards.length; i++) {
            if (cards[i] != null && specs[i] != null && specs[i].visible) {
                cards[i].setVisibility(View.VISIBLE);
                visIdx.add(i);
            } else if (cards[i] != null) {
                cards[i].setVisibility(View.GONE);
            }
        }

        int pos = 0;
        while (pos < visIdx.size()) {
            int idx = visIdx.get(pos);
            LinearLayout card = cards[idx];
            PluginCardSpec spec = specs[idx];
            if (spec.span == PluginCardSpec.Span.SPAN_1X1) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = (int) (14 * dp);
                row.setLayoutParams(rLp);

                int minSquareH = (int) (136 * dp);
                card.setMinimumHeight(minSquareH);
                LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                card.setLayoutParams(leftLp);
                row.addView(card);

                View gap = new View(this);
                gap.setLayoutParams(new LinearLayout.LayoutParams((int) (12 * dp), 1));
                row.addView(gap);

                if (pos + 1 < visIdx.size() && specs[visIdx.get(pos + 1)].span == PluginCardSpec.Span.SPAN_1X1) {
                    LinearLayout rightCard = cards[visIdx.get(pos + 1)];
                    rightCard.setMinimumHeight(minSquareH);
                    rightCard.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    row.addView(rightCard);
                    pos += 2;
                } else {
                    View emptyHalf = new View(this);
                    emptyHalf.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
                    row.addView(emptyHalf);
                    pos += 1;
                }
                containerBuiltInPlugins.addView(row);
            } else {
                card.setMinimumHeight(0);
                LinearLayout.LayoutParams fullLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                fullLp.bottomMargin = (int) (16 * dp);
                card.setLayoutParams(fullLp);
                containerBuiltInPlugins.addView(card);
                pos += 1;
            }
        }
    }

    private void applyBuiltInCardVisual(LinearLayout card, TextView title, TextView desc,
                                        LinearLayout tagsRow, View ctaWrap, TextView ctaBtn,
                                        PluginCardSpec spec, ThemeManager.Palette p, boolean elev, float dp,
                                        final Class<?> targetActivity) {
        if (card == null || spec == null) return;
        card.setVisibility(spec.visible ? View.VISIBLE : View.GONE);
        if (!spec.visible) return;

        boolean isSquare = spec.span == PluginCardSpec.Span.SPAN_1X1;
        boolean isCompactRow = spec.span == PluginCardSpec.Span.SPAN_2X1;
        int pad = (int) ((isSquare ? 15 : (isCompactRow ? 18 : 22)) * dp);
        card.setPadding(pad, pad, pad, pad);
        card.setElevation(elev ? (spec.surfaceStyle == PluginCardSpec.SurfaceStyle.DARK_HERO ? 3f : 2f) * dp : 0f);
        ThemeManager.applySoftShadowTint(card, p.isDark);

        int effAccent = spec.accentColor != 0 ? spec.accentColor : p.accent;
        float r = spec.cornerRadiusDp;
        boolean darkSurface = spec.surfaceStyle == PluginCardSpec.SurfaceStyle.DARK_HERO;

        if (spec.surfaceStyle == PluginCardSpec.SurfaceStyle.DARK_HERO) {
            card.setBackground(ThemeManager.makeRoundedBg(this, p.heroBg, p.isDark ? p.cardBorder : 0, r, p.isDark ? 1 : 0));
        } else if (spec.surfaceStyle == PluginCardSpec.SurfaceStyle.LIQUID_GLASS) {
            int gBg = p.isDark ? Color.argb(178, 30, 36, 48) : Color.argb(215, 255, 255, 255);
            int gStroke = Color.argb(p.isDark ? 105 : 185, 255, 255, 255);
            card.setBackground(ThemeManager.makeRoundedBg(this, gBg, gStroke, r, 1));
        } else if (spec.surfaceStyle == PluginCardSpec.SurfaceStyle.ACCENT_TINT) {
            int tBg = Color.argb(p.isDark ? 52 : 24, Color.red(effAccent), Color.green(effAccent), Color.blue(effAccent));
            int tStroke = Color.argb(p.isDark ? 115 : 88, Color.red(effAccent), Color.green(effAccent), Color.blue(effAccent));
            card.setBackground(ThemeManager.makeRoundedBg(this, tBg, tStroke, r, 1));
        } else {
            card.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, r, 1));
        }

        if (title != null) {
            title.setTextColor(darkSurface ? p.heroText : p.textPrimary);
            title.setTextSize(isSquare ? 16.5f : 21.5f);
        }
        if (desc != null) {
            desc.setTextColor(darkSurface ? p.heroSub : p.textSecondary);
            desc.setMaxLines(isSquare ? 2 : (isCompactRow ? 2 : 5));
        }
        if (tagsRow != null) {
            tagsRow.setVisibility((isSquare || isCompactRow) ? View.GONE : View.VISIBLE);
            styleTagRow(tagsRow, darkSurface ? p.heroChipBg : p.pillBg, darkSurface ? 0xFFE4E4E7 : p.textPrimary);
        }
        if (ctaWrap != null && ctaBtn != null) {
            ctaWrap.setVisibility(isSquare ? View.GONE : View.VISIBLE);
            if (darkSurface) {
                ctaWrap.setBackground(ThemeManager.makeRoundedBg(this, Color.WHITE, 0, 999f, 0));
                ctaBtn.setTextColor(0xFF111113);
            } else {
                ctaWrap.setBackground(ThemeManager.makePrimaryPillBg(this, effAccent, 999f));
                ctaBtn.setTextColor(effAccent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
            }
        }
        // 1x1 隐藏底部 CTA 时，允许直接点击卡片本体进入
        card.setClickable(isSquare);
        if (isSquare && targetActivity != null) {
            card.setOnClickListener(v -> {
                PredictiveBackHelper.captureLauncherBackdrop(this);
                startActivity(new Intent(this, targetActivity));
                overridePendingTransition(R.anim.page_enter, R.anim.page_exit);
            });
        } else {
            card.setOnClickListener(null);
        }
    }

    private void renderExternalPluginCards(java.util.List<LiteFerryPlugin> externals, PluginManager pm,
                                           ThemeManager.Palette p, float radius, boolean elev, float dp) {
        if (containerExternalPlugins == null) return;
        containerExternalPlugins.setClipChildren(false);
        containerExternalPlugins.setClipToPadding(false);
        containerExternalPlugins.removeAllViews();
        java.util.List<LiteFerryPlugin> visibleList = new java.util.ArrayList<>();
        for (LiteFerryPlugin ep : externals) {
            if (ep.cardSpec != null && ep.cardSpec.visible) visibleList.add(ep);
        }
        java.util.List<PluginManager.DeclaredSlotEntry> quickSlots = pm.getDeclaredSlots("launcher.quick_bar");
        if (visibleList.isEmpty() && quickSlots.isEmpty()) {
            containerExternalPlugins.setVisibility(View.GONE);
            return;
        }
        containerExternalPlugins.setVisibility(View.VISIBLE);

        // v7.0 声明式首页 UI 槽位（launcher.quick_bar）
        if (!quickSlots.isEmpty()) {
            android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            hsv.setClipChildren(false);
            hsv.setClipToPadding(false);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hLp.bottomMargin = (int) (12 * dp);
            hsv.setLayoutParams(hLp);

            LinearLayout strip = new LinearLayout(this);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setGravity(Gravity.CENTER_VERTICAL);
            for (int si = 0; si < quickSlots.size(); si++) {
                final PluginManager.DeclaredSlotEntry entry = quickSlots.get(si);
                int slotAccent = entry.plugin.cardSpec != null && entry.plugin.cardSpec.accentColor != 0
                        ? entry.plugin.cardSpec.accentColor : p.accent;
                LinearLayout pill = new LinearLayout(this);
                pill.setOrientation(LinearLayout.HORIZONTAL);
                pill.setGravity(Gravity.CENTER_VERTICAL);
                pill.setPadding((int) (13 * dp), (int) (8 * dp), (int) (13 * dp), (int) (8 * dp));
                pill.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, 999f, 1));
                pill.setElevation(elev ? 1.2f * dp : 0f);
                ThemeManager.applySoftShadowTint(pill, p.isDark);
                LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (si > 0) pLp.leftMargin = (int) (8 * dp);
                pill.setLayoutParams(pLp);

                View dot = new View(this);
                dot.setBackground(ThemeManager.makeRoundedBg(this, slotAccent, 0, 999f, 0));
                LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams((int) (7 * dp), (int) (7 * dp));
                dotLp.rightMargin = (int) (7 * dp);
                dot.setLayoutParams(dotLp);
                pill.addView(dot);

                TextView tvLabel = new TextView(this);
                tvLabel.setText(entry.slot.label);
                tvLabel.setTextSize(12.5f);
                tvLabel.setTypeface(null, Typeface.BOLD);
                tvLabel.setTextColor(p.textPrimary);
                pill.addView(tvLabel);

                if (entry.slot.badge != null && !entry.slot.badge.isEmpty()) {
                    TextView tvB = new TextView(this);
                    tvB.setText(entry.slot.badge);
                    tvB.setTextSize(10f);
                    tvB.setTypeface(null, Typeface.BOLD);
                    tvB.setTextColor(slotAccent);
                    int bBg = Color.argb(p.isDark ? 45 : 22, Color.red(slotAccent), Color.green(slotAccent), Color.blue(slotAccent));
                    tvB.setBackground(ThemeManager.makeRoundedBg(this, bBg, 0, 999f, 0));
                    tvB.setPadding((int) (6 * dp), (int) (2 * dp), (int) (6 * dp), (int) (2 * dp));
                    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    bLp.leftMargin = (int) (7 * dp);
                    tvB.setLayoutParams(bLp);
                    pill.addView(tvB);
                }

                pill.setClickable(true);
                pill.setOnClickListener(v -> {
                    try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                    pm.launchPlugin(LauncherActivity.this, entry.plugin, entry.slot.action);
                });
                strip.addView(pill);
            }
            hsv.addView(strip);
            containerExternalPlugins.addView(hsv);
        }
        int i = 0;
        while (i < visibleList.size()) {
            LiteFerryPlugin cur = visibleList.get(i);
            if (cur.cardSpec.span == PluginCardSpec.Span.SPAN_1X1) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = (int) (14 * dp);
                row.setLayoutParams(rLp);

                int minSquareH = (int) (132 * dp);
                View left = buildExternalPluginCardView(cur, pm, p, elev, dp, true);
                left.setMinimumHeight(minSquareH);
                left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(left);

                View gap = new View(this);
                gap.setLayoutParams(new LinearLayout.LayoutParams((int) (12 * dp), 1));
                row.addView(gap);

                if (i + 1 < visibleList.size() && visibleList.get(i + 1).cardSpec.span == PluginCardSpec.Span.SPAN_1X1) {
                    View right = buildExternalPluginCardView(visibleList.get(i + 1), pm, p, elev, dp, true);
                    right.setMinimumHeight(minSquareH);
                    right.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    row.addView(right);
                    i += 2;
                } else {
                    View placeholder = new View(this);
                    placeholder.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
                    row.addView(placeholder);
                    i += 1;
                }
                containerExternalPlugins.addView(row);
            } else {
                View card = buildExternalPluginCardView(cur, pm, p, elev, dp, false);
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cLp.bottomMargin = (int) (16 * dp);
                card.setLayoutParams(cLp);
                containerExternalPlugins.addView(card);
                i += 1;
            }
        }
    }

    private View buildExternalPluginCardView(final LiteFerryPlugin plugin, final PluginManager pm,
                                             ThemeManager.Palette p, boolean elev, float dp, boolean compactSquare) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        int pad = (int) ((compactSquare ? 15 : 20) * dp);
        card.setPadding(pad, pad, pad, pad);
        card.setElevation(elev ? 2.5f * dp : 0f);
        ThemeManager.applySoftShadowTint(card, p.isDark);

        int accent = plugin.cardSpec.accentColor != 0 ? plugin.cardSpec.accentColor : p.accent;
        float r = plugin.cardSpec.cornerRadiusDp;
        boolean darkSurface = plugin.cardSpec.surfaceStyle == PluginCardSpec.SurfaceStyle.DARK_HERO;

        if (darkSurface) {
            card.setBackground(ThemeManager.makeRoundedBg(this, p.heroBg, p.isDark ? p.cardBorder : 0, r, p.isDark ? 1 : 0));
        } else if (plugin.cardSpec.surfaceStyle == PluginCardSpec.SurfaceStyle.LIQUID_GLASS) {
            int bg = p.isDark ? Color.argb(178, 30, 36, 48) : Color.argb(215, 255, 255, 255);
            card.setBackground(ThemeManager.makeRoundedBg(this, bg, Color.argb(p.isDark ? 105 : 185, 255, 255, 255), r, 1));
        } else if (plugin.cardSpec.surfaceStyle == PluginCardSpec.SurfaceStyle.ACCENT_TINT) {
            int bg = Color.argb(p.isDark ? 52 : 24, Color.red(accent), Color.green(accent), Color.blue(accent));
            int border = Color.argb(p.isDark ? 115 : 88, Color.red(accent), Color.green(accent), Color.blue(accent));
            card.setBackground(ThemeManager.makeRoundedBg(this, bg, border, r, 1));
        } else {
            card.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, r, 1));
        }

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(plugin.name);
        tvTitle.setTextSize(compactSquare ? 16f : 19.5f);
        tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        tvTitle.setTextColor(darkSurface ? p.heroText : p.textPrimary);
        tvTitle.setSingleLine(true);
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(tvTitle);

        if (!compactSquare) {
            TextView tvBadge = new TextView(this);
            tvBadge.setText(plugin.cardSpec.badge != null && !plugin.cardSpec.badge.isEmpty() ? plugin.cardSpec.badge : "扩展插件");
            tvBadge.setTextSize(11.5f);
            tvBadge.setTypeface(null, android.graphics.Typeface.BOLD);
            tvBadge.setTextColor(darkSurface ? 0xFFE4E4E7 : accent);
            tvBadge.setPadding((int) (10 * dp), (int) (3.5f * dp), (int) (10 * dp), (int) (3.5f * dp));
            int pillBg = darkSurface ? p.heroChipBg : Color.argb(p.isDark ? 45 : 24, Color.red(accent), Color.green(accent), Color.blue(accent));
            tvBadge.setBackground(ThemeManager.makeRoundedBg(this, pillBg, 0, 999f, 0));
            header.addView(tvBadge);
        }
        card.addView(header);

        TextView tvDesc = new TextView(this);
        tvDesc.setText(plugin.summary);
        tvDesc.setTextSize(compactSquare ? 12f : 13f);
        tvDesc.setTextColor(darkSurface ? p.heroSub : p.textSecondary);
        tvDesc.setLineSpacing(3f, 1f);
        tvDesc.setMaxLines(compactSquare ? 2 : (plugin.cardSpec.span == PluginCardSpec.Span.SPAN_2X2 ? 4 : 2));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = (int) (8 * dp);
        tvDesc.setLayoutParams(dLp);
        card.addView(tvDesc);

        // 与原生核心卡片完全一致的 3D 液态玻璃倾斜 + 棱边高光 + 弹簧回弹动效
        if (motionController != null) {
            motionController.attachCard3DGlassTilt(card, darkSurface);
        }

        if (!compactSquare && plugin.cardSpec.span == PluginCardSpec.Span.SPAN_2X2) {
            FrameLayout ctaWrap = new FrameLayout(this);
            LinearLayout.LayoutParams ctaLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, (int) (46 * dp));
            ctaLp.topMargin = (int) (16 * dp);
            ctaWrap.setLayoutParams(ctaLp);
            ctaWrap.setClickable(true);
            ctaWrap.setFocusable(true);

            TextView cta = new TextView(this);
            cta.setText("进入 " + plugin.name + "  →");
            cta.setTextSize(14f);
            cta.setTypeface(null, android.graphics.Typeface.BOLD);
            cta.setGravity(android.view.Gravity.CENTER);
            cta.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (darkSurface) {
                ctaWrap.setBackground(ThemeManager.makeRoundedBg(this, Color.WHITE, 0, 999f, 0));
                cta.setTextColor(0xFF111113);
            } else {
                ctaWrap.setBackground(ThemeManager.makePrimaryPillBg(this, accent, 999f));
                cta.setTextColor(accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
            }
            ctaWrap.addView(cta);
            card.addView(ctaWrap);

            if (motionController != null) {
                motionController.attachCtaMotion(ctaWrap, cta, card);
            }
            View.OnClickListener openExt = v -> pm.launchPlugin(LauncherActivity.this, plugin);
            ctaWrap.setOnClickListener(openExt);
            cta.setOnClickListener(openExt);
        } else {
            card.setClickable(true);
            card.setOnClickListener(v -> pm.launchPlugin(LauncherActivity.this, plugin));
        }
        return card;
    }

    private void setupAboutCard() {
        String verName = "6.1.1";
        try {
            verName = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {}
        if (tvVer != null) tvVer.setText("v" + verName);
        if (tvLauncherFooter != null) {
            tvLauncherFooter.setText("轻渡 LiteFerry v" + verName);
            tvLauncherFooter.setClickable(false);
            tvLauncherFooter.setOnClickListener(null);
        }
        if (cardAbout != null) {
            attachTactilePress(cardAbout, 0.985f);
            cardAbout.setOnClickListener(v -> {
                try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                PredictiveBackHelper.captureLauncherBackdrop(this);
                startActivity(new Intent(this, AboutActivity.class));
                overridePendingTransition(R.anim.page_enter, R.anim.page_exit);
            });
        }
    }

    private void setupBadgeQuickToggle() {
        // 状态标签仅保留纯净的微弹 + 中心微光闪烁动效（不跳转、不擅自启停服务）
        TextView[] statusBadges = {tvTransferBadge, tvNasBadge, tvTunnelBadge};
        for (TextView badge : statusBadges) {
            if (badge == null) continue;
            badge.setClickable(true);
            badge.setOnClickListener(v -> {
                if (v.getBackground() instanceof LiquidGlassButtonDrawable) {
                    ((LiquidGlassButtonDrawable) v.getBackground()).triggerFlash();
                }
                v.animate().cancel();
                v.animate().scaleX(1.06f).scaleY(1.06f).setDuration(90)
                        .setInterpolator(new DecelerateInterpolator(2.0f))
                        .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(210)
                                .setInterpolator(new OvershootInterpolator(2.0f)).start())
                        .start();
                try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
            });
        }
        // 卡片底部技术特性小标签：克制微弹 + 中心微光闪烁 + 手指移出即恢复
        LinearLayout[] tagRows = {rowTransferTags, rowNasTags, rowTunnelTags};
        for (LinearLayout row : tagRows) {
            if (row == null) continue;
            for (int i = 0; i < row.getChildCount(); i++) {
                View tag = row.getChildAt(i);
                tag.setClickable(true);
                attachTactilePress(tag, 0.95f);
                tag.setOnClickListener(tv -> {
                    if (tv.getBackground() instanceof LiquidGlassButtonDrawable) {
                        ((LiquidGlassButtonDrawable) tv.getBackground()).triggerFlash();
                    }
                    try { tv.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                });
            }
        }
    }

    private void attachTactilePress(View target, float pressScale) {
        if (target == null) return;
        target.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                v.animate().cancel();
                v.animate().scaleX(pressScale).scaleY(pressScale).setDuration(95)
                        .setInterpolator(new DecelerateInterpolator(2.0f)).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                v.animate().scaleX(1f).scaleY(1f).setDuration(250)
                        .setInterpolator(new OvershootInterpolator(1.65f)).start();
            }
            return false;
        });
    }

    private void playCardEntranceStagger() {
        if (motionController == null || ThemeManager.isLegacyLowPowerDevice(this)) return;
        View[] cards = {cardTransfer, cardNas, cardTunnel, cardOverview, cardPlugins, cardAbout};
        View[] subTags = {rowTransferTags, rowNasTags, rowTunnelTags, null};
        View[] subCtas = {glassTransferCta, glassNasCta, glassTunnelCta, glassThemeCta};
        motionController.prepareForEntrance(
                launcherTopGlassBar, ivLauncherLogo, tvBrand, tvVer,
                launcherHeader, tvHeroTitle, tvSubtitle,
                cards, subTags, subCtas);
        motionController.playEntranceChoreography(
                launcherTopGlassBar, ivLauncherLogo, tvBrand, tvVer,
                launcherHeader, tvHeroTitle, tvSubtitle,
                cards, subTags, subCtas,
                glassHost, false);
    }

    private void clipLogoRounded() {
        if (ivLauncherLogo == null) return;
        final float r = 10f * getResources().getDisplayMetrics().density;
        ivLauncherLogo.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        ivLauncherLogo.setClipToOutline(true);
    }

    private void applyTheme() {
        ThemeManager.applyWindowChrome(this);
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        float dp = getResources().getDisplayMetrics().density;
        float radius = ThemeManager.getCardRadiusDp(this);
        boolean elev = ThemeManager.isElevationEnabled(this);
        boolean compact = ThemeManager.isCompactEnabled(this);
        int cardPad = (int) ((compact ? 16 : 22) * dp);

        launcherRoot.setBackgroundColor(p.bg);
        launcherBackdropLayer.setBackground(ThemeManager.createStyledBackground(this));
        if (liquidSplashView != null) liquidSplashView.applyTheme(p);

        // Top unified glass bar content
        tvBrand.setTextColor(p.textPrimary);
        tvHeroTitle.setTextColor(p.textPrimary);
        tvSubtitle.setTextColor(p.textSecondary);
        int softAccentBg = Color.argb(p.isDark ? 48 : 26, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent));
        tvVer.setBackground(ThemeManager.makeRoundedBg(this, softAccentBg, 0, 999f, 0));
        tvVer.setTextColor(p.accent);



        // 首页三张核心卡片：一黑一白交替节奏（黑 → 白 → 黑），其余颜色完全遵循当前主题
        // Card 1: 极速快传（深色 Hero 卡）
        cardTransfer.setPadding(cardPad, cardPad, cardPad, cardPad);
        cardTransfer.setElevation(elev ? 3f * dp : 0f);
        ThemeManager.applySoftShadowTint(cardTransfer, p.isDark);
        cardTransfer.setBackground(ThemeManager.makeRoundedBg(this, p.heroBg, p.isDark ? p.cardBorder : 0, radius, p.isDark ? 1 : 0));
        tvTransferTitle.setTextColor(p.heroText);
        tvTransferDesc.setTextColor(p.heroSub);
        btnTransferCta.setBackground(null);
        if (glassTransferCta != null) {
            glassTransferCta.setBackground(ThemeManager.makeRoundedBg(this, Color.WHITE, 0, 999f, 0));
        }
        btnTransferCta.setTextColor(0xFF111113);
        styleTagRow(rowTransferTags, p.heroChipBg, 0xFFE4E4E7);

        // Card 2: 掌上 NAS（浅色主题卡）
        cardNas.setPadding(cardPad, cardPad, cardPad, cardPad);
        cardNas.setElevation(elev ? 2f * dp : 0f);
        ThemeManager.applySoftShadowTint(cardNas, p.isDark);
        cardNas.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));
        tvNasTitle.setTextColor(p.textPrimary);
        tvNasDesc.setTextColor(p.textSecondary);
        btnNasCta.setBackground(null);
        if (glassNasCta != null) {
            glassNasCta.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
        }
        btnNasCta.setTextColor(p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
        styleTagRow(rowNasTags, p.pillBg, p.textPrimary);

        // Card 3: 外网穿透（深色 Hero 卡，与卡片 1/2 形成黑-白-黑交替韵律）
        if (cardTunnel != null) {
            cardTunnel.setPadding(cardPad, cardPad, cardPad, cardPad);
            cardTunnel.setElevation(elev ? 3f * dp : 0f);
            ThemeManager.applySoftShadowTint(cardTunnel, p.isDark);
            cardTunnel.setBackground(ThemeManager.makeRoundedBg(this, p.heroBg, p.isDark ? p.cardBorder : 0, radius, p.isDark ? 1 : 0));
            tvTunnelTitle.setTextColor(p.heroText);
            tvTunnelDesc.setTextColor(p.heroSub);
            btnTunnelCta.setBackground(null);
            if (glassTunnelCta != null) {
                glassTunnelCta.setBackground(ThemeManager.makeRoundedBg(this, Color.WHITE, 0, 999f, 0));
            }
            btnTunnelCta.setTextColor(0xFF111113);
            styleTagRow(rowTunnelTags, p.heroChipBg, 0xFFE4E4E7);
        }

        // Card 4: Overview
        cardOverview.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));
        cardOverview.setElevation(elev ? 1.5f * dp : 0f);
        ThemeManager.applySoftShadowTint(cardOverview, p.isDark);
        tvIpLabel.setTextColor(p.textSecondary);
        tvLauncherIp.setTextColor(p.textPrimary);
        tvStorageLabel.setTextColor(p.textSecondary);
        tvLauncherStorage.setTextColor(p.textPrimary);
        divOverview.setBackgroundColor(p.cardBorder);
        if (divTheme != null) divTheme.setBackgroundColor(p.cardBorder);
        tvLauncherKeepAlive.setTextColor(p.textSecondary);
        Button[] kaBtns = {btnLauncherKaShizuku, btnLauncherKaDhizuku, btnLauncherKaRoot};
        for (Button kb : kaBtns) {
            if (kb != null) {
                kb.setBackground(ThemeManager.makeSecondaryPillBg(this, p, 999f));
                kb.setTextColor(p.textPrimary);
            }
        }
        if (btnLauncherBatteryOpt != null) {
            btnLauncherBatteryOpt.setBackground(ThemeManager.makeSubtlePillBg(this, p, 999f));
            btnLauncherBatteryOpt.setTextColor(p.accent);
        }

        cardOverview.setPadding(cardPad, cardPad, cardPad, cardPad);
        if (tvThemeCardTitle != null) tvThemeCardTitle.setTextColor(p.textPrimary);
        if (tvThemeCardDesc != null) tvThemeCardDesc.setTextColor(p.textSecondary);
        if (tvThemeCardBadge != null) {
            tvThemeCardBadge.setBackground(new LiquidGlassButtonDrawable(
                    this, LiquidGlassButtonDrawable.Style.SECONDARY, p.accent, p.isDark, 999f));
            tvThemeCardBadge.setTextColor(p.textSecondary);
        }
        if (glassThemeCta != null) {
            glassThemeCta.setBackground(ThemeManager.makePrimaryPillBg(this, p.accent, 999f));
        }
        if (btnThemeStudio != null) {
            btnThemeStudio.setTextColor(p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
        }

        // 独立「关于」卡片（顶层卡片风格，与系统与外观卡片一致）
        if (cardAbout != null) {
            int aboutPadH = (int) ((compact ? 18 : 22) * dp);
            int aboutPadV = (int) ((compact ? 15 : 18) * dp);
            cardAbout.setPadding(aboutPadH, aboutPadV, aboutPadH, aboutPadV);
            cardAbout.setElevation(elev ? 1.5f * dp : 0f);
            ThemeManager.applySoftShadowTint(cardAbout, p.isDark);
            cardAbout.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));
            if (tvAboutCardTitle != null) tvAboutCardTitle.setTextColor(p.textPrimary);
            if (tvAboutCardDesc != null) tvAboutCardDesc.setTextColor(p.textSecondary);
            if (tvAboutCardArrow != null) {
                int arrowColor = Color.argb(p.isDark ? 130 : 150, Color.red(p.textSecondary), Color.green(p.textSecondary), Color.blue(p.textSecondary));
                tvAboutCardArrow.setTextColor(arrowColor);
            }
        }
        if (tvLauncherFooter != null) {
            int footerGray = Color.argb(p.isDark ? 128 : 148, Color.red(p.textSecondary), Color.green(p.textSecondary), Color.blue(p.textSecondary));
            tvLauncherFooter.setTextColor(footerGray);
        }
        applyPluginCustomizationsAndRender(p, radius, elev, compact, dp);

        if (motionController != null) {
            motionController.updateCardTheme(cardTransfer, true, p.accent);
            motionController.updateCardTheme(cardNas, p.isDark, p.accent);
            motionController.updateCardTheme(cardTunnel, true, p.accent);
            motionController.updateCardTheme(cardOverview, p.isDark, p.accent);
            motionController.updateCardTheme(cardAbout, p.isDark, p.accent);
            }
        if (glassHost != null) glassHost.applyThemeToControls();
        refreshOverview();
    }

    private void styleTagRow(LinearLayout row, int bg, int textColor) {
        if (row == null) return;
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        boolean onDarkCard = (row == rowTransferTags || row == rowTunnelTags);
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (c instanceof TextView) {
                if (ThemeManager.isLiquidGlassEnabled(this)) {
                    c.setBackground(new LiquidGlassButtonDrawable(
                            this,
                            onDarkCard ? LiquidGlassButtonDrawable.Style.HERO : LiquidGlassButtonDrawable.Style.SECONDARY,
                            p.accent,
                            onDarkCard || p.isDark,
                            999f));
                } else {
                    c.setBackground(ThemeManager.makeRoundedBg(this, bg, 0, 999f, 0));
                }
                ((TextView) c).setTextColor(textColor);
            }
        }
    }

    /**
     * 全定制「美化主题」底部抽屉工作台（零原生 AlertDialog 痕迹）：
     * - 顶部实时预览微缩卡片
     * - 6 套可视化双色主题卡片 + 7 档强调色圆点
     * - 液态玻璃单一开关（无多余调节滑块）
     * - 质感插件开关 + 圆角与启动动效分段选择
     * - 切换任意主题时工作台自身同步实时变色，配弹性滑入滑出动效
     */
    private void showThemeStudioSheet() {
        if (activeThemeSheetDismiss != null) return;
        final ViewGroup decor = getWindow() != null ? (ViewGroup) getWindow().getDecorView() : null;
        if (decor == null) return;
        final float dp = getResources().getDisplayMetrics().density;

        final FrameLayout outer = new FrameLayout(this);
        outer.setClickable(true);
        outer.setFocusable(true);
        outer.setElevation(48f * dp);
        outer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View scrim = new View(this);
        scrim.setBackgroundColor(0x73000000);
        scrim.setAlpha(0f);
        scrim.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        outer.addView(scrim);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.84f);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH);
        clp.gravity = Gravity.BOTTOM;
        container.setLayoutParams(clp);
        container.setClickable(true);
        outer.addView(container);

        // 顶部拖拽指示条
        View dragBar = new View(this);
        LinearLayout.LayoutParams dblp = new LinearLayout.LayoutParams((int) (40 * dp), (int) (4 * dp));
        dblp.gravity = Gravity.CENTER_HORIZONTAL;
        dblp.topMargin = (int) (10 * dp);
        dblp.bottomMargin = (int) (8 * dp);
        dragBar.setLayoutParams(dblp);
        container.addView(dragBar);

        // 顶部标题栏
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding((int) (20 * dp), (int) (4 * dp), (int) (18 * dp), (int) (10 * dp));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvSheetTitle = new TextView(this);
        tvSheetTitle.setText("美化主题");
        tvSheetTitle.setTextSize(20f);
        tvSheetTitle.setTypeface(null, Typeface.BOLD);

        TextView tvSheetSub = new TextView(this);
        tvSheetSub.setTextSize(12f);

        titleCol.addView(tvSheetTitle);
        titleCol.addView(tvSheetSub);

        TextView btnClose = new TextView(this);
        btnClose.setText("✕");
        btnClose.setTextSize(15f);
        btnClose.setTypeface(null, Typeface.BOLD);
        btnClose.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams((int) (34 * dp), (int) (34 * dp));
        btnClose.setLayoutParams(closeLp);
        attachTactilePress(btnClose, 0.88f);

        headerRow.addView(titleCol);
        headerRow.addView(btnClose);
        container.addView(headerRow);

        // 1. 顶部固定「实时外观预览」卡（置顶于滚动区上方，调节下方任意参数时始终实时可见）
        LinearLayout previewBox = new LinearLayout(this);
        previewBox.setOrientation(LinearLayout.VERTICAL);
        previewBox.setPadding((int) (13 * dp), (int) (10 * dp), (int) (13 * dp), (int) (10 * dp));
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pblp.leftMargin = (int) (20 * dp);
        pblp.rightMargin = (int) (20 * dp);
        pblp.bottomMargin = (int) (8 * dp);
        previewBox.setLayoutParams(pblp);

        LinearLayout previewTop = new LinearLayout(this);
        previewTop.setOrientation(LinearLayout.HORIZONTAL);
        previewTop.setGravity(Gravity.CENTER_VERTICAL);
        TextView previewTitle = new TextView(this);
        previewTitle.setText("实时外观预览");
        previewTitle.setTextSize(12f);
        previewTitle.setTypeface(null, Typeface.BOLD);
        previewTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView previewGlassPill = new TextView(this);
        previewGlassPill.setTextSize(10.5f);
        previewGlassPill.setTypeface(null, Typeface.BOLD);
        previewGlassPill.setPadding((int) (9 * dp), (int) (2.5f * dp), (int) (9 * dp), (int) (2.5f * dp));
        previewTop.addView(previewTitle);
        previewTop.addView(previewGlassPill);

        // 三卡黑·白·黑等高微缩预览行
        LinearLayout previewCardsRow = new LinearLayout(this);
        previewCardsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams pcrlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pcrlp.topMargin = (int) (8 * dp);
        previewCardsRow.setLayoutParams(pcrlp);

        LinearLayout miniHero = new LinearLayout(this);
        miniHero.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mhlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        mhlp.rightMargin = (int) (6 * dp);
        miniHero.setLayoutParams(mhlp);
        TextView miniHeroT = new TextView(this);
        miniHeroT.setText("极速快传");
        miniHeroT.setTextSize(11f);
        miniHeroT.setTypeface(null, Typeface.BOLD);
        miniHeroT.setSingleLine(true);
        TextView miniHeroBadge = new TextView(this);
        miniHeroBadge.setText("运行中");
        miniHeroBadge.setTextSize(9f);
        miniHeroBadge.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams mhbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mhbLp.topMargin = (int) (5 * dp);
        miniHeroBadge.setLayoutParams(mhbLp);
        miniHero.addView(miniHeroT);
        miniHero.addView(miniHeroBadge);

        LinearLayout miniNas = new LinearLayout(this);
        miniNas.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mnlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        mnlp.rightMargin = (int) (6 * dp);
        miniNas.setLayoutParams(mnlp);
        TextView miniNasT = new TextView(this);
        miniNasT.setText("掌上 NAS");
        miniNasT.setTextSize(11f);
        miniNasT.setTypeface(null, Typeface.BOLD);
        miniNasT.setSingleLine(true);
        TextView miniNasBtn = new TextView(this);
        miniNasBtn.setText("进入");
        miniNasBtn.setTextSize(9f);
        miniNasBtn.setTypeface(null, Typeface.BOLD);
        miniNasBtn.setGravity(Gravity.CENTER);
        miniNasBtn.setPadding((int) (8 * dp), (int) (2f * dp), (int) (8 * dp), (int) (2f * dp));
        LinearLayout.LayoutParams mnbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mnbLp.topMargin = (int) (5 * dp);
        miniNasBtn.setLayoutParams(mnbLp);
        miniNas.addView(miniNasT);
        miniNas.addView(miniNasBtn);

        LinearLayout miniTunnel = new LinearLayout(this);
        miniTunnel.setOrientation(LinearLayout.VERTICAL);
        miniTunnel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        TextView miniTunnelT = new TextView(this);
        miniTunnelT.setText("外网穿透");
        miniTunnelT.setTextSize(11f);
        miniTunnelT.setTypeface(null, Typeface.BOLD);
        miniTunnelT.setSingleLine(true);
        TextView miniTunnelBadge = new TextView(this);
        miniTunnelBadge.setText("未启动");
        miniTunnelBadge.setTextSize(9f);
        miniTunnelBadge.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams mtbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mtbLp.topMargin = (int) (5 * dp);
        miniTunnelBadge.setLayoutParams(mtbLp);
        miniTunnel.addView(miniTunnelT);
        miniTunnel.addView(miniTunnelBadge);

        previewCardsRow.addView(miniHero);
        previewCardsRow.addView(miniNas);
        previewCardsRow.addView(miniTunnel);

        // 迷你悬浮液态玻璃底栏预览（真实区分内凹液体玻璃 / 磨砂玻璃 / 纯色表面）
        LinearLayout miniGlassBar = new LinearLayout(this);
        miniGlassBar.setOrientation(LinearLayout.HORIZONTAL);
        miniGlassBar.setGravity(Gravity.CENTER);
        miniGlassBar.setPadding((int) (10 * dp), (int) (4 * dp), (int) (10 * dp), (int) (4 * dp));
        LinearLayout.LayoutParams mgblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (25 * dp));
        mgblp.topMargin = (int) (8 * dp);
        miniGlassBar.setLayoutParams(mgblp);
        TextView miniGlassTab1 = new TextView(this);
        miniGlassTab1.setText("主页");
        miniGlassTab1.setTextSize(10f);
        miniGlassTab1.setTypeface(null, Typeface.BOLD);
        miniGlassTab1.setGravity(Gravity.CENTER);
        miniGlassTab1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        TextView miniGlassTab2 = new TextView(this);
        miniGlassTab2.setText("文件");
        miniGlassTab2.setTextSize(10f);
        miniGlassTab2.setGravity(Gravity.CENTER);
        miniGlassTab2.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        TextView miniGlassTab3 = new TextView(this);
        miniGlassTab3.setText("设置");
        miniGlassTab3.setTextSize(10f);
        miniGlassTab3.setGravity(Gravity.CENTER);
        miniGlassTab3.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        miniGlassBar.addView(miniGlassTab1);
        miniGlassBar.addView(miniGlassTab2);
        miniGlassBar.addView(miniGlassTab3);

        previewBox.addView(previewTop);
        previewBox.addView(previewCardsRow);
        previewBox.addView(miniGlassBar);
        previewBox.setClipToOutline(true);
        container.addView(previewBox);

        // 滚动内容区
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scroll.setLayoutParams(slp);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding((int) (20 * dp), (int) (4 * dp), (int) (20 * dp), (int) (16 * dp));
        scroll.addView(body);
        container.addView(scroll);

        final List<TextView> sectionTitles = new ArrayList<>();
        final List<LinearLayout> groupedCards = new ArrayList<>();
        final List<TextView> switchTitleViews = new ArrayList<>();
        final List<TextView> switchSubViews = new ArrayList<>();
        final List<LiquidGlassControls.GlassSwitch> allSwitches = new ArrayList<>();

        // 2. 配色主题（6 套双色预览卡片）
        TextView secTheme = makeSectionTitle("配色主题", dp);
        sectionTitles.add(secTheme);
        body.addView(secTheme);

        HorizontalScrollView hsvTheme = new HorizontalScrollView(this);
        hsvTheme.setHorizontalScrollBarEnabled(false);
        LinearLayout themeRow = new LinearLayout(this);
        themeRow.setOrientation(LinearLayout.HORIZONTAL);
        hsvTheme.addView(themeRow);
        body.addView(hsvTheme);

        final LinearLayout[] presetCards = new LinearLayout[ThemeManager.PRESET_NAMES.length];
        final TextView[] presetLabels = new TextView[ThemeManager.PRESET_NAMES.length];

        // 3. 强调色圆点
        TextView secAccent = makeSectionTitle("强调色", dp);
        sectionTitles.add(secAccent);
        body.addView(secAccent);

        HorizontalScrollView hsvAcc = new HorizontalScrollView(this);
        hsvAcc.setHorizontalScrollBarEnabled(false);
        LinearLayout accRow = new LinearLayout(this);
        accRow.setOrientation(LinearLayout.HORIZONTAL);
        hsvAcc.addView(accRow);
        body.addView(hsvAcc);

        final LinearLayout[] accItems = new LinearLayout[ThemeManager.ACCENT_NAMES.length];
        final View[] accDots = new View[ThemeManager.ACCENT_NAMES.length];
        final TextView[] accLabels = new TextView[ThemeManager.ACCENT_NAMES.length];

        // 4. 液态玻璃（严格仅保留单一开关！）
        TextView secGlass = makeSectionTitle("液态玻璃", dp);
        sectionTitles.add(secGlass);
        body.addView(secGlass);

        LinearLayout glassCard = makeGroupCard(dp);
        groupedCards.add(glassCard);
        body.addView(glassCard);

        // 5. 界面风格与质感
        TextView secStyle = makeSectionTitle("界面质感与布局", dp);
        sectionTitles.add(secStyle);
        body.addView(secStyle);

        LinearLayout styleCard = makeGroupCard(dp);
        groupedCards.add(styleCard);
        body.addView(styleCard);

        // 6. 圆角风格
        TextView secRadius = makeSectionTitle("卡片圆角", dp);
        sectionTitles.add(secRadius);
        body.addView(secRadius);

        LinearLayout radRow = new LinearLayout(this);
        radRow.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(radRow);
        String[] radLabels = {"锐利 12dp", "柔和 20dp", "大圆角 28dp"};
        final TextView[] radChips = new TextView[radLabels.length];

        // 7. 冷启动动效
        TextView secSplash = makeSectionTitle("启动动效", dp);
        sectionTitles.add(secSplash);
        body.addView(secSplash);

        LinearLayout spRow = new LinearLayout(this);
        spRow.setOrientation(LinearLayout.HORIZONTAL);
        body.addView(spRow);
        String[] spLabels = {"液态融汇", "极速流光", "关闭动画"};
        final TextView[] spChips = new TextView[spLabels.length];
        final String[] glassStyleLabels = {"内凹液体玻璃", "磨砂玻璃（柔雾护眼）"};
        final TextView[] glassStyleChips = new TextView[glassStyleLabels.length];
        final LinearLayout glassStyleRow = new LinearLayout(this);
        glassStyleRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams gsrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gsrLp.topMargin = (int) (10 * dp);
        glassStyleRow.setLayoutParams(gsrLp);

        // 底部操作栏（大气饱满三钮，自适应底部手势条安全间距）
        LinearLayout footerBar = new LinearLayout(this);
        footerBar.setOrientation(LinearLayout.HORIZONTAL);
        footerBar.setGravity(Gravity.CENTER_VERTICAL);
        int navBottomPad = (int) (24 * dp);
        int navResId = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        if (navResId > 0) {
            navBottomPad = Math.max(navBottomPad, getResources().getDimensionPixelSize(navResId) + (int) (12 * dp));
        }
        footerBar.setPadding((int) (18 * dp), (int) (12 * dp), (int) (18 * dp), navBottomPad);

        int btnH = (int) (48 * dp);
        TextView btnReset = new TextView(this);
        btnReset.setText("恢复默认");
        btnReset.setTextSize(14.5f);
        btnReset.setTypeface(null, Typeface.BOLD);
        btnReset.setGravity(Gravity.CENTER);
        btnReset.setLayoutParams(new LinearLayout.LayoutParams(0, btnH, 1f));
        attachTactilePress(btnReset, 0.94f);

        TextView btnPreviewSplash = new TextView(this);
        btnPreviewSplash.setText("预览启动");
        btnPreviewSplash.setTextSize(14.5f);
        btnPreviewSplash.setTypeface(null, Typeface.BOLD);
        btnPreviewSplash.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pslp = new LinearLayout.LayoutParams(0, btnH, 1f);
        pslp.leftMargin = (int) (10 * dp);
        btnPreviewSplash.setLayoutParams(pslp);
        attachTactilePress(btnPreviewSplash, 0.94f);

        TextView btnDone = new TextView(this);
        btnDone.setText("完成");
        btnDone.setTextSize(15f);
        btnDone.setTypeface(null, Typeface.BOLD);
        btnDone.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, btnH, 1.25f);
        dlp.leftMargin = (int) (10 * dp);
        btnDone.setLayoutParams(dlp);
        attachTactilePress(btnDone, 0.95f);

        footerBar.addView(btnReset);
        footerBar.addView(btnPreviewSplash);
        footerBar.addView(btnDone);
        container.addView(footerBar);

        // 刷新整个工作台的实时配色方法
        final Runnable[] refreshSheetRef = new Runnable[1];
        refreshSheetRef[0] = () -> {
            ThemeManager.Palette cur = ThemeManager.getPalette(this);
            float cardR = ThemeManager.getCardRadiusDp(this);
            boolean glassOn = ThemeManager.isLiquidGlassEnabled(this);

            // Bottom sheet rounded top surface
            GradientDrawable sheetBg = new GradientDrawable();
            sheetBg.setColor(cur.bg);
            float tr = 28f * dp;
            sheetBg.setCornerRadii(new float[]{tr, tr, tr, tr, 0, 0, 0, 0});
            sheetBg.setStroke((int) Math.max(1f, dp), cur.cardBorder);
            container.setBackground(sheetBg);

            dragBar.setBackground(ThemeManager.makeRoundedBg(this, cur.cardBorder, 0, 999f, 0));
            tvSheetTitle.setTextColor(cur.textPrimary);
            int curGlassStyle = ThemeManager.getGlassStyle(this);
            String glassModeLabel = !glassOn ? "纯色表面"
                    : (curGlassStyle == ThemeManager.GLASS_STYLE_FROSTED ? "磨砂玻璃" : "内凹液体玻璃");
            tvSheetSub.setText(ThemeManager.PRESET_NAMES[ThemeManager.getPresetIndex(this)] + " · " + glassModeLabel);
            tvSheetSub.setTextColor(cur.textSecondary);
            btnClose.setBackground(ThemeManager.makeSecondaryPillBg(this, cur, 999f));
            btnClose.setTextColor(cur.textPrimary);

            // Live mini preview card（置顶实时同步背景网格/采光、黑·白·黑三卡、圆角/阴影/紧凑、液体/磨砂玻璃）
            boolean elevOn = ThemeManager.isElevationEnabled(this);
            boolean compactOn = ThemeManager.isCompactEnabled(this);
            final float boxCornerDp = Math.min(cardR, 22f);
            final float boxCornerPx = boxCornerDp * dp;
            previewBox.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), boxCornerPx);
                }
            });
            previewBox.setClipToOutline(true);
            previewBox.invalidateOutline();
            previewBox.setBackground(ThemeManager.createStyledBackground(this));
            // 清晰描边边框：防止预览画布与弹窗底色融合
            GradientDrawable previewFrameStroke = new GradientDrawable();
            previewFrameStroke.setColor(Color.TRANSPARENT);
            previewFrameStroke.setCornerRadius(boxCornerPx);
            previewFrameStroke.setStroke((int) Math.max(1f, 1.15f * dp), cur.cardBorder);
            if (Build.VERSION.SDK_INT >= 23) previewBox.setForeground(previewFrameStroke);
            int boxPadH = (int) ((compactOn ? 10 : 13) * dp);
            int boxPadV = (int) ((compactOn ? 8 : 10) * dp);
            previewBox.setPadding(boxPadH, boxPadV, boxPadH, boxPadV);
            previewBox.setElevation(elevOn ? 2.5f * dp : 0f);
            ThemeManager.applySoftShadowTint(previewBox, cur.isDark);
            previewTitle.setTextColor(cur.textPrimary);

            previewGlassPill.setText(glassModeLabel);
            if (glassOn && curGlassStyle == ThemeManager.GLASS_STYLE_LIQUID) {
                previewGlassPill.setBackground(new LiquidGlassButtonDrawable(
                        this, LiquidGlassButtonDrawable.Style.SECONDARY, cur.accent, cur.isDark, 999f));
                previewGlassPill.setTextColor(cur.accent);
            } else if (glassOn) {
                int frostFill = cur.isDark ? 0xAA2A2A34 : 0xD8FFFFFF;
                previewGlassPill.setBackground(ThemeManager.makeRoundedBg(this, frostFill, cur.cardBorder, 999f, 1));
                previewGlassPill.setTextColor(cur.accent);
            } else {
                int softAcc = Color.argb(cur.isDark ? 48 : 26, Color.red(cur.accent), Color.green(cur.accent), Color.blue(cur.accent));
                previewGlassPill.setBackground(ThemeManager.makeRoundedBg(this, softAcc, 0, 999f, 0));
                previewGlassPill.setTextColor(cur.accent);
            }

            float miniCornerDp = Math.min(cardR * 0.65f, 16f);
            int miniPadH = (int) ((compactOn ? 7 : 10) * dp);
            int miniPadV = (int) ((compactOn ? 6 : 9) * dp);
            int badgePadH = (int) (7 * dp);
            int badgePadV = (int) (2 * dp);

            // 卡 1：深色（极速快传 + 液态玻璃运行态标签）
            miniHero.setPadding(miniPadH, miniPadV, miniPadH, miniPadV);
            miniHero.setBackground(ThemeManager.makeRoundedBg(this, cur.heroBg, cur.isDark ? cur.cardBorder : 0, miniCornerDp, cur.isDark ? 1 : 0));
            miniHero.setElevation(elevOn ? 2.5f * dp : 0f);
            ThemeManager.applySoftShadowTint(miniHero, cur.isDark);
            miniHeroT.setTextColor(cur.heroText);
            ThemeManager.styleStatusGlassBadge(this, miniHeroBadge, true, true);
            miniHeroBadge.setPadding(badgePadH, badgePadV, badgePadH, badgePadV);

            // 卡 2：浅色/主题卡片（掌上 NAS + 主题强调色按钮）
            miniNas.setPadding(miniPadH, miniPadV, miniPadH, miniPadV);
            miniNas.setBackground(ThemeManager.makeRoundedBg(this, cur.card, cur.cardBorder, miniCornerDp, 1));
            miniNas.setElevation(elevOn ? 2f * dp : 0f);
            ThemeManager.applySoftShadowTint(miniNas, cur.isDark);
            miniNasT.setTextColor(cur.textPrimary);
            miniNasBtn.setBackground(ThemeManager.makeRoundedBg(this, cur.accent, 0, 999f, 0));
            miniNasBtn.setTextColor(cur.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);

            // 卡 3：深色（外网穿透 + 液态玻璃待机态标签）
            miniTunnel.setPadding(miniPadH, miniPadV, miniPadH, miniPadV);
            miniTunnel.setBackground(ThemeManager.makeRoundedBg(this, cur.heroBg, cur.isDark ? cur.cardBorder : 0, miniCornerDp, cur.isDark ? 1 : 0));
            miniTunnel.setElevation(elevOn ? 2.5f * dp : 0f);
            ThemeManager.applySoftShadowTint(miniTunnel, cur.isDark);
            miniTunnelT.setTextColor(cur.heroText);
            ThemeManager.styleStatusGlassBadge(this, miniTunnelBadge, false, true);
            miniTunnelBadge.setPadding(badgePadH, badgePadV, badgePadH, badgePadV);

            // 迷你悬浮玻璃底栏：真实区分内凹液体玻璃 / 磨砂玻璃 / 纯色
            if (glassOn && curGlassStyle == ThemeManager.GLASS_STYLE_LIQUID) {
                miniGlassBar.setBackground(new LiquidGlassButtonDrawable(
                        this, LiquidGlassButtonDrawable.Style.SECONDARY, cur.accent, cur.isDark, 999f));
                miniGlassBar.setElevation(0f);
            } else if (glassOn) {
                GradientDrawable mg = new GradientDrawable();
                mg.setColor(cur.isDark ? 0xBD24242E : 0xD4F8FAFC);
                mg.setCornerRadius(999f * dp);
                mg.setStroke((int) Math.max(1f, dp), cur.isDark ? 0x44FFFFFF : 0xCCFFFFFF);
                miniGlassBar.setBackground(mg);
                miniGlassBar.setElevation(0f);
            } else {
                miniGlassBar.setBackground(ThemeManager.makeRoundedBg(this, cur.card, cur.cardBorder, 999f, 1));
                miniGlassBar.setElevation(0f);
            }
            ThemeManager.applySoftShadowTint(miniGlassBar, cur.isDark);
            miniGlassTab1.setTextColor(cur.accent);
            miniGlassTab2.setTextColor(cur.textSecondary);
            miniGlassTab3.setTextColor(cur.textSecondary);
            previewBox.invalidate();

            for (TextView t : sectionTitles) t.setTextColor(cur.textSecondary);
            for (LinearLayout g : groupedCards) {
                g.setBackground(ThemeManager.makeRoundedBg(this, cur.card, cur.cardBorder, 18f, 1));
            }
            for (TextView t : switchTitleViews) t.setTextColor(cur.textPrimary);
            for (TextView t : switchSubViews) t.setTextColor(cur.textSecondary);
            for (LiquidGlassControls.GlassSwitch sw : allSwitches) sw.setThemeColors(cur.accent, cur.isDark);

            // Update preset cards
            int selPreset = ThemeManager.getPresetIndex(this);
            for (int i = 0; i < presetCards.length; i++) {
                boolean sel = (i == selPreset);
                presetCards[i].setBackground(ThemeManager.makeRoundedBg(
                        this, cur.card, sel ? cur.accent : cur.cardBorder, 16f, sel ? 2 : 1));
                presetLabels[i].setTextColor(sel ? cur.accent : cur.textPrimary);
                presetLabels[i].setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            }

            // Update accent dots
            int selAcc = ThemeManager.getAccentIndex(this);
            for (int i = 0; i < accItems.length; i++) {
                boolean sel = (i == selAcc);
                int dotCol = (ThemeManager.ACCENT_COLORS[i] == 0) ? ThemeManager.PRESETS[selPreset].accent : ThemeManager.ACCENT_COLORS[i];
                accDots[i].setBackground(ThemeManager.makeRoundedBg(this, dotCol, sel ? cur.textPrimary : cur.cardBorder, 999f, sel ? 2 : 1));
                accLabels[i].setTextColor(sel ? cur.accent : cur.textSecondary);
                accLabels[i].setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            }

            // Update glass style chips (液体玻璃 / 磨砂玻璃)
            int selGlassStyle = ThemeManager.getGlassStyle(this);
            boolean glassOnNow = ThemeManager.isLiquidGlassEnabled(this);
            glassStyleRow.setVisibility(glassOnNow ? View.VISIBLE : View.GONE);
            for (int i = 0; i < glassStyleChips.length; i++) styleSegmentChip(glassStyleChips[i], i == selGlassStyle, cur);

            // Update radius & splash chips
            int selRad = ThemeManager.getRadiusStyle(this);
            for (int i = 0; i < radChips.length; i++) styleSegmentChip(radChips[i], i == selRad, cur);
            int selSp = ThemeManager.getSplashStyle(this);
            for (int i = 0; i < spChips.length; i++) styleSegmentChip(spChips[i], i == selSp, cur);

            // Footer buttons
            btnReset.setBackground(ThemeManager.makeSecondaryPillBg(this, cur, 999f));
            btnReset.setTextColor(cur.textSecondary);
            btnPreviewSplash.setBackground(ThemeManager.makeSecondaryPillBg(this, cur, 999f));
            btnPreviewSplash.setTextColor(cur.textPrimary);
            btnDone.setBackground(ThemeManager.makePrimaryPillBg(this, cur.accent, 999f));
            btnDone.setTextColor(cur.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
        };

        // 填充 6 套可视化主题卡片
        for (int i = 0; i < ThemeManager.PRESET_NAMES.length; i++) {
            final int idx = i;
            ThemeManager.Palette tp = ThemeManager.PRESETS[i];
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setPadding((int) (10 * dp), (int) (10 * dp), (int) (10 * dp), (int) (9 * dp));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (86 * dp), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = (int) (8 * dp);
            card.setLayoutParams(lp);
            attachTactilePress(card, 0.93f);

            // 双色色卡块（背景 + 英雄色 + 强调色小点）
            LinearLayout swatch = new LinearLayout(this);
            swatch.setOrientation(LinearLayout.VERTICAL);
            swatch.setPadding((int) (6 * dp), (int) (6 * dp), (int) (6 * dp), (int) (6 * dp));
            swatch.setBackground(ThemeManager.makeRoundedBg(this, tp.bg, tp.cardBorder, 10f, 1));
            swatch.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (42 * dp)));

            View heroBar = new View(this);
            heroBar.setBackground(ThemeManager.makeRoundedBg(this, tp.heroBg, 0, 6f, 0));
            heroBar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (16 * dp)));

            View accBar = new View(this);
            accBar.setBackground(ThemeManager.makeRoundedBg(this, tp.accent, 0, 999f, 0));
            LinearLayout.LayoutParams ablp = new LinearLayout.LayoutParams((int) (26 * dp), (int) (6 * dp));
            ablp.topMargin = (int) (6 * dp);
            accBar.setLayoutParams(ablp);

            swatch.addView(heroBar);
            swatch.addView(accBar);

            TextView label = new TextView(this);
            label.setText(ThemeManager.PRESET_NAMES[i]);
            label.setTextSize(11.5f);
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = (int) (7 * dp);
            label.setLayoutParams(llp);

            card.addView(swatch);
            card.addView(label);
            card.setOnClickListener(v -> {
                ThemeManager.setPresetIndex(this, idx);
                applyTheme();
                refreshSheetRef[0].run();
            });
            presetCards[i] = card;
            presetLabels[i] = label;
            themeRow.addView(card);
        }

        // 填充 7 档强调色圆点
        for (int i = 0; i < ThemeManager.ACCENT_NAMES.length; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding((int) (6 * dp), (int) (4 * dp), (int) (6 * dp), (int) (4 * dp));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.rightMargin = (int) (6 * dp);
            item.setLayoutParams(ilp);
            attachTactilePress(item, 0.90f);

            View dot = new View(this);
            dot.setLayoutParams(new LinearLayout.LayoutParams((int) (32 * dp), (int) (32 * dp)));

            TextView lbl = new TextView(this);
            lbl.setText(ThemeManager.ACCENT_NAMES[i]);
            lbl.setTextSize(11f);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = (int) (5 * dp);
            lbl.setLayoutParams(llp);

            item.addView(dot);
            item.addView(lbl);
            item.setOnClickListener(v -> {
                ThemeManager.setAccentIndex(this, idx);
                applyTheme();
                refreshSheetRef[0].run();
            });
            accItems[i] = item;
            accDots[i] = dot;
            accLabels[i] = lbl;
            accRow.addView(item);
        }

        // 填充液态玻璃单一开关（无滑块！）
        final LiquidGlassControls.GlassSwitch swGlass = addSwitchRow(glassCard,
                "开启液态玻璃", "作用于全应用顶部与底部悬浮栏，实时折射滚动内容",
                ThemeManager.isLiquidGlassEnabled(this), dp, switchTitleViews, switchSubViews, allSwitches, v -> {
                    ThemeManager.setLiquidGlassEnabled(this, v);
                    applyTheme();
                    refreshSheetRef[0].run();
                });
        for (int i = 0; i < glassStyleLabels.length; i++) {
            final int idx = i;
            TextView chip = makeSegmentChip(glassStyleLabels[i], dp);
            glassStyleChips[i] = chip;
            attachTactilePress(chip, 0.94f);
            chip.setOnClickListener(v -> {
                ThemeManager.setGlassStyle(this, idx);
                applyTheme();
                refreshSheetRef[0].run();
            });
            glassStyleRow.addView(chip);
        }
        glassCard.addView(glassStyleRow);

        // 填充界面质感与布局开关
        final LiquidGlassControls.GlassSwitch swAura = addSwitchRow(styleCard,
                "顶部柔和采光", "在纯色画布顶部叠加克制的微光渐变",
                ThemeManager.isAuraEnabled(this), dp, switchTitleViews, switchSubViews, allSwitches, v -> {
                    ThemeManager.setAuraEnabled(this, v);
                    applyTheme();
                    refreshSheetRef[0].run();
                });
        final LiquidGlassControls.GlassSwitch swGrid = addSwitchRow(styleCard,
                "极细建筑网格", "叠加建筑工程级精细微网格底纹",
                ThemeManager.isGridBgEnabled(this), dp, switchTitleViews, switchSubViews, allSwitches, v -> {
                    ThemeManager.setGridBgEnabled(this, v);
                    applyTheme();
                    refreshSheetRef[0].run();
                });
        final LiquidGlassControls.GlassSwitch swElev = addSwitchRow(styleCard,
                "卡片立体阴影", "为卡片增加轻盈浮动层次感",
                ThemeManager.isElevationEnabled(this), dp, switchTitleViews, switchSubViews, allSwitches, v -> {
                    ThemeManager.setElevationEnabled(this, v);
                    applyTheme();
                    refreshSheetRef[0].run();
                });
        final LiquidGlassControls.GlassSwitch swCompact = addSwitchRow(styleCard,
                "紧凑布局模式", "缩小卡片内边距，单屏展示更多内容",
                ThemeManager.isCompactEnabled(this), dp, switchTitleViews, switchSubViews, allSwitches, v -> {
                    ThemeManager.setCompactEnabled(this, v);
                    applyTheme();
                    refreshSheetRef[0].run();
                });

        // 圆角与启动动效分段按钮
        for (int i = 0; i < radLabels.length; i++) {
            final int idx = i;
            TextView chip = makeSegmentChip(radLabels[i], dp);
            radChips[i] = chip;
            attachTactilePress(chip, 0.94f);
            chip.setOnClickListener(v -> {
                ThemeManager.setRadiusStyle(this, idx);
                applyTheme();
                refreshSheetRef[0].run();
            });
            radRow.addView(chip);
        }
        for (int i = 0; i < spLabels.length; i++) {
            final int idx = i;
            TextView chip = makeSegmentChip(spLabels[i], dp);
            spChips[i] = chip;
            attachTactilePress(chip, 0.94f);
            chip.setOnClickListener(v -> {
                ThemeManager.setSplashStyle(this, idx);
                refreshSheetRef[0].run();
            });
            spRow.addView(chip);
        }

        // 自然物理曲线（Material 3 / iOS 底部抽屉）：纯上下平滑位移动效，无缩放/透明突兀跳变
        final android.view.animation.PathInterpolator sheetOpenInterp =
                new android.view.animation.PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);
        final android.view.animation.PathInterpolator sheetSpringInterp =
                new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1.0f);
        final android.view.animation.PathInterpolator sheetCloseTapInterp =
                new android.view.animation.PathInterpolator(0.32f, 0f, 0.25f, 1.0f);
        final android.view.animation.PathInterpolator sheetCloseContInterp =
                new android.view.animation.PathInterpolator(0.22f, 0.1f, 0.25f, 1.0f);

        final boolean[] dismissing = {false};
        final Runnable[] cleanDetachRef = {null};
        Runnable dismissAnimated = () -> {
            if (dismissing[0]) return;
            dismissing[0] = true;

            float targetY = Math.max(maxH, container.getHeight());
            float curY = Math.max(0f, container.getTranslationY());
            float remainFrac = Math.max(0.20f, Math.min(1f, (targetY - curY) / Math.max(1f, targetY)));
            boolean continuingFromGesture = curY > 8f * dp;
            long dur = (long) (continuingFromGesture ? (240f * remainFrac + 40f) : 265f);
            android.view.animation.Interpolator exitInterp = continuingFromGesture ? sheetCloseContInterp : sheetCloseTapInterp;

            container.animate().cancel();
            scrim.animate().cancel();
            if (launcherScroll != null) {
                launcherScroll.animate().cancel();
                launcherScroll.animate().scaleX(1f).scaleY(1f).setDuration(dur)
                        .setInterpolator(sheetSpringInterp).start();
            }
            scrim.animate().alpha(0f).setDuration(dur)
                    .setInterpolator(exitInterp).start();
            container.animate().translationY(targetY).scaleX(1f).scaleY(1f).alpha(1f).setDuration(dur)
                    .setInterpolator(exitInterp)
                    .withEndAction(() -> {
                        if (cleanDetachRef[0] != null) cleanDetachRef[0].run();
                    }).start();
        };

        // 顶部拖拽条与标题栏支持 1:1 跟手下拉 + 快速轻甩收回
        final float[] dragDownY = {0f};
        final boolean[] isDraggingSheet = {false};
        final android.view.VelocityTracker[] dragVel = {null};
        View.OnTouchListener sheetDragListener = (v, ev) -> {
            if (dismissing[0]) return true;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                dragDownY[0] = ev.getRawY();
                isDraggingSheet[0] = false;
                if (dragVel[0] != null) dragVel[0].recycle();
                dragVel[0] = android.view.VelocityTracker.obtain();
                dragVel[0].addMovement(ev);
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                if (dragVel[0] != null) dragVel[0].addMovement(ev);
                float dy = ev.getRawY() - dragDownY[0];
                if (!isDraggingSheet[0] && dy > 6f * dp) {
                    isDraggingSheet[0] = true;
                    container.animate().cancel();
                    scrim.animate().cancel();
                    if (launcherScroll != null) launcherScroll.animate().cancel();
                }
                if (isDraggingSheet[0]) {
                    float clamped = Math.max(0f, dy);
                    float h = Math.max(1f, container.getHeight() > 0 ? container.getHeight() : maxH);
                    float p = Math.min(1f, clamped / h);
                    container.setTranslationY(clamped);
                    scrim.setAlpha(Math.max(0f, 1f - p));
                    if (launcherScroll != null) {
                        float bgScale = 0.972f + 0.028f * p;
                        launcherScroll.setScaleX(bgScale);
                        launcherScroll.setScaleY(bgScale);
                    }
                    return true;
                }
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                float vy = 0f;
                if (dragVel[0] != null) {
                    dragVel[0].computeCurrentVelocity(1000);
                    vy = dragVel[0].getYVelocity();
                    dragVel[0].recycle();
                    dragVel[0] = null;
                }
                if (isDraggingSheet[0]) {
                    isDraggingSheet[0] = false;
                    float h = Math.max(1f, container.getHeight() > 0 ? container.getHeight() : maxH);
                    if (act == MotionEvent.ACTION_UP && (container.getTranslationY() > h * 0.22f || vy > 900f)) {
                        dismissAnimated.run();
                    } else {
                        container.animate().translationY(0f).setDuration(250)
                                .setInterpolator(sheetSpringInterp).start();
                        scrim.animate().alpha(1f).setDuration(240)
                                .setInterpolator(sheetSpringInterp).start();
                        if (launcherScroll != null) {
                            launcherScroll.animate().scaleX(0.972f).scaleY(0.972f).setDuration(250)
                                    .setInterpolator(sheetSpringInterp).start();
                        }
                    }
                    return true;
                }
            }
            return false;
        };
        dragBar.setOnTouchListener(sheetDragListener);
        headerRow.setOnTouchListener(sheetDragListener);

        scrim.setOnClickListener(v -> dismissAnimated.run());
        btnClose.setOnClickListener(v -> dismissAnimated.run());
        btnDone.setOnClickListener(v -> dismissAnimated.run());
        btnPreviewSplash.setOnClickListener(v -> {
            dismissAnimated.run();
            int st = ThemeManager.getSplashStyle(this);
            outer.postDelayed(() -> playLaunchAnimation(st == 2 ? 0 : st), 240);
        });
        btnReset.setOnClickListener(v -> {
            ThemeManager.resetDefaults(this);
            swGlass.setCheckedAnimated(ThemeManager.isLiquidGlassEnabled(this), false);
            swAura.setCheckedAnimated(ThemeManager.isAuraEnabled(this), false);
            swGrid.setCheckedAnimated(ThemeManager.isGridBgEnabled(this), false);
            swElev.setCheckedAnimated(ThemeManager.isElevationEnabled(this), false);
            swCompact.setCheckedAnimated(ThemeManager.isCompactEnabled(this), false);
            applyTheme();
            refreshSheetRef[0].run();
            Toast.makeText(this, "已恢复默认暖石极简主题", Toast.LENGTH_SHORT).show();
        });

        final Object[] sheetBackCb = {null};
        cleanDetachRef[0] = () -> {
            activeThemeSheetDismiss = null;
            if (Build.VERSION.SDK_INT >= 33 && sheetBackCb[0] != null) {
                try {
                    getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                            (android.window.OnBackInvokedCallback) sheetBackCb[0]);
                } catch (Throwable ignored) {}
                sheetBackCb[0] = null;
            }
            try {
                if (outer.getParent() instanceof ViewGroup) {
                    ((ViewGroup) outer.getParent()).removeView(outer);
                }
            } catch (Throwable ignored) {}
            if (launcherScroll != null) {
                launcherScroll.setScaleX(1f);
                launcherScroll.setScaleY(1f);
            }
        };
        activeThemeSheetDismiss = dismissAnimated;

        // 直接挂载到主页面 Activity 的 OnBackInvokedDispatcher（PRIORITY_OVERLAY），
        // 彻底避免独立 Dialog 子窗口被系统吞掉 onBackProgressed，实现真正的左右返回->上下跟手！
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                android.window.OnBackAnimationCallback cb = new android.window.OnBackAnimationCallback() {
                    @Override
                    public void onBackStarted(android.window.BackEvent backEvent) {
                        if (dismissing[0]) return;
                        container.animate().cancel();
                        scrim.animate().cancel();
                        if (launcherScroll != null) launcherScroll.animate().cancel();
                    }

                    @Override
                    public void onBackProgressed(android.window.BackEvent backEvent) {
                        if (dismissing[0]) return;
                        float p = Math.max(0f, Math.min(1f, backEvent.getProgress()));
                        float eased = (float) (1.0 - Math.pow(1.0 - p, 1.45));
                        float h = Math.max(1f, container.getHeight() > 0 ? container.getHeight() : maxH);
                        float ty = h * 0.46f * eased;
                        float frac = Math.min(1f, ty / h);
                        container.setTranslationX(0f);
                        container.setTranslationY(ty);
                        scrim.setAlpha(Math.max(0f, 1f - frac));
                        if (launcherScroll != null) {
                            float bgSc = 0.972f + 0.028f * frac;
                            launcherScroll.setScaleX(bgSc);
                            launcherScroll.setScaleY(bgSc);
                        }
                    }

                    @Override
                    public void onBackInvoked() {
                        dismissAnimated.run();
                    }

                    @Override
                    public void onBackCancelled() {
                        if (dismissing[0]) return;
                        container.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(250)
                                .setInterpolator(sheetSpringInterp).start();
                        scrim.animate().alpha(1f).setDuration(240)
                                .setInterpolator(sheetSpringInterp).start();
                        if (launcherScroll != null) {
                            launcherScroll.animate().scaleX(0.972f).scaleY(0.972f).setDuration(250)
                                    .setInterpolator(sheetSpringInterp).start();
                        }
                    }
                };
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb);
                sheetBackCb[0] = cb;
            } catch (Throwable ignored) {}
        } else if (Build.VERSION.SDK_INT == 33) {
            try {
                android.window.OnBackInvokedCallback cb = dismissAnimated::run;
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, cb);
                sheetBackCb[0] = cb;
            } catch (Throwable ignored) {}
        }

        refreshSheetRef[0].run();

        // 纯净丝滑的底部升起展开动效 + 全屏覆盖状态栏暗遮罩 + 底层景深微缩 + 单次触觉反馈
        container.setTranslationY(maxH);
        container.setScaleX(1f);
        container.setScaleY(1f);
        container.setAlpha(1f);
        scrim.setAlpha(0f);
        decor.addView(outer);
        scrim.animate().alpha(1f).setDuration(280)
                .setInterpolator(sheetSpringInterp).start();
        if (launcherScroll != null) {
            launcherScroll.animate().cancel();
            launcherScroll.animate().scaleX(0.972f).scaleY(0.972f).setDuration(360)
                    .setInterpolator(sheetOpenInterp).start();
        }
        container.animate().translationY(0f).setDuration(360)
                .setInterpolator(sheetOpenInterp).start();
    }

    private LinearLayout makeGroupCard(float dp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding((int) (14 * dp), (int) (4 * dp), (int) (14 * dp), (int) (4 * dp));
        return card;
    }

    private TextView makeSectionTitle(String title, float dp) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(12f);
        tv.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (14 * dp);
        lp.bottomMargin = (int) (8 * dp);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView makeSegmentChip(String label, float dp) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12f);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding((int) (10 * dp), (int) (9 * dp), (int) (10 * dp), (int) (9 * dp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = (int) (8 * dp);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void styleSegmentChip(TextView tv, boolean selected, ThemeManager.Palette p) {
        if (selected) {
            tv.setBackground(ThemeManager.makeRoundedBg(this, p.accent, 0, 12f, 0));
            tv.setTextColor(p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
            tv.setTypeface(null, Typeface.BOLD);
        } else {
            tv.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, 12f, 1));
            tv.setTextColor(p.textPrimary);
            tv.setTypeface(null, Typeface.NORMAL);
        }
    }

    private LiquidGlassControls.GlassSwitch addSwitchRow(
            LinearLayout parent, String title, String sub, boolean checked, float dp,
            List<TextView> titleCollector, List<TextView> subCollector,
            List<LiquidGlassControls.GlassSwitch> swCollector,
            LiquidGlassControls.OnCheckedChangeListener cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, (int) (10 * dp), 0, (int) (10 * dp));

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = (int) (10 * dp);
        textBox.setLayoutParams(tlp);

        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextSize(13.5f);
        t1.setTypeface(null, Typeface.BOLD);
        titleCollector.add(t1);

        TextView t2 = new TextView(this);
        t2.setText(sub);
        t2.setTextSize(11f);
        subCollector.add(t2);

        textBox.addView(t1);
        textBox.addView(t2);

        LiquidGlassControls.GlassSwitch sw = new LiquidGlassControls.GlassSwitch(
                this, checked, ThemeManager.getPalette(this).accent, cb);
        swCollector.add(sw);

        row.addView(textBox);
        row.addView(sw);
        parent.addView(row);
        return sw;
    }

    private void detachSplashView() {
        if (liquidSplashView != null) {
            liquidSplashView.releaseResources();
            if (liquidSplashView.getParent() instanceof ViewGroup) {
                ((ViewGroup) liquidSplashView.getParent()).removeView(liquidSplashView);
            }
            liquidSplashView = null;
        }
    }

    private void playLaunchAnimation(int style) {
        if (liquidSplashView == null && launcherRoot instanceof FrameLayout) {
            liquidSplashView = new LiquidSplashView(this);
            liquidSplashView.setElevation(96f * getResources().getDisplayMetrics().density);
            ((FrameLayout) launcherRoot).addView(liquidSplashView,
                    new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (liquidSplashView == null) return;
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        liquidSplashView.applyTheme(p);

        View[] cards = {cardTransfer, cardNas, cardTunnel, cardOverview, cardAbout};
        View[] subTags = {rowTransferTags, rowNasTags, rowTunnelTags, null};
        View[] subCtas = {glassTransferCta, glassNasCta, glassTunnelCta, glassThemeCta};
        if (motionController != null) {
            motionController.prepareForEntrance(
                    launcherTopGlassBar, ivLauncherLogo, tvBrand, tvVer,
                    launcherHeader, tvHeroTitle, tvSubtitle,
                    cards, subTags, subCtas);
        }

        isSplashPlaying = true;
        setSplashStatusBarVisible(false);
        liquidSplashView.bringToFront();
        liquidSplashView.play(style == 1, () -> {
            isSplashPlaying = false;
            setSplashStatusBarVisible(true);
            if (motionController != null) {
                motionController.playEntranceChoreography(
                        launcherTopGlassBar, ivLauncherLogo, tvBrand, tvVer,
                        launcherHeader, tvHeroTitle, tvSubtitle,
                        cards, subTags, subCtas,
                        glassHost, true);
            }
        }, () -> {
            isSplashPlaying = false;
            setSplashStatusBarVisible(true);
            detachSplashView();
            if (glassHost != null) glassHost.requestCapture();
        });
    }

    private void setSplashStatusBarVisible(boolean visible) {
        try {
            Window w = getWindow();
            if (w == null) return;
            if (Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController ctrl = w.getInsetsController();
                if (ctrl != null) {
                    if (visible) {
                        ctrl.show(android.view.WindowInsets.Type.statusBars());
                    } else {
                        ctrl.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                        ctrl.hide(android.view.WindowInsets.Type.statusBars());
                    }
                }
            } else {
                View decor = w.getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (visible) {
                    flags &= ~View.SYSTEM_UI_FLAG_FULLSCREEN;
                } else {
                    flags |= View.SYSTEM_UI_FLAG_FULLSCREEN;
                }
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!isSplashPlaying && glassHost != null) {
            glassHost.onResume();
            glassHost.requestCapture();
        }
        if (!isSplashPlaying && launcherBackdropLayer != null) {
            launcherBackdropLayer.invalidate();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (skipNextResumeThemeApply) {
            skipNextResumeThemeApply = false;
        } else {
            applyTheme();
        }
        if (isSplashPlaying) {
            setSplashStatusBarVisible(false);
        } else if (glassHost != null) {
            glassHost.onResume();
        }
        if (motionController != null) motionController.onResume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (motionController != null) motionController.onPause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (glassHost != null) glassHost.onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        detachSplashView();
        overviewExec.shutdownNow();
        if (motionController != null) motionController.release();
        if (glassHost != null) glassHost.release();
    }

    private void setupGlobalKeepAlive() {
        if (btnLauncherKaRoot != null) {
            btnLauncherKaRoot.setOnClickListener(v -> {
                Toast.makeText(this, "正在请求全局 Root 授权保活...", Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    KeepAliveHelper.Result res = KeepAliveHelper.applyRootKeepAlive(this);
                    runOnUiThread(() -> {
                updateBatteryOptButton();
                        Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                        refreshOverview();
                    });
                }, "LauncherKaRoot").start();
            });
        }
        if (btnLauncherKaShizuku != null) {
            btnLauncherKaShizuku.setOnClickListener(v -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                        && KeepAliveHelper.isShizukuInstalled(this)
                        && checkSelfPermission("moe.shizuku.manager.permission.API_V23") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"moe.shizuku.manager.permission.API_V23"}, 7201);
                    return;
                }
                Toast.makeText(this, "正在通过 Shizuku 写入全局保活豁免...", Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    KeepAliveHelper.Result res = KeepAliveHelper.applyShizukuKeepAlive(this);
                    runOnUiThread(() -> {
                        Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                        if (res.needsUserAction && res.actionIntent != null) {
                            try { startActivity(res.actionIntent); } catch (Throwable ignored) {}
                        }
                        refreshOverview();
                    });
                }, "LauncherKaShizuku").start();
            });
        }
        if (btnLauncherKaDhizuku != null) {
            btnLauncherKaDhizuku.setOnClickListener(v -> {
                Toast.makeText(this, "正在连接 Dhizuku 全局保活...", Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    KeepAliveHelper.Result res = KeepAliveHelper.applyDhizukuKeepAlive(this);
                    runOnUiThread(() -> {
                        Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                        if (res.needsUserAction && res.actionIntent != null) {
                            try { startActivity(res.actionIntent); } catch (Throwable ignored) {}
                        }
                        refreshOverview();
                    });
                }, "LauncherKaDhizuku").start();
            });
        }
        if (btnLauncherBatteryOpt != null) {
            btnLauncherBatteryOpt.setOnClickListener(v -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                        i.setData(android.net.Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    }
                } catch (Throwable t) {
                    try {
                        startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    } catch (Throwable ignored) {}
                }
            });
        }
    }

    private void updateBatteryOptButton() {
        if (btnLauncherBatteryOpt == null) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            btnLauncherBatteryOpt.setVisibility(View.GONE);
            return;
        }
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            btnLauncherBatteryOpt.setVisibility(ignoring ? View.GONE : View.VISIBLE);
        } catch (Throwable ignored) {
            btnLauncherBatteryOpt.setVisibility(View.GONE);
        }
    }

    private void refreshOverview() {
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        if (LanShareService.isRunning) {
            tvTransferBadge.setText("运行中 · :" + LanShareService.runningPort);
            ThemeManager.styleStatusGlassBadge(this, tvTransferBadge, true, true);
        } else {
            tvTransferBadge.setText("未启动");
            ThemeManager.styleStatusGlassBadge(this, tvTransferBadge, false, true);
        }
        if (motionController != null) motionController.setBadgeRunningPulse(tvTransferBadge, LanShareService.isRunning);

        if (NasService.isRunning) {
            tvNasBadge.setText("运行中 · " + NasService.getActiveProtocolsSummary());
            ThemeManager.styleStatusGlassBadge(this, tvNasBadge, true, false);
        } else {
            tvNasBadge.setText("未启动");
            ThemeManager.styleStatusGlassBadge(this, tvNasBadge, false, false);
        }
        if (motionController != null) motionController.setBadgeRunningPulse(tvNasBadge, NasService.isRunning);

        if (tvTunnelBadge != null) {
            boolean tunnelActive = false;
            if (CloudflaredService.isServiceRunning()) {
                tunnelActive = true;
                String m = CloudflaredService.getRunningMode();
                String ml = CloudflaredService.MODE_FIXED.equals(m) ? "固定域名"
                        : (CloudflaredService.MODE_TCP.equals(m) ? "TCP" : "随机穿透");
                tvTunnelBadge.setText("运行中 · " + ml);
                ThemeManager.styleStatusGlassBadge(this, tvTunnelBadge, true, true);
            } else if (WebDavToFtpGateway.isRunning()) {
                tunnelActive = true;
                tvTunnelBadge.setText("网关 :" + WebDavToFtpGateway.getActivePort());
                ThemeManager.styleStatusGlassBadge(this, tvTunnelBadge, true, true);
            } else {
                tvTunnelBadge.setText("未启动");
                ThemeManager.styleStatusGlassBadge(this, tvTunnelBadge, false, true);
            }
            if (motionController != null) motionController.setBadgeRunningPulse(tvTunnelBadge, tunnelActive);
        }

        overviewExec.execute(() -> {
            List<String> ips = NetworkUtils.getLanIpAddresses(this);
            String ip = (ips != null && !ips.isEmpty()) ? ips.get(0) : "未连接局域网";
            String storageStr = "-- GB";
            try {
                StatFs sf = new StatFs(Environment.getExternalStorageDirectory().getPath());
                double availGb = sf.getAvailableBytes() / (1024.0 * 1024.0 * 1024.0);
                double totalGb = sf.getTotalBytes() / (1024.0 * 1024.0 * 1024.0);
                storageStr = String.format(Locale.US, "剩余 %.1f / %.0f GB", availGb, totalGb);
            } catch (Throwable ignored) {}
            String ka = KeepAliveHelper.getStatusSummary(this);

            final String fIp = ip;
            final String fStorage = storageStr;
            final String fKa = ka;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                tvLauncherIp.setText(fIp);
                tvLauncherStorage.setText(fStorage);
                tvLauncherKeepAlive.setText(fKa);
                if (glassHost != null) glassHost.requestCapture();
            });
        });
    }
}
