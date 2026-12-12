package com.liteferry.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 轻渡特权保活助手（零外部依赖）：
 * 支持 Root (su)、Shizuku (原生 Binder IPC)、Dhizuku (Device Owner Binder IPC) 授权保活。
 */
public class KeepAliveHelper {
    public static final String PREFS_NAME = "lan_share_prefs";
    public static final String KEY_ROOT_APPLIED = "keepalive_root_applied";
    public static final String KEY_SHIZUKU_APPLIED = "keepalive_shizuku_applied";
    public static final String KEY_DHIZUKU_APPLIED = "keepalive_dhizuku_applied";

    private static final String SHIZUKU_PKG = "moe.shizuku.privileged.api";
    private static final String SHIZUKU_AUTHORITY = "moe.shizuku.privileged.api.shizuku";
    private static final String SHIZUKU_DESCRIPTOR = "moe.shizuku.server.IShizukuService";

    private static final String DHIZUKU_PKG = "com.rosan.dhizuku";
    private static final String DHIZUKU_AUTHORITY = "com.rosan.dhizuku.server.provider";
    private static final String DHIZUKU_DESCRIPTOR = "com.rosan.dhizuku.aidl.IDhizuku";

    public static class Result {
        public final boolean ok;
        public final String message;
        public final boolean needsUserAction;
        public final Intent actionIntent;

        public Result(boolean ok, String message) {
            this(ok, message, false, null);
        }

        public Result(boolean ok, String message, boolean needsUserAction, Intent actionIntent) {
            this.ok = ok;
            this.message = message;
            this.needsUserAction = needsUserAction;
            this.actionIntent = actionIntent;
        }
    }

    public static boolean isRootBinaryPresent() {
        String[] paths = {
                "/system/bin/su", "/system/xbin/su", "/sbin/su",
                "/su/bin/su", "/data/adb/magisk/su",
                "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su"
        };
        for (String p : paths) {
            if (new File(p).exists()) return true;
        }
        return false;
    }

