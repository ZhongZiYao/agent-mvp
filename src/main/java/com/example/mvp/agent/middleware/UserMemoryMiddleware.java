package com.example.mvp.agent.middleware;

import com.example.mvp.agent.context.AgentContextChars;
import com.example.mvp.config.LongTermMemoryProperties;
import com.example.mvp.memory.LongTermMemoryBlock;
import com.example.mvp.memory.LongTermMemoryConsent;
import com.example.mvp.memory.LongTermMemoryItem;
import com.example.mvp.memory.LongTermMemoryRecall;
import com.example.mvp.memory.LongTermMemoryRepository;
import com.example.mvp.security.CurrentUserContext;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * ★ 站 32 阶段三：<b>长期记忆注入</b>（读侧）—— 把这个用户「记得的事」放进上下文。
 *
 * <p>形状对齐 ragent 的 {@code AgentUserMemoryMiddleware}。</p>
 *
 * <h3>★ 插在哪：人设之后、第一条用户消息之前</h3>
 * <p>ragent 用 {@code personaBoundary(messages)} 算出「第一条非 SYSTEM 消息的下标」，
 * 记忆块就插在那儿。<b>这不是随便选的</b>：</p>
 * <ul>
 *   <li><b>插在人设之后</b> —— 记忆块以 {@code USER} 角色回填，
 *       排在系统提示词前面会被当成「用户的第一句话」，模型可能先答它；</li>
 *   <li><b>不能尾插</b> —— ragent 实测过：尾插会让上下文压缩永久失效
 *       （压缩的切点只落「用户轮起点」，尾插的记忆块永远在切点之后 ⇒ 每轮都被保留 ⇒ 压不动）。</li>
 *   <li>★ 本项目<b>只改上行列表、不改状态上下文</b> ⇒ 记忆块不进 state
 *       ⇒ 压缩根本看不到它 ⇒ 「尾插失效」这个问题<b>结构上不存在</b>。</li>
 * </ul>
 *
 * <h3>★ 为什么只读一次库</h3>
 * <p>快照缓存在 {@link RuntimeContext} 里（{@code get/put}）——
 * 一次对话里有多次推理（工具循环），每次都查库是纯浪费。
 * 而 {@code RuntimeContext} 是<b>每次调用一份</b> ⇒ 缓存只在<b>这一轮</b>内有效
 * ⇒ 下一轮对话会重新读库（记忆可能变了）。</p>
 *
 * <h3>★ 读库为什么挪到 boundedElastic</h3>
 * <p>读库是阻塞 JDBC，放在推理线程上会白占一个 worker；
 * 而且这一步<b>不在用户的关键路径上</b>（用户等的是答案，不是记忆）。</p>
 */
