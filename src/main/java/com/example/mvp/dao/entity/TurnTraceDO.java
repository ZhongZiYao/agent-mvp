package com.example.mvp.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 轮次级调用链留痕（站 72）。
 *
 * <p><b>为什么是「轮次」而不是「消息」</b>：消息表（{@code cs_message}）记的是
 * 「用户说了什么、Agent 答了什么」，而排查问题需要的是
 * 「<b>这一轮路由到哪、调了哪些工具、token 花了多少、为什么结束</b>」——
 * 这些信息在消息表里一个字都没有。</p>
 *
 * <p>⚠️ 有 {@code user_id} ⇒ DAO 层自动按它过滤（用户隔离在 SQL 层生效）。</p>
 */
@TableName("cs_turn_trace")
public class TurnTraceDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 本轮 trace 主键（UUID）。 */
    private String turnId;

    /** HTTP 请求 traceId（与 cs_audit_log 对得上）。 */
    private String httpTraceId;

    private String sessionId;

    private String userId;

    /** 路由来源：classifier / rule。 */
    private String routingSource;

    /** ★ 站 78：本轮总耗时（毫秒）。 */
    private Long costMs;

    /** ★ 站 77：专家派单次数。 */
    /** ★ 站 90：意图分类器的调用次数。 */
    private Integer classifierCalls;
    /** ★ 站 90：意图分类器的总耗时（毫秒）—— 用户白等的那部分。 */
    private Integer classifierMs;
    /** ★ 站 94：意图分类器自己烧掉的 token。 */
    private Integer classifierTokens;
    private Integer expertCalls;

    /** ★ 站 77：专家派单失败次数。 */
    private Integer expertFailures;

    /** ★ 站 77：专家派单总耗时（毫秒）。 */
    private Long expertTotalMs;

    /** 分类器给出的意图。 */
    private String routingIntent;

    /** 本轮实际暴露的工具组（逗号分隔）。 */
    private String routingGroups;

    /** 规则本会给的工具组（逗号分隔）—— 路由差异率的分母。 */
    private String ruleGroups;

    private Integer modelCalls;

    private Integer toolCalls;

    private Integer toolFailures;

    private Integer promptTokens;

    private Integer completionTokens;

    private String finishReason;

    /** 答复摘要（截断）。 */
    private String answerDigest;

    private Integer answerLength;

    private String error;

    private LocalDateTime createTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTurnId() {
        return turnId;
    }

    public void setTurnId(String turnId) {
        this.turnId = turnId;
    }

    public String getHttpTraceId() {
        return httpTraceId;
    }

    public void setHttpTraceId(String httpTraceId) {
        this.httpTraceId = httpTraceId;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public Long getCostMs() {
        return costMs;
    }

    public void setCostMs(Long costMs) {
        this.costMs = costMs;
    }

    public Integer getExpertCalls() {
        return expertCalls;
    }

    public void setExpertCalls(Integer expertCalls) {
        this.expertCalls = expertCalls;
    }

    public Integer getClassifierCalls() {
        return classifierCalls;
    }

    public void setClassifierCalls(Integer classifierCalls) {
        this.classifierCalls = classifierCalls;
    }

    public Integer getClassifierMs() {
        return classifierMs;
    }

    public void setClassifierMs(Integer classifierMs) {
        this.classifierMs = classifierMs;
    }

    public Integer getClassifierTokens() {
        return classifierTokens;
    }

    public void setClassifierTokens(Integer classifierTokens) {
        this.classifierTokens = classifierTokens;
    }

    public Integer getExpertFailures() {
        return expertFailures;
    }

    public void setExpertFailures(Integer expertFailures) {
        this.expertFailures = expertFailures;
    }

    public Long getExpertTotalMs() {
        return expertTotalMs;
    }

    public void setExpertTotalMs(Long expertTotalMs) {
        this.expertTotalMs = expertTotalMs;
    }

    public String getRoutingSource() {
        return routingSource;
    }

    public void setRoutingSource(String routingSource) {
        this.routingSource = routingSource;
    }

    public String getRoutingIntent() {
        return routingIntent;
    }

    public void setRoutingIntent(String routingIntent) {
        this.routingIntent = routingIntent;
    }

    public String getRoutingGroups() {
        return routingGroups;
    }

    public void setRoutingGroups(String routingGroups) {
        this.routingGroups = routingGroups;
    }

    public String getRuleGroups() {
        return ruleGroups;
    }

    public void setRuleGroups(String ruleGroups) {
        this.ruleGroups = ruleGroups;
    }

    public Integer getModelCalls() {
        return modelCalls;
    }

    public void setModelCalls(Integer modelCalls) {
        this.modelCalls = modelCalls;
    }

    public Integer getToolCalls() {
        return toolCalls;
    }

    public void setToolCalls(Integer toolCalls) {
        this.toolCalls = toolCalls;
    }

    public Integer getToolFailures() {
        return toolFailures;
    }

    public void setToolFailures(Integer toolFailures) {
        this.toolFailures = toolFailures;
    }

    public Integer getPromptTokens() {
        return promptTokens;
    }

    public void setPromptTokens(Integer promptTokens) {
        this.promptTokens = promptTokens;
    }

    public Integer getCompletionTokens() {
        return completionTokens;
    }

    public void setCompletionTokens(Integer completionTokens) {
        this.completionTokens = completionTokens;
    }

    public String getFinishReason() {
        return finishReason;
    }

    public void setFinishReason(String finishReason) {
        this.finishReason = finishReason;
    }

    public String getAnswerDigest() {
        return answerDigest;
    }

    public void setAnswerDigest(String answerDigest) {
        this.answerDigest = answerDigest;
    }

    public Integer getAnswerLength() {
        return answerLength;
    }

    public void setAnswerLength(Integer answerLength) {
        this.answerLength = answerLength;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
