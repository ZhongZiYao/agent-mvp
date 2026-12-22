package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ★ 站 78：<b>专家派单参数</b>。
 *
 * <p>★ <b>为什么要有这个开关</b>：站 78 的评测要回答「派单到底有没有增益」，
 * 而回答这个问题<b>必须有对照组</b>（同一批问法、不派单再跑一遍）。
 * 没有开关就没有对照 ⇒ 「增益」只能靠感觉。</p>
 *
 * @param dispatchEnabled  是否允许派单（关掉即退回「主 Agent 自己答」）
 */
@ConfigurationProperties(prefix = "mvp.expert")
public record ExpertProperties(
        Boolean dispatchEnabled) {

    /**
     * 派单是否启用（默认开）。
     *
     * <p>★ 默认<b>开</b>：站 77 真机已验证派单链路通（{@code consult_expert(SUCCESS)}），
     * 且派单只在退款意图下才可见（工具面保证）⇒ 默认开的风险有界。</p>
     */
    public boolean resolvedDispatchEnabled() {
        return !Boolean.FALSE.equals(dispatchEnabled);
    }
}
