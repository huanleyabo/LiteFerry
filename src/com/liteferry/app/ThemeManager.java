package com.liteferry.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.Switch;
import android.widget.TextView;

/**
 * 轻渡统一主题与个性化引擎（v5.1.0 全应用同步版）：
 * - 支持 6 套预设主题（含暗夜曜黑）+ 7 档强调色 + 圆角/阴影/紧凑/网格/采光
 * - 液态玻璃仅保留单一开关，内置精调水透光学参数
 * - 提供 applyThemeToHierarchy()，将主题与个性化设置无缝同步至全应用所有页面
 */
public class ThemeManager {

    private static final String PREFS = "liteferry_theme_prefs";
    private static volatile Palette sCachedPalette = null;
    private static volatile int sCachedPreset = -1;
    private static volatile int sCachedAccent = -1;
    private static final int TAG_ROLE = 0x7F090001;
    private static final int TAG_ORIG_COLOR = 0x7F090002;
    private static final int TAG_ORIG_PAD = 0x7F090003;

    public static final String[] PRESET_NAMES = {
            "暖石极简", "暗夜曜黑", "雾蓝晴空", "松林薄荷", "暮光薰衣", "琥珀暖阳"
    };

    public static final String[] ACCENT_NAMES = {
            "跟随主题", "钴蓝", "翡翠", "紫罗兰", "珊瑚红", "琥珀橙", "极简黑"
    };

    public static final int[] ACCENT_COLORS = {
            0, 0xFF2563EB, 0xFF16A34A, 0xFF7C3AED, 0xFFE11D48, 0xFFD97706, 0xFF111113
    };

    public static class Palette {
        public final int bg;
        public final int card;
        public final int cardBorder;
        public final int heroBg;
        public final int heroText;
        public final int heroSub;
        public final int heroChipBg;
        public final int textPrimary;
        public final int textSecondary;
        public final int accent;
        public final int pillBg;
        public final int gridLine;
        public final boolean isDark;

        public Palette(int bg, int card, int cardBorder, int heroBg, int heroText, int heroSub,
                       int heroChipBg, int textPrimary, int textSecondary, int accent,
                       int pillBg, int gridLine, boolean isDark) {
            this.bg = bg;
            this.card = card;
            this.cardBorder = cardBorder;
            this.heroBg = heroBg;
            this.heroText = heroText;
            this.heroSub = heroSub;
            this.heroChipBg = heroChipBg;
            this.textPrimary = textPrimary;
            this.textSecondary = textSecondary;
            this.accent = accent;
            this.pillBg = pillBg;
            this.gridLine = gridLine;
            this.isDark = isDark;
        }
    }

    public static final Palette[] PRESETS = {
            // 0: 暖石极简
            new Palette(0xFFF5F5F4, 0xFFFFFFFF, 0xFFE4E4E7, 0xFF111113, 0xFFFFFFFF, 0xFFA1A1AA,
                    0xFF27272A, 0xFF111113, 0xFF52525B, 0xFF2563EB, 0xFFF4F4F5, 0xFFEBEBE7, false),
            // 1: 暗夜曜黑
            new Palette(0xFF09090B, 0xFF18181B, 0xFF27272A, 0xFF1F1F25, 0xFFFAFAFA, 0xFFA1A1AA,
                    0xFF2E2E36, 0xFFFAFAFA, 0xFFA1A1AA, 0xFF3B82F6, 0xFF27272A, 0xFF16161B, true),
            // 2: 雾蓝晴空
            new Palette(0xFFF1F5F9, 0xFFFFFFFF, 0xFFE2E8F0, 0xFF0F172A, 0xFFFFFFFF, 0xFF94A3B8,
                    0xFF1E293B, 0xFF0F172A, 0xFF475569, 0xFF2563EB, 0xFFE2E8F0, 0xFFE4ECF4, false),
            // 3: 松林薄荷
            new Palette(0xFFF3F8F5, 0xFFFFFFFF, 0xFFDCECE2, 0xFF062819, 0xFFFFFFFF, 0xFF86EFAC,
                    0xFF14472E, 0xFF062819, 0xFF476053, 0xFF16A34A, 0xFFE2F2E8, 0xFFE2EFE7, false),
            // 4: 暮光薰衣
            new Palette(0xFFF6F5FA, 0xFFFFFFFF, 0xFFE7E4F3, 0xFF1F1638, 0xFFFFFFFF, 0xFFC4B5FD,
                    0xFF342659, 0xFF1F1638, 0xFF5B5275, 0xFF7C3AED, 0xFFEDE9FE, 0xFFEAE7F5, false),
            // 5: 琥珀暖阳
            new Palette(0xFFFAF7F2, 0xFFFFFFFF, 0xFFEDE5D8, 0xFF271B10, 0xFFFFFFFF, 0xFFFCD34D,
                    0xFF44311E, 0xFF271B10, 0xFF6B5B4B, 0xFFD97706, 0xFFF5EFE4, 0xFFF0E8DC, false),
    };

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static int getPresetIndex(Context ctx) {
        int i = sp(ctx).getInt("preset", 0);
        return (i >= 0 && i < PRESETS.length) ? i : 0;
    }

