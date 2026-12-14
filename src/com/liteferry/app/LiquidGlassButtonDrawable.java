package com.liteferry.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.animation.DecelerateInterpolator;

/**
 * 轻渡 v4.1.5 高阶纯平透明平板玻璃标签渲染器：
 * - 彻底纯平：零阴影、零斜坡弧度、零立体凹凸边框
 * - 真正高透：直接透出底层黑/白卡片色彩，配 1px 均匀细边
 * - 静态中心外扩微光：从标签正中心向外极柔和衰减的静态内光，支持点击瞬时提亮闪烁反馈
 */
public class LiquidGlassButtonDrawable extends Drawable {

    public enum Style {
        PRIMARY,    // 运行态：高透翠绿平板玻璃（中心静态翠绿微光）
        SECONDARY,  // 常规态：高透中性平板玻璃
        SUBTLE,     // 轻量态：微染强调色透明平板玻璃
        HERO        // 深色卡片态：高透冷白微光平板玻璃
    }

    private final Style style;
    private final int tintColor;
    private final boolean isDark;
    private final float radiusDp;
    private final float dp;
    private final boolean glassEnabled;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private boolean pressed = false;
    private float flashProgress = 0f;
    private ValueAnimator flashAnim;

    public LiquidGlassButtonDrawable(Context ctx, Style style, int tintColor, boolean isDark, float radiusDp) {
        this.style = style;
        this.tintColor = tintColor;
        this.isDark = isDark;
        this.radiusDp = radiusDp;
        this.dp = ctx.getResources().getDisplayMetrics().density;
        this.glassEnabled = ThemeManager.isLiquidGlassEnabled(ctx);
        this.fillPaint.setStyle(Paint.Style.FILL);
        this.glowPaint.setStyle(Paint.Style.FILL);
        this.borderPaint.setStyle(Paint.Style.STROKE);
    }

    /** 点击标签时触发一次由中心向外温柔提亮回落的微光反馈 */
    public void triggerFlash() {
        if (flashAnim != null) flashAnim.cancel();
        flashAnim = ValueAnimator.ofFloat(1f, 0f);
        flashAnim.setDuration(360);
        flashAnim.setInterpolator(new DecelerateInterpolator(2.0f));
        flashAnim.addUpdateListener(a -> {
            flashProgress = (Float) a.getAnimatedValue();
            invalidateSelf();
        });
        flashAnim.start();
    }

    @Override
    public boolean isStateful() {
        return true;
    }

    @Override
    protected boolean onStateChange(int[] state) {
        boolean p = false;
        if (state != null) {
            for (int s : state) {
                if (s == android.R.attr.state_pressed) {
                    p = true;
                    break;
                }
            }
        }
        if (p != pressed) {
            pressed = p;
            invalidateSelf();
            return true;
        }
        return false;
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;

        float sw = Math.max(1f, 0.85f * dp);
        float halfSw = sw * 0.5f;
        rect.set(b.left + halfSw, b.top + halfSw, b.right - halfSw, b.bottom - halfSw);
        float r = Math.min(radiusDp * dp, Math.min(rect.width(), rect.height()) * 0.5f);

        float cx = b.exactCenterX();
        float cy = b.exactCenterY();
        float glowRad = Math.max(1f, Math.max(w, h) * 0.62f);
        float boost = (pressed ? 0.45f : 0f) + flashProgress * 0.85f;

        int tr = Color.red(tintColor);
        int tg = Color.green(tintColor);
        int tb = Color.blue(tintColor);

        if (!glassEnabled) {
            // 关闭液态玻璃时：纯粹扁平纯色胶囊（零玻璃、零内发光）
            int solidFill;
            int solidStroke = 0;
            if (style == Style.PRIMARY) {
                solidFill = tintColor;
            } else if (style == Style.HERO) {
                solidFill = 0xFF27272F;
                solidStroke = 0xFF3F3F46;
            } else if (style == Style.SUBTLE) {
                solidFill = isDark ? 0xFF25252D : Color.argb(26, tr, tg, tb);
            } else {
                solidFill = isDark ? 0xFF27272F : 0xFFF4F4F5;
                solidStroke = isDark ? 0xFF3F3F46 : 0xFFE4E4E7;
            }
            fillPaint.setColor(solidFill);
            canvas.drawRoundRect(rect, r, r, fillPaint);
            if (solidStroke != 0) {
                borderPaint.setStrokeWidth(sw);
                borderPaint.setColor(solidStroke);
                canvas.drawRoundRect(rect, r, r, borderPaint);
            }
            return;
        }

        int fillColor;
        int strokeColor;
        int glowCenterColor;

        if (style == Style.PRIMARY) {
            fillColor = Color.argb(Math.min(255, Math.round(38 + 26 * boost)), tr, tg, tb);
            strokeColor = Color.argb(Math.min(255, Math.round(38 + 32 * boost)), tr, tg, tb);
            glowCenterColor = Color.argb(Math.min(255, Math.round(48 + 56 * boost)),
                    Math.min(255, tr + 38), Math.min(255, tg + 38), Math.min(255, tb + 38));
        } else if (style == Style.HERO) {
            fillColor = Color.argb(Math.min(255, Math.round(24 + 28 * boost)), 255, 255, 255);
            strokeColor = Color.argb(Math.min(255, Math.round(24 + 28 * boost)), 255, 255, 255);
            glowCenterColor = Color.argb(Math.min(255, Math.round(34 + 54 * boost)), 255, 255, 255);
        } else if (style == Style.SUBTLE) {
            fillColor = Color.argb(Math.min(255, Math.round(24 + 24 * boost)), tr, tg, tb);
            strokeColor = Color.argb(Math.min(255, Math.round(28 + 26 * boost)), tr, tg, tb);
            glowCenterColor = Color.argb(Math.min(255, Math.round(32 + 48 * boost)), tr, tg, tb);
        } else if (isDark) {
            fillColor = Color.argb(Math.min(255, Math.round(22 + 24 * boost)), 255, 255, 255);
            strokeColor = Color.argb(Math.min(255, Math.round(22 + 24 * boost)), 255, 255, 255);
            glowCenterColor = Color.argb(Math.min(255, Math.round(30 + 48 * boost)), 255, 255, 255);
        } else {
            fillColor = Color.argb(Math.min(255, Math.round(118 + 36 * boost)), 255, 255, 255);
            strokeColor = Color.argb(Math.min(255, Math.round(14 + 16 * boost)), 15, 23, 42);
            glowCenterColor = Color.argb(Math.min(255, Math.round(26 + 44 * boost)), tr, tg, tb);
        }

        // 1. 纯平透明玻璃基底（零弧度）
        fillPaint.setColor(fillColor);
        canvas.drawRoundRect(rect, r, r, fillPaint);

        // 2. 静态中心向外漫射内光（正中心微亮，向四周平滑消散至透明）
        glowPaint.setShader(new RadialGradient(cx, cy, glowRad,
                new int[]{glowCenterColor, Color.argb(0, Color.red(glowCenterColor), Color.green(glowCenterColor), Color.blue(glowCenterColor))},
                new float[]{0f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, r, r, glowPaint);
        glowPaint.setShader(null);

        // 3. 1px 均匀纯平细边
        borderPaint.setStrokeWidth(sw);
        borderPaint.setColor(strokeColor);
        canvas.drawRoundRect(rect, r, r, borderPaint);
    }

    @Override
    public void setAlpha(int alpha) {
        fillPaint.setAlpha(alpha);
        glowPaint.setAlpha(alpha);
        borderPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        fillPaint.setColorFilter(colorFilter);
        glowPaint.setColorFilter(colorFilter);
        borderPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
