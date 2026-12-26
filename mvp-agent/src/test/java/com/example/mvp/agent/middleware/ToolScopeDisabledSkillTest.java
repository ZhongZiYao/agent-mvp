package com.example.mvp.agent.middleware;

import com.example.mvp.agent.intent.IntentClassification;
import com.example.mvp.agent.intent.IntentGroups;
import com.example.mvp.agent.skill.ToolGroupConfigService;
import com.example.mvp.agent.tool.ToolGroups;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 113（批次 C）：<b>「停用的技能」真的不进工具面</b>。
 *
 * <p>★ 这是本批次的验收点：技能管理如果只是「配置存了但不生效」，
 * 那就是个假功能 ⇒ 所以这里钉住<b>行为</b>（路由结果里没有停用的组），不是页面能改。</p>
 */
class ToolScopeDisabledSkillTest {

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("s1").build();
    }

    private static AgentInput input(String text) {
        return new AgentInput(List.of(Msg.builder().role(MsgRole.USER).textContent(text).build()));
    }

    private static ToolScopeMiddleware middlewareWith(ToolGroupConfigService config) {
        ToolScopeMiddleware middleware = new ToolScopeMiddleware();
        com.example.mvp.agent.intent.IntentClassifier classifier =
                Mockito.mock(com.example.mvp.agent.intent.IntentClassifier.class);
        Mockito.when(classifier.classify(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(IntentClassification.classified(IntentGroups.REFUND,
                        List.of(ToolGroups.BASE, ToolGroups.REFUND)));
        middleware.setClassifier(classifier);
        middleware.setScopeNarrowEnabled(true);
        if (config != null) {
            middleware.setToolGroupConfig(config);
        }
        return middleware;
    }

    @Test
    @DisplayName("★ 站113-07：★ 技能被停用 ⇒ 路由结果里没有它（模型看不到、也调不到）")
    void disabledSkillIsDroppedFromScope() {
        ToolGroupConfigService config = Mockito.mock(ToolGroupConfigService.class);
        // ★ 顺序要紧：先给「默认都启用」，再把退款组单独置为停用
        //   （Mockito 后注册的匹配规则优先 ⇒ 反过来写会把具体那条覆盖掉）。
        Mockito.when(config.isEnabled(Mockito.anyString())).thenReturn(true);
        Mockito.when(config.isEnabled(ToolGroups.REFUND)).thenReturn(false);

        RuntimeContext ctx = ctx();
        middlewareWith(config).onAgent(null, ctx, input("我要退款"), i -> Flux.empty()).blockLast();

        List<String> scope = ctx.get(ToolScopeMiddleware.CTX_SCOPE);
        assertFalse(scope.contains(ToolGroups.REFUND), "★ 停用的技能不能留在工具面里：" + scope);
        assertTrue(scope.contains(ToolGroups.BASE), "★ 基础组不该被误伤：" + scope);
    }

    @Test
    @DisplayName("★ 站113-08：没有配置（没装数据库）⇒ 行为与加表之前完全一致")
    void withoutConfigBehaviorUnchanged() {
        RuntimeContext ctx = ctx();
        middlewareWith(null).onAgent(null, ctx, input("我要退款"), i -> Flux.empty()).blockLast();

        assertEquals(List.of(ToolGroups.BASE, ToolGroups.REFUND),
                ctx.get(ToolScopeMiddleware.CTX_SCOPE));
    }
}
