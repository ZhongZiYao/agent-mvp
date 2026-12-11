package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 记忆与上下文相关配置 —— <b>站 11 阶段 B6</b> 建立，<b>站 32 阶段一</b> 扩成「整轮上下文总预算」。
 *
 * <h3>★ 站 32 阶段一的核心变化：从「几个各管各的阈值」到「一个总预算派生两道门」</h3>
 * <p>改造前，本项目有 4 个互不相干的阈值（触发字符数 / 保留条数 / 摘要字数 / 回退单条字数），
 * <b>它们之间没有推导关系</b> ⇒ 调一个不会带动其它三个 ⇒ 「上下文预算」实际上不存在。</p>
 * <p>改造后（对齐 ragent 的 {@code AgentMemoryProperties}）：</p>
 * <pre>
 *   contextWindowChars（一轮上下文的总预算，字符）
 *        ├─ 裁剪门 = 0.5 × 预算   ── 过门就把【老工具结果】换成占位（不调模型）
 *        ├─ 压缩门 = 0.8 × 预算   ── 过门才调模型做摘要（更彻底，但花钱）
 *        └─ 保留段 = 0.2 × 预算   ── 压缩切点之后至少留这么多原文
 * </pre>
 * <p><b>为什么是 0.5 / 0.8 而不是各写一个数</b>：裁剪便宜（本地、不调模型）、
 * 压缩贵（一次模型调用 + 阻塞首字）⇒ 便宜的先做；留 0.2 的余量给压缩期间的模型调用，
 * 否则「压缩还没做完，上下文就先撑爆了」。</p>
 *
 * <h3>★ 遗留阈值仍然可用，但都退化为「显式覆盖」</h3>
 * <p>{@code compaction-trigger-chars} 等旧项一旦<b>显式配置</b>就优先于派生值，
 * 没配置才走推导 —— 这样老部署的行为不变，新部署只改一个数就能整体调。</p>
 *
 * <h3>★ 为什么压缩默认【关闭】、而裁剪默认【开启】</h3>
 * <p>压缩要<b>调一次模型</b>做摘要（有成本、有延迟），短对话完全不需要；
 * 而裁剪是<b>纯本地</b>的（只换占位、不调模型）⇒ 它是「上下文预算」真正落地的地方，
 * 默认开着才不浪费已经算出来的总预算。</p>
 *
 * @param compactionEnabled        是否启用上下文【压缩】（默认 false）
 * @param compactionTriggerChars   压缩门（字符数；显式配置时覆盖派生值）
 * @param compactionKeepMessages   压缩时至少保留最近多少条消息（字符口径之外的下限）
 * @param compactionSummaryMaxChars 摘要最多多少字符（显式配置时覆盖派生值）
 * @param compactionMaxMessageChars 遗留项：站 32 阶段一后不再使用（回退改为工具结果裁剪）
 * @param contextWindowChars       一轮上下文的总预算（字符，默认 8000）
 * @param trimTriggerRatio         裁剪门比例（默认 0.5）
 * @param compactTriggerRatio      压缩门比例（默认 0.8）
 * @param keepRecentRatio          保留段比例（默认 0.2）
 * @param keepRecentCycles         往前保几个已闭合的工具循环（默认 2）
 * @param evictableTools           允许裁剪的工具白名单（默认 search_policy）
 * @param trimEnabled              是否启用【裁剪】（默认 true）
 *
 * <p>★ <b>本 record 只能有【一个】构造器</b>（record 的规范构造器）。
 * 站 32 阶段一实测：给 record 加了第二个「便利构造器」之后，
 * <b>单元测试全绿、Spring 启动直接炸</b>：
 * {@code Failed to instantiate [MemoryProperties]: No default constructor found}
 * —— 绑定器看到多个构造器就不再走 record 的构造器绑定，改去找默认构造器。
 * 单测是直接 {@code new} 的，绕开了绑定路径 ⇒ <b>只有真机启动才暴露</b>。</p>
 */
