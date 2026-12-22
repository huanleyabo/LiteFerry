package com.liteferry.app.plugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 轻渡 v7.0 传输与插件事件瀑布流总线（参考 DSH EventBus / Disposer 架构）。
 * 支持：
 * 1. 全链路事件记录（Ring Buffer 保留最近 120 条）
 * 2. 实时订阅与自动退订 Disposer（ctx.on 语义）
 * 3. 通配符 "*" 与前缀匹配（如 "transfer.*"）
 */
public class PluginEventBus {

    public interface Listener {
        void onEvent(EventRecord event);
    }

    public static final class EventRecord {
        public final long seq;
        public final String name;
        public final String source;
        public final long timestamp;
        public final JSONObject payload;

        public EventRecord(long seq, String name, String source, long timestamp, JSONObject payload) {
            this.seq = seq;
            this.name = name;
            this.source = source;
            this.timestamp = timestamp;
            this.payload = payload != null ? payload : new JSONObject();
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("seq", seq);
                obj.put("name", name);
                obj.put("source", source);
                obj.put("timestamp", timestamp);
                obj.put("payload", payload);
            } catch (Throwable ignored) {}
            return obj;
        }
    }

    private static final class Subscription {
        final String pattern;
        final Listener listener;

        Subscription(String pattern, Listener listener) {
            this.pattern = pattern;
            this.listener = listener;
        }

        boolean matches(String eventName) {
            if (pattern == null || "*".equals(pattern)) return true;
            if (pattern.endsWith(".*")) {
                String prefix = pattern.substring(0, pattern.length() - 1);
                return eventName != null && eventName.startsWith(prefix);
            }
            return pattern.equals(eventName);
        }
    }

    private static final int MAX_HISTORY = 120;
    private static volatile PluginEventBus instance;

    private final AtomicLong seqGen = new AtomicLong(1);
    private final Deque<EventRecord> history = new ArrayDeque<>();
    private final CopyOnWriteArrayList<Subscription> subscriptions = new CopyOnWriteArrayList<>();

    private PluginEventBus() {}

    public static PluginEventBus getInstance() {
        if (instance == null) {
            synchronized (PluginEventBus.class) {
                if (instance == null) {
                    instance = new PluginEventBus();
                }
            }
        }
        return instance;
    }

    public EventRecord emit(String name, String source, JSONObject payload) {
        if (name == null || name.trim().isEmpty()) return null;
        EventRecord rec = new EventRecord(
                seqGen.getAndIncrement(),
                name.trim(),
                source != null && !source.trim().isEmpty() ? source.trim() : "host",
                System.currentTimeMillis(),
                payload
        );
        synchronized (history) {
            history.addFirst(rec);
            while (history.size() > MAX_HISTORY) {
                history.removeLast();
            }
        }
        for (Subscription sub : subscriptions) {
            if (sub.matches(rec.name)) {
                try {
                    sub.listener.onEvent(rec);
                } catch (Throwable ignored) {}
            }
        }
        return rec;
    }

    /**
     * 订阅事件并返回可释放的 Disposer（类似 Cordis ctx.on）。
     */
    public Runnable subscribe(String pattern, Listener listener) {
        if (listener == null) return () -> {};
        final Subscription sub = new Subscription(pattern == null || pattern.isEmpty() ? "*" : pattern, listener);
        subscriptions.add(sub);
        return () -> subscriptions.remove(sub);
    }

    public JSONArray getHistoryJson(int limit) {
        int max = Math.max(1, Math.min(limit <= 0 ? 40 : limit, MAX_HISTORY));
        List<EventRecord> snapshot;
        synchronized (history) {
            snapshot = new ArrayList<>(Math.min(max, history.size()));
            int count = 0;
            for (EventRecord rec : history) {
                snapshot.add(rec);
                if (++count >= max) break;
            }
        }
        JSONArray arr = new JSONArray();
        for (EventRecord rec : snapshot) {
            arr.put(rec.toJson());
        }
        return arr;
    }

    public int getListenerCount() {
        return subscriptions.size();
    }
}
