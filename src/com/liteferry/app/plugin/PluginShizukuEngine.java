package com.liteferry.app.plugin;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;

import com.liteferry.app.ConfigStore;
import com.liteferry.app.KeepAliveHelper;
import com.liteferry.app.LanShareService;
import com.liteferry.app.NetworkUtils;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 轻渡 v9.0 特权执行引擎：基于原生 Shizuku Binder IPC（IRemoteProcess 完整 stdout/stderr 读取）与 Root su 回退。
 * 供插件调用受控 Shell 命令、实时截屏推流、无线键鼠/按键/文本输入。
 */
public final class PluginShizukuEngine {

    public static final String PERM_SHIZUKU = "moe.shizuku.manager.permission.API_V23";
    private static final String SHIZUKU_AUTHORITY = "moe.shizuku.privileged.api.shizuku";
    private static final String SHIZUKU_DESCRIPTOR = "moe.shizuku.server.IShizukuService";
    private static final String REMOTE_PROC_DESCRIPTOR = "moe.shizuku.server.IRemoteProcess";

    private PluginShizukuEngine() {}

    public static IBinder fetchShizukuBinder(Context ctx) {
        try {
            Uri uri = Uri.parse("content://" + SHIZUKU_AUTHORITY);
            Bundle reply = ctx.getContentResolver().call(uri, "sendBinder", null, new Bundle());
            if (reply != null) {
                reply.setClassLoader(PluginShizukuEngine.class.getClassLoader());
                IBinder b = reply.getBinder("moe.shizuku.privileged.api.intent.extra.BINDER");
                if (b == null) b = reply.getBinder("shizuku:binder");
                if (b != null && b.pingBinder()) return b;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean isShizukuGranted(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) return true;
        return ctx.checkSelfPermission(PERM_SHIZUKU) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean isRootAvailable() {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            int code = p.waitFor();
            return code == 0;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    public static String getStatusJson(Context ctx) {
        JSONObject obj = new JSONObject();
        try {
            boolean installed = KeepAliveHelper.isShizukuInstalled(ctx);
            IBinder binder = installed ? fetchShizukuBinder(ctx) : null;
            boolean running = binder != null;
            boolean granted = installed && isShizukuGranted(ctx);
            boolean root = isRootAvailable();
            String mode = (running && granted) ? "shizuku" : (root ? "root" : "none");

            obj.put("ok", true);
            obj.put("shizukuInstalled", installed);
            obj.put("shizukuRunning", running);
            obj.put("shizukuGranted", granted);
            obj.put("rootAvailable", root);
            obj.put("readyMode", mode);
        } catch (Throwable t) {
            try { obj.put("ok", false); obj.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return obj.toString();
    }

    public static void requestShizukuPermission(Activity activity, int reqCode) {
        if (activity == null || activity.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= 23) {
            activity.runOnUiThread(() -> {
                try {
                    activity.requestPermissions(new String[]{PERM_SHIZUKU}, reqCode);
                } catch (Throwable ignored) {}
            });
        }
    }

    public static String execCommandJson(Context ctx, String command) {
        JSONObject res = new JSONObject();
        long start = System.currentTimeMillis();
        try {
            if (command == null || command.trim().isEmpty()) {
                throw new IllegalArgumentException("命令不能为空");
            }
            IBinder binder = fetchShizukuBinder(ctx);
            if (binder != null && isShizukuGranted(ctx)) {
                ExecResult r = execViaShizuku(binder, new String[]{"sh", "-c", command});
                res.put("ok", r.exitCode == 0);
                res.put("mode", "shizuku");
                res.put("exitCode", r.exitCode);
                res.put("stdout", r.stdout);
                res.put("stderr", r.stderr);
                res.put("durationMs", System.currentTimeMillis() - start);
                return res.toString();
            }
            if (isRootAvailable()) {
                ExecResult r = execViaRoot(command);
                res.put("ok", r.exitCode == 0);
                res.put("mode", "root");
                res.put("exitCode", r.exitCode);
                res.put("stdout", r.stdout);
                res.put("stderr", r.stderr);
                res.put("durationMs", System.currentTimeMillis() - start);
                return res.toString();
            }
            res.put("ok", false);
            res.put("mode", "none");
            res.put("error", "未检测到可用的 Shizuku（需启动并授权轻渡）或 Root 权限");
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage());
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    public static String captureScreenshotJson(Context ctx) {
        JSONObject res = new JSONObject();
        try {
            File shared = new ConfigStore(ctx).getSharedDir();
            if (!shared.exists()) shared.mkdirs();
            File outFile = new File(shared, ".screen_latest.png");

            byte[] png = null;
            String mode = "none";
            IBinder binder = fetchShizukuBinder(ctx);
            if (binder != null && isShizukuGranted(ctx)) {
                png = execRawStdoutViaShizuku(binder, new String[]{"screencap", "-p"});
                mode = "shizuku";
            } else if (isRootAvailable()) {
                png = execRawStdoutViaRoot("screencap -p");
                mode = "root";
            } else {
                res.put("ok", false);
                res.put("error", "实时截屏需要已授权的 Shizuku 或 Root 权限");
                return res.toString();
            }

            if (png == null || png.length < 100) {
                res.put("ok", false);
                res.put("mode", mode);
                res.put("error", "截屏数据为空，请确认 Shizuku 权限已放行且屏幕未锁屏");
                return res.toString();
            }
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(png);
                fos.flush();
            }

            List<String> ips = NetworkUtils.getLanIpAddresses(ctx);
            String ip = ips.isEmpty() ? "127.0.0.1" : ips.get(0);
            int port = LanShareService.runningPort;
            long ts = System.currentTimeMillis();
            res.put("ok", true);
            res.put("mode", mode);
            res.put("path", ".screen_latest.png");
            res.put("size", outFile.length());
            res.put("timestamp", ts);
            res.put("url", "http://" + ip + ":" + port + "/download/.screen_latest.png?inline=1&t=" + ts);
        } catch (Throwable t) {
            try { res.put("ok", false); res.put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    public static String inputTextJson(Context ctx, String text) {
        JSONObject res = new JSONObject();
        try {
            if (text == null || text.isEmpty()) throw new IllegalArgumentException("输入文本不能为空");
            // 先写入剪贴板再用 KEYCODE_PASTE (279)，完美支持中文与特殊符号！
            boolean asciiOnly = true;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c < 32 || c > 126 || c == '\'' || c == '"' || c == '\\' || c == ' ') {
                    asciiOnly = false;
                    break;
                }
            }
            if (asciiOnly) {
                return execCommandJson(ctx, "input text " + text);
            } else {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("LiteFerryRemote", text));
                }
                return execCommandJson(ctx, "input keyevent 279");
            }
        } catch (Throwable t) {
            try { res.put("ok", false); res.put("error", t.getMessage()); } catch (Throwable ignored) {}
            return res.toString();
        }
    }

    public static String keyEventJson(Context ctx, int keyCode) {
        return execCommandJson(ctx, "input keyevent " + keyCode);
    }

    public static String tapJson(Context ctx, int x, int y) {
        return execCommandJson(ctx, "input tap " + Math.max(0, x) + " " + Math.max(0, y));
    }

    private static final class ExecResult {
        final int exitCode;
        final String stdout;
        final String stderr;
        ExecResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    private static ParcelFileDescriptor readPfdFromRemoteProc(IBinder remoteProc, int txCode) {
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(REMOTE_PROC_DESCRIPTOR);
            if (remoteProc.transact(txCode, d, r, 0)) {
                r.readException();
                if (r.readInt() != 0) {
                    return ParcelFileDescriptor.CREATOR.createFromParcel(r);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            d.recycle();
            r.recycle();
        }
        return null;
    }

    private static byte[] readAllAndClose(ParcelFileDescriptor pfd, int maxBytes) {
        if (pfd == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (InputStream is = new ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = is.read(buf)) > 0) {
                if (total + n > maxBytes) {
                    bos.write(buf, 0, Math.max(0, maxBytes - total));
                    break;
                }
                bos.write(buf, 0, n);
                total += n;
            }
        } catch (Throwable ignored) {}
        return bos.toByteArray();
    }

    private static int waitForRemoteProc(IBinder remoteProc) {
        Parcel d = Parcel.obtain();
        Parcel r = Parcel.obtain();
        try {
            d.writeInterfaceToken(REMOTE_PROC_DESCRIPTOR);
            if (remoteProc.transact(5, d, r, 0)) {
                r.readException();
                return r.readInt();
            }
        } catch (Throwable ignored) {
        } finally {
            d.recycle();
            r.recycle();
        }
        return -1;
    }

    private static IBinder startShizukuProcess(IBinder shizukuService, String[] cmd) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SHIZUKU_DESCRIPTOR);
            data.writeStringArray(cmd);
            data.writeStringArray(null);
            data.writeString(null);
            boolean ok = shizukuService.transact(8, data, reply, 0);
            if (!ok) throw new IllegalStateException("Shizuku Binder 调用失败");
            reply.readException();
            IBinder remoteProc = reply.readStrongBinder();
            if (remoteProc == null) throw new IllegalStateException("未能创建 Shizuku 远程进程");
            return remoteProc;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static ExecResult execViaShizuku(IBinder shizukuService, String[] cmd) throws Exception {
        IBinder proc = startShizukuProcess(shizukuService, cmd);
        ParcelFileDescriptor outPfd = readPfdFromRemoteProc(proc, 2); // getInputStream
        ParcelFileDescriptor errPfd = readPfdFromRemoteProc(proc, 3); // getErrorStream
        byte[] outBytes = readAllAndClose(outPfd, 256 * 1024);
        byte[] errBytes = readAllAndClose(errPfd, 64 * 1024);
        int exit = waitForRemoteProc(proc);
        return new ExecResult(exit,
                new String(outBytes, StandardCharsets.UTF_8),
                new String(errBytes, StandardCharsets.UTF_8));
    }

    private static byte[] execRawStdoutViaShizuku(IBinder shizukuService, String[] cmd) throws Exception {
        IBinder proc = startShizukuProcess(shizukuService, cmd);
        ParcelFileDescriptor outPfd = readPfdFromRemoteProc(proc, 2);
        byte[] outBytes = readAllAndClose(outPfd, 16 * 1024 * 1024);
        waitForRemoteProc(proc);
        return outBytes;
    }

    private static ExecResult execViaRoot(String command) throws Exception {
        Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", command});
        byte[] out = readStreamLimited(p.getInputStream(), 256 * 1024);
        byte[] err = readStreamLimited(p.getErrorStream(), 64 * 1024);
        int code = p.waitFor();
        return new ExecResult(code,
                new String(out, StandardCharsets.UTF_8),
                new String(err, StandardCharsets.UTF_8));
    }

    private static byte[] execRawStdoutViaRoot(String command) throws Exception {
        Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", command});
        byte[] out = readStreamLimited(p.getInputStream(), 16 * 1024 * 1024);
        p.waitFor();
        return out;
    }

    private static byte[] readStreamLimited(InputStream is, int maxBytes) {
        if (is == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (InputStream in = is) {
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                if (total + n > maxBytes) {
                    bos.write(buf, 0, Math.max(0, maxBytes - total));
                    break;
                }
                bos.write(buf, 0, n);
                total += n;
            }
        } catch (Throwable ignored) {}
        return bos.toByteArray();
    }
}
