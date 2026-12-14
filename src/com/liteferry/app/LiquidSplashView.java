package com.liteferry.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * 轻渡 3D 物理光追自然液态水滴启动引擎（LiquidSplashView）：
 * - Android 13+ (API 33+)：单 Pass 3D Raymarching 真实光学渲染
 *   1. 自然三滴表面张力融合（两颗主水滴微弧汇聚 + 一颗微小露珠轻柔吸入，克制单次张力回稳）
 *   2. 真实前/后双界面折射（Snell 定律 IOR 1.333 + 极细腻边缘物理色散 + 平滑全内反射 TIR）
 *   3. 柔和棚拍自然天光与镜面扫光（无底面生硬白色光斑、无大圈黑晕、无人工网格，真实通透）
 */
public class LiquidSplashView extends View {

    private static final String RAYMARCH_3D_LIQUID_AGSL =
            "uniform float2 resolution;\n" +
            "uniform float3 p1Pos;\n" +
            "uniform float3 p2Pos;\n" +
            "uniform float3 p3Pos;\n" +
            "uniform float2 rMains;\n" +
            "uniform float  rSat;\n" +
            "uniform float  smoothK;\n" +
            "uniform float  morphT;\n" +
            "uniform float2 wobble;\n" +
            "uniform float2 rotYP;\n" +
            "uniform float  lightShift;\n" +
            "uniform float  exitScale;\n" +
            "uniform float  masterAlpha;\n" +
            "uniform float  dropAlpha;\n" +
            "uniform float  isDark;\n" +
            "uniform float3 bgRgb;\n" +
            "uniform float3 accentRgb;\n" +
            "uniform float  liftUvY;\n" +
            "\n" +
            "float sdRoundBox(float3 p, float3 b, float r) {\n" +
            "    float3 q = abs(p) - b;\n" +
            "    return length(max(q, float3(0.0))) + min(max(q.x, max(q.y, q.z)), 0.0) - r;\n" +
            "}\n" +
            "\n" +
            "float smin(float a, float b, float k) {\n" +
            "    float h = clamp(0.5 + 0.5 * (b - a) / max(k, 0.0001), 0.0, 1.0);\n" +
            "    return mix(b, a, h) - k * h * (1.0 - h);\n" +
            "}\n" +
            "\n" +
            "float mapSdf(float3 p) {\n" +
            "    float3 pw = p / max(exitScale, 0.1);\n" +
            "    if (abs(rotYP.x) > 0.0004) {\n" +
            "        float cy = cos(rotYP.x), sy = sin(rotYP.x);\n" +
            "        pw = float3(pw.x * cy + pw.z * sy, pw.y, -pw.x * sy + pw.z * cy);\n" +
            "    }\n" +
            "    if (abs(rotYP.y) > 0.0004) {\n" +
            "        float cx = cos(rotYP.y), sx = sin(rotYP.y);\n" +
            "        pw = float3(pw.x, pw.y * cx - pw.z * sx, pw.y * sx + pw.z * cx);\n" +
            "    }\n" +
            "    pw = float3(pw.x / wobble.x, pw.y / wobble.y, pw.z / wobble.y);\n" +
            "    float minW = min(wobble.x, wobble.y) * exitScale;\n" +
            "\n" +
            "    float d1 = length(pw - p1Pos) - rMains.x;\n" +
            "    float d2 = length(pw - p2Pos) - rMains.y;\n" +
            "    float dDrops = smin(d1, d2, smoothK);\n" +
            "    if (rSat > 0.004) {\n" +
            "        float d3 = length(pw - p3Pos) - rSat;\n" +
            "        dDrops = smin(dDrops, d3, smoothK * 0.72);\n" +
            "    }\n" +
            "    dDrops *= minW;\n" +
            "    if (morphT <= 0.001) {\n" +
            "        return dDrops;\n" +
            "    }\n" +
            "    // 温润饱满的光学超椭圆水滴透镜（带自然厚度）\n" +
            "    float dLens = sdRoundBox(pw, float3(0.168, 0.168, 0.072), 0.072) * minW;\n" +
            "    return mix(dDrops, dLens, morphT);\n" +
            "}\n" +
            "\n" +
            "// 柔和棚拍景深底色（带极细腻明暗过渡与微弱主题色调，水滴折射时呈现真实立体景深）\n" +
            "float3 sampleStudioBackdrop(float2 pUv) {\n" +
            "    float r = length(pUv * float2(0.75, 0.85));\n" +
            "    float topLight = smoothstep(-0.85, 0.95, pUv.y);\n" +
            "    float3 col;\n" +
            "    if (isDark > 0.5) {\n" +
            "        col = bgRgb * (1.08 - 0.16 * clamp(r, 0.0, 1.0));\n" +
            "        col += accentRgb * (0.032 * exp(-r * r * 1.8));\n" +
            "        col += float3(0.025, 0.028, 0.036) * topLight;\n" +
            "    } else {\n" +
            "        col = bgRgb * (1.015 - 0.045 * clamp(r, 0.0, 1.0));\n" +
            "        col = mix(col, col * 0.96 + accentRgb * 0.04, 0.25 * exp(-r * r * 2.2));\n" +
            "        col += float3(0.014, 0.014, 0.016) * topLight;\n" +
            "    }\n" +
            "    return clamp(col, float3(0.0), float3(1.0));\n" +
            "}\n" +
            "\n" +
            "// 真实自然棚拍 HDRI 柔光环境（顶部柔光窗 + 地平线暗环 + 扫光高光带）\n" +
            "float3 studioEnv(float3 rd) {\n" +
            "    float tUp = smoothstep(-0.50, 0.80, rd.y);\n" +
            "    float3 ground = (isDark > 0.5) ? float3(0.04, 0.045, 0.055) : float3(0.64, 0.65, 0.68);\n" +
            "    float3 sky    = (isDark > 0.5) ? float3(0.26, 0.29, 0.36) : float3(0.99, 0.995, 1.00);\n" +
            "    float3 col = mix(ground, sky, tUp);\n" +
            "\n" +
            "    // 地平线暗部折射带（让透明水珠轮廓清晰通透、极具实体感）\n" +
            "    float horizon = exp(-pow((rd.y + 0.07) * 4.8, 2.0));\n" +
            "    col *= (1.0 - horizon * ((isDark > 0.5) ? 0.52 : 0.34));\n" +
            "\n" +
            "    // 主自然柔光窗（左上方微扫）\n" +
            "    float3 win1 = normalize(float3(-0.46 + lightShift * 0.22, 0.66, 0.58));\n" +
            "    float w1 = smoothstep(0.84, 0.96, dot(rd, win1));\n" +
            "    col += float3(1.0) * w1 * ((isDark > 0.5) ? 1.55 : 1.12);\n" +
            "\n" +
            "    // 副补光反光带（右下方）\n" +
            "    float3 win2 = normalize(float3(0.56 - lightShift * 0.14, -0.50, 0.62));\n" +
            "    float w2 = smoothstep(0.89, 0.97, dot(rd, win2));\n" +
            "    col += float3(0.96, 0.98, 1.0) * w2 * ((isDark > 0.5) ? 0.72 : 0.50);\n" +
            "    return col;\n" +
            "}\n" +
            "\n" +
            "float3 refractSmoothTir(float3 I, float3 N, float eta) {\n" +
            "    float cosi = -dot(N, I);\n" +
            "    float k = 1.0 - eta * eta * (1.0 - cosi * cosi);\n" +
            "    float3 refr = normalize(eta * I + (eta * cosi - sqrt(max(k, 0.0))) * N);\n" +
            "    float3 refl = reflect(I, N);\n" +
            "    float tirBlend = smoothstep(-0.04, 0.06, k);\n" +
            "    return normalize(mix(refl, refr, tirBlend));\n" +
            "}\n" +
            "\n" +
            "half4 main(float2 coord) {\n" +
            "    float aspect = resolution.x / max(resolution.y, 1.0);\n" +
            "    float2 uv = float2((coord.x / resolution.x - 0.5) * 2.0 * aspect,\n" +
            "                       -(coord.y / resolution.y - 0.44) * 2.0 - liftUvY);\n" +
            "\n" +
            "    float3 bgCol = sampleStudioBackdrop(uv);\n" +
            "\n" +
            "    // 纯净底面：彻底去除液滴背后阴影，只保留包围盒早退提速\n" +
            "    float dBound = mapSdf(float3(uv.x, uv.y, 0.0));\n" +
            "    if (dBound > 0.24) {\n" +
            "        return half4(half3(bgCol * masterAlpha), half(masterAlpha));\n" +
            "    }\n" +
            "\n" +
            "    float3 ro = float3(0.0, 0.03, 3.1);\n" +
            "    float3 rd = normalize(float3(uv.x, uv.y - 0.012, -2.6));\n" +
            "    float t = 1.65;\n" +
            "    float hit = 0.0;\n" +
            "    for (int i = 0; i < 24; i++) {\n" +
            "        float3 pos = ro + rd * t;\n" +
            "        float d = mapSdf(pos);\n" +
            "        if (d < 0.0018) {\n" +
            "            hit = 1.0;\n" +
            "            break;\n" +
            "        }\n" +
            "        t += d;\n" +
            "        if (t > 4.6) break;\n" +
            "    }\n" +
            "\n" +
            "    float3 outCol = bgCol;\n" +
            "    if (hit > 0.5) {\n" +
            "        float3 pos = ro + rd * t;\n" +
            "        float e = 0.0022;\n" +
            "        float3 N = normalize(float3(\n" +
            "            mapSdf(pos + float3(e, 0.0, 0.0)) - mapSdf(pos - float3(e, 0.0, 0.0)),\n" +
            "            mapSdf(pos + float3(0.0, e, 0.0)) - mapSdf(pos - float3(0.0, e, 0.0)),\n" +
            "            mapSdf(pos + float3(0.0, 0.0, e)) - mapSdf(pos - float3(0.0, 0.0, e))\n" +
            "        ));\n" +
            "\n" +
            "        float ndotv = clamp(-dot(N, rd), 0.0, 1.0);\n" +
            "        float3 Rext = reflect(rd, N);\n" +
            "        float3 reflCol = studioEnv(Rext);\n" +
            "\n" +
            "        // 双界面真实物理折射（IOR = 1.333 纯水/水晶透镜）\n" +
            "        float3 Tin = refractSmoothTir(rd, N, 1.0 / 1.333);\n" +
            "        float3 pIn = pos - N * 0.010;\n" +
            "        float tIn = 0.02;\n" +
            "        for (int j = 0; j < 8; j++) {\n" +
            "            float dIn = -mapSdf(pIn + Tin * tIn);\n" +
            "            tIn += max(dIn, 0.014);\n" +
            "        }\n" +
            "        float3 pExit = pIn + Tin * tIn;\n" +
            "        float3 Nback = -normalize(float3(\n" +
            "            mapSdf(pExit + float3(e, 0.0, 0.0)) - mapSdf(pExit - float3(e, 0.0, 0.0)),\n" +
            "            mapSdf(pExit + float3(0.0, e, 0.0)) - mapSdf(pExit - float3(0.0, e, 0.0)),\n" +
            "            mapSdf(pExit + float3(0.0, 0.0, e)) - mapSdf(pExit - float3(0.0, 0.0, e))\n" +
            "        ));\n" +
            "\n" +
            "        // 极克制的真实边缘色散（1.328 / 1.334 / 1.341），让透镜边缘拥有电影级光学通透感\n" +
            "        float3 ToutR = refractSmoothTir(Tin, Nback, 1.328);\n" +
            "        float3 ToutG = refractSmoothTir(Tin, Nback, 1.334);\n" +
            "        float3 ToutB = refractSmoothTir(Tin, Nback, 1.341);\n" +
            "        float planeDist = 0.50;\n" +
            "        float2 uvR = pExit.xy + ToutR.xy * (planeDist / max(-ToutR.z, 0.25));\n" +
            "        float2 uvG = pExit.xy + ToutG.xy * (planeDist / max(-ToutG.z, 0.25));\n" +
            "        float2 uvB = pExit.xy + ToutB.xy * (planeDist / max(-ToutB.z, 0.25));\n" +
            "        float3 refrSurface = float3(sampleStudioBackdrop(uvR).r, sampleStudioBackdrop(uvG).g, sampleStudioBackdrop(uvB).b);\n" +
            "        float3 refrEnv = float3(studioEnv(ToutR).r, studioEnv(ToutG).g, studioEnv(ToutB).b);\n" +
            "        float envMix = smoothstep(0.14, 0.84, 1.0 - ndotv) * 0.44;\n" +
            "        float3 refrCol = mix(refrSurface, refrEnv, envMix);\n" +
            "\n" +
            "        // 真实纯水极微弱透射吸收 + 弯月面内壁立体暗环 + 底部内反射柔亮\n" +
            "        float depthAbs = exp(-clamp(tIn * 0.14, 0.0, 0.22));\n" +
            "        refrCol *= mix(float3(0.95, 0.98, 1.00), float3(1.0), depthAbs);\n" +
            "        float meniscusDark = smoothstep(0.46, 0.08, ndotv) * smoothstep(0.0, 0.14, ndotv) * ((isDark > 0.5) ? 0.36 : 0.25);\n" +
            "        refrCol *= (1.0 - meniscusDark);\n" +
            "        float innerRim = smoothstep(0.22, 0.85, -N.y) * smoothstep(0.08, 0.58, 1.0 - ndotv);\n" +
            "        refrCol += float3(1.0, 0.996, 0.992) * innerRim * ((isDark > 0.5) ? 0.22 : 0.26);\n" +
            "\n" +
            "        // Schlick Fresnel（掠射角真实镜面反射）\n" +
            "        float fresnel = 0.025 + 0.975 * pow(1.0 - ndotv, 4.5);\n" +
            "        float3 waterCol = mix(refrCol, reflCol, fresnel);\n" +
            "\n" +
            "        // 棚拍双光源清脆镜面高光\n" +
            "        float3 L1 = normalize(float3(-0.46 + lightShift * 0.22, 0.66, 0.58));\n" +
            "        float specSharp = pow(clamp(dot(N, normalize(L1 - rd)), 0.0, 1.0), 210.0) * 2.0;\n" +
            "        float specSoft  = pow(clamp(dot(N, normalize(L1 - rd)), 0.0, 1.0), 34.0) * 0.17;\n" +
            "        float3 L2 = normalize(float3(0.56 - lightShift * 0.14, -0.50, 0.62));\n" +
            "        float specRim   = pow(clamp(dot(N, normalize(L2 - rd)), 0.0, 1.0), 105.0) * 0.50;\n" +
            "        waterCol += float3(specSharp + specSoft + specRim);\n" +
            "\n" +
            "        waterCol = clamp(waterCol, float3(0.0), float3(1.0));\n" +
            "        float edgeAa = smoothstep(0.0, 0.13, ndotv);\n" +
            "        outCol = mix(bgCol, waterCol, (0.22 + 0.78 * edgeAa) * dropAlpha);\n" +
            "    }\n" +
            "\n" +
            "    return half4(half3(outCol * masterAlpha), half(masterAlpha));\n" +
            "}\n";

