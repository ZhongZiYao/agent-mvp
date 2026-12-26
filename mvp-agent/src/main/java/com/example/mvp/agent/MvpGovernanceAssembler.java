package com.example.mvp.agent;

import com.example.mvp.agent.middleware.AuditTrailMiddleware;
import com.example.mvp.agent.middleware.FactGroundingMiddleware;
import com.example.mvp.agent.middleware.InjectionGuardMiddleware;
import com.example.mvp.agent.middleware.KnowledgeCitationMiddleware;
import com.example.mvp.agent.middleware.LoopGuardMiddleware;
import com.example.mvp.agent.middleware.RedactionMiddleware;
import com.example.mvp.agent.middleware.SensitiveWordMiddleware;
import com.example.mvp.agent.middleware.SelfCorrectionMiddleware;
import com.example.mvp.agent.middleware.ToolGuardMiddleware;
import com.example.mvp.agent.middleware.ToolResultMaskingMiddleware;
import com.example.mvp.agent.middleware.ToolRiskAuthorizationMiddleware;
import com.example.mvp.agent.middleware.ToolScopeMiddleware;
import com.example.mvp.agent.intent.IntentClassifier;
import com.example.mvp.core.trace.RequestContextHolder;
import com.example.mvp.agent.middleware.TurnTraceMiddleware;
import com.example.mvp.core.trace.TurnTraceSink;
import com.example.mvp.agent.config.AgentProperties;
import com.example.mvp.agent.config.GuardProperties;
import com.example.mvp.agent.config.SensitiveWordProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.middleware.FinalAnswerFilterMiddleware;
import io.agentscope.core.middleware.MiddlewareBase;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 站 3：<b>治理装配的唯一入口</b>。
 *
 * <p><b>为什么必须有这个类</b>（这不是框架要求，是工程教训）：
 * 同一个项目里出现过多次「某个治理能力只接在了当时被测试的那条对话路径上，
 * 另一条路径照常裸奔」的缺陷 —— 根因永远是<b>装配散落在多个入口各写一遍</b>。
 * 新增能力时改了 A 忘了 B，而<b>两边都不会报错</b>。
 *
 * <p>本类把装配收敛成唯一实现：所有构建 {@link ReActAgent} 的入口一律调
 * {@link #applyTo(ReActAgent.Builder)}，<b>新增治理能力只改这里一处</b>。
 *
 * <h3>站 3 新增的认知：挂载顺序 ≠ 执行顺序</h3>
 * <p>本类里治理中间件的<b>挂载先后</b>看起来有讲究，实际上<b>完全不影响执行顺序</b>：
 * 框架在 {@code ReActAgent.Builder#build()} 的最后一步会做一次
 * {@code middlewares.sort(Comparator.comparingInt(MiddlewareBase::order).reversed())}
 * —— <b>按 order() 降序重排</b>。所以：</p>
 * <ul>
 *   <li><b>不要自己预排序</b>：任何预排序都会被框架这次重排整体覆盖（白写）；</li>
 *   <li><b>执行顺序只由 order() 决定</b>：数值越大越靠外（入站先执行、出站后执行）；</li>
 *   <li>挂载顺序只在<b>order 值相同</b>时才有意义（同值保持注册顺序）。</li>
 * </ul>
 * <p>证据见 {@link MvpMiddlewareOrders} 的 javadoc，运行时验证见
 * {@code MiddlewareChainOrderTest}。</p>
 *
 * <p><b>对照生产级客服系统</b>：那边是 {@code AgentGovernanceAssembler}，
 * 结构逐段对应 —— 冲突策略、生命周期中间件、可观测中间件、人工确认中间件、
 * 可插拔中间件、框架自带的 {@code FinalAnswerFilterMiddleware}，
 * 再加一个 {@code contextFor(sessionId)} 统一 {@code (userId, sessionId)} 口径。
 * 差别在治理件的<b>规模</b>：那边 27 个（{@code MiddlewareOrders} 27 常量 ↔ 27 实现类），
 * 本 demo 只有 3 个 + 1 个站 2 的工具审计。</p>
 *
 * <p><b>框架在这一站给了什么</b>：{@code Builder.middleware(...)} 插槽 +
 * {@code MiddlewareBase} 接口（6 个方法全是 default）+ {@code order()} 排序契约 +
 * 框架自动注入的 {@code GracefulShutdownMiddleware}。
 * <b>框架没给</b>：任何一条治理策略、任何一种分层约定、任何「唯一入口」的强制机制
 * —— 唯一入口这件事，靠的是<b>项目自己的纪律和守卫测试</b>。</p>
 */
@Component
public class MvpGovernanceAssembler {

    private final AgentProperties properties;

    /** 可插拔中间件：容器里所有 {@link MiddlewareBase} Bean（本 demo 里没有外部 Bean，全是空的）。 */
    private final ObjectProvider<MiddlewareBase> pluggableMiddlewares;

    /** 自建治理件（站 3）：审计留痕 —— 最外。 */
    private final AuditTrailMiddleware auditTrail = new AuditTrailMiddleware();

    /** 自建治理件（站 3）：出站脱敏 —— 比审计更内。 */
    private final RedactionMiddleware redaction = new RedactionMiddleware();

    /** 自建治理件（站 14）：数字接地校验 —— 比脱敏更内（先修正、后脱敏）。 */
    private final FactGroundingMiddleware factGrounding = new FactGroundingMiddleware();

    /**
     * ★ 站 55：出站内容风控（敏感词拦截）—— 比脱敏更外、审计更内。
     *
     * <p>检查的是用户真正看到的那段文本；审计留痕里记的是拦下之后的版本。</p>
     */
    private final SensitiveWordMiddleware sensitiveWord;

    /**
     * ★ 站 57：模型→用户侧的自我纠错（完成态断言）。
     *
     * <p>补上「工具→模型」那一侧之外的另一半：模型自己编出来的完成态，不能直接出网。</p>
     */
    private final SelfCorrectionMiddleware selfCorrection;

    /** 自建治理件（站 3）：入站拦截 —— 命中即短路，不调用模型。 */
    private final InjectionGuardMiddleware injectionGuard = new InjectionGuardMiddleware();

    /** 自建中间件（站 2）：工具调用审计。 */

    /**
     * ★ 站 51：工具风险分级授权（{@code NEEDS_HUMAN} 级能力本轮不暴露）。
     */
    private final ToolRiskAuthorizationMiddleware toolRiskAuthorization = new ToolRiskAuthorizationMiddleware();

    /**
     * ★ 站 51：工具结果 PII 整形（喂给模型的那份里不夹手机号）。
     */
    private final ToolResultMaskingMiddleware toolResultMasking = new ToolResultMaskingMiddleware();

    /**
     * ★ 站 51：间接提示词注入防护（工具结果那一侧）。
     */

    /**
     * ★ 站 50：工具面按需激活。
     *
     * <p>工具目录全量、暴露按需 —— 每轮只把相关业务组的工具 schema 发给模型。</p>
     */
    private final ToolScopeMiddleware toolScope = new ToolScopeMiddleware();

    /**
     * ★ 站 54：知识引用标注与来源核对（答复里给出处、且出处必须本轮真的召回过）。
     */
    private final KnowledgeCitationMiddleware knowledgeCitation = new KnowledgeCitationMiddleware();

    /** 自建治理件（站 13）：工具入参护栏 —— 在工具执行前改写入参。 */
    private final ToolGuardMiddleware toolGuard;

    /** 自建治理件（站 13）：循环守卫 —— 观测整轮，重复调用与轮次耗尽。 */
    private final LoopGuardMiddleware loopGuard;

    /**
     * ★ 站 71：意图分类器（可选；未装配时工具面走纯关键词规则）。
     */
    private IntentClassifier intentClassifier;

    /**
     * ★ 站 72：轮次级调用链留痕（<b>最外层</b>）。
     */
    private final TurnTraceMiddleware turnTrace = new TurnTraceMiddleware();

    /** 框架自带的最终答复过滤。框架<b>不会自动注入</b>它，必须显式注册。 */
    private final FinalAnswerFilterMiddleware finalAnswerFilter = new FinalAnswerFilterMiddleware();

    /**
     * 供测试直接构造（工具面收窄默认开）。
     *
     * <p>★ 保留这个四参构造：测试里有几处直接 {@code new MvpGovernanceAssembler(...)}
     * （站 7 的教训：加构造参数就是「改一处、动全身」）。</p>
     */
    public MvpGovernanceAssembler(AgentProperties properties,
                                  GuardProperties guardProperties,
                                  SensitiveWordProperties sensitiveWordProperties,
                                  ObjectProvider<MiddlewareBase> pluggableMiddlewares) {
        this(properties, guardProperties, sensitiveWordProperties, pluggableMiddlewares, true);
    }

    /**
     * ★ 站 83：带【工具面收窄开关】的构造（Spring 走这个）。
     *
     * <p>★ 为什么要有这个开关：站 67 的「按需暴露」与站 71 的「意图分类路由」
     * <b>从来没有被量化过</b> ⇒ 有了它，评测就能做 A/B 对照，
     * 量出「按需收窄 vs 全量默认组」在答案质量、token、耗时上到底差多少。</p>
     */
    @org.springframework.beans.factory.annotation.Autowired
    public MvpGovernanceAssembler(AgentProperties properties,
                                  GuardProperties guardProperties,
                                  SensitiveWordProperties sensitiveWordProperties,
                                  ObjectProvider<MiddlewareBase> pluggableMiddlewares,
                                  @org.springframework.beans.factory.annotation.Value(
                                          "${mvp.tool.scope-narrow-enabled:true}") boolean scopeNarrowEnabled) {
        this.properties = properties;
        this.pluggableMiddlewares = pluggableMiddlewares;
        this.toolGuard = new ToolGuardMiddleware(guardProperties);
        this.loopGuard = new LoopGuardMiddleware(guardProperties);
        this.sensitiveWord = new SensitiveWordMiddleware(sensitiveWordProperties);
        this.selfCorrection = new SelfCorrectionMiddleware(guardProperties);
        this.toolScope.setScopeNarrowEnabled(scopeNarrowEnabled);
    }

    /**
     * 把全部治理件装配到给定的 Agent builder 上（对话 Agent）。
     *
     * <p><b>每一条建 Agent 的路径都必须调用本方法</b>；漏调不会被框架发现，
     * 只会被守卫测试 {@code AgentAssemblyAlignmentTest} 拦下。</p>
     */
    public void applyTo(ReActAgent.Builder builder) {
        applyTo(builder, AgentAssemblyScope.CONVERSATION);
    }

    /**
     * ★ 站 71：<b>按用途分档的治理装配</b>。
     *
     * <p>为什么引入分档：治理件不是越多越好，<b>要看产物形态</b>。
     * 意图分类器的产物是<b>结构化 JSON</b>，不是给用户看的文本 ⇒
     * 引用标注会把出处块塞进 JSON、内容风控会按用户可见文本的口径拦下摘要 ——
     * 两者都会破坏结构化输出（生产级客服系统在那边踩的是同一类坑：
     * 分类轮转述用户原话，命中答复安全闸门，在 {@code intent:<会话>} 上建出
     * 一张没人能接到用户的工单）。</p>
     *
     * <p>⚠️ <b>分档不等于「分类器不受治理」</b>：
     * 入站注入防护照挂（用户原文进分类器，注入尝试同样要拦），
     * 只是用<b>独立实例</b>，计数不与主链路互相污染。</p>
     *
     * @param scope 装配档位
     */
    public void applyTo(ReActAgent.Builder builder, AgentAssemblyScope scope) {
        // 会话状态并发写策略：放在装配器而不是各个工厂里，理由与中间件相同 ——
        // 多条建 Agent 的路径必须给出同一个策略，否则同一份会话状态在不同入口上表现不一致。
        builder.conflictPolicy(properties.resolvedConflictPolicy());

        if (scope == AgentAssemblyScope.INTENT_CLASSIFIER) {
            // 分类器专用档：只挂入站注入防护（独立实例 ⇒ 计数不污染主链路）。
            // ⚠️ 刻意【不挂】引用标注 / 内容风控 / 自我纠错 / 工具侧四件 ——
            //   理由见本方法 javadoc：它们会破坏结构化输出。
            builder.middleware(new InjectionGuardMiddleware());
            return;
        }

        // —— 站 3：自建治理件 ——
        // 这里的挂载先后【不影响】执行顺序（框架会按 order() 降序重排），
        // 但按「从外到内」的顺序书写，读代码的人一眼能对上语义。
        builder.middleware(turnTrace);       // order 160：轮次留痕，最外层，看整轮
        builder.middleware(auditTrail);      // order 150：审计，出站最后执行，记录最终发出的内容
        builder.middleware(sensitiveWord);   // order 126：内容风控，比审计更内 ⇒ 审计看到的是拦下后的版本
        builder.middleware(redaction);       // order 125：脱敏，比审计更内 ⇒ 审计看到的是脱敏后的版本
        builder.middleware(factGrounding);   // order 124：数字接地校验，比脱敏更内 ⇒ 先修正金额、后脱敏
        builder.middleware(knowledgeCitation);   // order 123：知识引用标注与来源核对
        builder.middleware(selfCorrection);      // order 122：自我纠错，纠正说明排在参考来源之前
        builder.middleware(toolRiskAuthorization); // order 121：风险分级，高风险能力本轮不给模型
        builder.middleware(injectionGuard);   // order 120：注入防护（入站短路 + 间接隔离标记）
        builder.middleware(toolGuard);       // order 118：工具入参护栏，在工具执行前改写入参
        builder.middleware(toolResultMasking); // order 119：工具结果 PII 整形，喂给模型的那份不带个人信息
        builder.middleware(toolScope);       // order 117：工具面按需激活，本轮只把相关组的工具暴露给模型
        builder.middleware(loopGuard);       // order 115：循环守卫，比脱敏更内 ⇒ 说明能补进收尾文本块

        // 框架自带中间件：最终答复过滤。
        // ⚠️ 站 16：**默认不挂** —— 实测它会把 delta 缓冲到整轮结束，打字机效果全没了。
        //   需要「只保留最终答复、丢掉工具调用前的中间叙述」时再打开。
        if (properties.resolvedFinalAnswerFilterEnabled()) {
            builder.middleware(finalAnswerFilter);
        }

        // 可插拔中间件：外部容器里的所有 MiddlewareBase Bean。
        // ⚠️ 这里【刻意不做预排序】：框架 build() 里会按 order() 降序重排一次，
        //    任何本地排序都会被整体覆盖。orderedStream() 只在 order 值相同时决定相对次序。
        if (pluggableMiddlewares != null) {
            pluggableMiddlewares.orderedStream().forEach(builder::middleware);
        }
    }

    /**
     * ★ 站 72：注入轮次留痕的落库口（可选）。
     *
     * <p>没有落库口（数据源没开）⇒ 只采集不落库，不影响对话。</p>
     */
    @Autowired(required = false)
    public void setTurnTraceSink(TurnTraceSink turnTraceSink) {
        this.turnTrace.setSink(turnTraceSink);
    }

    /**
     * 构造一次 Agent 调用的运行时上下文。
     *
     * <p><b>这两个值决定了框架内部按 {@code (userId, sessionId)} 缓存的对话状态
     * 落在哪个槽位上，因此绝不能写成常量</b> ——
     * 写成常量会让所有用户共用一份对话历史。
     *
     * <p>对照生产级客服系统：那边还往 {@code RuntimeContext} 里 {@code put} 了不少东西
     * （本轮会话标记、租户身份、org 维度命名空间），本 demo 只保留最基础的两个。</p>
     */
    public RuntimeContext contextFor(String userId, String sessionId) {
        RuntimeContext ctx = RuntimeContext.builder()
                .userId(userId)
                .sessionId(sessionId)
                .build();
        // ★ 站 72：把 HTTP 请求的 traceId 放进上下文 ——
        //   Agent 跑在 boundedElastic 上，ThreadLocal 跟不过去
        //   ⇒ 只能在这里（HTTP 线程上）取一次，放进上下文给中间件读。
        String httpTraceId = RequestContextHolder.getTraceId();
        if (httpTraceId != null && !httpTraceId.isBlank()) {
            ctx.put(TurnTraceMiddleware.CTX_HTTP_TRACE_ID, httpTraceId);
        }
        return ctx;
    }

    /**
     * ★ 站 71：装配档位。
     *
     * <p>同一条治理链，不同产物形态需要不同的子集 —— 详见
     * {@link #applyTo(ReActAgent.Builder, AgentAssemblyScope)}。</p>
     */
    public enum AgentAssemblyScope {
        /** 对话 Agent：全套治理件。 */
        CONVERSATION,
        /** 意图分类器：只挂入站注入防护。 */
        INTENT_CLASSIFIER
    }

    /**
     * ★ 站 71：注入意图分类器（可选）。
     *
     * <p>分类器把结果写进工具面中间件，中间件据此决定本轮暴露哪些工具组。
     * <b>用 setter 而不是构造参数</b>：本类在测试里有三处直接 {@code new MvpGovernanceAssembler(...)}
     * （站 7 记过的反面教材：加构造参数就是「改一处、动全身」）。</p>
     *
     * <p>⚠️ <b>为什么这里不会形成 Spring 循环依赖</b>：
     * 分类器对本装配器是<b>懒取</b>（{@code ObjectProvider}），
     * 构造期不解析 ⇒ 装配器 → 分类器 → 装配器 这条链在<b>构造期</b>是断的。
     * （Spring Boot 2.6 起默认禁止循环引用，直接注入会启动失败。）</p>
     */
    /**
     * ★ 站 113：<b>技能（工具组）配置</b> ⇒ 停用的技能不进工具面。
     *
     * <p>走 setter 而不是构造参数：它是<b>可选</b>的（没装数据库就没有），
     * 而本类的构造器被测试里几处直接调用。</p>
     */
    @Autowired(required = false)
    public void setToolGroupConfig(com.example.mvp.agent.skill.ToolGroupConfigService toolGroupConfig) {
        this.toolScope.setToolGroupConfig(toolGroupConfig);
    }

    @Autowired(required = false)
    public void setIntentClassifier(IntentClassifier intentClassifier) {
        this.intentClassifier = intentClassifier;
        this.toolScope.setClassifier(intentClassifier);
    }

    /**
     * 本装配器注册上去的全部中间件（<b>注册视角</b>，不是执行视角）。
     *
     * <p>用来给装配快照标注「这个中间件是谁挂上去的」。
     * <b>执行视角的链在 {@code agent.getMiddlewares()} 里</b> ——
     * 那是框架排序之后的真正生效顺序。</p>
     */
    public List<MiddlewareBase> selfRegistered() {
        return List.of(auditTrail, sensitiveWord, redaction, factGrounding, knowledgeCitation,
                selfCorrection, toolRiskAuthorization, injectionGuard, toolResultMasking, toolGuard,
                toolScope, loopGuard, finalAnswerFilter);
    }

    /** 站 3：自建的三个治理件，供真机观测与测试断言。 */
    public AuditTrailMiddleware auditTrail() {
        return auditTrail;
    }

    /** 站 3：脱敏中间件。 */
    public RedactionMiddleware redaction() {
        return redaction;
    }

    /** ★ 站 55：出站内容风控（敏感词拦截）中间件。 */
    public SensitiveWordMiddleware sensitiveWord() {
        return sensitiveWord;
    }

    /** ★ 站 57：模型→用户侧的自我纠错中间件。 */
    public SelfCorrectionMiddleware selfCorrection() {
        return selfCorrection;
    }

    /** 站 14：数字接地校验中间件。 */
    public FactGroundingMiddleware factGrounding() {
        return factGrounding;
    }

    /** 站 3：入站拦截中间件。 */
    public InjectionGuardMiddleware injectionGuard() {
        return injectionGuard;
    }

    /** 站 2：工具调用审计中间件。 */

    /** 站 13：工具入参护栏。 */
    public ToolGuardMiddleware toolGuard() {
        return toolGuard;
    }

    /** 站 13：循环守卫。 */
    public LoopGuardMiddleware loopGuard() {
        return loopGuard;
    }
}
