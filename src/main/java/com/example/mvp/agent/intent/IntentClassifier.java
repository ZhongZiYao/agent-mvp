package com.example.mvp.agent.intent;

import com.example.mvp.agent.AgentContextKeys;
import com.example.mvp.agent.ClassifierCallCounter;
import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.config.IntentProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.model.Model;
import io.agentscope.core.tool.Toolkit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * ★ 站 71：<b>模型意图分类器</b>（工具面路由的「模型版」）。
 *
 * <h3>它解决什么</h3>
 * <p>站 67 的工具面按需激活靠<b>关键词规则</b>（{@code ToolScopeMiddleware} 的 RULES 表）：
 * 命中关键词就激活对应工具组。规则的失效模式很明确 ——
 * <b>用户不按关键词说话，规则就漏</b>（"这东西我不想要了" 里没有「退款」两个字），
 * 于是模型看不见退款工具，只能闲聊。
 * 分类器补的就是这一段：<b>规则是 baseline，分类器是增强</b>。</p>
 *
 * <h3>★ 为什么单独建 Agent，绝不复用主 Agent</h3>
 * <p>这是 customer_work 踩过的坑（2026-09-24 那批），照搬结论：</p>
 * <ul>
 *   <li><b>不能复用主 Agent</b>：主 Agent 带着全部业务工具，分类时模型能直接调用
 *       {@code cancelOrder} / {@code submitReturn} 这类写操作 —— 分类本该是「只判断」，
 *       却在分类阶段就可能产生副作用；而且每轮分类都要付一遍全部工具 schema 的 token；</li>
 *   <li><b>不挂 stateStore</b>：按 {@code intent:<会话>} 读写状态会让上一次分类被加载进下一次
 *       的上下文，而这份状态没有清理入口 ⇒ 分类器<b>不挂</b>，框架退回实例内缓存，随用随弃即无残留；</li>
 *   <li><b>会话号隔离</b>：用 {@code intent:<会话>} 而不是真实会话号，
 *       分类的上下文不会串进用户对话。</li>
 * </ul>
 *
 * <h3>★ 为什么只挂「入站注入防护」，不挂全套治理件</h3>
 * <p>这是本项目与 customer_work 的一处<b>刻意分歧</b>，理由是产物形态不同：</p>
 * <ul>
 *   <li>分类器的产物是<b>结构化 JSON</b>，不是给用户看的文本 ⇒
 *       引用标注（{@code KnowledgeCitationMiddleware}）会把出处块塞进 JSON、
 *       内容风控（{@code SensitiveWordMiddleware}）会按用户可见文本的口径拦下摘要
 *       —— 两者都会<b>破坏结构化输出</b>；</li>
 *   <li>分类器<b>不调业务工具</b> ⇒ 工具风险授权 / 工具入参护栏 / 工具结果整形 / 工具面按需激活
 *       在它身上全无意义；</li>
 *   <li>⚠️ <b>自我纠错那条坑必须记住</b>：customer_work 的分类器输出里，
 *       {@code summary} 转述了用户原话（"用户反映客服称已退款但未到账"），
 *       结果命中了答复安全闸门的关键词，在 {@code intent:<会话>} 上建出一张
 *       <b>没人能接到用户的工单</b>。本项目对应的那件是 {@code SelfCorrectionMiddleware}
 *       —— 分类器不挂它，结构化输出就不会被改写。</li>
 *   <li><b>入站注入防护要挂</b>：用户原文进分类器，注入尝试同样要拦 ⇒ 挂一个
 *       <b>独立实例</b>（不与主链路共用），计数不互相污染。</li>
 * </ul>
 *
 * <h3>★ 为什么失败就回落，而不是报错</h3>
 * <p>分类器是<b>增强</b>不是<b>主链路</b>：超时、模型没吐结构化结果、意图不认识 ——
 * 全部降级为 {@link IntentClassification#fallback}，由调用方回落到关键词规则。
 * <b>任何情况下都不能比改造前更差</b>。</p>
 *
 * <p>⚠️ 对照 customer_work：那边降级是落到 {@code other} 并转人工；
 * 本项目不转人工 —— 转人工在本项目是一条<b>有副作用</b>的路（建工单），
 * 分类失败就转人工会把「模型抖了一下」变成「骚扰用户」。</p>
 */
@Component
@ConditionalOnProperty(name = "mvp.intent.classifier-enabled", havingValue = "true")
public class IntentClassifier {

    private static final Logger log = LoggerFactory.getLogger(IntentClassifier.class);

    /** 分类会话号前缀 —— 与真实会话隔开。 */
    public static final String INTENT_SESSION_PREFIX = "intent:";

    /** 分类器系统提示词：只分类、不作答、不办理业务（它手里也没有业务工具）。 */
    private static final String INTENT_CLASSIFIER_PROMPT = """
            你是电商客服系统的意图分类器，只负责判断用户消息的意图，不回答问题，也不办理任何业务。
            每次都必须调用一次生成结构化响应的工具输出结果，不要直接用文本回答。
            intent 字段只能取以下之一：
            consult（政策咨询）/ order（订单与物流）/ refund（退款）
            / after_sale（退货换货价保发票等售后）/ complaint（投诉与工单）
            / member（会员与账号）/ product（售前导购与商品）/ other（以上都不是）。
            summary 用一句话概括用户诉求，不要复述整段原文。
            """;

    private final Model model;
    private final IntentProperties properties;

    /**
     * 治理装配器（懒取）。
     *
     * <p>⚠️ 为什么是 {@link ObjectProvider} 而不是直接注入：
     * 装配器要用 setter 拿到本分类器（好让工具面中间件能调用它），
     * 本分类器又要用装配器来装配自己 —— 直接注入就是<b>构造期循环依赖</b>，
     * Spring Boot 2.6 起默认禁止循环引用，启动直接失败。
     * 用懒取把「装配器」推迟到真正分类那一刻再解析，环就断在构造期之外。</p>
     */
    private final ObjectProvider<MvpGovernanceAssembler> governanceProvider;

    public IntentClassifier(Model model,
                             IntentProperties properties,
                             ObjectProvider<MvpGovernanceAssembler> governanceProvider) {
        this.model = model;
        this.properties = properties;
        this.governanceProvider = governanceProvider;
    }

    /**
     * 分类一次。
     *
     * <p><b>调用方必须保证当前线程允许阻塞</b>（Reactor 的非阻塞线程上 block 会抛
     * {@code IllegalStateException}）—— 框架侧的原因见
     * {@code ReActAgent#seedSystemMsg}：只要注册了覆写 {@code onSystemPrompt} 的中间件，
     * {@code call()} 内部就会同步 block 一条 Mono 流水线。
     * 本类的调用方（{@code ToolScopeMiddleware}）把它放在
     * {@code Mono.fromCallable(...).subscribeOn(boundedElastic())} 里，正是为此。</p>
     *
     * @param userId    真实用户 id（只用于状态槽位，分类器不落状态）
     * @param sessionId 真实会话号（分类会话号由本类加前缀派生）
     * @param userText  用户本轮原文
     * @return 分类结果；任何异常/未命中都返回降级结果（{@code groups} 为空）
     */
    public IntentClassification classify(String userId, String sessionId, String userText) {
        return classify(userId, sessionId, userText, null);
    }

    /**
     * ★ 站 90：<b>带计数的分类</b>（把自己的耗时记进主链路的留痕）。
     *
     * <p>★ 为什么必须量它：分类器是<b>前置调用</b> ⇒ 它的耗时落在用户的等待里，
     * 而在此之前<b>系统里没有任何地方单独记它</b>
     * ⇒ 「分类器值不值得开」没有成本数据。</p>
     *
     * @param mainCtx 主链路的上下文（计数器在这里；可为 null ⇒ 不计数）
     */
    public IntentClassification classify(String userId, String sessionId, String userText,
                                        RuntimeContext mainCtx) {
        return classifyInternal(userId, sessionId, userText, mainCtx);
    }

    /** ★ 站 90：把本次分类的耗时记进主链路的计数器。 */
    private void recordCost(RuntimeContext mainCtx, boolean ok, long costMs, int fallbackTokens) {
        if (mainCtx == null) {
            return;
        }
        Object holder = mainCtx.get(AgentContextKeys.CLASSIFIER_COUNTER);
        if (holder instanceof ClassifierCallCounter counter) {
            counter.record(ok, costMs);
            // ★ 站 95：【兜底】—— 中间件没记上（没收到 ModelCallEndEvent）时，
            //   才用答复里的 usage 补一次 ⇒ 两处不会重复计数（计数器非 0 就不补）。
            if (fallbackTokens > 0 && counter.totalTokens() == 0) {
                counter.addTokens(fallbackTokens);
            }
        }
    }

    private IntentClassification classifyInternal(String userId, String sessionId, String userText,
                                                RuntimeContext mainCtx) {
        if (!properties.resolvedClassifierEnabled()) {
            return fallback("disabled");
        }
        if (userText == null || userText.isBlank()) {
            return fallback("empty-input");
        }
        MvpGovernanceAssembler governance = governanceProvider.getIfAvailable();
        if (governance == null) {
            return fallback("no-governance-assembler");
        }
        String intentSessionId = INTENT_SESSION_PREFIX + (sessionId == null ? "unknown" : sessionId);
        // ★ 站 90：只有【真的要调模型】的那一段才计时 ——
        //   「分类器关着 / 输入为空 / 装配器缺失」这些早退路径【没调模型】，
        //   记进去会让人以为「分类器跑了还失败」⇒ 面板上的成本分母就歪了。
        final IntentClassification[] holder = new IntentClassification[1];
        // ★ 站 94：分类器自己烧的 token（它是独立 Agent ⇒ 不在主链路的 token 计数里）
        final int[] tokens = {0};
        long startedAt = System.nanoTime();
        try {
            holder[0] = callAndJudge(governance, userId, intentSessionId, userText, tokens, mainCtx);
            return holder[0];
        } finally {
            // ★ 站 90：成功与否【从结果推导】，不手工维护标志 ——
            //   手工标志就多一个「写反」的可能（★ 变异测试实测过这个坑）。
            recordCost(mainCtx, isSuccessful(holder[0]), (System.nanoTime() - startedAt) / 1_000_000L,
                    tokens[0]);
        }
    }

    /**
     * ★ 站 90：这次分类算不算成功。
     *
     * <p>（<b>推导</b>而不是手工标记 ⇒ 不存在「标志写反」这种错。）</p>
     */
    static boolean isSuccessful(IntentClassification result) {
        return result != null && result.source() == IntentClassification.Source.CLASSIFIER;
    }

    /**
     * ★ 站 90：真正调模型 + 判定的那一段。
     *
     * <p>（拆出来是为了让「计时」能包住【整个判定过程】，
     * 而不是只包住 {@code agent.call} —— 否则降级判定那部分耗时就会漏掉。）</p>
     */
    private IntentClassification callAndJudge(MvpGovernanceAssembler governance, String userId,
                                             String intentSessionId, String userText,
                                             int[] tokensHolder, RuntimeContext mainCtx) {
        try {
            ReActAgent agent = createAgent(governance, intentSessionId);
            RuntimeContext ctx = governance.contextFor(userId, intentSessionId);
            // ★ 站 95：把【同一个】计数器放进派生会话 ⇒
            //   分类器自己的中间件（ClassifierTokenMeter）能把 token 记到主链路的计数器上
            //   ⇒ 【失败/超时路径也记得到】（不依赖答复对象）
            if (mainCtx != null) {
                Object holder = mainCtx.get(AgentContextKeys.CLASSIFIER_COUNTER);
                if (holder != null) {
                    ctx.put(AgentContextKeys.CLASSIFIER_COUNTER, holder);
                }
            }
            String prompt = "请判断以下用户消息的意图，并调用工具输出结构化结果，不要直接用文本回答。"
                    + "待分类的用户消息：" + userText;
            Msg msg = agent.call(prompt, IntentResult.class, ctx)
                    .block(Duration.ofMillis(properties.resolvedClassifierTimeoutMs()));
            // ★ 站 94：把这次分类烧掉的 token 记下来（框架把它放在 Msg 的 usage 里）
            if (msg != null && msg.getUsage() != null) {
                io.agentscope.core.model.ChatUsage usage = msg.getUsage();
                tokensHolder[0] = usage.getInputTokens() + usage.getOutputTokens();
            }
            if (msg == null) {
                return fallback("null-msg");
            }
            if (!msg.hasStructuredData()) {
                // ⚠️ 框架已知限制：结构化输出走的是「把 generate_response 当普通工具塞给模型」的路径，
                // 框架不强制 tool_choice，模型这一轮没主动调它就不会有结构化数据。
                // 这不是异常，是该路径本身「不保证命中」⇒ 降级，不重试。
                return fallback("no-structured-output");
            }
            IntentResult result = msg.getStructuredData(IntentResult.class);
            if (result == null || result.intent() == null) {
                return fallback("null-structured-data");
            }
            List<String> groups = IntentGroups.scopeOf(result.intent());
            if (groups.isEmpty()) {
                // ★ 站 75：other 是【明确的「与服务范围无关」判定】，不是「分类失败」——
                //   两者必须分开：分类失败 ⇒ 回落规则（工具面给全，保守）；
                //   明确判无关 ⇒ 工具面只留基础组（无关问题不该去调订单/退款这些业务工具）。
                if (IntentGroups.OTHER.equals(result.intent())) {
                    IntentClassification other = IntentClassification.classified(
                            IntentGroups.OTHER, List.of());
                    log.info("[intent] 分类命中 intent=other（与服务范围无关）");
                    return other;
                }
                // 不认识的意图 ⇒ 回落规则（分类器没有结论，不等于「没有需求」）
                return fallback("intent=" + result.intent());
            }
            IntentClassification classified = IntentClassification.classified(result.intent(), groups);
            log.info("[intent] 分类命中 intent={} groups={}", result.intent(), groups);
            return classified;
        } catch (Exception e) {
            log.warn("[intent] 分类失败，降级回关键词规则：{}", e.toString());
            return fallback("error: " + e.getClass().getSimpleName());
        }
    }

    /**
     * 降级并留痕。
     *
     * <p><b>为什么降级也要打日志</b>：站 72 的调用链观测要能区分
     * 「分类器判了 other」与「分类器压根没跑成」——
     * 前者是模型判断，后者是我们的故障，两者的处置完全不同。
     * 不打这条日志 ⇒ 观测方会把两者混成同一个数字。</p>
     */
    private IntentClassification fallback(String reason) {
        log.info("[intent] 分类未命中，回落关键词规则：reason={}", reason);
        return IntentClassification.fallback(reason);
    }

    /**
     * 构建一次性的分类 Agent。
     *
     * <p>⚠️ <b>空工具集</b>是刻意的：结构化输出工具由框架在
     * {@code call(msg, Class, ctx)} 时临时注入；带着业务工具则等于让模型在分类阶段
     * 就能调用写操作（customer_work 的教训）。</p>
     *
     * <p>⚠️ <b>不挂 stateStore</b>：分类状态不落库，也不进真实会话。</p>
     */
    ReActAgent createAgent(MvpGovernanceAssembler governance, String intentSessionId) {
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("MvpIntentClassifier")
                .description("意图分类器：只判断意图，不作答不办理业务")
                .sysPrompt(INTENT_CLASSIFIER_PROMPT)
                .model(model)
                .toolkit(new Toolkit())
                .defaultSessionId(intentSessionId)
                .maxIters(properties.resolvedClassifierMaxIters());
        governance.applyTo(builder, MvpGovernanceAssembler.AgentAssemblyScope.INTENT_CLASSIFIER);
        // ★ 站 95：分类器自己的 token 计量（★ 不依赖答复 ⇒ 失败路径也能记）
        builder.middleware(new com.example.mvp.agent.middleware.ClassifierTokenMeter());
        return builder.build();
    }
}