    private float progress = 0f;
    private boolean fastMode = false;

    // 每次启动在 4 种自然物理动作模式 + 阈值内随机大小与方位之间切换
    // 0: 双星引力旋汇 | 1: 重力垂落溅合 | 2: 珠链两段追逐融合 | 3: 三向花瓣汇聚
    private final java.util.Random rng = new java.util.Random();
    private int motionPattern = 0;
    private int lastPattern = -1;
    private float p1StartX = -0.30f, p1StartY = 0.02f, p1StartZ = 0.02f;
    private float p2StartX =  0.30f, p2StartY = -0.02f, p2StartZ = -0.02f;
    private float p3StartX =  0.13f, p3StartY = 0.26f, p3StartZ = 0.04f;
    private float rMain1Scale = 1.0f, rMain2Scale = 1.0f, rSatScale = 1.0f;
    private float spinDir = 1f, baseAngle = 0f, orbitDist = 0.30f;
    private float lightBias = 0f;

    private float randRange(float min, float max) {
        return min + rng.nextFloat() * (max - min);
    }

    private void randomizeDroplets(boolean fast) {
        // 随机挑选一种动作模式（避免连续两次预览抽到同一种）
        int next = rng.nextInt(4);
        if (next == lastPattern) next = (next + 1 + rng.nextInt(3)) % 4;
        motionPattern = next;
        lastPattern = next;

        // 1. 主液滴 1 / 2 大小在 [0.62, 1.32] 明显阈值内随机，融合后总体积均衡
        rMain1Scale = randRange(0.62f, 1.32f);
        float target2 = 2.0f - rMain1Scale + randRange(-0.18f, 0.18f);
        rMain2Scale = Math.max(0.62f, Math.min(1.32f, target2));
        // 第三颗露珠在 [0.62, 1.55] 明显阈值内随机
        rSatScale = randRange(0.62f, 1.55f);

        spinDir = rng.nextBoolean() ? 1f : -1f;
        baseAngle = (float) Math.toRadians(randRange(0f, 360f));
        orbitDist = fast ? randRange(0.24f, 0.31f) : randRange(0.27f, 0.36f);
        lightBias = randRange(-0.09f, 0.09f);

        double axis = Math.toRadians(randRange(-32f, 32f));
        float d1 = fast ? randRange(0.22f, 0.30f) : randRange(0.25f, 0.35f);
        float d2 = fast ? randRange(0.22f, 0.30f) : randRange(0.25f, 0.35f);
        p1StartX = (float) Math.cos(axis + Math.PI) * d1;
        p1StartY = (float) Math.sin(axis + Math.PI) * d1;
        p1StartZ = randRange(-0.045f, 0.045f);
        p2StartX = (float) Math.cos(axis) * d2;
        p2StartY = (float) Math.sin(axis) * d2;
        p2StartZ = -p1StartZ;

        double a3 = axis + spinDir * Math.toRadians(randRange(68f, 112f));
        float d3 = fast ? randRange(0.24f, 0.32f) : randRange(0.26f, 0.36f);
        p3StartX = (float) Math.cos(a3) * d3;
        p3StartY = (float) Math.sin(a3) * d3;
        p3StartZ = randRange(-0.04f, 0.05f);
    }
    private int bgColor = 0xFFF5F5F4;
    private int accentColor = 0xFF2563EB;
    private int textPrimary = 0xFF111113;
    private int textSecondary = 0xFF71717A;
    private boolean isDark = false;

