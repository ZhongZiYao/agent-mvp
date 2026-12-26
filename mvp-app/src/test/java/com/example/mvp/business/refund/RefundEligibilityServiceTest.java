package com.example.mvp.business.refund;

import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.entity.RefundPO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.business.order.OrderService;

/**
 * ★ 站 50：退款资格闸的五条规则（逐条钉住）。
 *
 * <p>这道闸是「确定性」的核心：它不依赖模型，规则改了就有一条用例红。</p>
 */
class RefundEligibilityServiceTest {

    private static final String USER = "u-demo";
    private static final String ORDER_NO = "SO202612150001";

    private static OrderPO order(String status, BigDecimal amount, int daysAgo) {
        OrderPO po = new OrderPO();
        po.setOrderNo(ORDER_NO);
        po.setUserId(USER);
        po.setStatus(status);
        po.setAmount(amount);
        po.setCreateTime(LocalDateTime.now().minusDays(daysAgo));
        return po;
    }

    private static OrderService orderService(OrderPO order) {
        return new OrderService(new OrderService.OrderQuery() {
            @Override
            public Optional<OrderPO> find(String orderNo, String userId) {
                // 归属校验在 service 里：订单号对但用户不对 ⇒ 查不到
                return order != null && order.getOrderNo().equals(orderNo) && order.getUserId().equals(userId)
                        ? Optional.of(order) : Optional.empty();
            }

            @Override
            public List<OrderPO> list(String userId, String status, int limit) {
                return List.of();
            }
        });
    }

    private static RefundService refundService(List<RefundPO> existing) {
        return new RefundService(new RefundService.RefundQuery() {
            @Override
            public Optional<RefundPO> findByRefundNo(String refundNo, String userId) {
                return existing.stream().filter(r -> r.getRefundNo().equals(refundNo)).findFirst();
            }

            @Override
            public List<RefundPO> listByOrderNo(String orderNo, String userId) {
                List<RefundPO> out = new ArrayList<>();
                for (RefundPO r : existing) {
                    if (r.getOrderNo().equals(orderNo) && r.getUserId().equals(userId)) {
                        out.add(r);
                    }
                }
                return out;
            }
        });
    }

    private static RefundEligibilityService service(OrderPO order, List<RefundPO> existing) {
        return new RefundEligibilityService(orderService(order), refundService(existing));
    }

    @Test
    @DisplayName("站50-01：正常订单（已支付、2 天内、无重复申请）⇒ 具备资格")
    void eligibleOrderPasses() {
        RefundEligibilityService.Eligibility result =
                service(order("PAID", new BigDecimal("299.00"), 2), List.of())
                        .evaluate(ORDER_NO, USER, null);
        assertTrue(result.eligible(), "应具备资格：" + result.message());
        assertEquals("PASS", result.code());
        assertEquals(new BigDecimal("299.00"), result.refundableAmount());
    }

    @Test
    @DisplayName("站50-02：订单不属于当前用户 ⇒ 查不到（水平越权，与「不存在」同一口径）")
    void foreignOrderRejected() {
        OrderPO order = order("PAID", new BigDecimal("299.00"), 2);
        // 订单号对但用户不对 ⇒ 归属过滤把它挡掉 ⇒ 既有语义是抛「订单不存在」
        com.example.mvp.core.exception.AbstractException e = org.junit.jupiter.api.Assertions.assertThrows(
                com.example.mvp.core.exception.AbstractException.class,
                () -> service(order, List.of()).evaluate(ORDER_NO, "u-other", null));
        assertTrue(e.getMessage().contains("订单"), "应说明订单查不到：" + e.getMessage());
    }

    @Test
    @DisplayName("站50-03：订单状态不可退（未支付 / 已退款）⇒ 拒绝")
    void nonRefundableStatusRejected() {
        for (String status : List.of("PENDING_PAYMENT", "COMPLETED", "REFUNDED")) {
            RefundEligibilityService.Eligibility result =
                    service(order(status, new BigDecimal("299.00"), 1), List.of())
                            .evaluate(ORDER_NO, USER, null);
            assertFalse(result.eligible(), "状态 " + status + " 不应可退");
            assertEquals("ORDER_STATUS_NOT_REFUNDABLE", result.code());
        }
    }

    @Test
    @DisplayName("站50-04：超过七天时效 ⇒ 拒绝")
    void windowExpiredRejected() {
        RefundEligibilityService.Eligibility result =
                service(order("SHIPPED", new BigDecimal("299.00"), 30), List.of())
                        .evaluate(ORDER_NO, USER, null);
        assertFalse(result.eligible());
        assertEquals("REFUND_WINDOW_EXPIRED", result.code());
    }

    @Test
    @DisplayName("站50-05：已有进行中的退款申请 ⇒ 拒绝重复登记")
    void duplicateRejected() {
        RefundPO existing = new RefundPO();
        existing.setRefundNo("RF202612150001");
        existing.setOrderNo(ORDER_NO);
        existing.setUserId(USER);
        existing.setStatus("APPLYING");
        RefundEligibilityService.Eligibility result =
                service(order("PAID", new BigDecimal("299.00"), 1), List.of(existing))
                        .evaluate(ORDER_NO, USER, null);
        assertFalse(result.eligible());
        assertEquals("REFUND_ALREADY_APPLIED", result.code());
    }

    @Test
    @DisplayName("站50-06：退款金额超过订单金额 ⇒ 拒绝")
    void amountExceedsOrderRejected() {
        RefundEligibilityService.Eligibility result =
                service(order("PAID", new BigDecimal("299.00"), 1), List.of())
                        .evaluate(ORDER_NO, USER, new BigDecimal("500.00"));
        assertFalse(result.eligible());
        assertEquals("AMOUNT_EXCEEDS_ORDER", result.code());
    }
}
