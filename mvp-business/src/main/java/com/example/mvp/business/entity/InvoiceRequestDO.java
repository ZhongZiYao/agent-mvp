package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 发票申请 DO —— 对应 {@code cs_invoice_request} 表。
 *
 * <p><b>为什么发票要单独一张表</b>：售后申请（退货/换货）是「对订单本身提诉求」，
 * 而发票是「对订单的付款凭证提诉求」—— 抬头、税号、是否重开都跟退货换货无关，
 * 混进售后表会让 {@code cs_after_sale_request} 长出三个跟本域无关的列。</p>
 *
 * <p><b>⚠️ 状态语义</b>：{@code PENDING_REVIEW}（待开具）<b>≠</b> {@code ISSUED}（已开具）。
 * <b>「受理申请」不代表「发票已开具、重开或发送」</b> —— 工具描述必须这么写。</p>
 */
@TableName("cs_invoice_request")
public class InvoiceRequestDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 发票申请单号（形如 IV202612150001）。 */
    private String invoiceNo;

    /** 关联订单号。 */
    private String orderNo;

    /** 申请用户（数据范围过滤字段）。 */
    private String userId;

    /** 发票抬头（个人姓名或公司名称）。 */
    private String invoiceTitle;

    /** 纳税人识别号；个人开票可为空。 */
    private String taxNo;

    /** 状态：PENDING_REVIEW / ISSUED / REJECTED。 */
    private String status;

    /** 开票人；还没开票时为空。 */
    private String approver;

    /** 开票时间；还没开票时为空。 */
    private LocalDateTime approveTime;

    /**
     * ★ 站 66：审批意见 / 驳回理由（用户侧可见）。
     *
     * <p>列是站 20（V20 迁移）加的，但 DO 一直没这个字段 ⇒ 审批意见<b>写进去读不出来</b>。</p>
     */
    private String approveNote;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getInvoiceNo() {
        return invoiceNo;
    }

    public void setInvoiceNo(String invoiceNo) {
        this.invoiceNo = invoiceNo;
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

    public String getInvoiceTitle() {
        return invoiceTitle;
    }

    public void setInvoiceTitle(String invoiceTitle) {
        this.invoiceTitle = invoiceTitle;
    }

    public String getTaxNo() {
        return taxNo;
    }

    public void setTaxNo(String taxNo) {
        this.taxNo = taxNo;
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

    public String getApproveNote() {
        return approveNote;
    }

    public void setApproveNote(String approveNote) {
        this.approveNote = approveNote;
    }

    public void setApproveTime(LocalDateTime approveTime) {
        this.approveTime = approveTime;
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
