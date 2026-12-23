package com.liteferry.app.plugin;

import android.app.Activity;
import android.net.Uri;

/**
 * 轻渡宿主传输与系统能力桥接接口（v8.0 十二大分类能力）。
 */
public interface HostTransportBridge {
    // --- Host & Meta ---
    String getHostVersion();
    String getHostInfoJson();

    // --- 1. Engine ---
    String getEngineStatusJson();
    String setFastTransferEnabled(boolean enable);
    String setPocketNasEnabled(boolean enable);
    void openTunnelForPort(Activity activity, int port);
    void openBuiltInPlugin(Activity activity, String pluginId);

    // --- 2. Network ---
    String getNetworkInfoJson();
    String checkTcpPortJson(String host, int port, int timeoutMs);
    String scanSubnetPortsJson(int port, int timeoutMs);
    String httpFetchJson(String url, String method, String headersJson, String body);

    // --- 3. Shared Files (v8.0 Pro) ---
    String getSharedStorageInfoJson();
    String listSharedFilesJson(String subPath);
    String readSharedTextJson(String relPath);
    String writeSharedTextJson(String relPath, String content);
    String deleteSharedFileJson(String relPath);
    String mkdirSharedJson(String relPath);
    String renameSharedJson(String relPath, String newName);
    String zipSharedJson(String pathsJson, String targetZipRel);
    String unzipSharedJson(String zipRel, String targetDirRel);
    String moveSharedJson(String srcRel, String dstRel);
    String copySharedJson(String srcRel, String dstRel);
    String shareSharedFileJson(Activity activity, String relPath);
    String importPickedUriJson(Uri uri);

    // --- 4. Shared Notes ---
    String listNotesJson();
    String upsertNoteJson(String id, String title, String content);
    String deleteNoteJson(String id);

    // --- 5. Plugin KV Storage ---
    String kvGet(String pluginId, String key, String defaultValue);
    void kvSet(String pluginId, String key, String value);
    void kvRemove(String pluginId, String key);
    String kvGetAllJson(String pluginId);
    void kvClear(String pluginId);

    // --- 6. UI & Share ---
    String getThemeJson();
    void showQrCard(Activity activity, String badge, String title, String url, String hint, int accentColor);
    void copyText(String label, String text);
    String readClipboardText();
    void showToast(String message);
    void openExternalUrl(Activity activity, String url);

    // --- 7. System & Hardware (v8.0) ---
    String getDeviceStatsJson();
    String notifySystemJson(String title, String body);
    void vibrateDevice(long durationMs);
    void shareText(Activity activity, String title, String text);
}
