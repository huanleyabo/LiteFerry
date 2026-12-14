package com.liteferry.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.os.Build;
import android.util.AttributeSet;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * GPU 硬件加速背景录制容器（对标 Kyant0/AndroidLiquidGlass 的 LayerBackdrop）：
 * - API 31+ 下直接将完整背景与滚动内容录制到单个 GPU RenderNode，零 CPU Bitmap 拷贝
 * - 显式 setWillNotDraw(false) 确保滚动时每帧稳定更新背景 DisplayList
 */
public class BackdropContainer extends FrameLayout {

    private RenderNode backdropNode;
    private boolean glassActive = true;
    private final List<LiquidGlassView> observers = new ArrayList<>();

    public BackdropContainer(Context context) {
        super(context);
        setWillNotDraw(false);
    }

    public BackdropContainer(Context context, AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(false);
    }

    public BackdropContainer(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setWillNotDraw(false);
    }

    public void registerGlassView(LiquidGlassView gv) {
        if (gv != null && !observers.contains(gv)) {
            observers.add(gv);
        }
    }

    public void unregisterAll() {
        observers.clear();
    }

    public void setGlassActive(boolean active) {
        if (this.glassActive != active) {
            this.glassActive = active;
            if (!active && Build.VERSION.SDK_INT >= 29 && backdropNode != null) {
                backdropNode.discardDisplayList();
            }
            invalidate();
        }
    }

    public RenderNode getBackdropNode() {
        return backdropNode;
    }

    @Override
    public void draw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated()
                && glassActive && !observers.isEmpty() && w > 0 && h > 0) {
            if (backdropNode == null) {
                backdropNode = new RenderNode("LiteFerryBackdrop");
            }
            backdropNode.setPosition(0, 0, w, h);
            RecordingCanvas rc = backdropNode.beginRecording(w, h);
            try {
                super.draw(rc);
            } finally {
                backdropNode.endRecording();
            }
            canvas.drawRenderNode(backdropNode);
            for (int i = 0; i < observers.size(); i++) {
                LiquidGlassView gv = observers.get(i);
                if (gv != null && gv.getVisibility() == VISIBLE) {
                    gv.invalidate();
                }
            }
        } else {
            super.draw(canvas);
        }
    }

    public void trimMemory() {
        if (Build.VERSION.SDK_INT >= 29 && backdropNode != null) {
            backdropNode.discardDisplayList();
        }
    }

    public void release() {
        observers.clear();
        if (Build.VERSION.SDK_INT >= 29 && backdropNode != null) {
            backdropNode.discardDisplayList();
            backdropNode = null;
        }
    }
}
