package com.ets100.secondary.assist;

import android.graphics.Rect;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 答题匹配引擎：本地词库 → 词形/模糊 → 专名音译 → 在线词典 → 词性推测。
 * 所有歧义场景一律返回 null（跳过本题），不盲点。
 */
public final class AnswerEngine {
    public static final String TAG = WordBank.TAG;

    public static class Option {
        public String raw = "";
        public String text = "";
        public List<String> pos = new ArrayList<>();
        public String gloss = "";
        public List<String> tokens = new ArrayList<>();
        public Object node;
        public Rect bounds;
        public Rect clickBounds;
    }

    public static class Pick {
        public Option option;
        public double gloss;
        public double total;
    }

    public static class Answer {
        public Option option;
        public String reason;
        public double score;
    }

    public static class PosGuess {
        public List<String> pos = new ArrayList<>();
        public String reason = "";
    }

    private static final int ONLINE_TIMEOUT_MS = 800;
    private static final int ONLINE_CONNECT_TIMEOUT_MS = 350;
    private static final int ONLINE_READ_TIMEOUT_MS = 400;
    private static final long ONLINE_FAIL_CACHE_MS = 60000L;
    public static volatile boolean ONLINE_LOOKUP = true;

    private static class CacheEntry {
        boolean ok;
        String text;
        long at;
    }

    private static final Map<String, CacheEntry> ONLINE_CACHE = new HashMap<>();
    private static final ExecutorService ONLINE_EXEC = Executors.newSingleThreadExecutor();

    private static final String[] NAME_INITIALS = {
            "阿艾安亚埃爱奥", "布巴贝比伯博班邦鲍本宾", "克卡查西塞凯科柯库乔夏",
            "德达戴丹多杜迪道唐", "埃艾伊爱厄", "弗法菲费富范方",
            "格加盖乔吉戈高甘古", "海哈亨赫汉霍豪胡", "伊艾因",
            "杰贾詹吉乔朱胡", "克卡凯科柯库肯", "拉莱利莉露卢罗兰林朗里理",
            "米马迈麦梅莫穆曼蒙玛", "纳南内尼诺纽娜", "奥欧",
            "皮帕佩彼普波保", "昆奎琼", "罗拉雷瑞里理鲁露",
            "斯萨桑索苏西塞沙史谢肖", "特塔泰托汤唐蒂提", "尤乌厄",
            "维瓦弗薇凡", "威瓦沃温伍韦王卫", "克泽西赛",
            "亚雅伊扬约尤", "扎泽兹佐祖赞"
    };

    private static final Map<String, String[]> FUNCTION_POS = new HashMap<>();

    static {
        addFunctionPos("pron", "i me my mine myself you your yours yourself he him his himself she her hers herself it its itself we us our ours ourselves they them their theirs themselves this that these those who whom whose which what someone anyone everyone nobody somebody anybody everybody something anything everything nothing each other both all some any none many much few little one");
        addFunctionPos("prep", "in on at to for with from by about under over between behind near of off into onto during before after without through against among around across along until since as");
        addFunctionPos("conj", "and but or so because if when while although though unless whether than");
        addFunctionPos("art", "a an the");
        addFunctionPos("aux", "be am is are was were do does did have has had will would can could may might must should shall");
        addFunctionPos("interj", "hello hi hey oh bye goodbye thanks thank please wow yes no");
        addFunctionPos("adv", "not very too also here there now then always often never sometimes usually already still just only well");
        addFunctionPos("num", "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty thirty forty fifty hundred thousand million first second third");
    }

    private static void addFunctionPos(String pos, String words) {
        String[] posArr = pos.split(" ");
        for (String w : words.split(" ")) if (!w.isEmpty()) FUNCTION_POS.put(w, posArr);
    }

    private static boolean isFunctionWord(String w) {
        return FUNCTION_POS.containsKey(w.toLowerCase(Locale.ROOT));
    }

    // ------------------------------------------------------------------ 评分

    public static double posScore(List<String> entryPos, boolean entryProper, Option opt) {
        boolean hasEntry = entryPos != null && !entryPos.isEmpty();
        boolean hasOpt = opt.pos != null && !opt.pos.isEmpty();
        if (hasEntry && hasOpt) {
            for (String p : entryPos) if (opt.pos.contains(p)) return 6;
            return -5;
        }
        if (hasEntry && !hasOpt) return entryProper ? -8 : 0;
        if (!hasEntry && entryProper) return hasOpt ? -5 : 3;
        return 0;
    }

