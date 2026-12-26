package com.example.mvp.business.invoice;

import com.example.mvp.business.entity.InvoiceRequestDO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 66：<b>发票服务</b>（审批通过态 + 用户侧查询）。
 *
 * <p>钉三个失效模式：审批通过态的文案不能被当成「票已开」；
 * 用户侧查得到（含已驳回的那条）；复核意见能被用户看到。</p>
 */
class InvoiceServiceTest {

    private static InvoiceRequestDO row(String status) {
        InvoiceRequestDO row = new InvoiceRequestDO();
        row.setId(3L);
        row.setInvoiceNo("IV20261220001");
        row.setOrderNo("SO20261220002");
        row.setUserId("u-alice");
        row.setInvoiceTitle("杭州某某科技有限公司");
        row.setStatus(status);
        row.setCreateTime(LocalDateTime.now().minusDays(1));
        return row;
    }

    /** 一个只记调用的假查询口。 */
    private static final class FakeQuery implements InvoiceService.InvoiceQuery {
        private final List<InvoiceRequestDO> byOrder = new ArrayList<>();
        private String[] captured;

        @Override
        public Optional<InvoiceRequestDO> findPending(String orderNo, String userId) {
            return Optional.empty();
        }

        @Override
        public void insert(InvoiceRequestDO row) {
            // 不落库（单测不连库）
        }

        @Override
        public List<InvoiceRequestDO> listByOrder(String orderNo, String userId) {
            captured = new String[]{orderNo, userId};
            return byOrder;
        }
    }

    @Test
    @DisplayName("站66-05：审批通过态的文案 —— 「复核已通过」但【票还没开】")
    void approvedMeansReviewedNotIssued() {
        InvoiceService service = new InvoiceService(null, new FakeQuery());

        String text = service.describeStatus(row(InvoiceService.STATUS_APPROVED));

        assertTrue(text.contains("复核已通过"), "★ 证据词要与站 65 的【审批通过】对齐：" + text);
        assertTrue(text.contains("不代为开票"), "★ 必须说清票还没开（本平台不开票）：" + text);
        assertTrue(!text.contains("已开具"), "★ 不能说成「已开具」：" + text);
    }

    @Test
    @DisplayName("站66-06：用户侧查询 —— 按订单 + 用户查，且能拿到已驳回的那条")
    void listByOrderIsScopedToUser() {
        FakeQuery query = new FakeQuery();
        query.byOrder.add(row(InvoiceService.STATUS_PENDING_REVIEW));
        query.byOrder.add(row("REJECTED"));
        InvoiceService service = new InvoiceService(null, query);

        List<InvoiceRequestDO> rows = service.listByOrder("SO20261220002", "u-alice");

        assertEquals(2, rows.size(), "★ 不限状态 ⇒ 已驳回的那条也要能看到（用户得知道为什么被驳回）");
        assertEquals("SO20261220002", query.captured[0]);
        assertEquals("u-alice", query.captured[1], "查询必须带用户（水平越权口径）");
        assertTrue(service.listByOrder("", "u-alice").isEmpty(), "订单号为空 ⇒ 直接给空，不去查库");
    }

    @Test
    @DisplayName("站66-07：人话描述 —— 抬头 / 复核意见 / 驳回理由都要给用户看到")
    void describeRequestShowsNoteAndTitle() {
        InvoiceService service = new InvoiceService(null, new FakeQuery());
        InvoiceRequestDO row = row(InvoiceService.STATUS_APPROVED);
        row.setApproveNote("同意开票，抬头核对无误");
        row.setApproveTime(LocalDateTime.now());

        String text = service.describeRequest(row);

        assertTrue(text.contains("IV20261220001"), "实际: " + text);
        assertTrue(text.contains("杭州某某科技有限公司"), "抬头要能看到：" + text);
        assertTrue(text.contains("同意开票，抬头核对无误"), "★ 复核意见要能看到：" + text);
    }
}
