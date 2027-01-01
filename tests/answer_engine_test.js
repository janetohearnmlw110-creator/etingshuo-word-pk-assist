/**
 * 答题引擎离线回归测试（不依赖 AutoX.js / 真机 / 网络）
 *
 * 运行：node tests/answer_engine_test.js
 *
 * 做法：读取主脚本，截掉最后的 initDictionary(); main(); 启动入口，
 * 在 Node vm 中用最小桩对象加载纯函数，然后直接断言答题引擎行为。
 */
"use strict";

const assert = require("assert");
const fs = require("fs");
const path = require("path");
const vm = require("vm");

const scriptPath = path.join(__dirname, "..", "etingshuo_word_pk_auto.js");
const source = fs.readFileSync(scriptPath, "utf8");
const entryAt = source.lastIndexOf("\ninitDictionary();");
assert(entryAt > 0, "未找到脚本启动入口 initDictionary();");
const testable = source.slice(0, entryAt);

// 内存版 java.io 文件系统，仅用于验证词库保存的替换/回滚分支
const fakeFS = new Map();
let renameMode = "overwrite";
function normPath(p) {
    return String(p).replace(/\\/g, "/");
}
function FakeFile(p) {
    this.path = normPath(p);
}
FakeFile.prototype.getParentFile = function () {
    const i = this.path.lastIndexOf("/");
    if (i <= 0) return null;
    return new FakeFile(this.path.slice(0, i));
};
FakeFile.prototype.exists = function () { return fakeFS.has(this.path); };
FakeFile.prototype.mkdirs = function () { return true; };
FakeFile.prototype.delete = function () { return fakeFS.delete(this.path); };
FakeFile.prototype.renameTo = function (other) {
    const src = this.path;
    const dst = other.path;
    if (!fakeFS.has(src)) return false;
    if (renameMode === "failBackup" && fakeFS.has(dst)) return false;
    if (renameMode === "failBackup" && src.endsWith(".json") && dst.endsWith(".bak")) return false;
    if (renameMode === "failTmpToDst" && src.endsWith(".tmp") && dst.endsWith(".json")) return false;
    fakeFS.set(dst, fakeFS.get(src));
    fakeFS.delete(src);
    return true;
};
function FakeFileOutputStream(p) {
    this.path = normPath(p);
    fakeFS.set(this.path, "");
}
function FakeOutputStreamWriter(fos) {
    this.fos = fos;
}
FakeOutputStreamWriter.prototype.write = function (s) {
    fakeFS.set(this.fos.path, (fakeFS.get(this.fos.path) || "") + s);
};
FakeOutputStreamWriter.prototype.flush = function () {};
FakeOutputStreamWriter.prototype.close = function () {};
function FakeBufferedWriter(osw) {
    this.osw = osw;
}
FakeBufferedWriter.prototype.write = function (s) { this.osw.write(s); };
FakeBufferedWriter.prototype.flush = function () { this.osw.flush(); };
FakeBufferedWriter.prototype.close = function () { this.osw.close(); };

const sandbox = {
    console: console,
    log: function () {},
    files: {
        exists: function () { return false; },
        read: function (p) {
            if (!fakeFS.has(normPath(p))) throw new Error("文件不存在：" + p);
            return fakeFS.get(normPath(p));
        },
        cwd: function () { return ""; }
    },
    java: {
        io: {
            File: FakeFile,
            FileOutputStream: FakeFileOutputStream,
            OutputStreamWriter: FakeOutputStreamWriter,
            BufferedWriter: FakeBufferedWriter
        }
    },
    engines: { myEngine: function () { return { source: "" }; } },
    context: {
        getResources: function () {
            return { getDisplayMetrics: function () { return { density: 1 }; } };
        }
    },
    device: { width: 1080, height: 1920 }
};
vm.createContext(sandbox);
vm.runInContext(
    testable +
    "\nthis.__api = {" +
    " initDictionary: initDictionary," +
    " CONFIG: CONFIG," +
    " parseOption: parseOption," +
    " resolveAnswer: resolveAnswer," +
    " guessByPos: guessByPos," +
    " inferPos: inferPos," +
    " lookupLocal: lookupLocal," +
    " pickOptionByGloss: pickOptionByGloss," +
    " glossTokens: glossTokens," +
    " saveWordBankData: saveWordBankData," +
    " state: state," +
    " settlePending: settlePending," +
    " onlineCacheGet: onlineCacheGet," +
    " onlineCacheSet: onlineCacheSet," +
    " onlineLookup: onlineLookup" +
    "};",
    sandbox
);
const api = sandbox.__api;
api.initDictionary();
api.CONFIG.ONLINE_LOOKUP = false;