    private Bitmap appIcon;
    private Bitmap appIconBlurred;
    private ValueAnimator animator;
    private boolean pendingStart = false;
    private Runnable onRevealStart;
    private Runnable onFinished;
    private boolean revealNotified = false;

    private RuntimeShader raymarchShader;
    private Object dropRenderNodeObj; // android.graphics.RenderNode on API 31+
    private Object iconRenderNodeObj; // android.graphics.RenderNode on API 31+
    private final Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rectF = new RectF();
    private final Path clipPath = new Path();
    private final Path metaballPath = new Path();

    private LinearGradient sheenGrad;
    private float cachedSheenSize = -1f;

    public LiquidSplashView(Context context) {
        super(context);
        setClickable(true);
        setFocusable(true);
        rimPaint.setStyle(Paint.Style.STROKE);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        subPaint.setTextAlign(Paint.Align.CENTER);
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                raymarchShader = new RuntimeShader(RAYMARCH_3D_LIQUID_AGSL);
                shaderPaint.setShader(raymarchShader);
            } catch (Throwable ignored) {
                raymarchShader = null;
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                dropRenderNodeObj = new android.graphics.RenderNode("SplashDropNode");
                iconRenderNodeObj = new android.graphics.RenderNode("SplashIconNode");
            } catch (Throwable ignored) {
                dropRenderNodeObj = null;
                iconRenderNodeObj = null;
            }
        }
        try {
            appIcon = BitmapFactory.decodeResource(context.getResources(), R.drawable.ic_launcher);
            if (appIcon != null) {
                appIconBlurred = createSoftBlurBitmap(appIcon);
            }
        } catch (Throwable ignored) {}
    }

    public void applyTheme(ThemeManager.Palette p) {
        this.bgColor = p.bg;
        this.accentColor = (p.accent == 0xFFE4E4E7 && p.isDark) ? 0xFF60A5FA : p.accent;
        this.textPrimary = p.textPrimary;
        this.textSecondary = p.textSecondary;
        this.isDark = p.isDark;
        invalidate();
    }

    public void play(boolean fast, Runnable onRevealStart, Runnable onFinished) {
        cancel();
        this.fastMode = fast;
        randomizeDroplets(fast);
        this.onRevealStart = onRevealStart;
        this.onFinished = onFinished;
        this.revealNotified = false;
        this.progress = 0f;
        this.pendingStart = true;
        setVisibility(VISIBLE);
        setAlpha(1f);

        if (getWidth() > 0 && getHeight() > 0) {
            postOnAnimation(this::startAnimatorIfPending);
        }
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (pendingStart && w > 0 && h > 0) {
            postOnAnimation(this::startAnimatorIfPending);
        }
    }

    private void startAnimatorIfPending() {
        if (!pendingStart) return;
        pendingStart = false;
        if (animator != null) {
            animator.cancel();
        }
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(fastMode ? 1280L : 2150L);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            progress = (Float) a.getAnimatedValue();
            float revealPoint = fastMode ? 0.82f : 0.87f;
            if (!revealNotified && progress >= revealPoint) {
                revealNotified = true;
                if (this.onRevealStart != null) this.onRevealStart.run();
            }
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                setVisibility(GONE);
                if (LiquidSplashView.this.onFinished != null) {
                    LiquidSplashView.this.onFinished.run();
                }
            }
        });
        animator.start();
    }

    public void cancel() {
        pendingStart = false;
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    public void releaseResources() {
        cancel();
        onRevealStart = null;
        onFinished = null;
        shaderPaint.setShader(null);
        glossPaint.setShader(null);
        raymarchShader = null;
        sheenGrad = null;
        if (appIcon != null) {
            if (!appIcon.isRecycled()) appIcon.recycle();
            appIcon = null;
        }
        if (appIconBlurred != null) {
            if (!appIconBlurred.isRecycled()) appIconBlurred.recycle();
            appIconBlurred = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancel();
        super.onDetachedFromWindow();
    }

    private static Bitmap createSoftBlurBitmap(Bitmap src) {
        try {
            int s = 22;
            Bitmap tiny = Bitmap.createScaledBitmap(src, s, s, true);
            int[] px = new int[s * s];
            int[] tmp = new int[s * s];
            tiny.getPixels(px, 0, s, 0, 0, s, s);
            // 两次轻量 3x3 盒式模糊，生成丝滑光学虚化过渡图
            for (int pass = 0; pass < 2; pass++) {
                for (int y = 0; y < s; y++) {
                    for (int x = 0; x < s; x++) {
                        int a = 0, r = 0, g = 0, b = 0, cnt = 0;
                        for (int dy = -1; dy <= 1; dy++) {
                            int ny = Math.max(0, Math.min(s - 1, y + dy));
                            for (int dx = -1; dx <= 1; dx++) {
                                int nx = Math.max(0, Math.min(s - 1, x + dx));
                                int c = px[ny * s + nx];
                                a += (c >>> 24);
                                r += (c >> 16) & 0xFF;
                                g += (c >> 8) & 0xFF;
                                b += c & 0xFF;
                                cnt++;
                            }
                        }
                        tmp[y * s + x] = ((a / cnt) << 24) | ((r / cnt) << 16) | ((g / cnt) << 8) | (b / cnt);
                    }
                }
                System.arraycopy(tmp, 0, px, 0, px.length);
            }
            tiny.setPixels(px, 0, s, 0, 0, s, s);
            return tiny;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float easeOutQuart(float t) {
        float f = 1f - clamp01(t);
        return 1f - f * f * f * f;
    }

    private static float easeInOutCubic(float t) {
        float x = clamp01(t);
        return x < 0.5f ? 4f * x * x * x : 1f - (float) Math.pow(-2f * x + 2f, 3) / 2f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float dp = getResources().getDisplayMetrics().density;
        float cx = w * 0.5f;
        float cy = h * 0.44f;

        float revealStart = fastMode ? 0.82f : 0.87f;
        float exitT = clamp01((progress - revealStart) / (1f - revealStart));
        float exitEase = easeInOutCubic(exitT);
        float masterAlpha = 1f - exitEase;
        if (masterAlpha <= 0.004f) return;

        // 4 种自然物理水滴动作编排（每次随机切换，且保持各自真实的随机大小直至融合）
        float mergeEnd = fastMode ? 0.32f : 0.38f;
        float bloom = easeOutQuart(progress / (fastMode ? 0.10f : 0.14f));
        float approach = easeInOutCubic((progress - 0.02f) / mergeEnd);
        float rem = 1f - approach;

        float p1x, p1y, p1z, p2x, p2y, p2z;
        float satX, satY, satZ, rSat;
        float wobbleX = 1f, wobbleY = 1f;
        float contact = (float) Math.sin(clamp01((progress - mergeEnd * 0.20f) / (mergeEnd * 0.85f)) * Math.PI);

        // 碰撞惯性过冲曲线：液滴相撞后凭惯性略微冲过中心把融合液团撞凸出一小段，再被表面张力柔和拉回
        float impactDt = Math.max(0f, progress - mergeEnd * 0.86f);
        float inertiaBulge = (impactDt > 0f)
                ? (float) (Math.sin(impactDt * 18.5) * Math.exp(-impactDt * 8.0))
                : 0f;

        if (motionPattern == 0) {
            // 模式 0：双滴斜向直冲对撞（无旋转，沿随机角度加速直撞，凭惯性把对侧液面顶凸一小段后回弹）
            float over = inertiaBulge * 0.22f;
            p1x = p1StartX * (rem - over);
            p1y = p1StartY * (rem - over);
            p1z = p1StartZ * rem;
            p2x = p2StartX * (rem - over);
            p2y = p2StartY * (rem - over);
            p2z = p2StartZ * rem;

            float satT = clamp01((progress - (fastMode ? 0.05f : 0.09f)) / (fastMode ? 0.26f : 0.32f));
            float satE = easeInOutCubic(satT);
            satX = p3StartX * ((1f - satE) - inertiaBulge * 0.18f);
            satY = p3StartY * ((1f - satE) - inertiaBulge * 0.18f);
            satZ = 0.025f * (1f - satE);
            rSat = (0.064f * rSatScale) * (float) Math.sin(clamp01(progress / 0.12f) * Math.PI * 0.5) * (1f - satE * 0.62f);
        } else if (motionPattern == 1) {
            // 模式 1：重力垂落溅合（上方水滴加速撞入，把底部液面惯性向下撞凸一小段并向两侧微溅，再弹性回弹归中）
            float fallT = clamp01((progress - 0.01f) / (mergeEnd * 0.88f));
            float fallAccel = fallT * fallT * (2.2f - 1.2f * fallT);
            float sway = (float) Math.sin(fallT * Math.PI) * 0.04f * spinDir;
            p1x = sway;
            p1y = (1f - fallAccel) * (fastMode ? 0.34f : 0.40f) - inertiaBulge * 0.078f;
            p1z = (1f - fallAccel) * 0.03f;

            p2x = -sway * 0.35f;
            p2y = -(1f - approach) * 0.10f - inertiaBulge * 0.042f;
            p2z = 0f;

            float satT = clamp01((progress - (fastMode ? 0.08f : 0.12f)) / (fastMode ? 0.24f : 0.28f));
            float satE = easeInOutCubic(satT);
            satX = spinDir * ((fastMode ? 0.27f : 0.32f) * (1f - satE) - inertiaBulge * 0.055f);
            satY = (0.08f + (float) Math.sin(satE * Math.PI) * 0.07f) * (1f - satE);
            satZ = 0.02f * (1f - satE);
            rSat = (0.060f * rSatScale) * (float) Math.sin(clamp01(progress / 0.12f) * Math.PI * 0.5) * (1f - satE * 0.65f);
        } else if (motionPattern == 2) {
            // 模式 2：珠链两段追逐融合（第一滴先撞入微凸，紧接着第三滴追尾把对侧惯性撞凸一小段后回弹）
            float t1 = easeInOutCubic((progress - 0.01f) / (mergeEnd * 0.74f));
            float rem1 = 1f - t1;
            float dt1 = Math.max(0f, progress - mergeEnd * 0.68f);
            float bulge1 = (dt1 > 0f) ? (float) (Math.sin(dt1 * 19.0) * Math.exp(-dt1 * 9.0)) : 0f;
            float arc1 = (float) Math.sin(t1 * Math.PI) * rem1 * 0.06f * spinDir;
            p1x = p1StartX * (rem1 - bulge1 * 0.18f) - p1StartY * arc1;
            p1y = p1StartY * (rem1 - bulge1 * 0.18f) + p1StartX * arc1;
            p1z = p1StartZ * rem1;

            p2x = p2StartX * rem * 0.65f;
            p2y = p2StartY * rem * 0.65f;
            p2z = p2StartZ * rem * 0.65f;

            float satStart = fastMode ? 0.12f : 0.16f;
            float satDur = fastMode ? 0.23f : 0.26f;
            float satT = clamp01((progress - satStart) / satDur);
            float satE = easeInOutCubic(satT);
            float dt3 = Math.max(0f, progress - (satStart + satDur * 0.85f));
            float bulge3 = (dt3 > 0f) ? (float) (Math.sin(dt3 * 18.0) * Math.exp(-dt3 * 8.2)) : 0f;
            float arc3 = (float) Math.sin(satE * Math.PI) * (1f - satE) * 0.08f * spinDir;
            satX = p3StartX * ((1f - satE) - bulge3 * 0.24f) + arc3;
            satY = p3StartY * ((1f - satE) - bulge3 * 0.24f) - arc3 * 0.5f;
            satZ = 0.04f * (1f - satE);
            rSat = (0.076f * rSatScale) * (float) Math.sin(clamp01((progress - 0.06f) / 0.14f) * Math.PI * 0.5) * (1f - satE * 0.55f);
        } else {
            // 模式 3：三向花瓣汇聚（三滴撞击中心后顺惯性略微冲过中心顶出柔润三瓣凸起，再弹性回圆）
            float sway = (float) Math.sin(approach * Math.PI * 1.5f) * rem * 0.045f * spinDir;
            float a1 = baseAngle;
            float a2 = baseAngle + (float) (Math.PI * 2.0 / 3.0);
            float a3 = baseAngle + (float) (Math.PI * 4.0 / 3.0);
            float d = orbitDist * rem - inertiaBulge * 0.068f;
            p1x = (float) Math.cos(a1) * d - (float) Math.sin(a1) * sway;
            p1y = (float) Math.sin(a1) * d + (float) Math.cos(a1) * sway;
            p1z = 0.03f * rem;

            p2x = (float) Math.cos(a2) * d - (float) Math.sin(a2) * sway;
            p2y = (float) Math.sin(a2) * d + (float) Math.cos(a2) * sway;
            p2z = -0.02f * rem;

            float satE = approach;
            satX = (float) Math.cos(a3) * d - (float) Math.sin(a3) * sway;
            satY = (float) Math.sin(a3) * d + (float) Math.cos(a3) * sway;
            satZ = 0.015f * rem;
            rSat = (0.082f * rSatScale) * (0.65f + 0.35f * bloom) * (1f - satE * 0.52f);
        }

        float smoothK = 0.038f + 0.22f * Math.max(0f, contact) + Math.abs(inertiaBulge) * 0.08f;
        float baseR = 0.168f * (0.66f + 0.34f * bloom);
        float rMainAvg = baseR * (1f + 0.36f * (float) Math.pow(approach, 1.25)) - smoothK * 0.15f * approach;
        // 全程保持各自真实的随机大小，仅在最后 28% 接触融合瞬间自然合一
        float eq = easeInOutCubic((approach - 0.72f) / 0.28f);
        float rMain1 = rMainAvg * (rMain1Scale * (1f - eq) + 1f * eq);
        float rMain2 = rMainAvg * (rMain2Scale * (1f - eq) + 1f * eq);
        // 稍微延后定型为透镜的时机，让惯性撞凸与回弹的液态弹性完整呈现
        // 第一步：碰撞回弹后，液滴先完整汇聚定型为圆角方形轮廓（不提前虚化）
        float morphStart = mergeEnd + 0.01f;
        float morphDur = fastMode ? 0.15f : 0.17f;
        float morphT = easeInOutCubic((progress - morphStart) / morphDur);
        float squareReady = morphStart + morphDur;

        // 体积守恒的表面张力撞凸与阻尼回弹
        if (progress < mergeEnd * 0.90f) {
            float pull = Math.max(0f, contact);
            if (motionPattern == 1) {
                wobbleX = 1f - 0.04f * pull;
                wobbleY = 1f + 0.085f * pull;
            } else {
                wobbleX = 1f + 0.078f * pull;
                wobbleY = 1f - 0.036f * pull;
            }
        } else {
            float dt = progress - mergeEnd * 0.90f;
            float amp = (motionPattern == 1) ? 0.125f : 0.095f;
            float settle = (float) (Math.sin(dt * 16.5) * Math.exp(-dt * 7.6)) * amp;
            if (motionPattern == 1) {
                // 垂落撞击瞬间横向明显凸出，再垂直回弹收圆
                wobbleX = 1f + settle;
                wobbleY = 1f - settle * 0.72f;
            } else {
                wobbleX = 1f - settle;
                wobbleY = 1f + settle * 0.72f;
            }
        }

        // 不做任何旋转或偏斜，保持纯粹沉稳的自然液面
        float yaw = 0f;
        float pitch = 0f;
        float lightShift = (progress - 0.32f) * 1.05f + lightBias;

        float exitScale = 1f + exitEase * 0.06f;
        float liftUvY = exitEase * 0.022f;

        // 第二步：待液滴完全汇聚成方形轮廓并短暂停稳后，再通过真实 GPU 高斯虚化过渡为 1:1 原版图标
        float iconStart = squareReady + (fastMode ? 0.04f : 0.05f);
        float iconDur = fastMode ? 0.18f : 0.18f;
        float iconT = clamp01((progress - iconStart) / iconDur);
        float iconMorph = easeInOutCubic(iconT);
        // 液滴在虚化过程中平滑消融
        float dropAlpha = 1f - easeInOutCubic(clamp01(iconT / 0.85f));
        float dropBlurPx = iconMorph * 22f * dp;

        if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated() && raymarchShader != null) {
            raymarchShader.setFloatUniform("resolution", (float) w, (float) h);
            raymarchShader.setFloatUniform("p1Pos", p1x, p1y, p1z);
            raymarchShader.setFloatUniform("p2Pos", p2x, p2y, p2z);
            raymarchShader.setFloatUniform("p3Pos", satX, satY, satZ);
            raymarchShader.setFloatUniform("rMains", rMain1, rMain2);
            raymarchShader.setFloatUniform("rSat", rSat);
            raymarchShader.setFloatUniform("smoothK", smoothK);
            raymarchShader.setFloatUniform("morphT", morphT);
            raymarchShader.setFloatUniform("wobble", wobbleX, wobbleY);
            raymarchShader.setFloatUniform("rotYP", yaw, pitch);
            raymarchShader.setFloatUniform("lightShift", lightShift);
            raymarchShader.setFloatUniform("exitScale", exitScale);
            raymarchShader.setFloatUniform("masterAlpha", masterAlpha);
            raymarchShader.setFloatUniform("dropAlpha", dropAlpha);
            raymarchShader.setFloatUniform("isDark", isDark ? 1f : 0f);
            raymarchShader.setFloatUniform("bgRgb",
                    Color.red(bgColor) / 255f,
                    Color.green(bgColor) / 255f,
                    Color.blue(bgColor) / 255f);
            raymarchShader.setFloatUniform("accentRgb",
                    Color.red(accentColor) / 255f,
                    Color.green(accentColor) / 255f,
                    Color.blue(accentColor) / 255f);
            raymarchShader.setFloatUniform("liftUvY", liftUvY);

            if (dropRenderNodeObj != null && dropBlurPx > 0.5f && dropAlpha > 0.01f) {
                android.graphics.RenderNode dn = (android.graphics.RenderNode) dropRenderNodeObj;
                dn.setPosition(0, 0, w, h);
                android.graphics.RecordingCanvas rc = dn.beginRecording();
                rc.drawRect(0f, 0f, w, h, shaderPaint);
                dn.endRecording();
                dn.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                        dropBlurPx, dropBlurPx, Shader.TileMode.CLAMP));
                canvas.drawRenderNode(dn);
            } else {
                canvas.drawRect(0f, 0f, w, h, shaderPaint);
            }
        } else {
            drawFallbackSplash(canvas, w, h, dp, cx, cy - liftUvY * h * 0.5f, Math.abs(p1x), rMainAvg, morphT, exitScale, masterAlpha * dropAlpha);
        }

        // 与合并水珠 1:1 完全重合的圆角软件图标：从真实 26dp 高斯虚化平滑聚焦为 100% 清晰原版图标
        float boxHalfPx = (0.240f / (3.1f - 0.144f)) * 2.6f * (h * 0.5f) * exitScale;
        float boxCyPx = cy - liftUvY * (h * 0.5f);
        if (iconT > 0.005f && appIcon != null && !appIcon.isRecycled()) {
            float iconAlpha = easeInOutCubic(clamp01(iconT / 0.72f)) * masterAlpha;
            float iconBlurPx = (1f - easeOutQuart(iconT)) * 26f * dp;
            float iconHalf = boxHalfPx;
            float iconCorner = iconHalf * 0.45f; // 与系统桌面/主页图标完全一致的圆角比例

            if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated() && iconRenderNodeObj != null) {
                android.graphics.RenderNode in = (android.graphics.RenderNode) iconRenderNodeObj;
                in.setPosition(0, 0, w, h);
                android.graphics.RecordingCanvas rc = in.beginRecording();
                rectF.set(cx - iconHalf, boxCyPx - iconHalf, cx + iconHalf, boxCyPx + iconHalf);
                clipPath.reset();
                clipPath.addRoundRect(rectF, iconCorner, iconCorner, Path.Direction.CW);
                rc.clipPath(clipPath);
                iconPaint.setAlpha(255);
                rc.drawBitmap(appIcon, null, rectF, iconPaint);
                in.endRecording();
                if (iconBlurPx > 0.4f) {
                    in.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                            iconBlurPx, iconBlurPx, Shader.TileMode.CLAMP));
                } else {
                    in.setRenderEffect(null);
                }
                in.setAlpha(iconAlpha);
                canvas.drawRenderNode(in);
            } else {
                canvas.save();
                rectF.set(cx - iconHalf, boxCyPx - iconHalf, cx + iconHalf, boxCyPx + iconHalf);
                clipPath.reset();
                clipPath.addRoundRect(rectF, iconCorner, iconCorner, Path.Direction.CW);
                canvas.clipPath(clipPath);
                float blurBell = (float) Math.sin(iconT * Math.PI);
                if (appIconBlurred != null && !appIconBlurred.isRecycled() && blurBell > 0.01f) {
                    iconPaint.setAlpha(Math.round(255 * blurBell * masterAlpha));
                    canvas.drawBitmap(appIconBlurred, null, rectF, iconPaint);
                }
                iconPaint.setAlpha(Math.round(255 * iconAlpha));
                canvas.drawBitmap(appIcon, null, rectF, iconPaint);
                canvas.restore();
            }
        }

        // 精致克制的品牌标题与光学细线
        float textStart = fastMode ? 0.30f : 0.40f;
        if (progress >= textStart) {
            float tT = easeOutQuart((progress - textStart) / 0.26f);
            float tAlpha = tT * masterAlpha;
            float ty = boxCyPx + boxHalfPx + 40f * dp + (1f - tT) * 10f * dp;

            textPaint.setTextSize(24.5f * dp);
            textPaint.setLetterSpacing(0.08f * (1f - tT) + 0.02f);
            textPaint.setColor(Color.argb(Math.round(255 * tAlpha),
                    Color.red(textPrimary), Color.green(textPrimary), Color.blue(textPrimary)));
            canvas.drawText("轻渡  LiteFerry", cx, ty, textPaint);

            float subT = easeOutQuart((progress - textStart - 0.05f) / 0.24f);
            float subAlpha = subT * masterAlpha;
            subPaint.setTextSize(12.5f * dp);
            subPaint.setLetterSpacing(0.09f);
            subPaint.setColor(Color.argb(Math.round(210 * subAlpha),
                    Color.red(textSecondary), Color.green(textSecondary), Color.blue(textSecondary)));
            canvas.drawText("极速快传  ·  掌上 NAS", cx, ty + 23f * dp, subPaint);

            float lineHalf = 20f * dp * subT;
            float lineY = ty + 35f * dp;
            linePaint.setStrokeWidth(1.2f * dp);
            linePaint.setColor(Color.argb(Math.round((isDark ? 90 : 75) * subAlpha),
                    Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));
            canvas.drawLine(cx - lineHalf, lineY, cx + lineHalf, lineY, linePaint);
        }
    }

    private void drawFallbackSplash(Canvas canvas, int w, int h, float dp, float cx, float cy,
                                    float sep, float rad, float morphT, float exitScale, float masterAlpha) {
        int aBg = Math.round(255 * masterAlpha);
        bgPaint.setColor(Color.argb(aBg, Color.red(bgColor), Color.green(bgColor), Color.blue(bgColor)));
        canvas.drawRect(0f, 0f, w, h, bgPaint);

        float unit = h * 0.42f * exitScale;
        float sepPx = sep * unit;
        float rPx = rad * unit;
        int ar = Color.red(accentColor), ag = Color.green(accentColor), ab = Color.blue(accentColor);

        if (morphT < 0.99f) {
            float a = masterAlpha * (1f - morphT);
            cardPaint.setShader(new RadialGradient(cx - sepPx - rPx * 0.3f, cy - rPx * 0.35f, rPx * 1.4f,
                    Color.argb(Math.round(220 * a), 255, 255, 255),
                    Color.argb(Math.round(100 * a), ar, ag, ab), Shader.TileMode.CLAMP));
            canvas.drawCircle(cx - sepPx, cy, rPx, cardPaint);

            cardPaint.setShader(new RadialGradient(cx + sepPx - rPx * 0.3f, cy - rPx * 0.35f, rPx * 1.4f,
                    Color.argb(Math.round(220 * a), 255, 255, 255),
                    Color.argb(Math.round(100 * a), 56, 189, 248), Shader.TileMode.CLAMP));
            canvas.drawCircle(cx + sepPx, cy, rPx, cardPaint);

            if (sepPx > 1f && sepPx < rPx * 2.4f) {
                float nf = clamp01(1f - (sepPx - rPx * 0.6f) / (rPx * 1.8f));
                float neckY = rPx * (0.28f + 0.52f * nf);
                metaballPath.reset();
                metaballPath.moveTo(cx - sepPx, cy - rPx * 0.85f);
                metaballPath.quadTo(cx, cy - neckY * 0.45f, cx + sepPx, cy - rPx * 0.85f);
                metaballPath.lineTo(cx + sepPx, cy + rPx * 0.85f);
                metaballPath.quadTo(cx, cy + neckY * 0.45f, cx - sepPx, cy + rPx * 0.85f);
                metaballPath.close();
                cardPaint.setShader(null);
                cardPaint.setColor(Color.argb(Math.round(95 * a * nf), (ar + 56) / 2, (ag + 189) / 2, (ab + 248) / 2));
                canvas.drawPath(metaballPath, cardPaint);
            }
        }
        if (morphT > 0.01f) {
            float half = 0.235f * unit;
            float cr = half * 0.76f;
            float a = masterAlpha * morphT;
            rectF.set(cx - half, cy - half, cx + half, cy + half);
            cardPaint.setShader(null);
            cardPaint.setColor(Color.argb(Math.round((isDark ? 68 : 115) * a),
                    isDark ? 36 : 255, isDark ? 42 : 255, isDark ? 56 : 255));
            canvas.drawRoundRect(rectF, cr, cr, cardPaint);
            rimPaint.setStrokeWidth(1.2f * dp);
            rimPaint.setColor(Color.argb(Math.round((isDark ? 115 : 175) * a), 255, 255, 255));
            canvas.drawRoundRect(rectF, cr, cr, rimPaint);
        }
    }
}
