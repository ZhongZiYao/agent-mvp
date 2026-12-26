package com.example.mvp.business.approval;

import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.core.exception.ServiceException;
import com.example.mvp.identity.audit.AuditSink;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 59：<b>审批闭环</b>的服务层测试。
 *
 * <p>本类盯四件事：<b>状态机</b>（终态不可逆）、<b>并发</b>（CAS 挡住双批）、
 * <b>留痕</b>（谁批的必须进审计）、<b>越权</b>（用户只能查自己的）。</p>
 */
class ApprovalServiceTest {

    /** 记录审计写入的假实现。 */
    private static final class RecordingAuditSink implements AuditSink {

        record Entry(String userId, String sessionId, String action, String detail) {
        }

        private final List<Entry> entries = new ArrayList<>();

        @Override
        public void record(String userId, String sessionId, String action, String detail) {
            entries.add(new Entry(userId, sessionId, action, detail));
        }
    }

    /** 可编排的假适配器。 */
    private static final class FakeTarget implements ApprovalTarget {

        private final ApprovalKind kind;
        private final List<ApprovalItem> pending = new ArrayList<>();
        private ApprovalItem current;
        /** CAS 是否命中（false = 已被别人处理过）。 */
        private boolean casHits = true;
        /** decide 被调用时的参数。 */
        private String decidedTarget;
        private String decidedOperator;

        FakeTarget(ApprovalKind kind) {
            this.kind = kind;
        }

        @Override
        public ApprovalKind kind() {
            return kind;
        }

        @Override
        public List<ApprovalItem> listPending(int limit) {
            return List.copyOf(pending);
        }

        @Override
        public Optional<ApprovalItem> find(Long id, String userId) {
            if (current == null) {
                return Optional.empty();
            }
            if (userId != null && !userId.equals(current.userId())) {
                return Optional.empty();   // ★ 水平越权口径
            }
            return Optional.of(current);
        }

        @Override
        public boolean decide(Long id, String userId, ApprovalStatus expected, ApprovalStatus target,
                              String operator, String note, LocalDateTime at) {
            decidedTarget = target.name();
            decidedOperator = operator;
            if (!casHits) {
                return false;
            }
            current = new ApprovalItem(current.kind(), current.id(), current.businessNo(),
                    current.orderNo(), current.userId(), current.summary(), current.createTime(),
                    target, operator, at, note);
            return true;
        }
    }

    private static ApprovalItem item(ApprovalKind kind, Long id, String userId, ApprovalStatus status) {
        return item(kind, id, userId, status, LocalDateTime.of(2026, 12, 15, 10, 0)
                .plusMinutes(id == null ? 0 : id));
    }

    private static ApprovalItem item(ApprovalKind kind, Long id, String userId, ApprovalStatus status,
                                     LocalDateTime createTime) {
        return new ApprovalItem(kind, id, "RF001", "SO001", userId, "摘要", createTime, status,
                null, null, null);
    }

    @Test
    @DisplayName("站59-01：待审队列跨业务域汇总（同一域内新申请在前）")
    void pendingAggregatesAcrossKinds() {
        FakeTarget refund = new FakeTarget(ApprovalKind.REFUND);
        refund.pending.add(item(ApprovalKind.REFUND, 1L, "u1", ApprovalStatus.PENDING));
        refund.pending.add(item(ApprovalKind.REFUND, 3L, "u1", ApprovalStatus.PENDING));
        FakeTarget afterSale = new FakeTarget(ApprovalKind.AFTER_SALE);
        afterSale.pending.add(item(ApprovalKind.AFTER_SALE, 2L, "u2", ApprovalStatus.PENDING));
        RecordingAuditSink sink = new RecordingAuditSink();
        ApprovalService service = new ApprovalService(List.of(refund, afterSale), sink);

        List<ApprovalItem> pending = service.pending(50);

        assertEquals(3, pending.size());
        assertEquals(3L, pending.get(0).id(), "队列按申请时间倒序 —— 最新的在最前");
        assertEquals(2L, pending.get(1).id());
        assertEquals(1L, pending.get(2).id());
    }

