package com.liteferry.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import java.security.SecureRandom;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class LanShareService extends Service {
    public static final String ACTION_START = "com.liteferry.app.LAN_SHARE_START";
    public static final String ACTION_STOP = "com.liteferry.app.ACTION_STOP";
    public static final String ACTION_RESTART = "com.liteferry.app.ACTION_RESTART";
    public static final String ACTION_STATE_CHANGED = "com.liteferry.app.ACTION_STATE_CHANGED";
    public static final String ACTION_REPOST_NOTIF = "com.liteferry.app.ACTION_REPOST_NOTIF";
    private static volatile String lastNotifText = "轻渡后台共享运行中";
    private static final int NOTIFICATION_ID = 1001;

    public static volatile boolean isRunning = false;
    private static volatile boolean userStopped = false;
    public static volatile int runningPort = 8080;
    public static volatile String qrLoginToken = generateToken();
    public static volatile String lastError = null;
    private static volatile LanHttpServer activeServer = null;

    private final ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor();
    private WifiManager.WifiLock wifiLock;
    private PowerManager.WakeLock wakeLock;

    public static int getOnlineUserCount() {
        LanHttpServer s = activeServer;
        return (isRunning && s != null) ? s.getOnlineCount() : 0;
    }

    private static String generateToken() {
        byte[] b = new byte[6];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            userStopped = true;
            KeepAliveHelper.stopRootWatchdogAsync(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_REPOST_NOTIF.equals(intent.getAction())) {
            if (isRunning && !userStopped) {
                promoteForeground(lastNotifText);
                return START_STICKY;
            }
            return START_NOT_STICKY;
        }
        userStopped = false;
        if (!promoteForeground("正在启动「极速快传」局域网服务...")) {
            // Android 12+ background FGS restriction (e.g. sticky restart right after APK update):
            // exit cleanly instead of crashing with ForegroundServiceStartNotAllowedException.
            stopSelf();
            return START_NOT_STICKY;
        }
        acquireLocks();
        if (!lifecycleExecutor.isShutdown()) {
            try {
                lifecycleExecutor.execute(this::startOrRestartServerBg);
            } catch (Throwable ignored) {}
        }
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Only schedule AlarmManager restart on Android < 12; on Android 12+ stopWithTask="false" + FGS handles keep-alive safely
        if (Build.VERSION.SDK_INT < 31 && !userStopped && isRunning) {
            try {
                Intent restart = new Intent(getApplicationContext(), LanShareService.class);
                int piFlags = PendingIntent.FLAG_ONE_SHOT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) piFlags |= PendingIntent.FLAG_IMMUTABLE;
                PendingIntent pi = PendingIntent.getService(getApplicationContext(), 2002, restart, piFlags);
                AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                if (am != null) {
                    am.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 1000L, pi);
                }
            } catch (Throwable ignored) {}
        }
        super.onTaskRemoved(rootIntent);
    }

    private boolean promoteForeground(String text) {
        try {
            Notification notif = buildNotification(text);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, notif);
            }
            return true;
        } catch (Throwable t) {
            lastError = "前台服务启动受限：" + t.getMessage();
            return false;
        }
    }

    private void acquireLocks() {
        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= 29
                            ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "LiteFerry:WifiLock");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
        } catch (Exception ignored) {}

        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getApplicationContext().getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LiteFerry:WakeLock");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire(12 * 60 * 60 * 1000L);
        } catch (Exception ignored) {}
    }

    private void releaseLocks() {
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Exception ignored) {}
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
    }

    private void startOrRestartServerBg() {
        ConfigStore store = new ConfigStore(this);
        int port = store.getConfig().port;
        try {
            LanHttpServer prev = activeServer;
            if (prev != null) {
                prev.stop();
                activeServer = null;
                try { Thread.sleep(150); } catch (InterruptedException ignored) {}
            }
            if (qrLoginToken == null || qrLoginToken.isEmpty()) qrLoginToken = generateToken();
            if (com.liteferry.app.nas.NasService.isRunning && com.liteferry.app.nas.NasService.activeHttp && com.liteferry.app.nas.NasService.activePort == port) {
                throw new IllegalStateException("端口 " + port + " 正被「掌上 NAS」占用，请在设置中修改快传端口");
            }
            LanHttpServer httpServer = new LanHttpServer(
                    this, store, port, qrLoginToken,
                    () -> sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()))
            );
            httpServer.start();
            activeServer = httpServer;
            isRunning = true;
            runningPort = port;
            lastError = null;
            KeepAliveHelper.setWantRunningFlag(this, true);
            if (!com.liteferry.app.nas.NasService.isRunning) {
                KeepAliveHelper.setNasWantRunningFlag(this, false);
            }
            try { KeepAliveHelper.reapplyIfAuthorizedSilent(this); } catch (Throwable ignored) {}

            List<String> ips = NetworkUtils.getLanIpAddresses(this);
            String firstIp = (ips != null && !ips.isEmpty()) ? ips.get(0) : "127.0.0.1";
            String primaryUrl = "http://" + firstIp + ":" + port;
            lastNotifText = "访问地址：" + primaryUrl;
            try {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification(lastNotifText));
            } catch (Throwable ignored) {}
        } catch (Exception e) {
            isRunning = false;
            lastError = "启动失败（端口 " + port + " 可能被占用）：" + e.getMessage();
            KeepAliveHelper.setWantRunningFlag(this, false);
            stopSelf();
        }
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
    }

    @Override
    public void onDestroy() {
        LanHttpServer prev = activeServer;
        activeServer = null;
        if (prev != null) prev.stop();
        isRunning = false;
        releaseLocks();
        lifecycleExecutor.shutdownNow();
        sendBroadcast(new Intent(ACTION_STATE_CHANGED).setPackage(getPackageName()));
        super.onDestroy();
    }

    private Notification buildNotification(String text) {
        String channelId = "lan_share_channel_v3";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                try { nm.deleteNotificationChannel("lan_share_channel_v2"); } catch (Throwable ignored) {}
                NotificationChannel channel = new NotificationChannel(
                        channelId, "轻渡后台服务（静默）", NotificationManager.IMPORTANCE_MIN);
                channel.setSound(null, null);
                channel.enableVibration(false);
                channel.enableLights(false);
                channel.setShowBadge(false);
                channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
                nm.createNotificationChannel(channel);
            }
        }

        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) piFlags |= PendingIntent.FLAG_IMMUTABLE;

        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP), piFlags);
        PendingIntent stopPi = PendingIntent.getService(
                this, 1, new Intent(this, LanShareService.class).setAction(ACTION_STOP), piFlags);
        PendingIntent repostPi = PendingIntent.getService(
                this, 2, new Intent(this, LanShareService.class).setAction(ACTION_REPOST_NOTIF), piFlags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, channelId)
                : new Notification.Builder(this);

        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        builder.setContentTitle("轻渡 · 极速快传运行中")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setPriority(Notification.PRIORITY_MIN)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setAutoCancel(false)
                .setContentIntent(openPi)
                .setDeleteIntent(repostPi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止服务", stopPi)
                .setOngoing(true);
        Notification n = builder.build();
        n.flags |= Notification.FLAG_ONGOING_EVENT | Notification.FLAG_NO_CLEAR;
        return n;
    }
}
