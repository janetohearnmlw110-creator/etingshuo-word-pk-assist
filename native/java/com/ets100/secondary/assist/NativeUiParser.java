package com.ets100.secondary.assist;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Rust UI dump 解析器的 JNI 桥接。动态库不可用或数据异常时返回 null，
 * 由 {@link UiDumpParser} 回退到原始 Java 解析路径。
 */
final class NativeUiParser {
    private static final int MAGIC = 0x314B5057; // "WPK1" little-endian
    private static final int MAX_NODES = 100000;
    private static final boolean AVAILABLE;

    static {
        boolean loaded = false;
        try {
            System.loadLibrary("wordpk_core");
            loaded = true;
        } catch (Throwable ignored) {
        }
        AVAILABLE = loaded;
    }

    private NativeUiParser() {}

    private static native byte[] parseUiDump(String xml);

    static AssistService.ScreenInfo parse(String xml) {
        if (!AVAILABLE) return null;
        final byte[] data;
        try {
            data = parseUiDump(xml);
        } catch (Throwable ignored) {
            return null;
        }
        if (data == null || data.length < 8) return null;

        try {
            ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            if (buffer.getInt() != MAGIC) return null;
            int count = buffer.getInt();
            if (count < 0 || count > MAX_NODES) return null;

            List<AssistService.ScreenNode> nodes = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                if (buffer.remaining() < 17) return null;
                int left = buffer.getInt();
                int top = buffer.getInt();
                int right = buffer.getInt();
                int bottom = buffer.getInt();
                boolean clickable = buffer.get() != 0;
                String text = readString(buffer);
                String resourceId = readString(buffer);
                String desc = readString(buffer);
                if (text == null || resourceId == null || desc == null) return null;

                AssistService.ScreenNode node = new AssistService.ScreenNode();
                node.node = null;
                node.text = text;
                node.bounds = new android.graphics.Rect(left, top, right, bottom);
                node.cx = (left + right) / 2;
                node.cy = (top + bottom) / 2;
                node.clickable = clickable;
                node.clickBounds = new android.graphics.Rect(node.bounds);
                node.resourceId = resourceId;
                node.desc = desc;
                nodes.add(node);
            }
            if (buffer.hasRemaining()) return null;

            AssistService.ScreenInfo screen = new AssistService.ScreenInfo();
            screen.nodes = nodes;
            return screen;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String readString(ByteBuffer buffer) {
        if (buffer.remaining() < 4) return null;
        int length = buffer.getInt();
        if (length < 0 || length > buffer.remaining()) return null;
        int offset = buffer.arrayOffset() + buffer.position();
        String value = new String(buffer.array(), offset, length, StandardCharsets.UTF_8);
        buffer.position(buffer.position() + length);
        return value;
    }
}
