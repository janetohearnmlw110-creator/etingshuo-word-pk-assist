package com.ets100.secondary.assist;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 本地词库：文本归一化、词性/释义解析、同义词归并、自动收录与原子写盘。
 * 纯 Java 实现，不依赖 AutoX.js。
 */
public final class WordBank {
    public static final String TAG = "E听说PK";
    private static final String ASSET_NAME = "starter_unit_1_words.json";
    private static final String WORD_FILE_REL = "project/starter_unit_1_words.json";

    private static final String[][] SYNONYM_GROUPS = {
            {"每人", "每个人", "人人", "大家", "所有人", "各位", "每一位"},
            {"每个", "各自", "每一个"},
            {"另外的人", "其他人", "别人", "其它人"},
            {"另外的", "其他的", "别的", "其它"},
            {"你好", "喂", "嗨", "哈喽", "哈罗", "您好"},
            {"再见", "再会", "拜拜"},
            {"开始", "着手", "启动", "动手"},
            {"招呼", "问候", "打招呼", "致意", "问好"},
            {"谈话", "交谈", "对话", "会话"},
            {"拼写", "用字母拼", "拼", "拼读"},
            {"铃", "铃声", "钟", "钟声", "铃响"},
            {"部分", "地区", "区域", "节", "局部"},
            {"单元", "单位"},
            {"过渡单元", "起始单元", "预备单元"},
            {"中华人民共和国", "中国"},
            {"中国人民解放军", "解放军"},
            {"世界卫生组织", "世卫组织", "世界卫生机构"},
            {"虚拟现实", "虚拟实境"},
            {"互相", "彼此", "相互"},
            {"怎样", "如何", "怎么", "怎么样"},
            {"时间", "时候", "次"},
            {"为了", "给", "对", "向"},
            {"令人愉快的", "宜人的", "好的", "美好的", "不错的"},
            {"遇见", "相逢", "见到", "碰到", "认识"},
            {"感谢", "谢谢", "多谢", "致谢"},
            {"健康的", "美好的", "身体好", "很好"},
            {"早晨", "上午", "早上", "清晨"},
            {"班级", "课", "课堂"},
            {"名字", "名称", "姓名"},
            {"去", "走", "前往", "行走"},
            {"人", "人们", "人民", "人类"},
            {"东西", "事情", "事物"},
            {"乐趣", "快乐", "有趣"},
            {"院子", "园圃", "庭院"},
            {"胡萝卜", "红萝卜"},
            {"鹅", "雁"},
            {"数数", "数", "计数"},
            {"另一", "又一", "另一个"},
            {"其他的", "别的", "另外的"},
            {"圈出", "圈", "画圈"},
            {"看", "瞧", "看瞧", "观看"},
            {"埃玛", "艾玛", "爱玛"},
            {"埃拉", "艾拉"},
            {"海伦", "海仑"},
            {"彼得", "彼特"},
            {"米勒", "米勒尔"},
            {"布朗", "勃朗"}
    };
    private static final Map<String, String> SYNONYM_INDEX = new HashMap<>();

