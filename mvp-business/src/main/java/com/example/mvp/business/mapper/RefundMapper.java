package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.RefundPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * ★ 站 14：退款单 Mapper。
 *
 * <p>这张表的 mapper 迟到了一站：表在站 10 就建好了，但此前没有任何代码用它。
 * 站 14 的「退款状态查询」工具接上它。</p>
 *
 * <h3>★ 站 59：审批用的三个查询（<b>人审视野：跨用户</b>）</h3>
 * <p>退款申请登记时状态是 {@code APPLYING}（待人工复核），字段 {@code approver} /
 * {@code approve_time} <b>早就建好了，只是没人能批</b>。</p>
 *
 * <p><b>⚠️ 为什么这三个方法带 {@code @InterceptorIgnore}</b>：
 * DAO 层会自动按 {@code user_id = 当前身份} 过滤（那是本项目的<b>隔离安全网</b>），
 * 而<b>人审队列天然要跨用户</b>（管理员看的是所有人的待审）。
 * ⇒ 这三个方法<b>只被管理员接口调用</b>，并且<b>自己把 {@code user_id} 写进 WHERE</b>
 * （更新时）⇒ 不依赖那层过滤来防越权。</p>
 */
@Mapper
public interface RefundMapper extends BaseMapper<RefundPO> {

    /** 待人工复核的退款申请（人审视野：跨用户）。 */
    @Select("SELECT id, refund_no AS refundNo, order_no AS orderNo, user_id AS userId, amount, reason, "
            + "status, approver, approve_time AS approveTime, create_time AS createTime, "
            + "approve_note AS approveNote "
            + "FROM cs_refund WHERE status = 'APPLYING' ORDER BY id DESC LIMIT #{limit}")
    @InterceptorIgnore(tenantLine = "true")
    List<RefundPO> listPendingForApproval(@Param("limit") int limit);

    /** 查一行（人审视野；{@code userId} 传空表示不限申请人）。 */
    @Select("SELECT id, refund_no AS refundNo, order_no AS orderNo, user_id AS userId, amount, reason, "
            + "status, approver, approve_time AS approveTime, create_time AS createTime, "
            + "approve_note AS approveNote FROM cs_refund WHERE id = #{id}")
    @InterceptorIgnore(tenantLine = "true")
    RefundPO findForApproval(@Param("id") Long id);

    /**
     * 状态流转（<b>CAS</b>：只有还处于 {@code expected} 的那一行能被改）。
     *
     * <p>{@code user_id = #{userId}} 也写进 WHERE ⇒ 即使这条 SQL 绕过了过滤层，
     * 也只可能改到<b>申请人自己</b>的那一行。</p>
     */
    @Update("UPDATE cs_refund SET status = #{target}, approver = #{operator}, approve_time = #{at}, "
            + "approve_note = #{note}, update_time = #{at} "
            + "WHERE id = #{id} AND user_id = #{userId} AND status = #{expected}")
    @InterceptorIgnore(tenantLine = "true")
    int decideForApproval(@Param("id") Long id,
                           @Param("userId") String userId,
                           @Param("expected") String expected,
                           @Param("target") String target,
                           @Param("operator") String operator,
                           @Param("note") String note,
                           @Param("at") LocalDateTime at);
}
