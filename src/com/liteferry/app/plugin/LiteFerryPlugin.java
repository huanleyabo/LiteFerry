package com.liteferry.app.plugin;

import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * 轻渡 v7.0 统一插件描述模型（参考 DSH「插件即本体 + 服务注入 + 声明式扩展」）。
 * 3 个内置引擎与任意外部 .lfp 插件共享同一元数据、卡片定制、配置 Schema、UI 槽位与局域网 HTTP 路由体系。
 */
public class LiteFerryPlugin {

    public final String id;
    public final String name;
    public final String version;
    public final String author;
    public final String summary;
    public final boolean builtIn;
    public final File installDir;
    public final String entryFile;
    public final List<String> tags;
    public final PluginCardSpec defaultCardSpec;
    public PluginCardSpec cardSpec;

    // v7.0 DSH 风格声明式扩展元数据
    public final List<String> injectServices;
    public final List<String> hookEvents;
    public final List<PluginSchemaField.ConfigField> configSchema;
    public final List<PluginSchemaField.SlotSpec> slots;
    public final PluginSchemaField.HttpRouteSpec httpRouteSpec;

    public LiteFerryPlugin(String id, String name, String version, String author,
                           String summary, boolean builtIn, File installDir,
                           String entryFile, List<String> tags, PluginCardSpec defaultCardSpec) {
        this(id, name, version, author, summary, builtIn, installDir, entryFile, tags, defaultCardSpec,
                Collections.<String>emptyList(),
                Collections.<String>emptyList(),
                Collections.<PluginSchemaField.ConfigField>emptyList(),
                Collections.<PluginSchemaField.SlotSpec>emptyList(),
                PluginSchemaField.HttpRouteSpec.disabled());
    }

    public LiteFerryPlugin(String id, String name, String version, String author,
                           String summary, boolean builtIn, File installDir,
                           String entryFile, List<String> tags, PluginCardSpec defaultCardSpec,
                           List<String> injectServices,
                           List<String> hookEvents,
                           List<PluginSchemaField.ConfigField> configSchema,
                           List<PluginSchemaField.SlotSpec> slots,
                           PluginSchemaField.HttpRouteSpec httpRouteSpec) {
        this.id = id;
        this.name = name;
        this.version = version != null ? version : "1.0.0";
        this.author = author != null ? author : "LiteFerry";
        this.summary = summary != null ? summary : "";
        this.builtIn = builtIn;
        this.installDir = installDir;
        this.entryFile = entryFile != null && !entryFile.isEmpty() ? entryFile : "index.html";
        this.tags = tags != null ? tags : Collections.<String>emptyList();
        this.defaultCardSpec = defaultCardSpec;
        this.cardSpec = defaultCardSpec;
        this.injectServices = injectServices != null ? injectServices : Collections.<String>emptyList();
        this.hookEvents = hookEvents != null ? hookEvents : Collections.<String>emptyList();
        this.configSchema = configSchema != null ? configSchema : Collections.<PluginSchemaField.ConfigField>emptyList();
        this.slots = slots != null ? slots : Collections.<PluginSchemaField.SlotSpec>emptyList();
        this.httpRouteSpec = httpRouteSpec != null ? httpRouteSpec : PluginSchemaField.HttpRouteSpec.disabled();
    }

    public File resolveEntryFile() {
        if (installDir == null) return null;
        return new File(installDir, entryFile);
    }

    public boolean hasConfigSchema() {
        return configSchema != null && !configSchema.isEmpty();
    }

    public boolean hasHttpRoute() {
        return httpRouteSpec != null && httpRouteSpec.enabled;
    }
}
