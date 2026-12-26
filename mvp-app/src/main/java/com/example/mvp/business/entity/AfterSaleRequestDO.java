package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 售后申请 DO —— 对应 {@code cs_after_sale_request} 表（退货 / 换货共用一张表）。
 *
 * <p><b>为什么退货与换货共用一张表</b>：两者都是「对已支付订单提出售后诉求、等人工复核」，
 * 字段结构一致，只有 {@code kind} 与 {@code targetSpec} 不同。
 * 拆成两张表会让「同一订单同一类型只能提一次」这条去重规则写两遍、且容易写歪。</p>
 *
 * <p><b>⚠️ 状态语义（工具描述里必须原样传达给模型）</b>：
 * {@code PENDING_REVIEW}（待人工复核）<b>≠</b> {@code APPROVED}（复核通过）
 * <b>≠</b> 已回寄 / 已换货 / 已退款。
 * <b>「申请已登记」不代表「售后已办妥」</b> —— 这张表永远不表达「货已发出」「钱已到账」。</p>
 *
 * <p><b>PO 不用 lombok</b>：本项目没有 lombok 依赖，写显式 getter/setter。</p>
 */
@TableName("cs_after_sale_request")
public class AfterSaleRequestDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 售后类型：RETURN（退货） / EXCHANGE（换货）。 */
    private String kind;

    /** 关联订单号。 */
    private String orderNo;

    /** 申请用户（数据范围过滤字段）。 */
    private String userId;

    /** 申请原因（用户原话）。 */
    private String reason;

    /** 换货目标规格（颜色/尺码/型号）；退货时为空。 */
    private String targetSpec;

    /** 状态：PENDING_REVIEW / APPROVED / REJECTED。 */
    private String status;

    /** 复核人；还没人复核时为空。 */
    private String approver;

    /** 复核时间；还没人复核时为空。 */
    private LocalDateTime approveTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        this.kind = kind;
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

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getTargetSpec() {
        return targetSpec;
    }

    public void setTargetSpec(String targetSpec) {
        this.targetSpec = targetSpec;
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