let passed = 0;
const failures = [];

function test(name, fn) {
    try {
        fn();
        passed++;
        console.log("  PASS  " + name);
    } catch (e) {
        failures.push({ name: name, error: e });
        console.log("  FAIL  " + name + " -> " + (e && e.message ? e.message : e));
    }
}

function makeOptions(raws) {
    return raws.map(function (raw) {
        const p = api.parseOption(raw);
        return {
            raw: p.raw,
            text: p.text,
            pos: p.pos,
            gloss: p.gloss,
            tokens: p.tokens
        };
    });
}

function answer(prompt, raws) {
    return api.resolveAnswer(prompt, makeOptions(raws), 0);
}

test("解析词性前缀与多词性选项", function () {
    const p = api.parseOption("aux v. & v. 做；干");
    assert.deepStrictEqual(Array.from(p.pos), ["aux", "v"]);
    assert.strictEqual(p.gloss, "做；干");
    const q = api.parseOption("pron. & adj. 另外的人（或物）");
    assert.deepStrictEqual(Array.from(q.pos), ["pron", "adj"]);
    assert.strictEqual(q.gloss, "另外的人（或物）");
});

test("本地词库精确匹配 everyone", function () {
    const r = answer("everyone", ["n. 单元", "pron. 每人；所有人", "v. 开始；着手", "adj. 健康的；美好的"]);
    assert.ok(r, "应当命中");
    assert.strictEqual(r.option.raw, "pron. 每人；所有人");
    assert.ok(r.reason.indexOf("本地词库") >= 0, r.reason);
});

test("本地词库精确匹配 goodbye（多词性选项）", function () {
    const r = answer("goodbye", ["interj. 你好；喂", "interj. & n. 再见；再会", "n. 单元", "v. 感谢；谢谢"]);
    assert.ok(r, "应当命中");
    assert.strictEqual(r.option.raw, "interj. & n. 再见；再会");
});

test("专有名词 Peter 匹配中文名", function () {
    const r = answer("Peter", ["pron. 每人；所有人", "彼得", "n. 铃（声）；钟（声）", "adv. 怎样；如何"]);
    assert.ok(r, "应当命中");
    assert.strictEqual(r.option.raw, "彼得");
});

test("短词不再因编辑距离误配（form 不应匹配 for）", function () {
    const hit = api.lookupLocal("form");
    assert.strictEqual(hit, null, "form 不应模糊匹配到 for");
});

test("本地词库查询不会命中 Object 原型属性", function () {
    ["constructor", "toString", "hasOwnProperty", "__proto__"].forEach(function (w) {
        assert.strictEqual(api.lookupLocal(w), null, w + " 不应命中原型");
    });
});

test("较长词仍支持编辑距离 1 的模糊匹配", function () {
    const hit = api.lookupLocal("evryone");
    assert.ok(hit, "evryone 应模糊匹配 everyone");
    assert.strictEqual(hit.entry.word, "everyone");
    assert.strictEqual(hit.how, "模糊匹配");
});

test("同词性多候选时不再盲选首项（action + 两个 n.）", function () {
    const r = answer("action", ["n. 苹果", "n. 香蕉", "adj. 快速的", "v. 跑"]);
    assert.strictEqual(r, null, "无法区分时应跳过");
});

test("同词性仅一个候选时仍可按词性作答", function () {
    const r = answer("action", ["n. 苹果", "adj. 快速的", "v. 跑", "adv. 快地"]);
    assert.ok(r, "唯一候选应可作答");
    assert.strictEqual(r.option.raw, "n. 苹果");
});

test("释义得分打平时返回 null", function () {
    const opts = makeOptions(["n. 单元", "n. 单元；单位", "v. 开始", "adj. 健康的"]);
    const picked = api.pickOptionByGloss(opts, ["n"], api.glossTokens("单元"), false, 0);
    assert.strictEqual(picked, null, "并列最高分不应取首项");
});

test("句首大写的常用词按功能词归类而非专名", function () {
    const inf = api.inferPos("Everyone");
    assert.ok(inf.pos.indexOf("pron") >= 0, JSON.stringify(inf));
    assert.ok(inf.pos.indexOf("name") < 0, JSON.stringify(inf));
});

