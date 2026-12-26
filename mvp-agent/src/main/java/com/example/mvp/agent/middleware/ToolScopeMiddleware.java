package com.example.mvp.agent.middleware;

import com.example.mvp.agent.AgentContextKeys;
import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.agent.intent.IntentClassification;
import com.example.mvp.agent.intent.IntentClassifier;
import com.example.mvp.agent.intent.IntentGroups;
import com.example.mvp.agent.intent.IntentSnippets;
import com.example.mvp.agent.slot.SlotFillingService;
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
 * ★ 站 50：<b>工具面按需激活</b>（对齐生产级客服系统的 {@code JevToolScopeMiddleware}）。
 *
 * <p><b>解决的问题</b>：工具目录从 6 个涨到 20+ 个后，如果每轮都把全部工具的 schema
 * 发给模型，工具面就会吃掉大半个上下文预算（生产级客服系统 24 工具时是 54%）。
 * 但「少做工具」不是答案 —— 客服 Agent 的价值恰恰在于工具全。
 *
 * <p><b>做法</b>：目录全量、暴露按需。
 * 工具按业务域分 {@link ToolGroups} 注册，模型每轮只看当前相关的组；
 * 本中间件在推理期把 {@code ReasoningInput.tools()} 收窄到这几组。
 *
 * <p><b>为什么先上规则而不是分类器</b>：规则零依赖、零延迟、可单测；
 * 分类器（参考实现的意图树 / 生产级客服系统的 Jev 意图）会引入一次模型调用与一个置信度阈值，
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
     * ★ 站 113：<b>技能（工具组）配置</b>（可选依赖）。
     *
     * <p>★ 作用：<b>停用的组不进本轮的工具面</b> ⇒ 模型既看不到它的 schema、也调不到它。
     * 没有它（没装数据库 / 表还没迁移）⇒ 行为与加这张表之前完全一致。</p>
     */
    private com.example.mvp.agent.skill.ToolGroupConfigService toolGroupConfig;

    /** 注入技能配置（★ 缺失 ⇒ 不做任何过滤）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setToolGroupConfig(com.example.mvp.agent.skill.ToolGroupConfigService toolGroupConfig) {
        this.toolGroupConfig = toolGroupConfig;
    }

    /**
     * 当前生效的默认激活组（★ 没有配置 ⇒ 代码里的常量）。
     */
    private List<String> defaultActiveGroups() {
        if (toolGroupConfig == null) {
            return ToolGroups.DEFAULT_ACTIVE;
        }
        try {
            return toolGroupConfig.defaultActiveGroups();
        } catch (Exception e) {
            return ToolGroups.DEFAULT_ACTIVE;
        }
    }

    /**
     * ★ 站 113：<b>剔除已停用的组</b>。
     *
     * <p>★ 为什么在【路由之后】剔除而不是在规则里过滤：路由判的是「这一轮该给哪些组」，
     * 启停判的是「哪些组现在还开着」⇒ 两件事分开判，最后合并
     * ⇒ 运营停一个技能，不会被任何一条路由规则绕过去。</p>
     */
    private Routing applyEnabled(Routing routing) {
        if (toolGroupConfig == null) {
            return routing;
        }
        List<String> kept = new ArrayList<>();
        for (String group : routing.groups) {
            boolean enabled;
            try {
                enabled = toolGroupConfig.isEnabled(group);
            } catch (Exception e) {
                enabled = true;
            }
            if (enabled) {
                kept.add(group);
            }
        }
        return kept.equals(routing.groups) ? routing : new Routing(kept, routing.source);
    }

    /**
     * ★ 站 75：<b>本轮路由的来源标签</b>（classifier / rule / rule-fallback）。
     *
     * <p>⚠️ <b>为什么要有这个 key</b>：路由判定（分组 + 来源）本来在 {@code onAgent} 里算，
     * 而调用链留痕（站 72）要记「这一轮是模型路由还是规则路由」——
     * 两处各写一份判定 ⇒ 必然漂移
     * （★ 真机实测就漂了：分类器明确判 {@code other}，留痕却记成 {@code rule-fallback}）。
     * ⇒ 现在<b>判定只做一次</b>，来源标签写进上下文，留痕直接读。</p>
     */
    public static final String CTX_ROUTING_SOURCE = "mvp.tool.routingSource";

    /**
     * ★ 站 75：<b>路由判定</b>（本轮保留哪些组 + 来源标签）——<b>唯一实现</b>。
     *
     * <p>三条口径：</p>
     * <ol>
     *   <li>分类器<b>明确判无关</b>（other）⇒ 只留基础组，来源 {@code classifier}
     *       ⇒ 无关问题不会去调订单/退款这些业务工具（<b>机制</b>，不是提示词措辞）；</li>
     *   <li>分类器给了可用结论 ⇒ 用它的组，来源 {@code classifier}；</li>
     *   <li>分类失败 / 没结论 ⇒ <b>回落关键词规则</b>，来源 {@code rule-fallback}。</li>
     * </ol>
     */
    static final class Routing {
        final List<String> groups;
        final String source;

        Routing(List<String> groups, String source) {
            this.groups = groups;
            this.source = source;
        }
    }

    /**
     * 路由判定（唯一实现）：{@code onAgent} 用来定工具面，留痕用来记来源。
     *
     * @param result     本轮意图结果（没有则按纯规则路由）
     * @param ruleGroups 关键词规则本会给的组（回落用）
     */
    static Routing routeOf(IntentClassification result, List<String> ruleGroups) {
        if (result == null) {
            return new Routing(ruleGroups, "rule");
        }
        if (result.source() == IntentClassification.Source.CLASSIFIER) {
            if (IntentGroups.OTHER.equals(result.intent())) {
                // ★ 站 75：明确判与服务范围无关 ⇒ 只留基础组
                //   （转人工 / 政策检索 / 长期记忆）⇒ 无关问题不会去调业务工具。
                return new Routing(List.of(ToolGroups.BASE), "classifier");
            }
            if (result.usable()) {
                return new Routing(result.groups(), "classifier");
            }
        }
        // 分类失败 / 没结论 ⇒ 回落规则（不能比改造前更差）
        return new Routing(ruleGroups, "rule-fallback");
    }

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
     * ★ 站 83：是否<b>按当轮意图收窄工具面</b>（默认开）。
     *
     * <p>★ 为什么要有这个开关：站 67 的「按需暴露」与站 71 的「意图分类路由」
     * <b>从来没有被量化过</b> —— 大家都相信它是对的，但没人量过
     * 「收窄 vs 全量默认组」在答案质量、token、耗时上差多少。
     * ⇒ 有了这个开关，评测就能做 A/B 对照（站 83）。</p>
     *
     * <p>关掉时用<b>默认激活组</b>（基础 + 订单 + 退款，站 50 定的那三个），
     * 也就是「不做按需收窄」的历史行为。</p>
     */
    private boolean scopeNarrowEnabled = true;

    /** 设置是否按当轮意图收窄工具面。 */
    public void setScopeNarrowEnabled(boolean enabled) {
        this.scopeNarrowEnabled = enabled;
    }

    // ★ 站 75：站 74 的「按当轮收窄提示词工具清单」开关与实现已一并撤回 ——
    //   实测负收益：收窄后模型看不见别的能力 ⇒ 多调 2 次工具去探索 ⇒ 净 token 反涨 10~15%。
    //   （详见 docs/notes/station74-prompt-tool-alignment.md）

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
        // ★ 站 90：把主 ctx 传进去 ⇒ 分类器把自己的耗时记进主链路的留痕
        return Mono.fromCallable(() -> classifier.classify(userId, sessionId, userText, ctx))
                .subscribeOn(Schedulers.boundedElastic())
                // ⚠️ defaultIfEmpty 不是可选的：Mono.fromCallable 返回 null 会变成【空流】，
                //   下游 flatMapMany 永远不执行 ⇒ 整轮无回复（生产级客服系统记过这个坑）。
                .defaultIfEmpty(IntentClassification.fallback("null-result"))
                .onErrorResume(e -> Mono.just(IntentClassification.fallback("error: " + e.getClass().getSimpleName())))
                .flatMapMany(result -> {
                    // ★ 站 75：路由判定只有这一份（routeOf）——
                    //   「留哪些组」与「来源标签」一起算出来，写进上下文；
                    //   留痕（站 72）直接读，不再各写一份判定（★ 真机实测漂过：
                    //   分类器明确判 other，留痕却记成 rule-fallback）。
                    List<String> ruleGroups = scopeOf(userText);
                    // ★ 站 83：收窄开关关 ⇒ 用【默认激活组】（不做按需收窄）
                    Routing routing = scopeNarrowEnabled
                            ? routeOf(result, ruleGroups)
                            : new Routing(defaultActiveGroups(), "rule-narrow-off");
                    // ★ 站 113：★ 停用的技能一律剔除（模型看不到、也调不到）
                    routing = applyEnabled(routing);
                    if (ctx != null) {
                        ctx.put(CTX_SCOPE, routing.groups);
                        // ★ 站 72：规则组单独留一份 ⇒ 站 72 的调用链能对比两套路由
                        ctx.put(CTX_RULE_SCOPE, ruleGroups);
                        ctx.put(CTX_INTENT, result);
                        ctx.put(CTX_ROUTING_SOURCE, routing.source);
                        // ★ 站 76：把「本轮意图」与「本轮该走哪张表单」写进上下文 ——
                        //   槽位收集工具据此路由（而不是自己在代码里写死表单名）。
                        //   ⚠️ 只有【分类器明确给出的结论】才算「跑过意图路由」：
                        //   降级（分类器失败）的 result.intent() 是 "other"，
                        //   若照抄它，工具会误判成「这个意图没有表单」而拒绝收集 ⇒ 打破旧行为。
                        //   ⇒ 降级时 intentName 必须是 null（= 没跑路由 ⇒ 工具回落默认表单）。
                        String intentName = result != null
                                && result.source() == IntentClassification.Source.CLASSIFIER
                                ? result.intent() : null;
                        ctx.put(AgentContextKeys.INTENT_NAME, intentName);
                        ctx.put(AgentContextKeys.SLOT_FORM,
                                SlotFillingService.formForIntent(intentName));
                    }
                    return next.apply(input);
                });
    }

    /**
     * ★ 站 75：<b>把系统提示词里的「本轮意图」段填成当轮诉求的应答规则</b>。
     *
     * <h3>为什么在这里填（而不是写死在提示词里）</h3>
     * <p>原先那段「诉求 → 工具名」映射是<b>手写</b>的：工具改名不会跟着变、
     * 点名的工具当轮未必可调、而且所有意图看到同一段规则。
     * ⇒ 改成按当轮意图取片段（{@link IntentSnippets}），
     * 片段只点【该意图组内】的工具 ⇒ 与工具面<b>同源</b>。</p>
     *
     * <h3>★ 为什么能在这里拿到意图</h3>
     * <p>执行顺序是 {@code onAgent → onSystemPrompt → onReasoning}，
     * 且三个钩子共用同一个 {@code RuntimeContext}（实测，见 {@code ProbeOrderTest}）
     * ⇒ {@code onAgent} 里算好的意图结果（{@link #CTX_INTENT}）在这里一定读得到。</p>
     */
    @Override
    public reactor.core.publisher.Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String prompt) {
        if (prompt == null) {
            return reactor.core.publisher.Mono.just(prompt);
        }
        IntentClassification intent = ctx == null ? null : ctx.get(CTX_INTENT, IntentClassification.class);
        // ★ 只有【分类器明确给出的结论】才用对应片段；降级（没跑成）⇒ 通用片段
        //   （通用片段不点名任何工具 ⇒ 不会与当轮工具面不一致）
        String snippet = intent != null && intent.source() == IntentClassification.Source.CLASSIFIER
                ? IntentSnippets.of(intent.intent())
                : IntentSnippets.GENERIC;
        return reactor.core.publisher.Mono.just(fillIntentSection(prompt, snippet));
    }

    /**
     * ★ 站 75：把提示词里的「本轮意图」占位段替换成片段。
     *
     * @param prompt  原始系统提示词
     * @param snippet 片段文本
     * @return 替换后的提示词；找不到占位段时原样返回
     */
    static String fillIntentSection(String prompt, String snippet) {
        if (prompt == null) {
            return null;
        }
        int begin = prompt.indexOf(IntentSnippets.INTENT_SECTION_BEGIN);
        int end = prompt.indexOf(IntentSnippets.INTENT_SECTION_END);
        if (begin < 0 || end < 0 || end < begin) {
            return prompt;
        }
        String body = snippet == null ? IntentSnippets.GENERIC : snippet.strip();
        return prompt.substring(0, begin + IntentSnippets.INTENT_SECTION_BEGIN.length())
                + "\n" + body + "\n"
                + prompt.substring(end);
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
