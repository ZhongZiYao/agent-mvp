package com.example.mvp.agent.expert;

import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.intent.IntentGroups;
import com.example.mvp.agent.tool.RefundEligibilityTools;
import com.example.mvp.agent.tool.RefundTools;
import com.example.mvp.config.AgentProperties;
import com.example.mvp.service.RefundEligibilityService;
import com.example.mvp.service.OrderService;
import com.example.mvp.service.RefundService;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.model.Model;
import io.agentscope.core.tool.Toolkit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 77：<b>专家 Agent 工厂</b>（多 Agent 设计稿 P1：派单工具形态）。
 *
 * <h3>★ 专家只拿【只读】工具 —— 这是「专家不能直接出网」的结构性保证</h3>
 * <p>退款专家只有两个工具：<b>查退款进度</b>与<b>判退款资格</b>。
 * 刻意<b>不给</b>：</p>
 * <ul>
 *   <li>{@code submit_refund_request}（登记申请 = 面向用户的副作用）；</li>
 *   <li>{@code collect_refund_info}（收集信息 = 会写进度）；</li>
 *   <li>{@code transfer_to_human}（转人工 = 直接对用户做动作）。</li>
 * </ul>
 * <p>⇒ 专家<b>没有任何能对用户做什么的工具</b> ⇒ 它的产物只能是「结论」，
 * 由主 Agent 统一出网。这不是靠约定，是靠工具面本身。</p>
 *
 * <h3>★ 专家跑在派生会话上</h3>
 * <p>{@code <会话>#exp-<域>} ⇒ 状态与主会话隔离；
 * 且<b>不挂 stateStore</b> ⇒ 专家状态不落库，随用随弃即无残留
 * （customer_work 的教训：分类轮的状态没有清理入口）。</p>
 *
 * <h3>★ 治理链复用同一个装配器</h3>
 * <p>专家与主 Agent 共用 {@link MvpGovernanceAssembler}
 * ⇒ 护栏 / 脱敏 / 数字接地 / 审计 <b>一份实现</b>
 * ⇒ 这正是与 customer_work「两套入口各装配一遍」的根本差别。</p>
 */
@Component
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ExpertAgentFactory {

    /** 退款专家的专属提示词。 */
    private static final String REFUND_EXPERT_PROMPT = """
            你是电商平台的「退款专家」。
            你只做只读诊断：查退款进度、判断退款资格、指出还缺什么条件。
            ★ 你不能登记退款申请、不能收集用户信息、不能转人工 —— 这些都由主助手执行。
            ★ 你的结论会被转交给主助手，由它统一回复用户 ⇒ 结论要完整、可直接使用：
              写清订单号、当前退款状态、能不能退、缺哪个条件、建议下一步做什么。
            ★ 查不到就明说「查不到」，不要编造状态、金额或时效。""";

    private final Model model;
    private final MvpGovernanceAssembler governance;
    private final AgentProperties properties;

    /** 域 → 专家定义。 */
    private final Map<String, ExpertDefinition> byDomain = new LinkedHashMap<>();

    public ExpertAgentFactory(Model model,
                              MvpGovernanceAssembler governance,
                              AgentProperties properties,
                              OrderService orderService,
                              RefundService refundService,
                              RefundEligibilityService eligibilityService) {
        this.model = model;
        this.governance = governance;
        this.properties = properties;
        byDomain.put("refund", new ExpertDefinition(
                "退款专家", "refund", REFUND_EXPERT_PROMPT,
                List.of(IntentGroups.REFUND),
                refundExpertTools(orderService, refundService, eligibilityService)));
    }

    /**
     * ★ 站 77：<b>退款专家的只读工具集</b>。
     *
     * <p>★ 为什么抽成静态方法：它让「专家工具面里只有只读工具」这条
     * <b>结构性保证</b>可以被单测直接断言（不必造 Model / 治理装配 / 数据源）。
     * ⇒ 断言落在真实工厂用的这一份，而不是测试里另造一份。</p>
     *
     * <p>⚠️ 刻意【不用】{@code RefundRequestTools}：它带着 {@code submit_refund_request}
     * （登记 = 面向用户的副作用），而框架的工具注册是<b>对象级</b>的
     * ⇒ 整个对象上的 {@code @Tool} 方法都会被注册进去
     * （★ 站77-08 的断言就是这么红的）。</p>
     */
    public static List<Object> refundExpertTools(OrderService orderService,
                                           RefundService refundService,
                                           RefundEligibilityService eligibilityService) {
        return List.of(
                new RefundTools(orderService, refundService),
                new RefundEligibilityTools(eligibilityService));
    }

    /** 取专家定义（域）。 */
    public ExpertDefinition definition(String domain) {
        if (domain == null) {
            return null;
        }
        return byDomain.get(domain.trim().toLowerCase());
    }

    /** 可用域（给模型的错误提示用）。 */
    public List<String> domains() {
        return List.copyOf(byDomain.keySet());
    }

    /**
     * 为一次派单构建专家 Agent。
     *
     * @param def       专家定义
     * @param sessionId 派生会话号（{@code <会话>#exp-<域>}）
     */
    public ReActAgent build(ExpertDefinition def, String sessionId) {
        Toolkit toolkit = new Toolkit();
        // ⚠️ ★ 专家的工具【不进任何业务组】：
        //   ① 不建组 ⇒ 工具面收窄时它们属于「不在任何组的工具」⇒ 永远保留
        //      （收窄规则见 ToolScopeMiddleware#narrow）；
        //   ② 更重要的是：专家工具面里【没有转人工 / 登记 / 收集】
        //      ⇒ 专家在结构上就不可能替用户做动作。
        for (Object tool : def.tools()) {
            toolkit.registerTool(tool);
        }
        ReActAgent.Builder builder = ReActAgent.builder()
                .name(def.name())
                .description("退款域专家：只读诊断退款进度与资格")
                .sysPrompt(def.sysPrompt())
                .model(model)
                .toolkit(toolkit)
                .defaultSessionId(sessionId)
                .maxIters(properties.resolvedMaxIters());
        // ★ 治理装配与主链路共用同一份（token 计量 / 脱敏 / 接地 / 审计都在）
        governance.applyTo(builder);
        // ⚠️ 刻意【不挂 stateStore】：专家状态不落库、随用随弃即无残留
        return builder.build();
    }

}
