package com.example.mvp.business.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.mvp.business.entity.InvoiceRequestDO;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 发票申请 Mapper —— 对应 {@code cs_invoice_request}。
 */
@Mapper
public interface InvoiceRequestMapper extends BaseMapper<InvoiceRequestDO> {

    /**
     * ★ 站 66：待审的发票申请（人审视野：跨用户；只被管理员接口调用）。
     *
     * <p>形状与 {@code RefundMapper#listPendingForApproval} 完全一致 ——
     * 审批队列是<b>跨业务域</b>汇总的，三个域的适配器形状必须一样，
     * 不然 {@code ApprovalService} 的聚合口径就会分叉。</p>
     *
     * <p>⚠️ {@code @InterceptorIgnore} 的理由同退款：人审队列<b>天然要跨用户</b>
     * ⇒ 那层用户范围过滤在这里必然失效 ⇒ 只能靠这一层的<b>管理员角色判定</b>兜住。</p>
     */
    @Select("SELECT id, invoice_no AS invoiceNo, order_no AS orderNo, user_id AS userId, "
            + "invoice_title AS invoiceTitle, tax_no AS taxNo, status, approver, "
            + "approve_time AS approveTime, approve_note AS approveNote, "
            + "create_time AS createTime FROM cs_invoice_request "
            + "WHERE status = 'PENDING_REVIEW' ORDER BY id DESC LIMIT #{limit}")
    @InterceptorIgnore(tenantLine = "true")
    List<InvoiceRequestDO> listPendingForApproval(@Param("limit") int limit);

    /** 查一行（人审视野；{@code userId} 传空表示不限申请人）。 */
    @Select("SELECT id, invoice_no AS invoiceNo, order_no AS orderNo, user_id AS userId, "
            + "invoice_title AS invoiceTitle, tax_no AS taxNo, status, approver, "
            + "approve_time AS approveTime, approve_note AS approveNote, "
            + "create_time AS createTime FROM cs_invoice_request WHERE id = #{id}")
    @InterceptorIgnore(tenantLine = "true")
    InvoiceRequestDO findForApproval(@Param("id") Long id);

    /**
     * 状态流转（<b>CAS</b>：只有还处于 {@code expected} 的那一行能被改）。
     *
     * <p>{@code user_id = #{userId}} 也写进 WHERE ⇒ 即使这条 SQL 绕过了过滤层，
     * 也只可能改到<b>申请人自己</b>的那一行（与退款/售后同口径）。</p>
     */
    @Update("UPDATE cs_invoice_request SET status = #{target}, approver = #{operator}, "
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
