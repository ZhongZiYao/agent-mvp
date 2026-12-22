package com.example.mvp.agent.expert;

import io.agentscope.core.tool.ToolGroup;
import io.agentscope.core.tool.Toolkit;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * ★ 站 87：<b>派单的「能力增量」审计</b>。
 *
 * <h3>它要回答的问题</h3>
 * <p>站 79/80 用 A/B 量过派单：**没看到质量增益、成本确定更高（+45%/+65%/+27% 耗时）**
 * ⇒ 派单默认关。
 * 但那个结论是<b>基于一次 A/B 的噪声</b>（站 81/86 已经吃过两次亏）。</p>
 *
 * <p>⇒ 这一站问一个<b>不依赖模型、不依赖噪声</b>的问题：
 * <b>专家 Agent 到底比主 Agent 多会什么？</b></p>
 *
 * <h3>★ 审计方法：比工具集</h3>
 * <p>专家 = 「一组只读工具 + 一段专属提示词」（见 {@link ExpertDefinition}）。
 * 主 Agent 在该域意图下看到的是「基础组 + 该域组」的工具。
 * ⇒ <b>增量能力 = 专家工具名 − 主 Agent 在该意图下的工具名</b>。</p>
 *
 * <ul>
 *   <li>增量<b>为空</b> ⇒ 专家能做的每件事主 Agent 都能做（只是提示词不同）
 *       ⇒ 派单 = 「重复已有查询 + 多付一次专家推理」⇒ <b>纯成本</b>；</li>
 *   <li>增量<b>非空</b> ⇒ 专家有主 Agent 拿不到的能力 ⇒ 派单有可能带来增益。</li>
 * </ul>
 *
 * <p>★ 这个判据的用处：它把「派单要不要开」从「一次 A/B 的结论」变成
 * <b>「专家有没有独有能力」的结构性条件</b>。</p>
 */
public final class ExpertCapabilityAudit {

    /**
     * 一份审计结果。
     *
     * @param domain      域
     * @param expertTools 专家的工具名
     * @param mainTools   主 Agent 在该域意图下的工具名
     * @param incremental 专家有、而主 Agent 没有的（= 能力增量）
     * @param verdict     结论（一句人话）
     */
    public record Audit(String domain,
                        List<String> expertTools,
                        List<String> mainTools,
                        List<String> incremental,
                        String verdict) {

        /** 有没有能力增量。 */
        public boolean hasIncrement() {
            return !incremental.isEmpty();
        }
    }

    private ExpertCapabilityAudit() {
    }

    /**
     * 审计一个专家。
     *
     * @param def          专家定义
     * @param mainToolkit  主 Agent 的工具集
     * @param expertToolkit 专家的工具集
     * @param groups       主 Agent 在该域意图下保留的工具组
     */
    public static Audit audit(ExpertDefinition def,
                              Toolkit mainToolkit,
                              Toolkit expertToolkit,
                              List<String> groups) {
        Set<String> expertTools = new TreeSet<>(expertToolkit == null
                ? Set.of() : expertToolkit.getToolNames());
        Set<String> mainTools = new TreeSet<>();
        if (mainToolkit != null && groups != null) {
            for (String group : groups) {
                ToolGroup toolGroup = mainToolkit.getToolGroup(group);
                if (toolGroup != null) {
                    mainTools.addAll(toolGroup.getTools());
                }
            }
        }
        Set<String> incremental = new TreeSet<>(expertTools);
        incremental.removeAll(mainTools);
        return new Audit(def == null ? null : def.domain(),
                new ArrayList<>(expertTools), new ArrayList<>(mainTools),
                new ArrayList<>(incremental), verdict(incremental));
    }

    /** 结论文案（★ 措辞里有依据，不只是「有/没有」）。 */
    static String verdict(Set<String> incremental) {
        if (incremental == null || incremental.isEmpty()) {
            return "★ 专家能力是主 Agent 在该意图下工具集的【子集】⇒ 专家没有任何主 Agent 做不到的事"
                    + "（增量 = 0）⇒ 派单只会重复主 Agent 已有的查询、再额外付一次专家推理"
                    + "（站 79/80 实测：耗时 +45%~+65%，质量没看到增益）"
                    + "⇒ 派单默认关是正确的；除非给专家接入主 Agent 没有的工具或数据源。";
        }
        return "★ 专家有主 Agent 没有的能力：" + String.join("、", incremental)
                + " ⇒ 派单有可能带来增益，值得重跑一次 A/B（站 79 的口径 + 站 81 的噪声表）。";
    }

    /** 专家在某意图下主 Agent 保留的工具组（基础组始终保留）。 */
    public static List<String> groupsOf(ExpertDefinition def, String baseGroup) {
        Set<String> groups = new LinkedHashSet<>();
        if (baseGroup != null) {
            groups.add(baseGroup);
        }
        if (def != null && def.intents() != null) {
            groups.addAll(def.intents());
        }
        return new ArrayList<>(groups);
    }
}
