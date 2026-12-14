package com.liteferry.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.Outline;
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
 * 统一管理子页面「系统原生预测性返回跟手 + 页面内 1:1 跟手右滑」双通道交互：
 * 1. 页面默认保持不透明（AppTheme），且在根状态注销 OnBackInvokedCallback，
 *    将左右贴边手势完整交给 Android 系统原生跨页面预测性返回（TYPE_CROSS_ACTIVITY），实现真正的系统返回手势跟手；
 *    同时 LauncherActivity 在 onStart() 即刻恢复渲染，确保系统跟手返回时底层主页实时可见、绝不白屏。
 * 2. 在页面内部区域向右拖动时，触发第一帧立刻给出清脆触觉震动（GESTURE_START），
 *    并在 Android 11+ 动态开启 activity.setTranslucent(true) 实时露出底层主页，实现 1:1 逐像素跟手拖拽；
 *    若松手取消回弹，则自动恢复 setTranslucent(false)，不影响后续系统原生返回手势。
 */
public final class PredictiveBackHelper {

    public interface CanSwipeBack {
        boolean allow();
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
    private boolean thresholdHapticFired = false;
    private boolean dynamicTranslucentActive = false;
    private Drawable savedWindowBg = null;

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

    public static void finishWithPop(Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        if (decor != null) triggerHaptic(decor, true);
        activity.finish();
        activity.overridePendingTransition(R.anim.page_pop_enter, R.anim.page_pop_exit);
    }

    /**
     * API 33+ 动态同步系统返回拦截：
     * - shouldIntercept=true（如 WebView 可返回上一页、或处于多选模式）：注册回调拦截。
     * - shouldIntercept=false（处于页面根节点）：注销回调，交还给系统原生预测性返回跟手动画！
     */
    public void syncSystemBackIntercept(boolean shouldIntercept, final Runnable onBackAction) {
        this.interceptAction = onBackAction;
        if (Build.VERSION.SDK_INT < 33) return;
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
        restoreOpaqueWindow();
        recycleVelocity();
    }

    /**
     * 在 Activity.dispatchTouchEvent 中调用；返回 true 表示事件已被页面内 1:1 跟手右滑消费。
     */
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
                thresholdHapticFired = false;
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
                        thresholdHapticFired = false;
                        triggerHaptic(content, true);
                        enableDynamicTranslucent();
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

    private void enableDynamicTranslucent() {
        if (dynamicTranslucentActive || Build.VERSION.SDK_INT < 30) return;
        try {
            if (activity.getWindow() != null) {
                savedWindowBg = activity.getWindow().getDecorView().getBackground();
                activity.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            }
            activity.setTranslucent(true);
            dynamicTranslucentActive = true;
        } catch (Throwable ignored) {
        }
    }

    private void restoreOpaqueWindow() {
        if (!dynamicTranslucentActive || Build.VERSION.SDK_INT < 30) return;
        try {
            activity.setTranslucent(false);
            if (activity.getWindow() != null && savedWindowBg != null) {
                activity.getWindow().setBackgroundDrawable(savedWindowBg);
            }
        } catch (Throwable ignored) {
        }
        savedWindowBg = null;
        dynamicTranslucentActive = false;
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
    }

    private void animateFinish(View content, float targetX) {
        finishing = true;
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
                        activity.finish();
                        activity.overridePendingTransition(0, 0);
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
                        restoreOpaqueWindow();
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
