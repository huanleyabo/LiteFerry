package com.liteferry.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.AbsSeekBar;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/**
 * 统一管理全应用子页面（极速快传 / 掌上 NAS / 外网穿透 / 关于）的「系统原生预测性返回跟手 + 页面内 1:1 零闪黑右滑」：
 * 1. 页面始终保持不透明（绝不动态调用 setTranslucent(true) 触发 SurfaceFlinger 重建，彻底杜绝 1 帧黑闪）；
 *    页面内右滑时直接以跳转前截取的主页实时快照为底图并联动渐亮遮罩，丝滑露出主页，零黑帧。
 * 2. 处于页面根节点且主页在底层（!isTaskRoot()）时注销 OnBackInvokedCallback，完整保留 Android 系统原生边缘预测性返回跟手动画；
 *    若处于子状态或任务栈根部（isTaskRoot()），则自动接管并兜底拉起主页，防止误退桌面。
 */
public final class PredictiveBackHelper {

    public interface CanSwipeBack {
        boolean allow();
    }

    private static volatile Bitmap cachedLauncherSnapshot = null;

    /** 在主页跳往任意子页面前截取 0.5x 轻量化主页实时快照，供子页面内 1:1 右滑时零闪黑展示 */
    public static void captureLauncherBackdrop(Activity launcher) {
        if (launcher == null || launcher.getWindow() == null) return;
        try {
            View decor = launcher.getWindow().getDecorView();
            int w = decor.getWidth();
            int h = decor.getHeight();
            if (w <= 0 || h <= 0) return;
            int sw = Math.max(1, w / 2);
            int sh = Math.max(1, h / 2);
            Bitmap bmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.RGB_565);
            Canvas c = new Canvas(bmp);
            c.scale(0.5f, 0.5f);
            decor.draw(c);
            Bitmap old = cachedLauncherSnapshot;
            cachedLauncherSnapshot = bmp;
            if (old != null && !old.isRecycled()) {
                old.recycle();
            }
        } catch (Throwable ignored) {
        }
    }

    private static final class SnapshotBackdropDrawable extends Drawable {
        private final Bitmap bmp;
        private final int fallbackColor;
        private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint scrimPaint = new Paint();
        private float revealProgress = 0f;

        SnapshotBackdropDrawable(Bitmap bmp, int fallbackColor) {
            this.bmp = bmp;
            this.fallbackColor = fallbackColor;
            scrimPaint.setColor(Color.BLACK);
        }

        void setRevealProgress(float p) {
            this.revealProgress = Math.max(0f, Math.min(1f, p));
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (bmp != null && !bmp.isRecycled()) {
                // 轻微视差偏移 + 渐亮遮罩（iOS 级跟手质感）
                int parallax = Math.round(-(1f - revealProgress) * b.width() * 0.08f);
                canvas.save();
                canvas.translate(parallax, 0);
                canvas.drawBitmap(bmp, null, b, bmpPaint);
                canvas.restore();
                int scrimA = Math.round(42f * (1f - revealProgress));
                if (scrimA > 0) {
                    scrimPaint.setAlpha(scrimA);
                    canvas.drawRect(b, scrimPaint);
                }
            } else {
                canvas.drawColor(fallbackColor);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter colorFilter) {}
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    private final Activity activity;
    private final CanSwipeBack canSwipeBack;
    private final float density;
    private final float touchSlop;
    private final float maxCornerPx;
    private final int[] tmpLoc = new int[2];

    private boolean trackingSwipe = false;
    private boolean dragging = false;
    private boolean finishing = false;
    private Drawable savedWindowBg = null;
    private SnapshotBackdropDrawable activeBackdrop = null;

    private float downX = 0f;
    private float downY = 0f;
    private float currentCornerPx = 0f;
    private VelocityTracker velocityTracker;

    private Object registeredCallback; // OnBackInvokedCallback on API 33+
    private boolean isCallbackRegistered = false;
    private Runnable interceptAction;

    public PredictiveBackHelper(Activity activity, CanSwipeBack canSwipeBack) {
        this.activity = activity;
        this.canSwipeBack = canSwipeBack;
        this.density = activity.getResources().getDisplayMetrics().density;
        this.maxCornerPx = 28f * density;
        this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
    }

    public static void finishOrReturnHome(Activity activity, boolean withPopAnim) {
        if (activity == null || activity.isFinishing()) return;
        boolean needLaunchHome = false;
        try {
            needLaunchHome = activity.isTaskRoot();
        } catch (Throwable ignored) {
        }
        if (needLaunchHome) {
            try {
                Intent home = new Intent(activity, LauncherActivity.class);
                home.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                activity.startActivity(home);
            } catch (Throwable ignored) {
            }
        }
        activity.finish();
        if (withPopAnim) {
            activity.overridePendingTransition(R.anim.page_pop_enter, R.anim.page_pop_exit);
        } else {
            activity.overridePendingTransition(0, 0);
        }
    }

    public static void finishWithPop(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        if (decor != null) triggerHaptic(decor, true);
        finishOrReturnHome(activity, true);
    }

    /**
     * API 33+ 动态同步系统返回拦截：
     * - 当页面存在子状态（多选 / 子目录 / WebView 可后退）或 isTaskRoot() 为 true 时注册回调拦截；
     * - 正常位于子页面根节点且底层有主页时注销回调，100% 交还系统原生边缘预测性返回跟手动画！
     */
    public void syncSystemBackIntercept(boolean subStateIntercept, final Runnable onBackAction) {
        this.interceptAction = onBackAction;
        if (Build.VERSION.SDK_INT < 33) return;
        boolean shouldIntercept = subStateIntercept;
        try {
            if (activity.isTaskRoot()) shouldIntercept = true;
        } catch (Throwable ignored) {
        }
        try {
            OnBackInvokedDispatcher dispatcher = activity.getOnBackInvokedDispatcher();
            if (shouldIntercept && !isCallbackRegistered) {
                OnBackInvokedCallback cb = () -> {
                    if (interceptAction != null) interceptAction.run();
                };
                dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
                registeredCallback = cb;
                isCallbackRegistered = true;
            } else if (!shouldIntercept && isCallbackRegistered && registeredCallback != null) {
                dispatcher.unregisterOnBackInvokedCallback((OnBackInvokedCallback) registeredCallback);
                registeredCallback = null;
                isCallbackRegistered = false;
            }
        } catch (Throwable ignored) {
        }
    }

    public void cleanup() {
        syncSystemBackIntercept(false, null);
        restoreWindowBg();
        recycleVelocity();
    }

    public boolean onDispatchTouchEvent(MotionEvent ev) {
        if (finishing || ev == null) return false;
        View content = activity.findViewById(android.R.id.content);
        if (content == null) return false;

        int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getRawX();
                downY = ev.getRawY();
                dragging = false;
                boolean allowed = (canSwipeBack == null || canSwipeBack.allow());
                trackingSwipe = allowed && !isTouchOnExcludedView(content, downX, downY);
                if (trackingSwipe) {
                    recycleVelocity();
                    velocityTracker = VelocityTracker.obtain();
                    velocityTracker.addMovement(ev);
                }
                return false;

            case MotionEvent.ACTION_POINTER_DOWN:
                if (trackingSwipe && !dragging) {
                    trackingSwipe = false;
                    recycleVelocity();
                }
                return false;

            case MotionEvent.ACTION_MOVE:
                if (!trackingSwipe) return false;
                if (velocityTracker != null) velocityTracker.addMovement(ev);
                float dx = ev.getRawX() - downX;
                float dy = ev.getRawY() - downY;

                if (!dragging) {
                    if (dx > touchSlop && dx > Math.abs(dy) * 1.45f) {
                        dragging = true;
                        triggerHaptic(content, true);
                        installSnapshotBackdrop();
                        content.animate().cancel();
                        ensureCornerProvider(content);
                        MotionEvent cancel = MotionEvent.obtain(ev);
                        cancel.setAction(MotionEvent.ACTION_CANCEL);
                        content.dispatchTouchEvent(cancel);
                        cancel.recycle();
                    } else if (Math.abs(dy) > touchSlop * 1.15f || dx < -touchSlop) {
                        trackingSwipe = false;
                        recycleVelocity();
                        return false;
                    }
                }

                if (dragging) {
                    float w = Math.max(1f, content.getWidth());
                    float clampedDx = Math.max(0f, dx);
                    float progress = Math.min(1f, clampedDx / w);
                    applyProgress(content, clampedDx, progress);
                    return true;
                }
                return false;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!trackingSwipe) return false;
                trackingSwipe = false;
                if (!dragging) {
                    recycleVelocity();
                    return false;
                }
                dragging = false;
                float vx = 0f;
                if (velocityTracker != null) {
                    velocityTracker.computeCurrentVelocity(1000);
                    vx = velocityTracker.getXVelocity();
                    recycleVelocity();
                }
                float w = Math.max(1f, content.getWidth());
                float curDx = Math.max(0f, ev.getRawX() - downX);
                boolean shouldFinish = action == MotionEvent.ACTION_UP
                        && (curDx > w * 0.25f || (vx > 800f && curDx > w * 0.06f));
                if (shouldFinish) {
                    animateFinish(content, w);
                } else {
                    animateCancel(content);
                }
                return true;
        }
        return false;
    }

    private static void triggerHaptic(View v, boolean isStart) {
        if (v == null) return;
        try {
            int code;
            if (Build.VERSION.SDK_INT >= 30) {
                code = isStart ? HapticFeedbackConstants.GESTURE_START : HapticFeedbackConstants.CONFIRM;
            } else {
                code = isStart ? HapticFeedbackConstants.VIRTUAL_KEY : HapticFeedbackConstants.CLOCK_TICK;
            }
            v.performHapticFeedback(code, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        } catch (Throwable ignored) {
        }
    }

    private void installSnapshotBackdrop() {
        if (activeBackdrop != null || activity.getWindow() == null) return;
        try {
            savedWindowBg = activity.getWindow().getDecorView().getBackground();
            ThemeManager.Palette p = ThemeManager.getPalette(activity);
            activeBackdrop = new SnapshotBackdropDrawable(cachedLauncherSnapshot, p.bg);
            activity.getWindow().setBackgroundDrawable(activeBackdrop);
        } catch (Throwable ignored) {
        }
    }

    private void restoreWindowBg() {
        if (activeBackdrop == null) return;
        try {
            if (activity.getWindow() != null) {
                if (savedWindowBg != null) {
                    activity.getWindow().setBackgroundDrawable(savedWindowBg);
                } else {
                    activity.getWindow().setBackgroundDrawable(new ColorDrawable(ThemeManager.getPalette(activity).bg));
                }
            }
        } catch (Throwable ignored) {
        }
        savedWindowBg = null;
        activeBackdrop = null;
    }

    private boolean isTouchOnExcludedView(View view, float rawX, float rawY) {
        if (view == null || view.getVisibility() != View.VISIBLE) return false;
        view.getLocationOnScreen(tmpLoc);
        int l = tmpLoc[0];
        int t = tmpLoc[1];
        if (rawX < l || rawX > l + view.getWidth() || rawY < t || rawY > t + view.getHeight()) {
            return false;
        }
        if (view instanceof LiquidGlassView || view instanceof GlassSwitch || view instanceof AbsSeekBar) {
            return true;
        }
        if (view.canScrollHorizontally(-1)) {
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                if (isTouchOnExcludedView(vg.getChildAt(i), rawX, rawY)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void ensureCornerProvider(View content) {
        if (Boolean.TRUE.equals(content.getTag(R.id.tag_swipe_outline))) return;
        content.setTag(R.id.tag_swipe_outline, Boolean.TRUE);
        content.setClipToOutline(true);
        content.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), currentCornerPx);
            }
        });
    }

    private void applyProgress(View content, float dx, float progress) {
        content.setTranslationX(dx);
        float scale = 1f - 0.055f * progress;
        content.setScaleX(scale);
        content.setScaleY(scale);
        content.setElevation(24f * (1f - progress * 0.5f));
        currentCornerPx = maxCornerPx * Math.min(1f, progress * 2.4f);
        content.invalidateOutline();
        if (activeBackdrop != null) {
            activeBackdrop.setRevealProgress(progress);
        }
    }

    private void animateFinish(View content, float targetX) {
        finishing = true;
        if (activeBackdrop != null) activeBackdrop.setRevealProgress(1f);
        content.animate()
                .translationX(targetX)
                .translationY(0f)
                .scaleX(0.90f)
                .scaleY(0.90f)
                .alpha(0.94f)
                .setDuration(175)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        content.animate().setListener(null);
                        finishOrReturnHome(activity, false);
                    }
                })
                .start();
    }

    private void animateCancel(View content) {
        content.animate()
                .translationX(0f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(200)
                .setInterpolator(new DecelerateInterpolator(2.0f))
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        content.animate().setListener(null);
                        currentCornerPx = 0f;
                        content.invalidateOutline();
                        restoreWindowBg();
                    }
                })
                .start();
    }

    private void recycleVelocity() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }
}
