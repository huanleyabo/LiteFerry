package com.liteferry.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.RadialGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RecordingCanvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

/**
 * 轻渡 v4.0.0 光学液态玻璃引擎（融合 Kyant0/AndroidLiquidGlass、QWEA0/Liquid-Glass-Android
 * 与 TiHxdvt/liquid-glass-webgl 的共同光学核心）：
 *
 * - API 33+（单 Pass 统一透镜 AGSL 着色器 + 原生 GPU RenderNode）：
 *   1. 轻量 GPU 预模糊（2.0dp，告别磨砂亚克力雾感，保留清晰光学轮廓）
 *   2. 引力透镜式逆幂剖面 (1 + 4t)^-2 + 边缘对折压缩倒像环（refractPx = 54dp）
 *   3. 沿法线 3-tap 柔化 RGB 物理色散，边缘呈现丝滑光谱边纹
 *   4. 按压液态凸起（手指下方高斯水滴局部放大 + 折射率瞬间增强 60%）
 *   5. 非线性 Vibrancy 鲜活度曲线（低饱和多提、高光保护）+ 逐像素自适应玻璃对比度
 *   6. iOS 26 实测 30°/210° 双瓣镜面亮线（pow 4.5，侧向自然消隐，零塑料白框）
 * - API 31–32：GPU RenderNode + RenderEffect 模糊与鲜活度 + 对角线高光
 * - API 26–30：晶透玻璃表面 + 对角线高光
 */
public class LiquidGlassView extends FrameLayout {

