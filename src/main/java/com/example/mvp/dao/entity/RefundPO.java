package com.example.mvp.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * ★ 站 14：退款单 PO —— 对应 {@code cs_refund} 表。
 *
 * <p><b>这张表在站 10 就建好了，但直到站 14 才有代码用它</b>
 * （实测：DAO 层此前只有 Order / User / Chat 三个 mapper）。
 * 站 14 的「退款状态查询」工具接的就是它 —— <b>复用而非新建</b>。</p>
 *
 * <p><b>⚠️ 状态语义（工具描述里必须原样传达给模型）</b>：
 * {@code APPLYING}（申请中）≠ {@code APPROVED}（审核通过）≠ {@code REFUNDED}（资金已退）。
 * <b>「申请受理」不代表「退款获批」，更不代表「资金到账」</b> ——
 * 这正是 customer_work 那句「申请受理不代表退款获批或资金到账」的落点。</p>
 */
@TableName("cs_refund")
public class RefundPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 退款单号。 */
    private String refundNo;

    /** 关联订单号。 */
    private String orderNo;

    /** 申请用户。 */
    private String userId;

    /** 退款金额。 */
    private BigDecimal amount;

    /** 退款原因。 */
    private String reason;

    /** 状态：APPLYING / APPROVED / REJECTED / REFUNDED。 */
    private String status;

    /** 审批人。 */
    private String approver;

    /** 审批时间。 */
    private LocalDateTime approveTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getRefundNo() {
        return refundNo;
    }

    public void setRefundNo(String refundNo) {
        this.refundNo = refundNo;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getApprover() {
        return approver;
    }

    public void setApprover(String approver) {
        this.approver = approver;
    }

    public LocalDateTime getApproveTime() {
        return approveTime;
    }

    public void setApproveTime(LocalDateTime approveTime) {
        this.approveTime = approveTime;
    }

    /**
     * ★ 站 60：审批意见 / 驳回理由（用户侧可见）。
     */
    private String approveNote;

    public String getApproveNote() {
        return approveNote;
    }

    public void setApproveNote(String approveNote) {
        this.approveNote = approveNote;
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
