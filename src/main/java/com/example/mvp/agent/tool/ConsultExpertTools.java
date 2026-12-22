package com.example.mvp.agent.tool;

import com.example.mvp.agent.AgentContextKeys;
import com.example.mvp.agent.ExpertCallCounter;
import com.example.mvp.agent.expert.ExpertAgentFactory;
import com.example.mvp.agent.expert.ExpertDefinition;
import com.example.mvp.agent.intent.IntentClassification;
import com.example.mvp.agent.intent.IntentGroups;
import com.example.mvp.config.ExpertProperties;
import com.example.mvp.agent.middleware.ToolScopeMiddleware;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * ★ 站 77：<b>派单工具</b>（多 Agent 设计稿 P1：形态 C「派单工具」）。
 *
 * <h3>它做什么</h3>
 * <p>主 Agent 遇到「需要专业判断的退款子问题」时，把<b>一个具体的子问题</b>
 * 交给<b>退款专家</b>（一个独立的 Agent）跑一轮，拿到<b>结论</b>后由自己统一答复用户。</p>
 *
 * <h3>★ 三条硬约束</h3>
 * <ol>
 *   <li><b>专家不能直接出网</b>：专家的工具面里只有只读工具（查进度 / 判资格），
 *       没有登记、没有收集、没有转人工 ⇒ 它<b>做不了任何面向用户的动作</b>，
 *       只能交回一段结论。⇒ 结构性保证，不靠约定。</li>
 *   <li><b>失败必须可回退</b>：专家超时 / 抛异常 / 空结果 ⇒ 工具回一句明确说明，
 *       主 Agent 接着自己回答 ⇒ <b>本轮绝不因此中断</b>。</li>
 *   <li><b>路由有条件</b>：只有本轮意图被该专家受理时才允许派单；
 *       且派单工具本身挂在退款组 ⇒ 别的意图下模型<b>看不见</b>它。</li>
 * </ol>
 *
 * <h3>为什么工具挂在退款组而不是基础组</h3>
 * <p>挂基础组 ⇒ 每轮都看得见 ⇒ 模型随时能派 ⇒ 成本失控；
 * 挂退款组 ⇒ 只有退款意图下它才在工具面里 ⇒ 「不要每轮都派」由<b>工具面</b>保证。</p>
 */
