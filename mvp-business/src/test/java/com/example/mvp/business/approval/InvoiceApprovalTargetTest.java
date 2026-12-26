package com.example.mvp.business.approval;

import com.example.mvp.business.entity.InvoiceRequestDO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 66：<b>发票申请接进审批队列</b>。
 *
 * <p>每个用例钉一个失效模式：状态词映射 / 越权查不到 / 写回用原生状态词 / CAS 没命中不假装成功。</p>
 */
class InvoiceApprovalTargetTest {

    private static InvoiceRequestDO invoice(String status, String userId) {
        InvoiceRequestDO row = new InvoiceRequestDO();
        row.setId(7L);
        row.setInvoiceNo("IV20261220001");
        row.setOrderNo("SO20261220002");
        row.setUserId(userId);
        row.setInvoiceTitle("杭州某某科技有限公司");
        row.setStatus(status);
        row.setCreateTime(LocalDateTime.now().minusDays(1));
        return row;
    }

    @Test
    @DisplayName("站66-01：发票状态词映射 —— 待审/通过/已开具/驳回")
    void invoiceStatusMapping() {
        assertEquals(ApprovalStatus.PENDING, InvoiceApprovalTarget.mapStatus("PENDING_REVIEW"));
        assertEquals(ApprovalStatus.APPROVED, InvoiceApprovalTarget.mapStatus("APPROVED"),
                "★ 复核通过（待人工开具）在审批视角里是「已通过」");
        assertEquals(ApprovalStatus.APPROVED, InvoiceApprovalTarget.mapStatus("ISSUED"),
                "★ 已开具（渠道事实）在审批视角里算「这单已办完」，与退款的 REFUNDED 同口径");
        assertEquals(ApprovalStatus.REJECTED, InvoiceApprovalTarget.mapStatus("REJECTED"));
    }

    @Test
    @DisplayName("站66-02：发票适配器 —— 越权查不到；写回用原生状态词 PENDING_REVIEW")
    void invoiceTargetGuardsAndWritesNativeStatus() {
        String[] captured = new String[3];
        InvoiceApprovalTarget.Store store = new InvoiceApprovalTarget.Store() {
            @Override
            public List<InvoiceRequestDO> listPending(int limit) {
                return List.of(invoice("PENDING_REVIEW", "u1"));
            }

            @Override
            public InvoiceRequestDO findById(Long id) {
                return invoice("PENDING_REVIEW", "u1");
            }

            @Override
            public int decide(Long id, String userId, String expected, String target, String operator,
                              String note, LocalDateTime at) {
                captured[0] = expected;
                captured[1] = target;
                captured[2] = userId;
                return 1;
            }
        };
        InvoiceApprovalTarget target = new InvoiceApprovalTarget(store);

        assertEquals(1, target.listPending(10).size());
        assertTrue(target.find(7L, "u1").isPresent(), "本人能查");
        assertTrue(target.find(7L, "u2").isEmpty(), "别人的查不到（水平越权口径）");

        assertTrue(target.decide(7L, "u1", ApprovalStatus.PENDING, ApprovalStatus.APPROVED,
                "admin-1", "同意开票", LocalDateTime.now()));
        assertEquals("PENDING_REVIEW", captured[0], "CAS 的期望值必须是原生状态词");
        assertEquals("APPROVED", captured[1]);
        assertEquals("u1", captured[2], "写回条件里必须带申请人");
    }

    @Test
    @DisplayName("站66-03：发票适配器 —— CAS 没命中就是没批成（返回 false，不假装成功）")
    void invoiceTargetReportsCasMiss() {
        InvoiceApprovalTarget.Store store = new InvoiceApprovalTarget.Store() {
            @Override
            public List<InvoiceRequestDO> listPending(int limit) {
                return List.of();
            }

            @Override
            public InvoiceRequestDO findById(Long id) {
                return invoice("PENDING_REVIEW", "u1");
            }

            @Override
            public int decide(Long id, String userId, String expected, String target, String operator,
                              String note, LocalDateTime at) {
                return 0;
            }
        };
        InvoiceApprovalTarget target = new InvoiceApprovalTarget(store);

        assertFalse(target.decide(7L, "u1", ApprovalStatus.PENDING, ApprovalStatus.APPROVED,
                "admin-1", null, LocalDateTime.now()),
                "CAS 没命中 ⇒ 不能返回成功（否则管理员以为批成了）");
    }

    @Test
    @DisplayName("站66-04：发票适配器 —— 待审列表与摘要（抬头要能看到）")
    void invoicePendingItemShowsTitle() {
        InvoiceApprovalTarget.Store store = new InvoiceApprovalTarget.Store() {
            @Override
            public List<InvoiceRequestDO> listPending(int limit) {
                return List.of(invoice("PENDING_REVIEW", "u1"));
            }

            @Override
            public InvoiceRequestDO findById(Long id) {
                return invoice("PENDING_REVIEW", "u1");
            }

            @Override
            public int decide(Long id, String userId, String expected, String target, String operator,
                              String note, LocalDateTime at) {
                return 1;
            }
        };
        ApprovalItem item = new InvoiceApprovalTarget(store).listPending(10).get(0);
        assertEquals(ApprovalKind.INVOICE, item.kind());
        assertTrue(item.summary().contains("IV20261220001"), "摘要里要有申请单号：" + item.summary());
        assertTrue(item.summary().contains("杭州某某科技有限公司"), "摘要里要有抬头：" + item.summary());
    }
}