    private static final String IOS26_LENS_AGSL =
            "uniform shader content;\n" +
            "uniform float  margin;\n" +
            "uniform float2 viewSize;\n" +
            "uniform float  cornerRadius;\n" +
            "uniform float  bevel;\n" +
            "uniform float  refractPx;\n" +
            "uniform float  rimSoft;\n" +
            "uniform float  dispersion;\n" +
            "uniform float2 lightDir;\n" +
            "uniform float  satFactor;\n" +
            "uniform float  tintBase;\n" +
            "uniform float  centerMag;\n" +
            "uniform float  reflStrength;\n" +
            "uniform float4 customTint;\n" +
            "uniform float  press;\n" +
            "uniform float2 touchPos;\n" +
            "uniform float  touchAmp;\n" +
            "uniform float2 sampleLo;\n" +
            "uniform float2 sampleHi;\n" +
            "\n" +
            "float sdRoundedBox(float2 p, float2 b, float r) {\n" +
            "    float2 q = abs(p) - b + r;\n" +
            "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
            "}\n" +
            "\n" +
            "half4 main(float2 coord) {\n" +
            "    float2 p = coord - float2(margin, margin);\n" +
            "    if (p.x < 0.0 || p.y < 0.0 || p.x > viewSize.x || p.y > viewSize.y) {\n" +
            "        return half4(0.0);\n" +
            "    }\n" +
            "    float2 halfSize = viewSize * 0.5;\n" +
            "    float2 c = p - halfSize;\n" +
            "    float d = sdRoundedBox(c, halfSize, cornerRadius);\n" +
            "    float cov = clamp(0.5 - d / 1.5, 0.0, 1.0);\n" +
            "    if (cov <= 0.004) {\n" +
            "        return half4(0.0);\n" +
            "    }\n" +
            "\n" +
            "    // 1. SDF 数值梯度外法线\n" +
            "    float2 n = float2(\n" +
            "        sdRoundedBox(c + float2(1.0, 0.0), halfSize, cornerRadius) - sdRoundedBox(c - float2(1.0, 0.0), halfSize, cornerRadius),\n" +
            "        sdRoundedBox(c + float2(0.0, 1.0), halfSize, cornerRadius) - sdRoundedBox(c - float2(0.0, 1.0), halfSize, cornerRadius)\n" +
            "    );\n" +
            "    float nLen = length(n);\n" +
            "    n = (nLen > 0.0001) ? (n / nLen) : float2(0.0, -1.0);\n" +
            "\n" +
            "    // 2. 引力透镜式逆幂剖面 (1 + 4t)^-2：边缘形成 iOS 26 标志性压缩倒像环\n" +
            "    float t = clamp(-d / max(bevel, 1.0), 0.0, 1.0);\n" +
            "    float gB = 0.04; // pow(5.0, -2.0)\n" +
            "    float slope = (pow(1.0 + 4.0 * t, -2.0) - gB) / (1.0 - gB);\n" +
            "\n" +
            "    // 2. 真晶透向内强折射 (-n * slope * refr) + 内凹中心曲率，永不采到屏幕外黑边或空白底\n" +
            "    float refr = refractPx * (1.0 + 0.55 * press);\n" +
            "    float2 magOff = c * (centerMag * (1.0 + 0.45 * press));\n" +
            "    float2 offset = -n * (slope * refr) + magOff * (1.0 - slope * 0.65);\n" +
            "\n" +
            "    // 3. 按压液态水波局部折射加深\n" +
            "    if (touchAmp > 0.001) {\n" +
            "        float2 tp = p - touchPos;\n" +
            "        float tr = length(tp);\n" +
            "        float sigma = max(min(halfSize.x, halfSize.y) * 1.4, 24.0);\n" +
            "        float bump = touchAmp * exp(-(tr * tr) / (sigma * sigma * 0.45));\n" +
            "        if (tr > 1.0) {\n" +
            "            offset -= (tp / tr) * (bump * refr * 0.38);\n" +
            "        }\n" +
            "    }\n" +
            "\n" +
            "    // 4. 仅边缘 5-tap 丝滑柔焦 + 物理 RGB 光谱色散（中心 100% 晶透，绝非磨砂亚克力）\n" +
            "    float2 tang = float2(-n.y, n.x);\n" +
            "    float2 cR = clamp(coord + offset * (1.0 - dispersion * slope), sampleLo, sampleHi);\n" +
            "    float2 cG = clamp(coord + offset, sampleLo, sampleHi);\n" +
            "    float2 cB = clamp(coord + offset * (1.0 + dispersion * slope), sampleLo, sampleHi);\n" +
            "    float3 col;\n" +
            "    float rb = rimSoft * pow(slope, 1.25);\n" +
            "    if (rb > 0.25) {\n" +
            "        float2 dn = n * rb;\n" +
            "        float2 dt = tang * (rb * 0.85);\n" +
            "        float rCh = content.eval(cR).r * 0.36\n" +
            "            + content.eval(clamp(cR + dn, sampleLo, sampleHi)).r * 0.16\n" +
            "            + content.eval(clamp(cR - dn, sampleLo, sampleHi)).r * 0.16\n" +
            "            + content.eval(clamp(cR + dt, sampleLo, sampleHi)).r * 0.16\n" +
            "            + content.eval(clamp(cR - dt, sampleLo, sampleHi)).r * 0.16;\n" +
            "        float gCh = content.eval(cG).g * 0.36\n" +
            "            + content.eval(clamp(cG + dn, sampleLo, sampleHi)).g * 0.16\n" +
            "            + content.eval(clamp(cG - dn, sampleLo, sampleHi)).g * 0.16\n" +
            "            + content.eval(clamp(cG + dt, sampleLo, sampleHi)).g * 0.16\n" +
            "            + content.eval(clamp(cG - dt, sampleLo, sampleHi)).g * 0.16;\n" +
            "        float bCh = content.eval(cB).b * 0.36\n" +
            "            + content.eval(clamp(cB + dn, sampleLo, sampleHi)).b * 0.16\n" +
            "            + content.eval(clamp(cB - dn, sampleLo, sampleHi)).b * 0.16\n" +
            "            + content.eval(clamp(cB + dt, sampleLo, sampleHi)).b * 0.16\n" +
            "            + content.eval(clamp(cB - dt, sampleLo, sampleHi)).b * 0.16;\n" +
            "        col = float3(rCh, gCh, bCh);\n" +
            "    } else {\n" +
            "        col = float3(content.eval(cR).r, content.eval(cG).g, content.eval(cB).b);\n" +
            "    }\n" +
            "\n" +
            "    // 5. 非线性 Vibrancy 鲜活度\n" +
            "    float lum = dot(col, float3(0.2126, 0.7152, 0.0722));\n" +
            "    float satNow = max(col.r, max(col.g, col.b)) - min(col.r, min(col.g, col.b));\n" +
            "    float room = 1.0 - smoothstep(0.2, 0.85, satNow);\n" +
            "    float hl = 1.0 - smoothstep(0.75, 0.98, lum);\n" +
            "    float vibAmt = 1.0 + (satFactor - 1.0) * mix(0.3, 1.0, room * hl);\n" +
            "    col = clamp(mix(float3(lum), col, vibAmt), float3(0.0), float3(1.0));\n" +
            "\n" +
            "    // 6. 极低自适应对比度（无发白亚克力底雾，保持真正液体玻璃通透感）\n" +
            "    float lumT = dot(col, float3(0.2126, 0.7152, 0.0722));\n" +
            "    float e = smoothstep(0.32, 0.78, lumT);\n" +
            "    col = mix(col, float3(1.0 - e), tintBase);\n" +
            "\n" +
            "    // 有色玻璃介质吸收（仅当显式指定 customTint 时生效）\n" +
            "    if (customTint.a > 0.004) {\n" +
            "        float3 absorbed = col * mix(float3(1.0), customTint.rgb, 0.82);\n" +
            "        float3 scattered = customTint.rgb * (0.35 * (1.0 - lumT));\n" +
            "        col = mix(col, clamp(absorbed + scattered, float3(0.0), float3(1.0)), customTint.a);\n" +
            "    }\n" +
            "\n" +
            "    // 7. 内凹曲面光影：左上内壁柔和凹陷阴影 + 右下内壁晶亮液态反光（零硬边框）\n" +
            "    float2 tVec = touchPos - halfSize;\n" +
            "    float2 effLight = lightDir;\n" +
            "    if (press > 0.01 && dot(tVec, tVec) > 4.0) {\n" +
            "        effLight = normalize(mix(lightDir, -normalize(tVec), 0.40 * press));\n" +
            "    }\n" +
            "    float facing = dot(n, -effLight);\n" +
            "    float lobeTL = pow(max(facing, 0.0), 2.2);\n" +
            "    float lobeBR = pow(max(-facing, 0.0), 2.0);\n" +
            "    float meniscus = pow(slope, 1.35) * cov;\n" +
            "    float concaveShadow = meniscus * (0.085 * lobeTL) * (1.0 + 0.18 * press);\n" +
            "    float concaveHighlight = meniscus * reflStrength * (lobeBR + 0.26 * lobeTL * pow(slope, 1.4)) * (1.0 + 0.16 * press);\n" +
            "    col = clamp(col + float3(concaveHighlight) - float3(concaveShadow), float3(0.0), float3(1.0));\n" +
            "\n" +
            "    return half4(half3(col * cov), half(cov));\n" +
            "}\n";

