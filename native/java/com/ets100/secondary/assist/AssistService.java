package com.ets100.secondary.assist;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.ets100.secondary.assist.AnswerEngine;
import com.ets100.secondary.assist.WordBank;
import com.ets100.secondary.assist.wireless.WirelessDebug;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 前台服务：承载悬浮窗、自动对局状态机，并调度三种控制后端
 * （系统无障碍 / Shizuku / 自建无线调试）。
 */
public class AssistService extends Service {
    public static final String TAG = WordBank.TAG;
    private static final String TARGET_PKG = "com.ets100.secondary";
    public static final int MODE_ACCESSIBILITY = 0;
    public static final int MODE_SHIZUKU = 1;
    public static final int MODE_WIRELESS = 2;
    private static final String PREFS = "assist";
    private static final String KEY_MODE = "mode";
    private static final String KEY_ONLINE = "online_lookup";
    private static final int NOTIFICATION_ID = 1001;
    private static volatile AssistService instance;
    private volatile int mode = -1;

    private static final int POLL_MS = 120;
    private static final long MATCH_TIMEOUT_MS = 60000;
    private static final long STALL_TIMEOUT_MS = 60000;
    private static final int MAX_MATCH_FAILURES = 3;
    private static final int REST_EVERY_ROUNDS = 5;
    private static final long REST_MS = 1500;
    private static final long CLICK_RETRY_MS = 800;
    private static final int PANEL_WIDTH_DP = 300;
    private static final int PANEL_HEIGHT_GUESS_DP = 262;
    private static final int BUBBLE_SIZE_DP = 54;

    private static final String[] RESULT_TEXTS = {"恭喜你", "PK获胜", "PK失败", "你赢了", "你输了", "本局结束", "比赛结束", "平局", "很遗憾"};
    private static final String[] MATCH_TEXTS = {"匹配中", "正在匹配", "正在寻找对手", "寻找对手中", "等待对手中"};
    private static final String[] POSITIVE_FEEDBACK = {"+10", "答对了", "你真棒", "回答正确", "太棒了"};
    private static final String[] NEGATIVE_FEEDBACK = {"答错了", "回答错误", "答得不对", "未答对", "再接再厉"};
    private static final String[] UI_OPTION_BLACKLIST = {
            "开始pk", "单词pk", "匹配中", "正在匹配", "匹配对手", "寻找对手", "等待对手",
            "匹配成功", "取消匹配", "开始匹配", "恭喜你", "pk获胜", "pk失败", "查看pk详情",
            "答对了", "你真棒", "答错了", "太棒了", "回答正确", "回答错误", "再接再厉", "很遗憾",
            "再来一局", "继续pk", "返回", "确定", "取消", "关闭", "提示", "规则", "排行榜",
            "结算中", "本局结束", "平局", "下一题", "完成", "退出", "暂停", "继续", "开始", "停止",
            "请选择", "剩余时间", "倒计时", "提交答案", "查看答案", "正确答案", "查看详情",
            "对方", "我方", "已作答", "未作答", "作答中", "答题中", "抢答", "对方已答", "对方已作答"
    };

    private WordBank wordBank;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private float density = 1f;
    private int screenW = 1080, screenH = 1920;

    // ------------------------------------------------------------------ 状态

    private volatile boolean running = false;
    private volatile boolean paused = false;
    private volatile int runToken = 0;
    private volatile String phase = "IDLE";
    private volatile String detail = "请打开 E听说中学 → 单词PK，再点「开始」";
    private volatile int roundsPlayed = 0;
    private volatile int roundScore = 0;
    private volatile String qno = "--/10";
    private int matchFailures = 0;
    private long phaseSince = 0, lastProgressAt = 0, matchStartAt = 0;
    private long lobbyNextClickAt = 0, resultNextTryAt = 0;
    private int resultBlindTries = 0;
    private boolean inRound = false, roundCounted = false;
    private String lastQuestionKey = null, skippedKey = null;
    private final Set<String> answeredKeys = new HashSet<>();
    private Pending pending = null;
    private long answerStartAt = 0, answerFrozenMs = 0;
    private long roundStartAt = 0, roundFrozenMs = 0;
    private boolean roundActive = false;
    private String lastAnswerTimeText = "", lastRoundTimeText = "";
    private String lastUiSig = "", lastWaitDiagSig = "";
    private Thread worker;

    private static class Pending {
        String key, prompt, optionText;
        Rect optionBounds;
        long clickedAt;
        boolean retried = false, clicked = false, scoreAwarded = false, wrong = false, learnAttempted = false;
    }

    // ------------------------------------------------------------------ 生命周期

    public static AssistService getInstance() { return instance; }