    public static double glossScore(List<String> entryTokens, List<String> optTokens) {
        if (entryTokens == null || optTokens == null || entryTokens.isEmpty() || optTokens.isEmpty()) return 0;
        double score = 0;
        for (String a : entryTokens) {
            for (String b : optTokens) {
                if (a == null || b == null || a.isEmpty() || b.isEmpty()) continue;
                if (a.equals(b)) {
                    score += 4;
                } else if (a.length() >= 2 && b.length() >= 2 && (a.contains(b) || b.contains(a))) {
                    score += 2;
                }
            }
        }
        String ea = WordBank.join(entryTokens, "");
        String oa = WordBank.join(optTokens, "");
        if (!ea.isEmpty() && !oa.isEmpty() && (ea.contains(oa) || oa.contains(ea))) score += 2;
        Set<Character> seen = new HashSet<>();
        int shared = 0;
        for (int i = 0; i < oa.length(); i++) {
            char ch = oa.charAt(i);
            if (ch < '\u4e00' || ch > '\u9fa5') continue;
            if (!seen.add(ch)) continue;
            if (ea.indexOf(ch) >= 0) shared++;
        }
        score += Math.min(2, shared * 0.5);
        return score;
    }

    public static Pick pickOptionByGloss(List<Option> optList, List<String> entryPos,
                                         List<String> entryTokens, boolean entryProper, double minGloss) {
        Pick best = null;
        Pick second = null;
        for (Option opt : optList) {
            double g = glossScore(entryTokens, opt.tokens);
            double total = g * 10 + posScore(entryPos, entryProper, opt);
            Pick cand = new Pick();
            cand.option = opt;
            cand.gloss = g;
            cand.total = total;
            if (best == null || cand.total > best.total) {
                second = best;
                best = cand;
            } else if (second == null || cand.total > second.total) {
                second = cand;
            }
        }
        if (best != null && best.gloss > minGloss && (second == null || best.total > second.total)) return best;
        return null;
    }

    // ------------------------------------------------------------------ 本地词库匹配

    public static Answer matchByEntry(WordBank.Entry entry, List<Option> options) {
        Pick picked = pickOptionByGloss(options, entry.pos, entry.tokens, entry.proper, 0);
        if (picked == null) return null;
        boolean posMatched = false;
        if (entry.pos != null && !entry.pos.isEmpty() && picked.option.pos != null && !picked.option.pos.isEmpty()) {
            for (String p : entry.pos) {
                if (picked.option.pos.contains(p)) { posMatched = true; break; }
            }
        }
        String why = "本地词库";
        if (posMatched) why += "·词性+释义";
        else if (entry.proper) why += "·专名";
        Answer a = new Answer();
        a.option = picked.option;
        a.reason = why;
        a.score = picked.total;
        return a;
    }

    // ------------------------------------------------------------------ 专名音译

