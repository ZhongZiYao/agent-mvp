package com.example.mvp.agent.memory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ★ 站 32 阶段二：<b>编辑计划</b> —— 把「裁决结果」变成「对记忆表的具体改动」。
 *
 * <p>形状对齐参考实现的 {@code AgentMemoryEdit}（{@code plan} 方法逐条对应）。</p>
 *
 * <h3>★ 为什么要有「计划」这一步</h3>
 * <p>裁决器输出的是<b>意图</b>（「要新增/改写/删除哪条」），
 * 而落库要的是<b>动作</b>（删哪些行、改哪些行、插哪些行）。
 * 中间这层负责三件事：</p>
 * <ol>
 *   <li><b>判重</b> —— 模型说「新增 X」，但 X 已经在记忆里了 ⇒ 不重复写；</li>
 *   <li><b>防重复指向</b> —— 同一条记忆被同批裁决指向两次 ⇒ 直接判非法（fail-closed），
 *       因为「先删后改」还是「先改后删」是有歧义的；</li>
 *   <li><b>容量控制</b> —— 记忆块有字符上限，装不下就<b>先淘汰最早的</b>，
 *       淘汰完还装不下 ⇒ 整批拒绝（而不是塞进去一个超限的块）。</li>
 * </ol>
 */
public record LongTermMemoryEdit(
        List<String> deleteIds,
        List<Update> updates,
        List<Addition> additions,
        List<String> changes,
        boolean clearAll) {

    /** 改写一条已有记忆。 */
    public record Update(String id, String content,
                         String sourceMessageId, java.time.LocalDateTime expressedAt) {
    }

    /** 新增一条记忆。 */
    public record Addition(String content,
                           String sourceMessageId, java.time.LocalDateTime expressedAt) {
    }

    /**
     * 容量装不下。
     *
     * <p>★ 为什么不「截断记忆」而是「拒绝整批」：
     * 截断会让记忆块变成半截列表，模型可能把半截当完整 ⇒ 宁可这批不记，
     * 下一批再记（内容少了，总量更可能装得下）。</p>
     */
    public static class CapacityException extends RuntimeException {
        private final int projectedChars;
        private final int maxChars;

        public CapacityException(int projectedChars, int maxChars) {
            super("长期记忆容量装不下本批新内容，渲染字符: " + projectedChars + "，上限: " + maxChars);
            this.projectedChars = projectedChars;
            this.maxChars = maxChars;
        }

        public int projectedChars() {
            return projectedChars;
        }

        public int maxChars() {
            return maxChars;
        }
    }

    /**
     * 把裁决结果翻译成编辑计划。
     *
     * @param active    当前有效记忆（按写入顺序）
     * @param decisions 裁决动作
     * @param maxChars  记忆块的字符上限（按<b>渲染后</b>算）
     * @return 编辑计划
     * @throws CapacityException 淘汰完最早的条目后仍装不下
     */
    public static LongTermMemoryEdit plan(List<LongTermMemoryItem> active,
                                          List<LongTermMemoryDecision> decisions,
                                          int maxChars) {
        Map<String, LongTermMemoryItem> untouched = new LinkedHashMap<>();
        for (LongTermMemoryItem item : active) {
            untouched.put(item.id(), item);
        }
        Set<String> targeted = new HashSet<>();
        List<String> deleteIds = new ArrayList<>();
        List<Update> updates = new ArrayList<>();
        List<Addition> additions = new ArrayList<>();
        List<String> changes = new ArrayList<>();
        boolean clearAll = false;

        for (LongTermMemoryDecision decision : decisions) {
            switch (decision.action()) {
                case ADD -> additions.add(new Addition(decision.content(),
                        decision.sourceMessageId(), decision.expressedAt()));
                case UPDATE -> {
                    LongTermMemoryItem old = requireTarget(untouched, targeted, decision.targetId());
                    String content = decision.content();
                    // 内容没变 ⇒ 不算一次修改（免得白写一行、还改了 create_time）
                    if (content.equals(old.content())) {
                        continue;
                    }
                    untouched.remove(old.id());
                    updates.add(new Update(old.id(), content,
                            decision.sourceMessageId(), decision.expressedAt()));
                    changes.add("修改：" + old.content() + " → " + content);
                }
                case DELETE -> {
                    LongTermMemoryItem old = requireTarget(untouched, targeted, decision.targetId());
                    untouched.remove(old.id());
                    deleteIds.add(old.id());
                    changes.add("删除：" + old.content());
                }
                case CLEAR -> {
                    // ★ 用户明确要求清空全部记忆 ⇒ 整批作废（清空由提交层执行）
                    clearAll = true;
                    changes.add("清空：该用户的全部长期记忆");
                }
            }
        }

        // ★ 判重要对照「这批之后仍然有效的条目」：
        //   没改动的旧条目 + 改写后的结果 + 这批已经收下的新增。
        //   被删掉或改走的旧条目不算。
        List<LongTermMemoryItem> kept = new ArrayList<>(untouched.values());
        for (Update update : updates) {
            kept.add(new LongTermMemoryItem(update.id(), update.content(),
                    LongTermMemoryItem.SOURCE_BACKGROUND, update.sourceMessageId(), update.expressedAt()));
        }
        List<Addition> newAdditions = new ArrayList<>();
        for (Addition addition : additions) {
            // ★ 站 32 阶段八：归一化后比较 ⇒「同一件事换个说法」不重复写。
            //   实测重复的根因：同一轮对话里，【工具写】与【后台裁决写】各写了一条
            //   （「不接受电话催收」+「我不接受电话催收」）⇒ 两条路都走这个编辑计划，
            //   所以判重放在这里就能同时挡住两条路。
            boolean duplicate = kept.stream().anyMatch(item -> sameFact(item.content(), addition.content()));
            if (duplicate) {
                continue;
            }
            newAdditions.add(addition);
            kept.add(new LongTermMemoryItem(null, addition.content(),
                    LongTermMemoryItem.SOURCE_BACKGROUND, addition.sourceMessageId(), addition.expressedAt()));
            changes.add("新增：" + addition.content());
        }

        // ★ 容量：只淘汰「这批没有改动」的条目，按写入顺序最早的先走。
        //   原行改写不参与淘汰（改写不新增占用）。
        List<String> written = new ArrayList<>();
        for (Update update : updates) {
            written.add(update.content());
        }
        for (Addition addition : newAdditions) {
            written.add(addition.content());
        }
        int chars = renderedChars(untouched, written);
        for (LongTermMemoryItem oldest : new ArrayList<>(untouched.values())) {
            if (chars <= maxChars) {
                break;
            }
            untouched.remove(oldest.id());
            deleteIds.add(oldest.id());
            changes.add("容量已满，移除最早的一条：" + oldest.content());
            chars = renderedChars(untouched, written);
        }
        if (chars > maxChars) {
            throw new CapacityException(chars, maxChars);
        }
        return new LongTermMemoryEdit(deleteIds, updates, newAdditions, changes, clearAll);
    }

    /** 这批没有任何改动。 */
    public boolean isEmpty() {
        return deleteIds.isEmpty() && updates.isEmpty() && additions.isEmpty() && !clearAll;
    }

    /**
     * 裁决指向的条目必须存在，且同批不能被指向两次。
     *
     * @throws IllegalStateException 指向不存在的条目，或同批重复指向
     */
    private static LongTermMemoryItem requireTarget(Map<String, LongTermMemoryItem> untouched,
                                                    Set<String> targeted, String targetId) {
        LongTermMemoryItem target = targetId == null ? null : untouched.get(targetId);
        if (target == null || !targeted.add(targetId)) {
            throw new IllegalStateException(
                    "长期记忆决策指向的条目不在当前有效记忆里，或同批被重复指向: " + targetId);
        }
        return target;
    }

    /**
     * ★ 归一化：去标点/空白 + 去掉开头的主语与「记住」类动词。
     *
     * <p>「我不接受电话催收」⇒「不接受电话催收」；
     * 「记住，我只要电子发票」⇒「我只要电子发票」（去掉了「记住」）。</p>
     *
     * <p>⚠️ <b>刻意不去掉「不」这类否定词</b> ——
     * 「接受电话催收」与「不接受电话催收」是<b>两件相反的事</b>，
     * 去掉否定词会把它们判成同一条 ⇒ 那才是真错误。</p>
     */
    private static String normalize(String content) {
        if (content == null) {
            return "";
        }
        String text = content.replaceAll("[\\s，。？！、,.?!；;：:「」『』\"'（）()【】\\[\\]、…—~～]", "");
        // ★ 站 32 阶段十：前缀要【反复剥】。
        //   实测（把归一化真跑一遍才发现）：「请帮我记一下我住杭州」这种组合，
        //   单次剥只剥掉「请」⇒ 剩下「帮我记一下我住杭州」⇒ 和「我住杭州」判不成同一条 ⇒ 会写两遍。
        //   ⇒ 循环剥，剥到不再变化为止（最多 3 轮，够覆盖「请+帮我+记一下+我」）。
        for (int round = 0; round < 3; round++) {
            String stripped = text.replaceFirst("^(请|帮我|麻烦你|你)?(记住|记一下|记下)?(我|本人|咱|咱们)?", "");
            if (stripped.equals(text)) {
                break;
            }
            text = stripped;
        }
        return text;
    }

    /** 归一化后是否同一件事。 */
    private static boolean sameFact(String a, String b) {
        String left = normalize(a);
        String right = normalize(b);
        return !left.isEmpty() && left.equals(right);
    }

    /** 渲染后的字符数（真正占上下文的那一坨）。 */
    private static int renderedChars(Map<String, LongTermMemoryItem> untouched, List<String> written) {
        List<String> contents = new ArrayList<>();
        untouched.values().forEach(item -> contents.add(item.content()));
        contents.addAll(written);
        return LongTermMemoryBlock.render(contents).length();
    }
}
