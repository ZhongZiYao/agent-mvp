package com.example.mvp.observability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ★ 站 72：<b>一轮对话的采集器</b>。
 *
 * <p><b>为什么是「一个对象收集完再落库」，而不是每来一个事件就写一行</b>：
 * 一轮里模型调用与工具调用是<b>交织</b>的（模型→工具→模型→工具→答复），
 * 边收边写会产生「工具调用行先落、轮次行后落」的碎片，
 * 而且<b>轮次级的汇总（token 合计、失败数、结束原因）根本没法在收的过程中知道</b>。
 * ⇒ 先收齐，最后落两行（一轮一行 + 每次工具调用一行）。</p>
 *
 * <p>⚠️ <b>线程安全</b>：模型调用与工具执行可能不在同一线程
 * （模型在 boundedElastic，工具执行也可能在别的池）⇒ 全部用 synchronized 保护。</p>
 */
public class TurnTraceCollector {

    /** 一次工具调用的采集结果。 */
    public static final class ToolCall {
        /** 工具调用 id（框架给的，用来把「调用」和「结果」对上）。 */
        public final String toolCallId;
        public final String toolName;
        /** 入参摘要。 */
        public String argsDigest;
        /** 起始时刻（nanoTime）。 */
        public final long startNanos;
        public volatile String status;
        public volatile Integer costMs;
        public volatile String error;

        ToolCall(String toolCallId, String toolName, String argsDigest, long startNanos) {
            this.toolCallId = toolCallId;
            this.toolName = toolName;
            this.argsDigest = argsDigest;
            this.startNanos = startNanos;
            this.status = "UNKNOWN";
        }
    }

    private final String turnId;
    private final String sessionId;
    private final String userId;
    private final String httpTraceId;
    private final long startNanos = System.nanoTime();
    /** ★ 站 78：本轮总耗时（毫秒）—— 评测「派单的耗时成本」要用。 */
    private long costMs;

    private final Map<String, ToolCall> toolCallsById = new LinkedHashMap<>();
    private final List<ToolCall> toolCalls = new ArrayList<>();

    private int modelCalls;
    private int promptTokens;
    private int completionTokens;
    private String finishReason;
    private String answerDigest;
    private int answerLength;
    private String error;
    private String routingSource;
    /** ★ 站 90：分类器的调用次数 / 失败次数 / 总耗时。 */
    private int classifierCalls;
    private int classifierFailures;
    private long classifierTotalMs;
    /** ★ 站 94：分类器自己烧掉的 token。 */
    private int classifierTokens;
    private int expertCalls;
    private int expertFailures;
    private long expertTotalMs;
    private String routingIntent;
    private String routingGroups;
    private String ruleGroups;

    /**
     * 记录本轮的路由结果（最终组 / 规则组 / 意图）。
     *
     * <p>⚠️ <b>为什么要同时记「最终组」和「规则组」</b>：
     * 两者的差异就是「模型路由与规则路由判得不一样」的那部分轮次 ——
     * 有了它们，<b>路由差异率</b>才算是得出来（分母 = 有路由结果的轮次数）。
     * 而「误伤率」还需要人工标注「这一轮实际需要哪些组」，
     * 本表只负责<b>提供原料</b>，不假装自己能算出一个没有 ground truth 的指标。</p>
     */
    public synchronized void routing(String source, String intent, List<String> groups, List<String> ruleGroups) {
        this.routingSource = source;
        this.routingIntent = intent;
        this.routingGroups = groups == null ? null : String.join(",", groups);
        this.ruleGroups = ruleGroups == null ? null : String.join(",", ruleGroups);
    }

    /**
     * ★ 站 78：记录本轮总耗时（毫秒）。
     *
     * @param millis 毫秒
     */
    public synchronized void costMs(long millis) {
        this.costMs = millis;
    }

    /** ★ 站 78：本轮总耗时（毫秒）。 */
    public synchronized long costMs() {
        return costMs;
    }

