package com.ets100.secondary.assist;

import android.graphics.Rect;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 `uiautomator dump` 生成的 XML，供 Shizuku / 无线调试模式复用同一套界面识别逻辑。
 */
public final class UiDumpParser {
    private static final String TARGET_PKG = "com.ets100.secondary";
    private static final Pattern BOUNDS = Pattern.compile("\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]");

    private UiDumpParser() {}

    public static AssistService.ScreenInfo parse(String xml) {
        if (xml == null || xml.trim().isEmpty()) return new AssistService.ScreenInfo();
        AssistService.ScreenInfo nativeScreen = NativeUiParser.parse(xml);
        if (nativeScreen != null) return nativeScreen;
        return parseJava(xml);
    }

    private static AssistService.ScreenInfo parseJava(String xml) {
        AssistService.ScreenInfo screen = new AssistService.ScreenInfo();
        if (xml == null || xml.trim().isEmpty()) return screen;
        List<AssistService.ScreenNode> nodes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            XmlPullParser parser = XmlPullParserFactory.newInstance().newPullParser();
            parser.setInput(new StringReader(xml));
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && "node".equals(parser.getName())) {
                    String pkg = parser.getAttributeValue(null, "package");
                    String text = parser.getAttributeValue(null, "text");
                    String boundsStr = parser.getAttributeValue(null, "bounds");
                    if (pkg != null && pkg.equals(TARGET_PKG) && text != null) {
                        String t = WordBank.normText(text);
                        String rid0 = parser.getAttributeValue(null, "resource-id");
                        String desc0 = parser.getAttributeValue(null, "content-desc");
                        // 无文本图标关闭按钮（仅 desc 或 resource-id 含 close）也要收集
                        boolean keep = !t.isEmpty()
                                || (desc0 != null && !desc0.isEmpty())
                                || (rid0 != null && rid0.toLowerCase(Locale.ROOT).contains("close"));
                        if (keep && boundsStr != null) {
                            Matcher m = BOUNDS.matcher(boundsStr);
                            if (m.matches()) {
                                int l = Integer.parseInt(m.group(1));
                                int top = Integer.parseInt(m.group(2));
                                int r = Integer.parseInt(m.group(3));
                                int b = Integer.parseInt(m.group(4));
                                if (r > l && b > top) {
                                    String key = t + "@" + l + "," + top + "," + r + "," + b;
                                    if (seen.add(key)) {
                                        AssistService.ScreenNode n = new AssistService.ScreenNode();
                                        n.node = null;
                                        n.text = t;
                                        n.bounds = new Rect(l, top, r, b);
                                        n.cx = (l + r) / 2;
                                        n.cy = (top + b) / 2;
                                        String click = parser.getAttributeValue(null, "clickable");
                                        n.clickable = "true".equalsIgnoreCase(click);
                                        n.clickBounds = new Rect(n.bounds);
                                        n.resourceId = rid0 == null ? "" : rid0;
                                        n.desc = desc0 == null ? "" : desc0;
                                        nodes.add(n);
                                    }
                                }
                            }
                        }
                    }
                }
                event = parser.next();
            }
        } catch (Throwable e) {
            return screen;
        }
        Collections.sort(nodes, new Comparator<AssistService.ScreenNode>() {
            @Override public int compare(AssistService.ScreenNode a, AssistService.ScreenNode b) {
                if (a.bounds.top != b.bounds.top) return a.bounds.top - b.bounds.top;
                return a.bounds.left - b.bounds.left;
            }
        });
        screen.nodes = nodes;
        return screen;
    }
}
