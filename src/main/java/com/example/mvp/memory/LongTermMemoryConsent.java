package com.example.mvp.memory;

import java.time.LocalDateTime;

/**
 * ★ 站 32 阶段四：<b>用户的记忆开关</b>（同意 / 撤回的最小形态）。
 *
 * <h3>★ 为什么做成一个开关而不是完整的「同意记录」</h3>
 * <p>customer_work 有完整的一套：{@code GRANTED/WITHDRAWN} + 隐私条款版本 + 授权/撤回时间 +
 * 数据主体访问权独立于处理同意……那是<b>生产级合规</b>的要求（多租户 + 个人信息 + 监管）。</p>
 * <p>本项目是<b>作品向的 demo</b>：单租户、无监管 ⇒ 完整那套是过度工程。<br>
 * ⇒ 只保留<b>最核心的语义</b>：<b>用户能自己决定「要不要被记住」</b>。</p>
 *
 * <p>这个开关同时覆盖了两件事：</p>
 * <ul>
 *   <li><b>同意</b>：关 ⇒ 不写新记忆、不注入旧记忆 ⇒ 系统不碰关于用户的事；</li>
 *   <li><b>撤回</b>：关的同时清空已有记忆 ⇒ 停止处理 + 擦除数据。</li>
 * </ul>
 *
 * <p>⚠️ <b>默认值是「允许」</b>（未建行 = 允许），与 customer_work 的「默认拒绝」相反 ——
 * 那是有意的：customer_work 要面对真实个人信息与监管；本项目是给人看效果的 demo，
 * 第一次用就该能体验到记忆（否则「记忆功能没反应」会被误读成 bug）。</p>
 *
 * @param userId    用户
 * @param enabled   是否允许系统记住关于这个用户的事
 * @param updatedAt 最后一次改这个开关的时间
 */
public record LongTermMemoryConsent(String userId, boolean enabled, LocalDateTime updatedAt) {

    /** 默认（从未设置过）⇒ 允许。 */
    public static LongTermMemoryConsent defaultOf(String userId) {
        return new LongTermMemoryConsent(userId, true, null);
    }
}
