package com.liteferry.app;

import android.content.Context;
import android.view.View;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;

/**
 * 轻渡 v7.0 液态玻璃宿主控制器：
 * - 将 BackdropContainer（GPU RenderNode 背景录制器）与悬浮 LiquidGlassView 绑定
 * - 滚动时直接触发 BackdropContainer 硬件重绘，零 CPU 截屏延迟，全帧率同步折射
 */
public class LiquidGlassHost {

    private final Context context;
    private final BackdropContainer backdropContainer;
    private final List<LiquidGlassView> glassViews = new ArrayList<>();

    public LiquidGlassHost(Context context, View backdropView, LiquidGlassView... views) {
        this.context = context;
        this.backdropContainer = (backdropView instanceof BackdropContainer)
                ? (BackdropContainer) backdropView : null;
        if (views != null) {
            for (LiquidGlassView v : views) {
                if (v != null) {
                    glassViews.add(v);
                    v.setBackdropContainer(this.backdropContainer);
                    if (this.backdropContainer != null) {
                        this.backdropContainer.registerGlassView(v);
                    }
                }
            }
        }
    }

    public void attachScrollView(ScrollView sv) {
        if (sv == null) return;
        sv.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (scrollX != oldScrollX || scrollY != oldScrollY) requestCapture();
        });
    }

    public void applyThemeToControls() {
        boolean enabled = ThemeManager.isLiquidGlassEnabled(context);
        int style = ThemeManager.getGlassStyle(context);
        ThemeManager.Palette p = ThemeManager.getPalette(context);
        if (backdropContainer != null) {
            backdropContainer.setGlassActive(enabled);
        }
        for (LiquidGlassView gv : glassViews) {
            gv.setGlassEnabled(enabled);
            gv.setGlassStyle(style);
            gv.setThemeColors(p.isDark, p.card, p.cardBorder, p.accent);
            gv.setCanvasBgColor(p.bg);
        }
        requestCapture();
    }

    public void requestCapture() {
        if (backdropContainer != null && ThemeManager.isLiquidGlassEnabled(context)) {
            backdropContainer.invalidate();
        } else {
            for (LiquidGlassView gv : glassViews) {
                gv.invalidate();
            }
        }
    }

    public void onResume() {
        applyThemeToControls();
    }

    public void onPause() {
        // 退入后台或跳转子页时释放离屏 GPU DisplayList，降低显存与内存占用
        for (LiquidGlassView gv : glassViews) {
            gv.trimMemory();
        }
        if (backdropContainer != null) {
            backdropContainer.trimMemory();
        }
    }

    public void release() {
        for (LiquidGlassView gv : glassViews) {
            gv.release();
        }
        if (backdropContainer != null) {
            backdropContainer.release();
        }
        glassViews.clear();
    }
}
