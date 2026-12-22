package com.example.mvp.agent.expert;

import com.example.mvp.agent.tool.HandoffTools;
import com.example.mvp.agent.tool.KnowledgeTools;
import com.example.mvp.agent.tool.RefundEligibilityTools;
import com.example.mvp.agent.tool.RefundIntakeTools;
import com.example.mvp.agent.tool.RefundRequestTools;
import com.example.mvp.agent.tool.RefundTools;
import com.example.mvp.agent.tool.RememberMemoryTool;
import com.example.mvp.agent.tool.ToolGroups;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 87：<b>派单的「能力增量」审计</b>。
 *
 * <h3>它钉的是什么</h3>
 * <p>站 79/80 用 A/B 量过派单（没看到增益、成本确定更高）⇒ 派单默认关。
 * 但那是<b>基于一次 A/B 的噪声</b>的结论。⇒ 这一站换一个
 * <b>不依赖模型、不依赖噪声</b>的问法：<b>专家比主 Agent 多会什么？</b></p>
 *
 * <p>★ 最后一条（站87-05）钉的是<b>真实退款域</b>的增量 = 0 ——
 * 这不是「期望」，是<b>当前的事实</b>：
 * 若将来给专家接了主 Agent 没有的工具，这条会红，
 * 而那意味着「派单的性质变了 ⇒ 站 79 的结论要重跑、站 80 的默认值要重新考虑」。</p>
 */
class ExpertCapabilityAuditTest {

    /** 假工具：两个方法。 */
    public static class FakeTools {
        @Tool(name = "alpha", description = "假工具 alpha")
        public String alpha() {
            return "alpha";
        }

        @Tool(name = "beta", description = "假工具 beta")
        public String beta() {
            return "beta";
        }
    }

    /** 假工具：一个主 Agent 没有的工具。 */
    public static class ExclusiveTools {
        @Tool(name = "gamma", description = "只有专家有的工具")
        public String gamma() {
            return "gamma";
        }
    }

    private static Toolkit toolkitOf(Object... tools) {
        Toolkit toolkit = new Toolkit();
        for (Object tool : tools) {
            toolkit.registerTool(tool);
        }
        return toolkit;
    }

    private static ExpertDefinition def(List<Object> tools) {
        return new ExpertDefinition("测试专家", "test", "提示词", List.of(ToolGroups.REFUND), tools);
    }

    @Test
    @DisplayName("★ 站87-01：★ 专家工具是主 Agent 的子集 ⇒ 增量 = 0")
    void subsetHasNoIncrement() {
        Toolkit main = new Toolkit();
        main.createToolGroup(ToolGroups.BASE, "基础", true);
        main.createToolGroup(ToolGroups.REFUND, "退款", true);
        main.registration().tool(new FakeTools()).group(ToolGroups.REFUND).apply();

        Toolkit expert = toolkitOf(new FakeTools());
        ExpertCapabilityAudit.Audit audit = ExpertCapabilityAudit.audit(
                def(List.of(new FakeTools())), main, expert,
                List.of(ToolGroups.BASE, ToolGroups.REFUND));

        assertFalse(audit.hasIncrement(), "★ 专家的工具主 Agent 都有 ⇒ 增量必须是 0");
        assertTrue(audit.expertTools().contains("alpha"));
        assertTrue(audit.verdict().contains("子集"), "★ 结论要说清是子集：" + audit.verdict());
    }

    @Test
    @DisplayName("★ 站87-02：★ 专家有主 Agent 没有的工具 ⇒ 增量非空")
    void exclusiveToolCountsAsIncrement() {
        Toolkit main = new Toolkit();
        main.createToolGroup(ToolGroups.BASE, "基础", true);
        main.createToolGroup(ToolGroups.REFUND, "退款", true);
        main.registration().tool(new FakeTools()).group(ToolGroups.REFUND).apply();

        Toolkit expert = toolkitOf(new ExclusiveTools());
        ExpertCapabilityAudit.Audit audit = ExpertCapabilityAudit.audit(
                def(List.of(new ExclusiveTools())), main, expert,
                List.of(ToolGroups.BASE, ToolGroups.REFUND));

        assertTrue(audit.hasIncrement(), "★ 主 Agent 没有的 gamma 必须算成增量");
        assertEquals(List.of("gamma"), audit.incremental());
        assertTrue(audit.verdict().contains("gamma"), "★ 结论要指出是哪个工具：" + audit.verdict());
    }

    @Test
    @DisplayName("★ 站87-03：★ 主 Agent 的能力按【保留组】算（不在保留组里的工具不算）")
    void onlyKeptGroupsCount() {
        Toolkit main = new Toolkit();
        main.createToolGroup(ToolGroups.BASE, "基础", true);
        main.createToolGroup(ToolGroups.REFUND, "退款", true);
        main.createToolGroup(ToolGroups.PRODUCT, "商品", false);
        main.registration().tool(new FakeTools()).group(ToolGroups.REFUND).apply();
        main.registration().tool(new ExclusiveTools()).group(ToolGroups.PRODUCT).apply();

        // 专家的 gamma 在主 Agent 的【商品组】里 ⇒ 退款意图下主 Agent 看不到 ⇒ 算增量
        ExpertCapabilityAudit.Audit audit = ExpertCapabilityAudit.audit(
                def(List.of(new ExclusiveTools())), main, toolkitOf(new ExclusiveTools()),
                List.of(ToolGroups.BASE, ToolGroups.REFUND));

        assertEquals(List.of("gamma"), audit.incremental(),
                "★ 保留组之外的工具，主 Agent 在这一轮看不到 ⇒ 算专家的增量");
        assertFalse(audit.mainTools().contains("gamma"));
    }

