package com.example.mvp.business.approval;

import com.example.mvp.business.entity.RefundPO;
import com.example.mvp.business.mapper.RefundMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * ★ 站 59：<b>退款申请的审批适配</b>（{@code cs_refund}）。
 *
 * <p><b>状态词映射</b>：退款表登记时写的是 {@code APPLYING}（历史口径），
 * 审批的终态沿用表里已有的 {@code APPROVED} / {@code REJECTED}
 * —— <b>用户侧文案早就写好了</b>（{@code RefundRequestService#describeStatus}），
 * 这一站只是把「谁批的」补上。</p>
 *
 * <p><b>窄接口</b>（{@link Store}）：单测注入假实现，生产走 MyBatis mapper
 * —— 与 {@code RefundRequestService} 的 {@code RefundInsert} 同一套路。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class RefundApprovalTarget implements ApprovalTarget {

    /** 退款表的「待审」原生状态词。 */
    static final String NATIVE_PENDING = "APPLYING";

    /** 窄接口：单测注入假实现，生产走 {@link RefundMapper}。 */
    public interface Store {
        List<RefundPO> listPending(int limit);

        RefundPO findById(Long id);

        int decide(Long id, String userId, String expected, String target, String operator, String note,
                   LocalDateTime at);
    }

    private final Store store;

    @Autowired
    public RefundApprovalTarget(RefundMapper mapper) {
        this(new Store() {
            @Override
            public List<RefundPO> listPending(int limit) {
                return mapper.listPendingForApproval(limit);
            }

            @Override
            public RefundPO findById(Long id) {
                return mapper.findForApproval(id);
            }

            @Override
            public int decide(Long id, String userId, String expected, String target, String operator,
                              String note, LocalDateTime at) {
                return mapper.decideForApproval(id, userId, expected, target, operator, note, at);
            }
        });
    }

    RefundApprovalTarget(Store store) {
        this.store = store;
    }

    @Override
    public ApprovalKind kind() {
        return ApprovalKind.REFUND;
    }

    @Override
    public List<ApprovalItem> listPending(int limit) {
        List<ApprovalItem> out = new ArrayList<>();
        for (RefundPO row : store.listPending(limit)) {
            out.add(toItem(row));
        }
        return out;
    }

    @Override
    public Optional<ApprovalItem> find(Long id, String userId) {
        RefundPO row = store.findById(id);
        if (row == null) {
            return Optional.empty();
        }
        if (userId != null && !userId.equals(row.getUserId())) {
            // ★ 水平越权口径：本人之外的一律当作「不存在」
            return Optional.empty();
        }
        return Optional.of(toItem(row));
    }

    @Override
    public boolean decide(Long id, String userId, ApprovalStatus expected, ApprovalStatus target,
                          String operator, String note, LocalDateTime at) {
        return store.decide(id, userId, NATIVE_PENDING, target.name(), operator, note, at) == 1;
    }

    /**
     * 原生状态词 → 统一口径。
     *
     * <p>{@code REFUNDED}（已退款）是审批通过<b>之后</b>的又一个状态
     * （本平台不代为打款，所以它由人工在系统外完成）⇒ 统一口径里算「已通过」。</p>
     */
    static ApprovalStatus mapStatus(String nativeStatus) {
        if (nativeStatus == null) {
            return ApprovalStatus.PENDING;
        }
        return switch (nativeStatus) {
            case "APPROVED", "REFUNDED" -> ApprovalStatus.APPROVED;
            case "REJECTED" -> ApprovalStatus.REJECTED;
            default -> ApprovalStatus.PENDING;
        };
    }

    private ApprovalItem toItem(RefundPO row) {
        return new ApprovalItem(ApprovalKind.REFUND, row.getId(), row.getRefundNo(), row.getOrderNo(),
                row.getUserId(),
                "退款申请 " + (row.getRefundNo() == null ? "" : row.getRefundNo())
                        + "（金额 " + row.getAmount() + " 元，原因：" + row.getReason() + "）",
                row.getCreateTime(), mapStatus(row.getStatus()),
                row.getApprover(), row.getApproveTime(), row.getApproveNote());
    }
}
