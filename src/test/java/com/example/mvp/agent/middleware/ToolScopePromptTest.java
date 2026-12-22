package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.tool.ToolCatalog;
import com.example.mvp.agent.tool.ToolGroups;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 74：<b>提示词里的工具清单必须与当轮实际暴露的工具面一致</b>。
 *
 * <p>这几条是「口径一致性」的守卫：清单与工具面一旦漂移，
 * 模型就会去调它看得见却调不到的工具（框架回 {@code Unauthorized tool call}），
 * 多花一轮，还容易改口说「这个功能没开放」（站 71 真机撞见过的托词）。</p>
 */
class ToolScopePromptTest {

    /** 每行约 4 个字符一个 token（与 {@code ToolSurfaceCostTest} 同一口径）。 */
    private static final double CHARS_PER_TOKEN = 4.0d;

    private static Toolkit toolkit() {
        return ToolCatalog.registerAllForTest();
    }

    /** 从提示词里解析出工具清单段的工具名。 */
    private static Set<String> namesInPrompt(String prompt) {
        int begin = prompt.indexOf(MvpAgentFactory.TOOL_SECTION_BEGIN);
        int end = prompt.indexOf(MvpAgentFactory.TOOL_SECTION_END);
        Set<String> names = new LinkedHashSet<>();
        if (begin < 0 || end < 0) {
            return names;
        }
        String section = prompt.substring(begin, end);
        for (String line : section.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("- ") && trimmed.contains("：")) {
                names.add(trimmed.substring(2, trimmed.indexOf("：")).trim());
            }
        }
        return names;
    }

    /** 清单段的字符数（含标记）。 */
    private static int sectionLength(String prompt) {
        int begin = prompt.indexOf(MvpAgentFactory.TOOL_SECTION_BEGIN);
        int end = prompt.indexOf(MvpAgentFactory.TOOL_SECTION_END);
        if (begin < 0 || end < 0) {
            return 0;
        }
        return end - begin + MvpAgentFactory.TOOL_SECTION_END.length();
    }

    @Test
    @DisplayName("★ 站74-04：★ 提示词清单 == 当轮实际暴露的工具面（同一份来源，不会漂移）")
    void promptListEqualsExposedTools() {
        Toolkit toolkit = toolkit();
        List<String> groups = List.of(ToolGroups.BASE, ToolGroups.REFUND);

        String prompt = MvpAgentFactory.systemPrompt(toolkit);
        String rewritten = ToolScopeMiddleware.rewriteToolSection(prompt, toolkit, groups);

        // 实际暴露的那一份（与 onReasoning 收窄用的是同一段代码）
        toolkit.setActiveGroups(groups);
        List<ToolSchema> exposed = ToolScopeMiddleware.narrow(toolkit, toolkit.getToolSchemas(), groups);
        Set<String> exposedNames = new LinkedHashSet<>();
        for (ToolSchema s : exposed) {
            exposedNames.add(s.getName());
        }

        assertFalse(exposedNames.isEmpty(), "★ 本组必须有工具（否则断言没意义）");
        assertEquals(exposedNames, namesInPrompt(rewritten),
                "★ 提示词清单必须与实际工具面一字不差");
    }

    @Test
    @DisplayName("★ 站74-04b：★ 当轮组【超出默认组】时，那一组的工具必须出现在清单里")
    void groupOutsideDefaultSetMustBeListed() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);

        // ★ 售后组【不在】默认激活组（base+order+refund）里
        //   ⇒ 这一条专门守「清单按默认组渲染」那种实现错误：
        //   那样渲染会把售后组整组漏掉 ⇒ 模型调不到 request_invoice。
        String rewritten = ToolScopeMiddleware.rewriteToolSection(
                prompt, toolkit, List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE));

        assertTrue(namesInPrompt(rewritten).contains("request_invoice"),
                "★ 当轮激活了售后组 ⇒ request_invoice 必须在清单里：" + namesInPrompt(rewritten));
        assertEquals(exposedNames(toolkit, List.of(ToolGroups.BASE, ToolGroups.AFTER_SALE)),
                namesInPrompt(rewritten),
                "★ 清单必须与实际暴露面一致（默认组之外的组也一样）");
    }

    /** 当轮实际暴露的工具名集合（与 onReasoning 收窄同源）。 */
    private static Set<String> exposedNames(Toolkit toolkit, List<String> groups) {
        toolkit.setActiveGroups(groups);
        List<ToolSchema> exposed = ToolScopeMiddleware.narrow(toolkit, toolkit.getToolSchemas(), groups);
        Set<String> names = new LinkedHashSet<>();
        for (ToolSchema s : exposed) {
            names.add(s.getName());
        }
        return names;
    }

    @Test
    @DisplayName("★ 站74-05：★ 未激活组的工具不得出现在提示词清单里（否则模型会去调调不到的工具）")
    void inactiveGroupToolsAreNotListed() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);

        String rewritten = ToolScopeMiddleware.rewriteToolSection(
                prompt, toolkit, List.of(ToolGroups.BASE, ToolGroups.REFUND));

        assertFalse(namesInPrompt(rewritten).contains("request_invoice"),
                "★ 售后组没激活 ⇒ request_invoice 不该出现在清单里：" + namesInPrompt(rewritten));
        assertTrue(namesInPrompt(rewritten).contains("check_refund_eligibility"),
                "★ 退款组激活了 ⇒ 退款工具必须在清单里：" + namesInPrompt(rewritten));
        assertTrue(namesInPrompt(rewritten).contains("transfer_to_human"),
                "★ 基础组恒在 ⇒ 转人工必须一直在清单里：" + namesInPrompt(rewritten));
    }

    @Test
    @DisplayName("★ 站74-06：改写后清单确实变小了（全量 vs 当轮）")
    void rewrittenListIsSmallerThanFullList() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);
        String rewritten = ToolScopeMiddleware.rewriteToolSection(
                prompt, toolkit, List.of(ToolGroups.BASE, ToolGroups.REFUND));

        int full = namesInPrompt(prompt).size();
        int narrowed = namesInPrompt(rewritten).size();
        assertTrue(narrowed < full,
                "★ 收窄后清单必须更少：全量 " + full + " vs 收窄 " + narrowed);
        assertNotEquals(namesInPrompt(prompt), namesInPrompt(rewritten));
    }

    @Test
    @DisplayName("★ 站74-07：提示词里没有清单段 ⇒ 原样返回（不乱改）")
    void promptWithoutSectionIsUntouched() {
        Toolkit toolkit = toolkit();
        String prompt = "只有一句系统提示，没有工具清单段。";
        assertSame(prompt, ToolScopeMiddleware.rewriteToolSection(
                prompt, toolkit, List.of(ToolGroups.BASE)));
    }

    @Test
    @DisplayName("★ 站74-08：★ 改写后要带上「本轮只开放清单里的工具」的边界说明")
    void rewrittenPromptCarriesBoundaryNotice() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);
        String rewritten = ToolScopeMiddleware.rewriteToolSection(
                prompt, toolkit, List.of(ToolGroups.BASE));

        assertTrue(rewritten.contains("本轮只开放上面清单里的工具"),
                "★ 系统提示词里还有手写的「诉求→工具名」映射，必须明确边界");
    }

    @Test
    @DisplayName("★ 站74-09：清单外的工具名不应残留在清单段里（边界标记要成对）")
    void sectionMarkersArePaired() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);
        String rewritten = ToolScopeMiddleware.rewriteToolSection(
                prompt, toolkit, List.of(ToolGroups.BASE, ToolGroups.PRODUCT));

        int begin = rewritten.indexOf(MvpAgentFactory.TOOL_SECTION_BEGIN);
        int end = rewritten.indexOf(MvpAgentFactory.TOOL_SECTION_END);
        assertTrue(begin >= 0 && end > begin, "★ 清单段的起止标记必须成对");
        assertEquals(1, rewritten.split(MvpAgentFactory.TOOL_SECTION_BEGIN, -1).length - 1,
                "★ 开始标记只能出现一次（否则替换会串段）");
        assertEquals(1, rewritten.split(MvpAgentFactory.TOOL_SECTION_END, -1).length - 1,
                "★ 结束标记只能出现一次");
    }

    @Test
    @DisplayName("★ 站74-10：★ 省下的上下文可量化（清单段 token 差）")
    void promptSectionTokenSavingIsMeasurable() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);
        String rewritten = ToolScopeMiddleware.rewriteToolSection(
                prompt, toolkit, List.of(ToolGroups.BASE, ToolGroups.REFUND));

        int fullChars = sectionLength(prompt);
        int narrowChars = sectionLength(rewritten);
        double fullTokens = fullChars / CHARS_PER_TOKEN;
        double narrowTokens = narrowChars / CHARS_PER_TOKEN;

        System.out.printf("[提示词工具清单] 全量=%d 字 ≈%.0f token；当轮(基础+退款)=%d 字 ≈%.0f token；省 %.0f token%n",
                fullChars, fullTokens, narrowChars, narrowTokens, fullTokens - narrowTokens);
        assertTrue(fullTokens > narrowTokens,
                "★ 收窄必须省下 token：全量 " + fullTokens + " vs 当轮 " + narrowTokens);
    }

    @Test
    @DisplayName("★ 站74-12：★ 开关关 ⇒ 不改写提示词（站 74 的默认形态：A/B 对照的基线）")
    void switchOffLeavesPromptUntouched() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);

        ToolScopeMiddleware middleware = new ToolScopeMiddleware();
        middleware.setPromptNarrowEnabled(false);

        // ★ 走【真实钩子】而不是静态工具方法 ——
        //   开关是在钩子里判的，静态方法只负责「怎么改写」。
        String rewritten = middleware.onSystemPrompt(agentWith(toolkit), ctxWithScope(), prompt).block();

        assertEquals(prompt, rewritten, "★ 开关关时提示词必须一字不改");
    }

    @Test
    @DisplayName("★ 站74-13：★ 开关开 ⇒ 钩子真的改写了提示词（证明开关接到了钩子上）")
    void switchOnRewritesPromptThroughHook() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);

        ToolScopeMiddleware middleware = new ToolScopeMiddleware();
        middleware.setPromptNarrowEnabled(true);

        String rewritten = middleware.onSystemPrompt(agentWith(toolkit), ctxWithScope(), prompt).block();

        assertNotEquals(prompt, rewritten, "★ 开关开时提示词必须被改写");
        assertFalse(namesInPrompt(rewritten).contains("request_invoice"),
                "★ 售后组没激活 ⇒ 清单里不该有 request_invoice：" + namesInPrompt(rewritten));
    }

    /** 造一个带指定工具集的 Agent（钩子要从它身上取 toolkit）。 */
    private static io.agentscope.core.ReActAgent agentWith(Toolkit toolkit) {
        return io.agentscope.core.ReActAgent.builder()
                .name("prompt-test")
                .sysPrompt("SYSTEM")
                .model(new com.example.mvp.agent.MvpTestFixtures.CapturingModel())
                .toolkit(toolkit)
                .build();
    }

    /** 造一个已经算好路由的上下文（onAgent 做完之后的样子）。 */
    private static io.agentscope.core.agent.RuntimeContext ctxWithScope() {
        io.agentscope.core.agent.RuntimeContext ctx =
                io.agentscope.core.agent.RuntimeContext.builder().userId("u1").sessionId("s1").build();
        ctx.put(ToolScopeMiddleware.CTX_SCOPE, List.of(ToolGroups.BASE, ToolGroups.REFUND));
        return ctx;
    }

    @Test
    @DisplayName("站74-11：收窄后仍是合法提示词（其它段没被破坏）")
    void otherPromptSectionsSurvive() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);
        String rewritten = ToolScopeMiddleware.rewriteToolSection(
                prompt, toolkit, List.of(ToolGroups.BASE));

        assertTrue(rewritten.contains("【能力边界】"), "★ 能力边界段必须还在");
        assertTrue(rewritten.contains("【工具选择】"), "★ 工具选择段必须还在");
        assertTrue(rewritten.contains("当前日期"), "★ 补充事实段必须还在");
        assertTrue(rewritten.split("\n").length > 10, "★ 提示词不该被改短成几句");
    }
}
