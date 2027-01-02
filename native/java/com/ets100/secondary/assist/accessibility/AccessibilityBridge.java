package com.ets100.secondary.assist.accessibility;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import com.ets100.secondary.assist.AppLog;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 系统无障碍模式桥接层：仅向 AssistService 提供读屏节点与手势点击能力。
 * 悬浮窗、状态机、答题引擎都在 AssistService 中，其他两种控制模式不依赖本类。
 */
public class AccessibilityBridge extends android.accessibilityservice.AccessibilityService {
    private static final String TARGET_PKG = "com.ets100.secondary";
    private static final String TAG = AppLog.TAG;
    private static volatile AccessibilityBridge instance;

    public static AccessibilityBridge getInstance() { return instance; }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        AppLog.init(this);
        instance = this;
        AppLog.i(TAG, "系统无障碍服务已连接");
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                setServiceInfo(info);
            }
        } catch (Throwable ignored) {}
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}

    @Override
    public void onDestroy() {
        AppLog.i(TAG, "系统无障碍服务已断开");
        instance = null;
        super.onDestroy();
    }

    private static String packageOf(AccessibilityNodeInfo node) {
        if (node == null) return "";
        CharSequence p = node.getPackageName();
        return p == null ? "" : p.toString();
    }

    public static AccessibilityNodeInfo getTargetRootStatic() {
        AccessibilityBridge s = instance;
        if (s == null) return null;
        try {
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root != null && TARGET_PKG.equals(packageOf(root))) return root;
            List<AccessibilityWindowInfo> wins = s.getWindows();
            if (wins != null) {
                for (AccessibilityWindowInfo w : wins) {
                    if (w == null) continue;
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null && TARGET_PKG.equals(packageOf(r))) return r;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static boolean dispatchTapStatic(final int cx, final int cy) {
        final AccessibilityBridge s = instance;
        if (s == null) return false;
        final boolean[] result = {false};
        final CountDownLatch latch = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                try {
                    Path path = new Path();
                    path.moveTo(cx, cy);
                    GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(path, 0, 60);
                    GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
                    result[0] = s.dispatchGesture(gesture, null, null);
                } catch (Throwable ignored) {
                } finally {
                    latch.countDown();
                }
            }
        });
        try { latch.await(600, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        return result[0];
    }

    public static boolean globalBackStatic() {
        AccessibilityBridge s = instance;
        if (s == null) return false;
        try { return s.performGlobalAction(GLOBAL_ACTION_BACK); } catch (Throwable e) { return false; }
    }
}
