package com.example.mvp.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 转人工工单（站 50）。
 *
 * <p>⚠️ 本表只记录【转人工这件事】，不代表坐席已接入 ——
 * 状态 PENDING 就是「已转出、等待坐席」。
 * 口径纪律：受理 ≠ 已接入 ≠ 已解决。</p>
 */
@TableName("cs_handoff")
public class HandoffDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 转人工单号（形如 HO202612150001）。 */
    private String handoffNo;

    /** 来源会话号。 */
    private String sessionId;

    /** 触发转人工的用户。 */
    private String userId;

    /** 转人工原因：EXPLICIT / EMOTION / HIGH_RISK / COMPLAINT / UNRESOLVED。 */
    private String reason;

    /** 补充说明（用户诉求摘要）。 */
    private String detail;

    /** PENDING / ACCEPTED / CLOSED。 */
    private String status;

    /** 接手的坐席。 */
    private String operatorId;

    /** 坐席处理时间。 */
    private LocalDateTime handleTime;

    /** 创建时间。 */
    private LocalDateTime createTime;

    /** 更新时间。 */
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getHandoffNo() {
        return handoffNo;
    }

    public void setHandoffNo(String handoffNo) {
        this.handoffNo = handoffNo;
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

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getOperatorId() {
        return operatorId;
    }

    public void setOperatorId(String operatorId) {
        this.operatorId = operatorId;
    }

    public LocalDateTime getHandleTime() {
        return handleTime;
    }

    public void setHandleTime(LocalDateTime handleTime) {
        this.handleTime = handleTime;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }
}