@Component
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class ConsultExpertTools {

    private static final Logger log = LoggerFactory.getLogger(ConsultExpertTools.class);

    /** 派单超时（秒）—— 超时按失败回退，不拖住整轮。 */
    private static final int TIMEOUT_SECONDS = 30;

    private final ExpertAgentFactory expertFactory;
    private final ExpertProperties properties;

    public ConsultExpertTools(ExpertAgentFactory expertFactory, ExpertProperties properties) {
        this.expertFactory = expertFactory;
        this.properties = properties;
    }

    @Tool(
            name = "consult_expert",
            description = "当退款问题需要专业判断（能不能退、进度到哪、还缺什么条件）而你自己不确定时，"
                    + "把【一个具体的子问题】交给「退款专家」判断。"
                    + "参数：domain 固定填 refund；question 写清要专家回答的具体问题"
                    + "（例如「订单 SO202612220001 的退款资格是什么」），不要把用户原话整段丢过去。"
                    + "★ 专家只做只读判断：不会登记退款申请、不会收集信息、不会转人工、不会替你对用户说话；"
                    + "你拿到结论后由你统一答复用户。"
                    + "调用顺序：先用退款工具自己查，查不清或需要资格判断时再派单；不要每轮都派。")
    public String consultExpert(
            @ToolParam(name = "domain", description = "专家域，当前只有 refund（退款专家）")
            String domain,
            @ToolParam(name = "question", description = "要专家回答的具体子问题，写清订单号与要判断的点")
            String question,
            RuntimeContext context) {

        long start = System.nanoTime();
        // ★ 站 78：评测对照组 —— 派单被关掉时明确回一句，主 Agent 自己答
        if (properties != null && !properties.resolvedDispatchEnabled()) {
            return "派单能力当前未启用，请你自己回答用户。";
        }
        // ★ 站 80：★ 成本护栏 —— 单轮最多派 N 次。
        //   为什么要护栏：派一次的成本是实测的【+4.2 秒 / +45%】（站 79）
        //   ⇒ 模型反复派单 = 反复付这笔钱。
        ExpertCallCounter counter = counterOf(context);
        if (properties != null && counter != null
                && counter.count() >= properties.resolvedDispatchMaxCallsPerTurn()) {
            return "本轮派单次数已达上限（" + properties.resolvedDispatchMaxCallsPerTurn()
                    + " 次），请你自己回答用户。";
        }
        // ── ① 域校验 ────────────────────────────────────────────────
        ExpertDefinition def = expertFactory.definition(domain);
        if (def == null) {
            return "没有名为「" + domain + "」的专家。可用专家：" + expertFactory.domains()
                    + "。请自己回答用户。";
        }
        // ── ② 路由校验：本轮意图是否受理 ───────────────────────────────
        String intentName = context == null ? null : context.get(AgentContextKeys.INTENT_NAME, String.class);
        // ★ 站 80：意图白名单【先判】——它是比「专家受理」更严的一道门。
        //   顺序很关键：若放在受理校验之后，白名单永远轮不到（专家受理的意图 ⊆ 受理范围）
        //   ⇒ 白名单就成了「配了也不生效」的开关（★ 这正是本项目记过的「配了不生效的开关比没有开关更危险」）。
        if (properties != null && !properties.allowsIntent(intentName)) {
            return "本轮意图（" + (intentName == null ? "未判定" : intentName)
                    + "）不在派单白名单内，不能派单。请自己回答用户。";
        }
        if (intentName == null || !def.accepts(intentName)) {
            return "本轮意图（" + (intentName == null ? "未判定" : intentName)
                    + "）不由「" + def.name() + "」受理，不能派单。请自己回答用户。";
        }
        if (question == null || question.isBlank()) {
            return "派单必须写清要专家回答的具体子问题（question 不能为空）。请自己回答用户。";
        }

        // ── ③ 派生会话：状态与主会话隔离 ───────────────────────────────
        String baseSession = context == null ? null : context.getSessionId();
        String expertSession = (baseSession == null ? "exp" : baseSession) + "#exp-" + def.domain();
        RuntimeContext expertCtx = RuntimeContext.builder()
                .userId(context == null ? null : context.getUserId())
                .sessionId(expertSession)
                .build();
        // 专家自己的意图上下文 ⇒ 它的提示词片段也是退款片段（站 75 的片段机制复用）
        expertCtx.put(ToolScopeMiddleware.CTX_INTENT,
                IntentClassification.classified(IntentGroups.REFUND, java.util.List.of()));
        expertCtx.put(AgentContextKeys.INTENT_NAME, IntentGroups.REFUND);

        // ── ④ 跑专家（一轮） ───────────────────────────────────────────
        try {
            io.agentscope.core.ReActAgent expert = expertFactory.build(def, expertSession);
            Msg reply = expert.call(question, expertCtx)
                    .block(Duration.ofSeconds(TIMEOUT_SECONDS));
            String text = reply == null ? null : reply.getTextContent();
            if (text == null || text.isBlank()) {
                record(context, def.domain(), start, false);
                return "【退款专家没有给出结论】请你自己回答用户，不要凭空转述。";
            }
            record(context, def.domain(), start, true);
            return "【退款专家的结论】\n" + text.strip()
                    + "\n（★ 请据此统一答复用户；专家没有替你回复用户，也没有替你做任何动作）";
        } catch (Exception e) {
            // ★ 失败回退：绝不把异常抛给模型/主链路 ⇒ 主 Agent 接着自己回答
            record(context, def.domain(), start, false);
            log.warn("[expert] 派单失败 domain={} error={}", def.domain(), e.toString());
            return "【退款专家调用失败（" + e.getClass().getSimpleName()
                    + "）】请你自己回答用户，不要凭空转述。";
        }
    }

    /** 记一次派单（供站 72 的调用链留痕读）。 */
    private void record(RuntimeContext context, String domain, long startNanos, boolean ok) {
        long costMs = (System.nanoTime() - startNanos) / 1_000_000L;
        ExpertCallCounter counter = counterOf(context);
        if (counter != null) {
            counter.record(domain, costMs, ok);
        }
    }

    /** 取本轮的派单计数器（没有就说明这轮没开留痕，忽略即可）。 */
    private static ExpertCallCounter counterOf(RuntimeContext context) {
        if (context == null) {
            return null;
        }
        Object holder = context.get(AgentContextKeys.EXPERT_COUNTER);
        return holder instanceof ExpertCallCounter counter ? counter : null;
    }
}
