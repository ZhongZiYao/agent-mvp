package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 投诉工单 DO —— 对应 {@code cs_complaint} 表。
 *
 * <p><b>为什么投诉要有工单号</b>：投诉是「用户明确不满、需要有人跟进」的场景，
 * 建完单必须能把工单号回给用户，否则用户只能反复描述一遍问题。
 * 单号也是 {@code query_complaint} 的唯一入参。</p>
 *
 * <p><b>⚠️ 状态语义</b>：{@code PENDING}（待处理）/ {@code PROCESSING}（处理中）
 * <b>≠</b> {@code RESOLVED}（已解决）。
 * <b>「工单已登记」不代表「已受理」或「已解决」</b>，更不能承诺处理时限。</p>
 */
@TableName("cs_complaint")
public class ComplaintDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 投诉工单号（形如 CP202612150001）。 */
    private String complaintNo;

    /** 投诉用户（数据范围过滤字段）。 */
    private String userId;

    /** 投诉类型：服务 / 质量 / 物流 等。 */
    private String complaintType;

    /** 投诉内容（用户原话）。 */
    private String content;

    /** 状态：PENDING / PROCESSING / RESOLVED / CLOSED。 */
    private String status;

    /** 处理人；还没人接手时为空。 */
    private String handler;

    /** 处理时间；还没人处理时为空。 */
    private LocalDateTime handleTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getComplaintNo() {
        return complaintNo;
    }

    public void setComplaintNo(String complaintNo) {
        this.complaintNo = complaintNo;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getComplaintType() {
        return complaintType;
    }

    public void setComplaintType(String complaintType) {
        this.complaintType = complaintType;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getHandler() {
        return handler;
    }

    public void setHandler(String handler) {
        this.handler = handler;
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
