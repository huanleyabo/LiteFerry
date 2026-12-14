package com.liteferry.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 统一生成并导出设计感十足的「轻渡可分享二维码卡片」PNG（1080×1420），
 * 支持一键保存到系统相册（Pictures/LiteFerry）与直接调用系统分享面板发送给微信/QQ/好友。
 */
public final class QrShareCardExporter {

    private QrShareCardExporter() {}

    public static Bitmap renderShareCard(Context ctx, String badge, String title, String url, String hint, int accentColor) {
        final int W = 1080;
        final int H = 1420;
        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);

        // 1. Warm stone canvas + architectural grid
        c.drawColor(Color.parseColor("#F5F5F4"));
        Paint gridP = new Paint(Paint.ANTI_ALIAS_FLAG);
        gridP.setColor(Color.parseColor("#EAEAE7"));
        gridP.setStrokeWidth(2f);
        for (int x = 0; x <= W; x += 90) c.drawLine(x, 0, x, H, gridP);
        for (int y = 0; y <= H; y += 90) c.drawLine(0, y, W, y, gridP);

        // Top accent stripe
        Paint accentP = new Paint(Paint.ANTI_ALIAS_FLAG);
        accentP.setColor(accentColor);
        c.drawRect(0, 0, W, 14, accentP);

        // 2. Main white card with soft border
        RectF cardRect = new RectF(72, 86, W - 72, H - 118);
        Paint shadowP = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadowP.setColor(Color.argb(18, 17, 17, 19));
        c.drawRoundRect(new RectF(76, 98, W - 68, H - 106), 44, 44, shadowP);

        Paint cardP = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardP.setColor(Color.WHITE);
        c.drawRoundRect(cardRect, 44, 44, cardP);

        Paint borderP = new Paint(Paint.ANTI_ALIAS_FLAG);
        borderP.setStyle(Paint.Style.STROKE);
        borderP.setStrokeWidth(3f);
        borderP.setColor(Color.parseColor("#E4E4E7"));
        c.drawRoundRect(cardRect, 44, 44, borderP);

        // 3. Header: App Icon + Brand + Category Pill
        float headY = 146f;
        try {
            Drawable iconDr = ctx.getResources().getDrawable(R.drawable.ic_launcher, ctx.getTheme());
            if (iconDr != null) {
                int icSz = 92;
                int ix = 132;
                int iy = (int) headY;
                Paint icFrame = new Paint(Paint.ANTI_ALIAS_FLAG);
                icFrame.setColor(Color.parseColor("#F4F4F5"));
                c.drawRoundRect(new RectF(ix - 6, iy - 6, ix + icSz + 6, iy + icSz + 6), 24, 24, icFrame);
                iconDr.setBounds(ix, iy, ix + icSz, iy + icSz);
                iconDr.draw(c);
            }
        } catch (Throwable ignored) {
        }

        Paint brandP = new Paint(Paint.ANTI_ALIAS_FLAG);
        brandP.setColor(Color.parseColor("#111113"));
        brandP.setTextSize(46f);
        brandP.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        c.drawText("轻渡 LiteFerry", 252f, headY + 42f, brandP);

        Paint subBrandP = new Paint(Paint.ANTI_ALIAS_FLAG);
        subBrandP.setColor(Color.parseColor("#71717A"));
        subBrandP.setTextSize(26f);
        c.drawText(title != null ? title : "扫码直连访问", 252f, headY + 82f, subBrandP);

        // Category badge pill on top right
        if (badge != null && !badge.isEmpty()) {
            Paint badgeTextP = new Paint(Paint.ANTI_ALIAS_FLAG);
            badgeTextP.setColor(accentColor);
            badgeTextP.setTextSize(26f);
            badgeTextP.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            float tw = badgeTextP.measureText(badge);
            float pw = tw + 44f;
            float ph = 52f;
            float px = W - 132f - pw;
            float py = headY + 18f;
            Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
            pillBg.setColor(Color.argb(26, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));
            c.drawRoundRect(new RectF(px, py, px + pw, py + ph), ph / 2f, ph / 2f, pillBg);
            c.drawText(badge, px + 22f, py + 35f, badgeTextP);
        }

        // Divider
        Paint divP = new Paint(Paint.ANTI_ALIAS_FLAG);
        divP.setColor(Color.parseColor("#F0F0F2"));
        divP.setStrokeWidth(2f);
        c.drawLine(132f, 276f, W - 132f, 276f, divP);

