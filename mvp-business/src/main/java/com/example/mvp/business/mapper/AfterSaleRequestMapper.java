package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.AfterSaleRequestDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 售后申请 Mapper —— 对应 {@code cs_after_sale_request}。
 *
 * <p>退货与换货共用一张表，用 {@code kind} 区分 ⇒ 这里不需要两个 Mapper。</p>
 *
 * <h3>★ 站 59：审批用的三个查询（<b>人审视野：跨用户</b>）</h3>
 * <p>与 {@link RefundMapper} 同理：人审队列天然跨用户 ⇒ 绕过过滤层，
 * 但<b>自己把 {@code user_id} 写进 WHERE</b>，不依赖那层做越权防护。</p>
 */
@Mapper
public interface AfterSaleRequestMapper extends BaseMapper<AfterSaleRequestDO> {

    /** 待人工复核的售后申请（人审视野：跨用户）。 */
    @Select("SELECT id, kind, order_no AS orderNo, user_id AS userId, reason, target_spec AS targetSpec, "
            + "status, approver, approve_time AS approveTime, create_time AS createTime, "
            + "approve_note AS approveNote "
            + "FROM cs_after_sale_request WHERE status = 'PENDING_REVIEW' ORDER BY id DESC LIMIT #{limit}")
    @InterceptorIgnore(tenantLine = "true")
    List<AfterSaleRequestDO> listPendingForApproval(@Param("limit") int limit);

    /** 查一行（人审视野）。 */
    @Select("SELECT id, kind, order_no AS orderNo, user_id AS userId, reason, target_spec AS targetSpec, "
            + "status, approver, approve_time AS approveTime, create_time AS createTime, "
            + "approve_note AS approveNote FROM cs_after_sale_request WHERE id = #{id}")
    @InterceptorIgnore(tenantLine = "true")
    AfterSaleRequestDO findForApproval(@Param("id") Long id);

    /** 状态流转（<b>CAS</b>）。 */
    @Update("UPDATE cs_after_sale_request SET status = #{target}, approver = #{operator}, "
            + "approve_time = #{at}, approve_note = #{note}, update_time = #{at} "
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
