package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * ★ 站 14：物流轨迹节点 PO —— 对应 {@code cs_logistics_trace} 表。
 *
 * <p><b>为什么有 {@code userId} 这一列（冗余）</b>：站 11 阶段 C 的 DAO 层用户范围拦截器
 * 会给每条 SQL 自动补 {@code where user_id = <当前身份>}。
 * 轨迹本身是「订单的属性」，但没有这一列就无法被那层兜底覆盖 ——
 * <b>宁可多存一列，也不要让「忘了写 where」变成越权</b>。</p>
 */
@TableName("cs_logistics_trace")
public class LogisticsTracePO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 订单号。 */
    private String orderNo;

    /** 归属用户（冗余列，供 DAO 层用户范围拦截器兜底）。 */
    private String userId;

    /** 物流单号。 */
    private String shippingNo;

    /** 节点序号（从 1 递增，轨迹按它排序）。 */
    private Integer seq;

    /** 节点发生时间。 */
    private LocalDateTime nodeTime;

    /** 节点所在城市/网点。 */
    private String location;

    /** 节点描述（如「已揽收」）。 */
    private String description;

    private LocalDateTime createTime;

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

    public String getShippingNo() {
        return shippingNo;
    }

    public void setShippingNo(String shippingNo) {
        this.shippingNo = shippingNo;
    }

    public Integer getSeq() {
        return seq;
    }

    public void setSeq(Integer seq) {
        this.seq = seq;
    }

    public LocalDateTime getNodeTime() {
        return nodeTime;
    }

    public void setNodeTime(LocalDateTime nodeTime) {
        this.nodeTime = nodeTime;
    }

    public String getLocation() {
        return location;
    }

    public void setLocation(String location) {
        this.location = location;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
