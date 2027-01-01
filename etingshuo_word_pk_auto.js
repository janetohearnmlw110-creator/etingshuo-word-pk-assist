/**
 * ============================================================================
 *  E听说中学（com.ets100.secondary）·「单词PK」全自动连续对局脚本
 *  适用运行时：AutoX.js 6.x（Rhino 引擎 + 无障碍服务）
 *  文件编码：UTF-8    依赖：无第三方依赖（只用 AutoX.js 内置模块与 Java 标准库）
 *  许可协议：MIT + NO CLAUDE License（MITNC-1.0）
 *  SPDX-License-Identifier: LicenseRef-MITNC-1.0（完整条款见仓库根目录 LICENSE）
 * ----------------------------------------------------------------------------
 *  说明：
 *  1. AutoX.js 实际公开的悬浮窗接口是 floaty.rawWindow() / floaty.window()，
 *     源码中并没有 floatingWindow / setFloatView 这两个 API（后者常见于其它
 *     Auto.js 分支或封装）。本脚本用 floaty.rawWindow() 实现同等的“可拖动、
 *     置顶、半透明、按钮可点”的控制面板；创建/关闭集中在 createFloatingPanel()
 *     与 cleanup()，如需移植到别的运行时，只改这两个适配函数即可。
 *  2. 状态机：IDLE（非目标 App）→ LOBBY（开始PK/单词PK入口）→ MATCHING（匹配中）
 *     → ANSWERING（英文题目 + 4 个中文释义选项）→ RESULT（结算页关闭/返回）→ LOBBY。
 *  3. 答题优先级：本地词库精确/小写模糊 → 词性前缀 + 中文释义包含 → 人名地名
 *     音译首字对齐 → 在线词典（800ms 超时）→ 按词性推测；无法判断则跳过，不盲点。
 *  4. 启动前请把 AutoX.js 的“悬浮窗权限”和“无障碍服务”都打开；建议从
 *     「单词PK」页（能看到「开始PK」）点击悬浮窗的「开始」。
 * ============================================================================
 */

// ============================================================================
// 一、配置与常量
// ============================================================================
var CONFIG = {
    PACKAGE: "com.ets100.secondary",
    POLL_MS: 120,                    // 轮询间隔（100~300ms）
    MATCH_TIMEOUT_MS: 60000,         // 匹配超时：60 秒
    STALL_TIMEOUT_MS: 60000,         // 60 秒无进展自动暂停
    MAX_MATCH_FAILURES: 3,           // 连续 3 次匹配失败自动暂停
    REST_EVERY_ROUNDS: 5,            // 每 5 局短暂休息
    REST_MS: 1500,                   // 休息 1.5 秒（1~2 秒之间）
    CLICK_RETRY_MS: 800,             // 点击后无反馈，800ms 后重试一次坐标点击
    ONLINE_LOOKUP: true,             // 本地词库未命中时是否查在线词典
    ONLINE_TIMEOUT_MS: 800,          // 在线词典总超时（严格 800ms）
    ONLINE_FAIL_CACHE_MS: 60000,     // 在线查询失败只短缓存 60 秒，之后允许重试
    ONLINE_CONNECT_TIMEOUT_MS: 350,
    ONLINE_READ_TIMEOUT_MS: 400,
    PANEL_WIDTH_DP: 300,             // 悬浮窗宽度（dp）
    PANEL_HEIGHT_GUESS_DP: 262,      // 避让/夹取位置时估算的悬浮窗高度（dp）
    BUBBLE_SIZE_DP: 54,              // 最小化后的气泡尺寸（dp）
    LOG_TAG: "[E听说PK]"
};

// 结算页识别词（compact 后做包含匹配）
var RESULT_TEXTS = ["恭喜你", "PK获胜", "PK失败", "查看PK详情", "你赢了", "你输了", "本局结束", "比赛结束", "平局"];
// 匹配中识别词
var MATCH_TEXTS = ["匹配中", "正在匹配", "正在寻找对手", "寻找对手中", "等待对手中"];
// 答题反馈
var POSITIVE_FEEDBACK = ["+10", "答对了", "你真棒", "回答正确", "太棒了"];
var NEGATIVE_FEEDBACK = ["答错了", "回答错误", "答得不对", "未答对", "再接再厉"];
// 纯中文候选选项里需要排除的界面用语（带词性前缀的选项不受此表影响）
var UI_OPTION_BLACKLIST = [
    "开始pk", "单词pk", "匹配中", "正在匹配", "匹配对手", "寻找对手", "等待对手",
    "匹配成功", "取消匹配", "开始匹配", "恭喜你", "pk获胜", "pk失败", "查看pk详情",
    "答对了", "你真棒", "答错了", "太棒了", "回答正确", "回答错误", "再接再厉", "很遗憾",
    "再来一局", "继续pk", "返回", "确定", "取消", "关闭", "提示", "规则", "排行榜",
    "结算中", "本局结束", "平局", "下一题", "完成", "退出", "暂停", "继续", "开始", "停止",
    "请选择", "剩余时间", "倒计时", "提交答案", "查看答案", "正确答案", "查看详情",
    "对方", "我方", "已作答", "未作答", "作答中", "答题中", "抢答", "对方已答", "对方已作答"
];

// 阶段显示名（LOBBY/IDLE 对外都显示“待机”）
var PHASE_LABEL = {
    IDLE: "待机",
    LOBBY: "待机",
    MATCHING: "等待匹配",
    ANSWERING: "答题中",
    RESULT: "结算中"
};

// 全局运行状态（UI 线程与工作线程共享）
var state = {
    running: false,          // 自动对局是否处于运行状态
    paused: false,           // 暂停标记
    runToken: 0,             // 运行代次：Stop/Start 时自增，旧线程立即失效
    phase: "IDLE",
    detail: "请打开 E听说中学 → 单词PK，再点「开始」",
    roundsPlayed: 0,         // 已打局数（脚本本次运行期间累计）
    roundScore: 0,           // 本局得分
    qno: "--/10",            // 当前题号
    matchFailures: 0,        // 连续匹配失败次数
    phaseSince: 0,
    matchStartAt: 0,
    lastProgressAt: 0,
    lobbyNextClickAt: 0,
    resultNextTryAt: 0,
    answeredKeys: {},        // 本局已答题目 key 集合
    pending: null,           // 当前已点击、等待反馈的题目
    skippedKey: null,        // 无法确定答案、放弃点击的题目
    inRound: false,
    roundCounted: false,
    lastQuestionKey: null,
    minimized: false,
    keepAliveId: null,
    lastUiSig: "",
    // 答题计时（当前题 / 本局总用时）
    answerStartAt: 0,        // 当前题计时起点；0 表示未在计时
    answerFrozenMs: 0,       // 已点击/已结束时冻结的本题用时
    answerKey: null,
    roundStartAt: 0,         // 本局计时起点；0 表示未在计时
    roundFrozenMs: 0,        // 本局已冻结的累计用时
    roundActive: false,
    timeTickerId: null,
    lastAnswerTimeText: "",
    lastRoundTimeText: "",
    lastOptionTrimSig: "",
    lastWaitDiagSig: ""
};

var floatWin = null;         // floaty.rawWindow 返回的悬浮窗对象
var cleanedUp = false;

// ============================================================================
// 二、基础工具
// ============================================================================
var DENSITY = (function () {
    try {
        return context.getResources().getDisplayMetrics().density;
    } catch (e) {
        return 1;
    }
})();

function dp(v) {
    return Math.round(v * DENSITY);
}

function screenWidth() {
    try { return device.width; } catch (e) {}
    try { return context.getResources().getDisplayMetrics().widthPixels; } catch (e2) {}
    return 1080;
}

function screenHeight() {
    try { return device.height; } catch (e) {}
    try { return context.getResources().getDisplayMetrics().heightPixels; } catch (e2) {}
    return 1920;
}

