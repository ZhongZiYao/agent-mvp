package com.example.mvp.agent.tool;

import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 51：<b>每个已注册工具都必须有风险等级</b>。
 *
 * <p>这条门禁守的是「加工具的人只看到自己那一个」：工具是分头加的，
 * 风险分级却是<b>全体工具共同承担的属性</b> —— 漏登记一个，
 * 授权层就会对它退化成兜底档（放行但强留痕），而不是按预期被门控。</p>
 */
class ToolRiskCoverageTest {

    @Test
    @DisplayName("站51-12：已注册工具全部有风险等级")
    void everyRegisteredToolHasRiskLevel() {
        Toolkit toolkit = ToolCatalog.registerAllForTest();
        List<ToolSchema> tools = toolkit.getToolSchemas(ToolScopeGroups.ALL);

        List<String> missing = tools.stream()
                .map(ToolSchema::getName)
                .filter(name -> !ToolRiskRegistry.isRegistered(name))
                .collect(Collectors.toList());

        assertTrue(missing.isEmpty(),
                "这些工具没有在 ToolRiskRegistry 里定级：\n  " + missing
                        + "\n  —— 加工具时要在 ToolRiskRegistry 里补一条（READ / WRITE_DRAFT / WRITE_COMMIT / NEEDS_HUMAN）");
    }

    @Test
    @DisplayName("站51-13：登记表里不能有已经不存在的工具（否则分级是空转）")
    void registryHasNoStaleTools() {
        Toolkit toolkit = ToolCatalog.registerAllForTest();
        List<String> live = toolkit.getToolSchemas(ToolScopeGroups.ALL).stream()
                .map(ToolSchema::getName)
                .collect(Collectors.toList());
        // remember_memory 在测试装配里不注册（无数据源），单独豁免
        live.add("remember_memory");

        List<String> stale = ToolRiskRegistry.registeredTools().stream()
                .filter(name -> !live.contains(name))
                .collect(Collectors.toList());

        assertTrue(stale.isEmpty(), "登记表里有已经不存在的工具（改了分级却没工具）：" + stale);
    }
}
