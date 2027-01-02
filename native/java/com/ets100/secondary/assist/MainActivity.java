package com.ets100.secondary.assist;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import com.ets100.secondary.assist.wireless.WirelessDebug;

import java.util.List;

/**
 * 原生版入口：三种控制模式（系统无障碍 / Shizuku / 自建无线调试）的选择、授权与状态页。
 */
public class MainActivity extends Activity {
    private TextView statusView;
    private TextView accessStatus, shizukuStatus, wirelessStatus;
    private LinearLayout accessPanel, shizukuPanel, wirelessPanel;
    private RadioButton rbAccess, rbShizuku, rbWireless;
    private String pendingExportJson;
    private String pendingLogText;
    private String lastStatusText = "";
    private String lastAccessText = "";
    private String lastShizukuText = "";
    private String lastWirelessText = "";

    private static final int REQUEST_EXPORT = 4001;
    private static final int REQUEST_IMPORT = 4002;
    private static final int REQUEST_EXPORT_LOG = 4003;
    private static final int LOG_VIEW_MAX_CHARS = 40000;
    private static final String TAG = AppLog.TAG;
    private EditText etPairPort, etPairCode, etConnectPort, etHost;
    private CheckBox cbOnline;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean settingMode = false;

    private static final String PREFS = "assist";
    private static final String KEY_CONNECT_PORT = "wireless_connect_port";
    private static final String KEY_HOST = "wireless_host";
    private static final String TARGET_PKG = "com.ets100.secondary";
    private static final String TARGET_LAUNCH_ACTIVITY = "com.ets100.secondary.ui.main.SplashScreenActivity";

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

