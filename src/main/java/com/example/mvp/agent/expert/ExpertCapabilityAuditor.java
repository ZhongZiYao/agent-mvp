package com.example.mvp.agent.expert;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.tool.ToolGroups;
import com.example.mvp.config.ExpertProperties;
import io.agentscope.core.tool.Toolkit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 87：<b>派单的能力增量审计（真实装配）</b>。
 *
 * <h3>它做两件事</h3>
 * <ol>
 *   <li><b>算出来</b>：专家的工具集 vs 主 Agent 在该域意图下的工具集
 *       ⇒ 差集 = <b>能力增量</b>（见 {@link ExpertCapabilityAudit}）；</li>
 *   <li><b>守住</b>：<b>派单开着、而能力增量为 0 ⇒ 启动时就 WARN</b>
 *       —— 那是一个「配了有害的开关」：模型会为一个没有增量的能力多付一次推理。</li>
 * </ol>
 *
 * <p>★ 为什么要有第 2 条：站 79/80 的结论是「派单默认关」，
 * 而这个结论<b>只体现在默认值里</b> ⇒ 谁把开关打开，没有任何东西会提醒他
 * 「你打开的这件事没有能力增量」。⇒ 把它变成<b>启动时可见的一条</b>。</p>
 */
@Component
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ExpertCapabilityAuditor {

    private static final Logger log = LoggerFactory.getLogger(ExpertCapabilityAuditor.class);

    private final ExpertAgentFactory expertFactory;
    private final MvpAgentFactory agentFactory;
    private final ExpertProperties properties;

    public ExpertCapabilityAuditor(ExpertAgentFactory expertFactory,
                                    MvpAgentFactory agentFactory,
                                    ExpertProperties properties) {
        this.expertFactory = expertFactory;
        this.agentFactory = agentFactory;
        this.properties = properties;
    }

    /** 派单开关当前是否开着。 */
    public boolean dispatchEnabled() {
        return properties != null && properties.resolvedDispatchEnabled();
    }

    /** 审计全部专家。 */
    public List<ExpertCapabilityAudit.Audit> auditAll() {
        List<ExpertCapabilityAudit.Audit> out = new ArrayList<>();
        if (expertFactory == null || agentFactory == null) {
            return out;
        }
        Toolkit mainToolkit = agentFactory.buildToolkit();
        for (String domain : expertFactory.domains()) {
            ExpertDefinition def = expertFactory.definition(domain);
            if (def == null) {
                continue;
            }
            Toolkit expertToolkit = new Toolkit();
            for (Object tool : def.tools()) {
                expertToolkit.registerTool(tool);
            }
            out.add(ExpertCapabilityAudit.audit(def, mainToolkit, expertToolkit,
                    ExpertCapabilityAudit.groupsOf(def, ToolGroups.BASE)));
        }
        return out;
    }

    /** 面板用的结构化输出。 */
    public Map<String, Object> report() {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean enabled = dispatchEnabled();
        out.put("dispatchEnabled", enabled);
        List<Map<String, Object>> rows = new ArrayList<>();
        boolean anyIncrement = false;
        for (ExpertCapabilityAudit.Audit audit : auditAll()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("domain", audit.domain());
            row.put("expertTools", audit.expertTools());
            row.put("mainTools", audit.mainTools());
            row.put("incremental", audit.incremental());
            row.put("hasIncrement", audit.hasIncrement());
            row.put("verdict", audit.verdict());
            rows.add(row);
            anyIncrement = anyIncrement || audit.hasIncrement();
        }
        out.put("experts", rows);
        out.put("口径", "增量 = 专家的工具名 − 主 Agent 在该专家受理意图下看得见的工具名"
                + "（基础组 + 该意图组）⇒ 差集为空 = 专家没有主 Agent 做不到的事");
        out.put("★ 怎么读", enabled
                ? "★ 派单当前是【开】的：若某行的增量为空，说明这个派单没有能力增量"
                  + "⇒ 预期只有成本（站 79 实测 +45%~+65% 耗时）"
                : "★ 派单当前是【关】的：关的理由不是「暂时不敢开」，而是"
                  + "「增量为 0 ⇒ 派单只是重复主 Agent 已有的查询」"
                  + "（⇒ 想开它，先给专家接入主 Agent 没有的工具或数据源）");
        out.put("anyIncrement", anyIncrement);
        return out;
    }

    /**
     * ★ 启动守卫：<b>派单开着、而能力增量为 0 ⇒ WARN</b>。
     *
     * <p>⇒ 这是一个「配了有害的开关」的现场提醒：
     * 模型会为一个<b>没有能力增量</b>的专家多付一次推理，
     * 而站 79/80 的实测已经证明那样只有成本、没有增益。</p>
     */
    @EventListener(ApplicationReadyEvent.class)
    public void warnWhenDispatchEnabledWithoutIncrement() {
        boolean enabled = dispatchEnabled();
        for (ExpertCapabilityAudit.Audit audit : auditAll()) {
            StartupNote note = startupNote(enabled, audit);
            if (note == null) {
                continue;
            }
            if (note.level() == Level.WARN) {
                log.warn("[expert] {}", note.text());
            } else {
                log.info("[expert] {}", note.text());
            }
        }
    }

    /** 启动提示的级别。 */
    public enum Level {
        WARN, INFO
    }

    /** 启动提示（★ 抽成纯函数，好让单测能钉住「什么时候该喊」）。 */
    public record StartupNote(Level level, String text) {
    }

    /**
     * ★ 站 87：<b>启动时该喊什么</b>。
     *
     * <ul>
     *   <li><b>派单开着 + 能力增量为 0 ⇒ WARN</b>
     *       （这是一个「配了有害的开关」：模型会为一个没有增量的能力多付一次推理）；</li>
     *   <li><b>派单关着 ⇒ INFO</b>（把「为什么关」写清楚：不是「暂时不敢开」）；</li>
     *   <li><b>派单开着 + 有增量 ⇒ 不喊</b>（此时它值得开）。</li>
     * </ul>
     */
    public static StartupNote startupNote(boolean dispatchEnabled, ExpertCapabilityAudit.Audit audit) {
        if (audit == null) {
            return null;
        }
        if (dispatchEnabled && !audit.hasIncrement()) {
            return new StartupNote(Level.WARN,
                    "★ 派单已开启，但「" + audit.domain() + "」的能力增量为 0（专家工具 "
                            + audit.expertTools() + " 全部在主 Agent 的工具面里）"
                            + "⇒ 派单只会重复已有查询 + 多付一次专家推理"
                            + "（站 79/80 实测：耗时 +45%~+65%，质量没看到增益）");
        }
        if (!dispatchEnabled) {
            return new StartupNote(Level.INFO,
                    "派单默认关（" + audit.domain() + "）：" + audit.verdict());
        }
        return null;
    }
}