function normText(s) {
    if (s === null || typeof s === "undefined") return "";
    return String(s)
        .replace(/[\u00a0\u3000]/g, " ")
        .replace(/[’‘`]/g, "'")
        .replace(/[“”]/g, "\"")
        .replace(/\s+/g, " ")
        .trim();
}

// 去空白 + 小写，用于界面关键字包含匹配
function compact(s) {
    return normText(s).replace(/\s+/g, "").toLowerCase();
}

function logi(msg) {
    try {
        log(CONFIG.LOG_TAG + " " + msg);
    } catch (e) {}
}

function toastUi(msg) {
    try {
        if (typeof ui !== "undefined" && ui && typeof ui.run === "function") {
            ui.run(function () {
                try { toast(msg); } catch (e) {}
            });
        } else {
            toast(msg);
        }
    } catch (e) {}
}

function getCurrentPackageSafe() {
    try {
        var p = currentPackage();
        return p ? String(p) : "";
    } catch (e) {
        return "";
    }
}

function isTokenAlive(token) {
    return state.running && state.runToken === token;
}

// 只有“运行中、未暂停、代次匹配”才允许产生任何屏幕点击
function isActive(token) {
    return state.running && !state.paused && state.runToken === token;
}

// 可被 Stop 快速打断的等待（不响应暂停，仅用于关闭悬浮窗后的收尾等极短场景）
function sleepToken(token, ms) {
    var end = Date.now() + ms;
    while (Date.now() < end) {
        if (!isTokenAlive(token)) return false;
        sleep(Math.max(1, Math.min(50, end - Date.now())));
    }
    return isTokenAlive(token);
}

// 响应 Stop 与 Pause 的等待
function interruptibleWait(ms, token) {
    var end = Date.now() + ms;
    while (Date.now() < end) {
        if (!isActive(token)) return false;
        sleep(Math.max(1, Math.min(80, end - Date.now())));
    }
    return isActive(token);
}

// ============================================================================
// 三、中文释义处理、同义词归并与选项解析
// ============================================================================
// 常见同义释义归并：同一组内的词在匹配时视为同一个“语义 token”，
// 例如 在线词典的“每个人/人人/大家”能与选项“每人/所有人”对齐。
var SYNONYM_GROUPS = [
    ["每人", "每个人", "人人", "大家", "所有人", "各位", "每一位"],
    ["每个", "各自", "每一个"],
    ["另外的人", "其他人", "别人", "其它人"],
    ["另外的", "其他的", "别的", "其它"],
    ["你好", "喂", "嗨", "哈喽", "哈罗", "您好"],
    ["再见", "再会", "拜拜"],
    ["开始", "着手", "启动", "动手"],
    ["招呼", "问候", "打招呼", "致意", "问好"],
    ["谈话", "交谈", "对话", "会话"],
    ["拼写", "用字母拼", "拼", "拼读"],
    ["铃", "铃声", "钟", "钟声", "铃响"],
    ["部分", "地区", "区域", "节", "局部"],
    ["单元", "单位"],
    ["过渡单元", "起始单元", "预备单元"],
    ["中华人民共和国", "中国"],
    ["中国人民解放军", "解放军"],
    ["世界卫生组织", "世卫组织", "世界卫生机构"],
    ["虚拟现实", "虚拟实境"],
    ["互相", "彼此", "相互"],
    ["怎样", "如何", "怎么", "怎么样"],
    ["时间", "时候", "次"],
    ["为了", "给", "对", "向"],
    ["令人愉快的", "宜人的", "好的", "美好的", "不错的"],
    ["遇见", "相逢", "见到", "碰到", "认识"],
    ["感谢", "谢谢", "多谢", "致谢"],
    ["健康的", "美好的", "身体好", "很好"],
    ["早晨", "上午", "早上", "清晨"],
    ["班级", "课", "课堂"],
    ["名字", "名称", "姓名"],
    ["去", "走", "前往", "行走"],
    ["人", "人们", "人民", "人类"],
    ["东西", "事情", "事物"],
    ["乐趣", "快乐", "有趣"],
    ["院子", "园圃", "庭院"],
    ["胡萝卜", "红萝卜"],
    ["鹅", "雁"],
    ["数数", "数", "计数"],
    ["另一", "又一", "另一个"],
    ["其他的", "别的", "另外的"],
    ["圈出", "圈", "画圈"],
    ["看", "瞧", "看瞧", "观看"],
    ["埃玛", "艾玛", "爱玛"],
    ["埃拉", "艾拉"],
    ["海伦", "海仑"],
    ["彼得", "彼特"],
    ["米勒", "米勒尔"],
    ["布朗", "勃朗"]
];
var SYNONYM_INDEX = {};
(function () {
    for (var i = 0; i < SYNONYM_GROUPS.length; i++) {
        var g = SYNONYM_GROUPS[i];
        if (!g || !g.length) continue;
        var canon = g[0];
        for (var j = 0; j < g.length; j++) {
            SYNONYM_INDEX[g[j]] = canon;
        }
    }
})();

// 把一段中文释义拆成归一化的语义 token（去词性前缀、去括号注释、按标点切分、同义词归并）
function glossTokens(s) {
    var t = normText(s);
    if (!t) return [];
    t = t.replace(/[（(][^）)]*[）)]/g, " ");
    t = t.replace(/[；;，,、\/／|｜]/g, ";");
    var parts = t.split(";");
    var out = [];
    for (var i = 0; i < parts.length; i++) {
        var p = parts[i].replace(/[\s.。!！?？:：·•\-—]/g, "");
        if (!p) continue;
        var canon = SYNONYM_INDEX[p] || p;
        if (out.indexOf(canon) < 0) out.push(canon);
    }
    return out;
}

var POS_ALIASES = {
    n: "n", v: "v", vt: "v", vi: "v", adj: "adj", adv: "adv", pron: "pron",
    prep: "prep", conj: "conj", interj: "interj", int: "interj", art: "art",
    num: "num", abbr: "abbr", aux: "aux", modal: "aux", det: "det",
    pl: "n", phr: "phr", phrase: "phr"
};

function canonicalPos(p) {
    var k = String(p === null || typeof p === "undefined" ? "" : p)
        .toLowerCase()
        .replace(/[.．\s]/g, "");
    return POS_ALIASES[k] || "";
}

/**
 * 解析选项文本，例如：
 *   "n. 铃（声）；钟（声）"        → pos=["n"], gloss="铃（声）；钟（声）"
 *   "pron. & adj. 另外的人（或物）" → pos=["pron","adj"]
 *   "aux v. & v. 做；干"          → pos=["aux","v"]
 *   "A. 米勒"                     → pos=[], gloss="米勒"
 * raw 保留完整文本用于点击时精确匹配。
 */
function matchPosPrefix(s) {
    // 支持 "n. 铃" / "n.铃" / "n 单元" / "aux v. & v. 做" 等写法
    return s.match(/^(interj|pron|prep|conj|abbr|modal|adj|adv|aux|num|art|det|pl|phr|vt|vi|int|n|v)(?:[.．]\s*|\s+|(?=\s|[&＆\/／,，、]|$))/i);
}

function parseOption(raw) {
    var original = normText(raw);
    var t = original.replace(/^[A-DＡ-Ｄ]\s*[.、．:：)）]\s*/, "");
    var pos = [];
    var rest = t;
    var guard = 0;
    while (guard++ < 8) {
        rest = rest.replace(/^\s+/, "");
        var m = matchPosPrefix(rest);
        if (!m) break;
        var cp = canonicalPos(m[1]);
        if (!cp) break;
        if (pos.indexOf(cp) < 0) pos.push(cp);
        rest = rest.slice(m[0].length).replace(/^\s+/, "");
        // 只有连接符后面还跟着词性标记时才继续吃连接符
        var conn = rest.match(/^[&＆\/／,，、]\s*/);
        if (conn) {
            var after = rest.slice(conn[0].length);
            if (matchPosPrefix(after)) {
                rest = after;
            } else {
                break;
            }
        }
    }
    var gloss = rest.trim();
    return {
        raw: original,
        text: t,
        pos: pos,
        gloss: gloss,
        tokens: glossTokens(gloss)
    };
}

// 词性匹配分：词性一致加分，明显冲突减分；专有名词（无词性前缀）单独处理
function posScore(entryPos, entryProper, opt) {
    if (entryPos && entryPos.length && opt.pos && opt.pos.length) {
        for (var i = 0; i < entryPos.length; i++) {
            if (opt.pos.indexOf(entryPos[i]) >= 0) return 6;
        }
        return -5;
    }
    if (entryPos && entryPos.length && (!opt.pos || !opt.pos.length)) {
        return entryProper ? -8 : 0;
    }
    if ((!entryPos || !entryPos.length) && entryProper) {
        return (opt.pos && opt.pos.length) ? -5 : 3;
    }
    return 0;
}

// 中文释义相似度：同义 token 精确命中 4 分、包含 2 分、整体包含 2 分、汉字重合兜底
function glossScore(entryTokens, optTokens) {
    if (!entryTokens || !optTokens || !entryTokens.length || !optTokens.length) return 0;
    var score = 0;
    for (var i = 0; i < entryTokens.length; i++) {
        for (var j = 0; j < optTokens.length; j++) {
            var a = entryTokens[i];
            var b = optTokens[j];
            if (!a || !b) continue;
            if (a === b) {
                score += 4;
            } else if (a.length >= 2 && b.length >= 2 && (a.indexOf(b) >= 0 || b.indexOf(a) >= 0)) {
                score += 2;
            }
        }
    }
    var ea = entryTokens.join("");
    var oa = optTokens.join("");
    if (ea && oa && (ea.indexOf(oa) >= 0 || oa.indexOf(ea) >= 0)) score += 2;
    var seen = {};
    var shared = 0;
    for (var k = 0; k < oa.length; k++) {
        var ch = oa.charAt(k);
        if (!/[\u4e00-\u9fa5]/.test(ch) || seen[ch]) continue;
        seen[ch] = true;
        if (ea.indexOf(ch) >= 0) shared++;
    }
    score += Math.min(2, shared * 0.5);
    return score;
}

// 对一组候选选项按“词性 + 释义”打分，返回最佳项（要求释义至少有命中）
function pickOptionByGloss(optList, entryPos, entryTokens, entryProper, minGloss) {
    var best = null;
    var second = null;
    var threshold = typeof minGloss === "number" ? minGloss : 0;
    for (var i = 0; i < optList.length; i++) {
        var opt = optList[i];
        var g = glossScore(entryTokens, opt.tokens);
        var total = g * 10 + posScore(entryPos, entryProper, opt);
        var cand = { option: opt, gloss: g, total: total };
        if (!best || cand.total > best.total) {
            second = best;
            best = cand;
        } else if (!second || cand.total > second.total) {
            second = cand;
        }
    }
    // 两个选项得分完全相同说明仅凭释义/词性无法区分，宁可跳过也不猜首项
    if (best && best.gloss > threshold && (!second || best.total > second.total)) return best;
    return null;
}

// ============================================================================
// 四、本地词库（内置 Starter Unit 1 + 可选外部 JSON）
// ============================================================================
var BUILTIN_WORDS = [
    { word: "unit", phonetic: "/ˈjuːnɪt/", pos: ["n"], meanings: ["单元"], aliases: [] },
    { word: "starter unit", phonetic: "/ˈstɑːtə(r) ˈjuːnɪt/", pos: [], meanings: ["过渡单元"], aliases: [] },
    { word: "section", phonetic: "/ˈsekʃn/", pos: ["n"], meanings: ["部分；地区"], aliases: [] },
    { word: "greet", phonetic: "/ɡriːt/", pos: ["v"], meanings: ["招呼；问候"], aliases: [] },
    { word: "each", phonetic: "/iːtʃ/", pos: ["adj", "pron"], meanings: ["每个；各自"], aliases: [] },
    { word: "other", phonetic: "/ˈʌðə(r)/", pos: ["pron", "adj"], meanings: ["另外的人（或物）", "另外的", "其他的"], aliases: [] },
    { word: "each other", phonetic: "/ˌiːtʃ ˈʌðə(r)/", pos: [], meanings: ["互相；彼此"], aliases: [] },
    { word: "oh", phonetic: "/əʊ/", pos: ["interj"], meanings: ["哦；啊"], aliases: [] },
    { word: "everyone", phonetic: "/ˈevriwʌn/", pos: ["pron"], meanings: ["每人；所有人"], aliases: [] },
    { word: "start", phonetic: "/stɑːt/", pos: ["v"], meanings: ["开始；着手"], aliases: [] },
    { word: "conversation", phonetic: "/ˌkɒnvəˈseɪʃn/", pos: ["n"], meanings: ["谈话；交谈"], aliases: [] },
    { word: "spell", phonetic: "/spel/", pos: ["v"], meanings: ["用字母拼；拼写"], aliases: [] },
    { word: "bell", phonetic: "/bel/", pos: ["n"], meanings: ["铃（声）；钟（声）"], aliases: [] },
    { word: "Helen", phonetic: "/ˈhelən/", pos: [], proper: true, meanings: ["海伦"], aliases: [] },
    { word: "Ella", phonetic: "/ˈelə/", pos: [], proper: true, meanings: ["埃拉"], aliases: [] },
    { word: "Emma", phonetic: "/ˈemə/", pos: [], proper: true, meanings: ["埃玛", "艾玛"], aliases: [] },
    { word: "Peter", phonetic: "/ˈpiːtə(r)/", pos: [], proper: true, meanings: ["彼得"], aliases: [] },
    { word: "Brown", phonetic: "/braʊn/", pos: [], proper: true, meanings: ["布朗"], aliases: [] },
    { word: "PRC", phonetic: "/ˌpiː ɑː(r) ˈsiː/", pos: ["abbr"], meanings: ["中华人民共和国"], aliases: [] },
    { word: "PLA", phonetic: "/ˌpiː el ˈeɪ/", pos: ["abbr"], meanings: ["中国人民解放军"], aliases: [] },
    { word: "VR", phonetic: "/ˌviː ˈɑː(r)/", pos: ["abbr"], meanings: ["虚拟现实"], aliases: [] },
    { word: "WHO", phonetic: "/ˌdʌbljuː eɪtʃ ˈəʊ/", pos: ["abbr"], meanings: ["世界卫生组织"], aliases: [] },
    { word: "UN", phonetic: "/ˌjuː ˈen/", pos: ["abbr"], meanings: ["联合国"], aliases: [] },
    { word: "Miller", phonetic: "/ˈmɪlə(r)/", pos: [], proper: true, meanings: ["米勒"], aliases: [] },
    { word: "hello", phonetic: "/həˈləʊ/", pos: ["interj"], meanings: ["你好；喂"], aliases: [] },
    { word: "hi", phonetic: "/haɪ/", pos: ["interj"], meanings: ["嗨；喂"], aliases: [] },
    { word: "how", phonetic: "/haʊ/", pos: ["adv"], meanings: ["怎样；如何"], aliases: [] },
    { word: "do", phonetic: "/duː; də/", pos: ["aux", "v"], meanings: ["用于构成否定句和疑问句", "做", "干"], aliases: [] },
    { word: "you", phonetic: "/juː; jə/", pos: ["pron"], meanings: ["你；您；你们"], aliases: [] },
    { word: "people", phonetic: "/ˈpiːpl/", pos: ["n"], meanings: ["人；人们"], aliases: [] },
    { word: "us", phonetic: "/ʌs; əs/", pos: ["pron"], meanings: ["我们"], aliases: [] },
    { word: "go", phonetic: "/ɡəʊ/", pos: ["v"], meanings: ["去；走"], aliases: [] },
    { word: "bye", phonetic: "/baɪ/", pos: ["interj"], meanings: ["再见"], aliases: [] },
    { word: "it", phonetic: "/ɪt/", pos: ["pron"], meanings: ["它"], aliases: [] },
    { word: "time", phonetic: "/taɪm/", pos: ["n"], meanings: ["时间；次"], aliases: [] },
    { word: "for", phonetic: "/fɔː; fə(r)/", pos: ["prep"], meanings: ["为了；给；对"], aliases: [] },
    { word: "morning", phonetic: "/ˈmɔːnɪŋ/", pos: ["n"], meanings: ["早晨；上午"], aliases: [] },
    { word: "fine", phonetic: "/faɪn/", pos: ["adj"], meanings: ["健康的；美好的"], aliases: [] },
    { word: "thanks", phonetic: "/θæŋks/", pos: ["interj", "n"], meanings: ["谢谢"], aliases: [] },
    { word: "class", phonetic: "/klɑːs/", pos: ["n"], meanings: ["班级；课"], aliases: [] },
    { word: "name", phonetic: "/neɪm/", pos: ["n"], meanings: ["名字；名称"], aliases: [] },
    { word: "nice", phonetic: "/naɪs/", pos: ["adj"], meanings: ["令人愉快的；宜人的"], aliases: [] },
    { word: "meet", phonetic: "/miːt/", pos: ["v"], meanings: ["遇见；相逢"], aliases: [] },
    { word: "thank", phonetic: "/θæŋk/", pos: ["v"], meanings: ["感谢；谢谢"], aliases: [] },
    { word: "goodbye", phonetic: "/ˌɡʊdˈbaɪ/", pos: ["interj", "n"], meanings: ["再见；再会"], aliases: ["good-bye", "good bye"] }
];

var DICT = {};          // 归一化词 → 词条
var DICT_KEYS = [];      // 供模糊匹配使用的键
var LOCAL_CACHE = {};    // 查询缓存
var ONLINE_CACHE = {};   // 在线查询缓存

function normalizeWord(s) {
    var t = normText(s).toLowerCase();
    t = t.replace(/[’‘`]/g, "'");
    t = t.replace(/^[\s"'“”.,!?;:]+/, "").replace(/[\s"'“”.,!?;:]+$/, "");
    return t.replace(/\s+/g, " ");
}

function makeEntry(item) {
    if (!item || typeof item !== "object") return null;
    var word = normText(item.word);
    if (!word) return null;
    var meanings = [];
    if (Array.isArray(item.meanings)) {
        for (var i = 0; i < item.meanings.length; i++) {
            var m = normText(item.meanings[i]);
            if (m) meanings.push(m);
        }
    } else if (item.meanings) {
        var m2 = normText(item.meanings);
        if (m2) meanings.push(m2);
    } else if (item.meaning) {
        var m3 = normText(item.meaning);
        if (m3) meanings.push(m3);
    }
    if (!meanings.length) return null;
    var pos = [];
    var rawPos = [];
    if (Array.isArray(item.pos)) rawPos = item.pos;
    else if (item.pos) rawPos = [item.pos];
    for (var j = 0; j < rawPos.length; j++) {
        var cp = canonicalPos(rawPos[j]);
        if (cp && pos.indexOf(cp) < 0) pos.push(cp);
    }
    var aliases = [];
    if (Array.isArray(item.aliases)) {
        for (var k = 0; k < item.aliases.length; k++) {
            var a = normalizeWord(item.aliases[k]);
            if (a) aliases.push(a);
        }
    }
    var proper = item.proper === true;
    if (!proper && pos.length === 0 && /^[A-Z][a-z'\-]+$/.test(word)) proper = true;
    var tokens = [];
    for (var n = 0; n < meanings.length; n++) {
        var ts = glossTokens(meanings[n]);
        for (var q = 0; q < ts.length; q++) {
            if (tokens.indexOf(ts[q]) < 0) tokens.push(ts[q]);
        }
    }
    var key = normalizeWord(word);
    return {
        word: word,
        key: key,
        phonetic: item.phonetic || "",
        pos: pos,
        proper: proper,
        meanings: meanings,
        tokens: tokens,
        aliases: aliases
    };
}

function addEntries(list, source) {
    if (!list) return 0;
    var count = 0;
    for (var i = 0; i < list.length; i++) {
        var entry = makeEntry(list[i]);
        if (!entry) continue;
        DICT[entry.key] = entry;
        if (DICT_KEYS.indexOf(entry.key) < 0) DICT_KEYS.push(entry.key);
        for (var j = 0; j < entry.aliases.length; j++) {
            DICT[entry.aliases[j]] = entry;
            if (DICT_KEYS.indexOf(entry.aliases[j]) < 0) DICT_KEYS.push(entry.aliases[j]);
        }
        count++;
    }
    if (count) logi("词库载入 " + count + " 条（" + (source || "未知来源") + "）");
    return count;
}

function candidateWordFiles() {
    var out = [];
    var seen = {};
    function push(p) {
        if (!p) return;
        var s = String(p).replace(/\\/g, "/");
        if (!seen[s]) {
            seen[s] = true;
            out.push(s);
        }
    }
    try {
        var src = engines.myEngine().source;
        if (src) {
            var f = new java.io.File(String(src));
            var parent = f.getParent();
            if (parent) push(String(parent) + "/starter_unit_1_words.json");
        }
    } catch (e) {}
    try {
        var cwd = files.cwd();
        if (cwd) push(String(cwd).replace(/\/+$/, "") + "/starter_unit_1_words.json");
    } catch (e2) {}
    push("/sdcard/Download/starter_unit_1_words.json");
    push("/sdcard/脚本/starter_unit_1_words.json");
    return out;
}

function loadExternalWords() {
    var paths = candidateWordFiles();
    var total = 0;
    for (var i = 0; i < paths.length; i++) {
        var path = paths[i];
        try {
            if (!files.exists(path)) continue;
            var raw = files.read(path);
            var data = JSON.parse(raw);
            var arr = null;
            if (Array.isArray(data)) arr = data;
            else if (data && Array.isArray(data.words)) arr = data.words;
            if (!arr) {
                logi("外部词库格式不符（已忽略）：" + path);
                continue;
            }
            var n = addEntries(arr, path);
            total += n;
            logi("已加载外部词库：" + path + "（" + n + " 条）");
        } catch (e) {
            logi("外部词库读取失败（已忽略）：" + path + "，" + e);
        }
    }
    return total;
}

function initDictionary() {
    DICT = {};
    DICT_KEYS = [];
    LOCAL_CACHE = {};
    ONLINE_CACHE = {};
    addEntries(BUILTIN_WORDS, "内置 Starter Unit 1");
    var ext = loadExternalWords();
    logi("词库就绪：内置 " + BUILTIN_WORDS.length + " 条，外部 " + ext + " 条，索引键 " + DICT_KEYS.length + " 个");
}

// ============================================================================
// 四·二、生词自动收录
// 遇到本地词库没有精确记录的单词，在答对确认后把「单词 + 词性 + 正确释义」
// 追加写回本地 starter_unit_1_words.json，并立即更新内存词库；答错或无法
// 确定答案时不写入，避免把错误答案污染词库。
// ============================================================================
function hasExactLocalWord(prompt) {
    var key = normalizeWord(prompt);
    return !!key && Object.prototype.hasOwnProperty.call(DICT, key);
}

// 优先写回当前实际加载到的词库文件；没有现成文件时，选脚本同目录。
function resolveWordBankWritePath() {
    var paths = candidateWordFiles();
    for (var i = 0; i < paths.length; i++) {
        try {
            if (files.exists(paths[i])) return paths[i];
        } catch (e) {}
    }
    try {
        var src = engines.myEngine().source;
        if (src) {
            var f = new java.io.File(String(src));
            var parent = f.getParentFile();
            if (parent && parent.exists()) return String(parent.getAbsolutePath()).replace(/\/+$/, "") + "/starter_unit_1_words.json";
        }
    } catch (e1) {}
    try {
        var cwd = files.cwd();
        if (cwd) return String(cwd).replace(/\/+$/, "") + "/starter_unit_1_words.json";
    } catch (e2) {}
    return "/sdcard/Download/starter_unit_1_words.json";
}

function defaultWordBankData() {
    return {
        name: "人教版七年级上册 Starter Unit 1 示例词库",
        version: 1,
        description: "用于 E听说中学 单词PK 自动答题脚本的本地词库；答对后会自动追加未收录生词。",
        words: []
    };
}

// 词库读取失败/JSON 损坏时返回 null：宁可不写，也不覆盖用户原文件。
function readWordBankData(path) {
    var exists = false;
    try { exists = files.exists(path); } catch (e0) { exists = false; }
    if (!exists) return defaultWordBankData();
    try {
        var raw = files.read(path);
        var data = JSON.parse(raw);
        if (Array.isArray(data)) {
            var wrapped = defaultWordBankData();
            wrapped.words = data;
            return wrapped;
        }
        if (data && typeof data === "object") {
            if (!Array.isArray(data.words)) data.words = [];
            if (!data.name) data.name = "本地单词库";
            if (!data.description) data.description = "E听说单词PK 自动积累词库";
            return data;
        }
    } catch (e) {
        logi("本地词库解析失败，已跳过本次自动收录（避免覆盖原文件）：" + e);
    }
    return null;
}

function writeUtf8File(path, content) {
    var fos = new java.io.FileOutputStream(path, false);
    var osw = new java.io.OutputStreamWriter(fos, "UTF-8");
    var bw = new java.io.BufferedWriter(osw);
    try {
        bw.write(content);
        bw.flush();
    } finally {
        try { bw.close(); } catch (e) {}
    }
}

// 先写临时文件并读回校验，再替换；替换失败时还原备份，任何一步失败都保留原词库。
function saveWordBankData(path, data) {
    var text = JSON.stringify(data, null, 2);
    var tmp = path + ".tmp";
    var bak = path + ".bak";
    var tmpFile = new java.io.File(tmp);
    var dstFile = new java.io.File(path);
    var bakFile = new java.io.File(bak);
    try {
        var dir = dstFile.getParentFile();
        if (dir && !dir.exists()) dir.mkdirs();
        // 上次替换中途被杀：原文件还在备份里，先恢复
        if (!dstFile.exists() && bakFile.exists()) {
            try { bakFile.renameTo(dstFile); } catch (eRecover) {}
        }
        writeUtf8File(tmp, text);
        var check = JSON.parse(files.read(tmp));
        if (!check || !Array.isArray(check.words)) throw new Error("临时词库校验失败");
        // Android 同目录 rename 通常可直接覆盖旧文件（原子替换）
        if (tmpFile.renameTo(dstFile)) {
            try { if (bakFile.exists()) bakFile.delete(); } catch (eBak0) {}
            return true;
        }
        // 少数文件系统不允许 rename 覆盖：先把原文件改名为备份，再替换
        if (dstFile.exists()) {
            if (bakFile.exists()) bakFile.delete();
            if (!dstFile.renameTo(bakFile)) throw new Error("无法备份原词库");
        }
        if (tmpFile.renameTo(dstFile)) {
            try { if (bakFile.exists()) bakFile.delete(); } catch (eBak) {}
            return true;
        }
        // 替换失败：还原备份
        if (bakFile.exists()) {
            try { if (dstFile.exists()) dstFile.delete(); } catch (eDst) {}
            bakFile.renameTo(dstFile);
        }
        logi("词库替换失败，已保留原词库：" + path);
    } catch (e) {
        logi("词库临时文件写入失败：" + e);
        try { if (bakFile.exists() && !dstFile.exists()) bakFile.renameTo(dstFile); } catch (eRestore) {}
    }
    try { if (tmpFile.exists()) tmpFile.delete(); } catch (e2) {}
    return false;
}

function learnPendingWord(pending, why) {
    if (!pending || pending.learnAttempted) return false;
    pending.learnAttempted = true;
    try {
        var prompt = normText(pending.prompt);
        var key = normalizeWord(prompt);
        if (!prompt || !key) return false;
        if (hasExactLocalWord(prompt)) return false;
        var parsed = parseOption(pending.optionText || "");
        var gloss = normText(parsed.gloss);
        if (!gloss) return false;
        var pos = parsed.pos ? parsed.pos.slice() : [];
        var proper = pos.length === 0 && /^[A-Z][a-z'\-]+(?:\s+[A-Z][a-z'\-]+)*$/.test(prompt);
        var item = {
            word: prompt,
            phonetic: pending.phonetic || "",
            pos: pos,
            meanings: [gloss],
            aliases: []
        };
        if (proper) item.proper = true;
        if (!makeEntry(item)) return false;

        var path = resolveWordBankWritePath();
        var data = readWordBankData(path);
        if (!data) return false;
        // 词库 JSON 中已有该词/别名（例如词条来自其它外部文件）：只补进内存，不重复写盘。
        var dupEntry = null;
        for (var i = 0; i < data.words.length; i++) {
            var w = data.words[i];
            if (!w) continue;
            if (normalizeWord(w.word) === key) { dupEntry = w; break; }
            if (Array.isArray(w.aliases)) {
                for (var j = 0; j < w.aliases.length; j++) {
                    if (normalizeWord(w.aliases[j]) === key) { dupEntry = w; break; }
                }
            }
            if (dupEntry) break;
        }
        if (dupEntry) {
            addEntries([dupEntry], "自动学习(已存在)");
            LOCAL_CACHE = {};
            return false;
        }

        data.words.push(item);
        data.version = (Number(data.version) || 1) + 1;
        if (!saveWordBankData(path, data)) return false;
        addEntries([item], "自动学习");
        LOCAL_CACHE = {};
        logi("已自动收录生词「" + prompt + "」→ " + (pos.length ? pos.join("/") + ". " : "") + gloss +
            "（" + (why || "答对") + "，词库：" + path + "，共 " + data.words.length + " 条）");
        return true;
    } catch (e) {
        logi("自动收录生词失败（已忽略）：" + e);
        return false;
    }
}

// ============================================================================
// 五、答案匹配引擎
// ============================================================================
function levenshtein(a, b, maxD) {
    var la = a.length;
    var lb = b.length;
    if (Math.abs(la - lb) > maxD) return maxD + 1;
    var prev = [];
    var cur = [];
    var j;
    for (j = 0; j <= lb; j++) prev[j] = j;
    for (var i = 1; i <= la; i++) {
        cur = [i];
        var rowMin = i;
        for (j = 1; j <= lb; j++) {
            var cost = a.charAt(i - 1) === b.charAt(j - 1) ? 0 : 1;
            var v = Math.min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost);
            cur[j] = v;
            if (v < rowMin) rowMin = v;
        }
        if (rowMin > maxD) return maxD + 1;
        prev = cur;
    }
    return prev[lb];
}

function wordVariants(p) {
    var out = [];
    function add(v) {
        if (v && v !== p && out.indexOf(v) < 0) out.push(v);
    }
    add(p.replace(/^to\s+/, ""));
    add(p.replace(/^(a|an|the)\s+/, ""));
    add(p.replace(/'s$/, ""));
    if (/ies$/.test(p)) add(p.slice(0, -3) + "y");
    if (/ves$/.test(p)) {
        add(p.slice(0, -3) + "f");
        add(p.slice(0, -3) + "fe");
    }
    if (/es$/.test(p)) add(p.slice(0, -2));
    if (/s$/.test(p)) add(p.slice(0, -1));
    if (/ing$/.test(p)) {
        add(p.slice(0, -3));
        add(p.slice(0, -3) + "e");
    }
    if (/ed$/.test(p)) {
        add(p.slice(0, -2));
        add(p.slice(0, -1));
    }
    if (/er$/.test(p)) {
        add(p.slice(0, -2));
        add(p.slice(0, -1));
    }
    if (/est$/.test(p)) {
        add(p.slice(0, -3));
        add(p.slice(0, -2));
    }
    return out;
}

// 本地词库：精确 → 小写/词形变体 → 编辑距离模糊（长度≥9 允许 2，长度≥5 允许 1）
// 模糊匹配要求首字母相同，避免把 form 误配到 for 这类短词/形近词。
function lookupLocal(prompt) {
    var p = normalizeWord(prompt);
    if (!p) return null;
    if (Object.prototype.hasOwnProperty.call(LOCAL_CACHE, p)) return LOCAL_CACHE[p];
    var result = null;
    if (Object.prototype.hasOwnProperty.call(DICT, p)) {
        result = { entry: DICT[p], how: "精确" };
    }
    if (!result) {
        var vars = wordVariants(p);
        for (var i = 0; i < vars.length; i++) {
            if (Object.prototype.hasOwnProperty.call(DICT, vars[i])) {
                result = { entry: DICT[vars[i]], how: "词形变体" };
                break;
            }
        }
    }
    if (!result) {
        var maxD = p.length >= 9 ? 2 : (p.length >= 5 ? 1 : 0);
        if (maxD > 0) {
            var bestKey = null;
            var bestD = maxD + 1;
            for (var k = 0; k < DICT_KEYS.length; k++) {
                var key = DICT_KEYS[k];
                if (key.length < 5) continue;
                if (key.charAt(0) !== p.charAt(0)) continue;
                if (Math.abs(key.length - p.length) > maxD) continue;
                var d = levenshtein(p, key, maxD);
                if (d <= maxD && d < bestD) {
                    bestD = d;
                    bestKey = key;
                    if (d === 1) break; // 1 已是最小可能（精确已排除）
                }
            }
            if (bestKey) result = { entry: DICT[bestKey], how: "模糊匹配" };
        }
    }
    LOCAL_CACHE[p] = result;
    return result;
}

function matchByEntry(entry, options) {
    var picked = pickOptionByGloss(options, entry.pos, entry.tokens, entry.proper, 0);
    if (!picked) return null;
    var posMatched = false;
    if (entry.pos && entry.pos.length && picked.option.pos && picked.option.pos.length) {
        for (var i = 0; i < entry.pos.length; i++) {
            if (picked.option.pos.indexOf(entry.pos[i]) >= 0) {
                posMatched = true;
                break;
            }
        }
    }
    var why = "本地词库";
    if (posMatched) why += "·词性+释义";
    else if (entry.proper) why += "·专名";
    return {
        option: picked.option,
        reason: why,
        score: picked.total,
        gloss: picked.gloss
    };
}

// 英文名首字母 → 常见中文音译首字
var NAME_INITIALS = {
    A: ["阿", "艾", "安", "亚", "埃", "爱", "奥"],
    B: ["布", "巴", "贝", "比", "伯", "博", "班", "邦", "鲍", "本", "宾"],
    C: ["克", "卡", "查", "西", "塞", "凯", "科", "柯", "库", "乔", "夏"],
    D: ["德", "达", "戴", "丹", "多", "杜", "迪", "道", "唐"],
    E: ["埃", "艾", "伊", "爱", "厄"],
    F: ["弗", "法", "菲", "费", "富", "范", "方"],
    G: ["格", "加", "盖", "乔", "吉", "戈", "高", "甘", "古"],
    H: ["海", "哈", "亨", "赫", "汉", "霍", "豪", "胡"],
    I: ["伊", "艾", "因"],
    J: ["杰", "贾", "詹", "吉", "乔", "朱", "胡"],
    K: ["克", "卡", "凯", "科", "柯", "库", "肯"],
    L: ["拉", "莱", "利", "莉", "露", "卢", "罗", "兰", "林", "朗", "里", "理"],
    M: ["米", "马", "迈", "麦", "梅", "莫", "穆", "曼", "蒙", "玛"],
    N: ["纳", "南", "内", "尼", "诺", "纽", "娜"],
    O: ["奥", "欧"],
    P: ["皮", "帕", "佩", "彼", "普", "波", "保"],
    Q: ["昆", "奎", "琼"],
    R: ["罗", "拉", "雷", "瑞", "里", "理", "鲁", "露"],
    S: ["斯", "萨", "桑", "索", "苏", "西", "塞", "沙", "史", "谢", "肖"],
    T: ["特", "塔", "泰", "托", "汤", "唐", "蒂", "提"],
    U: ["尤", "乌", "厄"],
    V: ["维", "瓦", "弗", "薇", "凡"],
    W: ["威", "瓦", "沃", "温", "伍", "韦", "王", "卫"],
    X: ["克", "泽", "西", "赛"],
    Y: ["亚", "雅", "伊", "扬", "约", "尤"],
    Z: ["扎", "泽", "兹", "佐", "祖", "赞"]
};

function isChineseName(t) {
    return /^[\u4e00-\u9fa5·]{2,6}$/.test(normText(t));
}

function vowelGroups(word) {
    var w = word.toLowerCase();
    var groups = 0;
    var prev = false;
    for (var i = 0; i < w.length; i++) {
        var v = /[aeiouy]/.test(w.charAt(i));
        if (v && !prev) groups++;
        prev = v;
    }
    return groups;
}

// 人名/地名音译首字对齐（本地词库未命中时的第三优先级）
function matchByTransliteration(prompt, options) {
    var word = normText(prompt);
    if (!/^[A-Z][a-z'\-]+(?:\s+[A-Z][a-z'\-]+)*$/.test(word)) return null;
    // 句首大写的常用功能词（This/Everyone/Which…）不是人名，不能走音译匹配
    if (FUNCTION_POS[word.toLowerCase()]) return null;
    var initial = word.charAt(0).toUpperCase();
    var table = NAME_INITIALS[initial];
    if (!table) return null;
    var groups = vowelGroups(word);
    var best = null;
    var bestScore = -1;
    var tie = false;
    for (var i = 0; i < options.length; i++) {
        var opt = options[i];
        if (opt.pos && opt.pos.length) continue;
        if (!isChineseName(opt.gloss)) continue;
        var first = opt.gloss.charAt(0);
        if (table.indexOf(first) < 0) continue;
        var sc = 5;
        if (opt.gloss.length === groups) sc += 1;
        if (sc > bestScore) {
            bestScore = sc;
            best = opt;
            tie = false;
        } else if (sc === bestScore) {
            tie = true;
        }
    }
    if (best && !tie && bestScore > 0) {
        return { option: best, reason: "音译首字对齐(" + initial + "→" + best.gloss.charAt(0) + ")", score: bestScore };
    }
    return null;
}

// 在线词典：有道 suggest 接口，仅返回中文释义文本；用 Java 标准 HTTP + 线程 join 保证 800ms 上限
function fetchYoudaoExplain(word) {
    var conn = null;
    try {
        var url = "https://dict.youdao.com/suggest?num=3&doctype=json&q=" + encodeURIComponent(word);
        var u = new java.net.URL(url);
        conn = u.openConnection();
        conn.setConnectTimeout(CONFIG.ONLINE_CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(CONFIG.ONLINE_READ_TIMEOUT_MS);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36");
        conn.setRequestProperty("Accept", "application/json,text/plain,*/*");
        var code = conn.getResponseCode();
        if (code !== 200) return null;
        var reader = new java.io.BufferedReader(new java.io.InputStreamReader(conn.getInputStream(), "UTF-8"));
        var sb = new java.lang.StringBuilder();
        var line;
        while ((line = reader.readLine()) !== null) sb.append(line);
        try { reader.close(); } catch (e0) {}
        var data = JSON.parse(String(sb.toString()));
        var entries = data && data.data && data.data.entries;
        if (!entries || !entries.length) return null;
        var want = normalizeWord(word);
        var fallback = null;
        for (var i = 0; i < entries.length; i++) {
            var e = entries[i];
            if (!e) continue;
            var ex = e.explain ? String(e.explain).replace(/<[^>]+>/g, " ").replace(/\s+/g, " ").trim() : "";
            if (!ex) continue;
            if (normalizeWord(e.entry || "") === want) return ex;
            if (!fallback && /[\u4e00-\u9fa5]/.test(ex)) fallback = ex;
        }
        return fallback;
    } catch (e) {
        return null;
    } finally {
        try { if (conn) conn.disconnect(); } catch (e2) {}
    }
}

// 在线查询缓存：成功结果本次运行内复用；超时/网络错误只缓存 60 秒，避免一次断网永久放弃该词
function onlineCacheSet(key, text, now) {
    var at = typeof now === "number" ? now : Date.now();
    ONLINE_CACHE[key] = { ok: !!text, text: text || null, at: at };
}

function onlineCacheGet(key, now) {
    if (!Object.prototype.hasOwnProperty.call(ONLINE_CACHE, key)) return { hit: false, value: null };
    var c = ONLINE_CACHE[key];
    var t = typeof now === "number" ? now : Date.now();
    if (c && c.ok) return { hit: true, value: c.text || null };
    if (c && !c.ok && (t - c.at) < CONFIG.ONLINE_FAIL_CACHE_MS) return { hit: true, value: null };
    return { hit: false, value: null };
}

function onlineLookup(word, token) {
    if (!CONFIG.ONLINE_LOOKUP) return null;
    var key = normalizeWord(word);
    if (!key) return null;
    var cached = onlineCacheGet(key);
    if (cached.hit) return cached.value;
    var holder = { done: false, text: null };
    try {
        threads.start(function () {
            try {
                holder.text = fetchYoudaoExplain(key);
            } catch (e) {
                holder.text = null;
            } finally {
                holder.done = true;
            }
        });
    } catch (e2) {
        onlineCacheSet(key, null);
        return null;
    }
    var deadline = Date.now() + CONFIG.ONLINE_TIMEOUT_MS;
    while (!holder.done && Date.now() < deadline) {
        if (!isActive(token)) return null; // 停止/暂停时不缓存“中止”结果
        sleep(25);
    }
    if (!holder.done) {
        onlineCacheSet(key, null); // 超时短暂缓存，避免同一个生词反复卡 800ms
        logi("在线词典超时（" + CONFIG.ONLINE_TIMEOUT_MS + "ms）：" + key);
        return null;
    }
    onlineCacheSet(key, holder.text || null);
    return holder.text || null;
}

function matchByOnline(prompt, options, token) {
    if (!CONFIG.ONLINE_LOOKUP) return null;
    var explain = onlineLookup(prompt, token);
    if (!explain) return null;
    var parsed = parseOption(explain);
    var tokens = parsed.tokens && parsed.tokens.length ? parsed.tokens : glossTokens(explain);
    if (!tokens.length) return null;
    var picked = pickOptionByGloss(options, parsed.pos, tokens, false, 0.9);
    if (!picked) return null;
    return {
        option: picked.option,
        reason: "在线词典·释义匹配",
        score: picked.total,
        gloss: picked.gloss
    };
}

// 常用功能词词性（供最后一步“按词性推测”）
var FUNCTION_POS = {};
(function () {
    function add(pos, words) {
        var arr = words.split(" ");
        for (var i = 0; i < arr.length; i++) {
            if (arr[i]) FUNCTION_POS[arr[i]] = pos.split(" ");
        }
    }
    add("pron", "i me my mine myself you your yours yourself he him his himself she her hers herself it its itself we us our ours ourselves they them their theirs themselves this that these those who whom whose which what someone anyone everyone nobody somebody anybody everybody something anything everything nothing each other both all some any none many much few little one");
    add("prep", "in on at to for with from by about under over between behind near of off into onto during before after without through against among around across along until since as");
    add("conj", "and but or so because if when while although though unless whether than");
    add("art", "a an the");
    add("aux", "be am is are was were do does did have has had will would can could may might must should shall");
    add("interj", "hello hi hey oh bye goodbye thanks thank please wow yes no");
    add("adv", "not very too also here there now then always often never sometimes usually already still just only well");
    add("num", "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty thirty forty fifty hundred thousand million first second third");
})();

function inferPos(word) {
    var raw = normText(word);
    var w = raw.toLowerCase().replace(/[^a-z'\-]/g, "");
    if (!w) return { pos: [], reason: "" };
    if (FUNCTION_POS[w]) return { pos: FUNCTION_POS[w].slice(), reason: "常用功能词" };
    if (/^[A-Z]{2,5}$/.test(raw)) return { pos: ["abbr"], reason: "缩写" };
    var out = [];
    function add(p) {
        if (out.indexOf(p) < 0) out.push(p);
    }
    if (/(tion|sion|ment|ness|ity|ance|ence|ship|hood|ism|ist|ure|age|dom|cy)$/.test(w) && w.length > 4) add("n");
    if (/(ful|ous|ive|able|ible|al|ic|ical|ish|less|ary|ory|ent|ant)$/.test(w) && w.length > 4) add("adj");
    if (/ly$/.test(w) && w.length > 4) add("adv");
    if (/(ize|ise|ify|ate|fy)$/.test(w) && w.length > 4) add("v");
    if (/(er|or)$/.test(w) && w.length > 4) add("n");
    if (/ing$/.test(w) && w.length > 4) {
        add("v");
        add("n");
    }
    if (/ed$/.test(w) && w.length > 3) add("v");
    if (/en$/.test(w) && w.length > 4) add("v");
    if (out.length) return { pos: out, reason: "后缀推测" };
    // 词性后缀/功能词都排除后，才把首字母大写词当作专有名词
    if (/^[A-Z][a-z'\-]+$/.test(raw)) return { pos: ["name"], reason: "专有名词" };
    return { pos: [], reason: "" };
}

// 最后兜底：按推测词性作答；只有“唯一候选”或“唯一完全匹配项”时才点，否则返回 null（不盲点）
function guessByPos(prompt, options) {
    var inf = inferPos(prompt);
    if (!inf.pos.length) return null;
    if (inf.pos[0] === "name") {
        var names = [];
        for (var i = 0; i < options.length; i++) {
            if ((!options[i].pos || !options[i].pos.length) && isChineseName(options[i].gloss)) names.push(options[i]);
        }
        if (names.length === 1) return { option: names[0], reason: "按词性推测（专有名词）" };
        return null;
    }
    var candidates = [];
    for (var k = 0; k < options.length; k++) {
        var opt = options[k];
        var hit = false;
        for (var p = 0; p < inf.pos.length; p++) {
            if (opt.pos && opt.pos.indexOf(inf.pos[p]) >= 0) {
                hit = true;
                break;
            }
        }
        if (hit) candidates.push(opt);
    }
    if (!candidates.length) return null;
    if (candidates.length === 1) {
        return {
            option: candidates[0],
            reason: "按词性推测(" + inf.pos.join("/") + "，唯一候选)"
        };
    }
    // 优先“词性集合完全一致”的选项
    var exact = [];
    for (var c = 0; c < candidates.length; c++) {
        var allIn = true;
        for (var q = 0; q < candidates[c].pos.length; q++) {
            if (inf.pos.indexOf(candidates[c].pos[q]) < 0) {
                allIn = false;
                break;
            }
        }
        if (allIn) exact.push(candidates[c]);
    }
    if (exact.length === 1) {
        return {
            option: exact[0],
            reason: "按词性推测(" + inf.pos.join("/") + "，唯一完全匹配)"
        };
    }
    // 多个选项词性一致且无法进一步区分：放弃作答，避免随机猜错
    return null;
}

/**
 * 总入口：按优先级给出答案。
 * 返回 { option, reason, score? } 或 null（无法确定，调用方不得盲点）。
 */
function resolveAnswer(prompt, options, token) {
    if (!prompt || !options || options.length !== 4) return null;
    var local = lookupLocal(prompt);
    if (local) {
        var m = matchByEntry(local.entry, options);
        if (m) {
            m.reason = m.reason + "·" + local.how + "(" + local.entry.word + ")";
            return m;
        }
    }
    var trans = matchByTransliteration(prompt, options);
    if (trans) return trans;
    var online = matchByOnline(prompt, options, token);
    if (online) return online;
    var guess = guessByPos(prompt, options);
    if (guess) return guess;
    return null;
}

// ============================================================================
// 六、无障碍界面读取与识别
// ============================================================================
function toBounds(rect) {
    if (!rect) return null;
    var l = Number(rect.left);
    var t = Number(rect.top);
    var r = Number(rect.right);
    var b = Number(rect.bottom);
    if (isNaN(l) || isNaN(t) || isNaN(r) || isNaN(b)) return null;
    if (r - l <= 0 || b - t <= 0) return null;
    return {
        left: l, top: t, right: r, bottom: b,
        w: r - l, h: b - t,
        cx: Math.round((l + r) / 2), cy: Math.round((t + b) / 2)
    };
}

function unionBounds(a, b) {
    var l = Math.min(a.left, b.left);
    var t = Math.min(a.top, b.top);
    var r = Math.max(a.right, b.right);
    var bo = Math.max(a.bottom, b.bottom);
    return {
        left: l, top: t, right: r, bottom: bo,
        w: r - l, h: bo - t,
        cx: Math.round((l + r) / 2), cy: Math.round((t + bo) / 2)
    };
}

// 悬浮窗自身文字（仅当节点拿不到 packageName 时用于兜底排除，避免把面板当题目）
function isPanelOwnText(t) {
    var c = compact(t);
    if (!c) return true;
    if (c === "e听说自动答题" || c === "⋮⋮" || c === "—" || c === "×" || c === "e" || c === "●") return true;
    if (/^已打\d+局$/.test(c) || /^本局\d+分$/.test(c) || /^题号/.test(c)) return true;
    return false;
}

/**
 * 读取当前屏幕所有带文字的可见节点（只保留目标 App 的节点，排除 AutoX 悬浮窗）。
 * 返回 { nodes: [{u, text, bounds}] }，按从上到下、从左到右排序。
 */
function readScreen() {
    var nodes = [];
    var seen = {};
    var arr = [];
    try {
        arr = textMatches(/[\s\S]+/).find();
    } catch (e) {
        arr = [];
    }
    var sw = screenWidth();
    var sh = screenHeight();
    for (var i = 0; i < arr.length; i++) {
        var u = arr[i];
        var raw;
        try { raw = u.text(); } catch (e1) { continue; }
        if (raw === null || typeof raw === "undefined") continue;
        var t = normText(String(raw));
        if (!t) continue;
        var pkg = "";
        try { pkg = String(u.packageName() || ""); } catch (e2) { pkg = ""; }
        if (pkg && pkg !== CONFIG.PACKAGE) continue;
        if (!pkg && isPanelOwnText(t)) continue;
        var b = null;
        try { b = toBounds(u.bounds()); } catch (e3) { b = null; }
        if (!b) continue;
        if (b.right <= 0 || b.bottom <= 0 || b.left >= sw || b.top >= sh) continue;
        var key = t + "@" + b.left + "," + b.top + "," + b.right + "," + b.bottom;
        if (seen[key]) continue;
        seen[key] = true;
        nodes.push({ u: u, text: t, bounds: b });
    }
    nodes.sort(function (a, b) {
        if (a.bounds.top !== b.bounds.top) return a.bounds.top - b.bounds.top;
        return a.bounds.left - b.bounds.left;
    });
    return { nodes: nodes };
}

function readScreenSafe() {
    try {
        return readScreen();
    } catch (e) {
        return null;
    }
}

function hasTextAny(screen, keywords) {
    if (!screen || !screen.nodes) return false;
    for (var i = 0; i < screen.nodes.length; i++) {
        var c = compact(screen.nodes[i].text);
        for (var j = 0; j < keywords.length; j++) {
            if (c.indexOf(compact(keywords[j])) >= 0) return true;
        }
    }
    return false;
}

function findNodeByCompact(screen, keywords, exact) {
    if (!screen || !screen.nodes) return null;
    for (var k = 0; k < keywords.length; k++) {
        var kw = compact(keywords[k]);
        for (var i = 0; i < screen.nodes.length; i++) {
            var c = compact(screen.nodes[i].text);
            if (exact ? c === kw : c.indexOf(kw) >= 0) return screen.nodes[i];
        }
    }
    return null;
}

function isClickableWithin(u, depth) {
    var cur = u;
    for (var i = 0; i <= depth && cur; i++) {
        try {
            if (cur.clickable && cur.clickable()) return true;
            cur = cur.parent ? cur.parent() : null;
        } catch (e) {
            return false;
        }
    }
    return false;
}

// 与 findNodeByCompact 类似，但优先返回自身或父级可点击的节点
function findBestNodeByCompact(screen, keywords, exact) {
    if (!screen || !screen.nodes) return null;
    var matches = [];
    for (var k = 0; k < keywords.length; k++) {
        var kw = compact(keywords[k]);
        for (var i = 0; i < screen.nodes.length; i++) {
            var n = screen.nodes[i];
            var c = compact(n.text);
            if (exact ? c === kw : c.indexOf(kw) >= 0) matches.push(n);
        }
    }
    for (var m = 0; m < matches.length; m++) {
        if (isClickableWithin(matches[m].u, 2)) return matches[m];
    }
    return matches.length ? matches[0] : null;
}

function isScreenResult(screen) {
    return !!screen && hasTextAny(screen, RESULT_TEXTS);
}

function findProgress(screen) {
    if (!screen || !screen.nodes) return null;
    for (var i = 0; i < screen.nodes.length; i++) {
        var t = compact(screen.nodes[i].text);
        var m = t.match(/^第?(\d{1,2})[\/／](\d{1,2})题?$/);
        if (m) {
            var idx = parseInt(m[1], 10);
            var total = parseInt(m[2], 10);
            if (idx >= 1 && total >= 2 && idx <= total) {
                return { index: idx, total: total, node: screen.nodes[i] };
            }
        }
    }
    return null;
}

function hasTimer(screen) {
    if (!screen || !screen.nodes) return false;
    for (var i = 0; i < screen.nodes.length; i++) {
        if (/^\d{1,2}(s|秒)$/.test(compact(screen.nodes[i].text))) return true;
    }
    return false;
}

function hasPositiveFeedback(screen) {
    return hasTextAny(screen, POSITIVE_FEEDBACK);
}

function hasNegativeFeedback(screen) {
    return hasTextAny(screen, NEGATIVE_FEEDBACK);
}

function looksLikePkPage(screen) {
    return hasTextAny(screen, ["开始PK", "PK范围", "选择教材", "PK记录", "我的PK", "开始匹配", "PK详情"]);
}

// 无词性前缀的纯中文候选（如“米勒”“过渡单元”“互相；彼此”）：
// 允许中文释义常见标点，但排除反馈语、按钮、提示语等界面文字。
function isPureChineseOption(t) {
    var s = normText(t);
    if (s.length < 2 || s.length > 30) return false;
    if (!/^[\u4e00-\u9fa5·；;，,、（）()]+$/.test(s)) return false;
    var c = compact(s);
    for (var i = 0; i < UI_OPTION_BLACKLIST.length; i++) {
        if (c.indexOf(compact(UI_OPTION_BLACKLIST[i])) >= 0) return false;
    }
    return true;
}

// 收集“像选项”的节点：带词性前缀且释义为中文，或无词性前缀的纯中文释义
function collectStrictOptionCandidates(screen) {
    var out = [];
    if (!screen || !screen.nodes) return out;
    for (var i = 0; i < screen.nodes.length; i++) {
        var n = screen.nodes[i];
        if (n.text.length > 80) continue;
        var parsed = parseOption(n.text);
        if (parsed.pos.length > 0 && /[\u4e00-\u9fa5]/.test(parsed.gloss)) {
            out.push({ node: n, parsed: parsed });
            continue;
        }
        if (isPureChineseOption(n.text)) {
            out.push({ node: n, parsed: parsed });
        }
    }
    return out;
}

// 从节点文字中提取英文题目（去掉末尾音标，过滤纯音标/中文）
function extractEnglishWord(text) {
    var t = normText(text);
    if (!t) return "";
    if (/^[\/\[]/.test(t)) return "";
    // 去掉空格后的音标：everyone /ˈevriwʌn/
    var idx = t.search(/\s+[\/\[]/);
    if (idx > 0) {
        t = t.slice(0, idx).trim();
    } else {
        // 兼容无空格拼接：everyone/ˈevriwʌn/
        var m = t.match(/^([A-Za-z][A-Za-z'’\-\.\s]*?)[\/\[](.+)$/);
        if (m && /[\/\]]\s*$/.test(t) && /[ˈˌəʊʃɪæʌθðŋɒɔːɜːɑː]/.test(m[2])) {
            t = m[1].trim();
        }
    }
    if (!t) return "";
    if (/[ˈˌəʊʃɪæʌθðŋɒɔːɜːɑː]/.test(t)) return "";
    if (!/^[A-Za-z][A-Za-z'’\-\.\s]*$/.test(t)) return "";
    return t.replace(/\s+/g, " ").trim();
}

function isPromptBlacklist(word) {
    var c = compact(word);
    if (c === "pk" || c === "ets" || c === "ets100" || c === "e听说") return true;
    // 单个字母：只允许 I / a（避免把选项标号 A/B/C/D 或图标 E 当题目）
    if (/^[A-Za-z]\.?$/.test(word)) {
        return !(word === "I" || word === "a" || word === "A");
    }
    return false;
}

/**
 * 提取英文题目：
 *  - 优先取“带词性选项上方、最靠近选项”的英文节点；
 *  - 若没有词性选项线索，取屏幕约 38% 高度附近最近的英文节点；
 *  - 合并同一行被拆成多个节点的短语（如 starter / unit）。
 */
function extractPrompt(screen, posCands) {
    if (!screen || !screen.nodes) return null;
    var engs = [];
    for (var i = 0; i < screen.nodes.length; i++) {
        var n = screen.nodes[i];
        if (/[\u4e00-\u9fa5]/.test(n.text)) continue;
        // 题目在屏幕中部；过滤顶部 18% 区域的标题/说明英文，避免题目未加载时误用页头文字
        if (n.bounds.cy < screenHeight() * 0.18) continue;
        var word = extractEnglishWord(n.text);
        if (!word || word.length > 40) continue;
        if (isPromptBlacklist(word)) continue;
        engs.push({ node: n, text: word, bounds: n.bounds });
    }
    if (!engs.length) return null;

    var pool = engs;
    var hasPosOptions = posCands && posCands.length >= 2;
    if (hasPosOptions) {
        var topOpt = Infinity;
        for (var p = 0; p < posCands.length; p++) {
            if (posCands[p].node.bounds.top < topOpt) topOpt = posCands[p].node.bounds.top;
        }
        var above = [];
        for (var a = 0; a < engs.length; a++) {
            if (engs[a].bounds.bottom <= topOpt + dp(10)) above.push(engs[a]);
        }
        if (above.length) pool = above;
    }

    var primary = null;
    if (hasPosOptions) {
        // 取最靠近选项上方的英文节点（bottom 最大）
        for (var b = 0; b < pool.length; b++) {
            if (!primary || pool[b].bounds.bottom > primary.bounds.bottom) primary = pool[b];
        }
    } else {
        var targetY = screenHeight() * 0.38;
        var bestDist = Infinity;
        for (var c = 0; c < pool.length; c++) {
            var cy = pool[c].bounds.cy;
            if (cy < screenHeight() * 0.10 || cy > screenHeight() * 0.80) continue;
            var d = Math.abs(cy - targetY);
            if (d < bestDist) {
                bestDist = d;
                primary = pool[c];
            }
        }
        if (!primary) primary = pool[0];
    }
    if (!primary) return null;

    // 合并同一行相邻的英文片段
    var parts = [primary];
    for (var k = 0; k < engs.length; k++) {
        var e = engs[k];
        if (e === primary) continue;
        if (Math.abs(e.bounds.cy - primary.bounds.cy) <= Math.max(dp(12), Math.min(e.bounds.h, primary.bounds.h) * 0.65)) {
            if (Math.abs(e.bounds.left - primary.bounds.left) <= dp(150)) parts.push(e);
        }
    }
    parts.sort(function (x, y) { return x.bounds.left - y.bounds.left; });
    var merged = "";
    var union = primary.bounds;
    var prev = null;
    var mergedCount = 0;
    for (var q = 0; q < parts.length; q++) {
        var part = parts[q];
        if (prev) {
            var gap = part.bounds.left - prev.bounds.right;
            if (gap > dp(100)) continue;
            if (gap < -dp(20)) continue;
        }
        if (merged) merged += " ";
        merged += part.text;
        union = mergedCount === 0 ? part.bounds : unionBounds(union, part.bounds);
        prev = part;
        mergedCount++;
        if (mergedCount >= 4) break;
    }
    if (!merged || merged.length > 40) merged = primary.text;
    return { text: merged, bounds: union, node: primary.node };
}

function medianNumber(arr) {
    if (!arr || !arr.length) return 0;
    var a = arr.slice().sort(function (x, y) { return x - y; });
    var mid = Math.floor(a.length / 2);
    return (a.length % 2) ? a[mid] : (a[mid - 1] + a[mid]) / 2;
}

function optionCandidateStrength(c) {
    var sc = 0;
    if (c.parsed.pos && c.parsed.pos.length > 0) sc += 2; // 带词性前缀：最强选项特征
    if (/[；;，,、]/.test(c.parsed.gloss || "")) sc += 1;   // 带多个义项分隔符：次强
    return sc;
}

function candidateKeyOf(c) {
    var n = c.node;
    return n.text + "@" + n.bounds.left + "," + n.bounds.top + "," + n.bounds.right + "," + n.bounds.bottom;
}

/**
 * 真机实战里，选项区除了 4 个选项文本，还会出现“对方 / 已作答 / 答题中”等
 * 小标签（同样是无词性前缀的纯中文节点）。这里按“结构强弱 + 文字几何”从
 * 多于 4 个的候选里挑出真正的 4 个选项：
 *   1) 带词性前缀 / 带义项分隔符的强候选优先；
 *   2) 不足 4 个时，用文字高度、水平中心、宽度从纯中文候选里补齐（选项正文
 *      通常字号更大、居中/与其它选项对齐；角标标签字号小、靠右）；
 *   3) 若仍无法凑成 4 个，返回实际数量，由调用方等待/放弃，不盲点。
 */
function chooseOptionCandidates(uniq) {
    if (uniq.length <= 4) return uniq;
    var strong = [];
    var weak = [];
    for (var i = 0; i < uniq.length; i++) {
        if (optionCandidateStrength(uniq[i]) > 0) strong.push(uniq[i]);
        else weak.push(uniq[i]);
    }
    var picked = [];
    if (strong.length >= 4) {
        strong.sort(function (a, b) {
            if (a.node.bounds.top !== b.node.bounds.top) return a.node.bounds.top - b.node.bounds.top;
            return a.node.bounds.left - b.node.bounds.left;
        });
        picked = strong.slice(0, 4);
    } else {
        picked = strong.slice();
        var need = 4 - picked.length;
        var refSet = strong.length ? strong : uniq;
        var hs = [];
        var cxs = [];
        for (var r = 0; r < refSet.length; r++) {
            hs.push(refSet[r].node.bounds.h);
            cxs.push(refSet[r].node.bounds.cx);
        }
        var refH = medianNumber(hs) || 1;
        var refCx = medianNumber(cxs) || (screenWidth() / 2);
        var sw = Math.max(1, screenWidth());
        var scored = [];
        for (var w = 0; w < weak.length; w++) {
            var c = weak[w];
            var b = c.node.bounds;
            var score = 0;
            // 文字高度：接近或大于其它选项文字高度 → 更像正文
            score += Math.min(3.5, (b.h / refH) * 2.5);
            // 水平中心：越接近其它选项的水平中心 → 更像正文（角标通常贴右/贴左）
            var dx = Math.abs(b.cx - refCx);
            score += Math.max(0, 2.5 - (dx / (sw * 0.35)) * 2.5);
            // 文字宽度：完整释义通常更宽
            score += Math.min(1.5, (b.w / (sw * 0.5)) * 1.5);
            scored.push({ c: c, score: score });
        }
        scored.sort(function (a, b2) {
            if (b2.score !== a.score) return b2.score - a.score;
            if (a.c.node.bounds.top !== b2.c.node.bounds.top) return a.c.node.bounds.top - b2.c.node.bounds.top;
            return a.c.node.bounds.left - b2.c.node.bounds.left;
        });
        for (var k = 0; k < need && k < scored.length; k++) picked.push(scored[k].c);
    }
    picked.sort(function (a, b) {
        if (a.node.bounds.top !== b.node.bounds.top) return a.node.bounds.top - b.node.bounds.top;
        return a.node.bounds.left - b.node.bounds.left;
    });
    // 记录一次筛选日志，方便真机排查（同一组候选只打印一次）
    var pickedMap = {};
    for (var p = 0; p < picked.length; p++) pickedMap[candidateKeyOf(picked[p])] = true;
    var dropped = [];
    for (var q = 0; q < uniq.length; q++) {
        if (!pickedMap[candidateKeyOf(uniq[q])]) dropped.push(uniq[q].node.text);
    }
    var sig = "";
    for (var z = 0; z < uniq.length; z++) sig += (z ? "|" : "") + uniq[z].node.text;
    if (state.lastOptionTrimSig !== sig) {
        state.lastOptionTrimSig = sig;
        logi("选项候选 " + uniq.length + " 个 → 按结构保留 " + picked.length + " 个；忽略：" + dropped.join(" / "));
    }
    return picked;
}

/**
 * 收集 4 个选项：必须严格识别到 4 个（带词性前缀的中文释义，或纯中文短名称/短语），
 * 并且位于题目下方；多于 4 个时按结构筛选（过滤“对方”等角标），少于 4 个时
 * 返回实际数量，由调用方等待/放弃，绝不盲点。
 */
function collectOptions(screen, strict, promptInfo) {
    // 只认“位于题目下方”的选项，避免把题目上方的单元名（如“过渡单元”）当成选项；
    // 下方不足 4 个时直接返回实际数量，由调用方等待/放弃，绝不拿上方文字凑数。
    var below = [];
    for (var i = 0; i < strict.length; i++) {
        var c = strict[i];
        if (promptInfo) {
            if (c.node.bounds.top >= promptInfo.bounds.bottom - dp(6)) below.push(c);
        } else if (c.node.bounds.cy > screenHeight() * 0.30) {
            below.push(c);
        }
    }

    var uniq = [];
    var seen = {};
    for (var j = 0; j < below.length; j++) {
        var n = below[j].node;
        var key = n.text + "@" + n.bounds.left + "," + n.bounds.top + "," + n.bounds.right + "," + n.bounds.bottom;
        if (seen[key]) continue;
        seen[key] = true;
        uniq.push(below[j]);
    }
    uniq.sort(function (a, b) {
        if (a.node.bounds.top !== b.node.bounds.top) return a.node.bounds.top - b.node.bounds.top;
        return a.node.bounds.left - b.node.bounds.left;
    });
    if (uniq.length > 4) uniq = chooseOptionCandidates(uniq);

    var opts = [];
    for (var k = 0; k < uniq.length; k++) {
        var item = uniq[k];
        var p = item.parsed;
        var cb = findClickableBounds(item.node.u) || item.node.bounds;
        opts.push({
            raw: p.raw,
            text: p.text,
            pos: p.pos,
            gloss: p.gloss,
            tokens: p.tokens,
            bounds: item.node.bounds,
            clickBounds: cb,
            node: item.node
        });
    }
    return opts;
}

/**
 * 识别当前屏幕状态：
 * RESULT（最高）→ MATCHING → ANSWERING（有进度/计时，或 4 选项+题目）→ LOBBY → UNKNOWN
 */
function detectScreenInfo(screen) {
    var info = {
        phase: "UNKNOWN",
        screen: screen,
        options: [],
        prompt: null,
        progress: null,
        hasTimer: false
    };
    if (!screen) return info;
    if (isScreenResult(screen)) {
        info.phase = "RESULT";
        return info;
    }
    if (hasTextAny(screen, MATCH_TEXTS)) {
        info.phase = "MATCHING";
        return info;
    }
    var strict = collectStrictOptionCandidates(screen);
    var posCands = [];
    for (var i = 0; i < strict.length; i++) {
        if (strict[i].parsed.pos.length > 0) posCands.push(strict[i]);
    }
    var prompt = extractPrompt(screen, posCands);
    var opts = collectOptions(screen, strict, prompt);
    var progress = findProgress(screen);
    var timer = hasTimer(screen);
    info.options = opts;
    info.prompt = prompt;
    info.progress = progress;
    info.hasTimer = timer;
    if (progress || (opts.length === 4 && prompt) || (opts.length >= 3 && timer)) {
        info.phase = "ANSWERING";
        return info;
    }
    if (hasTextAny(screen, ["开始PK", "单词PK"])) {
        info.phase = "LOBBY";
        return info;
    }
    return info;
}

// 题目唯一 key：优先“题号 + 题目”，没有题号时退回“题目 + 选项文本”
function makeQuestionKey(progress, prompt, options) {
    var p = normalizeWord(prompt);
    if (progress) return progress.index + "/" + progress.total + "|" + p;
    var rawOpts = [];
    for (var i = 0; i < options.length; i++) rawOpts.push(compact(options[i].raw));
    return "?|" + p + "|" + rawOpts.join("|");
}

// ============================================================================
// 七、点击、悬浮窗避让、返回等底层动作
// ============================================================================
function findClickableBounds(u) {
    if (!u) return null;
    var b = null;
    try { b = toBounds(u.bounds()); } catch (e) { b = null; }
    var cur = u;
    for (var i = 0; i < 3 && cur; i++) {
        try {
            if (cur.clickable && cur.clickable()) {
                var pb = toBounds(cur.bounds());
                if (pb && pb.h <= dp(160) && pb.w <= screenWidth()) return pb;
            }
            cur = cur.parent ? cur.parent() : null;
        } catch (e2) {
            break;
        }
    }
    return b;
}

function currentFloatSize() {
    // 最小化/展开切换的瞬间，getWidth() 可能还是旧尺寸；此时直接用已知的布局尺寸
    if (state.minimized) return { w: dp(CONFIG.BUBBLE_SIZE_DP), h: dp(CONFIG.BUBBLE_SIZE_DP) };
    var w = 0, h = 0;
    try {
        w = floatWin ? floatWin.getWidth() : 0;
        h = floatWin ? floatWin.getHeight() : 0;
    } catch (e) {}
    if (w <= 0) w = dp(CONFIG.PANEL_WIDTH_DP);
    if (h <= 0) h = dp(CONFIG.PANEL_HEIGHT_GUESS_DP);
    return { w: w, h: h };
}

function pointInFloatPanel(x, y) {
    if (!floatWin) return false;
    var wx = 0, wy = 0;
    try {
        wx = floatWin.getX();
        wy = floatWin.getY();
    } catch (e) {}
    var sz = currentFloatSize();
    return x >= wx - dp(2) && x <= wx + sz.w + dp(2) && y >= wy - dp(2) && y <= wy + sz.h + dp(2);
}

// 目标点被悬浮窗遮挡时，把面板移到不遮挡该点的角落
function movePanelAwayFrom(tx, ty) {
    if (!floatWin) return;
    var sz = currentFloatSize();
    var w = sz.w;
    var h = sz.h;
    var margin = dp(8);
    var sw = screenWidth();
    var sh = screenHeight();
    var cands = [
        { x: margin, y: dp(64) },
        { x: sw - w - margin, y: dp(64) },
        { x: margin, y: sh - h - dp(96) },
        { x: sw - w - margin, y: sh - h - dp(96) }
    ];
    // 优先上方两个角（左上 → 右上），尽量不挡住下半屏的 4 个选项；
    // 只有上方都遮挡目标时才考虑下方角落。
    var best = null;
    for (var i = 0; i < cands.length; i++) {
        var c = cands[i];
        c.x = Math.max(0, Math.min(c.x, Math.max(0, sw - w)));
        c.y = Math.max(0, Math.min(c.y, Math.max(0, sh - h)));
        var covers = (tx >= c.x - dp(4) && tx <= c.x + w + dp(4) && ty >= c.y - dp(4) && ty <= c.y + h + dp(4));
        if (!covers) {
            best = c;
            break;
        }
    }
    if (!best) {
        // 四个角都遮挡目标（极小屏幕/目标居中）：选离目标最远的角，随后 tapBounds 还会再检查一次
        var bestDist = -1;
        for (var j = 0; j < cands.length; j++) {
            var cj = cands[j];
            var dist = Math.abs((cj.x + w / 2) - tx) + Math.abs((cj.y + h / 2) - ty);
            if (dist > bestDist) {
                bestDist = dist;
                best = cj;
            }
        }
    }
    try {
        floatWin.setPosition(Math.round(best.x), Math.round(best.y));
    } catch (e2) {
        return;
    }
    logi("悬浮窗避让目标点 (" + Math.round(tx) + "," + Math.round(ty) + ") → (" + Math.round(best.x) + "," + Math.round(best.y) + ")");
    var end = Date.now() + 180;
    while (Date.now() < end) {
        if (!state.running) break;
        sleep(30);
    }
}

// 坐标点击：点击前检查 Stop/Pause 代次，并避开悬浮窗自身区域，防止点在面板上
function tapBounds(b, token) {
    if (!isActive(token) || !b) return false;
    var cx = Math.round(b.cx);
    var cy = Math.round(b.cy);
    if (pointInFloatPanel(cx, cy)) {
        movePanelAwayFrom(cx, cy);
        if (!isActive(token)) return false;
    }
    if (pointInFloatPanel(cx, cy)) {
        logi("目标点仍被悬浮窗遮挡，取消坐标点击：(" + cx + "," + cy + ")");
        return false;
    }
    try {
        return !!click(cx, cy);
    } catch (e) {
        logi("坐标点击失败：" + e);
        return false;
    }
}

// 通用无障碍点击：先节点 click()，再可点击父节点，最后回退到中心坐标
function clickUiObject(item, token) {
    if (!isActive(token) || !item) return false;
    var u = item.u;
    var ok = false;
    if (u) {
        try {
            if (u.clickable && u.clickable()) ok = !!u.click();
        } catch (e) {
            ok = false;
        }
        if (!ok && isActive(token)) {
            try {
                var p = u.parent ? u.parent() : null;
                for (var i = 0; i < 3 && p; i++) {
                    if (p.clickable && p.clickable()) {
                        ok = !!p.click();
                        if (ok) break;
                    }
                    p = p.parent ? p.parent() : null;
                }
            } catch (e2) {}
        }
    }
    if (!ok && isActive(token)) {
        var b = item.clickBounds || item.bounds || (u ? findClickableBounds(u) : null);
        ok = tapBounds(b, token);
    }
    return ok;
}

/**
 * 点击选项（等价于 text(选项).findOne().click()，额外按包名/位置过滤，避免误点悬浮窗或同名文字）：
 *  1) text(选项文本).find() 找到目标 App 内、位置吻合的节点，调用 click()；
 *  2) 节点不可点/click() 失败时，回退到选项行中心坐标。
 * 每次真正点击前都会再次检查 isActive(token)，保证 Stop 后不再产生新点击。
 */
function clickOptionNode(opt, token) {
    if (!isActive(token) || !opt) return false;
    var target = null;
    var candidates = [];
    try {
        candidates = text(opt.raw).find();
    } catch (e) {
        candidates = [];
    }
    for (var i = 0; i < candidates.length; i++) {
        var u = candidates[i];
        try {
            var pkg = String(u.packageName() || "");
            if (pkg && pkg !== CONFIG.PACKAGE) continue;
            var b = toBounds(u.bounds());
            if (!b) continue;
            var cb = opt.clickBounds || opt.bounds;
            if (cb) {
                if (!(b.cx >= cb.left - dp(20) && b.cx <= cb.right + dp(20) && b.cy >= cb.top - dp(20) && b.cy <= cb.bottom + dp(20))) continue;
            }
            target = u;
            break;
        } catch (e1) {}
    }
    if (target && isActive(token)) {
        var ok = false;
        try {
            if (target.clickable && target.clickable()) ok = !!target.click();
        } catch (e2) {
            ok = false;
        }
        if (ok) return true;
        if (!isActive(token)) return false;
        try {
            var p = target.parent ? target.parent() : null;
            for (var k = 0; k < 3 && p; k++) {
                if (p.clickable && p.clickable()) {
                    if (p.click()) return true;
                    break;
                }
                p = p.parent ? p.parent() : null;
            }
        } catch (e3) {}
    }
    if (!isActive(token)) return false;
    return tapBounds(opt.clickBounds || opt.bounds, token);
}

function safeBack(token) {
    if (!isActive(token)) return false;
    if (getCurrentPackageSafe() !== CONFIG.PACKAGE) return false;
    try {
        back();
        return true;
    } catch (e) {
        return false;
    }
}

// 结算页关闭按钮：优先 iv_close，其次 ×/关闭 文本，最后 contentDescription
function findCloseNode(screen) {
    try {
        var arr;
        try {
            arr = idContains("iv_close").find();
        } catch (e00) {
            arr = idMatches(/.*iv_close.*/).find();
        }
        for (var i = 0; i < arr.length; i++) {
            var u = arr[i];
            var pkg = "";
            try { pkg = String(u.packageName() || ""); } catch (e0) {}
            if (pkg && pkg !== CONFIG.PACKAGE) continue;
            var b = toBounds(u.bounds());
            if (!b) continue;
            return { u: u, bounds: b, clickBounds: findClickableBounds(u), label: "iv_close" };
        }
    } catch (e1) {}
    if (screen && screen.nodes) {
        var cands = [];
        for (var j = 0; j < screen.nodes.length; j++) {
            var n = screen.nodes[j];
            var c = compact(n.text);
            if (c === "×" || c === "✕" || c === "✖" || c === "╳" || c === "x" || c === "关闭") cands.push(n);
        }
        cands.sort(function (a, b2) {
            if (a.bounds.top !== b2.bounds.top) return a.bounds.top - b2.bounds.top;
            return b2.bounds.left - a.bounds.left;
        });
        if (cands.length) {
            var nn = cands[0];
            return { u: nn.u, bounds: nn.bounds, clickBounds: findClickableBounds(nn.u), label: nn.text };
        }
    }
    try {
        var arr2 = [];
        try { arr2 = descContains("关闭").find(); } catch (e30) {}
        if (!arr2 || !arr2.length) {
            try { arr2 = descContains("close").find(); } catch (e31) {}
        }
        for (var k = 0; k < arr2.length; k++) {
            var u2 = arr2[k];
            var pkg2 = "";
            try { pkg2 = String(u2.packageName() || ""); } catch (e2) {}
            if (pkg2 && pkg2 !== CONFIG.PACKAGE) continue;
            var b2 = toBounds(u2.bounds());
            if (!b2) continue;
            return { u: u2, bounds: b2, clickBounds: findClickableBounds(u2), label: "desc-close" };
        }
    } catch (e3) {}
    return null;
}

function waitResultGone(token, ms) {
    var end = Date.now() + ms;
    while (Date.now() < end) {
        if (!isActive(token)) return false;
        var s = readScreenSafe();
        if (!isScreenResult(s)) return true;
        sleep(100);
    }
    return false;
}

// ============================================================================
// 八、自动对局状态机
// ============================================================================
function setPhase(token, phase, detail) {
    if (!isTokenAlive(token)) return false;
    if (state.phase !== phase) {
        state.phase = phase;
        state.phaseSince = Date.now();
        state.lastProgressAt = Date.now();
    }
    if (typeof detail === "string") state.detail = detail;
    renderPanel();
    return true;
}

function markProgress(token) {
    if (isTokenAlive(token)) state.lastProgressAt = Date.now();
}

function autoPause(reason) {
    if (!state.running) return;
    state.paused = true;
    state.lastProgressAt = Date.now();
    state.detail = reason + "，点击「继续」恢复";
    logi("自动暂停：" + reason);
    renderPanelForce();
    toastUi(reason + "，已暂停");
}

function checkStallWatchdog(token) {
    if (!isActive(token)) return;
    if (state.phase === "IDLE") {
        state.lastProgressAt = Date.now();
        return;
    }
    if (Date.now() - state.lastProgressAt >= CONFIG.STALL_TIMEOUT_MS) {
        autoPause("60 秒无进展，已自动暂停");
    }
}

function settlePending(token, why) {
    var p = state.pending;
    if (!p) return;
    state.pending = null;
    if (p.scoreAwarded || p.wrong) return;
    if (!p.clicked) return; // 点击未成功派发，不计分
    // 没捕捉到反馈时：只有题目在点击后很快推进（3.5 秒内）才按答对补记 10 分；
    // 若拖到超时/长时间无反馈，多半是点击没生效，不虚增分数。
    // 注意：这里只补记分数，不写入词库——没有明确答对反馈就自动收录可能把错答案学进去。
    if (Date.now() - p.clickedAt <= 3500) {
        addRoundScore(token, 10, why || "题目已推进");
    } else {
        logi("题目推进但未捕捉到答对/答错反馈，且距点击较久，本局不计分");
    }
}

function addRoundScore(token, delta, why) {
    if (!isTokenAlive(token)) return;
    state.roundScore += delta;
    logi("[计分] +" + delta + " → 本局 " + state.roundScore + " 分（" + why + "）");
    renderPanel();
}

// LOBBY：看到「开始PK」就点；否则看到「单词PK」入口就点进去；没有入口时等待/提示
function handleLobby(info, token) {
    if (!isActive(token)) return;
    var now = Date.now();
    var screen = info.screen;
    if (state.phase !== "LOBBY") {
        setPhase(token, "LOBBY", info.phase === "UNKNOWN" ? "未识别到可操作界面，等待…" : "已到单词PK页，准备开始");
        state.lobbyNextClickAt = 0;
    }
    if (info.phase === "UNKNOWN") {
        if (state.detail !== "未识别到可操作界面，等待…") {
            state.detail = "未识别到可操作界面，等待…";
            renderPanel();
        }
        return;
    }
    // 1) 开始PK
    var startNode = findBestNodeByCompact(screen, ["开始pk"], true);
    if (!startNode) {
        var cand = findBestNodeByCompact(screen, ["开始pk"], false);
        if (cand && compact(cand.text).indexOf("详情") < 0) startNode = cand;
    }
    if (startNode) {
        if (now < state.lobbyNextClickAt) return;
        state.lobbyNextClickAt = now + 1800;
        var item = { u: startNode.u, bounds: startNode.bounds, clickBounds: findClickableBounds(startNode.u) };
        var ok = clickUiObject(item, token);
        if (ok) {
            markProgress(token);
            // 新的一局：清空本局计分/已答集合/结算标记；matchFailures 保留用于“连续失败”统计
            state.roundScore = 0;
            state.qno = "--/10";
            state.answeredKeys = {};
            state.pending = null;
            state.skippedKey = null;
            state.inRound = false;
            state.roundCounted = false;
            state.lastQuestionKey = null;
            resetRoundTimer();
            state.detail = "已点击「开始PK」，等待匹配…";
            renderPanel();
            logi("点击「开始PK」");
        } else {
            state.detail = "点击「开始PK」未生效，将重试…";
            renderPanel();
        }
        return;
    }
    // 2) 单词PK 入口（避免把 PK 页标题当入口反复点）
    var entry = findBestNodeByCompact(screen, ["单词pk"], false);
    if (entry && !looksLikePkPage(screen)) {
        if (now < state.lobbyNextClickAt) return;
        state.lobbyNextClickAt = now + 2000;
        var eitem = { u: entry.u, bounds: entry.bounds, clickBounds: findClickableBounds(entry.u) };
        if (clickUiObject(eitem, token)) {
            markProgress(token);
            state.detail = "正在进入「单词PK」…";
            renderPanel();
            logi("点击「单词PK」入口");
        } else {
            state.detail = "点击「单词PK」入口未生效，将重试…";
            renderPanel();
        }
        return;
    }
    // 3) 已在 PK 页但暂时没看到开始PK
    if (looksLikePkPage(screen)) {
        // 误入 PK 详情页：返回一次
        if (hasTextAny(screen, ["PK详情"]) && !hasTextAny(screen, ["开始PK"]) && now >= state.lobbyNextClickAt) {
            state.lobbyNextClickAt = now + 2000;
            if (safeBack(token)) {
                state.detail = "正在从 PK 详情页返回…";
                renderPanel();
                return;
            }
        }
        if (state.detail.indexOf("「开始PK」") < 0) {
            state.detail = "请选择教材/单元，确保页面出现「开始PK」";
            renderPanel();
        }
    } else if (state.detail.indexOf("未找到") < 0) {
        state.detail = "未找到「开始PK」/「单词PK」，请手动进入单词PK";
        renderPanel();
    }
}

// MATCHING：只等待，不点击；60 秒无进展返回重试，连续 3 次失败自动暂停
function handleMatching(info, token) {
    if (!isActive(token)) return;
    if (state.phase !== "MATCHING") {
        setPhase(token, "MATCHING", "匹配对手中，请稍候…");
        state.matchStartAt = Date.now();
        logi("进入匹配等待");
    }
    if (Date.now() - state.matchStartAt >= CONFIG.MATCH_TIMEOUT_MS) {
        onMatchTimeout(token);
    }
}

function onMatchTimeout(token) {
    if (!isActive(token)) return;
    state.matchFailures++;
    logi("匹配超时 60 秒（连续第 " + state.matchFailures + " 次）");
    state.detail = "匹配超时，正在返回重试（" + state.matchFailures + "/" + CONFIG.MAX_MATCH_FAILURES + "）";
    renderPanel();
    safeBack(token);
    if (!interruptibleWait(350, token)) return;
    var s2 = readScreenSafe();
    if (s2 && hasTextAny(s2, MATCH_TEXTS)) {
        safeBack(token);
        if (!interruptibleWait(300, token)) return;
    }
    if (state.matchFailures >= CONFIG.MAX_MATCH_FAILURES) {
        state.matchFailures = 0;
        state.phase = "LOBBY";
        state.detail = "连续 3 次匹配失败";
        state.lastProgressAt = Date.now();
        autoPause("连续 3 次匹配失败，已自动暂停");
    } else {
        setPhase(token, "LOBBY", "匹配超时，返回重试（" + state.matchFailures + "/" + CONFIG.MAX_MATCH_FAILURES + "）");
    }
}

// ANSWERING：读题、匹配、核对后点击、等反馈/下一题
function handleAnswering(info, token) {
    if (!isActive(token)) return;
    if (!state.inRound) {
        state.inRound = true;
        state.roundScore = 0;
        state.answeredKeys = {};
        state.pending = null;
        state.skippedKey = null;
        state.lastQuestionKey = null;
        state.matchFailures = 0;
        logi("进入答题，开始新一局");
    }
    var now = Date.now();
    if (state.phase !== "ANSWERING") {
        setPhase(token, "ANSWERING", "答题中");
    }
    var qno = info.progress ? (info.progress.index + "/" + info.progress.total) : null;
    if (qno && state.qno !== qno) {
        state.qno = qno;
        renderPanel();
    }
    var opts = info.options || [];
    var promptInfo = info.prompt;
    if (!promptInfo || opts.length !== 4) {
        var waitSig = (promptInfo ? promptInfo.text : "<无题目>") + "|" + opts.length + "|";
        for (var wd = 0; wd < opts.length; wd++) waitSig += (wd ? "|" : "") + opts[wd].raw;
        if (state.lastWaitDiagSig !== waitSig) {
            state.lastWaitDiagSig = waitSig;
            var waitTexts = [];
            for (var wt = 0; wt < opts.length; wt++) waitTexts.push(opts[wt].raw);
            logi("等待题目：题目=" + (promptInfo ? promptInfo.text : "未识别") + "，选项候选 " + opts.length + " 个：" + waitTexts.join(" / "));
        }
        if (state.detail.indexOf("等待题目") < 0) {
            state.detail = "等待题目加载（需英文题目 + 4 个选项）…";
            renderPanel();
        }
        return;
    }
    var prompt = promptInfo.text;
    var key = makeQuestionKey(info.progress, prompt, opts);

    // 新题出现：结算上一题并更新进度
    if (state.lastQuestionKey !== key) {
        if (state.pending && state.pending.key !== key) settlePending(token, "进入下一题");
        state.lastQuestionKey = key;
        state.skippedKey = null;
        state.lastProgressAt = now;
        startQuestionTimer(key);
        if (!state.pending || state.pending.key !== key) {
            state.detail = "第" + (qno || "?") + "题：" + prompt;
            renderPanel();
        }
        var rawList = [];
        for (var r = 0; r < opts.length; r++) rawList.push(opts[r].raw);
        logi("识别题目 " + (qno || "?") + " → " + prompt + " | 选项：" + rawList.join(" / "));
    }

    var posFb = hasPositiveFeedback(info.screen);
    var negFb = hasNegativeFeedback(info.screen);

    // 当前题已点击，等待反馈或下一题
    if (state.pending && state.pending.key === key) {
        if (negFb) {
            if (!state.pending.wrong) {
                state.pending.wrong = true;
                logi("检测到答错反馈，等待下一题");
                state.detail = "答错了，等待下一题…";
                renderPanel();
            }
            return;
        }
        if (posFb) {
            if (!state.pending.scoreAwarded) {
                state.pending.scoreAwarded = true;
                addRoundScore(token, 10, "答对了");
                state.detail = "答对了 +10 分，等待下一题…";
                renderPanel();
            }
            learnPendingWord(state.pending, "答对反馈");
            return;
        }
        // 点击后 800ms 仍无反馈：重试一次坐标点击（只重试同一选项）
        var sinceClick = now - state.pending.clickedAt;
        if (!state.pending.retried && sinceClick >= CONFIG.CLICK_RETRY_MS && sinceClick <= 3500) {
            if (!isActive(token)) return;
            state.pending.retried = true;
            state.pending.clickedAt = now;
            logi("点击后 " + CONFIG.CLICK_RETRY_MS + "ms 无反馈，重试一次坐标点击");
            var retryOk = tapBounds(state.pending.optionBounds, token);
            if (state.pending) state.pending.clicked = !!retryOk;
            if (!retryOk) logi("重试坐标点击仍未成功");
        }
        return;
    }
    if (state.pending && state.pending.key !== key) {
        settlePending(token, "题目已切换");
    }
    // 已答集合去重
    if (state.answeredKeys[key]) {
        if (state.detail !== "本题已作答，等待下一题…") {
            state.detail = "本题已作答，等待下一题…";
            renderPanel();
        }
        return;
    }
    if (state.skippedKey === key) return;
    if (!isActive(token)) return;

    var startedAt = Date.now();
    var ans = resolveAnswer(prompt, opts, token);
    if (!isActive(token)) return;
    if (!ans) {
        state.skippedKey = key;
        state.detail = "无法确定「" + prompt + "」，不盲点，等待下一题";
        renderPanel();
        logi("无法确定答案，跳过（不盲点）：" + prompt);
        return;
    }

    // 点击前再核对一次：界面仍是同一题、同一选项、仍为 4 个选项
    var verifyScreen = readScreenSafe();
    if (!verifyScreen || !isActive(token)) return;
    var verifyInfo = detectScreenInfo(verifyScreen);
    if (verifyInfo.phase !== "ANSWERING" || !verifyInfo.prompt || verifyInfo.options.length !== 4) {
        logi("点击前界面已变化，放弃本次点击");
        return;
    }
    var vkey = makeQuestionKey(verifyInfo.progress, verifyInfo.prompt.text, verifyInfo.options);
    if (vkey !== key) {
        logi("点击前题目已切换，放弃本次点击");
        return;
    }
    var targetOpt = null;
    for (var v = 0; v < verifyInfo.options.length; v++) {
        if (verifyInfo.options[v].raw === ans.option.raw) {
            targetOpt = verifyInfo.options[v];
            break;
        }
    }
    if (!targetOpt) {
        logi("点击前目标选项已消失，放弃本次点击");
        return;
    }

    var elapsed = Date.now() - startedAt;
    state.pending = {
        key: key,
        prompt: prompt,
        optionText: targetOpt.raw,
        optionBounds: targetOpt.clickBounds || targetOpt.bounds,
        clickedAt: Date.now(),
        retried: false,
        clicked: false,
        scoreAwarded: false,
        wrong: false,
        learnAttempted: false
    };
    state.answeredKeys[key] = true;
    state.lastProgressAt = Date.now();
    state.detail = "第" + (qno || "?") + "题 → " + targetOpt.raw;
    renderPanel();
    logi("作答 " + (qno || "?") + "：" + prompt + " → " + targetOpt.raw + "（" + ans.reason + "，" + elapsed + "ms）");
    freezeAnswerTimer();
    var clicked = clickOptionNode(targetOpt, token);
    if (state.pending) state.pending.clicked = !!clicked;
    if (!clicked) logi("选项点击未生效，800ms 后将自动重试一次");
}

function detectOutcome(screen) {
    if (hasTextAny(screen, ["PK获胜", "恭喜你", "你赢了", "胜利"])) return "获胜";
    if (hasTextAny(screen, ["PK失败", "你输了", "失败"])) return "失败";
    if (hasTextAny(screen, ["平局", "打平"])) return "平局";
    return "完成";
}

// RESULT：先统计/打印本局得分，再尝试关闭（iv_close / × → 返回 → 再返回）
function handleResultScreen(info, token) {
    if (!isActive(token)) return;
    if (state.phase !== "RESULT") {
        setPhase(token, "RESULT", "结算中…");
        state.resultNextTryAt = 0;
        logi("进入结算页");
    }
    if (!state.roundCounted) {
        settlePending(token, "进入结算");
        if (!isTokenAlive(token)) return;
        state.roundCounted = true;
        state.inRound = false;
        state.lastQuestionKey = null;
        freezeAnswerTimer();
        freezeRoundTimer();
        var roundTimeText = formatDuration(getRoundElapsedMs(), false);
        state.roundsPlayed++;
        var outcome = detectOutcome(info.screen);
        logi("[对局结束] 第 " + state.roundsPlayed + " 局 | 本局得分 " + state.roundScore + " | 本局用时 " + roundTimeText + " | 结果：" + outcome);
        state.detail = "第 " + state.roundsPlayed + " 局结束：" + state.roundScore + " 分 · 用时 " + roundTimeText + " · " + outcome;
        renderPanel();
        if (state.roundsPlayed % CONFIG.REST_EVERY_ROUNDS === 0) {
            logi("[阶段汇总] 已完成 " + state.roundsPlayed + " 局；最近一局 " + state.roundScore + " 分；短暂休息 " + CONFIG.REST_MS + "ms");
            toastUi("已完成 " + state.roundsPlayed + " 局，休息 1.5 秒");
            interruptibleWait(CONFIG.REST_MS, token);
            if (!isActive(token)) return;
        }
    }
    var now = Date.now();
    if (now < state.resultNextTryAt) return;
    if (!isActive(token)) return;
    state.resultNextTryAt = now + 1500;
    state.detail = "正在关闭结算页…";
    renderPanel();

    var s = readScreenSafe();
    if (!isScreenResult(s)) {
        setPhase(token, "LOBBY", "已关闭结算页，准备下一局");
        return;
    }
    var closeNode = findCloseNode(s);
    if (closeNode) {
        clickUiObject(closeNode, token);
        if (waitResultGone(token, 600)) {
            setPhase(token, "LOBBY", "已关闭结算页，准备下一局");
            return;
        }
    }
    if (!isActive(token)) return;
    // 关不掉：返回
    logi("关闭按钮未生效，执行返回");
    safeBack(token);
    if (waitResultGone(token, 600)) {
        setPhase(token, "LOBBY", "已返回，准备下一局");
        return;
    }
    if (!isActive(token)) return;
    safeBack(token);
    if (waitResultGone(token, 700)) {
        setPhase(token, "LOBBY", "已返回，准备下一局");
        return;
    }
    if (!isActive(token)) return;
    state.resultNextTryAt = Date.now() + 1500;
    state.detail = "结算页暂未关闭，稍后重试…";
    renderPanel();
    logi("结算页关闭失败，1.5 秒后重试");
}

function runLoop(token) {
    logi("自动对局线程已启动");
    try {
        while (isTokenAlive(token)) {
            if (state.paused) {
                sleep(100);
                continue;
            }
            var pkg = getCurrentPackageSafe();
            if (pkg !== CONFIG.PACKAGE) {
                if (state.phase !== "IDLE") {
                    setPhase(token, "IDLE", "请切到 E听说中学 → 单词PK");
                } else {
                    state.lastProgressAt = Date.now();
                }
                sleep(CONFIG.POLL_MS);
                continue;
            }
            var screen = readScreenSafe();
            if (!isTokenAlive(token)) break;
            if (state.paused) continue;
            if (!screen) {
                checkStallWatchdog(token);
                sleep(CONFIG.POLL_MS);
                continue;
            }
            var info = detectScreenInfo(screen);
            if (info.phase === "RESULT") {
                handleResultScreen(info, token);
            } else if (info.phase === "MATCHING") {
                handleMatching(info, token);
            } else if (info.phase === "ANSWERING") {
                handleAnswering(info, token);
            } else {
                // LOBBY 与 UNKNOWN 都走这里；UNKNOWN 只提示，不点击
                handleLobby(info, token);
            }
            if (!isTokenAlive(token)) break;
            checkStallWatchdog(token);
            if (state.paused) continue;
            sleep(CONFIG.POLL_MS);
        }
    } catch (e) {
        failRun(token, e);
    } finally {
        logi("自动对局线程退出");
    }
}

// ============================================================================
// 九、运行控制：开始 / 停止 / 暂停 / 异常退出
// ============================================================================
function isAccessibilityReady() {
    try {
        return auto.service !== null && typeof auto.service !== "undefined";
    } catch (e) {
        return false;
    }
}

function startRun() {
    if (state.running) return;
    if (!isAccessibilityReady()) {
        toastUi("请先开启 AutoX.js 的无障碍服务");
        logi("启动失败：无障碍服务未开启");
        try {
            app.startActivity({ action: "android.settings.ACCESSIBILITY_SETTINGS" });
        } catch (e) {}
        return;
    }
    state.runToken++;
    var token = state.runToken;
    state.running = true;
    state.paused = false;
    // 点开始后先显示“答题中”，线程首个轮询会按实际界面修正为 等待匹配/答题中/待机 等
    state.phase = "ANSWERING";
    state.detail = "正在识别界面…";
    state.roundScore = 0;
    state.qno = "--/10";
    state.matchFailures = 0;
    state.answeredKeys = {};
    state.pending = null;
    state.skippedKey = null;
    state.inRound = false;
    state.roundCounted = false;
    state.lastQuestionKey = null;
    state.phaseSince = Date.now();
    state.lastProgressAt = Date.now();
    state.matchStartAt = 0;
    state.lobbyNextClickAt = 0;
    state.resultNextTryAt = 0;
    resetRoundTimer();
    renderPanelForce();
    logi("点击开始，启动自动对局线程（token=" + token + "）");
    try {
        threads.start(function () {
            runLoop(token);
        });
    } catch (e) {
        failRun(token, e);
    }
}

function stopRun(reason, quiet) {
    var wasRunning = state.running;
    // 立即让所有点击助手失效：runToken 改变 + running=false
    state.runToken++;
    state.running = false;
    state.paused = false;
    state.phase = "IDLE";
    state.detail = reason || "已停止";
    state.roundScore = 0;
    state.qno = "--/10";
    state.pending = null;
    state.skippedKey = null;
    state.inRound = false;
    state.roundCounted = false;
    state.lastQuestionKey = null;
    state.lastProgressAt = Date.now();
    resetRoundTimer();
    renderPanelForce();
    if (wasRunning) {
        logi("停止运行：" + (reason || "用户停止"));
        if (!quiet) toastUi("已停止，不再点击屏幕");
    }
}

function togglePause() {
    if (!state.running) return;
    state.paused = !state.paused;
    state.lastProgressAt = Date.now();
    if (state.paused) {
        state.detail = "已暂停，点击「继续」恢复";
        logi("手动暂停");
    } else {
        state.matchStartAt = Date.now();
        state.detail = "继续运行";
        logi("继续运行");
    }
    renderPanelForce();
}

function failRun(token, err) {
    if (state.runToken !== token) return;
    var msg = "";
    try {
        msg = String(err && err.message ? err.message : err);
        logi("运行异常：" + msg + (err && err.stack ? "\n" + err.stack : ""));
    } catch (e) {}
    state.runToken++;
    state.running = false;
    state.paused = false;
    state.phase = "IDLE";
    state.pending = null;
    state.inRound = false;
    state.detail = "运行异常，已停止：" + msg;
    renderPanelForce();
    toastUi("运行异常，已停止");
}

// ============================================================================
// 九·二、答题计时（悬浮卡片数据）
// ============================================================================
function pad2(n) {
    return n < 10 ? "0" + n : String(n);
}

// tenths=true 输出 mm:ss.d（当前题），false 输出 mm:ss（本局总用时）
function formatDuration(ms, tenths) {
    var v = Math.max(0, Math.floor(ms || 0));
    if (tenths) {
        var totalTenths = Math.floor(v / 100);
        var mins = Math.floor(totalTenths / 600);
        var secs = Math.floor((totalTenths % 600) / 10);
        var tenth = totalTenths % 10;
        return pad2(mins) + ":" + pad2(secs) + "." + tenth;
    }
    var totalSec = Math.floor(v / 1000);
    return pad2(Math.floor(totalSec / 60)) + ":" + pad2(totalSec % 60);
}

function getAnswerElapsedMs() {
    if (state.answerStartAt > 0) return Math.max(0, Date.now() - state.answerStartAt);
    return Math.max(0, state.answerFrozenMs);
}

function getRoundElapsedMs() {
    if (state.roundStartAt > 0) return state.roundFrozenMs + Math.max(0, Date.now() - state.roundStartAt);
    return Math.max(0, state.roundFrozenMs);
}

function resetAnswerTimer() {
    state.answerStartAt = 0;
    state.answerFrozenMs = 0;
    state.answerKey = null;
}

function resetRoundTimer() {
    resetAnswerTimer();
    state.roundStartAt = 0;
    state.roundFrozenMs = 0;
    state.roundActive = false;
    state.lastAnswerTimeText = "";
    state.lastRoundTimeText = "";
    updateTimeCard();
}

// 新题出现：本题从 0 开始计时；本局第一题时同时启动本局总计时
function startQuestionTimer(key) {
    if (!state.roundActive) {
        state.roundActive = true;
        state.roundStartAt = Date.now();
        state.roundFrozenMs = 0;
    }
    state.answerKey = key;
    state.answerFrozenMs = 0;
    state.answerStartAt = Date.now();
    updateTimeCard();
}

// 点击选项时冻结本题用时（展示“本题用了多久”）
function freezeAnswerTimer() {
    if (state.answerStartAt > 0) {
        state.answerFrozenMs = Math.max(0, Date.now() - state.answerStartAt);
        state.answerStartAt = 0;
    }
    updateTimeCard();
}

// 进入结算时冻结本局总用时
function freezeRoundTimer() {
    if (state.roundStartAt > 0) {
        state.roundFrozenMs += Math.max(0, Date.now() - state.roundStartAt);
        state.roundStartAt = 0;
    }
    state.roundActive = false;
    updateTimeCard();
}

// 只更新悬浮卡片里的两个时间文本，避免整块面板频繁重绘
function updateTimeCard() {
    if (!floatWin) return;
    var ansText = formatDuration(getAnswerElapsedMs(), true);
    var roundText = formatDuration(getRoundElapsedMs(), false);
    if (ansText === state.lastAnswerTimeText && roundText === state.lastRoundTimeText) return;
    state.lastAnswerTimeText = ansText;
    state.lastRoundTimeText = roundText;
    try {
        ui.run(function () {
            if (!floatWin) return;
            floatWin.tvAnswerTime.setText(ansText);
            floatWin.tvRoundTime.setText(roundText);
        });
    } catch (e) {}
}

// ============================================================================
// 十、悬浮窗控制面板
// ============================================================================
function buildPanelXml() {
    // 注意：窗口本身只包住面板内容（wrap_content），不占全屏、不做遮罩，
    // 面板以外的屏幕区域触摸会正常落到下层 App。
    return '' +
        '<frame>' +
            '<vertical id="panelRoot" w="300" padding="12 10 12 10" bg="#E61B2433">' +
                '<horizontal id="dragHandle" h="34" gravity="center_vertical">' +
                    '<text id="tvGrip" text="⋮⋮" textColor="#94A3B8" textSize="13sp" margin="0 0 4 0" />' +
                    '<text id="tvTitle" text="E听说自动答题" textColor="#F8FAFC" textSize="15sp" textStyle="bold" layout_weight="1" />' +
                    '<text id="btnMin" text="—" textColor="#E2E8F0" textSize="16sp" gravity="center" w="28" h="28" bg="#334155" margin="0 0 6 0" />' +
                    '<text id="btnClose" text="×" textColor="#FCA5A5" textSize="18sp" gravity="center" w="28" h="28" bg="#3F2A33" />' +
                '</horizontal>' +
                '<horizontal margin="0 4 0 0" gravity="center_vertical">' +
                    '<text id="tvDot" text="●" textColor="#94A3B8" textSize="11sp" margin="0 0 4 0" />' +
                    '<text id="tvStatus" text="待机" textColor="#F8FAFC" textSize="14sp" textStyle="bold" layout_weight="1" />' +
                    '<text id="tvRounds" text="已打 0 局" textColor="#CBD5E1" textSize="12sp" />' +
                '</horizontal>' +
                '<horizontal margin="0 2 0 0" gravity="center_vertical">' +
                    '<text id="tvScore" text="本局 0 分" textColor="#FDE68A" textSize="12sp" layout_weight="1" />' +
                    '<text id="tvQno" text="题号 --/10" textColor="#CBD5E1" textSize="12sp" />' +
                '</horizontal>' +
                '<horizontal id="timeCard" margin="0 5 0 5" padding="9 6 9 6" bg="#2B3A4F" gravity="center_vertical">' +
                    '<vertical layout_weight="1">' +
                        '<text id="tvTimeLabel" text="答题时间" textColor="#7DD3FC" textSize="10sp" />' +
                        '<text id="tvAnswerTime" text="00:00.0" textColor="#F8FAFC" textSize="21sp" textStyle="bold" />' +
                    '</vertical>' +
                    '<vertical gravity="right">' +
                        '<text id="tvRoundTimeLabel" text="本局总用时" textColor="#94A3B8" textSize="10sp" />' +
                        '<text id="tvRoundTime" text="00:00" textColor="#CBD5E1" textSize="14sp" textStyle="bold" />' +
                    '</vertical>' +
                '</horizontal>' +
                '<text id="tvDetail" text="按住标题可拖动 · 点「开始」运行" textColor="#94A3B8" textSize="11sp" maxLines="1" ellipsize="end" margin="0 4 0 6" />' +
                '<horizontal gravity="center_vertical">' +
                    '<button id="btnMain" text="开始" w="0" h="44" layout_weight="1" textSize="15sp" textColor="#FFFFFF" bg="#22C55E" padding="0" margin="0 0 6 0" />' +
                    '<button id="btnPause" text="暂停" w="64" h="44" textSize="13sp" textColor="#E2E8F0" bg="#334155" padding="0" />' +
                '</horizontal>' +
            '</vertical>' +
            '<frame id="bubbleRoot" w="54" h="54" visibility="gone" bg="#E61B2433">' +
                '<text id="tvBubble" text="E" textColor="#FFFFFF" textSize="20sp" textStyle="bold" gravity="center" layout_gravity="center" />' +
                '<text id="tvBubbleDot" text="●" textColor="#94A3B8" textSize="9sp" layout_gravity="top|right" margin="0 6 6 0" />' +
            '</frame>' +
        '</frame>';
}

function hasOverlayPermission() {
    try {
        if (typeof floaty !== "undefined" && floaty && typeof floaty.checkPermission === "function") {
            return !!floaty.checkPermission();
        }
    } catch (e) {}
    try {
        return !!android.provider.Settings.canDrawOverlays(context);
    } catch (e2) {
        return true;
    }
}

function setRoundedBg(view, color, radiusDp) {
    if (!view) return;
    try {
        var d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        d.setColor(android.graphics.Color.parseColor(color));
        d.setCornerRadius(dp(radiusDp));
        view.setBackground(d);
    } catch (e) {}
}

function decoratePanel() {
    if (!floatWin) return;
    setRoundedBg(floatWin.panelRoot, "#E61B2433", 14);
    setRoundedBg(floatWin.bubbleRoot, "#E61B2433", 27);
    setRoundedBg(floatWin.btnMain, "#22C55E", 10);
    setRoundedBg(floatWin.btnPause, "#334155", 10);
    setRoundedBg(floatWin.btnMin, "#334155", 8);
    setRoundedBg(floatWin.btnClose, "#3F2A33", 8);
    setRoundedBg(floatWin.timeCard, "#2B3A4F", 10);
}

function initialPanelPosition() {
    var w = dp(CONFIG.PANEL_WIDTH_DP);
    var x = Math.max(dp(8), screenWidth() - w - dp(8));
    var y = Math.max(dp(48), Math.min(dp(72), Math.max(0, screenHeight() - dp(CONFIG.PANEL_HEIGHT_GUESS_DP))));
    return { x: x, y: y };
}

// 拖动把手：只挂在标题栏/气泡上，不挂在整块面板根布局上，避免拦截按钮点击
function attachDrag(views, onTap) {
    for (var i = 0; i < views.length; i++) {
        (function (v) {
            if (!v) return;
            var downX = 0, downY = 0, startX = 0, startY = 0, moved = false, downAt = 0;
            v.setOnTouchListener(function (view, event) {
                var action = event.getAction();
                if (action === event.ACTION_DOWN) {
                    downX = event.getRawX();
                    downY = event.getRawY();
                    try {
                        startX = floatWin.getX();
                        startY = floatWin.getY();
                    } catch (e) {
                        startX = 0;
                        startY = 0;
                    }
                    moved = false;
                    downAt = Date.now();
                    return true;
                } else if (action === event.ACTION_MOVE) {
                    var dx = event.getRawX() - downX;
                    var dy = event.getRawY() - downY;
                    if (!moved && (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4))) moved = true;
                    if (moved && floatWin) {
                        var sz = currentFloatSize();
                        var w = sz.w;
                        var h = sz.h;
                        var nx = startX + dx;
                        var ny = startY + dy;
                        nx = Math.max(0, Math.min(nx, Math.max(0, screenWidth() - w)));
                        ny = Math.max(0, Math.min(ny, Math.max(0, screenHeight() - h)));
                        try { floatWin.setPosition(Math.round(nx), Math.round(ny)); } catch (e3) {}
                    }
                    return true;
                } else if (action === event.ACTION_UP) {
                    if (!moved && Date.now() - downAt < 500 && onTap) onTap();
                    return true;
                }
                return true;
            });
        })(views[i]);
    }
}

function setMinimized(flag) {
    if (!floatWin || state.minimized === flag) return;
    state.minimized = flag;
    try {
        ui.run(function () {
            if (!floatWin) return;
            floatWin.panelRoot.setVisibility(flag ? 8 : 0);
            floatWin.bubbleRoot.setVisibility(flag ? 0 : 8);
            floatWin.setSize(-2, -2);
            var w = flag ? dp(CONFIG.BUBBLE_SIZE_DP) : dp(CONFIG.PANEL_WIDTH_DP);
            var h = flag ? dp(CONFIG.BUBBLE_SIZE_DP) : dp(CONFIG.PANEL_HEIGHT_GUESS_DP);
            var x = 0, y = 0;
            try {
                x = floatWin.getX();
                y = floatWin.getY();
            } catch (e) {}
            x = Math.max(0, Math.min(x, Math.max(0, screenWidth() - w)));
            y = Math.max(0, Math.min(y, Math.max(0, screenHeight() - h)));
            floatWin.setPosition(x, y);
        });
        // 部分机型 visibility 变化后 wrap_content 需要再量一次
        ui.post(function () {
            if (!floatWin) return;
            try { floatWin.setSize(-2, -2); } catch (e) {}
        }, 80);
    } catch (e) {
        logi("最小化切换失败：" + e);
    }
}

function bindPanelEvents() {
    floatWin.btnMain.click(function () {
        if (state.running) stopRun("已手动停止");
        else startRun();
    });
    floatWin.btnPause.click(function () {
        togglePause();
    });
    floatWin.btnMin.click(function () {
        setMinimized(true);
    });
    floatWin.btnClose.click(function () {
        shutdown("用户关闭");
    });
    // 标题栏拖动；气泡可拖动、轻点恢复面板
    attachDrag([floatWin.dragHandle, floatWin.tvTitle, floatWin.tvGrip], null);
    attachDrag([floatWin.bubbleRoot, floatWin.tvBubble, floatWin.tvBubbleDot], function () {
        setMinimized(false);
    });
}

function statusLabel() {
    if (!state.running) return "待机";
    if (state.paused) return "已暂停";
    return PHASE_LABEL[state.phase] || "待机";
}

function applyPanelUi(snap) {
    if (!floatWin) return;
    try {
        floatWin.tvStatus.setText(snap.status);
        floatWin.tvRounds.setText("已打 " + snap.rounds + " 局");
        floatWin.tvScore.setText("本局 " + snap.score + " 分");
        floatWin.tvQno.setText("题号 " + snap.qno);
        floatWin.tvDetail.setText(snap.detail || "");
        floatWin.btnMain.setText(snap.running ? "停止" : "开始");
        setRoundedBg(floatWin.btnMain, snap.running ? "#EF4444" : "#22C55E", 10);
        floatWin.btnPause.setText(snap.paused ? "继续" : "暂停");
        floatWin.btnPause.setEnabled(snap.running);
        floatWin.btnPause.setAlpha(snap.running ? 1 : 0.45);
        setRoundedBg(floatWin.btnPause, snap.paused ? "#D97706" : "#334155", 10);
        var dotColor = "#94A3B8";
        var statusColor = "#F8FAFC";
        if (snap.running) {
            if (snap.paused) {
                dotColor = "#F97316";
                statusColor = "#FDBA74";
            } else if (snap.phase === "MATCHING") {
                dotColor = "#F59E0B";
                statusColor = "#FCD34D";
            } else if (snap.phase === "ANSWERING") {
                dotColor = "#22C55E";
                statusColor = "#86EFAC";
            } else if (snap.phase === "RESULT") {
                dotColor = "#A78BFA";
                statusColor = "#C4B5FD";
            } else {
                dotColor = "#38BDF8";
                statusColor = "#F8FAFC";
            }
        }
        floatWin.tvDot.setTextColor(android.graphics.Color.parseColor(dotColor));
        floatWin.tvStatus.setTextColor(android.graphics.Color.parseColor(statusColor));
        floatWin.tvBubbleDot.setTextColor(android.graphics.Color.parseColor(dotColor));
    } catch (e) {
        logi("刷新悬浮窗失败：" + e);
    }
}

function renderPanel() {
    if (!floatWin) return;
    var status = statusLabel();
    var snap = {
        status: status,
        rounds: state.roundsPlayed,
        score: state.roundScore,
        qno: state.qno,
        detail: state.detail,
        running: state.running,
        paused: state.paused,
        phase: state.phase
    };
    var sig = [status, snap.rounds, snap.score, snap.qno, snap.detail, snap.running, snap.paused, snap.phase].join("|");
    if (sig === state.lastUiSig) return;
    state.lastUiSig = sig;
    try {
        ui.run(function () {
            applyPanelUi(snap);
        });
    } catch (e) {
        state.lastUiSig = "";
    }
}

function renderPanelForce() {
    state.lastUiSig = "";
    renderPanel();
}

function createFloatingPanel() {
    try { floaty.closeAll(); } catch (e) {}
    var w = null;
    try {
        // 传 XML 字符串给 rawWindow，窗口按内容 wrap_content，不占全屏
        w = floaty.rawWindow(buildPanelXml());
    } catch (e2) {
        logi("创建悬浮窗失败：" + e2);
        toastUi("悬浮窗创建失败，请检查 AutoX.js 悬浮窗权限");
        return false;
    }
    if (!w) {
        toastUi("悬浮窗创建失败");
        return false;
    }
    floatWin = w;
    state.minimized = false;
    state.lastUiSig = "";
    try {
        w.setSize(-2, -2);
        w.setTouchable(true);
    } catch (e3) {}
    try {
        ui.run(function () { decoratePanel(); });
    } catch (e4) {}
    var pos = initialPanelPosition();
    try { w.setPosition(pos.x, pos.y); } catch (e5) {}
    bindPanelEvents();
    renderPanelForce();
    // 100ms 刷新一次答题时间卡片；清理时清除
    try {
        if (state.timeTickerId !== null) clearInterval(state.timeTickerId);
        state.timeTickerId = setInterval(function () { updateTimeCard(); }, 100);
    } catch (e6) {}
    return true;
}

function cleanup() {
    if (cleanedUp) return;
    cleanedUp = true;
    try {
        state.runToken++;
        state.running = false;
        state.paused = true;
    } catch (e) {}
    try {
        if (state.keepAliveId !== null) {
            clearInterval(state.keepAliveId);
            state.keepAliveId = null;
        }
    } catch (e2) {}
    try {
        if (state.timeTickerId !== null) {
            clearInterval(state.timeTickerId);
            state.timeTickerId = null;
        }
    } catch (e2b) {}
    try { floaty.closeAll(); } catch (e3) {}
    floatWin = null;
}

function shutdown(reason) {
    logi("退出脚本：" + reason);
    stopRun("已退出", true);
    cleanup();
    try { toast("已退出 E听说自动答题"); } catch (e) {}
    try { exit(); } catch (e2) {}
}

// ============================================================================
// 十一、启动入口
// ============================================================================
function main() {
    cleanedUp = false;
    try {
        events.on("exit", cleanup);
    } catch (e) {}
    if (!hasOverlayPermission()) {
        logi("没有悬浮窗权限，跳转授权页");
        toastUi("请授予 AutoX.js「显示在其他应用上层」权限，授权后重新运行脚本");
        try { floaty.requestPermission(); } catch (e2) {}
        try { exit(); } catch (e3) {}
        return;
    }
    if (!createFloatingPanel()) {
        cleanup();
        return;
    }
    // 空定时器保持脚本主线程存活；悬浮窗事件由 UI 线程分发
    state.keepAliveId = setInterval(function () {}, 1000);
    logi("悬浮窗已就绪：按住标题可拖动；点「开始」运行，「停止」立即停止；点 × 退出并移除悬浮窗");
}

initDictionary();
main();
//（注：内容由AI生成）
