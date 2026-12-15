package com.example.mvp.agent.sensitive;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * ★ 站 55：<b>敏感词匹配器</b> —— 词表扫描 + 整段打码 + 流式「安全前缀」计算。
 *
 * <p><b>为什么单独一个类</b>：中间件只该管「什么时候拦、拦成什么样」，
 * 「怎么匹配、怎么算安全前缀」是纯函数逻辑 —— 拆出来才能<b>不依赖中间件链</b>直接测，
 * 也避免两处实现漂移（customer_work 那边就因为滑窗逻辑写了两份而漂过）。</p>
 *
 * <h3>⚠️ 关键不变量：<b>掩码必须等长</b></h3>
 * <p>命中一个词时把它逐字换成 {@code *}，<b>长度不变</b>。原因与
 * {@code RedactionMiddleware} 完全一样：流式路径靠「原文的第 N 个字符 = 掩码后的第 N 个字符」
 * 才能安全地按位置切分放行点。掩码一旦改变长度，切分点就错位了 ——
 * 被切开的词会有一半以明文出网。</p>
 *
 * <h3>流式「安全前缀」：只保留「还可能是某个词的前缀」的尾巴</h3>
 * <p>逐片扫描会稳定地漏掉被切在两个分片之间的词（「加微」+「信」）。
 * 正确做法是：把缓冲区里<b>确定不可能再拼成任何词</b>的前半段放行，
 * 只留下<b>仍是某个词前缀</b>的尾巴等下一片。</p>
 * <p>这里用<b>精确前缀</b>而不是固定窗口（脱敏件用的是固定 16 字符）：
 * 尾巴长度 = 最长的「既是缓冲区后缀、又是某个词前缀」的长度 ——
 * 正常文本通常<b>一个字都不用留</b>，所以流式延迟几乎为零，
 * 而脱敏件那种固定窗口会让每个答复都晚 16 个字才动。</p>
 */
public class SensitiveWordMatcher {

    /** 处置档位：BLOCK = 整条拦下；MASK = 打码放行。 */
    public enum Action {
        BLOCK, MASK
    }

    /** 一次命中：词面 + 档位 + 在原文里的位置。 */
    public record Hit(String word, Action action, int start, int end) {
    }

    /** 扫描结果：整体处置档位 + 全部命中。 */
    public record Result(Action decision, List<Hit> hits) {

        public boolean hasHit() {
            return decision != null;
        }

        public boolean blocked() {
            return decision == Action.BLOCK;
        }

        public boolean masked() {
            return decision == Action.MASK;
        }
    }

    /** 词表里的一条：词面 + 档位。 */
    private record Entry(String word, Action action) {
    }

    /** 掩码字符：逐字替换 ⇒ 掩码后长度不变。 */
    private static final char MASK_CHAR = '*';

    private final List<Entry> entries;

    public SensitiveWordMatcher(List<String> blockWords, List<String> maskWords) {
        List<Entry> list = new ArrayList<>();
        addEntries(list, blockWords, Action.BLOCK);
        addEntries(list, maskWords, Action.MASK);
        // 长词优先：命中时优先吃掉更长的那个（"转账到" 优先于 "转账"）
        list.sort(Comparator.comparingInt((Entry e) -> e.word().length()).reversed());
        this.entries = List.copyOf(list);
    }

    private static void addEntries(List<Entry> target, List<String> words, Action action) {
        if (words == null) {
            return;
        }
        for (String word : words) {
            if (word == null || word.isBlank()) {
                continue;
            }
            String trimmed = word.trim();
            // 同一档位里去重，避免一个词配两次导致计数翻倍
            boolean duplicated = target.stream()
                    .anyMatch(e -> e.action() == action && e.word().equals(trimmed));
            if (!duplicated) {
                target.add(new Entry(trimmed, action));
            }
        }
    }

