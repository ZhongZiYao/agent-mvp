package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.agent.intent.IntentClassification;
import com.example.mvp.agent.intent.IntentClassifier;
import com.example.mvp.agent.tool.ToolGroups;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.ToolGroup;
import io.agentscope.core.tool.Toolkit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * ★ 站 50：<b>工具面按需激活</b>（对齐 customer_work 的 {@code JevToolScopeMiddleware}）。
 *
 * <p><b>解决的问题</b>：工具目录从 6 个涨到 20+ 个后，如果每轮都把全部工具的 schema
 * 发给模型，工具面就会吃掉大半个上下文预算（customer_work 24 工具时是 54%）。
 * 但「少做工具」不是答案 —— 客服 Agent 的价值恰恰在于工具全。
 *
 * <p><b>做法</b>：目录全量、暴露按需。
 * 工具按业务域分 {@link ToolGroups} 注册，模型每轮只看当前相关的组；
 * 本中间件在推理期把 {@code ReasoningInput.tools()} 收窄到这几组。
 *
 * <p><b>为什么先上规则而不是分类器</b>：规则零依赖、零延迟、可单测；
 * 分类器（ragent 的意图树 / customer_work 的 Jev 意图）会引入一次模型调用与一个置信度阈值，
 * 而阈值定错就会「该给工具时不给」。规则版先把「分组暴露」这件事跑通，
 * 后续把路由换成模型时，接口不用变。</p>
 *
 * <h3>★ 站 71：规则 → 规则 + 分类器（模型版路由）</h3>
 * <p>本类的接口<b>一行没改</b>（正如上面那段注释预告的）：规则仍然是 baseline，
 * 分类器是<b>可选增强</b>。</p>
 * <ul>
 *   <li><b>分类器没装配 / 开关关</b> ⇒ 走原路径，行为与改造前逐字一致；</li>
 *   <li><b>分类器给出明确意图</b> ⇒ <b>以它为准</b>（它能补规则的漏，也能纠规则的误）；</li>
 *   <li><b>分类器没结论</b>（other / 未命中结构化输出 / 超时 / 异常）⇒ <b>回落规则</b>
 *       —— 任何情况下都不能比改造前更差。</li>
 * </ul>
 * <p>⚠️ <b>为什么分类器要先于规则</b>：如果取并集，分类器就永远纠不了规则的误命中
 * （规则把「退款政策咨询」判成退款，并集里退款组还在）⇒ 引入分类器就没有意义。
 * 误伤（该给工具时不给）的风险用两件事兜：<b>降级回落规则</b> +
 * <b>两套结果都留痕</b>（{@link #CTX_INTENT} 与 {@link #CTX_SCOPE} 并存，站 72 的调用链观测能对比）。</p>
 *
 * <p>⚠️ 收窄只影响<b>暴露给模型的 schema</b>，不影响工具本身能否被调用 ——
 * 真正禁止的是工具内部的校验（如退款资格闸），那在工具里做。</p>
 */
public class ToolScopeMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(ToolScopeMiddleware.class);

    /** 本轮保留的工具组，写在上下文里给推理期用。 */
    public static final String CTX_SCOPE = "mvp.tool.scope";

    /**
     * ★ 站 72：<b>关键词规则本会给的组</b>（与 {@link #CTX_SCOPE} 并存）。
     *
     * <p>为什么要多留一份：站 72 要能回答「这一轮是规则路由的还是模型路由的、
     * <b>两者判得一样不一样</b>」—— 只留最终结果就看不出差异，
     * 「路由差异率」也就没有分母。</p>
     */
    public static final String CTX_RULE_SCOPE = "mvp.tool.ruleScope";

    /**
     * ★ 站 71：<b>本轮意图识别的结果</b>（含来源与降级原因），写在上下文里给观测方读。
     *
     * <p>为什么把「规则组」与「意图结果」都留在上下文里：站 72 的调用链观测要能回答
     * 「这一轮是规则路由的还是模型路由的、两者判得一样不一样」——
     * 只留最终结果就看不出差异，也就没有「分组误伤率」这个指标可算。</p>
     */
    public static final String CTX_INTENT = "mvp.intent.classification";

    /**
     * ★ 站 71：意图分类器（可选）。
     *
     * <p>没有它 ⇒ 本类退回纯关键词规则，行为与站 67 一致。</p>
     */
    private IntentClassifier classifier;

    /**
     * ★ 站 74：是否按当轮激活组<b>收窄提示词里的工具清单</b>（默认开）。
     *
     * <p><b>为什么要有这个开关</b>：这是一个<b>行为变更</b>（发给模型的提示词内容变了），
     * 而它的收益需要<b>同条件 A/B</b> 才能核对 ⇒ 必须能一键切回旧行为做对照。</p>
     *
     * <p>⚠️ ★ 站 74 的实测结论：<b>默认是【关】</b>。
     * 同条件 A/B（同样 3 个问题、各两轮）：</p>
     * <ul>
     *   <li>清单列全量（关）：prompt 合计 33679 / 33686，工具调用 <b>6</b> 次；</li>
     *   <li>清单按当轮收窄（开）：prompt 合计 35887 / 38564，工具调用 <b>8</b> 次。</li>
     * </ul>
     * <p>⇒ <b>收窄清单让模型「变瞎」⇒ 它用更多工具调用去探索 ⇒ 净 token 反而涨 10~15%</b>，
     * 而且有一轮出现了「工具不可用」（它按习惯去调清单里已经没有的工具）。
     * ⇒ 保留实现与开关（可复现的实验装置），<b>但不默认开</b>。</p>
     */
    private boolean promptNarrowEnabled = false;

    /** 设置是否收窄提示词工具清单。 */
    public void setPromptNarrowEnabled(boolean enabled) {
        this.promptNarrowEnabled = enabled;
    }

    /**
     * ★ 站 71：注入意图分类器（可选）。
     *
     * <p>用 setter 而不是构造参数：{@code new ToolScopeMiddleware()} 在测试里被直接调用
     * （站 7 的反面教材：加构造参数就是「改一处、动全身」）。</p>
     */
    public void setClassifier(IntentClassifier classifier) {
        this.classifier = classifier;
    }

    /** 全部业务组（收窄时逐个查）。 */
    static final List<String> ALL_GROUPS = List.of(
            ToolGroups.BASE, ToolGroups.ORDER, ToolGroups.REFUND, ToolGroups.AFTER_SALE,
            ToolGroups.COMPLAINT, ToolGroups.MEMBER, ToolGroups.PRODUCT);

    /** 关键词 → 业务组。顺序无关（命中即累加）。 */
    private static final String[][] RULES = {
            {ToolGroups.REFUND, "退款", "退钱", "申请退", "能退", "退单"},
            {ToolGroups.AFTER_SALE, "退货", "换货", "价保", "保价", "发票", "开票", "售后", "维修"},
            {ToolGroups.COMPLAINT, "投诉", "举报", "差评", "维权", "12315"},
            {ToolGroups.MEMBER, "积分", "会员", "等级", "权益", "账号", "登录", "密码", "登不上"},
            {ToolGroups.PRODUCT, "商品", "推荐", "有货", "有没有货", "优惠", "券", "库存", "参数", "款式", "补货"},
            {ToolGroups.ORDER, "订单", "物流", "快递", "发货", "地址", "取消", "催", "到哪", "几天到"},
    };

    @Override
    public int order() {
        return MvpMiddlewareOrders.TOOL_SCOPE;
    }

    @Override
    public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                    Function<AgentInput, Flux<AgentEvent>> next) {
        String userText = extractUserText(input);
        // ★ 站 71：没有分类器 ⇒ 保持原来的同步路径，行为与改造前逐字一致。
        if (classifier == null) {
            List<String> groups = scopeOf(userText);
            if (ctx != null) {
                ctx.put(CTX_SCOPE, groups);
                // ★ 站 72：规则组也要留一份（没有分类器时两者相同）
                ctx.put(CTX_RULE_SCOPE, groups);
            }
            return next.apply(input);
        }
        // ★ 站 71：分类器可用 ⇒ 本轮先分类一次（onAgent 每轮只跑一次，不是每个推理轮都跑）。
        //
        // ⚠️ 必须在 boundedElastic 上做：框架的 seedSystemMsg 在注册了任何覆写 onSystemPrompt 的
        //   中间件时，会同步 block 一条 Mono 流水线；分类器挂了注入防护（覆写 onSystemPrompt）
        //   ⇒ 在 Reactor 的非阻塞线程（reactor-http-nio-*）上调用会抛
        //   IllegalStateException: block() is not supported in thread reactor-http-nio-*。
        String userId = ctx == null ? null : ctx.getUserId();
        String sessionId = ctx == null ? null : ctx.getSessionId();
        return Mono.fromCallable(() -> classifier.classify(userId, sessionId, userText))
                .subscribeOn(Schedulers.boundedElastic())
                // ⚠️ defaultIfEmpty 不是可选的：Mono.fromCallable 返回 null 会变成【空流】，
                //   下游 flatMapMany 永远不执行 ⇒ 整轮无回复（customer_work 记过这个坑）。
                .defaultIfEmpty(IntentClassification.fallback("null-result"))
                .onErrorResume(e -> Mono.just(IntentClassification.fallback("error: " + e.getClass().getSimpleName())))
                .flatMapMany(result -> {
                    // ★ 分类器为准；没有结论 ⇒ 回落关键词规则（不能比改造前更差）。
                    List<String> ruleGroups = scopeOf(userText);
                    List<String> groups = result.usable() ? result.groups() : ruleGroups;
                    if (ctx != null) {
                        ctx.put(CTX_SCOPE, groups);
                        // ★ 站 72：规则组单独留一份 ⇒ 站 72 的调用链能对比两套路由
                        ctx.put(CTX_RULE_SCOPE, ruleGroups);
                        ctx.put(CTX_INTENT, result);
                    }
                    return next.apply(input);
                });
    }

    /**
     * ★ 站 74：<b>把系统提示词里的工具清单改写成「当轮实际暴露的那一份」</b>。
     *
     * <h3>为什么必须改</h3>
     * <p>提示词里的清单原本渲染的是<b>目录全量</b>（全部注册的工具名），
     * 而模型实际能调的是<b>当轮激活组</b> ⇒ <b>提示词 ⊃ 实际工具面</b>。
     * 后果有两个，都是站 71 真机撞见过的：</p>
     * <ul>
     *   <li>模型会叫调不到的工具 ⇒ 框架回 {@code Unauthorized tool call}
     *       ⇒ 白白多一轮，还容易让模型改口说「这个功能没开放」（<b>托词</b>）；</li>
     *   <li>站 71 的分类器把工具面收得更细（一个业务组），这个差距<b>只会更大</b>。</li>
     * </ul>
     *
     * <h3>★ 为什么能在这里改（探针实测）</h3>
     * <p>执行顺序是 {@code onAgent → onSystemPrompt → onReasoning}，
     * 且三个钩子<b>共用同一个 RuntimeContext</b>
     * ⇒ {@code onAgent} 里算好的 scope（{@link #CTX_SCOPE}）在这里<b>一定读得到</b>
     * ⇒ <b>不需要再算一次路由，也就不会多一次模型调用</b>。</p>
     *
     * <h3>★ 为什么清单用 narrow 的结果，而不是「激活组的 schema」</h3>
     * <p>{@link #narrow} 就是 {@code onReasoning} 里真正用来收窄工具面的那段代码
     * ⇒ <b>提示词清单与实际工具面同源</b>，以后改收窄规则时两边自动一起变，
     * 不会各改各的又漂移。</p>
     */
    @Override
    public reactor.core.publisher.Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String prompt) {
        List<String> groups = ctx == null ? null : ctx.get(CTX_SCOPE, List.class);
        Toolkit toolkit = toolkitOf(agent);
        if (!promptNarrowEnabled || groups == null || toolkit == null) {
            // 没算出路由（或拿不到工具集）⇒ 原样放行，【不猜】
            return reactor.core.publisher.Mono.just(prompt);
        }
        return reactor.core.publisher.Mono.just(rewriteToolSection(prompt, toolkit, groups));
    }

    /**
     * ★ 站 74：把提示词里的工具清单段替换成「当轮实际暴露的那一份」。
     *
     * @param prompt 原始系统提示词
     * @param toolkit 本轮的工具集
     * @param groups  本轮保留的工具组
     * @return 改写后的提示词；找不到清单段时原样返回
     */
    static String rewriteToolSection(String prompt, Toolkit toolkit, List<String> groups) {
        if (prompt == null || toolkit == null || groups == null) {
            return prompt;
        }
        int begin = prompt.indexOf(MvpAgentFactory.TOOL_SECTION_BEGIN);
        int end = prompt.indexOf(MvpAgentFactory.TOOL_SECTION_END);
        if (begin < 0 || end < 0 || end < begin) {
            return prompt;
        }
        // ★ 先把激活组设上（幂等；onReasoning 里还会再设一次）
        toolkit.setActiveGroups(groups);
        List<ToolSchema> exposed = narrow(toolkit, toolkit.getToolSchemas(), groups);
        if (exposed == null || exposed.isEmpty()) {
            exposed = toolkit.getToolSchemas();
        }
        List<String> names = new ArrayList<>();
        for (ToolSchema schema : exposed) {
            names.add(schema.getName());
        }
        String section = MvpAgentFactory.toolCapabilitySection(toolkit, names).strip();
        // ★ 补一句边界说明：系统提示词里还有一段【工具选择】是手写的诉求→工具名映射
        //   （「开票 → request_invoice」），清单收窄后那一段仍会提到本轮调不到的工具
        //   ⇒ 明确告诉模型「本轮只开放清单里的工具」，它才不会去试。
        section = section + "\n（★ 本轮只开放上面清单里的工具；清单里没有的能力，请直接转人工。）";
        return prompt.substring(0, begin) + section
                + prompt.substring(end + MvpAgentFactory.TOOL_SECTION_END.length());
    }

    @Override
    public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                        Function<ReasoningInput, Flux<AgentEvent>> next) {
        List<String> groups = ctx == null ? null : ctx.get(CTX_SCOPE);
        if (groups == null) {
            return next.apply(input);
        }
        try {
            Toolkit toolkit = toolkitOf(agent);
            // ★ 站 67：先【激活】本轮命中的组，再取工具面 ——
            //   原来只做「收窄 input.tools()」，而 input.tools() 里【只有默认激活组】的工具
            //   ⇒ after_sale / complaint / member / product 四组【从来没被模型看见过】
            //   ⇒ 路由命中了也没用（真机实测：模型调 request_invoice 被框架拒绝 ——
            //     「Unauthorized tool call: 'request_invoice' is not available」）。
            //
            //   ★ 激活用框架的 setActiveGroups（框架本来就有这个机制，站内没人用过）。
            //   ★ 竞态：toolkit 是【每个请求新建】的（工厂每次 create 一个 Agent + 一个 Toolkit）
            //     ⇒ 不会跨请求互相影响；同一请求内多轮推理各自按本轮的关键词重算 ⇒ 一致。
            if (toolkit != null) {
                toolkit.setActiveGroups(groups);
            }
            // ★ 站 67（★ 决定性的一处）：把激活组写进【状态的 ToolContextState】——
            //   框架执行期判定「这个工具可不可用」读的就是这里
            //   （javap 反编译 ToolExecutor#resolveActiveGroups：
            //     RuntimeContext.getAgentState().getToolContext().getActivatedGroups()），
            //   ⚠️ 不是 toolkit 的 activeGroups ⇒ 只调 setActiveGroups 不够
            //   ⇒ 真机症状：模型看得见 request_invoice（我们已让它看得见）、
            //     调它却被框架拒绝：「Unauthorized tool call: 'request_invoice' is not available」。
            //   ⇒ 两处都要写：toolkit（决定【看得见】）+ 状态（决定【调得动】）。
            if (ctx != null) {
                io.agentscope.core.state.AgentState agentState = ctx.getAgentState();
                if (agentState != null && agentState.getToolContext() != null) {
                    agentState.getToolContext().setActivatedGroups(new ArrayList<>(groups));
                }
            }
            List<ToolSchema> all = toolkit == null ? input.tools() : toolkit.getToolSchemas();
            List<ToolSchema> narrowed = narrow(toolkit, all, groups);
            if (narrowed == null) {
                return next.apply(input);
            }
            return next.apply(new ReasoningInput(input.messages(), narrowed, input.options()));
        } catch (Exception e) {
            log.warn("[tool-scope] 收窄失败，放行原工具面", e);
            return next.apply(input);
        }
    }

    /**
     * 规则路由：命中关键词的组 + 基础组；一个都没命中则用默认组。
     *
     * <p>基础组（知识检索 / 长期记忆 / 转人工）<b>始终保留</b> ——
     * 「查政策」「记住这个」「转人工」在任何一轮都可能是对的。</p>
     */
    static List<String> scopeOf(String userText) {
        Set<String> groups = new LinkedHashSet<>();
        groups.add(ToolGroups.BASE);
        if (userText != null && !userText.isBlank()) {
            String lower = userText.toLowerCase();
            for (String[] rule : RULES) {
                for (int i = 1; i < rule.length; i++) {
                    if (lower.contains(rule[i].toLowerCase())) {
                        groups.add(rule[0]);
                        break;
                    }
                }
            }
        }
        if (groups.size() == 1) {
            groups.addAll(ToolGroups.DEFAULT_ACTIVE);
        }
        return new ArrayList<>(groups);
    }

    /**
     * 收窄工具面；不需要或不能收窄时返回 null。
     *
     * <p>规则：<b>分组内</b>的工具只有落在保留组里才留；<b>不在任何组</b>的工具永远留
     *（元工具与未分组工具不该被业务路由误伤）。</p>
     */
    static List<ToolSchema> narrow(Toolkit toolkit, List<ToolSchema> tools, List<String> keepGroups) {
        if (toolkit == null || tools == null || tools.isEmpty() || keepGroups == null) {
            return null;
        }
        Set<String> grouped = new LinkedHashSet<>();
        Set<String> allowed = new LinkedHashSet<>();
        for (String group : ALL_GROUPS) {
            ToolGroup toolGroup = toolkit.getToolGroup(group);
            if (toolGroup == null) {
                continue;
            }
            grouped.addAll(toolGroup.getTools());
            if (keepGroups.contains(group) || ToolGroups.BASE.equals(group)) {
                allowed.addAll(toolGroup.getTools());
            }
        }
        List<ToolSchema> narrowed = tools.stream()
                .filter(tool -> allowed.contains(tool.getName()) || !grouped.contains(tool.getName()))
                .toList();
        // ★ 站 67：只有「一个工具都不剩」才放弃收窄。
        //   旧写法「数量没变就放弃」在【先激活】之后会把新激活的工具又还回去
        //   ⇒ 激活等于白做（这正是站 50 那套路由从未生效的原因之一）。
        if (narrowed.isEmpty()) {
            return null;
        }
        return narrowed;
    }

    private static Toolkit toolkitOf(Agent agent) {
        return agent instanceof ReActAgent reActAgent ? reActAgent.getToolkit() : null;
    }

    /** 取最后一条用户消息的文本作为本轮输入（与 {@code InjectionGuardMiddleware} 同一口径）。 */
    private static String extractUserText(AgentInput input) {
        if (input == null || input.msgs() == null || input.msgs().isEmpty()) {
            return null;
        }
        Msg last = input.msgs().get(input.msgs().size() - 1);
        return last == null ? null : last.getTextContent();
    }
}
