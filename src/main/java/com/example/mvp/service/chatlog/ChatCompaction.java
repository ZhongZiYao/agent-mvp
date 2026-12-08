package com.example.mvp.service.chatlog;

/**
 * 一次上下文压缩的留痕（领域对象）—— <b>站 11 阶段 B6</b>。
 *
 * <p>结构对齐 ragent 的 {@code t_agent_context_compaction}：每压缩一次留一行。
 * <b>最新一行的 {@link #summary} 就是这个会话的会话摘要</b>（B5）——
 * 所以本项目没有再单建一张「会话摘要表」（ragent 分两张表是因为它的摘要另有用途）。</p>
 *
 * @param sessionId         会话号
 * @param userId            归属用户
 * @param generation        该会话的第几次压缩（从 1 开始）
 * @param summary           压缩摘要（<b>已脱敏</b>）
 * @param materialMsgCount  被摘要掉的原始消息条数
 * @param materialChars     被摘要掉的原始消息字符数
 * @param summaryChars      摘要本身的字符数
 * @param contextCharsBefore 压缩前上下文总字符数
 * @param contextCharsAfter  压缩后上下文总字符数
 * @param createdAtMs        压缩发生时间
 */
public record ChatCompaction(
        String sessionId,
        String userId,
        int generation,
        String summary,
        int materialMsgCount,
        int materialChars,
        int summaryChars,
        int contextCharsBefore,
        int contextCharsAfter,
        Long createdAtMs) {
}
