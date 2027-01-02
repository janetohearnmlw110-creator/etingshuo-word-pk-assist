package com.ets100.secondary.assist.wireless;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;

import com.ets100.secondary.assist.AppLog;
import com.ets100.secondary.assist.WordBank;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 自建无线调试（Android 11+ ADB over Wi-Fi）控制通道：
 * 1) 用 6 位配对码完成 SPAKE2 配对，把本机生成的 adb 公钥写入设备白名单；
 * 2) 直连无线调试端口，STLS 升级 TLS 后以 shell 身份执行 uiautomator / input 命令。
 * 不依赖 Shizuku、不依赖电脑或 AutoX.js。
 */
public final class WirelessDebug {
    private static final String TAG = WordBank.TAG;
    private static final Object LOCK = new Object();
    private static AdbClient client;
    private static Context appCtx;
    private static String lastHost = "127.0.0.1";
    private static int lastPort = 0;
    private static volatile String lastError = "";

    private WirelessDebug() {}

    public static void init(Context ctx) {
        appCtx = ctx.getApplicationContext();
    }

    public static class PairResult {
        public final boolean ok;
        public final String message;
        public PairResult(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    public static PairResult pair(Context ctx, String host, int pairPort, String code) {
        init(ctx);
        try {
            AdbPairClient.Result r = AdbPairClient.pair(ctx, host, pairPort, code);
            if (r.ok) lastError = "";
            else lastError = r.message;
            return new PairResult(r.ok, r.message);
        } catch (Throwable t) {
            lastError = "配对失败：" + t.getMessage();
            return new PairResult(false, lastError);
        }
    }

    public static boolean isConnected() {
        synchronized (LOCK) { return client != null; }
    }

    public static String lastError() { return lastError; }

    public static String endpoint() {
        synchronized (LOCK) { return client == null ? "" : lastHost + ":" + lastPort; }
    }

    public static boolean connect(Context ctx, String host, int port) {
        init(ctx);
        synchronized (LOCK) {
            closeLocked();
            if (port <= 0) { lastError = "无线调试端口无效"; return false; }
            String h = (host == null || host.trim().isEmpty()) ? "127.0.0.1" : host.trim();
            if (connectLocked(ctx, h, port)) return true;
            if (!h.equals("127.0.0.1") && connectLocked(ctx, "127.0.0.1", port)) return true;
            if (!h.equals("::1") && connectLocked(ctx, "::1", port)) return true;
            if (lastError.isEmpty()) lastError = "连接失败：请确认无线调试已开启且端口正确";
            return false;
        }
    }

    private static boolean connectLocked(Context ctx, String host, int port) {
        try {
            AdbIdentity.Identity id = AdbIdentity.get(ctx);
            AdbClient c = new AdbClient();
            c.tls = false;
            c.setClientCert(id.key, id.certPem);
            if (c.connect(host, port, id.key)) {
                client = c;
                lastHost = host;
                lastPort = port;
                lastError = "";
                AppLog.i(TAG, "无线调试已连接：" + host + ":" + port);
                return true;
            }
        } catch (Throwable t) {
            lastError = "连接失败：" + shortMsg(t);
            AppLog.d(TAG, "connect " + host + ":" + port + " failed: " + shortMsg(t));
        }
        return false;
    }

    private static void closeLocked() {
        if (client != null) {
            try { client.close(); } catch (Throwable ignored) {}
            client = null;
        }
    }

    public static void disconnect() {
        synchronized (LOCK) { closeLocked(); }
    }

    /** 执行 shell 命令；断线时自动用上次端点重连一次。 */
    public static String shell(String cmd) {
        synchronized (LOCK) {
            if (client == null) return "";
            try {
                return client.shell(cmd);
            } catch (Throwable t) {
                lastError = "命令执行失败：" + shortMsg(t);
                closeLocked();
                if (appCtx != null && lastPort > 0) {
                    if (connectLocked(appCtx, lastHost, lastPort)) {
                        try { return client.shell(cmd); } catch (Throwable t2) { lastError = "重连后仍失败：" + shortMsg(t2); closeLocked(); }
                    }
                }
                return "";
            }
        }
    }

    private static String shortMsg(Throwable t) {
        String m = t == null ? "" : t.getMessage();
        return m == null || m.isEmpty() ? String.valueOf(t) : m;
    }

    // ------------------------------------------------------------------ mDNS 发现

    public static int discoverPairPort(Context ctx) {
        int p = discoverPort(ctx, "_adb-tls-pairing._tcp.");
        if (p <= 0) p = discoverPort(ctx, "_adb-tls-pairing");
        return p;
    }

    public static int discoverConnectPort(Context ctx) {
        int p = discoverPort(ctx, "_adb-tls-connect._tcp.");
        if (p <= 0) p = discoverPort(ctx, "_adb-tls-connect");
        return p;
    }

    private static int discoverPort(Context ctx, String serviceType) {
        try {
            final int[] found = {-1};
            final CountDownLatch latch = new CountDownLatch(1);
            final NsdManager nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
            if (nsd == null) return -1;
            final NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String regType) {}
                @Override public void onServiceFound(NsdServiceInfo info) {
                    int p = info.getPort();
                    if (p > 0) { found[0] = p; latch.countDown(); }
                }
                @Override public void onServiceLost(NsdServiceInfo info) {}
                @Override public void onDiscoveryStopped(String serviceType) {}
                @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) { latch.countDown(); }
                @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
            };
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener);
            latch.await(2500, TimeUnit.MILLISECONDS);
            try { nsd.stopServiceDiscovery(listener); } catch (Throwable ignored) {}
            return found[0];
        } catch (Throwable t) {
            AppLog.d(TAG, "mDNS 发现失败：" + shortMsg(t));
            return -1;
        }
    }

    /** 轻量探测：回环端口是否可连（用于“已连接”状态判断）。 */
    public static boolean canConnectLoopback(int port) {
        for (String host : new String[]{"127.0.0.1", "::1"}) {
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(host, port), 250);
                s.close();
                return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }
}