@ConfigurationProperties(prefix = "mvp.memory")
public record MemoryProperties(
        Boolean compactionEnabled,
        Integer compactionTriggerChars,
        Integer compactionKeepMessages,
        Integer compactionSummaryMaxChars,
        Integer compactionMaxMessageChars,
        Integer contextWindowChars,
        Double trimTriggerRatio,
        Double compactTriggerRatio,
        Double keepRecentRatio,
        Integer keepRecentCycles,
        List<String> evictableTools,
        Boolean trimEnabled) {

    private static final int DEFAULT_TRIGGER_CHARS = 8_000;
    private static final int DEFAULT_KEEP_MESSAGES = 6;
    private static final int DEFAULT_SUMMARY_MAX_CHARS = 800;
    private static final int DEFAULT_MAX_MESSAGE_CHARS = 2_000;

    /**
     * ★ 站 32：一轮上下文的总预算（字符）。
     *
     * <p>⚠️ 站 32 阶段七：8000 → <b>100000</b>。
     * 依据：主对话模型是 MiniMax-M3.1（上下文 1M）⇒ 10 万字符（约 3~6 万 token）
     * 只占窗口的一小部分 ⇒ <b>让对话历史自然增长，不要过早动手裁剪/压缩</b>。
     * <br>⚠️ 但它仍然是<b>工程预算</b>，不是模型窗口：人设、工具 schema、输出预留
     * 不走这份账（与 ragent 同一口径）⇒ 填值时心里要有这个余量。</p>
     */
    private static final int DEFAULT_CONTEXT_WINDOW_CHARS = 100_000;

    /** 裁剪门：过半即动手（只换老工具结果正文）。 */
    private static final double DEFAULT_TRIM_TRIGGER_RATIO = 0.5D;

    /** 压缩门：裁剪顶不住才动手，余两成给压缩期间的模型调用。 */
    private static final double DEFAULT_COMPACT_TRIGGER_RATIO = 0.8D;

    /** 保留段：压缩切点之后至少留这么多原文。 */
    private static final double DEFAULT_KEEP_RECENT_RATIO = 0.2D;

    /** 往前保几个已完成的工具循环。 */
    private static final int DEFAULT_KEEP_RECENT_CYCLES = 2;

    /**
     * 允许裁剪的工具白名单。
     *
     * <p>★ 默认只有 {@code search_policy}：它是<b>可重新获取</b>的
     * （模型可以再检索一次），而订单状态、退款进度这类事实<b>不可重新获取</b>
     * （查了就是当时那一刻的快照）⇒ 裁掉它们等于让模型永远拿不到那份事实。</p>
     */
    private static final List<String> DEFAULT_EVICTABLE_TOOLS = List.of("search_policy");

    /** 摘要字数目标：预算的 1/10，夹进这个区间。 */
    private static final double SUMMARY_TARGET_RATIO = 0.1D;
    private static final int SUMMARY_TARGET_FLOOR = 400;
    private static final int SUMMARY_TARGET_CEIL = 2_000;

    /** 压缩是否启用（默认关）。 */
    public boolean resolvedCompactionEnabled() {
        return Boolean.TRUE.equals(compactionEnabled);
    }

    /**
     * 裁剪是否启用（默认开）。
     *
     * <p>★ 与 {@link #resolvedCompactionEnabled()} 相反：裁剪是纯本地的，
     * 不调模型、不花钱、不阻塞 ⇒ 默认开。</p>
     */
    public boolean resolvedTrimEnabled() {
        return trimEnabled == null || trimEnabled;
    }

    /** 一轮上下文的总预算（字符）。 */
    public int resolvedContextWindowChars() {
        return contextWindowChars == null || contextWindowChars <= 0
                ? DEFAULT_CONTEXT_WINDOW_CHARS : contextWindowChars;
    }

    /** 裁剪门（字符数）：预算的一半。 */
    public int resolvedTrimTriggerChars() {
        double ratio = trimTriggerRatio == null ? DEFAULT_TRIM_TRIGGER_RATIO : trimTriggerRatio;
        return (int) (resolvedContextWindowChars() * ratio);
    }

    /**
     * 压缩门（字符数）：预算的八成。
     *
     * <p>★ 遗留的 {@code compaction-trigger-chars} 显式配置时优先
     * （老部署行为不变）；没配置才走派生。</p>
     */
    public int resolvedCompactionTriggerChars() {
        if (compactionTriggerChars != null && compactionTriggerChars > 0) {
            return compactionTriggerChars;
        }
        double ratio = compactTriggerRatio == null ? DEFAULT_COMPACT_TRIGGER_RATIO : compactTriggerRatio;
        return (int) (resolvedContextWindowChars() * ratio);
    }

    /** 保留段（字符数）：预算的两成。 */
    public int resolvedKeepRecentChars() {
        double ratio = keepRecentRatio == null ? DEFAULT_KEEP_RECENT_RATIO : keepRecentRatio;
        return (int) (resolvedContextWindowChars() * ratio);
    }

    /** 压缩时保留最近多少条消息（作为字符口径之外的下限）。 */
    public int resolvedCompactionKeepMessages() {
        return compactionKeepMessages == null || compactionKeepMessages <= 0
                ? DEFAULT_KEEP_MESSAGES : compactionKeepMessages;
    }

    /** 往前保几个已闭合的工具循环。 */
    public int resolvedKeepRecentCycles() {
        return keepRecentCycles == null || keepRecentCycles <= 0
                ? DEFAULT_KEEP_RECENT_CYCLES : keepRecentCycles;
    }

    /** 允许裁剪的工具白名单。 */
    public List<String> resolvedEvictableTools() {
        return evictableTools == null || evictableTools.isEmpty()
                ? DEFAULT_EVICTABLE_TOOLS : List.copyOf(evictableTools);
    }

    /**
     * 摘要最大字符数。
     *
     * <p>★ 遗留项显式配置时优先；否则按预算的 1/10 推导
     * （8000 × 0.1 = 800，与改造前的默认值恰好一致 ⇒ 行为不跳变）。</p>
     */
    public int resolvedCompactionSummaryMaxChars() {
        if (compactionSummaryMaxChars != null && compactionSummaryMaxChars > 0) {
            return compactionSummaryMaxChars;
        }
        int derived = (int) (resolvedContextWindowChars() * SUMMARY_TARGET_RATIO);
        return Math.min(Math.max(derived, SUMMARY_TARGET_FLOOR), SUMMARY_TARGET_CEIL);
    }

    /**
     * 遗留项：站 32 阶段一后<b>不再用于回退</b>。
     *
     * <p>压缩失败的回退已改成「工具结果裁剪」（只换可重新获取的工具结果正文），
     * 不再「按条截断」—— 按条截断会把用户和助手的话拦腰砍断，
     * 上下文里出现半句话比「长一点但完整」危险得多。</p>
     *
     * @deprecated 站 32 阶段一后没有调用方；保留是为了兼容既有部署里已设置的环境变量。
     */
    @Deprecated
    public int resolvedCompactionMaxMessageChars() {
        return compactionMaxMessageChars == null || compactionMaxMessageChars <= 0
                ? DEFAULT_MAX_MESSAGE_CHARS : compactionMaxMessageChars;
    }
}
