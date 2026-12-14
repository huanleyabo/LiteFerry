package com.liteferry.app;

import android.content.Context;
import android.util.AttributeSet;

/** 兼容层：将旧引用无缝委托到顶层 GlassSwitch */
public class LiquidGlassControls {

    public interface OnCheckedChangeListener extends com.liteferry.app.GlassSwitch.OnCheckedChangeListener {
        void onChanged(boolean checked);
    }

    public static class GlassSwitch extends com.liteferry.app.GlassSwitch {
        public GlassSwitch(Context ctx) {
            super(ctx);
        }

        public GlassSwitch(Context ctx, AttributeSet attrs) {
            super(ctx, attrs);
        }

        public GlassSwitch(Context ctx, boolean initial, int accent, OnCheckedChangeListener l) {
            super(ctx, initial, accent, l != null ? l::onChanged : null);
        }
    }
}
