package com.example.mvp.business.refund;

import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.entity.RefundPO;
import com.example.mvp.business.order.OrderService;
import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.core.exception.ServiceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 50：退款登记的<b>闸门在代码里</b> —— 跳步调用会被拒，而不是静默成功。
 */
class RefundRequestServiceTest {

    private static final String USER = "u-demo";
    private static final String ORDER_NO = "SO202612150001";

    private static OrderPO order(String status, int daysAgo) {
        OrderPO po = new OrderPO();
        po.setOrderNo(ORDER_NO);
        po.setUserId(USER);
        po.setStatus(status);
        po.setAmount(new BigDecimal("299.00"));
        po.setCreateTime(LocalDateTime.now().minusDays(daysAgo));
        return po;
    }

    private static OrderService orderService(OrderPO order) {
        return new OrderService(new OrderService.OrderQuery() {
            @Override
            public Optional<OrderPO> find(String orderNo, String userId) {
                return order != null && order.getOrderNo().equals(orderNo) && order.getUserId().equals(userId)
                        ? Optional.of(order) : Optional.empty();
            }

            @Override
            public List<OrderPO> list(String userId, String status, int limit) {
                return List.of();
            }
        });
    }

    private static RefundService refundService() {
        return new RefundService(new RefundService.RefundQuery() {
            @Override
            public Optional<RefundPO> findByRefundNo(String refundNo, String userId) {
                return Optional.empty();
            }

            @Override
            public List<RefundPO> listByOrderNo(String orderNo, String userId) {
                return List.of();
            }
        });
    }

    private static RefundRequestService service(OrderPO order, List<RefundPO> written) {
        OrderService os = orderService(order);
        RefundService rs = refundService();
        return new RefundRequestService(os, rs, new RefundEligibilityService(os, rs),
                written::add);
    }

    @Test
    @DisplayName("站50-13：资格通过 ⇒ 登记一条待人工复核的申请（不执行支付）")
    void registersRequestWhenEligible() {
        List<RefundPO> written = new ArrayList<>();
        RefundPO row = service(order("PAID", 2), written).submit(ORDER_NO, USER, "拍错了", null);
        assertNotNull(row);
        assertEquals(1, written.size());
        assertEquals("APPLYING", row.getStatus(), "登记的申请必须处于待复核态");
        assertEquals(null, row.getApprover(), "还没人审，不该有审批人");
        assertEquals(new BigDecimal("299.00"), row.getAmount());
        assertTrue(row.getRefundNo().startsWith("RF"), "申请单号应形如 RF…：" + row.getRefundNo());
    }

    @Test
    @DisplayName("站50-14：资格不过 ⇒ 拒绝登记（闸门在代码里，不靠提示词）")
    void refusesWhenNotEligible() {
        List<RefundPO> written = new ArrayList<>();
        RefundRequestService svc = service(order("PENDING_PAYMENT", 1), written);
        ServiceException e = assertThrows(ServiceException.class,
                () -> svc.submit(ORDER_NO, USER, "不想买了", null));
        assertTrue(e.getMessage().contains("不满足退款资格"), "拒绝原因要说清：" + e.getMessage());
        assertEquals(0, written.size(), "没通过资格就不该写任何行");
    }

    @Test
    @DisplayName("站50-15：跨用户订单 ⇒ 拒绝登记（水平越权）")
    void refusesForeignOrder() {
        List<RefundPO> written = new ArrayList<>();
        RefundRequestService svc = service(order("PAID", 1), written);
        assertThrows(AbstractException.class, () -> svc.submit(ORDER_NO, "u-other", "不想买了", null));
        assertEquals(0, written.size(), "越权时不该写任何行");
    }
}