        // 4. QR Frame + QR Bitmap
        float qrBoxSize = 656f;
        float qrLeft = (W - qrBoxSize) / 2f;
        float qrTop = 324f;
        RectF qrFrame = new RectF(qrLeft, qrTop, qrLeft + qrBoxSize, qrTop + qrBoxSize);
        Paint qrBgP = new Paint(Paint.ANTI_ALIAS_FLAG);
        qrBgP.setColor(Color.parseColor("#FAFAFA"));
        c.drawRoundRect(qrFrame, 36, 36, qrBgP);
        c.drawRoundRect(qrFrame, 36, 36, borderP);

        Bitmap qrBmp = QrCodeGenerator.toBitmap(url, 600);
        if (qrBmp != null) {
            float pad = 28f;
            c.drawBitmap(qrBmp, null, new RectF(qrLeft + pad, qrTop + pad, qrLeft + qrBoxSize - pad, qrTop + qrBoxSize - pad), null);
            qrBmp.recycle();
        }

        // 5. URL Pill Box (auto-wrap up to 2 lines cleanly)
        RectF urlBox = new RectF(132f, 1024f, W - 132f, 1148f);
        Paint urlBoxBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        urlBoxBg.setColor(Color.parseColor("#F4F4F5"));
        c.drawRoundRect(urlBox, 24, 24, urlBoxBg);

        Paint urlP = new Paint(Paint.ANTI_ALIAS_FLAG);
        urlP.setColor(accentColor);
        urlP.setTextSize(30f);
        urlP.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        urlP.setTextAlign(Paint.Align.CENTER);

        List<String> lines = wrapMonospace(url != null ? url : "", urlP, urlBox.width() - 48f, 2);
        if (lines.size() == 1) {
            c.drawText(lines.get(0), W / 2f, urlBox.centerY() + 11f, urlP);
        } else if (lines.size() >= 2) {
            c.drawText(lines.get(0), W / 2f, urlBox.centerY() - 10f, urlP);
            c.drawText(lines.get(1), W / 2f, urlBox.centerY() + 30f, urlP);
        }

        // 6. Hint text inside card
        Paint hintP = new Paint(Paint.ANTI_ALIAS_FLAG);
        hintP.setColor(Color.parseColor("#52525B"));
        hintP.setTextSize(28f);
        hintP.setTextAlign(Paint.Align.CENTER);
        String hintLine = (hint != null && !hint.isEmpty()) ? hint : "使用微信、系统相机或浏览器扫一扫即可访问";
        c.drawText(hintLine, W / 2f, 1218f, hintP);

        // 7. Bottom footer outside card
        Paint footP = new Paint(Paint.ANTI_ALIAS_FLAG);
        footP.setColor(Color.parseColor("#71717A"));
        footP.setTextSize(26f);
        footP.setTextAlign(Paint.Align.CENTER);
        c.drawText("轻渡 LiteFerry v5.0.0  ·  快传 × NAS × 穿透三合一", W / 2f, H - 54f, footP);

