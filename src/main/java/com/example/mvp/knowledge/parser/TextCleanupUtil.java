package com.example.mvp.knowledge.parser;

/**
 * ★ 站 30：<b>文本规范化</b>（解析完、切片前的最后一次清洗）。
 *
 * <p>★ 参照 ragent 的
 * {@code rag/src/main/java/com/nageoffer/ai/ragent/core/parser/TextCleanupUtil.java}
 * —— 逻辑逐字照搬：剥 BOM → 去行尾空格与制表符 → 连续三个以上空行压成两个 → 去首尾空白。</p>
 *
 * <h3>为什么解析完还要洗一遍</h3>
 * <p>Tika / commonmark 抽出来的文本里常带 BOM、行尾空白、连着三个以上的空行 ——
 * 它们<b>不改变语义</b>，但会让「按空行分段」的分段数忽多忽少：
 * 同一份文档两次解析切出的块数不一样 ⇒ 入库不可复现、回归测试没法断言。</p>
 */
public final class TextCleanupUtil {

    private TextCleanupUtil() {
    }

    /**
     * 依次剥 BOM、去行尾空格与制表符、连续三个以上空行压成两个、去首尾空白。
     *
     * @param text 原始文本（可为 null）
     * @return 清洗后的文本（null ⇒ 空串）
     */
    public static String cleanup(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text
                .replace("\uFEFF", "")
                .replaceAll("[ \\t]+\n", "\n")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
    }
}
