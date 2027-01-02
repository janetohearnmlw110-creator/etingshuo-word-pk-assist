package com.ets100.secondary.assist;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 应用内日志收集器：在保留 logcat 输出的同时，把日志写入内存环形缓冲，
 * 供主界面「运行日志」卡片查看。日志只保存在本进程内存中，不上传、不落盘。
 */
public final class AppLog {
    public static final int MAX_ENTRIES = 300;

    private static final ArrayDeque<Entry> ENTRIES = new ArrayDeque<>();
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();

    private AppLog() {}

    public interface Listener {
        void onLogChanged();
    }

    public static final class Entry {
        public final long time;
        public final String level;
        public final String tag;
        public final String message;

        Entry(long time, String level, String tag, String message) {
            this.time = time;
            this.level = level;
            this.tag = tag;
            this.message = message;
        }

        public String format() {
            String stamp = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new Date(time));
            return stamp + " " + level + " " + message;
        }
    }

    public static void v(String tag, String msg) { add("V", tag, msg, null); }
    public static void d(String tag, String msg) { add("D", tag, msg, null); }
    public static void i(String tag, String msg) { add("I", tag, msg, null); }
    public static void w(String tag, String msg) { add("W", tag, msg, null); }
    public static void e(String tag, String msg) { add("E", tag, msg, null); }

    public static void v(String tag, String msg, Throwable tr) { add("V", tag, msg, tr); }
    public static void d(String tag, String msg, Throwable tr) { add("D", tag, msg, tr); }
    public static void i(String tag, String msg, Throwable tr) { add("I", tag, msg, tr); }
    public static void w(String tag, String msg, Throwable tr) { add("W", tag, msg, tr); }
    public static void e(String tag, String msg, Throwable tr) { add("E", tag, msg, tr); }

    public static void wtf(String tag, String msg) { add("E", tag, msg, null); }
    public static void wtf(String tag, String msg, Throwable tr) { add("E", tag, msg, tr); }

    private static void add(String level, String tag, String msg, Throwable tr) {
        // 仍然输出到 logcat，便于 adb 调试
        if (tr == null) {
            switch (level) {
                case "V": android.util.Log.v(tag, msg); break;
                case "D": android.util.Log.d(tag, msg); break;
                case "W": android.util.Log.w(tag, msg); break;
                case "E": android.util.Log.e(tag, msg); break;
                default: android.util.Log.i(tag, msg); break;
            }
        } else {
            switch (level) {
                case "V": android.util.Log.v(tag, msg, tr); break;
                case "D": android.util.Log.d(tag, msg, tr); break;
                case "W": android.util.Log.w(tag, msg, tr); break;
                case "E": android.util.Log.e(tag, msg, tr); break;
                default: android.util.Log.i(tag, msg, tr); break;
            }
        }

        String text = msg == null ? "" : msg;
        if (tr != null) {
            String detail = tr.toString();
            text = text.isEmpty() ? detail : text + "（" + detail + "）";
        }
        Entry entry = new Entry(System.currentTimeMillis(), level, tag == null ? "" : tag, text);
        synchronized (ENTRIES) {
            ENTRIES.addLast(entry);
            while (ENTRIES.size() > MAX_ENTRIES) ENTRIES.removeFirst();
        }
        notifyListeners();
    }

    /** 按时间顺序返回当前缓冲区的副本（最旧在前）。 */
    public static List<Entry> snapshot() {
        synchronized (ENTRIES) {
            return new ArrayList<>(ENTRIES);
        }
    }

    /** 返回最近 max 条日志（按时间顺序，最旧在前）。 */
    public static List<Entry> tail(int max) {
        synchronized (ENTRIES) {
            int count = Math.min(Math.max(0, max), ENTRIES.size());
            ArrayList<Entry> all = new ArrayList<>(ENTRIES);
            return new ArrayList<>(all.subList(all.size() - count, all.size()));
        }
    }

    public static int size() {
        synchronized (ENTRIES) {
            return ENTRIES.size();
        }
    }

    public static void clear() {
        synchronized (ENTRIES) {
            ENTRIES.clear();
        }
        notifyListeners();
    }

    public static void addListener(Listener listener) {
        if (listener != null && !LISTENERS.contains(listener)) LISTENERS.add(listener);
    }

    public static void removeListener(Listener listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    private static void notifyListeners() {
        for (Listener listener : LISTENERS) {
            try { listener.onLogChanged(); } catch (Throwable ignored) {}
        }
    }
}