public class UserMemoryMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(UserMemoryMiddleware.class);

    /**
     * order：**在上下文压缩（110）之外** ⇒ 推理时先注入记忆、再压缩。
     *
     * <p>★ 为什么这个顺序：记忆块只改上行列表，压缩重建上行列表时会
     * 「取框架前缀 + 压缩后的上下文」⇒ 记忆块落在<b>前缀</b>里 ⇒ 压缩不会把它切掉。</p>
     */
    public static final int ORDER = 111;

    /**
     * 快照在 RuntimeContext 里的键（一次调用内只读一次库）。
     *
     * <p>★ 阶段三起，快照里存的是<b>召回结果</b>（该注入的那几条），不是全量记忆
     * ⇒ 缓存键也跟着改了名（旧的键名会让人误以为里面是全量）。</p>
     */
    public static final String SNAPSHOT_KEY = "__user_memory_recall__";

    private final LongTermMemoryRepository repository;
    private final LongTermMemoryProperties properties;
    private final LongTermMemoryRecall recaller = new LongTermMemoryRecall();

    public UserMemoryMiddleware(LongTermMemoryRepository repository, LongTermMemoryProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext context, ReasoningInput input,
                                        Function<ReasoningInput, Flux<AgentEvent>> next) {
        return Flux.defer(() -> dispatch(context, input, next));
    }

    private Flux<AgentEvent> dispatch(RuntimeContext context, ReasoningInput input,
                                      Function<ReasoningInput, Flux<AgentEvent>> next) {
        // ★ 开关关 ⇒ 直接放行（不去读库、不重建上行列表）
        if (!properties.resolvedEnabled()) {
            return next.apply(input);
        }
        LongTermMemoryItem.Snapshot cached = context == null ? null : context.get(SNAPSHOT_KEY);
        if (cached != null) {
            return next.apply(inject(input, cached));
        }
        // ★ 当前问题 = 最后一条【非记忆块】的用户消息
        //   （记忆块自己也是 USER 角色，不能把它当成问题）
        final String question = currentQuestion(input);
        // ★ 首轮才读库（阻塞 JDBC）⇒ 挪出推理线程
        return Mono.fromCallable(() -> recall(context, question))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(snapshot -> next.apply(inject(input, snapshot)));
    }

    /**
     * 读这个用户的记忆，并<b>按当前问题召回</b>出该注入的那几条。
     *
     * <p>★ 读库必须带身份：记忆表不在 DAO 过滤白名单里 ⇒ 拦截器会用
     * {@code CurrentUserContext.require()} 补条件 ⇒ 没有身份直接抛异常。
     * 而中间件跑在<b>推理线程</b>上（不是 HTTP 请求线程）⇒ ThreadLocal 身份不在。
     * ⇒ 显式带上。</p>
     *
     * <p>★ {@code topK = 0} ⇒ 不召回，全量注入（回到阶段三初版的行为）。</p>
     */
    private LongTermMemoryItem.Snapshot recall(RuntimeContext context, String question) {
        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return LongTermMemoryItem.Snapshot.empty();
        }
        try {
            // ★ 站 32 阶段四：用户关了记忆开关 ⇒ 本轮不注入（撤回即停止处理）
            LongTermMemoryConsent consent = CurrentUserContext.callWith(userId,
                    () -> repository.loadConsent(userId));
            if (consent != null && !consent.enabled()) {
                return LongTermMemoryItem.Snapshot.empty();
            }
            LongTermMemoryItem.Snapshot snapshot = CurrentUserContext.callWith(userId, () -> {
                List<LongTermMemoryItem> active = repository.listActiveItems(userId);
                LongTermMemoryItem.Snapshot recalled = recallFrom(active, question,
                        consent == null || consent.enabled());
                long identityCount = recalled.items().stream()
                        .filter(i -> i.category() == LongTermMemoryItem.Category.IDENTITY).count();
                log.info("[memory] 记忆召回：有效 {} 条（身份 {} 条），问题「{}」⇒ 注入 {} 条：{}",
                        active.size(), identityCount, abbreviate(question),
                        recalled.items().size(), recalled.contents());
                return recalled;
            });
            if (context != null) {
                context.put(SNAPSHOT_KEY, snapshot);
            }
            return snapshot;
        } catch (RuntimeException e) {
            // ★ 读记忆失败不能拖垮这一轮对话 ⇒ 本轮不带记忆块
            log.warn("[memory] 长期记忆读取失败，本轮不带记忆块，userId={}", userId, e);
            return LongTermMemoryItem.Snapshot.empty();
        }
    }

    /**
     * 按当前问题从有效记忆里召回该注入的那几条（<b>纯函数</b>，便于单测）。
     *
     * <p>★ {@code topK = 0} ⇒ 不召回，全量注入。</p>
     */
    public LongTermMemoryItem.Snapshot recallFrom(List<LongTermMemoryItem> active, String question,
                                                   boolean consentEnabled) {
        // ★ 开关关 ⇒ 一条都不注入（撤回即停止处理）
        if (!consentEnabled) {
            return LongTermMemoryItem.Snapshot.empty();
        }
        if (properties.resolvedRecallTopK() <= 0) {
            return new LongTermMemoryItem.Snapshot(active);
        }
        List<LongTermMemoryItem> recalled = recaller.recall(active, question,
                properties.resolvedRecallTopK(), properties.resolvedRecallMinGrams(),
                properties.resolvedRecallRareRatio());
        return new LongTermMemoryItem.Snapshot(recalled);
    }

    /**
     * 当前问题 = 最后一条<b>非记忆块</b>的用户消息。
     *
     * <p>★ 为什么不能取「最后一条消息」：工具循环中间的那次推理，
     * 最后一条是工具结果；而<b>本轮的问题</b>始终是最后一条用户消息。</p>
     */
    static String currentQuestion(ReasoningInput input) {
        List<Msg> messages = input.messages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg msg = messages.get(i);
            if (msg.getRole() == MsgRole.USER && !isMemoryBlock(msg)) {
                return msg.getTextContent();
            }
        }
        return null;
    }

    /** 日志里的问题要短。 */
    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= 30 ? text : text.substring(0, 30) + "…";
    }

    /**
     * 把记忆块插进上行列表。
     *
     * <p>★ <b>先剔除旧记忆块再插入</b> ⇒ 幂等：
     * 「这轮没有记忆了」时也要把上一轮注入的块清掉（否则模型会一直看着过期记忆）。</p>
     */
    ReasoningInput inject(ReasoningInput input, LongTermMemoryItem.Snapshot snapshot) {
        // ★ 开关关 ⇒ 原样返回（不在这里做剔除：开关是启动期配置，
        //   「开着时注入过、关掉后还残留」这种状态不会出现）。
        if (!properties.resolvedEnabled()) {
            return input;
        }
        List<Msg> messages = input.messages();
        boolean stale = messages.stream().anyMatch(UserMemoryMiddleware::isMemoryBlock);
        if (!stale && !snapshot.hasItems()) {
            return input;
        }
        List<Msg> rebuilt = new ArrayList<>(messages.size() + 1);
        for (Msg msg : messages) {
            if (!isMemoryBlock(msg)) {
                rebuilt.add(msg);
            }
        }
        if (snapshot.hasItems()) {
            rebuilt.add(personaBoundary(rebuilt), buildMemoryMsg(renderWithinBudget(snapshot)));
        }
        return new ReasoningInput(rebuilt, input.tools(), input.options());
    }

    /**
     * 注入预算 —— 渲染后的字符数不能超过上限。
     *
     * <p>★ 正常情况下<b>写入门禁已经保证了不超</b>（容量控制发生在写入时），
     * 这里是<b>兜底</b>：万一库里出现了超限的数据（手工改过、配置调小了），
     * 这里从<b>最早</b>的开始丢，保证注入的一定装得下。</p>
     */
    private String renderWithinBudget(LongTermMemoryItem.Snapshot snapshot) {
        List<String> contents = new ArrayList<>(snapshot.contents());
        int max = properties.resolvedMaxChars();
        while (contents.size() > 1
                && LongTermMemoryBlock.render(contents).length() > max) {
            contents.remove(0);
        }
        String rendered = LongTermMemoryBlock.render(contents);
        if (rendered.length() > max) {
            // ★ 连一条都装不下 ⇒ 本轮不带记忆（而不是塞一个超限的块进去）
            log.warn("[memory] 单条记忆就超出注入预算（{} > {}），本轮不带记忆块", rendered.length(), max);
            return "";
        }
        return rendered;
    }

    /**
     * 人设边界 —— 第一条非 SYSTEM 消息的下标。
     *
     * <p>记忆块插在它<b>之前</b> ⇒ 顺序是「人设 → 记忆 → 用户的话」。</p>
     */
    private int personaBoundary(List<Msg> messages) {
        int index = 0;
        while (index < messages.size() && messages.get(index).getRole() == MsgRole.SYSTEM) {
            index++;
        }
        return index;
    }

    /** 记忆块消息（USER 角色 + 专用 name + 随机 id）。 */
    private Msg buildMemoryMsg(String block) {
        return Msg.builder()
                .id("user-memory-" + UUID.randomUUID().toString().replace("-", ""))
                .name(LongTermMemoryBlock.NAME)
                .role(MsgRole.USER)
                .textContent(block)
                .build();
    }

    /** 是不是记忆块。 */
    public static boolean isMemoryBlock(Msg msg) {
        return LongTermMemoryBlock.NAME.equals(msg.getName());
    }

    /** 记忆块占多少字符（供可观测用）。 */
    public static int blockChars(Msg msg) {
        return isMemoryBlock(msg) && msg.getTextContent() != null
                ? msg.getTextContent().length()
                : AgentContextChars.of(msg);
    }
}
