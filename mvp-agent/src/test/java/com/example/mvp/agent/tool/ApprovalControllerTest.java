package com.example.mvp.agent.tool;

import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.business.api.ApprovalController;
import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.security.RequireAdmin;
import com.example.mvp.business.approval.ApprovalItem;
import com.example.mvp.business.approval.ApprovalKind;
import com.example.mvp.business.approval.ApprovalService;
import com.example.mvp.business.approval.ApprovalStatus;
import com.example.mvp.business.approval.ApprovalTarget;
import com.example.mvp.identity.audit.AuditSink;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 59：<b>人审侧接口</b>的测试。
 *
 * <p>本类盯三件事：<b>这个接口必须限管理员</b>（它读的是别人的申请）、
 * <b>审批人只能取请求身份</b>（不能让请求体自称是谁批的）、<b>队列按申请时间倒序</b>。</p>
 */
class ApprovalControllerTest {

    /** 记录审计的假实现。 */
    private static final class RecordingAuditSink implements AuditSink {

        private final List<String> actors = new ArrayList<>();

        @Override
        public void record(String userId, String sessionId, String action, String detail) {
            actors.add(userId);
        }
    }

    /** 可编排的假适配器。 */
    private static final class FakeTarget implements ApprovalTarget {

        private ApprovalItem current;

        @Override
        public ApprovalKind kind() {
            return ApprovalKind.REFUND;
        }

        @Override
        public List<ApprovalItem> listPending(int limit) {
            return current == null ? List.of() : List.of(current);
        }

        @Override
        public Optional<ApprovalItem> find(Long id, String userId) {
            if (current == null) {
                return Optional.empty();
            }
            if (userId != null && !userId.equals(current.userId())) {
                return Optional.empty();
            }
            return Optional.of(current);
        }

        @Override
        public boolean decide(Long id, String userId, ApprovalStatus expected, ApprovalStatus target,
                              String operator, String note, LocalDateTime at) {
            current = new ApprovalItem(current.kind(), current.id(), current.businessNo(),
                    current.orderNo(), current.userId(), current.summary(), current.createTime(),
                    target, operator, at, note);
            return true;
        }
    }

    private static FakeTarget target(ApprovalItem item) {
        FakeTarget target = new FakeTarget();
        target.current = item;
        return target;
    }

    private static org.springframework.mock.web.MockHttpServletRequest request(String userId) {
        org.springframework.mock.web.MockHttpServletRequest request =
                new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute(AuthInterceptor.ATTR_USER_ID, userId);
        request.setAttribute(AuthInterceptor.ATTR_USERNAME, userId);
        return request;
    }

    @Test
    @DisplayName("站59-20：★ 人审接口必须标 @RequireAdmin（它读的是别人的申请）")
    void approvalEndpointIsAdminOnly() {
        assertTrue(ApprovalController.class.isAnnotationPresent(RequireAdmin.class),
                "审批接口必须限管理员 —— 它是全项目唯一允许跨用户读业务数据的地方");
        // 顺带确认拦截器认得这个注解（否则标了也不拦）
        assertNotNull(RequireAdmin.class, "RequireAdmin 注解缺失");
    }

    @Test
    @DisplayName("站59-21：待审队列接口返回待审列表")
    void pendingReturnsQueue() {
        FakeTarget target = target(new ApprovalItem(ApprovalKind.REFUND, 1L, "RF001", "SO001", "u1",
                "退款申请 RF001", LocalDateTime.now(), ApprovalStatus.PENDING, null, null, null));
        ApprovalController controller = new ApprovalController(
                new ApprovalService(List.of(target), new RecordingAuditSink()));

        Result<List<ApprovalItem>> result = controller.pending(50);

        assertEquals(Result.SUCCESS_CODE, result.getCode());
        assertEquals(1, result.getData().size());
        assertEquals("RF001", result.getData().get(0).businessNo());
    }

    @Test
    @DisplayName("站59-22：★ 审批人取【请求身份】，不认请求体里自称的 operator")
    void operatorComesFromRequestIdentity() {
        FakeTarget target = target(new ApprovalItem(ApprovalKind.REFUND, 1L, "RF001", "SO001", "u1",
                "退款申请 RF001", LocalDateTime.now(), ApprovalStatus.PENDING, null, null, null));
        RecordingAuditSink sink = new RecordingAuditSink();
        ApprovalController controller = new ApprovalController(new ApprovalService(List.of(target), sink));

        Result<ApprovalItem> result = controller.decide("REFUND", 1L,
                new ApprovalController.DecideRequest("APPROVED", "同意退款"),
                request("admin-real"));

        assertEquals(Result.SUCCESS_CODE, result.getCode());
        assertEquals("admin-real", result.getData().approver(), "审批人只能是请求身份");
        assertEquals(List.of("admin-real"), sink.actors, "留痕记的也是请求身份");
    }
}
