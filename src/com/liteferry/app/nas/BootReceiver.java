package com.liteferry.app.nas;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences("nas_prefs", Context.MODE_PRIVATE);
        if (!prefs.getBoolean("boot_start", false)) {
            return;
        }
        Intent serviceIntent = NasService.buildStartIntentFromPrefs(context);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent);
            } else {
                context.startService(serviceIntent);
            }
        } catch (Throwable ignored) {}
    }
}
