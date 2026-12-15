package com.example.mvp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * ★ 站 55：<b>出站内容风控（敏感词）参数</b>。
 *
 * <p><b>为什么单独一个 properties 而不是塞进 {@code GuardProperties}</b>：
 * {@code GuardProperties} 装的是「<b>会误伤正常业务</b>的护栏」（循环守卫、工具护栏），
 * 本件也是同一类东西（词表误配一次，用户就收到一句莫名其妙的兜底话术），
 * 但它有<b>自己的处置分档</b>与<b>自己的兜底话术</b> ——
 * 塞进同一个 record 会让「一个 record 装三件不相干的事」这条线继续变长。</p>
 *
 * <p><b>对照 customer_work</b>：那边对应 {@code SensitiveWordProperties}
 * （{@code customer-work.sensitive-word.*}），词表来自后台维护的词库
 * （{@code SensitiveWordStore} + 定时刷新）。本 demo 只做<b>配置词表</b> ——
 * 词库后台是另一个工程量（站 55 不做，理由见站次文档）。</p>
 *
 * @param enabled      是否启用（默认开：内容风控漏一次就是合规事故）
 * @param blockWords   <b>BLOCK 档</b>词表：命中即<b>整条拦下</b>，换成兜底话术
 * @param maskWords    <b>MASK 档</b>词表：命中则<b>逐字打码</b>放行，答复仍可用
 * @param blockedReply 命中 BLOCK 档时给用户看的那句话
 */
@ConfigurationProperties(prefix = "mvp.sensitive-word")
public record SensitiveWordProperties(Boolean enabled,
                                       List<String> blockWords,
                                       List<String> maskWords,
                                       String blockedReply) {

    /**
     * 内置 BLOCK 档词表（<b>示例词表</b>）。
     *
     * <p>挑选标准：<b>只收「几乎不可能出现在正常客服答复里」的词</b>。
     * 宁可漏判也不能误判 —— 一旦把「病毒」「投诉」这类正常业务词收进来，
     * 用户会收到一句毫无来由的兜底话术，比不禁更糟。</p>
     */
    public static final List<String> DEFAULT_BLOCK_WORDS = List.of(
            "代开发票",
            "信用卡套现",
            "洗钱",
            "跑分",
            "私刻公章");

    /**
     * 内置 MASK 档词表（<b>示例词表</b>）。
     *
     * <p>这一档是「站外引流」类：话本身不违规，但把交易/沟通引到站外就绕开了平台担保 ——
     * 所以放行但打码，答复不至于报废。</p>
     */
    public static final List<String> DEFAULT_MASK_WORDS = List.of(
            "加微信",
            "私下转账",
            "私下交易",
            "走线下");

    /** 命中 BLOCK 档时给用户的兜底话术。 */
    public static final String DEFAULT_BLOCKED_REPLY = "抱歉，这个回答里有些内容不太合适，我换个说法为你解答。";

    public boolean resolvedEnabled() {
        return enabled == null || enabled;
    }

    /**
     * BLOCK 档词表。
     *
     * <p><b>null（没配）与空列表（显式配成 []）语义不同</b>：null ⇒ 用内置示例表；
     * 空列表 ⇒ 一条 BLOCK 规则都不启用（只留 MASK 档）。这个区分与
     * {@code GuardProperties.Tool#resolvedDestructivePatterns} 同一条纪律。</p>
     */
    public List<String> resolvedBlockWords() {
        return blockWords == null ? DEFAULT_BLOCK_WORDS : blockWords;
    }

    /** MASK 档词表（同上：null ⇒ 内置示例表；[] ⇒ 不启用）。 */
    public List<String> resolvedMaskWords() {
        return maskWords == null ? DEFAULT_MASK_WORDS : maskWords;
    }

    /** 兜底话术；留空则用内置那一句。 */
    public String resolvedBlockedReply() {
        return blockedReply == null || blockedReply.isBlank() ? DEFAULT_BLOCKED_REPLY : blockedReply;
    }

    /** 全部用默认值的实例 —— 给单测与「裸装配」用。 */
    public static SensitiveWordProperties defaults() {
        return new SensitiveWordProperties(Boolean.TRUE, null, null, null);
    }
}
