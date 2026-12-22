package com.example.mvp.agent.expert;

import java.util.List;

/**
 * ★ 站 77：<b>专家定义</b>（多 Agent 设计稿的 P1 形态：派单工具）。
 *
 * <h3>★ 一个专家 = 「一组只读工具 + 一段专属提示词」</h3>
 * <p>刻意<b>不给</b>：登记类工具（{@code submit_refund_request}）、
 * 收集类工具（{@code collect_refund_info}）、转人工（{@code transfer_to_human}）——
 * 这三类都<b>会产生面向用户的副作用</b>，而专家的产物<b>只是交回主 Agent 的结论</b>
 * ⇒ 专家只做「只读诊断」，所有动作仍由主 Agent 执行。
 * ⇒ 这同时给出了「<b>专家不能直接出网</b>」的<b>结构性保证</b>
 * （它的工具面里根本没有能对用户做什么的工具）。</p>
 *
 * @param name     专家名（Agent 名）
 * @param domain   域标识（派单工具的入参）
 * @param sysPrompt 专家专属提示词
 * @param intents  哪些意图可以派单给这个专家（<b>路由条件</b>）
 * @param tools    该专家可用的工具对象（<b>只读</b>）
 */
public record ExpertDefinition(
        String name,
        String domain,
        String sysPrompt,
        List<String> intents,
        List<Object> tools) {

    /** 该专家是否受理某个意图。 */
    public boolean accepts(String intent) {
        if (intent == null) {
            return false;
        }
        String key = intent.trim().toLowerCase();
        for (String accepted : intents) {
            if (accepted != null && accepted.trim().toLowerCase().equals(key)) {
                return true;
            }
        }
        return false;
    }
}
