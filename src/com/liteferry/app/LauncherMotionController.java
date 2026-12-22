package com.liteferry.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻渡开始页全链路 3D 液态玻璃动效引擎：
 * 1. 开屏接力入场编排（顶栏弹性降落 + Logo 微旋 + 标题分层浮现 + 4 张卡片 3D 景深弹簧级联 + 内部标签/按钮微视差 + 入场斜向玻璃扫光）
 * 2. 卡片交互 3D 等深按压 + 动态光学棱边高光（随倾角捕捉顶光）+ 触点液态光晕 + 物理阻尼弹簧回弹
 * 3. 滚动惯性 3D 景深微倾（滚动时卡片随速度柔和俯仰、停稳自动弹簧归零 + 标题微视差淡出）
 * 4. 入口 CTA 按钮流光按压 + 箭头推进动效 + 运行中状态徽章呼吸光效
 */
public final class LauncherMotionController {

    /**
     * 物理欠阻尼谐振弹簧插值器：
     * y(t) = 1 - e^(-zeta * omega * t) * (cos(wd * t) + (zeta / sqrt(1 - zeta^2)) * sin(wd * t))
     * 在 t=1 处平滑归一化到精确 1.0，无跳变。
     */
    public static final class SpringInterpolator implements TimeInterpolator {
        private final double zeta;
        private final double omega;
        private final double wd;
        private final double dampRatio;
        private final double endVal;

        public SpringInterpolator(float dampingRatio, float angularFreq) {
            this.zeta = Math.max(0.25, Math.min(0.95, dampingRatio));
            this.omega = Math.max(4.0, angularFreq);
            double s = Math.sqrt(1.0 - zeta * zeta);
            this.wd = omega * s;
            this.dampRatio = zeta / s;
            this.endVal = evalRaw(1.0);
        }

        private double evalRaw(double t) {
            double env = Math.exp(-zeta * omega * t);
            return 1.0 - env * (Math.cos(wd * t) + dampRatio * Math.sin(wd * t));
        }

        @Override
        public float getInterpolation(float input) {
            if (input <= 0f) return 0f;
            if (input >= 1f) return 1f;
            double v = evalRaw(input);
            // 尾段平滑对齐到 1.0，消除最后一帧微小阶跃
            double fix = (1.0 - endVal) * input * input;
            return (float) (v + fix);
        }
    }

    /**
     * 卡片表层液态玻璃光学叠加层（挂载于 card.setForeground，零额外 View 层级）：
     * - 触点柔和镜面高光 + 极浅微凹阴影
     * - 随卡片 3D 倾角动态偏转的 1.2dp 棱边高光描边
     * - 入场/点击触发的斜向影棚软箱玻璃扫光带
     */
    public static final class CardGlassFxOverlay extends Drawable {
        private final Context ctx;
        private final float dp;
        private boolean isDarkSurface;
        private int accentColor = 0xFF2563EB;

        private final RectF clipRect = new RectF();
        private final Path clipPath = new Path();
        private int cachedW = -1, cachedH = -1;
        private float cachedRadiusPx = -1f;

        // 触点凹陷压痕状态（真实内凹阴影核心 + 外圈液面微凸反光环）
        private float touchX, touchY, touchAlpha;
        private float dimpleScale = 1f;
        private final float touchRad;
        private final Paint touchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private RadialGradient touchLightShader;
        private final Matrix touchMatrix = new Matrix();