    @Test
    @DisplayName("站59-02：批准 ⇒ 状态流转 + 审计留痕（谁批的、批成什么、意见）")
    void approveFlowsAndAudits() {
        FakeTarget target = new FakeTarget(ApprovalKind.REFUND);
        target.current = item(ApprovalKind.REFUND, 7L, "u1", ApprovalStatus.PENDING);
        RecordingAuditSink sink = new RecordingAuditSink();
        ApprovalService service = new ApprovalService(List.of(target), sink);

        ApprovalItem decided = service.decide(ApprovalKind.REFUND, 7L, ApprovalStatus.APPROVED,
                "admin-1", "同意退款");

        assertEquals(ApprovalStatus.APPROVED, decided.status());
        assertEquals("admin-1", target.decidedOperator);
        assertEquals("APPROVED", target.decidedTarget);
        assertEquals(1, sink.entries.size(), "审批必须留痕");
        assertEquals("admin-1", sink.entries.get(0).userId(), "留痕记的是操作人");
        assertEquals(ApprovalService.AUDIT_ACTION, sink.entries.get(0).action());
        assertTrue(sink.entries.get(0).detail().contains("同意退款"), "意见要进留痕：" + sink.entries.get(0).detail());
    }

    @Test
    @DisplayName("站59-03：★ 终态不可逆 —— 已批准不能再驳回")
    void terminalStateIsIrreversible() {
        FakeTarget target = new FakeTarget(ApprovalKind.REFUND);
        target.current = item(ApprovalKind.REFUND, 7L, "u1", ApprovalStatus.APPROVED);
        ApprovalService service = new ApprovalService(List.of(target), new RecordingAuditSink());

        ServiceException error = assertThrows(ServiceException.class,
                () -> service.decide(ApprovalKind.REFUND, 7L, ApprovalStatus.REJECTED, "admin-1", null));

        assertEquals(ErrorCode.APPROVAL_STATE_INVALID, error.getCode());
    }

    @Test
    @DisplayName("站59-04：★ 并发 —— CAS 没命中 ⇒ 报「已被处理过」，不静默双写")
    void casRejectsDoubleApproval() {
        FakeTarget target = new FakeTarget(ApprovalKind.REFUND);
        target.current = item(ApprovalKind.REFUND, 7L, "u1", ApprovalStatus.PENDING);
        target.casHits = false;
        RecordingAuditSink sink = new RecordingAuditSink();
        ApprovalService service = new ApprovalService(List.of(target), sink);

        ServiceException error = assertThrows(ServiceException.class,
                () -> service.decide(ApprovalKind.REFUND, 7L, ApprovalStatus.APPROVED, "admin-1", null));

        assertEquals(ErrorCode.APPROVAL_CONFLICT, error.getCode());
        assertTrue(sink.entries.isEmpty(), "没批成就不该留痕成「已批准」");
    }

    @Test
    @DisplayName("站59-05：★ 水平越权 —— 用户侧只能查自己的申请")
    void userCannotSeeOthersRequests() {
        FakeTarget target = new FakeTarget(ApprovalKind.REFUND);
        target.current = item(ApprovalKind.REFUND, 7L, "u1", ApprovalStatus.PENDING);
        ApprovalService service = new ApprovalService(List.of(target), new RecordingAuditSink());

        assertTrue(service.findForUser(ApprovalKind.REFUND, 7L, "u1").isPresent(), "本人能查自己的");
        assertTrue(service.findForUser(ApprovalKind.REFUND, 7L, "u2").isEmpty(), "别人的查不到");
        assertTrue(service.findForUser(ApprovalKind.REFUND, 7L, null).isEmpty(), "没身份查不到");
    }

    @Test
    @DisplayName("站59-06：目标状态非法（传「待审」）/ 缺审批人 ⇒ 拒绝")
    void rejectsInvalidArguments() {
        FakeTarget target = new FakeTarget(ApprovalKind.REFUND);
        target.current = item(ApprovalKind.REFUND, 7L, "u1", ApprovalStatus.PENDING);
        ApprovalService service = new ApprovalService(List.of(target), new RecordingAuditSink());

        assertEquals(ErrorCode.INVALID_PARAM,
                assertThrows(ServiceException.class, () -> service.decide(
                        ApprovalKind.REFUND, 7L, ApprovalStatus.PENDING, "admin-1", null)).getCode());
        assertEquals(ErrorCode.UNAUTHORIZED,
                assertThrows(ServiceException.class, () -> service.decide(
                        ApprovalKind.REFUND, 7L, ApprovalStatus.APPROVED, null, null)).getCode());
    }

    @Test
    @DisplayName("站59-07：审批单不存在 ⇒ 报「不存在」（不区分「不存在」与「不归你」）")
    void missingRequestIsNotFound() {
        FakeTarget target = new FakeTarget(ApprovalKind.REFUND);
        ApprovalService service = new ApprovalService(List.of(target), new RecordingAuditSink());

        assertEquals(ErrorCode.APPROVAL_NOT_FOUND,
                assertThrows(ServiceException.class, () -> service.decide(
                        ApprovalKind.REFUND, 99L, ApprovalStatus.APPROVED, "admin-1", null)).getCode());
    }
}
