package com.example.mvp.memory;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ★ 站 32 阶段二：<b>长期记忆条目</b> —— 用户维度的「一条值得记住的事实」。
 *
 * <p>形状对齐 ragent 的 {@code AgentMemoryItem}（{@code agent/memory/}）。
 * 本项目做了一处简化：{@link #id()} 用 <b>String</b>（表主键的字符串形式）而不是 Long ——
 * 因为它要出现在<b>裁决器的输出里</b>（{@code targetId}），
 * 模型给出字符串比给出数字更不容易出错。</p>
 *
 * <h3>★ 站 32 阶段三补：分类标签</h3>
 * <p>为什么需要分类：<b>相关性召回对「身份类」记忆是失灵的</b> ——
 * 「我叫张三」在问「今天天气」时与问题没有任何共同 gram ⇒ 召不回来
 * ⇒ 模型那一轮不知道用户是谁。<br>
 * ⇒ 给记忆打<b>三类</b>标签：</p>
 * <ul>
 *   <li><b>IDENTITY（身份）</b>：关于「用户是谁」的事实 ⇒ <b>无条件注入</b>
 *       （不管问什么，它都成立）；</li>
 *   <li><b>PREFERENCE（偏好）</b>：用户喜欢/不喜欢什么 ⇒ 相关性召回；</li>
 *   <li><b>CONSTRAINT（约束）</b>：用户给的红线（「不要打电话」）⇒ 相关性召回。</li>
 * </ul>
 *
 * @param id              记忆 id（表主键的字符串形式）
 * @param content         记忆正文（<b>一句事实</b>，不是转述、不是评价）
 * @param sourceType      来源类型：BACKGROUND（后台抽取）/ FLUSH（模型主动落盘）
 * @param sourceMessageId 来源消息号（可追溯到「这句话是从哪条消息学来的」）
 * @param expressedAt     这条事实在对话里被表达的时间
 */
public record LongTermMemoryItem(
        String id,
        String content,
        String sourceType,
        String sourceMessageId,
        LocalDateTime expressedAt) {

    /** 来源类型：后台抽取。 */
    public static final String SOURCE_BACKGROUND = "BACKGROUND";

    /** 来源类型：模型主动落盘（阶段三的 {@code flush_memory} 工具用）。 */
    public static final String SOURCE_FLUSH = "FLUSH";

    /**
     * 当前有效记忆的快照 —— 「这个用户目前记得什么」。
     *
     * <p>⚠️ <b>「有效」= {@code invalid_at IS NULL}</b>：
     * 删除走的是<b>失效</b>而不是物理删除（对齐 ragent）
     * ⇒ 好处是「这条记忆什么时候被删的、为什么被删的」在数据上可查。</p>
     */
    public record Snapshot(List<LongTermMemoryItem> items) {

        public static Snapshot empty() {
            return new Snapshot(List.of());
        }

        /** 记忆正文列表（按写入顺序）。 */
        public List<String> contents() {
            return items.stream().map(LongTermMemoryItem::content).toList();
        }

        public boolean hasItems() {
            return !items.isEmpty();
        }
    }
}
