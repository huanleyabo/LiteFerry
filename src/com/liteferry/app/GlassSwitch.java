package com.liteferry.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/**
 * 顶层独立类液态玻璃珠开关（支持 XML 直接 <com.liteferry.app.GlassSwitch/> 加载，零内部类 InflateException）：
 * - 轻磨砂内凹轨道 + 液态玻璃珠滑块
 * - 支持点击与跟手拖拽、折射放大、微弱色散彩边与弹簧回弹
 */
public class GlassSwitch extends View {

    public interface OnCheckedChangeListener {
        void onChanged(boolean checked);
    }

    private boolean checked = false;
    private float frac = 0f;
    private float pressProgress = 0f;
    private float dragVelocityStretch = 0f;
    private boolean isDragging = false;
    private float downX = 0f;
    private float downFrac = 0f;

    private int accentColor = 0xFF2563EB;
    private boolean darkMode = false;
    private ValueAnimator slideAnim;
    private ValueAnimator pressAnim;
    private OnCheckedChangeListener listener;

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chromaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint specPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF subRect = new RectF();

    public GlassSwitch(Context ctx) {
        super(ctx);
        initCommon(ctx, false, ThemeManager.getPalette(ctx).accent, null);
    }

    public GlassSwitch(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        initCommon(ctx, false, ThemeManager.getPalette(ctx).accent, null);
    }

    public GlassSwitch(Context ctx, AttributeSet attrs, int defStyleAttr) {
        super(ctx, attrs, defStyleAttr);
        initCommon(ctx, false, ThemeManager.getPalette(ctx).accent, null);
    }

    public GlassSwitch(Context ctx, boolean initial, int accent, OnCheckedChangeListener l) {
        super(ctx);
        initCommon(ctx, initial, accent, l);
    }

    private void initCommon(Context ctx, boolean initial, int accent, OnCheckedChangeListener l) {
        this.checked = initial;
        this.frac = initial ? 1f : 0f;
        this.accentColor = accent;
        this.darkMode = ThemeManager.getPalette(ctx).isDark;
        this.listener = l;
        trackRimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStyle(Paint.Style.STROKE);
        chromaPaint.setStyle(Paint.Style.STROKE);
        setClickable(true);
    }

    public boolean isChecked() {
        return checked;
    }

    public void setChecked(boolean target) {
        if (slideAnim != null) slideAnim.cancel();
        this.checked = target;
        this.frac = target ? 1f : 0f;
        this.dragVelocityStretch = 0f;
        invalidate();
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener l) {
        this.listener = l;
    }

    public void setThemeColors(int accent, boolean isDark) {
        this.accentColor = accent;
        this.darkMode = isDark;
        invalidate();
    }

    public void setCheckedAnimated(boolean target, boolean notify) {
        boolean changed = (this.checked != target);
        this.checked = target;
        if (slideAnim != null) slideAnim.cancel();
        final float start = frac;
        final float end = checked ? 1f : 0f;
        slideAnim = ValueAnimator.ofFloat(start, end);
        slideAnim.setDuration(290);
        slideAnim.setInterpolator(new OvershootInterpolator(1.50f));
        slideAnim.addUpdateListener(v -> {
            float prev = frac;
            frac = (Float) v.getAnimatedValue();
            dragVelocityStretch = Math.min(1f, Math.abs(frac - prev) * 14f);
            invalidate();
        });
        slideAnim.start();
        if (notify && changed && listener != null) listener.onChanged(checked);
    }

    private void animatePress(float target) {
        if (pressAnim != null) pressAnim.cancel();
        pressAnim = ValueAnimator.ofFloat(pressProgress, target);
        pressAnim.setDuration(target > pressProgress ? 130 : 250);
        pressAnim.setInterpolator(target > pressProgress
                ? new DecelerateInterpolator(2.0f)
                : new OvershootInterpolator(1.45f));
        pressAnim.addUpdateListener(a -> {
            pressProgress = (Float) a.getAnimatedValue();
            invalidate();
        });
        pressAnim.start();
    }