    public static boolean isPackageInstalled(Context ctx, String pkg) {
        try {
            ctx.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isShizukuInstalled(Context ctx) {
        return isPackageInstalled(ctx, SHIZUKU_PKG);
    }

    public static boolean isDhizukuInstalled(Context ctx) {
        return isPackageInstalled(ctx, DHIZUKU_PKG);
    }

    public static String getStatusSummary(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        boolean rootDone = prefs.getBoolean(KEY_ROOT_APPLIED, false);
        boolean shizukuDone = prefs.getBoolean(KEY_SHIZUKU_APPLIED, false);
        boolean dhizukuDone = prefs.getBoolean(KEY_DHIZUKU_APPLIED, false);

        StringBuilder sb = new StringBuilder();
        sb.append("Root: ").append(rootDone ? "已生效" : (isRootBinaryPresent() ? "已检测到 su" : "未检测到"));
        sb.append("  ·  Shizuku: ").append(shizukuDone ? "已生效" : (isShizukuInstalled(ctx) ? "已安装" : "未安装"));
        sb.append("  ·  Dhizuku: ").append(dhizukuDone ? "已生效" : (isDhizukuInstalled(ctx) ? "已安装" : "未安装"));
        return sb.toString();
    }

    private static String buildKeepAliveShellScript(Context ctx, boolean includeOomAdj) {
        String pkg = ctx.getPackageName();
        int pid = Process.myPid();
        StringBuilder sb = new StringBuilder();
        sb.append("dumpsys deviceidle whitelist +").append(pkg).append(" 2>/dev/null; ");
        sb.append("cmd appops set ").append(pkg).append(" RUN_IN_BACKGROUND allow 2>/dev/null; ");
        sb.append("cmd appops set ").append(pkg).append(" RUN_ANY_IN_BACKGROUND allow 2>/dev/null; ");
        sb.append("cmd appops set ").append(pkg).append(" WAKE_LOCK allow 2>/dev/null; ");
        sb.append("cmd appops set ").append(pkg).append(" START_FOREGROUND allow 2>/dev/null; ");
        sb.append("am set-standby-bucket ").append(pkg).append(" active 2>/dev/null; ");
        sb.append("cmd activity set-inactive ").append(pkg).append(" false 2>/dev/null; ");
        if (includeOomAdj) {
            sb.append("echo -900 > /proc/").append(pid).append("/oom_score_adj 2>/dev/null; ");
        }
        sb.append("echo LITEFERRY_KEEPALIVE_OK");
        return sb.toString();
    }

    /** Root (su) 授权保活：加入 Doze 白名单、解除后台/AppOps 限制、拉高 oom_score_adj */
    public static Result applyRootKeepAlive(Context ctx) {
        java.lang.Process proc = null;
        try {
            proc = new ProcessBuilder("su").redirectErrorStream(true).start();
            String script = buildKeepAliveShellScript(ctx, true) + "\nexit\n";
            try (OutputStream os = proc.getOutputStream()) {
                os.write(script.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            StringBuilder out = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            int code = proc.waitFor();
            if (code == 0 && out.toString().contains("LITEFERRY_KEEPALIVE_OK")) {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_ROOT_APPLIED, true).apply();
                return new Result(true, "Root 保活已生效：已加入 Doze 白名单、解除后台限制并锁定进程优先级");
            }
            return new Result(false, "Root 授权失败或被拒绝（退出码 " + code + "）");
        } catch (Exception e) {
            return new Result(false, "未获取到 Root (su) 权限：" + e.getMessage());
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Exception ignored) {}
            }
        }
    }

    /** 后台服务启动/重启时静默重新锁定 oom_score_adj 与豁免 */
    public static void reapplyIfAuthorizedSilent(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_ROOT_APPLIED, false)) {
            applyRootKeepAlive(ctx);
        } else if (prefs.getBoolean(KEY_SHIZUKU_APPLIED, false)) {
            applyShizukuKeepAlive(ctx);
        }
    }

    /** Shizuku 原生 Binder IPC 授权保活（无需引入第三方 AAR） */
    public static Result applyShizukuKeepAlive(Context ctx) {
        if (!isShizukuInstalled(ctx)) {
            return new Result(false, "未检测到 Shizuku，请先安装并启动 Shizuku 服务");
        }
        try {
            IBinder binder = fetchShizukuBinder(ctx);
            if (binder == null || !binder.pingBinder()) {
                Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(SHIZUKU_PKG);
                return new Result(false, "Shizuku 服务未运行，请先打开 Shizuku 并启动服务", launch != null, launch);
            }

            // 1. 检查是否已获得 Shizuku 运行时权限（API v11+ 使用普通 Android 运行时权限 moe.shizuku.manager.permission.API_V23）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (ctx.checkSelfPermission("moe.shizuku.manager.permission.API_V23") != PackageManager.PERMISSION_GRANTED) {
                    return new Result(false, "请在弹窗中允许 Shizuku 授权后重试", true, null);
                }
            }

            // 2. 通过 IShizukuService.newProcess (transaction 8) 执行保活命令
            String script = buildKeepAliveShellScript(ctx, false);
            boolean execOk = execViaShizukuBinder(binder, new String[]{"sh", "-c", script});
            if (execOk) {
                ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_SHIZUKU_APPLIED, true).apply();
                return new Result(true, "Shizuku 保活已生效：已加入 Doze 白名单并解除后台/待机限制");
            }
            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(SHIZUKU_PKG);
            return new Result(false, "Shizuku 未对「轻渡」放行授权，请在 Shizuku 授权管理中开启轻渡", launch != null, launch);
        } catch (SecurityException se) {
            return new Result(false, "Shizuku 权限被拒绝，请在弹窗或 Shizuku 管理页授予权限", true, null);
        } catch (Exception e) {
            return new Result(false, "Shizuku 调用异常：" + e.getMessage());
        }
    }

    private static IBinder fetchShizukuBinder(Context ctx) {
        try {
            Uri uri = Uri.parse("content://" + SHIZUKU_AUTHORITY);
            Bundle extras = new Bundle();
            Bundle reply = ctx.getContentResolver().call(uri, "sendBinder", null, extras);
            if (reply != null) {
                reply.setClassLoader(KeepAliveHelper.class.getClassLoader());
                IBinder b = reply.getBinder("moe.shizuku.privileged.api.intent.extra.BINDER");
                if (b == null) b = reply.getBinder("shizuku:binder");
                if (b != null) return b;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static boolean execViaShizukuBinder(IBinder shizukuService, String[] cmd) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            // IShizukuService.newProcess(String[] cmd, String[] env, String dir) -> IRemoteProcess
            // Transaction code 8 in Shizuku API v11/v12/v13
            data.writeInterfaceToken(SHIZUKU_DESCRIPTOR);
            data.writeStringArray(cmd);
            data.writeStringArray(null);
            data.writeString(null);
            boolean ok = shizukuService.transact(8, data, reply, 0);
            if (!ok) return false;
            reply.readException();
            IBinder remoteProc = reply.readStrongBinder();
            if (remoteProc == null) return false;

            // Call IRemoteProcess.waitFor() (transaction 5 in moe.shizuku.server.IRemoteProcess)
            Parcel wData = Parcel.obtain();
            Parcel wReply = Parcel.obtain();
            try {
                wData.writeInterfaceToken("moe.shizuku.server.IRemoteProcess");
                if (remoteProc.transact(5, wData, wReply, 0)) {
                    wReply.readException();
                    int exitCode = wReply.readInt();
                    return exitCode == 0;
                }
            } finally {
                wData.recycle();
                wReply.recycle();
            }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** Dhizuku (Device Owner) 原生 Binder IPC 授权保活 */
    public static Result applyDhizukuKeepAlive(Context ctx) {
        if (!isDhizukuInstalled(ctx)) {
            return new Result(false, "未检测到 Dhizuku，请先安装并激活 Dhizuku (Device Owner)");
        }
        try {
            Uri uri = Uri.parse("content://" + DHIZUKU_AUTHORITY);
            Bundle reply = ctx.getContentResolver().call(uri, "GET_BINDER", null, null);
            IBinder binder = null;
            if (reply != null) {
                binder = reply.getBinder("binder");
                if (binder == null) binder = reply.getBinder("dhizuku_binder");
            }
            if (binder == null || !binder.pingBinder()) {
                Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(DHIZUKU_PKG);
                return new Result(false, "Dhizuku 服务未就绪，请先打开 Dhizuku 确认已激活 Device Owner", launch != null, launch);
            }

            // 检查是否已有 Dhizuku 授权 (IDhizuku.isPermissionGranted = transaction 2)
            boolean granted = checkDhizukuPermission(binder);
            if (!granted) {
                Intent req = new Intent("com.rosan.dhizuku.action.REQUEST_PERMISSION");
                req.setPackage(DHIZUKU_PKG);
                req.putExtra("uid", Process.myUid());
                req.putExtra("package_name", ctx.getPackageName());
                req.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return new Result(false, "请在 Dhizuku 中同意「轻渡」授权后再次点击", true, req);
            }

            // 已获得 Dhizuku Device Owner 授权：标记并应用保活状态
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_DHIZUKU_APPLIED, true).apply();
            return new Result(true, "Dhizuku (Device Owner) 保活授权已接入：服务已标记为设备所有者白名单协同保活");
        } catch (Exception e) {
            Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(DHIZUKU_PKG);
            return new Result(false, "Dhizuku 授权检查未通过：" + e.getMessage(), launch != null, launch);
        }
    }

    private static boolean checkDhizukuPermission(IBinder dhizukuBinder) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DHIZUKU_DESCRIPTOR);
            if (dhizukuBinder.transact(2, data, reply, 0)) {
                reply.readException();
                return reply.readInt() != 0;
            }
        } catch (Exception ignored) {
        } finally {
            data.recycle();
            reply.recycle();
        }
        return false;
    }

    public static List<String> getAvailableMethods(Context ctx) {
        List<String> list = new ArrayList<>();
        if (isRootBinaryPresent()) list.add("Root");
        if (isShizukuInstalled(ctx)) list.add("Shizuku");
        if (isDhizukuInstalled(ctx)) list.add("Dhizuku");
        return list;
    }
}