    private BackdropContainer backdropContainer;
    private RenderNode glassNode;
    private RuntimeShader lensShader;
    private RenderEffect cachedEffect;

    // 量化缓存键，静止时零 RenderEffect 重建开销
    private int cachedW = -1, cachedH = -1, cachedMargin = -1;
    private float cachedCornerPx = -1f;
    private int cachedCustomTint = 0;
    private int cachedPressQ = -1, cachedTouchXQ = -1, cachedTouchYQ = -1;
    private int cachedLoXQ = -1, cachedLoYQ = -1, cachedHiXQ = -1, cachedHiYQ = -1;

    /** 分场景光学预设（严格按导航栏/水滴悬浮/胶囊按钮/悬浮面板参数表区分） */
    public enum Preset {
        NAV_BAR,   // 导航栏/TabBar：blur ~14px, 中等折射, 压低色散防彩边杂乱, 基底 0.11
        DROPLET,   // 悬浮启停珠/气泡（clear通透款）：blur ~6px, 高折射水滴透镜, 基底 0.055
        BUTTON,    // 胶囊按钮（regular）：blur ~10px, 低中折射, 少量色散, 基底 0.09
        PANEL      // 悬浮卡片/弹窗：blur ~21px, 保守折射, 几乎无色散, 可读性优先, 基底 0.15
    }

    private Preset preset = Preset.NAV_BAR;
    private Preset cachedPreset = null;
    private int glassStyle = ThemeManager.GLASS_STYLE_LIQUID;
    private int cachedGlassStyle = -1;
    private float tabSlideStretch = 0f;

    private boolean glassEnabled = true;
    private boolean darkTheme = false;
    private float cornerRadiusDp = 999f;
    private int solidBgColor = 0xFFFFFFFF;
    private int canvasBgColor = 0xFFF5F5F4;
    private int solidBorderColor = 0xFFE4E4E7;
    private int customTintColor = 0;

    private final Paint surfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropletFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dropletRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boundsRect = new RectF();
    private final RectF rimRect = new RectF();
    private final RectF dropletRect = new RectF();
    private final Path clipPath = new Path();
    private final int[] locGlass = new int[2];
    private final int[] locBackdrop = new int[2];

    // 按压液态凸起（手指移开或松手立即恢复，绝不卡住）
    private float pointerX = -1f, pointerY = -1f;
    private float pressProgress = 0f;
    private ValueAnimator pressAnim;
    private final Runnable autoReleaseRunnable = () -> {
        if (pressProgress > 0.005f) animatePress(0f);
        if (this.tabCount > 1 && !this.tabDragging && this.tabDragProgress > 0.005f) animateDropletInflate(0f);
    };

    // 静态中心外扩柔光（由控件正中心向四周平滑漫射衰减，零动画波纹、零外框线）
    private int glowColor = 0;
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RadialGradient cachedDropletGlow;
    private int cachedGlowW = -1, cachedGlowH = -1, cachedGlowCol = 0, cachedGlowPressQ = -1;
    private boolean cachedGlowDark = false;

    // 底部导航栏可拖拽液态水滴指示器
    private int tabCount = 0;
    private float tabPos = 0f;
    private float tabDragProgress = 0f;
    private int tabAccentColor = 0xFF2563EB;
    private boolean tabDragging = false;
    private float tabDownX = 0f;
    private ValueAnimator tabSlideAnim;
    private ValueAnimator tabInflateAnim;
    private OnTabDragSelectListener tabSelectListener;

    public interface OnTabDragSelectListener {
        void onTabSelected(int index);
    }

    public LiquidGlassView(Context context) {
        super(context);
        init();
    }

