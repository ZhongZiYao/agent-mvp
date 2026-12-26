package com.example.mvp.business.approval;

import com.example.mvp.business.entity.AfterSaleRequestDO;
import com.example.mvp.business.entity.RefundPO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 59：<b>两个适配器</b>的测试（窄接口注入假实现，不连数据库）。
 *
 * <p>盯三件事：<b>原生状态词 ↔ 统一口径</b>的映射、<b>越权过滤</b>、
 * 以及<b>写回时用的是原生状态词</b>（不是统一口径的名字 —— 否则库里会多出一套词）。</p>
 */
class ApprovalTargetTest {

    // ---------------- 退款 ----------------

    private static RefundPO refund(String status, String userId) {
        RefundPO row = new RefundPO();
        row.setId(1L);
        row.setRefundNo("RF20261215001");
        row.setOrderNo("SO20261215001");
        row.setUserId(userId);
        row.setAmount(new BigDecimal("299.00"));
        row.setReason("不想要了");
        row.setStatus(status);
        return row;
    }

    @Test
    @DisplayName("站59-10：退款状态词映射 —— APPLYING=待审，APPROVED/REFUNDED=已通过，REJECTED=已驳回")
    void refundStatusMapping() {
        assertEquals(ApprovalStatus.PENDING, RefundApprovalTarget.mapStatus("APPLYING"));
        assertEquals(ApprovalStatus.APPROVED, RefundApprovalTarget.mapStatus("APPROVED"));
        assertEquals(ApprovalStatus.APPROVED, RefundApprovalTarget.mapStatus("REFUNDED"),
                "已退款是审批通过之后的另一个状态 ⇒ 统一口径算已通过");
        assertEquals(ApprovalStatus.REJECTED, RefundApprovalTarget.mapStatus("REJECTED"));
    }

    @Test
    @DisplayName("站59-11：退款适配器 —— 越权查不到；写回用原生状态词 APPLYING")
    void refundTargetGuardsAndWritesNativeStatus() {
        String[] captured = new String[3];
        RefundApprovalTarget.Store store = new RefundApprovalTarget.Store() {
            @Override
            public List<RefundPO> listPending(int limit) {
                return List.of(refund("APPLYING", "u1"));
            }

            @Override
            public RefundPO findById(Long id) {
                return refund("APPLYING", "u1");
            }

            @Override
            public int decide(Long id, String userId, String expected, String target, String operator,
                              String note,
                              LocalDateTime at) {
                captured[0] = expected;
                captured[1] = target;
                captured[2] = userId;
                return 1;
            }
        };
        RefundApprovalTarget target = new RefundApprovalTarget(store);

        assertEquals(1, target.listPending(10).size());
        assertTrue(target.find(1L, "u1").isPresent(), "本人能查");
        assertTrue(target.find(1L, "u2").isEmpty(), "别人的查不到（水平越权口径）");

        assertTrue(target.decide(1L, "u1", ApprovalStatus.PENDING, ApprovalStatus.APPROVED,
                "admin-1", null, LocalDateTime.now()));
        assertEquals("APPLYING", captured[0], "CAS 的期望值必须是原生状态词");
        assertEquals("APPROVED", captured[1]);
        assertEquals("u1", captured[2], "写回条件里必须带申请人");
    }

    @Test
    @DisplayName("站59-12：退款适配器 —— CAS 没命中就是没批成（返回 false，不假装成功）")
    void refundTargetReportsCasMiss() {
        RefundApprovalTarget.Store store = new RefundApprovalTarget.Store() {
            @Override
            public List<RefundPO> listPending(int limit) {
                return List.of();
            }

            @Override
            public RefundPO findById(Long id) {
                return refund("APPLYING", "u1");
            }

            @Override
            public int decide(Long id, String userId, String expected, String target, String operator,
                              String note,
                              LocalDateTime at) {
                return 0;   // 影响行数 0 ⇒ 没命中
            }
        };
        RefundApprovalTarget target = new RefundApprovalTarget(store);

        assertFalse(target.decide(1L, "u1", ApprovalStatus.PENDING, ApprovalStatus.APPROVED,
                "admin-1", null, LocalDateTime.now()));
    }

    // ---------------- 售后 ----------------

    private static AfterSaleRequestDO afterSale(String status, String userId) {
        AfterSaleRequestDO row = new AfterSaleRequestDO();
        row.setId(2L);
        row.setKind("退货");
        row.setOrderNo("SO20261215002");
        row.setUserId(userId);
        row.setReason("尺码不合适");
        row.setStatus(status);
        return row;
    }

    @Test
    @DisplayName("站59-13：售后适配器 —— 状态映射、越权过滤、写回用 PENDING_REVIEW")
    void afterSaleTargetMapsAndGuards() {
        assertEquals(ApprovalStatus.PENDING, AfterSaleApprovalTarget.mapStatus("PENDING_REVIEW"));
        assertEquals(ApprovalStatus.APPROVED, AfterSaleApprovalTarget.mapStatus("APPROVED"));
        assertEquals(ApprovalStatus.REJECTED, AfterSaleApprovalTarget.mapStatus("REJECTED"));

        String[] captured = new String[2];
        AfterSaleApprovalTarget.Store store = new AfterSaleApprovalTarget.Store() {
            @Override
            public List<AfterSaleRequestDO> listPending(int limit) {
                return List.of(afterSale("PENDING_REVIEW", "u1"));
            }

            @Override
            public AfterSaleRequestDO findById(Long id) {
                return afterSale("PENDING_REVIEW", "u1");
            }

            @Override
            public int decide(Long id, String userId, String expected, String target, String operator,
                              String note,
                              LocalDateTime at) {
                captured[0] = expected;
                captured[1] = target;
                return 1;
            }
        };
        AfterSaleApprovalTarget target = new AfterSaleApprovalTarget(store);

        assertEquals(1, target.listPending(10).size());
        assertTrue(target.find(2L, "u1").isPresent());
        assertTrue(target.find(2L, "u2").isEmpty(), "别人的查不到");

        assertTrue(target.decide(2L, "u1", ApprovalStatus.PENDING, ApprovalStatus.REJECTED,
                "admin-1", null, LocalDateTime.now()));
        assertEquals("PENDING_REVIEW", captured[0]);
        assertEquals("REJECTED", captured[1]);
    }
}