    /** ★ 站 78：距本轮开始的毫秒数（由采集器自己的启动时刻算）。 */
    public long elapsedMs() {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    /** ★ 站 77：专家派单次数。 */
    public synchronized int expertCalls() {
        return expertCalls;
    }

    /** ★ 站 77：专家派单失败次数。 */
    public synchronized int expertFailures() {
        return expertFailures;
    }

    /** ★ 站 77：专家派单总耗时（毫秒）。 */
    public synchronized long expertTotalMs() {
        return expertTotalMs;
    }

    /**
     * ★ 站 77：记录本轮的专家派单统计。
     *
     * @param calls    派单次数
     * @param failures 失败次数
     * @param totalMs  总耗时
     */
    /** ★ 站 90：记录分类器的调用情况。 */
    public synchronized void classifier(int calls, int failures, long totalMs) {
        this.classifierCalls = calls;
        this.classifierFailures = failures;
        this.classifierTotalMs = totalMs;
    }

    /** ★ 站 94：记录分类器的 token（单列，避免以后再加参数又改签名）。 */
    public synchronized void classifierTokens(int tokens) {
        this.classifierTokens = tokens;
    }

    public synchronized int classifierTokens() {
        return classifierTokens;
    }

    public synchronized int classifierCalls() {
        return classifierCalls;
    }

    public synchronized int classifierFailures() {
        return classifierFailures;
    }

    public synchronized long classifierTotalMs() {
        return classifierTotalMs;
    }

    public synchronized void experts(int calls, int failures, long totalMs) {
        this.expertCalls = calls;
        this.expertFailures = failures;
        this.expertTotalMs = totalMs;
    }

    public synchronized String routingSource() {
        return routingSource;
    }

    public synchronized String routingIntent() {
        return routingIntent;
    }

    public synchronized String routingGroups() {
        return routingGroups;
    }

    public synchronized String ruleGroups() {
        return ruleGroups;
    }

    public TurnTraceCollector(String turnId, String sessionId, String userId, String httpTraceId) {
        this.turnId = turnId;
        this.sessionId = sessionId;
        this.userId = userId;
        this.httpTraceId = httpTraceId;
    }

    public String turnId() {
        return turnId;
    }

    public String sessionId() {
        return sessionId;
    }

    public String userId() {
        return userId;
    }

    public String httpTraceId() {
        return httpTraceId;
    }

    /** 记录一次模型调用与它的 token 用量。 */
    public synchronized void onModelCall(Integer promptTokens, Integer completionTokens) {
        modelCalls++;
        if (promptTokens != null) {
            this.promptTokens += promptTokens;
        }
        if (completionTokens != null) {
            this.completionTokens += completionTokens;
        }
    }

    /** 登记一次工具调用（参数只在 {@code onActing} 里拿得到）。 */
    public synchronized ToolCall onToolCall(String toolCallId, String toolName, String argsDigest) {
        ToolCall call = new ToolCall(toolCallId, toolName, argsDigest, System.nanoTime());
        toolCalls.add(call);
        if (toolCallId != null) {
            toolCallsById.put(toolCallId, call);
        }
        return call;
    }

    /**
     * ★ 站 85：<b>补记工具失败的原因</b>（不改状态，只补错误正文）。
     *
     * <p>★ <b>为什么需要它</b>：框架的 {@code ToolResultEndEvent} <b>只有状态、没有错误正文</b>
     * ⇒ 之前落库的 {@code cs_tool_call_trace.error} <b>永远是空的</b>
     * ⇒ 「工具报错了」看得见，「为什么报错」看不见
     * ⇒ 站 85 真机上商品域全线报错，排查只能从「用户看到的答复」一路挖到 DAO 层。</p>
     *
     * <p>★ 错误正文在<b>模型输入的消息</b>里（{@code ToolResultBlock} 的 output）
     * ⇒ 由 {@code TurnTraceMiddleware#onModelCall} 取出来喂给这里。</p>
     *
     * <p>⚠️ 对不上调用记录时<b>不补记</b>：那说明这次调用压根没登记，
     * 凭空造一条会把「没发生过」写成「发生过」。</p>
     */
    public synchronized void onToolError(String toolCallId, String error) {
        if (toolCallId == null || error == null || error.isBlank()) {
            return;
        }
        ToolCall call = toolCallsById.get(toolCallId);
        if (call == null) {
            return;
        }
        call.error = error.length() > 240 ? error.substring(0, 240) + "\u2026" : error;
    }

    /** 工具执行结束：补状态与耗时。 */
    public synchronized void onToolResult(String toolCallId, String status, String error) {
        ToolCall call = toolCallId == null ? null : toolCallsById.get(toolCallId);
        if (call == null) {
            // ⚠️ 工具结果没有对上调用（框架版本差异 / 走了别的路径）⇒ 补记一条，
            //   不能丢：丢了这一行的语义是「这次调用不存在」，而事实是「发生过」。
            call = new ToolCall(toolCallId, "unknown", null, System.nanoTime());
            toolCalls.add(call);
            if (toolCallId != null) {
                toolCallsById.put(toolCallId, call);
            }
        }
        call.status = status == null ? "UNKNOWN" : status;
        call.error = error;
        call.costMs = (int) ((System.nanoTime() - call.startNanos) / 1_000_000L);
    }

    /** 记录最终答复（只留摘要，不落全文）。 */
    public synchronized void onAnswer(String text, String generateReason) {
        if (text != null) {
            answerLength = text.length();
            answerDigest = text.length() <= 200 ? text : text.substring(0, 200) + "…";
        }
        if (generateReason != null && !generateReason.isBlank()) {
            finishReason = generateReason;
        }
    }

    /** 记录本轮异常。 */
    public synchronized void onError(Throwable e) {
        error = e == null ? null : e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    public synchronized int modelCalls() {
        return modelCalls;
    }

    public synchronized int promptTokens() {
        return promptTokens;
    }

    public synchronized int completionTokens() {
        return completionTokens;
    }

    public synchronized String finishReason() {
        return finishReason;
    }

    public synchronized String answerDigest() {
        return answerDigest;
    }

    public synchronized int answerLength() {
        return answerLength;
    }

    public synchronized String error() {
        return error;
    }

    public synchronized List<ToolCall> toolCalls() {
        return new ArrayList<>(toolCalls);
    }

    public synchronized int toolFailures() {
        int n = 0;
        for (ToolCall c : toolCalls) {
            if ("ERROR".equals(c.status) || "DENIED".equals(c.status)
                    || "INTERRUPTED".equals(c.status) || "FAILED".equals(c.status)) {
                n++;
            }
        }
        return n;
    }

    /**
     * 入参摘要：<b>只留键名与长度，不留明文</b>。
     *
     * <p>工具入参里可能有订单号、手机号；而这张表的价值在「调了什么」，
     * 不在参数原文 ⇒ 只留「键名(len)」，排查够用，又不新增一处隐私数据出口。</p>
     */
    public static String digestArgs(Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> e : input.entrySet()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            Object v = e.getValue();
            int len = v == null ? 0 : String.valueOf(v).length();
            sb.append(e.getKey()).append("(len=").append(len).append(")");
        }
        return sb.length() > 240 ? sb.substring(0, 240) + "…" : sb.toString();
    }
}