    @Override
    public void onCreate() {
        super.onCreate();
        AppLog.init(this);
        instance = this;
        density = getResources().getDisplayMetrics().density;
        screenW = getResources().getDisplayMetrics().widthPixels;
        screenH = getResources().getDisplayMetrics().heightPixels;
        wordBank = new WordBank(this);
        ShizukuBridge.init(this);
        WirelessDebug.init(this);
        AnswerEngine.ONLINE_LOOKUP = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_ONLINE, true);
        AppLog.i(TAG, "自动答题前台服务已创建");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        AnswerEngine.ONLINE_LOOKUP = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_ONLINE, true);
        mode = -1;
        AppLog.i(TAG, "服务收到启动命令，当前控制模式：" + modeName(getMode()));
        if (Settings.canDrawOverlays(this)) {
            ui.post(new Runnable() { @Override public void run() { showPanelInternal(); renderPanelForce(); } });
        } else {
            AppLog.w(TAG, "缺少悬浮窗权限，等待从主界面授权后显示面板");
        }
        return START_STICKY;
    }

    private void startAsForeground() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel("assist", "自动答题助手", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("保持悬浮窗与自动答题运行");
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT : PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "assist") : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle("E听说自动答题")
                    .setContentText("自动答题助手正在运行")
                    .setContentIntent(pi)
                    .setOngoing(true);
            Notification n = b.build();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (Throwable e) {
            AppLog.w(TAG, "前台通知启动失败：" + e);
        }
    }

    @Override
    public android.os.IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        AppLog.i(TAG, "前台服务销毁");
        stopRun("服务已断开", true);
        ui.post(new Runnable() { @Override public void run() { hidePanelInternal(false); } });
        instance = null;
        super.onDestroy();
    }

    public void reloadMode() {
        mode = -1;
        stopRun("已切换控制模式", true);
    }

    private int getMode() {
        if (mode < 0) {
            mode = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_MODE, MODE_ACCESSIBILITY);
        }
        return mode;
    }

    public static void start(Context ctx) {
        try {
            Intent i = new Intent(ctx, AssistService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable e) {
            AppLog.w(TAG, "启动前台服务失败：" + e);
        }
    }

    public static String modeName(int m) {
        if (m == MODE_SHIZUKU) return "Shizuku";
        if (m == MODE_WIRELESS) return "自建无线调试";
        return "系统无障碍";
    }

    public static void setMode(Context ctx, int m) {
        ctx.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(KEY_MODE, m).apply();
        AppLog.i(TAG, "控制模式切换为：" + modeName(m));
        AssistService s = instance;
        if (s != null) s.reloadMode();
    }

    public static int savedMode(Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_MODE, MODE_ACCESSIBILITY);
    }

    public static boolean isOverlayShown() {
        AssistService s = instance;
        return s != null && s.panelShown;
    }

    public WordBank getWordBank() { return wordBank; }

    public void reloadWordBank() {
        if (wordBank != null) wordBank.reload();
    }

    /** 主界面调用：若服务已连接则显示面板并返回 true。 */
    public static boolean showPanelFromActivity() {
        final AssistService s = instance;
        if (s == null) return false;
        s.ui.post(new Runnable() { @Override public void run() {
            s.showPanelInternal();
            s.renderPanelForce();
        } });
        return true;
    }

    public static boolean isRunningInService() {
        AssistService s = instance;
        return s != null && s.running;
    }

    // ------------------------------------------------------------------ 运行控制

    private void startRun() {
        if (running) return;
        int m = getMode();
        if (m == MODE_ACCESSIBILITY && com.ets100.secondary.assist.accessibility.AccessibilityBridge.getInstance() == null) {
            detail = "请先在应用内开启系统无障碍服务";
            toast(detail);
            renderPanelForce();
            return;
        }
        if (m == MODE_SHIZUKU && !ShizukuBridge.isReady()) {
            detail = "请先在应用内启动 Shizuku 并完成授权";
            toast(detail);
            renderPanelForce();
            return;
        }
        if (m == MODE_WIRELESS && !WirelessDebug.isConnected()) {
            detail = "请先在应用内配对并连接无线调试";
            toast(detail);
            renderPanelForce();
            return;
        }
        runToken++;
        final int token = runToken;
        running = true;
        paused = false;
        phase = "ANSWERING";
        detail = "正在识别界面…";
        roundScore = 0;
        qno = "--/10";
        matchFailures = 0;
        answeredKeys.clear();
        pending = null;
        skippedKey = null;
        inRound = false;
        roundCounted = false;
        lastQuestionKey = null;
        phaseSince = System.currentTimeMillis();
        lastProgressAt = phaseSince;
        matchStartAt = 0;
        lobbyNextClickAt = 0;
        resultNextTryAt = 0;
        resetRoundTimer();
        renderPanelForce();
        AppLog.i(TAG, "点击开始，启动自动对局线程（token=" + token + "）");
        worker = new Thread(new Runnable() {
            @Override public void run() { runLoop(token); }
        }, "ets-assist-worker");
        worker.start();
    }

    private void stopRun(String reason, boolean quiet) {
        boolean was = running;
        runToken++;
        running = false;
        paused = false;
        phase = "IDLE";
        detail = reason == null ? "已停止" : reason;
        roundScore = 0;
        qno = "--/10";
        pending = null;
        skippedKey = null;
        inRound = false;
        roundCounted = false;
        lastQuestionKey = null;
        lastProgressAt = System.currentTimeMillis();
        resetRoundTimer();
        renderPanelForce();
        if (was) {
            AppLog.i(TAG, "停止运行：" + (reason == null ? "用户停止" : reason));
            if (!quiet) toast("已停止，不再点击屏幕");
        }
    }

    private void togglePause() {
        if (!running) return;
        paused = !paused;
        lastProgressAt = System.currentTimeMillis();
        if (paused) {
            detail = "已暂停，点击「继续」恢复";
            AppLog.i(TAG, "手动暂停");
        } else {
            matchStartAt = System.currentTimeMillis();
            detail = "继续运行";
            AppLog.i(TAG, "继续运行");
        }
        renderPanelForce();
    }

    private boolean isTokenAlive(int token) { return running && runToken == token; }
    private boolean isActive(int token) { return running && !paused && runToken == token; }

    private void setPhase(int token, String p, String d) {
        if (!isTokenAlive(token)) return;
        if (!p.equals(phase)) {
            AppLog.i(TAG, "阶段切换 " + phase + " → " + p + (d == null || d.isEmpty() ? "" : "：" + d));
            phase = p;
            phaseSince = System.currentTimeMillis();
            lastProgressAt = phaseSince;
        }
        if (d != null) detail = d;
        renderPanel();
    }

    private void markProgress(int token) {
        if (isTokenAlive(token)) lastProgressAt = System.currentTimeMillis();
    }

    private void autoPause(String reason) {
        if (!running) return;
        paused = true;
        lastProgressAt = System.currentTimeMillis();
        detail = reason + "，点击「继续」恢复";
        AppLog.i(TAG, "自动暂停：" + reason);
        renderPanelForce();
        toast(reason + "，已暂停");
    }

    private void failRun(int token, Throwable err) {
        if (runToken != token) return;
        String msg = String.valueOf(err == null ? "" : err.getMessage());
        AppLog.e(TAG, "运行异常：" + msg, err);
        runToken++;
        running = false;
        paused = false;
        phase = "IDLE";
        pending = null;
        inRound = false;
        detail = "运行异常，已停止：" + msg;
        renderPanelForce();
        toast("运行异常，已停止");
    }

    private void checkStallWatchdog(int token) {
        if (!isActive(token)) return;
        if ("IDLE".equals(phase)) { lastProgressAt = System.currentTimeMillis(); return; }
        if (System.currentTimeMillis() - lastProgressAt >= STALL_TIMEOUT_MS) autoPause("60 秒无进展，已自动暂停");
    }

    // ------------------------------------------------------------------ 主循环

    private int pollDelay() {
        return getMode() == MODE_ACCESSIBILITY ? POLL_MS : 250;
    }

    private void runLoop(int token) {
        AppLog.i(TAG, "自动对局线程已启动");
        try {
            while (isTokenAlive(token)) {
                if (paused) { Thread.sleep(100); continue; }
                if (getMode() == MODE_ACCESSIBILITY && getTargetRoot() == null) {
                    if (!"IDLE".equals(phase)) setPhase(token, "IDLE", "请切到 E听说中学 → 单词PK");
                    else lastProgressAt = System.currentTimeMillis();
                    Thread.sleep(pollDelay());
                    continue;
                }
                ScreenInfo screen = readScreen();
                if (!isTokenAlive(token)) break;
                if (paused) continue;
                if (screen == null || screen.nodes.isEmpty()) {
                    if (!"IDLE".equals(phase)) setPhase(token, "IDLE", "未识别到 E听说中学界面，等待…");
                    checkStallWatchdog(token);
                    Thread.sleep(pollDelay());
                    continue;
                }
                ScreenInfo info = detectScreenInfo(screen);
                if ("RESULT".equals(info.phase)) handleResultScreen(info, token);
                else if ("MATCHING".equals(info.phase)) handleMatching(info, token);
                else if ("ANSWERING".equals(info.phase)) handleAnswering(info, token);
                else handleLobby(info, token);
                if (!isTokenAlive(token)) break;
                checkStallWatchdog(token);
                if (paused) continue;
                Thread.sleep(pollDelay());
            }
        } catch (Throwable e) {
            failRun(token, e);
        } finally {
            AppLog.i(TAG, "自动对局线程退出");
        }
    }

    // ------------------------------------------------------------------ 屏幕读取

    private AccessibilityNodeInfo getTargetRoot() {
        if (getMode() != MODE_ACCESSIBILITY) return null;
        return com.ets100.secondary.assist.accessibility.AccessibilityBridge.getTargetRootStatic();
    }

    private static String packageOf(AccessibilityNodeInfo node) {
        if (node == null) return "";
        CharSequence p = node.getPackageName();
        return p == null ? "" : p.toString();
    }

    public static class ScreenNode {
        public AccessibilityNodeInfo node;
        public String text;
        public Rect bounds;
        public int cx, cy;
        public boolean clickable = false;
        public Rect clickBounds;
        public String resourceId = "";
        public String desc = "";
    }

    public static class ScreenInfo {
        public String phase = "UNKNOWN";
        public List<ScreenNode> nodes = new ArrayList<>();
        public List<AnswerEngine.Option> options = new ArrayList<>();
        public PromptInfo prompt;
        public Progress progress;
        public boolean hasTimer = false;
    }

    public static class PromptInfo {
        public String text;
        public Rect bounds;
        public ScreenNode node;
    }

    public static class Progress {
        public int index, total;
        public ScreenNode node;
    }

    private static class Candidate {
        ScreenNode node;
        WordBank.ParsedOption parsed;
    }

    private ScreenInfo readScreen() {
        if (getMode() != MODE_ACCESSIBILITY) {
            String xml = shellExec(ShellCmd.uiDumpXml("/data/local/tmp/ets_ui.xml"));
            return UiDumpParser.parse(xml);
        }
        return readAccessibilityScreen();
    }

    private ScreenInfo readAccessibilityScreen() {
        AccessibilityNodeInfo root = getTargetRoot();
        if (root == null) return null;
        List<ScreenNode> nodes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        collectNodes(root, nodes, seen, 0);
        Collections.sort(nodes, new Comparator<ScreenNode>() {
            @Override public int compare(ScreenNode a, ScreenNode b) {
                if (a.bounds.top != b.bounds.top) return a.bounds.top - b.bounds.top;
                return a.bounds.left - b.bounds.left;
            }
        });
        ScreenInfo s = new ScreenInfo();
        s.nodes = nodes;
        return s;
    }

    private void collectNodes(AccessibilityNodeInfo node, List<ScreenNode> out, Set<String> seen, int depth) {
        if (node == null || depth > 50) return;
        try {
            String raw = node.getText() == null ? "" : node.getText().toString();
            String t = WordBank.normText(raw);
            String desc = "";
            try { desc = node.getContentDescription() == null ? "" : node.getContentDescription().toString(); } catch (Throwable ignored) {}
            String rid = "";
            try { rid = node.getViewIdResourceName() == null ? "" : node.getViewIdResourceName(); } catch (Throwable ignored) {}
            // 无文本图标关闭按钮（仅 desc 或 resource-id 含 close）也要收集，供结算页关闭识别
            boolean keep = !t.isEmpty() || !desc.isEmpty() || rid.toLowerCase(Locale.ROOT).contains("close");
            if (keep) {
                String pkg = packageOf(node);
                if (pkg.isEmpty() || TARGET_PKG.equals(pkg)) {
                    Rect b = new Rect();
                    node.getBoundsInScreen(b);
                    if (b.right > 0 && b.bottom > 0 && b.left < screenW && b.top < screenH && b.width() > 0 && b.height() > 0) {
                        String key = t + "@" + b.left + "," + b.top + "," + b.right + "," + b.bottom;
                        if (seen.add(key)) {
                            ScreenNode sn = new ScreenNode();
                            sn.node = node;
                            sn.text = t;
                            sn.bounds = b;
                            sn.cx = (b.left + b.right) / 2;
                            sn.cy = (b.top + b.bottom) / 2;
                            sn.resourceId = rid;
                            sn.desc = desc;
                            sn.clickable = isClickableWithin(sn, 2);
                            Rect cb = findClickableBounds(node);
                            sn.clickBounds = cb != null ? cb : b;
                            out.add(sn);
                        }
                    }
                }
            }
            int n = node.getChildCount();
            for (int i = 0; i < n; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) collectNodes(child, out, seen, depth + 1);
            }
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ 文本/选项识别

    private static boolean hasTextAny(ScreenInfo screen, String[] keywords) {
        if (screen == null) return false;
        for (ScreenNode n : screen.nodes) {
            String c = WordBank.compact(n.text);
            for (String kw : keywords) if (c.contains(WordBank.compact(kw))) return true;
        }
        return false;
    }

    private static ScreenNode findNodeByCompact(ScreenInfo screen, String[] keywords, boolean exact) {
        if (screen == null) return null;
        for (String kw : keywords) {
            String k = WordBank.compact(kw);
            for (ScreenNode n : screen.nodes) {
                String c = WordBank.compact(n.text);
                if (exact ? c.equals(k) : c.contains(k)) return n;
            }
        }
        return null;
    }

    private static boolean isClickableWithin(ScreenNode n, int depth) {
        if (n == null) return false;
        if (n.node == null) return n.clickable;
        AccessibilityNodeInfo cur = n.node;
        for (int i = 0; i <= depth && cur != null; i++) {
            try {
                if (cur.isClickable()) return true;
                cur = cur.getParent();
            } catch (Throwable e) { return false; }
        }
        return false;
    }

    private static ScreenNode findBestNodeByCompact(ScreenInfo screen, String[] keywords, boolean exact) {
        if (screen == null) return null;
        List<ScreenNode> matches = new ArrayList<>();
        for (String kw : keywords) {
            String k = WordBank.compact(kw);
            for (ScreenNode n : screen.nodes) {
                String c = WordBank.compact(n.text);
                if (exact ? c.equals(k) : c.contains(k)) matches.add(n);
            }
        }
        for (ScreenNode n : matches) if (isClickableWithin(n, 2)) return n;
        return matches.isEmpty() ? null : matches.get(0);
    }

    private static boolean isScreenResult(ScreenInfo screen) {
        if (screen == null) return false;
        if (hasTextAny(screen, RESULT_TEXTS)) return true;
        // 「查看PK详情」也出现在大厅/战绩页：仅当页面不像 PK 大厅时才视为结算弹窗
        return hasTextAny(screen, new String[]{"查看PK详情"}) && !looksLikePkPage(screen);
    }

    private static Progress findProgress(ScreenInfo screen) {
        if (screen == null) return null;
        Pattern p = Pattern.compile("^第?(\\d{1,2})[/／](\\d{1,2})题?$");
        for (ScreenNode n : screen.nodes) {
            Matcher m = p.matcher(WordBank.compact(n.text));
            if (m.matches()) {
                int idx = Integer.parseInt(m.group(1));
                int total = Integer.parseInt(m.group(2));
                if (idx >= 1 && total >= 2 && idx <= total) {
                    Progress pr = new Progress();
                    pr.index = idx; pr.total = total; pr.node = n;
                    return pr;
                }
            }
        }
        return null;
    }

    private static boolean hasTimer(ScreenInfo screen) {
        if (screen == null) return false;
        Pattern p = Pattern.compile("^\\d{1,2}(s|秒)$");
        for (ScreenNode n : screen.nodes) if (p.matcher(WordBank.compact(n.text)).matches()) return true;
        return false;
    }

    private static boolean hasPositiveFeedback(ScreenInfo screen) { return hasTextAny(screen, POSITIVE_FEEDBACK); }
    private static boolean hasNegativeFeedback(ScreenInfo screen) { return hasTextAny(screen, NEGATIVE_FEEDBACK); }
    private static boolean looksLikePkPage(ScreenInfo screen) {
        return hasTextAny(screen, new String[]{"开始PK", "PK范围", "选择教材", "PK记录", "我的PK", "开始匹配", "PK详情"});
    }

    private static boolean isPureChineseOption(String t) {
        String s = WordBank.normText(t);
        if (s.length() < 2 || s.length() > 30) return false;
        if (!s.matches("^[\\u4e00-\\u9fa5·；;，,、（）()]+$")) return false;
        String c = WordBank.compact(s);
        for (String b : UI_OPTION_BLACKLIST) if (c.contains(WordBank.compact(b))) return false;
        return true;
    }

    private static List<Candidate> collectStrictOptionCandidates(ScreenInfo screen) {
        List<Candidate> out = new ArrayList<>();
        if (screen == null) return out;
        for (ScreenNode n : screen.nodes) {
            if (n.text.length() > 80) continue;
            WordBank.ParsedOption parsed = WordBank.parseOption(n.text);
            if (!parsed.pos.isEmpty() && parsed.gloss.matches(".*[\\u4e00-\\u9fa5].*")) {
                Candidate c = new Candidate(); c.node = n; c.parsed = parsed; out.add(c);
                continue;
            }
            if (isPureChineseOption(n.text)) {
                Candidate c = new Candidate(); c.node = n; c.parsed = parsed; out.add(c);
            }
        }
        return out;
    }

    private static final Pattern PHONETIC_SPACE = Pattern.compile("\\s+[/\\[]");
    private static final Pattern PHONETIC_ATTACHED = Pattern.compile("^([A-Za-z][A-Za-z'’\\-\\.\\s]*?)[/\\[](.+)$");
    private static final Pattern PHONETIC_CHARS = Pattern.compile(".*[ˈˌəʊʃɪæʌθðŋɒɔːɜːɑː].*");

    private static String extractEnglishWord(String text) {
        String t = WordBank.normText(text);
        if (t.isEmpty()) return "";
        if (t.startsWith("/") || t.startsWith("[")) return "";
        Matcher sp = PHONETIC_SPACE.matcher(t);
        if (sp.find() && sp.start() > 0) {
            t = t.substring(0, sp.start()).trim();
        } else {
            Matcher m = PHONETIC_ATTACHED.matcher(t);
            if (m.matches() && t.matches(".*[/\\]]\\s*$") && PHONETIC_CHARS.matcher(m.group(2)).matches()) {
                t = m.group(1).trim();
            }
        }
        if (t.isEmpty()) return "";
        if (PHONETIC_CHARS.matcher(t).matches()) return "";
        if (!t.matches("^[A-Za-z][A-Za-z'’\\-\\.\\s]*$")) return "";
        return t.replaceAll("\\s+", " ").trim();
    }

    private static boolean isPromptBlacklist(String word) {
        String c = WordBank.compact(word);
        if (c.equals("pk") || c.equals("ets") || c.equals("ets100") || c.equals("e听说")) return true;
        if (word.matches("^[A-Za-z]\\.?$")) return !(word.equals("I") || word.equals("a") || word.equals("A"));
        return false;
    }

    private PromptInfo extractPrompt(ScreenInfo screen, List<Candidate> posCands) {
        if (screen == null) return null;
        List<ScreenNode> engs = new ArrayList<>();
        for (ScreenNode n : screen.nodes) {
            if (n.text.matches(".*[\\u4e00-\\u9fa5].*")) continue;
            if (n.cy < screenH * 0.18) continue;
            String word = extractEnglishWord(n.text);
            if (word.isEmpty() || word.length() > 40) continue;
            if (isPromptBlacklist(word)) continue;
            ScreenNode copy = new ScreenNode();
            copy.node = n.node; copy.text = word; copy.bounds = n.bounds; copy.cx = n.cx; copy.cy = n.cy;
            engs.add(copy);
        }
        if (engs.isEmpty()) return null;
        List<ScreenNode> pool = engs;
        boolean hasPosOptions = posCands != null && posCands.size() >= 2;
        if (hasPosOptions) {
            int topOpt = Integer.MAX_VALUE;
            for (Candidate c : posCands) if (c.node.bounds.top < topOpt) topOpt = c.node.bounds.top;
            List<ScreenNode> above = new ArrayList<>();
            for (ScreenNode e : engs) if (e.bounds.bottom <= topOpt + dp(10)) above.add(e);
            if (!above.isEmpty()) pool = above;
        }
        ScreenNode primary = null;
        if (hasPosOptions) {
            for (ScreenNode e : pool) if (primary == null || e.bounds.bottom > primary.bounds.bottom) primary = e;
        } else {
            float targetY = screenH * 0.38f;
            float bestDist = Float.MAX_VALUE;
            for (ScreenNode e : pool) {
                if (e.cy < screenH * 0.10 || e.cy > screenH * 0.80) continue;
                float d = Math.abs(e.cy - targetY);
                if (d < bestDist) { bestDist = d; primary = e; }
            }
            if (primary == null) primary = pool.get(0);
        }
        if (primary == null) return null;

        List<ScreenNode> parts = new ArrayList<>();
        parts.add(primary);
        for (ScreenNode e : engs) {
            if (e == primary) continue;
            int cyTol = Math.max(dp(12), (int) (Math.min(e.bounds.height(), primary.bounds.height()) * 0.65));
            if (Math.abs(e.cy - primary.cy) <= cyTol && Math.abs(e.bounds.left - primary.bounds.left) <= dp(150)) parts.add(e);
        }
        Collections.sort(parts, new Comparator<ScreenNode>() {
            @Override public int compare(ScreenNode a, ScreenNode b) { return a.bounds.left - b.bounds.left; }
        });
        StringBuilder merged = new StringBuilder();
        Rect union = new Rect(primary.bounds);
        ScreenNode prev = null;
        int count = 0;
        for (ScreenNode part : parts) {
            if (prev != null) {
                int gap = part.bounds.left - prev.bounds.right;
                if (gap > dp(100)) continue;
                if (gap < -dp(20)) continue;
            }
            if (merged.length() > 0) merged.append(' ');
            merged.append(part.text);
            if (count > 0) union.union(part.bounds);
            prev = part;
            count++;
            if (count >= 4) break;
        }
        String text = merged.toString();
        if (text.isEmpty() || text.length() > 40) text = primary.text;
        PromptInfo pi = new PromptInfo();
        pi.text = text;
        pi.bounds = union;
        pi.node = primary;
        return pi;
    }

    private static int optionCandidateStrength(Candidate c) {
        int sc = 0;
        if (c.parsed.pos != null && !c.parsed.pos.isEmpty()) sc += 2;
        if (c.parsed.gloss != null && c.parsed.gloss.matches(".*[；;，,、].*")) sc += 1;
        return sc;
    }

    private static float median(List<Integer> arr) {
        if (arr == null || arr.isEmpty()) return 0;
        List<Integer> a = new ArrayList<>(arr);
        Collections.sort(a);
        int mid = a.size() / 2;
        return a.size() % 2 == 1 ? a.get(mid) : (a.get(mid - 1) + a.get(mid)) / 2f;
    }

    private List<Candidate> chooseOptionCandidates(List<Candidate> uniq) {
        if (uniq.size() <= 4) return uniq;
        List<Candidate> strong = new ArrayList<>(), weak = new ArrayList<>();
        for (Candidate c : uniq) {
            if (optionCandidateStrength(c) > 0) strong.add(c); else weak.add(c);
        }
        List<Candidate> picked = new ArrayList<>();
        if (strong.size() >= 4) {
            Collections.sort(strong, new Comparator<Candidate>() {
                @Override public int compare(Candidate a, Candidate b) {
                    if (a.node.bounds.top != b.node.bounds.top) return a.node.bounds.top - b.node.bounds.top;
                    return a.node.bounds.left - b.node.bounds.left;
                }
            });
            picked.addAll(strong.subList(0, 4));
        } else {
            picked.addAll(strong);
            int need = 4 - picked.size();
            List<Candidate> refSet = strong.isEmpty() ? uniq : strong;
            List<Integer> hs = new ArrayList<>(), cxs = new ArrayList<>();
            for (Candidate r : refSet) { hs.add(r.node.bounds.height()); cxs.add(r.node.bounds.centerX()); }
            float refH = median(hs); if (refH <= 0) refH = 1;
            float refCx = median(cxs); if (refCx <= 0) refCx = screenW / 2f;
            final Map<Candidate, Float> scores = new HashMap<>();
            for (Candidate c : weak) {
                Rect b = c.node.bounds;
                float score = 0;
                score += Math.min(3.5, (b.height() / refH) * 2.5);
                float dx = Math.abs(b.centerX() - refCx);
                score += Math.max(0, 2.5 - (dx / (screenW * 0.35f)) * 2.5);
                score += Math.min(1.5, (b.width() / (screenW * 0.5f)) * 1.5);
                scores.put(c, score);
            }
            Collections.sort(weak, new Comparator<Candidate>() {
                @Override public int compare(Candidate a, Candidate b) {
                    float sa = scores.containsKey(a) ? scores.get(a) : 0;
                    float sb = scores.containsKey(b) ? scores.get(b) : 0;
                    if (sb != sa) return Float.compare(sb, sa);
                    if (a.node.bounds.top != b.node.bounds.top) return a.node.bounds.top - b.node.bounds.top;
                    return a.node.bounds.left - b.node.bounds.left;
                }
            });
            for (int k = 0; k < need && k < weak.size(); k++) picked.add(weak.get(k));
        }
        Collections.sort(picked, new Comparator<Candidate>() {
            @Override public int compare(Candidate a, Candidate b) {
                if (a.node.bounds.top != b.node.bounds.top) return a.node.bounds.top - b.node.bounds.top;
                return a.node.bounds.left - b.node.bounds.left;
            }
        });
        return picked;
    }

    private List<AnswerEngine.Option> collectOptions(ScreenInfo screen, List<Candidate> strict, PromptInfo promptInfo) {
        List<Candidate> below = new ArrayList<>();
        for (Candidate c : strict) {
            if (promptInfo != null) {
                if (c.node.bounds.top >= promptInfo.bounds.bottom - dp(6)) below.add(c);
            } else if (c.node.cy > screenH * 0.30) {
                below.add(c);
            }
        }
        List<Candidate> uniq = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Candidate c : below) {
            String key = c.node.text + "@" + c.node.bounds.left + "," + c.node.bounds.top + "," + c.node.bounds.right + "," + c.node.bounds.bottom;
            if (seen.add(key)) uniq.add(c);
        }
        Collections.sort(uniq, new Comparator<Candidate>() {
            @Override public int compare(Candidate a, Candidate b) {
                if (a.node.bounds.top != b.node.bounds.top) return a.node.bounds.top - b.node.bounds.top;
                return a.node.bounds.left - b.node.bounds.left;
            }
        });
        if (uniq.size() > 4) uniq = chooseOptionCandidates(uniq);
        List<AnswerEngine.Option> opts = new ArrayList<>();
        for (Candidate c : uniq) {
            AnswerEngine.Option o = new AnswerEngine.Option();
            o.raw = c.parsed.raw;
            o.text = c.parsed.text;
            o.pos = c.parsed.pos;
            o.gloss = c.parsed.gloss;
            o.tokens = c.parsed.tokens;
            o.bounds = c.node.bounds;
            Rect cb = findClickableBounds(c.node.node);
            o.clickBounds = cb != null ? cb : c.node.bounds;
            o.node = c.node;
            opts.add(o);
        }
        return opts;
    }

    private ScreenInfo detectScreenInfo(ScreenInfo screen) {
        ScreenInfo info = new ScreenInfo();
        info.nodes = screen == null ? new ArrayList<ScreenNode>() : screen.nodes;
        if (screen == null) return info;
        if (isScreenResult(screen)) { info.phase = "RESULT"; return info; }
        if (hasTextAny(screen, MATCH_TEXTS)) { info.phase = "MATCHING"; return info; }
        List<Candidate> strict = collectStrictOptionCandidates(screen);
        List<Candidate> posCands = new ArrayList<>();
        for (Candidate c : strict) if (!c.parsed.pos.isEmpty()) posCands.add(c);
        PromptInfo prompt = extractPrompt(screen, posCands);
        List<AnswerEngine.Option> opts = collectOptions(screen, strict, prompt);
        Progress progress = findProgress(screen);
        boolean timer = hasTimer(screen);
        info.prompt = prompt;
        info.options = opts;
        info.progress = progress;
        info.hasTimer = timer;
        if (progress != null || (opts.size() == 4 && prompt != null) || (opts.size() >= 3 && timer)) {
            info.phase = "ANSWERING";
            return info;
        }
        if (hasTextAny(screen, new String[]{"开始PK", "单词PK"})) {
            info.phase = "LOBBY";
            return info;
        }
        return info;
    }

    private static String makeQuestionKey(Progress progress, String prompt, List<AnswerEngine.Option> options) {
        String p = WordBank.normalizeWord(prompt);
        if (progress != null) return progress.index + "/" + progress.total + "|" + p;
        StringBuilder sb = new StringBuilder("?|").append(p);
        for (AnswerEngine.Option o : options) sb.append("|").append(WordBank.compact(o.raw));
        return sb.toString();
    }

    // ------------------------------------------------------------------ 点击与悬浮窗避让

    private int dp(int v) { return Math.round(v * density); }

    private Rect findClickableBounds(AccessibilityNodeInfo node) {
        if (node == null) return null;
        Rect own = new Rect();
        try { node.getBoundsInScreen(own); } catch (Throwable e) { own = null; }
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < 3 && cur != null; i++) {
            try {
                if (cur.isClickable()) {
                    Rect pb = new Rect();
                    cur.getBoundsInScreen(pb);
                    if (pb.width() > 0 && pb.height() > 0 && pb.height() <= dp(160) && pb.width() <= screenW) return pb;
                }
                cur = cur.getParent();
            } catch (Throwable e) { break; }
        }
        return own;
    }

    private boolean performClick(AccessibilityNodeInfo node) {
        if (node == null) return false;
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < 4 && cur != null; i++) {
            try {
                if (cur.isClickable()) {
                    if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                }
                cur = cur.getParent();
            } catch (Throwable e) { break; }
        }
        return false;
    }

    private boolean tapBounds(Rect b) {
        if (b == null) return false;
        final int cx = b.centerX(), cy = b.centerY();
        if (pointInFloatPanel(cx, cy)) {
            movePanelAwayFrom(cx, cy);
            if (pointInFloatPanel(cx, cy)) {
                AppLog.i(TAG, "目标点仍被悬浮窗遮挡，取消点击：(" + cx + "," + cy + ")");
                return false;
            }
        }
        if (getMode() == MODE_ACCESSIBILITY) {
            return com.ets100.secondary.assist.accessibility.AccessibilityBridge.dispatchTapStatic(cx, cy);
        }
        shellExec(ShellCmd.inputTap(cx, cy));
        return true;
    }

    private boolean clickScreenNode(ScreenNode n, Rect clickBounds) {
        if (n == null) return false;
        boolean ok = n.node != null && performClick(n.node);
        if (!ok) ok = tapBounds(clickBounds != null ? clickBounds : n.bounds);
        return ok;
    }

    private boolean clickOptionNode(AnswerEngine.Option opt) {
        if (opt == null) return false;
        if (opt.node instanceof ScreenNode) {
            ScreenNode n = (ScreenNode) opt.node;
            boolean ok = n.node != null && performClick(n.node);
            if (ok) return true;
        }
        return tapBounds(opt.clickBounds != null ? opt.clickBounds : opt.bounds);
    }

    private boolean safeBack() {
        if (getMode() == MODE_ACCESSIBILITY) {
            return com.ets100.secondary.assist.accessibility.AccessibilityBridge.globalBackStatic();
        }
        shellExec(ShellCmd.inputKeyevent(4));
        return true;
    }

    private String shellExec(String cmd) {
        if (getMode() == MODE_SHIZUKU) return ShizukuBridge.exec(cmd);
        if (getMode() == MODE_WIRELESS) return WirelessDebug.shell(cmd);
        return "";
    }

    private ScreenNode findCloseNode(ScreenInfo screen) {
        if (screen == null) return null;
        for (ScreenNode n : screen.nodes) {
            if (n.resourceId != null && n.resourceId.toLowerCase(Locale.ROOT).contains("close")) return n;
        }
        List<ScreenNode> cands = new ArrayList<>();
        for (ScreenNode n : screen.nodes) {
            String c = WordBank.compact(n.text);
            if (c.equals("×") || c.equals("✕") || c.equals("✖") || c.equals("╳") || c.equals("x") || c.equals("关闭")) cands.add(n);
        }
        Collections.sort(cands, new Comparator<ScreenNode>() {
            @Override public int compare(ScreenNode a, ScreenNode b) {
                if (a.bounds.top != b.bounds.top) return a.bounds.top - b.bounds.top;
                return b.bounds.left - a.bounds.left;
            }
        });
        if (!cands.isEmpty()) return cands.get(0);
        for (ScreenNode n : screen.nodes) {
            if (n.desc == null) continue;
            String d = WordBank.compact(n.desc);
            if (d.equals("×") || d.equals("✕") || d.equals("✖") || d.equals("╳") || d.equals("x") || d.contains("关闭")
                    || n.desc.toLowerCase(Locale.ROOT).contains("close")) return n;
        }
        return null;
    }

    private boolean waitResultGone(int token, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (!isActive(token)) return false;
            ScreenInfo s = readScreen();
            if (s == null || !isScreenResult(s)) return true;
            Thread.sleep(100);
        }
        return false;
    }

    // ------------------------------------------------------------------ 状态机

    private void handleLobby(ScreenInfo info, int token) throws InterruptedException {
        if (!isActive(token)) return;
        long now = System.currentTimeMillis();
        if (!"LOBBY".equals(phase)) {
            setPhase(token, "LOBBY", "UNKNOWN".equals(info.phase) ? "未识别到可操作界面，等待…" : "已到单词PK页，准备开始");
            lobbyNextClickAt = 0;
        }
        if ("UNKNOWN".equals(info.phase)) {
            if (!detail.equals("未识别到可操作界面，等待…")) { detail = "未识别到可操作界面，等待…"; renderPanel(); }
            return;
        }
        ScreenNode start = findBestNodeByCompact(info, new String[]{"开始pk"}, true);
        if (start == null) {
            ScreenNode cand = findBestNodeByCompact(info, new String[]{"开始pk"}, false);
            if (cand != null && !WordBank.compact(cand.text).contains("详情")) start = cand;
        }
        if (start != null) {
            if (now < lobbyNextClickAt) return;
            lobbyNextClickAt = now + 1800;
            if (clickScreenNode(start, findClickableBounds(start.node))) {
                markProgress(token);
                roundScore = 0; qno = "--/10"; answeredKeys.clear(); pending = null; skippedKey = null;
                inRound = false; roundCounted = false; lastQuestionKey = null;
                resetRoundTimer();
                detail = "已点击「开始PK」，等待匹配…";
                renderPanel();
                AppLog.i(TAG, "点击「开始PK」");
            } else {
                detail = "点击「开始PK」未生效，将重试…"; renderPanel();
            }
            return;
        }
        ScreenNode again = findBestNodeByCompact(info, new String[]{"再来一局", "继续pk"}, false);
        if (again != null) {
            if (now < lobbyNextClickAt) return;
            lobbyNextClickAt = now + 1800;
            if (clickScreenNode(again, findClickableBounds(again.node))) {
                markProgress(token);
                roundScore = 0; qno = "--/10"; answeredKeys.clear(); pending = null; skippedKey = null;
                inRound = false; roundCounted = false; lastQuestionKey = null;
                resetRoundTimer();
                detail = "已点击「再来一局」，等待匹配…"; renderPanel();
                AppLog.i(TAG, "点击「再来一局/继续PK」");
            } else {
                detail = "点击「再来一局」未生效，将重试…"; renderPanel();
            }
            return;
        }
        ScreenNode entry = findBestNodeByCompact(info, new String[]{"单词pk"}, false);
        if (entry != null && !looksLikePkPage(info)) {
            if (now < lobbyNextClickAt) return;
            lobbyNextClickAt = now + 2000;
            if (clickScreenNode(entry, findClickableBounds(entry.node))) {
                markProgress(token); detail = "正在进入「单词PK」…"; renderPanel();
                AppLog.i(TAG, "点击「单词PK」入口");
            } else { detail = "点击「单词PK」入口未生效，将重试…"; renderPanel(); }
            return;
        }
        if (looksLikePkPage(info)) {
            if (hasTextAny(info, new String[]{"PK详情"}) && !hasTextAny(info, new String[]{"开始PK"}) && now >= lobbyNextClickAt) {
                lobbyNextClickAt = now + 2000;
                if (safeBack()) { detail = "正在从 PK 详情页返回…"; renderPanel(); return; }
            }
            if (!detail.contains("「开始PK」")) { detail = "请选择教材/单元，确保页面出现「开始PK」"; renderPanel(); }
        } else if (!detail.contains("未找到")) {
            detail = "未找到「开始PK」/「单词PK」，请手动进入单词PK"; renderPanel();
        }
    }

    private void handleMatching(ScreenInfo info, int token) throws InterruptedException {
        if (!isActive(token)) return;
        if (!"MATCHING".equals(phase)) {
            setPhase(token, "MATCHING", "匹配对手中，请稍候…");
            matchStartAt = System.currentTimeMillis();
            AppLog.i(TAG, "进入匹配等待");
        }
        if (System.currentTimeMillis() - matchStartAt >= MATCH_TIMEOUT_MS) onMatchTimeout(token);
    }

    private void onMatchTimeout(int token) throws InterruptedException {
        if (!isActive(token)) return;
        matchFailures++;
        AppLog.i(TAG, "匹配超时 60 秒（连续第 " + matchFailures + " 次）");
        detail = "匹配超时，正在返回重试（" + matchFailures + "/" + MAX_MATCH_FAILURES + "）";
        renderPanel();
        safeBack();
        Thread.sleep(350);
        if (!isActive(token)) return;
        ScreenInfo s2 = readScreen();
        if (s2 != null && hasTextAny(s2, MATCH_TEXTS)) {
            safeBack();
            Thread.sleep(300);
            if (!isActive(token)) return;
        }
        if (matchFailures >= MAX_MATCH_FAILURES) {
            matchFailures = 0;
            phase = "LOBBY";
            detail = "连续 3 次匹配失败";
            lastProgressAt = System.currentTimeMillis();
            autoPause("连续 3 次匹配失败，已自动暂停");
        } else {
            setPhase(token, "LOBBY", "匹配超时，返回重试（" + matchFailures + "/" + MAX_MATCH_FAILURES + "）");
        }
    }

    private void handleAnswering(ScreenInfo info, int token) throws InterruptedException {
        if (!isActive(token)) return;
        if (!inRound) {
            inRound = true;
            roundScore = 0;
            answeredKeys.clear();
            pending = null;
            skippedKey = null;
            lastQuestionKey = null;
            matchFailures = 0;
            AppLog.i(TAG, "进入答题，开始新一局");
        }
        long now = System.currentTimeMillis();
        if (!"ANSWERING".equals(phase)) setPhase(token, "ANSWERING", "答题中");
        String q = info.progress != null ? info.progress.index + "/" + info.progress.total : null;
        if (q != null && !q.equals(qno)) { qno = q; renderPanel(); }
        List<AnswerEngine.Option> opts = info.options == null ? new ArrayList<AnswerEngine.Option>() : info.options;
        PromptInfo promptInfo = info.prompt;
        if (promptInfo == null || opts.size() != 4) {
            StringBuilder waitSig = new StringBuilder(promptInfo == null ? "<无题目>" : promptInfo.text).append("|").append(opts.size()).append("|");
            for (AnswerEngine.Option o : opts) waitSig.append("|").append(o.raw);
            String sig = waitSig.toString();
            if (!sig.equals(lastWaitDiagSig)) {
                lastWaitDiagSig = sig;
                AppLog.i(TAG, "等待题目：题目=" + (promptInfo == null ? "未识别" : promptInfo.text) + "，选项候选 " + opts.size() + " 个");
            }
            if (!detail.contains("等待题目")) { detail = "等待题目加载（需英文题目 + 4 个选项）…"; renderPanel(); }
            return;
        }
        String prompt = promptInfo.text;
        String key = makeQuestionKey(info.progress, prompt, opts);
        if (lastQuestionKey == null || !lastQuestionKey.equals(key)) {
            if (pending != null && !pending.key.equals(key)) settlePending(token, "进入下一题");
            lastQuestionKey = key;
            skippedKey = null;
            lastProgressAt = now;
            startQuestionTimer(key);
            if (pending == null || !pending.key.equals(key)) {
                detail = "第" + (q == null ? "?" : q) + "题：" + prompt;
                renderPanel();
            }
            StringBuilder rawList = new StringBuilder();
            for (int i = 0; i < opts.size(); i++) { if (i > 0) rawList.append(" / "); rawList.append(opts.get(i).raw); }
            AppLog.i(TAG, "识别题目 " + (q == null ? "?" : q) + " → " + prompt + " | 选项：" + rawList);
        }

        boolean posFb = hasPositiveFeedback(info);
        boolean negFb = hasNegativeFeedback(info);
        if (pending != null && pending.key.equals(key)) {
            if (negFb) {
                if (!pending.wrong) {
                    pending.wrong = true;
                    AppLog.i(TAG, "检测到答错反馈，等待下一题");
                    detail = "答错了，等待下一题…";
                    renderPanel();
                }
                return;
            }
            if (posFb) {
                if (!pending.scoreAwarded) {
                    pending.scoreAwarded = true;
                    addRoundScore(token, 10, "答对了");
                    detail = "答对了 +10 分，等待下一题…";
                    renderPanel();
                }
                learnPendingWord(pending, "答对反馈");
                return;
            }
            long sinceClick = now - pending.clickedAt;
            if (!pending.retried && sinceClick >= CLICK_RETRY_MS && sinceClick <= 3500) {
                if (!isActive(token)) return;
                pending.retried = true;
                pending.clickedAt = now;
                AppLog.i(TAG, "点击后 " + CLICK_RETRY_MS + "ms 无反馈，重试一次坐标点击");
                boolean retryOk = tapBounds(pending.optionBounds);
                pending.clicked = retryOk;
                if (!retryOk) AppLog.i(TAG, "重试坐标点击仍未成功");
            }
            return;
        }
        if (pending != null && !pending.key.equals(key)) settlePending(token, "题目已切换");
        if (answeredKeys.contains(key)) {
            if (!detail.equals("本题已作答，等待下一题…")) { detail = "本题已作答，等待下一题…"; renderPanel(); }
            return;
        }
        if (key.equals(skippedKey)) return;
        if (!isActive(token)) return;

        long startedAt = System.currentTimeMillis();
        AnswerEngine.Answer ans = AnswerEngine.resolveAnswer(prompt, opts, wordBank);
        if (!isActive(token)) return;
        if (ans == null) {
            skippedKey = key;
            detail = "无法确定「" + prompt + "」，不盲点，等待下一题";
            renderPanel();
            AppLog.i(TAG, "无法确定答案，跳过（不盲点）：" + prompt);
            return;
        }

        ScreenInfo verify = readScreen();
        if (verify == null || !isActive(token)) return;
        ScreenInfo vi = detectScreenInfo(verify);
        if (!"ANSWERING".equals(vi.phase) || vi.prompt == null || vi.options.size() != 4) {
            AppLog.i(TAG, "点击前界面已变化，放弃本次点击");
            return;
        }
        String vkey = makeQuestionKey(vi.progress, vi.prompt.text, vi.options);
        if (!vkey.equals(key)) { AppLog.i(TAG, "点击前题目已切换，放弃本次点击"); return; }
        AnswerEngine.Option targetOpt = null;
        for (AnswerEngine.Option o : vi.options) if (o.raw.equals(ans.option.raw)) { targetOpt = o; break; }
        if (targetOpt == null) { AppLog.i(TAG, "点击前目标选项已消失，放弃本次点击"); return; }

        long elapsed = System.currentTimeMillis() - startedAt;
        Pending p = new Pending();
        p.key = key; p.prompt = prompt; p.optionText = targetOpt.raw;
        p.optionBounds = targetOpt.clickBounds != null ? targetOpt.clickBounds : targetOpt.bounds;
        p.clickedAt = System.currentTimeMillis();
        pending = p;
        answeredKeys.add(key);
        lastProgressAt = System.currentTimeMillis();
        detail = "第" + (q == null ? "?" : q) + "题 → " + targetOpt.raw;
        renderPanel();
        AppLog.i(TAG, "作答 " + (q == null ? "?" : q) + "：" + prompt + " → " + targetOpt.raw + "（" + ans.reason + "，" + elapsed + "ms）");
        freezeAnswerTimer();
        boolean clicked = clickOptionNode(targetOpt);
        p.clicked = clicked;
        if (!clicked) AppLog.i(TAG, "选项点击未生效，800ms 后将自动重试一次");
    }

    private void settlePending(int token, String why) {
        Pending p = pending;
        if (p == null) return;
        pending = null;
        if (p.scoreAwarded || p.wrong) return;
        if (!p.clicked) return;
        // 只补记分数，不写词库：没有明确答对反馈时自动收录可能把错答案学进去。
        if (System.currentTimeMillis() - p.clickedAt <= 3500) {
            addRoundScore(token, 10, why == null ? "题目已推进" : why);
        } else {
            AppLog.i(TAG, "题目推进但未捕捉到答对/答错反馈，且距点击较久，本局不计分");
        }
    }

    private void addRoundScore(int token, int delta, String why) {
        if (!isTokenAlive(token)) return;
        roundScore += delta;
        AppLog.i(TAG, "[计分] +" + delta + " → 本局 " + roundScore + " 分（" + why + "）");
        renderPanel();
    }

    private void learnPendingWord(Pending p, String why) {
        if (p == null || p.learnAttempted) return;
        p.learnAttempted = true;
        if (wordBank != null) wordBank.learn(p.prompt, p.optionText, why);
    }

    private String detectOutcome(ScreenInfo screen) {
        if (hasTextAny(screen, new String[]{"PK获胜", "恭喜你", "你赢了", "胜利"})) return "获胜";
        if (hasTextAny(screen, new String[]{"PK失败", "你输了", "失败", "很遗憾"})) return "失败";
        if (hasTextAny(screen, new String[]{"平局", "打平"})) return "平局";
        return "完成";
    }

    private void handleResultScreen(ScreenInfo info, int token) throws InterruptedException {
        if (!isActive(token)) return;
        if (!"RESULT".equals(phase)) {
            setPhase(token, "RESULT", "结算中…");
            resultNextTryAt = 0;
            resultBlindTries = 0;
            AppLog.i(TAG, "进入结算页");
        }
        if (!roundCounted) {
            settlePending(token, "进入结算");
            if (!isTokenAlive(token)) return;
            roundCounted = true;
            inRound = false;
            lastQuestionKey = null;
            freezeAnswerTimer();
            freezeRoundTimer();
            String roundTimeText = formatDuration(getRoundElapsedMs(), false);
            roundsPlayed++;
            String outcome = detectOutcome(info);
            AppLog.i(TAG, "[对局结束] 第 " + roundsPlayed + " 局 | 本局得分 " + roundScore + " | 本局用时 " + roundTimeText + " | 结果：" + outcome);
            detail = "第 " + roundsPlayed + " 局结束：" + roundScore + " 分 · 用时 " + roundTimeText + " · " + outcome;
            renderPanel();
            if (roundsPlayed % REST_EVERY_ROUNDS == 0) {
                toast("已完成 " + roundsPlayed + " 局，休息 1.5 秒");
                Thread.sleep(REST_MS);
                if (!isActive(token)) return;
            }
        }
        long now = System.currentTimeMillis();
        if (now < resultNextTryAt) return;
        if (!isActive(token)) return;
        resultNextTryAt = now + 1500;
        detail = "正在关闭结算页…"; renderPanel();
        ScreenInfo s = readScreen();
        if (s == null || !isScreenResult(s)) { setPhase(token, "LOBBY", "已关闭结算页，准备下一局"); return; }
        ScreenNode closeNode = findCloseNode(s);
        if (closeNode != null) {
            clickScreenNode(closeNode, findClickableBounds(closeNode.node));
            if (waitResultGone(token, 900)) { setPhase(token, "LOBBY", "已关闭结算页，准备下一局"); return; }
        }
        if (!isActive(token)) return;
        AppLog.i(TAG, "关闭按钮未生效，执行返回");
        safeBack();
        if (waitResultGone(token, 900)) { setPhase(token, "LOBBY", "已返回，准备下一局"); return; }
        if (!isActive(token)) return;
        safeBack();
        if (waitResultGone(token, 1000)) { setPhase(token, "LOBBY", "已返回，准备下一局"); return; }
        if (!isActive(token)) return;
        // 兜底：部分结算弹窗的关闭按钮无文本/描述且拦截返回键，
        // 按「查看PK详情」按钮位置推算右上角 × 并点击。
        resultBlindTries++;
        ScreenNode detailBtn = findBestNodeByCompact(s, new String[]{"查看pk详情"}, false);
        if (detailBtn != null) {
            Rect b = detailBtn.clickBounds != null ? detailBtn.clickBounds : detailBtn.bounds;
            int x = Math.min(Math.max(b.right + Math.round(screenW * 0.02f), 40), screenW - 40);
            int y = Math.min(Math.max(b.top - Math.round(screenH * 0.176f), 80), screenH - 40);
            AppLog.i(TAG, "结算页兜底点击 × 附近：(" + x + "," + y + ")");
            tapBounds(new Rect(x - 2, y - 2, x + 2, y + 2));
            if (waitResultGone(token, 900)) { setPhase(token, "LOBBY", "已关闭结算页，准备下一局"); return; }
        }
        resultNextTryAt = System.currentTimeMillis() + 1500;
        detail = "结算页暂未关闭，稍后重试…"; renderPanel();
        AppLog.i(TAG, "结算页关闭失败，1.5 秒后重试");
    }

    // ------------------------------------------------------------------ 计时

    private static String pad2(int n) { return n < 10 ? "0" + n : String.valueOf(n); }

    private static String formatDuration(long ms, boolean tenths) {
        long v = Math.max(0, ms);
        if (tenths) {
            long totalTenths = v / 100;
            long mins = totalTenths / 600;
            long secs = (totalTenths % 600) / 10;
            long tenth = totalTenths % 10;
            return pad2((int) mins) + ":" + pad2((int) secs) + "." + tenth;
        }
        long totalSec = v / 1000;
        return pad2((int) (totalSec / 60)) + ":" + pad2((int) (totalSec % 60));
    }

    private long getAnswerElapsedMs() {
        if (answerStartAt > 0) return Math.max(0, System.currentTimeMillis() - answerStartAt);
        return Math.max(0, answerFrozenMs);
    }

    private long getRoundElapsedMs() {
        if (roundStartAt > 0) return roundFrozenMs + Math.max(0, System.currentTimeMillis() - roundStartAt);
        return Math.max(0, roundFrozenMs);
    }

    private void resetAnswerTimer() { answerStartAt = 0; answerFrozenMs = 0; }

    private void resetRoundTimer() {
        resetAnswerTimer();
        roundStartAt = 0; roundFrozenMs = 0; roundActive = false;
        lastAnswerTimeText = ""; lastRoundTimeText = "";
        updateTimeCard();
    }

    private void startQuestionTimer(String key) {
        if (!roundActive) { roundActive = true; roundStartAt = System.currentTimeMillis(); roundFrozenMs = 0; }
        answerFrozenMs = 0;
        answerStartAt = System.currentTimeMillis();
        updateTimeCard();
    }

    private void freezeAnswerTimer() {
        if (answerStartAt > 0) { answerFrozenMs = Math.max(0, System.currentTimeMillis() - answerStartAt); answerStartAt = 0; }
        updateTimeCard();
    }

    private void freezeRoundTimer() {
        if (roundStartAt > 0) { roundFrozenMs += Math.max(0, System.currentTimeMillis() - roundStartAt); roundStartAt = 0; }
        roundActive = false;
        updateTimeCard();
    }

    private void updateTimeCard() {
        if (!panelShown) return;
        final String ans = formatDuration(getAnswerElapsedMs(), true);
        final String rnd = formatDuration(getRoundElapsedMs(), false);
        if (ans.equals(lastAnswerTimeText) && rnd.equals(lastRoundTimeText)) return;
        lastAnswerTimeText = ans;
        lastRoundTimeText = rnd;
        ui.post(new Runnable() {
            @Override public void run() {
                if (tvAnswerTime != null) tvAnswerTime.setText(ans);
                if (tvRoundTime != null) tvRoundTime.setText(rnd);
            }
        });
    }

    // ------------------------------------------------------------------ 悬浮窗

    private WindowManager wm;
    private FrameLayout overlayRoot;
    private LinearLayout panelView;
    private FrameLayout bubbleView;
    private WindowManager.LayoutParams overlayLp;
    private TextView tvStatus, tvRounds, tvScore, tvQno, tvAnswerTime, tvRoundTime, tvDetail, tvDot, tvBubbleDot;
    private TextView btnMain, btnPause;
    private volatile boolean panelShown = false;
    private volatile boolean minimized = false;
    private volatile int panelX = 0, panelY = 0, panelW = 0, panelH = 0;

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView makeText(String text, float sp, int color, int gravity) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (gravity != 0) tv.setGravity(gravity);
        return tv;
    }

    private void showPanelInternal() {
        if (panelShown && overlayRoot != null) {
            overlayRoot.setVisibility(View.VISIBLE);
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            AppLog.w(TAG, "没有悬浮窗权限");
            return;
        }
        try {
            wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            overlayRoot = new FrameLayout(this);
            panelView = new LinearLayout(this);
            panelView.setOrientation(LinearLayout.VERTICAL);
            panelView.setPadding(dp(12), dp(10), dp(12), dp(10));
            panelView.setBackground(rounded(0xE61B2433, 14));

            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(34)));
            TextView tvGrip = makeText("⋮⋮", 13, 0xFF94A3B8, Gravity.CENTER_VERTICAL);
            tvGrip.setPadding(0, 0, dp(4), 0);
            TextView tvTitle = makeText("E听说自动答题", 15, 0xFFF8FAFC, Gravity.CENTER_VERTICAL);
            tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            TextView btnMin = makeText("—", 16, 0xFFE2E8F0, Gravity.CENTER);
            btnMin.setBackground(rounded(0xFF334155, 8));
            LinearLayout.LayoutParams minLp = new LinearLayout.LayoutParams(dp(28), dp(28));
            minLp.rightMargin = dp(6);
            TextView btnClose = makeText("×", 18, 0xFFFCA5A5, Gravity.CENTER);
            btnClose.setBackground(rounded(0xFF3F2A33, 8));
            btnClose.setLayoutParams(new LinearLayout.LayoutParams(dp(28), dp(28)));
            header.addView(tvGrip);
            header.addView(tvTitle, titleLp);
            header.addView(btnMin, minLp);
            header.addView(btnClose);
            panelView.addView(header);

            LinearLayout row1 = new LinearLayout(this);
            row1.setOrientation(LinearLayout.HORIZONTAL);
            row1.setGravity(Gravity.CENTER_VERTICAL);
            row1.setPadding(0, dp(4), 0, 0);
            tvDot = makeText("●", 11, 0xFF94A3B8, Gravity.CENTER_VERTICAL);
            tvDot.setPadding(0, 0, dp(4), 0);
            tvStatus = makeText("待机", 14, 0xFFF8FAFC, Gravity.CENTER_VERTICAL);
            tvStatus.setTypeface(null, android.graphics.Typeface.BOLD);
            tvRounds = makeText("已打 0 局", 12, 0xFFCBD5E1, Gravity.CENTER_VERTICAL);
            row1.addView(tvDot);
            row1.addView(tvStatus, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            row1.addView(tvRounds);
            panelView.addView(row1, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout row2 = new LinearLayout(this);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            row2.setGravity(Gravity.CENTER_VERTICAL);
            row2.setPadding(0, dp(2), 0, 0);
            tvScore = makeText("本局 0 分", 12, 0xFFFDE68A, Gravity.CENTER_VERTICAL);
            tvQno = makeText("题号 --/10", 12, 0xFFCBD5E1, Gravity.CENTER_VERTICAL);
            row2.addView(tvScore, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            row2.addView(tvQno);
            panelView.addView(row2, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout timeCard = new LinearLayout(this);
            timeCard.setOrientation(LinearLayout.HORIZONTAL);
            timeCard.setGravity(Gravity.CENTER_VERTICAL);
            timeCard.setPadding(dp(9), dp(6), dp(9), dp(6));
            timeCard.setBackground(rounded(0xFF2B3A4F, 10));
            LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tcLp.topMargin = dp(5); tcLp.bottomMargin = dp(5);
            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            left.addView(makeText("答题时间", 10, 0xFF7DD3FC, 0));
            tvAnswerTime = makeText("00:00.0", 21, 0xFFF8FAFC, 0);
            tvAnswerTime.setTypeface(null, android.graphics.Typeface.BOLD);
            left.addView(tvAnswerTime);
            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setGravity(Gravity.END);
            right.addView(makeText("本局总用时", 10, 0xFF94A3B8, Gravity.END));
            tvRoundTime = makeText("00:00", 14, 0xFFCBD5E1, Gravity.END);
            tvRoundTime.setTypeface(null, android.graphics.Typeface.BOLD);
            right.addView(tvRoundTime);
            timeCard.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            timeCard.addView(right);
            panelView.addView(timeCard, tcLp);

            tvDetail = makeText("按住标题可拖动 · 点「开始」运行", 11, 0xFF94A3B8, 0);
            tvDetail.setMaxLines(1);
            tvDetail.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            detailLp.topMargin = dp(4); detailLp.bottomMargin = dp(6);
            panelView.addView(tvDetail, detailLp);

            LinearLayout buttons = new LinearLayout(this);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            buttons.setGravity(Gravity.CENTER_VERTICAL);
            btnMain = makeText("开始", 15, Color.WHITE, Gravity.CENTER);
            btnMain.setBackground(rounded(0xFF22C55E, 10));
            btnPause = makeText("暂停", 13, 0xFFE2E8F0, Gravity.CENTER);
            btnPause.setBackground(rounded(0xFF334155, 10));
            LinearLayout.LayoutParams mainLp = new LinearLayout.LayoutParams(0, dp(44), 1);
            mainLp.rightMargin = dp(6);
            buttons.addView(btnMain, mainLp);
            buttons.addView(btnPause, new LinearLayout.LayoutParams(dp(64), dp(44)));
            panelView.addView(buttons, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            bubbleView = new FrameLayout(this);
            bubbleView.setBackground(rounded(0xE61B2433, 27));
            TextView tvBubble = makeText("E", 20, Color.WHITE, Gravity.CENTER);
            tvBubble.setTypeface(null, android.graphics.Typeface.BOLD);
            tvBubble.setLayoutParams(new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
            tvBubbleDot = makeText("●", 9, 0xFF94A3B8, 0);
            FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
            dotLp.topMargin = dp(6); dotLp.rightMargin = dp(6);
            tvBubbleDot.setLayoutParams(dotLp);
            bubbleView.addView(tvBubble);
            bubbleView.addView(tvBubbleDot);
            bubbleView.setVisibility(View.GONE);

            overlayRoot.addView(panelView, new FrameLayout.LayoutParams(dp(PANEL_WIDTH_DP), FrameLayout.LayoutParams.WRAP_CONTENT));
            overlayRoot.addView(bubbleView, new FrameLayout.LayoutParams(dp(BUBBLE_SIZE_DP), dp(BUBBLE_SIZE_DP)));
            overlayLp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            overlayLp.gravity = Gravity.TOP | Gravity.START;
            overlayLp.x = Math.max(dp(8), screenW - dp(PANEL_WIDTH_DP) - dp(8));
            overlayLp.y = dp(64);
            panelX = overlayLp.x; panelY = overlayLp.y;
            panelW = dp(PANEL_WIDTH_DP); panelH = dp(PANEL_HEIGHT_GUESS_DP);

            btnMain.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (running) stopRun("已手动停止", false); else startRun();
                }
            });
            btnPause.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { togglePause(); }
            });
            btnMin.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { setMinimized(true); }
            });
            btnClose.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { stopRun("已退出", true); hidePanelInternal(false); }
            });
            attachDrag(header, false);
            attachDrag(tvTitle, false);
            attachDrag(tvGrip, false);
            attachDrag(bubbleView, true);
            attachDrag(tvBubble, true);
            attachDrag(tvBubbleDot, true);

            wm.addView(overlayRoot, overlayLp);
            panelShown = true;
            minimized = false;
            renderPanelForce();
            overlayRoot.post(new Runnable() { @Override public void run() { updatePanelMetrics(); } });
            ui.postDelayed(timeTicker, 100);
        } catch (Throwable e) {
            AppLog.e(TAG, "创建悬浮窗失败：" + e, e);
            toast("悬浮窗创建失败，请检查悬浮窗权限");
        }
    }

    private void hidePanelInternal(boolean stop) {
        if (stop) stopRun("已退出", true);
        try { ui.removeCallbacks(timeTicker); } catch (Throwable ignored) {}
        if (overlayRoot != null && wm != null) {
            try { wm.removeView(overlayRoot); } catch (Throwable ignored) {}
        }
        overlayRoot = null; panelView = null; bubbleView = null;
        tvStatus = tvRounds = tvScore = tvQno = tvAnswerTime = tvRoundTime = tvDetail = tvDot = tvBubbleDot = null;
        btnMain = btnPause = null;
        panelShown = false;
        minimized = false;
    }

    private void updatePanelMetrics() {
        if (overlayRoot == null) return;
        if (minimized) {
            panelW = dp(BUBBLE_SIZE_DP); panelH = dp(BUBBLE_SIZE_DP);
        } else if (panelView != null) {
            panelW = panelView.getWidth() > 0 ? panelView.getWidth() : dp(PANEL_WIDTH_DP);
            panelH = panelView.getHeight() > 0 ? panelView.getHeight() : dp(PANEL_HEIGHT_GUESS_DP);
        }
        if (overlayLp != null) { panelX = overlayLp.x; panelY = overlayLp.y; }
    }

    private boolean pointInFloatPanel(int x, int y) {
        if (!panelShown || overlayRoot == null) return false;
        int w = panelW > 0 ? panelW : dp(PANEL_WIDTH_DP);
        int h = panelH > 0 ? panelH : dp(PANEL_HEIGHT_GUESS_DP);
        return x >= panelX - dp(2) && x <= panelX + w + dp(2) && y >= panelY - dp(2) && y <= panelY + h + dp(2);
    }

    private void movePanelAwayFrom(int tx, int ty) {
        if (!panelShown || overlayRoot == null || overlayLp == null) return;
        final int w = panelW > 0 ? panelW : dp(PANEL_WIDTH_DP);
        final int h = panelH > 0 ? panelH : dp(PANEL_HEIGHT_GUESS_DP);
        final int margin = dp(8);
        int[][] cands = {
                {margin, dp(64)},
                {screenW - w - margin, dp(64)},
                {margin, screenH - h - dp(96)},
                {screenW - w - margin, screenH - h - dp(96)}
        };
        int[] best = null;
        for (int[] c : cands) {
            int x = Math.max(0, Math.min(c[0], Math.max(0, screenW - w)));
            int y = Math.max(0, Math.min(c[1], Math.max(0, screenH - h)));
            boolean covers = tx >= x - dp(4) && tx <= x + w + dp(4) && ty >= y - dp(4) && ty <= y + h + dp(4);
            if (!covers) { best = new int[]{x, y}; break; }
        }
        if (best == null) {
            int bestDist = -1;
            for (int[] c : cands) {
                int x = Math.max(0, Math.min(c[0], Math.max(0, screenW - w)));
                int y = Math.max(0, Math.min(c[1], Math.max(0, screenH - h)));
                int dist = Math.abs((x + w / 2) - tx) + Math.abs((y + h / 2) - ty);
                if (dist > bestDist) { bestDist = dist; best = new int[]{x, y}; }
            }
        }
        if (best == null) return;
        final int nx = best[0], ny = best[1];
        ui.post(new Runnable() {
            @Override public void run() {
                if (overlayRoot == null || overlayLp == null || wm == null) return;
                overlayLp.x = nx; overlayLp.y = ny;
                try { wm.updateViewLayout(overlayRoot, overlayLp); } catch (Throwable ignored) {}
                panelX = nx; panelY = ny;
            }
        });
        try { Thread.sleep(90); } catch (InterruptedException ignored) {}
    }

    private void setMinimized(boolean flag) {
        if (overlayRoot == null || panelView == null || bubbleView == null) return;
        minimized = flag;
        panelView.setVisibility(flag ? View.GONE : View.VISIBLE);
        bubbleView.setVisibility(flag ? View.VISIBLE : View.GONE);
        int w = flag ? dp(BUBBLE_SIZE_DP) : dp(PANEL_WIDTH_DP);
        int h = flag ? dp(BUBBLE_SIZE_DP) : dp(PANEL_HEIGHT_GUESS_DP);
        overlayLp.x = Math.max(0, Math.min(overlayLp.x, Math.max(0, screenW - w)));
        overlayLp.y = Math.max(0, Math.min(overlayLp.y, Math.max(0, screenH - h)));
        try { wm.updateViewLayout(overlayRoot, overlayLp); } catch (Throwable ignored) {}
        updatePanelMetrics();
    }

    private void attachDrag(final View v, final boolean bubble) {
        if (v == null) return;
        v.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;
            long downAt;
            @Override public boolean onTouch(View view, MotionEvent event) {
                int action = event.getAction();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = event.getRawX(); downY = event.getRawY();
                    startX = overlayLp == null ? 0 : overlayLp.x;
                    startY = overlayLp == null ? 0 : overlayLp.y;
                    moved = false; downAt = System.currentTimeMillis();
                    return true;
                } else if (action == MotionEvent.ACTION_MOVE) {
                    float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                    if (!moved && (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4))) moved = true;
                    if (moved && overlayRoot != null && overlayLp != null && wm != null) {
                        int w = panelW > 0 ? panelW : dp(PANEL_WIDTH_DP);
                        int h = panelH > 0 ? panelH : dp(PANEL_HEIGHT_GUESS_DP);
                        int nx = Math.max(0, Math.min(startX + (int) dx, Math.max(0, screenW - w)));
                        int ny = Math.max(0, Math.min(startY + (int) dy, Math.max(0, screenH - h)));
                        overlayLp.x = nx; overlayLp.y = ny;
                        try { wm.updateViewLayout(overlayRoot, overlayLp); } catch (Throwable ignored) {}
                        panelX = nx; panelY = ny;
                    }
                    return true;
                } else if (action == MotionEvent.ACTION_UP) {
                    if (!moved && System.currentTimeMillis() - downAt < 500 && bubble) setMinimized(false);
                    return true;
                }
                return true;
            }
        });
    }

    private final Runnable timeTicker = new Runnable() {
        @Override public void run() {
            if (!panelShown) return;
            updateTimeCard();
            ui.postDelayed(this, 100);
        }
    };

    private void renderPanel() {
        if (!panelShown) return;
        final String status = statusLabel();
        String sig = status + "|" + roundsPlayed + "|" + roundScore + "|" + qno + "|" + detail + "|" + running + "|" + paused + "|" + phase;
        if (sig.equals(lastUiSig)) return;
        lastUiSig = sig;
        ui.post(new Runnable() { @Override public void run() { applyPanelUi(status); } });
    }

    private void renderPanelForce() {
        lastUiSig = "";
        renderPanel();
    }

    private String statusLabel() {
        if (!running) return "待机";
        if (paused) return "已暂停";
        if ("LOBBY".equals(phase) || "IDLE".equals(phase)) return "待机";
        if ("MATCHING".equals(phase)) return "等待匹配";
        if ("ANSWERING".equals(phase)) return "答题中";
        if ("RESULT".equals(phase)) return "结算中";
        return "待机";
    }

    private void applyPanelUi(String status) {
        if (!panelShown || tvStatus == null) return;
        try {
            tvStatus.setText(status);
            tvRounds.setText("已打 " + roundsPlayed + " 局");
            tvScore.setText("本局 " + roundScore + " 分");
            tvQno.setText("题号 " + qno);
            tvDetail.setText(detail == null ? "" : detail);
            btnMain.setText(running ? "停止" : "开始");
            btnMain.setBackground(rounded(running ? 0xFFEF4444 : 0xFF22C55E, 10));
            btnPause.setText(paused ? "继续" : "暂停");
            btnPause.setEnabled(running);
            btnPause.setAlpha(running ? 1f : 0.45f);
            btnPause.setBackground(rounded(paused ? 0xFFD97706 : 0xFF334155, 10));
            int dotColor = 0xFF94A3B8, statusColor = 0xFFF8FAFC;
            if (running) {
                if (paused) { dotColor = 0xFFF97316; statusColor = 0xFFFDBA74; }
                else if ("MATCHING".equals(phase)) { dotColor = 0xFFF59E0B; statusColor = 0xFFFCD34D; }
                else if ("ANSWERING".equals(phase)) { dotColor = 0xFF22C55E; statusColor = 0xFF86EFAC; }
                else if ("RESULT".equals(phase)) { dotColor = 0xFFA78BFA; statusColor = 0xFFC4B5FD; }
                else { dotColor = 0xFF38BDF8; }
            }
            tvDot.setTextColor(dotColor);
            tvStatus.setTextColor(statusColor);
            if (tvBubbleDot != null) tvBubbleDot.setTextColor(dotColor);
        } catch (Throwable e) {
            AppLog.w(TAG, "刷新悬浮窗失败：" + e);
        }
    }

    private void toast(final String msg) {
        ui.post(new Runnable() {
            @Override public void run() {
                try { Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) {}
            }
        });
    }
}