    public static void setPresetIndex(Context ctx, int idx) {
        int v = Math.max(0, Math.min(idx, PRESETS.length - 1));
        sCachedPalette = null;
        sp(ctx).edit().putInt("preset", v).apply();
    }

    public static int getAccentIndex(Context ctx) {
        int i = sp(ctx).getInt("accent_idx", 0);
        return (i >= 0 && i < ACCENT_COLORS.length) ? i : 0;
    }

    public static void setAccentIndex(Context ctx, int idx) {
        int v = Math.max(0, Math.min(idx, ACCENT_COLORS.length - 1));
        sCachedPalette = null;
        sp(ctx).edit().putInt("accent_idx", v).apply();
    }

    public static boolean isGridBgEnabled(Context ctx) {
        return sp(ctx).getBoolean("plugin_grid_bg", false);
    }

    public static void setGridBgEnabled(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean("plugin_grid_bg", v).apply();
    }

    private static Boolean cachedLegacyLowPower = null;

    /**
     * 检测是否为十年前老设备 / 32 位低内存机型（Android 5.0-7.1、纯 32 位 CPU 或 <=2.2GB RAM）：
     * 自动关闭液态玻璃、高开销光晕阴影与开屏动画，确保老设备 60fps 流畅运行。
     */
    public static boolean isLegacyLowPowerDevice(Context ctx) {
        if (cachedLegacyLowPower != null) return cachedLegacyLowPower;
        boolean legacy = false;
        try {
            if (Build.VERSION.SDK_INT < 26) {
                legacy = true;
            } else if (Build.SUPPORTED_64_BIT_ABIS == null || Build.SUPPORTED_64_BIT_ABIS.length == 0) {
                legacy = true;
            } else if (ctx != null) {
                android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    if (am.isLowRamDevice()) {
                        legacy = true;
                    } else {
                        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                        am.getMemoryInfo(mi);
                        if (mi.totalMem > 0 && mi.totalMem <= 2350L * 1024L * 1024L) {
                            legacy = true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        cachedLegacyLowPower = legacy;
        return legacy;
    }

    public static boolean isAuraEnabled(Context ctx) {
        return sp(ctx).getBoolean("plugin_aura", !isLegacyLowPowerDevice(ctx));
    }

    public static void setAuraEnabled(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean("plugin_aura", v).apply();
    }

    public static boolean isElevationEnabled(Context ctx) {
        return sp(ctx).getBoolean("plugin_elevation", !isLegacyLowPowerDevice(ctx));
    }

    public static void setElevationEnabled(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean("plugin_elevation", v).apply();
    }

    public static boolean isCompactEnabled(Context ctx) {
        return sp(ctx).getBoolean("plugin_compact", false);
    }

    public static void setCompactEnabled(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean("plugin_compact", v).apply();
    }

    /** 0=锐利(12dp), 1=柔和(20dp), 2=大圆角(28dp) */
    public static int getRadiusStyle(Context ctx) {
        return sp(ctx).getInt("radius_style", 1);
    }

    public static void setRadiusStyle(Context ctx, int style) {
        sp(ctx).edit().putInt("radius_style", Math.max(0, Math.min(2, style))).apply();
    }

    public static float getCardRadiusDp(Context ctx) {
        int s = getRadiusStyle(ctx);
        if (s == 0) return 12f;
        if (s == 2) return 28f;
        return 20f;
    }

    /** 0=极简弹入, 1=极速淡入, 2=关闭 */
    public static int getSplashStyle(Context ctx) {
        return sp(ctx).getInt("splash_style", isLegacyLowPowerDevice(ctx) ? 2 : 0);
    }

    public static void setSplashStyle(Context ctx, int style) {
        sp(ctx).edit().putInt("splash_style", Math.max(0, Math.min(2, style))).apply();
    }

    /** 液态玻璃仅提供开关，光学参数由引擎自动锁定为最佳水透透镜值 */
    public static boolean isLiquidGlassEnabled(Context ctx) {
        return sp(ctx).getBoolean("plugin_liquid_glass", !isLegacyLowPowerDevice(ctx));
    }

    public static void setLiquidGlassEnabled(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean("plugin_liquid_glass", v).apply();
    }

    /** 0=液体玻璃（高透无边框折射，默认）, 1=磨砂玻璃（柔雾高可读） */
    public static final int GLASS_STYLE_LIQUID = 0;
    public static final int GLASS_STYLE_FROSTED = 1;

    public static int getGlassStyle(Context ctx) {
        return sp(ctx).getInt("plugin_liquid_glass_style", GLASS_STYLE_LIQUID);
    }

    public static void setGlassStyle(Context ctx, int style) {
        sp(ctx).edit().putInt("plugin_liquid_glass_style",
                style == GLASS_STYLE_FROSTED ? GLASS_STYLE_FROSTED : GLASS_STYLE_LIQUID).apply();
    }

    /**
     * 为整棵视图树的所有可点击控件自动挂载弹性按压动效（阻尼回弹 + 轻触反馈），
     * 绝不拦截 OnClickListener；对包裹 Button 的外层容器同步缩放与转发点击。
     */
    public static void attachTactileFeedbackTree(View root) {
        if (root == null) return;
        if (root instanceof android.webkit.WebView
                || root instanceof android.widget.EditText
                || root instanceof LiquidGlassView
                || root instanceof GlassSwitch) {
            return;
        }
        boolean isInteractive = (root instanceof android.widget.Button)
                || (root.isClickable()
                    && !(root instanceof android.widget.ScrollView)
                    && !(root instanceof android.widget.HorizontalScrollView)
                    && !(root instanceof BackdropContainer));
        if (isInteractive && !Boolean.TRUE.equals(root.getTag(0x7F0F1234))) {
            root.setTag(0x7F0F1234, Boolean.TRUE);
            final View animTarget;
            if (root instanceof android.widget.Button
                    && root.getParent() instanceof android.widget.FrameLayout
                    && ((android.widget.FrameLayout) root.getParent()).getChildCount() == 1) {
                final View wrapper = (View) root.getParent();
                animTarget = wrapper;
                // 若外层容器被点到边缘，转发给内部按钮，避免死区
                if (!wrapper.hasOnClickListeners()) {
                    wrapper.setOnClickListener(v -> root.performClick());
                }
            } else {
                animTarget = root;
            }
            final float pressScale = (animTarget.getWidth() > 450 || animTarget instanceof android.widget.LinearLayout)
                    ? 0.965f : 0.94f;
            root.setOnTouchListener((v, e) -> {
                int act = e.getActionMasked();
                if (act == android.view.MotionEvent.ACTION_DOWN) {
                    animTarget.animate().cancel();
                    animTarget.animate()
                            .scaleX(pressScale).scaleY(pressScale).alpha(0.88f)
                            .setDuration(95)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator(2.0f))
                            .start();
                } else if (act == android.view.MotionEvent.ACTION_MOVE) {
                    if (e.getX() < 0f || e.getY() < 0f || e.getX() > v.getWidth() || e.getY() > v.getHeight()) {
                        animTarget.animate().cancel();
                        animTarget.animate()
                                .scaleX(1f).scaleY(1f).alpha(1f)
                                .setDuration(200)
                                .setInterpolator(new android.view.animation.OvershootInterpolator(1.5f))
                                .start();
                    }
                } else if (act == android.view.MotionEvent.ACTION_UP || act == android.view.MotionEvent.ACTION_CANCEL) {
                    animTarget.animate().cancel();
                    animTarget.animate()
                            .scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(240)
                            .setInterpolator(new android.view.animation.OvershootInterpolator(1.65f))
                            .start();
                    if (act == android.view.MotionEvent.ACTION_UP) {
                        try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                    }
                }
                return false;
            });
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                attachTactileFeedbackTree(vg.getChildAt(i));
            }
        }
    }

    public static float getGlassRefractDp(Context ctx) {
        return 48f;
    }

    public static float getGlassDispersion(Context ctx) {
        return 0.36f;
    }

    public static Palette getPalette(Context ctx) {
        Palette cached = sCachedPalette;
        if (cached != null) return cached;
        int pIdx = getPresetIndex(ctx);
        int accIdx = getAccentIndex(ctx);
        Palette base = PRESETS[pIdx];
        int acc = (accIdx > 0 && accIdx < ACCENT_COLORS.length) ? ACCENT_COLORS[accIdx] : base.accent;
        if (base.isDark && acc == 0xFF111113) {
            acc = 0xFFE4E4E7;
        }
        Palette res = new Palette(
                base.bg, base.card, base.cardBorder, base.heroBg, base.heroText, base.heroSub,
                base.heroChipBg, base.textPrimary, base.textSecondary, acc,
                base.pillBg, base.gridLine, base.isDark
        );
        sCachedPreset = pIdx;
        sCachedAccent = accIdx;
        sCachedPalette = res;
        return res;
    }

    public static void resetDefaults(Context ctx) {
        sCachedPalette = null;
        sp(ctx).edit().clear().apply();
    }

    public static void applyWindowChrome(Activity act) {
        Palette p = getPalette(act);
        try {
            Window w = act.getWindow();
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
            // 沉浸式全屏 Edge-to-Edge：状态栏与底部导航栏完全透明，让柔和采光/背景色无缝延展至屏幕顶端与底端
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 28) {
                android.view.WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
            if (Build.VERSION.SDK_INT >= 29) {
                w.setStatusBarContrastEnforced(false);
                w.setNavigationBarContrastEnforced(false);
            }
            View decor = w.getDecorView();
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController ctrl = w.getInsetsController();
                if (ctrl != null) {
                    int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    ctrl.setSystemBarsAppearance(p.isDark ? 0 : mask, mask);
                }
            } else {
                int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
                if (!p.isDark && Build.VERSION.SDK_INT >= 23) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
                if (!p.isDark && Build.VERSION.SDK_INT >= 26) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
                decor.setSystemUiVisibility(flags);
            }
            applyEdgeToEdgeInsets(act);
        } catch (Throwable ignored) {}
    }

    private static void applyEdgeToEdgeInsets(Activity act) {
        ViewGroup content = act.findViewById(android.R.id.content);
        if (content == null || content.getChildCount() == 0) return;
        View rootView = content.getChildAt(0);
        if (!(rootView instanceof android.widget.FrameLayout)) return;
        final android.widget.FrameLayout root = (android.widget.FrameLayout) rootView;
        if (Boolean.TRUE.equals(root.getTag(0x7F0F2233))) return;
        root.setTag(0x7F0F2233, Boolean.TRUE);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int topInset = insets.getSystemWindowInsetTop();
            int botInset = insets.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sys = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                topInset = sys.top;
                botInset = sys.bottom;
            }
            for (int i = 0; i < root.getChildCount(); i++) {
                View ch = root.getChildAt(i);
                if (ch instanceof LiquidSplashView) {
                    continue;
                }
                if (ch instanceof BackdropContainer) {
                    applyBackdropInsets((ViewGroup) ch, topInset, botInset);
                } else if (ch.getLayoutParams() instanceof android.widget.FrameLayout.LayoutParams) {
                    android.widget.FrameLayout.LayoutParams flp = (android.widget.FrameLayout.LayoutParams) ch.getLayoutParams();
                    int g = flp.gravity;
                    if (g == android.widget.FrameLayout.LayoutParams.UNSPECIFIED_GRAVITY) {
                        continue;
                    }
                    if ((g & android.view.Gravity.TOP) == android.view.Gravity.TOP) {
                        Integer baseTop = (Integer) ch.getTag(0x7F0F2234);
                        if (baseTop == null) {
                            baseTop = flp.topMargin;
                            ch.setTag(0x7F0F2234, baseTop);
                        }
                        if (flp.topMargin != baseTop + topInset) {
                            flp.topMargin = baseTop + topInset;
                            ch.setLayoutParams(flp);
                        }
                    }
                    if ((g & android.view.Gravity.BOTTOM) == android.view.Gravity.BOTTOM) {
                        Integer baseBot = (Integer) ch.getTag(0x7F0F2235);
                        if (baseBot == null) {
                            baseBot = flp.bottomMargin;
                            ch.setTag(0x7F0F2235, baseBot);
                        }
                        if (flp.bottomMargin != baseBot + botInset) {
                            flp.bottomMargin = baseBot + botInset;
                            ch.setLayoutParams(flp);
                        }
                    }
                }
            }
            return insets;
        });
        root.requestApplyInsets();
    }

    private static void applyBackdropInsets(ViewGroup container, int topInset, int botInset) {
        for (int i = 0; i < container.getChildCount(); i++) {
            View ch = container.getChildAt(i);
            if (ch instanceof android.widget.ScrollView) {
                android.widget.ScrollView sv = (android.widget.ScrollView) ch;
                if (sv.getChildCount() > 0) {
                    padViewWithBase(sv.getChildAt(0), topInset, botInset);
                }
            } else if (ch instanceof android.widget.FrameLayout) {
                // 如 NasActivity 的多标签容器：递归处理其内部 ScrollView 与 LinearLayout 标签页
                ViewGroup fg = (ViewGroup) ch;
                for (int j = 0; j < fg.getChildCount(); j++) {
                    View tab = fg.getChildAt(j);
                    if (tab instanceof android.widget.ScrollView) {
                        android.widget.ScrollView sv = (android.widget.ScrollView) tab;
                        if (sv.getChildCount() > 0) {
                            padViewWithBase(sv.getChildAt(0), topInset, botInset);
                        }
                    } else if (tab instanceof android.widget.LinearLayout) {
                        padViewWithBase(tab, topInset, botInset);
                    }
                }
            }
        }
    }

    private static void padViewWithBase(View target, int topInset, int botInset) {
        if (target == null) return;
        int[] base = (int[]) target.getTag(0x7F0F2236);
        if (base == null) {
            base = new int[]{target.getPaddingLeft(), target.getPaddingTop(), target.getPaddingRight(), target.getPaddingBottom()};
            target.setTag(0x7F0F2236, base);
        }
        int newTop = base[1] + topInset;
        int newBot = base[3] + botInset;
        if (target.getPaddingTop() != newTop || target.getPaddingBottom() != newBot) {
            target.setPadding(base[0], newTop, base[2], newBot);
        }
    }

    /** 启动 / 未启动状态标签专用平板液态玻璃胶囊（零阴影、纯平晶透、按压弹性动效） */
    public static void styleStatusGlassBadge(Context ctx, TextView badge, boolean running, boolean onDarkCard) {
        if (badge == null) return;
        Palette p = getPalette(ctx);
        float dp = ctx.getResources().getDisplayMetrics().density;
        int padH = Math.round(11f * dp);
        int padV = Math.round(4f * dp);
        badge.setPadding(padH, padV, padH, padV);
        badge.setElevation(0f);
        badge.setStateListAnimator(null);
        boolean glassOn = isLiquidGlassEnabled(ctx);
        if (running) {
            boolean darkBg = onDarkCard || p.isDark;
            badge.setBackground(new LiquidGlassButtonDrawable(ctx, LiquidGlassButtonDrawable.Style.PRIMARY,
                    darkBg ? 0xFF22C55E : 0xFF16A34A, darkBg, 999f));
            badge.setTextColor(glassOn ? (darkBg ? 0xFF4ADE80 : 0xFF15803D) : Color.WHITE);
        } else if (onDarkCard) {
            badge.setBackground(new LiquidGlassButtonDrawable(ctx, LiquidGlassButtonDrawable.Style.HERO, Color.WHITE, true, 999f));
            badge.setTextColor(0xFFE4E4E7);
        } else {
            badge.setBackground(new LiquidGlassButtonDrawable(ctx, LiquidGlassButtonDrawable.Style.SECONDARY, p.accent, p.isDark, 999f));
            badge.setTextColor(p.textSecondary);
        }
        if (!Boolean.TRUE.equals(badge.getTag(0x7f0b0092))) {
            badge.setTag(0x7f0b0092, Boolean.TRUE);
            badge.setOnTouchListener((v, ev) -> {
                int act = ev.getActionMasked();
                if (act == android.view.MotionEvent.ACTION_DOWN) {
                    if (v.getBackground() instanceof LiquidGlassButtonDrawable) {
                        ((LiquidGlassButtonDrawable) v.getBackground()).triggerFlash();
                    }
                    v.animate().cancel();
                    if (v.isClickable() || v.hasOnClickListeners()) {
                        v.animate().scaleX(0.91f).scaleY(0.91f).alpha(0.86f)
                                .setDuration(85)
                                .setInterpolator(new android.view.animation.DecelerateInterpolator(2.0f))
                                .start();
                    } else {
                        v.animate().scaleX(0.91f).scaleY(0.91f).alpha(0.86f)
                                .setDuration(85)
                                .setInterpolator(new android.view.animation.DecelerateInterpolator(2.0f))
                                .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                                        .setDuration(210)
                                        .setInterpolator(new android.view.animation.OvershootInterpolator(2.1f))
                                        .start())
                                .start();
                        try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                    }
                } else if (act == android.view.MotionEvent.ACTION_MOVE) {
                    if (ev.getX() < 0f || ev.getY() < 0f || ev.getX() > v.getWidth() || ev.getY() > v.getHeight()) {
                        v.animate().cancel();
                        v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                                .setDuration(190)
                                .setInterpolator(new android.view.animation.OvershootInterpolator(1.8f))
                                .start();
                    }
                } else if (act == android.view.MotionEvent.ACTION_UP || act == android.view.MotionEvent.ACTION_CANCEL) {
                    v.animate().cancel();
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(220)
                            .setInterpolator(new android.view.animation.OvershootInterpolator(2.1f))
                            .start();
                    if (act == android.view.MotionEvent.ACTION_UP) {
                        try { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                    }
                }
                return false;
            });
        }
    }

    /** 简洁纯色扁平胶囊主按钮 */
    public static android.graphics.drawable.Drawable makePrimaryPillBg(Context ctx, int baseColor, float radiusDp) {
        return makeRoundedBg(ctx, baseColor, 0, radiusDp, 0);
    }

    /** 简洁扁平次级胶囊按钮 */
    public static android.graphics.drawable.Drawable makeSecondaryPillBg(Context ctx, Palette p, float radiusDp) {
        int fill = p.isDark ? 0xFF23232A : 0xFFF4F4F5;
        return makeRoundedBg(ctx, fill, p.cardBorder, radiusDp, 1);
    }

    /** 工具条简洁扁平轻色胶囊按钮 */
    public static android.graphics.drawable.Drawable makeSubtlePillBg(Context ctx, Palette p, float radiusDp) {
        int subtleBg = p.isDark ? p.pillBg : Color.argb(22, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent));
        return makeRoundedBg(ctx, subtleBg, 0, radiusDp, 0);
    }

    /** 深色 Hero 卡片上的简洁扁平半透按钮 */
    public static android.graphics.drawable.Drawable makeHeroGlassPillBg(Context ctx, float radiusDp) {
        return makeRoundedBg(ctx, 0x24FFFFFF, 0, radiusDp, 0);
    }

    public static GradientDrawable makeRoundedBg(Context ctx, int fillColor, int strokeColor, float radiusDp, int strokeWidthDp) {
        float dp = ctx.getResources().getDisplayMetrics().density;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusDp * dp);
        if (strokeWidthDp > 0 && strokeColor != 0) {
            gd.setStroke((int) Math.max(1f, strokeWidthDp * dp), strokeColor);
        }
        return gd;
    }

    /** 简洁大气的纯色 / 极细建筑网格 / 柔和顶光背景 */
    public static Drawable createStyledBackground(final Context ctx) {
        final Palette p = getPalette(ctx);
        final boolean grid = isGridBgEnabled(ctx);
        final boolean aura = isAuraEnabled(ctx);
        final float dp = ctx.getResources().getDisplayMetrics().density;

        return new Drawable() {
            private final Paint bgPaint = new Paint();
            private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint veilPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(Canvas canvas) {
                int w = getBounds().width();
                int h = getBounds().height();
                if (w <= 0 || h <= 0) return;

                bgPaint.setColor(p.bg);
                canvas.drawRect(0, 0, w, h, bgPaint);

                if (aura) {
                    int ar = Color.red(p.accent);
                    int ag = Color.green(p.accent);
                    int ab = Color.blue(p.accent);

                    // 1. 顶部极光主光池（与当前主题强调色协调，克制通透，为悬浮液态玻璃提供真实色彩纵深）
                    float r1 = Math.max(w, h) * 0.62f;
                    int c1 = p.isDark ? Color.argb(56, ar, ag, ab) : Color.argb(44, ar, ag, ab);
                    int c1Mid = p.isDark ? Color.argb(18, ar, ag, ab) : Color.argb(14, ar, ag, ab);
                    veilPaint.setShader(new RadialGradient(
                            w * 0.18f, h * 0.06f, r1,
                            new int[]{c1, c1Mid, Color.TRANSPARENT},
                            new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
                    canvas.drawRect(0, 0, w, h, veilPaint);

                    // 2. 右中冰晶天青副光池（柔美 Apple 工作室级漫射光晕）
                    float r2 = Math.max(w, h) * 0.54f;
                    int c2 = p.isDark ? Color.argb(42, 56, 189, 248) : Color.argb(34, 56, 189, 248);
                    veilPaint.setShader(new RadialGradient(
                            w * 0.90f, h * 0.36f, r2,
                            c2, Color.TRANSPARENT, Shader.TileMode.CLAMP));
                    canvas.drawRect(0, 0, w, h, veilPaint);

                    // 3. 底部淡紫/暖雾呼吸光池（让底部悬浮玻璃舱在静止状态下也具备可见折射层次）
                    float r3 = Math.max(w, h) * 0.58f;
                    int c3 = p.isDark ? Color.argb(44, 139, 92, 246) : Color.argb(28, 129, 140, 248);
                    veilPaint.setShader(new RadialGradient(
                            w * 0.28f, h * 0.92f, r3,
                            c3, Color.TRANSPARENT, Shader.TileMode.CLAMP));
                    canvas.drawRect(0, 0, w, h, veilPaint);
                }

                if (grid) {
                    gridPaint.setColor(p.gridLine);
                    gridPaint.setStrokeWidth(Math.max(1f, 0.8f * dp));
                    float step = 28f * dp;
                    int nx = (int) (w / step);
                    int ny = (int) (h / step);
                    float[] pts = new float[(nx + ny) * 4];
                    int idx = 0;
                    for (float x = step; x < w && idx + 3 < pts.length; x += step) {
                        pts[idx++] = x; pts[idx++] = 0f; pts[idx++] = x; pts[idx++] = h;
                    }
                    for (float y = step; y < h && idx + 3 < pts.length; y += step) {
                        pts[idx++] = 0f; pts[idx++] = y; pts[idx++] = w; pts[idx++] = y;
                    }
                    if (idx >= 4) canvas.drawLines(pts, 0, idx, gridPaint);
                }
            }

            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter colorFilter) {}
            @Override public int getOpacity() { return PixelFormat.OPAQUE; }
        };
    }

    /**
     * 全页面主题与个性化同步引擎：
     * 自动同步背景、卡片表面、圆角、阴影、紧凑边距、按钮强调色、输入框与文字配色至子页面（MainActivity / NasActivity），
     * 并在首次遍历时记录原始角色标签，支持任意次数的暗色/亮色/强调色无损切换。
     */
    public static void applyThemeToHierarchy(Activity act, View root, View backdropLayer) {
        if (act == null || root == null) return;
        applyWindowChrome(act);
        Palette p = getPalette(act);
        float dp = act.getResources().getDisplayMetrics().density;
        float radius = getCardRadiusDp(act);
        boolean elev = isElevationEnabled(act);
        boolean compact = isCompactEnabled(act);

        root.setBackgroundColor(p.bg);
        if (backdropLayer != null) {
            backdropLayer.setBackground(createStyledBackground(act));
        }

        walkAndStyle(act, root, p, dp, radius, elev, compact, false);
    }

    private static void walkAndStyle(Context ctx, View v, Palette p, float dp,
                                     float radius, boolean elev, boolean compact, boolean insideHero) {
        if (v == null || v instanceof LiquidGlassView) {
            // 液态玻璃容器内部只同步普通文字色，不覆盖其玻璃背景
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View c = vg.getChildAt(i);
                    if (c instanceof TextView) {
                        styleGlassChildText((TextView) c, p);
                    }
                }
            }
            return;
        }

        // 检测并记录初始角色
        String role = (String) v.getTag(TAG_ROLE);
        if (role == null) {
            role = detectRole(ctx, v);
            v.setTag(TAG_ROLE, role);
            if (v instanceof TextView) {
                v.setTag(TAG_ORIG_COLOR, ((TextView) v).getCurrentTextColor());
            }
            if ("card".equals(role) || "hero".equals(role)) {
                v.setTag(TAG_ORIG_PAD, new int[]{v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), v.getPaddingBottom()});
            }
        }

        boolean childInsideHero = insideHero;

        if ("hero".equals(role)) {
            childInsideHero = true;
            v.setBackground(makeRoundedBg(ctx, p.heroBg, p.isDark ? p.cardBorder : 0, radius, p.isDark ? 1 : 0));
            v.setElevation(elev ? 3f * dp : 0f);
            applySoftShadowTint(v, p.isDark);
            applyCardPadding(v, compact, dp);
        } else if ("card".equals(role)) {
            v.setBackground(makeRoundedBg(ctx, p.card, p.cardBorder, radius, 1));
            v.setElevation(elev ? 2f * dp : 0f);
            applySoftShadowTint(v, p.isDark);
            applyCardPadding(v, compact, dp);
        } else if ("surface_bar".equals(role)) {
            v.setBackgroundColor(p.card);
        } else if ("divider".equals(role)) {
            v.setBackgroundColor(p.cardBorder);
        } else if ("btn_primary".equals(role)) {
            v.setBackground(makePrimaryPillBg(ctx, p.accent, 999f));
            if (v instanceof TextView) {
                ((TextView) v).setTextColor(p.accent == 0xFFE4E4E7 ? 0xFF111113 : Color.WHITE);
            }
        } else if ("btn_subtle".equals(role)) {
            v.setBackground(makeSubtlePillBg(ctx, p, 999f));
            if (v instanceof TextView) {
                ((TextView) v).setTextColor(p.accent);
            }
        } else if ("btn_secondary".equals(role)) {
            v.setBackground(makeSecondaryPillBg(ctx, p, 999f));
            if (v instanceof TextView) {
                ((TextView) v).setTextColor(p.textPrimary);
            }
        } else if ("pill_gray".equals(role)) {
            v.setBackground(makeRoundedBg(ctx, p.pillBg, p.cardBorder, 999f, 1));
            if (v instanceof TextView && !childInsideHero) {
                ((TextView) v).setTextColor(p.textPrimary);
            }
        } else if ("compound".equals(role) && v instanceof android.widget.CompoundButton) {
            android.widget.CompoundButton cb = (android.widget.CompoundButton) v;
            cb.setTextColor(p.textPrimary);
            cb.setButtonTintList(ColorStateList.valueOf(p.accent));
        } else if ("input".equals(role)) {
            v.setBackground(makeRoundedBg(ctx, p.pillBg, p.cardBorder, 12f, 1));
            if (v instanceof EditText) {
                EditText et = (EditText) v;
                et.setTextColor(p.textPrimary);
                et.setHintTextColor(p.textSecondary);
            }
        } else if ("text".equals(role) && v instanceof TextView && !childInsideHero) {
            TextView tv = (TextView) v;
            Integer origObj = (Integer) v.getTag(TAG_ORIG_COLOR);
            int orig = origObj != null ? origObj : tv.getCurrentTextColor();
            if (isNeutralDark(orig)) {
                tv.setTextColor(p.textPrimary);
            } else if (isNeutralMuted(orig)) {
                tv.setTextColor(p.textSecondary);
            } else if (orig == 0xFF2563EB) {
                tv.setTextColor(p.accent);
            }
            if (tv instanceof CheckBox || tv instanceof RadioButton) {
                if (Build.VERSION.SDK_INT >= 21) {
                    int[][] states = new int[][]{{android.R.attr.state_checked}, {}};
                    int[] colors = new int[]{p.accent, p.textSecondary};
                    ((android.widget.CompoundButton) tv).setButtonTintList(new ColorStateList(states, colors));
                }
            }
            if (tv instanceof Switch && Build.VERSION.SDK_INT >= 23) {
                Switch sw = (Switch) tv;
                int[][] states = new int[][]{{android.R.attr.state_checked}, {}};
                sw.setThumbTintList(new ColorStateList(states, new int[]{p.accent, p.isDark ? 0xFFE4E4E7 : 0xFFFFFFFF}));
                sw.setTrackTintList(new ColorStateList(states, new int[]{
                        Color.argb(120, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent)),
                        p.isDark ? 0xFF3F3F46 : 0xFFD4D4D8
                }));
            }
        }

        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                walkAndStyle(ctx, vg.getChildAt(i), p, dp, radius, elev, compact, childInsideHero);
            }
        }
    }

    public static void applySoftShadowTint(View v, boolean isDark) {
        if (v == null || Build.VERSION.SDK_INT < 28) return;
        v.setOutlineAmbientShadowColor(isDark ? 0x44000000 : 0x160F172A);
        v.setOutlineSpotShadowColor(isDark ? 0x55000000 : 0x220F172A);
    }

    private static void styleGlassChildText(TextView tv, Palette p) {
        Integer origObj = (Integer) tv.getTag(TAG_ORIG_COLOR);
        if (origObj == null) {
            origObj = tv.getCurrentTextColor();
            tv.setTag(TAG_ORIG_COLOR, origObj);
        }
        if (isNeutralDark(origObj)) {
            tv.setTextColor(p.textPrimary);
        } else if (isNeutralMuted(origObj)) {
            tv.setTextColor(p.textSecondary);
        }
    }

    private static void applyCardPadding(View v, boolean compact, float dp) {
        Object padObj = v.getTag(TAG_ORIG_PAD);
        if (!(padObj instanceof int[])) return;
        int[] orig = (int[]) padObj;
        if (compact) {
            int scalePad = (int) (12 * dp);
            v.setPadding(
                    Math.min(orig[0], scalePad),
                    Math.min(orig[1], scalePad),
                    Math.min(orig[2], scalePad),
                    Math.min(orig[3], scalePad));
        } else {
            v.setPadding(orig[0], orig[1], orig[2], orig[3]);
        }
    }

    private static String detectRole(Context ctx, View v) {
        if (v instanceof EditText) return "input";
        if (v instanceof android.widget.CompoundButton) return "compound";
        Drawable bg = v.getBackground();
        if (v instanceof Button) {
            Button b = (Button) v;
            if (bg instanceof android.graphics.drawable.ColorDrawable
                    && ((android.graphics.drawable.ColorDrawable) bg).getColor() == Color.TRANSPARENT) {
                return "none";
            }
            int tc = b.getCurrentTextColor();
            if (tc == Color.WHITE && bg != null) {
                // Distinguish primary vs danger by checking id name if available
                String idName = getIdName(ctx, v.getId());
                if (idName.contains("Toggle") || idName.contains("Danger")) return "none";
                return "btn_primary";
            }
            if (tc == 0xFF2563EB || tc == 0xFF1D4ED8) return "btn_subtle";
            if (isNeutralDark(tc) && bg != null) {
                String idName = getIdName(ctx, v.getId());
                if (idName.contains("Toggle")) return "none";
                return "btn_secondary";
            }
            return "none";
        }
        if (v instanceof LinearLayout && bg != null) {
            if (bg instanceof GradientDrawable) {
                int c = extractSolidColor((GradientDrawable) bg);
                if (c == 0xFF111113 || c == 0xFF0F172A || c == 0xFF18181B) return "hero";
                if (c == 0xFFFFFFFF || c == 0xFFFAFAFA) return "card";
            } else if (bg instanceof android.graphics.drawable.ColorDrawable) {
                int c = ((android.graphics.drawable.ColorDrawable) bg).getColor();
                if (c == 0xFFFFFFFF) return "surface_bar";
            }
        }
        if (!(v instanceof ViewGroup) && !(v instanceof TextView) && bg instanceof android.graphics.drawable.ColorDrawable) {
            int c = ((android.graphics.drawable.ColorDrawable) bg).getColor();
            if (c == 0xFFE4E4E7 || c == 0xFFF1F5F9 || c == 0xFFE2E8F0) return "divider";
        }
        if (v instanceof TextView) {
            if (bg instanceof GradientDrawable) {
                int c = extractSolidColor((GradientDrawable) bg);
                if (c == 0xFFF4F4F5 || c == 0xFFF1F5F9 || c == 0xFFE4E4E7) return "pill_gray";
            }
            return "text";
        }
        return "none";
    }

    private static int extractSolidColor(GradientDrawable gd) {
        if (Build.VERSION.SDK_INT >= 24) {
            ColorStateList csl = gd.getColor();
            if (csl != null) return csl.getDefaultColor();
        }
        return 0;
    }

    private static String getIdName(Context ctx, int id) {
        if (id == View.NO_ID) return "";
        try { return ctx.getResources().getResourceEntryName(id); }
        catch (Throwable ignored) { return ""; }
    }

    private static boolean isNeutralDark(int c) {
        return c == 0xFF111113 || c == 0xFF18181B || c == 0xFF27272A || c == 0xFF0F172A || c == 0xFF1E293B || c == Color.BLACK;
    }

    private static boolean isNeutralMuted(int c) {
        return c == 0xFF52525B || c == 0xFF71717A || c == 0xFF64748B || c == 0xFF475569 || c == 0xFF94A3B8;
    }

    public static android.graphics.drawable.GradientDrawable makeSoftPillBg(Context ctx, int fillColor, int strokeColor, float radiusDp) {
        float d = ctx.getResources().getDisplayMetrics().density;
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(radiusDp * d);
        if (strokeColor != 0) gd.setStroke(Math.max(1, Math.round(d)), strokeColor);
        return gd;
    }


    /**
     * 统一的服务启停触觉与视觉弹性反馈：
     * - 启动：清脆确认震动 + 95ms 二段轻点 + 弹性缩放微弹 + 液态玻璃微光闪烁
     * - 停止：干脆收束震动 + 轻柔阻尼回弹
     */
    public static void playServiceToggleFeedback(boolean starting, View... views) {
        if (views == null || views.length == 0) return;
        View anchor = null;
        for (View v : views) {
            if (v == null) continue;
            if (anchor == null) anchor = v;
            try {
                if (v.getBackground() instanceof LiquidGlassButtonDrawable) {
                    ((LiquidGlassButtonDrawable) v.getBackground()).triggerFlash();
                }
                v.animate().cancel();
                if (starting) {
                    v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(80)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator(2.0f))
                            .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(240)
                                    .setInterpolator(new android.view.animation.OvershootInterpolator(2.2f))
                                    .start())
                            .start();
                } else {
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(75)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f))
                            .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(180)
                                    .setInterpolator(new android.view.animation.DecelerateInterpolator(2.0f))
                                    .start())
                            .start();
                }
            } catch (Throwable ignored) {}
        }
        if (anchor != null) {
            final View hView = anchor;
            try {
                int first = (Build.VERSION.SDK_INT >= 30)
                        ? (starting ? android.view.HapticFeedbackConstants.CONFIRM : android.view.HapticFeedbackConstants.REJECT)
                        : (starting ? android.view.HapticFeedbackConstants.VIRTUAL_KEY : android.view.HapticFeedbackConstants.CLOCK_TICK);
                hView.performHapticFeedback(first, android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);

            } catch (Throwable ignored) {}
        }
    }

}
