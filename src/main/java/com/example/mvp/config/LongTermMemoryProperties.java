package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ★ 站 32 阶段二：<b>长期记忆配置</b>（{@code mvp.long-term-memory} 段）。
 *
 * <p>★ <b>刻意独立于 {@code mvp.memory}</b>：上下文预算（{@link MemoryProperties}）
 * 管的是「一轮对话有多长」，长期记忆管的是「跨会话记多少」——
 * <b>两件事的量纲、生命周期、开关都不同</b>，混在一段里迟早互相干扰。</p>
 *
 * @param enabled         总开关（<b>默认关</b>：抽取要调一次模型，有成本）
 * @param extractMinTurns 抽取门槛：该用户待整理的发言够这么多条才值得叫一次模型（默认 3）
 * @param maxChars        记忆块字符上限（<b>按渲染后算</b>，默认 1500）
 * @param maxItems        记忆条数上限（默认 50）
 * @param backgroundLimit 裁决时带多少条背景消息（默认 20）
 * @param recallTopK      相关性召回最多注入几条（默认 3）
 * @param recallMinGrams  召回至少命中几个 gram 才算相关（默认 2）
 * @param recallRareRatio 稀有词判定比例（df/N ≤ 它 ⇒ 单 gram 命中也算相关，默认 0.2）
 */
@ConfigurationProperties(prefix = "mvp.long-term-memory")
// ★ 本 record 【只能有一个构造器】（record 的规范构造器）。
//   阶段一实测：加第二个「便利构造器」⇒ Spring 绑定器不再走规范构造器
//   ⇒ 启动直接炸 "No default constructor found"（而单测全绿，因为单测不走绑定路径）。
public record LongTermMemoryProperties(
        Boolean enabled,
        Integer extractMinTurns,
        Integer maxChars,
        Integer maxItems,
        Integer backgroundLimit,
        Integer recallTopK,
        Integer recallMinGrams,
        Double recallRareRatio,
        Integer retentionDays,
        Boolean cleanupEnabled) {


    private static final int DEFAULT_EXTRACT_MIN_TURNS = 3;
    private static final int DEFAULT_MAX_CHARS = 1500;
    private static final int DEFAULT_MAX_ITEMS = 50;
    private static final int DEFAULT_BACKGROUND_LIMIT = 20;
    /**
     * ★ 站 32 阶段七：默认 <b>0 = 不召回，全量注入</b>（ragent 的口径）。
     *
     * <p>为什么默认退回全量：<b>长期记忆的量本来就不大</b>（实测这个 demo 只有几条），
     * 而相关召回有两个代价 —— ① 会漏（问不相关的就带不上）；② 多一层打分逻辑。
     * <br>⇒ 行业数据也支持这个取舍：Mem0 的「召回省 51~72% token」是在<b>500 条</b>量级上测的；
     * 几条记忆全量注入的成本可以忽略。
     * <br>⇒ <b>召回代码保留</b>（{@code recall-top-k > 0} 即启用）⇒ 量大时再开，
     * 「量小用全量、量大用召回」这个取舍本身就是对外能讲的一笔。</p>
     */
    private static final int DEFAULT_RECALL_TOP_K = 0;
    private static final int DEFAULT_RECALL_MIN_GRAMS = 2;
    private static final double DEFAULT_RECALL_RARE_RATIO = 0.2D;
    /** ★ 站 32 阶段四：保留期（天）。默认 90 天 —— 记忆是个人信息，不能无限期留存。 */
    private static final int DEFAULT_RETENTION_DAYS = 90;

    /** 总开关（默认关）。 */
    public boolean resolvedEnabled() {
        return Boolean.TRUE.equals(enabled);
    }

    /** 抽取门槛（条）。 */
    public int resolvedExtractMinTurns() {
        return extractMinTurns == null || extractMinTurns <= 0
                ? DEFAULT_EXTRACT_MIN_TURNS : extractMinTurns;
    }

    /** 记忆块字符上限（按渲染后算）。 */
    public int resolvedMaxChars() {
        return maxChars == null || maxChars <= 0 ? DEFAULT_MAX_CHARS : maxChars;
    }

    /** 记忆条数上限。 */
    public int resolvedMaxItems() {
        return maxItems == null || maxItems <= 0 ? DEFAULT_MAX_ITEMS : maxItems;
    }

    /** 背景消息条数。 */
    public int resolvedBackgroundLimit() {
        return backgroundLimit == null || backgroundLimit <= 0
                ? DEFAULT_BACKGROUND_LIMIT : backgroundLimit;
    }

    /**
     * ★ 站 32 阶段三：相关性召回最多注入几条。
     *
     * <p>⚠️ <b>0 表示「不召回，全量注入」</b>（回到阶段三初版的行为）。</p>
     */
    public int resolvedRecallTopK() {
        return recallTopK == null ? DEFAULT_RECALL_TOP_K : Math.max(0, recallTopK);
    }

    /** ★ 站 32 阶段三：召回至少命中几个 gram 才算相关。 */
    public int resolvedRecallMinGrams() {
        return recallMinGrams == null || recallMinGrams <= 0
                ? DEFAULT_RECALL_MIN_GRAMS : recallMinGrams;
    }

    /**
     * ★ 站 32 阶段三：稀有词判定比例。
     *
     * <p>命中<b>单个</b> gram 时，若它出现在不超过这个比例的记忆里 ⇒ 算专有词 ⇒ 放行。
     * 例：「发票」只出现在 1 条记忆里 ⇒ 放行；「邮政」出现在 2/6 条里 ⇒ 挡掉。</p>
     */
    public double resolvedRecallRareRatio() {
        return recallRareRatio == null || recallRareRatio <= 0
                ? DEFAULT_RECALL_RARE_RATIO : recallRareRatio;
    }

    /**
     * ★ 站 32 阶段四：<b>保留期（天）</b>。
     *
     * <p>记忆是从用户自己的话里抽出来的个人信息 ⇒ 不能无限期留存。
     * customer_work 用 180 天；本项目取 90 天（demo 数据量小，留更短）。</p>
     */
    public int resolvedRetentionDays() {
        return retentionDays == null ? DEFAULT_RETENTION_DAYS : retentionDays;
    }

    /** ★ 站 32 阶段四：是否开启定时清理。 */
    public boolean resolvedCleanupEnabled() {
        return cleanupEnabled == null || cleanupEnabled;
    }
}
