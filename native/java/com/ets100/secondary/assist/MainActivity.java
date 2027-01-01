package com.ets100.secondary.assist;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.stardust.autojs.core.accessibility.AccessibilityService;

import java.util.List;

/**
 * 原生版入口：权限引导、状态展示、显示悬浮窗。
 */
public class MainActivity extends Activity {
    private TextView statusView;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            updateStatus();
            ui.postDelayed(this, 1000);
        }
    };

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView text(String s, float sp, int color, int gravity) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (gravity != 0) tv.setGravity(gravity);
        return tv;
    }

    private TextView button(String label, int bgColor) {
        TextView b = text(label, 16, Color.WHITE, Gravity.CENTER);
        b.setBackground(rounded(bgColor, 12));
        b.setPadding(dp(16), dp(14), dp(16), dp(14));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF0F172A);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(28), dp(22), dp(24));
        scroll.addView(root);

        TextView title = text("E听说自动答题", 26, 0xFFF8FAFC, 0);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        TextView sub = text("原生 Android 版 v3.0.0 · 不再依赖 AutoX.js", 13, 0xFF94A3B8, 0);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(4); subLp.bottomMargin = dp(18);
        root.addView(sub, subLp);

        statusView = text("", 15, 0xFFE2E8F0, 0);
        statusView.setBackground(rounded(0xFF1E293B, 12));
        statusView.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.addView(statusView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView steps = text(
                "使用步骤\n" +
                "1. 点「开启悬浮窗权限」，允许显示在其他应用上层。\n" +
                "2. 点「开启无障碍服务」，在系统列表中找到「E听说自动答题」并打开。\n" +
                "3. 点「显示悬浮窗」，回到 E听说中学 → 单词PK → 看到「开始PK」。\n" +
                "4. 点悬浮窗「开始」，脚本会自动开始 PK、答题、结算并连续开局。\n\n" +
                "提示：原生版沿用旧版的无障碍服务组件名和签名，覆盖安装后系统可能保留已开启状态；若显示未开启，按第 2 步重新打开即可。已自动收录的词库会保留。",
                13, 0xFFCBD5E1, 0);
        steps.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams stepsLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stepsLp.topMargin = dp(18); stepsLp.bottomMargin = dp(18);
        root.addView(steps, stepsLp);

        TextView btnOverlay = button("① 开启悬浮窗权限", 0xFF2563EB);
        btnOverlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                } catch (Throwable e) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
                }
            }
        });
        root.addView(btnOverlay, buttonLp());

        TextView btnAccess = button("② 开启无障碍服务", 0xFF7C3AED);
        btnAccess.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Toast.makeText(MainActivity.this, "请在列表中找到「E听说自动答题」并开启", Toast.LENGTH_LONG).show();
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        });
        root.addView(btnAccess, buttonLp());

        TextView btnShow = button("③ 显示悬浮窗", 0xFF16A34A);
        btnShow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!Settings.canDrawOverlays(MainActivity.this)) {
                    Toast.makeText(MainActivity.this, "请先开启悬浮窗权限", Toast.LENGTH_SHORT).show();
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                    return;
                }
                if (AccessibilityService.showPanelFromActivity()) {
                    Toast.makeText(MainActivity.this, "悬浮窗已显示，请切到 E听说中学开始", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this, "无障碍服务尚未连接，请先完成第 2 步", Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(btnShow, buttonLp());

        TextView btnOpen = button("打开 E听说中学", 0xFF334155);
        btnOpen.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent launch = getPackageManager().getLaunchIntentForPackage("com.ets100.secondary");
                if (launch == null) {
                    Toast.makeText(MainActivity.this, "未安装 E听说中学", Toast.LENGTH_SHORT).show();
                } else {
                    startActivity(launch);
                }
            }
        });
        root.addView(btnOpen, buttonLp());

        TextView footer = text("MIT + NO CLAUDE License (MITNC-1.0) · 仅供自己有权使用的练习场景", 11, 0xFF64748B, Gravity.CENTER);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = dp(16);
        root.addView(footer, footerLp);

        setContentView(scroll);
    }

    private LinearLayout.LayoutParams buttonLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        return lp;
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.removeCallbacks(refresh);
        ui.post(refresh);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(refresh);
    }

    private boolean isAccessibilityEnabled() {
        try {
            AccessibilityManager am = (AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            List<AccessibilityServiceInfo> list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            if (list != null) {
                for (AccessibilityServiceInfo info : list) {
                    ResolveInfo ri = info.getResolveInfo();
                    if (ri != null && ri.serviceInfo != null
                            && getPackageName().equals(ri.serviceInfo.packageName)
                            && ri.serviceInfo.name != null
                            && ri.serviceInfo.name.endsWith("AccessibilityService")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void updateStatus() {
        boolean overlay = Settings.canDrawOverlays(this);
        boolean access = isAccessibilityEnabled();
        boolean connected = AccessibilityService.getInstance() != null;
        statusView.setText("悬浮窗权限：" + (overlay ? "已开启 ✓" : "未开启 ✗")
                + "\n无障碍服务：" + (access ? "已开启 ✓" : "未开启 ✗")
                + "\n服务连接：" + (connected ? "已连接 ✓" : "未连接 ✗")
                + (AccessibilityService.isRunningInService() ? "\n当前状态：自动答题运行中" : ""));
        statusView.setTextColor(overlay && access ? 0xFF86EFAC : 0xFFFDE68A);
    }
}
