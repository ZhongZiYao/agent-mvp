package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.agent.tool.ToolRisk;
import com.example.mvp.agent.tool.ToolRiskRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ToolSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * ★ 站 51：<b>工具风险分级授权</b>。
 *
 * <p><b>做什么</b>：按 {@link ToolRiskRegistry} 的分级决定<b>这个能力这轮给不给模型</b>：
 * {@link ToolRisk#NEEDS_HUMAN} 级的工具（当前是「取消订单」）不暴露给模型，
 * 并在系统提示里说明「这类操作需人工确认，请改用转人工」。</p>
 *
 * <p><b>为什么用「不暴露」而不是「调用了再拒」</b>：授权语义下，
 * <b>模型看不到的能力就不会被规划出来</b>；而「先调了再拒」会留下一条悬空 tool_call
 * （模型等不到结果），容易把一次正常的业务咨询变成故障。
 * 真正需要「人批」的场景（金额阈值、投诉升级）属于下一站的审批闭环。</p>
 *
 * <p><b>与框架权限层的分工</b>：{@code Builder.permissionContext(...)} 给的是
 * 「配置即禁用」的粗粒度开关（{@code mvp-config} 规则）；
 * 本件给的是<b>按风险分级的默认授权</b>，两者叠加，后者更细。</p>
 *
 * <p>⚠️ fail-open：中间件自身异常时原样放行 —— 护栏故障不该让客服完全不可用。</p>
 */
public class ToolRiskAuthorizationMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(ToolRiskAuthorizationMiddleware.class);

    /** 本轮被门控（需人工）的工具名，写进上下文给系统提示用。 */
    public static final String CTX_GATED = "mvp.tool.risk.gated";

    private final boolean humanGatedEnabled;

    public ToolRiskAuthorizationMiddleware() {
        this(true);
    }

    /**
     * @param humanGatedEnabled 关掉后 {@code NEEDS_HUMAN} 级的工具照常暴露（用于演示真执行）
     */
    public ToolRiskAuthorizationMiddleware(boolean humanGatedEnabled) {
        this.humanGatedEnabled = humanGatedEnabled;
    }

    @Override
    public int order() {
        return MvpMiddlewareOrders.TOOL_RISK_AUTHORIZATION;
    }

    @Override
    public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                        Function<ReasoningInput, Flux<AgentEvent>> next) {
        if (!humanGatedEnabled || input == null || input.tools() == null || input.tools().isEmpty()) {
            return next.apply(input);
        }
        try {
            List<ToolSchema> tools = input.tools();
            List<ToolSchema> allowed = tools.stream()
                    .filter(tool -> ToolRiskRegistry.of(tool.getName()) != ToolRisk.NEEDS_HUMAN)
                    .collect(Collectors.toList());
            if (allowed.size() == tools.size()) {
                return next.apply(input);
            }
            List<String> gated = tools.stream()
                    .filter(tool -> ToolRiskRegistry.of(tool.getName()) == ToolRisk.NEEDS_HUMAN)
                    .map(ToolSchema::getName)
                    .collect(Collectors.toList());
            if (ctx != null) {
                ctx.put(CTX_GATED, String.join(",", gated));
            }
            log.info("[tool-risk] 本轮门控高风险工具: {}", gated);
            return next.apply(new ReasoningInput(input.messages(), allowed, input.options()));
        } catch (Exception e) {
            log.warn("[tool-risk] 风险分级授权异常，原样放行", e);
            return next.apply(input);
        }
    }

    @Override
    public Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String prompt) {
        String gated = ctx == null ? null : ctx.get(CTX_GATED, String.class);
        if (gated == null || gated.isBlank()) {
            return Mono.just(prompt);
        }
        String note = "\n【操作风险提示】" + gated
                + " 属于不可逆操作，需人工确认后执行；请改用 transfer_to_human 转接人工坐席，"
                + "并如实告知用户已转人工、不要承诺即时完成。";
        return Mono.just((prompt == null ? "" : prompt) + note);
    }
}
