package com.liteferry.app.plugin;

import android.graphics.Color;

import org.json.JSONObject;

/**
 * 插件主页卡片尺寸与视觉样式规格（v6.1）。
 * 支持内置核心插件与外部 .lfp 插件统一自定义尺寸、材质、强调色、圆角与可见性。
 */
public class PluginCardSpec {

    public enum Span {
        SPAN_1X1("1x1", "1×1 紧凑方卡"),
        SPAN_2X1("2x1", "2×1 宽幅横卡"),
        SPAN_2X2("2x2", "2×2 完整主卡");

        public final String key;
        public final String label;

        Span(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public static Span fromKey(String key, Span fallback) {
            if (key == null) return fallback;
            String norm = key.trim().toLowerCase();
            for (Span s : values()) {
                if (s.key.equals(norm)) return s;
            }
            return fallback;
        }
    }

    public enum SurfaceStyle {
        MATTE_SOLID("matte_solid", "磨砂纯色"),
        DARK_HERO("dark_hero", "深色主卡"),
        LIQUID_GLASS("liquid_glass", "液态玻璃"),
        ACCENT_TINT("accent_tint", "主题微光");

        public final String key;
        public final String label;

        SurfaceStyle(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public static SurfaceStyle fromKey(String key, SurfaceStyle fallback) {
            if (key == null) return fallback;
            String norm = key.trim().toLowerCase();
            for (SurfaceStyle s : values()) {
                if (s.key.equals(norm)) return s;
            }
            return fallback;
        }
    }

    public final Span span;
    public final SurfaceStyle surfaceStyle;
    public final float cornerRadiusDp;
    public final int accentColor; // 0 表示跟随全局主题强调色
    public final String badge;
    public final boolean visible;

    public PluginCardSpec(Span span, SurfaceStyle surfaceStyle, float cornerRadiusDp,
                          int accentColor, String badge, boolean visible) {
        this.span = span != null ? span : Span.SPAN_2X1;
        this.surfaceStyle = surfaceStyle != null ? surfaceStyle : SurfaceStyle.MATTE_SOLID;
        this.cornerRadiusDp = cornerRadiusDp >= 8f && cornerRadiusDp <= 36f ? cornerRadiusDp : 22f;
        this.accentColor = accentColor;
        this.badge = badge != null ? badge : "";
        this.visible = visible;
    }

    public PluginCardSpec withOverrides(Span newSpan, SurfaceStyle newStyle, Boolean newVisible,
                                        Integer newAccent, Float newRadiusDp) {
        return new PluginCardSpec(
                newSpan != null ? newSpan : this.span,
                newStyle != null ? newStyle : this.surfaceStyle,
                newRadiusDp != null ? newRadiusDp : this.cornerRadiusDp,
                newAccent != null ? newAccent : this.accentColor,
                this.badge,
                newVisible != null ? newVisible : this.visible
        );
    }

    public static PluginCardSpec fromJson(JSONObject obj, PluginCardSpec fallback) {
        if (obj == null) return fallback;
        Span span = Span.fromKey(obj.optString("span", null), fallback.span);
        SurfaceStyle style = SurfaceStyle.fromKey(obj.optString("surfaceStyle", null), fallback.surfaceStyle);
        float radius = (float) obj.optDouble("cornerRadiusDp", fallback.cornerRadiusDp);
        int accent = parseColorSafe(obj.optString("accentColor", null), fallback.accentColor);
        String badge = obj.optString("badge", fallback.badge);
        boolean vis = obj.optBoolean("visible", fallback.visible);
        return new PluginCardSpec(span, style, radius, accent, badge, vis);
    }

    public static int parseColorSafe(String hex, int fallback) {
        if (hex == null || hex.trim().isEmpty()) return fallback;
        try {
            return Color.parseColor(hex.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    public String describeCompact() {
        return span.label + " · " + surfaceStyle.label + " · " + ((int) cornerRadiusDp) + "dp" + (visible ? "" : " · 已隐藏");
    }
}
