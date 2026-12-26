package com.example.mvp.agent.memory;

import java.util.List;

/**
 * ★ 站 32 阶段二：<b>学习结果</b> —— 一次后台学习的结局。
 *
 * <p>形状对齐参考实现的 {@code AgentMemoryOutcome}。
 * ★ <b>为什么要一个显式的状态机</b>：「学习没成功」有好几种完全不同的原因
 * （关了 / 拿不到锁 / 没到门槛 / 没东西可学 / 容量超了 / 读或裁决失败 / 提交结果未知），
 * 而它们对运维的意义完全不同 ⇒ 用一个枚举把它们<b>区分开</b>，
 * 而不是统统吞成一句「学习失败」。</p>
 */
public record LongTermMemoryOutcome(Status status, List<String> changes, String explanation) {

    /** 学习结局。 */
    public enum Status {
        /** 长期记忆总开关关着。 */
        DISABLED,
        /** 拿不到这个用户的锁（另一个实例/线程正在学）。 */
        BUSY,
        /** 游标之后没有新的用户发言。 */
        NOTHING_PENDING,
        /** 有新发言，但还没到「值得叫一次模型」的门槛。 */
        BELOW_THRESHOLD,
        /** 已提交。 */
        COMMITTED,
        /** 读取 / 裁决 / 校验失败，<b>未提交</b>。 */
        FAILED,
        /** 容量装不下，<b>未提交</b>。 */
        CAPACITY_EXCEEDED,
        /**
         * ★ 站 56：本批因<b>裁决输出格式漂移</b>被跳过（一条记忆都没写），
         * 但<b>游标已推进</b> —— 这一批的事实丢了，后面的批次不再被它拖住。
         */
        SKIPPED_FORMAT,
        /** 提交过程抛了异常，<b>是否已写入无法确认</b>。 */
        UNKNOWN
    }

    public static LongTermMemoryOutcome of(Status status) {
        return new LongTermMemoryOutcome(status, List.of(), "");
    }

    /** 已提交：带上这一批实际改了什么。 */
    public static LongTermMemoryOutcome committed(LongTermMemoryEdit edit,
                                                   LongTermMemoryDecision.Judgement judgement) {
        return new LongTermMemoryOutcome(Status.COMMITTED, edit.changes(),
                judgement == null ? "" : judgement.explanation());
    }
}
