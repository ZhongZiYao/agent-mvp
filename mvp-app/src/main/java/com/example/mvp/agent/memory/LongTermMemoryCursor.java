package com.example.mvp.agent.memory;

/**
 * ★ 站 32 阶段二：<b>学习游标</b> —— 「这个用户学到哪了」。
 *
 * <p>★ <b>为什么要把「行不存在」和「值为空」分开</b>：
 * {@code loadCursor} 返回 null 有两种含义 ——
 * ①「游标行根本不存在」（入口建游标失败了 ⇒ 不知道界线在哪 ⇒ 本次不学）；
 * ②「行存在，但还没推进过」（<b>第一次学习的正常状态</b>，入口刚建好、值为空）。
 * 这两种情况的处置<b>完全相反</b> ⇒ 不能用同一个 null 表达。</p>
 *
 * @param userId        用户
 * @param lastMessageId 最后一个已学消息的 id（<b>还没推进过时为 null</b>）
 */
public record LongTermMemoryCursor(String userId, String lastMessageId) {
}