    @Test
    @DisplayName("★ 站87-04：★ 专家受理的意图 + 基础组 = 主 Agent 保留的组")
    void groupsOfExpert() {
        ExpertDefinition definition = new ExpertDefinition("退款专家", "refund", "提示词",
                List.of(ToolGroups.REFUND), List.of());

        assertEquals(List.of(ToolGroups.BASE, ToolGroups.REFUND),
                ExpertCapabilityAudit.groupsOf(definition, ToolGroups.BASE));
    }

    @Test
    @DisplayName("★ 站87-05：★ 真实退款域 ⇒ 专家的能力增量 = 0（★ 红了说明派单的性质变了）")
    void realRefundDomainHasNoIncrement() {
        // ★ 主 Agent 在退款意图下看得见的工具：基础组 + 退款组
        Toolkit main = new Toolkit();
        main.createToolGroup(ToolGroups.BASE, "基础", true);
        main.createToolGroup(ToolGroups.REFUND, "退款", true);
        main.registration().tool(new KnowledgeTools(null)).group(ToolGroups.BASE).apply();
        main.registration().tool(new RememberMemoryTool(null, null)).group(ToolGroups.BASE).apply();
        main.registration().tool(new HandoffTools(null)).group(ToolGroups.BASE).apply();
        main.registration().tool(new RefundTools(null, null)).group(ToolGroups.REFUND).apply();
        main.registration().tool(new RefundRequestTools(null, null)).group(ToolGroups.REFUND).apply();
        main.registration().tool(new RefundIntakeTools(null)).group(ToolGroups.REFUND).apply();

        // ★ 专家的工具面：只读的两个（站 77 的定义）
        Toolkit expert = toolkitOf(ExpertAgentFactory.refundExpertTools(null, null, null).toArray());

        ExpertCapabilityAudit.Audit audit = ExpertCapabilityAudit.audit(
                new ExpertDefinition("退款专家", "refund", "提示词",
                        List.of(ToolGroups.REFUND), List.of()),
                main, expert, List.of(ToolGroups.BASE, ToolGroups.REFUND));

        assertTrue(audit.expertTools().contains("query_refund_status"),
                "★ 专家应当有查退款状态：" + audit.expertTools());
        assertTrue(audit.expertTools().contains("check_refund_eligibility"),
                "★ 专家应当有判退款资格：" + audit.expertTools());
        assertTrue(audit.incremental().isEmpty(),
                "★ ★ 真实退款域：专家的能力增量必须是 0（专家能做的，主 Agent 在退款意图下都能做）"
                        + "\n　　专家工具：" + audit.expertTools()
                        + "\n　　主 Agent 工具：" + audit.mainTools()
                        + "\n　　⇒ 红了说明【专家的能力变了】：要么给专家接了主 Agent 没有的工具，"
                        + "要么主 Agent 少了某个退款工具"
                        + "\n　　⇒ 此时站 79 的 A/B 结论与站 80 的「默认关」都要重新评估！");
    }

    @Test
    @DisplayName("★ 站87-06：★ 启动提示：派单开着 + 增量 0 ⇒ 必须 WARN")
    void startupWarnsWhenEnabledWithoutIncrement() {
        ExpertCapabilityAudit.Audit noIncrement = new ExpertCapabilityAudit.Audit(
                "refund", List.of("alpha"), List.of("alpha", "beta"), List.of(), "子集");

        ExpertCapabilityAuditor.StartupNote warn =
                ExpertCapabilityAuditor.startupNote(true, noIncrement);
        assertEquals(ExpertCapabilityAuditor.Level.WARN, warn.level(),
                "★ 派单开着却没有能力增量 ⇒ 启动时必须喊（这是「配了有害的开关」）");
        assertTrue(warn.text().contains("增量为 0"), warn.text());

        ExpertCapabilityAuditor.StartupNote info =
                ExpertCapabilityAuditor.startupNote(false, noIncrement);
        assertEquals(ExpertCapabilityAuditor.Level.INFO, info.level(),
                "★ 派单关着 ⇒ 只记一条 INFO（把「为什么关」写清楚）");

        ExpertCapabilityAudit.Audit withIncrement = new ExpertCapabilityAudit.Audit(
                "refund", List.of("gamma"), List.of("alpha"), List.of("gamma"), "有增量");
        assertTrue(ExpertCapabilityAuditor.startupNote(true, withIncrement) == null,
                "★ 派单开着且【有增量】⇒ 不该喊");
    }
}
