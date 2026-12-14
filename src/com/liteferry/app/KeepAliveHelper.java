package com.liteferry.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import com.liteferry.app.nas.NasService;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 轻渡统一特权保活助手（零外部依赖）：
 * 支持 Root (su + 双模防划卡独立守护进程)、Shizuku (原生 Binder IPC)、Dhizuku (Device Owner Binder IPC)。
 * 同时守护「极速快传 (LanShareService)」与「掌上 NAS (NasService)」。
 */
public class KeepAliveHelper {
    public static final String PREFS_NAME = "lan_share_prefs";
    public static final String KEY_ROOT_APPLIED = "keepalive_root_applied";
    public static final String KEY_SHIZUKU_APPLIED = "keepalive_shizuku_applied";
    public static final String KEY_DHIZUKU_APPLIED = "keepalive_dhizuku_applied";

    private static final String WATCHDOG_FLAG_NAME = "keepalive_want_running.flag";
    private static final String NAS_FLAG_NAME = "nas_want_running.flag";
    private static final String WATCHDOG_PID_NAME = "keepalive_watchdog.pid";
    private static final String WATCHDOG_SCRIPT_NAME = "root_watchdog.sh";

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

    public static boolean isRootApplied(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ROOT_APPLIED, false);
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
        sb.append("Root: ").append(rootDone ? "已生效(防划卡守护)" : (isRootBinaryPresent() ? "已检测到 su" : "未检测到"));
        sb.append("  ·  Shizuku: ").append(shizukuDone ? "已生效" : (isShizukuInstalled(ctx) ? "已安装" : "未安装"));
        sb.append("  ·  Dhizuku: ").append(dhizukuDone ? "已生效" : (isDhizukuInstalled(ctx) ? "已安装" : "未安装"));
        return sb.toString();
    }

    public static boolean isWantRunningFlagSet(Context ctx) {
        try {
            return new File(ctx.getFilesDir(), WATCHDOG_FLAG_NAME).exists();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setWantRunningFlag(Context ctx, boolean wantRunning) {
        setFlagFile(ctx, WATCHDOG_FLAG_NAME, wantRunning);
    }

    public static boolean isNasWantRunningFlagSet(Context ctx) {
        try {
            return new File(ctx.getFilesDir(), NAS_FLAG_NAME).exists();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setNasWantRunningFlag(Context ctx, boolean wantRunning) {
        setFlagFile(ctx, NAS_FLAG_NAME, wantRunning);
    }

    private static void setFlagFile(Context ctx, String name, boolean exists) {
        try {
            File flag = new File(ctx.getFilesDir(), name);
            if (exists) {
                try (FileOutputStream fos = new FileOutputStream(flag)) {
                    fos.write("1\n".getBytes(StandardCharsets.UTF_8));
                }
            } else {
                if (flag.exists()) flag.delete();
            }
        } catch (Throwable ignored) {}
    }

    /** 以 Root 执行单条 shell 命令并返回输出（用于 SMB 445 端口转发等） */
    public static String execRootCommand(String cmd) {
        java.lang.Process proc = null;
        try {
            proc = new ProcessBuilder("su").redirectErrorStream(true).start();
            try (OutputStream os = proc.getOutputStream()) {
                os.write((cmd + "\nexit\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            StringBuilder out = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            proc.waitFor();
            return out.toString().trim();
        } catch (Exception e) {
            return "ERR: " + e.getMessage();
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Exception ignored) {}
            }
        }
    }

    /** 生成脱离 App 进程组的双模 Root 防划卡独立守护脚本 */
    private static File ensureWatchdogScript(Context ctx) {
        File dir = ctx.getFilesDir();
        File scriptFile = new File(dir, WATCHDOG_SCRIPT_NAME);
        File flagTransfer = new File(dir, WATCHDOG_FLAG_NAME);
        File flagNas = new File(dir, NAS_FLAG_NAME);
        File pidFile = new File(dir, WATCHDOG_PID_NAME);
        String pkg = ctx.getPackageName();
        String svcTransfer = pkg + "/.LanShareService";
        String svcNas = pkg + "/.nas.NasService";
        int userId = Process.myUid() / 100000;

        String script = "#!/system/bin/sh\n"
                + "PKG='" + pkg + "'\n"
                + "SVC_T='" + svcTransfer + "'\n"
                + "SVC_N='" + svcNas + "'\n"
                + "USER_ID='" + userId + "'\n"
                + "FLAG_T='" + flagTransfer.getAbsolutePath() + "'\n"
                + "FLAG_N='" + flagNas.getAbsolutePath() + "'\n"
                + "PIDFILE='" + pidFile.getAbsolutePath() + "'\n"
                + "echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null\n"
                + "echo -900 > /proc/$$/oom_score_adj 2>/dev/null\n"
                + "if [ -f \"$PIDFILE\" ]; then\n"
                + "  OLDPID=$(cat \"$PIDFILE\" 2>/dev/null)\n"
                + "  if [ -n \"$OLDPID\" ] && [ \"$OLDPID\" != \"$$\" ] && [ -d \"/proc/$OLDPID\" ]; then\n"
                + "    kill \"$OLDPID\" 2>/dev/null\n"
                + "  fi\n"
                + "fi\n"
                + "echo $$ > \"$PIDFILE\"\n"
                + "get_pids() {\n"
                + "  P=$(pidof \"$PKG\" 2>/dev/null)\n"
                + "  if [ -n \"$P\" ]; then echo \"$P\"; return; fi\n"
                + "  for d in /proc/[0-9]*; do\n"
                + "    [ -r \"$d/cmdline\" ] || continue\n"
                + "    C=$(tr '\\0' ' ' < \"$d/cmdline\" 2>/dev/null)\n"
                + "    case \"$C\" in \"$PKG\"|\"$PKG \"*) echo \"${d#/proc/}\" ;; esac\n"
                + "  done\n"
                + "}\n"
                + "while [ -f \"$FLAG_T\" ] || [ -f \"$FLAG_N\" ]; do\n"
                + "  PIDS=$(get_pids)\n"
                + "  if [ -z \"$PIDS\" ]; then\n"
                + "    dumpsys deviceidle whitelist +\"$PKG\" >/dev/null 2>&1\n"
                + "    if [ -f \"$FLAG_T\" ]; then\n"
                + "      am start-foreground-service --user \"$USER_ID\" -n \"$SVC_T\" >/dev/null 2>&1 \\\n"
                + "        || am start-foreground-service -n \"$SVC_T\" >/dev/null 2>&1 \\\n"
                + "        || am startservice --user \"$USER_ID\" -n \"$SVC_T\" >/dev/null 2>&1\n"
                + "    fi\n"
                + "    if [ -f \"$FLAG_N\" ]; then\n"
                + "      am start-foreground-service --user \"$USER_ID\" -a 'com.liteferry.app.NAS_START_PREFS' -n \"$SVC_N\" >/dev/null 2>&1 \\\n"
                + "        || am start-foreground-service -a 'com.liteferry.app.NAS_START_PREFS' -n \"$SVC_N\" >/dev/null 2>&1 \\\n"
                + "        || am startservice --user \"$USER_ID\" -a 'com.liteferry.app.NAS_START_PREFS' -n \"$SVC_N\" >/dev/null 2>&1\n"
                + "    fi\n"
                + "    sleep 3\n"
                + "  else\n"
                + "    for p in $PIDS; do\n"
                + "      echo -900 > \"/proc/$p/oom_score_adj\" 2>/dev/null\n"
                + "    done\n"
                + "    sleep 2\n"
                + "  fi\n"
                + "done\n"
                + "rm -f \"$PIDFILE\"\n";

        try (FileOutputStream fos = new FileOutputStream(scriptFile)) {
            fos.write(script.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
        scriptFile.setReadable(true, false);
        scriptFile.setExecutable(true, false);
        return scriptFile;
    }

    private static String buildKeepAliveShellScript(Context ctx, boolean includeOomAdj, boolean launchWatchdog) {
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
        if (launchWatchdog) {
            File scriptFile = ensureWatchdogScript(ctx);
            File pidFile = new File(ctx.getFilesDir(), WATCHDOG_PID_NAME);
            String sp = scriptFile.getAbsolutePath();
            String pp = pidFile.getAbsolutePath();
            sb.append("WD_ALIVE=0; ")
              .append("if [ -f '").append(pp).append("' ]; then ")
              .append("WD_PID=$(cat '").append(pp).append("' 2>/dev/null); ")
              .append("if [ -n \"$WD_PID\" ] && [ -d \"/proc/$WD_PID\" ]; then WD_ALIVE=1; fi; ")
              .append("fi; ")
              .append("if [ \"$WD_ALIVE\" = \"0\" ]; then ")
              .append("if command -v setsid >/dev/null 2>&1; then ")
              .append("(setsid sh '").append(sp).append("' </dev/null >/dev/null 2>&1 &); ")
              .append("else ")
              .append("(nohup sh '").append(sp).append("' </dev/null >/dev/null 2>&1 &); ")
              .append("fi; ")
              .append("fi; ");
        }
        sb.append("echo LITEFERRY_KEEPALIVE_OK");
        return sb.toString();
    }

    /** 仅当快传与 NAS 都已停止时，才彻底关闭 Root 守护进程 */
    public static void stopRootWatchdogAsync(Context ctx) {
        setWantRunningFlag(ctx, false);
        stopWatchdogIfNoServiceWanted(ctx);
    }

    public static void stopNasWatchdogAsync(Context ctx) {
        setNasWantRunningFlag(ctx, false);
        stopWatchdogIfNoServiceWanted(ctx);
    }

    private static void stopWatchdogIfNoServiceWanted(Context ctx) {
        if (isWantRunningFlagSet(ctx) || isNasWantRunningFlagSet(ctx)) return;
        if (!isRootApplied(ctx)) return;
        final File pidFile = new File(ctx.getFilesDir(), WATCHDOG_PID_NAME);
        if (!pidFile.exists()) return;
        new Thread(() -> {
            java.lang.Process proc = null;
            try {
                proc = new ProcessBuilder("su").redirectErrorStream(true).start();
                String pp = pidFile.getAbsolutePath();
                String cmd = "if [ -f '" + pp + "' ]; then kill $(cat '" + pp + "' 2>/dev/null) 2>/dev/null; rm -f '" + pp + "'; fi\nexit\n";
                try (OutputStream os = proc.getOutputStream()) {
                    os.write(cmd.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
                proc.waitFor();
            } catch (Throwable ignored) {
            } finally {
                if (proc != null) {
                    try { proc.destroy(); } catch (Exception ignored) {}
                }
            }
        }, "RootWatchdogStop").start();
    }

    public static Result applyRootKeepAlive(Context ctx) {
        java.lang.Process proc = null;
        try {
            if (LanShareService.isRunning) setWantRunningFlag(ctx, true);
            if (NasService.isRunning) setNasWantRunningFlag(ctx, true);
            boolean shouldWatch = isWantRunningFlagSet(ctx) || isNasWantRunningFlagSet(ctx);
            proc = new ProcessBuilder("su").redirectErrorStream(true).start();
            String script = buildKeepAliveShellScript(ctx, true, shouldWatch) + "\nexit\n";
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
                return new Result(true, "Root 保活已生效：已加入白名单、锁定优先级并启用双模防划卡守护");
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

    public static void reapplyIfAuthorizedSilent(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_ROOT_APPLIED, false)) {
            applyRootKeepAlive(ctx);
        } else if (prefs.getBoolean(KEY_SHIZUKU_APPLIED, false)) {
            applyShizukuKeepAlive(ctx);
        }
    }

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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (ctx.checkSelfPermission("moe.shizuku.manager.permission.API_V23") != PackageManager.PERMISSION_GRANTED) {
                    return new Result(false, "请在弹窗中允许 Shizuku 授权后重试", true, null);
                }
            }
            String script = buildKeepAliveShellScript(ctx, false, false);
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
            data.writeInterfaceToken(SHIZUKU_DESCRIPTOR);
            data.writeStringArray(cmd);
            data.writeStringArray(null);
            data.writeString(null);
            boolean ok = shizukuService.transact(8, data, reply, 0);
            if (!ok) return false;
            reply.readException();
            IBinder remoteProc = reply.readStrongBinder();
            if (remoteProc == null) return false;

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
            boolean granted = checkDhizukuPermission(binder);
            if (!granted) {
                Intent req = new Intent("com.rosan.dhizuku.action.REQUEST_PERMISSION");
                req.setPackage(DHIZUKU_PKG);
                req.putExtra("uid", Process.myUid());
                req.putExtra("package_name", ctx.getPackageName());
                req.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return new Result(false, "请在 Dhizuku 中同意「轻渡」授权后再次点击", true, req);
            }
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_DHIZUKU_APPLIED, true).apply();
            return new Result(true, "Dhizuku (Device Owner) 保活授权已接入");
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
