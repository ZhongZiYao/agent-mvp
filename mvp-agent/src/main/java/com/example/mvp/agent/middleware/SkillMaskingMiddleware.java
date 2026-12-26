package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.agent.entity.SkillDO;
import com.example.mvp.agent.skill.SkillService;
import com.example.mvp.agent.tool.LoadSkillTool;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Toolkit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * ★ 站 114（批次 C）：<b>技能工具的「遮蔽」</b>（加载手册前，工具不露给模型）。
 *
 * <h3>★ 它解决什么</h3>
 * <p>技能手册里勾的工具是<b>「先看手册再用」</b>的：比如退款流程要按手册的步骤来，
 * 不看手册直接调工具就会问错。所以：</p>
 * <ul>
 *   <li><b>G</b> = 所有启用技能勾的工具的并集；</li>
 *   <li><b>L</b> = 上下文里<b>已经加载过</b>的手册所勾的工具的并集；</li>
 *   <li>本轮遮蔽 {@code G − L} ⇒ 这些工具<b>不出现在给模型的工具列表里</b>。</li>
 * </ul>
 *
 * <h3>★ 为什么用「激活组」实现</h3>
 * <p>框架本来就有「工具组激活」这机制（{@code ToolContextState#setActivatedGroups}）
 * —— 而框架执行期判定「这个工具可不可用」读的就是它
 * ⇒ 所以遮蔽 = <b>不激活</b>那个组，<b>激活</b>就等于解锁
 * ⇒ 「看得见」与「调得动」两件事一次解决（框架自己保证一致）。</p>
 *
 * <h3>★ 为什么 L 从【上下文消息】里读，而不是从内存状态读</h3>
 * <p>手册是作为<b>工具结果</b>留在消息里的 ⇒ 上下文被压缩时手册会消失
 * ⇒ 工具跟着重新锁上（手册与工具同进同出）。
 * 而如果把 L 记在内存里，手册被压走了工具还开着 ⇒ 模型会用一本它已经看不到的手册的规则乱调。</p>
 */
@Component
public class SkillMaskingMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(SkillMaskingMiddleware.class);

    /** 本轮被遮蔽的工具（写进上下文 ⇒ 留痕与真机验收都看它）。 */
    public static final String CTX_MASKED_TOOLS = "mvp.skill.maskedTools";

    /** 本轮已加载的技能。 */
    public static final String CTX_LOADED_SKILLS = "mvp.skill.loadedSkills";

    private final SkillService skills;

    /**
     * ★ 可选依赖：没有数据库就没有技能 ⇒ 没有技能就【什么都不遮蔽】。
     * （装配器会自动收集容器里的 MiddlewareBase Bean ⇒ 这里做成 Bean 即可挂上链。）
     */
    public SkillMaskingMiddleware(ObjectProvider<SkillService> skills) {
        this.skills = skills == null ? null : skills.getIfAvailable();
    }

    @Override
    public int order() {
        // ★ 排在【上下文压缩】之后（110）⇒ 手册被压走时，工具跟着收回
        return MvpMiddlewareOrders.SKILL_MASKING;
    }

    @Override
    public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                        Function<ReasoningInput, Flux<AgentEvent>> next) {
        if (skills == null) {
            return next.apply(input);
        }
        try {
            List<SkillDO> enabled = skills.listEnabled();
            if (enabled.isEmpty()) {
                return next.apply(input);
            }
            // ★ L：上下文里已经加载过的手册
            Set<String> loaded = loadedSkillCodes(ctx);
            // ★ G − L：所有启用技能勾的工具，减去已加载技能勾的工具
            Set<String> gated = maskedTools(enabled, loaded, skills);

            if (ctx != null) {
                ctx.put(CTX_MASKED_TOOLS, new ArrayList<>(gated));
                ctx.put(CTX_LOADED_SKILLS, new ArrayList<>(loaded));
            }
            if (gated.isEmpty()) {
                return next.apply(input);
            }
            // ★ 从给模型的工具列表里去掉被遮蔽的
            List<ToolSchema> all = input.tools();
            List<ToolSchema> visible = new ArrayList<>();
            for (ToolSchema schema : all) {
                if (!gated.contains(schema.getName())) {
                    visible.add(schema);
                }
            }
            if (visible.size() == all.size()) {
                return next.apply(input);
            }
            log.info("[skill] 本轮遮蔽 {} 个工具（手册未加载）", gated.size());
            return next.apply(new ReasoningInput(input.messages(), visible, input.options()));
        } catch (Exception e) {
            log.warn("[skill] 遮蔽计算失败，放行原工具面", e);
            return next.apply(input);
        }
    }

    /**
     * ★ 遮蔽集 = G − L（★ 抽成静态方法 ⇒ 可单测）。
     *
     * @param enabled 启用的技能
     * @param loaded  上下文里已经加载过的技能标识
     */
    static Set<String> maskedTools(List<SkillDO> enabled, Set<String> loaded, SkillService skills) {
        Set<String> gated = new LinkedHashSet<>();
        for (SkillDO skill : enabled) {
            gated.addAll(skills.toolIdsOf(skill));
        }
        Set<String> unlocked = new LinkedHashSet<>();
        for (SkillDO skill : enabled) {
            if (loaded.contains(skill.getSkillCode())) {
                unlocked.addAll(skills.toolIdsOf(skill));
            }
        }
        gated.removeAll(unlocked);
        return gated;
    }

    /**
     * 从上下文消息里认出「已经加载过哪些手册」。
     *
     * <p>★ 判据：工具结果里带 {@link LoadSkillTool#LOADED_MARKER} 标记。</p>
     */
    static Set<String> loadedSkillCodes(RuntimeContext ctx) {
        Set<String> codes = new LinkedHashSet<>();
        if (ctx == null || ctx.getAgentState() == null) {
            return codes;
        }
        List<Msg> context = ctx.getAgentState().getContext();
        if (context == null) {
            return codes;
        }
        for (Msg msg : context) {
            if (msg == null) {
                continue;
            }
            for (ToolResultBlock block : msg.getContentBlocks(ToolResultBlock.class)) {
                if (block == null || !LoadSkillTool.TOOL_NAME.equals(block.getName())) {
                    continue;
                }
                for (io.agentscope.core.message.ContentBlock output : block.getOutput()) {
                    if (!(output instanceof TextBlock text)) {
                        continue;
                    }
                    String content = text.getText();
                    int at = content == null ? -1 : content.indexOf(LoadSkillTool.LOADED_MARKER);
                    if (at < 0) {
                        continue;
                    }
                    int from = at + LoadSkillTool.LOADED_MARKER.length();
                    int to = content.indexOf("」", from);
                    if (to > from) {
                        codes.add(content.substring(from, to));
                    }
                }
            }
        }
        return codes;
    }
}
