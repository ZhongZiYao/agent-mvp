package com.example.mvp.business.approval;

import com.example.mvp.business.entity.InvoiceRequestDO;
import com.example.mvp.business.mapper.InvoiceRequestMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * ★ 站 66：<b>发票申请接进审批队列</b>。
 *
 * <h3>它补的是缺口表里的哪一格</h3>
 * <p>站 59 的勘误里写着：「发票其实有工具与服务，缺的是<b>进队列</b>这一步」——
 * 表、工具、服务、申请单号（{@code IV…}）、审批位全都有，
 * 唯独<b>管理员批不了、用户也查不到</b>。</p>
 * <p>⇒ 这一站补齐：退款 / 售后 / <b>发票</b>三条线的审批口径一致。</p>
 *
 * <h3>形状必须与另外两个域一致</h3>
 * <p>审批队列是<b>跨业务域汇总</b>的（{@code ApprovalService} 把各域的
 * {@link ApprovalTarget} 的待审列表合在一起排序）⇒ 三个域的适配器形状必须一样，
 * 不然聚合口径会分叉。所以这里照抄 {@link RefundApprovalTarget} 的结构：
 * 原生待审状态词 / 窄接口 {@code Store} / 包级构造（单测注入假实现，不连库）。</p>
 *
 * <h3>★ 状态词的三个坑</h3>
 * <ol>
 *   <li><b>待审态</b>是 {@code PENDING_REVIEW}（不是退款那套 {@code APPLYING}）;</li>
 *   <li><b>审批通过</b>用 {@code APPROVED}（= 复核通过、待人工开具）——
 *       ⚠️ <b>不能直接写 {@code ISSUED}</b>：{@code ISSUED} 是「票已开」的渠道事实态，
 *       而本平台<b>不开票</b> ⇒ 两者混用就是把「人批了」说成「票开了」;</li>
 *   <li>{@code ISSUED}（已开具）在审批视角里算「这单已办完」⇒ 映射成 {@code APPROVED}
 *       （与退款把 {@code REFUNDED} 映射成 {@code APPROVED} 同款口径）。</li>
 * </ol>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class InvoiceApprovalTarget implements ApprovalTarget {

    /** 发票表的「待审」原生状态词。 */
    static final String NATIVE_PENDING = "PENDING_REVIEW";

    /** 窄接口：单测注入假实现，生产走 {@link InvoiceRequestMapper}。 */
    public interface Store {
        List<InvoiceRequestDO> listPending(int limit);

        InvoiceRequestDO findById(Long id);

        int decide(Long id, String userId, String expected, String target, String operator, String note,
                   LocalDateTime at);
    }

    private final Store store;

    @Autowired
    public InvoiceApprovalTarget(InvoiceRequestMapper mapper) {
        this(new Store() {
            @Override
            public List<InvoiceRequestDO> listPending(int limit) {
                return mapper.listPendingForApproval(limit);
            }

            @Override
            public InvoiceRequestDO findById(Long id) {
                return mapper.findForApproval(id);
            }

            @Override
            public int decide(Long id, String userId, String expected, String target, String operator,
                              String note, LocalDateTime at) {
                return mapper.decideForApproval(id, userId, expected, target, operator, note, at);
            }
        });
    }

    InvoiceApprovalTarget(Store store) {
        this.store = store;
    }

    @Override
    public ApprovalKind kind() {
        return ApprovalKind.INVOICE;
    }

    @Override
    public List<ApprovalItem> listPending(int limit) {
        List<ApprovalItem> out = new ArrayList<>();
        for (InvoiceRequestDO row : store.listPending(limit)) {
            out.add(toItem(row));
        }
        return out;
    }

    @Override
    public Optional<ApprovalItem> find(Long id, String userId) {
        InvoiceRequestDO row = store.findById(id);
        if (row == null) {
            return Optional.empty();
        }
        if (userId != null && !userId.equals(row.getUserId())) {
            // ★ 水平越权口径：本人之外的一律当作「不存在」（与退款/售后同口径）
            return Optional.empty();
        }
        return Optional.of(toItem(row));
    }

    @Override
    public boolean decide(Long id, String userId, ApprovalStatus expected, ApprovalStatus target,
                          String operator, String note, LocalDateTime at) {
        return store.decide(id, userId, NATIVE_PENDING, target.name(), operator, note, at) == 1;
    }

    /** 原生状态词 → 审批视角的状态。 */
    static ApprovalStatus mapStatus(String nativeStatus) {
        if (nativeStatus == null) {
            return ApprovalStatus.PENDING;
        }
        return switch (nativeStatus) {
            case "APPROVED", "ISSUED" -> ApprovalStatus.APPROVED;
            case "REJECTED" -> ApprovalStatus.REJECTED;
            default -> ApprovalStatus.PENDING;
        };
    }

    private ApprovalItem toItem(InvoiceRequestDO row) {
        return new ApprovalItem(ApprovalKind.INVOICE, row.getId(), row.getInvoiceNo(), row.getOrderNo(),
                row.getUserId(),
                "发票申请 " + (row.getInvoiceNo() == null ? "" : row.getInvoiceNo())
                        + "（订单 " + row.getOrderNo() + "，抬头：" + row.getInvoiceTitle() + "）",
                row.getCreateTime(), mapStatus(row.getStatus()),
                row.getApprover(), row.getApproveTime(), row.getApproveNote());
    }
}