    private static final Map<String, String> POS_ALIASES = new HashMap<>();
    private static final Pattern POS_PREFIX = Pattern.compile(
            "^(interj|pron|prep|conj|abbr|modal|adj|adv|aux|num|art|det|pl|phr|vt|vi|int|n|v)(?:[.．]\\s*|\\s+|(?=\\s|[&＆/／,，、]|$))",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CONNECTOR = Pattern.compile("^[&＆/／,，、]\\s*");
    private static final Pattern CHINESE_NAME = Pattern.compile("^[\\u4e00-\\u9fa5·]{2,6}$");
    private static final Pattern PROPER_WORD = Pattern.compile("^[A-Z][a-z'\\-]+(?:\\s+[A-Z][a-z'\\-]+)*$");

    static {
        for (String[] g : SYNONYM_GROUPS) {
            if (g.length == 0) continue;
            for (String w : g) SYNONYM_INDEX.put(w, g[0]);
        }
        POS_ALIASES.put("n", "n"); POS_ALIASES.put("v", "v");
        POS_ALIASES.put("vt", "v"); POS_ALIASES.put("vi", "v");
        POS_ALIASES.put("adj", "adj"); POS_ALIASES.put("adv", "adv");
        POS_ALIASES.put("pron", "pron"); POS_ALIASES.put("prep", "prep");
        POS_ALIASES.put("conj", "conj"); POS_ALIASES.put("interj", "interj");
        POS_ALIASES.put("int", "interj"); POS_ALIASES.put("art", "art");
        POS_ALIASES.put("num", "num"); POS_ALIASES.put("abbr", "abbr");
        POS_ALIASES.put("aux", "aux"); POS_ALIASES.put("modal", "aux");
        POS_ALIASES.put("det", "det"); POS_ALIASES.put("pl", "n");
        POS_ALIASES.put("phr", "phr"); POS_ALIASES.put("phrase", "phr");
    }

    public static class Entry {
        public String word = "";
        public String key = "";
        public String phonetic = "";
        public List<String> pos = new ArrayList<>();
        public boolean proper = false;
        public List<String> meanings = new ArrayList<>();
        public List<String> tokens = new ArrayList<>();
        public List<String> aliases = new ArrayList<>();
    }

    public static class ParsedOption {
        public String raw = "";
        public String text = "";
        public List<String> pos = new ArrayList<>();
        public String gloss = "";
        public List<String> tokens = new ArrayList<>();
    }

    public static class Lookup {
        public Entry entry;
        public String how;
        Lookup(Entry e, String h) { entry = e; how = h; }
    }

    private final Context context;
    private final File wordFile;
    private final Map<String, Entry> dict = new HashMap<>();
    private final List<String> dictKeys = new ArrayList<>();

    public WordBank(Context context) {
        this.context = context.getApplicationContext();
        this.wordFile = new File(this.context.getFilesDir(), WORD_FILE_REL);
        loadAssetWords();
        copyAssetIfMissing();
        loadExternalFile();
        AppLog.i(TAG, "词库就绪：索引键 " + dictKeys.size() + " 个，词库文件 " + wordFile.getAbsolutePath());
    }

    // ------------------------------------------------------------------ 文本工具

    public static String normText(String s) {
        if (s == null) return "";
        return s.replace('\u00a0', ' ').replace('\u3000', ' ')
                .replace('’', '\'').replace('‘', '\'').replace('`', '\'')
                .replace('“', '"').replace('”', '"')
                .replaceAll("\\s+", " ").trim();
    }

    public static String compact(String s) {
        return normText(s).replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    public static String normalizeWord(String s) {
        String t = normText(s).toLowerCase(Locale.ROOT);
        t = t.replace('’', '\'').replace('‘', '\'').replace('`', '\'');
        t = t.replaceAll("^[\\s\"'“”.,!?;:]+", "").replaceAll("[\\s\"'“”.,!?;:]+$", "");
        return t.replaceAll("\\s+", " ");
    }

    public static List<String> glossTokens(String s) {
        String t = normText(s);
        List<String> out = new ArrayList<>();
        if (t.isEmpty()) return out;
        t = t.replaceAll("[（(][^）)]*[）)]", " ");
        t = t.replace('；', ';').replace(';', ';').replace('，', ';').replace(',', ';')
                .replace('、', ';').replace('\\', ';').replace('/', ';').replace('／', ';')
                .replace('|', ';').replace('｜', ';');
        String[] parts = t.split(";");
        for (String part : parts) {
            String p = part.replaceAll("[\\s.。!！?？:：·•\\-—]", "");
            if (p.isEmpty()) continue;
            String canon = SYNONYM_INDEX.get(p);
            if (canon == null) canon = p;
            if (!out.contains(canon)) out.add(canon);
        }
        return out;
    }

    public static String canonicalPos(String p) {
        if (p == null) return "";
        String k = p.toLowerCase(Locale.ROOT).replaceAll("[.．\\s]", "");
        String v = POS_ALIASES.get(k);
        return v == null ? "" : v;
    }

    public static ParsedOption parseOption(String raw) {
        ParsedOption out = new ParsedOption();
        out.raw = normText(raw);
        String t = out.raw.replaceFirst("^[A-DＡ-Ｄ]\\s*[.、．:：)）]\\s*", "");
        out.text = t;
        String rest = t;
        int guard = 0;
        while (guard++ < 8) {
            rest = rest.replaceFirst("^\\s+", "");
            Matcher m = POS_PREFIX.matcher(rest);
            if (!m.find()) break;
            String cp = canonicalPos(m.group(1));
            if (cp.isEmpty()) break;
            if (!out.pos.contains(cp)) out.pos.add(cp);
            rest = rest.substring(m.end()).replaceFirst("^\\s+", "");
            Matcher conn = CONNECTOR.matcher(rest);
            if (conn.find()) {
                String after = rest.substring(conn.end());
                if (POS_PREFIX.matcher(after).find()) {
                    rest = after;
                } else {
                    break;
                }
            }
        }
        out.gloss = rest.trim();
        out.tokens = glossTokens(out.gloss);
        return out;
    }

    public static boolean isChineseName(String t) {
        return CHINESE_NAME.matcher(normText(t)).matches();
    }

    // ------------------------------------------------------------------ 词库加载

    private void addEntry(Entry e) {
        if (e == null) return;
        dict.put(e.key, e);
        if (!dictKeys.contains(e.key)) dictKeys.add(e.key);
        for (String a : e.aliases) {
            dict.put(a, e);
            if (!dictKeys.contains(a)) dictKeys.add(a);
        }
    }

    private int addJsonEntries(JSONArray arr) {
        int count = 0;
        if (arr == null) return 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            Entry e = makeEntry(item);
            if (e == null) continue;
            addEntry(e);
            count++;
        }
        return count;
    }

    private Entry makeEntry(JSONObject item) {
        if (item == null) return null;
        String word = normText(item.optString("word", ""));
        if (word.isEmpty()) return null;
        Entry e = new Entry();
        e.word = word;
        e.key = normalizeWord(word);
        e.phonetic = item.optString("phonetic", "");

        List<String> meanings = new ArrayList<>();
        JSONArray mArr = item.optJSONArray("meanings");
        if (mArr != null) {
            for (int i = 0; i < mArr.length(); i++) {
                String m = normText(mArr.optString(i, ""));
                if (!m.isEmpty()) meanings.add(m);
            }
        } else {
            String m = normText(item.optString("meanings", ""));
            if (m.isEmpty()) m = normText(item.optString("meaning", ""));
            if (!m.isEmpty()) meanings.add(m);
        }
        if (meanings.isEmpty()) return null;
        e.meanings = meanings;

        JSONArray pArr = item.optJSONArray("pos");
        if (pArr != null) {
            for (int i = 0; i < pArr.length(); i++) {
                String cp = canonicalPos(pArr.optString(i, ""));
                if (!cp.isEmpty() && !e.pos.contains(cp)) e.pos.add(cp);
            }
        } else {
            String cp = canonicalPos(item.optString("pos", ""));
            if (!cp.isEmpty()) e.pos.add(cp);
        }

        JSONArray aArr = item.optJSONArray("aliases");
        if (aArr != null) {
            for (int i = 0; i < aArr.length(); i++) {
                String a = normalizeWord(aArr.optString(i, ""));
                if (!a.isEmpty() && !e.aliases.contains(a)) e.aliases.add(a);
            }
        }

        e.proper = item.optBoolean("proper", false);
        if (!e.proper && e.pos.isEmpty() && word.matches("^[A-Z][a-z'\\-]+$")) e.proper = true;

        for (String m : meanings) {
            for (String tok : glossTokens(m)) {
                if (!e.tokens.contains(tok)) e.tokens.add(tok);
            }
        }
        return e;
    }

    private static String readAsset(Context ctx, String name) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        } finally {
            in.close();
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private void loadAssetWords() {
        try {
            String raw = readAsset(context, ASSET_NAME);
            int n = addJsonEntries(wordsFromJson(raw));
            AppLog.i(TAG, "已加载内置词库 " + n + " 条");
        } catch (Exception e) {
            AppLog.w(TAG, "内置词库读取失败：" + e);
        }
    }

    /** 兼容两种词库格式：完整对象 { "words": [...] } 或旧版的纯数组 [...]。 */
    private static JSONArray wordsFromJson(String raw) throws Exception {
        String t = raw == null ? "" : raw.trim();
        if (t.startsWith("[")) return new JSONArray(t);
        JSONObject data = new JSONObject(t);
        JSONArray words = data.optJSONArray("words");
        return words == null ? new JSONArray() : words;
    }

    private void copyAssetIfMissing() {
        if (wordFile.exists()) return;
        try {
            File dir = wordFile.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            InputStream in = context.getAssets().open(ASSET_NAME);
            FileOutputStream out = new FileOutputStream(wordFile);
            byte[] buf = new byte[4096];
            int n;
            try {
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            } finally {
                out.close();
                in.close();
            }
            AppLog.i(TAG, "已复制内置词库到 " + wordFile.getAbsolutePath());
        } catch (Exception e) {
            AppLog.w(TAG, "复制内置词库失败：" + e);
        }
    }

    private void loadExternalFile() {
        if (!wordFile.exists()) return;
        try {
            int n = addJsonEntries(wordsFromJson(readUtf8(wordFile)));
            AppLog.i(TAG, "已加载本地词库 " + n + " 条：" + wordFile.getAbsolutePath());
        } catch (Exception e) {
            AppLog.w(TAG, "本地词库读取失败（已保留原文件）：" + e);
        }
    }

    /** 导出当前词库 JSON：优先私有文件内容，缺失时返回内置词库内容。 */
    public synchronized String exportJson() {
        try {
            if (wordFile.exists()) return readUtf8(wordFile);
        } catch (Exception ignored) {}
        try {
            return readAsset(context, ASSET_NAME);
        } catch (Exception e) {
            return "[]";
        }
    }

    /** 用导入的 JSON 整体替换词库文件并重载内存词库；非法 JSON 时返回 false 且不改动原文件。 */
    public synchronized boolean importReplace(String raw) {
        try {
            JSONArray words = wordsFromJson(raw);
            JSONObject data = new JSONObject();
            data.put("name", "人教版七年级上册 Starter Unit 1 示例词库");
            data.put("version", 1);
            data.put("description", "用于 E听说中学 单词PK 自动答题助手的本地词库；答对后会自动追加未收录生词。");
            data.put("words", words);
            if (!saveWordBankData(data)) return false;
            reload();
            return true;
        } catch (Exception e) {
            AppLog.w(TAG, "词库导入失败（原词库保持不变）：" + e);
            return false;
        }
    }

    /** 清空并按 内置词库 + 私有词库文件 重新加载内存词库。 */
    public synchronized void reload() {
        dict.clear();
        dictKeys.clear();
        loadAssetWords();
        loadExternalFile();
    }

    public synchronized boolean hasExactLocalWord(String prompt) {
        String key = normalizeWord(prompt);
        return !key.isEmpty() && dict.containsKey(key);
    }

    // ------------------------------------------------------------------ 模糊匹配

    public static List<String> wordVariants(String p) {
        List<String> out = new ArrayList<>();
        addVariant(out, p, p.replaceFirst("^to\\s+", ""));
        addVariant(out, p, p.replaceFirst("^(a|an|the)\\s+", ""));
        addVariant(out, p, p.replaceFirst("'s$", ""));
        if (p.endsWith("ies")) addVariant(out, p, p.substring(0, p.length() - 3) + "y");
        if (p.endsWith("ves")) {
            addVariant(out, p, p.substring(0, p.length() - 3) + "f");
            addVariant(out, p, p.substring(0, p.length() - 3) + "fe");
        }
        if (p.endsWith("es")) addVariant(out, p, p.substring(0, p.length() - 2));
        if (p.endsWith("s")) addVariant(out, p, p.substring(0, p.length() - 1));
        if (p.endsWith("ing")) {
            addVariant(out, p, p.substring(0, p.length() - 3));
            addVariant(out, p, p.substring(0, p.length() - 3) + "e");
        }
        if (p.endsWith("ed")) {
            addVariant(out, p, p.substring(0, p.length() - 2));
            addVariant(out, p, p.substring(0, p.length() - 1));
        }
        if (p.endsWith("er")) {
            addVariant(out, p, p.substring(0, p.length() - 2));
            addVariant(out, p, p.substring(0, p.length() - 1));
        }
        if (p.endsWith("est")) {
            addVariant(out, p, p.substring(0, p.length() - 3));
            addVariant(out, p, p.substring(0, p.length() - 2));
        }
        return out;
    }

    private static void addVariant(List<String> out, String p, String v) {
        if (v != null && !v.isEmpty() && !v.equals(p) && !out.contains(v)) out.add(v);
    }

    public static int levenshtein(String a, String b, int maxD) {
        int la = a.length(), lb = b.length();
        if (Math.abs(la - lb) > maxD) return maxD + 1;
        int[] prev = new int[lb + 1], cur = new int[lb + 1];
        for (int j = 0; j <= lb; j++) prev[j] = j;
        for (int i = 1; i <= la; i++) {
            cur[0] = i;
            int rowMin = i;
            for (int j = 1; j <= lb; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int v = Math.min(Math.min(prev[j] + 1, cur[j - 1] + 1), prev[j - 1] + cost);
                cur[j] = v;
                if (v < rowMin) rowMin = v;
            }
            if (rowMin > maxD) return maxD + 1;
            int[] tmp = prev; prev = cur; cur = tmp;
        }
        return prev[lb];
    }

    public synchronized Lookup lookupLocal(String prompt) {
        String p = normalizeWord(prompt);
        if (p.isEmpty()) return null;
        if (dict.containsKey(p)) return new Lookup(dict.get(p), "精确");
        for (String v : wordVariants(p)) {
            if (dict.containsKey(v)) return new Lookup(dict.get(v), "词形变体");
        }
        int maxD = p.length() >= 9 ? 2 : (p.length() >= 5 ? 1 : 0);
        if (maxD > 0) {
            String bestKey = null;
            int bestD = maxD + 1;
            for (String key : dictKeys) {
                if (key.length() < 5) continue;
                if (key.charAt(0) != p.charAt(0)) continue;
                if (Math.abs(key.length() - p.length()) > maxD) continue;
                int d = levenshtein(p, key, maxD);
                if (d <= maxD && d < bestD) {
                    bestD = d;
                    bestKey = key;
                    if (d == 1) break;
                }
            }
            if (bestKey != null) return new Lookup(dict.get(bestKey), "模糊匹配");
        }
        return null;
    }

    // ------------------------------------------------------------------ 自动收录

    public static String readUtf8(File file) throws Exception {
        FileInputStream in = new FileInputStream(file);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        } finally {
            in.close();
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void writeUtf8(File file, String content) throws Exception {
        FileOutputStream fos = new FileOutputStream(file, false);
        OutputStreamWriter osw = new OutputStreamWriter(fos, StandardCharsets.UTF_8);
        try {
            osw.write(content);
            osw.flush();
        } finally {
            try { osw.close(); } catch (Exception ignored) {}
        }
    }

    private JSONObject readWordBankData() {
        try {
            if (!wordFile.exists()) {
                JSONObject def = new JSONObject();
                def.put("name", "人教版七年级上册 Starter Unit 1 示例词库");
                def.put("version", 1);
                def.put("description", "用于 E听说中学 单词PK 自动答题助手的本地词库；答对后会自动追加未收录生词。");
                def.put("words", new JSONArray());
                return def;
            }
            String raw = readUtf8(wordFile).trim();
            JSONObject data;
            if (raw.startsWith("[")) {
                data = new JSONObject();
                data.put("name", "本地单词库");
                data.put("version", 1);
                data.put("description", "E听说单词PK 自动积累词库");
                data.put("words", new JSONArray(raw));
            } else {
                data = new JSONObject(raw);
            }
            if (!data.has("words") || !(data.opt("words") instanceof JSONArray)) data.put("words", new JSONArray());
            if (!data.has("name")) data.put("name", "本地单词库");
            if (!data.has("description")) data.put("description", "E听说单词PK 自动积累词库");
            return data;
        } catch (Exception e) {
            AppLog.w(TAG, "本地词库解析失败，已跳过本次自动收录（避免覆盖原文件）：" + e);
            return null;
        }
    }

    private boolean saveWordBankData(JSONObject data) {
        File tmp = new File(wordFile.getPath() + ".tmp");
        File bak = new File(wordFile.getPath() + ".bak");
        try {
            File dir = wordFile.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            if (!wordFile.exists() && bak.exists()) bak.renameTo(wordFile);
            writeUtf8(tmp, data.toString(2));
            JSONObject check = new JSONObject(readUtf8(tmp));
            if (!(check.opt("words") instanceof JSONArray)) throw new Exception("临时词库校验失败");
            if (tmp.renameTo(wordFile)) {
                if (bak.exists()) bak.delete();
                return true;
            }
            if (wordFile.exists()) {
                if (bak.exists()) bak.delete();
                if (!wordFile.renameTo(bak)) throw new Exception("无法备份原词库");
            }
            if (tmp.renameTo(wordFile)) {
                if (bak.exists()) bak.delete();
                return true;
            }
            if (bak.exists()) {
                if (wordFile.exists()) wordFile.delete();
                bak.renameTo(wordFile);
            }
            AppLog.w(TAG, "词库替换失败，已保留原词库：" + wordFile.getAbsolutePath());
        } catch (Exception e) {
            AppLog.w(TAG, "词库临时文件写入失败：" + e);
            try {
                if (bak.exists() && !wordFile.exists()) bak.renameTo(wordFile);
            } catch (Exception ignored) {}
        }
        try { if (tmp.exists()) tmp.delete(); } catch (Exception ignored) {}
        return false;
    }

    public synchronized boolean learn(String prompt, String optionRaw, String why) {
        try {
            String p = normText(prompt);
            String key = normalizeWord(p);
            if (p.isEmpty() || key.isEmpty()) return false;
            if (hasExactLocalWord(p)) return false;
            ParsedOption parsed = parseOption(optionRaw == null ? "" : optionRaw);
            String gloss = normText(parsed.gloss);
            if (gloss.isEmpty()) return false;
            JSONObject item = new JSONObject();
            item.put("word", p);
            item.put("phonetic", "");
            JSONArray posArr = new JSONArray();
            for (String pos : parsed.pos) posArr.put(pos);
            item.put("pos", posArr);
            JSONArray meaningsArr = new JSONArray();
            meaningsArr.put(gloss);
            item.put("meanings", meaningsArr);
            item.put("aliases", new JSONArray());
            if (parsed.pos.isEmpty() && PROPER_WORD.matcher(p).matches()) item.put("proper", true);
            Entry entry = makeEntry(item);
            if (entry == null) return false;

            JSONObject data = readWordBankData();
            if (data == null) return false;
            JSONArray words = data.optJSONArray("words");
            if (words == null) {
                words = new JSONArray();
                data.put("words", words);
            }
            for (int i = 0; i < words.length(); i++) {
                JSONObject w = words.optJSONObject(i);
                if (w == null) continue;
                boolean dup = normalizeWord(w.optString("word", "")).equals(key);
                JSONArray aliases = w.optJSONArray("aliases");
                if (!dup && aliases != null) {
                    for (int j = 0; j < aliases.length(); j++) {
                        if (normalizeWord(aliases.optString(j, "")).equals(key)) { dup = true; break; }
                    }
                }
                if (dup) {
                    Entry existing = makeEntry(w);
                    if (existing != null) addEntry(existing);
                    return false;
                }
            }
            words.put(item);
            data.put("version", data.optInt("version", 1) + 1);
            if (!saveWordBankData(data)) return false;
            addEntry(entry);
            AppLog.i(TAG, "已自动收录生词「" + p + "」→ " + (parsed.pos.isEmpty() ? "" : join(parsed.pos, "/") + ". ") + gloss + "（" + (why == null ? "答对" : why) + "）");
            return true;
        } catch (Exception e) {
            AppLog.w(TAG, "自动收录生词失败（已忽略）：" + e);
            return false;
        }
    }

    public static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(list.get(i));
        }
        return sb.toString();
    }
}
