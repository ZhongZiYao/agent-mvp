package com.example.mvp.knowledge.chunk.text;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 30：<b>边界感知切分</b>的用例。
 *
 * <p>★ 这套用例针对的是站 29 实测到的病根：PDF 被抽成"视觉行"之后，
 * 一句话被拦腰截断（"…最多可延后 20" / "个自然日，客户…"）。
 * 这里的每一条都在钉「切口不许落在句子中间」。</p>
 */
class TextSplitterTest {

    @Test
    @DisplayName("站30-01：短文本原样返回（不切）")
    void shortTextIsNotSplit() {
        List<String> pieces = TextSplitter.split("退款审核通过后，款项将在 3 个工作日内原路返回。", 300, 50);
        assertEquals(1, pieces.size());
    }

    @Test
    @DisplayName("站30-02：★ 切口落在中文句末（不是按字数硬切）")
    void cutFallsOnChineseSentenceEnd() {
        String text = "第一句话讲的是退款到账时间。第二句话讲的是退货时限要求。"
                + "第三句话讲的是运费险的赔付条件。第四句话讲的是换货的流程要求。";
        List<String> pieces = TextSplitter.split(text, 40, 20);
        assertTrue(pieces.size() > 1, "应当被切开");
        for (String piece : pieces) {
            String trimmed = piece.strip();
            assertTrue(trimmed.endsWith("。") || trimmed.endsWith("）"),
                    "每一片都应当以句末标点收尾（不许腰斩句子）：[" + trimmed + "]");
        }
    }

    @Test
    @DisplayName("站30-03：★ 中文软换行被合并（商\\n保通 → 商保通）")
    void cjkSoftLineBreakIsMerged() {
        String text = "定制家具因生产排期导\n致的延期，交付时间最多可延后 20 个自然日。";
        String normalized = TextSplitter.normalize(text);
        assertFalse(normalized.contains("\n"), "中文词中间的软换行应当被合并：" + normalized);
        assertTrue(normalized.contains("导致的延期"), "合并后句子要完整：" + normalized);
    }

    @Test
    @DisplayName("站30-04：★ 跨空行不合并（空行是段落分隔）")
    void blankLineIsNotMerged() {
        String text = "第一段。\n\n第二段。";
        String normalized = TextSplitter.normalize(text);
        assertTrue(normalized.contains("\n\n"), "空行必须保留（它就是段落边界）：" + normalized);
    }

    @Test
    @DisplayName("站30-05：★ 被换行拆开的 URL 被修复")
    void brokenUrlIsRepaired() {
        // ★ 切点后紧跟 '/' 才是「URL 被换行拆开」（ragent 的判定规则）
        String text = "详见 https://example.com/policy\n/doc 页面上的说明。";
        String normalized = TextSplitter.normalize(text);
        assertTrue(normalized.contains("https://example.com/policy/doc"),
                "URL 的软换行应当被修复：" + normalized);
        assertFalse(normalized.contains("policy\n/doc"), "不该再留着断行：" + normalized);
    }

    @Test
    @DisplayName("站30-06：重叠生效（相邻片有交集，便于跨片命中）")
    void overlapWorks() {
        String text = "退款到账需要三到五个工作日。退货时限是签收后的七天。"
                + "运费险在订单支付后三十天内有效。换货需要商家同意后寄回。";
        List<String> pieces = TextSplitter.split(text, 30, 10);
        assertTrue(pieces.size() > 1, "应当被切开");
        String first = pieces.get(0);
        String second = pieces.get(1);
        String tail = first.substring(Math.max(0, first.length() - 10)).strip();
        assertTrue(second.startsWith(tail.substring(0, Math.min(5, tail.length())))
                        || tail.isEmpty(),
                "第二片应当以第一片的尾部起头（重叠生效）：[" + tail + "] / [" + second + "]");
    }

    @Test
    @DisplayName("站30-07：★ 空文本返回空列表")
    void emptyTextYieldsNoPieces() {
        assertTrue(TextSplitter.split("", 100, 10).isEmpty());
        assertTrue(TextSplitter.split(null, 100, 10).isEmpty());
    }
}
