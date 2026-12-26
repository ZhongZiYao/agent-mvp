package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单 PO —— 对应 {@code cs_order} 表。
 *
 * <p><b>分层纪律（站 7 新增）</b>：PO 只做「表 ↔ 字段」的映射，
 * <b>不含任何业务逻辑，也不直接暴露给前端</b>。
 * 对外的结构是 {@code controller/vo}，两者的转换在 {@code converter} 里做。</p>
 *
 * <p><b>为什么字段名用驼峰、列名用下划线</b>：MyBatis-Plus 的
 * {@code map-underscore-to-camel-case: true} 会自动转换，
 * 所以表里的 {@code order_no} 对应这里的 {@code orderNo}。</p>
 *
 * <p><b>⚠️ 收货电话要脱敏后再出站</b>：这个字段进模型上下文没问题，
 * 但出站答复里不能出现完整号码 —— 由 {@code RedactionMiddleware} 统一处理。
 * <b>业务层不要自己脱敏</b>（两处脱敏会互相干扰，且审计留痕会记下未脱敏的原文）。</p>
 */
@TableName("cs_order")
public class OrderPO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 订单号（形如 SO202611250001）。 */
    private String orderNo;

    /** 下单用户。 */
    private String userId;

    /** 状态：PENDING_PAYMENT / PAID / SHIPPED / COMPLETED / REFUNDED。 */
    private String status;

    /** 订单金额。 */
    private BigDecimal amount;

    /** 商品名称。 */
    private String itemName;

    /** 收货电话。 */
    private String receiverPhone;

    /** 收货人。 */
    private String receiverName;

    /** 物流单号。 */
    private String shippingNo;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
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

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getItemName() {
        return itemName;
    }

    public void setItemName(String itemName) {
        this.itemName = itemName;
    }

    public String getReceiverPhone() {
        return receiverPhone;
    }

    public void setReceiverPhone(String receiverPhone) {
        this.receiverPhone = receiverPhone;
    }

    public String getReceiverName() {
        return receiverName;
    }

    public void setReceiverName(String receiverName) {
        this.receiverName = receiverName;
    }

    public String getShippingNo() {
        return shippingNo;
    }

    public void setShippingNo(String shippingNo) {
        this.shippingNo = shippingNo;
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