        // 动态棱边高光（由 3D 倾角驱动；复用单位 Shader + Matrix，零逐帧对象分配）
        private float tiltNx, tiltNy, rimBoost;
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix rimMatrix = new Matrix();
        private final LinearGradient rimUnitShader = new LinearGradient(
                0f, 0f, 1f, 0f,
                new int[]{0xFFFFFFFF, 0x38FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP);

        // 斜向玻璃扫光带（-0.45 .. 1.45）
        private float sheenPos = -1f;
        private float sheenAlpha = 0f;
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix sheenMatrix = new Matrix();
        private LinearGradient sheenShader;
        private int cachedSheenW = -1;
        private ValueAnimator sheenAnim;
        private ValueAnimator touchFadeAnim;

        public CardGlassFxOverlay(Context ctx, boolean isDarkSurface) {
            this.ctx = ctx;
            this.dp = ctx.getResources().getDisplayMetrics().density;
            this.isDarkSurface = isDarkSurface;
            this.touchRad = 108f * dp;
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(1.25f * dp);
            rebuildTouchShader();
        }

        public void updateTheme(boolean isDarkSurface, int accentColor) {
            boolean changed = (this.isDarkSurface != isDarkSurface) || (this.accentColor != accentColor);
            this.isDarkSurface = isDarkSurface;
            this.accentColor = accentColor;
            this.cachedRadiusPx = -1f;
            if (changed) {
                rebuildTouchShader();
                cachedSheenW = -1;
            }
            invalidateSelf();
        }

        private void rebuildTouchShader() {
            if (isDarkSurface) {
                // 深色卡片：中心明显下凹暗坑 + 外缘微凸液态反光环，形成强立体凹陷感
                touchLightShader = new RadialGradient(
                        0f, 0f, touchRad,
                        new int[]{
                                Color.argb(128, 0, 0, 0),
                                Color.argb(64, 0, 0, 0),
                                Color.argb(46, 255, 255, 255),
                                0x00FFFFFF
                        },
                        new float[]{0f, 0.46f, 0.78f, 1f},
                        Shader.TileMode.CLAMP);
            } else {
                // 浅色卡片：清晰指压内凹阴影 + 周围柔和亮环，还原弹性凹陷触感
                touchLightShader = new RadialGradient(
                        0f, 0f, touchRad,
                        new int[]{
                                Color.argb(94, 0, 0, 0),
                                Color.argb(34, 0, 0, 0),
                                Color.argb(68, 255, 255, 255),
                                0x00FFFFFF
                        },
                        new float[]{0f, 0.46f, 0.78f, 1f},
                        Shader.TileMode.CLAMP);
            }
        }

        public void setTouchSpot(float lx, float ly, float nx, float ny, float alpha) {
            setTouchSpot(lx, ly, nx, ny, alpha, 1f);
        }

        public void setTouchSpot(float lx, float ly, float nx, float ny, float alpha, float dScale) {
            if (touchFadeAnim != null) {
                touchFadeAnim.cancel();
                touchFadeAnim = null;
            }
            this.touchX = lx;
            this.touchY = ly;
            this.tiltNx = nx;
            this.tiltNy = ny;
            this.touchAlpha = alpha;
            this.rimBoost = alpha;
            this.dimpleScale = dScale;
            invalidateSelf();
        }

        public void fadeOutTouch() {
            if (touchFadeAnim != null) touchFadeAnim.cancel();
            final float startA = touchAlpha;
            final float startR = rimBoost;
            if (startA <= 0.01f && startR <= 0.01f) {
                touchAlpha = 0f;
                rimBoost = 0f;
                invalidateSelf();
                return;
            }
            touchFadeAnim = ValueAnimator.ofFloat(1f, 0f);
            touchFadeAnim.setDuration(360L);
            touchFadeAnim.setInterpolator(new DecelerateInterpolator(2.0f));
            touchFadeAnim.addUpdateListener(a -> {
                float f = (Float) a.getAnimatedValue();
                touchAlpha = startA * f;
                rimBoost = startR * f;
                invalidateSelf();
            });
            touchFadeAnim.start();
        }

        public void triggerSheenSweep(long delayMs, long durationMs, float peakAlpha) {
            if (sheenAnim != null) sheenAnim.cancel();
            sheenAnim = ValueAnimator.ofFloat(-0.35f, 1.35f);
            sheenAnim.setStartDelay(Math.max(0L, delayMs));
            sheenAnim.setDuration(Math.max(240L, durationMs));
            sheenAnim.setInterpolator(new DecelerateInterpolator(1.35f));
            sheenAnim.addUpdateListener(a -> {
                float p = (Float) a.getAnimatedValue();
                sheenPos = p;
                // 在中间段亮度最高，进出边缘平滑淡入淡出
                float env = (float) Math.sin(Math.max(0f, Math.min(1f, (p + 0.35f) / 1.70f)) * Math.PI);
                sheenAlpha = env * peakAlpha;
                invalidateSelf();
            });
            sheenAnim.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    sheenAlpha = 0f;
                    sheenPos = -1f;
                    invalidateSelf();
                }
            });
            sheenAnim.start();
        }

        public void cancelAnimations() {
            if (sheenAnim != null) {
                sheenAnim.cancel();
                sheenAnim = null;
            }
            if (touchFadeAnim != null) {
                touchFadeAnim.cancel();
                touchFadeAnim = null;
            }
            sheenAlpha = 0f;
            touchAlpha = 0f;
            rimBoost = 0f;
        }

        private void ensureClip(Rect b) {
            int bw = b.width();
            int bh = b.height();
            float r = Math.min(ThemeManager.getCardRadiusDp(ctx) * dp, Math.min(bw, bh) * 0.5f);
            if (cachedW != bw || cachedH != bh || Math.abs(cachedRadiusPx - r) > 0.25f) {
                cachedW = bw;
                cachedH = bh;
                cachedRadiusPx = r;
                clipRect.set(b);
                clipPath.reset();
                clipPath.addRoundRect(clipRect, r, r, Path.Direction.CW);
            }
        }

        @Override
        public void draw(Canvas canvas) {
            if (touchAlpha <= 0.008f && rimBoost <= 0.008f && sheenAlpha <= 0.008f) return;
            Rect b = getBounds();
            int bw = b.width();
            int bh = b.height();
            if (bw <= 0 || bh <= 0) return;

            ensureClip(b);
            int save = canvas.save();
            canvas.clipPath(clipPath);

            // 1. 触点真实物理凹陷压痕（暗坑中心 + 外圈液面微凸高光环）
            if (touchAlpha > 0.008f && touchLightShader != null) {
                float curRad = touchRad * dimpleScale;
                touchMatrix.reset();
                touchMatrix.postScale(dimpleScale, dimpleScale);
                touchMatrix.postTranslate(touchX, touchY);
                touchLightShader.setLocalMatrix(touchMatrix);
                touchPaint.setShader(touchLightShader);
                touchPaint.setAlpha(Math.min(255, Math.max(0, Math.round(255f * touchAlpha))));
                canvas.drawCircle(touchX, touchY, curRad, touchPaint);
                touchPaint.setShader(null);
            }

            // 2. 斜向影棚软箱扫光带
            if (sheenAlpha > 0.008f) {
                if (cachedSheenW != bw || sheenShader == null) {
                    cachedSheenW = bw;
                    float bandW = bw * 0.42f;
                    int peak = isDarkSurface ? Color.argb(62, 255, 255, 255) : Color.argb(118, 255, 255, 255);
                    int mid = isDarkSurface ? Color.argb(22, 210, 232, 255) : Color.argb(36, 255, 255, 255);
                    sheenShader = new LinearGradient(
                            -bandW, -bh * 0.2f, bandW, bh * 0.35f,
                            new int[]{0x00FFFFFF, mid, peak, mid, 0x00FFFFFF},
                            new float[]{0f, 0.32f, 0.50f, 0.68f, 1f},
                            Shader.TileMode.CLAMP);
                }
                sheenMatrix.setTranslate(sheenPos * bw, 0f);
                sheenShader.setLocalMatrix(sheenMatrix);
                sheenPaint.setShader(sheenShader);
                sheenPaint.setAlpha(Math.min(255, Math.max(0, Math.round(255f * sheenAlpha))));
                canvas.drawRect(b, sheenPaint);
                sheenPaint.setShader(null);
            }

            // 3. 动态 3D 棱边高光（随按压倾角与扫光强度自然亮起）
            float rimStrength = Math.max(rimBoost, sheenAlpha * 0.85f);
            if (rimStrength > 0.01f) {
                float cx = bw * 0.5f;
                float cy = bh * 0.5f;
                // 翘起的一侧朝向虚拟顶光，形成物理级玻璃边棱反光
                float dx = -tiltNx * bw * 0.55f;
                float dy = -tiltNy * bh * 0.55f;
                if (Math.abs(dx) < 1f && Math.abs(dy) < 1f) {
                    dx = -bw * 0.35f;
                    dy = -bh * 0.45f;
                }
                int rimPeakAlpha = Math.min(255, Math.round((isDarkSurface ? 128f : 195f) * rimStrength));
                float x0 = cx + dx, y0 = cy + dy;
                float vx = -2f * dx, vy = -2f * dy;
                float len = (float) Math.hypot(vx, vy);
                if (len > 1f) {
                    float deg = (float) Math.toDegrees(Math.atan2(vy, vx));
                    rimMatrix.reset();
                    rimMatrix.postScale(len, 1f);
                    rimMatrix.postRotate(deg);
                    rimMatrix.postTranslate(x0, y0);
                    rimUnitShader.setLocalMatrix(rimMatrix);
                    rimPaint.setShader(rimUnitShader);
                    rimPaint.setAlpha(rimPeakAlpha);
                    float inset = rimPaint.getStrokeWidth() * 0.5f;
                    canvas.drawRoundRect(
                            b.left + inset, b.top + inset, b.right - inset, b.bottom - inset,
                            cachedRadiusPx, cachedRadiusPx, rimPaint);
                    rimPaint.setShader(null);
                }
            }

            canvas.restoreToCount(save);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private final Context ctx;
    private final float dp;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<View, CardGlassFxOverlay> overlays = new HashMap<>();
    private final Map<View, Boolean> pressedCards = new HashMap<>();
    private final Map<View, ValueAnimator> badgePulseAnims = new HashMap<>();
    private final Map<View, ValueAnimator> pressFollowerAnims = new HashMap<>();
    private final List<View> trackedCards = new ArrayList<>();

    private final SpringInterpolator cardSpring = new SpringInterpolator(0.72f, 11.2f);
    private final SpringInterpolator barSpring = new SpringInterpolator(0.76f, 12.0f);
    private final SpringInterpolator releaseSpring = new SpringInterpolator(0.58f, 9.0f);

    private ScrollView boundScroll;
    private ViewTreeObserver.OnScrollChangedListener scrollListener;
    private int lastScrollY = 0;
    private float smoothVelocity = 0f;
    private Runnable scrollSettleRunnable;
    private boolean isEntranceRunning = false;
    private boolean isPaused = false;

    public LauncherMotionController(Context ctx) {
        this.ctx = ctx;
        this.dp = ctx.getResources().getDisplayMetrics().density;
    }

    /**
     * 为卡片绑定 3D 等深按压 + 液态玻璃光学叠加层 + 物理弹簧回弹。
     */
    public void attachCard3DGlassTilt(View card, boolean isDarkSurface) {
        if (card == null) return;
        card.setTag(0x7F0F1234, Boolean.TRUE);
        card.setClickable(false);
        card.setFocusable(false);
        // 2600dp 光学相机距离：透视纵深清晰自然
        card.setCameraDistance(2600f * dp);
        enableUnclippedAncestors(card);

        CardGlassFxOverlay fx = new CardGlassFxOverlay(ctx, isDarkSurface);
        overlays.put(card, fx);
        pressedCards.put(card, Boolean.FALSE);
        if (!trackedCards.contains(card)) trackedCards.add(card);

        if (Build.VERSION.SDK_INT >= 23) {
            card.setForeground(fx);
        }

        final float[] rawOrigin = new float[]{0f, 0f};
        final float[] downRaw = new float[]{0f, 0f};
        final int[] screenLoc = new int[2];
        final boolean[] scrollLocked = new boolean[]{false};

        // 柔和阻尼按压物理状态：[0]=curRotX, [1]=curRotY, [2]=curScale, [3]=curZ, [4]=curLx, [5]=curLy, [6]=curAlpha, [7]=curDimpleScale
        final float[] cur = new float[]{0f, 0f, 1f, 0f, 0f, 0f, 0f, 0.62f};
        // 目标状态：[0]=tgtRotX, [1]=tgtRotY, [2]=tgtScale, [3]=tgtZ, [4]=tgtLx, [5]=tgtLy, [6]=tgtNx, [7]=tgtNy
        final float[] tgt = new float[]{0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f};
        final long[] lastFrameNs = new long[]{0L};

        final Runnable stopPressFollower = () -> {
            ValueAnimator a = pressFollowerAnims.remove(card);
            if (a != null) a.cancel();
        };

        final Runnable startPressFollower = () -> {
            ValueAnimator existing = pressFollowerAnims.get(card);
            if (existing != null && existing.isRunning()) return;
            lastFrameNs[0] = System.nanoTime();
            ValueAnimator loop = ValueAnimator.ofFloat(0f, 1f);
            loop.setDuration(1000L);
            loop.setRepeatCount(ValueAnimator.INFINITE);
            loop.addUpdateListener(anim -> {
                if (!Boolean.TRUE.equals(pressedCards.get(card))) {
                    anim.cancel();
                    pressFollowerAnims.remove(card);
                    return;
                }
                long now = System.nanoTime();
                float dt = (now - lastFrameNs[0]) * 1e-9f;
                lastFrameNs[0] = now;
                if (dt < 0.002f) dt = 0.002f;
                else if (dt > 0.032f) dt = 0.032f;

                // 帧率无关指数缓冲阻尼：落指柔和下沉有分量感，拖动跟手无顿挫
                float kPose = 1f - (float) Math.exp(-14.5f * dt);
                float kTouch = 1f - (float) Math.exp(-24.0f * dt);
                float kDimple = 1f - (float) Math.exp(-13.0f * dt);

                cur[0] += (tgt[0] - cur[0]) * kPose;
                cur[1] += (tgt[1] - cur[1]) * kPose;
                cur[2] += (tgt[2] - cur[2]) * kPose;
                cur[3] += (tgt[3] - cur[3]) * kPose;
                cur[4] += (tgt[4] - cur[4]) * kTouch;
                cur[5] += (tgt[5] - cur[5]) * kTouch;
                cur[6] += (1f - cur[6]) * kDimple;
                cur[7] += (1f - cur[7]) * kDimple;

                card.setRotationX(cur[0]);
                card.setRotationY(cur[1]);
                card.setScaleX(cur[2]);
                card.setScaleY(cur[2]);
                card.setTranslationZ(cur[3]);
                fx.setTouchSpot(cur[4], cur[5], tgt[6], tgt[7], cur[6], cur[7]);
            });
            pressFollowerAnims.put(card, loop);
            loop.start();
        };

        final Runnable releaseCard = () -> {
            handler.removeCallbacksAndMessages(card);
            stopPressFollower.run();
            if (scrollLocked[0]) {
                scrollLocked[0] = false;
                ViewParent vp = card.getParent();
                if (vp != null) vp.requestDisallowInterceptTouchEvent(false);
            }
            pressedCards.put(card, Boolean.FALSE);
            fx.fadeOutTouch();
            card.animate().cancel();
            card.animate()
                    .rotationX(0f)
                    .rotationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationZ(0f)
                    .setDuration(460L)
                    .setInterpolator(releaseSpring)
                    .start();
        };

        final Runnable lockScrollTask = () -> {
            if (Boolean.TRUE.equals(pressedCards.get(card))) {
                scrollLocked[0] = true;
                ViewParent vp = card.getParent();
                if (vp != null) vp.requestDisallowInterceptTouchEvent(true);
            }
        };

        card.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            float w = Math.max(1f, v.getWidth());
            float h = Math.max(1f, v.getHeight());
            float halfW = w * 0.5f;
            float halfH = h * 0.5f;

            float maxRotY = 11.0f;
            float aspectAdj = (halfW / Math.max(1f, halfH)) * 0.65f;
            float maxRotX = Math.max(8.2f, Math.min(12.0f, 10.2f * aspectAdj));

            if (a == MotionEvent.ACTION_DOWN) {
                pressedCards.put(v, Boolean.TRUE);
                scrollLocked[0] = false;
                downRaw[0] = e.getRawX();
                downRaw[1] = e.getRawY();
                if (Math.abs(v.getRotationX()) < 0.25f && Math.abs(v.getRotationY()) < 0.25f) {
                    rawOrigin[0] = e.getRawX() - e.getX();
                    rawOrigin[1] = e.getRawY() - e.getY();
                } else {
                    ViewParent vp = v.getParent();
                    if (vp instanceof View) {
                        ((View) vp).getLocationOnScreen(screenLoc);
                        rawOrigin[0] = screenLoc[0] + v.getLeft();
                        rawOrigin[1] = screenLoc[1] + v.getTop();
                    } else {
                        v.getLocationOnScreen(screenLoc);
                        rawOrigin[0] = screenLoc[0];
                        rawOrigin[1] = screenLoc[1];
                    }
                }

                handler.removeCallbacks(lockScrollTask);
                handler.postDelayed(lockScrollTask, 130L);

                float lx = Math.max(0f, Math.min(w, e.getRawX() - rawOrigin[0]));
                float ly = Math.max(0f, Math.min(h, e.getRawY() - rawOrigin[1]));
                float nx = Math.max(-1f, Math.min(1f, (lx - halfW) / halfW));
                float ny = Math.max(-1f, Math.min(1f, (ly - halfH) / halfH));

                // 从当前实时姿态平滑衔接，杜绝连续点击或中途回弹时的生硬跳变
                v.animate().cancel();
                cur[0] = v.getRotationX();
                cur[1] = v.getRotationY();
                cur[2] = v.getScaleX();
                cur[3] = v.getTranslationZ();
                cur[4] = lx;
                cur[5] = ly;
                cur[6] = 0.08f;
                cur[7] = 0.62f;

                tgt[0] = -ny * maxRotX;
                tgt[1] = nx * maxRotY;
                tgt[2] = 0.978f;
                tgt[3] = -4.0f * dp;
                tgt[4] = lx;
                tgt[5] = ly;
                tgt[6] = nx;
                tgt[7] = ny;

                startPressFollower.run();
                return true;
            } else if (a == MotionEvent.ACTION_MOVE) {
                if (!scrollLocked[0]) {
                    float moveDx = Math.abs(e.getRawX() - downRaw[0]);
                    float moveDy = Math.abs(e.getRawY() - downRaw[1]);
                    if (moveDx > 4f * dp && moveDx > moveDy) {
                        scrollLocked[0] = true;
                        handler.removeCallbacks(lockScrollTask);
                        ViewParent vp = v.getParent();
                        if (vp != null) vp.requestDisallowInterceptTouchEvent(true);
                    }
                }

                float lx = e.getRawX() - rawOrigin[0];
                float ly = e.getRawY() - rawOrigin[1];
                float edgeTol = 12f * dp;
                if (lx < -edgeTol || ly < -edgeTol || lx > w + edgeTol || ly > h + edgeTol) {
                    handler.removeCallbacks(lockScrollTask);
                    releaseCard.run();
                } else {
                    float clx = Math.max(0f, Math.min(w, lx));
                    float cly = Math.max(0f, Math.min(h, ly));
                    float nx = Math.max(-1f, Math.min(1f, (clx - halfW) / halfW));
                    float ny = Math.max(-1f, Math.min(1f, (cly - halfH) / halfH));
                    tgt[0] = -ny * maxRotX;
                    tgt[1] = nx * maxRotY;
                    tgt[2] = 0.978f;
                    tgt[3] = -4.0f * dp;
                    tgt[4] = clx;
                    tgt[5] = cly;
                    tgt[6] = nx;
                    tgt[7] = ny;
                    startPressFollower.run();
                }
                return true;
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                handler.removeCallbacks(lockScrollTask);
                releaseCard.run();
                if (a == MotionEvent.ACTION_UP && v.isClickable() && v.hasOnClickListeners()) {
                    float moveDist = (float) Math.hypot(e.getRawX() - downRaw[0], e.getRawY() - downRaw[1]);
                    if (moveDist < 12f * dp) {
                        v.performClick();
                    }
                }
                return true;
            }
            return false;
        });
    }

    /**
     * 更新卡片光学叠加层的主题配色与圆角（在 applyTheme 时调用）。
     */
    public void updateCardTheme(View card, boolean isDarkSurface, int accentColor) {
        CardGlassFxOverlay fx = overlays.get(card);
        if (fx != null) {
            fx.updateTheme(isDarkSurface, accentColor);
        }
    }

    /**
     * 主动触发某张卡片的斜向液态玻璃扫光。
     */
    public void triggerCardSheen(View card, long delayMs, long durationMs, float peakAlpha) {
        CardGlassFxOverlay fx = overlays.get(card);
        if (fx != null) {
            fx.triggerSheenSweep(delayMs, durationMs, peakAlpha);
        }
    }

    /**
     * 为 CTA 入口按钮绑定弹性按压 + 箭头推进 + 父卡片联动扫光。
     */
    public void attachCtaMotion(View ctaContainer, View ctaText, View parentCard) {
        if (ctaContainer == null) return;
        ctaContainer.setTag(0x7F0F1234, Boolean.TRUE);
        if (ctaText != null) ctaText.setTag(0x7F0F1234, Boolean.TRUE);
        View.OnTouchListener l = (v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                ctaContainer.animate().cancel();
                ctaContainer.animate().scaleX(0.955f).scaleY(0.945f).setDuration(95L)
                        .setInterpolator(new DecelerateInterpolator(2.0f)).start();
                if (ctaText != null) {
                    ctaText.animate().cancel();
                    ctaText.animate().translationX(4.5f * dp).setDuration(110L)
                            .setInterpolator(new DecelerateInterpolator(2.0f)).start();
                }
            } else if (a == MotionEvent.ACTION_MOVE) {
                if (e.getX() < 0f || e.getY() < 0f || e.getX() > v.getWidth() || e.getY() > v.getHeight()) {
                    ctaContainer.animate().cancel();
                    ctaContainer.animate().scaleX(1f).scaleY(1f).setDuration(300L)
                            .setInterpolator(releaseSpring).start();
                    if (ctaText != null) {
                        ctaText.animate().cancel();
                        ctaText.animate().translationX(0f).setDuration(240L)
                                .setInterpolator(releaseSpring).start();
                    }
                }
            } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                ctaContainer.animate().cancel();
                ctaContainer.animate().scaleX(1f).scaleY(1f).setDuration(360L)
                        .setInterpolator(releaseSpring).start();
                if (ctaText != null) {
                    ctaText.animate().cancel();
                    ctaText.animate().translationX(0f).setDuration(300L)
                            .setInterpolator(releaseSpring).start();
                }
                if (a == MotionEvent.ACTION_UP) {
                    triggerCardSheen(parentCard, 0L, 480L, 0.92f);
                    try { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); } catch (Throwable ignored) {}
                }
            }
            return false;
        };
        ctaContainer.setOnTouchListener(l);
        if (ctaText != null) ctaText.setOnTouchListener(l);
    }

    /**
     * 预设入场初始隐藏状态（在开屏动画播放期间隐藏主内容，等待接力浮现）。
     */
    public void prepareForEntrance(
            View topBar, View logo, View brand, View verPill,
            View header, View heroTitle, View subtitle,
            View[] cards, View[] subTagsRows, View[] subCtas) {
        isEntranceRunning = true;

        if (topBar != null) {
            topBar.animate().cancel();
            topBar.setAlpha(0f);
            topBar.setTranslationY(-52f * dp);
            topBar.setScaleX(0.92f);
            topBar.setScaleY(0.86f);
        }
        if (logo != null) {
            logo.animate().cancel();
            logo.setAlpha(0f);
            logo.setScaleX(0.70f);
            logo.setScaleY(0.70f);
            logo.setRotation(-14f);
        }
        if (brand != null) {
            brand.animate().cancel();
            brand.setAlpha(0f);
            brand.setTranslationX(-10f * dp);
        }
        if (verPill != null) {
            verPill.animate().cancel();
            verPill.setAlpha(0f);
            verPill.setScaleX(0.80f);
            verPill.setScaleY(0.80f);
        }
        if (header != null) {
            header.animate().cancel();
            header.setAlpha(1f);
            header.setTranslationY(0f);
        }
        if (heroTitle != null) {
            heroTitle.animate().cancel();
            heroTitle.setAlpha(0f);
            heroTitle.setTranslationY(24f * dp);
            heroTitle.setScaleX(0.96f);
            heroTitle.setScaleY(0.96f);
        }
        if (subtitle != null) {
            subtitle.animate().cancel();
            subtitle.setAlpha(0f);
            subtitle.setTranslationY(18f * dp);
        }

        if (cards != null) {
            for (int i = 0; i < cards.length; i++) {
                View c = cards[i];
                if (c == null) continue;
                c.animate().cancel();
                c.setCameraDistance(2600f * dp);
                c.setAlpha(0f);
                c.setTranslationY((56f + i * 14f) * dp);
                c.setScaleX(0.91f);
                c.setScaleY(0.91f);
                c.setRotationX(-10.5f);
                c.setRotationY(0f);
            }
        }
        if (subTagsRows != null) {
            for (View r : subTagsRows) {
                if (r == null) continue;
                r.animate().cancel();
                r.setAlpha(0f);
                r.setTranslationY(10f * dp);
            }
        }
        if (subCtas != null) {
            for (View cta : subCtas) {
                if (cta == null) continue;
                cta.animate().cancel();
                cta.setAlpha(0f);
                cta.setTranslationY(12f * dp);
                cta.setScaleX(0.96f);
                cta.setScaleY(0.96f);
            }
        }
    }

    /**
     * 执行开始页全链路 3D 弹簧级联入场编排（接力开屏或无开屏直入均可调用）。
     */
    public void playEntranceChoreography(
            View topBar, View logo, View brand, View verPill,
            View header, View heroTitle, View subtitle,
            View[] cards, View[] subTagsRows, View[] subCtas,
            LiquidGlassHost glassHost, boolean fromSplash) {
        isEntranceRunning = true;
        long baseOffset = fromSplash ? 0L : 20L;

        // 1. 顶部液态玻璃导航栏弹性降落
        if (topBar != null) {
            topBar.animate()
                    .alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setStartDelay(baseOffset)
                    .setDuration(520L)
                    .setInterpolator(barSpring)
                    .start();
        }
        if (logo != null) {
            logo.animate()
                    .alpha(1f).scaleX(1f).scaleY(1f).rotation(0f)
                    .setStartDelay(baseOffset + 65L)
                    .setDuration(460L)
                    .setInterpolator(barSpring)
                    .start();
        }
        if (brand != null) {
            brand.animate()
                    .alpha(1f).translationX(0f)
                    .setStartDelay(baseOffset + 100L)
                    .setDuration(360L)
                    .setInterpolator(new DecelerateInterpolator(2.2f))
                    .start();
        }
        if (verPill != null) {
            verPill.animate()
                    .alpha(1f).scaleX(1f).scaleY(1f)
                    .setStartDelay(baseOffset + 135L)
                    .setDuration(400L)
                    .setInterpolator(barSpring)
                    .start();
        }

        // 2. 主副标题分层轻盈浮现
        if (heroTitle != null) {
            heroTitle.animate()
                    .alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setStartDelay(baseOffset + 35L)
                    .setDuration(420L)
                    .setInterpolator(new DecelerateInterpolator(2.4f))
                    .start();
        }
        if (subtitle != null) {
            subtitle.animate()
                    .alpha(1f).translationY(0f)
                    .setStartDelay(baseOffset + 85L)
                    .setDuration(400L)
                    .setInterpolator(new DecelerateInterpolator(2.2f))
                    .start();
        }

        // 3. 四张卡片 3D 空间弹簧级联 + 入场斜向玻璃扫光 + 内部视差微定型
        long lastCardEndMs = baseOffset + 620L;
        if (cards != null) {
            for (int i = 0; i < cards.length; i++) {
                final View card = cards[i];
                if (card == null) continue;
                final int idx = i;
                long delay = baseOffset + 75L + i * 78L;
                long dur = 620L;
                lastCardEndMs = Math.max(lastCardEndMs, delay + dur);

                card.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .rotationX(0f)
                        .setStartDelay(delay)
                        .setDuration(dur)
                        .setInterpolator(cardSpring)
                        .setUpdateListener(idx == 0 && glassHost != null ? new ValueAnimator.AnimatorUpdateListener() {
                            private long lastCapMs = 0L;
                            @Override
                            public void onAnimationUpdate(ValueAnimator a) {
                                long now = android.os.SystemClock.uptimeMillis();
                                if (now - lastCapMs >= 33L) {
                                    lastCapMs = now;
                                    glassHost.requestCapture();
                                }
                            }
                        } : null)
                        .start();

                // 卡片到位瞬间扫过一道斜向影棚玻璃光带
                triggerCardSheen(card, delay + 210L, 620L, idx == 0 ? 1.0f : 0.82f);

                // 卡片内小标签行微视差跟进
                if (subTagsRows != null && idx < subTagsRows.length && subTagsRows[idx] != null) {
                    subTagsRows[idx].animate()
                            .alpha(1f).translationY(0f)
                            .setStartDelay(delay + 95L)
                            .setDuration(360L)
                            .setInterpolator(new DecelerateInterpolator(2.2f))
                            .start();
                }

                // 卡片底部 CTA 按钮微视差跟进
                if (subCtas != null && idx < subCtas.length && subCtas[idx] != null) {
                    subCtas[idx].animate()
                            .alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                            .setStartDelay(delay + 125L)
                            .setDuration(420L)
                            .setInterpolator(barSpring)
                            .start();
                }
            }
        }

        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(() -> {
            isEntranceRunning = false;
            if (glassHost != null) glassHost.requestCapture();
        }, lastCardEndMs + 40L);
    }

    /**
     * 绑定滚动惯性 3D 景深物理与顶栏/标题微视差（不覆盖 LiquidGlassHost 的 OnScrollChangeListener）。
     */
    public void attachScrollDepthPhysics(ScrollView scrollView, View header, View topGlassBar) {
        if (scrollView == null) return;
        detachScrollListener();
        this.boundScroll = scrollView;
        this.lastScrollY = scrollView.getScrollY();

        scrollSettleRunnable = () -> {
            smoothVelocity = 0f;
            if (isEntranceRunning) return;
            for (View card : trackedCards) {
                if (card == null || Boolean.TRUE.equals(pressedCards.get(card))) continue;
                if (Math.abs(card.getRotationX()) > 0.05f) {
                    card.animate().cancel();
                    card.animate()
                            .rotationX(0f)
                            .setDuration(360L)
                            .setInterpolator(releaseSpring)
                            .start();
                }
            }
        };

        scrollListener = () -> {
            if (boundScroll == null) return;
            int sy = boundScroll.getScrollY();
            int dy = sy - lastScrollY;
            lastScrollY = sy;

            // 1. 标题区随上滑产生柔和景深退让
            if (header != null && !isEntranceRunning) {
                float p = Math.max(0f, Math.min(1f, sy / (76f * dp)));
                header.setAlpha(1f - p * 0.72f);
                header.setTranslationY(sy * 0.22f);
            }

            // 2. 顶部悬浮液态玻璃条随滚动轻微收敛，增强悬浮感
            if (topGlassBar != null && !isEntranceRunning) {
                float p = Math.max(0f, Math.min(1f, sy / (96f * dp)));
                float s = 1f - p * 0.014f;
                topGlassBar.setScaleX(s);
                topGlassBar.setScaleY(s);
            }

            // 保留卡片 3D 倾角完全由按压与入场独占，避免滚动微小位移抢占或干扰卡片按压倾斜
        };
        scrollView.getViewTreeObserver().addOnScrollChangedListener(scrollListener);
    }

    /**
     * 更新服务状态徽章的运行中呼吸微光动效（运行中轻柔呼吸，未启动完全静止省电）。
     */
    public void setBadgeRunningPulse(TextView badge, boolean running) {
        if (badge == null) return;
        ValueAnimator existing = badgePulseAnims.get(badge);
        if (!running) {
            if (existing != null) {
                existing.cancel();
                badgePulseAnims.remove(badge);
            }
            badge.setAlpha(1f);
            badge.setScaleX(1f);
            badge.setScaleY(1f);
            return;
        }
        if (existing != null && existing.isRunning()) return;

        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(2400L);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setRepeatMode(ValueAnimator.REVERSE);
        anim.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            // 平滑正弦呼吸曲线
            float ease = (float) (0.5 - 0.5 * Math.cos(t * Math.PI));
            badge.setAlpha(0.84f + 0.16f * ease);
            float s = 1f + 0.028f * ease;
            badge.setScaleX(s);
            badge.setScaleY(s);
        });
        badgePulseAnims.put(badge, anim);
        if (!isPaused) anim.start();
    }

    public void onPause() {
        isPaused = true;
        for (ValueAnimator a : badgePulseAnims.values()) {
            if (a != null && a.isRunning()) a.pause();
        }
    }

    public void onResume() {
        isPaused = false;
        for (ValueAnimator a : badgePulseAnims.values()) {
            if (a != null) {
                if (a.isPaused()) a.resume();
                else if (!a.isRunning()) a.start();
            }
        }
    }

    public void release() {
        handler.removeCallbacksAndMessages(null);
        detachScrollListener();
        for (CardGlassFxOverlay fx : overlays.values()) {
            if (fx != null) fx.cancelAnimations();
        }
        overlays.clear();
        for (ValueAnimator a : badgePulseAnims.values()) {
            if (a != null) a.cancel();
        }
        badgePulseAnims.clear();
        for (ValueAnimator a : pressFollowerAnims.values()) {
            if (a != null) a.cancel();
        }
        pressFollowerAnims.clear();
        trackedCards.clear();
        pressedCards.clear();
    }

    private void detachScrollListener() {
        if (boundScroll != null && scrollListener != null) {
            try {
                ViewTreeObserver vto = boundScroll.getViewTreeObserver();
                if (vto != null && vto.isAlive()) {
                    vto.removeOnScrollChangedListener(scrollListener);
                }
            } catch (Throwable ignored) {}
        }
        boundScroll = null;
        scrollListener = null;
    }

    private void enableUnclippedAncestors(View v) {
        ViewParent p = v.getParent();
        for (int depth = 0; depth < 3 && p instanceof ViewGroup; depth++) {
            ((ViewGroup) p).setClipChildren(false);
            ((ViewGroup) p).setClipToPadding(false);
            p = p.getParent();
        }
    }
}
