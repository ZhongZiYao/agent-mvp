package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 用户持有的券 —— 对应 {@code cs_user_coupon} 表。
 *
 * <p><b>⚠️ 这是本域唯一的「用户级数据」</b>：
 * 查它<b>必须</b>带 {@code userId} 过滤（来自已鉴权身份，不是模型给的参数），
 * 否则就开了一个「谁的券都能查」的越权口子。</p>
 *
 * <p><b>⚠️ status 是「这张券现在的状态」，不是券模板的状态</b>：
 * {@code UNUSED}（未使用）/ {@code USED}（已使用）/ {@code EXPIRED}（已过期未使用）。
 * 一张 {@code UNUSED} 的用户券，对应的券模板若已过期，它就<b>不可用</b> ——
 * 「用户还持有」与「用户还能用」是两件事。</p>
 */
@TableName("cs_user_coupon")
public class UserCouponDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 持有者（数据范围：按此列过滤）。 */
    private String userId;

    /** 券号（关联 {@code cs_coupon.coupon_no}）。 */
    private String couponNo;

    /** 状态：UNUSED / USED / EXPIRED。 */
    private String status;

    /** 领取时间。 */
    private LocalDateTime obtainedAt;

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

    public String getCouponNo() {
        return couponNo;
    }

    public void setCouponNo(String couponNo) {
        this.couponNo = couponNo;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getObtainedAt() {
        return obtainedAt;
    }

    public void setObtainedAt(LocalDateTime obtainedAt) {
        this.obtainedAt = obtainedAt;
    }
}