    public LiquidGlassView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public LiquidGlassView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);

        fallbackBorderPaint.setStyle(Paint.Style.STROKE);
        dropletRimPaint.setStyle(Paint.Style.STROKE);

        if (Build.VERSION.SDK_INT >= 33) {
            try {
                lensShader = new RuntimeShader(IOS26_LENS_AGSL);
            } catch (Throwable ignored) {
                lensShader = null;
            }
        }

        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                float r = getEffectiveRadiusPx(view.getWidth(), view.getHeight());
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        applyElevationShadow();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) getParent();
            parent.setClipChildren(false);
            parent.setClipToPadding(false);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(autoReleaseRunnable);
        resetPressImmediate();
        super.onDetachedFromWindow();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) {
            removeCallbacks(autoReleaseRunnable);
            resetPressImmediate();
        }
    }

    private void resetPressImmediate() {
        if (pressAnim != null) pressAnim.cancel();
        pressProgress = 0f;
        setScaleX(1f);
        setScaleY(1f);
        if (tabInflateAnim != null) tabInflateAnim.cancel();
        tabDragProgress = 0f;
        tabDragging = false;
        invalidate();
    }

    /** 为悬浮水滴钮设置静态中心外扩柔光（由控件正中心向四周平滑衰减，零波纹动画） */
    public void setGlowColor(int color, boolean ignoredPulse) {
        if (this.glowColor == color) return;
        this.glowColor = color;
        invalidate();
    }

    public void setBackdropContainer(BackdropContainer container) {
        this.backdropContainer = container;
        invalidate();
    }

    public void setGlassEnabled(boolean enabled) {
        if (this.glassEnabled != enabled) {
            this.glassEnabled = enabled;
            cachedEffect = null;
            applyElevationShadow();
            invalidate();
        }
    }

    public void setCornerRadiusDp(float radiusDp) {
        this.cornerRadiusDp = radiusDp;
        cachedEffect = null;
        invalidateOutline();
        invalidate();
    }

    public void setPreset(Preset preset) {
        if (preset != null && this.preset != preset) {
            this.preset = preset;
            cachedEffect = null;
            invalidate();
        }
    }

    public void setGlassStyle(int style) {
        int s = (style == ThemeManager.GLASS_STYLE_FROSTED)
                ? ThemeManager.GLASS_STYLE_FROSTED
                : ThemeManager.GLASS_STYLE_LIQUID;
        if (this.glassStyle != s) {
            this.glassStyle = s;
            cachedEffect = null;
            invalidate();
        }
    }

    public void setThemeColors(boolean isDark, int solidBg, int solidBorder, int accentColor) {
        this.darkTheme = isDark;
        this.solidBgColor = solidBg;
        this.solidBorderColor = solidBorder;
        this.tabAccentColor = accentColor;
        applyElevationShadow();
        invalidate();
    }

    public void setCanvasBgColor(int bgColor) {
        this.canvasBgColor = bgColor;
    }

    public void setCustomTint(int tintArgb) {
        if (this.customTintColor != tintArgb) {
            this.customTintColor = tintArgb;
            cachedEffect = null;
            invalidate();
        }
    }

    private void applyElevationShadow() {
        float dp = getResources().getDisplayMetrics().density;
        // 液态玻璃启用时归零 Android 硬件阴影，彻底消除外圈暗灰边框感
        setElevation(glassEnabled ? 0f : 3f * dp);
        if (Build.VERSION.SDK_INT >= 28) {
            setOutlineAmbientShadowColor(darkTheme ? 0x48000000 : 0x160F172A);
            setOutlineSpotShadowColor(darkTheme ? 0x5C000000 : 0x220F172A);
        }
    }

    public void setTabIndicator(int count, int index, boolean animate) {
        this.tabCount = Math.max(0, count);
        setActiveTab(index, animate);
    }

    public void setOnTabDragSelectListener(OnTabDragSelectListener listener) {
        this.tabSelectListener = listener;
    }

    public void enableTabDroplet(int count, int initialIndex, OnTabDragSelectListener listener) {
        this.tabCount = Math.max(0, count);
        this.tabPos = initialIndex;
        this.tabSelectListener = listener;
        invalidate();
    }

    public void setActiveTab(int index, boolean animate) {
        if (tabCount <= 0) return;
        float clamped = Math.max(0, Math.min(tabCount - 1, index));
        if (!animate) {
            if (tabSlideAnim != null) tabSlideAnim.cancel();
            tabPos = clamped;
            invalidate();
            return;
        }
        if (tabSlideAnim != null) tabSlideAnim.cancel();
        tabSlideAnim = ValueAnimator.ofFloat(tabPos, clamped);
        tabSlideAnim.setDuration(280);
        tabSlideAnim.setInterpolator(new OvershootInterpolator(1.22f));
        tabSlideAnim.addUpdateListener(a -> {
            tabPos = (Float) a.getAnimatedValue();
            float f = a.getAnimatedFraction();
            tabSlideStretch = (float) Math.sin(Math.min(1f, f) * Math.PI);
            invalidate();
        });
        tabSlideAnim.start();
    }

    private void animateDropletInflate(float target) {
        if (tabInflateAnim != null) tabInflateAnim.cancel();
        tabInflateAnim = ValueAnimator.ofFloat(tabDragProgress, target);
        tabInflateAnim.setDuration(target > tabDragProgress ? 140 : 260);
        tabInflateAnim.setInterpolator(target > tabDragProgress
                ? new DecelerateInterpolator(2.0f)
                : new OvershootInterpolator(1.35f));
        tabInflateAnim.addUpdateListener(a -> {
            tabDragProgress = (Float) a.getAnimatedValue();
            invalidate();
        });
        tabInflateAnim.start();
    }

    private void animatePress(float target) {
        if (pressAnim != null) pressAnim.cancel();
        pressAnim = ValueAnimator.ofFloat(pressProgress, target);
        pressAnim.setDuration(target > pressProgress ? 140 : 300);
        pressAnim.setInterpolator(target > pressProgress
                ? new DecelerateInterpolator(2.0f)
                : new OvershootInterpolator(1.60f));
        pressAnim.addUpdateListener(a -> {
            pressProgress = (Float) a.getAnimatedValue();
            float squishAmp = (preset == Preset.DROPLET || preset == Preset.BUTTON) ? 0.042f : 0.012f;
            float s = 1f - squishAmp * Math.max(-0.25f, pressProgress);
            setScaleX(s);
            setScaleY(s);
            invalidate();
        });
        pressAnim.start();
    }

    private boolean isTouchInside(float x, float y) {
        return x >= 0f && y >= 0f && x <= getWidth() && y <= getHeight();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            removeCallbacks(autoReleaseRunnable);
        }
        boolean handled = super.dispatchTouchEvent(ev);
        if (action == MotionEvent.ACTION_DOWN && !handled && pressProgress > 0.005f) {
            // 未被任何子视图消费时兜底自动恢复，彻底杜绝顶栏/空白处按下卡死
            postDelayed(autoReleaseRunnable, 130);
        } else if (action == MotionEvent.ACTION_MOVE && !(tabCount > 1 && tabDragging)) {
            if (!isTouchInside(ev.getX(), ev.getY())) {
                // 手指移出控件范围立刻恢复
                removeCallbacks(autoReleaseRunnable);
                if (pressProgress > 0.005f) animatePress(0f);
                if (tabCount > 1 && tabDragProgress > 0.005f) animateDropletInflate(0f);
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            removeCallbacks(autoReleaseRunnable);
            if (pressProgress > 0.005f) animatePress(0f);
            if (tabCount > 1 && !tabDragging && tabDragProgress > 0.005f) animateDropletInflate(0f);
        }
        return handled;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pointerX = ev.getX();
            pointerY = ev.getY();
            if (glassEnabled) animatePress(1f);
            if (tabCount > 1) {
                tabDownX = ev.getX();
                tabDragging = false;
                animateDropletInflate(0.65f);
            }
        } else if (action == MotionEvent.ACTION_MOVE && tabCount > 1) {
            pointerX = ev.getX();
            pointerY = ev.getY();
            float dp = getResources().getDisplayMetrics().density;
            if (!tabDragging && Math.abs(ev.getX() - tabDownX) > 14f * dp) {
                tabDragging = true;
                animateDropletInflate(1.0f);
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (glassEnabled) animatePress(0f);
            if (tabCount > 1 && !tabDragging) {
                animateDropletInflate(0f);
            }
        }
        return super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (tabCount > 1 && tabDragging) {
            float dp = getResources().getDisplayMetrics().density;
            float inset = 5f * dp;
            float usableW = Math.max(1f, getWidth() - inset * 2f);
            float segW = usableW / tabCount;
            pointerX = ev.getX();
            pointerY = ev.getY();
            float rawPos = (ev.getX() - inset - segW * 0.5f) / Math.max(1f, segW);
            float clamped = Math.max(0f, Math.min(tabCount - 1f, rawPos));

            if (action == MotionEvent.ACTION_MOVE) {
                tabPos = clamped;
                invalidate();
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                tabDragging = false;
                animatePress(0f);
                animateDropletInflate(0f);
                int nearest = Math.round(clamped);
                setActiveTab(nearest, true);
                if (tabSelectListener != null) tabSelectListener.onTabSelected(nearest);
                return true;
            }
        }
        if (action == MotionEvent.ACTION_DOWN) {
            pointerX = ev.getX();
            pointerY = ev.getY();
            if (glassEnabled) {
                animatePress(1f);
                // 捕获顶栏/空白区触摸序列，确保后续 MOVE 移出与 UP 抬手 100% 触发即时恢复
                super.onTouchEvent(ev);
                return true;
            }
        } else if (action == MotionEvent.ACTION_MOVE && glassEnabled) {
            if (!isTouchInside(ev.getX(), ev.getY())) {
                if (pressProgress > 0.005f) animatePress(0f);
            } else if (pressProgress > 0.05f) {
                pointerX = ev.getX();
                pointerY = ev.getY();
                invalidate();
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (glassEnabled) animatePress(0f);
        }
        return super.onTouchEvent(ev);
    }

    private float getEffectiveRadiusPx(int w, int h) {
        float dp = getResources().getDisplayMetrics().density;
        float r = cornerRadiusDp * dp;
        float maxR = Math.min(w, h) * 0.5f;
        return Math.min(r, maxR);
    }

    private void ensureLensRenderEffect(int w, int h, float r, float dp, int margin,
                                        float sLoX, float sLoY, float sHiX, float sHiY) {
        if (Build.VERSION.SDK_INT < 31) return;
        int pressQ = Math.round(pressProgress * 50f);
        int txQ = Math.round(pointerX / 4f);
        int tyQ = Math.round(pointerY / 4f);
        int loXQ = Math.round(sLoX);
        int loYQ = Math.round(sLoY);
        int hiXQ = Math.round(sHiX);
        int hiYQ = Math.round(sHiY);

        if (cachedEffect != null && cachedW == w && cachedH == h && cachedMargin == margin
                && cachedPreset == preset && cachedGlassStyle == glassStyle
                && Math.abs(cachedCornerPx - r) < 0.5f && cachedCustomTint == customTintColor
                && cachedPressQ == pressQ && cachedTouchXQ == txQ && cachedTouchYQ == tyQ
                && cachedLoXQ == loXQ && cachedLoYQ == loYQ && cachedHiXQ == hiXQ && cachedHiYQ == hiYQ) {
            return;
        }
        cachedW = w;
        cachedH = h;
        cachedMargin = margin;
        cachedPreset = preset;
        cachedGlassStyle = glassStyle;
        cachedCornerPx = r;
        cachedCustomTint = customTintColor;
        cachedPressQ = pressQ;
        cachedTouchXQ = txQ;
        cachedTouchYQ = tyQ;
        cachedLoXQ = loXQ;
        cachedLoYQ = loYQ;
        cachedHiXQ = hiXQ;
        cachedHiYQ = hiYQ;

        float blurDp, refractDp, dispVal, satVal, tintVal, bevelDp, centerMagVal, rimSoftDp, reflVal;
        if (glassStyle == ThemeManager.GLASS_STYLE_FROSTED) {
            // 磨砂玻璃模式（收紧模糊范围，保持背景轮廓清晰）
            switch (preset) {
                case DROPLET:
                    blurDp = 2.0f; refractDp = 20f; bevelDp = 11f; dispVal = 0.03f; satVal = 1.28f;
                    tintVal = 0.09f; centerMagVal = 0.0f; rimSoftDp = 0.9f; reflVal = 0.24f;
                    break;
                case BUTTON:
                    blurDp = 2.5f; refractDp = 16f; bevelDp = 10f; dispVal = 0.02f; satVal = 1.26f;
                    tintVal = 0.11f; centerMagVal = 0.0f; rimSoftDp = 0.9f; reflVal = 0.22f;
                    break;
                case PANEL:
                    blurDp = 3.8f; refractDp = 12f; bevelDp = 10f; dispVal = 0.012f; satVal = 1.22f;
                    tintVal = 0.13f; centerMagVal = 0.0f; rimSoftDp = 0.8f; reflVal = 0.20f;
                    break;
                case NAV_BAR:
                default:
                    blurDp = 2.8f; refractDp = 14f; bevelDp = 10f; dispVal = 0.02f; satVal = 1.24f;
                    tintVal = 0.11f; centerMagVal = 0.0f; rimSoftDp = 0.9f; reflVal = 0.22f;
                    break;
            }
        } else {
            // 晶透内凹液体玻璃模式（收紧模糊与折射边缘带，高透中心 + 利落边缘折射）
            switch (preset) {
                case DROPLET:
                    blurDp = 0.35f; refractDp = 42f; bevelDp = 16f; dispVal = 0.14f; satVal = 1.36f;
                    tintVal = 0.024f; centerMagVal = 0.030f; rimSoftDp = 1.3f; reflVal = 0.56f;
                    break;
                case BUTTON:
                    blurDp = 0.45f; refractDp = 34f; bevelDp = 14f; dispVal = 0.10f; satVal = 1.32f;
                    tintVal = 0.042f; centerMagVal = 0.020f; rimSoftDp = 1.3f; reflVal = 0.48f;
                    break;
                case PANEL:
                    blurDp = 0.70f; refractDp = 22f; bevelDp = 12f; dispVal = 0.05f; satVal = 1.26f;
                    tintVal = 0.065f; centerMagVal = 0.012f; rimSoftDp = 1.1f; reflVal = 0.40f;
                    break;
                case NAV_BAR:
                default:
                    blurDp = 0.38f; refractDp = 34f; bevelDp = 13f; dispVal = 0.11f; satVal = 1.32f;
                    tintVal = 0.036f; centerMagVal = 0.020f; rimSoftDp = 1.2f; reflVal = 0.48f;
                    break;
            }
        }

        float blurPx = blurDp * dp;
        RenderEffect blurEffect = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP);

        if (Build.VERSION.SDK_INT >= 33 && lensShader != null) {
            float hh = h * 0.5f;
            float bevelPx = Math.min(bevelDp * dp, hh * 0.68f);
            float refractPx = Math.min(refractDp * dp, Math.max(w, h) * 0.48f);
            // 光源角度 -45°（屏幕左上角射向右下角）
            float lightRad = (float) Math.toRadians(45.0);

            lensShader.setFloatUniform("margin", (float) margin);
            lensShader.setFloatUniform("viewSize", (float) w, (float) h);
            lensShader.setFloatUniform("cornerRadius", r);
            lensShader.setFloatUniform("bevel", bevelPx);
            lensShader.setFloatUniform("refractPx", refractPx);
            lensShader.setFloatUniform("rimSoft", rimSoftDp * dp);
            lensShader.setFloatUniform("dispersion", dispVal);
            lensShader.setFloatUniform("lightDir", (float) Math.cos(lightRad), (float) Math.sin(lightRad));
            lensShader.setFloatUniform("satFactor", satVal);
            lensShader.setFloatUniform("tintBase", tintVal);
            lensShader.setFloatUniform("centerMag", centerMagVal);
            lensShader.setFloatUniform("reflStrength", reflVal);

            float cta = Color.alpha(customTintColor) / 255f;
            float ctr = Color.red(customTintColor) / 255f;
            float ctg = Color.green(customTintColor) / 255f;
            float ctb = Color.blue(customTintColor) / 255f;
            lensShader.setFloatUniform("customTint", ctr, ctg, ctb, cta);

            lensShader.setFloatUniform("press", pressProgress);
            lensShader.setFloatUniform("touchPos", pointerX >= 0f ? pointerX : w * 0.5f,
                    pointerY >= 0f ? pointerY : h * 0.5f);
            lensShader.setFloatUniform("touchAmp", pressProgress);

            lensShader.setFloatUniform("sampleLo", sLoX, sLoY);
            lensShader.setFloatUniform("sampleHi", sHiX, sHiY);

            RenderEffect lensEffect = RenderEffect.createRuntimeShaderEffect(lensShader, "content");
            cachedEffect = RenderEffect.createChainEffect(lensEffect, blurEffect);
        } else {
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(1.42f);
            RenderEffect sat = RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(cm));
            cachedEffect = RenderEffect.createChainEffect(sat, blurEffect);
        }
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            super.dispatchDraw(canvas);
            return;
        }
        float dp = getResources().getDisplayMetrics().density;
        float r = getEffectiveRadiusPx(w, h);
        boundsRect.set(0, 0, w, h);

        if (!glassEnabled) {
            surfacePaint.setShader(null);
            surfacePaint.setStyle(Paint.Style.FILL);
            surfacePaint.setColor(solidBgColor);
            canvas.drawRoundRect(boundsRect, r, r, surfacePaint);

            if (solidBorderColor != 0) {
                fallbackBorderPaint.setShader(null);
                fallbackBorderPaint.setStrokeWidth(Math.max(1f, dp));
                fallbackBorderPaint.setColor(solidBorderColor);
                rimRect.set(0.5f * dp, 0.5f * dp, w - 0.5f * dp, h - 0.5f * dp);
                canvas.drawRoundRect(rimRect, Math.max(0f, r - 0.5f * dp), Math.max(0f, r - 0.5f * dp), fallbackBorderPaint);
            }
            if (tabCount > 1) drawTabDroplet(canvas, w, h, dp, false);
            super.dispatchDraw(canvas);
            return;
        }

        boolean drewSinglePassLens = false;
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated() && backdropContainer != null) {
            RenderNode backdropNode = backdropContainer.getBackdropNode();
            if (backdropNode != null && backdropNode.hasDisplayList()) {
                int margin = (int) Math.ceil(16f * dp);
                getLocationInWindow(locGlass);
                backdropContainer.getLocationInWindow(locBackdrop);
                float offX = locGlass[0] - locBackdrop[0];
                float offY = locGlass[1] - locBackdrop[1];
                int bw = Math.max(1, backdropContainer.getWidth());
                int bh = Math.max(1, backdropContainer.getHeight());
                int recW = w + margin * 2;
                int recH = h + margin * 2;

                // 严格钳位采样区域在 backdropNode 有效画面内，彻底杜绝采样到屏幕外透明黑边
                float sLoX = Math.max(2f, margin - offX + 2f);
                float sLoY = Math.max(2f, margin - offY + 2f);
                float sHiX = Math.min(recW - 2f, margin - offX + bw - 2f);
                float sHiY = Math.min(recH - 2f, margin - offY + bh - 2f);
                if (sHiX <= sLoX) { sLoX = margin + 1f; sHiX = margin + w - 1f; }
                if (sHiY <= sLoY) { sLoY = margin + 1f; sHiY = margin + h - 1f; }

                ensureLensRenderEffect(w, h, r, dp, margin, sLoX, sLoY, sHiX, sHiY);
                if (glassNode == null) {
                    glassNode = new RenderNode("LiteFerryIos26Lens");
                }
                glassNode.setPosition(-margin, -margin, w + margin, h + margin);
                glassNode.setRenderEffect(cachedEffect);
                RecordingCanvas rc = glassNode.beginRecording(recW, recH);
                try {
                    // 先用主题画布底色铺底，杜绝预模糊阶段边缘混入 (0,0,0,0) 透明黑
                    rc.drawColor(canvasBgColor);
                    rc.translate(margin - offX, margin - offY);
                    rc.drawRenderNode(backdropNode);
                } finally {
                    glassNode.endRecording();
                }

                if (Build.VERSION.SDK_INT >= 33 && lensShader != null) {
                    // API 33+：SDF 抗锯齿覆盖率与双瓣高光已在着色器单 Pass 完成，无需 clipPath
                    canvas.drawRenderNode(glassNode);
                    drewSinglePassLens = true;
                } else {
                    // API 31–32：裁剪后绘制模糊节点 + 30° 对角高光
                    clipPath.reset();
                    clipPath.addRoundRect(boundsRect, r, r, Path.Direction.CW);
                    canvas.save();
                    canvas.clipPath(clipPath);
                    canvas.drawRenderNode(glassNode);
                    surfacePaint.setShader(null);
                    surfacePaint.setStyle(Paint.Style.FILL);
                    surfacePaint.setColor(darkTheme ? 0x26101016 : 0x18FFFFFF);
                    canvas.drawRect(boundsRect, surfacePaint);
                    canvas.restore();
                    drewSinglePassLens = true;
                }
            }
        }

        if (!drewSinglePassLens) {
            // API 26–30 或首次布局尚未录制背景时的晶透回退
            surfacePaint.setShader(null);
            surfacePaint.setStyle(Paint.Style.FILL);
            surfacePaint.setColor(darkTheme ? 0x5518181E : 0x48FFFFFF);
            canvas.drawRoundRect(boundsRect, r, r, surfacePaint);
        }

        // 右下角启停水滴钮：叠加一层纯粹静态、由正中心向外柔和衰减的晶透内光（无任何轮廓线）
        if (preset == Preset.DROPLET && glowColor != 0) {
            drawDropletCenterRadiance(canvas, w, h, dp);
        }

        // 底部导航栏可拖拽液态水滴指示器（含克制柔和主题底光）
        if (tabCount > 1) {
            drawTabDroplet(canvas, w, h, dp, true);
        }

        super.dispatchDraw(canvas);
    }

    private void drawTabDroplet(Canvas canvas, int w, int h, float dp, boolean glassMode) {
        float inset = 5f * dp;
        float usableW = Math.max(1f, w - inset * 2f);
        float segW = usableW / tabCount;
        float baseH = Math.max(1f, h - inset * 2f);

        float inflate = Math.max(tabDragProgress, tabSlideStretch * 0.55f);
        float extraW = inflate * 7f * dp + tabSlideStretch * 9f * dp;
        float extraH = tabDragProgress * 3f * dp - tabSlideStretch * 2.5f * dp;
        float cx = inset + (tabPos + 0.5f) * segW;
        float cy = h * 0.5f;
        float halfW = (segW - 4f * dp) * 0.5f + extraW * 0.5f;
        float halfH = baseH * 0.5f + extraH * 0.5f;
        dropletRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
        float cr = halfH;

        if (!glassMode) {
            dropletFillPaint.setShader(null);
            dropletFillPaint.setColor(Color.argb(darkTheme ? 48 : 26,
                    Color.red(tabAccentColor), Color.green(tabAccentColor), Color.blue(tabAccentColor)));
            canvas.drawRoundRect(dropletRect, cr, cr, dropletFillPaint);
            return;
        }

        // 纯净对称玻璃滑块：无任何光效/发光渐变，仅保留均匀通透胶囊底与 1dp 细边
        dropletFillPaint.setShader(null);
        dropletFillPaint.setColor(darkTheme
                ? Color.argb(Math.round(38 + 14 * inflate), 255, 255, 255)
                : Color.argb(Math.round(112 + 24 * inflate), 255, 255, 255));
        canvas.drawRoundRect(dropletRect, cr, cr, dropletFillPaint);

        float sw = Math.max(1f, 1.0f * dp);
        dropletRimPaint.setShader(null);
        dropletRimPaint.setStrokeWidth(sw);
        dropletRimPaint.setColor(darkTheme
                ? Color.argb(Math.round(58 + 20 * inflate), 255, 255, 255)
                : Color.argb(Math.round(128 + 24 * inflate), 255, 255, 255));
        canvas.drawRoundRect(dropletRect, cr, cr, dropletRimPaint);
    }

    private void drawDropletCenterRadiance(Canvas canvas, int w, int h, float dp) {
        int gr = Color.red(glowColor);
        int gg = Color.green(glowColor);
        int gb = Color.blue(glowColor);
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        // 严格限制在控件自身半径以内，绝对不扩散超出按钮边界
        float rad = Math.max(1f, Math.min(w, h) * 0.48f);
        int pq = Math.round(pressProgress * 32f);
        if (cachedDropletGlow == null || cachedGlowW != w || cachedGlowH != h
                || cachedGlowCol != glowColor || cachedGlowPressQ != pq || cachedGlowDark != darkTheme) {
            cachedGlowW = w;
            cachedGlowH = h;
            cachedGlowCol = glowColor;
            cachedGlowPressQ = pq;
            cachedGlowDark = darkTheme;
            float boost = 1f + (pq / 32f) * 0.32f;
            int c0 = Color.argb(Math.min(255, Math.round((darkTheme ? 124 : 98) * boost)),
                    Math.min(255, gr + 48), Math.min(255, gg + 48), Math.min(255, gb + 48));
            int c1 = Color.argb(Math.min(255, Math.round((darkTheme ? 48 : 34) * boost)), gr, gg, gb);
            cachedDropletGlow = new RadialGradient(cx, cy, rad,
                    new int[]{c0, c1, Color.argb(0, gr, gg, gb)},
                    new float[]{0.0f, 0.52f, 1.0f}, Shader.TileMode.CLAMP);
        }
        glowPaint.setShader(cachedDropletGlow);
        canvas.drawCircle(cx, cy, rad, glowPaint);
        glowPaint.setShader(null);
    }

    public void trimMemory() {
        if (Build.VERSION.SDK_INT >= 29 && glassNode != null) {
            glassNode.discardDisplayList();
        }
        cachedEffect = null;
        cachedDropletGlow = null;
    }

    public void release() {
        removeCallbacks(autoReleaseRunnable);
        if (pressAnim != null) { pressAnim.cancel(); pressAnim = null; }
        if (tabSlideAnim != null) { tabSlideAnim.cancel(); tabSlideAnim = null; }
        if (tabInflateAnim != null) { tabInflateAnim.cancel(); tabInflateAnim = null; }
        if (Build.VERSION.SDK_INT >= 29 && glassNode != null) {
            glassNode.discardDisplayList();
            glassNode = null;
        }
        cachedEffect = null;
        cachedDropletGlow = null;
        lensShader = null;
    }
}
