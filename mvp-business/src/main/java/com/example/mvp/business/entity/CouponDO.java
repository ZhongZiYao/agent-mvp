package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 优惠券（券模板）—— 对应 {@code cs_coupon} 表。
 *
 * <p><b>券模板 ≠ 用户手里的券</b>：本表是「平台发了什么券」，
 * 用户实际持有哪几张在 {@link UserCouponDO}，
 * 两者靠 {@code coupon_no} 关联。</p>
 *
 * <p><b>⚠️ 门槛与面额只是「券面登记值」</b>：{@code threshold}（满多少可用）
 * 与 {@code discount}（券面优惠值）来自券的登记，
 * <b>不代表用户结算时一定减这么多</b> —— 是否可用、实际减多少以结算页为准。
 * 工具口径里必须原样传达这一句，否则模型就会把券面额说成「保证省 X 元」。</p>
 *
 * <p><b>⚠️ scope（适用类目）为空 = 全场可用</b>：
 * 空值不是「没填所以不知道」，是一个有业务含义的取值 —— 全场。</p>
 */
@TableName("cs_coupon")
public class CouponDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 券号（形如 C001，全局唯一）。 */
    private String couponNo;

    /** 券名（如「新人全场满减券」）。 */
    private String name;

    /** 使用门槛（满多少可用）。 */
    private BigDecimal threshold;

    /** 券面优惠值。 */
    private BigDecimal discount;

    /** 适用类目；空 = 全场。 */
    private String scope;

    /** 生效时间。 */
    private LocalDateTime startTime;

    /** 失效时间。 */
    private LocalDateTime endTime;

    /** 状态：ACTIVE（已启用）/ INACTIVE（未启用）/ EXPIRED（已结束）。 */
    private String status;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getCouponNo() {
        return couponNo;
    }

    public void setCouponNo(String couponNo) {
        this.couponNo = couponNo;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public BigDecimal getThreshold() {
        return threshold;
    }

    public void setThreshold(BigDecimal threshold) {
        this.threshold = threshold;
    }

    public BigDecimal getDiscount() {
        return discount;
    }

    public void setDiscount(BigDecimal discount) {
        this.discount = discount;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public LocalDateTime getStartTime() {
        return startTime;
    }

    public void setStartTime(LocalDateTime startTime) {
        this.startTime = startTime;
    }

    public LocalDateTime getEndTime() {
        return endTime;
    }

    public void setEndTime(LocalDateTime endTime) {
        this.endTime = endTime;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }
}