test("后缀词不再被误判为专有名词", function () {
    const inf = api.inferPos("Running");
    assert.ok(inf.pos.indexOf("name") < 0, JSON.stringify(inf));
    assert.ok(inf.pos.indexOf("v") >= 0, JSON.stringify(inf));
});

test("普通首字母大写词仍识别为专名", function () {
    const inf = api.inferPos("Zoe");
    assert.deepStrictEqual(Array.from(inf.pos), ["name"]);
});

const bankPath = "/data/test/starter_unit_1_words.json";
function resetBank(content) {
    fakeFS.clear();
    fakeFS.set(bankPath, content);
    renameMode = "overwrite";
}
const oldBank = JSON.stringify({ name: "旧词库", version: 1, words: [{ word: "old", meanings: ["旧的"] }] });
const newBank = { name: "旧词库", version: 2, words: [{ word: "old", meanings: ["旧的"] }, { word: "new", meanings: ["新的"] }] };

test("词库保存：直接覆盖旧文件", function () {
    resetBank(oldBank);
    assert.strictEqual(api.saveWordBankData(bankPath, newBank), true);
    assert.strictEqual(JSON.parse(fakeFS.get(bankPath)).version, 2);
    assert.strictEqual(fakeFS.has(bankPath + ".tmp"), false);
    assert.strictEqual(fakeFS.has(bankPath + ".bak"), false);
});

test("词库保存：rename 不能覆盖时先备份再替换", function () {
    resetBank(oldBank);
    renameMode = "failOverwrite";
    assert.strictEqual(api.saveWordBankData(bankPath, newBank), true);
    assert.strictEqual(JSON.parse(fakeFS.get(bankPath)).version, 2);
    assert.strictEqual(fakeFS.has(bankPath + ".bak"), false);
});

test("词库保存：替换失败时还原原词库", function () {
    resetBank(oldBank);
    renameMode = "failTmpToDst";
    assert.strictEqual(api.saveWordBankData(bankPath, newBank), false);
    assert.strictEqual(fakeFS.get(bankPath), oldBank, "原词库必须保持原样");
    assert.strictEqual(fakeFS.has(bankPath + ".tmp"), false);
    assert.strictEqual(fakeFS.has(bankPath + ".bak"), false);
});

test("词库保存：临时文件校验失败时不碰原词库", function () {
    resetBank(oldBank);
    assert.strictEqual(api.saveWordBankData(bankPath, { version: 2 }), false);
    assert.strictEqual(fakeFS.get(bankPath), oldBank);
    assert.strictEqual(fakeFS.has(bankPath + ".tmp"), false);
});

test("题目推进只补记分数，不自动写入词库", function () {
    api.state.running = true;
    api.state.runToken = 0;
    api.state.roundScore = 0;
    const p = {
        key: "1/10|zzzz",
        prompt: "zzzz",
        optionText: "n. 测试释义",
        clickedAt: Date.now(),
        clicked: true,
        scoreAwarded: false,
        wrong: false,
        learnAttempted: false
    };
    api.state.pending = p;
    api.settlePending(0, "进入下一题");
    assert.strictEqual(api.state.roundScore, 10, "3.5 秒内推进仍补记 10 分");
    assert.strictEqual(p.learnAttempted, false, "没有明确答对反馈时不得触发自动收录");
    api.state.running = false;
});

test("在线词典：成功结果长期缓存", function () {
    api.onlineCacheSet("probe", "探测；测试", 1000);
    const hit = api.onlineCacheGet("probe", 1000 + 24 * 3600 * 1000);
    assert.strictEqual(hit.hit, true);
    assert.strictEqual(hit.value, "探测；测试");
});

test("在线词典：失败缓存 60 秒后允许重试", function () {
    api.onlineCacheSet("probe-fail", null, 1000);
    const before = api.onlineCacheGet("probe-fail", 1000 + 59999);
    assert.strictEqual(before.hit, true);
    assert.strictEqual(before.value, null);
    const after = api.onlineCacheGet("probe-fail", 1000 + 60000);
    assert.strictEqual(after.hit, false, "超过 TTL 应重新查询");
    assert.strictEqual(api.onlineCacheGet("missing", 0).hit, false);
});

console.log("\n" + passed + " passed, " + failures.length + " failed");
if (failures.length) {
    failures.forEach(function (f) {
        console.error("\n[" + f.name + "]");
        console.error(f.error && f.error.stack ? f.error.stack : f.error);
    });
    process.exit(1);
}
