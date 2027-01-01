package com.stardust.autojs.core.accessibility;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 薄桥接层：只负责向 AssistService 提供系统无障碍的读屏/手势能力。
 * 悬浮窗、状态机、词库等都在 AssistService 中，因此三种控制模式可共用同一套逻辑。
 */
public class AccessibilityService extends android.accessibilityservice.AccessibilityService {
    private static final String TARGET_PKG = "com.ets100.secondary";
    private static volatile AccessibilityService instance;

    public static AccessibilityService getInstance() { return instance; }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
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
        instance = null;
        super.onDestroy();
    }

    private static String packageOf(AccessibilityNodeInfo node) {
        if (node == null) return "";
        CharSequence p = node.getPackageName();
        return p == null ? "" : p.toString();
    }

    public static AccessibilityNodeInfo getTargetRootStatic() {
        AccessibilityService s = instance;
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
        final AccessibilityService s = instance;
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
        AccessibilityService s = instance;
        if (s == null) return false;
        try { return s.performGlobalAction(GLOBAL_ACTION_BACK); } catch (Throwable e) { return false; }
    }
}
