package com.example.mvp.memory;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ★ 站 32 阶段二：<b>裁决结果</b> —— 裁决器（{@code LongTermMemoryJudge}）判出来的动作。
 *
 * <p>形状对齐 ragent 的 {@code AgentMemoryDecision} + {@code AgentMemoryJudgement}。</p>
 *
 * <p><b>★ 与 ragent 的一处刻意简化</b>：ragent 让模型同时输出
 * {@code content} / {@code sourceMessageId} / {@code expressedAt} 三个字段，
 * 而 {@code sourceMessageId} 与 {@code expressedAt} <b>本来就该由服务端填</b>
 * （它们是「这条事实从哪条消息学的」，不是模型能判断的东西）。
 * 本项目让模型<b>只输出 {@code action} / {@code targetId} / {@code content}</b>，
 * 来源信息由学习器用「本批最后一条用户消息」补齐
 * ⇒ <b>模型的输出面更小 ⇒ 出错面也更小</b>。</p>
 */
public record LongTermMemoryDecision(
        Action action,
        String targetId,
        String content,
        LongTermMemoryItem.Category category,
        String sourceMessageId,
        LocalDateTime expressedAt) {

    /** 裁决动作。 */
    public enum Action {
        /** 新增一条记忆。 */
        ADD,
        /** 改写一条已有记忆（{@code targetId} 指向它）。 */
        UPDATE,
        /** 删除一条已有记忆（{@code targetId} 指向它）。 */
        DELETE,
        /**
         * ★ 站 32 阶段四：清空【全部】记忆。
         *
         * <p>用户说「把你记住的关于我的东西全删了」时用这个 ——
         * 逐条删做不到（用户说不出具体是哪几条）。</p>
         */
        CLEAR
    }

    /**
     * 一次裁决的完整结果。
     *
     * @param decisions   动作列表（可为空 —— 「这批没有值得记的东西」是合法结论）
     * @param explanation 裁决理由（<b>落进日志</b>，供复盘「为什么这么记」）
     */
    public record Judgement(List<LongTermMemoryDecision> decisions, String explanation) {

        public static Judgement empty() {
            return new Judgement(List.of(), "");
        }
    }
}