    private GradientDrawable outlined(int fill, int stroke, int radiusDp, int strokeDp) {
        GradientDrawable d = rounded(fill, radiusDp);
        d.setStroke(dp(strokeDp), stroke);
        return d;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(15), dp(16), dp(15));
        c.setBackground(outlined(0xFF1E293B, 0xFF2B3A4F, 16, 1));
        return c;
    }

    private TextView sectionTitle(String label) {
        TextView tv = text(label, 12, 0xFF7DD3FC, 0);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setLetterSpacing(0.08f);
        return tv;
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
        TextView b = text(label, 15, Color.WHITE, Gravity.CENTER);
        b.setTypeface(null, Typeface.BOLD);
        b.setBackground(rounded(bgColor, 12));
        b.setPadding(dp(14), dp(12), dp(14), dp(12));
        b.setMinHeight(dp(46));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private EditText edit(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0xFF94A3B8);
        e.setTextColor(0xFFF8FAFC);
        e.setTextSize(14);
        e.setInputType(inputType);
        e.setSingleLine(true);
        e.setBackground(outlined(0xFF0F172A, 0xFF334155, 10, 1));
        e.setPadding(dp(12), dp(11), dp(12), dp(11));
        return e;
    }

    private LinearLayout.LayoutParams lp(int h, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, h);
        p.topMargin = dp(top);
        return p;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppLog.init(this);
        AppLog.i(TAG, "主界面已打开");
        ShizukuBridge.init(this);
        WirelessDebug.init(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(0xFF0B1220);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(22), dp(18), dp(28));
        scroll.addView(root);

        TextView eyebrow = text("E听说中学 · 单词PK 助手", 12, 0xFF5EEAD4, 0);
        eyebrow.setTypeface(null, Typeface.BOLD);
        eyebrow.setLetterSpacing(0.08f);
        root.addView(eyebrow);

        TextView title = text("E听说自动答题", 28, 0xFFF8FAFC, 0);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title, lp(-2, 2));
        root.addView(text("原生 Android 版 v3.2.5 · 三种控制模式", 12, 0xFF94A3B8, 0), lp(-2, 4));

        // ---------------- 运行状态 ----------------
        LinearLayout statusCard = card();
        statusCard.addView(sectionTitle("运行状态"));
        statusView = text("", 13, 0xFFE2E8F0, 0);
        statusView.setLineSpacing(dp(3), 1f);
        statusCard.addView(statusView, lp(-2, 8));
        root.addView(statusCard, lp(-2, 16));

        TextView btnStar = button("⭐ 觉得好用？给个 Star 支持更新", 0xFFF59E0B);
        btnStar.setTextColor(0xFF111827);
        btnStar.setTextSize(14);
        btnStar.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                            "https://github.com/janetohearnmlw110-creator/etingshuo-word-pk-assist")));
                } catch (Throwable e) {
                    toast("打开 GitHub 失败");
                }
            }
        });
        root.addView(btnStar, lp(-2, 12));

        // ---------------- 模式选择 ----------------
        root.addView(sectionTitle("控制模式"), lp(-2, 22));
        LinearLayout modeCard = card();
        modeCard.setPadding(dp(10), dp(4), dp(10), dp(4));

        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        rbAccess = radio("① 系统无障碍 · 最快，无需额外安装");
        rbShizuku = radio("② Shizuku · 需安装并授权");
        rbWireless = radio("③ 自建无线调试 · Android 11+");
        group.addView(rbAccess);
        group.addView(rbShizuku);
        group.addView(rbWireless);
        modeCard.addView(group);
        root.addView(modeCard, lp(-2, 8));

        // ---------------- 无障碍面板 ----------------
        accessPanel = card();
        accessStatus = text("", 13, 0xFFE2E8F0, 0);
        accessStatus.setLineSpacing(dp(2), 1f);
        accessPanel.addView(accessStatus);
        TextView btnAccess = button("开启系统无障碍服务", 0xFF0D9488);
        btnAccess.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Toast.makeText(MainActivity.this, "请在列表中找到「E听说自动答题」并开启", Toast.LENGTH_LONG).show();
                try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
                catch (Throwable e) { toast("无法打开无障碍设置"); }
            }
        });
        accessPanel.addView(btnAccess, lp(-2, 12));
        accessPanel.addView(text("说明：无障碍模式使用系统读屏节点，速度最快；升级后若系统仍显示已开启但无法使用，请关闭再重新开启一次。", 12, 0xFF94A3B8, 0), lp(-2, 10));
        root.addView(accessPanel, lp(-2, 10));

        // ---------------- Shizuku 面板 ----------------
        shizukuPanel = card();
        shizukuStatus = text("", 13, 0xFFE2E8F0, 0);
        shizukuStatus.setLineSpacing(dp(2), 1f);
        shizukuPanel.addView(shizukuStatus);

        LinearLayout shButtons = new LinearLayout(this);
        shButtons.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnOpenShizuku = button("打开 Shizuku", 0xFF334155);
        btnOpenShizuku.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                if (i == null) toast("未安装 Shizuku，请先安装并启动它");
                else startActivity(i);
            }
        });
        TextView btnRequestShizuku = button("请求授权", 0xFF2563EB);
        btnRequestShizuku.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ShizukuBridge.requestPermission();
                toast(ShizukuBridge.lastStatus());
                updateStatus();
            }
        });
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        shLp.rightMargin = dp(8);
        shButtons.addView(btnOpenShizuku, shLp);
        shButtons.addView(btnRequestShizuku, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        shizukuPanel.addView(shButtons, lp(-2, 12));
        shizukuPanel.addView(text("步骤：安装并启动 Shizuku（可用无线调试启动）→ 回到本应用点「请求授权」→ 在弹窗中允许。Shizuku 服务重启后需重新授权/启动。", 12, 0xFF94A3B8, 0), lp(-2, 10));
        root.addView(shizukuPanel, lp(-2, 10));

        // ---------------- 无线调试面板 ----------------
        wirelessPanel = card();
        wirelessStatus = text("", 13, 0xFFE2E8F0, 0);
        wirelessStatus.setLineSpacing(dp(2), 1f);
        wirelessPanel.addView(wirelessStatus);

        etPairPort = edit("配对端口（留空自动发现）", InputType.TYPE_CLASS_NUMBER);
        etPairCode = edit("6 位配对码", InputType.TYPE_CLASS_NUMBER);
        etConnectPort = edit("连接端口（无线调试主页显示的端口）", InputType.TYPE_CLASS_NUMBER);
        etHost = edit("连接地址（默认 127.0.0.1）", InputType.TYPE_CLASS_TEXT);
        wirelessPanel.addView(etPairPort, lp(-2, 12));
        wirelessPanel.addView(etPairCode, lp(-2, 8));
        wirelessPanel.addView(etConnectPort, lp(-2, 8));
        wirelessPanel.addView(etHost, lp(-2, 8));

        LinearLayout wButtons = new LinearLayout(this);
        wButtons.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnPair = button("配对", 0xFFD97706);
        TextView btnConnect = button("连接", 0xFF16A34A);
        TextView btnDisconnect = button("断开", 0xFF334155);
        btnPair.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doPair(); }
        });
        btnConnect.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doConnect(); }
        });
        btnDisconnect.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                WirelessDebug.disconnect();
                AppLog.i(TAG, "无线调试已断开");
                toast("无线调试已断开");
                updateStatus();
            }
        });
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        wLp.rightMargin = dp(6);
        wButtons.addView(btnPair, wLp);
        LinearLayout.LayoutParams wLp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        wLp2.rightMargin = dp(6);
        wButtons.addView(btnConnect, wLp2);
        wButtons.addView(btnDisconnect, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        wirelessPanel.addView(wButtons, lp(-2, 12));
        wirelessPanel.addView(text(
                "① 开发者选项 → 无线调试 → 使用配对码配对设备，把 6 位码填到上方（端口可留空自动发现），点「配对」。\n" +
                "② 关闭弹窗，把无线调试主页端口填入「连接端口」，点「连接」。\n" +
                "端口在重启无线调试后会变化，配对身份会保留，通常无需再次配对。",
                12, 0xFF94A3B8, 0), lp(-2, 10));
        root.addView(wirelessPanel, lp(-2, 10));

        // ---------------- 偏好与词库 ----------------
        root.addView(sectionTitle("偏好与词库"), lp(-2, 22));
        LinearLayout prefCard = card();
        cbOnline = new CheckBox(this);
        cbOnline.setText("在线词典兜底（本地未命中时联网查询有道）");
        cbOnline.setTextSize(13);
        cbOnline.setTextColor(0xFFE2E8F0);
        cbOnline.setButtonTintList(ColorStateList.valueOf(0xFF2DD4BF));
        cbOnline.setChecked(getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("online_lookup", true));
        cbOnline.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("online_lookup", isChecked).apply();
                AnswerEngine.ONLINE_LOOKUP = isChecked;
                toast(isChecked ? "在线词典兜底已开启" : "在线词典兜底已关闭（仅使用本地词库与本地规则）");
            }
        });
        prefCard.addView(cbOnline);

        LinearLayout backupRow = new LinearLayout(this);
        backupRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnExport = button("导出词库", 0xFF334155);
        btnExport.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    pendingExportJson = new WordBank(MainActivity.this).exportJson();
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("application/json");
                    i.putExtra(Intent.EXTRA_TITLE, "starter_unit_1_words.json");
                    startActivityForResult(i, REQUEST_EXPORT);
                } catch (Throwable e) {
                    toast("导出失败：" + e.getMessage());
                }
            }
        });
        TextView btnImport = button("导入词库", 0xFF334155);
        btnImport.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQUEST_IMPORT);
            }
        });
        LinearLayout.LayoutParams beLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        beLp.rightMargin = dp(8);
        backupRow.addView(btnExport, beLp);
        backupRow.addView(btnImport, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        prefCard.addView(backupRow, lp(-2, 10));
        prefCard.addView(text("备份自动收录的生词，换设备前建议先导出。", 11, 0xFF94A3B8, 0), lp(-2, 8));
        root.addView(prefCard, lp(-2, 8));

        // ---------------- 运行日志 ----------------
        root.addView(sectionTitle("运行日志"), lp(-2, 22));
        LinearLayout logCard = card();
        logCard.addView(text("记录服务启停、模式切换、对局状态与答题过程，仅保存在本机应用私有目录，不会上传。", 12, 0xFF94A3B8, 0));

        LinearLayout logRow = new LinearLayout(this);
        logRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnViewLog = button("查看日志", 0xFF334155);
        btnViewLog.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showLogDialog(); }
        });
        TextView btnExportLog = button("导出日志", 0xFF334155);
        btnExportLog.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exportLog(); }
        });
        LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        lvLp.rightMargin = dp(8);
        logRow.addView(btnViewLog, lvLp);
        logRow.addView(btnExportLog, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        logCard.addView(logRow, lp(-2, 10));

        TextView btnClearLog = button("清空日志", 0xFF334155);
        btnClearLog.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClearLog(); }
        });
        logCard.addView(btnClearLog, lp(-2, 8));
        logCard.addView(text("日志文件：应用私有目录 logs/assist.log，256 KB 自动滚动，最多保留约 768 KB。", 11, 0xFF94A3B8, 0), lp(-2, 8));
        root.addView(logCard, lp(-2, 8));

        // ---------------- 快速操作 ----------------
        root.addView(sectionTitle("快速操作"), lp(-2, 22));
        LinearLayout actionCard = card();
        TextView btnShow = button("显示悬浮窗并启动服务", 0xFF16A34A);
        btnShow.setTextSize(16);
        btnShow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showOverlay(); }
        });
        actionCard.addView(btnShow);

        TextView btnOpen = button("打开 E听说中学", 0xFF334155);
        btnOpen.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openTargetApp();
            }
        });
        actionCard.addView(btnOpen, lp(-2, 10));
        actionCard.addView(text("建议从 E听说中学 → 单词PK 首页启动，识别更稳定。", 11, 0xFF94A3B8, 0), lp(-2, 10));
        root.addView(actionCard, lp(-2, 8));

        root.addView(text("MIT + NO CLAUDE License (MITNC-1.0) · 仅供自己有权使用的练习场景", 11, 0xFF64748B, Gravity.CENTER), lp(-2, 20));

        setContentView(scroll);

        int savedMode = AssistService.savedMode(this);
        settingMode = true;
        if (savedMode == AssistService.MODE_SHIZUKU) rbShizuku.setChecked(true);
        else if (savedMode == AssistService.MODE_WIRELESS) rbWireless.setChecked(true);
        else rbAccess.setChecked(true);
        settingMode = false;

        group.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup g, int checkedId) {
                if (settingMode) return;
                int m = checkedId == rbShizuku.getId() ? AssistService.MODE_SHIZUKU
                        : checkedId == rbWireless.getId() ? AssistService.MODE_WIRELESS
                        : AssistService.MODE_ACCESSIBILITY;
                AssistService.setMode(MainActivity.this, m);
                updateModePanels();
                updateStatus();
            }
        });

        String savedPort = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CONNECT_PORT, "");
        etConnectPort.setText(savedPort);
        etHost.setText(getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_HOST, "127.0.0.1"));
        updateModePanels();
        updateStatus();
    }

    private RadioButton radio(String label) {
        RadioButton rb = new RadioButton(this);
        rb.setText(label);
        rb.setTextSize(14);
        rb.setTextColor(0xFFE2E8F0);
        rb.setPadding(0, dp(9), 0, dp(9));
        int[][] states = new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}};
        rb.setButtonTintList(new ColorStateList(states, new int[]{0xFF2DD4BF, 0xFF64748B}));
        return rb;
    }

    private int selectedMode() {
        if (rbShizuku != null && rbShizuku.isChecked()) return AssistService.MODE_SHIZUKU;
        if (rbWireless != null && rbWireless.isChecked()) return AssistService.MODE_WIRELESS;
        return AssistService.MODE_ACCESSIBILITY;
    }

    private void updateModePanels() {
        int m = selectedMode();
        accessPanel.setVisibility(m == AssistService.MODE_ACCESSIBILITY ? View.VISIBLE : View.GONE);
        shizukuPanel.setVisibility(m == AssistService.MODE_SHIZUKU ? View.VISIBLE : View.GONE);
        wirelessPanel.setVisibility(m == AssistService.MODE_WIRELESS ? View.VISIBLE : View.GONE);
    }

    private void doPair() {
        final String code = etPairCode.getText().toString().trim();
        if (code.length() != 6) { toast("请输入 6 位配对码"); return; }
        final int typedPort = parseInt(etPairPort.getText().toString());
        final String pairHost = etHost.getText().toString().trim();
        if (typedPort <= 0 && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}, 3001);
            toast("请允许「附近设备」权限以自动发现配对端口，或手动填写配对端口");
            return;
        }
        wirelessStatus.setText("正在配对…");
        AppLog.i(TAG, "开始无线调试配对：host=" + (pairHost.isEmpty() ? "127.0.0.1" : pairHost)
                + "，配对端口=" + (typedPort > 0 ? String.valueOf(typedPort) : "自动发现"));
        new Thread(new Runnable() {
            @Override public void run() {
                int port = typedPort > 0 ? typedPort : WirelessDebug.discoverPairPort(MainActivity.this);
                if (port <= 0) {
                    AppLog.w(TAG, "无线调试配对失败：未发现配对端口");
                    ui.post(new Runnable() { @Override public void run() {
                        wirelessStatus.setText("未发现配对端口：请打开「使用配对码配对设备」弹窗，并手动填写弹窗里的端口后重试。");
                    } });
                    return;
                }
                final WirelessDebug.PairResult r = WirelessDebug.pair(MainActivity.this,
                        pairHost.isEmpty() ? "127.0.0.1" : pairHost, port, code);
                AppLog.i(TAG, r.ok ? "无线调试配对成功（端口 " + port + "）" : "无线调试配对失败：" + r.message);
                ui.post(new Runnable() { @Override public void run() {
                    toast(r.message);
                    wirelessStatus.setText(r.ok ? "配对成功（端口 " + port + "）。请关闭弹窗，填写无线调试主页端口后点「连接」。" : "配对失败：" + r.message);
                } });
            }
        }, "ets-pair").start();
    }

    private void doConnect() {
        final String host = etHost.getText().toString().trim();
        final int typedPort = parseInt(etConnectPort.getText().toString());
        if (typedPort <= 0 && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}, 3002);
            toast("请允许「附近设备」权限以自动发现连接端口，或手动填写连接端口");
            return;
        }
        wirelessStatus.setText("正在连接…");
        AppLog.i(TAG, "开始连接无线调试：host=" + (host.isEmpty() ? "127.0.0.1" : host)
                + "，端口=" + (typedPort > 0 ? String.valueOf(typedPort) : "自动发现"));
        new Thread(new Runnable() {
            @Override public void run() {
                int port = typedPort > 0 ? typedPort : WirelessDebug.discoverConnectPort(MainActivity.this);
                if (port <= 0) {
                    AppLog.w(TAG, "无线调试连接失败：未发现端口");
                    ui.post(new Runnable() { @Override public void run() {
                        wirelessStatus.setText("未发现无线调试端口：请在无线调试主页查看「IP 地址和端口」，把端口填入「连接端口」后重试。");
                    } });
                    return;
                }
                final boolean ok = WirelessDebug.connect(MainActivity.this, host, port);
                AppLog.i(TAG, ok ? "无线调试已连接：" + (host.isEmpty() ? "127.0.0.1" : host) + ":" + port
                        : "无线调试连接失败：" + WirelessDebug.lastError());
                if (ok) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(KEY_CONNECT_PORT, String.valueOf(port))
                            .putString(KEY_HOST, host.isEmpty() ? "127.0.0.1" : host).apply();
                }
                ui.post(new Runnable() { @Override public void run() {
                    if (ok) {
                        etConnectPort.setText(String.valueOf(port));
                        toast("无线调试已连接");
                    } else {
                        toast("连接失败：" + WirelessDebug.lastError());
                    }
                    updateStatus();
                } });
            }
        }, "ets-connect").start();
    }

    private void showOverlay() {
        AppLog.i(TAG, "点击显示悬浮窗并启动服务：模式=" + AssistService.modeName(selectedMode()));
        if (!Settings.canDrawOverlays(this)) {
            toast("请先开启悬浮窗权限");
            try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))); }
            catch (Throwable ignored) {}
            return;
        }
        int m = selectedMode();
        if (m == AssistService.MODE_ACCESSIBILITY && !isAccessibilityEnabled()) {
            toast("请先开启系统无障碍服务");
            try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); } catch (Throwable ignored) {}
            return;
        }
        if (m == AssistService.MODE_SHIZUKU && !ShizukuBridge.isReady()) {
            toast(ShizukuBridge.statusText());
            return;
        }
        if (m == AssistService.MODE_WIRELESS && !WirelessDebug.isConnected()) {
            toast("请先配对并连接无线调试");
            return;
        }
        AssistService.start(this);
        toast("悬浮窗已启动，请切到 E听说中学 → 单词PK 后点「开始」");
    }

    private void openTargetApp() {
        PackageManager pm = getPackageManager();
        Intent launch = pm.getLaunchIntentForPackage(TARGET_PKG);
        if (launch == null) {
            // 兜底：显式启动新版 E听说中学的启动 Activity
            launch = new Intent(Intent.ACTION_MAIN);
            launch.addCategory(Intent.CATEGORY_LAUNCHER);
            launch.setClassName(TARGET_PKG, TARGET_LAUNCH_ACTIVITY);
            if (launch.resolveActivity(pm) == null) launch = null;
        }
        if (launch == null) {
            toast("未安装 E听说中学");
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(launch);
        } catch (Throwable e) {
            toast("打开 E听说中学失败：" + e.getMessage());
        }
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable e) { return -1; }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ 运行日志

    private void showLogDialog() {
        String content = AppLog.readTail(LOG_VIEW_MAX_CHARS);
        if (content == null || content.trim().isEmpty()) content = "（暂无日志）";
        final String shown = content;
        final TextView tv = text(shown, 11, 0xFFE2E8F0, 0);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setLineSpacing(dp(2), 1f);
        int pad = dp(12);
        tv.setPadding(pad, pad, pad, pad);
        final ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0xFF0F172A);
        sv.addView(tv);
        AlertDialog dlg = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("运行日志")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .setNeutralButton("复制", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        copyText("运行日志", shown);
                        toast("日志已复制到剪贴板");
                    }
                })
                .create();
        dlg.show();
        try {
            if (dlg.getWindow() != null) {
                android.view.WindowManager.LayoutParams wlp = dlg.getWindow().getAttributes();
                wlp.height = Math.round(getResources().getDisplayMetrics().heightPixels * 0.72f);
                dlg.getWindow().setAttributes(wlp);
            }
        } catch (Throwable ignored) {}
        sv.post(new Runnable() {
            @Override public void run() { sv.fullScroll(View.FOCUS_DOWN); }
        });
    }

    private void copyText(String label, String value) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, value));
        } catch (Throwable ignored) {}
    }

    private void exportLog() {
        try {
            pendingLogText = AppLog.readAll();
            if (pendingLogText == null || pendingLogText.trim().isEmpty()) {
                pendingLogText = null;
                toast("暂无日志可导出");
                return;
            }
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TITLE, "etingshuo-log-"
                    + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt");
            startActivityForResult(i, REQUEST_EXPORT_LOG);
        } catch (Throwable e) {
            pendingLogText = null;
            toast("导出日志失败：" + e.getMessage());
        }
    }

    private void confirmClearLog() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("清空日志")
                .setMessage("确定清空本机保存的全部运行日志吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        boolean ok = AppLog.clear();
                        toast(ok ? "日志已清空" : "清空日志失败");
                    }
                })
                .show();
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
                            && ri.serviceInfo.name.endsWith("AccessibilityBridge")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == REQUEST_EXPORT && pendingExportJson != null) {
            try {
                OutputStream out = getContentResolver().openOutputStream(uri);
                out.write(pendingExportJson.getBytes("UTF-8"));
                out.flush();
                out.close();
                AppLog.i(TAG, "词库已导出");
                toast("词库已导出");
            } catch (Throwable e) {
                AppLog.w(TAG, "导出词库失败：" + e.getMessage());
                toast("导出失败：" + e.getMessage());
            }
            pendingExportJson = null;
        } else if (requestCode == REQUEST_EXPORT_LOG && pendingLogText != null) {
            try {
                OutputStream out = getContentResolver().openOutputStream(uri);
                out.write(pendingLogText.getBytes("UTF-8"));
                out.flush();
                out.close();
                toast("日志已导出");
            } catch (Throwable e) {
                toast("导出日志失败：" + e.getMessage());
            }
            pendingLogText = null;
        } else if (requestCode == REQUEST_IMPORT) {
            try {
                InputStream in = getContentResolver().openInputStream(uri);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                in.close();
                String json = new String(bos.toByteArray(), "UTF-8");
                if (new WordBank(this).importReplace(json)) {
                    AssistService svc = AssistService.getInstance();
                    if (svc != null) svc.reloadWordBank();
                    AppLog.i(TAG, "词库已导入并生效");
                    toast("词库已导入并生效");
                } else {
                    AppLog.w(TAG, "词库导入失败：文件不是有效的词库 JSON");
                    toast("导入失败：文件不是有效的词库 JSON");
                }
            } catch (Throwable e) {
                AppLog.w(TAG, "词库导入失败：" + e.getMessage());
                toast("导入失败：" + e.getMessage());
            }
        }
    }

    private void updateStatus() {
        int m = selectedMode();
        boolean overlay = Settings.canDrawOverlays(this);
        boolean access = isAccessibilityEnabled();
        boolean service = AssistService.getInstance() != null;
        boolean running = AssistService.isRunningInService();
        boolean shReady = ShizukuBridge.isReady();
        boolean wReady = WirelessDebug.isConnected();
        String modeName = m == AssistService.MODE_SHIZUKU ? "Shizuku" : m == AssistService.MODE_WIRELESS ? "自建无线调试" : "系统无障碍";
        String modeState = m == AssistService.MODE_ACCESSIBILITY ? (access ? "可用 ✓" : "未开启 ✗")
                : m == AssistService.MODE_SHIZUKU ? (shReady ? "可用 ✓" : "不可用 ✗")
                : (wReady ? "已连接 ✓" : "未连接 ✗");
        String statusText = "当前模式：" + modeName + "（" + modeState + "）"
                + "\n悬浮窗权限：" + (overlay ? "已开启 ✓" : "未开启 ✗")
                + "\n系统无障碍：" + (access ? "已开启 ✓" : "未开启 ✗")
                + "\n前台服务：" + (service ? "已启动 ✓" : "未启动 ✗")
                + (running ? " · 自动答题运行中" : "")
                + "\nShizuku：" + (shReady ? "已授权 ✓" : (ShizukuBridge.isBinderAlive() ? "未授权 ✗" : "未运行 ✗"))
                + "\n无线调试：" + (wReady ? "已连接 ✓ " + WirelessDebug.endpoint() : "未连接 ✗");
        if (!statusText.equals(lastStatusText)) {
            lastStatusText = statusText;
            statusView.setText(statusText);
            statusView.setTextColor(modeState.contains("✓") ? 0xFF86EFAC : 0xFFFDE68A);
        }

        String accessText = "无障碍服务：" + (access ? "已开启 ✓" : "未开启 ✗")
                + (com.ets100.secondary.assist.accessibility.AccessibilityBridge.getInstance() != null ? "，已连接" : "，未连接")
                + "\n当前模式只使用系统无障碍读屏，不需要 Shizuku 或无线调试。";
        if (!accessText.equals(lastAccessText)) {
            lastAccessText = accessText;
            accessStatus.setText(accessText);
            accessStatus.setTextColor(access ? 0xFF86EFAC : 0xFFFDE68A);
        }

        String shizukuText = "Shizuku 状态：" + ShizukuBridge.statusText();
        if (!shizukuText.equals(lastShizukuText)) {
            lastShizukuText = shizukuText;
            shizukuStatus.setText(shizukuText);
            shizukuStatus.setTextColor(shReady ? 0xFF86EFAC : 0xFFFDE68A);
        }

        String wText = "无线调试状态：" + (wReady ? "已连接 " + WirelessDebug.endpoint() : "未连接");
        if (!wReady && WirelessDebug.lastError() != null && !WirelessDebug.lastError().isEmpty()) {
            wText += "\n最近错误：" + WirelessDebug.lastError();
        }
        if (!wText.equals(lastWirelessText)) {
            lastWirelessText = wText;
            wirelessStatus.setText(wText);
            wirelessStatus.setTextColor(wReady ? 0xFF86EFAC : 0xFFFDE68A);
        }
    }
}
