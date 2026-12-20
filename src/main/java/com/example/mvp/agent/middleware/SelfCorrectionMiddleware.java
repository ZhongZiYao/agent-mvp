package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpMiddlewareOrders;
import com.example.mvp.config.GuardProperties;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.TextBlockStartEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * ★ 站 57：<b>模型→用户侧的自我纠错</b>（完成态断言拦截）。
 *
 * <h3>它补的是缺口表里的哪一格</h3>
 * <p>本项目的护栏几乎都在「<b>工具→模型</b>」这一侧：
 * 数字接地（{@code FactGroundingMiddleware}）把真金额喂回给模型、
 * 工具结果整形（{@code ToolResultMaskingMiddleware}）把 PII 从模型眼前拿走、
 * 引用标注（{@code KnowledgeCitationMiddleware}）核对答复里的出处。
 * <b>缺的是「模型→用户」这一侧</b>：模型自己编出来的东西，直接就出网了。</p>
 *
 * <h3>★ 拦的是什么</h3>
 * <p><b>完成态断言</b>：模型对用户宣称「已退款 / 已到账 / 已发货 / 已取消 / 已开票」，
 * 而<b>本轮（或上下文里）的工具结果并没有这么说</b>。</p>
 *
 * <p>为什么这类话特别危险：本项目的纪律是<b>「只登记待人工复核的申请，不执行支付/发货/开票」</b>
 * （站 50 起）。所以「已为您退款」这种话<b>必然是编的</b> ——
 * 用户信了就是客诉与资金纠纷。而「您的订单已发货」这类<b>状态转述</b>是可以合法的
 * （查询工具真的返回了「已发货」），所以本件<b>不拦有据的转述</b>。</p>
 *
 * <p>判定口径与 customer_work 的 100 {@code SELF_CORRECTION} 同构：
 * <b>完成态断言必须能在工具结果里找到同样的完成态词</b>；找不到 ⇒ 判为凭空断言。</p>
 *
 * <h3>证据从哪来：<b>上下文里的全部工具结果</b></h3>
 * <p>证据取自 {@link #onReasoning} 的消息列表（{@link ToolResultBlock} 的输出文本），
 * <b>而不是只取本轮的</b>。原因很实际：多轮对话里模型常<b>不重新查</b>，
 * 直接依据上一轮查到的状态回答（「那它什么时候到？」⇒「它已发货」）。
 * 只看本轮工具结果会把这种<b>合法的跨轮转述</b>判成凭空断言 ⇒ 误伤 ⇒ 用户看到一句莫名的更正。</p>
 *
 * <h3>处置：<b>追加一条纠正说明</b>，不删模型原话</h3>
 * <ul>
 *   <li><b>不删</b>：流式路径上那句话可能已经到用户屏幕上了，收不回来；
 *       而「悄悄把模型的话改掉」比「说错了再更正」更不可信；</li>
 *   <li><b>追加</b>：纠正说明由系统生成、内容明确（这件操作本平台不执行 / 状态以订单页为准），
 *       用户读完不会被误导；</li>
 *   <li><b>两条出口各出现恰好一次</b>：复用 {@link AnswerAppendix}（站 13 留下的机制）——
 *       流式补在<b>文本块结束之前</b>，同步补在最终答复末尾。</li>
 * </ul>
 *
 * <p>⚠️ <b>fail-open</b>：本件内部异常时<b>原样放行</b>。
 * 与脱敏/敏感词的 fail-closed 刻意相反：本件的处置是<b>追加</b>不是<b>替换</b> ——
 * 漏一次只是少一句更正，误判一次却是在用户面前说错话。宁可漏，不可误。</p>
 *
 * <h3>★ 站 65：审批态断言（本件补的第二类断言）</h3>
 * <p>站 57 只拦【完成态】（已退款 / 已发货 / 已开票…），
 * 而站 59 把「人工审批闭环」做出来之后，<b>审批态</b>（已通过 / 已驳回）也成了模型会说的话
 * —— 但那时没人管它：模型说「审核已通过」而库里还挂着 {@code PENDING_REVIEW} 时，用户会被直接误导
 * （而且「批了吗」是客服被问得最多的问法之一）。
 * ⇒ 站 65 补两类断言：<b>审批通过</b> / <b>审批驳回</b>，
 * 词表照【三处状态文案的真实措辞】写 ⇒ <b>有据转述放行、凭空断言拦下</b>，与完成态同一套口径。</p>
 *
 * <h3>⚠️ 已知局限（词面方案的天花板）</h3>
 * <p>证据匹配是<b>轮次级、词面级</b>的，不区分对象：
 * 同一轮里别处出现过「已退款」，会给另一笔业务的断言提供假支撑（漏判）；
 * 反过来，跨轮的旧事实若已被上下文裁剪掉，也会误判。
 * 要做到对象级核对，得上结构化抽取 + 分类器（customer_work 那边是关键词 + Jev 语义补拦）。</p>
 */
public class SelfCorrectionMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(SelfCorrectionMiddleware.class);

    /** 本轮可见的「工具结果文本」在 {@link RuntimeContext} 里的键。 */
    static final String EVIDENCE_KEY = "mvp.self-correction.evidence";

    /** 单独补发纠正说明时所用的文本块标识。 */
    static final String CORRECTION_BLOCK_ID = "self-correction-notice";

    /**
     * 一类「完成态断言」。
     *
     * @param label      这一类的名字（日志与计数用）
     * @param claims     模型可能说出的<b>完成态词</b>（命中任意一个即视为做了这类断言）
     * @param evidence   <b>工具结果里出现即算有据</b>的完成态词
     * @param correction 判为凭空断言时追加给用户的纠正说明
     */
    private record Operation(String label, List<String> claims, List<String> evidence, String correction) {
    }

    /**
     * 各类完成态断言。
     *
     * <p><b>词表是照着本项目真实的工具输出写的</b>，不是凭空想的：</p>
     * <ul>
     *   <li>订单状态只有六种（{@code OrderService#describeStatus}）：
     *       待付款 / 已付款，等待仓库发货 / 已发货 / 已完成 / 已退款 / 已取消；</li>
     *   <li>催发货工具的输出是「<b>已登记</b>催发货请求」—— <b>不含「已发货」</b>，
     *       所以模型说「已为您发货」必然被判为凭空断言 ✔（这正是站 50 那条纪律的守门人）；</li>
     *   <li>退款登记工具的输出是「<b>已登记</b>退款申请」—— 同样不含完成态词。</li>
     * </ul>
     */
    private static final List<Operation> OPERATIONS = List.of(
            new Operation("退款",
                    List.of("已退款", "已经退款", "退款成功", "退款已成功", "退款已完成", "退款已处理",
                            "已完成退款", "款项已退", "已退至"),
                    List.of("已退款", "退款成功", "退款已完成", "已完成退款", "款项已退", "已退回"),
                    "（更正：退款尚未完成 —— 本平台只登记退款申请，实际打款由人工审核；"
                            + "请以退款进度为准，或转人工客服核对。）"),
            new Operation("到账",
                    List.of("已到账", "已退到账", "款项已到账"),
                    List.of("已到账", "已退款", "退款已完成", "已退回"),
                    "（更正：款项尚未到账 —— 本平台不执行打款，到账状态请以支付渠道为准；"
                            + "需要核实请转人工客服。）"),
            new Operation("发货",
                    List.of("已发货", "已经发货", "已寄出", "发货已寄出", "包裹已发出"),
                    List.of("已发货", "已寄出"),
                    "（更正：发货状态未得到查询结果支撑 —— 实际状态请以订单页为准；"
                            + "本平台不代为发货，需要发货请联系人工客服。）"),
            new Operation("取消",
                    List.of("已取消订单", "订单已取消", "已取消"),
                    List.of("已取消"),
                    "（更正：订单尚未取消 —— 本平台只在本平台置状态，不会调用支付渠道；"
                            + "如需确认请联系人工客服核对。）"),
            new Operation("开票",
                    // ★ 站 65：补「已开具」—— 发票的真实状态文案就是它
                    //   （InvoiceService#describeStatus：ISSUED → 「已开具」）
                    //   ⇒ 原来模型如实转述「已开具」会被判成「无据断言」⇒ 误伤用户
                    List.of("已开票", "发票已开", "已开发票", "已开具", "发票已开具"),
                    List.of("已开票", "发票已开", "已开具"),
                    "（更正：发票尚未开具 —— 本平台不代为开票，请联系人工客服处理。）"),
            // ★ 站 65：审批态断言（站 59 的人工审批闭环留下的缺口）——
            //   站 57 只拦【完成态】（已退款/已发货/…），而站 59 把「人工审批闭环」做出来之后，
            //   【审批态】（已通过 / 已驳回）也成了模型会说的话 —— 但那时没人管它：
            //   模型说「审核已通过」而库里其实还挂着 PENDING_REVIEW 时，用户会被直接误导
            //   （比完成态更常见：客服被问「批了吗」是最常见的问法之一）。
            //
            //   ★ 词表照【工具的真实输出】写（站 57 的纪律），三处状态文案：
            //     退款 RefundService#describeStatus：
            //       APPROVED →「审核已通过，等待退款执行（资金尚未到账…）」；REJECTED →「审核未通过」
            //     售后 AfterSaleService#describeStatus：
            //       APPROVED →「复核已通过（回寄/换货安排需另行确认…）」；REJECTED →「复核未通过」
            //     发票 InvoiceService#describeStatus：REJECTED →「申请未通过」；ISSUED →「已开具」
            //   ⇒ evidence 只收这三处出现过的词 ⇒ 「转述真实审批状态」放行、「凭空断言」拦下。
            new Operation("审批通过",
                    List.of("审核已通过", "复核已通过", "审批已通过",
                            "已通过审核", "已通过复核", "已通过审批",
                            "通过了审核", "通过了复核", "通过了审批",
                            "已批准", "已批复", "批复通过", "已批下来"),
                    List.of("审核已通过", "复核已通过"),
                    "（更正：审批结果未得到查询结果支撑 —— 本平台的退款/售后/发票申请都由人工复核，"
                            + "是否通过请以查询结果为准，需要核实请转人工客服。）"),
            new Operation("审批驳回",
                    List.of("审核未通过", "复核未通过", "审批未通过", "申请未通过",
                            "已驳回", "已被驳回", "驳回了", "被驳回"),
                    List.of("审核未通过", "复核未通过", "申请未通过"),
                    "（更正：审批结果未得到查询结果支撑 —— 本平台不代为审批，"
                            + "申请是通过还是被驳回请以查询结果为准，需要核实请转人工客服。）"));

    /**
     * <b>否定与条件词</b>：命中位置前面一小段里出现它们 ⇒ 那不是「断言」，只是「提到」。
     *
     * <p>★ 站 57 真机跑出来的<b>假阳性</b>：模型答「订单号不存在，<b>无法标记为已发货</b>」——
     * 它明明在<b>否认</b>，可「已发货」这三个字就在句子里 ⇒ 词面匹配判成「完成态断言」
     * ⇒ 用户收到一句莫名的「更正：发货状态未得到查询结果支撑」。
     * ⇒ 断言与提及，必须分开。</p>
     */
    private static final List<String> NEGATIONS = List.of(
            "不", "没", "未", "非",
            // ⚠️ 「无法」的第一个字是「无」不是「不」—— 真机那次的假阳性就栽在这儿。
            "无法",
            "若", "如果", "假如", "是否", "有没有", "能否", "可否");

    /** 否定/条件词的回看窗口（字符）。 */
    private static final int NEGATION_WINDOW = 6;

    private final boolean enabled;

    /** 追加过纠正说明的次数（可观测 + 单测断言）。 */
    private final AtomicInteger correctedCount = new AtomicInteger();

    /** 被纠正过的类别（可观测 + 单测断言）。 */
    private final List<String> correctedOperations = Collections.synchronizedList(new ArrayList<>());

    public SelfCorrectionMiddleware(GuardProperties properties) {
        GuardProperties.SelfCorrection cfg = properties == null
                ? GuardProperties.defaultSelfCorrection()
                : properties.resolvedSelfCorrection();
        this.enabled = cfg.resolvedEnabled();
        log.info("[self-correction] 模型→用户侧自我纠错：enabled={}", enabled);
    }

    @Override
    public int order() {
        return MvpMiddlewareOrders.SELF_CORRECTION;
    }

    /** 追加过纠正说明的次数。 */
    public int correctedCount() {
        return correctedCount.get();
    }

    /** 被纠正过的类别（按出现顺序）。 */
    public List<String> correctedOperations() {
        synchronized (correctedOperations) {
            return List.copyOf(correctedOperations);
        }
    }

    // ------------------------------------------------------------------
    // 证据采集：上下文里的全部工具结果
    // ------------------------------------------------------------------

    @Override
    public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                        Function<ReasoningInput, Flux<AgentEvent>> next) {
        if (ctx != null && input != null && input.messages() != null) {
            // 每次推理都会覆盖 —— 最后一次推理看到的上下文最全（含本轮工具结果）✔
            ctx.put(EVIDENCE_KEY, collectEvidence(input.messages()));
        }
        return next.apply(input);
    }

    /** 把上下文里所有工具结果的正文收成一段文本。 */
    static String collectEvidence(List<Msg> messages) {
        StringBuilder evidence = new StringBuilder();
        for (Msg msg : messages) {
            if (msg == null) {
                continue;
            }
            for (ToolResultBlock result : msg.getContentBlocks(ToolResultBlock.class)) {
                List<ContentBlock> output = result.getOutput();
                if (output == null) {
                    continue;
                }
                for (ContentBlock block : output) {
                    if (block instanceof TextBlock text && text.getText() != null) {
                        evidence.append(text.getText()).append('\n');
                    }
                }
            }
        }
        return evidence.toString();
    }

    // ------------------------------------------------------------------
    // 出站判定
    // ------------------------------------------------------------------

    @Override
    public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                    Function<AgentInput, Flux<AgentEvent>> next) {
        if (!enabled) {
            return next.apply(input);
        }
        return Flux.defer(() -> {
            TurnState state = new TurnState();
            return next.apply(input).concatMap(event -> observe(event, state, ctx));
        });
    }

    private Flux<AgentEvent> observe(AgentEvent event, TurnState state, RuntimeContext ctx) {
        try {
            if (event instanceof TextBlockStartEvent blockStart) {
                state.openTextBlock = blockStart;
                return Flux.just(event);
            }
            if (event instanceof TextBlockDeltaEvent delta) {
                if (delta.getDelta() != null && !delta.getDelta().isEmpty()) {
                    state.textStreamed = true;
                    state.blockText.append(delta.getDelta());
                }
                return Flux.just(event);
            }
            if (event instanceof TextBlockEndEvent end) {
                return correctBeforeBlockEnd(end, state, ctx);
            }
            if (event instanceof AgentResultEvent result) {
                return correctFinalResult(result, state, ctx);
            }
            return Flux.just(event);
        } catch (Exception e) {
            // fail-open：本件的处置是【追加】不是【替换】——
            // 内部异常时原样放行，比在用户面前插一句错话安全。
            log.error("[self-correction] 自我纠错件内部异常，原样放行", e);
            return Flux.just(event);
        }
    }

    /** 流式路径：纠正补在<b>文本块结束之前</b>（外层按块缓冲的件等得到它）。 */
    private Flux<AgentEvent> correctBeforeBlockEnd(TextBlockEndEvent end, TurnState state,
                                                   RuntimeContext ctx) {
        String text = state.blockText.toString();
        state.blockText.setLength(0);
        state.openTextBlock = null;
        String correction = judge(text, evidence(ctx));
        if (correction == null) {
            return Flux.just(end);
        }
        state.correctionStreamed = true;
        count(correction);
        AnswerAppendix appendix = new AnswerAppendix(correction, CORRECTION_BLOCK_ID);
        return Flux.just(appendix.into(end.getReplyId(), end.getBlockId()), end);
    }

    /** 同步路径：纠正补在最终答复末尾。 */
    private Flux<AgentEvent> correctFinalResult(AgentResultEvent result, TurnState state,
                                                 RuntimeContext ctx) {
        Msg original = result.getResult();
        if (original == null) {
            return Flux.just(result);
        }
        String correction = judge(original.getTextContent(), evidence(ctx));
        if (correction == null) {
            return Flux.just(result);
        }
        count(correction);
        AnswerAppendix appendix = new AnswerAppendix(correction, CORRECTION_BLOCK_ID);
        Msg corrected = appendix.appendTo(original);
        if (state.correctionStreamed || !state.textStreamed) {
            return Flux.just(new AgentResultEvent(corrected));
        }
        // 流式那边没补上（判定时机不同）⇒ 用悬空块补发一次，保证流式用户也看得到
        state.correctionStreamed = true;
        return Flux.fromIterable(appendix.closingBlock(state.openTextBlock))
                .concatWith(Flux.just(new AgentResultEvent(corrected)));
    }

    /**
     * 判定：文本里有没有「无据的完成态断言」。
     *
     * @return 需要追加的纠正说明；没有则返回 null
     */
    String judge(String text, String evidence) {
        if (text == null || text.isBlank()) {
            return null;
        }
        StringBuilder correction = new StringBuilder();
        List<String> labels = new ArrayList<>();
        for (Operation operation : OPERATIONS) {
            if (!asserts(operation, text)) {
                continue;
            }
            boolean supported = evidence != null
                    && operation.evidence().stream().anyMatch(evidence::contains);
            if (supported) {
                // ★ 转述工具真值 ⇒ 放行（与 customer_work 的「查过真实状态 ⇒ 放行」同口径）
                continue;
            }
            labels.add(operation.label());
            correction.append('\n').append(operation.correction());
        }
        if (correction.isEmpty()) {
            return null;
        }
        log.warn("[self-correction] 答复里的完成态断言没有工具结果支撑，已追加纠正说明：{}", String.join("、", labels));
        return correction.toString();
    }

    /**
     * 这一类在文本里是不是<b>被断言</b>了（而不是被提及）。
     *
     * <p>判定：命中词之前的一小段里没有否定/条件词。</p>
     */
    private static boolean asserts(Operation operation, String text) {
        for (String claim : operation.claims()) {
            int from = 0;
            while (true) {
                int index = text.indexOf(claim, from);
                if (index < 0) {
                    break;
                }
                if (!negated(text, index)) {
                    return true;
                }
                from = index + 1;
            }
        }
        return false;
    }

    /** 命中位置之前的一段里有没有否定/条件词。 */
    static boolean negated(String text, int at) {
        int from = Math.max(0, at - NEGATION_WINDOW);
        String window = text.substring(from, at);
        for (String marker : NEGATIONS) {
            if (window.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private void count(String correction) {
        correctedCount.incrementAndGet();
        for (Operation operation : OPERATIONS) {
            if (correction.contains(operation.correction())) {
                correctedOperations.add(operation.label());
            }
        }
    }

    private static String evidence(RuntimeContext ctx) {
        return ctx == null ? null : ctx.get(EVIDENCE_KEY, String.class);
    }

    /** 一次调用一份的状态 —— 不共享，避免并发会话互相串。 */
    private static final class TurnState {
        /** 当前文本块累积的正文（判定用，不改写它）。 */
        private final StringBuilder blockText = new StringBuilder();
        /** 尚未结束的文本块（补发纠正说明的兜底用）。 */
        private TextBlockStartEvent openTextBlock;
        /** 本轮是否出过正文增量。 */
        private boolean textStreamed;
        /** 纠正说明是否已经在流式路径补过（⇒ 同步路径不再补发悬空块）。 */
        private boolean correctionStreamed;
    }
}
