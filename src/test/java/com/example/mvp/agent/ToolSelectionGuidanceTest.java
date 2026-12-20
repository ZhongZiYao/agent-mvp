package com.example.mvp.agent;

import com.example.mvp.agent.tool.ToolCatalog;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ★ 站 67：<b>工具选择引导</b>的门禁。
 *
 * <p>★ 背景（真机实测）：让模型登记一张发票申请，它<b>连续三次</b>选了「转人工」，
 * 理由是「平台不开票，我这边没有可登记的入口」——
 * 而 {@code request_invoice} 明明注册了、路由也命中了。
 * <b>根因</b>：系统提示词里「当前可用工具」是<b>手写的</b>五条只读工具
 * ⇒ 登记类工具从来没进过提示词 ⇒ <b>模型只信提示词</b>。</p>
 *
 * <p>⇒ 修法：清单改成<b>按实际工具面自动生成</b>，并加「先找登记入口」的规则。
 * <b>本类钉的就是「提示词与工具面不再两份真相」这件事</b>。</p>
 */
class ToolSelectionGuidanceTest {

    private static Toolkit toolkit() {
        return ToolCatalog.registerAllForTest();
    }

    @Test
    @DisplayName("站67-01：★ 提示词里的工具清单必须覆盖【全部已注册工具】")
    void promptListsEveryRegisteredTool() {
        Toolkit toolkit = toolkit();

        String prompt = MvpAgentFactory.systemPrompt(toolkit);

        List<String> names = List.copyOf(toolkit.getToolNames());
        assertThat(names).isNotEmpty();
        for (String name : names) {
            assertThat(prompt)
                    .as("★ 工具 %s 已注册，却没出现在提示词里 ⇒ 模型会以为它不存在（站 66 的真机病根）", name)
                    .contains(name);
        }
    }

    @Test
    @DisplayName("站67-02：★ 手写的那份工具清单必须删掉（两份真相会漂移）")
    void manualToolListIsGone() {
        String prompt = MvpAgentFactory.systemPrompt(toolkit());

        assertThat(prompt).doesNotContain("以上范围之外的问题（天气、闲聊、非订单类咨询）");
        assertThat(prompt).contains("按实际注册的工具面自动生成");
    }

    @Test
    @DisplayName("站67-03：登记类工具被标成「登记入口」（模型据此知道该调哪个）")
    void registrarToolsAreMarked() {
        String prompt = MvpAgentFactory.systemPrompt(toolkit());

        assertThat(prompt).contains("request_invoice");
        assertThat(prompt).contains("★【登记入口：只登记申请单，不执行实际动作】");
        // ★ 判定用工具名，不维护第二份名单
        assertThat(MvpAgentFactory.isRegistrar("request_invoice")).isTrue();
        assertThat(MvpAgentFactory.isRegistrar("submit_return_request")).isTrue();
        assertThat(MvpAgentFactory.isRegistrar("urge_shipment")).isTrue();
        assertThat(MvpAgentFactory.isRegistrar("query_order_status")).isFalse();
        assertThat(MvpAgentFactory.isRegistrar("transfer_to_human")).isFalse();
    }

    @Test
    @DisplayName("站67-04：★ 选择规则要写清「别动不动就转人工」")
    void selectionRuleGuardsAgainstHandoff() {
        String prompt = MvpAgentFactory.systemPrompt(toolkit());

        assertThat(prompt).contains("不要因为「本平台不执行实际动作」就转人工");
        assertThat(prompt).contains("先找对应的「登记入口」工具");
    }

    @Test
    @DisplayName("站67-06：★ 提示词里点名的登记入口必须【真实存在】（映射漂移会被这里抓住）")
    void namedRegistrarToolsExist() {
        Toolkit toolkit = toolkit();
        String prompt = MvpAgentFactory.systemPrompt(toolkit);

        for (String name : List.of("request_invoice", "submit_return_request", "submit_exchange_request",
                "submit_refund_request", "urge_shipment")) {
            assertThat(prompt).as("提示词点了名 %s", name).contains(name);
            assertThat(toolkit.getToolNames()).as("★ 提示词点了名 %s，但它并不在工具面里 ⇒ 映射漂移了", name)
                    .contains(name);
        }
        // ★ 触发语必须提到「何时调用我」——模型先读的是首句
        assertThat(MvpAgentFactory.firstSentence(
                MvpAgentFactory.systemPrompt(toolkit))).isNotEmpty();
    }

    @Test
    @DisplayName("站67-05：描述只取首句（提示词不能被工具描述撑爆）")
    void onlyFirstSentenceIsListed() {
        assertThat(MvpAgentFactory.firstSentence("查询退款申请的当前进度（只读）。当用户问…时调用。"))
                .isEqualTo("查询退款申请的当前进度（只读）。");
        assertThat(MvpAgentFactory.firstSentence("")).isEqualTo("（无说明）");
        assertThat(MvpAgentFactory.firstSentence(null)).isEqualTo("（无说明）");
    }
}
