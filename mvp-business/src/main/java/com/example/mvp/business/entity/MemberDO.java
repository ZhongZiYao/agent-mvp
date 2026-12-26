package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 会员档案 DO —— 对应 {@code cs_member} 表。
 *
 * <p><b>为什么叫 DO 不叫 PO</b>：本项目里 {@code *PO} 是「订单 / 退款 / 物流」这类
 * 业务单据的映射（{@code OrderPO} / {@code RefundPO}），
 * {@code *DO} 是「平台侧状态表」的映射（{@code AuditLogDO} / {@code SlotFillingProgressDO}）。
 * 会员档案是平台侧状态，不是单据 —— 沿用 DO 后缀是为了和既有约定一致，
 * 不是为了另立门户。</p>
 *
 * <p><b>⚠️ 这张表里没有「升级条件」也没有「兑换规则」</b>：
 * 积分规则与升级条件是商城侧的口径，本系统只读余额与权益清单。
 * <b>工具描述里必须写清这一点</b>，否则模型会顺手编一条「再消费 500 元可升级」。</p>
 *
 * <p><b>⚠️ 数据范围</b>：{@code user_id} 有唯一约束，且 DAO 层的用户范围拦截器
 * （{@code UserScopeLineHandler}）会自动给这张表补 {@code AND user_id = 当前用户}
 * —— service 层再显式过滤一次，两层都生效才是双保险。</p>
 */
@TableName("cs_member")
public class MemberDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 用户标识（与 {@code cs_user.user_id} 一致；一人一档）。 */
    private String userId;

    /** 会员等级：BRONZE / SILVER / GOLD / PLATINUM。 */
    private String level;

    /** 积分余额。 */
    private Long points;

    /** 即将到期积分（到期规则以商城页面为准，本系统不判定）。 */
    private Long expiringPoints;

    /** 权益清单（多项以「；」分隔）。 */
    private String benefits;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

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

    public String getLevel() {
        return level;
    }

    public void setLevel(String level) {
        this.level = level;
    }

    public Long getPoints() {
        return points;
    }

    public void setPoints(Long points) {
        this.points = points;
    }

    public Long getExpiringPoints() {
        return expiringPoints;
    }

    public void setExpiringPoints(Long expiringPoints) {
        this.expiringPoints = expiringPoints;
    }

    public String getBenefits() {
        return benefits;
    }

    public void setBenefits(String benefits) {
        this.benefits = benefits;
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
