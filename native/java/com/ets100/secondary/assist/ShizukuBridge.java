package com.ets100.secondary.assist;

import android.content.Context;
import android.content.pm.PackageManager;
import android.util.Log;

import rikka.shizuku.Shizuku;

/**
 * Shizuku 控制后端：通过 Shizuku 的 shell 身份执行 input / uiautomator 等命令。
 * 仅在用户选择 Shizuku 模式时使用；未安装或未授权时安全降级为空输出。
 */
public final class ShizukuBridge {
    private static final String TAG = WordBank.TAG;
    private static final int REQUEST_CODE = 1001;
    private static boolean initialized = false;
    private static volatile String lastStatus = "未初始化";

    private ShizukuBridge() {}

    public static synchronized void init(Context ctx) {
        if (initialized) return;
        initialized = true;
        try {
            Shizuku.addBinderReceivedListenerSticky(new Shizuku.OnBinderReceivedListener() {
                @Override public void onBinderReceived() {
                    lastStatus = "Shizuku 服务已连接";
                    Log.i(TAG, lastStatus);
                }
            });
            Shizuku.addBinderDeadListener(new Shizuku.OnBinderDeadListener() {
                @Override public void onBinderDead() {
                    lastStatus = "Shizuku 服务已断开";
                    Log.i(TAG, lastStatus);
                }
            });
            Shizuku.addRequestPermissionResultListener(new Shizuku.OnRequestPermissionResultListener() {
                @Override public void onRequestPermissionResult(int requestCode, int grantResult) {
                    if (requestCode != REQUEST_CODE) return;
                    lastStatus = grantResult == PackageManager.PERMISSION_GRANTED ? "已获得 Shizuku 授权" : "Shizuku 授权被拒绝";
                    Log.i(TAG, lastStatus);
                }
            });
        } catch (Throwable e) {
            lastStatus = "Shizuku API 初始化失败：" + e;
            Log.w(TAG, lastStatus);
        }
    }

    public static boolean isBinderAlive() {
        try { return Shizuku.pingBinder(); } catch (Throwable e) { return false; }
    }

    public static boolean hasPermission() {
        try { return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; } catch (Throwable e) { return false; }
    }

    public static boolean isReady() {
        return isBinderAlive() && hasPermission();
    }

    public static void requestPermission() {
        try {
            if (!isBinderAlive()) { lastStatus = "Shizuku 未运行"; return; }
            Shizuku.requestPermission(REQUEST_CODE);
            lastStatus = "已请求 Shizuku 授权，请在弹窗中允许";
        } catch (Throwable e) {
            lastStatus = "请求 Shizuku 授权失败：" + e;
        }
    }

    public static String statusText() {
        if (!isBinderAlive()) return "未检测到运行中的 Shizuku（请先安装并启动 Shizuku）";
        if (!hasPermission()) return "Shizuku 已连接，但尚未授权（点「请求授权」）";
        return "Shizuku 已连接并已授权";
    }

    public static String lastStatus() { return lastStatus; }

    /** 以 shell 身份执行命令，返回合并后的标准输出；失败返回空串。 */
    public static String exec(String cmd) {
        if (!isReady()) return "";
        try {
            final Process p = Shizuku.newProcess(new String[]{"/system/bin/sh", "-c", cmd + " 2>&1"}, null, null);
            final StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        java.io.InputStream in = p.getInputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
                    } catch (Throwable ignored) {}
                }
            }, "ets-shizuku-read");
            reader.start();
            reader.join(6000);
            if (reader.isAlive()) {
                try { p.destroy(); } catch (Throwable ignored) {}
                return sb.toString();
            }
            try { p.waitFor(); } catch (Throwable ignored) {}
            return sb.toString();
        } catch (Throwable e) {
            Log.w(TAG, "Shizuku 执行失败：" + e);
            return "";
        }
    }
}
