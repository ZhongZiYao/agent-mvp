package com.example.mvp.business.approval;

import com.example.mvp.business.entity.AfterSaleRequestDO;
import com.example.mvp.business.mapper.AfterSaleRequestMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * ★ 站 59：<b>售后申请的审批适配</b>（{@code cs_after_sale_request}，退货 / 换货共用）。
 *
 * <p>售后表的状态词本来就是 {@code PENDING_REVIEW} / {@code APPROVED} / {@code REJECTED}
 * ⇒ 与统一口径几乎一一对应，映射最省事。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AfterSaleApprovalTarget implements ApprovalTarget {

    /** 售后表的「待审」原生状态词。 */
    static final String NATIVE_PENDING = "PENDING_REVIEW";

    /** 窄接口：单测注入假实现，生产走 {@link AfterSaleRequestMapper}。 */
    public interface Store {
        List<AfterSaleRequestDO> listPending(int limit);

        AfterSaleRequestDO findById(Long id);

        int decide(Long id, String userId, String expected, String target, String operator, String note,
                   LocalDateTime at);
    }

    private final Store store;

    @Autowired
    public AfterSaleApprovalTarget(AfterSaleRequestMapper mapper) {
        this(new Store() {
            @Override
            public List<AfterSaleRequestDO> listPending(int limit) {
                return mapper.listPendingForApproval(limit);
            }

            @Override
            public AfterSaleRequestDO findById(Long id) {
                return mapper.findForApproval(id);
            }

            @Override
            public int decide(Long id, String userId, String expected, String target, String operator,
                              String note, LocalDateTime at) {
                return mapper.decideForApproval(id, userId, expected, target, operator, note, at);
            }
        });
    }

    AfterSaleApprovalTarget(Store store) {
        this.store = store;
    }

    @Override
    public ApprovalKind kind() {
        return ApprovalKind.AFTER_SALE;
    }

    @Override
    public List<ApprovalItem> listPending(int limit) {
        List<ApprovalItem> out = new ArrayList<>();
        for (AfterSaleRequestDO row : store.listPending(limit)) {
            out.add(toItem(row));
        }
        return out;
    }

    @Override
    public Optional<ApprovalItem> find(Long id, String userId) {
        AfterSaleRequestDO row = store.findById(id);
        if (row == null) {
            return Optional.empty();
        }
        if (userId != null && !userId.equals(row.getUserId())) {
            return Optional.empty();   // ★ 水平越权口径
        }
        return Optional.of(toItem(row));
    }

    @Override
    public boolean decide(Long id, String userId, ApprovalStatus expected, ApprovalStatus target,
                          String operator, String note, LocalDateTime at) {
        return store.decide(id, userId, NATIVE_PENDING, target.name(), operator, note, at) == 1;
    }

    /** 原生状态词 → 统一口径。 */
    static ApprovalStatus mapStatus(String nativeStatus) {
        if (nativeStatus == null) {
            return ApprovalStatus.PENDING;
        }
        return switch (nativeStatus) {
            case "APPROVED" -> ApprovalStatus.APPROVED;
            case "REJECTED" -> ApprovalStatus.REJECTED;
            default -> ApprovalStatus.PENDING;
        };
    }

    /** 库里的类别是英文（RETURN / EXCHANGE）⇒ 队列给人看，换成中文。 */
    static String kindLabel(String kind) {
        if (kind == null) {
            return "售后";
        }
        return switch (kind) {
            case "RETURN" -> "退货";
            case "EXCHANGE" -> "换货";
            default -> kind;
        };
    }

    private ApprovalItem toItem(AfterSaleRequestDO row) {
        String kind = kindLabel(row.getKind());
        return new ApprovalItem(ApprovalKind.AFTER_SALE, row.getId(), null, row.getOrderNo(),
                row.getUserId(),
                "售后申请（" + kind + "，订单 " + row.getOrderNo() + "，原因：" + row.getReason() + "）",
                row.getCreateTime(), mapStatus(row.getStatus()),
                row.getApprover(), row.getApproveTime(), row.getApproveNote());
    }
}
