package com.example.mvp.business.approval;

import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.core.exception.ServiceException;
import com.example.mvp.identity.audit.AuditSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * ★ 站 59：<b>审批闭环</b> —— 登记 → 人审 → 状态流转。
 *
 * <h3>这一站补的是中间那一环</h3>
 * <p>站 50 起的纪律是「<b>写操作一律只登记待人工复核的申请，不执行支付/发货/开票</b>」，
 * 而且<b>数据模型早就把审批位留好了</b>（{@code approver} / {@code approve_time} /
 * {@code APPROVED} / {@code REJECTED} / 用户侧的文案映射全都在）。
 * 缺的只有一件事：<b>没有人能批</b> ⇒ 申请登记完就永远停在「待人工复核」。</p>
 *
 * <h3>三个动作</h3>
 * <ol>
 *   <li>{@link #pending(int)} —— <b>人审队列</b>：跨业务域汇总待审（管理员视野）；</li>
 *   <li>{@link #decide} —— <b>决定</b>：批准 / 驳回（状态机 + CAS + 审计留痕）；</li>
 *   <li>{@link #findForUser} —— <b>用户侧查</b>：本人只能查自己的（水平越权口径）。</li>
 * </ol>
 *
 * <h3>★ 并发：<b>CAS 决定成败</b></h3>
 * <p>两个坐席同时批同一条 ⇒ 只有一个能成功（{@code WHERE status = 期望状态}）。
 * 第二个拿到的是「已被处理过」，<b>不是</b>「也批了一遍」——
 * 审批表最怕的就是这种静默的双写。</p>
 *
 * <h3>★ 本平台仍然不执行不可逆动作</h3>
 * <p>「复核通过」= <b>人可以去做这件事了</b>，不是「系统已经做完了」。
 * 用户侧文案里也一直这么写（「审核已通过，等待退款执行（资金尚未到账…）」）——
 * 这一站<b>不改变</b>这条纪律，只是把「谁批的」补上，让用户问得出确切答案。</p>
 *
 * <h3>对齐生产级客服系统的 {@code approval} 能力</h3>
 * <p>那边也有 {@code ApprovalStatus} / {@code ApprovalRequest} / {@code ApprovalStore.decide}，
 * 但它把审批对象存在<b>独立的审批表</b>里；本项目直接用<b>业务表自己的</b>状态列
 * —— 少一层同步（审批表与业务表的双写风险），代价是每个业务域要实现一个 {@link ApprovalTarget}。</p>
 */
@Service
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    /** 审计动作名。 */
    static final String AUDIT_ACTION = "APPROVAL_DECIDED";

    private final List<ApprovalTarget> targets;
    private final AuditSink auditSink;

    public ApprovalService(List<ApprovalTarget> targets, AuditSink auditSink) {
        this.targets = targets == null ? List.of() : List.copyOf(targets);
        this.auditSink = auditSink;
    }

    /**
     * 人审队列：跨业务域汇总待审。
     *
     * <p><b>只给管理员调用</b>（接口层有 {@code @RequireAdmin}）——
     * 这里天然是跨用户视野。</p>
     */
    public List<ApprovalItem> pending(int limit) {
        int cap = limit <= 0 ? 50 : Math.min(limit, 200);
        List<ApprovalItem> out = new ArrayList<>();
        for (ApprovalTarget target : targets) {
            out.addAll(target.listPending(cap));
        }
        // ★ 队列按【申请时间倒序】：人审要先看新申请。
        //   跨表的 id 不可比 ⇒ 用申请时间；时间相同再按业务域 + id 兜底，保证顺序稳定。
        out.sort(Comparator.comparing(ApprovalItem::createTime,
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(item -> item.kind().name())
                .thenComparing(Comparator.comparingLong(ApprovalItem::id).reversed()));
        return out;
    }

    /**
     * 决定：批准 / 驳回。
     *
     * @param kind     业务域
     * @param id       行主键
     * @param target   目标状态（APPROVED / REJECTED）
     * @param operator 审批人（管理员标识）
     * @param note     审批意见 / 驳回理由
     * @return 决定之后的这一条
     */
    public ApprovalItem decide(ApprovalKind kind, Long id, ApprovalStatus target, String operator, String note) {
        if (target == null || target.isPending()) {
            throw new ServiceException(ErrorCode.INVALID_PARAM, "审批目标只能是「通过」或「驳回」");
        }
        if (operator == null || operator.isBlank()) {
            throw new ServiceException(ErrorCode.UNAUTHORIZED, "审批人身份缺失");
        }
        ApprovalTarget adapter = targetOf(kind);
        ApprovalItem current = adapter.find(id, null)
                .orElseThrow(() -> new ServiceException(ErrorCode.APPROVAL_NOT_FOUND, "审批单不存在：" + id));
        if (!current.status().canDecideTo(target)) {
            // ★ 状态机：终态不可逆（已批准不能再驳回、已驳回不能再批准）
            throw new ServiceException(ErrorCode.APPROVAL_STATE_INVALID,
                    "这一条已是「" + current.status().label() + "」，不能再改成「" + target.label() + "」");
        }
        boolean changed = adapter.decide(id, current.userId(), current.status(), target, operator, note,
                LocalDateTime.now());
        if (!changed) {
            // ★ CAS 没命中 ⇒ 别人刚刚批过这一条（并发）
            throw new ServiceException(ErrorCode.APPROVAL_CONFLICT, "这一条已被其他人处理过，请刷新后再看");
        }
        String detail = kind.label() + " " + (current.businessNo() == null ? "#" + id : current.businessNo())
                + " → " + target.label() + (note == null || note.isBlank() ? "" : "；意见：" + note);
        auditSink.record(operator, null, AUDIT_ACTION, detail);
        log.info("[approval] {} 决定：{}（操作人={}）", kind.label(), detail, operator);
        return adapter.find(id, current.userId()).orElse(current);
    }

    /**
     * 用户侧查自己的一条申请（<b>水平越权口径</b>：不是本人的一律当「不存在」）。
     */
    public Optional<ApprovalItem> findForUser(ApprovalKind kind, Long id, String userId) {
        if (userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        return targetOf(kind).find(id, userId);
    }

    /** 某个业务域的适配器。 */
    private ApprovalTarget targetOf(ApprovalKind kind) {
        for (ApprovalTarget target : targets) {
            if (target.kind() == kind) {
                return target;
            }
        }
        throw new ServiceException(ErrorCode.INVALID_PARAM, "暂不支持的审批类型：" + kind);
    }

    /** 已接入的业务域（给接口与测试看）。 */
    public List<ApprovalKind> supportedKinds() {
        List<ApprovalKind> kinds = new ArrayList<>();
        for (ApprovalTarget target : targets) {
            kinds.add(target.kind());
        }
        return kinds;
    }
}
