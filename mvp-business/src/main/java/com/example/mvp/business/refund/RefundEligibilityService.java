package com.example.mvp.business.refund;

import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.entity.RefundPO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import com.example.mvp.business.order.OrderService;

/**
 * 退款资格校验（站 50，对齐生产级客服系统的 {@code checkRefundEligibility}）。
 *
 * <p><b>这是「确定性」的第一道闸</b>：五条规则全部是机械判定，
 * 不需要模型参与 —— 模型只负责把用户的话翻译成参数，
 * 「能不能退」由代码回答。</p>
 *
 * <p>五条规则（任一不过即拒绝）：</p>
 * <ol>
 *   <li><b>订单归属</b>：订单必须存在且属于当前用户（跨用户的订单号 = 水平越权，直接拒）；</li>
 *   <li><b>订单状态</b>：只有 PAID / SHIPPED 可退（未支付没有退款对象，已退款不重复）；</li>
 *   <li><b>七天时效</b>：下单后 7 天内（对齐平台「七天无理由」的机械口径）；</li>
 *   <li><b>不重复申请</b>：该订单已有进行中/已通过的退款申请 ⇒ 不再登记；</li>
 *   <li><b>金额上限</b>：退款金额不得超过订单金额。</li>
 * </ol>
 *
 * <p>⚠️ 本类<b>不核实购买时间的真实性，也不覆盖全部退款政策</b> ——
 * 政策口径以知识库为准。这一点必须写进工具描述，否则模型会拿它当政策答复。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class RefundEligibilityService {

    /** 可退的订单状态。 */
    public static final Set<String> REFUNDABLE_STATUS = Set.of("PAID", "SHIPPED");

    /** 已存在申请时的阻断状态。 */
    public static final Set<String> BLOCKING_REFUND_STATUS = Set.of("APPLYING", "REVIEWING", "APPROVED");

    /** 七天无理由的机械口径。 */
    public static final int REFUND_WINDOW_DAYS = 7;

    /** 判定结果：能不能退、为什么不能、最多能退多少、截止到什么时候。 */
    public record Eligibility(boolean eligible, String code, String message,
                              BigDecimal refundableAmount, LocalDateTime deadline) {

        static Eligibility reject(String code, String message) {
            return new Eligibility(false, code, message, null, null);
        }

        static Eligibility pass(BigDecimal refundableAmount, LocalDateTime deadline) {
            return new Eligibility(true, "PASS", "具备退款资格", refundableAmount, deadline);
        }
    }

    private final OrderService orderService;
    private final RefundService refundService;

    @Autowired
    public RefundEligibilityService(OrderService orderService, RefundService refundService) {
        this.orderService = orderService;
        this.refundService = refundService;
    }

    /**
     * 判定退款资格。
     *
     * @param orderNo 订单号
     * @param userId  当前用户（<b>必填</b>：归属校验靠它）
     * @param amount  拟退金额（可空 = 不限，按订单全额）
     */
    public Eligibility evaluate(String orderNo, String userId, BigDecimal amount) {
        if (orderNo == null || orderNo.isBlank()) {
            return Eligibility.reject("ORDER_NO_MISSING", "缺少订单号，无法判断退款资格");
        }
        if (userId == null || userId.isBlank()) {
            return Eligibility.reject("USER_ID_MISSING", "无法确认当前用户身份，不能判断退款资格");
        }
        // ① 订单归属：查询自带 userId 过滤 ⇒ 别人的订单与不存在的订单一样查不到。
        //    ⚠️ 查不到时 OrderService 会抛「订单不存在」（既有语义，且不泄露订单是否存在）。
        OrderPO order = orderService.queryByOrderNo(orderNo.trim(), userId);
        if (order == null) {
            return Eligibility.reject("ORDER_NOT_FOUND", "未找到属于你的该订单");
        }
        // ② 订单状态
        if (!REFUNDABLE_STATUS.contains(order.getStatus())) {
            return Eligibility.reject("ORDER_STATUS_NOT_REFUNDABLE",
                    "订单当前状态为 " + order.getStatus() + "，不满足退款条件（仅已支付/已发货可退）");
        }
        // ③ 七天时效
        LocalDateTime created = order.getCreateTime();
        LocalDateTime deadline = created == null ? null : created.plusDays(REFUND_WINDOW_DAYS);
        if (deadline != null && LocalDateTime.now().isAfter(deadline)) {
            return Eligibility.reject("REFUND_WINDOW_EXPIRED",
                    "下单已超过 " + REFUND_WINDOW_DAYS + " 天（七天无理由时效已过）");
        }
        // ④ 不重复申请
        if (refundService != null) {
            List<RefundPO> existing = refundService.listByOrderNo(order.getOrderNo(), userId);
            for (RefundPO refund : existing) {
                if (refund.getStatus() != null && BLOCKING_REFUND_STATUS.contains(refund.getStatus())) {
                    return Eligibility.reject("REFUND_ALREADY_APPLIED",
                            "该订单已有退款申请（" + refund.getRefundNo() + "，状态 " + refund.getStatus() + "），不能重复登记");
                }
            }
        }
        // ⑤ 金额上限
        if (amount != null && order.getAmount() != null && amount.compareTo(order.getAmount()) > 0) {
            return Eligibility.reject("AMOUNT_EXCEEDS_ORDER",
                    "退款金额 " + amount + " 超过订单金额 " + order.getAmount());
        }
        return Eligibility.pass(order.getAmount(), deadline);
    }
}
