package com.example.mvp.business.refund;

import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.entity.RefundPO;
import com.example.mvp.business.mapper.RefundMapper;
import com.example.mvp.business.order.OrderService;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 退款申请登记（站 50，对齐生产级客服系统的 {@code submitRefund}）。
 *
 * <p><b>只登记，不执行</b>：写一行 {@code cs_refund}（status=APPLYING、approver 为空），
 * 等人工复核。刻意<b>不</b>接支付渠道、不扣款 ——
 * 「受理申请」与「退款获批」与「资金到账」是三件事，工具描述里必须这么写。</p>
 *
 * <p>⚠️ 登记前<b>强制过资格闸</b>：{@link RefundEligibilityService} 不过 ⇒ 拒绝登记。
 * 这道闸在<b>代码里</b>，不靠提示词自觉 —— 模型跳步调用会被拒。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class RefundRequestService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** 申请单号：RF + 时间戳 + 3 位随机（与 {@code ToolParamValidator.REFUND_NO} 同形状）。 */
    static String nextRefundNo() {
        int salt = ThreadLocalRandom.current().nextInt(100, 1000);
        return "RF" + LocalDateTime.now().format(NO_FMT) + salt;
    }

    /** 写入口（窄接口）：单测注入假实现，生产走 MyBatis。 */
    public interface RefundInsert {
        void insert(RefundPO row);
    }

    private final OrderService orderService;
    private final RefundService refundService;
    private final RefundEligibilityService eligibilityService;
    private final RefundInsert insert;

    @Autowired
    public RefundRequestService(OrderService orderService,
                                RefundService refundService,
                                RefundEligibilityService eligibilityService,
                                RefundMapper refundMapper) {
        this(orderService, refundService, eligibilityService,
                refundMapper == null ? row -> {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "退款申请不可用（数据库未配置）");
                } : refundMapper::insert);
    }

    /** 单测用：直接给写入实现。 */
    public RefundRequestService(OrderService orderService,
                         RefundService refundService,
                         RefundEligibilityService eligibilityService,
                         RefundInsert insert) {
        this.orderService = orderService;
        this.refundService = refundService;
        this.eligibilityService = eligibilityService;
        this.insert = insert;
    }

    /**
     * 登记一条待人工复核的退款申请。
     *
     * @return 登记成功后的申请单；资格不过时抛 {@code ServiceException}
     */
    public RefundPO submit(String orderNo, String userId, String reason, BigDecimal amount) {
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "无法确认当前用户身份，不能登记退款申请");
        }
        // ① 资格闸（内部含订单归属校验）
        RefundEligibilityService.Eligibility eligibility = eligibilityService.evaluate(orderNo, userId, amount);
        if (!eligibility.eligible()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR,
                    "不满足退款资格，已拒绝登记：" + eligibility.message());
        }
        // ② 取订单金额（缺失时按全额）
        OrderPO order = orderService.queryByOrderNo(orderNo.trim(), userId);
        BigDecimal finalAmount = order != null && order.getAmount() != null ? order.getAmount() : amount;

        RefundPO row = new RefundPO();
        row.setRefundNo(nextRefundNo());
        row.setOrderNo(orderNo.trim());
        row.setUserId(userId);
        row.setAmount(finalAmount);
        row.setReason(reason);
        row.setStatus("APPLYING");
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        insert.insert(row);
        return row;
    }

    /** 该订单已有的退款申请（按当前用户过滤）。 */
    public java.util.List<RefundPO> listByOrderNo(String orderNo, String userId) {
        return refundService == null ? java.util.List.of() : refundService.listByOrderNo(orderNo, userId);
    }

}
