package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 催发货请求 DO —— 对应 {@code cs_urge_request} 表。
 *
 * <p><b>这张表是「请求」不是「动作」</b>：登记一行只表示「用户催过了，
 * 运营会看一眼」，它<b>不改变订单状态</b>，也<b>不承诺任何发货时间</b>。
 * 工具描述与返回文案都必须把这两句话说在前面 ——
 * 「登记了催发货」被用户理解成「马上就能发」，是这类工具最容易踩的坑。</p>
 *
 * <p><b>⚠️ 没有「备注 / 处理结果」列</b>：本批只落「谁催了哪一单、什么时候催的」，
 * 运营侧的处理过程在本系统之外。往这张表加处理流程会牵出工单体系，
 * 那是另一个域的活（不越界）。</p>
 */
@TableName("cs_urge_request")
public class UrgeRequestDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 催发货单号（形如 UR202611250001）。 */
    private String urgeNo;

    /** 关联订单号。 */
    private String orderNo;

    /** 发起用户（数据范围：只能查自己的）。 */
    private String userId;

    /** 处理状态：PENDING / HANDLED / CLOSED。 */
    private String status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUrgeNo() {
        return urgeNo;
    }

    public void setUrgeNo(String urgeNo) {
        this.urgeNo = urgeNo;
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