    private static int vowelGroups(String word) {
        String w = word.toLowerCase(Locale.ROOT);
        int groups = 0;
        boolean prev = false;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            boolean v = "aeiouy".indexOf(c) >= 0;
            if (v && !prev) groups++;
            prev = v;
        }
        return groups;
    }

    public static Answer matchByTransliteration(String prompt, List<Option> options) {
        String word = WordBank.normText(prompt);
        if (!word.matches("^[A-Z][a-z'\\-]+(?:\\s+[A-Z][a-z'\\-]+)*$")) return null;
        if (isFunctionWord(word)) return null;
        char initial = Character.toUpperCase(word.charAt(0));
        if (initial < 'A' || initial > 'Z') return null;
        String table = NAME_INITIALS[initial - 'A'];
        int groups = vowelGroups(word);
        Option best = null;
        int bestScore = -1;
        boolean tie = false;
        for (Option opt : options) {
            if (opt.pos != null && !opt.pos.isEmpty()) continue;
            if (!WordBank.isChineseName(opt.gloss)) continue;
            if (opt.gloss.isEmpty() || table.indexOf(opt.gloss.charAt(0)) < 0) continue;
            int sc = 5;
            if (opt.gloss.length() == groups) sc += 1;
            if (sc > bestScore) {
                bestScore = sc;
                best = opt;
                tie = false;
            } else if (sc == bestScore) {
                tie = true;
            }
        }
        if (best != null && !tie && bestScore > 0) {
            Answer a = new Answer();
            a.option = best;
            a.reason = "音译首字对齐(" + initial + "→" + best.gloss.charAt(0) + ")";
            a.score = bestScore;
            return a;
        }
        return null;
    }

    // ------------------------------------------------------------------ 在线词典

    private static String fetchYoudaoExplain(String word) {
        HttpURLConnection conn = null;
        try {
            String url = "https://dict.youdao.com/suggest?num=3&doctype=json&q=" + URLEncoder.encode(word, "UTF-8");
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(ONLINE_CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(ONLINE_READ_TIMEOUT_MS);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36");
            conn.setRequestProperty("Accept", "application/json,text/plain,*/*");
            if (conn.getResponseCode() != 200) return null;
            BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            try {
                while ((line = reader.readLine()) != null) sb.append(line);
            } finally {
                reader.close();
            }
            JSONObject data = new JSONObject(sb.toString());
            JSONObject d = data.optJSONObject("data");
            JSONArray entries = d == null ? null : d.optJSONArray("entries");
            if (entries == null || entries.length() == 0) return null;
            String want = WordBank.normalizeWord(word);
            String fallback = null;
            for (int i = 0; i < entries.length(); i++) {
                JSONObject e = entries.optJSONObject(i);
                if (e == null) continue;
                String ex = e.optString("explain", "");
                ex = ex.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
                if (ex.isEmpty()) continue;
                if (WordBank.normalizeWord(e.optString("entry", "")).equals(want)) return ex;
                if (fallback == null && ex.matches(".*[\\u4e00-\\u9fa5].*")) fallback = ex;
            }
            return fallback;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
        }
    }

    public static void onlineCacheSet(String key, String text, long now) {
        synchronized (ONLINE_CACHE) {
            CacheEntry c = new CacheEntry();
            c.ok = text != null && !text.isEmpty();
            c.text = text;
            c.at = now;
            ONLINE_CACHE.put(key, c);
        }
    }

    public static String onlineCacheGet(String key, long now, boolean[] hit) {
        synchronized (ONLINE_CACHE) {
            CacheEntry c = ONLINE_CACHE.get(key);
            if (c == null) { hit[0] = false; return null; }
            if (c.ok) { hit[0] = true; return c.text; }
            if (now - c.at < ONLINE_FAIL_CACHE_MS) { hit[0] = true; return null; }
            hit[0] = false;
            return null;
        }
    }

    public static String onlineLookup(String word) {
        if (!ONLINE_LOOKUP) return null;
        final String key = WordBank.normalizeWord(word);
        if (key.isEmpty()) return null;
        boolean[] hit = new boolean[1];
        String cached = onlineCacheGet(key, System.currentTimeMillis(), hit);
        if (hit[0]) return cached;
        String text = null;
        try {
            Future<String> f = ONLINE_EXEC.submit(new Callable<String>() {
                @Override public String call() { return fetchYoudaoExplain(key); }
            });
            text = f.get(ONLINE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            Log.d(TAG, "在线词典超时（" + ONLINE_TIMEOUT_MS + "ms）：" + key);
        } catch (Exception e) {
            Log.d(TAG, "在线词典查询失败：" + key + " " + e);
        }
        onlineCacheSet(key, text, System.currentTimeMillis());
        return text;
    }

    public static Answer matchByOnline(String prompt, List<Option> options) {
        if (!ONLINE_LOOKUP) return null;
        String explain = onlineLookup(prompt);
        if (explain == null || explain.isEmpty()) return null;
        WordBank.ParsedOption parsed = WordBank.parseOption(explain);
        List<String> tokens = parsed.tokens != null && !parsed.tokens.isEmpty() ? parsed.tokens : WordBank.glossTokens(explain);
        if (tokens.isEmpty()) return null;
        Pick picked = pickOptionByGloss(options, parsed.pos, tokens, false, 0.9);
        if (picked == null) return null;
        Answer a = new Answer();
        a.option = picked.option;
        a.reason = "在线词典·释义匹配";
        a.score = picked.total;
        return a;
    }

    // ------------------------------------------------------------------ 词性推测

    public static PosGuess inferPos(String word) {
        PosGuess out = new PosGuess();
        String raw = WordBank.normText(word);
        String w = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z'\\-]", "");
        if (w.isEmpty()) return out;
        if (isFunctionWord(w)) {
            out.pos.addAll(java.util.Arrays.asList(FUNCTION_POS.get(w)));
            out.reason = "常用功能词";
            return out;
        }
        if (raw.matches("^[A-Z]{2,5}$")) {
            out.pos.add("abbr");
            out.reason = "缩写";
            return out;
        }
        List<String> list = new ArrayList<>();
        if (w.matches(".*(tion|sion|ment|ness|ity|ance|ence|ship|hood|ism|ist|ure|age|dom|cy)$") && w.length() > 4) add(list, "n");
        if (w.matches(".*(ful|ous|ive|able|ible|al|ic|ical|ish|less|ary|ory|ent|ant)$") && w.length() > 4) add(list, "adj");
        if (w.endsWith("ly") && w.length() > 4) add(list, "adv");
        if (w.matches(".*(ize|ise|ify|ate|fy)$") && w.length() > 4) add(list, "v");
        if (w.matches(".*(er|or)$") && w.length() > 4) add(list, "n");
        if (w.endsWith("ing") && w.length() > 4) { add(list, "v"); add(list, "n"); }
        if (w.endsWith("ed") && w.length() > 3) add(list, "v");
        if (w.endsWith("en") && w.length() > 4) add(list, "v");
        if (!list.isEmpty()) {
            out.pos = list;
            out.reason = "后缀推测";
            return out;
        }
        if (raw.matches("^[A-Z][a-z'\\-]+$")) {
            out.pos.add("name");
            out.reason = "专有名词";
        }
        return out;
    }

    private static void add(List<String> list, String p) {
        if (!list.contains(p)) list.add(p);
    }

    public static Answer guessByPos(String prompt, List<Option> options) {
        PosGuess inf = inferPos(prompt);
        if (inf.pos.isEmpty()) return null;
        if ("name".equals(inf.pos.get(0))) {
            List<Option> names = new ArrayList<>();
            for (Option o : options) {
                if ((o.pos == null || o.pos.isEmpty()) && WordBank.isChineseName(o.gloss)) names.add(o);
            }
            if (names.size() == 1) {
                Answer a = new Answer();
                a.option = names.get(0);
                a.reason = "按词性推测（专有名词）";
                return a;
            }
            return null;
        }
        List<Option> candidates = new ArrayList<>();
        for (Option o : options) {
            boolean hit = false;
            if (o.pos != null) {
                for (String p : inf.pos) if (o.pos.contains(p)) { hit = true; break; }
            }
            if (hit) candidates.add(o);
        }
        if (candidates.isEmpty()) return null;
        if (candidates.size() == 1) {
            Answer a = new Answer();
            a.option = candidates.get(0);
            a.reason = "按词性推测(" + WordBank.join(inf.pos, "/") + "，唯一候选)";
            return a;
        }
        List<Option> exact = new ArrayList<>();
        for (Option o : candidates) {
            boolean allIn = true;
            for (String p : o.pos) {
                if (!inf.pos.contains(p)) { allIn = false; break; }
            }
            if (allIn) exact.add(o);
        }
        if (exact.size() == 1) {
            Answer a = new Answer();
            a.option = exact.get(0);
            a.reason = "按词性推测(" + WordBank.join(inf.pos, "/") + "，唯一完全匹配)";
            return a;
        }
        return null;
    }

    // ------------------------------------------------------------------ 总入口

    public static Answer resolveAnswer(String prompt, List<Option> options, WordBank bank) {
        if (prompt == null || prompt.isEmpty() || options == null || options.size() != 4) return null;
        WordBank.Lookup local = bank.lookupLocal(prompt);
        if (local != null) {
            Answer m = matchByEntry(local.entry, options);
            if (m != null) {
                m.reason = m.reason + "·" + local.how + "(" + local.entry.word + ")";
                return m;
            }
        }
        Answer trans = matchByTransliteration(prompt, options);
        if (trans != null) return trans;
        Answer online = matchByOnline(prompt, options);
        if (online != null) return online;
        return guessByPos(prompt, options);
    }
}
