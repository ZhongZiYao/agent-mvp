package com.example.mvp.identity.audit;

import java.time.LocalDateTime;

/**
 * ★ 站 97：<b>配置变更审计</b>的一行。
 *
 * <p>★ 它与 {@code cs_audit_log}（对话链路审计）是<b>两笔账</b>：
 * 前者答「<b>谁在什么时候改了什么</b>」，
 * 后者答「<b>这一轮对话发生了什么</b>」。
 * ⇒ 缺了变更审计，「上周改了啥导致线上变了」就查不了。</p>
 */
public class ConfigChangeLogDO {

    private Long id;

    /** 操作人。 */
    private String userId;

    /** 变更对象类别（见 {@link ConfigChangeBizType}）。 */
    private String bizType;

    /** 操作类型（见 {@link ConfigChangeOperation}）。 */
    private String operation;

    /** 被改对象的类型（如 {@code knowledge_document}）。 */
    private String targetType;

    /** 被改对象的标识。 */
    private String targetId;

    /** 一句话摘要（给人看）。 */
    private String summary;

    /** 变更细节（JSON 文本）。 */
    private String detail;

    /** 关联的链路 traceId（可空）。 */
    private String traceId;

    /**
     * ★ 站 100：<b>变更前</b>的对象快照（JSON 文本；库里是 JSONB）。
     *
     * <p>★ 为什么要有它：一句 summary 回答不了「哪一句被改了」，
     * 只有逐字段的 before/after 能回答。</p>
     */
    private String beforeSnapshot;

    /** ★ 站 100：变更后的对象快照（JSON 文本；库里是 JSONB）。 */
    private String afterSnapshot;

    /** ★ 站 100：字段级差异（JSON 文本：[{field,before,after}]）。 */
    private String changeDiff;

    private LocalDateTime createTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getBizType() {
        return bizType;
    }

    public void setBizType(String bizType) {
        this.bizType = bizType;
    }

    public String getOperation() {
        return operation;
    }

    public void setOperation(String operation) {
        this.operation = operation;
    }

    public String getTargetType() {
        return targetType;
    }

    public void setTargetType(String targetType) {
        this.targetType = targetType;
    }

    public String getTargetId() {
        return targetId;
    }

    public void setTargetId(String targetId) {
        this.targetId = targetId;
    }

    public String getSummary() {
        return summary;
    }

    public void setSummary(String summary) {
        this.summary = summary;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public String getBeforeSnapshot() {
        return beforeSnapshot;
    }

    public void setBeforeSnapshot(String beforeSnapshot) {
        this.beforeSnapshot = beforeSnapshot;
    }

    public String getAfterSnapshot() {
        return afterSnapshot;
    }

    public void setAfterSnapshot(String afterSnapshot) {
        this.afterSnapshot = afterSnapshot;
    }

    public String getChangeDiff() {
        return changeDiff;
    }

    public void setChangeDiff(String changeDiff) {
        this.changeDiff = changeDiff;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
