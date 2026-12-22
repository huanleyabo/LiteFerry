package com.liteferry.app.plugin;

import android.app.Activity;

/**
 * 轻渡宿主传输能力桥接接口（v6.1 六大分类能力）。
 * 1. engine  : 三大传输引擎状态读取与启停控制
 * 2. network : 局域网网卡信息、TCP 端口探测、子网设备扫描、无跨域 HTTP 请求
 * 3. files   : 轻渡共享目录文件列举、文本读写与删除
 * 4. notes   : 跨设备实时共享便签读写与删除
 * 5. storage : 插件独立持久化 KV 存储
 * 6. ui      : 主题同步、原生二维码分享卡、剪贴板读写、触感与外链跳转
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

    // --- 3. Shared Files ---
    String getSharedStorageInfoJson();
    String listSharedFilesJson(String subPath);
    String readSharedTextJson(String relPath);
    String writeSharedTextJson(String relPath, String content);
    String deleteSharedFileJson(String relPath);
    String mkdirSharedJson(String relPath);
    String renameSharedJson(String relPath, String newName);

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
}