    @Override
    protected void onMeasure(int wSpec, int hSpec) {
        float dp = getResources().getDisplayMetrics().density;
        setMeasuredDimension((int) (56 * dp), (int) (32 * dp));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        float dp = getResources().getDisplayMetrics().density;
        if (a == MotionEvent.ACTION_DOWN) {
            downX = e.getX();
            downFrac = frac;
            isDragging = false;
            animatePress(1f);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        } else if (a == MotionEvent.ACTION_MOVE) {
            float dx = e.getX() - downX;
            if (!isDragging && Math.abs(dx) > 4f * dp) {
                isDragging = true;
            }
            if (isDragging) {
                float travel = Math.max(1f, getWidth() - getHeight());
                float prev = frac;
                frac = Math.max(0f, Math.min(1f, downFrac + dx / travel));
                dragVelocityStretch = Math.min(1f, Math.abs(frac - prev) * 16f);
                invalidate();
            }
            return true;
        } else if (a == MotionEvent.ACTION_UP) {
            animatePress(0f);
            dragVelocityStretch = 0f;
            if (isDragging) {
                isDragging = false;
                setCheckedAnimated(frac >= 0.5f, true);
            } else {
                setCheckedAnimated(!checked, true);
            }
            return true;
        } else if (a == MotionEvent.ACTION_CANCEL) {
            isDragging = false;
            dragVelocityStretch = 0f;
            animatePress(0f);
            setCheckedAnimated(checked, false);
            return true;
        }
        return super.onTouchEvent(e);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float dp = getResources().getDisplayMetrics().density;
        float r = h * 0.5f;

        float f = Math.max(0f, Math.min(1f, frac));
        float p = Math.max(0f, Math.min(1.2f, pressProgress));

        int offCol = darkMode ? 0xD83A3A42 : 0xD4D4D8E0;
        int onCol = (accentColor == 0xFFE4E4E7 && darkMode) ? 0xFF3B82F6 : accentColor;
        int tr = (int) (Color.red(offCol) + (Color.red(onCol) - Color.red(offCol)) * f);
        int tg = (int) (Color.green(offCol) + (Color.green(onCol) - Color.green(offCol)) * f);
        int tb = (int) (Color.blue(offCol) + (Color.blue(onCol) - Color.blue(offCol)) * f);
        int trackAlpha = (int) (Color.alpha(offCol) + (235 - Color.alpha(offCol)) * f);
        int trackTop = Color.argb(trackAlpha, Math.max(0, tr - 18), Math.max(0, tg - 18), Math.max(0, tb - 18));
        int trackBot = Color.argb(trackAlpha, Math.min(255, tr + 14), Math.min(255, tg + 14), Math.min(255, tb + 14));

        rect.set(dp, dp, w - dp, h - dp);
        trackPaint.setShader(new LinearGradient(0, dp, 0, h - dp, trackTop, trackBot, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, r, r, trackPaint);
        trackPaint.setShader(null);

        trackRimPaint.setStrokeWidth(0.9f * dp);
        trackRimPaint.setShader(new LinearGradient(0, dp, 0, h - dp,
                darkMode ? 0x2E000000 : 0x2A0F172A,
                darkMode ? 0x38FFFFFF : 0x6EFFFFFF,
                Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, r, r, trackRimPaint);
        trackRimPaint.setShader(null);

        float pad = 3.0f * dp;
        float endProximity = (float) Math.sin(f * Math.PI);
        float stretch = 0.14f * p + 0.10f * dragVelocityStretch + 0.06f * endProximity * p;
        float thumbH = (h - pad * 2f) * (1f + 0.10f * p - 0.04f * dragVelocityStretch);
        float thumbW = (h - pad * 2f) * (1.18f + stretch);
        float travel = Math.max(1f, w - pad * 2f - thumbW);
        float cx = pad + thumbW * 0.5f + travel * Math.max(-0.07f, Math.min(1.07f, frac));
        float cy = h * 0.5f;
        float halfW = thumbW * 0.5f;
        float halfH = thumbH * 0.5f;

        shadowPaint.setColor(Color.argb(Math.round(34 + 14 * p), 15, 23, 42));
        subRect.set(cx - halfW, cy - halfH + 1.4f * dp, cx + halfW, cy + halfH + 1.8f * dp);
        canvas.drawRoundRect(subRect, halfH, halfH, shadowPaint);

        subRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
        if (p > 0.08f) {
            int refractedCore = Color.argb(
                    Math.round(56 * p),
                    Math.min(255, tr + 48),
                    Math.min(255, tg + 48),
                    Math.min(255, tb + 48));
            int glassEdge = Color.argb(Math.round(218 - 60 * p), 255, 255, 255);
            int glassCenter = Color.argb(Math.round(240 - 145 * p), 255, 255, 255);
            thumbPaint.setShader(new RadialGradient(
                    cx - halfW * 0.18f, cy - halfH * 0.20f, Math.max(thumbW, thumbH) * 0.78f,
                    new int[]{glassCenter, refractedCore, glassEdge},
                    new float[]{0f, 0.58f, 1f},
                    Shader.TileMode.CLAMP));
        } else {
            thumbPaint.setShader(new LinearGradient(
                    cx - halfW * 0.5f, cy - halfH, cx + halfW * 0.5f, cy + halfH,
                    0xFFFFFFFF, darkMode ? 0xEDE8ECF4 : 0xF5F2F4F8,
                    Shader.TileMode.CLAMP));
        }
        canvas.drawRoundRect(subRect, halfH, halfH, thumbPaint);
        thumbPaint.setShader(null);

        if (p > 0.12f) {
            chromaPaint.setStrokeWidth(1.0f * dp);
            int cAlpha = Math.round(78 * p);
            chromaPaint.setShader(new LinearGradient(
                    subRect.left, cy, subRect.right, cy,
                    new int[]{Color.argb(cAlpha, 56, 189, 248), 0x00FFFFFF, Color.argb(cAlpha, 192, 132, 252)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(subRect, halfH, halfH, chromaPaint);
            chromaPaint.setShader(null);
        }

        float lightShift = (f - 0.5f) * halfW * 0.35f;
        rimPaint.setStrokeWidth((1.15f + 0.35f * p) * dp);
        rimPaint.setShader(new LinearGradient(
                subRect.left + lightShift, subRect.top,
                subRect.right + lightShift, subRect.bottom,
                new int[]{0xFAFFFFFF, 0x00FFFFFF, 0x260F172A},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(subRect, halfH, halfH, rimPaint);
        rimPaint.setShader(null);

        specPaint.setShader(new LinearGradient(
                cx, subRect.top + dp, cx, cy,
                Color.argb(Math.round(135 + 85 * p), 255, 255, 255),
                0x00FFFFFF, Shader.TileMode.CLAMP));
        float insetX = halfW * 0.24f;
        rect.set(subRect.left + insetX, subRect.top + 1.4f * dp,
                subRect.right - insetX, cy - 0.5f * dp);
        if (rect.width() > 2f && rect.height() > 1f) {
            canvas.drawRoundRect(rect, rect.height() * 0.5f, rect.height() * 0.5f, specPaint);
        }
        specPaint.setShader(null);
    }
}