    /** 词表是否为空（空词表 ⇒ 本件恒放行）。 */
    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * 扫描一段文本：返回整体处置档位与全部命中。
     *
     * <p><b>档位取「最强命中」而不是「第一个命中」</b>：同一段文本里既有 MASK 词
     * 又有 BLOCK 词时，必须按 BLOCK 处置 —— 否则一条更严重的违规会被一条轻的顶掉。</p>
     */
    public Result scan(String text) {
        if (text == null || text.isEmpty() || entries.isEmpty()) {
            return new Result(null, List.of());
        }
        List<Hit> hits = new ArrayList<>();
        for (Entry entry : entries) {
            int from = 0;
            while (true) {
                int index = text.indexOf(entry.word(), from);
                if (index < 0) {
                    break;
                }
                hits.add(new Hit(entry.word(), entry.action(), index, index + entry.word().length()));
                // 从 index+1 继续（不是 index+len）：允许重叠命中也被看到
                from = index + 1;
            }
        }
        if (hits.isEmpty()) {
            return new Result(null, List.of());
        }
        boolean blocked = hits.stream().anyMatch(hit -> hit.action() == Action.BLOCK);
        return new Result(blocked ? Action.BLOCK : Action.MASK, List.copyOf(hits));
    }

    /**
     * 把 MASK 档的命中逐字打码（<b>等长</b>），返回打码后的文本。
     *
     * <p>BLOCK 档的命中<b>不在这里打码</b>：那一条由调用方整条替换掉，
     * 再打一次码纯属多余动作。</p>
     *
     * <p><b>重叠命中取更长的那个</b>：同一个位置既是长词又是短词的前缀时，
     * 长的更可能是本意（"转账到" 优先于 "转账"）。</p>
     */
    public String mask(String text, List<Hit> hits) {
        if (text == null || text.isEmpty() || hits == null || hits.isEmpty()) {
            return text;
        }
        List<Hit> maskHits = new ArrayList<>();
        for (Hit hit : hits) {
            if (hit.action() == Action.MASK) {
                maskHits.add(hit);
            }
        }
        if (maskHits.isEmpty()) {
            return text;
        }
        maskHits.sort(Comparator.comparingInt(Hit::start)
                .thenComparing(Comparator.comparingInt((Hit h) -> h.end() - h.start()).reversed()));
        char[] chars = text.toCharArray();
        boolean[] covered = new boolean[chars.length];
        for (Hit hit : maskHits) {
            boolean overlap = false;
            for (int i = hit.start(); i < hit.end() && i < chars.length; i++) {
                if (covered[i]) {
                    overlap = true;
                    break;
                }
            }
            if (overlap) {
                continue;
            }
            for (int i = hit.start(); i < hit.end() && i < chars.length; i++) {
                chars[i] = MASK_CHAR;
                covered[i] = true;
            }
        }
        return new String(chars);
    }

    /**
     * 流式安全前缀：缓冲区里<b>必须留下、等下一片再判</b>的尾巴长度。
     *
     * <p>规则：取「既是缓冲区后缀、又是某个词的前缀」的最长长度。
     * 其中「某个词的前缀」分两种：</p>
     * <ol>
     *   <li><b>真前缀</b>（长度 &lt; 词长）：这个词还没拼完，必须留着；</li>
     *   <li><b>整个词</b>：只有当这个词<b>还是另一个更长词的前缀</b>时才留 ——
     *       否则它已经拼完了，可以立即打码放行（留着只是白白延迟）。</li>
     * </ol>
     *
     * <p>为什么必须是「精确前缀」而不是固定窗口：固定窗口（如脱敏件的 16 字符）
     * 会让<b>每一段正常文本</b>都晚 16 个字才出站；精确前缀在绝大多数文本上是 0 ——
     * 既不误伤延迟，又不漏跨片的词。</p>
     */
    public int retainLength(String buffer) {
        if (buffer == null || buffer.isEmpty() || entries.isEmpty()) {
            return 0;
        }
        int best = 0;
        for (Entry entry : entries) {
            String word = entry.word();
            int max = Math.min(word.length(), buffer.length());
            for (int k = max; k >= 1; k--) {
                if (!buffer.endsWith(word.substring(0, k))) {
                    continue;
                }
                if (k < word.length() || isProperPrefixOfLongerWord(word)) {
                    best = Math.max(best, k);
                }
                break;   // 已找到该词最长的匹配前缀，更短的 k 不用再看
            }
        }
        return Math.min(best, buffer.length());
    }

    /** 这个词是不是某个更长词的真前缀。 */
    private boolean isProperPrefixOfLongerWord(String word) {
        for (Entry entry : entries) {
            if (entry.word().length() > word.length() && entry.word().startsWith(word)) {
                return true;
            }
        }
        return false;
    }
}
