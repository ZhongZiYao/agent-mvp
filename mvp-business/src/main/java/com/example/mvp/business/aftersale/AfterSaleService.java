package com.example.mvp.business.aftersale;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.mvp.business.order.OrderService;
import com.example.mvp.core.common.ErrorCode;
import com.example.mvp.business.entity.AfterSaleRequestDO;
import com.example.mvp.business.entity.OrderPO;
import com.example.mvp.business.mapper.AfterSaleRequestMapper;
import com.example.mvp.core.exception.ClientException;
import com.example.mvp.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 售后申请登记（退货 / 换货），对齐生产级客服系统的 {@code AfterSalesTools#submitReturn/submitExchange}。
 *
 * <p><b>只登记，不执行</b>：写一行 {@code cs_after_sale_request}
 * （status=PENDING_REVIEW、approver 为空）就结束 ——
 * <b>不回寄、不换货、不发货、不退款</b>。
 * 「申请已登记」与「售后已办妥」是两件事，工具描述里必须这么写。</p>
 *
 * <p><b>⚠️ 闸门在代码里</b>，不靠提示词自觉（模型跳步调用会被拒）：</p>
 * <ol>
 *   <li><b>订单归属</b>：订单必须存在且属于当前用户（查不到 = 不存在或不是你的，同一句话，不泄露存在性）；</li>
 *   <li><b>订单状态</b>：未支付没有退货对象、已退款不必再申请 ⇒ 拒绝；</li>
 *   <li><b>防重复</b>：同一订单同一类型已有申请 ⇒ 拒绝。</li>
 * </ol>
 *
 * <p><b>⚠️ 去重口径必须与表的唯一约束一致</b>（{@code (order_no, kind, user_id)}）：
 * 唯一约束是「绝对的」—— 上一单即便被驳回，同类型也不能再提。
 * 代码若放宽成「只有待复核才算重复」，就会出现「代码放行、数据库报错」的错位。</p>
 */
@Service
@ConditionalOnProperty(name = "mvp.datasource.enabled", havingValue = "true")
public class AfterSaleService {

    /** 售后类型：退货。 */
    public static final String KIND_RETURN = "RETURN";

    /** 售后类型：换货。 */
    public static final String KIND_EXCHANGE = "EXCHANGE";

    /** 状态：待人工复核（本服务唯一写入的状态）。 */
    public static final String STATUS_PENDING_REVIEW = "PENDING_REVIEW";

    /** 可提售后申请的订单状态：已付款 / 已发货 / 已完成。 */
    public static final Set<String> AFTER_SALE_ORDER_STATUS = Set.of("PAID", "SHIPPED", "COMPLETED");

    /** 窄接口 —— 生产走 MyBatis，单测注入假实现（不连库、不烧 token）。 */
    public interface AfterSaleQuery {

        /** 同订单 + 同类型 + 同用户已有的申请（防重复登记用）。 */
        Optional<AfterSaleRequestDO> findExisting(String orderNo, String kind, String userId);

        /**
         * ★ 站 60：按订单查<b>当前用户</b>的售后申请（用户侧查询工具用）。
         *
         * <p>⚠️ 必须带 {@code userId} —— 这条查询是给用户看的，
         * 漏掉它就是水平越权（能查到别人的退货申请）。</p>
         */
        List<AfterSaleRequestDO> listByOrder(String orderNo, String userId);

        /** 写入一条申请。 */
        void insert(AfterSaleRequestDO row);
    }

    private final OrderService orderService;
    private final AfterSaleQuery query;

    @Autowired
    public AfterSaleService(OrderService orderService, AfterSaleRequestMapper mapper) {
        this(orderService, new AfterSaleQuery() {
            @Override
            public Optional<AfterSaleRequestDO> findExisting(String orderNo, String kind, String userId) {
                if (mapper == null) {
                    // ⚠️ Mapper 未注入 = 数据库没配好 —— 部署问题，不是用户问题
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "售后服务不可用（数据库未配置）");
                }
                return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<AfterSaleRequestDO>()
                        .eq(AfterSaleRequestDO::getOrderNo, orderNo)
                        .eq(AfterSaleRequestDO::getKind, kind)
                        // ★ 数据范围：与退款/订单查询同一口径（缺这一行就是水平越权）
                        .eq(AfterSaleRequestDO::getUserId, userId)));
            }

            @Override
            public List<AfterSaleRequestDO> listByOrder(String orderNo, String userId) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "售后服务不可用（数据库未配置）");
                }
                return mapper.selectList(new LambdaQueryWrapper<AfterSaleRequestDO>()
                        .eq(AfterSaleRequestDO::getOrderNo, orderNo)
                        // ★ 数据范围：与登记/订单查询同一口径（缺这一行就是水平越权）
                        .eq(AfterSaleRequestDO::getUserId, userId)
                        .orderByDesc(AfterSaleRequestDO::getId));
            }

            @Override
            public void insert(AfterSaleRequestDO row) {
                if (mapper == null) {
                    throw new ServiceException(ErrorCode.INTERNAL_ERROR, "售后服务不可用（数据库未配置）");
                }
                mapper.insert(row);
            }
        });
    }

    /**
     * ★ 站 60：申请类型的中文标签（退货 / 换货）。
     *
     * <p>库里存的是英文（{@code RETURN} / {@code EXCHANGE}），
     * 而队列与工具输出是给<b>人</b>看的 ⇒ 统一在这里翻一次。</p>
     */
    public static String kindLabel(String kind) {
        if (kind == null) {
            return "售后";
        }
        return switch (kind) {
            case KIND_RETURN -> "退货";
            case KIND_EXCHANGE -> "换货";
            default -> kind;
        };
    }

    /**
     * ★ 站 60：一笔申请的人话描述（状态 + 复核意见）。
     *
     * <p>订单查询工具与售后查询工具<b>共用这一句</b> ⇒ 两处输出不会漂移。</p>
     */
    public String describeRequest(AfterSaleRequestDO row) {
        if (row == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(kindLabel(row.getKind())).append("申请：")
                .append(describeStatus(row));
        if (row.getApproveNote() != null && !row.getApproveNote().isBlank()) {
            sb.append("（复核意见：").append(row.getApproveNote()).append("）");
        }
        return sb.toString();
    }

    /**
     * ★ 站 60：查某个订单下当前用户的售后申请（用户侧查询工具用）。
     *
     * @param orderNo 订单号
     * @param userId  当前用户（数据范围，<b>必填</b>）
     */
    public List<AfterSaleRequestDO> listByOrder(String orderNo, String userId) {
        if (orderNo == null || orderNo.isBlank() || userId == null || userId.isBlank()) {
            return List.of();
        }
        return query.listByOrder(orderNo, userId);
    }

    /** 单测用：直接给一个查询实现。 */
    public AfterSaleService(OrderService orderService, AfterSaleQuery query) {
        this.orderService = orderService;
        this.query = query;
    }

    /**
     * 登记一条待人工复核的退货申请。
     *
     * @param orderNo 订单号
     * @param userId  当前用户（数据范围，<b>必填</b>）
     * @param reason  退货原因（用户原话）
     * @return 登记好的申请单
     */
    public AfterSaleRequestDO submitReturn(String orderNo, String userId, String reason) {
        return submit(KIND_RETURN, orderNo, userId, reason, null);
    }

    /**
     * 登记一条待人工复核的换货申请。
     *
     * @param orderNo   订单号
     * @param userId    当前用户（数据范围，<b>必填</b>）
     * @param reason    换货原因（用户原话）
     * @param targetSpec 要换成的规格/颜色/尺码（可空）
     * @return 登记好的申请单
     */
    public AfterSaleRequestDO submitExchange(String orderNo, String userId, String reason, String targetSpec) {
        return submit(KIND_EXCHANGE, orderNo, userId, reason, targetSpec);
    }

    private AfterSaleRequestDO submit(String kind, String orderNo, String userId, String reason, String targetSpec) {
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "无法确认当前用户身份，不能登记售后申请");
        }
        if (orderNo == null || orderNo.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "订单号为空，无法登记售后申请");
        }
        String safeOrderNo = orderNo.trim();

        // ① 订单归属：查不到时 OrderService 抛「订单不存在」（既有语义，不泄露订单是否存在）
        OrderPO order = orderService.queryByOrderNo(safeOrderNo, userId);

        // ② 订单状态闸
        if (!AFTER_SALE_ORDER_STATUS.contains(order.getStatus())) {
            throw new ClientException(ErrorCode.ORDER_STATUS_INVALID,
                    "订单当前状态为 " + order.getStatus() + "，不满足售后条件（未支付没有退货对象，已退款无需再申请）");
        }

        // ③ 防重复（与表的唯一约束同口径）
        Optional<AfterSaleRequestDO> existing = query.findExisting(safeOrderNo, kind, userId);
        if (existing.isPresent()) {
            throw new ClientException(ErrorCode.DUPLICATE_REQUEST,
                    "该订单已有一条" + kindName(kind) + "申请（状态 " + existing.get().getStatus() + "），不能重复登记");
        }

        AfterSaleRequestDO row = new AfterSaleRequestDO();
        row.setKind(kind);
        row.setOrderNo(safeOrderNo);
        row.setUserId(userId);
        row.setReason(reason == null ? "" : reason.trim());
        row.setTargetSpec(targetSpec == null || targetSpec.isBlank() ? null : targetSpec.trim());
        row.setStatus(STATUS_PENDING_REVIEW);
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        query.insert(row);
        return row;
    }

    /**
     * 价保参考：<b>只返回订单金额，不给任何资格判定</b>。
     *
     * <p>⚠️ 价格变动与适用规则<b>尚未核实</b>，所以本方法刻意不返回
     * 「能不能补差」「能补多少」—— 那需要人工核实。
     * 工具描述里必须写明「不能据此确认价保资格或补差金额」。</p>
     *
     * @param orderNo 订单号
     * @param userId  当前用户（数据范围，<b>必填</b>）
     */
    public PriceReference checkPriceProtection(String orderNo, String userId) {
        if (userId == null || userId.isBlank()) {
            throw new ServiceException(ErrorCode.INTERNAL_ERROR, "无法确认当前用户身份，不能查询价保参考");
        }
        if (orderNo == null || orderNo.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "订单号为空，无法查询价保参考");
        }
        OrderPO order = orderService.queryByOrderNo(orderNo.trim(), userId);
        return new PriceReference(order.getOrderNo(), order.getAmount(), order.getStatus(),
                orderService.describeStatus(order));
    }

    /**
     * 价保参考值 —— <b>结构上就没有资格字段</b>。
     *
     * <p>把「资格判定」从类型里去掉，是为了让它<b>没法被顺手写上</b>：
     * 模型拿到一个只有金额的返回值，就没法据此编出「可补差 X 元」。</p>
     */
    public record PriceReference(String orderNo, BigDecimal amount, String orderStatus, String orderStatusText) {
    }

    /**
     * 面向用户的状态文案 —— <b>业务规则在这一层，不在工具里</b>。
     *
     * <p>措辞刻意保守：受理 <b>≠</b> 获批，更不代表货已寄回或钱已到账。</p>
     */
    public String describeStatus(AfterSaleRequestDO row) {
        if (row == null) {
            return "状态未知";
        }
        String status = row.getStatus();
        if (status == null) {
            return "状态未知";
        }
        return switch (status) {
            case STATUS_PENDING_REVIEW -> "待人工复核（还没复核过，"
                    + "既不是通过也不是驳回；受理不代表获批，也不会自动回寄、退款或换货）";
            case "APPROVED" -> "复核已通过（回寄/换货安排需另行确认，本工具不代为执行）";
            case "REJECTED" -> "复核未通过";
            default -> "状态未知（" + status + "）";
        };
    }

    private static String kindName(String kind) {
        return KIND_EXCHANGE.equals(kind) ? "换货" : "退货";
    }
}
