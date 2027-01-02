package com.ets100.secondary.assist;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 应用内日志：同时输出到 logcat 与本地滚动文件，方便在手机上排查问题。
 *
 * <p>日志保存在应用私有目录 files/logs/assist.log，单个文件上限 256 KB，
 * 超出后滚动为 assist.log.1 / assist.log.2（最多保留 2 个备份，合计不超过约 768 KB）。
 * 日志只保存在本机，不会上传。主界面「运行日志」卡片支持查看、复制、导出与清空。</p>
 *
 * <p>未初始化（未拿到 Context）时只写 logcat，不影响原有行为。</p>
 */
public final class AppLog {
    public static final String TAG = WordBank.TAG;
    private static final String DIR_NAME = "logs";
    private static final String FILE_NAME = "assist.log";
    private static final int MAX_BACKUPS = 2;
    private static final long MAX_FILE_BYTES = 256L * 1024L;
    private static final int MAX_MESSAGE_CHARS = 16000;

    private static final Object LOCK = new Object();
    private static volatile Context appContext;
    private static boolean announced = false;

    private AppLog() {}

    /** 初始化日志目录；可在任意线程多次调用，只需传入 Application 或任意 Context。 */
    public static void init(Context ctx) {
        if (ctx == null) return;
        boolean first;
        synchronized (LOCK) {
            try {
                Context app = ctx.getApplicationContext();
                appContext = app == null ? ctx : app;
            } catch (Throwable e) {
                appContext = ctx;
            }
            first = !announced && appContext != null;
            announced = true;
        }
        if (first) i(TAG, "运行日志已就绪：" + getLogFile());
    }

    public static File getLogFile() {
        Context c = appContext;
        if (c == null) return null;
        try {
            return new File(new File(c.getFilesDir(), DIR_NAME), FILE_NAME);
        } catch (Throwable e) {
            return null;
        }
    }

    public static void i(String tag, String msg) { write('I', tag, msg, null); }

    public static void w(String tag, String msg) { write('W', tag, msg, null); }

    public static void w(String tag, String msg, Throwable tr) { write('W', tag, msg, tr); }

    public static void e(String tag, String msg) { write('E', tag, msg, null); }

    public static void e(String tag, String msg, Throwable tr) { write('E', tag, msg, tr); }

    public static void d(String tag, String msg) { write('D', tag, msg, null); }

    private static void write(char level, String tag, String msg, Throwable tr) {
        String safeTag = tag == null ? TAG : tag;
        String text = msg == null ? "" : msg;
        if (text.length() > MAX_MESSAGE_CHARS) text = text.substring(0, MAX_MESSAGE_CHARS) + "…";
        try {
            if (level == 'E') Log.e(safeTag, text, tr);
            else if (level == 'W') {
                if (tr != null) Log.w(safeTag, text, tr);
                else Log.w(safeTag, text);
            } else if (level == 'D') Log.d(safeTag, text);
            else Log.i(safeTag, text);
        } catch (Throwable ignored) {}
        String line = formatLine(level, safeTag, text, tr);
        synchronized (LOCK) {
            try {
                File file = getLogFile();
                if (file == null) return;
                File dir = file.getParentFile();
                if (dir != null && !dir.exists()) dir.mkdirs();
                rotateIfNeeded(dir, file, line.getBytes(StandardCharsets.UTF_8).length);
                FileOutputStream out = new FileOutputStream(file, true);
                try {
                    out.write(line.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } finally {
                    try { out.close(); } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {
                // 文件写入失败（存储满、权限异常等）不影响业务逻辑，logcat 仍保留记录
            }
        }
    }

    private static String formatLine(char level, String tag, String text, Throwable tr) {
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
        StringBuilder sb = new StringBuilder(text.length() + 80);
        sb.append(ts).append(' ').append(level).append('/').append(tag).append(": ").append(text);
        if (tr != null) {
            try {
                StringWriter sw = new StringWriter();
                tr.printStackTrace(new PrintWriter(sw));
                String[] lines = sw.toString().replace("\r", "").split("\n");
                for (String l : lines) sb.append('\n').append("    ").append(l);
            } catch (Throwable ignored) {}
        }
        sb.append('\n');
        return sb.toString();
    }

    private static void rotateIfNeeded(File dir, File current, long incomingBytes) {
        try {
            if (!current.exists() || current.length() + incomingBytes <= MAX_FILE_BYTES) return;
            File oldest = new File(dir, FILE_NAME + "." + MAX_BACKUPS);
            if (oldest.exists()) oldest.delete();
            for (int i = MAX_BACKUPS - 1; i >= 1; i--) {
                File src = new File(dir, FILE_NAME + "." + i);
                if (src.exists()) src.renameTo(new File(dir, FILE_NAME + "." + (i + 1)));
            }
            current.renameTo(new File(dir, FILE_NAME + ".1"));
        } catch (Throwable ignored) {}
    }

    /** 按时间顺序读取全部日志（旧备份 → 当前文件）。 */
    public static String readAll() {
        synchronized (LOCK) {
            File current = getLogFile();
            if (current == null) return "";
            File dir = current.getParentFile();
            if (dir == null) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = MAX_BACKUPS; i >= 1; i--) {
                File f = new File(dir, FILE_NAME + "." + i);
                if (f.exists()) sb.append(readUtf8(f));
            }
            if (current.exists()) sb.append(readUtf8(current));
            return sb.toString();
        }
    }

    /** 读取最近 maxChars 个字符的日志；maxChars <= 0 时返回全部。 */
    public static String readTail(int maxChars) {
        String all = readAll();
        if (maxChars <= 0 || all.length() <= maxChars) return all;
        int start = all.length() - maxChars;
        int nl = all.indexOf('\n', start);
        if (nl >= 0 && nl + 1 < all.length()) start = nl + 1;
        return all.substring(start);
    }

    /** 删除当前日志与全部滚动备份。 */
    public static boolean clear() {
        synchronized (LOCK) {
            File current = getLogFile();
            if (current == null) return false;
            File dir = current.getParentFile();
            if (dir == null) return false;
            boolean ok = true;
            for (int i = 0; i <= MAX_BACKUPS; i++) {
                File f = i == 0 ? current : new File(dir, FILE_NAME + "." + i);
                if (f.exists() && !f.delete()) ok = false;
            }
            return ok;
        }
    }

    private static String readUtf8(File file) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable e) {
            return "";
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }
}
