package com.example.mvp.agent.middleware;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ★ 站 58：<b>出处标注剥离器</b> —— 把模型写在正文里的「（来源：X）」这类元信息拿掉。
 *
 * <h3>为什么要有它</h3>
 * <p>口径（用户定的）：<b>答复给用户看的是答案，不是出处</b> ——
 * 「退款/kb-refund-arrival.md」这种文件路径对客服用户没有意义；
 * 出处由系统记进 {@code cs_message.answer_evidence}，需要时在后台看。</p>
 *
 * <p>★ <b>必须两条出口口径一致</b>：同步出口看最终答复、流式出口看分片增量。
 * 只在最终答复里剥 ⇒ 流式用户仍看得到、落库与审计又是剥过的 ⇒
 * 「审计 == 用户所见」这条契约就断了（站 14 钉过的那条）。</p>
 *
 * <h3>流式为什么不能「逐片正则替换」</h3>
 * <p>标注会被切在两个分片之间（「（来源：退款/kb-」+「refund-arrival.md）」），
 * 逐片匹配必然漏 ⇒ 这里用<b>尾部保持</b>：</p>
 * <ol>
 *   <li>缓冲区里出现「可能是出处标注的左括号」⇒ <b>按住不放</b>，等它闭合；</li>
 *   <li>闭合了 ⇒ 整条剥掉，继续看后面；</li>
 *   <li>确认不是出处标注 ⇒ 放行（含那个左括号），后面照常流。</li>
 * </ol>
 * <p>按住的长度 = 一个括号的长度 ⇒ 对流式延迟的影响可以忽略。</p>
 */
final class AttributionStripper {

    /**
     * 出处标注的<b>词根</b>：括号里以它开头 ⇒ 认定这是一条出处标注。
     *
     * <p>「参考来源」是我们自己以前追加的那种（站 54），模型也可能自己写；
     * 「依据」允许中间带几个字（「（依据平台政策：X）」）。</p>
     */
    private static final List<String> STEMS = List.of("参考来源", "来源", "出处", "依据");

    /** 「依据」后面允许夹的字数（「（依据平台政策：X）」 ⇒ 4 个字）。 */
    private static final int MAX_MIDDLE = 8;

    /** 整段剥离用的正则（与流式判定同一套语义）。 */
    private static final Pattern ATTRIBUTION = Pattern.compile(
            "[（(]\\s*(?:(?:参考来源|来源|出处)|依据[^）)]{0,8})\\s*[:：][^）)]*[）)]");

    /** 未闭合的正文（尾部保持）。 */
    private final StringBuilder pending = new StringBuilder();

    /**
     * 整段剥离 —— 同步出口与最终答复用这一条。
     *
     * @return 剥掉出处标注后的正文；没有则原样返回
     */
    static String strip(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        Matcher matcher = ATTRIBUTION.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int last = 0;
        do {
            out.append(text, last, matcher.start());
            last = matcher.end();
        } while (matcher.find());
        out.append(text, last, text.length());
        return out.toString();
    }

    /**
     * 剥离器本体（每个文本块一份）。
     */
    static final class Stream {

        private final StringBuilder pending = new StringBuilder();

        /**
         * 喂入一段增量，返回本次可以放行的文本。
         *
         * @param delta 本段正文
         * @return 可放行的文本（可能为空串 ⇒ 本段全部被按住）
         */
        String accept(String delta) {
            if (delta != null && !delta.isEmpty()) {
                pending.append(delta);
            }
            StringBuilder out = new StringBuilder();
            while (true) {
                int open = lastOpenBracket(pending);
                if (open < 0) {
                    out.append(pending);
                    pending.setLength(0);
                    break;
                }
                String tail = pending.substring(open);
                if (!isAttribution(tail)) {
                    // 确定不是出处标注 ⇒ 连左括号一起放行，后面的正文照常流
                    out.append(pending, 0, open + 1);
                    pending.delete(0, open + 1);
                    break;
                }
                int close = findClose(tail);
                if (close < 0) {
                    // 还没闭合 ⇒ 整段按住，等下一片
                    break;
                }
                // 闭合了 ⇒ 整条剥掉，继续看后面还有没有
                pending.delete(open, open + close + 1);
            }
            return out.toString();
        }

        /**
         * 流末：把剩下的放行。
         *
         * <p>⚠️ 还没闭合的出处标注（模型写了一半就停了）⇒ <b>整条丢掉</b>：
         * 它是元信息，留着比留着半截更糟。</p>
         */
        String flush() {
            if (pending.length() == 0) {
                return "";
            }
            String tail = pending.toString();
            pending.setLength(0);
            int open = lastOpenBracket(new StringBuilder(tail));
            if (open >= 0 && isAttribution(tail.substring(open))) {
                // 未闭合的出处标注 ⇒ 丢掉它（含左括号），其余放行
                return tail.substring(0, open);
            }
            return tail;
        }

        /** 缓冲区里最后一个左括号的位置；没有则 -1。 */
        private static int lastOpenBracket(CharSequence text) {
            for (int i = text.length() - 1; i >= 0; i--) {
                char c = text.charAt(i);
                if (c == '（' || c == '(') {
                    return i;
                }
            }
            return -1;
        }

        /** 括号里的闭合符位置；没闭合则 -1。 */
        private static int findClose(String tail) {
            int full = tail.indexOf('）');
            int half = tail.indexOf(')');
            if (full < 0) {
                return half;
            }
            if (half < 0) {
                return full;
            }
            return Math.min(full, half);
        }

        /**
         * 这段尾巴<b>是不是</b>（或可能是）一条出处标注。
         *
         * <p>「可能」很重要：词根还没写完（「（来」「（依据平」）也要按住 ——
         * 下一片可能就把它补成一条标注。</p>
         */
        static boolean isAttribution(String tail) {
            if (tail == null || tail.isEmpty()) {
                return false;
            }
            char bracket = tail.charAt(0);
            if (bracket != '（' && bracket != '(') {
                return false;
            }
            String rest = tail.substring(1).stripLeading();
            for (String stem : STEMS) {
                if (rest.startsWith(stem)) {
                    return followsStem(stem, rest.substring(stem.length()));
                }
                if (stem.startsWith(rest)) {
                    // 词根还没写完 ⇒ 可能是 ⇒ 继续按住
                    return true;
                }
            }
            return false;
        }

        /** 词根后面是不是「冒号 + 内容」或「还没到冒号」。 */
        private static boolean followsStem(String stem, String after) {
            String trimmed = after.stripLeading();
            if (trimmed.isEmpty()) {
                return true;   // 还没写到冒号 ⇒ 可能
            }
            if ("依据".equals(stem)) {
                int colon = indexOfColon(trimmed);
                if (colon < 0) {
                    // 「（依据平台政策」还没到冒号 ⇒ 先按住；但中间最多夹 8 个字
                    return trimmed.length() <= MAX_MIDDLE;
                }
                return colon <= MAX_MIDDLE;
            }
            return trimmed.charAt(0) == '：' || trimmed.charAt(0) == ':';
        }

        private static int indexOfColon(String text) {
            int full = text.indexOf('：');
            int half = text.indexOf(':');
            if (full < 0) {
                return half;
            }
            if (half < 0) {
                return full;
            }
            return Math.min(full, half);
        }
    }

    /** 供测试用：把一段正文切成两片（模拟跨片）。 */
    static List<String> splitInHalf(String text) {
        List<String> parts = new ArrayList<>();
        int mid = text.length() / 2;
        parts.add(text.substring(0, mid));
        parts.add(text.substring(mid));
        return parts;
    }
}