        return out;
    }

    private static List<String> wrapMonospace(String text, Paint p, float maxWidth, int maxLines) {
        List<String> res = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            res.add("");
            return res;
        }
        int start = 0;
        while (start < text.length() && res.size() < maxLines) {
            int count = p.breakText(text, start, text.length(), true, maxWidth, null);
            if (count <= 0) break;
            if (res.size() == maxLines - 1 && start + count < text.length()) {
                int cut = Math.max(1, count - 1);
                res.add(text.substring(start, start + cut) + "…");
            } else {
                res.add(text.substring(start, start + count));
            }
            start += count;
        }
        return res;
    }

    public static Uri saveCardToGallery(Context ctx, Bitmap bmp, String prefix) {
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String filename = (prefix != null ? prefix : "LiteFerry_QR") + "_" + ts + ".png";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/LiteFerry");
                cv.put(MediaStore.Images.Media.IS_PENDING, 1);
                ContentResolver cr = ctx.getContentResolver();
                Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return null;
                try (OutputStream os = cr.openOutputStream(uri)) {
                    if (os == null) return null;
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                }
                cv.clear();
                cv.put(MediaStore.Images.Media.IS_PENDING, 0);
                cr.update(uri, cv, null, null);
                return uri;
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "LiteFerry");
                if (!dir.exists()) dir.mkdirs();
                File outFile = new File(dir, filename);
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                }
                MediaScannerConnection.scanFile(ctx, new String[]{outFile.getAbsolutePath()}, new String[]{"image/png"}, null);
                return Uri.fromFile(outFile);
            }
        } catch (Throwable e) {
            return null;
        }
    }

    public static void showQrShareDialog(Activity act, String badge, String title, String url, String hint, int accentColor) {
        if (act == null || act.isFinishing() || url == null || url.trim().isEmpty()) return;
        try {
            final Bitmap cardBmp = renderShareCard(act, badge, title, url, hint, accentColor);
            ThemeManager.Palette p = ThemeManager.getPalette(act);
            float d = act.getResources().getDisplayMetrics().density;
            int dp16 = (int) (16 * d);
            int dp12 = (int) (12 * d);
            int dp8 = (int) (8 * d);

            LinearLayout root = new LinearLayout(act);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER_HORIZONTAL);
            root.setPadding(dp16, dp16, dp16, dp16);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(p.card);
            bg.setCornerRadius(24 * d);
            bg.setStroke((int) d, p.cardBorder);
            root.setBackground(bg);

            ImageView preview = new ImageView(act);
            preview.setImageBitmap(cardBmp);
            preview.setAdjustViewBounds(true);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) (370 * d));
            ivLp.bottomMargin = dp12;
            root.addView(preview, ivLp);

            LinearLayout btnRow = new LinearLayout(act);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            root.addView(btnRow, rowLp);

            int primaryFill = p.accent;
            int primaryText = (p.accent == 0xFFE4E4E7 || p.accent == 0xFFFFFFFF) ? 0xFF111113 : Color.WHITE;
            TextView btnCopy = makeCapsuleBtn(act, "复制链接", p.pillBg, p.textPrimary, p.cardBorder, d);
            TextView btnSave = makeCapsuleBtn(act, "保存卡片", p.pillBg, p.textPrimary, p.cardBorder, d);
            TextView btnShare = makeCapsuleBtn(act, "分享图片", primaryFill, primaryText, primaryFill, d);

            LinearLayout.LayoutParams lp0 = new LinearLayout.LayoutParams(0, (int) (42 * d), 1f);
            lp0.rightMargin = dp8;
            LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, (int) (42 * d), 1f);
            lp1.rightMargin = dp8;
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, (int) (42 * d), 1f);
            btnRow.addView(btnCopy, lp0);
            btnRow.addView(btnSave, lp1);
            btnRow.addView(btnShare, lp2);

            btnCopy.setOnClickListener(v -> {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("url", url));
                Toast.makeText(act, "已复制链接", Toast.LENGTH_SHORT).show();
            });

            AlertDialog dlg = new AlertDialog.Builder(act)
                    .setView(root)
                    .create();
            if (dlg.getWindow() != null) {
                dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            }

            btnSave.setOnClickListener(v -> {
                Uri saved = saveCardToGallery(act, cardBmp, "LiteFerry_QR");
                Toast.makeText(act, saved != null ? "已保存到相册 Pictures/LiteFerry" : "保存失败，请检查存储权限", Toast.LENGTH_SHORT).show();
            });

            btnShare.setOnClickListener(v -> {
                Uri uri = saveCardToGallery(act, cardBmp, "LiteFerry_Share");
                if (uri == null) {
                    Toast.makeText(act, "导出图片失败", Toast.LENGTH_SHORT).show();
                    return;
                }
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType("image/png");
                share.putExtra(Intent.EXTRA_STREAM, uri);
                share.putExtra(Intent.EXTRA_TEXT, "轻渡 LiteFerry 扫码访问：" + url);
                share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    act.startActivity(Intent.createChooser(share, "分享轻渡二维码卡片"));
                } catch (Throwable ignored) {
                }
            });

            dlg.setOnDismissListener(di -> {
                if (!cardBmp.isRecycled()) cardBmp.recycle();
            });
            dlg.show();
        } catch (Throwable e) {
            Toast.makeText(act, "二维码卡片生成失败", Toast.LENGTH_SHORT).show();
        }
    }

    private static TextView makeCapsuleBtn(Context ctx, String text, int fill, int textCol, int stroke, float d) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textCol);
        tv.setTextSize(14f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(22 * d);
        gd.setStroke((int) d, stroke);
        tv.setBackground(gd);
        return tv;
    }
}
