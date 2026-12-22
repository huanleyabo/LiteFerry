package com.liteferry.app;

import android.app.Activity;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Outline;
import android.view.ViewOutlineProvider;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 独立「关于」页面：集中展示应用信息、作者社交主页、隐私政策、用户协议与开源协议声明。
 */
public class AboutActivity extends Activity {

    private BackdropContainer backdropContainer;
    private LiquidGlassView topGlassBar;
    private LiquidGlassHost glassHost;
    private PredictiveBackHelper backHelper;
    private MorphingGeometryView activeMorphView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeManager.applyWindowChrome(this);

        final ThemeManager.Palette p = ThemeManager.getPalette(this);
        final float dp = getResources().getDisplayMetrics().density;
        final float radius = ThemeManager.getCardRadiusDp(this);
        final boolean elev = ThemeManager.isElevationEnabled(this);

        String verName = "6.1.1";
        try {
            verName = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {}
        final String finalVerName = verName;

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

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int sidePad = (int) (18 * dp);
        int topPad = statusBarH + (int) (82 * dp);
        content.setPadding(sidePad, topPad, sidePad, (int) (36 * dp));

        // 1. 品牌与版本概览卡（长按可在卡片内直接播放几何流变胶囊动画）
        final FrameLayout brandCard = new FrameLayout(this);
        brandCard.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));
        brandCard.setElevation(elev ? 1.5f * dp : 0f);
        brandCard.setClipToPadding(false);
        brandCard.setClipChildren(true);
        ThemeManager.applySoftShadowTint(brandCard, p.isDark);

        int cardPad = (int) (18 * dp);
        final LinearLayout brandNormalLayer = new LinearLayout(this);
        brandNormalLayer.setOrientation(LinearLayout.HORIZONTAL);
        brandNormalLayer.setGravity(Gravity.CENTER_VERTICAL);
        brandNormalLayer.setPadding(cardPad, (int) (16 * dp), cardPad, (int) (16 * dp));
        brandNormalLayer.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView appIcon = new ImageView(this);
        appIcon.setImageResource(R.drawable.ic_launcher);
        appIcon.setBackgroundResource(R.drawable.launcher_icon_rounded);
        int iconPad = (int) (6 * dp);
        appIcon.setPadding(iconPad, iconPad, iconPad, iconPad);
        appIcon.setLayoutParams(new LinearLayout.LayoutParams((int) (52 * dp), (int) (52 * dp)));
        brandNormalLayer.addView(appIcon);

        LinearLayout brandInfo = new LinearLayout(this);
        brandInfo.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams biLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        biLp.leftMargin = (int) (14 * dp);
        brandInfo.setLayoutParams(biLp);

        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvAppName = new TextView(this);
        tvAppName.setText("轻渡 LiteFerry");
        tvAppName.setTextSize(18f);
        tvAppName.setTypeface(null, Typeface.BOLD);
        tvAppName.setTextColor(p.textPrimary);
        nameRow.addView(tvAppName);

        TextView tvVerBadge = new TextView(this);
        tvVerBadge.setText("v" + finalVerName);
        tvVerBadge.setTextSize(11.5f);
        tvVerBadge.setTypeface(null, Typeface.BOLD);
        tvVerBadge.setTextColor(p.accent);
        int softAccentBg = Color.argb(p.isDark ? 44 : 26,
                Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent));
        tvVerBadge.setBackground(ThemeManager.makeRoundedBg(this, softAccentBg, 0, 999f, 0));
        tvVerBadge.setPadding((int) (9 * dp), (int) (2.5f * dp), (int) (9 * dp), (int) (2.5f * dp));
        LinearLayout.LayoutParams vbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vbLp.leftMargin = (int) (8 * dp);
        tvVerBadge.setLayoutParams(vbLp);
        nameRow.addView(tvVerBadge);

        TextView tvAppDesc = new TextView(this);
        tvAppDesc.setText("极速快传 · 掌上 NAS · 外网穿透");
        tvAppDesc.setTextSize(12.5f);
        tvAppDesc.setTextColor(p.textSecondary);
        LinearLayout.LayoutParams adLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        adLp.topMargin = (int) (4 * dp);
        tvAppDesc.setLayoutParams(adLp);

        brandInfo.addView(nameRow);
        brandInfo.addView(tvAppDesc);
        brandNormalLayer.addView(brandInfo);
        brandCard.addView(brandNormalLayer);

        // 卡片内全幅哑光几何流变动画层（播完最后一步直接变形落位为应用图标，随后渐显右侧名字与简介）
        final MorphingGeometryView morphView = new MorphingGeometryView(this, p.card, p.accent, p.textPrimary, p.isDark, radius * dp);
        morphView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        morphView.setVisibility(View.GONE);
        morphView.setAlpha(0f);
        brandCard.addView(morphView);
        activeMorphView = morphView;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            final float clipRadiusPx = radius * dp;
            brandCard.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), clipRadiusPx);
                }
            });
            brandCard.setClipToOutline(true);
        }

        final boolean[] animPlaying = {false};
        final Runnable finishAndRevealName = () -> {
            if (!animPlaying[0]) return;
            // 此时动画最后一帧已经精准落位成左侧应用图标，无缝切回原层并交错渐显右侧名字与副标题
            brandNormalLayer.setVisibility(View.VISIBLE);
            brandNormalLayer.setAlpha(1f);
            brandNormalLayer.setScaleX(1f);
            brandNormalLayer.setScaleY(1f);
            appIcon.setAlpha(1f);
            brandInfo.setAlpha(1f);
            brandInfo.setTranslationX(0f);
            nameRow.setAlpha(0f);
            nameRow.setTranslationX(10f * dp);
            tvAppDesc.setAlpha(0f);
            tvAppDesc.setTranslationX(12f * dp);

            morphView.animate().alpha(0f).setDuration(130).withEndAction(() -> {
                morphView.stopAnimation();
                morphView.setVisibility(View.GONE);
            }).start();

            nameRow.animate().alpha(1f).translationX(0f).setDuration(320)
                    .setInterpolator(new DecelerateInterpolator(2.3f))
                    .start();
            tvAppDesc.animate().alpha(1f).translationX(0f).setStartDelay(70).setDuration(340)
                    .setInterpolator(new DecelerateInterpolator(2.3f))
                    .withEndAction(() -> animPlaying[0] = false)
                    .start();
        };

        brandCard.setClickable(true);
        brandCard.setLongClickable(true);
        attachPress(brandCard);
        brandCard.setOnLongClickListener(v -> {
            if (animPlaying[0]) return true;
            animPlaying[0] = true;
            try { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); } catch (Throwable ignored) {}
            brandNormalLayer.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).setDuration(160)
                    .withEndAction(() -> brandNormalLayer.setVisibility(View.INVISIBLE)).start();
            morphView.setVisibility(View.VISIBLE);
            morphView.setAlpha(0f);
            morphView.animate().alpha(1f).setDuration(180)
                    .setInterpolator(new DecelerateInterpolator(2f)).start();
            morphView.playOnce(finishAndRevealName);
            return true;
        });

        content.addView(brandCard);

        // 2. 「软件信息」卡片
        addSectionTitle(content, "软件信息", p, dp);

        LinearLayout infoCard = new LinearLayout(this);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        infoCard.setPadding((int) (18 * dp), (int) (4 * dp), (int) (18 * dp), (int) (4 * dp));
        infoCard.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));
        infoCard.setElevation(elev ? 1.5f * dp : 0f);
        ThemeManager.applySoftShadowTint(infoCard, p.isDark);

        View rowBili = addRow(infoCard, R.drawable.ic_about_bilibili, "哔哩哔哩", "欢乐鸭脖", p, dp);
        bindLinkRow(rowBili, "https://bili2233.cn/Z1LTrYV", "哔哩哔哩主页链接");
        addDivider(infoCard, p, dp);

        View rowDouyin = addRow(infoCard, R.drawable.ic_about_douyin, "抖音", "点击复制抖音号", p, dp);
        attachPress(rowDouyin);
        rowDouyin.setOnClickListener(v -> {
            try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
            copyText("抖音号", "32456818383");
        });
        addDivider(infoCard, p, dp);

        View rowGithub = addRow(infoCard, R.drawable.ic_about_github, "GitHub", "开源仓库", p, dp);
        bindLinkRow(rowGithub, "https://github.com/huanleyabo/LiteFerry", "GitHub 仓库链接");
        addDivider(infoCard, p, dp);

        View rowCoolapk = addRow(infoCard, R.drawable.ic_about_coolapk, "酷安", "开发者主页", p, dp);
        bindLinkRow(rowCoolapk, "https://www.coolapk.com/u/41711326", "酷安主页链接");

        content.addView(infoCard);

        // 3. 「协议与声明」卡片
        addSectionTitle(content, "协议与声明", p, dp);

        LinearLayout legalCard = new LinearLayout(this);
        legalCard.setOrientation(LinearLayout.VERTICAL);
        legalCard.setPadding((int) (18 * dp), (int) (4 * dp), (int) (18 * dp), (int) (4 * dp));
        legalCard.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, radius, 1));
        legalCard.setElevation(elev ? 1.5f * dp : 0f);
        ThemeManager.applySoftShadowTint(legalCard, p.isDark);

        View rowPrivacy = addRow(legalCard, R.drawable.ic_about_privacy, "隐私政策", "", p, dp);
        attachPress(rowPrivacy);
        rowPrivacy.setOnClickListener(v -> {
            try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
            showPrivacyPolicyDialog();
        });
        addDivider(legalCard, p, dp);

        View rowTerms = addRow(legalCard, R.drawable.ic_about_terms, "用户协议", "", p, dp);
        attachPress(rowTerms);
        rowTerms.setOnClickListener(v -> {
            try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
            showUserAgreementDialog();
        });
        addDivider(legalCard, p, dp);

        View rowLicense = addRow(legalCard, R.drawable.ic_about_license, "开源协议与第三方声明", "", p, dp);
        attachPress(rowLicense);
        rowLicense.setOnClickListener(v -> {
            try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
            showOpenSourceNoticeDialog();
        });

        content.addView(legalCard);

        // 底部简洁版本灰字
        TextView footer = new TextView(this);
        footer.setText("轻渡 LiteFerry v" + finalVerName);
        footer.setGravity(Gravity.CENTER);
        footer.setTextSize(11.5f);
        int footerGray = Color.argb(p.isDark ? 128 : 148,
                Color.red(p.textSecondary), Color.green(p.textSecondary), Color.blue(p.textSecondary));
        footer.setTextColor(footerGray);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.topMargin = (int) (22 * dp);
        footer.setLayoutParams(fLp);
        content.addView(footer);

        scroll.addView(content);
        backdropContainer.addView(scroll);
        root.addView(backdropContainer);

        // 顶部悬浮液态玻璃导航栏（与极速快传 / 掌上 NAS / 外网穿透顶栏及返回按钮 100% 统一）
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
        btnBack.setClickable(true);
        btnBack.setFocusable(true);
        btnBack.setLayoutParams(new LinearLayout.LayoutParams((int) (40 * dp), (int) (40 * dp)));
        attachPress(btnBack);
        btnBack.setOnClickListener(v -> PredictiveBackHelper.finishWithPop(this));
        barRow.addView(btnBack);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("关于");
        tvTitle.setTextSize(15f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setTextColor(p.textPrimary);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = (int) (4 * dp);
        tvTitle.setLayoutParams(titleLp);
        barRow.addView(tvTitle);

        TextView tvTopVer = new TextView(this);
        tvTopVer.setText("v" + finalVerName);
        tvTopVer.setTextSize(12f);
        tvTopVer.setTypeface(null, Typeface.BOLD);
        tvTopVer.setGravity(Gravity.CENTER);
        tvTopVer.setMinHeight((int) (28 * dp));
        ThemeManager.styleStatusGlassBadge(this, tvTopVer, false, false);
        barRow.addView(tvTopVer);

        topGlassBar.addView(barRow);
        root.addView(topGlassBar);

        setContentView(root);

        glassHost = new LiquidGlassHost(this, backdropContainer, topGlassBar);
        glassHost.attachScrollView(scroll);
        glassHost.applyThemeToControls();

        backHelper = new PredictiveBackHelper(this, () -> true);
        backHelper.syncSystemBackIntercept(false, this::onBackPressed);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (backHelper != null && backHelper.onDispatchTouchEvent(ev)) return true;
        return super.dispatchTouchEvent(ev);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        PredictiveBackHelper.finishWithPop(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (glassHost != null) glassHost.onResume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (glassHost != null) glassHost.onPause();
    }

    @Override
    protected void onDestroy() {
        if (activeMorphView != null) activeMorphView.stopAnimation();
        if (glassHost != null) glassHost.release();
        if (backHelper != null) backHelper.cleanup();
        super.onDestroy();
    }

    private int getStatusBarHeight() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) return getResources().getDimensionPixelSize(resId);
        return (int) (24 * getResources().getDisplayMetrics().density);
    }

    private void addSectionTitle(LinearLayout parent, String text, ThemeManager.Palette p, float dp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(p.textSecondary);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = (int) (18 * dp);
        lp.bottomMargin = (int) (8 * dp);
        lp.leftMargin = (int) (6 * dp);
        tv.setLayoutParams(lp);
        parent.addView(tv);
    }

    private LinearLayout addRow(LinearLayout parent, int iconRes, String title, String hint,
                                ThemeManager.Palette p, float dp) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (50 * dp)));

        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(p.textPrimary);
        iv.setLayoutParams(new LinearLayout.LayoutParams((int) (20 * dp), (int) (20 * dp)));
        row.addView(iv);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(14.5f);
        tvTitle.setTextColor(p.textPrimary);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = (int) (13 * dp);
        tvTitle.setLayoutParams(tLp);
        row.addView(tvTitle);

        if (hint != null && !hint.isEmpty()) {
            TextView tvHint = new TextView(this);
            tvHint.setText(hint);
            tvHint.setTextSize(12.5f);
            tvHint.setTextColor(p.textSecondary);
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hLp.rightMargin = (int) (6 * dp);
            tvHint.setLayoutParams(hLp);
            row.addView(tvHint);
        }

        TextView tvArrow = new TextView(this);
        tvArrow.setText("›");
        tvArrow.setTextSize(20f);
        int arrowColor = Color.argb(p.isDark ? 125 : 145,
                Color.red(p.textSecondary), Color.green(p.textSecondary), Color.blue(p.textSecondary));
        tvArrow.setTextColor(arrowColor);
        row.addView(tvArrow);

        parent.addView(row);
        return row;
    }

    private void addDivider(LinearLayout parent, ThemeManager.Palette p, float dp) {
        View div = new View(this);
        div.setBackgroundColor(p.cardBorder);
        div.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) Math.max(1f, dp)));
        parent.addView(div);
    }

    private void attachPress(View v) {
        if (v == null) return;
        v.setOnTouchListener((view, ev) -> {
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.98f).scaleY(0.98f).alpha(0.78f).setDuration(90).start();
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start();
            }
            return false;
        });
    }

    private void bindLinkRow(View row, final String url, final String label) {
        attachPress(row);
        row.setOnClickListener(v -> {
            try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Throwable t) {
                copyText(label, url);
            }
        });
        row.setOnLongClickListener(v -> {
            copyText(label, url);
            return true;
        });
    }

    private void copyText(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text));
                Toast.makeText(this, "已复制" + label + "：" + text, Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {}
    }

    private void showPrivacyPolicyDialog() {
        showLegalDocDialog(
                "隐私政策",
                "生效日期：2026年12月\n\n"
                + "轻渡（LiteFerry）是一款坚持“本地优先、零云端采集”原则的开源局域网传输与掌上 NAS 工具。我们非常重视您的隐私与数据安全，请在使用前仔细阅读本政策：\n\n"
                + "一、信息收集与存储原则\n"
                + "1. 无账号体系、无统计追踪：本应用不要求注册账号，不集成任何第三方广告 SDK、埋点分析或云端数据收集服务。\n"
                + "2. 本地存储：您在应用内设置的端口、主题配色、虚拟挂载规则及 NAS 访问凭证仅保存在您的设备本地（SharedPreferences），不会上传至开发者服务器。\n\n"
                + "二、核心权限用途说明\n"
                + "• 存储权限（读写外部存储 / 所有文件访问）：仅用于在您主动开启快传或 NAS 服务时读取与保存您指定的共享文件。\n"
                + "• 网络与 Wi-Fi 状态权限：用于获取本机局域网 IP、在局域网内监听 HTTP / WebDAV / FTP / SFTP / SMB2 服务端口，以及进行局域网设备互传。\n"
                + "• 前台服务与通知权限：用于在后台保持传输和 NAS 服务稳定运行，防止系统误杀。\n"
                + "• 相机权限（如使用扫码连接）：仅在您主动点击扫码时调用，不保存任何图像或视频。\n\n"
                + "三、外网穿透第三方通道说明\n"
                + "仅当您主动启用「外网穿透」功能时，本应用才会启动您选择的第三方开源通道客户端（Cloudflare Tunnel 或 bore），将本地端口映射至公网。穿透流量将经由对应第三方中继节点转发，并受其服务条款与隐私政策约束；开发者不运营任何中继服务器，亦无法查看您的传输内容。建议在公网暴露服务时务必开启密码保护或使用支持 HTTPS 的通道。\n\n"
                + "四、联系与开源审计\n"
                + "本应用已在 GitHub（github.com/huanleyabo/LiteFerry）完整开源，您可随时审查全部源代码以核实隐私承诺。"
        );
    }

    private void showUserAgreementDialog() {
        showLegalDocDialog(
                "用户协议",
                "生效日期：2026年12月\n\n"
                + "欢迎使用轻渡（LiteFerry）。下载、安装或使用本软件即表示您同意遵守以下条款：\n\n"
                + "一、软件定位与开源授权\n"
                + "1. 本软件由独立开发者 huanleyabo（欢乐鸭脖）基于 Apache License 2.0 协议开源发布，提供局域网极速快传、掌上多协议 NAS（HTTP/WebDAV/FTP/FTPS/SFTP/SMB2）及可选外网穿透工具功能。\n"
                + "2. 您可在遵守 Apache-2.0 协议及保留版权与 NOTICE 声明的前提下自由使用、学习、修改与分发本软件。\n\n"
                + "二、合规使用与用户责任\n"
                + "1. 本软件仅为本地文件传输与网络协议工具。您应对通过本软件共享、传输或暴露至公网的全部文件内容及其合法性自行承担责任，严禁利用本软件传播违法违规、侵权或恶意内容。\n"
                + "2. 开启局域网共享或外网穿透前，请确认您处于可信网络环境，并根据需要开启“只读模式”或“账号密码保护”，妥善保管访问链接与密码，因配置不当或凭证泄露导致的风险由使用者自行承担。\n\n"
                + "三、第三方服务免责\n"
                + "外网穿透功能调用的 Cloudflare Tunnel、bore 等属于独立第三方开源工具或公共中继服务，其可用性、带宽速度与安全性由对应服务提供方决定，本软件不对其服务稳定性作任何保证。\n\n"
                + "四、免责声明\n"
                + "依据 Apache-2.0 协议，本软件按“现状（AS IS）”提供，不附带任何明示或暗示的担保。在适用法律允许的最大范围内，开发者不对因使用或无法使用本软件而产生的直接或间接数据丢失、设备故障或网络风险承担赔偿责任，重要文件请提前做好备份。"
        );
    }

    private void showOpenSourceNoticeDialog() {
        showLegalDocDialog(
                "开源协议与第三方声明",
                "一、开源许可（Apache License 2.0）\n"
                + "轻渡（LiteFerry）Copyright 2026 huanleyabo（欢乐鸭脖），基于 Apache-2.0 协议开源发布。\n"
                + "本软件按“现状（AS IS）”提供，不附带任何明示或暗示的担保；使用本软件传输或暴露外网服务时，请遵守当地法律法规并妥善保管访问凭证。\n\n"
                + "二、第三方开源组件归属（NOTICE）\n"
                + "• Apache MINA SSHD / MINA Core — Apache License 2.0 (The Apache Software Foundation)\n"
                + "• SLF4J — MIT License (QOS.ch)\n"
                + "• cloudflared — Apache License 2.0 (Cloudflare, Inc.)\n"
                + "• bore — MIT License (Eric Zhang)\n"
                + "• Mozilla CA Certificate Store — MPL-2.0 (Mozilla Foundation)\n\n"
                + "三、商标与品牌免责声明\n"
                + "应用内提及或链接的哔哩哔哩、抖音、GitHub、酷安、Cloudflare 等名称及标识均归各自权利人所有，仅作页面链接与协议标识用途，本软件与上述品牌无官方隶属关系。"
        );
    }

    private void showLegalDocDialog(String titleText, String bodyText) {
        ThemeManager.Palette p = ThemeManager.getPalette(this);
        float dp = getResources().getDisplayMetrics().density;
        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * dp);
        box.setPadding(pad, pad, pad, pad);
        box.setBackground(ThemeManager.makeRoundedBg(this, p.card, p.cardBorder, 20f, 1));

        TextView title = new TextView(this);
        title.setText(titleText);
        title.setTextSize(16.5f);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(p.textPrimary);
        box.addView(title);

        ScrollView sv = new ScrollView(this);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (340 * dp));
        svLp.topMargin = (int) (12 * dp);
        sv.setLayoutParams(svLp);

        TextView body = new TextView(this);
        body.setTextSize(12.5f);
        body.setLineSpacing(0f, 1.4f);
        body.setTextColor(p.textSecondary);
        body.setText(bodyText);
        sv.addView(body);
        box.addView(sv);

        TextView closeBtn = new TextView(this);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (42 * dp));
        btnLp.topMargin = (int) (14 * dp);
        closeBtn.setLayoutParams(btnLp);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setText("我知道了");
        closeBtn.setTextSize(14f);
        closeBtn.setTypeface(null, Typeface.BOLD);
        closeBtn.setTextColor(p.textPrimary);
        closeBtn.setBackground(ThemeManager.makeSecondaryPillBg(this, p, 999f));
        closeBtn.setOnClickListener(v -> dlg.dismiss());
        box.addView(closeBtn);

        dlg.setContentView(box);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int w = (int) (getResources().getDisplayMetrics().widthPixels * 0.88f);
            dlg.getWindow().setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }

    /**
     * 精密嵌套几何光圈 × 建筑格栅波（高级多阶配色 + 柔光微点阵背景动效，120fps 纯原生矢量硬件抗锯齿）：
     * - 背景层：随光圈滑移的柔和径向氛围底光 + 极细 14dp 瑞士精密点阵波纹 + 一道 28° 液态玻璃缎面扫光
     * - 配色层：基于当前主题色自动派生 6 阶低饱和高级色盘（柔雾灰蓝 / 主题主色 / 邻近青靛 / 建筑石墨 / 珠光浅调 / 深邃晶核）
     * - 终态层：6 层光圈归零对齐携残影落位左侧 52dp 槽位，渐进绘出轻渡矢量标并 1:1 无缝融出真实图标与交错渐显名称
     */
    private static final class MorphingGeometryView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint auraPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF rect = new android.graphics.RectF();
        private final android.graphics.Matrix gradMatrix = new android.graphics.Matrix();

        private final RadialGradient auraGrad;
        private final LinearGradient sheenGrad;
        private final int[] layerColors = new int[6];
        private final int companionColor;
        private final int slateColor;

        private final int cardBgColor;
        private final int accentColor;
        private final int inkColor;
        private final int iconInkColor = 0xFF18181B;
        private final boolean isDarkTheme;
        private final float cornerRadiusPx;
        private final android.graphics.drawable.Drawable iconBgDrawable;
        private final android.graphics.drawable.Drawable iconDrawable;

        private ValueAnimator playAnim;
        private float progress = 0f; // 0 -> 1 over 3.2s

        MorphingGeometryView(Context ctx, int cardBgColor, int accentColor, int inkColor,
                             boolean isDark, float cornerRadiusPx) {
            super(ctx);
            this.cardBgColor = cardBgColor;
            this.accentColor = accentColor;
            this.inkColor = inkColor;
            this.isDarkTheme = isDark;
            this.cornerRadiusPx = cornerRadiusPx;
            this.iconBgDrawable = ctx.getResources().getDrawable(R.drawable.launcher_icon_rounded, ctx.getTheme());
            this.iconDrawable = ctx.getResources().getDrawable(R.drawable.ic_launcher, ctx.getTheme());

            // 精选 Apple Studio 钴蓝 × 鸢尾紫 × 冰青三阶高质感色盘（深浅主题独立精调，通透干净不发灰）
            int toneMain     = isDark ? 0xFF60A5FA : 0xFF2563EB; // 钴蓝 / 天青蓝
            int toneAnalog   = isDark ? 0xFFA78BFA : 0xFF6366F1; // 鸢尾靛紫
            int toneCore     = isDark ? 0xFF38BDF8 : 0xFF0EA5E9; // 冰晶亮青
            int toneMist     = isDark ? 0xFF93C5FD : 0xFF60A5FA;
            int tonePearl    = isDark ? 0xFFC4B5FD : 0xFF818CF8;
            int toneGraphite = isDark ? 0xFF94A3B8 : 0xFF64748B;

            this.companionColor = toneAnalog;
            this.slateColor = toneGraphite;
            layerColors[0] = toneMist;
            layerColors[1] = toneMain;
            layerColors[2] = toneAnalog;
            layerColors[3] = toneGraphite;
            layerColors[4] = tonePearl;
            layerColors[5] = toneCore;

            // 背景柔和径向氛围光（预创建零分配）
            int ar = Color.red(toneMain);
            int ag = Color.green(toneMain);
            int ab = Color.blue(toneMain);
            int cr = Color.red(toneAnalog);
            int cg = Color.green(toneAnalog);
            int cb = Color.blue(toneAnalog);
            auraGrad = new RadialGradient(0f, 0f, 1f,
                    new int[]{
                            Color.argb(isDark ? 56 : 36, ar, ag, ab),
                            Color.argb(isDark ? 26 : 18, cr, cg, cb),
                            0x00000000
                    },
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP);

            // 背景 28° 液态玻璃缎面扫光（极克制高级感）
            int sheenPeak = isDark ? 0x22FFFFFF : 0x52FFFFFF;
            int sheenMid  = isDark ? 0x0EFFFFFF : 0x24FFFFFF;
            sheenGrad = new LinearGradient(-0.5f, -0.25f, 0.5f, 0.25f,
                    new int[]{0x00FFFFFF, sheenMid, sheenPeak, sheenMid, 0x00FFFFFF},
                    new float[]{0f, 0.30f, 0.50f, 0.70f, 1f}, Shader.TileMode.CLAMP);

            bgPaint.setStyle(Paint.Style.FILL);
            auraPaint.setStyle(Paint.Style.FILL);
            auraPaint.setShader(auraGrad);
            dotPaint.setStyle(Paint.Style.FILL);
            sheenPaint.setStyle(Paint.Style.FILL);
            sheenPaint.setShader(sheenGrad);
            fillPaint.setStyle(Paint.Style.FILL);
            barPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
        }

        void playOnce(final Runnable onFinished) {
            stopAnimation();
            progress = 0f;
            playAnim = ValueAnimator.ofFloat(0f, 1f);
            playAnim.setDuration(3850L);
            playAnim.setInterpolator(new LinearInterpolator());
            playAnim.addUpdateListener(a -> {
                progress = (Float) a.getAnimatedValue();
                invalidate();
            });
            playAnim.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled = false;
                @Override
                public void onAnimationCancel(Animator animation) {
                    cancelled = true;
                }
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (!cancelled && onFinished != null) {
                        onFinished.run();
                    }
                }
            });
            playAnim.start();
        }

        void stopAnimation() {
            if (playAnim != null) {
                playAnim.cancel();
                playAnim = null;
            }
        }

        private float clamp01(float v) {
            return v < 0f ? 0f : (v > 1f ? 1f : v);
        }

        private float range(float p, float a, float b) {
            return clamp01((p - a) / (b - a));
        }

        private float easeInOutCubic(float t) {
            return t < 0.5f ? 4f * t * t * t : 1f - (float) Math.pow(-2f * t + 2f, 3) / 2f;
        }

        private float easeOutCubic(float t) {
            float u = 1f - t;
            return 1f - u * u * u;
        }

        private float easeOutBack(float t) {
            float c1 = 1.50f;
            float c3 = c1 + 1f;
            float u = t - 1f;
            return 1f + c3 * u * u * u + c1 * u * u;
        }

        private float lerp(float a, float b, float t) {
            return a + (b - a) * t;
        }

        private int withAlpha(int color, int alpha) {
            int a = Math.max(0, Math.min(255, alpha));
            return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
        }

        private int blendColor(int c1, int c2, float t) {
            float k = clamp01(t);
            int a = Math.round(lerp(Color.alpha(c1), Color.alpha(c2), k));
            int r = Math.round(lerp(Color.red(c1), Color.red(c2), k));
            int g = Math.round(lerp(Color.green(c1), Color.green(c2), k));
            int b = Math.round(lerp(Color.blue(c1), Color.blue(c2), k));
            return Color.argb(a, r, g, b);
        }

        private void drawRotatedSquare(Canvas canvas, float cx, float cy, float size, float radius,
                                       float deg, int fillCol, int strokeCol, float strokeW) {
            if (size <= 0.5f) return;
            canvas.save();
            canvas.translate(cx, cy);
            if (Math.abs(deg) > 0.05f) canvas.rotate(deg);
            float half = size * 0.5f;
            rect.set(-half, -half, half, half);
            float rr = Math.min(radius, half);
            if (Color.alpha(fillCol) > 0) {
                fillPaint.setColor(fillCol);
                canvas.drawRoundRect(rect, rr, rr, fillPaint);
            }
            if (Color.alpha(strokeCol) > 0 && strokeW > 0.2f) {
                strokePaint.setStrokeWidth(strokeW);
                strokePaint.setColor(strokeCol);
                canvas.drawRoundRect(rect, rr, rr, strokePaint);
            }
            canvas.restore();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            float dp = getResources().getDisplayMetrics().density;
            float cx = w * 0.5f;
            float cy = h * 0.5f;

            // 真实图标精确槽位（与 brandNormalLayer 中 18dp 左边距 + 52dp 图标 1:1 对齐）
            float iconSize = 52f * dp;
            float iconPad = 6f * dp;
            float innerIconSize = iconSize - iconPad * 2f; // 40dp
            float iconCx = 18f * dp + iconSize * 0.5f;
            float iconCy = cy;
            float iconCorner = 13f * dp;

            float tTwist  = easeInOutCubic(range(progress, 0.10f, 0.68f));
            float tAlign  = easeInOutCubic(range(progress, 0.58f, 0.72f));
            float tGlide  = easeInOutCubic(range(progress, 0.60f, 0.78f));
            float tFrame  = easeInOutCubic(range(progress, 0.70f, 0.83f));
            float tReveal = easeInOutCubic(range(progress, 0.89f, 1.00f));
            float curCx = lerp(cx, iconCx, tGlide);

            // =========================================================================
            // 0. 高级背景层：哑光底面 + 跟随光圈的柔光氛围 + 瑞士微点阵波纹 + 玻璃缎面扫光
            // =========================================================================
            bgPaint.setColor(cardBgColor);
            canvas.drawRoundRect(0, 0, w, h, cornerRadiusPx, cornerRadiusPx, bgPaint);

            // 0a) 跟随光圈移动的柔和径向氛围光（0.02 -> 0.88 平滑呼吸）
            float auraEnv = (float) Math.sin(range(progress, 0.01f, 0.88f) * Math.PI);
            if (auraEnv > 0.01f) {
                float auraRx = Math.max(w * 0.48f, 140f * dp) * (0.85f + 0.25f * auraEnv);
                float auraRy = Math.max(h * 0.95f, 76f * dp);
                gradMatrix.setScale(auraRx, auraRy);
                gradMatrix.postTranslate(curCx, iconCy);
                auraGrad.setLocalMatrix(gradMatrix);
                auraPaint.setAlpha(Math.round(255f * auraEnv));
                canvas.drawRoundRect(0, 0, w, h, cornerRadiusPx, cornerRadiusPx, auraPaint);
            }

            // 0b) 极细瑞士精密点阵底纹（随光圈能量波产生细腻呼吸起伏）
            float dotEnv = (float) Math.sin(range(progress, 0.03f, 0.78f) * Math.PI);
            if (dotEnv > 0.01f) {
                float step = 14f * dp;
                float waveRadius = lerp(18f * dp, w * 0.56f, easeOutCubic(range(progress, 0.04f, 0.58f)));
                float bandW = 44f * dp;
                float startX = (w % step) * 0.5f + step * 0.5f;
                float startY = (h % step) * 0.5f + step * 0.5f;
                for (float dy = startY; dy < h - 4f * dp; dy += step) {
                    for (float dx = startX; dx < w - 4f * dp; dx += step) {
                        float dist = (float) Math.hypot(dx - curCx, dy - iconCy);
                        float ringHit = (float) Math.exp(-Math.pow((dist - waveRadius) / bandW, 2));
                        float baseAlpha = isDarkTheme ? 22f : 18f;
                        int a = Math.round((baseAlpha + ringHit * (isDarkTheme ? 48f : 38f)) * dotEnv);
                        if (a < 3) continue;
                        int dotCol = ringHit > 0.35f ? companionColor : slateColor;
                        dotPaint.setColor(withAlpha(dotCol, a));
                        canvas.drawCircle(dx, dy, (0.95f + ringHit * 0.75f) * dp, dotPaint);
                    }
                }
            }

            // 0c) 一道 28° 液态玻璃缎面扫光（0.16 -> 0.64 优雅掠过整张卡片）
            float tSheen = range(progress, 0.16f, 0.64f);
            if (tSheen > 0.001f && tSheen < 0.999f) {
                float sheenX = lerp(-w * 0.35f, w * 1.35f, easeInOutCubic(tSheen));
                gradMatrix.setScale(w * 0.52f, h * 1.4f);
                gradMatrix.postTranslate(sheenX, cy);
                sheenGrad.setLocalMatrix(gradMatrix);
                sheenPaint.setAlpha(Math.round(255f * (float) Math.sin(tSheen * Math.PI)));
                canvas.drawRoundRect(0, 0, w, h, cornerRadiusPx, cornerRadiusPx, sheenPaint);
            }

            // =========================================================================
            // 1. 两侧对称极简建筑格栅（每侧仅 3 道，留白舒展，与中央光圈主次分明）
            // =========================================================================
            float tLouverEnv = (float) Math.sin(range(progress, 0.03f, 0.62f) * Math.PI);
            if (tLouverEnv > 0.01f) {
                int countPerSide = 3;
                float startOffset = 52f * dp;
                float maxDist = Math.min(w * 0.38f, startOffset + 42f * dp);
                float barW = 2.2f * dp;
                float maxBarH = Math.min(h * 0.46f, 34f * dp);

                for (int i = 0; i < countPerSide; i++) {
                    float frac = i / (float) (countPerSide - 1);
                    float localStart = 0.04f + frac * 0.11f;
                    float localEnd   = 0.49f + (1f - frac) * 0.12f;
                    float lt = range(progress, localStart, localEnd);
                    if (lt <= 0.001f || lt >= 0.999f) continue;

                    float env = (float) Math.sin(lt * Math.PI);
                    float wave = 0.72f + 0.28f * (float) Math.sin(lt * Math.PI * 2.0f - frac * 1.6f);
                    float bh = maxBarH * env * wave * (1f - 0.36f * frac);
                    float dist = lerp(startOffset, maxDist, frac);

                    int barCol = blendColor(layerColors[1], companionColor, frac * 0.85f);
                    int alpha = Math.round((isDarkTheme ? 115f : 88f) * env * (1f - 0.34f * frac));
                    barPaint.setColor(withAlpha(barCol, alpha));

                    rect.set(cx + dist - barW * 0.5f, cy - bh * 0.5f, cx + dist + barW * 0.5f, cy + bh * 0.5f);
                    canvas.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, barPaint);
                    rect.set(cx - dist - barW * 0.5f, cy - bh * 0.5f, cx - dist + barW * 0.5f, cy + bh * 0.5f);
                    canvas.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, barPaint);
                }
            }

            // =========================================================================
            // 2. 中央 6 层精密嵌套几何光圈（多阶低饱和高级色盘 + 残影归零滑移）
            // =========================================================================
            float settleBump = (float) Math.sin(range(progress, 0.78f, 0.89f) * Math.PI) * 0.03f;
            float boxScale = 1f + settleBump;

            if (tGlide > 0.05f && tGlide < 0.95f) {
                float trailEnv = (float) Math.sin(tGlide * Math.PI);
                for (int k = 1; k <= 2; k++) {
                    float lagT = clamp01(tGlide - k * 0.075f);
                    float tx = lerp(cx, iconCx, easeInOutCubic(lagT));
                    float tSize = lerp(54f * dp, iconSize, lagT) * (1f - k * 0.07f);
                    int ta = Math.round((isDarkTheme ? 66f : 48f) * trailEnv * (1f - k * 0.34f));
                    drawRotatedSquare(canvas, tx, iconCy, tSize, iconCorner, 0f,
                            0, withAlpha(k == 1 ? layerColors[1] : companionColor, ta), 1.1f * dp);
                }
            }

            // 精炼 3 层嵌套光圈（外框 56dp / 中框 38dp / 内核 19dp，间距通透、线条利落不杂乱）
            float apertureFade = 1f - range(progress, 0.72f, 0.82f);
            if (apertureFade > 0.01f) {
                float[] baseSizes = {56f * dp, 38f * dp, 19f * dp};
                int[] pickColors = {layerColors[1], companionColor, layerColors[5]};
                float[] strokeWidths = {1.65f * dp, 1.30f * dp, 0.90f * dp};

                for (int i = 0; i < 3; i++) {
                    float pop = easeOutBack(range(progress, 0.01f + i * 0.045f, 0.17f + i * 0.045f));
                    if (pop <= 0.01f) continue;

                    float targetAlignSize = (i == 0) ? iconSize : (i == 1 ? iconSize * 0.78f : iconSize * 0.42f);
                    float size = lerp(baseSizes[i], targetAlignSize, tAlign) * Math.max(0f, pop);

                    // 多圈顺滑反向旋转（外框 +720° 两圈 / 中框 -720° 反向两圈 / 内核 +1080° 三圈，终点精确归零无倒转）
                    float baseDeg = (i == 0 ? -15f : (i == 1 ? 15f : 0f)) * (1f - tAlign);
                    float fullSpins = (i == 0 ? 720f : (i == 1 ? -720f : 1080f));
                    float deg = baseDeg + fullSpins * tTwist;

                    float breathe = (float) Math.sin(tTwist * Math.PI * 2f) * 0.5f + 0.5f;
                    breathe *= (float) Math.sin(tTwist * Math.PI);
                    float r = lerp(lerp(8f * dp, size * 0.42f, breathe), iconCorner * (1f - i * 0.2f), tAlign);

                    boolean isCore = (i == 2);
                    int col = pickColors[i];
                    int strokeA = Math.round((isDarkTheme ? 215f : 195f) * apertureFade);
                    int fillA = isCore
                            ? Math.round(235f * apertureFade * (1f - tAlign * 0.78f))
                            : Math.round((isDarkTheme ? 22f : 16f) * apertureFade * (1f - tAlign));

                    drawRotatedSquare(canvas, curCx, iconCy, size, r, deg,
                            withAlpha(col, fillA),
                            isCore ? withAlpha(0xFFFFFFFF, Math.round(140f * apertureFade * (1f - tAlign))) : withAlpha(col, strokeA),
                            strokeWidths[i]);
                }
            }

            // =========================================================================
            // 3. 左侧落位定格（0.68 -> 1.00）：白底圆角框 + 轻渡精准矢量标 -> 1:1 融出真实图标
            // =========================================================================
            float tPulse = range(progress, 0.73f, 0.90f);
            if (tPulse > 0.001f && tPulse < 0.999f) {
                float pe = easeOutCubic(tPulse);
                float ps = lerp(iconSize, iconSize + 18f * dp, pe);
                drawRotatedSquare(canvas, iconCx, iconCy, ps, iconCorner + 4f * dp * pe, 0f,
                        0, withAlpha(companionColor, Math.round(155f * (1f - pe))), 1.4f * dp * (1f - 0.45f * pe));
            }

            if (tFrame > 0.01f && tReveal < 0.999f) {
                int fAlpha = Math.round(255f * tFrame * (1f - tReveal));
                float sz = iconSize * boxScale;
                drawRotatedSquare(canvas, iconCx, iconCy, sz, iconCorner * boxScale, 0f,
                        Color.argb(fAlpha, 255, 255, 255),
                        withAlpha(0xFFE4E4E7, fAlpha),
                        1.0f * dp * boxScale);
            }

            int vecAlpha = Math.round(255f * clamp01(range(progress, 0.70f, 0.79f)) * (1f - tReveal));
            if (vecAlpha > 0) {
                float s = innerIconSize * boxScale;
                float strokeW = Math.max(1.6f * dp, s * 0.044f);
                strokePaint.setStrokeWidth(strokeW);
                strokePaint.setColor(withAlpha(iconInkColor, vecAlpha));

                float tBar   = easeOutCubic(range(progress, 0.70f, 0.79f));
                float tShaft = easeOutCubic(range(progress, 0.73f, 0.83f));
                float tWings = easeOutBack(range(progress, 0.76f, 0.86f));
                float jumpY  = -(float) Math.sin(range(progress, 0.77f, 0.87f) * Math.PI) * 3.0f * dp;

                float bY = iconCy + 0.211f * s;
                float bHalfW = 0.170f * s * tBar;
                if (bHalfW > 0.5f) {
                    canvas.drawLine(iconCx - bHalfW, bY, iconCx + bHalfW, bY, strokePaint);
                }

                float shaftBot = iconCy + 0.094f * s + jumpY;
                float shaftTop = lerp(shaftBot, iconCy - 0.213f * s + jumpY, tShaft);
                if (Math.abs(shaftBot - shaftTop) > 0.5f) {
                    canvas.drawLine(iconCx, shaftBot, iconCx, shaftTop, strokePaint);
                }

                float wScale = clamp01(tWings);
                float wingDx = 0.145f * s * wScale;
                float wingDy = 0.145f * s * wScale;
                if (wingDx > 0.5f) {
                    canvas.drawLine(iconCx, shaftTop, iconCx - wingDx, shaftTop + wingDy, strokePaint);
                    canvas.drawLine(iconCx, shaftTop, iconCx + wingDx, shaftTop + wingDy, strokePaint);
                }
            }

            if (tReveal > 0.01f && iconBgDrawable != null && iconDrawable != null) {
                int iAlpha = Math.round(255f * tReveal);
                float half = iconSize * 0.5f * boxScale;
                int l = Math.round(iconCx - half);
                int t = Math.round(iconCy - half);
                int r = Math.round(iconCx + half);
                int b = Math.round(iconCy + half);

                iconBgDrawable.setBounds(l, t, r, b);
                iconBgDrawable.setAlpha(iAlpha);
                iconBgDrawable.draw(canvas);

                int padPx = Math.round(iconPad * boxScale);
                iconDrawable.setBounds(l + padPx, t + padPx, r - padPx, b - padPx);
                iconDrawable.setAlpha(iAlpha);
                iconDrawable.draw(canvas);
            }
        }
    }
}
