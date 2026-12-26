package com.example.mvp.business.refund;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.RefundPO;
import com.example.mvp.business.mapper.RefundMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * ★ 站 14：退款服务 —— 工具 {@code query_refund_status} 的业务实现。
 *
 * <p><b>只读</b>：本类不建退款单、不改状态 —— 站 14 拍板的口径是
 * 「写操作只登记不执行」，而登记能力留到批次 B。这一批只解决
 * 「我的退款现在到哪一步了」这个查询需求。</p>
 *
 * <p><b>⚠️ 状态语义不能在工具里被「翻译成承诺」</b>：
 * {@code APPLYING}（申请中）/ {@code APPROVED}（审核通过）/ {@code REFUNDED}（资金已退）
 * 三者<b>不是一回事</b>。工具描述与答复里都不许把「审核通过」说成「已退款」，
 * 更不许承诺到账时间。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class RefundService {

    /** 查询端口 —— 生产走 MyBatis-Plus，单测给假实现。 */
    public interface RefundQuery {

        /** 按退款单号 + 用户标识查。 */
        Optional<RefundPO> findByRefundNo(String refundNo, String userId);

        /** 按订单号 + 用户标识列该订单的退款单（时间倒序）。 */
        List<RefundPO> listByOrderNo(String orderNo, String userId);
    }

    private final RefundQuery query;

    @Autowired
    public RefundService(RefundMapper mapper) {
        this(new RefundQuery() {
            @Override
            public Optional<RefundPO> findByRefundNo(String refundNo, String userId) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "退款服务不可用（数据库未配置）");
                }
                return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<RefundPO>()
                        .eq(RefundPO::getRefundNo, refundNo)
                        // ★ 数据范围 —— 与 DAO 层拦截器双保险
                        .eq(RefundPO::getUserId, userId)));
            }

            @Override
            public List<RefundPO> listByOrderNo(String orderNo, String userId) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "退款服务不可用（数据库未配置）");
                }
                return mapper.selectList(new LambdaQueryWrapper<RefundPO>()
                        .eq(RefundPO::getOrderNo, orderNo)
                        .eq(RefundPO::getUserId, userId)
                        .orderByDesc(RefundPO::getCreateTime));
            }
        });
    }

    /** 单测用：直接给一个查询实现。 */
    public RefundService(RefundQuery query) {
        this.query = query;
    }

    /**
     * 按退款单号查。
     *
     * @throws ClientException 退款单号为空、或不存在（含「存在但不属于该用户」）
     */
    public RefundPO queryByRefundNo(String refundNo, String userId) {
        if (refundNo == null || refundNo.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "退款单号为空，无法查询");
        }
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "退款查询缺少用户标识（身份上下文未建立）");
        }
        return query.findByRefundNo(refundNo.trim(), userId)
                // ⚠️ 「不存在」与「不是你的」返回同一句 —— 不泄露退款单是否存在（与订单同口径）
                .orElseThrow(() -> new ClientException(ErrorCode.REFUND_NOT_FOUND, "退款单不存在：" + refundNo));
    }

    /**
     * 列某订单的退款单。
     *
     * @return 退款单列表；<b>没有退款单时返回空列表</b>（正常业务状态，不是异常）
     */
    public List<RefundPO> listByOrderNo(String orderNo, String userId) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "订单号为空，无法查询退款");
        }
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "退款查询缺少用户标识（身份上下文未建立）");
        }
        return query.listByOrderNo(orderNo.trim(), userId);
    }

    /**
     * 把退款状态翻译成人话 —— <b>业务规则在这一层，不在工具里</b>。
     *
     * <p>⚠️ 措辞刻意保守：审核通过 <b>不等于</b> 资金已退，更不能承诺到账时间。</p>
     */
    public String describeStatus(RefundPO refund) {
        String status = refund.getStatus();
        if (status == null) {
            return "状态未知";
        }
        return switch (status) {
            case "APPLYING" -> "申请中，等待审核";
            case "APPROVED" -> "审核已通过，等待退款执行（资金尚未到账，到账时间以支付渠道为准）";
            case "REJECTED" -> "审核未通过";
            case "REFUNDED" -> "已退款";
            default -> "状态未知（" + status + "）";
        };
    }
}
